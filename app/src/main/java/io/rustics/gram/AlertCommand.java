package io.rustics.gram;

import android.app.Notification;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import org.json.JSONObject;
import java.util.UUID;

/** The notification carries an opaque, single-use address. Only the live client knows the target. */
public final class AlertCommand extends BroadcastReceiver {
    static final String READ="io.rustics.gram.READ", REPLY="io.rustics.gram.REPLY";
    static final String TEXT="reply";
    static final int GENERIC=0, HIDDEN=1, ACTIONS=2;

    static int mode(Context context,int slot){
        if(DeviceLock.enabled(context))return HIDDEN;
        return Push.prefs(context).getInt("notificationMode."+slot,GENERIC);
    }

    static void chooseMode(MainActivity host){
        if(DeviceLock.enabled(host)){
            Dialogs.alert(host).setTitle(Texts.get(R.string.alert_action_mode))
                    .setMessage(Texts.get(R.string.lock_alerts))
                    .setPositiveButton(Texts.get(R.string.ui_ok),null).show();
            return;
        }
        int slot=host.client.slot(), epoch=host.client.epoch();
        long owner=host.currentUser;
        String[] choices={Texts.get(R.string.alert_action_generic),Texts.get(R.string.alert_action_hide),
                Texts.get(R.string.alert_action_actions)};
        Dialogs.alert(host).setTitle(Texts.get(R.string.alert_action_mode))
                .setSingleChoiceItems(choices,mode(host,slot),(dialog,index)->{
                    dialog.dismiss();
                    Runnable save=()->{
                        if(host.currentUser!=owner || !host.connectionScope(slot,epoch))return;
                        host.client.prefs.edit().putInt("notificationMode."+slot,index).apply();
                        host.client.enableAlerts(host.client.alertsEnabled());
                    };
                    if(index==ACTIONS){
                        Dialogs.alert(host).setTitle(choices[index])
                            .setMessage(Texts.get(R.string.alert_action_details))
                            .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                            .setPositiveButton(Texts.get(R.string.ui_enable),(d,w)->save.run()).show();
                    }else save.run();
                }).setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    static final class Target {
        final long ticket;
        final boolean canReply;
        boolean used;
        Runnable finish;
        final Uri address=Uri.parse("rustics-notification:"+UUID.randomUUID());

        Target(long ticket,boolean reply){
            this.ticket=ticket;
            canReply=reply && Build.VERSION.SDK_INT>=24;
        }

        void complete(){
            if(finish!=null)finish.run();
            finish=null;
        }

        JSONObject command(Intent intent,int group){
            if(used || !address.equals(intent.getData()))return null;
            boolean reply=REPLY.equals(intent.getAction());
            String value="";
            if(reply && canReply){
                Bundle results=RemoteInput.getResultsFromIntent(intent);
                CharSequence raw=results==null?null:results.getCharSequence(TEXT);
                if(raw==null || raw.length()>4096)return null;
                value=raw.toString();
                if(value.trim().isEmpty() || value.indexOf('\0')!=-1)return null;
            }else if(!READ.equals(intent.getAction()))return null;
            used=true;
            return Native.obj("cmd","quickAction","group",group,"ticket",ticket,
                    "action",reply?"reply":"read","value",value);
        }

        Notification.Action button(Context context,boolean reply){
            Intent intent=new Intent(context,AlertCommand.class)
                    .setAction(reply?REPLY:READ).setData(address);
            int flags=PendingIntent.FLAG_ONE_SHOT;
            if(!reply)flags|=PendingIntent.FLAG_IMMUTABLE;
            else if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
            PendingIntent delivery=PendingIntent.getBroadcast(context,0,intent,flags);
            String label=Texts.get(reply?R.string.alert_action_reply:R.string.alert_action_read);
            Notification.Action.Builder action=new Notification.Action.Builder(
                    Icon.createWithResource(context,reply?R.drawable.ic_reply:R.drawable.ic_notify),label,delivery);
            if(reply)action.addRemoteInput(new RemoteInput.Builder(TEXT).setLabel(label).build());
            if(Build.VERSION.SDK_INT>=24)action.setAllowGeneratedReplies(false);
            if(Build.VERSION.SDK_INT>=31)action.setAuthenticationRequired(true);
            return action.build();
        }
    }

    static boolean unlocked(Context context){
        KeyguardManager lock=context.getSystemService(KeyguardManager.class);
        return lock!=null && !lock.isKeyguardLocked() && !lock.isDeviceLocked();
    }

    static void failed(Context context){
        if(unlocked(context))Toast.makeText(context,Texts.get(R.string.alert_action_failed),Toast.LENGTH_SHORT).show();
    }

    @Override public void onReceive(Context context,Intent intent){
        PendingResult result=goAsync();
        if(!Native.receiveAlert(intent,()->{if(result!=null)result.finish();})){
            failed(context);
            if(result!=null)result.finish();
        }
    }
}
