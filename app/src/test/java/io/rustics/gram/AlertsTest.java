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

    @Test public void switchingLanguageRenamesOnlyExistingChannelsAndPreservesTheirSettings() throws Exception {
        alerts.update(event(12, 1, true, false));
        assertEquals("Сообщения", manager.getNotificationChannel("local_messages").getName());
        assertNull(manager.getNotificationChannel("playback"));
        try {
            language("en");
            assertEquals("Messages", manager.getNotificationChannel("local_messages").getName());
            assertNull(manager.getNotificationChannel("playback"));
            NotificationChannel quiet = manager.getNotificationChannel("local_messages_quiet");
            assertEquals("Silent messages", quiet.getName());
            assertNull(quiet.getSound());
            assertFalse(quiet.shouldVibrate());
            alerts.update(event(15, 2, true, true));
            assertEquals("Silent messages", manager.getNotificationChannel("local_messages_quiet").getName());

            for (String id : new String[]{"connection", "playback", "voice_calls", "incoming_voice_calls", "other"}) {
                NotificationChannel saved = new NotificationChannel(id, "Custom", NotificationManager.IMPORTANCE_MIN);
                saved.setSound(null, null);
                saved.setShowBadge(false);
                manager.createNotificationChannel(saved);
            }
            int count = manager.getNotificationChannels().size();
            language("ru");
            assertEquals("Сообщения", manager.getNotificationChannel("local_messages").getName());
            assertEquals("Тихие сообщения", manager.getNotificationChannel("local_messages_quiet").getName());
            assertEquals("Подключение Telegram", manager.getNotificationChannel("connection").getName());
            assertEquals("Музыка", manager.getNotificationChannel("playback").getName());
            assertEquals("Голосовые звонки", manager.getNotificationChannel("voice_calls").getName());
            assertEquals("Входящие звонки", manager.getNotificationChannel("incoming_voice_calls").getName());
            assertEquals("Custom", manager.getNotificationChannel("other").getName());
            assertEquals(count, manager.getNotificationChannels().size());
            NotificationChannel music = manager.getNotificationChannel("playback");
            assertEquals(NotificationManager.IMPORTANCE_MIN, music.getImportance());
            assertFalse(music.canShowBadge());
            assertNull(music.getSound());
        } finally {
            AppSettings.preferences(app).edit().remove("ui.language").apply();
            Texts.configure(app);
        }
    }

    private void language(String code) {
        AppSettings.preferences(app).edit().putString("ui.language", code).apply();
        Texts.configure(app);
    }

    private JSONObject targeted(int group,long ticket) throws Exception {
        return event(group,1,true,false).put("ids",new JSONArray().put(ticket))
                .put("target",Native.obj("title","Family","ticket",ticket,"reply",true));
    }

    @Test @Config(sdk={23,34}) public void onlyOptedInUnlockedAlertsOfferLocalActions() throws Exception {
        alerts.update(targeted(3,101));
        Notification generic=manager.getActiveNotifications()[0].getNotification();
        assertNull(generic.actions);
        assertEquals("Новое сообщение",generic.extras.getCharSequence(Notification.EXTRA_TITLE));
        alerts.clear();
        Push.prefs(app).edit().putInt("notificationMode.1",2).apply();
        alerts.update(targeted(3,102));
        Notification n=manager.getActiveNotifications()[0].getNotification();
        assertEquals(Notification.VISIBILITY_SECRET,n.visibility);
        assertTrue((n.flags & Notification.FLAG_LOCAL_ONLY)!=0);
        assertEquals("Family",n.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals(android.os.Build.VERSION.SDK_INT>=24?2:1,n.actions.length);
        for(Notification.Action action:n.actions){
            if(android.os.Build.VERSION.SDK_INT>=31)assertTrue(action.isAuthenticationRequired());
            android.content.Intent intent=Shadow.<ShadowPendingIntent>extract(action.actionIntent).getSavedIntent();
            assertNotNull(intent.getComponent());
            assertFalse(app.getPackageManager().getReceiverInfo(intent.getComponent(),0).exported);
            assertFalse(intent.toString().contains("Family"));
        }
        alerts.update(event(3,1,true,false).put("ids",new JSONArray().put(103)));
        Notification hidden=manager.getActiveNotifications()[0].getNotification();
        assertNull(hidden.actions);
        assertEquals("Новое сообщение",hidden.extras.getCharSequence(Notification.EXTRA_TITLE));
    }

    @Test public void repliesAreSingleUseAndLockedOrSupersededActionsAreIgnored() throws Exception {
        Push.prefs(app).edit().putInt("notificationMode.1",2).apply();
        alerts.update(targeted(3,321));
        Notification n=manager.getActiveNotifications()[0].getNotification();
        Notification.Action button=n.actions[1];
        android.content.Intent intent=Shadow.<ShadowPendingIntent>extract(button.actionIntent).getSavedIntent();
        android.os.Bundle results=new android.os.Bundle();
        results.putCharSequence(button.getRemoteInputs()[0].getResultKey(),"Привет");
        android.app.RemoteInput.addResultsToIntent(button.getRemoteInputs(),intent,results);
        assertNull(alerts.command(intent,2));
        org.robolectric.shadows.ShadowKeyguardManager lock=Shadow.extract(
                app.getSystemService(android.app.KeyguardManager.class));
        lock.setKeyguardLocked(true);
        assertNull(alerts.command(intent,1));
        lock.setKeyguardLocked(false);
        JSONObject request=alerts.command(intent,1);
        assertNotNull(request);
        assertEquals("quickAction",request.optString("cmd"));
        assertEquals("reply",request.optString("action"));
        assertEquals("Привет",request.optString("value"));
        assertEquals(321,request.optLong("ticket"));
        assertNull(alerts.command(intent,1));
        assertNull(alerts.command(Shadow.<ShadowPendingIntent>extract(n.actions[0].actionIntent).getSavedIntent(),1));
        alerts.update(targeted(3,322));
        Notification latest=manager.getActiveNotifications()[0].getNotification();
        android.content.Intent read=Shadow.<ShadowPendingIntent>extract(latest.actions[0].actionIntent).getSavedIntent();
        alerts.update(targeted(3,323));
        assertNull(alerts.command(read,1));
        alerts.clear();
        assertNull(alerts.command(read,1));
    }

    @Test public void newerAlertDoesNotFinishAnEarlierReadOrDisappearWithItsResult() throws Exception {
        Push.prefs(app).edit().putInt("notificationMode.1",2).apply();
        alerts.update(targeted(3,321));
        Notification first=manager.getActiveNotifications()[0].getNotification();
        android.content.Intent read=Shadow.<ShadowPendingIntent>extract(first.actions[0].actionIntent).getSavedIntent();
        JSONObject cmd=alerts.command(read,1);
        assertNotNull(cmd);
        assertEquals("read",cmd.optString("action"));
        int[] completed={0};
        alerts.watch(cmd,()->completed[0]++,new android.os.Handler(android.os.Looper.getMainLooper()));
        alerts.update(targeted(3,322));
        assertEquals(0,completed[0]);
        alerts.finish(Native.obj("event","quickResult","group",3,"ticket",321,"ok",true));
        assertEquals(1,completed[0]);
        Notification latest=manager.getActiveNotifications()[0].getNotification();
        assertNotSame(first,latest);
        read=Shadow.<ShadowPendingIntent>extract(latest.actions[0].actionIntent).getSavedIntent();
        assertEquals(322,alerts.command(read,1).optLong("ticket"));
    }

    @Test public void deviceLockHidesAlertTargetsAndRejectsPreviouslyIssuedActions() throws Exception {
        Push.prefs(app).edit().putInt("notificationMode.1",2).apply();
        alerts.update(targeted(3,321));
        Notification old=manager.getActiveNotifications()[0].getNotification();
        android.content.Intent read=Shadow.<ShadowPendingIntent>extract(old.actions[0].actionIntent).getSavedIntent();
        AppSettings.preferences(app).edit().putBoolean("security.deviceLock",true).apply();
        assertEquals(AlertCommand.HIDDEN,AlertCommand.mode(app,1));
        assertNull(alerts.command(read,1));
        alerts.update(targeted(3,322));
        Notification hidden=manager.getActiveNotifications()[0].getNotification();
        assertNull(hidden.actions);
        assertEquals("Новое сообщение",hidden.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertNull(alerts.command(read,1));
        AppSettings.preferences(app).edit().putBoolean("security.deviceLock",false).apply();
        assertEquals(AlertCommand.ACTIONS,AlertCommand.mode(app,1));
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
