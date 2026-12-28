package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** One chat-bound call. All state except frame delivery belongs to the main looper. */
final class GroupSession implements GroupCallService.Owner, CallAudio.Listener, GroupMedia.Events {
    static class Platform {
        void foreground(Context app,GroupCallService.Owner owner,boolean mic,boolean share,Runnable ready){
            GroupCallService.apply(app,owner,mic,share,ready);
        }
        void finish(Context app,GroupCallService.Owner owner){GroupCallService.finish(app,owner);}
        void pick(Activity host,int code){
            MediaProjectionManager manager=host.getSystemService(MediaProjectionManager.class);
            host.startActivityForResult(manager.createScreenCaptureIntent(),code);
        }
        Runnable project(Context app,Intent consent,GroupProjection.Sink sink) throws Exception {
            return GroupProjection.start(app,consent,sink)::stop;
        }
    }

    enum Phase { CHECK, OFFER, JOIN, CONNECT, LIVE, CLOSED }
    private static final AtomicLong NEXT=new AtomicLong();
    private final long session=NEXT.incrementAndGet();
    private final long chat,generation;
    final long owner;
    final Context app;
    final GroupMedia media;
    final GroupCapture capture;
    final Platform platform;
    final Handler main=new Handler(Looper.getMainLooper());
    final LinkedHashMap<Long,JSONObject> people=new LinkedHashMap<>();
    private final GroupStream parts;
    private final Runnable done;
    private final Calls.Sink sink;
    private final Runnable timeout=()->fail(R.string.group_inactive);
    private final Runnable disconnect=()->fail(R.string.group_cut);
    private boolean resumed=true,service,created;
    private long callId;
    private volatile CallVideoView video;
    private GroupWindow window;
    MainActivity host;
    Phase phase=Phase.CHECK;
    CallAudio audio;
    String title,watchKind="";
    JSONObject offer;
    long watching;
    int count;
    boolean channel,stream,canVideo,all,paging,rtc,reconnecting;

    GroupSession(MainActivity host,long owner,long chat,long generation,String title,Calls.Sink sink,
                 GroupMedia media,Platform platform,Runnable done){
        this.host=host;
        this.owner=owner;
        this.chat=chat;
        this.generation=generation;
        this.title=title;
        this.sink=sink;
        this.media=media;
        this.platform=platform;
        this.done=done;
        app=host.getApplicationContext();
        capture=new GroupCapture(this);
        parts=new GroupStream(this);
    }

    void command(String operation,Object... args){
        Object[] pairs={"cmd","groupCall","op",operation,"session",session,"owner",owner,
                "chat",chat,"generation",generation};
        Object[] fields=java.util.Arrays.copyOf(pairs,pairs.length+args.length);
        System.arraycopy(args,0,fields,pairs.length,args.length);
        sink.group(obj(fields));
    }

    private boolean visible(){
        return resumed && host!=null && !host.isFinishing() && !host.isDestroyed()
                && !host.deviceLock.locked() && host.currentUser==owner;
    }
    private boolean sameRoom(){return visible() && host.groupCallScreen(owner,chat,generation);}
    boolean interactive(){return phase==Phase.LIVE && !reconnecting && visible() && audio!=null && audio.available();}
    boolean canPublish(){return interactive() && rtc && !stream && capture.canSpeak;}

    private void waitFor(Phase next){
        phase=next;
        main.removeCallbacks(timeout);
        if(next!=Phase.LIVE)main.postDelayed(timeout,next==Phase.OFFER?90000:30000);
    }

    void open(){
        if(!sameRoom()){hangUp();return;}
        waitFor(Phase.CHECK);
        command("prepare");
        refresh();
    }

    void join(JSONObject confirmed){
        if(phase!=Phase.OFFER || offer!=confirmed)return;
        if(!sameRoom()){hangUp();return;}
        waitFor(Phase.JOIN);
        refresh();
        try{
            MusicService.pauseForOtherAudio();
            VideoPicture.stopAll();
            audio=new CallAudio(app,this);
            if(!audio.start()){fail(R.string.group_cut);return;}
            service=true;
            platform.foreground(app,this,false,false,()->{
                if(phase!=Phase.JOIN || created)return;
                if(!sameRoom() || !audio.available()){hangUp();return;}
                try{
                    created=true;
                    String payload=media.create(app,chat,this);
                    command("join","token",confirmed.optLong("token"),"payload",payload);
                }catch(Exception | LinkageError failed){fail(R.string.ui_couldnt_start_webrtc);}
            });
        }catch(RuntimeException | LinkageError failed){fail(R.string.group_cut);}
    }

