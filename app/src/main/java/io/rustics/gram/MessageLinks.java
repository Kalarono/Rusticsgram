package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.PersistableBundle;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class MessageLinks {
    private static final String NAME="[A-Za-z][A-Za-z0-9_]{4,31}";
    private static final String NUMBER="[1-9][0-9]{0,14}";
    private static final Pattern WEB=Pattern.compile("https://t\\.me/(?:"+NAME+"/"+NUMBER+"(?:/"+NUMBER+")?|c/"+NUMBER+"/"+NUMBER+"(?:/"+NUMBER+")?)");
    private static final Pattern PUBLIC=Pattern.compile("tg:(?://)?resolve\\?(?:domain=("+NAME+")&post=("+NUMBER+")|post=("+NUMBER+")&domain=("+NAME+"))");
    private static final Pattern PRIVATE=Pattern.compile("tg:(?://)?privatepost\\?(?:channel=("+NUMBER+")&post=("+NUMBER+")|post=("+NUMBER+")&channel=("+NUMBER+"))");

    private static String canonical(String url) {
        if(url==null || url.length()>160)return null;
        if(WEB.matcher(url).matches())return url;
        Matcher m=PUBLIC.matcher(url);
        if(m.matches())return "https://t.me/"+(m.group(1)!=null?m.group(1):m.group(4))+"/"+(m.group(2)!=null?m.group(2):m.group(3));
        m=PRIVATE.matcher(url);
        if(m.matches())return "https://t.me/c/"+(m.group(1)!=null?m.group(1):m.group(4))+"/"+(m.group(2)!=null?m.group(2):m.group(3));
        return null;
    }
    static boolean supported(String url) { return canonical(url)!=null; }
    // The simple glob available on Android 6 cannot distinguish every post
    // from a sticker pack or a post with extra parameters.
    static boolean external(String url) {
        if(url==null || url.length()>2048 || !url.matches("[!-~]+") || url.indexOf('\\')>=0)return false;
        if(url.startsWith("https://t.me/"))return Uri.parse(url).getPathSegments().size()>=2;
        if(!url.startsWith("tg:"))return false;
        String ssp=Uri.parse(url).getEncodedSchemeSpecificPart();
        if(ssp==null)return false;
        if(ssp.startsWith("//"))ssp=ssp.substring(2);
        return ((ssp.startsWith("resolve?domain=") || ssp.startsWith("privatepost?channel="))
                && ssp.contains("&post="))
                || (ssp.startsWith("resolve?post=") && ssp.contains("&domain="))
                || (ssp.startsWith("privatepost?post=") && ssp.contains("&channel="));
    }

    void offerExternal(String url){
        offerExternal(url,()->openExternal(url));
    }

    void offerExternal(String url,Runnable confirmed){
        close();
        AlertDialog confirm=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ml_external))
            .setMessage(url).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(Texts.get(R.string.ui_open),(d,i)->{
                if(dialog==d && !host.isFinishing() && !host.isDestroyed()){
                    dialog=null;
                    confirmed.run();
                }
            }).create();
        dialog=confirm;
        confirm.setOnDismissListener(d->{if(dialog==d)dialog=null;});
        confirm.show();
    }

    boolean openExternal(String url){
        if(!external(url))return false;
        // Never forward the sender's Intent, flags, ClipData or extras.
        Intent view=new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            Intent chooser;
            if(Build.VERSION.SDK_INT>=24){
                chooser=Intent.createChooser(view,null).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                    new ComponentName[]{new ComponentName(host,MainActivity.class)});
            }else{
                ArrayList<Intent> handlers=new ArrayList<>();
                for(ResolveInfo info:host.getPackageManager().queryIntentActivities(view,PackageManager.MATCH_DEFAULT_ONLY)){
                    ActivityInfo app=info.activityInfo;
                    if(app!=null && app.exported && app.enabled && !host.getPackageName().equals(app.packageName))
                        handlers.add(new Intent(view).setClassName(app.packageName,app.name));
                }
                if(handlers.isEmpty())throw new android.content.ActivityNotFoundException();
                chooser=Intent.createChooser(handlers.remove(0),null);
                if(!handlers.isEmpty())chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,handlers.toArray(new Intent[0]));
            }
            host.startActivity(chooser);
            return true;
        }catch(android.content.ActivityNotFoundException | SecurityException unavailable){
            host.notice(Texts.get(R.string.ui_no_app_found_to_open_the_link));
            return false;
        }
    }
    private static final AtomicLong REQUESTS=new AtomicLong();
    private final MainActivity host;
    private long request, chat, message, generation, token;
    private int slot, epoch;
    private boolean resolving, visiting;
    private AlertDialog dialog;
    MessageLinks(MainActivity host) { this.host=host; }

    private boolean current() {
        return request!=0 && host.connectionScope(slot,epoch);
    }

    private void begin(boolean resolve,long chat,long message,long generation) {
        close();
        slot=host.client.slot(); epoch=host.client.epoch();
        request=REQUESTS.incrementAndGet();
        this.chat=chat; this.message=message; this.generation=generation;
        resolving=resolve;
    }

    void copy(long chat,long message,long generation) {
        if(chat==0 || message<=0 || !host.connectionScope(host.client.slot(),host.client.epoch()))return;
        begin(false,chat,message,generation);
        host.cmd("messageLink","action","copy","chat",chat,"message",message,
                "generation",generation,"request",request);
    }

    boolean open(String url) {
        String target=canonical(url);
        if(target==null)return false;
        if(!host.connectionScope(host.client.slot(),host.client.epoch()))return true;
        begin(true,0,0,0);
        host.cmd("messageLink","action","resolve","url",target,"request",request);
        return true;
    }

    void close() {
        if(current())host.cmd("messageLink","action","cancel","request",request,"token",token);
        request=chat=message=generation=token=0;
        resolving=visiting=false;
        if(dialog!=null) {
            AlertDialog old=dialog; dialog=null;
            old.dismiss();
        }
    }

    void event(JSONObject event) {
        if(!current() || event.optLong("request")!=request)return;
        String action=event.optString("action");
        if("opened".equals(action) && visiting) {
            request=0; visiting=false;
        } else if("error".equals(action)) {
            close();
            host.notice(Texts.get(R.string.ml_unavailable));
        } else if("copy".equals(action) && !resolving && event.optLong("chat")==chat
                && event.optLong("message")==message && event.optLong("generation")==generation) {
            String url=canonical(event.optString("url"));
            if(url==null) { close(); host.notice(Texts.get(R.string.ml_unavailable)); return; }
            ClipData data=ClipData.newPlainText("Rusticsgram",url);
            if(android.os.Build.VERSION.SDK_INT>=24) {
                PersistableBundle extras=new PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
                data.getDescription().setExtras(extras);
            }
            host.getSystemService(ClipboardManager.class).setPrimaryClip(data);
            request=0;
            if(android.os.Build.VERSION.SDK_INT<33)host.notice(Texts.get(R.string.ui_copied));
        } else if("resolved".equals(action) && resolving && dialog==null) {
            long targetChat=event.optLong("chat"), targetMessage=event.optLong("message");
            long targetGeneration=event.optLong("generation"), targetToken=event.optLong("token");
            if(targetChat==0 || targetMessage<=0 || targetToken<=0) { close(); return; }
            String title=event.optString("title").replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
            if(title.length()>128)title=title.substring(0,128);
            if(title.isEmpty())title=Texts.get(R.string.ml_chat);
            long expected=request;
            token=targetToken;
            dialog=new AlertDialog.Builder(host)
                    .setTitle(Texts.get(R.string.ml_open))
                    .setMessage(String.format(Texts.locale(),Texts.get(R.string.ml_confirm),title,slot))
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setPositiveButton(Texts.get(R.string.ui_open),(d,w)->{
                        if(current() && request==expected) {
                            visiting=true;
                            host.cmd("messageLink","action","visit","chat",targetChat,"message",targetMessage,
                                    "generation",targetGeneration,"token",targetToken);
                        }
                    }).create();
            dialog.setOnDismissListener(d->{
                if(dialog==d)dialog=null;
                if(request==expected && !visiting)close();
            });
            dialog.show();
        }
    }
}
