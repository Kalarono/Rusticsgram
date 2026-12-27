package io.rustics.gram;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/** Private callback for a user-initiated, in-place update. Never launch an installer in the background. */
public final class ReleaseInstall extends BroadcastReceiver {
    interface Owner {
        boolean confirm(int session,Intent systemPrompt);
        void finished(int session,int message);
    }
    private static final String ACTION="io.rustics.gram.UPDATE_RESULT.";
    // The activity and the receiver both access these references on the main thread.
    private static final Map<Integer,WeakReference<Owner>> owners=new HashMap<>();

    static boolean allowed(Context context){
        if(!ReleasePackage.canInstall())return false;
        try{
            return Build.VERSION.SDK_INT<26 || context.getPackageManager().canRequestPackageInstalls();
        }catch(RuntimeException denied){return false;}
    }

    static Intent settings(Context context){
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.fromParts("package",context.getPackageName(),null));
    }

    static PendingIntent status(Context context,int id){
        Intent intent=new Intent(context,ReleaseInstall.class).setAction(ACTION+id);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT;
        // The installer fills in the status, session ID and (where required) confirmation Intent.
        if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
        return PendingIntent.getBroadcast(context,id,intent,flags);
    }

    static int session(Intent result){
        int id=result.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
        return id>=0 && (ACTION+id).equals(result.getAction())?id:-1;
    }

    static int message(int status){
        switch(status){
            case PackageInstaller.STATUS_SUCCESS:return R.string.update_complete;
            case PackageInstaller.STATUS_FAILURE_STORAGE:return R.string.update_no_space;
            case PackageInstaller.STATUS_FAILURE_ABORTED:return R.string.update_cancelled;
            default:return R.string.update_failed;
        }
    }

    static void abandon(Context app,int id){
        try{app.getPackageManager().getPackageInstaller().abandonSession(id);}
        catch(RuntimeException ignored){} // A closed session may already have been reclaimed.
    }

    static int stage(Context app,ReleaseDownload file) throws IOException {
        if(!allowed(app))throw new SecurityException();
        file.verify(app);
        PackageInstaller installer=app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        params.setSize(file.release.size);
        if(Build.VERSION.SDK_INT>=31)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        int id=installer.createSession(params);
        boolean prepared=false;
        try{
            try(PackageInstaller.Session session=installer.openSession(id);
                OutputStream stream=session.openWrite("base.apk",0,file.release.size)){
                file.copyTo(stream);
                session.fsync(stream);
            }
            ReleaseClient.check(Long.MAX_VALUE);
            prepared=true;
            return id;
        }finally{
            if(!prepared)abandon(app,id);
        }
    }

    static void commit(Context app,int id,Owner owner) throws IOException {
        if(!allowed(app))throw new SecurityException();
        try(PackageInstaller.Session session=app.getPackageManager().getPackageInstaller().openSession(id)){
            owners.put(id,new WeakReference<>(owner));
            session.commit(status(app,id).getIntentSender());
        }catch(IOException | RuntimeException e){
            owners.remove(id);
            throw e;
        }
    }

    @Override public void onReceive(Context app,Intent intent){
        int id=session(intent);
        if(id<0 || !ReleasePackage.canInstall())return;
        int code=intent.getIntExtra(PackageInstaller.EXTRA_STATUS,PackageInstaller.STATUS_FAILURE);
        WeakReference<Owner> ref=owners.get(id);
        Owner owner=ref==null?null:ref.get();
        if(code==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent prompt=intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if(prompt!=null && owner!=null && owner.confirm(id,prompt))return;
            owners.remove(id);
            abandon(app,id);
            if(owner!=null)owner.finished(id,R.string.update_cancelled);
        }else{
            owners.remove(id);
            if(owner!=null)owner.finished(id,message(code));
        }
    }
}
