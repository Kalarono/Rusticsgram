package io.rustics.gram;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Build;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Displays server rules in their original order. Changes are confirmed and rechecked by the engine. */
final class Privacy {
    private static final AtomicLong TOKENS=new AtomicLong();
    private static final String[] KEYS={"phone","status","calls","invites"};
    private static final int[] LABELS={R.string.privacy_phone,R.string.privacy_status,R.string.privacy_calls,R.string.privacy_invites};
    private final MainActivity host;
    private final HashMap<String,JSONObject> rules=new HashMap<>();
    private final HashMap<String,String> states=new HashMap<>();
    private AlertDialog dialog, confirmation;
    private LinearLayout body;
    private ScrollView scroll;
    private JSONObject blocked;
    private String detail, notice="";
    private boolean blockBusy, offline;
    private long token;

    Privacy(MainActivity host) { this.host=host; }
    private String text(int id) { return Texts.get(id); }
    private int dp(int value) { return Math.round(value*host.getResources().getDisplayMetrics().density); }
    void show() {
        close();
        token=TOKENS.incrementAndGet();
        scroll=new ScrollView(host);
        body=new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16),dp(8),dp(16),dp(12));
        scroll.addView(body);
        render();
        dialog=new AlertDialog.Builder(host).setTitle(text(R.string.privacy_title))
            .setView(scroll).setPositiveButton(text(R.string.ui_close),(d,w)->close()).create();
        dialog.setOnDismissListener(d->{if(dialog==d) close();});
        dialog.setOnKeyListener((d,key,event)->{
            if(key==KeyEvent.KEYCODE_BACK && (detail!=null || blocked!=null || showingBlock)) {
                if(event.getAction()==KeyEvent.ACTION_UP) back();
                return true;
            }
            return false;
        });
        dialog.show();
        host.cmd("privacyOpen","token",token);
    }
    private boolean showingBlock;
    void close() {
        long old=token;
        token=0;
        dismissConfirmation();
        AlertDialog d=dialog;
        dialog=null;
        if(d!=null) d.dismiss();
        body=null; scroll=null; detail=null; showingBlock=false; blocked=null;
        blockBusy=false; offline=false; notice="";
        rules.clear(); states.clear();
        if(old!=0) host.cmd("privacyClose","token",old);
    }
    private void dismissConfirmation() {
        AlertDialog d=confirmation;
        confirmation=null;
        if(d!=null) d.dismiss();
    }
    private void addButton(String label,String tag,boolean enabled,Runnable action) {
        Button b=new Button(host);
        b.setAllCaps(false);
        if(tag!=null) b.setTag(tag);
        b.setText(label);
        b.setEnabled(enabled);
        b.setOnClickListener(v->action.run());
        body.addView(b);
    }
    private void line(String label,boolean heading) {
        TextView t=new TextView(host);
        t.setText(label);
        t.setTextSize(heading?18:15);
        t.setPadding(dp(4),dp(7),dp(4),dp(7));
        if(heading && Build.VERSION.SDK_INT>=28) t.setAccessibilityHeading(true);
        body.addView(t);
    }
    private String base(String value) {
        switch(value) {
            case "all": return text(R.string.privacy_all);
            case "contacts": return text(R.string.privacy_contacts);
            case "nobody": return text(R.string.privacy_nobody);
            default: return text(R.string.privacy_custom);
        }
    }
    private int label(String key) {
        for(int i=0;i<KEYS.length;i++) if(KEYS[i].equals(key)) return LABELS[i];
        return R.string.privacy_title;
    }
    private void move() {
        notice="";
        render();
        if(scroll!=null) scroll.scrollTo(0,0);
    }
    private void back() {
        if(showingBlock) {
            showingBlock=false; blocked=null; blockBusy=false;
            host.cmd("privacyBlockClose","token",token);
        }
        detail=null;
        dismissConfirmation();
        move();
    }
    private void render() {
        if(body==null)return;
        body.removeAllViews();
        if(offline) line(text(R.string.privacy_offline),false);
        if(!notice.isEmpty()) line(notice,false);
        if(showingBlock) {renderBlocked(); return;}
        if(detail!=null) {renderDetail(); return;}
        for(int i=0;i<KEYS.length;i++) {
            String key=KEYS[i];
            JSONObject value=rules.get(key);
            String summary=value==null?text(R.string.privacy_loading):base(value.optString("base"));
            if(value!=null && value.optBoolean("exceptions"))summary+=" · "+text(R.string.privacy_exceptions);
            if(states.containsKey(key)) summary=stateText(states.get(key));
            addButton(text(LABELS[i])+"\n"+summary,"privacy_"+key,!offline,()->{detail=key; move();});
        }
        addButton(text(R.string.privacy_blocked),"privacy_blocked",!offline,()->{
            showingBlock=true; blocked=null; blockBusy=true; move();
            host.cmd("privacyBlocked","token",token,"offset",0);
        });
    }
    private String stateText(String state) {
        if("busy".equals(state)) return text(R.string.privacy_busy);
        return text(R.string.privacy_error);
    }
    private void renderDetail() {
        String key=detail;
        JSONObject value=rules.get(key);
        line(text(label(key)),true);
        addButton(text(R.string.privacy_back),"privacy_back",true,this::back);
        if(value==null) {
            line(states.containsKey(key)?stateText(states.get(key)):text(R.string.privacy_loading),false);
            addButton(text(R.string.privacy_retry),"privacy_retry",!offline,()->{
                states.remove(key); host.cmd("privacyGet","token",token,"key",key); render();
            });
            return;
        }
        line(text(R.string.privacy_rules),true);
        line(text(R.string.privacy_rules_hint),false);
        JSONArray rows=value.optJSONArray("rules");
        if(rows!=null) for(int i=0;i<rows.length();i++) {
            JSONObject rule=rows.optJSONObject(i);
            if(rule!=null) line((i+1)+". "+ruleText(rule),false);
        }
        String current=value.optString("base");
        if(!current.isEmpty()) {
            if(rows!=null && rows.length()==0)line(text(R.string.privacy_nobody),false);
            line(text(R.string.privacy_change),true);
            for(String choice:new String[]{"all","contacts","nobody"}) {
                if(choice.equals(current)) continue;
                addButton(base(choice),"privacy_base_"+choice,!offline && !states.containsKey(key),
                    ()->confirmChange(key,value.optLong("revision"),choice));
            }
        }
        addButton(text(R.string.privacy_retry),"privacy_retry",!offline,()->{
            rules.remove(key); states.remove(key); host.cmd("privacyGet","token",token,"key",key); render();
        });
    }
    private String ruleText(JSONObject rule) {
        String type=rule.optString("@type");
        int id;
        switch(type) {
            case "userPrivacySettingRuleAllowAll": id=R.string.privacy_allow_all; break;
            case "userPrivacySettingRuleRestrictAll": id=R.string.privacy_restrict_all; break;
            case "userPrivacySettingRuleAllowContacts": id=R.string.privacy_allow_contacts; break;
            case "userPrivacySettingRuleRestrictContacts": id=R.string.privacy_restrict_contacts; break;
            case "userPrivacySettingRuleAllowUsers": id=R.string.privacy_allow_users; break;
            case "userPrivacySettingRuleRestrictUsers": id=R.string.privacy_restrict_users; break;
            case "userPrivacySettingRuleAllowChatMembers": id=R.string.privacy_allow_chats; break;
            case "userPrivacySettingRuleRestrictChatMembers": id=R.string.privacy_restrict_chats; break;
            case "userPrivacySettingRuleAllowBots": id=R.string.privacy_allow_bots; break;
            case "userPrivacySettingRuleRestrictBots": id=R.string.privacy_restrict_bots; break;
            case "userPrivacySettingRuleAllowPremiumUsers": id=R.string.privacy_allow_premium; break;
            default: return type.isEmpty()?text(R.string.privacy_custom):type;
        }
        StringBuilder result=new StringBuilder(text(id));
        JSONArray ids=rule.optJSONArray("user_ids");
        if(ids==null) ids=rule.optJSONArray("chat_ids");
        if(ids!=null && ids.length()>0) {
            result.append(" · ");
            for(int i=0;i<ids.length();i++) {
                if(i>0) result.append(", ");
                result.append(ids.optString(i));
            }
        }
        return result.toString();
    }
    private void confirmChange(String key,long revision,String choice) {
        dismissConfirmation();
        confirmation=new AlertDialog.Builder(host).setTitle(text(R.string.privacy_confirm))
            .setMessage(text(label(key))+" · "+base(choice)+"\n"+text(R.string.privacy_change_question))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(d,w)->{
                JSONObject current=rules.get(key);
                if(token!=0 && !offline && current!=null && current.optLong("revision")==revision)
                    host.cmd("privacyChange","token",token,"key",key,"revision",revision,"base",choice,"confirmed",true);
            }).show();
    }
    private void renderBlocked() {
        line(text(R.string.privacy_blocked),true);
        addButton(text(R.string.privacy_back),"privacy_back",true,this::back);
        if(blockBusy || blocked==null) {
            line(text(R.string.privacy_busy),false);
            if(!blockBusy) addButton(text(R.string.privacy_retry),"privacy_retry",!offline,()->loadBlock(0));
            return;
        }
        JSONArray rows=blocked.optJSONArray("rows");
        if(rows==null || rows.length()==0) line(text(R.string.privacy_empty),false);
        if(rows!=null) for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);
            if(row==null) continue;
            String name=row.optString("name","");
            final int index=i;
            String title=name.isEmpty()?text(row.optBoolean("resolved")?R.string.privacy_name_unavailable:R.string.privacy_name_loading):name;
            addButton(title,"privacy_block_"+i,
                !name.isEmpty() && !offline,()->confirmUnblock(index,name));
        }
        int offset=blocked.optInt("offset"), total=blocked.optInt("total");
        addButton(text(R.string.privacy_previous),"privacy_previous",offset>0 && !offline,()->loadBlock(Math.max(0,offset-25)));
        addButton(text(R.string.privacy_next),"privacy_next",offset+25<total && !offline,()->loadBlock(offset+25));
        addButton(text(R.string.privacy_retry),"privacy_retry",!offline,()->loadBlock(offset));
    }
    private void loadBlock(int offset) {
        blockBusy=true; blocked=null; render();
        host.cmd("privacyBlocked","token",token,"offset",offset);
    }
    private void confirmUnblock(int index,String name) {
        if(blocked==null)return;
        long revision=blocked.optLong("revision");
        dismissConfirmation();
        confirmation=new AlertDialog.Builder(host).setTitle(text(R.string.privacy_unblock))
            .setMessage(name+"\n"+text(R.string.privacy_unblock_question))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(android.R.string.ok,(d,w)->{
                if(token!=0 && !offline && blocked!=null && blocked.optLong("revision")==revision)
                    host.cmd("privacyUnblock","token",token,"revision",revision,"index",index,"confirmed",true);
            }).show();
    }
    void event(JSONObject event) {
        if(token==0 || event.optLong("token")!=token)return;
        String key=event.optString("key"), kind=event.optString("kind");
        switch(kind) {
            case "rules":
                for(String k:KEYS) if(k.equals(key)) {
                    if(key.equals(detail)) dismissConfirmation();
                    rules.put(key,event); states.remove(key); offline=false; break;
                }
                break;
            case "busy": states.put(key,kind); break;
            case "error":
                rules.remove(key); states.put(key,kind); notice=text(R.string.privacy_error); break;
            case "changed": notice=text(R.string.privacy_changed); break;
            case "saved": notice=text(R.string.privacy_saved); break;
            case "offline":
                offline=true; rules.clear(); states.clear(); blocked=null; blockBusy=false;
                dismissConfirmation(); break;
            case "blockBusy":
                blockBusy=true; blocked=null; dismissConfirmation(); break;
            case "blocked":
                if(blocked!=null && blocked.optLong("revision")!=event.optLong("revision")) dismissConfirmation();
                blocked=event; blockBusy=false; offline=false; break;
            case "blockChanged": notice=text(R.string.privacy_changed); break;
            case "blockError": blockBusy=false; notice=text(R.string.privacy_error); break;
            case "blockSaved": notice=text(R.string.privacy_block_saved); break;
            default: return;
        }
        render();
    }
}
