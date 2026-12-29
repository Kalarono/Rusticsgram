package io.rustics.gram;

import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.Context;
import android.os.Handler;
import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.os.Looper;
import java.time.Duration;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PushDeliveryTest {
    private static final String PROVIDER="org.example.distributor";
    private static final String ENDPOINT="https://push.example/endpoint";
    private Application app;
    private SharedPreferences prefs;
    private Native client;
    private final Push receiver=new Push();

    @Before public void setup(){
        // Robolectric can reuse a sandbox and the previous process's static timer.
        loseProcessTimer();
        app=RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        prefs=Push.prefs(app);
        prefs.edit().clear().putInt("slot",1).putBoolean("alerts",true).apply();
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        client=Native.get(app);
        // The TDLib boundary is supplied with synthetic callbacks in these tests.
        ReflectionHelpers.setField(client,"started",true);
    }

    private void seed(){
        prefs.edit().putString("push.app",PROVIDER).putString("push.token","old-token")
                .putString("push.endpoint",ENDPOINT).putString("push.revision","old-revision").apply();
    }

    private JobInfo pendingRetry(){
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        assertEquals(1,scheduler.getAllPendingJobs().size());
        JobInfo job=scheduler.getAllPendingJobs().get(0);
        assertEquals(Push.class.getName()+"$Retry",job.getService().getClassName());
        assertTrue(job.isPersisted());
        assertEquals(JobInfo.NETWORK_TYPE_ANY,job.getNetworkType());
        assertEquals(1,job.getExtras().size());
        assertFalse(job.getExtras().getString("ticket","").isEmpty());
        return job;
    }

    private void runJob(JobInfo job){
        ReflectionHelpers.callStaticMethod(Push.class,"runRetry",
                from(Context.class,app),from(String.class,job.getExtras().getString("ticket")));
    }

    private void loseProcessTimer(){
        Runnable task=ReflectionHelpers.getStaticField(Push.class,"registrationRetry");
        Handler timer=ReflectionHelpers.getStaticField(Push.class,"main");
        if(task!=null)timer.removeCallbacks(task);
        ReflectionHelpers.setStaticField(Push.class,"registrationRetry",null);
        ReflectionHelpers.setStaticField(Push.class,"retryingRevision","");
    }

    private long registrations(){
        ShadowApplication shadow=Shadow.extract(app);
        return shadow.getBroadcastIntents().stream().filter(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())).count();
    }

    // A distributor can report NETWORK during registration. Once NEW_ENDPOINT
    // has been received for this same token, the connector must ignore failures.
    @Test public void delayedRegistrationErrorCannotInvalidateAnAnnouncedEndpoint(){
        seed();
        prefs.edit().putBoolean("push.registered",true).apply();
        Push.refresh(app);
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        assertTrue(Push.active(app));
        assertEquals(ENDPOINT,prefs.getString("push.endpoint",""));
        assertEquals("old-token",Push.token(app));
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        assertEquals(1,registrations());
    }

    @Test public void failedGatewayProbeDoesNotUndoTheDistributorsEarlierAnnouncement(){
        seed();
        prefs.edit().putString("push.app",Push.EMBEDDED).apply();
        ReflectionHelpers.callStaticMethod(Push.class,"checkFailed",
                from(Context.class,app),from(String.class,"old-revision"),
                from(Push.Status.class,Push.Status.TEST_TIMEOUT));
        assertEquals(Push.Status.TEST_TIMEOUT.text(),Push.statusText(app,""));
        assertFalse(prefs.contains("push.endpoint"));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        assertEquals("old-token",Push.token(app));
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        Push.disconnect(app);
        prefs.edit().putString("push.app",PROVIDER).putString("push.token","another").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","another").putExtra("reason","NETWORK"));
        assertNotEquals("another",Push.token(app));
        assertEquals(30000,pendingRetry().getMinLatencyMillis());
    }

    @org.robolectric.annotation.Implements(value=Native.class,isInAndroidSdk=false)
    public static class Capture {
        final java.util.List<JSONObject> commands=new java.util.ArrayList<>();
        @org.robolectric.annotation.Implementation protected void submit(JSONObject command){
            if("push".equals(command.optString("cmd")))commands.add(command);
        }
    }

    private java.util.List<JSONObject> captured(){
        return Shadow.<Capture>extract(client).commands;
    }

    private void replaceRegisteredGateway(){
        seed();
        prefs.edit().putString("push.app",Push.EMBEDDED)
                .putString("push.endpoint","https://fcm.distributor.unifiedpush.org/wpfcm?t=0123456789ab:ABC-_")
                .putBoolean("push.registered",true).putBoolean("push.verified",true).apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
    }

    @Test @Config(shadows=Capture.class)
    public void incompatibleReplacementRetiresOnlyItsOwnOldWebPushRegistration() throws Exception {
        deliver(obj("event","auth","stage","Ready"),client.epoch());
        replaceRegisteredGateway();
        assertEquals(1,captured().size());
        JSONObject request=captured().get(0);
        assertTrue(request.optBoolean("web"));
        assertEquals("",request.getString("value"));
        assertEquals("",request.getString("token"));
        assertFalse(request.optString("revision").isEmpty());
        reply("",request.optString("revision"));
        Push.resumeForProfile(app);
        assertEquals(1,captured().size());
        assertFalse(Push.active(app));
    }

    @Test @Config(shadows=Capture.class)
    public void coldRejectedGatewayWaitsForItsOwnProfileAndCannotRemoveItsSuccessor() throws Exception {
        replaceRegisteredGateway();
        prefs.edit().putInt("slot",2).apply();
        int before=captured().size();
        Push.resumeForProfile(app);
        assertEquals(before,captured().size());
        prefs.edit().putInt("slot",1).apply();
        deliver(obj("event","auth","stage","Ready"),client.epoch());
        assertEquals(before+1,captured().size());
        JSONObject old=captured().get(before);
        assertEquals("",old.getString("value"));
        String replacement="https://fcm.distributor.unifiedpush.org/wpfcm?t=9876543210ab:ABC-_";
        prefs.edit().putString("push.endpoint",replacement).putBoolean("push.verified",true)
                .putString("push.revision","new").apply();
        Push.registerEndpoint(app);
        assertEquals(before+1,captured().size());
        reply("",old.optString("revision"));
        assertEquals(before+2,captured().size());
        reply("old-token","new");
        reply("",old.optString("revision"));
        Push.resumeForProfile(app);
        for(int i=before+1;i<captured().size();i++)assertEquals(replacement,captured().get(i).getString("value"));
        assertTrue(captured().size()>=before+2);
        assertTrue(Push.active(app));
    }

    @Test @Config(shadows=Capture.class)
    public void anUnconfirmedRetirementNeverReregistersAnObsoleteGatewayOrClaimsSuccess(){
        deliver(obj("event","auth","stage","Ready"),client.epoch());
        replaceRegisteredGateway();
        JSONObject old=captured().get(0);
        deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",75,
                "token","","revision",old.optString("revision")),client.epoch());
        assertTrue(Push.statusText(app,"").contains("не подтвердил"));
        assertFalse(Push.active(app));
        Push.resumeForProfile(app);
        assertEquals(1,captured().size());
        reply("",old.optString("revision"));
        assertTrue(Push.statusText(app,"").contains("не подтвердил"));
        assertFalse(prefs.contains("push.endpoint"));
        seed();
        Push.registerEndpoint(app);
        assertEquals(1,captured().size());
        assertEquals(75000,pendingRetry().getMinLatencyMillis());
    }

    @Test @Config(shadows=Capture.class)
    public void unverifiedFirstGatewayDoesNotRequestDeregistration(){
        prefs.edit().putString("push.app",Push.EMBEDDED).putString("push.token","selected").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","selected").putExtra("endpoint",ENDPOINT));
        deliver(obj("event","auth","stage","Ready"),client.epoch());
        assertTrue(captured().isEmpty());
    }

    @Test public void unsupportedGatewayStillAnnouncedThisTokenAndCannotAcceptLateFailures(){
        prefs.edit().putString("push.app",Push.EMBEDDED).putString("push.token","selected").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","selected").putExtra("endpoint",ENDPOINT));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","selected").putExtra("reason","NETWORK"));
        assertEquals("selected",Push.token(app));
        assertFalse(prefs.contains("push.endpoint"));
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
    }

    @Test public void unsupportedReplacementInvalidatesThePreviousGatewayAndItsServerReply(){
        seed();
        prefs.edit().putString("push.app",Push.EMBEDDED)
                .putString("push.endpoint","https://fcm.distributor.unifiedpush.org/wpfcm?t=0123456789ab:ABC-_")
                .putBoolean("push.registered",true).putBoolean("push.verified",true).apply();
        assertTrue(Push.active(app));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
        assertFalse(Push.active(app));
        assertFalse(prefs.contains("push.endpoint"));
        reply("old-token","old-revision");
        assertFalse(Push.active(app));
    }

    @Test public void distributorLimitsCountUtf8BytesRatherThanJavaCharacters(){
        StringBuilder endpoint=new StringBuilder("https://push.example/");
        for(int i=0;i<500;i++)endpoint.append('я');
        assertFalse(Push.validEndpoint(endpoint.toString()));
        seed();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"MESSAGE").putExtra("token","old-token")
                .putExtra("id",endpoint.substring(100,160)));
        assertFalse(Shadow.<ShadowApplication>extract(app).getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"MESSAGE_ACK").equals(i.getAction())));
    }

    @Test public void onlyTheHttpsSchemeIsNormalizedBeforeSubmittingToRust(){
        seed();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint","HTTPS://push.example/AbCd"));
        assertEquals("https://push.example/AbCd",prefs.getString("push.endpoint",""));
    }

    @Test public void delayedFirstLaunchAfterRebootDoesNotRestartAFullServerWait(){
        seed();
        android.provider.Settings.Global.putInt(app.getContentResolver(),android.provider.Settings.Global.BOOT_COUNT,7);
        Push.registrationRejected(app,true,24*60*60);
        loseProcessTimer();
        // Uptime after reboot has already caught up with the pre-reboot timestamp.
        long past=System.currentTimeMillis()-1000;
        prefs.edit().putLong("push.server.1.retryAt",past).putLong("push.wake.retryAt",past).apply();
        android.provider.Settings.Global.putInt(app.getContentResolver(),android.provider.Settings.Global.BOOT_COUNT,8);
        Push.refresh(app);
        assertEquals(1,registrations());
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
    }

    @Test public void movingTheClockOrUpdatingTheAppInTheSameBootCannotShortenAWait(){
        seed();
        android.provider.Settings.Global.putInt(app.getContentResolver(),android.provider.Settings.Global.BOOT_COUNT,12);
        Push.registrationRejected(app,true,90);
        assertTrue("missing initial retry ticket",prefs.contains("push.wake.ticket"));
        loseProcessTimer();
        long past=System.currentTimeMillis()-1000;
        prefs.edit().putLong("push.server.1.retryAt",past).putLong("push.wake.retryAt",past).apply();
        new Delivery.Boot().onReceive(app,new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        assertEquals("registered before any clock advance",0,registrations());
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(89));
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,registrations());
    }

    @Test @Config(sdk=23) public void bootBroadcastRestoresOnlyRemainingProviderTimeOnAndroidSix(){
        seed();
        prefs.edit().remove("push.endpoint").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        loseProcessTimer();
        prefs.edit().putLong("push.wake.retryAt",System.currentTimeMillis()+8000).apply();
        new Delivery.Boot().onReceive(app,new Intent(Intent.ACTION_BOOT_COMPLETED));
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(7));
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,registrations());
    }

    @Test public void clockChangesAfterTheFirstRestoredFrameCannotExtendTheServerWait(){
        seed();
        android.provider.Settings.Global.putInt(app.getContentResolver(),android.provider.Settings.Global.BOOT_COUNT,9);
        Push.registrationRejected(app,true,90);
        loseProcessTimer();
        long near=System.currentTimeMillis()+8000;
        prefs.edit().putLong("push.server.1.retryAt",near).putLong("push.wake.retryAt",near).apply();
        android.provider.Settings.Global.putInt(app.getContentResolver(),android.provider.Settings.Global.BOOT_COUNT,10);
        Push.refresh(app);
        // Time was corrected backwards after boot. Only elapsed time should count now.
        long future=System.currentTimeMillis()+300000;
        prefs.edit().putLong("push.server.1.retryAt",future).putLong("push.wake.retryAt",future).apply();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(7));
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,registrations());
    }

    private Runnable refuseScheduling(){
        org.robolectric.shadows.ShadowJobScheduler scheduler=Shadow.extract(app.getSystemService(JobScheduler.class));
        int id=ReflectionHelpers.getStaticField(Push.class,"RETRY_JOB");
        scheduler.failOnJob(id);
        return ()->ReflectionHelpers.<java.util.Set<Integer>>getField(scheduler,"jobsToFail").remove(id);
    }

    @Test @Config(sdk={23,34}) public void missingJobIsRestoredOnlyForTheRemainingDelay(){
        seed();
        Push.registrationRejected(app,true,90);
        JobInfo first=pendingRetry();
        String ticket=first.getExtras().getString("ticket");
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        scheduler.cancel(first.getId());
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(25));
        client.attach(event->{});
        JobInfo restored=pendingRetry();
        assertEquals(65000,restored.getMinLatencyMillis());
        assertEquals(ticket,restored.getExtras().getString("ticket"));
        clock.idleFor(Duration.ofSeconds(10));
        Push.refresh(app);
        assertEquals(65000,pendingRetry().getMinLatencyMillis());
        loseProcessTimer();
        clock.idleFor(Duration.ofSeconds(56));
        assertEquals(0,registrations());
        runJob(restored);
        runJob(first);
        assertEquals(1,registrations());
        assertTrue(scheduler.getAllPendingJobs().isEmpty());
    }

    @Test public void aDistributorCallbackCannotConsumeATicketBeforeItsDeadline(){
        seed();
        prefs.edit().remove("push.endpoint").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        JobInfo job=pendingRetry();
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(8));
        app.getSystemService(JobScheduler.class).cancel(job.getId());
        runJob(job);
        assertEquals(0,registrations());
        JobInfo restored=pendingRetry();
        assertEquals(22000,restored.getMinLatencyMillis());
        assertEquals(job.getExtras().getString("ticket"),restored.getExtras().getString("ticket"));
        clock.idleFor(Duration.ofSeconds(23));
        runJob(restored);
        assertEquals(1,registrations());
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
    }

    @Test public void aJobWithAnObsoleteTicketCannotStandInForTheCurrentProfile(){
        seed();
        Push.registrationRejected(app,true,90);
        JobInfo previous=pendingRetry();
        Push.pauseForProfile(app);
        prefs.edit().putInt("slot",2).apply();
        seed();
        Push.registrationRejected(app,true,30);
        String current=pendingRetry().getExtras().getString("ticket");
        assertNotEquals(previous.getExtras().getString("ticket"),current);
        app.getSystemService(JobScheduler.class).schedule(previous);
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(8));
        Push.refresh(app);
        JobInfo job=pendingRetry();
        assertEquals(current,job.getExtras().getString("ticket"));
        assertEquals(22000,job.getMinLatencyMillis());
        runJob(previous);
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(23));
        runJob(job);
        assertEquals(1,registrations());
    }

    @org.robolectric.annotation.Implements(className="android.app.JobSchedulerImpl",isInAndroidSdk=false)
    public static class RestrictedJobs extends org.robolectric.shadows.ShadowJobScheduler.ShadowJobSchedulerImpl {
        @Override @org.robolectric.annotation.Implementation
        public void cancel(int id){throw new SecurityException("Cancellation restricted");}
    }

    @Test @Config(shadows=RestrictedJobs.class)
    public void deniedJobCancellationStillConsumesTheTicketAndAllowsOneRetry(){
        seed();
        Push.registrationRejected(app,true,10);
        JobInfo job=pendingRetry();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(11));
        assertEquals(1,registrations());
        assertFalse(prefs.contains("push.wake.ticket"));
        runJob(job);
        assertEquals(1,registrations());
    }

    @Test public void aRejectedSystemJobIsReofferedOnForegroundWithoutResettingTheDeadline(){
        seed();
        Runnable accept=refuseScheduling();
        Push.registrationRejected(app,true,90);
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(25));
        accept.run();
        client.attach(event->{});
        JobInfo job=pendingRetry();
        assertEquals(65000,job.getMinLatencyMillis());
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(66));
        runJob(job);
        assertEquals(1,registrations());
    }

    @Test public void coldStartRestoresARejectedDistributorJobWithoutAnEarlyRegistration(){
        seed();
        prefs.edit().remove("push.endpoint").apply();
        Runnable accept=refuseScheduling();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(12));
        accept.run();
        Push.refresh(app);
        assertEquals(0,registrations());
        JobInfo job=pendingRetry();
        assertEquals(18000,job.getMinLatencyMillis());
        clock.idleFor(Duration.ofSeconds(19));
        runJob(job);
        assertEquals(1,registrations());
    }

    @Test public void rejectedDistributorJobStillRetriesOnceIfTheProcessWasGoneUntilAfterTheDeadline(){
        seed();
        prefs.edit().remove("push.endpoint").apply();
        refuseScheduling();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(60));
        Push.refresh(app);
        assertFalse(prefs.contains("push.wake.ticket"));
        assertEquals(1,registrations());
    }

    @Test public void systemRetrySurvivesProcessLossAndConsumesOnlyOneTicket(){
        seed();
        Push.registrationRejected(app,true,90);
        JobInfo job=pendingRetry();
        assertEquals(90000,job.getMinLatencyMillis());
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(91));
        assertEquals(0,registrations());
        runJob(job);
        runJob(job);
        assertEquals(1,registrations());
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
    }

    @Test public void retryJobCannotShortenExtendedDeadlineOrEscapeTheProfile(){
        seed();
        Push.registrationRejected(app,true,10);
        JobInfo old=pendingRetry();
        Push.registrationRejected(app,true,90);
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(12));
        runJob(old);
        assertEquals(0,registrations());
        JobInfo next=pendingRetry();
        assertTrue(next.getMinLatencyMillis()>=77000);
        Push.pauseForProfile(app);
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        seed();
        runJob(next);
        clock.idleFor(Duration.ofSeconds(91));
        assertEquals(0,registrations());
    }

    @Test public void distributorRetrySurvivesProcessLossWithoutLeakingTheToken(){
        seed();
        prefs.edit().remove("push.endpoint").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","NETWORK"));
        JobInfo job=pendingRetry();
        assertEquals(30000,job.getMinLatencyMillis());
        assertNotEquals(Push.token(app),job.getExtras().getString("ticket"));
        loseProcessTimer();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(31));
        assertEquals(0,registrations());
        runJob(job);
        assertEquals(1,registrations());
    }

    @Test public void aLiveTimerAndTheSameScheduledJobCannotBothRegister(){
        seed();
        Push.registrationRejected(app,true,10);
        JobInfo job=pendingRetry();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(11));
        runJob(job);
        assertEquals(1,registrations());
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
    }

    @After public void disconnectOfflineClient(){
        // A simulated account switch must not leak its epoch or application to another test.
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
    }

    private void signal(String action,String token){
        receiver.onReceive(app,new Intent(Push.CONNECTOR+action).putExtra("token",token));
    }

    private void deliver(JSONObject event,int generation){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,event),from(int.class,generation));
    }

    private void reply(String token,String revision){
        deliver(obj("event","push","ok",true,"token",token,"revision",revision),client.epoch());
    }

    @Test public void unavailableBeforeFirstRegistrationRejectsTheOldReply(){
        seed();
        signal("TEMP_UNAVAILABLE","old-token");
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
        reply("old-token","old-revision");
        assertFalse(Push.active(app));
        reply("old-token",prefs.getString("push.revision",""));
        assertTrue(Push.active(app));
    }

    @Test public void transientRegistrationFailureRotatesTokenAndRetries(){
        prefs.edit().putString("push.app",PROVIDER).putString("push.token","old-token").apply();
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"REGISTRATION_FAILED")
                .putExtra("token","old-token").putExtra("reason","INTERNAL_ERROR"));
        String replacement=Push.token(app);
        assertFalse(replacement.isEmpty());
        assertNotEquals("old-token",replacement);
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
        assertFalse(prefs.contains("push.endpoint"));
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        assertTrue(Shadow.<ShadowApplication>extract(app).getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction()) && replacement.equals(i.getStringExtra("token"))));
    }

    @Test public void replayedAudibleIdDoesNotRingForFreshSilentMessage(){
        seed();
        prefs.edit().putBoolean("push.registered",true).apply();
        android.app.NotificationManager manager=app.getSystemService(android.app.NotificationManager.class);
        deliver(obj("event","alert","group",7,"count",1,"added",true,"silent",false,
                "ids",new JSONArray().put(101),"audibleIds",new JSONArray().put(101)),0);
        assertEquals("local_messages",manager.getActiveNotifications()[0].getNotification().getChannelId());
        deliver(obj("event","alert","group",7,"count",2,"added",true,"silent",false,
                "ids",new JSONArray().put(101).put(102),"audibleIds",new JSONArray().put(101)),0);
        assertEquals(1,manager.getActiveNotifications().length);
        assertEquals("local_messages_quiet",manager.getActiveNotifications()[0].getNotification().getChannelId());
        deliver(obj("event","alert","group",7,"count",3,"added",true,"silent",false,
                "ids",new JSONArray().put(102).put(103),"audibleIds",new JSONArray().put(103)),0);
        assertEquals("local_messages",manager.getActiveNotifications()[0].getNotification().getChannelId());
    }

    @Test public void switchingProfilesClearsOldAlertsAndRegistersOnlyForTheNewProfile(){
        seed();
        prefs.edit().putBoolean("push.registered",true).apply();
        JSONObject alert=obj("event","alert","group",7,"count",1,"added",true,"silent",false,
                "ids",new JSONArray().put(401));
        deliver(alert,0);
        android.app.NotificationManager manager=app.getSystemService(android.app.NotificationManager.class);
        assertEquals(1,manager.getActiveNotifications().length);
        client.change(2,false);
        assertEquals(0,manager.getActiveNotifications().length);
        assertFalse(Push.active(app));
        assertEquals(PROVIDER,prefs.getString("push.app",""));
        deliver(alert,0);
        assertEquals(0,manager.getActiveNotifications().length);
        deliver(obj("event","auth","stage","Closed"),0);
        // Simulate the next TDLib session without loading native libraries in the JVM.
        ReflectionHelpers.setField(client,"started",true);
        ReflectionHelpers.setField(client,"epoch",1);
        prefs.edit().putInt("slot",2).apply();
        deliver(obj("event","auth","stage","Ready"),1);
        assertFalse(Push.token(app).isEmpty());
        assertNotEquals("old-token",Push.token(app));
        deliver(alert,0);
        assertEquals(0,manager.getActiveNotifications().length);
        deliver(alert,1);
        assertEquals(1,manager.getActiveNotifications().length);
    }

    @Test public void lateAlertAfterSessionClosesCannotReappearBeforeTheNextSession(){
        client.change(2,false);
        deliver(obj("event","auth","stage","Closed"),0);
        deliver(obj("event","alert","group",8,"count",1,"added",true,"silent",false,
                "ids",new JSONArray().put(402)),0);
        assertEquals(0,app.getSystemService(android.app.NotificationManager.class).getActiveNotifications().length);
    }

    @Test public void expiredRegistrationCannotAcceptTheOldEndpointOrReply(){
        seed();
        prefs.edit().putBoolean("push.registered",true).apply();
        signal("UNREGISTERED","old-token");
        assertFalse(Push.active(app));
        assertTrue(Push.token(app).isEmpty());
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
        reply("old-token","old-revision");
        assertFalse(Push.active(app));
        assertFalse(prefs.contains("push.endpoint"));
    }

    @Test public void unregistrationCanMoveToTheRequestedInstalledDistributor(){
        seed();
        String next="org.example.next";
        ResolveInfo info=new ResolveInfo();
        info.activityInfo=new ActivityInfo();
        info.activityInfo.packageName=next;
        info.activityInfo.exported=true;
        Shadow.<ShadowPackageManager>extract(app.getPackageManager())
                .addResolveInfoForIntent(new Intent(Push.DISTRIBUTOR+"REGISTER"),info);
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"UNREGISTERED")
                .putExtra("token","old-token").putExtra("useDistributor",next));
        assertEquals(next,prefs.getString("push.app",""));
        assertFalse(Push.token(app).isEmpty());
        assertNotEquals("old-token",Push.token(app));
        reply("old-token","old-revision");
        assertFalse(Push.active(app));
    }

    @Test public void resumeDeliversOneCurrentStickerReceiptAlongsideTheDraftReceipt(){
        java.util.List<JSONObject> visible=new java.util.ArrayList<>();
        Native.Listener listener=visible::add;
        client.attach(listener);
        client.detach(listener);
        deliver(obj("event","stickerSent","chat",22,"replyToken",91,"reply",123),client.epoch());
        deliver(obj("event","stickerSent","chat",11,"replyToken",90,"reply",456),client.epoch());
        deliver(obj("event","stickerSent","chat",33,"replyToken",92,"reply",789),client.epoch()-1);
        deliver(obj("event","sent","chat",22,"token",7,"ok",true),client.epoch());
        client.attach(listener);
        assertEquals(2,visible.size());
        assertTrue(visible.stream().anyMatch(e->"sent".equals(e.optString("event"))));
        assertTrue(visible.stream().anyMatch(e->"stickerSent".equals(e.optString("event"))
                && e.optLong("chat")==22 && e.optLong("replyToken")==91));
        client.detach(listener);
        client.attach(listener);
        assertEquals(2,visible.size());
        client.detach(listener);
        deliver(obj("event","stickerSent","chat",22,"replyToken",93),client.epoch());
        client.change(2,false);
        client.attach(listener);
        assertEquals(2,visible.size());
    }

    @Test public void laterReceiptForAnOldChatCannotReplaceTheCurrentDraftReceipt(){
        // The composer assigns monotonically increasing submission tokens.
        deliver(obj("event","sent","chat",22,"token",91,"ok",true),client.epoch());
        deliver(obj("event","sent","chat",11,"token",90,"ok",false),client.epoch());
        java.util.List<JSONObject> visible=new java.util.ArrayList<>();
        client.attach(event->{if("sent".equals(event.optString("event")))visible.add(event);});
        assertEquals(1,visible.size());
        assertEquals(22,visible.get(0).optLong("chat"));
        assertEquals(91,visible.get(0).optLong("token"));
        assertTrue(visible.get(0).optBoolean("ok"));
        client.attach(visible::add);
        assertEquals(1,visible.size());
    }

    @Test public void telegramRateLimitWaitsBeforeRetryAndDoesNotBlockTheProvider(){
        seed();
        deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",90,
                "token","old-token","revision","old-revision"),client.epoch());
        assertFalse(prefs.getBoolean("push.server.blocked",false));
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        ShadowApplication appShadow=Shadow.extract(app);
        clock.idleFor(Duration.ofSeconds(89));
        assertFalse(appShadow.getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
        clock.idleFor(Duration.ofSeconds(2));
        assertTrue(appShadow.getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
    }

    @Test public void restartingDuringAFloodWaitRestoresOnlyTheRemainingDelay(){
        seed();
        deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",90,
                "token","old-token","revision","old-revision"),client.epoch());
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        clock.idleFor(Duration.ofSeconds(30));
        // Simulate process death: the provider preferences survive, but the
        // old Handler and static scheduled work cannot resume on their own.
        android.os.Handler handler=ReflectionHelpers.getStaticField(Push.class,"main");
        handler.removeCallbacksAndMessages(null);
        ReflectionHelpers.setStaticField(Push.class,"retryingRevision","");
        Push.resumeForProfile(app);
        Push.resumeForProfile(app);
        assertEquals("old-revision",ReflectionHelpers.getStaticField(Push.class,"retryingRevision"));
        ShadowApplication appShadow=Shadow.extract(app);
        clock.idleFor(Duration.ofSeconds(59));
        assertFalse(appShadow.getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,appShadow.getBroadcastIntents().stream().filter(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())).count());
    }

    @Test public void revocationStopsTheOldAccountsRegistrationBeforeAnotherSignIn(){
        for(String stage:new String[]{"LoggingOut","WaitPhoneNumber"}){
            seed();
            prefs.edit().putBoolean("push.registered",true).putBoolean("push.verified",true)
                    .putString("push.check","old-check").putString("push.auth","old-auth").apply();
            deliver(obj("event","auth","stage",stage),client.epoch());
            assertFalse(stage,Push.active(app));
            assertTrue(Push.token(app).isEmpty());
            assertEquals(PROVIDER,prefs.getString("push.app",""));
            for(String key:new String[]{"endpoint","registered","revision","verified","check","auth"})
                assertFalse(key,prefs.contains("push."+key));
            deliver(obj("event","auth","stage","Ready"),client.epoch());
            String next=Push.token(app);
            assertFalse(next.isEmpty());
            assertNotEquals("old-token",next);
            reply("old-token","old-revision");
            signal("UNREGISTERED","old-token");
            assertEquals(next,Push.token(app));
            assertFalse(Push.active(app));
        }
    }

    @Test @Config(sdk=23) public void signingOutRemovesTheOldUsersJobAndDeadline() throws Exception {
        seed();
        Push.registrationRejected(app,true,90);
        JobInfo job=pendingRetry();
        assertEquals("android.permission.BIND_JOB_SERVICE",
                app.getPackageManager().getServiceInfo(job.getService(),0).permission);
        deliver(obj("event","auth","stage","WaitPhoneNumber"),client.epoch());
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        seed();
        Push.registerEndpoint(app);
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        runJob(job);
        assertEquals(0,registrations());
    }

    @Test public void floodWaitBelongsToTheProfileEvenAcrossRoundTripSwitches(){
        seed();
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        Push.registrationRejected(app,true,90);
        clock.idleFor(Duration.ofSeconds(15));
        Push.pauseForProfile(app);
        prefs.edit().putInt("slot",2).apply();
        seed();
        Push.registerEndpoint(app);
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        Push.registrationRejected(app,true,30);
        assertEquals(30000,pendingRetry().getMinLatencyMillis());
        clock.idleFor(Duration.ofSeconds(15));
        Push.pauseForProfile(app);
        prefs.edit().putInt("slot",1).apply();
        seed();
        Push.registerEndpoint(app);
        assertEquals(60000,pendingRetry().getMinLatencyMillis());
        clock.idleFor(Duration.ofSeconds(59));
        assertEquals(0,registrations());
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,registrations());
    }

    @Test public void choosingAnotherProviderCannotBypassAnActiveFloodWait(){
        seed();
        Push.registrationRejected(app,true,90);
        Push.disconnect(app);
        seed();
        Push.registerEndpoint(app);
        assertEquals(90000,pendingRetry().getMinLatencyMillis());
    }

    @Test public void aPreviousProfilesRateLimitCannotBlockAnotherProfile(){
        seed();
        deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",90,
                "token","old-token","revision","old-revision"),client.epoch());
        Push.pauseForProfile(app);
        prefs.edit().putInt("slot",2).apply();
        seed();
        Push.registerEndpoint(app);
        assertTrue(app.getSystemService(JobScheduler.class).getAllPendingJobs().isEmpty());
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(91));
        assertFalse(Shadow.<ShadowApplication>extract(app).getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
    }

    @Test public void lateSuccessDoesNotShortenTheServerWaitForAReplacementEndpoint(){
        aLateReplyDuringFloodWait(true);
    }

    @Test public void lateRejectionDoesNotShortenTheServerWaitForAReplacementEndpoint(){
        aLateReplyDuringFloodWait(false);
    }

    private void aLateReplyDuringFloodWait(boolean success){
        seed();
        deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",90,
                "token","old-token","revision","old-revision"),client.epoch());
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        ShadowApplication appShadow=Shadow.extract(app);
        clock.idleFor(Duration.ofSeconds(30));
        deliver(obj("event","push","ok",success,"retryable",false,
                "token","old-token","revision","old-revision"),client.epoch());
        assertEquals(success,Push.active(app));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT+"-new"));
        assertFalse(Push.active(app));
        clock.idleFor(Duration.ofSeconds(59));
        assertFalse(appShadow.getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,appShadow.getBroadcastIntents().stream().filter(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())).count());
    }

    @Test public void concurrentRateLimitsKeepTheLongerWaitForTheSameEndpoint(){
        seed();
        for(int seconds:new int[]{0,90,4}){
            deliver(obj("event","push","ok",false,"retryable",true,"retryAfter",seconds,
                    "token","old-token","revision","old-revision"),client.epoch());
        }
        ShadowLooper clock=Shadow.extract(Looper.getMainLooper());
        ShadowApplication appShadow=Shadow.extract(app);
        clock.idleFor(Duration.ofSeconds(89));
        assertFalse(appShadow.getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
        clock.idleFor(Duration.ofSeconds(2));
        assertEquals(1,appShadow.getBroadcastIntents().stream().filter(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())).count());
    }

    @Test public void permanentFailureBelongsToTheRejectedEndpointOnly(){
        seed();
        deliver(obj("event","push","ok",false,"retryable",false,"token","old-token",
                "revision","old-revision"),client.epoch());
        assertTrue(prefs.getBoolean("push.server.blocked",false));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT));
        assertTrue(prefs.getBoolean("push.server.blocked",false));
        receiver.onReceive(app,new Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","old-token").putExtra("endpoint",ENDPOINT+"-new"));
        assertFalse(prefs.getBoolean("push.server.blocked",false));
        reply("old-token","old-revision");
        assertFalse(Push.active(app));
        reply("old-token",prefs.getString("push.revision",""));
        assertTrue(Push.active(app));
    }

    @Test public void rejectedTelegramRegistrationRequestsTheEndpointAgain(){
        seed();
        deliver(obj("event","push","ok",false,"retryable",true,"token","old-token","revision","old-revision"),0);
        assertFalse(Push.active(app));
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        assertTrue(Shadow.<ShadowApplication>extract(app).getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction()) && "old-token".equals(i.getStringExtra("token"))));
    }

    @Test public void permanentTelegramRejectionStopsDeliveryWithoutRetry(){
        seed();
        prefs.edit().putBoolean("push.registered",true).apply();
        deliver(obj("event","push","ok",false,"retryable",false,"token","old-token","revision","old-revision"),0);
        assertFalse(Push.active(app));
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
        assertFalse(Shadow.<ShadowApplication>extract(app).getBroadcastIntents().stream().anyMatch(
                i->(Push.DISTRIBUTOR+"REGISTER").equals(i.getAction())));
    }
}
