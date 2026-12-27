package io.rustics.gram;

import android.app.Service;
import android.content.Intent;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import static io.rustics.gram.Native.obj;

/** The queue stays in memory. An intent can never supply media or a file path. */
public class MusicService extends Service {
    private static JSONObject pending;
    private static int pendingEpoch;
    private static MusicService active;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ArrayList<JSONObject> tracks=new ArrayList<>();
    private Native client;
    private MusicSession controls;
    private MusicFocus focus;
    private MediaPlayer audio;
    private String caption="";
    private int duration;
    private int epoch,index;
    private long session,token;
    private boolean loading,wantsPlay,shown;
    private boolean voice,completed,resumeSeek;
    private float speed=1f,appliedSpeed=1f;
    private long owner,chat,loadedMessage;
    private VoicePlaybackPositions voicePositions;
    private final Runnable rememberVoice=new Runnable(){
        @Override public void run(){
            if(active!=MusicService.this || !voice || !wantsPlay || loading)return;
            saveVoicePosition();
            main.postDelayed(this,5000);
        }
    };
    private final Runnable timeout=this::stop;

    static MusicService current(){return active;}
    static void refreshLanguage(){
        if(active==null || active.controls==null)return;
        try{
            active.controls.queue(active.tracks);
            active.publish();
        }catch(RuntimeException unavailable){
            // The next playback update will retry with the current language.
        }
    }
    static void pauseForOtherAudio(){if(active!=null)active.play(false);}
    static void stopAll(){
        pending=null;
        if(active!=null)active.stop();
    }

    static void event(JSONObject event,int epoch){
        long session=event.optLong("session");
        String type=event.optString("event");
        if(pending!=null && pendingEpoch==epoch && pending.optLong("session")==session){
            // TDLib can invalidate a queue before Android creates the service.
            if("musicStopped".equals(type))pending=null;
            else if("musicRemoved".equals(type)){
                JSONArray tracks=pending.optJSONArray("tracks");
                int index=pending.optInt("index");
                for(int i=tracks.length()-1;i>=0;i--){
                    if(removed(event,tracks.optJSONObject(i))){
                        tracks.remove(i);
                        if(i<index)index--;
                    }
                }
                try{pending.put("index",index);}catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
            }
            return;
        }
        MusicService player=active;
        if(player==null || player.epoch!=epoch || player.session!=session)return;
        if("musicStopped".equals(type))player.stop();
        else if("musicRemoved".equals(type))player.prune(event);
        else if(event.optLong("token")==player.token){
            if("musicCaption".equals(type)){
                player.caption=event.optString("caption");
                player.client.playerChanged();
            }else if(player.loading && player.audio==null)player.prepare(event);
        }
    }

    private static boolean removed(JSONObject event,JSONObject track){
        JSONArray ids=event.optJSONArray("ids");
        for(int i=0;i<ids.length();i++)if(ids.optLong(i)==track.optLong("id"))return true;
        return false;
    }

    private void prune(JSONObject event){
        for(int i=tracks.size()-1;i>=0;i--){
            if(!removed(event,track(i)))continue;
            if(i==index){stop();return;}
            tracks.remove(i);
            if(i<index)index--;
        }
        controls.queue(tracks);
        publish();
    }

    static void start(MainActivity host,JSONObject event){
        if(active!=null){
            active.begin(event);
            return;
        }
        pending=event;
        pendingEpoch=host.client.epoch();
        long session=event.optLong("session");
        Intent intent=new Intent(host,MusicService.class).setAction("start")
                .putExtra("session",session).putExtra("epoch",pendingEpoch);
        try{
            if(Build.VERSION.SDK_INT>=26)host.startForegroundService(intent);
            else host.startService(intent);
        }catch(RuntimeException denied){
            pending=null;
            host.cmd("musicStop","session",session);
            host.notice(Texts.get(R.string.ui_couldnt_start_player));
        }
    }

    @Override public IBinder onBind(Intent intent){return null;}

    @Override public void onCreate(){
        super.onCreate();
        client=Native.get(this);
    }

    VoicePlaybackPositions createVoicePositions(int slot){return new VoicePlaybackPositions(this,slot);}

