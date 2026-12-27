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
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import java.util.LinkedHashMap;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.LinkedHashSet;

/** Local, process-lifetime message alerts. No conversation data is stored. */
public final class Alerts {
    private static final String PREFIX = "rustics.message.";
    private static final String SLOT = "rustics.alert.slot";
    private static final String IDS = "rustics.alert.ids";
    private static final String SILENT = "rustics.alert.silent";
    private static final int ID = 8241;
    private static final int LIMIT = 8;
    private final Context context;
    private final NotificationManager manager;
    private final LinkedHashMap<Integer, Boolean> groups = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, AlertCommand.Target> targets = new LinkedHashMap<>();
    private final LinkedHashMap<Long, AlertCommand.Target> pending = new LinkedHashMap<>();
    private final LinkedHashMap<Integer, LinkedHashSet<Integer>> groupIds = new LinkedHashMap<>();
    private final LinkedHashSet<Integer> seen = new LinkedHashSet<>();
    private int slot;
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
        NotificationChannel normal = AlertChannel.MESSAGES.create(NotificationManager.IMPORTANCE_DEFAULT);
        NotificationChannel quiet = AlertChannel.QUIET.create(NotificationManager.IMPORTANCE_LOW);
        quiet.setSound(null, null);
        quiet.enableVibration(false);
        manager.createNotificationChannel(normal);
        manager.createNotificationChannel(quiet);
        channelsCreated = true;
    }
    private void remove(int group) {
        targets.remove(group);
        groups.remove(group);
        groupIds.remove(group);
        if (manager != null) manager.cancel(tag(group), ID);
    }

    private void selectSlot() {
        int selected = context.getSharedPreferences("private", Context.MODE_PRIVATE).getInt("slot", 1);
        if (slot == selected) return;
        if (slot != 0) clear();
        slot = selected;
        if (manager == null) return;
        for (StatusBarNotification item : manager.getActiveNotifications()) {
            Integer group = ownGroup(item);
            if (group == null) continue;
            Bundle extras = item.getNotification().extras;
            if (extras == null || extras.getInt(SLOT, 0) != selected) {
                manager.cancel(tag(group), ID);
                continue;
            }
            groups.put(group, extras.getBoolean(SILENT));
            LinkedHashSet<Integer> ids = new LinkedHashSet<>();
            int[] saved = extras.getIntArray(IDS);
            if (saved != null) for (int id : saved) { ids.add(id); seen.add(id); }
            groupIds.put(group, ids);
        }
    }

    public void update(JSONObject event) {
        if (event == null || !"alert".equals(event.optString("event"))
                || !event.has("group") || !event.has("count")) return;
        selectSlot();
        int group = event.optInt("group");
        int count = event.optInt("count");
        if (event.optBoolean("revoke") && targets.containsKey(group)) remove(group);
        if (count <= 0) { remove(group); return; }
        boolean added = event.optBoolean("added");
        if (!added) return;
        if (!allowed()) return;
        JSONArray ids = event.optJSONArray("ids");
        boolean silent = event.optBoolean("silent");
        if (ids != null) {
            JSONArray audible = event.optJSONArray("audibleIds");
            LinkedHashSet<Integer> sounds = new LinkedHashSet<>();
            if (audible != null) for (int i = 0; i < audible.length(); i++) sounds.add(audible.optInt(i));
            boolean fresh = false;
            boolean freshSound = false;
            for (int i = 0; i < ids.length(); i++) {
                Integer id = ids.optInt(i, 0);
                if (id == 0 || seen.contains(id)) continue;
                fresh = true;
                freshSound |= sounds.contains(id);
            }
            if (!fresh) return;
            if (audible != null && !freshSound) silent = true;
        }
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
                    ? new Notification.Builder(context, silent ? AlertChannel.QUIET.id : AlertChannel.MESSAGES.id)
                    : new Notification.Builder(context);
            LinkedHashSet<Integer> saved = new LinkedHashSet<>();
            if (groupIds.containsKey(group)) saved.addAll(groupIds.get(group));
            if (ids != null) for (int i = 0; i < ids.length(); i++) {
                int id = ids.optInt(i, 0);
                if (id != 0) saved.add(id);
            }
            while (saved.size() > 64) saved.remove(saved.iterator().next());
            int[] savedIds = new int[saved.size()];
            int index = 0;
            for (int id : saved) savedIds[index++] = id;
            // Metadata lives with the active notification and contains no message content.
            Bundle extras = new Bundle();
            extras.putInt(SLOT, slot);
            extras.putIntArray(IDS, savedIds);
            extras.putBoolean(SILENT, silent);
            builder.addExtras(extras);
            builder.setSmallIcon(R.drawable.ic_notify).setContentTitle(title)
                    .setContentIntent(content).setAutoCancel(true).setShowWhen(false);
            decorate(builder, group, event.optJSONObject("target"));
            if (Build.VERSION.SDK_INT < 26 && !silent)
                builder.setDefaults(Notification.DEFAULT_SOUND);
            manager.notify(tag(group), ID, builder.build());
            groupIds.put(group, saved);
            if (ids != null) {
                for (int i = 0; i < ids.length(); i++) {
                    int id = ids.optInt(i, 0);
                    if (id != 0) seen.add(id);
                }
                while (seen.size() > 512) seen.remove(seen.iterator().next());
            }
            groups.remove(group);
            groups.put(group, silent);
            while (groups.size() > LIMIT) remove(groups.keySet().iterator().next());
        } catch (SecurityException ignored) {
            // Permission may have been revoked since the check.
        }
    }

    private void decorate(Notification.Builder builder, int group, JSONObject target) {
        targets.remove(group);
        int mode = AlertCommand.mode(context, slot);
        if (mode == AlertCommand.GENERIC) return;
        builder.setVisibility(Notification.VISIBILITY_SECRET).setLocalOnly(true);
        if (mode != AlertCommand.ACTIONS || target == null || target.optLong("ticket") <= 0) return;
        String title = target.optString("title").replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        if (title.isEmpty()) return;
        AlertCommand.Target item = new AlertCommand.Target(target.optLong("ticket"),target.optBoolean("reply"));
        targets.put(group, item);
        builder.setContentTitle(title).addAction(item.button(context, false));
        if (item.canReply) builder.addAction(item.button(context, true));
        if (Build.VERSION.SDK_INT >= 29) builder.setAllowSystemGeneratedContextualActions(false);
    }

    JSONObject command(Intent intent,int account) {
        if (pending.size()>=LIMIT || intent==null || slot!=account || !allowed() || AlertCommand.mode(context,slot)!=AlertCommand.ACTIONS
                || Push.prefs(context).getInt("slot",1)!=slot || !AlertCommand.unlocked(context)) return null;
        for (StatusBarNotification item : manager.getActiveNotifications()) {
            Integer group=ownGroup(item);
            if(group==null)continue;
            AlertCommand.Target target=targets.get(group);
            if(target!=null && target.address.equals(intent.getData()))return target.command(intent,group);
        }
        return null;
    }

    void watch(JSONObject cmd, Runnable done, android.os.Handler handler) {
        int group=cmd.optInt("group");
        AlertCommand.Target t=targets.get(group);
        // The system can replace the visible notification before this action finishes.
        pending.put(t.ticket,t);
        Runnable timeout=()->{
            if(pending.remove(t.ticket)==t) {
                if(targets.get(group)==t)remove(group);
                t.complete();
                AlertCommand.failed(context);
            }
        };
        t.finish=()->{handler.removeCallbacks(timeout);done.run();};
        handler.postDelayed(timeout,8000);
    }

    void finish(JSONObject event) {
        int group=event.optInt("group");
        long ticket=event.optLong("ticket");
        AlertCommand.Target t=targets.get(group);
        if(t!=null && t.ticket==ticket)remove(group);
        AlertCommand.Target sent=pending.remove(ticket);
        if(sent!=null){
            sent.complete();
            if(!event.optBoolean("ok"))AlertCommand.failed(context);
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
        for(AlertCommand.Target t:pending.values())t.complete();
        pending.clear();
        targets.clear();
        groupIds.clear();
        seen.clear();
        slot = 0;
    }
}
