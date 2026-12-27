package io.rustics.gram;

import android.content.Context;
import android.util.Base64;
import io.github.pytgcalls.ConnectionState;
import io.github.pytgcalls.NTgCalls;
import io.github.pytgcalls.media.*;
import io.github.pytgcalls.models.Codec;
import io.github.pytgcalls.models.Frame;
import io.github.pytgcalls.models.FrameData;
import io.github.pytgcalls.p2p.Protocol;
import io.github.pytgcalls.p2p.RTCServer;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

final class WebRtcCall implements CallMedia {
    private static volatile boolean initialized;
    private NTgCalls engine;
    private long userId;
    private AudioDescription microphone,speaker;
    private boolean playbackVideo;

    @Override public void prepare(Context app) throws ReflectiveOperationException {
        if(initialized)return;
        // The bundled WebRTC jar uses newer class files than javac 17. R8 keeps
        // this public API by name via the AAR's consumer rules.
        Class.forName("org.webrtc.ContextUtils").getMethod("initialize",Context.class)
                .invoke(null,app.getApplicationContext());
        initialized=true;
    }

    @Override public JSONObject protocol() {
        Protocol p=NTgCalls.getProtocol();
        return obj("@type","callProtocol","udp_p2p",p.udp_p2p,"udp_reflector",p.udp_reflector,
                "min_layer",p.min_layer,"max_layer",p.max_layer,
                "library_versions",new JSONArray(p.library_versions));
    }

    @Override public void open(long user,Events events) {
        userId=user;
        engine=new NTgCalls();
        engine.onSignalingData((ignored,data)->events.signaling(data));
        engine.onFrames((id,mode,device,frames)->{
            if(id!=user || (mode!=StreamMode.PLAYBACK && mode!=StreamMode.CAPTURE)
                    || device!=StreamDevice.CAMERA || frames==null)return;
            // JNI copies the I420 planes into a Java-owned array. Keep only the newest frame.
            for(int i=frames.size()-1;i>=0;i--){
                Frame frame=frames.get(i);
                FrameData info=frame==null?null:frame.frame_data;
                if(info==null || info.codec!=Codec.I420 || info.rotation==null)continue;
                int rotation;
                switch(info.rotation){
                    case VIDEO_ROTATION_90:rotation=90;break;
                    case VIDEO_ROTATION_180:rotation=180;break;
                    case VIDEO_ROTATION_270:rotation=270;break;
                    default:rotation=0;
                }
                if(mode==StreamMode.CAPTURE)events.captured(frame.data,info.width,info.height,rotation,
                        info.absolute_capture_timestamp_ms);
                else events.frame(frame.data,info.width,info.height,rotation);
                return;
            }
        });
        engine.onRemoteSourceChange((id,source)->{
            if(id==user && source!=null && source.device==StreamDevice.CAMERA)
                events.remoteCamera(source.state==StreamStatus.ACTIVE);
        });
        engine.onConnectionChange((ignored,state)->{
            if(state.state==ConnectionState.CONNECTED)events.connected();
            else if(state.state!=ConnectionState.CONNECTING)events.failed();
        });
    }

    @Override public void start(JSONObject state,boolean outgoing,boolean receiveVideo) throws Exception {
        engine.createP2pCall(userId);
        engine.skipExchange(userId, Base64.decode(state.getString("encryption_key"), Base64.DEFAULT), outgoing);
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
        playbackVideo=false;
        audio(true);
        if(receiveVideo){
            // Negotiate reception before connecting. The controller handles a failed
            // video writer separately from the already active voice channel.
            try{playback(true);}
            catch(Exception | LinkageError unavailable){playback(false);}
        }
        engine.connectP2p(userId, servers, libs, state.optBoolean("allow_p2p"), state.optString("custom_parameters", null));
    }

    @Override public void audio(boolean enabled) {
        if(!enabled){
            // NTgCalls pause() only disables readers. Remove both the capture
            // and playback device while another app has audio focus.
            engine.setStreamSources(userId, StreamMode.CAPTURE, new MediaDescription());
            engine.setStreamSources(userId, StreamMode.PLAYBACK, new MediaDescription());
            microphone=speaker=null;
            playbackVideo=false;
            return;
        }
        MediaDevices devices = NTgCalls.getMediaDevices();
        microphone=new AudioDescription(MediaSource.DEVICE,48000,2,devices.microphone.get(0).metadata,true);
        speaker=new AudioDescription(MediaSource.DEVICE,48000,2,devices.speaker.get(0).metadata,true);
        engine.setStreamSources(userId,StreamMode.CAPTURE,new MediaDescription(microphone,null,null,null));
        playback(playbackVideo);
    }

    private void playback(boolean receive){
        VideoDescription remote=receive?new VideoDescription(MediaSource.EXTERNAL,0,0,0,"",true,
                Format.I420,null,null,null,null):null;
        // NTgCalls maps the remote participant's microphone to the local playback writer.
        engine.setStreamSources(userId,StreamMode.PLAYBACK,new MediaDescription(speaker,null,remote,null));
        playbackVideo=receive;
    }

    @Override public void video(boolean receive,Lens lens)throws Exception{
        if(microphone==null || speaker==null){
            if(!receive && lens==Lens.OFF)return;
            throw new IllegalStateException("Audio is suspended");
        }
        // Each update replaces the complete source set for that direction.
        VideoDescription local=lens==Lens.OFF?null:camera(NTgCalls.getMediaDevices().camera,lens);
        engine.setStreamSources(userId,StreamMode.CAPTURE,new MediaDescription(microphone,null,local,null));
        if(receive!=playbackVideo)playback(receive);
    }

    private static VideoDescription camera(List<DeviceInfo> devices,Lens lens)throws Exception{
        for(DeviceInfo device:devices){
            if(device==null || device.metadata==null)continue;
            JSONObject data;
            try{data=new JSONObject(device.metadata);}catch(org.json.JSONException malformed){continue;}
            if(!(data.opt("is_front") instanceof Boolean) || data.optString("id").isEmpty()
                    || data.optBoolean("is_front")!=(lens==Lens.FRONT))continue;
            return new VideoDescription(MediaSource.DEVICE,640,480,24,device.metadata,true);
        }
        throw new IllegalStateException("Requested camera is unavailable");
    }

    @Override public void signal(byte[] data){engine.sendSignalingData(userId,data);}

    @Override public void stop(){
        NTgCalls old=engine;
        engine=null;
        microphone=speaker=null;
        playbackVideo=false;
        if(old!=null){
            try{old.stop(userId);}catch(Exception | LinkageError ignored){}
        }
        userId=0;
    }
}