    @Override public int onStartCommand(Intent intent,int flags,int startId){
        long id=intent==null ? 0 : intent.getLongExtra("session",0);
        String action=intent==null ? "" : intent.getAction();
        if("start".equals(action) && pending!=null && pending.optLong("session")==id
                && pendingEpoch==client.epoch() && intent.getIntExtra("epoch",-1)==pendingEpoch){
            JSONObject queue=pending;
            pending=null;
            begin(queue);
        }else if(active==this && id==session && epoch==client.epoch()
                && intent.getIntExtra("epoch",-1)==epoch && intent.getLongExtra("token",-1)==token){
            if("previous".equals(action))select(index-1);
            if("next".equals(action))select(index+1);
            if("toggle".equals(action))play(!wantsPlay);
            if("stop".equals(action))stop();
        }else if(active==null && pending==null)stopSelf(startId);
        return START_NOT_STICKY;
    }

    void send(JSONObject command){client.submit(command);}

    Intent command(String action){
        return new Intent(this,MusicService.class).setAction(action)
                .putExtra("session",session).putExtra("token",token).putExtra("epoch",epoch);
    }

    private void begin(JSONObject queue){
        releaseAudio();
        if(controls!=null){controls.close();controls=null;}
        epoch=client.epoch();
        session=queue.optLong("session");
        voice="voice".equals(queue.optString("mode"));
        owner=queue.optLong("owner");
        chat=queue.optLong("chat");
        if(voice && voicePositions==null)voicePositions=createVoicePositions(client.slot());
        speed=voice?voicePositions.speed(owner):1f;
        token=0;
        tracks.clear();
        JSONArray items=queue.optJSONArray("tracks");
        for(int i=0;i<items.length();i++)tracks.add(items.optJSONObject(i));
        active=this;
        try{
            if(focus==null)focus=new MusicFocus(this);
            controls=new MusicSession(this);
            controls.queue(tracks);
            select(queue.optInt("index"));
        }catch(RuntimeException denied){
            client.notice(Texts.get(R.string.ui_couldnt_start_player));
            stop();
        }
    }

    int index(){return index;}
    int size(){return tracks.size();}
    JSONObject track(int i){return tracks.get(i);}
    static String title(JSONObject track){
        if("voice".equals(track.optString("kind")))return Texts.get(R.string.voice_playback_title);
        String title=track.optString("title");
        return title.isEmpty()?Texts.get(R.string.ui_audio):title;
    }
    boolean wantsPlay(){return wantsPlay;}
    boolean voice(){return voice;}
    float speed(){return speed;}
    void cycleSpeed(){
        if(active!=this || !voice)return;
        float next=speed==1f?1.5f:speed==1.5f?2f:speed==2f?0.5f:1f;
        if(audio!=null && !loading && wantsPlay && !applySpeed(next))return;
        speed=next;
        voicePositions.speed(owner,speed);
        publish();
    }
    private boolean applySpeed(float value){
        try{
            audio.setPlaybackParams(new PlaybackParams().setSpeed(value));
            appliedSpeed=value;
            return true;
        }catch(RuntimeException unavailable){
            client.notice(Texts.get(R.string.voice_playback_speed_unavailable));
            return false;
        }
    }
    boolean loading(){return loading;}
    String caption(){return caption;}
    int duration(){return duration;}
    int position(){
        if(audio==null || loading)return 0;
        try{return audio.getCurrentPosition();}
        catch(IllegalStateException unavailable){return 0;}
    }
    void seek(long position){
        if(audio==null || loading || duration<=0)return;
        try{audio.seekTo((int)Math.max(0,Math.min(position,duration)));}
        catch(IllegalStateException error){fail();}
    }

