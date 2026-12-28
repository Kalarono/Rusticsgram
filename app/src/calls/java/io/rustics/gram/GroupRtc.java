package io.rustics.gram;

import android.content.Context;
import io.github.pytgcalls.ConnectionInfo;
import io.github.pytgcalls.ConnectionKind;
import io.github.pytgcalls.ConnectionMode;
import io.github.pytgcalls.ConnectionState;
import io.github.pytgcalls.NTgCalls;
import io.github.pytgcalls.VideoRotation;
import io.github.pytgcalls.media.*;
import io.github.pytgcalls.models.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/** Android media transport for one chat-bound group call. */
final class GroupRtc implements GroupMedia {
    private volatile NTgCalls engine;
    private volatile Events events;
    private volatile long chat;
    private volatile ConnectionMode mode = ConnectionMode.NONE;
    private final Subscriptions subscriptions = new Subscriptions();
    private final Object shareLock = new Object();
    private final Requests requests = new Requests();
    private int screenWidth, screenHeight;
    private boolean closed;

    static boolean validScreenSize(int width, int height) {
        return width == 0 && height == 0 || width > 0 && height > 0
                && width <= 720 && height <= 720 && (width & 1) == 0 && (height & 1) == 0;
    }

    /** The native reply's boolean is quality_update, which is absent from the reply API. */
    static final class Requests {
        private final Map<String, Boolean> pending = new ConcurrentHashMap<>();
        void add(long segment, int part, boolean qualityUpdate) {
            pending.put(segment + ":" + part, qualityUpdate);
        }
        boolean take(long segment, int part) {
            return Boolean.TRUE.equals(pending.remove(segment + ":" + part));
        }
        void clear() { pending.clear(); }
    }

    private static final class Watch {
        final long participant;
        final String endpoint;
        final List<SsrcGroup> groups;
        final long ssrc;

        Watch(long participant, String endpoint, List<SsrcGroup> groups, long ssrc) {
            this.participant = participant;
            this.endpoint = endpoint;
            this.groups = groups;
            this.ssrc = ssrc;
        }

        boolean matches(long id, String endpoint, List<SsrcGroup> other) {
            if (participant != id || !this.endpoint.equals(endpoint) || groups.size() != other.size()) return false;
            for (int i = 0; i < groups.size(); i++) {
                SsrcGroup a = groups.get(i), b = other.get(i);
                if (!a.semantics.equals(b.semantics) || !a.ssrcs.equals(b.ssrcs)) return false;
            }
            return true;
        }
    }

    /** A single native incoming sink, with its returned main SSRC used to reject stale frames. */
    static final class Subscriptions {
        interface Port {
            int add(long participant, String endpoint, List<SsrcGroup> groups);
            void remove(String endpoint);
        }

        private volatile Watch selected;

        void select(long participant, String endpoint, List<SsrcGroup> groups, Port port) {
            Watch previous = selected;
            boolean off = participant == 0 || endpoint == null || endpoint.isEmpty()
                    || groups == null || groups.isEmpty();
            if (!off && previous != null && previous.matches(participant, endpoint, groups)) return;
            selected = null;
            if (previous != null) port.remove(previous.endpoint);
            if (off) return;
            int ssrc = port.add(participant, endpoint, groups);
            if (ssrc == 0) {
                port.remove(endpoint);
                throw new IllegalArgumentException("Invalid video source groups");
            }
            selected = new Watch(participant, endpoint, groups, ssrc & 0xffffffffL);
        }

        boolean accepts(long ssrc) {
            Watch watch = selected;
            return watch != null && watch.ssrc == (ssrc & 0xffffffffL);
        }

        void clear() { selected = null; }
    }
    private NTgCalls live() {
        NTgCalls current = engine;
        if (current == null) throw new IllegalStateException("Group call is stopped");
        return current;
    }

    static void reportConnection(Events target, ConnectionInfo info) {
        if (target == null || info == null || info.kind == null) return;
        Link link = info.state == ConnectionState.CONNECTED ? Link.CONNECTED
                : info.state == ConnectionState.CONNECTING ? Link.CONNECTING : Link.CLOSED;
        target.state(info.kind == ConnectionKind.PRESENTATION, link);
    }

