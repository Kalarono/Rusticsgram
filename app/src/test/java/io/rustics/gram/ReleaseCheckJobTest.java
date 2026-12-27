package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.os.Build;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Robolectric;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.shadows.ShadowPendingIntent;
import org.robolectric.util.ReflectionHelpers;
import java.lang.reflect.Constructor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ReleaseCheckJobTest {
    private Application app;

    @Before public void setup() {
        app=RuntimeEnvironment.getApplication();
        app.getSharedPreferences("release.check",0).edit().clear().commit();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
    }

    @Test public void disabledByDefaultAndChannelIsValidated() {
        assertFalse(ReleaseCheckJob.enabled(app));
        String original=ReleaseCheckJob.channel(app);
        assertTrue(original.equals("alpha")||original.equals("beta")||original.equals("stable"));
        ReleaseCheckJob.channel(app,"beta");
        assertEquals("beta",ReleaseCheckJob.channel(app));
        ReleaseCheckJob.channel(app,"invalid");
        assertEquals("beta",ReleaseCheckJob.channel(app));
    }

    @Test public void enableSchedulesPersistedDailyNetworkJobAndDisableCancelsIt() {
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        assertTrue(ReleaseCheckJob.enable(app,true));
        assertTrue(ReleaseCheckJob.enabled(app));
        JobInfo job=scheduler.getPendingJob(ReleaseCheckJob.JOB_ID);
        assertNotNull(job);
        assertTrue(job.isPeriodic());
        assertEquals(24*60*60*1000L,job.getIntervalMillis());
        assertTrue(job.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_ANY,job.getNetworkType());
        assertTrue(ReleaseCheckJob.enable(app,false));
        assertFalse(ReleaseCheckJob.enabled(app));
        assertNull(scheduler.getPendingJob(ReleaseCheckJob.JOB_ID));
    }

    @Test public void notificationPermissionIsRequired() {
        Shadow.<ShadowApplication>extract(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertFalse(ReleaseCheckJob.canNotify(app));
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(ReleaseCheckJob.canNotify(app));
    }

    @Test @Config(sdk=23) public void repeatedEnableWorksOnAndroidSix() {
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        assertTrue(ReleaseCheckJob.enable(app,true));
        assertTrue(ReleaseCheckJob.enable(app,true));
        assertEquals(1,scheduler.getAllPendingJobs().size());
        assertEquals(ReleaseCheckJob.JOB_ID,scheduler.getAllPendingJobs().get(0).getId());
        assertTrue(ReleaseCheckJob.enable(app,false));
        assertTrue(scheduler.getAllPendingJobs().isEmpty());
    }

    @Test public void blockedChannelPreventsScheduling() {
        NotificationManager manager=app.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(ReleaseCheckJob.NOTIFICATION_CHANNEL,
                "Updates",NotificationManager.IMPORTANCE_NONE));
        assertFalse(ReleaseCheckJob.canNotify(app));
        assertFalse(ReleaseCheckJob.enable(app,true));
        assertFalse(ReleaseCheckJob.enabled(app));
        assertNull(app.getSystemService(JobScheduler.class).getPendingJob(ReleaseCheckJob.JOB_ID));
    }

    @Test public void changingChannelAndDisablingCancelTheOldNotification() {
        NotificationManager manager=app.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(ReleaseCheckJob.NOTIFICATION_CHANNEL,
                "Updates",NotificationManager.IMPORTANCE_DEFAULT));
        ShadowNotificationManager notifications=Shadow.extract(manager);
        Notification notification=new Notification.Builder(app,ReleaseCheckJob.NOTIFICATION_CHANNEL)
                .setSmallIcon(R.drawable.ic_notify).build();
        manager.notify(ReleaseCheckJob.NOTIFICATION_ID,notification);
        assertNotNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
        ReleaseCheckJob.channel(app,"beta");
        assertNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
        manager.notify(ReleaseCheckJob.NOTIFICATION_ID,notification);
        assertTrue(ReleaseCheckJob.enable(app,false));
        assertNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
    }

    public static class FakeJob extends ReleaseCheckJob {
        final CountDownLatch entered=new CountDownLatch(1);
        final CountDownLatch resume=new CountDownLatch(1);
        volatile Thread worker;
        volatile String requested;
        boolean delay;

        @Override GithubReleases.Release latest(String channel) throws java.io.IOException {
            worker=Thread.currentThread();
            requested=channel;
            entered.countDown();
            if (delay) {
                boolean done=false;
                while (!done) {
                    try { done=resume.await(5,TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { /* Simulate a late network response. */ }
                }
            }
            try {
                Constructor<GithubReleases.Release> ctor=GithubReleases.Release.class.getDeclaredConstructor(
                        String.class,String.class,String.class,String.class,String.class,String.class,String.class,long.class);
                ctor.setAccessible(true);
                return ctor.newInstance("v9.0.0","stable","","","","","",1L);
            } catch (ReflectiveOperationException e) { throw new java.io.IOException(e); }
        }
    }

    private FakeJob start(boolean delay) throws Exception {
        FakeJob service=Robolectric.buildService(FakeJob.class).create().get();
        service.delay=delay;
        JobParameters params=ReflectionHelpers.newInstance(JobParameters.class);
        ReflectionHelpers.setField(params,"jobId",ReleaseCheckJob.JOB_ID);
        assertTrue(service.onStartJob(params));
        assertTrue(service.entered.await(5,TimeUnit.SECONDS));
        return service;
    }

    private void finish(FakeJob service) throws Exception {
        service.resume.countDown();
        service.worker.join(5000);
        assertFalse("Worker did not finish",service.worker.isAlive());
    }

    @Test public void notificationOpensPrivateScreenAndIsDeduplicatedUntilChannelChanges() throws Exception {
        AppSettings.preferences(app).edit().putString("ui.language","en").commit();
        assertTrue(ReleaseCheckJob.enable(app,true));
        NotificationManager manager=app.getSystemService(NotificationManager.class);
        ShadowNotificationManager notifications=Shadow.extract(manager);
        finish(start(false));
        Notification notification=notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID);
        assertNotNull(notification);
        assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
                .startsWith("A new version of Rusticsgram is available"));
        PendingIntent pending=notification.contentIntent;
        assertTrue(pending.isImmutable());
        Intent intent=Shadow.<ShadowPendingIntent>extract(pending).getSavedIntent();
        assertEquals(ReleaseUpdates.class.getName(),intent.getComponent().getClassName());
        assertTrue(intent.getBooleanExtra("check",false));
        ActivityInfo info=app.getPackageManager().getActivityInfo(intent.getComponent(),0);
        assertFalse(info.exported);
        manager.cancel(ReleaseCheckJob.NOTIFICATION_ID);
        finish(start(false));
        assertNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
        ReleaseCheckJob.channel(app,"beta");
        FakeJob next=start(false);
        finish(next);
        assertEquals("beta",next.requested);
        assertNotNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
    }

    @Test public void lateResponsesAfterChannelChangeOrDisableAreIgnored() throws Exception {
        assertTrue(ReleaseCheckJob.enable(app,true));
        ShadowNotificationManager notifications=Shadow.extract(app.getSystemService(NotificationManager.class));
        FakeJob first=start(true);
        ReleaseCheckJob.channel(app,"beta");
        finish(first);
        assertNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
        FakeJob second=start(true);
        assertTrue(ReleaseCheckJob.enable(app,false));
        finish(second);
        assertNull(notifications.getNotification(ReleaseCheckJob.NOTIFICATION_ID));
    }
}
