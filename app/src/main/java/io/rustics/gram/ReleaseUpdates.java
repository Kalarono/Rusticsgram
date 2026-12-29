package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;

/** This screen and its network code never need a Telegram client. */
public class ReleaseUpdates extends Activity implements ReleaseInstall.Owner {
    private static final int NOTIFICATIONS=417;
    private Ui ui;
    private LinearLayout content;
    private RadioGroup channels;
    private CheckBox daily;
    private Button check,cancel,download,install,allow;
    private TextView status,description,notes;
    private int generation;
    private Thread worker;
    private GithubReleases.Release candidate;
    private String checkedChannel;
    private ReleaseDownload verified;
    private boolean foreground;
    private DeviceLock deviceLock;
    private boolean checkAfterUnlock;
    private Runnable pendingPermission;
    private int installing=-1;

    private static final class PermissionRequest {
        final ReleaseDownload file;
        final String channel;
        PermissionRequest(ReleaseDownload file,String channel){
            this.file=file;
            this.channel=channel;
        }
    }

    @Override protected void attachBaseContext(Context base){
        applyOverrideConfiguration(AppSettings.configuration(base));
        super.attachBaseContext(base);
    }

    private TextView label(int id,int size,boolean heading){
        TextView view=ui.text(Texts.get(id),size,heading?ui.ink:ui.muted,heading);
        if(heading && Build.VERSION.SDK_INT>=28)view.setAccessibilityHeading(true);
        ui.pad(view,0,6);
        content.addView(view,Ui.FILL,Ui.WRAP);
        return view;
    }

    GithubReleases.Release latest(String channel) throws IOException {
        return ReleaseClient.latest(getApplicationContext(),channel);
    }

    boolean installBuild(){return ReleasePackage.canInstall();}
    boolean installationAllowed(){return ReleaseInstall.allowed(this);}

    ReleaseDownload fetch(GithubReleases.Release release,ReleaseClient.Progress progress) throws IOException {
        ReleaseDownload file=ReleaseDownload.fetch(getApplicationContext(),release,new ReleaseClient(),progress);
        try{
            file.verify(getApplicationContext());
            return file;
        }catch(IOException | RuntimeException e){
            file.close();
            throw e;
        }
    }

    int stage(ReleaseDownload download) throws IOException {
        return ReleaseInstall.stage(getApplicationContext(),download);
    }

    void commit(int id) throws IOException {ReleaseInstall.commit(getApplicationContext(),id,this);}
    void abandon(int id){ReleaseInstall.abandon(getApplicationContext(),id);}

