package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.content.pm.PackageManager;
import android.util.Base64;
import io.github.pytgcalls.NTgCalls;
import io.github.pytgcalls.ConnectionState;
import io.github.pytgcalls.media.*;
import io.github.pytgcalls.p2p.Protocol;
import io.github.pytgcalls.p2p.RTCServer;
import org.json.*;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;

public final class Calls {
    public interface Sink {
        void send(JSONObject request);
        void error(String text);
    }
    private static final String INCOMING_CHANNEL = "incoming_voice_calls";
    private static final int INCOMING_NOTIFICATION = 942;
    private static final long INCOMING_TIMEOUT = 60000;
    private static JSONObject incomingUpdate;
    private static long incomingDeadline;
    private static int incomingId;

    public static synchronized void backgroundUpdate(Context app, JSONObject update) {
        if (update == null || !"updateCall".equals(update.optString("@type"))) return;
        JSONObject call = update.optJSONObject("call");
        if (call == null) return;
        JSONObject state = call.optJSONObject("state");
        int id = call.optInt("id");
        if (state == null || id == 0) return;
        String type = state.optString("@type");
        if (id == incomingId && !"callStatePending".equals(type)) {
            clearIncoming(app);
            return;
        }
        if (call.optBoolean("is_outgoing") || call.optBoolean("is_video")
                || !"callStatePending".equals(type) || call.optLong("user_id") <= 0) return;
        if (incomingId == id || !app.getSharedPreferences("private", Context.MODE_PRIVATE).getBoolean("alerts",false)) return;
        incomingId = id;
        incomingDeadline = SystemClock.elapsedRealtime() + INCOMING_TIMEOUT;
        try { incomingUpdate = new JSONObject(update.toString()); }
        catch (JSONException e) { clearIncoming(app); return; }
        Context context = app.getApplicationContext();
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(INCOMING_CHANNEL, Texts.get(R.string.ui_incoming_calls), NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
            manager.createNotificationChannel(channel);
        }
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (open == null) open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent action = PendingIntent.getActivity(context, 942, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, INCOMING_CHANNEL) : new Notification.Builder(context);
        builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(update.optString("caller", "ID " + call.optLong("user_id")))
                .setContentText(Texts.get(R.string.ui_incoming_voice_call))
                .setCategory(Notification.CATEGORY_CALL).setPriority(Notification.PRIORITY_MAX)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion((Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(context, INCOMING_CHANNEL) : new Notification.Builder(context))
                        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setContentTitle("Rusticsgram").setContentText(Texts.get(R.string.ui_incoming_voice_call))
                        .setCategory(Notification.CATEGORY_CALL).setContentIntent(action).build())
                .setContentIntent(action).setAutoCancel(true)
                .addAction(android.R.drawable.ic_menu_call, Texts.get(R.string.ui_open_and_accept), action);
        if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(INCOMING_TIMEOUT);
        else builder.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE));
        try { manager.notify(INCOMING_NOTIFICATION, builder.build()); }
        catch (SecurityException ignored) { }
        long deadline = incomingDeadline;
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            synchronized (Calls.class) {
                if (incomingDeadline == deadline && SystemClock.elapsedRealtime() >= deadline) clearIncoming(context);
            }
        }, INCOMING_TIMEOUT);
    }

    public static synchronized void clearIncoming(Context app) {
        incomingUpdate = null;
        incomingId = 0;
        incomingDeadline = 0;
        ((NotificationManager) app.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE))
                .cancel(INCOMING_NOTIFICATION);
    }

    public void resumeIncoming() {
        JSONObject update;
        synchronized (Calls.class) {
            update = incomingUpdate != null && SystemClock.elapsedRealtime() < incomingDeadline
                    ? incomingUpdate : null;
            clearIncoming(activity);
        }
        if (update != null && !paused && engine == null) update(update);
    }

    private final Activity activity;
    private final Sink sink;
    private static boolean initialized;
    private NTgCalls engine;
    private int callId;
    private long userId;
    private long sequence;
    private String pending;
    private final HashSet<String> cancelledCreates = new HashSet<>();
    private boolean started;
    private boolean incoming;
    private boolean accepted;
    private boolean consentToAnswer;
    private boolean paused;
    private long connectedAt;
    private AlertDialog dialog;
    private final ArrayList<byte[]> signals = new ArrayList<>();

    public Calls(Activity activity, Sink sink) {
        this.activity = activity;
        this.sink = sink;
    }

    public boolean prepare() {
        if (initialized) return true;
        // The native device enumerator looks this up even for audio-only calls.
        // Its bundled WebRTC jar uses newer class files than javac 17. R8 keeps
        // this public API by name via the AAR's consumer rules.
        try {
            Class.forName("org.webrtc.ContextUtils").getMethod("initialize",android.content.Context.class)
                    .invoke(null, activity.getApplicationContext());
            initialized = true;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            sink.error(Texts.get(R.string.ui_couldnt_start_webrtc));
        }
        return initialized;
    }
    static boolean ringing(){return incomingId!=0 && SystemClock.elapsedRealtime()<incomingDeadline;}
    public static boolean available() { return true; }
    public boolean active() { return engine != null; }
    Class<? extends Activity> activityClass() { return activity.getClass(); }
    void serviceFailed() { fail(); }
    public void background(boolean paused) {
        this.paused = paused;
        if (paused) {
            if (dialog != null) { dialog.dismiss(); dialog = null; }
            // Hiding the app must not reject an incoming call on the user's other devices.
            if (incoming && !accepted && engine != null) {
                try {
                    backgroundUpdate(activity, object("@type", "updateCall", "call", object(
                            "id", callId, "user_id", userId, "is_outgoing", false,
                            "state", object("@type", "callStatePending"))));
                } catch (JSONException ignored) { }
                release();
            }
        } else if (engine != null && dialog == null) {
            show(Texts.get(R.string.ui_voice_call), connectedAt != 0 ? Texts.get(R.string.ui_call_in_progress) : Texts.get(R.string.ui_connecting));
        }
    }
    private static JSONObject object(Object... fields) throws JSONException {
        JSONObject o = new JSONObject();
        for (int i = 0; i < fields.length; i += 2) o.put((String) fields[i], fields[i + 1]);
        return o;
    }
    private void send(JSONObject o) throws JSONException {
        o.put("@extra", "rustics-call-" + (++sequence));
        sink.send(o);
    }
    private JSONObject protocol() throws JSONException {
        Protocol p = NTgCalls.getProtocol();
        return object("@type", "callProtocol", "udp_p2p", p.udp_p2p,
                "udp_reflector", p.udp_reflector, "min_layer", p.min_layer,
                "max_layer", p.max_layer, "library_versions", new JSONArray(p.library_versions));
    }
    private void init(long id) {
        engine = new NTgCalls();
        final NTgCalls current = engine;
        engine.onSignalingData((ignored, data) -> activity.runOnUiThread(() -> {
            if (engine != current || callId == 0) return;
            try {
                send(object("@type", "sendCallSignalingData", "call_id", callId,
                        "data", Base64.encodeToString(data, Base64.NO_WRAP)));
            } catch (Exception e) { fail(); }
        }));
        engine.onConnectionChange((ignored, state) -> activity.runOnUiThread(() -> {
            if (engine != current) return;
            if (state.state == ConnectionState.CONNECTED) {
                if (connectedAt == 0) connectedAt = android.os.SystemClock.elapsedRealtime();
                if (dialog != null) dialog.setMessage(Texts.get(R.string.ui_call_in_progress));
            } else if (state.state != ConnectionState.CONNECTING) fail();
        }));
        userId = id;
    }
    public void dial(long id) {
        if (paused || engine != null || id <= 0 || !prepare()) return;
        try {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException();
            CallService.start(this, activity.getApplicationContext());
            init(id);
            incoming = false;
            JSONObject o = object("@type", "createCall", "user_id", id,
                    "protocol", protocol(), "is_video", false);
            pending = "rustics-call-" + (++sequence);
            o.put("@extra", pending);
            sink.send(o);
            show(Texts.get(R.string.ui_call), Texts.get(R.string.ui_waiting_for_response));
        } catch (Exception | LinkageError e) { fail(); }
    }
    private void show(String title, String message) {
        if (paused || activity.isFinishing() || activity.isDestroyed()) return;
        if (dialog != null) dialog.dismiss();
        dialog = new AlertDialog.Builder(activity).setTitle(title).setMessage(message)
                .setNegativeButton(Texts.get(R.string.ui_end), (d, w) -> stop())
                .setOnCancelListener(d -> stop()).show();
    }
    public void update(JSONObject update) {
        if (update == null) return;
        try {
            String type = update.optString("@type");
            String extra = update.optString("@extra");
            if (cancelledCreates.remove(extra)) {
                if ("callId".equals(type)) discard(update.optInt("id"));
                return;
            }
            if (paused && engine == null) { backgroundUpdate(activity, update); return; }
            if ("updateCall".equals(type)) {
                JSONObject current = update.optJSONObject("call");
                JSONObject state = current == null ? null : current.optJSONObject("state");
                if (current != null && state != null && current.optInt("id") == incomingId
                        && !"callStatePending".equals(state.optString("@type"))) clearIncoming(activity);
            }
            if (!prepare()) return;
            if (extra.startsWith("rustics-call-") && "error".equals(type)
                    && engine != null && !extra.equals(pending)) {
                fail();
                return;
            }
            if (pending != null && pending.equals(extra)) {
                pending = null;
                if ("error".equals(type)) { fail(); return; }
                if ("callId".equals(type)) callId = update.optInt("id");
                return;
            }
            if ("updateNewCallSignalingData".equals(type)) {
                if (engine == null || update.optInt("call_id") != callId) return;
                byte[] data = Base64.decode(update.getString("data"), Base64.DEFAULT);
                if (started) engine.sendSignalingData(userId, data);
                else if (signals.size() < 128) signals.add(data);
                else fail();
                return;
            }
            if (!"updateCall".equals(type)) return;
            JSONObject call = update.getJSONObject("call");
            int id = call.getInt("id");
            long uid = call.getLong("user_id");
            boolean out = call.optBoolean("is_outgoing");
            JSONObject state = call.getJSONObject("state");
            String st = state.optString("@type");
            if (!paused && engine == null && !out && "callStatePending".equals(st)) {
                init(uid);
                callId = id;
                incoming = true;
                String caller = update.optString("caller", "ID " + uid);
                dialog = new AlertDialog.Builder(activity).setTitle(caller)
                        .setMessage(Texts.get(R.string.ui_accept_voice_call))
                        .setPositiveButton(Texts.get(R.string.ui_accept), (d, w) -> {
                            consentToAnswer = true;
                            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                                    == PackageManager.PERMISSION_GRANTED) permission(true);
                            else activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 94);
                        }).setNegativeButton(Texts.get(R.string.ui_decline), (d, w) -> stop())
                        .setOnCancelListener(d -> stop()).show();
                return;
            }
            if (engine == null || uid != userId || (callId != 0 && id != callId)) return;
            callId = id;
            if ("callStateDiscarded".equals(st) || "callStateHangingUp".equals(st)) {
                release(); return;
            }
            if ("callStateError".equals(st)) { fail(); return; }
            if ("callStateReady".equals(st) && !started && (!incoming || accepted)) startMedia(state);
        } catch (Exception | LinkageError e) { fail(); }
    }
    public void permission(boolean granted) {
        if (!incoming || !consentToAnswer || engine == null || callId == 0) return;
        consentToAnswer = false;
        if (paused) { stop(); return; }
        if (!granted) { stop(); sink.error(Texts.get(R.string.ui_microphone_permission_not_granted)); return; }
        try {
            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException();
            CallService.start(this, activity.getApplicationContext());
            accepted = true;
            send(object("@type", "acceptCall", "call_id", callId, "protocol", protocol()));
            show(Texts.get(R.string.ui_call), Texts.get(R.string.ui_connecting_2));
        } catch (Exception | LinkageError e) { fail(); }
    }
    private void startMedia(JSONObject state) throws Exception {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException();
        engine.createP2pCall(userId);
        engine.skipExchange(userId, Base64.decode(state.getString("encryption_key"), Base64.DEFAULT), !incoming);
        JSONArray array = state.getJSONArray("servers");
        List<RTCServer> servers = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject s = array.getJSONObject(i), t = s.getJSONObject("type");
            String kind = t.optString("@type");
            boolean web = "callServerTypeWebrtc".equals(kind);
            if (!web && !"callServerTypeTelegramReflector".equals(kind)) continue;
            String tag = t.optString("peer_tag");
            servers.add(new RTCServer(s.getLong("id"), s.optString("ip_address"),
                    s.optString("ipv6_address"), s.getInt("port"),
                    web ? t.optString("username") : null, web ? t.optString("password") : null,
                    web ? t.optBoolean("supports_turn") : true, web && t.optBoolean("supports_stun"),
                    !web && t.optBoolean("is_tcp"), tag.isEmpty() ? null : Base64.decode(tag, Base64.DEFAULT)));
        }
        JSONArray versions = state.getJSONObject("protocol").getJSONArray("library_versions");
        List<String> libs = new ArrayList<>();
        for (int i = 0; i < versions.length(); i++) libs.add(versions.getString(i));
        MediaDevices devices = NTgCalls.getMediaDevices();
        AudioDescription mic = new AudioDescription(MediaSource.DEVICE, 48000, 2, devices.microphone.get(0).metadata, true);
        AudioDescription speaker = new AudioDescription(MediaSource.DEVICE, 48000, 2, devices.speaker.get(0).metadata, true);
        engine.setStreamSources(userId, StreamMode.CAPTURE, new MediaDescription(mic, null, null, null));
        engine.setStreamSources(userId, StreamMode.PLAYBACK, new MediaDescription(speaker, null, null, null));
        engine.connectP2p(userId, servers, libs, state.optBoolean("allow_p2p"), state.optString("custom_parameters", null));
        started = true;
        for (byte[] signal : signals) engine.sendSignalingData(userId, signal);
        signals.clear();
        show(Texts.get(R.string.ui_voice_call), Texts.get(R.string.ui_connecting));
    }
    private void fail() {
        stop();
        sink.error(Texts.get(R.string.ui_couldnt_establish_voice_call));
    }
    private void release() {
        CallService.finish(this, activity.getApplicationContext());
        NTgCalls old = engine;
        long id = userId;
        engine = null;
        callId = 0;
        userId = 0;
        pending = null;
        started = false;
        accepted = false;
        consentToAnswer = false;
        incoming = false;
        connectedAt = 0;
        signals.clear();
        if (dialog != null) { dialog.dismiss(); dialog = null; }
        if (old != null && id != 0) {
            try { old.stop(id); } catch (Exception | LinkageError ignored) {}
        }
    }
    public void stop() {
        int id = callId;
        int seconds = connectedAt == 0 ? 0 : (int)((android.os.SystemClock.elapsedRealtime()-connectedAt)/1000);
        if (pending != null && id == 0) cancelledCreates.add(pending);
        release();
        discard(id,seconds);
    }
    private void discard(int id) {
        discard(id,0);
    }
    private void discard(int id,int seconds) {
        if (id != 0) {
            try {
                sink.send(object("@type", "discardCall", "call_id", id, "is_disconnected", false,
                        "invite_link", "", "duration", seconds, "is_video", false, "connection_id", "0"));
            } catch (Exception ignored) {}
        }
    }
}
