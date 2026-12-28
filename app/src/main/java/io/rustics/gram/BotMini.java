package io.rustics.gram;

import android.app.AlertDialog;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;

import static io.rustics.gram.Native.obj;

/** Ties the two native confirmations to a single live bot chat and button. */
final class BotMini {
    interface Page {
        boolean supported();
        void open(String domain,String url,Callbacks events);
        void close();
    }
    interface Callbacks {
        boolean current();
        void close();
        void data(String data);
        void failed();
    }

    private enum Stage { CHECK, REVIEW, OPEN, LIVE, DATA, SEND }
    private static long next;
    private static final long WAIT_MS=30000;
    private final MainActivity host;
    private final Conversation room;
    private Launch launch;
    private AlertDialog prompt;
    private final Runnable timeout=()->{
        if(launch!=null)fail(launch.stage==Stage.SEND?R.string.mini_uncertain:R.string.mini_timeout);
    };

    BotMini(MainActivity host,Conversation room){this.host=host;this.room=room;}

    static boolean inline(JSONObject button){
        return button!=null && "inlineKeyboardButtonTypeWebApp".equals(button.optString("type"))
            && domain(button.optString("value"))!=null;
    }

    static String domain(String url){
        if(url==null || url.length()>8192 || url.getBytes(StandardCharsets.UTF_8).length>8192)return null;
        String host=BotLogin.domain(url);
        if(host==null || host.equals("t.me") || host.endsWith(".t.me")
                || host.equals("telegram.me") || host.endsWith(".telegram.me")
                || host.equals("telegram.dog") || host.endsWith(".telegram.dog"))return null;
        return host;
    }

    private final class Launch implements Callbacks {
        final long session=++next,account=host.currentUser,generation=room.attachmentGeneration();
        final int slot=host.client.slot(),epoch=host.client.epoch();
        final String kind;
        final JSONObject source;
        String site,label;
        Stage stage=Stage.CHECK;
        Page page;
        Launch(String kind,JSONObject source){this.kind=kind;this.source=source;}
        boolean valid(){
            return launch==this && account==host.currentUser && account>0 && host.connectionScope(slot,epoch)
                && host.showsConversation(room) && room.miniReady() && generation==room.attachmentGeneration()
                && room.miniSource(kind,source);
        }
        @Override public boolean current(){
            return valid() && (stage==Stage.LIVE || stage==Stage.DATA || stage==Stage.SEND);
        }
        @Override public void close(){if(launch==this && stage==Stage.LIVE)BotMini.this.close();}
        @Override public void failed(){if(launch==this)fail(R.string.mini_error);}
        @Override public void data(String value){
            if(!current() || stage!=Stage.LIVE || !kind.equals("keyboard"))return;
            if(!validData(value)){fail(R.string.mini_invalid);return;}
            stage=Stage.DATA;
            String message=identity(this)+"\n\n"+text(R.string.mini_payload)+"\n"+literal(value);
            show(confirm(R.string.mini_review,message,null)
                .setPositiveButton(R.string.ui_send,(d,w)->{
                    if(!current() || stage!=Stage.DATA)return;
                    waiting(this,Stage.SEND,R.string.mini_sending);
                    host.cmd("botMiniSend","session",session,"data",value);
                }));
        }
    }

    void press(String kind,long id,long revision,int row,int column,JSONObject button){
        close();
        if(next==Long.MAX_VALUE)return;
        JSONObject source=null;
        if(!"menu".equals(kind)){
            if(button==null || domain(button.optString("value"))==null)return;
            source="keyboard".equals(kind)?
                obj("id",id,"revision",revision,"row",row,"column",column,"button",button):
                obj("id",id,"row",row,"column",column,"button",button);
        }
        Launch p=new Launch(kind,source);
        launch=p;
        if(!p.valid()){launch=null;return;}
        waiting(p,Stage.CHECK,R.string.mini_checking);
        if(source==null)
            host.cmd("botMiniPrepare","chat",room.id,"generation",p.generation,"session",p.session,"kind",kind);
        else
            host.cmd("botMiniPrepare","chat",room.id,"generation",p.generation,"session",p.session,"kind",kind,"source",source);
    }

    void event(JSONObject e){
        Launch p=launch;
        if(p==null || e.optLong("chat")!=room.id || e.optLong("session")!=p.session
                || e.optLong("generation")!=p.generation || e.optLong("owner")!=p.account
                || e.optLong("bot")!=room.id || !p.kind.equals(e.optString("kind")))return;
        if(!p.valid()){close();return;}
        switch(e.optString("stage")){
            case "review":
                if(p.stage!=Stage.CHECK)return;
                String site=e.optString("domain");
                if(!site.equals(domain("https://"+site)) || e.has("url")
                        || (p.source!=null && !site.equals(domain(p.source.optJSONObject("button").optString("value"))))){
                    fail(R.string.mini_error);return;
                }
                p.site=site;
                p.label=label(e.optString("label"));
                review(p);
                break;
            case "open":
                if(p.stage!=Stage.OPEN)return;
                String url=e.optString("url");
                if(!p.site.equals(e.optString("domain")) || !p.site.equals(domain(url))){
                    fail(R.string.mini_error);return;
                }
                host.main.removeCallbacks(timeout);
                dismiss();
                p.stage=Stage.LIVE;
                p.page.open(p.site,url,p);
                break;
            case "error":
                String reason=label(e.optString("text"));
                close();host.notice(reason.isEmpty()?text(R.string.mini_error):reason);
                break;
            case "sent":
                if(p.stage==Stage.SEND || (p.current() && !"keyboard".equals(p.kind))){
                    close();host.notice(text("keyboard".equals(p.kind)?R.string.mini_sent:R.string.mini_chat_sent));
                }
                break;
            case "closed":close();break;
        }
    }

