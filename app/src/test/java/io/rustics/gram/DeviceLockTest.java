package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=23,shadows=DeviceLockTest.Keyguard.class)
public class DeviceLockTest {
    private static final String SETTING="security.deviceLock";
    private SharedPreferences prefs;
    private ActivityController<Host> screen;
    private Host host;

    @Implements(KeyguardManager.class)
    public static class Keyguard extends ShadowKeyguardManager {
        @Implementation public Intent createConfirmDeviceCredentialIntent(CharSequence title,CharSequence hint){
            return isDeviceSecure()?new Intent("test.CONFIRM"):null;
        }
    }

    public static class Host extends ScreenTest.OfflineActivity {
        int attaches,request,attempts,picker;
        org.json.JSONObject restored,profileCommand;
        @Override void cmd(String name,Object... fields){
            if(name.equals("ownProfile"))profileCommand=obj(fields);
            else super.cmd(name,fields);
        }
        @Override public void startActivityForResult(Intent intent,int code){
            if("test.CONFIRM".equals(intent.getAction())){request=code;attempts++;return;}
            if(code==5104){picker=code;return;}
            super.startActivityForResult(intent,code);
        }
        @Override void connect(){
            if(++attaches==1)super.connect();
            else client.attach(this);
            if(restored!=null)onEvent(restored);
        }
    }

