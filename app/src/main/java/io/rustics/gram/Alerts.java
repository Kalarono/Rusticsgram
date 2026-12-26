package io.rustics.gram;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import java.util.LinkedHashMap;
import org.json.JSONObject;

/** Local, process-lifetime message alerts. No conversation data is stored. */
public final class Alerts {
    private static final String PREFIX = "rustics.message.";
    private static final String CHANNEL = "local_messages";
    private static final String QUIET = "local_messages_quiet";
    private static final int ID = 8241;
    private static final int LIMIT = 8;
    private final Context context;
    private final NotificationManager manager;
    private final LinkedHashMap<Integer, Boolean> groups = new LinkedHashMap<>();
    private boolean channelsCreated;

    public Alerts(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(NotificationManager.class);
    }

    private static String tag(int group) { return PREFIX + group; }
    private static Integer ownGroup(StatusBarNotification item) {
        String tag = item.getTag();
        if (item.getId() != ID || tag == null || !tag.startsWith(PREFIX)) return null;
        try { return Integer.valueOf(tag.substring(PREFIX.length())); }
        catch (NumberFormatException ignored) { return null; }
    }
    private boolean allowed() {
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        return Build.VERSION.SDK_INT < 24 || manager.areNotificationsEnabled();
    }
    private void channels() {
        if (Build.VERSION.SDK_INT < 26 || channelsCreated) return;
        NotificationChannel normal = new NotificationChannel(CHANNEL, Texts.get(R.string.ui_messages),
                NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel quiet = new NotificationChannel(QUIET, Texts.get(R.string.ui_silent_messages),
                NotificationManager.IMPORTANCE_LOW);
        quiet.setSound(null, null);
        quiet.enableVibration(false);
        manager.createNotificationChannel(normal);
        manager.createNotificationChannel(quiet);
        channelsCreated = true;
    }
    private void remove(int group) {
        groups.remove(group);
        if (manager != null) manager.cancel(tag(group), ID);
    }

    public void update(JSONObject event) {
        if (event == null || !"alert".equals(event.optString("event"))
                || !event.has("group") || !event.has("count")) return;
        int group = event.optInt("group");
        int count = event.optInt("count");
        if (count <= 0) { remove(group); return; }
        boolean added = event.optBoolean("added");
        if (!added) return;
        if (!allowed()) return;
        boolean silent = event.optBoolean("silent");
        try {
            channels();
            if (groups.containsKey(group) && groups.get(group) != silent) manager.cancel(tag(group), ID);
            String title = count == 1 ? Texts.get(R.string.ui_new_message) : Texts.get(R.string.ui_new_messages);
            Intent open = new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent content = PendingIntent.getActivity(context, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, silent ? QUIET : CHANNEL)
                    : new Notification.Builder(context);
            builder.setSmallIcon(R.drawable.ic_notify).setContentTitle(title)
                    .setContentIntent(content).setAutoCancel(true).setShowWhen(false);
            if (Build.VERSION.SDK_INT < 26 && !silent)
                builder.setDefaults(Notification.DEFAULT_SOUND);
            manager.notify(tag(group), ID, builder.build());
            groups.remove(group);
            groups.put(group, silent);
            while (groups.size() > LIMIT) remove(groups.keySet().iterator().next());
        } catch (SecurityException ignored) {
            // Permission may have been revoked since the check.
        }
    }

    public void clear() {
        if (manager != null) {
            for (StatusBarNotification item : manager.getActiveNotifications()) {
                Integer group = ownGroup(item);
                if (group != null) manager.cancel(tag(group), ID);
            }
        }
        groups.clear();
    }
}
