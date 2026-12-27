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
public class ReleaseUpdates extends Activity {
    private static final int NOTIFICATIONS=417;
    private Ui ui;
    private LinearLayout content;
    private RadioGroup channels;
    private CheckBox daily;
    private Button check,cancel;
    private TextView status,description,notes;
    private int generation;
    private Thread worker;
    private GithubReleases.Release candidate;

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

    Thread start(Runnable task){
        Thread worker=new Thread(task,"release-update");
        worker.start();
        return worker;
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        ui=new Ui(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(ui.surface);
        content=ui.col();
        ui.pad(content,18,16);
        scroll.addView(content,Ui.FILL,Ui.WRAP);
        setContentView(scroll);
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
        cancel=ui.button(Texts.get(R.string.update_cancel),false,()->{
            reset();
            report(R.string.update_cancelled);
        });
        cancel.setVisibility(View.GONE);
        content.addView(cancel,Ui.FILL,Ui.WRAP);
        description=label(R.string.update_notes,17,true);
        description.setVisibility(View.GONE);
        notes=label(R.string.update_empty_notes,15,false);
        notes.setVisibility(View.GONE);
        content.addView(ui.button(Texts.get(R.string.ui_close),false,this::finish),Ui.FILL,Ui.WRAP);
        if(state==null && getIntent().getBooleanExtra("check",false))check();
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
        if(results.length!=1 || results[0]!=PackageManager.PERMISSION_GRANTED
                || !ReleaseCheckJob.canNotify(this))report(R.string.update_auto_permission);
        else if(!ReleaseCheckJob.enable(this,true))report(R.string.update_auto_failed);
        daily.setChecked(ReleaseCheckJob.enabled(this));
    }

    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);
        if(intent.getBooleanExtra("check",false) && worker==null)check();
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
    }

    private void reset(){
        invalidateRequest();
        candidate=null;
        busy(false);
        status.setVisibility(View.GONE);
        description.setVisibility(View.GONE);
        notes.setVisibility(View.GONE);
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
                    candidate=release;
                    report(R.string.update_available);
                    status.append(" "+release.version+"\n"+release.apk);
                    if(!ReleasePackage.canInstall())status.append("\n"+Texts.get(R.string.update_test_build));
                    description.setVisibility(View.VISIBLE);
                    notes.setText(release.notes.isEmpty()?Texts.get(R.string.update_empty_notes):release.notes);
                    notes.setVisibility(View.VISIBLE);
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

    @Override protected void onDestroy(){
        invalidateRequest();
        super.onDestroy();
    }
}
