package io.rustics.gram;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;

/** Main-thread lifecycle for an explicitly joined group call. */
public final class GroupCallService extends Service {
    interface Owner {
        void serviceFailed();
        void hangUp();
        void stopPresentation();
    }

    private static final int NOTIFICATION = 945;
    private static final String END = "io.rustics.gram.GROUP_END";
    private static final String STOP = "io.rustics.gram.GROUP_STOP_SHARING";
    private static long nextToken = new java.security.SecureRandom().nextLong();
    private static State current;
    private static GroupCallService running;
    private long serviceToken;

    private static final class State {
        final Owner owner;
        final long token = ++nextToken;
        boolean mic, camera, share, stopDelivered, endDelivered, startRequested;
        long shareToken;
        Runnable ready;

        State(Owner owner) { this.owner = owner; }
    }

    /** Caller grants runtime permissions and obtains fresh projection consent before requesting tracks. */
    static void apply(Context context, Owner owner, boolean mic, boolean camera, boolean share, Runnable ready) {
        State state = current;
        if (state == null || state.owner != owner) {
            state = new State(owner);
            current = state;
        }
        if (share && !state.share) {
            state.shareToken = ++nextToken;
            state.stopDelivered = false;
        }
        state.mic = mic;
        state.camera = camera;
        state.share = share;
        state.ready = ready;
        if (running != null) {
            running.update(state);
            return;
        }
        if (state.startRequested) return;
        state.startRequested = true;
        Intent intent = new Intent(context, GroupCallService.class).putExtra("token", state.token);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException failure) {
            fail(state);
        }
    }

    static void finish(Context context, Owner owner) {
        if (current == null || current.owner != owner) return;
        current = null;
        GroupCallService service = running;
        running = null;
        if (service != null) service.stopForeground(true);
        context.stopService(new Intent(context, GroupCallService.class));
    }

    private static void fail(State state) {
        if (current != state) return;
        current = null;
        state.ready = null;
        GroupCallService service = running;
        running = null;
        if (service != null) {
            service.stopForeground(true);
            service.stopSelf();
        }
        state.owner.serviceFailed();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        State state = current;
        if (state == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (intent == null || intent.getLongExtra("token", -1) != state.token) return START_NOT_STICKY;
        if (END.equals(intent.getAction())) {
            if (!state.endDelivered) {
                state.endDelivered = true;
                try {
                    state.owner.hangUp();
                } catch (RuntimeException failure) {
                    fail(state);
                }
            }
        } else if (STOP.equals(intent.getAction())) {
            if (state.share && !state.stopDelivered && intent.getLongExtra("shareToken", -1) == state.shareToken) {
                state.stopDelivered = true;
                try {
                    state.owner.stopPresentation();
                } catch (RuntimeException failure) {
                    fail(state);
                }
            }
        } else {
            update(state);
        }
        return START_NOT_STICKY;
    }

    private void update(State state) {
        if (current != state) return;
        try {
            if (state.mic && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Microphone permission required");
            if (state.camera && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Camera permission required");
            int types = 0;
            if (Build.VERSION.SDK_INT >= 29) {
                types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
                if (state.share) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                if (state.mic) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                if (state.camera) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            }
            Notification notification = notification(state);
            if (serviceToken != state.token || lastTypes != types) {
                if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, notification, types);
                else startForeground(NOTIFICATION, notification);
                lastTypes = types;
                serviceToken = state.token;
                running = this;
            } else {
                getSystemService(NotificationManager.class).notify(NOTIFICATION, notification);
            }
        } catch (RuntimeException failure) {
            // The service may fail before it has been recorded as running.
            if (current == state) {
                running = this;
                fail(state);
            }
            return;
        }
        Runnable ready = state.ready;
        state.ready = null;
        if (current == state && ready != null) {
            try {
                ready.run();
            } catch (RuntimeException failure) {
                fail(state);
            }
        }
    }

    private int lastTypes = -1;

    private Notification notification(State state) {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    AlertChannel.CALLS.create(NotificationManager.IMPORTANCE_LOW));
        }
        int immutable = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 945, open, immutable);
        PendingIntent end = action(END, state.token, 0);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, AlertChannel.CALLS.id) : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(Texts.get(R.string.group_service_title))
                .setContentText(Texts.get(state.share ? R.string.group_service_sharing : R.string.group_service_return))
                .setContentIntent(content).setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, Texts.get(R.string.group_service_end), end);
        if (state.share) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    Texts.get(R.string.group_service_stop), action(STOP, state.token, state.shareToken));
        }
        return builder.build();
    }

    private PendingIntent action(String action, long token, long shareToken) {
        Intent intent = new Intent(this, GroupCallService.class).setAction(action)
                .setData(Uri.parse("rustics-group://" + (END.equals(action) ? "end" : "stop") + "/" + token + "/" + shareToken))
                .putExtra("token", token).putExtra("shareToken", shareToken);
        return PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onDestroy() {
        if (running == this) {
            State state = current;
            running = null;
            if (state != null && state.token == serviceToken) fail(state);
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
