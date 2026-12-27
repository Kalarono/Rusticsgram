package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicLong;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** Account-scoped wallet. All callbacks run on the activity's main thread. */
final class Wallet {
    private static final AtomicLong sessions=new AtomicLong();
    private static final String BOT="https://t.me/PremiumBot";
    private static final long REQUEST_MS=30_000, REVIEW_MS=90_000;
    private enum Phase { IDLE, LOADING, DATA, CHOOSING, REVIEW, CONFIRMED, ERROR }

    private final MainActivity host;
    private final ArrayDeque<String> previous=new ArrayDeque<>();
    private AlertDialog surface, review, alert;
    private Runnable timeout;
    private long session, owner, token;
    private int slot, epoch, page=1, index=-1, viewVersion;
    private String section="home", message="", banner="";
    private Phase phase=Phase.IDLE;
    private JSONObject data, selected;

    Wallet(MainActivity host){this.host=host;}

    void show(){
        if(host.client==null)return;
        int s=host.client.slot(), e=host.client.epoch();
        long u=host.currentUser;
        if(!host.walletScreen(s,e,u))return;
        close();
        slot=s;epoch=e;owner=u;
        previous.clear();
        banner="";
        open("home");
    }

    private boolean scoped(){return owner>0 && host.walletScreen(slot,epoch,owner);}
    private boolean live(long s){return s>0 && session==s && scoped();}
    private boolean view(long s,int v){
        return scoped() && session==s && v==viewVersion && (s>0 || phase==Phase.ERROR);
    }
    private static String text(int id){return Texts.get(id);}
    private static String format(int id,Object... args){return String.format(Texts.locale(),text(id),args);}

