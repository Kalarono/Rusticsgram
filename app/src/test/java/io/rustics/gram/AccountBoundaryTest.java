package io.rustics.gram;

import android.app.AlertDialog;
import android.widget.ListView;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AccountBoundaryTest {
    private final List<String> visible=new ArrayList<>();
    private final Native.Listener screen=e->visible.add(e.optString("event"));
    private Native client;

    @Before public void connectOffline(){
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        client=Native.get(RuntimeEnvironment.getApplication());
        ReflectionHelpers.setField(client,"started",true);
        client.attach(screen);
    }

    @After public void close(){
        client.detach(screen);
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
    }

    private void receive(JSONObject message){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,message),
            from(int.class,client.epoch()));
    }

    private static int option(AlertDialog dialog,String label){
        ListView choices=dialog.getListView();
        for(int i=0;i<choices.getCount();i++)if(label.equals(choices.getItemAtPosition(i)))return i;
        return -1;
    }
    private AlertDialog notificationMode(MainActivity host){
        host.toggleAlerts();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        int index=option(choices,Texts.get(R.string.alert_action_mode));
        assertTrue("No privacy option",index>=0);
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(index);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test public void notificationActionsRequireExplicitConsentFromTheActiveAccount(){
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        try {
            MainActivity host=controller.get();
            host.onEvent(obj("event","auth","stage","Ready"));
            host.onEvent(obj("event","me","id",123,"name","Me"));
            AlertDialog modes=notificationMode(host);
            assertEquals(0,modes.getListView().getCheckedItemPosition());
            Shadow.<ShadowAlertDialog>extract(modes).clickOnItem(2);
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(modes,confirm);
            host.onEvent(obj("event","me","id",456,"name","New"));
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            modes=notificationMode(host);
            assertEquals(0,modes.getListView().getCheckedItemPosition());
            Shadow.<ShadowAlertDialog>extract(modes).clickOnItem(2);
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(2,notificationMode(host).getListView().getCheckedItemPosition());
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void aDetachedReceiptIsNeverReplayedIntoTheSelectedAccount(){
        client.detach(screen);
        receive(obj("event","sent","chat",7,"token",3,"ok",true));
        client.change(2,false);
        client.attach(screen);
        assertTrue(visible.toString(),visible.isEmpty());
    }

    @Test public void delayedErrorCannotReopenThePreviousAccountWhileItIsClosing(){
        JSONObject history=obj("event","history","chat",obj("id",7));
        receive(history);
        assertEquals(java.util.Collections.singletonList("history"),visible);
        visible.clear();
        client.change(2,false);
        receive(obj("event","error","text","Ответ из предыдущего аккаунта"));
        receive(history);
        receive(obj("event","me","name","Прежний профиль"));
        client.detach(screen);
        client.attach(screen);
        assertTrue(visible.toString(),visible.isEmpty());
    }
}
