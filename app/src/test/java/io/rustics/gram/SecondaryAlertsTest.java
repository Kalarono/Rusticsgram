package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.service.notification.StatusBarNotification;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowPendingIntent;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SecondaryAlertsTest {
    private Application app;
    private NotificationManager manager;
    private SecondaryAlerts alerts;

    @Before public void setup() {
        app = RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        manager = app.getSystemService(NotificationManager.class);
        alerts = new SecondaryAlerts(app);
    }

    private JSONObject event(int slot, long token, int group, int count, int id, boolean silent)
            throws Exception {
        return new JSONObject().put("event", "secondaryAlert").put("slot", slot)
                .put("token", token).put("group", group).put("count", count)
                .put("added", count > 0).put("silent", silent)
                .put("ids", new JSONArray().put(id))
                .put("audibleIds", new JSONArray().put(silent ? 0 : id));
    }

    private Intent intent(Notification n) {
        return Shadow.<ShadowPendingIntent>extract(n.contentIntent).getSavedIntent();
    }

    @Test public void showsOnlyGenericPrivateContentAndDistinctProfileIntents() throws Exception {
        JSONObject data = event(2, 91L, 7, 2, 101, true)
                .put("title", "Private name").put("text", "Secret text")
                .put("target", new JSONObject().put("ticket", 9));
        alerts.update(2, 91L, data);
        Notification n = manager.getActiveNotifications()[0].getNotification();
        assertEquals(Texts.get(R.string.ui_new_messages), n.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals("Rusticsgram", n.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertEquals(Notification.VISIBILITY_SECRET, n.visibility);
        assertTrue((n.flags & Notification.FLAG_LOCAL_ONLY) != 0);
        assertTrue(n.actions == null || n.actions.length == 0);
        assertEquals(AlertChannel.QUIET.id, n.getChannelId());
        Intent old = intent(n);
        assertEquals(SecondaryAlerts.ACTION, old.getAction());
        assertEquals(MainActivity.class.getName(), old.getComponent().getClassName());
        assertEquals(2, old.getIntExtra("secondarySlot", 0));
        assertEquals(91L, old.getLongExtra("secondaryToken", 0));
        assertTrue((old.getFlags() & Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0);
        assertTrue((old.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0);

        alerts.update(3, 92L, event(3, 92L, 7, 1, 101, false));
        Notification next = manager.getActiveNotifications()[0].getNotification();
        assertEquals(92L, intent(next).getLongExtra("secondaryToken", 0));
        assertEquals(91L, old.getLongExtra("secondaryToken", 0));
        assertNotEquals(old.getData(), intent(next).getData());
        assertEquals(AlertChannel.MESSAGES.id, next.getChannelId());
    }

    @Test public void partialReadUpdatesOnlyTheVisibleGroupAndNeverReplaysTheSound() throws Exception {
        alerts.update(2, 91L, event(2, 91L, 7, 1, 101, false));
        alerts.update(2, 91L, event(2, 91L, 7, 2, 102, false));
        JSONObject read = event(2, 91L, 7, 1, 0, true)
                .put("added", false).put("ids", new JSONArray())
                .put("removedIds", new JSONArray().put(101));
        alerts.update(2, 91L, read);
        StatusBarNotification[] active = manager.getActiveNotifications();
        assertEquals(1, active.length);
        Notification remaining = active[0].getNotification();
        assertEquals(Texts.get(R.string.ui_new_message), remaining.extras.getString(Notification.EXTRA_TITLE));
        assertEquals(0, remaining.defaults & Notification.DEFAULT_SOUND);
        assertEquals(AlertChannel.QUIET.id, remaining.getChannelId());
        // total_count may include unread notifications which are not active on the device.
        alerts.update(2, 91L, read.put("removedIds", new JSONArray().put(102)));
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void aReadDoesNotBringBackADismissedAlert() throws Exception {
        alerts.update(2, 91L, event(2, 91L, 7, 2, 102, true)
                .put("ids", new JSONArray().put(101).put(102)));
        StatusBarNotification old = manager.getActiveNotifications()[0];
        manager.cancel(old.getTag(), old.getId());
        alerts.update(2, 91L, event(2, 91L, 7, 1, 0, true).put("added", false)
                .put("ids", new JSONArray()).put("removedIds", new JSONArray().put(101)));
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void deduplicatesRemovesAndCapsGroups() throws Exception {
        JSONObject first = event(2, 91L, 1, 1, 101, false);
        alerts.update(2, 91L, first);
        Notification original = manager.getActiveNotifications()[0].getNotification();
        alerts.update(2, 91L, first);
        assertSame(original, manager.getActiveNotifications()[0].getNotification());
        alerts.update(2, 91L, event(2, 91L, 1, 1, 102, true));
        assertEquals(AlertChannel.QUIET.id, manager.getActiveNotifications()[0].getNotification().getChannelId());
        alerts.update(2, 91L, event(2, 91L, 1, 0, 0, false));
        assertEquals(0, manager.getActiveNotifications().length);
        alerts.update(2, 91L, first);
        assertEquals(0, manager.getActiveNotifications().length);
        for (int i = 2; i <= 8; i++) alerts.update(2, 91L, event(2, 91L, i, 1, 100 + i, false));
        assertEquals(4, manager.getActiveNotifications().length);
    }

    @Test public void clearRestoresIsolationAndDedupAfterProcessRestart() throws Exception {
        Alerts primary = new Alerts(app);
        primary.update(new JSONObject().put("event", "alert").put("group", 1)
                .put("count", 1).put("added", true));
        JSONObject first = event(2, 91L, 1, 1, 101, false);
        alerts.update(2, 91L, first);
        SecondaryAlerts restarted = new SecondaryAlerts(app);
        restarted.update(2, 91L, first);
        assertEquals(2, manager.getActiveNotifications().length);
        restarted.clear();
        StatusBarNotification[] remaining = manager.getActiveNotifications();
        assertEquals(1, remaining.length);
        assertNotEquals(SecondaryAlerts.ACTION, intent(remaining[0].getNotification()).getAction());
        restarted.update(2, 91L, first);
        assertEquals(2, manager.getActiveNotifications().length);
        primary.clear();
        assertEquals(1, manager.getActiveNotifications().length);
    }

    @Test public void keepsDistinctOpaqueIdsAndGroups() throws Exception {
        alerts.update(2, 91L, event(2, 91L, 1, 1, 101, false));
        JSONObject large = event(2, 91L, 1, 1, 101, false)
                .put("group", 4294967297L)
                .put("ids", new JSONArray().put(4294967397L))
                .put("audibleIds", new JSONArray().put(4294967397L));
        alerts.update(2, 91L, large);
        assertEquals(2, manager.getActiveNotifications().length);
        alerts.update(2, 91L, large.put("count", 0).put("added", false));
        assertEquals(1, manager.getActiveNotifications().length);
    }
    @Test public void ignoresPermissionAndMismatchedEvents() throws Exception {
        alerts.update(2, 91L, event(3, 91L, 1, 1, 101, false));
        alerts.update(2, 91L, event(2, 92L, 1, 1, 101, false));
        assertEquals(0, manager.getActiveNotifications().length);
        Shadow.<ShadowApplication>extract(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        alerts.update(2, 91L, event(2, 91L, 1, 1, 101, false));
        assertEquals(0, manager.getActiveNotifications().length);
    }
}
