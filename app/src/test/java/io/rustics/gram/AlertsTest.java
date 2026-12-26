package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.service.notification.StatusBarNotification;
import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowPendingIntent;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AlertsTest {
    private Application app;
    private NotificationManager manager;
    private Alerts alerts;

    @Before public void setup() {
        app = RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        manager = app.getSystemService(NotificationManager.class);
        alerts = new Alerts(app);
    }

    private JSONObject event(int group, int count, boolean added, boolean silent) throws Exception {
        return new JSONObject().put("event", "alert").put("group", group)
                .put("count", count).put("added", added).put("silent", silent);
    }

    @Test public void showsGenericTextAndQuietChannelThenRemoves() throws Exception {
        alerts.update(event(12, 3, true, true));
        StatusBarNotification[] active = manager.getActiveNotifications();
        assertEquals(1, active.length);
        Notification n = active[0].getNotification();
        assertEquals("Новые сообщения", n.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals("local_messages_quiet", n.getChannelId());
        assertEquals(MainActivity.class.getName(),
                Shadow.<ShadowPendingIntent>extract(n.contentIntent).getSavedIntent().getComponent().getClassName());
        alerts.update(event(12, 0, false, false));
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void limitsOwnNotificationsAndPreservesOthers() throws Exception {
        manager.createNotificationChannel(new NotificationChannel("other", "Other",
                NotificationManager.IMPORTANCE_LOW));
        manager.notify("other", 17, new Notification.Builder(app, "other")
                .setSmallIcon(android.R.drawable.ic_dialog_email).build());
        for (int i = 1; i <= 12; i++) alerts.update(event(i, 1, true, false));
        assertEquals(9, manager.getActiveNotifications().length);
        new Alerts(app).clear();
        StatusBarNotification[] remaining = manager.getActiveNotifications();
        assertEquals(1, remaining.length);
        assertEquals("other", remaining[0].getTag());
    }

    @Test public void doesNotNotifyWithoutPermissionOrForUnknownRemoval() throws Exception {
        Shadow.<ShadowApplication>extract(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        alerts.update(event(1, 1, true, false));
        assertEquals(0, manager.getActiveNotifications().length);
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        alerts.update(event(1, 2, false, false));
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void repeatedNotificationDoesNotAlertAgainButNewIdWithSameCountDoes() throws Exception {
        JSONObject first = event(21, 1, true, false).put("ids", new JSONArray().put(101));
        alerts.update(first);
        Notification shown = manager.getActiveNotifications()[0].getNotification();
        alerts.update(first);
        assertSame(shown, manager.getActiveNotifications()[0].getNotification());

        alerts.update(event(21, 1, true, false).put("ids", new JSONArray().put(102)));
        assertNotSame(shown, manager.getActiveNotifications()[0].getNotification());
    }

    @Test public void restoringAnActiveNotificationDoesNotAlertAgain() throws Exception {
        JSONObject first = event(22, 1, true, false).put("ids", new JSONArray().put(201));
        alerts.update(first);
        Notification shown = manager.getActiveNotifications()[0].getNotification();
        new Alerts(app).update(first);
        assertSame(shown, manager.getActiveNotifications()[0].getNotification());
    }

    @Test public void switchingAccountsRemovesOldAlertsEvenWhenIdsAreReused() throws Exception {
        Push.prefs(app).edit().putInt("slot", 1).apply();
        alerts.update(event(23, 1, true, false).put("ids", new JSONArray().put(301)));
        Push.prefs(app).edit().putInt("slot", 2).apply();
        alerts.update(event(24, 1, true, false).put("ids", new JSONArray().put(301)));
        StatusBarNotification[] active = manager.getActiveNotifications();
        assertEquals(1, active.length);
        assertEquals("rustics.message.24", active[0].getTag());
    }
}
