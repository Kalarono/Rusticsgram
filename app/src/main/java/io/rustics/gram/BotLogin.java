package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

final class BotLogin {
    private static final long TIMEOUT_MS=30000;
    private static final AtomicLong ATTEMPTS=new AtomicLong();
    private final MainActivity host;
    private final Runnable timeout=this::expired;
    private long lastSerial,serialAccount;
    private int serialSlot,serialEpoch;
    private Press press;
    private AlertDialog dialog;
    interface Scope {boolean valid();}

    BotLogin(MainActivity host){this.host=host;}

    // Return the canonical ASCII host only for ordinary, publicly named HTTPS URLs.
    static String domain(String url){
        if(url==null || url.isEmpty())return null;
        for(int i=0;i<url.length();i++){
            char c=url.charAt(i);
            if(c=='\\' || Character.isISOControl(c) || Character.isWhitespace(c))return null;
        }
        try {
            URI uri=new URI(url);
            String host=uri.getHost();
            if(!"https".equalsIgnoreCase(uri.getScheme()) || host==null || uri.getRawUserInfo()!=null
                    || (uri.getPort()!=-1 && uri.getPort()!=443))return null;
            String authority=uri.getRawAuthority();
            if(!host.equalsIgnoreCase(authority) && !(host+":443").equalsIgnoreCase(authority))return null;
            host=host.toLowerCase(Locale.ROOT);
            if(host.length()>253 || host.indexOf('.')<1 || host.endsWith("."))return null;
            String[] labels=host.split("\\.",-1);
            for(String label:labels){
                if(label.length()>63 || !label.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))return null;
            }
            String suffix=labels[labels.length-1];
            if(!suffix.matches("[a-z]{2,63}|xn--[a-z0-9-]{2,59}")
                    || suffix.equals("localhost") || suffix.equals("local") || suffix.equals("internal")
                    || suffix.equals("arpa") || suffix.equals("onion") || suffix.equals("invalid")
                    || suffix.equals("test") || suffix.equals("example") || suffix.equals("localdomain")
                    || suffix.equals("lan") || suffix.equals("home") || suffix.equals("corp")
                    || suffix.equals("intranet") || suffix.equals("private"))return null;
            return host;
        }catch(URISyntaxException e){return null;}
    }

    static boolean button(JSONObject b){
        return b!=null && "inlineKeyboardButtonTypeLoginUrl".equals(b.optString("type"))
            && b.opt("value") instanceof String && integerId(b.opt("buttonId"))
            && domain(b.optString("value"))!=null;
    }

    private static boolean integerId(Object value){
        if(!(value instanceof Integer) && !(value instanceof Long))return false;
        long id=((Number)value).longValue();
        return id>=Integer.MIN_VALUE && id<=Integer.MAX_VALUE;
    }

    private static boolean sameButton(JSONObject a,JSONObject b){
        return button(a) && button(b) && a.optLong("buttonId",-1)==b.optLong("buttonId",-1)
            && a.optString("text").equals(b.optString("text"))
            && a.optString("value").equals(b.optString("value"));
    }

    private static final class Press {
        final View view;
        final Ui.Rows rows;
        final Scope scope;
        final int slot,epoch,row,column;
        final long account,chat,token,generation,message,time;
        final long attempt=ATTEMPTS.incrementAndGet();
        final JSONObject button;
        long serial,reviewChat,confirmedAt;
        String domain,mode;
        long bot;
        boolean requestWrite,waiting;

        Press(MainActivity host,View view,Ui.Rows rows,Scope scope,long chat,long token,
                long generation,long message,int row,int column,JSONObject button){
            this.view=view;this.rows=rows;this.scope=scope;this.chat=chat;this.token=token;
            this.generation=generation;this.message=message;this.row=row;this.column=column;
            this.button=button;slot=host.client.slot();epoch=host.client.epoch();
            account=host.currentUser;time=SystemClock.elapsedRealtime();
        }

        boolean source(JSONObject source){
            return source!=null && source.optLong("id")==message && source.optInt("row",-1)==row
                && source.optInt("column",-1)==column && sameButton(button,source.optJSONObject("button"));
        }

        boolean current(){
            int index=rows.index(message);
            JSONObject item=index<0?null:rows.getItem(index);
            if(item==null || item.optBoolean("timed") || item.optBoolean("ephemeral")
                    || item.optBoolean("spoiler") || item.optBoolean("pending"))return false;
            JSONArray keyboard=item.optJSONArray("inlineKeyboard");
            JSONArray line=keyboard==null?null:keyboard.optJSONArray(row);
            return line!=null && sameButton(button,line.optJSONObject(column));
        }
    }

    boolean pressed(View view,Ui.Rows rows,Scope scope,long chat,long token,long generation,
                 long message,int row,int column,JSONObject button){
        close();
        if(!"inlineKeyboardButtonTypeLoginUrl".equals(button.optString("type")))return true;
        if(!button(button) || !scope.valid() || host.currentUser<=0)return false;
        Press p=new Press(host,view,rows,scope,chat,token,generation,message,row,column,button);
        if(!valid(p))return false;
        if(serialAccount!=p.account || serialSlot!=p.slot || serialEpoch!=p.epoch){
            serialAccount=p.account;serialSlot=p.slot;serialEpoch=p.epoch;lastSerial=0;
        }
        press=p;
        host.main.postDelayed(timeout,TIMEOUT_MS);
        return true;
    }

    long attempt(){return press==null?0:press.attempt;}

    private void expired(){
        if(press==null || (press.serial!=0 && !press.waiting))return;
        boolean notify=valid(press);
        close();
        if(notify)host.notice(Texts.get(R.string.bot_login_timeout));
    }

    private boolean valid(Press p){
        return p!=null && host.currentUser==p.account && host.connectionScope(p.slot,p.epoch)
            && host.botLoginScreen(p.token!=0) && p.view.isShown() && p.view.isAttachedToWindow()
            && p.scope.valid() && p.current();
    }

    void validate(){if(press!=null && !valid(press))close();}

    void accountChanged(){
        close();
        serialAccount=0;lastSerial=0;
    }

    void close(){
        host.main.removeCallbacks(timeout);
        Press p=press;
        press=null;
        AlertDialog old=dialog;
        dialog=null;
        if(p!=null)host.cmd("botLoginCancel","attempt",p.attempt,"serial",p.serial);
        if(old!=null && old.isShowing())old.dismiss();
    }

    void receive(JSONObject event){
        JSONObject login=event.optJSONObject("login");
        Press p=press;
        if(login==null || p==null)return;
        long serial=login.optLong("serial"), chat=event.optLong("chat");
        String action=login.optString("action"), mode=login.optString("mode");
        String domain=login.optString("domain");
        if(!valid(p) || serial<=0 || login.optLong("attempt")!=p.attempt
                || login.optLong("owner")!=p.account || chat==0
                || (p.chat!=0 && chat!=p.chat) || event.optLong("token")!=p.token
                || event.optLong("generation")!=p.generation || !p.source(event.optJSONObject("source"))
                || !domain.equals(domain(p.button.optString("value")))
                || !(mode.equals("login") || mode.equals("direct") || mode.equals("link")))return;
        // A device can sleep while the main looper is paused. Check elapsed time
        // here too, without imposing a deadline while the user reads the dialog.
        if(p.serial!=0 && !p.waiting)return;
        if(SystemClock.elapsedRealtime()-(p.waiting?p.confirmedAt:p.time)>=TIMEOUT_MS){
            expired();
            return;
        }
        if(action.equals("failed") && (!p.waiting || serial==p.serial)){
            close();
            host.notice(Texts.get(R.string.bot_login_failed));
            return;
        }
        if(action.equals("review")){
            if(serial<=lastSerial || (p.serial!=0 && !(p.waiting && mode.equals("link") && chat==p.reviewChat))
                    || login.has("url"))return;
            host.main.removeCallbacks(timeout);
            lastSerial=serial;
            p.serial=serial;p.reviewChat=chat;p.domain=domain;p.mode=mode;
            p.bot=login.optLong("bot");p.requestWrite=login.optBoolean("requestWrite");p.waiting=false;
            show(p);
        }else if(action.equals("open")){
            if(!p.waiting || serial!=p.serial || chat!=p.reviewChat || !domain.equals(p.domain)
                    || !mode.equals(p.mode) || login.optLong("bot")!=p.bot
                    || login.optBoolean("requestWrite")!=p.requestWrite)return;
            String url=login.optString("url");
            host.main.removeCallbacks(timeout);
            press=null;
            if(!domain.equals(domain(url)) || (mode.equals("link") && !url.equals(p.button.optString("value")))){
                host.notice(Texts.get(R.string.bot_login_failed));
                return;
            }
            try{
                Intent browser=new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
                browser.setSelector(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER));
                host.startActivity(browser);
            }catch(ActivityNotFoundException | SecurityException e){
                host.notice(Texts.get(R.string.ui_no_app_found_to_open_the_link));
            }
        }
    }

    private static String safeName(String name){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<name.length();){
            int c=name.codePointAt(i);i+=Character.charCount(c);
            if(!Character.isISOControl(c) && Character.getType(c)!=Character.FORMAT)out.appendCodePoint(c);
        }
        return out.toString().trim();
    }

    private void show(Press p){
        String details=Texts.get(R.string.bot_login_site)+" "+p.domain+"\n"
            +Texts.get(R.string.bot_login_account)+" "+safeName(host.botLoginName())+" (ID "+p.account+")";
        if(p.bot>0)details+="\n"+Texts.get(R.string.bot_login_bot)+" "+p.bot;
        details+="\n\n"+Texts.get(p.mode.equals("login")?R.string.bot_login_data:
            p.mode.equals("direct")?R.string.bot_login_direct:R.string.bot_login_link)
            +"\n\n"+Texts.get(R.string.bot_login_browser);
        CheckBox write=new CheckBox(host);
        write.setTextColor(host.ui.ink);
        write.setMinHeight(host.ui.dp(48));
        write.setText(Texts.get(R.string.bot_login_write));
        write.setChecked(false);
        ScrollView scroll=new ScrollView(host);
        LinearLayout content=new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        host.ui.pad(content,20,12);
        TextView description=new TextView(host);
        description.setTextColor(host.ui.ink);
        description.setTextSize(16);
        description.setText(details);
        content.addView(description);
        if(p.mode.equals("login") && p.requestWrite)content.addView(write);
        scroll.addView(content);
        AlertDialog.Builder builder=Dialogs.alert(host)
            .setTitle(Texts.get(p.mode.equals("login")?R.string.bot_login_title:R.string.ui_open_link))
            .setView(scroll)
            .setNegativeButton(Texts.get(R.string.ui_cancel),null)
            .setPositiveButton(Texts.get(p.mode.equals("login")?R.string.bot_login_accept:R.string.ui_open),(d,w)->{
                if(press!=p)return;
                if(!valid(p)){close();return;}
                p.waiting=true;p.confirmedAt=SystemClock.elapsedRealtime();dialog=null;
                host.main.postDelayed(timeout,TIMEOUT_MS);
                host.cmd("botLoginConfirm","attempt",p.attempt,"serial",p.serial,"allowWrite",
                    p.mode.equals("login") && p.requestWrite && write.isChecked());
            });
        dialog=builder.show();
        dialog.setOnDismissListener(d->{if(press==p && !p.waiting)close();});
    }
}
