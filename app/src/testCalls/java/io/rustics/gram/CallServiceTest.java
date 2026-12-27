package io.rustics.gram;

import android.app.Activity;
import android.app.Notification;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPendingIntent;
import org.robolectric.shadows.ShadowService;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class CallServiceTest {
    @Test public void aNewScreenKeepsTheSameCallOwner(){
        org.robolectric.android.controller.ActivityController<ScreenTest.OfflineActivity> screen=
                Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        try{
            Calls owner=screen.get().calls;
            screen.recreate();
            assertSame(owner,screen.get().calls);
        }finally{screen.pause().stop().destroy();}
    }

    @Test public void delayedHangupCannotStopTheNextCall(){
        Activity activity=Robolectric.buildActivity(Activity.class).setup().get();
        Calls owner=new Calls(activity,new Calls.Sink(){
            public void send(JSONObject o){fail("Unexpected network command");}
            public void error(String text){fail(text);}
        });
        // Only exercise the Android service. No WebRTC session or microphone is started.
        CallService service=Robolectric.buildService(CallService.class).create().get();
        CallService.start(owner,activity);
        try {
            long token=ReflectionHelpers.getStaticField(CallService.class,"token");
            service.onStartCommand(new Intent().putExtra("token",token),0,1);
            ShadowService shadow=Shadow.extract(service);
            Notification n=shadow.getLastForegroundNotification();
            assertNotNull(n);
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,service.getForegroundServiceType());
            assertEquals("Завершить",n.actions[0].title.toString());
            Intent end=Shadow.<ShadowPendingIntent>extract(n.actions[0].actionIntent).getSavedIntent();
            service.onStartCommand(new Intent(end).putExtra("token",token-1),0,2);
            assertFalse(shadow.isStoppedBySelf());
            assertSame(owner,ReflectionHelpers.getStaticField(CallService.class,"owner"));
            service.onStartCommand(end,0,3);
            assertTrue(shadow.isStoppedBySelf());
            assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
        } finally {
            CallService.finish(owner,activity);
            service.onDestroy();
            activity.finish();
        }
    }
}
