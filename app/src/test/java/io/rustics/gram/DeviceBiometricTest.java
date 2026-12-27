package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;
import java.util.ArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,shadows=DeviceBiometricTest.Prompt.class)
public class DeviceBiometricTest {
    private static final String SETTING="security.deviceLock";
    private ActivityController<DeviceLockTest.Host> screen;
    private DeviceLockTest.Host host;
    private Context app;

    @Implements(BiometricPrompt.class)
    public static class Prompt {
        @RealObject BiometricPrompt prompt;
        static BiometricPrompt.AuthenticationCallback callback;
        static CancellationSignal signal;
        static int methods;
        @Implementation public void authenticate(CancellationSignal cancel,Executor executor,
                BiometricPrompt.AuthenticationCallback result){
            signal=cancel;
            callback=result;
            methods=ReflectionHelpers.callInstanceMethod(prompt,"getAllowedAuthenticators");
        }
    }

    @Before public void init(){
        app=RuntimeEnvironment.getApplication();
        AppSettings.preferences(app).edit().putBoolean(SETTING,true).apply();
        Shadow.<ShadowKeyguardManager>extract(app.getSystemService(KeyguardManager.class)).setIsDeviceSecure(true);
        Prompt.signal=null;
        Prompt.callback=null;
        screen=Robolectric.buildActivity(DeviceLockTest.Host.class).setup();
        host=screen.get();
        ShadowLooper.idleMainLooper();
    }

    @After public void cleanup(){
        if(screen!=null)screen.pause().stop().destroy();
        AppSettings.preferences(app).edit().remove(SETTING).apply();
        Prompt.callback=null;
        Prompt.signal=null;
    }

    private BiometricPrompt.AuthenticationCallback request(){
        ArrayList<View> buttons=new ArrayList<>();
        host.getWindow().getDecorView().findViewsWithText(buttons,"Разблокировать",View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1,buttons.size());
        assertTrue(buttons.get(0) instanceof Button);
        buttons.get(0).performClick();
        assertNotNull(Prompt.callback);
        assertEquals(BiometricManager.Authenticators.BIOMETRIC_STRONG
                |BiometricManager.Authenticators.DEVICE_CREDENTIAL,Prompt.methods);
        return Prompt.callback;
    }
    private void success(BiometricPrompt.AuthenticationCallback callback){
        callback.onAuthenticationSucceeded(ReflectionHelpers.callConstructor(BiometricPrompt.AuthenticationResult.class,
                ReflectionHelpers.ClassParameter.from(BiometricPrompt.CryptoObject.class,null),
                ReflectionHelpers.ClassParameter.from(int.class,BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC)));
        ShadowLooper.idleMainLooper();
    }

    @Test @Config(sdk={34,35}) public void onlyActiveSystemChallengeCanRevealTheClient(){
        assertEquals(0,host.attaches);
        BiometricPrompt.AuthenticationCallback old=request();
        host.onActivityResult(0x3900,Activity.RESULT_OK,new Intent());
        assertEquals(0,host.attaches);
        old.onAuthenticationFailed();
        assertEquals(0,host.attaches);
        old.onAuthenticationError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,"cancel");
        assertEquals(0,host.attaches);
        BiometricPrompt.AuthenticationCallback current=request();
        assertNotSame(old,current);
        success(old);
        assertEquals(0,host.attaches);
        success(current);
        assertEquals(1,host.attaches);
        screen.pause().stop().start().resume().visible();
        success(current);
        assertEquals(1,host.attaches);
        request();
        CancellationSignal signal=Prompt.signal;
        screen.pause().stop().destroy();
        screen=null;
        assertTrue(signal.isCanceled());
        success(Prompt.callback);
        assertEquals(1,host.attaches);
    }

    @Test public void screenLockBetweenRequestAndSuccessRejectsTheGrant(){
        BiometricPrompt.AuthenticationCallback callback=request();
        ShadowKeyguardManager manager=Shadow.extract(host.getSystemService(KeyguardManager.class));
        manager.setIsDeviceLocked(true);
        success(callback);
        assertEquals(0,host.attaches);
        manager.setIsDeviceLocked(false);
        success(request());
        assertEquals(1,host.attaches);
    }

    @Test public void alertActionsAreUnavailableWhileLockedAndPreviousChoiceIsPreserved(){
        success(request());
        String key="notificationMode."+host.client.slot();
        AppSettings.preferences(host).edit().putInt(key,AlertCommand.ACTIONS).apply();
        AlertCommand.chooseMode(host);
        AlertDialog explanation=ShadowAlertDialog.getLatestAlertDialog();
        assertNull(explanation.getListView());
        assertEquals(AlertCommand.HIDDEN,AlertCommand.mode(host,host.client.slot()));
        assertEquals(AlertCommand.ACTIONS,AppSettings.preferences(host).getInt(key,0));
    }

    @Test public void delayedBackgroundSuccessAndSavedStateCannotOpenTheScreen(){
        BiometricPrompt.AuthenticationCallback callback=request();
        screen.pause().stop();
        success(callback);
        ShadowLooper.idleMainLooper(5,TimeUnit.SECONDS);
        screen.start().resume().visible();
        assertEquals(0,host.attaches);
        success(request());
        Bundle state=new Bundle();
        screen.pause().saveInstanceState(state).stop().destroy();
        assertFalse(state.containsKey("android:viewHierarchyState"));
        screen=Robolectric.buildActivity(DeviceLockTest.Host.class).create(state).start().restoreInstanceState(state)
                .resume().visible();
        host=screen.get();
        assertEquals(0,host.attaches);
        assertNotNull(request());
    }

    @Test public void dialogsWaitingForShowCannotReturnAboveLockAndPreferencesStayLocal()throws Exception{
        success(request());
        AlertDialog stale=Dialogs.alert(host).setTitle("Private").create();
        screen.pause().stop().start().resume().visible();
        stale.show();
        AlertDialog late=Dialogs.alert(host).setTitle("Delayed").show();
        for(AlertDialog dialog:new AlertDialog[]{stale,late}){
            WindowManager.LayoutParams p=dialog.getWindow().getAttributes();
            assertTrue((p.flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
            assertEquals(0f,p.alpha,0f);
        }
        ShadowLooper.idleMainLooper();
        assertFalse(stale.isShowing());
        assertFalse(late.isShowing());
        String doc=new String(SettingsFile.snapshot(AppSettings.preferences(host),null).encode(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(doc.contains(SETTING));
    }
}
