package io.rustics.gram;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.os.SystemClock;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.shadows.ShadowLooper;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class IncomingCallTest {
    @org.junit.Before public void enable() {
        app.getSharedPreferences("private",0).edit().putBoolean("alerts",true).apply();
    }
    @Test public void turnedOffDoesNotRing() throws Exception {
        app.getSharedPreferences("private",0).edit().putBoolean("alerts",false).apply();
        Calls.backgroundUpdate(app, update(1,"callStatePending"));
        assertNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
    }
    private final Application app = RuntimeEnvironment.getApplication();
    private final NotificationManager manager = (NotificationManager) app.getSystemService(Application.NOTIFICATION_SERVICE);
    private JSONObject update(int id, String state) throws Exception {
        return new JSONObject().put("@type", "updateCall").put("call", new JSONObject()
                .put("id", id).put("user_id", 42).put("is_outgoing", false)
                .put("state", new JSONObject().put("@type", state)));
    }
    @After public void cleanup() { Calls.clearIncoming(app); }
    @Test public void deviceLockHidesCallerFromIncomingNotification() throws Exception {
        AppSettings.preferences(app).edit().putBoolean("security.deviceLock",true).apply();
        try {
            JSONObject incoming=update(1,"callStatePending").put("caller","Private caller");
            Calls.backgroundUpdate(app,incoming);
            Notification n=Shadow.<ShadowNotificationManager>extract(manager).getNotification(942);
            assertNotNull(n);
            assertNotEquals("Private caller",n.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertNotEquals("ID 42",n.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertNull(n.actions);
        } finally {
            AppSettings.preferences(app).edit().remove("security.deviceLock").apply();
        }
    }

    @Test public void incomingVideoNotifiesWithoutOpeningTheCameraOrShowingTheLockedCaller() throws Exception {
        AppSettings.preferences(app).edit().putBoolean("security.deviceLock",true).apply();
        try {
            JSONObject incoming=update(81,"callStatePending").put("caller","Private caller");
            incoming.getJSONObject("call").put("is_video",true);
            Calls.backgroundUpdate(app,incoming);
            Notification n=Shadow.<ShadowNotificationManager>extract(manager).getNotification(942);
            assertNotNull(n);
            assertEquals("Входящий видеозвонок",n.extras.getCharSequence(Notification.EXTRA_TITLE));
            assertEquals("Входящий видеозвонок",n.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT));
            assertNull(n.actions);
            Calls.backgroundUpdate(app,update(81,"callStateDiscarded"));
            assertNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
        } finally {
            AppSettings.preferences(app).edit().remove("security.deviceLock").apply();
        }
    }

    @Test public void incomingIsVisibleAndTerminalUpdateCancelsIt() throws Exception {
        Calls.backgroundUpdate(app, update(1, "callStatePending"));
        Notification n = Shadow.<ShadowNotificationManager>extract(manager).getNotification(942);
        assertNotNull(n);
        assertNotNull(n.contentIntent);
        assertEquals(1, n.actions.length);
        assertNotNull(manager.getNotificationChannel("incoming_voice_calls").getSound());
        Calls.backgroundUpdate(app, update(2, "callStateDiscarded"));
        assertNotNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
        Calls.backgroundUpdate(app, update(1, "callStateDiscarded"));
        assertNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
    }
    @Test public void timeoutAndClearRemoveNotification() throws Exception {
        Calls.backgroundUpdate(app, update(1, "callStatePending"));
        Shadow.<ShadowLooper>extract(android.os.Looper.getMainLooper()).idleFor(61, TimeUnit.SECONDS);
        assertNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
        Calls.backgroundUpdate(app, update(2, "callStatePending"));
        Calls.clearIncoming(app);
        assertNull(Shadow.<ShadowNotificationManager>extract(manager).getNotification(942));
    }
}