    private void info(JSONObject e){
        count=Math.max(0,e.optInt("count"));
        canVideo=!stream && e.optBoolean("canVideo");
        all=e.optBoolean("all");
        if(all)paging=false;
        // A new broadcast can fill the last slot. Capacity is not a stop signal.
        if(e.has("cameraActive") || !canVideo)capture.videoState(e.optBoolean("cameraActive"));
    }

    void event(JSONObject e){
        if(phase==Phase.CLOSED || e==null || !e.optString("event").equals("groupCall")
                || e.optLong("session")!=session || e.optLong("owner")!=owner
                || e.optLong("chat")!=chat || e.optLong("generation",-1)!=generation)return;
        String stage=e.optString("stage");
        if("closed".equals(stage) || "error".equals(stage)){
            if("error".equals(stage))notice(R.string.group_no_group);
            finish(false);
            return;
        }
        if(phase!=Phase.LIVE && !sameRoom()){hangUp();return;}
        if("offer".equals(stage) && phase==Phase.CHECK){
            if(e.optLong("token")<=0 || e.optString("title").trim().isEmpty()){fail(R.string.group_no_group);return;}
            offer=e;
            title=e.optString("title");
            channel=e.optBoolean("channel");
            stream=e.optBoolean("stream");
            callId=e.optLong("callId");
            info(e);
            waitFor(Phase.OFFER);
            refresh();
            return;
        }
        if(phase!=Phase.JOIN && phase!=Phase.CONNECT && phase!=Phase.LIVE)return;
        if(!created || e.optLong("callId")<=0 || (callId!=0 && e.optLong("callId")!=callId))return;
        if("participant".equals(stage)){
            participant(e);
            return;
        }
        if("joined".equals(stage) && phase==Phase.JOIN){
            if(stream!=e.optBoolean("stream")){fail(R.string.group_no_group);return;}
            callId=e.optLong("callId");
            info(e);
            paging=!all;
            waitFor(Phase.CONNECT);
            try{media.connect(e.getString("payload"),false);}
            catch(Exception | LinkageError failure){fail(R.string.group_cut);return;}
            refresh();
            return;
        }
        if(phase!=Phase.LIVE && phase!=Phase.CONNECT)return;
        switch(stage){
            case "info":
                if(stream!=e.optBoolean("stream")){fail(R.string.group_cut);return;}
                info(e);
                break;
            case "page":
                paging=false;
                if(!e.optBoolean("ok"))notice(R.string.group_load_failed);
                break;
            case "action":capture.receipt(e);break;
            case "clock":case "segment":parts.receive(e);return;
            default:return;
        }
        refresh();
    }

    @Override public void state(boolean presentation,GroupMedia.Link link){
        if(presentation){capture.screenState(link);return;}
        main.post(()->{
            if(phase!=Phase.CONNECT && phase!=Phase.LIVE)return;
            if(link==GroupMedia.Link.CLOSED){fail(R.string.group_cut);return;}
            if(link==GroupMedia.Link.CONNECTING){
                // NTgCalls times out the first connection only. Repeated losses must not extend our deadline.
                if(phase==Phase.LIVE && !reconnecting){
                    reconnecting=true;
                    main.postDelayed(disconnect,10000);
                    hide();
                    capture.interrupted();
                    refresh();
                }
                return;
            }
            if(reconnecting){
                main.removeCallbacks(disconnect);
                reconnecting=false;
                refresh();
                return;
            }
            if(phase!=Phase.CONNECT)return;
            if(!sameRoom()){hangUp();return;}
            try{
                rtc=media.rtc();
                waitFor(Phase.LIVE);
                updateSources();
                refresh();
            }catch(Exception | LinkageError failure){fail(R.string.group_cut);}
        });
    }

    @Override public void frame(byte[] data,int w,int h,int rotation,boolean screen,long ssrc){
        CallVideoView current=video;
        if(current!=null)current.offer(data,w,h,rotation);
    }
    @Override public void clock(){main.post(parts::clock);}
    @Override public void segment(long id,int part,long timestamp,int scale,int channel,String quality){
        main.post(()->parts.segment(id,part,timestamp,scale,channel,quality));
    }
    @Override public void participants(){main.post(this::updateSources);}

