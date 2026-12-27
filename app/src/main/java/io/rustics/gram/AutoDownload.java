package io.rustics.gram;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;

/** Foreground network policy and per-account settings for automatic media downloads. */
class AutoDownload {
    private static final String PREFS="auto_download";
    private static final int[] SIZES={1048576,5242880,10485760};
    private static final String[] TYPES={"photo","video","audio","document"};
    private static final int[] LABELS={R.string.ui_photo,R.string.ui_video_and_gif,R.string.ui_audio_and_voice_messages,R.string.ui_files};

    private final MainActivity host;
    private final Handler main=new Handler(Looper.getMainLooper());
    private ConnectivityManager manager;
    private ConnectivityManager.NetworkCallback callback;
    private BroadcastReceiver legacyReceiver;
    private boolean started, registered;
    private int slot, epoch;
    private long user;
    private String sent;
    private AlertDialog editor;

    AutoDownload(MainActivity host) { this.host=host; }

    private static String key(int slot,String name) { return "slot."+slot+"."+name; }
    private SharedPreferences prefs() { return host.getSharedPreferences(PREFS,Context.MODE_PRIVATE); }

    private static SharedPreferences.Editor removeSlot(SharedPreferences.Editor edit,int slot) {
        return edit.remove(key(slot,"owner")).remove(key(slot,"wifi.types")).remove(key(slot,"wifi.size"))
                .remove(key(slot,"mobile.types")).remove(key(slot,"mobile.size"));
    }

    /** Call on logout or when a slot is known to have lost its authorization. */
    static void clear(Context context,int slot) {
        removeSlot(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit(),slot).apply();
    }

    /** Bind only after TDLib identifies the signed-in user. Zero revokes the binding. */
    void account(long id) {
        Native client=host.client;
        int nextSlot=client==null?0:client.slot(), nextEpoch=client==null?0:client.epoch();
        if(id<=0 || nextSlot<=0) {
            dismissEditor();
            user=0;
            slot=epoch=0;
            refresh();
            return;
        }
        if(user!=id || slot!=nextSlot || epoch!=nextEpoch) dismissEditor();
        slot=nextSlot;
        epoch=nextEpoch;
        user=id;
        SharedPreferences p=prefs();
        if(p.getLong(key(slot,"owner"),0)!=id)
            removeSlot(p.edit(),slot).putLong(key(slot,"owner"),id).apply();
        refresh();
    }

    private boolean bound(int expectedSlot,int expectedEpoch,long expectedUser) {
        Native client=host.client;
        return expectedUser>0 && user==expectedUser && slot==expectedSlot && epoch==expectedEpoch
                && client!=null && client.slot()==expectedSlot && client.epoch()==expectedEpoch
                && prefs().getLong(key(expectedSlot,"owner"),0)==expectedUser;
    }

    private boolean bound() { return bound(slot,epoch,user); }

