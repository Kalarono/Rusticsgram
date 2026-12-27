package io.rustics.gram;

import android.app.*;
import android.content.*;
import android.os.*;

/** Opt-in fallback for devices without a compatible push distributor. */
public final class Delivery extends Service {
    private Native client;
    static boolean direct(Context c){
        return c.getSharedPreferences("private",MODE_PRIVATE).getBoolean("direct",false);
    }
    static boolean start(Context c){
        try {
            Intent i=new Intent(c,Delivery.class);
            return (Build.VERSION.SDK_INT>=26?c.startForegroundService(i):c.startService(i))!=null;
        }catch(RuntimeException denied){return false;}
    }
    static void stop(Context c){
        c.getSharedPreferences("private",MODE_PRIVATE).edit().putBoolean("direct",false).apply();
        c.stopService(new Intent(c,Delivery.class));
    }
    public static final class Boot extends BroadcastReceiver{
        @Override public void onReceive(Context c,Intent intent){
            if(Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()))Push.booted(c);
            if(direct(c))start(c);
            Push.refresh(c);
        }
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        if(!direct(this)){stopSelf();return START_NOT_STICKY;}
        try{
            NotificationManager m=getSystemService(NotificationManager.class);
            if(Build.VERSION.SDK_INT>=26)m.createNotificationChannel(
                    AlertChannel.CONNECTION.create(NotificationManager.IMPORTANCE_LOW));
            Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,AlertChannel.CONNECTION.id):new Notification.Builder(this);
            PendingIntent open=PendingIntent.getActivity(this,40,new Intent(this,MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP),PendingIntent.FLAG_IMMUTABLE);
            startForeground(943,b.setSmallIcon(R.drawable.ic_notify).setContentTitle("Rusticsgram")
                .setContentText(Texts.get(R.string.ui_background_delivery_enabled)).setOngoing(true).setShowWhen(false)
                .setCategory(Notification.CATEGORY_SERVICE).setContentIntent(open).build());
            client=Native.get(this);
            client.ensureRunning();
            client.secondary.service(true);
            return START_STICKY;
        }catch(RuntimeException e){
            stop(this);
            stopSelf();
            return START_NOT_STICKY;
        }
    }
    @Override public void onDestroy(){
        if(client!=null)client.secondary.service(false);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent){return null;}
}
