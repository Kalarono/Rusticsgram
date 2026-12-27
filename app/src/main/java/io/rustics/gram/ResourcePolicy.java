package io.rustics.gram;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

/** Limits for the visible client. Personal download and accessibility choices stay intact. */
final class ResourcePolicy implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String MODE="resources.mode", HIDE_STORIES="resources.storiesOff";
    static final String[] MODES={"standard","auto","ultra"};
    private static volatile boolean lightweight;
    private final MainActivity host;
    private boolean started, registered, pressure;
    private int mode;
    private final BroadcastReceiver power=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(started && mode==1)apply(false);
        }
    };

    ResourcePolicy(MainActivity host){this.host=host;}

    static boolean lightweight(){return lightweight;}
    static boolean storiesOff(Context context){
        return AppSettings.preferences(context).getBoolean(HIDE_STORIES,false);
    }
    static int mode(Context context){
        String value=AppSettings.preferences(context).getString(MODE,"standard");
        for(int i=1;i<MODES.length;i++)if(MODES[i].equals(value))return i;
        return 0;
    }

    void start(){
        if(started)return;
        pressure=false;
        AppSettings.preferences(host).registerOnSharedPreferenceChangeListener(this);
        mode=mode(host);
        watchPower(mode==1);
        // Native sends the initial policy with begin or before foreground.
        apply(false);
        started=true;
    }

    void stop(){
        started=false;
        AppSettings.preferences(host).unregisterOnSharedPreferenceChangeListener(this);
        watchPower(false);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences prefs,String key){
        if(!started || (key!=null && !MODE.equals(key) && !HIDE_STORIES.equals(key)))return;
        mode=mode(host);
        watchPower(mode==1);
        apply(true);
    }

    void trim(int level){
        if(!started || mode!=1 || level<ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level>ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)return;
        pressure=true;
        apply(false);
    }

    private void watchPower(boolean enabled){
        if(enabled==registered)return;
        if(enabled){
            IntentFilter f=new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
            f.addAction(Intent.ACTION_BATTERY_LOW);
            f.addAction(Intent.ACTION_BATTERY_OKAY);
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            f.addAction(Intent.ACTION_POWER_DISCONNECTED);
            try{
                if(Build.VERSION.SDK_INT>=33)host.registerReceiver(power,f,Context.RECEIVER_NOT_EXPORTED);
                else host.registerReceiver(power,f);
                registered=true;
            }catch(SecurityException unavailable){/* Sample again on the next foreground entry. */}
        }else{
            try{host.unregisterReceiver(power);}catch(IllegalArgumentException ignored){}
            registered=false;
        }
    }

    static boolean constrained(Context host){
        ActivityManager manager=host.getSystemService(ActivityManager.class);
        if(manager!=null){
            if(manager.isLowRamDevice())return true;
            ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
            manager.getMemoryInfo(info);
            if(info.lowMemory || (info.availMem>0 && info.threshold>0
                    && info.availMem-info.threshold<=64L*1024*1024))return true;
        }
        PowerManager powerManager=host.getSystemService(PowerManager.class);
        if(powerManager!=null && powerManager.isPowerSaveMode())return true;
        BatteryManager battery=host.getSystemService(BatteryManager.class);
        if(battery==null || battery.isCharging())return false;
        int percent=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return percent>=0 && percent<=15;
    }

    private void apply(boolean settingsChanged){
        boolean next=mode==2 || (mode==1 && (pressure || constrained(host)));
        boolean changed=next!=lightweight;
        if(changed){
            lightweight=next;
            MotionSettings.refresh();
            Portrait.budget(next);
            EmojiThumb.budget(next);
            StickerThumb.budget(next);
        }
        host.refreshStories();
        if(started && (settingsChanged || changed)){
            host.cmd("resourcePolicy","lightweight",next,"storiesOff",storiesOff(host));
            host.refreshChatPane();
            host.downloads.refresh();
            host.client.secondary.refresh();
        }
    }

    int automaticLimit(boolean mobile,int configured){
        if(mobile && mode!=0)return 0;
        return lightweight?Math.min(configured,1024*1024):configured;
    }
}
