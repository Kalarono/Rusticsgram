package io.rustics.gram;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.PersistableBundle;
import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class CommunityInvites {
    private final Community community;
    private JSONObject selected;
    private String selectedLabel;
    private int selectedNumber;
    private JSONObject join;
    private Boolean decision;
    private long page;

    CommunityInvites(Community community){this.community=community;}

    private String safeName(JSONObject link){
        String name=link.optString("name","").trim();
        String lower=name.toLowerCase(Locale.ROOT);
        if(lower.contains("://") || lower.contains("t.me/") || lower.contains("telegram.me/"))return "";
        return name;
    }

    private String label(JSONObject link){
        if(link.optBoolean("primary"))return Texts.get(R.string.ui_main_link);
        String name=safeName(link);
        if(name.isEmpty())return Texts.get(R.string.ui_unnamed_link);
        return name;
    }

    private void links(JSONObject event){
        selected=null;
        page=event.optLong("page");
        community.page(Texts.get(R.string.ui_invites));
        community.action(Texts.get(R.string.ui_create_link),()->form(null));
        community.action(Texts.get(R.string.ui_join_requests),()->community.send("requests"));
        JSONArray items=event.optJSONArray("items");
        Map<String,Integer> counts=new HashMap<>();
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject link=items.optJSONObject(i);
            if(link!=null){String title=label(link);Integer count=counts.get(title);counts.put(title,count==null?1:count+1);}
        }
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject link=items.optJSONObject(i);
            int number=i+1;
            String title=link==null?"":label(link);
            Integer count=counts.get(title);
            String display=count!=null && count>1?title+" · №"+number:title;
            if(link!=null)community.action(display,()->{
                selectedLabel=display;
                selectedNumber=number;
                detail(link);
            });
        }
        if(event.optBoolean("more") && items!=null && items.length()>0){
            long last=items.optJSONObject(items.length()-1).optLong("id");
            community.action(Texts.get(R.string.ui_more_links),()->community.send("inviteNext","id",last));
        }
        community.action(Texts.get(R.string.ui_refresh_links),()->community.send("links"));
        community.action(Texts.get(R.string.ui_manage_2),community::home);
    }

    private void form(JSONObject link){
        community.page(link==null?Texts.get(R.string.ui_new_link):Texts.get(R.string.ui_edit_link));
        EditText name=community.ui.field(Texts.get(R.string.ui_link_name),InputType.TYPE_CLASS_TEXT,32);
        EditText limit=community.ui.field(Texts.get(R.string.ui_member_limit),InputType.TYPE_CLASS_NUMBER,5);
        name.setText(link==null?"":safeName(link));
        limit.setText(link==null?"0":String.valueOf(link.optInt("limit")));
        community.body.addView(name,FILL,WRAP);
        community.note(Texts.get(R.string.ui_member_limit_0_for_unlimited));
        community.body.addView(limit,FILL,WRAP);
        community.note(Texts.get(R.string.ui_expiration));
        RadioGroup expiry=new RadioGroup(community.host);
        int[] seconds=link==null?new int[]{0,86400,604800,2592000}:new int[]{-1,0,86400,604800,2592000};
        String[] labels=link==null?new String[]{Texts.get(R.string.ui_no_expiration),Texts.get(R.string.ui_1_day),Texts.get(R.string.ui_1_week),Texts.get(R.string.ui_1_month)}:
            new String[]{Texts.get(R.string.ui_keep_current_expiration),Texts.get(R.string.ui_no_expiration),Texts.get(R.string.ui_1_day),Texts.get(R.string.ui_1_week),Texts.get(R.string.ui_1_month)};
        for(int i=0;i<labels.length;i++){
            RadioButton radio=community.option(expiry,labels[i]);
            radio.setTag(seconds[i]);
            if(i==(link==null?2:0))radio.setChecked(true);
        }
        community.body.addView(expiry,FILL,WRAP);
        CheckBox approval=new CheckBox(community.host);
        approval.setText(Texts.get(R.string.ui_require_approval_to_join));
        approval.setTextColor(community.ui.ink);
        approval.setMinHeight(community.ui.dp(48));
        community.body.addView(approval,FILL,WRAP);
        approval.setOnCheckedChangeListener((button,checked)->limit.setEnabled(!checked));
        if(link!=null)approval.setChecked(link.optBoolean("approval"));
        community.body.addView(community.button(link==null?Texts.get(R.string.ui_create):Texts.get(R.string.ui_save),true,()->{
            int amount=0;
            if(!approval.isChecked()){
                try{amount=Integer.parseInt(limit.getText().toString().trim());}
                catch(NumberFormatException e){limit.setError(Texts.get(R.string.ui_enter_a_number_from_0_to_99999));return;}
            }
            if(amount<0 || amount>99999){limit.setError(Texts.get(R.string.ui_enter_a_number_from_0_to_99999));return;}
            int duration=(Integer)expiry.findViewById(expiry.getCheckedRadioButtonId()).getTag();
            if(link==null)community.send("inviteCreate","page",page,"name",name.getText().toString().trim(),
                "seconds",duration,"limit",approval.isChecked()?0:amount,"approval",approval.isChecked());
            else community.send("inviteEdit","id",link.optLong("id"),"name",name.getText().toString().trim(),
                "seconds",duration,"limit",approval.isChecked()?0:amount,"approval",approval.isChecked());
        }),FILL,WRAP);
        community.action(Texts.get(R.string.ui_cancel),()->{if(link==null)community.send("links");else detail(link);});
    }

    private void detail(JSONObject link){
        selected=link;
        community.page(selectedLabel);
        status(link);
        community.action(Texts.get(R.string.ui_copy),()->community.send("inviteCopy","id",link.optLong("id")));
        if(link.optBoolean("editable"))community.action(Texts.get(R.string.ui_edit),()->form(link));
        if(link.optBoolean("revocable"))community.action(Texts.get(R.string.ui_revoke),()->community.send("inviteRevoke","id",link.optLong("id")));
        community.action(Texts.get(R.string.ui_back_to_list),()->community.send("links"));
    }

    private void status(JSONObject link){
        community.note(Texts.get(R.string.ui_invite)+selectedNumber);
        long date=link.optLong("date"),expires=link.optLong("expires");
        if(date>0 && date<=Integer.MAX_VALUE)
            community.note(Texts.get(R.string.ui_created)+DateFormat.getDateTimeInstance(DateFormat.DEFAULT,DateFormat.DEFAULT,Texts.locale()).format(new Date(date*1000)));
        community.note(Texts.get(R.string.ui_joined)+link.optInt("count"));
        community.note(link.optInt("limit")>0?Texts.get(R.string.ui_limit)+link.optInt("limit"):Texts.get(R.string.ui_unlimited));
        community.note(expires>0 && expires<=Integer.MAX_VALUE?
            Texts.get(R.string.ui_expires)+DateFormat.getDateTimeInstance(DateFormat.DEFAULT,DateFormat.DEFAULT,Texts.locale()).format(new Date(expires*1000)):Texts.get(R.string.ui_no_expiration));
        if(link.optBoolean("approval"))community.note(Texts.get(R.string.ui_approval_required));
        if(link.optBoolean("special"))community.note(Texts.get(R.string.ui_paid_link));
    }

    private void confirmRevoke(JSONObject event){
        if(selected==null || selected.optLong("id")!=event.optLong("id") || event.optLong("ticket")<=0)return;
        JSONObject link=selected;
        long id=link.optLong("id"),ticket=event.optLong("ticket");
        community.page(Texts.get(R.string.ui_revoke_invite));
        community.note(selectedLabel);
        status(link);
        community.note(link.optBoolean("primary")?
            Texts.get(R.string.ui_the_main_link_will_stop_working_telegram):
            Texts.get(R.string.ui_this_link_will_stop_working));
        community.action(Texts.get(R.string.ui_confirm_revocation),()->community.send("inviteConfirmRevoke","id",id,"ticket",ticket));
        community.action(Texts.get(R.string.ui_cancel),()->detail(link));
    }

    private String joinLabel(JSONObject request){
        String name=request.optString("name","").trim();
        String lower=name.toLowerCase(Locale.ROOT);
        if(name.isEmpty() || lower.contains("://") || lower.contains("t.me/") || lower.contains("telegram.me/"))
            name=Texts.get(R.string.ui_user);
        return name+" · "+request.optLong("user");
    }

    private void requests(JSONObject event){
        selected=null;
        join=null;
        decision=null;
        community.page(Texts.get(R.string.ui_join_requests));
        JSONArray items=event.optJSONArray("items");
        if(items==null || items.length()==0)community.note(Texts.get(R.string.ui_no_new_requests));
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject request=items.optJSONObject(i);
            if(request!=null)community.action(joinLabel(request),()->requestDetail(request));
        }
        if(event.optBoolean("more") && items!=null && items.length()>0){
            long last=items.optJSONObject(items.length()-1).optLong("id");
            community.action(Texts.get(R.string.ui_more_requests),()->community.send("inviteRequestsNext","id",last));
        }
        community.action(Texts.get(R.string.ui_refresh_requests),()->community.send("requests"));
        community.action(Texts.get(R.string.ui_back_to_links),()->community.send("links"));
    }

    private void requestDetail(JSONObject request){
        join=request;
        decision=null;
        community.page(Texts.get(R.string.ui_join_request));
        community.note(joinLabel(request));
        long date=request.optLong("date");
        if(date>0 && date<=Integer.MAX_VALUE)
            community.note(DateFormat.getDateTimeInstance(DateFormat.DEFAULT,DateFormat.DEFAULT,Texts.locale()).format(new Date(date*1000)));
        String bio=request.optString("bio","").trim();
        String lower=bio.toLowerCase(Locale.ROOT);
        if(!bio.isEmpty() && !lower.contains("://") && !lower.contains("t.me/") && !lower.contains("telegram.me/"))
            community.note(bio);
        community.action(Texts.get(R.string.ui_approve),()->{decision=true;community.send("inviteApprove","id",request.optLong("id"));});
        community.action(Texts.get(R.string.ui_decline),()->{decision=false;community.send("inviteDecline","id",request.optLong("id"));});
        community.action(Texts.get(R.string.ui_back_to_requests),()->community.send("requests"));
    }

    private void confirmRequest(JSONObject event){
        if(join==null || decision==null || join.optLong("id")!=event.optLong("id") ||
            decision.booleanValue()!=event.optBoolean("approve") || event.optLong("ticket")<=0)return;
        JSONObject request=join;
        boolean approve=decision;
        long id=request.optLong("id"),ticket=event.optLong("ticket");
        community.page(approve?Texts.get(R.string.ui_approve_request):Texts.get(R.string.ui_decline_request));
        community.note(joinLabel(request));
        community.action(approve?Texts.get(R.string.ui_confirm_approval):Texts.get(R.string.ui_confirm_decline),()->
            community.send("inviteConfirmRequest","id",id,"ticket",ticket,"approve",approve));
        community.action(Texts.get(R.string.ui_cancel),()->requestDetail(request));
    }

    private void copy(JSONObject event){
        if(selected==null || selected.optLong("id")!=event.optLong("id"))return;
        String url=event.optString("url","");
        if(!url.matches("https://(t\\.me/\\+|t\\.me/joinchat/|telegram\\.me/joinchat/)[A-Za-z0-9_-]{1,128}")){
            community.note(Texts.get(R.string.ui_couldnt_copy_link));
            return;
        }
        ClipboardManager clipboard=community.host.getSystemService(ClipboardManager.class);
        if(clipboard==null){community.note(Texts.get(R.string.ui_clipboard_unavailable));return;}
        ClipData clip=ClipData.newPlainText(Texts.get(R.string.ui_invite_2),url);
        if(Build.VERSION.SDK_INT>=24){
            PersistableBundle extras=new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE",true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
        community.note(Texts.get(R.string.ui_link_copied));
    }

    void event(JSONObject event){
        switch(event.optString("kind")){
            case "links":links(event);break;
            case "inviteCopy":copy(event);break;
            case "inviteCreated":community.send("links");break;
            case "inviteEdited":community.send("links");break;
            case "inviteRevokeConfirm":confirmRevoke(event);break;
            case "inviteRevoked":community.send("links");break;
            case "requests":requests(event);break;
            case "inviteRequestConfirm":confirmRequest(event);break;
            case "inviteRequestDone":community.send("requests");break;
        }
    }
}