    void start() {
        if(started) { refresh(); return; }
        started=true;
        manager=(ConnectivityManager)host.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(manager!=null) {
            callback=new ConnectivityManager.NetworkCallback() {
                private void changed() {
                    ConnectivityManager.NetworkCallback source=this;
                    main.post(()->{ if(started && registered && callback==source) sync(false); });
                }
                @Override public void onAvailable(Network network) { changed(); }
                @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities caps) { changed(); }
                @Override public void onLost(Network network) { changed(); }
            };
            try {
                if(Build.VERSION.SDK_INT>=24) manager.registerDefaultNetworkCallback(callback);
                else {
                    // API 23 has no default-network callback. A connectivity broadcast also
                    // detects route changes between networks that were already available.
                    BroadcastReceiver receiver=new BroadcastReceiver() {
                        @Override public void onReceive(Context context,Intent intent) {
                            if(started && registered && legacyReceiver==this) sync(false);
                        }
                    };
                    host.registerReceiver(receiver,new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
                    legacyReceiver=receiver;
                    NetworkRequest request=new NetworkRequest.Builder()
                            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                            .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
                            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED).build();
                    manager.registerNetworkCallback(request,callback);
                }
                registered=true;
            } catch(RuntimeException unavailable) {
                removeLegacyReceiver();
                callback=null;
                registered=false;
            }
        }
        refresh();
    }

    void stop() {
        started=false;
        ConnectivityManager.NetworkCallback old=callback;
        callback=null;
        if(registered && manager!=null && old!=null) {
            try { manager.unregisterNetworkCallback(old); }
            catch(RuntimeException alreadyGone) { /* Network service may have shut down. */ }
        }
        registered=false;
        manager=null;
        removeLegacyReceiver();
        dismissEditor();
        refresh();
    }

    private void removeLegacyReceiver() {
        BroadcastReceiver old=legacyReceiver;
        legacyReceiver=null;
        if(old!=null) {
            try { host.unregisterReceiver(old); }
            catch(RuntimeException alreadyGone) { /* Receiver may have been removed. */ }
        }
    }

    /** Force a new command after Ready, account switches, or an explicit settings save. */
    void refresh() { sync(true); }

    private void sync(boolean force) {
        String network=started && registered && bound()?activeNetwork():"off";
        boolean wifi="wifi".equals(network);
        boolean mobile="mobile".equals(network);
        int mask=wifi || mobile?types(wifi):0;
        int size=wifi || mobile?size(wifi):SIZES[1];
        size=host.resourcePolicy.automaticLimit(mobile,size);
        if(mask==0 || size==0) network="off";
        String signature="off".equals(network)?"off":network+":"+mask+":"+size;
        if(!force && signature.equals(sent)) return;
        sent=signature;
        if("off".equals(network)) host.cmd("autoDownload","network","off");
        else {
            JSONArray types=new JSONArray();
            for(int i=0;i<TYPES.length;i++) if((mask & (1<<i))!=0) types.put(TYPES[i]);
            host.cmd("autoDownload","network",network,"types",types,"maxBytes",size);
        }
    }

    // Wi-Fi marked metered is intentionally disabled. Mobile always uses its own profile,
    // even when a carrier reports it as unmetered.
    static String classify(boolean connected,boolean internet,boolean validated,boolean vpn,
                           boolean roaming,boolean wifi,boolean mobile,boolean metered) {
        if(!connected || !internet || !validated || vpn || roaming || wifi==mobile) return "off";
        if(wifi) return metered?"off":"wifi";
        return "mobile";
    }

    @SuppressWarnings("deprecation")
    String activeNetwork() {
        if(manager==null) return "off";
        try {
            Network network=manager.getActiveNetwork();
            if(network==null) return "off";
            NetworkCapabilities caps=manager.getNetworkCapabilities(network);
            NetworkInfo info=manager.getNetworkInfo(network);
            if(caps==null || info==null) return "off";
            boolean vpn=caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN);
            boolean roaming=info.isRoaming() || (Build.VERSION.SDK_INT>=28
                    && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING));
            boolean wifi=info.getType()==ConnectivityManager.TYPE_WIFI
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean mobile=info.getType()==ConnectivityManager.TYPE_MOBILE
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            // Ambiguous multi-transport networks cannot be assigned a safe profile.
            if(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "off";
            return classify(info.isConnected(),caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),vpn,roaming,wifi,mobile,
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        } catch(RuntimeException unavailable) {
            return "off";
        }
    }

    private String profile(boolean wifi) { return wifi?"wifi":"mobile"; }
    private int types(boolean wifi) { return prefs().getInt(key(slot,profile(wifi)+".types"),0)&15; }
    private int size(boolean wifi) {
        int value=prefs().getInt(key(slot,profile(wifi)+".size"),SIZES[1]);
        for(int size:SIZES) if(value==size) return value;
        return SIZES[1];
    }

    /** A zero owner means no confirmed account is bound to this activity. */
    long portableOwner() { return bound()?user:0; }

    /** Only sizes travel. Media type selections and account ownership remain local. */
    int[] portableLimits() {
        return bound()?new int[]{size(true),size(false)}:null;
    }

    static boolean portableSize(int size) {
        for(int allowed:SIZES) if(size==allowed) return true;
        return false;
    }

    boolean applyPortableLimits(int wifi,int mobile) {
        if(!bound() || !portableSize(wifi) || !portableSize(mobile)) return false;
        SharedPreferences p=prefs();
        String wifiKey=key(slot,"wifi.size"), mobileKey=key(slot,"mobile.size");
        boolean hadWifi=p.contains(wifiKey), hadMobile=p.contains(mobileKey);
        int oldWifi=size(true), oldMobile=size(false);
        if(!p.edit().putInt(wifiKey,wifi).putInt(mobileKey,mobile).commit()) {
            SharedPreferences.Editor restore=p.edit();
            if(hadWifi) restore.putInt(wifiKey,oldWifi); else restore.remove(wifiKey);
            if(hadMobile) restore.putInt(mobileKey,oldMobile); else restore.remove(mobileKey);
            restore.commit();
            return false;
        }
        refresh();
        return true;
    }
    String summary(boolean wifi) {
        if(!bound()) return Texts.get(R.string.ui_waiting_for_account_data);
        int mask=types(wifi);
        if(mask==0) return Texts.get(R.string.ui_off);
        String[] names={Texts.get(R.string.ui_photo),Texts.get(R.string.ui_video),Texts.get(R.string.ui_audio),Texts.get(R.string.ui_files)};
        StringBuilder result=new StringBuilder();
        for(int i=0;i<names.length;i++) if((mask & (1<<i))!=0) {
            if(result.length()>0) result.append(", ");
            result.append(names[i]);
        }
        int configured=size(wifi);
        int effective=host.resourcePolicy.automaticLimit(!wifi,configured);
        String label=result+Texts.get(R.string.ui_up_to)+(configured/1048576)+Texts.get(R.string.ui_mib);
        if(effective==0)return label+"\n"+Texts.get(R.string.resources_paused);
        if(effective<configured)return label+"\n"+Texts.get(R.string.resources_limited);
        return label;
    }

    private void dismissEditor() {
        AlertDialog old=editor;
        editor=null;
        if(old!=null) old.dismiss();
    }

    private void show(AlertDialog dialog) {
        editor=dialog;
        dialog.setOnDismissListener(d->{ if(editor==dialog) editor=null; });
        dialog.show();
        host.ui.fitActions(dialog);
    }

    void edit(boolean wifi,Runnable changed) {
        dismissEditor();
        if(!started || !bound()) {
            show(new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_auto_download))
                    .setMessage(Texts.get(R.string.ui_wait_for_account_data_to_load_to))
                    .setPositiveButton(Texts.get(R.string.ui_ok),null).create());
            return;
        }
        final int editSlot=slot, editEpoch=epoch;
        final long editUser=user;
        final int mask=types(wifi), max=size(wifi);
        Ui ui=host.ui;
        ScrollView scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        ui.pad(content,20,8);
        scroll.addView(content);
        TextView heading=new TextView(host);
        heading.setText(Texts.get(R.string.ui_media_types));
        heading.setTextColor(ui.muted);
        content.addView(heading);
        CheckBox[] checks=new CheckBox[TYPES.length];
        ColorStateList accent=ColorStateList.valueOf(ui.accent);
        for(int i=0;i<checks.length;i++) {
            CheckBox check=new CheckBox(host);
            checks[i]=check;
            check.setText(Texts.get(LABELS[i]));
            check.setMinHeight(ui.dp(48));
            check.setTextColor(ui.ink);
            check.setButtonTintList(accent);
            check.setChecked((mask & (1<<i))!=0);
            if(i==1) check.setContentDescription(Texts.get(R.string.ui_video_gifs_and_video_messages));
            content.addView(check);
        }
        ui.gap(content,12);
        TextView limit=new TextView(host);
        limit.setText(Texts.get(R.string.ui_maximum_file_size));
        limit.setTextColor(ui.muted);
        content.addView(limit);
        RadioGroup sizes=new RadioGroup(host);
        sizes.setOrientation(LinearLayout.VERTICAL);
        RadioButton[] choices=new RadioButton[SIZES.length];
        for(int i=0;i<SIZES.length;i++) {
            RadioButton radio=new RadioButton(host);
            choices[i]=radio;
            radio.setId(View.generateViewId());
            radio.setMinHeight(ui.dp(48));
            radio.setText((SIZES[i]/1048576)+Texts.get(R.string.ui_mib));
            radio.setTextColor(ui.ink);
            radio.setButtonTintList(accent);
            sizes.addView(radio);
            if(SIZES[i]==max) sizes.check(radio.getId());
        }
        content.addView(sizes);
        show(new AlertDialog.Builder(host).setTitle(wifi?Texts.get(R.string.ui_auto_download_over_wi_fi):Texts.get(R.string.ui_auto_download_on_mobile_data))
                .setView(scroll).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_save),(dialog,which)->{
                    if(!started || !bound(editSlot,editEpoch,editUser)) return;
                    int selected=0, selectedSize=SIZES[1];
                    for(int i=0;i<checks.length;i++) if(checks[i].isChecked()) selected|=1<<i;
                    for(int i=0;i<choices.length;i++) if(choices[i].isChecked()) selectedSize=SIZES[i];
                    prefs().edit().putInt(key(editSlot,profile(wifi)+".types"),selected)
                            .putInt(key(editSlot,profile(wifi)+".size"),selectedSize).apply();
                    refresh();
                    if(changed!=null) changed.run();
                }).create());
    }
}
