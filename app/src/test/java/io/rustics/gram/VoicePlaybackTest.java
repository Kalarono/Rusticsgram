package io.rustics.gram;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.media.MediaPlayer;
import android.view.View;
import android.view.ViewGroup;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import javax.crypto.spec.SecretKeySpec;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class VoicePlaybackTest {
    private ActivityController<Host> host;
    private Player player;
    private MediaPlayer audio;

    public static class Host extends ScreenTest.OfflineActivity {
        boolean busy;
        @Override public boolean audioBusy(){return busy || super.audioBusy();}
    }

    public static class Player extends MusicService {
        final ArrayList<JSONObject> commands=new ArrayList<>();
        @Override void send(JSONObject command){commands.add(command);}
        @Override VoicePlaybackPositions createVoicePositions(int slot){
            try{
                return new VoicePlaybackPositions(this,slot,new Vault(this,
                    getSharedPreferences("private",MODE_PRIVATE),new SecretKeySpec(new byte[32],"AES")));
            }catch(RuntimeException error){throw error;}
        }
    }

    @Before public void setup(){
        MusicService.stopAll();
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        host=Robolectric.buildActivity(Host.class).setup();
        host.get().onEvent(obj("event","history","chat",obj("id",77,"title","Чат","write",true),
            "generation",3,"items",new JSONArray().put(obj("id",8,"text","Голосовое",
                "media",obj("kind","voice","file",42)))));
    }

    private void start(long owner){
        start(owner,false);
    }

    private void start(long owner,boolean next){
        JSONArray tracks=new JSONArray().put(obj("id",8,"kind","voice","title",""));
        if(next)tracks.put(obj("id",9,"kind","voice","title",""));
        JSONObject queue=obj("event","musicQueue","chat",77,"generation",3,"session",2,
            "mode","voice","owner",owner,"index",0,"tracks",tracks);
        host.get().onEvent(queue);
        Intent intent=Shadow.<ShadowActivity>extract(host.get()).getNextStartedService();
        assertNotNull(intent);
        player=Robolectric.buildService(Player.class).create().get();
        player.onStartCommand(intent,0,1);
    }

    @After public void finish(){
        if(player!=null)player.onDestroy();
        MusicService.stopAll();
        ShadowMediaPlayer.setCreateListener(null);
        ShadowMediaPlayer.resetStaticState();
        host.pause().stop().destroy();
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
    }

    @Test public void voiceQueueHasALocalizedVoiceTitle(){
        start(100);
        Notification notification=player.getSystemService(NotificationManager.class)
            .getActiveNotifications()[0].getNotification();
        assertEquals("Голосовое сообщение",notification.extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    private void ready() throws Exception {
        ready(1);
    }

    private void ready(int token) throws Exception {
        File file=new File(host.get().getCacheDir(),"voice-test.ogg");
        try(FileOutputStream stream=new FileOutputStream(file)){stream.write(1);}
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.getAbsolutePath()),
            new ShadowMediaPlayer.MediaInfo(60000,0));
        ShadowMediaPlayer.setCreateListener((mp,shadow)->audio=mp);
        MusicService.event(obj("event","musicFile","session",2,"token",token,
            "path",file.getAbsolutePath()),host.get().client.epoch());
        ShadowLooper.idleMainLooper();
    }

    @Test public void positionReturnsForTheSameProfileAndIsolatedFromOtherProfiles() throws Exception {
        start(100);
        ready();
        player.seek(12345);
        ShadowLooper.idleMainLooper();
        player.stop();
        start(200);
        ready();
        assertEquals(0,player.position());
        player.stop();
        start(100);
        ready();
        assertEquals(12345,player.position());
    }

    private View described(View view,String description){
        if(view.getContentDescription()!=null && view.getContentDescription().toString().startsWith(description))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=described(group.getChildAt(i),description);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void voiceSpeedIsAvailableInThePlayerAndRestoredForTheProfile() throws Exception {
        start(100);
        ready();
        View root=host.get().findViewById(android.R.id.content);
        described(root,"Очередь воспроизведения").performClick();
        ShadowLooper.idleMainLooper();
        View sheet=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        View speed=described(sheet,"Скорость воспроизведения");
        assertNotNull(speed);
        speed.performClick();
        assertEquals(1.5f,player.speed(),0.01f);
        player.stop();
        start(200);
        assertEquals(1f,player.speed(),0.01f);
        player.stop();
        start(100);
        assertEquals(1.5f,player.speed(),0.01f);
    }

    @org.robolectric.annotation.Implements(MediaPlayer.class)
    public static class SpeedPlayer extends ShadowMediaPlayer {
        private android.media.PlaybackParams params;
        @org.robolectric.annotation.Implementation
        protected void setPlaybackParams(android.media.PlaybackParams value){params=value;}
        @org.robolectric.annotation.Implementation
        protected android.media.PlaybackParams getPlaybackParams(){return params;}
    }

    @Test @Config(shadows=SpeedPlayer.class)
    public void returningToNormalSpeedWhilePausedAppliesItToThePlayerOnResume() throws Exception {
        start(100);
        ready();
        player.cycleSpeed();
        assertEquals(1.5f,audio.getPlaybackParams().getSpeed(),0.01f);
        player.play(false);
        for(int i=0;i<3;i++)player.cycleSpeed();
        assertEquals(1f,player.speed(),0.01f);
        assertFalse(audio.isPlaying());
        player.play(true);
        assertTrue(audio.isPlaying());
        assertEquals(1f,audio.getPlaybackParams().getSpeed(),0.01f);
    }

    @Test public void voiceCanJumpAndContinuesToTheNextMessage() throws Exception {
        start(100,true);
        ready();
        described(host.get().findViewById(android.R.id.content),"Очередь воспроизведения").performClick();
        ShadowLooper.idleMainLooper();
        View sheet=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        described(sheet,"Вперёд на 10 секунд").performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(10000,player.position(),250);
        described(sheet,"Назад на 10 секунд").performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,player.position(),250);
        Shadow.<ShadowMediaPlayer>extract(audio).invokeCompletionListener();
        JSONObject load=player.commands.get(player.commands.size()-1);
        assertEquals("musicLoad",load.optString("cmd"));
        assertEquals(9,load.optLong("id"));
        ready(2);
        Shadow.<ShadowMediaPlayer>extract(audio).invokeCompletionListener();
        assertNull(MusicService.current());
    }

    @Test public void logoutStopsPlaybackAndRemovesTheSealedProfile() throws Exception {
        start(987654321);
        ready();
        player.seek(12345);
        ShadowLooper.idleMainLooper();
        int slot=host.get().client.slot();
        assertSame(host.get().client,Native.get(player));
        assertEquals(slot,Native.get(player).slot());
        String key="sealed."+slot;
        String record=host.get().getSharedPreferences("voice_playback",0).getString(key,null);
        assertNotNull(record);
        assertFalse(record.contains("987654321"));
        assertFalse(record.contains("positions"));
        host.get().client.change(slot,true);
        assertNull(MusicService.current());
        assertNull(host.get().getSharedPreferences("voice_playback",0).getString(key,null));
        player.onDestroy();
        assertNull(host.get().getSharedPreferences("voice_playback",0).getString(key,null));
    }

    @Test public void voiceDoesNotPlayDuringACallAndPausesWhenOtherAudioStarts() throws Exception {
        host.get().busy=true;
        start(100);
        ready();
        assertFalse(audio.isPlaying());
        assertFalse(player.wantsPlay());
        host.get().busy=false;
        player.play(true);
        assertTrue(audio.isPlaying());
        host.get().busy=true;
        MusicService.pauseForOtherAudio();
        assertFalse(audio.isPlaying());
    }
}
