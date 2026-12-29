package io.rustics.gram;

import android.app.*;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.*;
import android.content.pm.ResolveInfo;
import android.os.*;
import java.util.ArrayList;
import java.util.UUID;

/** UnifiedPush transport. Only TDLib, never the distributor, provides message content. */
public final class Push extends BroadcastReceiver {
    static final String DISTRIBUTOR="org.unifiedpush.android.distributor.";
    static final String CONNECTOR="org.unifiedpush.android.connector.";
    static final String EMBEDDED="embedded-fcm";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("private",Context.MODE_PRIVATE);}
    static ArrayList<String> providers(Context c){
        ArrayList<String> result=new ArrayList<>();
        for(ResolveInfo info:c.getPackageManager().queryBroadcastReceivers(new Intent(DISTRIBUTOR+"REGISTER"),0)){
            if(info.activityInfo!=null && info.activityInfo.exported
                    && !WebPush.PROVIDER.equals(info.activityInfo.packageName)
                    && !result.contains(info.activityInfo.packageName))
                result.add(info.activityInfo.packageName);
        }
        return result;
    }
    static String token(Context c){return prefs(c).getString("push.token","");}
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static String probingRevision="";
    private static String retryingRevision="";
    private static Runnable registrationRetry;
    private static final int RETRY_JOB=0x525550;
    static boolean web(Context c){
        String provider=prefs(c).getString("push.app","");
        return EMBEDDED.equals(provider) || WebPush.PROVIDER.equals(provider);
    }
    static boolean legacy(Context c){
        return WebPush.PROVIDER.equals(prefs(c).getString("push.app",""));
    }
    static boolean active(Context c){
        return prefs(c).getBoolean("push.registered",false) && !token(c).isEmpty();
    }
    // Persist a stable code. Resource numbers can change across builds, and
    // display strings become stale as soon as the user switches languages.
    enum Status {
        // alpha.5 saved these shorter errors before the retry states were split.
        PROVIDER_REJECTED(R.string.ui_the_distributor_rejected_registration),
        TELEGRAM_REJECTED(R.string.ui_telegram_rejected_registration),
        REGISTERING(R.string.ui_registering),
        PROVIDER_TIMEOUT(R.string.ui_no_response_from_provider_check_its_settings),
        PROVIDER_UNAVAILABLE(R.string.ui_provider_unavailable),
        WAITING_FOR_PROFILE(R.string.ui_waiting_for_profile_connection),
        UNCONFIRMED_REMOVAL(R.string.ui_telegram_didnt_confirm_that_the_previous_web),
        PROVIDER_RETRY(R.string.ui_provider_unavailable_registration_will_be_retried_later),
        NEEDS_VAPID(R.string.ui_provider_requires_a_vapid_key),
        NEEDS_ACTION(R.string.ui_provider_requires_user_action),
        CHECKING_DELIVERY(R.string.ui_checking_delivery_via_microg_google_play),
        TEST_REJECTED(R.string.ui_gateway_rejected_the_test_signal),
        WEB_PUSH_FAILED(R.string.ui_couldnt_prepare_web_push),
        TEST_TIMEOUT(R.string.ui_no_response_to_the_test_signal),
        UNSUPPORTED_GATEWAY(R.string.ui_incompatible_web_push_gateway_address),
        CONNECTING(R.string.ui_connecting_to_telegram_3),
        TEST_RECEIVED(R.string.ui_test_delivered_registering_with_telegram),
        DISABLED(R.string.ui_registration_disabled),
        PROVIDER_BUSY(R.string.ui_provider_temporarily_unavailable),
        PLAY_CONNECTED(R.string.ui_microg_google_play_connected),
        UNIFIED_CONNECTED(R.string.ui_unifiedpush_connected),
        TELEGRAM_RETRY(R.string.ui_telegram_is_temporarily_unavailable_well_retry_registration),
        CHOOSE_PROVIDER(R.string.ui_telegram_rejected_registration_choose_a_delivery_method);

        final int label;
        Status(int label){this.label=label;}
        String text(){return Texts.get(label);}
    }

    static String statusText(Context c,String fallback){
        String saved=prefs(c).getString("push.status","");
        if(saved==null || saved.isEmpty())return fallback;
        for(Status status:Status.values())if(status.name().equals(saved))return status.text();
        // Pre-localization versions saved the Russian UI label in this field.
        android.content.res.Configuration config=new android.content.res.Configuration();
        config.setLocale(new java.util.Locale("ru"));
        Context legacy=c.createConfigurationContext(config);
        for(Status status:Status.values())if(legacy.getString(status.label).equals(saved))return status.text();
        return fallback;
    }

    static void status(Context c,Status state){
        prefs(c).edit().putString("push.status",state.name()).apply();
        Native.get(c).notice(state.text());
    }
    static void connect(Context c,String pkg){
        disconnect(c);
        prefs(c).edit().putString("push.app",pkg).putString("push.token",UUID.randomUUID().toString())
                .putString("push.status",Status.REGISTERING.name()).apply();
        refresh(c);
        String key=token(c);
        main.postDelayed(()->{
            if(key.equals(token(c)) && !prefs(c).contains("push.endpoint"))
                status(c,Status.PROVIDER_TIMEOUT);
        },20000);
    }
    static void refresh(Context c){
        if(restoreRetry(c))return;
        if(!token(c).isEmpty() && !prefs(c).getBoolean("push.blocked",false))send(c,"REGISTER",null);
    }
    static boolean hasGoogleServices(Context c){
        try {
            return c.getPackageManager().getApplicationInfo("com.google.android.gms",0).enabled;
        }catch(android.content.pm.PackageManager.NameNotFoundException missing){
            return false;
        }
    }
    static Intent distributorIntent(Context c,String provider,String action,String key){
        Intent registration=new Intent(DISTRIBUTOR+action).putExtra("token",key)
                .putExtra("application",c.getPackageName()).addFlags(Intent.FLAG_RECEIVER_FOREGROUND);
        return EMBEDDED.equals(provider)?registration.setClass(c,EmbeddedDistributor.class):registration.setPackage(provider);
    }
    private static void send(Context c,String action,String id){
        String pkg=prefs(c).getString("push.app","");
        if(pkg.isEmpty() || token(c).isEmpty())return;
        Intent intent=distributorIntent(c,pkg,action,token(c));
        if(id!=null)intent.putExtra("id",id);
        try{
            if(Build.VERSION.SDK_INT>=34){
                BroadcastOptions opts=BroadcastOptions.makeBasic();
                opts.setShareIdentityEnabled(true);
                c.sendBroadcast(intent,null,opts.toBundle());
            }else{
                intent.putExtra("pi",PendingIntent.getBroadcast(c,0,new Intent().setPackage("org.unifiedpush.dummy_app"),
                        PendingIntent.FLAG_IMMUTABLE));
                c.sendBroadcast(intent);
            }
        }catch(SecurityException ex){prefs(c).edit().putString("push.status",Status.PROVIDER_UNAVAILABLE.name()).apply();}
    }
    static void disconnect(Context c){
        if(token(c).isEmpty()){forget(c);return;}
        send(c,"UNREGISTER",null);
        unregister(c);
        forget(c);
    }
    static void pauseForProfile(Context c){
        String provider=prefs(c).getString("push.app","");
        disconnect(c);
        if(!provider.isEmpty())prefs(c).edit().putString("push.app",provider)
                .putString("push.status",Status.WAITING_FOR_PROFILE.name()).apply();
    }
    static void resumeForProfile(Context c){
        retirePendingWebPush(c);
        String provider=prefs(c).getString("push.app","");
        if(!provider.isEmpty() && token(c).isEmpty())connect(c,provider);
        else if(!restoreRetry(c))registerEndpoint(c);
    }
    private static void unregister(Context c){
        if(web(c) && prefs(c).contains(retryPrefix(prefs(c))+"retireWeb")){
            retirePendingWebPush(c);
            return;
        }
        Native.get(c).submit(Native.obj("cmd","push","value","","token","","web",web(c)));
    }
    // TDLib keeps one Web Push registration per account. Retire a superseded
    // address even if the replacement is unsupported or its local probe fails.
    // A cold client replays this ticket when its own session reaches Ready.
    private static void replaceWebPush(Context c){
        SharedPreferences p=prefs(c);
        if(p.contains(retryPrefix(p)+"retireWeb"))return;
        if(!p.contains("push.endpoint") || (!p.getBoolean("push.verified",false) && !active(c)))return;
        p.edit().putString(retryPrefix(p)+"retireWeb",UUID.randomUUID().toString()).apply();
        Native.get(c).pushWake();
        retirePendingWebPush(c);
    }
    private static void retirePendingWebPush(Context c){
        SharedPreferences p=prefs(c);
        String ticket=p.getString(retryPrefix(p)+"retireWeb","");
        if(!ticket.isEmpty() && Native.get(c).readyForPush(p.getInt("slot",1))){
            Native.get(c).submit(Native.obj("cmd","push","value","","token","","web",true,"revision",ticket));
        }
    }
    static void webPushRetired(Context c,String ticket,boolean confirmed,long retryAfter){
        SharedPreferences p=prefs(c);
        String prefix=retryPrefix(p), key=prefix+"retireWeb";
        if(ticket.isEmpty() || !ticket.equals(p.getString(key,"")))return;
        p.edit().remove(key).apply();
        if(!confirmed){
            // TDLib clears its saved token even on an unregister error. A
            // second empty request can succeed locally without contacting
            // Telegram. Never re-register the discarded address to retry.
            if(retryAfter>0){
                long wait=Math.max(remaining(c,prefix),1000L*Math.min(0xffffffffL,retryAfter));
                deadline(c,prefix,wait).apply();
            }
            if(web(c))status(c,Status.UNCONFIRMED_REMOVAL);
        }
        if(web(c))registerEndpoint(c);
    }
    private static void forget(Context c){
        finishRegistration(c).remove("push.token").remove("push.app").remove("push.endpoint").remove("push.status")
            .remove("push.public").remove("push.auth").remove("push.check").remove("push.verified")
            .remove("push.announced")
            .remove("push.registered").remove("push.revision").remove("push.unavailable")
            .remove("push.retry").remove("push.blocked").remove("push.server.retry")
            .remove("push.server.blocked").apply();
    }
    private static void registrationFailed(Context c,String reason){
        SharedPreferences p=prefs(c);
        String provider=p.getString("push.app","");
        int attempt=Math.min(p.getInt("push.retry",0)+1,10);
        forget(c);
        if(provider.isEmpty())return;
        String replacement=UUID.randomUUID().toString();
        boolean retry="INTERNAL_ERROR".equals(reason) || "NETWORK".equals(reason);
        boolean blocked="VAPID_REQUIRED".equals(reason);
        Status message=retry?Status.PROVIDER_RETRY:
                blocked?Status.NEEDS_VAPID:Status.NEEDS_ACTION;
        p.edit().putString("push.app",provider).putString("push.token",replacement)
                .putInt("push.retry",attempt).putBoolean("push.blocked",blocked)
                .putString("push.status",message.name()).apply();
        if(retry){
            long delay=Math.min(900000L,("NETWORK".equals(reason)?30000L:2000L) << (attempt-1));
            scheduleRetry(c,"",delay);
        }
    }
    private static void cancelRetry(Context c){
        if(registrationRetry!=null)main.removeCallbacks(registrationRetry);
        registrationRetry=null;
        retryingRevision="";
        SharedPreferences p=prefs(c);
        if(!p.contains("push.wake.ticket"))return;
        p.edit().remove("push.wake.ticket").remove("push.wake.slot").remove("push.wake.revision")
                .remove("push.wake.since").remove("push.wake.delay").remove("push.wake.retryAt")
                .remove("push.wake.boot").remove("push.wake.scheduled").apply();
        JobScheduler scheduler=c.getSystemService(JobScheduler.class);
        if(scheduler!=null){
            try{scheduler.cancel(RETRY_JOB);}
            catch(IllegalStateException|SecurityException ignored){
                // The ticket is already invalid. A late system callback cannot register again.
            }
        }
    }

    private static String retryPrefix(SharedPreferences p){
        return "push.server."+p.getInt("slot",1)+".";
    }

    static void signedOut(Context c){
        // Telegram can revoke the session without a local logout command.
        // Preserve the choice of provider only. A new user gets a new token.
        pauseForProfile(c);
        clearRetry(c).remove(retryPrefix(prefs(c))+"retireWeb").apply();
    }

    private static SharedPreferences.Editor clearRetry(Context c){
        cancelRetry(c);
        String prefix=retryPrefix(prefs(c));
        return prefs(c).edit().remove(prefix+"since").remove(prefix+"delay").remove(prefix+"retryAt")
                .remove(prefix+"boot");
    }

    static SharedPreferences.Editor finishRegistration(Context c){
        // A concurrent request can finish after Telegram imposed a wait.
        // Stop this callback but retain this profile's deadline even if it is
        // temporarily inactive, or another distributor supplies an endpoint.
        if(remaining(c,retryPrefix(prefs(c)))<=0)return clearRetry(c);
        cancelRetry(c);
        return prefs(c).edit();
    }

    private static long bootId(Context c){
        if(Build.VERSION.SDK_INT>=24){
            try{
                int count=android.provider.Settings.Global.getInt(c.getContentResolver(),
                        android.provider.Settings.Global.BOOT_COUNT,-1);
                if(count>=0)return count;
            }catch(SecurityException ignored){}
        }
        return -1-prefs(c).getLong("push.boot",0);
    }
    static void booted(Context c){
        // API 23 has no BOOT_COUNT. A package upgrade isn't a boot.
        SharedPreferences p=prefs(c);
        if(bootId(c)<0)p.edit().putLong("push.boot",p.getLong("push.boot",0)+1).apply();
        for(int slot=1;slot<=3;slot++)remaining(c,"push.server."+slot+".");
    }
    private static SharedPreferences.Editor deadline(Context c,String prefix,long delay){
        return prefs(c).edit().putLong(prefix+"boot",bootId(c))
                .putLong(prefix+"since",SystemClock.elapsedRealtime())
                .putLong(prefix+"delay",delay)
                .putLong(prefix+"retryAt",System.currentTimeMillis()+delay);
    }
    private static long remaining(Context c,String prefix){
        SharedPreferences p=prefs(c);
        long delay=p.getLong(prefix+"delay",0);
        if(delay<=0)return 0;
        // Uptime can already be greater than the previous boot's saved value.
        // Use the wall clock only across boots, then restore a monotonic timer.
        long elapsed=SystemClock.elapsedRealtime()-p.getLong(prefix+"since",0);
        long boot=bootId(c);
        if(elapsed>=0 && p.getLong(prefix+"boot",boot)==boot)return Math.max(0,delay-elapsed);
        long wall=p.getLong(prefix+"retryAt",0)-System.currentTimeMillis();
        long left=Math.max(0,Math.min(delay,wall));
        deadline(c,prefix,left).apply();
        return left;
    }

    private static boolean waitingForRetry(Context c,SharedPreferences p){
        long wait=remaining(c,retryPrefix(p));
        if(wait<=0)return false;
        String key=token(c), revision=p.getString("push.revision","");
        if(key.isEmpty() || revision.isEmpty() || revision.equals(retryingRevision))return true;
        scheduleRetry(c,revision,wait);
        return true;
    }

    private static void scheduleRetry(Context c,String revision,long wait){
        Context app=c.getApplicationContext();
        cancelRetry(app);
        SharedPreferences p=prefs(app);
        String ticket=UUID.randomUUID().toString();
        deadline(app,"push.wake.",wait).putString("push.wake.ticket",ticket)
                .putInt("push.wake.slot",p.getInt("slot",1)).putString("push.wake.revision",revision).apply();
        armTimer(app,ticket,revision,wait);
        scheduleWake(app,ticket,wait);
    }

    private static void armTimer(Context app,String ticket,String revision,long wait){
        if(registrationRetry!=null)main.removeCallbacks(registrationRetry);
        retryingRevision=revision;
        registrationRetry=()->runRetry(app,ticket);
        main.postDelayed(registrationRetry,wait);
    }

    private static long remainingWake(Context c,SharedPreferences p,String revision){
        long wait=remaining(c,"push.wake.");
        // Rebase the server deadline at the same time as the wake ticket.
        return revision.isEmpty()?wait:Math.max(wait,remaining(c,retryPrefix(p)));
    }

    // On foreground or boot, check the actual system job. A successful schedule
    // in the old process does not guarantee that the job is still pending.
    static boolean restoreRetry(Context c){
        Context app=c.getApplicationContext();
        SharedPreferences p=prefs(app);
        String ticket=p.getString("push.wake.ticket","");
        if(ticket.isEmpty())return false;
        String revision=p.getString("push.wake.revision","");
        if(p.getInt("push.wake.slot",0)!=p.getInt("slot",1) || token(app).isEmpty()
                || (!revision.isEmpty() && !revision.equals(p.getString("push.revision","")))){
            cancelRetry(app);
            return false;
        }
        long wait=remainingWake(app,p,revision);
        if(wait<=0){runRetry(app,ticket);return true;}
        armTimer(app,ticket,revision,wait);
        if(!hasWake(app,ticket))scheduleWake(app,ticket,wait);
        return true;
    }

    private static boolean hasWake(Context app,String ticket){
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(scheduler==null)return false;
        try{
            JobInfo job=null;
            if(Build.VERSION.SDK_INT>=24)job=scheduler.getPendingJob(RETRY_JOB);
            else{
                for(JobInfo pending:scheduler.getAllPendingJobs()){
                    if(pending.getId()==RETRY_JOB){job=pending;break;}
                }
            }
            return job!=null && ticket.equals(job.getExtras().getString("ticket",""));
        }catch(IllegalStateException|SecurityException unavailable){
            return false;
        }
    }

    private static void scheduleWake(Context app,String ticket,long wait){
        // The system can wake a cold process. The job carries no endpoint,
        // user ID or push token, and shares one ticket with the live timer.
        JobScheduler scheduler=app.getSystemService(JobScheduler.class);
        if(scheduler==null)return;
        PersistableBundle extras=new PersistableBundle();
        extras.putString("ticket",ticket);
        try {
            scheduler.schedule(new JobInfo.Builder(RETRY_JOB,new ComponentName(app,Retry.class))
                    .setMinimumLatency(wait).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true).setExtras(extras).build());
        } catch(IllegalStateException|SecurityException ignored){
            // Restricted devices still have the in-process timer and resume path.
        }
    }

    private static void runRetry(Context c,String ticket){
        SharedPreferences p=prefs(c);
        if(ticket.isEmpty() || !ticket.equals(p.getString("push.wake.ticket","")))return;
        String revision=p.getString("push.wake.revision","");
        int slot=p.getInt("push.wake.slot",0);
        if(slot!=p.getInt("slot",1) || token(c).isEmpty() || active(c)
                || p.getBoolean("push.server.blocked",false) || p.getBoolean("push.unavailable",false)
                || (!revision.isEmpty() && !revision.equals(p.getString("push.revision","")))){
            cancelRetry(c);
            return;
        }
        long wait=remainingWake(c,p,revision);
        if(wait>0){
            // This callback will finish its job. Keep the same ticket until it is due.
            Context app=c.getApplicationContext();
            armTimer(app,ticket,revision,wait);
            scheduleWake(app,ticket,wait);
            return;
        }
        cancelRetry(c);
        if(!revision.isEmpty() || !p.contains("push.endpoint"))refresh(c);
    }

    public static final class Retry extends JobService {
        @Override public boolean onStartJob(JobParameters params){
            runRetry(this,params.getExtras().getString("ticket",""));
            return false;
        }
        @Override public boolean onStopJob(JobParameters params){return false;}
    }

    static void registrationRejected(Context c,boolean retryable,long retryAfterSeconds){
        SharedPreferences p=prefs(c);
        if(!retryable){
            finishRegistration(c).remove("push.registered").putBoolean("push.server.blocked",true).apply();
            return;
        }
        String key=token(c), revision=p.getString("push.revision","");
        if(key.isEmpty() || revision.isEmpty() || p.getBoolean("push.server.blocked",false))return;
        long previous=remaining(c,retryPrefix(p));
        int attempt=Math.max(1,Math.min(p.getInt("push.server.retry",0)+(previous==0?1:0),10));
        long backoff=Math.min(900000L,2000L << (attempt-1));
        long delay=Math.max(previous>0?previous:backoff,1000L*Math.min(0xffffffffL,Math.max(0L,retryAfterSeconds)));
        String prefix=retryPrefix(p);
        deadline(c,prefix,delay).remove("push.registered").putInt("push.server.retry",attempt).apply();
        waitingForRetry(c,p);
    }
    static void registerEndpoint(Context c){
        String url=prefs(c).getString("push.endpoint","");
        SharedPreferences p=prefs(c);
        if(token(c).isEmpty() || !validEndpoint(url) || p.getBoolean("push.unavailable",false)
                || p.getBoolean("push.server.blocked",false))return;
        if(web(c) && (!p.getBoolean("push.verified",false) || !WebPush.gateway(url)
                || p.contains(retryPrefix(p)+"retireWeb")))return;
        if(waitingForRetry(c,p))return;
        Native.get(c).submit(Native.obj("cmd","push","value",url,"token",token(c),"web",web(c),
                "revision",p.getString("push.revision",""),"publicKey",p.getString("push.public",""),
                "authKey",p.getString("push.auth","")));
    }
    private static void checkGateway(Context c,String url,String revision){
        if(revision.isEmpty() || revision.equals(probingRevision))return;
        probingRevision=revision;
        status(c,Status.CHECKING_DELIVERY);
        new Thread(()->{
            try {
                WebPush request=new WebPush();
                String digest=WebPush.digest(request.probe);
                main.post(()->{
                    if(!revision.equals(prefs(c).getString("push.revision","")))return;
                    prefs(c).edit().putString("push.public",request.publicKey)
                        .putString("push.auth",request.authKey).putString("push.check",digest).apply();
                    new Thread(()->{
                        try { if(request.send(url))return; }catch(Exception ignored){}
                        main.post(()->checkFailed(c,revision,Status.TEST_REJECTED));
                    },"rustics-probe").start();
                });
            }catch(Exception ex){
                main.post(()->checkFailed(c,revision,Status.WEB_PUSH_FAILED));
            }
        },"rustics-push-key").start();
        main.postDelayed(()->checkFailed(c,revision,Status.TEST_TIMEOUT),65000);
    }
    private static void checkFailed(Context c,String revision,Status state){
        if(revision.equals(probingRevision))probingRevision="";
        if(!revision.equals(prefs(c).getString("push.revision","")) ||
                prefs(c).getBoolean("push.verified",false) || !prefs(c).contains("push.endpoint"))return;
        rejectGateway(c,state);
    }
    private static void rejectGateway(Context c,Status state){
        // An unsupported replacement or a failed local probe still follows
        // NEW_ENDPOINT. Keep that fact for this token, not the previous address.
        cancelRetry(c);
        prefs(c).edit().putBoolean("push.announced",true).remove("push.check")
                .remove("push.endpoint").remove("push.revision").remove("push.verified")
                .remove("push.public").remove("push.auth").remove("push.registered").apply();
        status(c,state);
    }
    private static boolean fits(String value,int bytes){
        return value!=null && value.length()<=bytes
                && value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=bytes;
    }
    static boolean validEndpoint(String url){
        return fits(url,1000) && url.regionMatches(true,0,"https://",0,8) && RichText.safeUrl(url);
    }
    @Override public void onReceive(Context context,Intent intent){
        Context c=context.getApplicationContext();
        String action=intent.getAction(), key=token(c);
        if(key.isEmpty() || action==null || !action.startsWith(CONNECTOR))return;
        if(!key.equals(intent.getStringExtra("token")))return;
        String id=intent.getStringExtra("id");
        if(id!=null && !fits(id,100))return;
        if((CONNECTOR+"NEW_ENDPOINT").equals(action) && !validEndpoint(intent.getStringExtra("endpoint")))return;
        if(id!=null)send(c,"MESSAGE_ACK",id);
        switch(action.substring(CONNECTOR.length())){
            case "NEW_ENDPOINT":
                String url="https://"+intent.getStringExtra("endpoint").substring(8);
                if(web(c) && !url.equals(prefs(c).getString("push.endpoint","")))replaceWebPush(c);
                if(web(c) && !WebPush.gateway(url)){
                    rejectGateway(c,Status.UNSUPPORTED_GATEWAY);
                    break;
                }
                if(url.equals(prefs(c).getString("push.endpoint",""))){
                    if(!active(c)){
                        prefs(c).edit().remove("push.unavailable").remove("push.retry").remove("push.blocked").apply();
                        Native.get(c).pushWake();
                        if(web(c) && !prefs(c).getBoolean("push.verified",false)){
                            checkGateway(c,url,prefs(c).getString("push.revision",""));
                        }else registerEndpoint(c);
                    }
                    return;
                }
                Native.get(c).pushWake();
                cancelRetry(c);
                String revision=UUID.randomUUID().toString();
                prefs(c).edit().putString("push.endpoint",url).putString("push.revision",revision)
                        .remove("push.check").remove("push.verified").remove("push.registered").remove("push.unavailable")
                        .remove("push.retry").remove("push.blocked")
                        .remove("push.server.blocked").remove("push.server.retry")
                        .putString("push.status",Status.CONNECTING.name()).apply();
                if(web(c))checkGateway(c,url,revision);
                else {
                    Native.get(c).ensureRunning();
                    registerEndpoint(c);
                }
                break;
            case "MESSAGE":
                if(!prefs(c).contains("push.endpoint"))return;
                if(web(c) && !prefs(c).getBoolean("push.verified",false)){
                    byte[] data=intent.getByteArrayExtra("bytesMessage");
                    if(data==null || data.length>4096)return;
                    try{
                        if(!WebPush.digest(data).equals(prefs(c).getString("push.check","")))return;
                    }catch(java.security.GeneralSecurityException ex){return;}
                    prefs(c).edit().putBoolean("push.verified",true).remove("push.check").apply();
                    probingRevision="";
                    status(c,Status.TEST_RECEIVED);
                    Native.get(c).pushWake();
                    registerEndpoint(c);
                }else {
                    Native.get(c).pushWake();
                }
                break;
            case "REGISTRATION_FAILED":
                // UnifiedPush requires ignoring failures after NEW_ENDPOINT for this token.
                if(prefs(c).contains("push.endpoint") || prefs(c).getBoolean("push.announced",false))return;
                registrationFailed(c,intent.getStringExtra("reason"));
                return;
            case "UNREGISTERED":
                String previous=prefs(c).getString("push.app","");
                String next=intent.getStringExtra("useDistributor");
                Native.get(c).pushWake();
                unregister(c);
                forget(c);
                if(next!=null && !next.equals(previous) && providers(c).contains(next)){
                    connect(c,next);
                    return;
                }
                prefs(c).edit().putString("push.status",Status.DISABLED.name()).apply();
                return;
            case "TEMP_UNAVAILABLE":
                SharedPreferences p=prefs(c);
                cancelRetry(c);
                // Invalidate outstanding Telegram replies until the distributor re-announces the endpoint.
                if(p.contains("push.revision")){
                    p.edit().putString("push.revision",UUID.randomUUID().toString()).apply();
                }
                p.edit().putBoolean("push.unavailable",true).remove("push.registered").apply();
                Native.get(c).pushWake();
                status(c,Status.PROVIDER_BUSY);
                break;
            default:return;
        }
        // Keep a cold process alive while TDLib receives the corresponding updates.
        PendingResult result=goAsync();
        if(result!=null)new Handler(Looper.getMainLooper()).postDelayed(result::finish,8000);
    }
    public static final class Binding extends Service {
        @Override public IBinder onBind(Intent i){return new Binder();}
    }
}
