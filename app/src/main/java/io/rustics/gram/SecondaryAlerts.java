package io.rustics.gram;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** Generic, local-only alerts for the currently selected secondary profile. */
final class SecondaryAlerts {
    static final String ACTION = "io.rustics.gram.SECONDARY";
    private static final String PREFIX = "rustics.secondary.";
    private static final String SLOT = "rustics.secondary.slot";
    private static final String TOKEN = "rustics.secondary.token";
    private static final String IDS = "rustics.secondary.ids";
    private static final int ID = 8242;
    private static final int LIMIT = 4;
    private static final int SEEN_LIMIT = 512;
    private static final int GROUP_ID_LIMIT = 64;

    private final Context context;
    private final NotificationManager manager;
    private final LinkedHashMap<Long, LinkedHashSet<Long>> groups = new LinkedHashMap<>();
    private final LinkedHashSet<Long> seen = new LinkedHashSet<>();
    private int slot;
    private long token;
    private boolean channelsCreated;

    SecondaryAlerts(Context context) {
        this.context = context.getApplicationContext();
        manager = this.context.getSystemService(NotificationManager.class);
    }

    private static String tag(long group) { return PREFIX + group; }

    private static Long ownGroup(StatusBarNotification item) {
        String tag = item.getTag();
        if (item.getId() != ID || tag == null || !tag.startsWith(PREFIX)) return null;
        try {
            long group = Long.parseLong(tag.substring(PREFIX.length()));
            return tag.equals(tag(group)) ? group : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    boolean allowed() {
        return manager != null
                && (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                && (Build.VERSION.SDK_INT < 24 || manager.areNotificationsEnabled());
    }

    private void channels() {
        if (Build.VERSION.SDK_INT < 26 || channelsCreated) return;
        NotificationChannel normal = AlertChannel.MESSAGES.create(NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel quiet = AlertChannel.QUIET.create(NotificationManager.IMPORTANCE_LOW);
        quiet.setSound(null, null);
        quiet.enableVibration(false);
        manager.createNotificationChannel(normal);
        manager.createNotificationChannel(quiet);
        channelsCreated = true;
    }

    private void remove(long group) {
        groups.remove(group);
        if (manager != null) manager.cancel(tag(group), ID);
    }

    private void select(int selectedSlot, long selectedToken) {
        if (slot == selectedSlot && token == selectedToken) return;
        if (slot != 0) clear();
        slot = selectedSlot;
        token = selectedToken;
        if (manager == null) return;
        StatusBarNotification[] active = manager.getActiveNotifications();
        Arrays.sort(active, (a,b) -> Long.compare(a.getPostTime(),b.getPostTime()));
        for (StatusBarNotification item : active) {
            Long group = ownGroup(item);
            if (group == null) continue;
            Bundle extras = item.getNotification().extras;
            if (extras == null || extras.getInt(SLOT) != slot || extras.getLong(TOKEN) != token) {
                manager.cancel(tag(group), ID);
                continue;
            }
            LinkedHashSet<Long> ids = new LinkedHashSet<>();
            long[] saved = extras.getLongArray(IDS);
            if (saved != null) for (long id : saved) if (id != 0) {
                ids.add(id);
                seen.add(id);
            }
            groups.put(group, ids);
        }
        trimSeen();
        while (groups.size() > LIMIT) remove(groups.keySet().iterator().next());
    }

    private void trimSeen() {
        while (seen.size() > SEEN_LIMIT) seen.remove(seen.iterator().next());
    }

    private PendingIntent open() {
        // Intent identity includes the profile generation, so updating a new profile
        // cannot rewrite an older notification's pending intent.
        Uri identity = new Uri.Builder().scheme("rustics-secondary").authority("open")
                .appendPath(Integer.toString(slot)).appendPath(Long.toString(token)).build();
        Intent intent = new Intent(context, MainActivity.class).setAction(ACTION).setData(identity)
                .putExtra("secondarySlot", slot).putExtra("secondaryToken", token)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    void update(int selectedSlot, long selectedToken, JSONObject alert) {
        if (alert == null || !"secondaryAlert".equals(alert.optString("event"))
                || selectedSlot <= 0 || selectedToken == 0
                || !alert.has("slot") || !alert.has("token")
                || alert.optInt("slot") != selectedSlot || alert.optLong("token") != selectedToken
                || !alert.has("group") || !alert.has("count")) return;
        try {
            select(selectedSlot, selectedToken);
            long group = alert.optLong("group");
            long count = alert.optLong("count");
            if (count <= 0) { remove(group); return; }
            if (alert.optBoolean("reset")) remove(group);
            LinkedHashSet<Long> saved = groups.containsKey(group)
                    ? new LinkedHashSet<>(groups.get(group)) : new LinkedHashSet<>();
            boolean changed = false;
            JSONArray removed = alert.optJSONArray("removedIds");
            if (removed != null) for (int i = 0; i < removed.length(); i++) {
                changed |= saved.remove(removed.optLong(i));
            }
            if (!alert.optBoolean("added") && !changed) return;

            JSONArray ids = alert.optJSONArray("ids");
            JSONArray audible = alert.optJSONArray("audibleIds");
            LinkedHashSet<Long> sounds = new LinkedHashSet<>();
            if (audible != null) for (int i = 0; i < audible.length(); i++) {
                long id = audible.optLong(i);
                if (id != 0) sounds.add(id);
            }
            LinkedHashSet<Long> fresh = new LinkedHashSet<>();
            boolean freshSound = false;
            if (alert.optBoolean("added") && ids != null) for (int i = 0; i < ids.length(); i++) {
                long id = ids.optLong(i);
                if (id == 0 || seen.contains(id)) continue;
                fresh.add(id);
                freshSound |= sounds.contains(id);
            }
            if (fresh.isEmpty()) {
                if (!changed) return;
                if (saved.isEmpty()) { remove(group); return; }
                // Reading another message must not bring a user-dismissed card back.
                boolean posted = false;
                for (StatusBarNotification item : manager.getActiveNotifications()) {
                    if (Long.valueOf(group).equals(ownGroup(item))) { posted = true; break; }
                }
                if (!posted) { groups.remove(group); return; }
            }
            if (!allowed()) return;
            boolean silent = fresh.isEmpty() || alert.optBoolean("silent") || (audible != null && !freshSound);
            channels();
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, silent ? AlertChannel.QUIET.id : AlertChannel.MESSAGES.id)
                    : new Notification.Builder(context);
            saved.addAll(fresh);
            while (saved.size() > GROUP_ID_LIMIT) saved.remove(saved.iterator().next());
            long[] savedIds = new long[saved.size()];
            int index = 0;
            for (long id : saved) savedIds[index++] = id;
            Bundle extras = new Bundle();
            extras.putInt(SLOT, slot);
            extras.putLong(TOKEN, token);
            extras.putLongArray(IDS, savedIds);
            builder.addExtras(extras).setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle(Texts.get(count == 1 ? R.string.ui_new_message : R.string.ui_new_messages))
                    .setContentText("Rusticsgram").setContentIntent(open()).setAutoCancel(true)
                    .setShowWhen(false).setOnlyAlertOnce(fresh.isEmpty())
                    .setVisibility(Notification.VISIBILITY_SECRET).setLocalOnly(true);
            if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
            if (Build.VERSION.SDK_INT < 26 && !silent) builder.setDefaults(Notification.DEFAULT_SOUND);
            // Android cannot change a posted notification's channel in place.
            if (groups.containsKey(group)) {
                for (StatusBarNotification item : manager.getActiveNotifications()) {
                    Long existing = ownGroup(item);
                    if (existing != null && group == existing
                            && Build.VERSION.SDK_INT >= 26
                            && !java.util.Objects.equals(item.getNotification().getChannelId(),
                                    silent ? AlertChannel.QUIET.id : AlertChannel.MESSAGES.id)) {
                        manager.cancel(tag(group), ID);
                        break;
                    }
                }
            }
            manager.notify(tag(group), ID, builder.build());
            seen.addAll(fresh);
            trimSeen();
            groups.remove(group);
            groups.put(group, saved);
            while (groups.size() > LIMIT) remove(groups.keySet().iterator().next());
        } catch (RuntimeException unavailable) {
            // Notification service or permission can change while the event is processed.
        }
    }

    void clear() {
        try {
            if (manager != null) for (StatusBarNotification item : manager.getActiveNotifications()) {
                Long group = ownGroup(item);
                if (group != null) manager.cancel(tag(group), ID);
            }
        } catch (RuntimeException unavailable) {
            // The notification service may be unavailable.
        } finally {
            groups.clear();
            seen.clear();
            slot = 0;
            token = 0;
        }
    }
}
