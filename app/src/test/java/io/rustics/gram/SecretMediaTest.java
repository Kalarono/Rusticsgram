package io.rustics.gram;

import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Looper;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ListView;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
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
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.util.DataSource;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SecretMediaTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject action;
        int ordinary, external, held;
        long heldAt;
        @Override void cmd(String command,Object... fields){
            if("secretMedia".equals(command)){
                action=obj(fields);
                if("hold".equals(action.optString("action"))){
                    heldAt=SystemClock.elapsedRealtime();
                    held++;
                }
            }else if("media".equals(command) || "shown".equals(command))ordinary++;
            else super.cmd(command,fields);
        }
        @Override public void startActivityForResult(Intent intent,int code){external++;}
    }

    private ActivityController<Host> controller;
    private Host host;
    private long token;

    @Before public void setup(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        render(true,true,6,true);
    }
    @After public void tearDown(){controller.pause().stop().destroy();}

    private void render(boolean secret,boolean ready,int generation,boolean present){
        JSONObject chat=obj("id",90,"title","Тест","secret",secret?4:0,"write",true);
        JSONArray items=new JSONArray();
        if(present)items.put(obj("id",23,"text","Исчезающее вложение · нажмите для просмотра",
                "ephemeral",true,"secretMedia","photo"));
        host.onEvent(obj("event","history","generation",generation,"chat",chat,
                "secretState",ready?"secretChatStateReady":"secretChatStateClosed","items",items));
    }

    private ListView list(View root){
        if(root instanceof ListView)return (ListView)root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=list(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    private void tap(){
        ListView list=list(host.getWindow().getDecorView());
        View row=list.getAdapter().getView(1,null,list);
        list.performItemClick(row,1,list.getItemIdAtPosition(1));
    }

    private void event(String state,long ticket,int ms,String path){
        host.onEvent(obj("event","secretMedia","chat",90,"generation",6,"id",23,
                "token",ticket,"state",state,"kind","photo","remainingMs",ms,"path",path));
    }

    private Dialog start(){
        tap();
        assertNotNull(host.action);
        assertEquals("prepare",host.action.optString("action"));
        assertEquals(6,host.action.optLong("generation"));
        assertEquals(23,host.action.optLong("id"));
        token=host.action.optLong("token");
        assertTrue(token>0);
        Dialog dialog=ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        int secure=WindowManager.LayoutParams.FLAG_SECURE;
        assertTrue((host.getWindow().getAttributes().flags&secure)!=0);
        assertTrue((dialog.getWindow().getAttributes().flags&secure)!=0);
        return dialog;
    }

    private View button(Dialog d){
        View hold=d.getWindow().getDecorView().findViewWithTag("secret-hold");
        assertNotNull(hold);
        return hold;
    }

    private void touch(View v,int action){
        long time=SystemClock.uptimeMillis();
        MotionEvent motion=MotionEvent.obtain(time,time,action,4,4,0);
        try{v.dispatchTouchEvent(motion);}finally{motion.recycle();}
    }

    private Dialog press(){
        Dialog d=start();
        View hold=button(d);
        assertFalse(hold.isEnabled());
        event("ready",token-1,0,"");
        assertFalse(hold.isEnabled());
        event("ready",token,0,"");
        assertTrue(hold.isEnabled());
        touch(hold,MotionEvent.ACTION_DOWN);
        assertEquals("hold",host.action.optString("action"));
        assertEquals(1,host.held);
        return d;
    }

    @Test public void releaseClosesTheProtectedWindowAndLateFilesCannotReopenIt(){
        Dialog d=press();
        touch(button(d),MotionEvent.ACTION_UP);
        assertFalse(d.isShowing());
        assertEquals("close",host.action.optString("action"));
        event("show",token,3000,"/private/secret");
        assertFalse(d.isShowing());
        assertEquals(0,host.ordinary);
        assertEquals(0,host.external);
    }

    @Test public void aClosedSecretChatDoesNotOfferAnActiveViewer(){
        render(true,false,6,true);
        tap();
        assertNull(host.action);
        assertEquals(0,host.ordinary);
    }

    @Test public void changingPageOrDeletingTheMessageImmediatelyClosesTheDialog(){
        Dialog d=start();
        render(true,true,7,true);
        assertFalse(d.isShowing());
        render(true,true,6,true);
        d=start();
        render(true,true,6,false);
        assertFalse(d.isShowing());
    }

    @Test public void focusLossCancelsAHoldBeforeTheFileArrives(){
        Dialog d=press();
        d.onWindowFocusChanged(false);
        assertFalse(d.isShowing());
        assertEquals("close",host.action.optString("action"));
    }

    @Test public void pausingClosesItBeforeTheActivityStops(){
        Dialog d=press();
        controller.pause();
        assertFalse(d.isShowing());
        controller.resume();
        event("ready",token,0,"");
        assertFalse(d.isShowing());
    }

    @Test public void changingTheProfileCannotRevealAPathFromAnotherDatabase() throws Exception {
        Dialog d=press();
        event("show",token,1200,photo(2));
        assertFalse(d.isShowing());
        assertEquals(0,host.ordinary);
        assertEquals(0,host.external);
    }

    private String photo(int slot) throws Exception {
        return photo(new File(host.getNoBackupFilesDir(),"account-"+slot+"/files/photos"));
    }

    private String photo(File root) throws Exception {
        assertTrue(root.mkdirs() || root.isDirectory());
        File file=new File(root,"tiny.png");
        Bitmap bitmap=Bitmap.createBitmap(4,4,Bitmap.Config.ARGB_8888);
        try(FileOutputStream output=new FileOutputStream(file)){bitmap.compress(Bitmap.CompressFormat.PNG,100,output);}
        return file.getPath();
    }

    @Test public void delayedOrdinaryViewerCannotDisplayASelfDestructingMessage() throws Exception {
        Dialog last=ShadowDialog.getLatestDialog();
        JSONObject event=obj("event","media","kind","photo","path",photo(host.client.slot()),
                "source",obj("chat",90,"message",23,"generation",6));
        host.onEvent(event);
        assertSame(last,ShadowDialog.getLatestDialog());
        JSONObject chat=obj("id",90,"title","Тест","secret",4,"write",true);
        host.onEvent(obj("event","history","generation",6,"chat",chat,
                "secretState","secretChatStateReady","items",new JSONArray().put(obj("id",23,
                        "media",obj("kind","photo","file",80)))));
        host.onEvent(event);
        Dialog dialog=ShadowDialog.getLatestDialog();
        assertNotSame(last,dialog);
        assertTrue(dialog.isShowing());
        render(true,true,6,true);
        assertFalse(dialog.isShowing());
    }

    @Test public void secretFilesAreRestrictedToTheActiveProfilesMediaFolders() throws Exception {
        File base=new File(host.getNoBackupFilesDir(),"account-"+host.client.slot());
        for(String folder:new String[]{"db/secret","files/secret","files/voice",
                "db/keys","files/debug","db","db/secret/inside"}){
            String path=photo(new File(base,folder));
            Dialog d=press();
            event("show",token,4500,path);
            boolean valid=folder.endsWith("/secret") || folder.endsWith("/voice");
            assertEquals(folder,valid,d.isShowing());
            if(valid)touch(button(d),MotionEvent.ACTION_UP);
            host.held=0;
        }
    }

    @Test public void expiredGrantCannotFlashAnImageOnReturnFromTheWorker() throws Exception {
        Dialog d=press();
        ShadowLooper clock=org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofMillis(1200));
        event("show",token,850,photo(host.client.slot()));
        assertFalse(d.isShowing());
    }

    @Test public void aGrantNeedsAPressAndMustMatchTheSelectedKind() throws Exception {
        Dialog d=start();
        event("ready",token,0,"");
        event("show",token,1200,photo(2));
        assertTrue(d.isShowing());
        touch(button(d),MotionEvent.ACTION_DOWN);
        host.onEvent(obj("event","secretMedia","chat",90,"generation",6,"id",23,
                "token",token,"state","show","kind","voice","remainingMs",800,"path",photo(host.client.slot())));
        assertFalse(d.isShowing());
    }

    @Test public void aSecondPointerOrAnObscuredWindowStopsTheGesture(){
        for(int flag:new int[]{0,MotionEvent.FLAG_WINDOW_IS_OBSCURED,MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED}){
            Dialog d=press();
            long time=SystemClock.uptimeMillis();
            int count=flag==0?2:1;
            MotionEvent.PointerProperties[] pointers=new MotionEvent.PointerProperties[count];
            MotionEvent.PointerCoords[] coords=new MotionEvent.PointerCoords[count];
            for(int i=0;i<count;i++){
                pointers[i]=new MotionEvent.PointerProperties();
                pointers[i].id=i;
                coords[i]=new MotionEvent.PointerCoords();
            }
            MotionEvent e=MotionEvent.obtain(time,time,MotionEvent.ACTION_MOVE,count,pointers,coords,
                    0,0,1,1,0,0,0,flag);
            try{d.dispatchTouchEvent(e);}finally{e.recycle();}
            assertFalse(d.isShowing());
            host.held=0;
        }
    }

    @Test public void privatePlaybackDisallowsAudioCapture() throws Exception {
        checkVoice(true);
    }

    @Test public void unpluggingHeadphonesImmediatelyClosesPrivatePlayback() throws Exception {
        checkVoice(false);
    }

    private void checkVoice(boolean policy) throws Exception {
        JSONObject item=obj("id",23,"ephemeral",true,"secretMedia","voice");
        host.onEvent(obj("event","history","generation",6,"chat",obj("id",90,"secret",4,"write",true),
                "secretState","secretChatStateReady","items",new JSONArray().put(item)));
        ShadowMediaPlayer[] audio={null};
        DataSource.setFileDescriptorTransform((fd,offset)->"secret-voice");
        try {
            ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(new java.io.FileDescriptor()),
                    new ShadowMediaPlayer.MediaInfo(5000,0));
            ShadowMediaPlayer.setCreateListener((mp,s)->audio[0]=s);
            Dialog d=press();
            host.onEvent(obj("event","secretMedia","chat",90,"generation",6,"id",23,
                    "token",token,"state","show","kind","voice","remainingMs",4100,"path",photo(host.client.slot())));
            ShadowLooper.idleMainLooper();
            assertTrue(d.isShowing());
            assertNotNull(audio[0]);
            if(policy){
                android.media.AudioAttributes attributes=audio[0].getAudioAttributes();
                assertNotNull(attributes);
                assertEquals(android.media.AudioAttributes.ALLOW_CAPTURE_BY_NONE,attributes.getAllowedCapturePolicy());
                touch(button(d),MotionEvent.ACTION_UP);
            }else{
                host.sendBroadcast(new Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY));
                ShadowLooper.idleMainLooper();
            }
            assertFalse(d.isShowing());
            assertEquals(ShadowMediaPlayer.State.END,audio[0].getState());
        } finally {
            ShadowMediaPlayer.setCreateListener(null);
            ShadowMediaPlayer.resetStaticState();
            DataSource.reset();
        }
    }

    @Test public void accessibilityFocusDoesNotOpenAndClickCanCloseBeforeGrant() throws Exception {
        Dialog d=start();
        View hold=button(d);
        int click=android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK;
        hold.performAccessibilityAction(click,null);
        assertEquals(0,host.held);
        event("ready",token,0,"");
        hold.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,null);
        assertEquals(0,host.held);
        assertEquals("prepare",host.action.optString("action"));
        assertEquals(Texts.get(R.string.ui_hold_to_view),((android.widget.TextView)hold).getText().toString());
        android.view.accessibility.AccessibilityNodeInfo node=hold.createAccessibilityNodeInfo();
        assertNotNull(node.getContentDescription());
        assertTrue(node.getContentDescription().toString().contains("5"));
        assertTrue(node.getActionList().stream().anyMatch(a->a.getId()==click && a.getLabel()!=null));
        node.recycle();
        hold.performAccessibilityAction(click,null);
        assertEquals(1,host.held);
        hold.performAccessibilityAction(click,null);
        assertFalse(d.isShowing());
        assertEquals("close",host.action.optString("action"));
        event("show",token,9000,photo(host.client.slot()));
        assertFalse(d.isShowing());
        assertEquals(1,host.held);
    }

    // TalkBack dispatch and drawing can advance the virtual clock too.
    private void assertClosedAt(Dialog d,ShadowLooper clock,long limitMs){
        long deadline=host.heldAt+limitMs;
        long until=deadline-SystemClock.elapsedRealtime();
        assertTrue(until>16);
        clock.idleFor(Duration.ofMillis(until-16));
        assertTrue(d.isShowing());
        clock.idleFor(Duration.ofMillis(deadline-SystemClock.elapsedRealtime()));
        assertFalse(d.isShowing());
        assertEquals("close",host.action.optString("action"));
    }

    @Test public void accessibilityClickClosesFiveSecondsFromTheCommand() throws Exception {
        String path=photo(host.client.slot());
        Dialog d=start();
        event("ready",token,0,"");
        View hold=button(d);
        hold.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,null);
        assertEquals(1,host.held);
        ShadowLooper clock=org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofMillis(1000));
        event("show",token,20000,path);
        assertTrue(d.isShowing());
        assertClosedAt(d,clock,5000);
    }

    @Test @Config(sdk=23) public void accessibilityClickExpiresEvenIfTheGrantNeverArrives() throws Exception {
        Dialog d=start();
        event("ready",token,0,"");
        button(d).performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,null);
        assertEquals(1,host.held);
        ShadowLooper clock=org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper());
        assertClosedAt(d,clock,5000);
        event("show",token,9000,photo(host.client.slot()));
        assertFalse(d.isShowing());
        assertEquals(0,host.external);
    }

    @Test public void accessibilityClickRespectsTheShorterOriginalDeadline() throws Exception {
        String path=photo(host.client.slot());
        Dialog d=start();
        event("ready",token,0,"");
        button(d).performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK,null);
        assertEquals(1,host.held);
        ShadowLooper clock=org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofMillis(200));
        event("show",token,700,path);
        assertTrue(d.isShowing());
        assertClosedAt(d,clock,700);
    }

    @Test public void accessibilityClickCannotUseAStaleOrUnreadyRequest() {
        Dialog d=start();
        View hold=button(d);
        int click=android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK;
        event("ready",token-1,0,"");
        hold.performAccessibilityAction(click,null);
        assertEquals(0,host.held);
        event("ready",token,0,"");
        render(true,true,7,true);
        assertFalse(d.isShowing());
        hold.performAccessibilityAction(click,null);
        assertEquals(0,host.held);
    }

    @Test public void holdingEnterStartsOnlyOnceAndReleasingCloses(){
        Dialog d=start();
        event("ready",token,0,"");
        View view=button(d);
        int key=android.view.KeyEvent.KEYCODE_ENTER;
        view.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,key));
        view.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,key));
        assertEquals(1,host.held);
        view.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,key));
        assertFalse(d.isShowing());
    }

    @Test @Config(sdk=23) public void holdTimeIncludesUiDeliveryDelayAndCannotBeExtended() throws Exception {
        String path=photo(host.client.slot());
        Dialog d=press();
        ShadowLooper clock=org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofMillis(240));
        event("show",token,1000,path);
        assertTrue(d.isShowing());
        clock.idleFor(Duration.ofMillis(420));
        event("show",token,30000,path);
        assertTrue(d.isShowing());
        clock.idleFor(Duration.ofMillis(350));
        assertFalse(d.isShowing());
        assertEquals(0,host.external);
    }
}
