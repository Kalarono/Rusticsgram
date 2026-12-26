package io.rustics.gram;

import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class CommunityMembers {
    private final Community panel;

    CommunityMembers(Community panel){this.panel=panel;}

    private static String role(JSONObject user){
        switch(user.optString("role")){
            case "chatMemberStatusCreator":return Texts.get(R.string.ui_owner);
            case "chatMemberStatusAdministrator":return Texts.get(R.string.ui_administrator);
            case "chatMemberStatusBanned":return Texts.get(R.string.ui_banned);
            case "chatMemberStatusRestricted":return Texts.get(R.string.ui_restricted);
            default:return Texts.get(R.string.ui_member);
        }
    }

    private static String name(JSONObject user){
        String name=user.optString("name").trim();
        return name.isEmpty()?Texts.get(R.string.ui_user_2)+user.optLong("id"):name;
    }

    private static String identity(JSONObject user){
        return name(user)+" · ID "+user.optLong("id");
    }

    void contacts(JSONObject result){
        panel.page(Texts.get(R.string.ui_add_member));
        EditText query=panel.ui.field(Texts.get(R.string.ui_contact_or_username),InputType.TYPE_CLASS_TEXT,128);
        query.setText(result.optString("query"));
        panel.body.addView(query,FILL,WRAP);
        panel.action(Texts.get(R.string.ui_find),()->panel.send("contacts","query",query.getText().toString().trim()));
        panel.note(Texts.get(R.string.ui_search_telegram_contacts_to_search_all_of));
        JSONArray contacts=result.optJSONArray("items");
        if(contacts==null || contacts.length()==0)panel.note(Texts.get(R.string.ui_no_one_found));
        else{
            if(contacts.length()==50)panel.note(Texts.get(R.string.ui_showing_part_of_the_list_refine_the));
            for(int i=0;i<contacts.length();i++){
                JSONObject user=contacts.optJSONObject(i);
                if(user==null)continue;
                panel.action(identity(user),()->{
                    panel.page(Texts.get(R.string.ui_add_member_2));
                    panel.note(identity(user));
                    panel.body.addView(panel.button(Texts.get(R.string.ui_add),true,
                            ()->panel.send("add","id",user.optLong("id"))),FILL,WRAP);
                    panel.action(Texts.get(R.string.ui_cancel),()->contacts(result));
                    panel.action(Texts.get(R.string.ui_manage_2),panel::home);
                });
            }
        }
        panel.action(Texts.get(R.string.ui_manage_2),panel::home);
    }

    void show(JSONObject result){
        String filter=result.optString("filter");
        panel.page("admins".equals(filter)?Texts.get(R.string.ui_chat_permissions):"banned".equals(filter)?Texts.get(R.string.ui_bans):Texts.get(R.string.ui_members));
        EditText query=panel.ui.field(Texts.get(R.string.ui_name_or_username),InputType.TYPE_CLASS_TEXT,128);
        query.setText(result.optString("query"));
        panel.body.addView(query,FILL,WRAP);
        panel.action(Texts.get(R.string.ui_find),()->panel.send("members","filter",filter,"query",query.getText().toString().trim()));
        int offset=result.optInt("offset");
        int size=result.optInt("pageSize",50);
        if(offset>0 || result.optBoolean("more"))panel.note(Texts.get(R.string.ui_page)+(1+offset/size));
        if(offset>=size)panel.action(Texts.get(R.string.ui_previous_page),()->
                panel.send("members","filter",filter,"query",result.optString("query"),"offset",offset-size));
        JSONArray users=result.optJSONArray("items");
        if(users==null || users.length()==0)panel.note(Texts.get(R.string.ui_no_members_found));
        else{
            if(!result.optBoolean("more") && result.optInt("total")>offset+users.length())
                panel.note(Texts.get(R.string.ui_showing_part_of_the_list_refine_the));
            for(int i=0;i<users.length();i++){
                JSONObject user=users.optJSONObject(i);
                if(user==null)continue;
                String label=name(user)+" · "+role(user)+(user.optBoolean("self")?Texts.get(R.string.ui_you):"");
                panel.action(label,()->member(result,user));
            }
        }
        if(result.optBoolean("more"))panel.action(Texts.get(R.string.ui_next_page),()->
                panel.send("members","filter",filter,"query",result.optString("query"),"offset",offset+size));
        panel.action(Texts.get(R.string.ui_manage_2),panel::home);
    }

    private void member(JSONObject result,JSONObject user){
        panel.page(identity(user));
        panel.note(role(user));
        if(user.optBoolean("promote")){
            boolean admin="chatMemberStatusAdministrator".equals(user.optString("role"));
            if(!admin || !result.optBoolean("basic"))
                panel.action(admin?Texts.get(R.string.ui_edit_permissions):Texts.get(R.string.ui_promote_to_administrator),()->rights(result,user,admin));
            if(admin)panel.action(Texts.get(R.string.ui_dismiss_admin),()->confirm(result,user,"demote",
                    Texts.get(R.string.ui_remove_permissions),Texts.get(R.string.ui_the_member_will_lose_all_admin_permissions),Texts.get(R.string.ui_dismiss_admin)));
        }
        if(user.optBoolean("restrict")){
            if("chatMemberStatusBanned".equals(user.optString("role"))){
                panel.action(Texts.get(R.string.ui_unblock),()->confirm(result,user,"unban",
                        Texts.get(R.string.ui_unban_member),Texts.get(R.string.ui_they_can_join_the_chat_again),Texts.get(R.string.ui_unblock)));
            }else{
                panel.action(Texts.get(R.string.ui_remove_2),()->confirm(result,user,"remove",Texts.get(R.string.ui_remove_member),
                        Texts.get(R.string.ui_the_member_will_leave_the_chat_they),Texts.get(R.string.ui_remove_2)));
                if(!result.optBoolean("basic"))
                    panel.action(Texts.get(R.string.ui_ban),()->confirm(result,user,"ban",Texts.get(R.string.ui_ban_member),
                            Texts.get(R.string.ui_they_will_lose_access_to_the_chat),
                            Texts.get(R.string.ui_confirm_ban)));
            }
        }
        panel.action(Texts.get(R.string.ui_back_to_list),()->show(result));
    }

    private void confirm(JSONObject result,JSONObject user,String change,String heading,String message,String label){
        panel.page(heading);
        panel.note(identity(user));
        panel.note(message);
        panel.body.addView(panel.button(label,true,()->panel.send(change,"id",user.optLong("id"))),FILL,WRAP);
        panel.action(Texts.get(R.string.ui_cancel),()->member(result,user));
    }

    private static String permission(String key){
        switch(key){
            case "can_change_info":return Texts.get(R.string.ui_change_chat_profile);
            case "can_post_messages":return Texts.get(R.string.ui_post_messages);
            case "can_edit_messages":return Texts.get(R.string.ui_edit_messages);
            case "can_delete_messages":return Texts.get(R.string.ui_delete_messages);
            case "can_invite_users":return Texts.get(R.string.ui_invite_members);
            case "can_restrict_members":return Texts.get(R.string.ui_ban_members);
            case "can_pin_messages":return Texts.get(R.string.ui_pin_messages);
            case "can_manage_topics":return Texts.get(R.string.ui_manage_topics);
            case "can_promote_members":return Texts.get(R.string.ui_add_administrators);
            case "can_manage_video_chats":return Texts.get(R.string.ui_manage_video_chats);
            case "can_post_stories":return Texts.get(R.string.ui_post_stories);
            case "can_edit_stories":return Texts.get(R.string.ui_edit_stories);
            case "can_delete_stories":return Texts.get(R.string.ui_delete_stories);
            case "can_manage_direct_messages":return Texts.get(R.string.ui_reply_to_channel_messages);
            case "can_manage_tags":return Texts.get(R.string.ui_change_member_tags);
            case "can_send_welcome_messages":return Texts.get(R.string.ui_welcome_messages);
            case "is_anonymous":return Texts.get(R.string.ui_remain_anonymous);
            default:return "";
        }
    }

    private void rights(JSONObject result,JSONObject user,boolean admin){
        panel.page(Texts.get(R.string.ui_chat_permissions));
        panel.note(identity(user));
        boolean basic=result.optBoolean("basic");
        panel.note(basic?Texts.get(R.string.ui_all_admins_have_the_same_permissions_in):
                Texts.get(R.string.ui_the_administrator_will_have_access_to_the));
        ArrayList<CheckBox> boxes=new ArrayList<>();
        JSONArray allowed=result.optJSONArray("grantable");
        JSONObject previous=user.optJSONObject("rights");
        if(allowed==null)return;
        for(int i=0;i<allowed.length();i++){
            String key=allowed.optString(i);
            String label=permission(key);
            if(label.isEmpty())continue;
            CheckBox box=new CheckBox(panel.host);
            box.setText(label);
            box.setTextSize(16);
            box.setMinHeight(panel.ui.dp(48));
            box.setTextColor(panel.ui.ink);
            box.setTag(key);
            box.setChecked(basic || previous!=null && previous.optBoolean(key));
            box.setEnabled(!basic);
            boxes.add(box);
            panel.body.addView(box,FILL,WRAP);
        }
        panel.action(Texts.get(R.string.ui_continue),()->{
            JSONArray selected=new JSONArray();
            StringBuilder summary=new StringBuilder();
            for(CheckBox box:boxes){
                if(!box.isChecked())continue;
                selected.put(box.getTag());
                summary.append("• ").append(box.getText()).append('\n');
            }
            if(selected.length()==0)selected.put("can_manage_chat");
            panel.page(admin?Texts.get(R.string.ui_save_permissions):Texts.get(R.string.ui_grant_permissions));
            panel.note(identity(user));
            if(!basic)panel.note(Texts.get(R.string.ui_administrators_can_view_the_action_log_and));
            if(summary.length()>0)panel.note(summary.toString().trim());
            panel.body.addView(panel.button(admin?Texts.get(R.string.ui_save):Texts.get(R.string.ui_promote),true,
                    ()->panel.send("promote","id",user.optLong("id"),"rights",selected)),FILL,WRAP);
            panel.action(Texts.get(R.string.ui_cancel),()->member(result,user));
        });
        panel.action(Texts.get(R.string.ui_cancel),()->member(result,user));
    }
}