    @Override public String create(Context app, long id, Events listener) throws Exception {
        if (closed || engine != null || id == 0 || listener == null) throw new IllegalStateException("Invalid group call");
        new WebRtcCall().prepare(app);
        NTgCalls current = new NTgCalls();
        chat = id;
        events = listener;
        engine = current;
        try {
            current.onConnectionChange((call, state) -> {
                Events target = events;
                if (engine == current && call == id) reportConnection(target, state);
            });
            current.onFrames((call, stream, device, frames) -> {
                Events target = events;
                if (engine != current || call != id || target == null || stream != StreamMode.PLAYBACK
                        || (device != StreamDevice.CAMERA && device != StreamDevice.SCREEN) || frames == null) return;
                for (int i = frames.size() - 1; i >= 0; i--) {
                    Frame frame = frames.get(i);
                    FrameData info = frame == null ? null : frame.frame_data;
                    if (info == null || info.codec != Codec.I420 || info.rotation == null || frame.data == null) continue;
                    // Incoming RTC sinks label frames with the main SSRC returned by addIncomingVideo.
                    // Broadcast/RTMP streams are decoded automatically and have no manually selected sink.
                    if (mode == ConnectionMode.RTC && !subscriptions.accepts(frame.ssrc)) continue;
                    target.frame(frame.data, info.width, info.height, rotation(info.rotation),
                            device == StreamDevice.SCREEN, frame.ssrc);
                    return;
                }
            });
            current.onRequestBroadcastTimestamp(call -> {
                Events target = events;
                if (engine == current && call == id && target != null) target.clock();
            });
            current.onRequestBroadcastPart((call, part) -> {
                Events target = events;
                if (engine != current || call != id || target == null || part == null) return;
                requests.add(part.segment_id, part.part_id, part.quality_update);
                // MTProtoStream uses 1000 ms segments. TDLib scale 0 denotes that duration.
                target.segment(part.segment_id, part.part_id, part.timestamp, 0, part.channel_id, quality(part.quality));
            });
            current.onRequestParticipants((call, request) -> {
                Events target = events;
                if (engine == current && call == id && target != null) target.participants();
            });
            String payload = current.createCall(id);
            MediaDevices devices = NTgCalls.getMediaDevices();
            if (devices.speaker.isEmpty()) throw new IllegalStateException("Speaker unavailable");
            AudioDescription speaker = new AudioDescription(MediaSource.DEVICE, 48000, 2,
                    devices.speaker.get(0).metadata, true);
            VideoDescription remote = new VideoDescription(MediaSource.EXTERNAL, 0, 0, 0, "", true,
                    Format.I420, null, null, null, null);
            current.setStreamSources(id, StreamMode.PLAYBACK, new MediaDescription(speaker, null, remote, remote));
            return payload;
        } catch (Exception | LinkageError failure) {
            stop();
            throw failure;
        }
    }

    private static int rotation(VideoRotation rotation) {
        switch (rotation) {
            case VIDEO_ROTATION_90: return 90;
            case VIDEO_ROTATION_180: return 180;
            case VIDEO_ROTATION_270: return 270;
            default: return 0;
        }
    }

    private static String quality(MediaSegmentQuality quality) {
        if (quality == null) return "";
        switch (quality) {
            case THUMBNAIL: return "thumbnail";
            case MEDIUM: return "medium";
            case FULL: return "full";
            default: return "";
        }
    }

    @Override public void connect(String payload, boolean presentation) {
        NTgCalls current = live();
        current.connect(chat, payload, presentation);
        if (!presentation) mode = current.getConnectionMode(chat);
    }

    @Override public boolean rtc() {
        NTgCalls current = live();
        mode = current.getConnectionMode(chat);
        return mode == ConnectionMode.RTC;
    }

