package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class DevicesTest {
    public static class Host extends ScreenTest.OfflineActivity {
        String command;
        JSONObject fields;
        @Override void cmd(String command,Object... fields) {
            if (command.startsWith("devices")) {
                this.command=command;
                this.fields=Native.obj(fields);
            } else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Devices devices;
    private Host start() {
        controller=Robolectric.buildActivity(Host.class).setup();
        return controller.get();
    }
    @After public void stop() {
        if (devices != null) devices.close();
        if (controller != null) controller.pause().stop().destroy();
    }
    @Test public void openingRequestsSessionsWithScopeToken() {
        Host host=start();
        host.onEvent(Native.obj("event","auth","stage","Ready"));
        devices=new Devices(host);
        devices.show();
        assertEquals("devicesOpen",host.command);
        assertTrue(host.fields.optLong("token")>0);
    }

    private static Button button(View view, String title) {
        if (view instanceof Button && title.contentEquals(((Button)view).getText())) return (Button)view;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) {
                Button found=button(group.getChildAt(i),title);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void onlyAnotherSessionOffersTerminationAndRequiresConfirmation() {
        Host host=start();
        host.onEvent(Native.obj("event","auth","stage","Ready"));
        devices=new Devices(host);
        devices.show();
        long token=host.fields.optLong("token");
        JSONArray rows=new JSONArray();
        rows.put(Native.obj("index",0,"current",true,"device","Phone"));
        rows.put(Native.obj("index",1,"current",false,"device","Tablet"));
        devices.event(Native.obj("event","devices","token",token,"phase","list","revision",5,"sessions",rows));
        AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();
        Button terminate=button(list.getWindow().getDecorView(),Texts.get(R.string.devices_terminate));
        assertNotNull(terminate);
        terminate.performClick();
        assertEquals("devicesSelect",host.command);
        assertEquals(1,host.fields.optInt("index"));
        assertEquals(5,host.fields.optLong("revision"));
        devices.event(Native.obj("event","devices","token",token,"phase","confirm","action",7,"device","Tablet"));
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("devicesSelect",host.command);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("devicesConfirm",host.command);
        assertEquals(7,host.fields.optLong("action"));
    }
}
