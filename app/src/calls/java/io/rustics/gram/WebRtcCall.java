package io.rustics.gram;

import android.content.Context;
import android.util.Base64;
import io.github.pytgcalls.ConnectionState;
import io.github.pytgcalls.NTgCalls;
import io.github.pytgcalls.media.*;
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
        engine.onConnectionChange((ignored,state)->{
            if(state.state==ConnectionState.CONNECTED)events.connected();
            else if(state.state!=ConnectionState.CONNECTING)events.failed();
        });
    }

    @Override public void start(JSONObject state,boolean outgoing) throws Exception {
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
        audio(true);
        engine.connectP2p(userId, servers, libs, state.optBoolean("allow_p2p"), state.optString("custom_parameters", null));
    }

    @Override public void audio(boolean enabled) {
        if(!enabled){
            // NTgCalls pause() only disables readers. Remove both the capture
            // and playback device while another app has audio focus.
            engine.setStreamSources(userId, StreamMode.CAPTURE, new MediaDescription());
            engine.setStreamSources(userId, StreamMode.PLAYBACK, new MediaDescription());
            return;
        }
        MediaDevices devices = NTgCalls.getMediaDevices();
        AudioDescription mic = new AudioDescription(MediaSource.DEVICE,48000,2,devices.microphone.get(0).metadata,true);
        AudioDescription speaker = new AudioDescription(MediaSource.DEVICE,48000,2,devices.speaker.get(0).metadata,true);
        engine.setStreamSources(userId,StreamMode.CAPTURE,new MediaDescription(mic,null,null,null));
        // NTgCalls maps the remote participant's microphone to the local playback writer.
        engine.setStreamSources(userId,StreamMode.PLAYBACK,new MediaDescription(speaker,null,null,null));
    }

    @Override public void signal(byte[] data){engine.sendSignalingData(userId,data);}

    @Override public void stop(){
        NTgCalls old=engine;
        engine=null;
        if(old!=null){
            try{old.stop(userId);}catch(Exception | LinkageError ignored){}
        }
        userId=0;
    }
}
