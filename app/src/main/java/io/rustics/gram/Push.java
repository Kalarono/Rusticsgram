package io.rustics.gram;

import android.app.*;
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
        REGISTERING(R.string.ui_registering),
        PROVIDER_TIMEOUT(R.string.ui_no_response_from_provider_check_its_settings),
        PROVIDER_UNAVAILABLE(R.string.ui_provider_unavailable),
        CHECKING_DELIVERY(R.string.ui_checking_delivery_via_microg_google_play),
        TEST_REJECTED(R.string.ui_gateway_rejected_the_test_signal),
        WEB_PUSH_FAILED(R.string.ui_couldnt_prepare_web_push),
        TEST_TIMEOUT(R.string.ui_no_response_to_the_test_signal),
        UNSUPPORTED_GATEWAY(R.string.ui_incompatible_web_push_gateway_address),
        CONNECTING(R.string.ui_connecting_to_telegram_3),
        TEST_RECEIVED(R.string.ui_test_delivered_registering_with_telegram),
        PROVIDER_REJECTED(R.string.ui_the_distributor_rejected_registration),
        DISABLED(R.string.ui_registration_disabled),
        PROVIDER_BUSY(R.string.ui_provider_temporarily_unavailable),
        PLAY_CONNECTED(R.string.ui_microg_google_play_connected),
        UNIFIED_CONNECTED(R.string.ui_unifiedpush_connected),
        TELEGRAM_REJECTED(R.string.ui_telegram_rejected_registration);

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
        if(!token(c).isEmpty())send(c,"REGISTER",null);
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
    private static void unregister(Context c){
        Native.get(c).submit(Native.obj("cmd","push","value","","token","","web",web(c)));
    }
    private static void forget(Context c){
        prefs(c).edit().remove("push.token").remove("push.app").remove("push.endpoint").remove("push.status")
            .remove("push.public").remove("push.auth").remove("push.check").remove("push.verified")
            .remove("push.registered").remove("push.revision").remove("push.unavailable").apply();
    }
    static void registerEndpoint(Context c){
        String url=prefs(c).getString("push.endpoint","");
        SharedPreferences p=prefs(c);
        if(token(c).isEmpty() || !validEndpoint(url) || p.getBoolean("push.unavailable",false))return;
        if(web(c) && (!p.getBoolean("push.verified",false) || !WebPush.gateway(url)))return;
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
        prefs(c).edit().remove("push.check").remove("push.endpoint").remove("push.revision").apply();
        status(c,state);
    }
    static boolean validEndpoint(String url){
        return url!=null && url.length()<=1000 && url.startsWith("https://") && RichText.safeUrl(url);
    }
    @Override public void onReceive(Context context,Intent intent){
        Context c=context.getApplicationContext();
        String action=intent.getAction(), key=token(c);
        if(key.isEmpty() || action==null || !action.startsWith(CONNECTOR))return;
        if(!key.equals(intent.getStringExtra("token")))return;
        String id=intent.getStringExtra("id");
        if(id!=null && id.length()<=100)send(c,"MESSAGE_ACK",id);
        switch(action.substring(CONNECTOR.length())){
            case "NEW_ENDPOINT":
                String url=intent.getStringExtra("endpoint");
                if(!validEndpoint(url))return;
                if(url.equals(prefs(c).getString("push.endpoint",""))){
                    if(!active(c)){
                        prefs(c).edit().remove("push.unavailable").apply();
                        Native.get(c).pushWake();
                        if(web(c) && !prefs(c).getBoolean("push.verified",false)){
                            checkGateway(c,url,prefs(c).getString("push.revision",""));
                        }else registerEndpoint(c);
                    }
                    return;
                }
                if(web(c) && !WebPush.gateway(url)){
                    status(c,Status.UNSUPPORTED_GATEWAY);
                    return;
                }
                Native.get(c).pushWake();
                String revision=UUID.randomUUID().toString();
                prefs(c).edit().putString("push.endpoint",url).putString("push.revision",revision)
                        .remove("push.check").remove("push.verified").remove("push.registered").remove("push.unavailable")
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
                if(prefs(c).contains("push.endpoint"))return;
                forget(c);
                prefs(c).edit().putString("push.status",Status.PROVIDER_REJECTED.name()).apply();
                return;
            case "UNREGISTERED":
                Native.get(c).pushWake();
                unregister(c);
                forget(c);
                prefs(c).edit().putString("push.status",Status.DISABLED.name()).apply();
                return;
            case "TEMP_UNAVAILABLE":
                SharedPreferences p=prefs(c);
                // Invalidate outstanding Telegram replies until the distributor re-announces the endpoint.
                if(p.getBoolean("push.registered",false) || p.getBoolean("push.verified",false)){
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
