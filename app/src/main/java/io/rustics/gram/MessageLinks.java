package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.PersistableBundle;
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
                dialog=null;
                if(request==expected && !visiting)close();
            });
            dialog.show();
        }
    }
}