    Thread start(Runnable task){
        Thread worker=new Thread(task,"release-update");
        worker.start();
        return worker;
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(DeviceLock.enabled(this)?null:state);
        ui=new Ui(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(ui.surface);
        content=ui.col();
        ui.pad(content,18,16);
        scroll.addView(content,Ui.FILL,Ui.WRAP);
        setContentView(scroll);
        deviceLock=new DeviceLock(this,ui,scroll,this::resumeContent,()->foreground=false);
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController c=getWindow().getInsetsController();
            int light=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if(c!=null)c.setSystemBarsAppearance(ui.dark?0:light,light);
        }
        setTitle(Texts.get(R.string.update_title));
        label(R.string.update_title,23,true);
        label(R.string.update_installed,16,false).append(" · "+BuildConfig.VERSION_NAME+" · "
                +("lite".equals(BuildConfig.FLAVOR)?"Lite":"Calls"));
        label(R.string.update_intro,15,false);
        label(R.string.update_channel,17,true);
        channels=new RadioGroup(this);
        content.addView(channels,Ui.FILL,Ui.WRAP);
        option("alpha",R.string.update_alpha);
        option("beta",R.string.update_beta);
        option("stable",R.string.update_stable);
        channels.setOnCheckedChangeListener((group,id)->{
            RadioButton button=group.findViewById(id);
            if(button==null)return;
            ReleaseCheckJob.channel(this,(String)button.getTag());
            reset();
        });
        daily=new CheckBox(this);
        daily.setText(Texts.get(R.string.update_auto));
        daily.setTextColor(ui.ink);
        daily.setMinHeight(ui.dp(48));
        daily.setChecked(ReleaseCheckJob.enabled(this));
        daily.setOnClickListener(v->toggleDaily());
        content.addView(daily,Ui.FILL,Ui.WRAP);
        check=ui.button(Texts.get(R.string.update_check),true,this::check);
        content.addView(check,Ui.FILL,Ui.WRAP);
        status=label(R.string.update_checking,16,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        cancel=ui.button(Texts.get(R.string.update_cancel),false,()->finishAttempt(R.string.update_cancelled));
        cancel.setVisibility(View.GONE);
        content.addView(cancel,Ui.FILL,Ui.WRAP);
        download=action(R.string.update_download,this::download);
        install=action(R.string.update_install,this::install);
        allow=action(R.string.update_allow,()->{
            try{startActivity(ReleaseInstall.settings(this));}
            catch(RuntimeException denied){report(R.string.update_failed);}
        });
        description=label(R.string.update_notes,17,true);
        description.setVisibility(View.GONE);
        notes=label(R.string.update_empty_notes,15,false);
        notes.setVisibility(View.GONE);
        content.addView(ui.button(Texts.get(R.string.ui_close),false,this::finish),Ui.FILL,Ui.WRAP);
        Object pending=getLastNonConfigurationInstance();
        if(pending instanceof PermissionRequest)restorePermission((PermissionRequest)pending);
        else if(state!=null && state.getBoolean("waitingForInstallPermission"))report(R.string.update_check_again);
        else if(state==null && getIntent().getBooleanExtra("check",false))requestCheck();
    }

    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(DeviceLock.enabled(this)?new Bundle():state);
        if(verified!=null && allow.getVisibility()==View.VISIBLE)state.putBoolean("waitingForInstallPermission",true);
    }

    @Override public Object onRetainNonConfigurationInstance(){
        // Transfer ownership only inside this process. Never restore an APK path from a Bundle.
        if(isFinishing() || verified==null || allow.getVisibility()!=View.VISIBLE)return null;
        PermissionRequest request=new PermissionRequest(verified,checkedChannel);
        verified=null;
        return request;
    }

    private void restorePermission(PermissionRequest request){
        ReleaseDownload file=request.file;
        if(!installBuild() || !request.channel.equals(ReleaseCheckJob.channel(this))){
            file.close();
            return;
        }
        showRelease(file.release,request.channel,R.string.update_available);
        verified=file;
        download.setVisibility(View.GONE);
        report(R.string.update_permission);
        allow.setVisibility(View.VISIBLE);
    }

    private Button action(int title,Runnable run){
        Button button=ui.button(Texts.get(title),true,run);
        button.setVisibility(View.GONE);
        content.addView(button,Ui.FILL,Ui.WRAP);
        return button;
    }

    private void option(String id,int text){
        RadioButton button=new RadioButton(this);
        button.setId(View.generateViewId());
        button.setTag(id);
        button.setText(Texts.get(text));
        button.setTextColor(ui.ink);
        button.setMinHeight(ui.dp(48));
        channels.addView(button,Ui.FILL,Ui.WRAP);
        if(id.equals(ReleaseCheckJob.channel(this)))channels.check(button.getId());
    }