    private void stopTimer(){
        if(timeout!=null){host.main.removeCallbacks(timeout);timeout=null;}
    }
    private void timer(long ms){
        stopTimer();
        long s=session;
        Phase p=phase;
        timeout=()->{
            if(!live(s) || phase!=p)return;
            boolean uncertain=p==Phase.CONFIRMED && section.equals("subscriptions");
            endSession();
            phase=Phase.ERROR;
            message=text(uncertain?R.string.wallet_unknown:R.string.wallet_timeout);
            render();
        };
        host.main.postDelayed(timeout,ms);
    }
    private void dismiss(){
        viewVersion++;
        if(alert!=null){alert.dismiss();alert=null;}
        if(review!=null){review.dismiss();review=null;}
        if(surface!=null){surface.dismiss();surface=null;}
    }
    private void endSession(){
        stopTimer();
        long s=session;
        session=0;
        if(s>0 && host.currentUser==owner && host.connectionScope(slot,epoch))
            host.cmd("walletClose","session",s);
        data=selected=null;
        token=0;index=-1;
        dismiss();
    }
    void close(){
        endSession();
        owner=0;phase=Phase.IDLE;message=banner="";
        previous.clear();
    }
    private void open(String target){
        if(!scoped())return;
        endSession();
        section=target;
        page=1;
        session=sessions.incrementAndGet();
        phase=Phase.LOADING;
        message="";
        host.cmd("walletOpen","session",session,"owner",owner,"section",section);
        timer(REQUEST_MS);
        render();
    }
    private void navigate(String target,long s,int v){
        if(!view(s,v))return;
        previous.push(section);
        banner="";
        open(target);
    }
    private void back(long s,int v){
        if(!view(s,v))return;
        if(phase==Phase.CONFIRMED && section.equals("subscriptions")){leave(s,v);return;}
        if(previous.isEmpty()){leave(s,v);return;}
        banner="";
        open(previous.pop());
    }
    private void leave(long s,int v){
        if(!view(s,v))return;
        boolean uncertain=phase==Phase.CONFIRMED && section.equals("subscriptions");
        long originalOwner=owner;
        close();
        if(uncertain && host.walletScreen(slot,epoch,originalOwner))
            notice(text(R.string.wallet_no_repeat));
    }
    private void notice(String message){
        alert=Dialogs.alert(host).setTitle(text(R.string.wallet_title)).setMessage(message)
                .setPositiveButton(text(R.string.wallet_close),null).create();
        secure(alert);
        alert.show();
        host.ui.fitActions(alert);
    }
    private static void secure(AlertDialog d){
        Window w=d.getWindow();
        if(w!=null)w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private static boolean integer(JSONObject o,String key){
        Object v=o==null?null:o.opt(key);
        return v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte;
    }
    private static boolean bool(JSONObject o,String key){return o!=null && o.opt(key) instanceof Boolean;}
    private static boolean string(JSONObject o,String key){return o!=null && o.opt(key) instanceof String;}
    private static boolean nanos(JSONObject o){
        return integer(o,"nanos") && o.optLong("nanos")>=-999_999_999L && o.optLong("nanos")<=999_999_999L;
    }
    private boolean validItems(JSONObject event){
        JSONArray items=event.optJSONArray("items");
        if(items==null)return false;
        if(section.equals("premium")){
            JSONArray features=event.optJSONArray("features");
            if(!string(event,"description") || features==null)return false;
            for(int i=0;i<features.length();i++)if(!(features.opt(i) instanceof String))return false;
        }
        HashSet<Long> indexes=new HashSet<>();
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)return false;
            if(!section.equals("history")){
                if(!integer(item,"index") || item.optLong("index")<0 || item.optLong("index")>Integer.MAX_VALUE
                        || !indexes.add(item.optLong("index")))return false;
            }
            switch(section){
                case "premium":
                    if(!integer(item,"months") || item.optLong("months")<=0 || item.optLong("months")>Integer.MAX_VALUE
                            || !string(item,"currency") || !integer(item,"amount") || !integer(item,"discount")
                            || item.optLong("discount")<0 || item.optLong("discount")>100
                            || !bool(item,"current") || !bool(item,"upgrade"))return false;
                    break;
                case "packs":
                    if(!integer(item,"stars") || item.optLong("stars")<=0 || !string(item,"currency")
                            || !integer(item,"amount") || !bool(item,"additional"))return false;
                    break;
                case "history":
                    if(!integer(item,"date") || !integer(item,"stars") || !nanos(item)
                            || !bool(item,"refund") || !string(item,"title")
                            || (item.has("peer") && !integer(item,"peer"))
                            || (item.has("name") && !string(item,"name"))
                            || (item.has("message") && !integer(item,"message")))return false;
                    break;
                case "subscriptions":
                    if(!integer(item,"chat") || !string(item,"title") || !integer(item,"expires")
                            || !integer(item,"stars") || !integer(item,"period") || item.optLong("period")>Integer.MAX_VALUE
                            || !bool(item,"canceled") || !bool(item,"expiring") || !bool(item,"editable")
                            || (item.has("expired") && !bool(item,"expired"))
                            || (item.has("stoppedByBot") && !bool(item,"stoppedByBot")))return false;
                    break;
            }
        }
        return true;
    }
    private static boolean same(Object a,Object b){
        if(a instanceof JSONObject && b instanceof JSONObject){
            JSONObject x=(JSONObject)a,y=(JSONObject)b;
            if(x.length()!=y.length())return false;
            Iterator<String> keys=x.keys();
            while(keys.hasNext()){
                String k=keys.next();
                if(!y.has(k) || !same(x.opt(k),y.opt(k)))return false;
            }
            return true;
        }
        if(a instanceof JSONArray && b instanceof JSONArray){
            JSONArray x=(JSONArray)a,y=(JSONArray)b;
            if(x.length()!=y.length())return false;
            for(int i=0;i<x.length();i++)if(!same(x.opt(i),y.opt(i)))return false;
            return true;
        }
        if(a instanceof Number && b instanceof Number){
            if(!(a instanceof Integer || a instanceof Long || a instanceof Short || a instanceof Byte)
                    || !(b instanceof Integer || b instanceof Long || b instanceof Short || b instanceof Byte))return false;
            return ((Number)a).longValue()==((Number)b).longValue();
        }
        return a==null?b==null:a.equals(b);
    }
    private static JSONObject copy(JSONObject o){
        try{return new JSONObject(o.toString());}
        catch(JSONException e){return null;}
    }
    private static String plain(String s){
        if(s==null)return "";
        return s.length()>4000?s.substring(0,4000):s;
    }
    private boolean selectable(JSONObject item){
        if(!integer(item,"index") || item.optLong("index")<0 || item.optLong("index")>Integer.MAX_VALUE)return false;
        if(section.equals("premium") || section.equals("packs")){
            if(!string(item,"currency") || !integer(item,"amount") ||
                    WalletFormat.price(item.optString("currency"),item.optLong("amount"),Texts.locale())==null)return false;
            if(section.equals("premium"))
                return integer(item,"months") && item.optLong("months")>0 &&
                        item.optLong("months")<=Integer.MAX_VALUE && bool(item,"current") &&
                        !item.optBoolean("current") && bool(item,"upgrade") && integer(item,"discount");
            return integer(item,"stars") && item.optLong("stars")>0 && bool(item,"additional");
        }
        return section.equals("subscriptions") && integer(item,"chat") && item.optLong("chat")!=0
                && integer(item,"stars") && item.optLong("stars")>0 && integer(item,"period")
                && item.optLong("period")>0 && item.optLong("period")<=Integer.MAX_VALUE
                && bool(item,"canceled") && bool(item,"expiring") && bool(item,"editable") && item.optBoolean("editable")
                && !item.optBoolean("expired") && !item.optBoolean("stoppedByBot");
    }
    private void choose(JSONObject item,long s,int v){
        if(!view(s,v) || phase!=Phase.DATA || !selectable(item))return;
        JSONObject snapshot=copy(item);
        if(snapshot==null)return;
        selected=snapshot;
        index=item.optInt("index",-1);
        phase=Phase.CHOOSING;
        host.cmd("walletChoose","session",s,"index",index,"page",page);
        timer(REQUEST_MS);
        render();
    }
    private void confirm(long s,long t){
        if(!live(s) || phase!=Phase.REVIEW || token!=t || t<=0 || selected==null)return;
        phase=Phase.CONFIRMED;
        dismiss();
        host.cmd("walletConfirm","session",s,"index",index,"page",page,"token",t);
        timer(REVIEW_MS);
        render();
    }
    private void cancelReview(long s,long t){
        if(!live(s) || phase!=Phase.REVIEW || token!=t)return;
        String target=section;
        open(target);
    }
    private void fail(String why){
        stopTimer();
        phase=Phase.ERROR;
        message=why;
        selected=null;token=0;index=-1;
        render();
    }
    private boolean decision(JSONObject e){
        return integer(e,"page") && e.optLong("page")==page && integer(e,"index")
                && e.optLong("index")==index && integer(e,"token") && e.optLong("token")==token;
    }
    private void balance(JSONObject e){
        if(phase!=Phase.DATA || !section.equals("home") || data==null)return;
        boolean stars=e.has("starsKnown") || e.has("stars") || e.has("nanos");
        boolean premium=e.has("premiumKnown") || e.has("premium");
        if(stars==premium)return;
        if(stars && (!bool(e,"starsKnown") || !integer(e,"stars") || !nanos(e)))return;
        if(premium && (!bool(e,"premiumKnown") || !bool(e,"premium")))return;
        try{
            if(stars){
                data.put("starsKnown",e.getBoolean("starsKnown"));
                data.put("stars",e.getLong("stars"));
                data.put("nanos",e.getInt("nanos"));
            }else{
                data.put("premiumKnown",e.getBoolean("premiumKnown"));
                data.put("premium",e.getBoolean("premium"));
            }
        }catch(JSONException ex){return;}
        render();
    }
    void event(JSONObject e){
        if(!live(e.optLong("session")) || !integer(e,"session") || !integer(e,"owner")
                || e.optLong("owner")!=owner || !section.equals(e.optString("section")))return;
        String stage=e.optString("stage");
        switch(stage){
            case "balance":
                balance(e);break;
            case "data":
                if(phase!=Phase.LOADING)return;
                if((section.equals("history") || section.equals("subscriptions")) &&
                        (!integer(e,"page") || e.optLong("page")!=page || !bool(e,"more"))){
                    fail(text(R.string.wallet_invalid));return;
                }
                if(!section.equals("home") && !validItems(e)){
                    fail(text(R.string.wallet_invalid));return;
                }
                if(section.equals("home") && (!bool(e,"premiumKnown") || !bool(e,"premium") ||
                        !bool(e,"starsKnown") || !integer(e,"stars") || !nanos(e))){
                    fail(text(R.string.wallet_invalid));return;
                }
                stopTimer();data=copy(e);
                if(data==null){fail(text(R.string.wallet_invalid));return;}
                phase=Phase.DATA;render();break;
            case "review":
                if(phase!=Phase.CHOOSING)return;
                if(!integer(e,"token") || e.optLong("token")<=0 || !integer(e,"page")
                        || e.optLong("page")!=page || !same(selected,e.optJSONObject("item"))){
                    fail(text(R.string.wallet_invalid));return;
                }
                stopTimer();token=e.optLong("token");phase=Phase.REVIEW;
                timer(REVIEW_MS);
                showReview();
                break;
            case "external":
                if(phase!=Phase.CONFIRMED || !decision(e)
                        || !(section.equals("premium") || section.equals("packs")))return;
                long originalOwner=owner;
                close();
                if(host.walletScreen(slot,epoch,originalOwner))host.openUrl(BOT);
                break;
            case "changed":
            case "unknown":
                if(phase!=Phase.CONFIRMED || !decision(e) || !section.equals("subscriptions"))return;
                banner=text(stage.equals("changed")?R.string.wallet_changed:R.string.wallet_unknown);
                open("subscriptions");
                break;
            case "closed":
                close();break;
            case "error":
                if(phase!=Phase.LOADING && phase!=Phase.CHOOSING && phase!=Phase.CONFIRMED)return;
                String detail=plain(e.optString("text",""));
                fail(detail.isEmpty()?text(R.string.wallet_error):detail);
                break;
        }
    }

    private void addText(LinearLayout body,String value,int size,int color,boolean bold){
        if(value==null || value.isEmpty())return;
        TextView t=host.ui.text(value,size,color,bold);
        host.ui.pad(t,8,6);
        body.addView(t,FILL,WRAP);
    }
    private void heading(LinearLayout body,String value){
        TextView t=host.ui.text(value,18,host.ui.ink,true);
        if(android.os.Build.VERSION.SDK_INT>=28)t.setAccessibilityHeading(true);
        host.ui.pad(t,8,8);
        body.addView(t,FILL,WRAP);
    }
    private void action(LinearLayout body,int label,boolean primary,Runnable run){
        body.addView(host.ui.button(text(label),primary,run),FILL,WRAP);
    }
    private void destination(LinearLayout body,int label,Runnable run){
        Button b=host.ui.button(text(label),false,run);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setTextColor(host.ui.ink);
        Drawable arrow=host.getDrawable(R.drawable.ic_album_next);
        if(arrow!=null){
            arrow=arrow.mutate();
            arrow.setTint(host.ui.accent);
            arrow.setAutoMirrored(true);
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
            b.setCompoundDrawablePadding(host.ui.dp(8));
        }
        body.addView(b,FILL,WRAP);
        View rule=new View(host);
        rule.setBackgroundColor(host.ui.divider);
        rule.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(rule,FILL,host.ui.dp(1));
    }
    private void home(LinearLayout body,long s,int v){
        LinearLayout summary=host.ui.col();
        summary.setBackground(host.ui.rounded(host.ui.tint,16));
        host.ui.pad(summary,6,8);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FILL,WRAP);
        lp.setMargins(0,host.ui.dp(6),0,host.ui.dp(10));
        body.addView(summary,lp);
        addText(summary,data.optBoolean("starsKnown")?format(R.string.wallet_balance,stars(data)):
                text(R.string.wallet_balance_unknown),21,host.ui.ink,true);
        addText(summary,text(data.optBoolean("premiumKnown")?
                (data.optBoolean("premium")?R.string.wallet_premium_on:R.string.wallet_premium_off):
                R.string.wallet_premium_unknown),15,host.ui.ink,false);
        destination(body,R.string.wallet_premium,()->navigate("premium",s,v));
        destination(body,R.string.wallet_packs,()->navigate("packs",s,v));
        destination(body,R.string.wallet_history,()->navigate("history",s,v));
        destination(body,R.string.wallet_subscriptions,()->navigate("subscriptions",s,v));
    }
    private String account(){
        String name=plain(host.botLoginName());
        return name.isEmpty()?format(R.string.wallet_account_id,owner):format(R.string.wallet_account,name,owner);
    }
    private int title(){
        switch(section){
            case "premium":return R.string.wallet_premium;
            case "packs":return R.string.wallet_packs;
            case "history":return R.string.wallet_history;
            case "subscriptions":return R.string.wallet_subscriptions;
            default:return R.string.wallet_home;
        }
    }
    private String price(JSONObject item){
        return WalletFormat.price(item.optString("currency"),item.optLong("amount",-1),Texts.locale());
    }
    private String stars(JSONObject item){
        return WalletFormat.stars(item.optLong("stars"),item.optInt("nanos"),Texts.locale());
    }
    private void render(){
        if(!scoped())return;
        dismiss();
        final long s=session;
        final int v=viewVersion;
        ScrollView scroll=new ScrollView(host);
        LinearLayout body=host.ui.col();
        host.ui.pad(body,12,8);
        scroll.addView(body,FILL,WRAP);
        addText(body,account(),14,host.ui.accent,true);
        addText(body,banner,15,host.ui.ink,true);
        if(phase==Phase.LOADING || phase==Phase.CHOOSING)
            addText(body,text(R.string.wallet_loading),16,host.ui.ink,false);
        else if(phase==Phase.CONFIRMED)
            addText(body,text(R.string.wallet_working),16,host.ui.ink,true);
        else if(phase==Phase.ERROR){
            addText(body,message,16,host.ui.ink,false);
            action(body,R.string.wallet_retry,true,()->{if(session==s && v==viewVersion && scoped()){banner="";open(section);}});
        }else if(phase==Phase.DATA && data!=null){
            switch(section){
                case "home":
                    home(body,s,v);
                    break;
                case "premium":
                    addText(body,plain(data.optString("description","")),16,host.ui.ink,false);
                    addText(body,text(R.string.wallet_disclaimer),14,host.ui.ink,false);
                    renderItems(body,s,v);
                    JSONArray features=data.optJSONArray("features");
                    if(features!=null && features.length()>0){
                        heading(body,text(R.string.wallet_benefits));
                        for(int i=0;i<features.length();i++)
                            addText(body,plain(features.optString(i)),15,host.ui.ink,false);
                    }
                    break;
                default:renderItems(body,s,v);
            }
            if((section.equals("history") || section.equals("subscriptions")) && data.optBoolean("more"))
                action(body,R.string.wallet_next_page,false,()->more(s,v));
            action(body,R.string.wallet_refresh,false,()->{
                if(view(s,v)){banner="";open(section);}
            });
        }
        AlertDialog.Builder b=Dialogs.alert(host).setTitle(text(title())).setView(scroll);
        if(previous.isEmpty())b.setNegativeButton(text(R.string.wallet_close),(d,i)->leave(s,v));
        else b.setNegativeButton(text(R.string.wallet_back),(d,i)->back(s,v));
        b.setOnCancelListener(d->{if(previous.isEmpty())leave(s,v);else back(s,v);});
        surface=b.create();
        secure(surface);
        surface.show();
        host.ui.fitActions(surface);
    }
    private void more(long s,int v){
        if(!view(s,v) || phase!=Phase.DATA || data==null || !data.optBoolean("more") || page==Integer.MAX_VALUE)return;
        int current=page;
        page++;
        phase=Phase.LOADING;data=null;
        host.cmd("walletMore","session",s,"page",current);
        timer(REQUEST_MS);
        render();
    }
    private void renderItems(LinearLayout body,long s,int v){
        JSONArray items=data.optJSONArray("items");
        if(items==null || items.length()==0){
            addText(body,text(R.string.wallet_empty),16,host.ui.ink,false);
            return;
        }
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            LinearLayout card=host.ui.col();
            host.ui.pad(card,8,8);
            android.graphics.drawable.GradientDrawable frame=host.ui.rounded(host.ui.panel,12);
            frame.setStroke(host.ui.dp(1),host.ui.divider);
            card.setBackground(frame);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FILL,WRAP);
            lp.setMargins(0,host.ui.dp(5),0,host.ui.dp(5));
            body.addView(card,lp);
            switch(section){
                case "premium":
                    heading(card,format(R.string.wallet_plan,item.optInt("months")));
                    if(item.optBoolean("current"))addText(card,text(R.string.wallet_current),14,host.ui.accent,true);
                    if(item.optBoolean("upgrade"))addText(card,text(R.string.wallet_upgrade),14,host.ui.accent,true);
                    if(item.optInt("discount")>0)addText(card,format(R.string.wallet_discount,item.optInt("discount")),14,host.ui.ink,false);
                    addPrice(card,item);
                    break;
                case "packs":
                    heading(card,format(R.string.wallet_pack,stars(item)));
                    if(item.optBoolean("additional"))addText(card,text(R.string.wallet_additional),14,host.ui.ink,false);
                    addPrice(card,item);
                    break;
                case "history":
                    heading(card,plain(item.optString("title","")).isEmpty()?text(R.string.wallet_transaction):plain(item.optString("title")));
                    addText(card,format(R.string.wallet_pack,stars(item)),16,host.ui.ink,true);
                    if(item.optBoolean("refund"))addText(card,text(R.string.wallet_refund),14,host.ui.accent,true);
                    addText(card,WalletFormat.date(item.optLong("date"),Texts.locale()),14,host.ui.ink,false);
                    String name=plain(item.optString("name",""));
                    if(!name.isEmpty() || item.optLong("peer")!=0)
                        addText(card,format(R.string.wallet_peer,name.isEmpty()?Long.toString(item.optLong("peer")):name),14,host.ui.ink,false);
                    if(item.optLong("message")!=0)addText(card,format(R.string.wallet_message,item.optLong("message")),14,host.ui.ink,false);
                    break;
                case "subscriptions":
                    subscription(card,item);
                    break;
            }
            if(selectable(item)){
                Button detail=host.ui.button(text(R.string.wallet_select),false,()->choose(item,s,v));
                String summary;
                if(section.equals("subscriptions")){
                    summary=plain(item.optString("title"))+" · "+format(R.string.wallet_recipient,item.optLong("chat"))
                            +" · "+format(R.string.wallet_pack,stars(item))+" · "
                            +format(R.string.wallet_period,WalletFormat.period(item.optInt("period")));
                }else{
                    summary=(section.equals("premium")?format(R.string.wallet_plan,item.optInt("months")):
                            format(R.string.wallet_pack,stars(item)))+" · "+price(item);
                }
                detail.setContentDescription(text(R.string.wallet_select)+" · "+summary);
                host.ui.touch(detail,host.ui.tint,12);
                detail.setTextColor(host.ui.ink);
                card.addView(detail,FILL,WRAP);
            }
        }
    }
    private void addPrice(LinearLayout body,JSONObject item){
        String p=price(item);
        addText(body,p==null?text(R.string.wallet_price_unknown):format(R.string.wallet_price,p),16,host.ui.ink,true);
    }
    private void subscription(LinearLayout body,JSONObject item){
        String title=plain(item.optString("title",""));
        heading(body,title.isEmpty()?format(R.string.wallet_recipient,item.optLong("chat")):title);
        addText(body,format(R.string.wallet_pack,stars(item)),16,host.ui.ink,true);
        addText(body,format(R.string.wallet_period,WalletFormat.period(item.optInt("period"))),14,host.ui.ink,false);
        addText(body,format(R.string.wallet_expires,WalletFormat.date(item.optLong("expires"),Texts.locale())),14,host.ui.ink,false);
        int state=item.optBoolean("stoppedByBot")?R.string.wallet_stopped_by_bot:
                item.optBoolean("expired")?R.string.wallet_expired:
                item.optBoolean("canceled")?R.string.wallet_canceled:R.string.wallet_renewing;
        addText(body,text(state),14,host.ui.ink,false);
        if(state==R.string.wallet_renewing && item.optBoolean("expiring"))
            addText(body,text(R.string.wallet_expiring),14,host.ui.accent,true);
        if(!item.optBoolean("editable"))addText(body,text(R.string.wallet_readonly),14,host.ui.ink,false);
    }
    private void showReview(){
        dismiss();
        final long s=session,t=token;
        ScrollView scroll=new ScrollView(host);
        LinearLayout body=host.ui.col();
        host.ui.pad(body,12,8);
        scroll.addView(body,FILL,WRAP);
        addText(body,account(),14,host.ui.accent,true);
        boolean sub=section.equals("subscriptions");
        int positive=R.string.wallet_open_bot;
        if(sub){
            subscription(body,selected);
            if(!selected.optString("title").isEmpty())
                addText(body,format(R.string.wallet_recipient,selected.optLong("chat")),14,host.ui.ink,false);
            boolean enable=selected.optBoolean("canceled");
            positive=enable?R.string.wallet_enable:R.string.wallet_disable;
            addText(body,text(enable?R.string.wallet_enable_warning:R.string.wallet_disable_warning),16,host.ui.ink,true);
        }else{
            if(section.equals("premium"))addText(body,format(R.string.wallet_plan,selected.optInt("months")),18,host.ui.ink,true);
            else addText(body,format(R.string.wallet_pack,stars(selected)),18,host.ui.ink,true);
            addPrice(body,selected);
            addText(body,text(R.string.wallet_external),16,host.ui.ink,false);
        }
        action(body,positive,true,()->confirm(s,t));
        review=Dialogs.alert(host).setTitle(text(R.string.wallet_review)).setView(scroll)
                .setNegativeButton(text(R.string.wallet_cancel),(d,i)->cancelReview(s,t))
                .setOnCancelListener(d->cancelReview(s,t)).create();
        secure(review);
        review.show();
        host.ui.fitActions(review);
    }
}
