package io.rustics.gram;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import org.json.JSONObject;

import static io.rustics.gram.Native.obj;

/** Opt-in, at most one extra account, only while the direct delivery service is running. */
final class SecondaryProfile implements ComponentCallbacks2, SharedPreferences.OnSharedPreferenceChangeListener {
    interface Output {void send(JSONObject command);}
    private static final String SETTING="alerts.secondary";
    private static final long RETRY_MEMORY_MS=60_000L;
    private static long next;
    private final Context app;
    private final SharedPreferences prefs;
    private final Output output;
    private final SecondaryAlerts alerts;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ConnectivityManager network;
    private final Runnable recheck=this::refresh;
    private final Runnable recover=()->{pressure=false;refresh();};
    private int primary,epoch,running;
    private boolean ready,service,observing,pressure,failed,verified,foreground;
    private volatile long token;

    SecondaryProfile(Context context,Output output){
        this.app=context.getApplicationContext();
        this.output=output;
        prefs=AppSettings.preferences(app);
        network=app.getSystemService(ConnectivityManager.class);
        alerts=new SecondaryAlerts(app);
        // Old taps cannot identify a live subscription after a process restart.
        if(selected()!=0)alerts.clear();
    }

    private final BroadcastReceiver power=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){schedule();}
    };
    private final ConnectivityManager.NetworkCallback changes=new ConnectivityManager.NetworkCallback(){
        @Override public void onAvailable(Network n){schedule();}
        @Override public void onLost(Network n){schedule();}
        @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){schedule();}
    };

    private void schedule(){
        main.removeCallbacks(recheck);
        main.post(recheck);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences preferences,String key){
        if(key==null || key.equals("direct") || key.equals("alerts") || key.equals(ResourcePolicy.MODE)
                || key.equals("slot") || key.equals("qr.user."+selected()))schedule();
    }

    private boolean observe(){
        if(observing)return true;
        if(network==null)return false;
        observing=true;
        try{
            prefs.registerOnSharedPreferenceChangeListener(this);
            app.registerComponentCallbacks(this);
            IntentFilter filter=new IntentFilter(Intent.ACTION_POWER_CONNECTED);
            filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
            filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            filter.addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED);
            if(Build.VERSION.SDK_INT==23)filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
            if(Build.VERSION.SDK_INT>=33)app.registerReceiver(power,filter,Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(power,filter);
            if(Build.VERSION.SDK_INT>=24)network.registerDefaultNetworkCallback(changes);
            else network.registerNetworkCallback(new NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build(),changes);
            return true;
        }catch(RuntimeException unavailable){
            unobserve();
            return false;
        }
    }

    private void unobserve(){
        if(!observing)return;
        observing=false;
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        app.unregisterComponentCallbacks(this);
        try{app.unregisterReceiver(power);}catch(RuntimeException ignored){}
        try{network.unregisterNetworkCallback(changes);}catch(RuntimeException ignored){}
        main.removeCallbacks(recheck);
    }

    void service(boolean active){
        service=active;
        refresh();
    }
    void foreground(boolean visible){
        foreground=visible;
        refresh();
    }
    void session(int slot,int generation,boolean active){
        if(primary!=slot || epoch!=generation){
            halt();
            failed=false;
        }
        primary=slot;
        epoch=generation;
        ready=active;
        refresh();
    }

    int selected(){return prefs.getInt(SETTING,0);}

    boolean known(int slot){
        return slot>=1 && slot<=3 && slot!=primary && prefs.contains("db."+slot)
                && !prefs.getString("qr.user."+slot,"").isEmpty();
    }

    boolean select(int slot){
        if(slot==0){forget();return true;}
        if(!ready || !known(slot))return false;
        prefs.edit().putInt(SETTING,slot).apply();
        failed=false;
        refresh();
        return true;
    }

    void forget(){
        prefs.edit().remove(SETTING).apply();
        failed=false;
        halt();
        unobserve();
    }

    private void halt(){
        if(running==0)return;
        long previous=token;
        token=0;
        verified=false;
        output.send(obj("cmd","secondaryStop","slot",running,"token",previous,"epoch",epoch,"primary",primary));
        running=0;
        alerts.clear();
    }

    private boolean permitted(){
        int mode=ResourcePolicy.mode(app);
        if(!service || !ready || pressure || failed || !Delivery.direct(app)
                || !prefs.getBoolean("alerts",false) || prefs.getInt("slot",1)!=primary
                || mode==2 || (foreground && ResourcePolicy.lightweight()))return false;
        try{
            // The Activity stops observing power in the background. Sample Auto mode here too.
            if(mode==1 && ResourcePolicy.constrained(app))return false;
            if(!alerts.allowed())return false;
            BatteryManager battery=app.getSystemService(BatteryManager.class);
            PowerManager power=app.getSystemService(PowerManager.class);
            ActivityManager memory=app.getSystemService(ActivityManager.class);
            if(battery==null || !battery.isCharging() || power==null || power.isPowerSaveMode()
                    || power.isDeviceIdleMode() || memory==null || memory.isLowRamDevice())return false;
            ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
            memory.getMemoryInfo(info);
            if(info.lowMemory || info.availMem<Math.max(256L<<20,info.threshold))return false;
            Network active=network.getActiveNetwork();
            NetworkCapabilities caps=active==null?null:network.getNetworkCapabilities(active);
            return caps!=null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        }catch(RuntimeException unavailable){return false;}
    }

    void refresh(){
        int slot=selected();
        if(slot==0 || !ready || !service || !known(slot) || failed){
            halt();
            unobserve();
            return;
        }
        if(!observe() || !permitted()){
            halt();
            return;
        }
        if(running==slot)return;
        halt();
        running=slot;
        token=next=Math.max(next+1,SystemClock.elapsedRealtimeNanos());
        // The last UI policy may predate the service's power/network callbacks.
        // The transport must see the fresh policy before it validates this start.
        if(!foreground && ResourcePolicy.lightweight())
            output.send(obj("cmd","resourcePolicy","lightweight",false));
        output.send(obj("cmd","secondaryStart","slot",slot,"token",token,"epoch",epoch,"primary",primary));
    }

    // Only the transport thread reads this; the vault and session stay on that thread.
    boolean requested(long ticket){return ticket>0 && token==ticket;}

    void accept(JSONObject event){
        if(running==0 || event.optLong("token")!=token || event.optInt("slot")!=running)return;
        if(!permitted() || running!=selected()){halt();return;}
        if("secondaryState".equals(event.optString("event"))){
            switch(event.optString("stage")){
                case "ready":verified=true;break;
                case "invalid":forget();break;
                case "error":case "closed":failed=true;halt();unobserve();break;
            }
        }else if(verified)alerts.update(running,token,event);
    }

    boolean matches(Intent tap){
        return tap!=null && SecondaryAlerts.ACTION.equals(tap.getAction()) && verified
                && running>0 && running==selected() && tap.getIntExtra("secondarySlot",0)==running
                && tap.getLongExtra("secondaryToken",0)==token && permitted();
    }

    String status(){
        int slot=selected();
        if(slot==0)return Texts.get(R.string.secondary_off);
        int state=failed?R.string.secondary_failed:verified?R.string.secondary_active:
                running!=0?R.string.secondary_connecting:R.string.secondary_paused;
        return Texts.get(R.string.ui_account)+slot+" · "+Texts.get(state);
    }

    @Override public void onLowMemory(){
        pressure=true;
        halt();
        main.removeCallbacks(recover);
        main.postDelayed(recover,RETRY_MEMORY_MS);
    }
    @Override public void onTrimMemory(int level){
        if(level>=TRIM_MEMORY_RUNNING_LOW && level!=TRIM_MEMORY_UI_HIDDEN)onLowMemory();
    }
    @Override public void onConfigurationChanged(Configuration config){}
}
