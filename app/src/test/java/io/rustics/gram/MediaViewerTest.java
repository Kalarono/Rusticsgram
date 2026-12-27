package io.rustics.gram;

import android.app.Dialog;
import android.app.PictureInPictureParams;
import android.media.MediaPlayer;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.VideoView;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowVideoView;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class MediaViewerTest {
    private static final String ALBUM="-9223372036854775789";
    @Rule public TemporaryFolder files = new TemporaryFolder();
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject request;
        int moves, checks, external;
        Intent intent;
        @Override void cmd(String command,Object... fields) {
            if("media".equals(command)){moves++;request=obj(fields);}
            else if("picture".equals(command)){
                request=obj(fields);
                if("open".equals(request.optString("action")))checks++;
            } else super.cmd(command,fields);
        }
        @Override public void startActivity(Intent value){external++;intent=value;}
    }
    private ActivityController<Host> controller;
    private Host host;
    private File image, movie;
    private JSONObject first, second, third, chat;
    private JSONArray rows;

    @Before public void setup() throws Exception {
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        JSONObject ready=obj("event","auth","stage","Ready");
        ReflectionHelpers.setField(host.client,"auth",ready);
        host.onEvent(ready);
        Shadow.<ShadowPackageManager>extract(host.getPackageManager()).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE,true);
        image=files.newFile("original.png");
        try(FileOutputStream out=new FileOutputStream(image)){
            Bitmap bitmap=Bitmap.createBitmap(32,32, Bitmap.Config.ARGB_8888);
            bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
            bitmap.recycle();
        }
        movie=files.newFile("private-path.mp4");
        try(FileOutputStream out=new FileOutputStream(movie)){out.write(7);}
        chat=obj("id",77,"title","Group","write",true);
        first=item(1,"photo");second=item(2,"video");third=item(3,"photo");
        rows=new JSONArray().put(first).put(item(99,"photo").put("albumId","-9223372036854775788"))
                .put(second).put(third);
    }
    @After public void close(){VideoPicture.stopAll();controller.pause().stop().destroy();}
    private JSONObject item(int id,String kind){
        return obj("id",id,"text","Item "+id,"media",obj("kind",kind,"file",id+100),
                "picture","video".equals(kind),"albumId",ALBUM,"album",true);
    }
    private void render(){
        host.onEvent(obj("event","history","generation",3,"chat",chat,"topic",11,"items",rows));
    }
    private Dialog open(int id) throws Exception {
        render();
        host.onEvent(obj("event","media","source",obj("chat",77,"generation",3,"topic",11,
                "message",id,"file",100+id,"caption","An example caption"),
                "kind",id==2?"video":"photo","path",(id==2?movie:image).getAbsolutePath()));
        Media.DECODER.submit(()->{}).get(5, TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
        Dialog d=ShadowDialog.getLatestDialog();
        assertNotNull(d);
        assertTrue(d.isShowing());
        return d;
    }
    private static View find(View v,Class<?> type,String description){
        if(type!=null && type.isInstance(v))return v;
        if(description!=null && description.equals(v.getContentDescription()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),type,description);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private View control(Dialog dialog,int label){
        return find(dialog.getWindow().getDecorView(),null,Texts.get(label));
    }
    @Test public void pictureZoomAndAlbumButtonsUseExactIdentityAndCurrentTopic() throws Exception {
        Dialog d=open(1);
        assertNotNull(find(d.getWindow().getDecorView(),ZoomPhoto.class,null));
        assertNull(control(d,R.string.viewer_previous));
        assertNull(control(d,R.string.viewer_picture));
        control(d,R.string.photo_zoom_in).performClick();
        control(d,R.string.photo_zoom_out).performClick();
        View next=control(d,R.string.viewer_next);
        assertEquals(0,host.moves);
        next.performClick();
        next.performClick();
        assertEquals(1,host.moves);
        assertEquals(2,host.request.getInt("id"));
        assertEquals(77,host.request.getInt("chat"));
        assertEquals(3,host.request.getInt("generation"));
        assertEquals(11,host.request.getInt("topic"));
        assertEquals(102,host.request.getInt("file"));
        assertEquals(1,host.request.getInt("fromAlbum"));
        assertEquals(ALBUM,host.request.getString("albumId"));
        assertFalse(d.isShowing());
    }
    @Test public void staleButtonsNeverOpenAnotherFileAndRevokedSourceIsDismissed() throws Exception {
        Dialog d=open(3);
        View previous=control(d,R.string.viewer_previous);
        second.put("spoiler",true);
        render();
        previous.performClick();
        assertEquals(0,host.moves);
        third.getJSONObject("media").put("file",210);
        render();
        assertFalse(d.isShowing());
        previous.performClick();
        assertEquals(0,host.moves);
    }
    @Test public void privateChatsAndSpoilersHaveNoAlbumOrPictureExit() throws Exception {
        chat.put("secret",9);
        Dialog d=open(2);
        assertNull(control(d,R.string.viewer_picture));
        assertNull(control(d,R.string.viewer_next));
        assertNull(control(d,R.string.viewer_previous));
        assertEquals(0,host.checks);
        assertEquals(0,host.external);
    }
    @Test public void protectedChatsDisableBothActions() throws Exception {
        chat.put("protected",true);
        Dialog d=open(2);
        assertNull(control(d,R.string.viewer_next));
        assertNull(control(d,R.string.viewer_picture));
    }
    @Test public void hiddenMembersAndPendingRowsAreNeverOpenedAutomatically() throws Exception {
        first.put("spoiler",true);
        third.put("pending",true);
        Dialog d=open(2);
        assertNull(control(d,R.string.viewer_next));
        assertNull(control(d,R.string.viewer_previous));
        assertEquals(0,host.moves);
    }
    @Test public void videoRequestsPermissionOnceAndDiscardsLateAnswer() throws Exception {
        Dialog d=open(2);
        View pip=control(d,R.string.viewer_picture);
        pip.performClick();
        pip.performClick();
        assertEquals(1,host.checks);
        assertEquals(0,host.external);
        assertEquals(102,host.request.getInt("file"));
        long token=host.request.getLong("token");
        assertTrue(token>0);
        host.onEvent(obj("event","picture","state","ready","token",token+1));
        assertEquals(0,host.external);
        chat.put("protected",true);
        render();
        host.onEvent(obj("event","picture","state","ready","token",token));
        assertEquals(0,host.external);
    }
    @Test public void deniedOrTimedOutPermissionDoesNotInterruptTheNormalViewer() throws Exception {
        Dialog d=open(2);
        View pip=control(d,R.string.viewer_picture);
        pip.performClick();
        host.onEvent(obj("event","picture","state","denied","token",host.request.getLong("token")));
        assertTrue(d.isShowing());
        pip.performClick();
        assertEquals(2,host.checks);
        long token=host.request.getLong("token");
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(35));
        host.onEvent(obj("event","picture","state","ready","token",token));
        assertEquals(0,host.external);
        assertTrue(d.isShowing());
    }
    @Test public void onlyOneExplicitInternalIntentCarriesAnOpaqueToken() throws Exception {
        Dialog d=open(2);
        VideoView playing=(VideoView)find(d.getWindow().getDecorView(),VideoView.class,null);
        playing.seekTo(12400);
        control(d,R.string.viewer_picture).performClick();
        long token=host.request.getLong("token");
        host.onEvent(obj("event","picture","state","ready","token",token));
        host.onEvent(obj("event","picture","state","ready","token",token));
        assertEquals(1,host.external);
        assertFalse(d.isShowing());
        assertNull(host.intent.getData());
        assertEquals(host.getPackageName(),host.intent.getComponent().getPackageName());
        assertEquals("io.rustics.gram.VideoPicture",host.intent.getComponent().getClassName());
        assertEquals(1,host.intent.getExtras().size());
        assertEquals(token,host.intent.getLongExtra("token",-1));
        assertFalse(host.intent.toUri(0).contains("private-path"));
        host.onEvent(obj("event","picture","state","stop","token",token));
    }
    public static class PictureWindow extends VideoPicture {
        boolean granted=true;
        int requests;
        @Override public boolean enterPictureInPictureMode(PictureInPictureParams params){
            requests++;
            return granted;
        }
    }

    private long grant() throws Exception {
        Dialog d=open(2);
        ((VideoView)find(d.getWindow().getDecorView(),VideoView.class,null)).seekTo(12400);
        control(d,R.string.viewer_picture).performClick();
        long token=host.request.getLong("token");
        assertEquals(movie.getAbsolutePath(),host.request.getString("path"));
        assertEquals(movie.length(),host.request.getLong("size"));
        host.onEvent(obj("event","picture","state","ready","token",token));
        assertTrue(VideoPicture.active());
        return token;
    }

    private VideoView startMovie(PictureWindow window){
        VideoView playing=(VideoView)find(window.getWindow().getDecorView(),VideoView.class,null);
        assertNotNull(playing);
        ShadowVideoView player=Shadow.extract(playing);
        assertEquals(movie.getAbsolutePath(),player.getVideoPath());
        assertEquals(0,window.requests);
        MediaPlayer prepared=new MediaPlayer();
        try{player.getOnPreparedListener().onPrepared(prepared);}
        finally{prepared.release();}
        assertEquals(1,window.requests);
        return playing;
    }

    @Test public void revocationStopsTheSeparateMovieEvenWithMainActivityDetached() throws Exception {
        long token=grant();
        ActivityController<PictureWindow> pip=Robolectric.buildActivity(PictureWindow.class,host.intent).setup();
        PictureWindow window=pip.get();
        VideoView playing=startMovie(window);
        assertEquals(12400,playing.getCurrentPosition());
        assertTrue(playing.isPlaying());
        host.client.detach(host);
        VideoPicture.revoke(token+1);
        assertFalse(window.isFinishing());
        ReflectionHelpers.callInstanceMethod(host.client,"deliver",
                from(JSONObject.class,obj("event","picture","state","stop","token",token)),
                from(int.class,host.client.epoch()));
        assertFalse(playing.isPlaying());
        assertTrue(window.isFinishing());
        assertFalse(VideoPicture.active());
        pip.pause().stop().destroy();
    }

    @Test public void aGrantHasOneConsumerAndIsNeverReplayedAfterStop() throws Exception {
        grant();
        ActivityController<PictureWindow> pip=Robolectric.buildActivity(PictureWindow.class,host.intent).setup();
        VideoView player=startMovie(pip.get());
        ActivityController<PictureWindow> secondWindow=Robolectric.buildActivity(PictureWindow.class,host.intent).create();
        assertTrue(secondWindow.get().isFinishing());
        secondWindow.destroy();
        assertTrue(player.isPlaying());
        pip.pause().stop().destroy();
        assertFalse(player.isPlaying());
        assertFalse(VideoPicture.active());
        ActivityController<PictureWindow> replay=Robolectric.buildActivity(PictureWindow.class,host.intent).create();
        assertTrue(replay.get().isFinishing());
        replay.destroy();
    }

    @Test public void picturesStopWhenSystemRefusesOrGrantExpires() throws Exception {
        grant();
        ActivityController<PictureWindow> pip=Robolectric.buildActivity(PictureWindow.class,host.intent).setup();
        pip.get().granted=false;
        VideoView player=startMovie(pip.get());
        assertTrue(pip.get().isFinishing());
        assertFalse(player.isPlaying());
        assertFalse(VideoPicture.active());
        pip.pause().stop().destroy();
        grant();
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16));
        assertFalse(VideoPicture.active());
    }

    @Test public void changedAccountOrFileCannotConsumeAConfirmedGrant() throws Exception {
        grant();
        try(FileOutputStream out=new FileOutputStream(movie,true)){out.write(8);}
        ActivityController<PictureWindow> stale=Robolectric.buildActivity(PictureWindow.class,host.intent).create();
        assertTrue(stale.get().isFinishing());
        assertNull(find(stale.get().getWindow().getDecorView(),VideoView.class,null));
        stale.destroy();
        assertFalse(VideoPicture.active());
        grant();
        ReflectionHelpers.setField(host.client,"epoch",host.client.epoch()+1);
        ActivityController<PictureWindow> old=Robolectric.buildActivity(PictureWindow.class,host.intent).create();
        assertTrue(old.get().isFinishing());
        old.destroy();
        assertFalse(VideoPicture.active());
    }

    @Test public void albumCannotOpenAPreviousTenantOfTheSameFileId() throws Exception {
        Dialog d=open(1);
        View next=control(d,R.string.viewer_next);
        second.getJSONObject("media").put("file",456);
        render();
        next.performClick();
        assertEquals(0,host.moves);
        assertEquals(0,host.external);
    }

    @Test public void autoDeleteOrSpoilerNeverAdvertisesPictureMode() throws Exception {
        chat.put("timer",30);
        assertNull(control(open(2),R.string.viewer_picture));
        chat.put("timer",0);
        second.put("spoiler",true);
        assertNull(control(open(2),R.string.viewer_picture));
    }

    @Test @Config(sdk=23) public void oldAndroidKeepsOrdinaryVideoAndAlbumNavigation() throws Exception {
        Dialog d=open(2);
        assertNull(control(d,R.string.viewer_picture));
        assertNotNull(control(d,R.string.viewer_previous));
        assertNotNull(control(d,R.string.viewer_next));
    }
    @Test public void aDeviceWithoutTheSystemFeatureDoesNotOfferPictureMode() throws Exception {
        Shadow.<ShadowPackageManager>extract(host.getPackageManager()).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE,false);
        assertNull(control(open(2),R.string.viewer_picture));
    }
}
