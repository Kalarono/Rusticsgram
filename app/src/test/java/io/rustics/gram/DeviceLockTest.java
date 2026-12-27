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
        int attaches,request,attempts;
        @Override public void startActivityForResult(Intent intent,int code){
            if("test.CONFIRM".equals(intent.getAction())){request=code;attempts++;return;}
            super.startActivityForResult(intent,code);
        }
        @Override void connect(){
            if(++attaches==1)super.connect();
            else client.attach(this);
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
                obj("id",77,"title","Личный чат","user",42,"write",true),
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