    @Override public void sources(boolean microphone, CallMedia.Lens camera, int width, int height) throws Exception {
        if (!validScreenSize(width, height) || camera == null) throw new IllegalArgumentException("Invalid sources");
        synchronized (shareLock) {
            NTgCalls current = live();
            if (current.getConnectionMode(chat) != ConnectionMode.RTC) throw new IllegalStateException("RTC required");
            AudioDescription audio = null;
            VideoDescription video = null;
            if (microphone || camera != CallMedia.Lens.OFF) {
                MediaDevices devices = NTgCalls.getMediaDevices();
                if (microphone) {
                    if (devices.microphone.isEmpty()) throw new IllegalStateException("Microphone unavailable");
                    audio = new AudioDescription(MediaSource.DEVICE, 48000, 2, devices.microphone.get(0).metadata, true);
                }
                if (camera != CallMedia.Lens.OFF) video = WebRtcCall.camera(devices.camera, camera);
            }
            VideoDescription screen = width == 0 ? null : new VideoDescription(MediaSource.EXTERNAL,
                    width, height, 12, "", true, Format.I420, null, null, null, null);
            current.setStreamSources(chat, StreamMode.CAPTURE, new MediaDescription(audio, null, video, screen));
            screenWidth = width;
            screenHeight = height;
        }
    }

    @Override public String presentation() { return live().initPresentation(chat); }
    @Override public void endPresentation() { live().stopPresentation(chat); }

    @Override public void share(byte[] data, int width, int height, long timestampMs) {
        synchronized (shareLock) {
            NTgCalls current = engine;
            if (current == null || screenWidth == 0 || width != screenWidth || height != screenHeight
                    || data == null || data.length != (long) width * height * 3 / 2) return;
            current.sendExternalFrame(chat, StreamDevice.SCREEN, data,
                    new FrameData(timestampMs, VideoRotation.VIDEO_ROTATION_0, width, height, Codec.I420, false));
        }
    }

    @Override public void watch(long participant, JSONObject info) throws Exception {
        NTgCalls current = live();
        if (mode != ConnectionMode.RTC) {
            subscriptions.clear();
            return;
        }
        Subscriptions.Port port = new Subscriptions.Port() {
            public int add(long id, String name, List<SsrcGroup> sources) {
                return current.addIncomingVideo(chat, id, name, sources);
            }
            public void remove(String name) { current.removeIncomingVideo(chat, name); }
        };
        String endpoint = info == null ? "" : info.optString("endpoint_id", "");
        boolean off = info == null || info.optBoolean("is_paused") || endpoint.isEmpty();
        List<SsrcGroup> groups = new ArrayList<>();
        try {
            if (!off) {
                JSONArray sourceGroups = info.getJSONArray("source_groups");
                for (int i = 0; i < sourceGroups.length(); i++) {
                    JSONObject group = sourceGroups.getJSONObject(i);
                    JSONArray ids = group.getJSONArray("source_ids");
                    List<Integer> values = new ArrayList<>();
                    for (int j = 0; j < ids.length(); j++) values.add(ids.getInt(j));
                    if (!values.isEmpty()) groups.add(new SsrcGroup(group.getString("semantics"), values));
                }
            }
        } catch (Exception malformed) {
            subscriptions.select(0, "", null, port);
            throw malformed;
        }
        subscriptions.select(off ? 0 : participant, endpoint, groups, port);
    }
    @Override public void participants(JSONArray list) throws Exception {
        List<SsrcMapping> mappings = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            mappings.add(new SsrcMapping(item.getLong("id"), item.getInt("source")));
        }
        live().updateAudioSsrcMappings(chat, mappings);
    }

    @Override public void clock(long timestamp) { live().sendBroadcastTimestamp(chat, timestamp); }

    @Override public void segment(long segmentId, int partId, String status, byte[] data) {
        MediaSegmentPartStatus result;
        switch (status) {
            case "success": result = MediaSegmentPartStatus.SUCCESS; break;
            case "notReady": result = MediaSegmentPartStatus.NOT_READY; break;
            case "resync": result = MediaSegmentPartStatus.RESYNC_NEEDED; break;
            default: throw new IllegalArgumentException("Unknown segment status");
        }
        NTgCalls current = live();
        boolean qualityUpdate = requests.take(segmentId, partId);
        current.sendBroadcastPart(chat, segmentId, partId, result, qualityUpdate,
                result == MediaSegmentPartStatus.SUCCESS && data != null ? data : new byte[0]);
    }

    @Override public void stop() {
        NTgCalls old;
        long id;
        synchronized (shareLock) {
            closed = true;
            old = engine;
            id = chat;
            engine = null;
            events = null;
            subscriptions.clear();
            mode = ConnectionMode.NONE;
            screenWidth = screenHeight = 0;
            requests.clear();
            chat = 0;
        }
        if (old != null) {
            try { old.stop(id); } catch (Exception | LinkageError ignored) { }
        }
    }
}