    @Before public void init(){
        Context app=RuntimeEnvironment.getApplication();
        prefs=AppSettings.preferences(app);
        prefs.edit().remove(SETTING).apply();
        secureDevice(true);
    }
    private void secureDevice(boolean secure){
        Shadow.<ShadowKeyguardManager>extract(RuntimeEnvironment.getApplication()
                .getSystemService(KeyguardManager.class)).setIsDeviceSecure(secure);
    }
    private void launch(boolean locked){
        prefs.edit().putBoolean(SETTING,locked).apply();
        screen=Robolectric.buildActivity(Host.class).setup();
        host=screen.get();
        idle();
    }
    private void idle(){ShadowLooper.idleMainLooper();}
    @After public void close(){
        if(screen!=null)screen.pause().stop().destroy();
        prefs.edit().remove(SETTING).apply();
    }
    private static boolean secure(Window window){
        return (window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    private static View find(Window window,String label){
        ArrayList<View> views=new ArrayList<>();
        window.getDecorView().findViewsWithText(views,label,View.FIND_VIEWS_WITH_TEXT);
        for(View v:views)if(v instanceof TextView && label.contentEquals(((TextView)v).getText()))return v;
        fail("Missing "+label);
        return null;
    }
    private void unlock(){
        find(host.getWindow(),"Разблокировать").performClick();
        assertTrue(host.request>0);
    }
    private void response(boolean ok){
        host.onActivityResult(host.request,ok?Activity.RESULT_OK:Activity.RESULT_CANCELED,null);
        idle();
    }
    private void chat(){
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
        host.onEvent(obj("event","history","generation",6,"chat",
                obj("id",77,"title","Личный чат","user",42,"bot",false,"write",true),
                "items",new JSONArray().put(obj("id",5,"text","Личная переписка"))));
        idle();
    }
    private void change(boolean enable){
        new AppSettings(host).show(true);
        AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
        View row=find(settings.getWindow(),"Блокировка приложения");
        ((View)row.getParent()).performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(settings,confirm);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    @Test public void onlySuccessfulPendingConfirmationAttachesAndExpiredResultsAreIgnored(){
        launch(true);
        assertEquals(0,host.attaches);
        assertTrue(secure(host.getWindow()));
        find(host.getWindow(),"Rusticsgram заблокирован");
        host.onActivityResult(0x3900,Activity.RESULT_OK,null);
        assertEquals(0,host.attaches);
        unlock();
        int expired=host.request;
        find(host.getWindow(),"Разблокировать").performClick();
        assertEquals(1,host.attempts);
        response(false);
        assertEquals(0,host.attaches);
        unlock();
        assertNotEquals(expired,host.request);
        host.onActivityResult(expired,Activity.RESULT_OK,null);
        assertEquals(0,host.attaches);
        screen.pause().stop().start();
        response(true);
        assertEquals(0,host.attaches);
        screen.resume().visible();
        idle();
        assertEquals(1,host.attaches);
        chat();
        assertTrue(secure(host.getWindow()));
        assertFalse(VideoPicture.supported(host));
        screen.pause().stop().start().resume().visible();
        response(true);
        assertEquals(1,host.attaches);
        find(host.getWindow(),"Разблокировать");
    }

    private void grantMicrophoneWhileLocked(long user){
        String mic=android.Manifest.permission.RECORD_AUDIO;
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(mic);
        host.microphone(user);
        ShadowActivity.PermissionsRequest asked=Shadow.<ShadowActivity>extract(host).getLastRequestedPermission();
        assertNotNull(asked);
        assertArrayEquals(new String[]{mic},asked.requestedPermissions);
        screen.pause();
        app.grantPermissions(mic);
        host.onRequestPermissionsResult(asked.requestCode,new String[]{mic},new int[]{0});
        screen.resume();
        idle();
        assertFalse(host.voice.recording());
        assertFalse(host.calls.active());
        unlock();
        response(true);
    }

    @Test public void unlockingAfterMicrophoneConsentShowsTheOriginalChatBeforeRecordingOrCalling(){
        launch(true);
        unlock();
        response(true);
        chat();
        long target=Calls.available()?42:0;
        grantMicrophoneWhileLocked(target);
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(confirm);
        assertTrue(confirm.isShowing());
        assertTrue(secure(confirm.getWindow()));
        find(confirm.getWindow(),"Личный чат");
        find(confirm.getWindow(),target==0?"Записать голосовое":"Позвонить?");
        assertFalse(host.calls.active());
        assertFalse(host.voice.recording());
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertFalse(host.calls.active());
        assertFalse(host.voice.recording());
    }

    @Test public void newConversationInvalidatesLockedMicrophoneConsent(){
        launch(true);
        unlock();
        response(true);
        chat();
        String mic=android.Manifest.permission.RECORD_AUDIO;
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(mic);
        host.microphone(0);
        int request=Shadow.<ShadowActivity>extract(host).getLastRequestedPermission().requestCode;
        screen.pause();
        app.grantPermissions(mic);
        host.onRequestPermissionsResult(request,new String[]{mic},new int[]{0});
        screen.resume();
        host.restored=obj("event","history","generation",7,"chat",
                obj("id",88,"title","Другой чат","user",43,"write",true),"items",new JSONArray());
        unlock();
        response(true);
        AlertDialog latest=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(latest==null || !latest.isShowing());
        assertFalse(host.voice.recording());
    }

    @Test public void profilePhotoAndDraftSurviveUnlockWithoutReusingTheCoveredWindow()throws Exception{
        launch(true);
        unlock();
        response(true);
        chat();
        host.ownProfile.show();
        long session=host.profileCommand.optLong("session");
        host.onEvent(obj("event","ownProfile","owner",123,"session",session,"kind","base",
                "first","Ada","last","L","username","ada","avatar",""));
        host.onEvent(obj("event","ownProfile","owner",123,"session",session,"kind","bio","bio","Hello"));
        AlertDialog form=ShadowAlertDialog.getLatestAlertDialog();
        ((TextView)find(form.getWindow(),"Ada")).setText("Ada edited");
        find(form.getWindow(),Texts.get(R.string.own_profile_photo)).performClick();
        assertEquals(5104,host.picker);
        screen.pause().stop();
        idle();
        assertFalse(form.isShowing());
        assertEquals("close",host.profileCommand.optString("action"));
        android.net.Uri uri=android.net.Uri.parse("content://fixture/photo");
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(32,32,android.graphics.Bitmap.Config.ARGB_8888);
        image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,bytes);
        image.recycle();
        Shadow.<ShadowContentResolver>extract(host.getContentResolver()).registerInputStream(uri,
                new java.io.ByteArrayInputStream(bytes.toByteArray()));
        screen.restart().start();
        host.onActivityResult(host.picker,Activity.RESULT_OK,new Intent().setData(uri));
        screen.resume();
        idle();
        assertEquals("close",host.profileCommand.optString("action"));
        unlock();
        response(true);
        AlertDialog resumed=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(form,resumed);
        assertTrue(resumed.isShowing());
        assertTrue(secure(resumed.getWindow()));
        find(resumed.getWindow(),"Ada edited");
        for(int i=0;i<200 && !"photo".equals(host.profileCommand.optString("action"));i++){
            Thread.sleep(10);
            idle();
        }
        assertEquals("photo",host.profileCommand.optString("action"));
        assertNotEquals(session,host.profileCommand.optLong("session"));
        assertEquals(123,host.profileCommand.optLong("owner"));
        java.io.File selected=new java.io.File(host.profileCommand.optString("file"));
        try{assertTrue(selected.isFile());}finally{UploadFile.discardDraft(host,selected);}
    }

    @Test public void pausingClosesDialogsAndHidesChatEvenBeforeStop(){
        launch(true);
        unlock();
        response(true);
        chat();
        FrameLayout root=ReflectionHelpers.getField(host,"root");
        assertTrue(root.isShown());
        new AppSettings(host).show(true);
        AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(secure(settings.getWindow()));
        screen.pause();
        idle();
        assertFalse(settings.isShowing());
        assertFalse(root.isShown());
        assertFalse(host.connectionScope(host.client.slot(),host.client.epoch()));
        screen.resume();
        idle();
        assertFalse(root.isShown());
        unlock();
        response(true);
        assertTrue(root.isShown());
        assertEquals(2,host.attaches);
    }

    @Test public void enablingAndDisablingBothNeedSystemAuthenticationAndNeverOverrideSecretMode(){
        launch(false);
        chat();
        assertEquals(1,host.attaches);
        assertFalse(secure(host.getWindow()));
        change(true);
        assertEquals(1,host.attempts);
        response(false);
        assertFalse(prefs.getBoolean(SETTING,false));
        change(true);
        response(true);
        assertTrue(prefs.getBoolean(SETTING,false));
        assertTrue(secure(host.getWindow()));
        change(false);
        response(false);
        assertTrue(prefs.getBoolean(SETTING,false));
        host.onEvent(obj("event","history","generation",7,"chat",obj("id",78,"title","Секрет","secret",3),
                "items",new JSONArray()));
        change(false);
        response(true);
        assertFalse(prefs.getBoolean(SETTING,true));
        assertTrue(secure(host.getWindow()));
        chat();
        assertFalse(secure(host.getWindow()));
    }

    @Test public void removedDeviceCredentialNeverUnlocksOrClearsThePreference(){
        secureDevice(false);
        launch(true);
        find(host.getWindow(),"Разблокировать").performClick();
        idle();
        assertEquals(0,host.attempts);
        assertEquals(0,host.attaches);
        assertTrue(prefs.getBoolean(SETTING,false));
        secureDevice(true);
        unlock();
        secureDevice(false);
        response(true);
        assertEquals(0,host.attaches);
        assertTrue(prefs.getBoolean(SETTING,false));
    }

    @Test public void activityLaunchedByUpdateNotificationIsAlsoProtected(){
        prefs.edit().putBoolean(SETTING,true).apply();
        ActivityController<ReleaseUpdatesTest.Offline> other=Robolectric.buildActivity(
                ReleaseUpdatesTest.Offline.class,new Intent().putExtra("check",true)).setup();
        ReleaseUpdatesTest.Offline updater=other.get();
        try{
            assertNull(updater.pending);
            assertTrue(secure(updater.getWindow()));
            find(updater.getWindow(),"Разблокировать").performClick();
            ShadowActivity.IntentForResult challenge=Shadow.<ShadowActivity>extract(updater).getNextStartedActivityForResult();
            assertNotNull(challenge);
            assertEquals("test.CONFIRM",challenge.intent.getAction());
            Shadow.<ShadowActivity>extract(updater).receiveResult(challenge.intent,Activity.RESULT_OK,null);
            idle();
            assertNotNull(updater.pending);
            other.pause().stop().start().resume().visible();
            find(updater.getWindow(),"Разблокировать");
        } finally {other.pause().stop().destroy();}
    }
}
