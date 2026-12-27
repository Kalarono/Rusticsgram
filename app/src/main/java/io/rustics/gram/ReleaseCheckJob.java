package io.rustics.gram;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.Build;
import java.io.IOException;
import java.util.Locale;

/** Periodic metadata checks. No account or download is involved. */
public class ReleaseCheckJob extends JobService {
    static final int JOB_ID = 74128;
    static final String NOTIFICATION_CHANNEL = "release_updates";
    static final int NOTIFICATION_ID = 74129;
    private static final String PREFS = "release.check";
    private static final Object LOCK = new Object();
    private static long generation;
    private static Run running;
    private Run active;

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static boolean valid(String value) {
        return "alpha".equals(value) || "beta".equals(value) || "stable".equals(value);
    }

    static String channel(Context context) {
        String version = BuildConfig.VERSION_NAME.toLowerCase(Locale.ROOT);
        String fallback = version.contains("-alpha") ? "alpha" : version.contains("-beta") ? "beta" : "stable";
        String value = prefs(context).getString("channel", fallback);
        return valid(value) ? value : fallback;
    }

    static void channel(Context context, String value) {
        synchronized (LOCK) {
            if (!valid(value) || value.equals(channel(context))) return;
            prefs(context).edit().putString("channel", value).remove("last_tag").commit();
            generation++;
            interruptRunning();
            cancelNotification(context);
        }
    }

    static boolean enabled(Context context) {
        return prefs(context).getBoolean("enabled", false);
    }

    static boolean canNotify(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        if (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = manager.getNotificationChannel(NOTIFICATION_CHANNEL);
            if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        }
        return true;
    }

    private static void cancelNotification(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
    }

    private static void interruptRunning() {
        if (running != null) running.thread.interrupt();
    }

    static boolean enable(Context context, boolean enable) {
        synchronized (LOCK) {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            if (scheduler == null) return false;
            if (!enable) {
                generation++;
                interruptRunning();
                prefs(context).edit().putBoolean("enabled", false).commit();
                scheduler.cancel(JOB_ID);
                cancelNotification(context);
                return true;
            }
            if (!canNotify(context)) return false;
            try {
                if (enabled(context)) {
                    for (JobInfo pending : scheduler.getAllPendingJobs()) {
                        if (pending.getId() == JOB_ID) return true;
                    }
                }
                JobInfo job = new JobInfo.Builder(JOB_ID, new ComponentName(context, ReleaseCheckJob.class))
                        .setPeriodic(24L * 60 * 60 * 1000)
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPersisted(true).build();
                if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) return false;
                prefs(context).edit().putBoolean("enabled", true).commit();
                generation++;
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    // Override in tests to avoid contacting GitHub.
    GithubReleases.Release latest(String channel) throws IOException {
        return ReleaseClient.latest(this, channel);
    }

    private static final class Run {
        final long generation;
        final String channel;
        final JobParameters params;
        boolean stopped;
        Thread thread;
        Run(long generation, String channel, JobParameters params) {
            this.generation = generation;
            this.channel = channel;
            this.params = params;
        }
    }

    @Override public boolean onStartJob(JobParameters params) {
        synchronized (LOCK) {
            if (params.getJobId() != JOB_ID || !enabled(this) || !canNotify(this)) return false;
            Run run = new Run(generation, channel(this), params);
            active = run;
            run.thread = new Thread(() -> perform(run), "release-check");
            running = run;
            run.thread.start();
            return true;
        }
    }

    private void perform(Run run) {
        GithubReleases.Release release = null;
        try {
            release = latest(run.channel);
        } catch (IOException | RuntimeException unavailable) {
            // A periodic job checks again at the next interval. Errors stay silent.
        } finally {
            synchronized (LOCK) {
                if (running == run) running = null;
                if (active == run && !run.stopped) {
                    if (release != null && generation == run.generation && enabled(this)
                            && run.channel.equals(channel(this)) && canNotify(this)
                            && !release.tag.equals(prefs(this).getString("last_tag", ""))) {
                        try {
                            if (post(release)) prefs(this).edit().putString("last_tag", release.tag).commit();
                        } catch (RuntimeException unavailable) {
                            // Permission or notification settings can change during the request.
                        }
                    }
                    active = null;
                    jobFinished(run.params, false);
                }
            }
        }
    }

    private boolean post(GithubReleases.Release release) {
        Configuration config = new Configuration(getResources().getConfiguration());
        String language = AppSettings.preferences(this).getString("ui.language", "ru");
        config.setLocale("en".equals(language) ? Locale.ENGLISH : new Locale("ru"));
        Context localized = createConfigurationContext(config);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel saved = manager.getNotificationChannel(NOTIFICATION_CHANNEL);
            if (saved == null) {
                manager.createNotificationChannel(new NotificationChannel(NOTIFICATION_CHANNEL,
                        localized.getString(R.string.update_title), NotificationManager.IMPORTANCE_DEFAULT));
            } else {
                saved.setName(localized.getString(R.string.update_title));
                manager.createNotificationChannel(saved);
            }
        }
        if (!canNotify(this)) return false;
        Intent intent = new Intent(this, ReleaseUpdates.class).putExtra("check", true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, NOTIFICATION_CHANNEL) : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(localized.getString(R.string.update_new_version) + " " + release.version)
                .setContentText(localized.getString(R.string.update_details))
                .setContentIntent(open).setAutoCancel(true);
        manager.notify(NOTIFICATION_ID, builder.build());
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        synchronized (LOCK) {
            if (active != null) {
                active.stopped = true;
                active.thread.interrupt();
                if (running == active) running = null;
                active = null;
            }
        }
        return false;
    }
}
