package io.rustics.gram;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Locale;

final class PaidReaction {
    interface Scope { boolean current(); }
    private enum Phase { IDLE, OPTIONS_WAIT, INPUT, REVIEW_WAIT, REVIEW, PAYMENT }
    private static long nextSession;
    private static final long SAFE_INTEGER=9007199254740991L;
    private final MainActivity host;
    private final Scope scope;
    private final long chat, message, generation, owner;
    private Phase phase=Phase.IDLE;
    private long session, token, sender=Long.MIN_VALUE;
    private int count;
    private Options options;
    private AlertDialog dialog;
    private final Runnable timeout=()->{
        if(phase==Phase.IDLE)return;
        boolean submitted=phase==Phase.PAYMENT;
        finish(true,submitted?text(R.string.pr_unknown):text(R.string.pr_expired));
    };

    PaidReaction(MainActivity host,Scope scope,long chat,long message,long generation,long owner){
        this.host=host; this.scope=scope; this.chat=chat; this.message=message;
        this.generation=generation; this.owner=owner;
    }
    private String text(int id){return Texts.get(id);}
    static boolean available(JSONObject available) {
        if(available==null || available.optBoolean("are_tags") || !available.isNull("unavailability_reason"))return false;
        for(String key:new String[]{"top_reactions","recent_reactions","popular_reactions"}){
            JSONArray list=available.optJSONArray(key);
            if(list==null)continue;
            for(int i=0;i<list.length();i++){
                JSONObject entry=list.optJSONObject(i), type=entry==null?null:entry.optJSONObject("type");
                if(type!=null && !entry.optBoolean("needs_premium") && "reactionTypePaid".equals(type.optString("@type")))return true;
            }
        }
        return false;
    }
    static int amount(String text,long stars,int max) {
        if(text==null || text.isEmpty() || stars<1 || max<1)return 0;
        long value=0;
        for(int i=0;i<text.length();i++){
            char c=text.charAt(i);
            if(c<'0' || c>'9')return 0;
            value=value*10+c-'0';
            if(value>max || value>stars)return 0;
        }
        return (int)value;
    }
    private static long integer(JSONObject obj,String key) {
        Object value=obj.opt(key);
        if(!(value instanceof Integer) && !(value instanceof Long))throw new IllegalArgumentException(key);
        return ((Number)value).longValue();
    }
    private static String string(JSONObject obj,String key) {
        Object value=obj.opt(key);
        if(!(value instanceof String))throw new IllegalArgumentException(key);
        return (String)value;
    }
    private static final class Sender {
        final long id;
        final String name;
        Sender(JSONObject obj,long owner){
            id=integer(obj,"id"); name=string(obj,"name");
            if(id>0 && id!=owner)throw new IllegalArgumentException("sender");
        }
        boolean same(Sender other){return id==other.id && name.equals(other.name);}
    }
    private static final class Options {
        final String title,post;
        final long stars;
        final int nanos,max;
        final ArrayList<Sender> senders=new ArrayList<>();
        Options(JSONObject obj,long owner){
            title=string(obj,"title"); post=string(obj,"post"); stars=integer(obj,"stars");
            long n=integer(obj,"nanos"), m=integer(obj,"max");
            if(stars<0 || n<0 || n>999999999 || m<1 || m>Integer.MAX_VALUE)throw new IllegalArgumentException("balance");
            nanos=(int)n; max=(int)m;
            JSONArray list=obj.optJSONArray("senders");
            if(list==null || list.length()==0)throw new IllegalArgumentException("senders");
            for(int i=0;i<list.length();i++){
                JSONObject entry=list.optJSONObject(i);
                if(entry==null)throw new IllegalArgumentException("sender");
                Sender s=new Sender(entry,owner);
                if(sender(s.id)!=null)throw new IllegalArgumentException("duplicate sender");
                senders.add(s);
            }
        }
        Sender sender(long id){for(Sender s:senders)if(s.id==id)return s; return null;}
        boolean same(Options other){
            if(!title.equals(other.title) || !post.equals(other.post) || stars!=other.stars
                    || nanos!=other.nanos || max!=other.max || senders.size()!=other.senders.size())return false;
            for(int i=0;i<senders.size();i++)if(!senders.get(i).same(other.senders.get(i)))return false;
            return true;
        }
        String balance(){
            if(nanos==0)return Long.toString(stars);
            char separator=java.text.DecimalFormatSymbols.getInstance(Texts.locale()).getDecimalSeparator();
            return String.format(Locale.ROOT,"%d.%09d",stars,nanos).replaceFirst("0+$","").replace('.',separator);
        }
    }