    private void toggleDaily(){
        boolean enable=daily.isChecked();
        if(enable && !ReleaseCheckJob.canNotify(this)){
            daily.setChecked(false);
            if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    !=PackageManager.PERMISSION_GRANTED){
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},NOTIFICATIONS);
            }else report(R.string.update_auto_permission);
            return;
        }
        if(!ReleaseCheckJob.enable(this,enable))report(R.string.update_auto_failed);
        daily.setChecked(ReleaseCheckJob.enabled(this));
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
        super.onRequestPermissionsResult(code,permissions,results);
        if(code!=NOTIFICATIONS || isFinishing() || isDestroyed())return;
        if(deviceLock.locked()){
            pendingPermission=()->applyPermission(results);
            return;
        }
        applyPermission(results);
    }

    private void applyPermission(int[] results){
        if(results.length!=1 || results[0]!=PackageManager.PERMISSION_GRANTED
                || !ReleaseCheckJob.canNotify(this))report(R.string.update_auto_permission);
        else if(!ReleaseCheckJob.enable(this,true))report(R.string.update_auto_failed);
        daily.setChecked(ReleaseCheckJob.enabled(this));
    }

    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(intent.getBooleanExtra("check",false))requestCheck();
    }

    private void requestCheck(){
        if(deviceLock.locked())checkAfterUnlock=true;
        else if(worker==null && installing<0 && verified==null)check();
    }

    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        deviceLock.result(requestCode,resultCode);
    }

    private void report(int id){
        status.setText(Texts.get(id));
        status.setVisibility(View.VISIBLE);
    }

    private void busy(boolean value){
        check.setVisibility(value?View.GONE:View.VISIBLE);
        cancel.setVisibility(value?View.VISIBLE:View.GONE);
        if(!value)worker=null;
    }

    private void invalidateRequest(){
        generation++;
        if(worker!=null)worker.interrupt();
        worker=null;
        if(verified!=null)verified.close();
        verified=null;
    }

    private void reset(){
        invalidateRequest();
        candidate=null;
        checkedChannel=null;
        busy(false);
        status.setVisibility(View.GONE);
        download.setVisibility(View.GONE);
        install.setVisibility(View.GONE);
        allow.setVisibility(View.GONE);
        description.setVisibility(View.GONE);
        notes.setVisibility(View.GONE);
    }

    private void showRelease(GithubReleases.Release release,String channel,int message){
        candidate=release;
        checkedChannel=channel;
        report(message);
        if(message!=R.string.update_available)status.append("\n"+Texts.get(R.string.update_available));
        status.append(" "+release.version+"\n"+release.apk);
        if(installBuild())download.setVisibility(View.VISIBLE);
        else status.append("\n"+Texts.get(R.string.update_test_build));
        description.setVisibility(View.VISIBLE);
        notes.setText(release.notes.isEmpty()?Texts.get(R.string.update_empty_notes):release.notes);
        notes.setVisibility(View.VISIBLE);
    }

    private void finishAttempt(int message){
        GithubReleases.Release release=candidate;
        String channel=checkedChannel;
        reset();
        if(message!=R.string.update_complete && release!=null && channel.equals(ReleaseCheckJob.channel(this)))
            showRelease(release,channel,message);
        else report(message);
    }

    private boolean current(int request){
        return request==generation && !isFinishing() && !isDestroyed();
    }

    private static int failure(Exception e){
        if(e instanceof ReleaseClient.RateLimit)return R.string.update_rate;
        if(e instanceof GithubReleases.Unavailable)return R.string.update_no_apk;
        if(e instanceof ReleasePackage.Unsupported)return R.string.update_incompatible;
        if(e instanceof ReleaseClient.Invalid)return R.string.update_unknown;
        return R.string.update_network;
    }

    private void check(){
        reset();
        int request=generation;
        String channel=ReleaseCheckJob.channel(this);
        report(R.string.update_checking);
        busy(true);
        worker=start(()->{
            try{
                GithubReleases.Release release=latest(channel);
                runOnUiThread(()->{
                    if(!current(request))return;
                    busy(false);
                    if(release==null){report(R.string.update_current);return;}
                    showRelease(release,channel,R.string.update_available);
                });
            }catch(IOException | RuntimeException e){
                runOnUiThread(()->{
                    if(!current(request))return;
                    busy(false);
                    report(failure(e));
                });
            }
        });
    }

    private void download(){
        if(candidate==null || !installBuild() || worker!=null || verified!=null || installing>=0)return;
        GithubReleases.Release release=candidate;
        int request=++generation;
        download.setVisibility(View.GONE);
        report(R.string.update_downloading);
        busy(true);
        worker=start(()->{
            try{
                long[] latest={-1};
                ReleaseDownload file=fetch(release,bytes->{
                    long percent=bytes*100/release.size;
                    if(percent==latest[0])return;
                    latest[0]=percent;
                    runOnUiThread(()->{
                        if(!current(request))return;
                        if(bytes==release.size)report(R.string.update_verifying);
                        else{
                            report(R.string.update_downloading);
                            status.append(" "+percent+"%");
                        }
                    });
                });
                runOnUiThread(()->{
                    if(!current(request)){file.close();return;}
                    busy(false);
                    verified=file;
                    report(R.string.update_verified);
                    install.setVisibility(View.VISIBLE);
                });
            }catch(IOException | RuntimeException e){
                runOnUiThread(()->{
                    if(!current(request))return;
                    if(e instanceof ReleaseDownload.NoSpace)finishAttempt(R.string.update_no_space);
                    else if(e instanceof ReleaseClient.Invalid)finishAttempt(R.string.update_bad);
                    else if(e instanceof ReleaseClient.RateLimit)finishAttempt(R.string.update_rate);
                    else finishAttempt(R.string.update_interrupted);
                });
            }
        });
    }

    private void install(){
        if(verified==null || !foreground || worker!=null || installing>=0)return;
        install.setVisibility(View.GONE);
        if(!installationAllowed()){
            report(R.string.update_permission);
            allow.setVisibility(View.VISIBLE);
            return;
        }
        ReleaseDownload file=verified;
        verified=null;
        int request=++generation;
        report(R.string.update_preparing);
        busy(true);
        worker=start(()->{
            try(ReleaseDownload staged=file){
                int id=stage(staged);
                runOnUiThread(()->{
                    if(!current(request)){abandon(id);return;}
                    if(!foreground){
                        abandon(id);
                        finishAttempt(R.string.update_cancelled);
                        return;
                    }
                    installing=id;
                    worker=null;
                    cancel.setVisibility(View.GONE);
                    for(int i=0;i<channels.getChildCount();i++)channels.getChildAt(i).setEnabled(false);
                    try{commit(id);}
                    catch(IOException | RuntimeException failure){
                        abandon(id);
                        finished(id,R.string.update_failed);
                    }
                });
            }catch(IOException | RuntimeException e){
                runOnUiThread(()->{
                    if(!current(request))return;
                    if(e instanceof ReleaseClient.Invalid)finishAttempt(R.string.update_bad);
                    else if(e instanceof ReleaseDownload.NoSpace)finishAttempt(R.string.update_no_space);
                    else finishAttempt(R.string.update_failed);
                });
            }
        });
    }

    @Override public boolean confirm(int session,Intent systemPrompt){
        if(!foreground || isFinishing() || isDestroyed() || session!=installing || session<0)return false;
        try{
            startActivity(systemPrompt);
            return true;
        }catch(RuntimeException refused){return false;}
    }

    @Override public void finished(int session,int message){
        if(session!=installing || session<0 || isFinishing() || isDestroyed())return;
        installing=-1;
        for(int i=0;i<channels.getChildCount();i++)channels.getChildAt(i).setEnabled(true);
        finishAttempt(message);
    }

    @Override protected void onResume(){
        super.onResume();
        deviceLock.resume();
    }

    private void resumeContent(){
        foreground=true;
        View selected=channels.findViewWithTag(ReleaseCheckJob.channel(this));
        if(installing<0 && selected!=null && selected.getId()!=channels.getCheckedRadioButtonId())
            channels.check(selected.getId()); // The listener discards results for the old channel.
        if(pendingPermission!=null){
            pendingPermission.run();
            pendingPermission=null;
        }
        if(checkAfterUnlock){
            checkAfterUnlock=false;
            requestCheck();
        }
        if(verified!=null && (!verified.apk.isFile() || verified.apk.length()!=verified.release.size)){
            finishAttempt(R.string.update_interrupted);
        }else if(verified!=null && allow.getVisibility()==View.VISIBLE && installationAllowed()){
            allow.setVisibility(View.GONE);
            install.setVisibility(View.VISIBLE);
            report(R.string.update_verified);
        }
    }

    @Override protected void onPause(){
        foreground=false;
        deviceLock.pause();
        super.onPause();
    }

    @Override protected void onDestroy(){
        deviceLock.destroy();
        invalidateRequest();
        super.onDestroy();
    }
}
