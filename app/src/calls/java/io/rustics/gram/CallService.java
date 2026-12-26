package io.rustics.gram;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

/** Runs only for an explicitly started call in this process. */
public final class CallService extends Service {
    private static final String CHANNEL = "voice_calls";
    private static final String END = "io.rustics.gram.END_CALL";
    private static final int NOTIFICATION = 941;
    private static Calls owner;
    private static long token;
    private long serviceToken = -1;

    static void start(Calls calls, Context context) {
        if (owner == calls) return;
        if (owner != null) throw new IllegalStateException("Another call is active");
        owner = calls;
        long current = ++token;
        Intent intent = new Intent(context, CallService.class).putExtra("token", current);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException e) {
            owner = null;
            throw e;
        }
    }

    static void finish(Calls calls, Context context) {
        if (owner != calls) return;
        owner = null;
        context.stopService(new Intent(context, CallService.class));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (owner == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        // A delayed notification action must not stop the next call.
        if (intent == null || intent.getLongExtra("token", -1) != token) return START_NOT_STICKY;
        serviceToken = token;
        if (END.equals(intent.getAction())) {
            owner.stop();
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                        Texts.get(R.string.ui_voice_calls), NotificationManager.IMPORTANCE_LOW));
            }
            Intent open = new Intent(this, owner.activityClass())
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent content = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent end = new Intent(this, CallService.class).setAction(END)
                    .setData(Uri.parse("rustics-call://end/" + token)).putExtra("token", token);
            PendingIntent action = PendingIntent.getService(this, 0, end,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
            Notification notification = builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(Texts.get(R.string.ui_voice_call))
                    .setContentText(Texts.get(R.string.ui_tap_to_return_to_the_call))
                    .setContentIntent(content).setOngoing(true)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, Texts.get(R.string.ui_end), action)
                    .build();
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            } else startForeground(NOTIFICATION, notification);
        } catch (RuntimeException e) {
            Calls current = owner;
            if (current != null) current.serviceFailed();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        super.onDestroy();
        if (owner != null && serviceToken == token) {
            Calls current = owner;
            owner = null;
            current.serviceFailed();
        }
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
