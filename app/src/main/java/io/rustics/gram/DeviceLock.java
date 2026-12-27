package io.rustics.gram;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** One grant per visible Activity. Never persist authentication or ask for Telegram credentials. */
final class DeviceLock implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String SETTING="security.deviceLock";
    private static final int FIRST=0x3900, LAST=0x39ff;
    private static int next;
    private enum Purpose { ENTER, ENABLE, DISABLE }
    private final Activity host;
    private final Ui ui;
    private final View content;
    private final Runnable opened, closed;
    private final SharedPreferences prefs;
    private boolean authorized, resumed, privateScreen, saving, destroyed;
    private Purpose pending, grant;
    private int request;
    private long grantedAt;
    private CancellationSignal signal;
    private ScrollView cover;
    private TextView hint;
    private Button unlock;

    static boolean enabled(Context context){
        return AppSettings.preferences(context).getBoolean(SETTING,false);
    }

    DeviceLock(Activity host,Ui ui,View content,Runnable opened,Runnable closed){
        this.host=host;
        this.ui=ui;
        this.content=content;
        this.opened=opened;
        this.closed=closed;
        prefs=AppSettings.preferences(host);
        prefs.registerOnSharedPreferenceChangeListener(this);
        protect(false);
        if(locked())cover();
    }

    boolean locked(){return !authorized && enabled(host);}

    void protect(boolean secure){
        privateScreen=secure;
        if(secure || enabled(host))host.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else host.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(Build.VERSION.SDK_INT>=33)host.setRecentsScreenshotEnabled(!secure && !enabled(host));
    }

    void change(){
        if(locked() || !resumed || pending!=null || destroyed)return;
        boolean enable=!enabled(host);
        Dialogs.alert(host).setTitle(Texts.get(enable?R.string.lock_enable:R.string.lock_disable))
                .setMessage(Texts.get(enable?R.string.lock_details:R.string.lock_remove))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(enable?R.string.ui_enable:R.string.ui_disable),
                        (d,w)->confirm(enable?Purpose.ENABLE:Purpose.DISABLE)).show();
    }

    void resume(){
        resumed=true;
        if(grant!=null)applyGrant();
        if(locked())cover();
        else reveal();
    }

    void pause(){
        resumed=false;
        authorized=false;
        grant=null;
        if(locked())cover();
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences preferences,String key){
        if(destroyed || saving || (key!=null && !SETTING.equals(key)))return;
        // A separate task or the updater can still have an Activity in memory.
        cancel();
        authorized=false;
        protect(privateScreen);
        if(locked())cover();
        else if(resumed)reveal();
    }

    void destroy(){
        destroyed=true;
        resumed=false;
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        cancel();
    }

    private void cancel(){
        pending=grant=null;
        request=0;
        if(signal!=null)signal.cancel();
        signal=null;
        if(unlock!=null)unlock.setEnabled(true);
    }

    private void cover(){
        if(cover==null){
            cover=new ScrollView(host);
            cover.setFitsSystemWindows(true);
            cover.setBackgroundColor(ui.surface);
            cover.setFillViewport(true);
            LinearLayout panel=ui.col();
            panel.setGravity(Gravity.CENTER);
            ui.pad(panel,24,24);
            ImageView mascot=new ImageView(host);
            mascot.setImageResource(R.drawable.mascot);
            mascot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            panel.addView(mascot,ui.dp(84),ui.dp(84));
            ui.gap(panel,18);
            TextView title=ui.text(Texts.get(R.string.lock_locked),22,ui.ink,true);
            title.setGravity(Gravity.CENTER);
            if(Build.VERSION.SDK_INT>=28)title.setAccessibilityHeading(true);
            panel.addView(title,FILL,WRAP);
            ui.gap(panel,8);
            hint=ui.text(Texts.get(R.string.lock_prompt),15,ui.muted,false);
            hint.setGravity(Gravity.CENTER);
            hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            panel.addView(hint,FILL,WRAP);
            ui.gap(panel,24);
            unlock=ui.button(Texts.get(R.string.lock_unlock),true,()->confirm(Purpose.ENTER));
            unlock.setMinWidth(ui.dp(180));
            panel.addView(unlock,WRAP,WRAP);
            cover.addView(panel,FILL,WRAP);
            host.addContentView(cover,new android.view.ViewGroup.LayoutParams(FILL,FILL));
        }
        content.setVisibility(View.GONE);
        cover.setVisibility(View.VISIBLE);
        unlock.setEnabled(pending==null);
        closed.run();
    }

    private void reveal(){
        if(!resumed || destroyed || host.isFinishing())return;
        if(cover!=null){
            cover.setVisibility(View.GONE);
            hint.setText(Texts.get(R.string.lock_prompt));
        }
        content.setVisibility(View.VISIBLE);
        opened.run();
    }

    private void message(int id){
        if(locked() && hint!=null)hint.setText(Texts.get(id));
        else if(resumed)Toast.makeText(host,Texts.get(id),Toast.LENGTH_SHORT).show();
    }

    private boolean valid(Purpose purpose){
        switch(purpose){
            case ENTER:return locked();
            case ENABLE:return !enabled(host);
            default:return enabled(host);
        }
    }

    private boolean secure(){
        try{
            KeyguardManager manager=host.getSystemService(KeyguardManager.class);
            return manager!=null && manager.isDeviceSecure();
        }catch(RuntimeException unavailable){return false;}
    }

    private void confirm(Purpose purpose){
        if(!resumed || destroyed || pending!=null || !valid(purpose) || host.isFinishing())return;
        if(!secure()){message(R.string.lock_unavailable);return;}
        pending=purpose;
        int ticket=request=FIRST+(next++ & (LAST-FIRST));
        if(unlock!=null)unlock.setEnabled(false);
        String title=Texts.get(purpose==Purpose.ENTER?R.string.lock_unlock:
                purpose==Purpose.ENABLE?R.string.lock_enable:R.string.lock_disable);
        try{
            if(Build.VERSION.SDK_INT>=30){
                signal=new CancellationSignal();
                Biometrics.show(this,title,ticket,signal);
            }else{
                KeyguardManager manager=host.getSystemService(KeyguardManager.class);
                Intent intent=manager.createConfirmDeviceCredentialIntent(title,Texts.get(R.string.lock_prompt));
                if(intent!=null)host.startActivityForResult(intent,ticket);
                else finish(ticket,false);
            }
        }catch(RuntimeException unavailable){finish(ticket,false);}
    }

    boolean result(int code,int result){
        if(code<FIRST || code>LAST)return false;
        if(Build.VERSION.SDK_INT<30)finish(code,result==Activity.RESULT_OK);
        return true;
    }

    private void finish(int ticket,boolean success){
        if(destroyed || pending==null || ticket!=request)return;
        Purpose purpose=pending;
        pending=null;
        request=0;
        signal=null;
        if(unlock!=null)unlock.setEnabled(true);
        if(!success || !valid(purpose)){message(R.string.lock_retry);return;}
        grant=purpose;
        grantedAt=SystemClock.elapsedRealtime();
        if(resumed){
            applyGrant();
            if(!locked() && cover!=null && cover.getVisibility()==View.VISIBLE)reveal();
        }
    }

    private void applyGrant(){
        Purpose purpose=grant;
        grant=null;
        // A keyguard result can arrive just before onResume. Do not retain it in the background.
        if(destroyed || host.isFinishing() || !valid(purpose)
                || SystemClock.elapsedRealtime()-grantedAt>3000)return;
        if(!secure()){message(R.string.lock_unavailable);return;}
        try{
            if(host.getSystemService(KeyguardManager.class).isDeviceLocked()){
                message(R.string.lock_retry);
                return;
            }
        }catch(RuntimeException unavailable){message(R.string.lock_retry);return;}
        if(purpose!=Purpose.ENTER){
            boolean enable=purpose==Purpose.ENABLE;
            saving=true;
            boolean ok;
            try{
                ok=prefs.edit().putBoolean(SETTING,enable).commit();
                if(!ok)prefs.edit().putBoolean(SETTING,!enable).apply();
            }finally{saving=false;}
            if(!ok){message(R.string.lock_save_error);return;}
            authorized=enable;
            protect(privateScreen);
            if(host instanceof MainActivity)((MainActivity)host).lockSettingChanged(enable);
            message(enable?R.string.lock_changed_on:R.string.lock_changed_off);
        }else authorized=true;
    }

    @android.annotation.TargetApi(30)
    private static final class Biometrics {
        static void show(DeviceLock lock,String title,int ticket,CancellationSignal signal){
            new BiometricPrompt.Builder(lock.host)
                .setTitle(title).setDescription(Texts.get(R.string.lock_prompt))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build().authenticate(signal,lock.host.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){
                        lock.finish(ticket,true);
                    }
                    @Override public void onAuthenticationError(int code,CharSequence error){
                        lock.finish(ticket,false);
                    }
                });
        }
    }
}