    private String text(int id){return Texts.get(id);}
    private static String label(String s){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<s.length() && out.length()<256;){
            int c=s.codePointAt(i);i+=Character.charCount(c);
            if(!Character.isISOControl(c) && Character.getType(c)!=Character.FORMAT && c!=0x2028 && c!=0x2029)out.appendCodePoint(c);
        }
        return out.toString().trim();
    }
    static boolean validData(String data){
        if(data==null || data.isEmpty() || data.length()>4096 || data.indexOf(0)>=0)return false;
        for(int i=0;i<data.length();i++){
            char ch=data.charAt(i);
            if(Character.isHighSurrogate(ch)){
                if(++i>=data.length() || !Character.isLowSurrogate(data.charAt(i)))return false;
            }else if(Character.isLowSurrogate(ch))return false;
        }
        return data.getBytes(StandardCharsets.UTF_8).length<=4096;
    }
    // Preserve the actual payload byte-for-byte, but make hidden formatting visible in the review.
    static String literal(String data){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<data.length();){
            int c=data.codePointAt(i);i+=Character.charCount(c);
            if(c=='\\')out.append("\\\\");
            else if(c=='\n')out.append("\\n");
            else if(c=='\r')out.append("\\r");
            else if(c=='\t')out.append("\\t");
            else if(Character.isISOControl(c) || Character.getType(c)==Character.FORMAT || c==0x2028 || c==0x2029)
                out.append(String.format(java.util.Locale.ROOT,c<=0xffff?"\\u%04x":"\\U%08x",c));
            else out.appendCodePoint(c);
        }
        return out.toString();
    }

    private String identity(Launch p){
        return text(R.string.mini_domain)+"  "+p.site+"\n"
            +text(R.string.mini_account)+"  "+label(host.botLoginName())+" (ID "+p.account+")\n"
            +text(R.string.mini_bot)+"  "+label(room.destination())+" (ID "+room.id+")"
            +(p.label.isEmpty()?"":"\n"+text(R.string.mini_button)+"  "+p.label);
    }
    private void review(Launch p){
        host.main.removeCallbacks(timeout);
        p.stage=Stage.REVIEW;
        boolean mayPost=!p.kind.equals("keyboard");
        String details=identity(p)+"\n\n"+text(R.string.mini_disclosure)
            +(mayPost?"":"\n\n"+text(R.string.mini_keyboard))+"\n\n"+text(R.string.mini_temporary);
        CheckBox grant=new CheckBox(host);
        grant.setText(text(R.string.mini_inline));
        grant.setTextSize(16);
        grant.setTextColor(host.ui.ink);
        grant.setMinHeight(host.ui.dp(48));
        grant.setChecked(false);
        show(confirm(R.string.mini_title,details,mayPost?grant:null)
            .setPositiveButton(text(R.string.ui_open),(d,w)->{
                if(p.stage!=Stage.REVIEW || !p.valid() || (mayPost && !grant.isChecked()))return;
                p.page=host.miniPage();
                if(!p.page.supported()){fail(R.string.mini_disabled);return;}
                waiting(p,Stage.OPEN,R.string.mini_opening);
                host.cmd("botMiniOpen","session",p.session,"allowMessage",mayPost && grant.isChecked());
            }));
        if(mayPost){
            TextView open=prompt.getButton(AlertDialog.BUTTON_POSITIVE);
            open.setEnabled(false);
            grant.setOnCheckedChangeListener((v,checked)->open.setEnabled(checked));
        }
    }
    private AlertDialog.Builder confirm(int title,String details,CheckBox grant){
        ScrollView scroll=new ScrollView(host);
        LinearLayout content=host.ui.col();
        host.ui.pad(content,20,12);
        content.addView(host.ui.text(details,16,host.ui.ink,false));
        if(grant!=null){
            host.ui.gap(content,12);
            content.addView(grant,Ui.FILL,Ui.WRAP);
        }
        scroll.setBackgroundColor(host.ui.panel);scroll.addView(content);
        return Dialogs.alert(host).setTitle(text(title)).setView(scroll).setNegativeButton(text(R.string.ui_cancel),null);
    }
    private void waiting(Launch p,Stage stage,int message){
        host.main.removeCallbacks(timeout);p.stage=stage;
        show(Dialogs.alert(host).setMessage(message)
            .setNegativeButton(stage==Stage.SEND?R.string.ui_close:R.string.ui_cancel,null));
        host.main.postDelayed(timeout,WAIT_MS);
    }
    private void show(AlertDialog.Builder builder){
        dismiss();
        AlertDialog d=builder.create();
        prompt=d;
        if(d.getWindow()!=null)d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.setOnDismissListener(ignored->{if(prompt==d)close();});
        d.show();
        host.ui.fitActions(d);
    }
    private void dismiss(){
        AlertDialog d=prompt;prompt=null;
        if(d!=null && d.isShowing())d.dismiss();
    }
    private void fail(int id){close();host.notice(text(id));}
    void validate(){if(launch!=null && !launch.valid())close();}
    void close(){
        Launch p=launch;
        if(p==null)return;
        launch=null;
        host.main.removeCallbacks(timeout);
        dismiss();
        host.cmd("botMiniClose","session",p.session);
        if(p.page!=null)p.page.close();
    }
}