    void select(int i){
        if(active!=this || i<0 || i>=tracks.size())return;
        releaseAudio();
        index=i;
        loadedMessage=track(i).optLong("id");
        completed=false;
        loading=wantsPlay=true;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout,120000);
        token++;
        publish();
        send(obj("cmd","musicLoad","session",session,"token",token,"id",track(i).optLong("id")));
    }

    private void prepare(JSONObject event){
        File file=new File(event.optString("path"));
        try{
            if(!file.isFile() || file.length()==0 || file.length()>64L*1024*1024){fail();return;}
            caption=event.optString("caption");
            audio=new MediaPlayer();
            appliedSpeed=1f;
            audio.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK);
            audio.setAudioAttributes(focus.attributes);
            audio.setOnPreparedListener(mp->{
                if(mp!=audio)return;
                duration=mp.getDuration();
                if(voice){
                    int saved=voicePositions.get(owner,chat,loadedMessage);
                    if(saved>0 && saved<duration){
                        resumeSeek=true;
                        try{mp.seekTo(saved);}catch(RuntimeException error){fail();}
                        return;
                    }
                }
                loading=false;
                play(wantsPlay);
            });
            audio.setOnCompletionListener(mp->{
                if(mp!=audio)return;
                if(voice){
                    completed=true;
                    voicePositions.save(owner,chat,loadedMessage,0);
                }
                if(index+1<tracks.size())select(index+1);
                else stop();
            });
            audio.setOnSeekCompleteListener(mp->{
                if(mp!=audio)return;
                if(resumeSeek){
                    resumeSeek=false;
                    loading=false;
                    play(wantsPlay);
                }else{saveVoicePosition();publish();}
            });
            audio.setOnErrorListener((mp,what,extra)->{if(mp==audio)fail();return true;});
            audio.setDataSource(file.getAbsolutePath());
            audio.prepareAsync();
        }catch(IOException|RuntimeException error){fail();}
    }

    private void fail(){
        client.notice(Texts.get(R.string.ui_couldnt_play_the_track));
        stop();
    }

    private void releaseAudio(){
        main.removeCallbacks(rememberVoice);
        saveVoicePosition();
        if(focus!=null)focus.release();
        if(audio!=null){
            MediaPlayer old=audio;
            audio=null;
            old.release();
        }
        duration=0;
        shown=false;
        caption="";
        loadedMessage=0;
        resumeSeek=false;
    }

    private void saveVoicePosition(){
        if(!voice || completed || audio==null || loading || duration<=0)return;
        int position=position();
        voicePositions.save(owner,chat,loadedMessage,position>=duration-1000 ? 0 : position);
    }

    void play(boolean play){
        if(active!=this)return;
        if(!play)focus.release();
        playback(play);
    }

    void pauseForFocus(){
        if(active==this)playback(false);
    }

    private void playback(boolean play){
        wantsPlay=play;
        if(!loading){
            main.removeCallbacks(timeout);
            try{
                if(play && (client.audioBusy() || !focus.acquire())){
                    wantsPlay=false;
                    client.notice(Texts.get(R.string.ui_audio_is_busy_tap_continue_later));
                }
                if(wantsPlay){
                    audio.start();
                    if(voice && speed!=appliedSpeed && !applySpeed(speed)){
                        speed=appliedSpeed;
                        voicePositions.speed(owner,speed);
                    }
                    if(voice){
                        main.removeCallbacks(rememberVoice);
                        main.postDelayed(rememberVoice,5000);
                    }
                    if(!shown){
                        shown=true;
                        send(obj("cmd","musicShown","session",session,"token",token));
                    }
                }else{
                    main.removeCallbacks(rememberVoice);
                    if(audio.isPlaying())audio.pause();
                    saveVoicePosition();
                    main.postDelayed(timeout,600000);
                }
            }catch(RuntimeException error){fail();return;}
        }
        publish();
    }

    private void publish(){
        controls.publish(!wantsPlay ? PlaybackState.STATE_PAUSED :
                loading ? PlaybackState.STATE_BUFFERING : PlaybackState.STATE_PLAYING);
        client.playerChanged();
    }

    void stop(){
        if(active!=this)return;
        active=null;
        main.removeCallbacks(timeout);
        releaseAudio();
        if(focus!=null){focus.close();focus=null;}
        if(controls!=null)controls.close();
        tracks.clear();
        send(obj("cmd","musicStop","session",session));
        stopForeground(true);
        stopSelf();
        client.playerChanged();
    }

    @Override public void onDestroy(){
        stop();
        super.onDestroy();
    }
}