    private void updateSources(){
        if(phase!=Phase.LIVE || !rtc)return;
        JSONArray list=new JSONArray();
        for(JSONObject person:people.values()){
            if(!person.optBoolean("self") && person.optInt("source")!=0)
                list.put(obj("id",person.optLong("id"),"source",person.optInt("source")));
        }
        try{media.participants(list);}
        catch(Exception | LinkageError failure){fail(R.string.group_cut);}
    }

    private void participant(JSONObject person){
        long id=person.optLong("id");
        if(id==0 || person.optBoolean("self")!=(id==owner))return;
        if(person.optBoolean("removed"))people.remove(id);
        else if(id==owner || people.containsKey(id) || people.size()<100)people.put(id,person);
        else return;
        if(id==owner)capture.self(person);
        if(phase!=Phase.LIVE)return;
        if(watching==id){
            JSONObject info=people.containsKey(id)?person.optJSONObject(watchKind):null;
            if(info==null || info.optBoolean("is_paused"))unwatch();
            else select(id,watchKind,info);
        }
        main.removeCallbacks(sync);
        main.post(sync);
    }
    private final Runnable sync=()->{updateSources();refresh();};

    void loadMore(){
        if(!interactive() || paging || all || people.size()>=100)return;
        paging=true;
        command("participants");
        refresh();
    }

    void watch(JSONObject person,String kind){
        long id=person.optLong("id");
        if(!interactive() || !rtc || id==owner || people.get(id)!=person)return;
        JSONObject info=person.optJSONObject(kind);
        if(info==null || info.optBoolean("is_paused"))return;
        select(id,kind,info);
        refresh();
    }
    private void select(long id,String kind,JSONObject info){
        try{
            if(video!=null && (watching!=id || !watchKind.equals(kind)))video.clear();
            media.watch(id,info);
            watching=id;
            watchKind=kind;
        }catch(Exception | LinkageError failed){
            unwatch();
            notice(R.string.group_denied);
        }
    }
    void unwatch(){
        if(watching==0)return;
        watching=0;
        watchKind="";
        video=null;
        try{media.watch(0,null);}
        catch(Exception | LinkageError failed){fail(R.string.group_cut);return;}
        refresh();
    }

    void attach(Activity next){
        if(next==host || phase==Phase.CLOSED)return;
        if(host!=null)detach(host);
        if(next instanceof MainActivity){
            host=(MainActivity)next;
            capture.attach(host);
        }
    }
    void detach(Activity old){
        if(old!=host)return;
        foreground(old,false);
        host=null;
    }
    void foreground(Activity source,boolean active){
        if(source!=host || phase==Phase.CLOSED)return;
        resumed=active;
        if(!active){
            hide();
            if(phase!=Phase.LIVE){hangUp();return;}
            capture.pause();
            unwatch();
        }else if(visible()){
            capture.resume();
            refresh();
        }
    }
    boolean permission(Activity host,int code,boolean interrupted){
        return capture.permission(host,code,interrupted);
    }
    boolean result(Activity host,int code,int result,Intent data){
        return capture.result(host,code,result,data);
    }

    void refresh(){
        if(phase==Phase.CLOSED || !visible())return;
        if(window==null)window=new GroupWindow(this);
        video=window.refresh();
    }
    private void hide(){
        video=null;
        if(window!=null)window.close();
        window=null;
    }
    void notice(int label){if(phase!=Phase.CLOSED)sink.error(Texts.get(label));}
    void fail(int label){notice(label);hangUp();}
    @Override public void routesChanged(){refresh();}
    @Override public void lost(){fail(R.string.group_cut);}
    @Override public void focus(boolean available){if(!available)lost();}
    @Override public void serviceFailed(){fail(R.string.group_cut);}
    @Override public void stopPresentation(){if(phase==Phase.LIVE)capture.stopShare();}
    @Override public void hangUp(){finish(true);}
    private void finish(boolean leave){
        if(phase==Phase.CLOSED)return;
        phase=Phase.CLOSED;
        main.removeCallbacksAndMessages(null);
        hide();
        capture.close();
        parts.close();
        people.clear();
        try{if(created)media.stop();}catch(RuntimeException | LinkageError ignored){}
        if(audio!=null)audio.close();
        try{if(service)platform.finish(app,this);}catch(RuntimeException ignored){}
        if(leave)command("leave");
        host=null;
        done.run();
    }
}
