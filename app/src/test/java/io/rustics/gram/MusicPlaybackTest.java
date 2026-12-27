package io.rustics.gram;

import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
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
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowPendingIntent;
import org.robolectric.shadows.ShadowService;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class MusicPlaybackTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject mediaRequest;
        @Override void cmd(String command,Object... fields){
            if(command.equals("media"))mediaRequest=obj(fields);
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private Player player;
    private MediaPlayer audio;

    public static class Player extends MusicService {
        final ArrayList<JSONObject> commands=new ArrayList<>();
        void send(JSONObject command){commands.add(command);}
    }

    @Before public void setup(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Музыка","write",true),
            "generation",3,"items",new JSONArray().put(obj("id",8,"text","Аудио","media",obj("kind","audio","file",42)))));
    }

    @After public void finish(){
        if(player!=null)player.onDestroy();
        MusicService.stopAll();
        ShadowMediaPlayer.setCreateListener(null);
        ShadowMediaPlayer.resetStaticState();
        controller.pause().stop().destroy();
    }

    private JSONObject queue(long session,int generation){
        return obj("event","musicQueue","chat",77,"generation",generation,"session",session,
                "tracks",new JSONArray().put(obj("id",7,"title","Первая"))
                        .put(obj("id",8,"title","Вторая","performer","Исполнитель"))
                        .put(obj("id",9,"title","Третья")),"index",1);
    }

    @Test public void onlyACurrentQueueStartsThePrivatePlayerService(){
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(queue(1,2));
        assertNull(activity.getNextStartedService());
        host.onEvent(queue(2,3));
        Intent service=activity.getNextStartedService();
        assertNotNull(service);
        assertEquals("io.rustics.gram.MusicService",service.getComponent().getClassName());
        assertEquals(2,service.getLongExtra("session",0));
        assertFalse(service.toString().contains("Исполнитель"));
    }

    @Test public void earlierHistoryAlsoPlaysButProtectedChatsCannotPublishTrackNames(){
        ShadowActivity activity=Shadow.extract(host);
        for(boolean protect:new boolean[]{true,false}){
            host.onEvent(obj("event","history","chat",obj("id",77,"title","Музыка","protected",protect),
                    "generation",4,"detached",true,"items",new JSONArray()));
            host.onEvent(queue(3,4));
            assertEquals(!protect,activity.getNextStartedService()!=null);
        }
    }

    private void start(){
        start(queue(2,3));
    }

    private void start(JSONObject items){
        host.onEvent(items);
        Intent service=Shadow.<ShadowActivity>extract(host).getNextStartedService();
        player=Robolectric.buildService(Player.class).create().get();
        ShadowMediaPlayer.setCreateListener((mp,s)->audio=mp);
        assertEquals(Service.START_NOT_STICKY,player.onStartCommand(service,0,1));
    }

    private void deliver(JSONObject event){
        ReflectionHelpers.callInstanceMethod(host.client,"deliver",from(JSONObject.class,event),
                from(int.class,host.client.epoch()));
        ShadowLooper.idleMainLooper();
    }

    private void file(long session,long token) throws Exception {
        File track=new File(host.getCacheDir(),"track-"+token+".ogg");
        try(FileOutputStream stream=new FileOutputStream(track)){stream.write(1);}
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(track.getAbsolutePath()),
                new ShadowMediaPlayer.MediaInfo(60000,0));
        deliver(obj("event","musicFile","path",track.getAbsolutePath(),"caption","Подпись",
                "session",session,"token",token));
    }

    private Notification notification(){
        return player.getSystemService(NotificationManager.class).getActiveNotifications()[0].getNotification();
    }

    private Intent action(int index){
        return Shadow.<ShadowPendingIntent>extract(notification().actions[index].actionIntent).getSavedIntent();
    }

    @Test public void untitledTrackFollowsLanguageButALiteralTitleIsPreserved() throws Exception {
        JSONObject items=queue(2,3);
        items.getJSONArray("tracks").getJSONObject(0).put("title","Аудио");
        items.getJSONArray("tracks").getJSONObject(1).put("title","");
        start(items);
        assertEquals("Аудио",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
        try {
            AppSettings.preferences(host).edit().putString("ui.language","en").apply();
            Texts.configure(host);
            MusicService.refreshLanguage();
            assertEquals("Audio",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
            host.onEvent(obj("event","chats","items",new JSONArray(),"query",""));
            View root=host.findViewById(android.R.id.content);
            assertNotNull(find(root,"Audio"));
            assertTrue(find(root,"Playback queue").performClick());
            ShadowLooper.idleMainLooper();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            ListView list=(ListView)find(dialog.getWindow().getDecorView(),"Tracks");
            int first=list.getHeaderViewsCount();
            assertNotNull(find(list.getAdapter().getView(first,null,list),"1.  Аудио"));
            assertNotNull(find(list.getAdapter().getView(first+1,null,list),"2.  Audio\nИсполнитель"));
            dialog.dismiss();
            assertEquals(1,player.commands.size());
            player.select(0);
            assertEquals("Аудио",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
        } finally {
            AppSettings.preferences(host).edit().remove("ui.language").apply();
            Texts.configure(host);
        }
    }

    @Test public void changingLanguageUpdatesActivePlayerControlsWithoutReloadingTheTrack(){
        start();
        host.onEvent(obj("event","chats","items",new JSONArray(),"query",""));
        assertEquals("Пауза",notification().actions[1].title);
        Intent original=action(1);
        try {
            new AppSettings(host).show(true);
            View settings=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            assertTrue(((View)find(settings,"Язык").getParent()).performClick());
            Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
            ShadowLooper.idleMainLooper();
            assertEquals("Pause",notification().actions[1].title);
            assertEquals("Stop",notification().actions[3].title);
            assertEquals("Вторая",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
            assertEquals("Loading…",notification().extras.getCharSequence(Notification.EXTRA_TEXT));
            assertEquals(original.getData(),action(1).getData());
            assertSame(player,MusicService.current());
            assertEquals(1,player.commands.size());
        } finally {
            AppSettings.preferences(host).edit().remove("ui.language").apply();
            Texts.configure(host);
        }
    }

    @Test public void deviceLockRedactsPlaybackWithoutDisablingControls(){
        start();
        ArrayList<JSONObject> tracks=new ArrayList<>();
        for(int i=0;i<player.size();i++)tracks.add(player.track(i));
        assertEquals(3,MusicSession.queueItems(tracks,false).size());
        assertEquals("Вторая",MusicSession.metadata(player.track(player.index()),false,0)
                .getString(android.media.MediaMetadata.METADATA_KEY_TITLE));
        AppSettings.preferences(host).edit().putBoolean("security.deviceLock",true).apply();
        try {
            MusicService.refreshLanguage();
            Notification hidden=notification();
            assertNotEquals("Вторая",hidden.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertNotEquals("Исполнитель",hidden.extras.getCharSequence(Notification.EXTRA_TEXT));
            android.media.MediaMetadata metadata=MusicSession.metadata(player.track(player.index()),true,0);
            assertNull(metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE));
            assertNull(metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST));
            assertNull(MusicSession.queueItems(tracks,true));
            assertEquals(4,hidden.actions.length);
            player.onStartCommand(action(2),0,2);
            assertNotEquals("Третья",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
            assertEquals(9,player.commands.get(1).optLong("id"));
        } finally {
            AppSettings.preferences(host).edit().remove("security.deviceLock").apply();
        }
        MusicService.refreshLanguage();
        assertEquals("Третья",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    @Test public void notificationSelectsOneTrackAtATimeAndIgnoresOldControls(){
        start();
        assertNotNull(notification());
        assertTrue(notification().extras.containsKey(Notification.EXTRA_MEDIA_SESSION));
        assertEquals("Вторая",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals(1,player.commands.size());
        assertEquals("musicLoad",player.commands.get(0).optString("cmd"));
        assertEquals(8,player.commands.get(0).optLong("id"));
        assertEquals(1,player.commands.get(0).optLong("token"));
        Intent next=action(2);
        Intent oldStop=action(3);
        controller.pause().stop();
        player.onStartCommand(next,0,2);
        assertEquals("Третья",notification().extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals(9,player.commands.get(1).optLong("id"));
        assertEquals(2,player.commands.get(1).optLong("token"));
        player.onStartCommand(oldStop,0,3);
        assertEquals(2,player.commands.size());
        player.onStartCommand(action(3),0,4);
        assertEquals("musicStop",player.commands.get(2).optString("cmd"));
        assertTrue(Shadow.<ShadowService>extract(player).isStoppedBySelf());
        controller.restart().start().resume();
    }

    @Test @Config(sdk={23,34}) public void playsAfterLeavingTheAppAndStopsAtTheEndOfTheQueue() throws Exception {
        start();
        controller.pause().stop();
        file(1,1);
        file(2,2);
        assertNull(audio);
        file(2,1);
        assertNotNull(audio);
        assertTrue(audio.isPlaying());
        assertEquals(60000,player.duration());
        assertEquals("musicShown",player.commands.get(1).optString("cmd"));
        player.onStartCommand(action(1),0,2);
        assertFalse(audio.isPlaying());
        player.seek(12345);
        ShadowLooper.idleMainLooper();
        assertEquals(12345,player.position());
        player.onStartCommand(action(1),0,3);
        assertTrue(audio.isPlaying());
        assertEquals(2,player.commands.size());
        ShadowMediaPlayer first=Shadow.extract(audio);
        first.invokeCompletionListener();
        assertEquals(ShadowMediaPlayer.State.END,first.getState());
        assertEquals(9,player.commands.get(2).optLong("id"));
        file(2,2);
        assertTrue(audio.isPlaying());
        Shadow.<ShadowMediaPlayer>extract(audio).invokeCompletionListener();
        assertNull(MusicService.current());
        assertTrue(Shadow.<ShadowService>extract(player).isStoppedBySelf());
        controller.restart().start().resume();
    }

    @Test @Config(sdk={23,35}) public void losingFocusPausesAndUnpluggingCancelsAutoResume() throws Exception {
        start();
        file(2,1);
        ShadowAudioManager manager=Shadow.extract(player.getSystemService(AudioManager.class));
        assertNotNull(manager.getLastAudioFocusRequest());
        AudioManager.OnAudioFocusChangeListener listener=manager.getLastAudioFocusRequest().listener;
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        assertFalse(audio.isPlaying());
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertTrue(audio.isPlaying());
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        host.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        ShadowLooper.idleMainLooper();
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertFalse(audio.isPlaying());
        player.onStartCommand(action(1),0,3);
        assertTrue(audio.isPlaying());
        host.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        ShadowLooper.idleMainLooper();
        assertFalse(audio.isPlaying());
    }

    @Test public void focusDeniedOrPausedDuringDownloadWaitsForExplicitPlay() throws Exception {
        start();
        ShadowAudioManager manager=Shadow.extract(player.getSystemService(AudioManager.class));
        manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        file(2,1);
        assertFalse(audio.isPlaying());
        assertEquals(1,player.commands.size());
        manager.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        player.onStartCommand(action(2),0,2);
        player.onStartCommand(action(1),0,3);
        file(2,2);
        assertFalse(audio.isPlaying());
        player.onStartCommand(action(1),0,4);
        assertTrue(audio.isPlaying());
        assertEquals("musicShown",player.commands.get(2).optString("cmd"));
        assertEquals(2,player.commands.get(2).optLong("token"));
    }

    @Test public void removingTracksKeepsThePlayingMessageAndNeverRestoresAnExpiredQueue() throws Exception {
        start();
        file(2,1);
        deliver(obj("event","musicRemoved","session",2,"ids",new JSONArray().put(7)));
        assertEquals(2,player.size());
        assertEquals(0,player.index());
        assertTrue(audio.isPlaying());
        Intent oldNext=action(2);
        host.onEvent(queue(3,3));
        assertEquals(ShadowMediaPlayer.State.END,Shadow.<ShadowMediaPlayer>extract(audio).getState());
        audio=null;
        player.onStartCommand(oldNext,0,2);
        deliver(obj("event","musicStopped","session",2));
        file(2,1);
        assertNull(audio);
        assertEquals(1,player.index());
        file(3,1);
        assertTrue(audio.isPlaying());
        // The native client is process-wide even across Robolectric activities.
        JSONObject previousAuth=ReflectionHelpers.getField(host.client,"auth");
        try{deliver(obj("event","auth","stage","LoggingOut"));}
        finally{ReflectionHelpers.setField(host.client,"auth",previousAuth);}
        assertNull(MusicService.current());
        assertTrue(Shadow.<ShadowService>extract(player).isStoppedBySelf());
        assertEquals(ShadowMediaPlayer.State.END,Shadow.<ShadowMediaPlayer>extract(audio).getState());
        assertEquals(0,player.getSystemService(NotificationManager.class).getActiveNotifications().length);
    }

    @Test public void revocationBeforeServiceStartupAndLateFilesCannotStartPlayback() throws Exception {
        host.onEvent(queue(2,3));
        Intent start=Shadow.<ShadowActivity>extract(host).getNextStartedService();
        deliver(obj("event","musicStopped","session",2));
        player=Robolectric.buildService(Player.class).create().get();
        player.onStartCommand(start,0,1);
        file(2,1);
        assertNull(MusicService.current());
        assertTrue(player.commands.isEmpty());
        assertTrue(Shadow.<ShadowService>extract(player).isStoppedBySelf());
    }

    @Test public void failedDownloadCleansUpAndReplayRequiresAnotherTap() throws Exception {
        start();
        deliver(obj("event","musicFile","path","","session",2,"token",1));
        assertNull(MusicService.current());
        assertEquals("musicStop",player.commands.get(1).optString("cmd"));
        file(2,1);
        assertNull(audio);
        assertTrue(Shadow.<ShadowService>extract(player).isStoppedBySelf());
    }

    @Test public void afterTenMinutesPausedThePlayerGivesUpItsForegroundService() throws Exception {
        start();
        file(2,1);
        player.play(false);
        ShadowLooper.idleMainLooper(10,java.util.concurrent.TimeUnit.MINUTES);
        assertNull(MusicService.current());
        assertEquals(ShadowMediaPlayer.State.END,Shadow.<ShadowMediaPlayer>extract(audio).getState());
        assertEquals("musicStop",player.commands.get(2).optString("cmd"));
    }

    private static View find(View view,String label){
        if(label.contentEquals(String.valueOf(view.getContentDescription()))
                || (view instanceof TextView && label.contentEquals(((TextView)view).getText())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View match=find(group.getChildAt(i),label);
                if(match!=null)return match;
            }
        }
        return null;
    }

    @Test public void barFollowsChatChangesAndOpensASeekableQueueWithTheCaption() throws Exception {
        start();
        file(2,1);
        View root=host.findViewById(android.R.id.content);
        assertNotNull(find(root,"Вторая"));
        find(root,"Пауза").performClick();
        assertFalse(audio.isPlaying());
        host.onEvent(obj("event","history","chat",obj("id",99,"title","Другой чат"),
                "generation",5,"items",new JSONArray()));
        ShadowLooper.idleMainLooper();
        find(root,"Продолжить").performClick();
        assertTrue(audio.isPlaying());
        find(root,"Очередь воспроизведения").performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View sheet=dialog.getWindow().getDecorView();
        assertNotNull(find(sheet,"Подпись"));
        deliver(obj("event","musicCaption","session",2,"token",0,"caption","Старый трек"));
        assertNotNull(find(sheet,"Подпись"));
        deliver(obj("event","musicCaption","session",2,"token",1,"caption",""));
        assertNull(find(sheet,"Подпись"));
        SeekBar seek=(SeekBar)find(sheet,"Позиция воспроизведения");
        assertEquals(60000,seek.getMax());
        ListView list=(ListView)find(sheet,"Треки");
        assertEquals(3,list.getCount()-list.getHeaderViewsCount());
        int first=list.getHeaderViewsCount();
        list.performItemClick(list.getAdapter().getView(first,null,list),first,list.getItemIdAtPosition(first));
        assertEquals(7,player.commands.get(2).optLong("id"));
        assertNotNull(find(root,"Первая"));
        deliver(obj("event","musicStopped","session",2));
        assertFalse(dialog.isShowing());
        assertNull(find(root,"Очередь воспроизведения"));
    }

    @Test public void tappingMusicIdentifiesTheVisibleChatAndHistory(){
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ListView list=ReflectionHelpers.getField(room,"list");
        int pos=list.getHeaderViewsCount();
        View row=list.getAdapter().getView(pos,null,list);
        list.performItemClick(row,pos,list.getItemIdAtPosition(pos));
        assertNotNull(host.mediaRequest);
        assertTrue(host.mediaRequest.optBoolean("playlist"));
        assertEquals(77,host.mediaRequest.optLong("chat"));
        assertEquals(3,host.mediaRequest.optLong("generation"));
        assertEquals(8,host.mediaRequest.optLong("id"));
    }
}