    void start(){
        if(phase!=Phase.IDLE || owner<=0 || chat==0 || message<=0 || generation<=0 || !scope.current())return;
        if(nextSession>=SAFE_INTEGER)return;
        session=++nextSession;
        phase=Phase.OPTIONS_WAIT;
        arm(30000);
        host.cmd("paidReactionPrepare","session",session,"chat",chat,"id",message,"generation",generation,"owner",owner);
    }
    private void arm(long delay){
        host.main.removeCallbacks(timeout);
        host.main.postDelayed(timeout,delay);
    }
    private void finish(boolean cancel,String notice){
        if(phase==Phase.IDLE)return;
        long old=session;
        phase=Phase.IDLE; session=0; token=0; options=null; count=0; sender=Long.MIN_VALUE;
        host.main.removeCallbacks(timeout);
        AlertDialog d=dialog; dialog=null;
        if(d!=null)d.dismiss();
        if(cancel)host.cmd("paidReactionCancel","session",old);
        if(notice!=null)host.notice(notice);
    }
    boolean active(){return phase!=Phase.IDLE;}
    void validate(){if(active())valid();}
    void cancel(){
        if(phase==Phase.IDLE)return;
        finish(true,phase==Phase.PAYMENT?text(R.string.pr_unknown):null);
    }
    private boolean valid(){
        if(phase==Phase.IDLE)return false;
        if(!scope.current()){cancel();return false;}
        return true;
    }
    void event(JSONObject e){
        if(phase==Phase.IDLE || e.optLong("session")!=session || e.optLong("chat")!=chat
                || e.optLong("id")!=message || e.optLong("generation")!=generation || e.optLong("owner")!=owner)return;
        if(!valid())return;
        String stage=e.optString("stage");
        switch(stage){
            case "error":finish(false,e.optString("text",text(R.string.pr_failed)));return;
            case "closed":finish(false,phase==Phase.PAYMENT?text(R.string.pr_unknown):null);return;
            case "sent":if(phase==Phase.PAYMENT)finish(false,text(R.string.pr_sent));return;
            case "unknown":if(phase==Phase.PAYMENT)finish(false,text(R.string.pr_unknown));return;
            default:break;
        }
        try {
            if("options".equals(stage) && phase==Phase.OPTIONS_WAIT){
                options=new Options(e,owner);
                if(options.stars<1){finish(true,text(R.string.pr_no_balance));return;}
                phase=Phase.INPUT; arm(90000); input();
            }else if("review".equals(stage) && phase==Phase.REVIEW_WAIT){
                Options reviewed=new Options(e,owner);
                long returnedCount=integer(e,"count"), returnedSender=integer(e,"sender"), returnedToken=integer(e,"token");
                if(!options.same(reviewed) || returnedCount!=count || returnedSender!=sender
                        || returnedToken<=0 || returnedToken>SAFE_INTEGER){
                    finish(true,text(R.string.pr_changed));return;
                }
                token=returnedToken; phase=Phase.REVIEW; arm(90000); review();
            }
        }catch(IllegalArgumentException ex){finish(true,text(R.string.pr_changed));}
    }
    private void secure(AlertDialog d){
        if(d.getWindow()!=null)d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog=d;
        d.setOnDismissListener(ignored->{if(dialog==d){dialog=null;cancel();}});
        d.show();host.ui.fitActions(d);
    }
    private void dismissForTransition(){
        AlertDialog d=dialog; dialog=null;
        if(d!=null)d.dismiss();
    }
    private LinearLayout column(){
        LinearLayout box=host.ui.col();
        host.ui.pad(box,20,12);
        return box;
    }
    private ScrollView scroll(LinearLayout box){
        ScrollView scroll=new ScrollView(host);
        scroll.setBackgroundColor(host.ui.panel);scroll.addView(box);
        return scroll;
    }
    private void line(LinearLayout box,String value){
        box.addView(host.ui.text(value,16,host.ui.ink,false));
    }
    private TextView heading(LinearLayout box,int label){
        TextView v=host.ui.text(text(label),14,host.ui.muted,true);
        v.setPadding(0,host.ui.dp(8),0,host.ui.dp(3));box.addView(v);
        return v;
    }
    private void input(){
        LinearLayout box=column();
        line(box,text(R.string.pr_balance)+"  "+options.balance());
        TextView amountLabel=heading(box,R.string.pr_amount);
        EditText amount=new EditText(host);
        amount.setId(View.generateViewId());amountLabel.setLabelFor(amount.getId());
        amount.setInputType(InputType.TYPE_CLASS_NUMBER);amount.setSingleLine(true);
        amount.setMinHeight(host.ui.dp(48));amount.setTextColor(host.ui.ink);
        amount.setHintTextColor(host.ui.muted);
        amount.setHint("1–"+Math.min(options.stars,(long)options.max));amount.setSaveEnabled(false);
        box.addView(amount);
        TextView who=heading(box,R.string.pr_sender);
        RadioGroup group=new RadioGroup(host);
        group.setId(View.generateViewId());who.setLabelFor(group.getId());
        for(Sender s:options.senders){
            RadioButton radio=new RadioButton(host);
            radio.setId(View.generateViewId()); radio.setTag(s.id);
            radio.setMinHeight(host.ui.dp(48)); radio.setTextSize(16);radio.setTextColor(host.ui.ink);
            radio.setSaveEnabled(false);
            radio.setText(senderLabel(s)); group.addView(radio);
        }
        group.clearCheck(); box.addView(group);
        AlertDialog d=Dialogs.alert(host).setTitle(text(R.string.pr_title)).setView(scroll(box))
                .setNegativeButton(text(R.string.ui_cancel),null).setPositiveButton(text(R.string.pr_review),null).create();
        d.setOnShowListener(ignored->{
            android.widget.Button next=d.getButton(AlertDialog.BUTTON_POSITIVE);
            next.setEnabled(false);
            group.setOnCheckedChangeListener((g,id)->next.setEnabled(id!=View.NO_ID));
            next.setOnClickListener(v->{
                if(phase!=Phase.INPUT || !valid())return;
                int n=amount(amount.getText().toString(),options.stars,options.max);
                int id=group.getCheckedRadioButtonId();
                View selected=id==View.NO_ID?null:group.findViewById(id);
                if(n==0){amount.setError(text(R.string.pr_invalid_amount));return;}
                if(selected==null)return;
                count=n; sender=(Long)selected.getTag();
                phase=Phase.REVIEW_WAIT; dismissForTransition(); arm(30000);
                host.cmd("paidReactionReview","session",session,"count",count,"sender",sender);
            });
        });
        secure(d);
    }
    private String senderLabel(Sender s){
        String kind=s.id==0?text(R.string.pr_anonymous):s.id==owner?text(R.string.pr_profile):text(R.string.pr_channel);
        String name=s.id==owner && s.name.isEmpty()?accountName():s.name;
        return s.id==0?kind:kind+" · "+name+" ("+s.id+")";
    }
    private String accountName(){
        String name=host.botLoginName();
        return name==null?"":name.replaceAll("[\\p{Cc}\\p{Cf}\\u2028\\u2029]"," ").trim();
    }
    private void review(){
        LinearLayout box=column();
        box.addView(host.ui.text(count+" Stars",23,host.ui.accent,true));
        line(box,text(R.string.pr_balance)+"  "+options.balance());
        heading(box,R.string.pr_account);
        line(box,accountName()+" ("+owner+")");
        heading(box,R.string.pr_channel);
        line(box,options.title+" ("+chat+")");
        line(box,text(R.string.pr_post)+" "+message+(options.post.isEmpty()?"":"\n"+options.post));
        heading(box,R.string.pr_visibility);
        line(box,senderLabel(options.sender(sender)));
        host.ui.gap(box,10);
        box.addView(host.ui.text(text(R.string.pr_warning),15,host.ui.warning,false));
        android.widget.CheckBox grant=new android.widget.CheckBox(host);
        grant.setMinHeight(host.ui.dp(48));grant.setTextSize(16);grant.setTextColor(host.ui.ink);
        grant.setText(text(R.string.pr_ack));grant.setChecked(false);grant.setSaveEnabled(false);
        box.addView(grant);
        AlertDialog d=Dialogs.alert(host).setTitle(text(R.string.pr_title)).setView(scroll(box))
                .setNegativeButton(text(R.string.ui_cancel),null)
                .setPositiveButton(text(R.string.pr_charge)+" "+count+" Stars",null).create();
        d.setOnShowListener(ignored->{
            android.widget.Button pay=d.getButton(AlertDialog.BUTTON_POSITIVE);
            pay.setEnabled(false);
            grant.setOnCheckedChangeListener((view,checked)->pay.setEnabled(checked));
            pay.setOnClickListener(v->{
                if(phase!=Phase.REVIEW || !valid() || token<=0 || !grant.isChecked() || options.sender(sender)==null)return;
                phase=Phase.PAYMENT; dismissForTransition(); arm(60000);
                host.cmd("paidReactionPay","session",session,"count",count,"sender",sender,"token",token);
            });
        });
        secure(d);
    }
}
