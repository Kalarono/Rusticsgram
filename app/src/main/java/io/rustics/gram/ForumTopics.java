package io.rustics.gram;
import android.app.AlertDialog;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

final class ForumTopics {
    final long chat;
    private final MainActivity host;
    private final Ui ui;
    private final TextView title, status, next, create, restoreGeneral, refresh;
    private final ListView list;
    private final BaseAdapter adapter;
    private JSONArray items = new JSONArray();
    private JSONArray icons = new JSONArray();
    private long generation, window;
    private boolean retry;
    private boolean online, canCreate, busy, generalHidden;
    private AlertDialog dialog;
    private IconPicker editorPicker;
    private String dialogAction;
    private long dialogTopic, dialogGeneration;

    ForumTopics(MainActivity host, LinearLayout page, long chat){
        this.host=host;
        this.chat=chat;
        ui=host.ui;
        LinearLayout header=ui.row();
        header.addView(ui.icon(R.drawable.ic_back,Texts.get(R.string.ui_back),host::back));
        title=ui.text("",18,ui.ink,true);
        title.setMinimumHeight(ui.dp(48));
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        title.setOnClickListener(v->{
            if(host.showsForum(this))host.profile(Native.obj("id",chat,"title",title.getText().toString()));
        });
        boolean compact=host.getResources().getConfiguration().screenWidthDp<=400 ||
                host.getResources().getConfiguration().fontScale>=1.3f;
        if(compact){
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
        }else ui.line(title);
        ui.flex(header,title);
        refresh=ui.button(Texts.get(R.string.ui_refresh),false,()->request(true));
        if(!compact)header.addView(refresh);
        page.addView(header);
        if(compact){
            LinearLayout.LayoutParams action=new LinearLayout.LayoutParams(Ui.WRAP,Ui.WRAP);
            action.gravity=Gravity.END;
            page.addView(refresh,action);
        }
        create=ui.button(Texts.get(R.string.ui_new_topic),true,()->editName("create",0,""));
        page.addView(create);
        restoreGeneral=ui.button(Texts.get(R.string.ui_show_general_topic),false,()->sendAction("hide",1,generation,false));
        page.addView(restoreGeneral);
        status=ui.text("",15,ui.muted,false);
        ui.pad(status,16,12);
        page.addView(status);
        list=new ListView(host);
        next=ui.button(Texts.get(R.string.ui_more_topics),false,()->request(retry));
        list.addFooterView(next,null,false);
        adapter=new BaseAdapter(){
            @Override public int getCount(){return items.length();}
            @Override public JSONObject getItem(int position){return items.optJSONObject(position);}
            @Override public long getItemId(int position){return getItem(position).optLong("id");}
            @Override public boolean hasStableIds(){return true;}
            @Override public View getView(int position,View convert,ViewGroup parent){
                TopicRow holder=convert!=null && convert.getTag() instanceof TopicRow
                        ? (TopicRow)convert.getTag() : new TopicRow();
                TextView row=holder.label;
                JSONObject topic=getItem(position);
                holder.id=topic.optLong("id");
                boolean actions=topic.optBoolean("canEdit") || topic.optBoolean("canClose")
                        || topic.optBoolean("canPin") || topic.optBoolean("canHide") || topic.optBoolean("canDelete");
                holder.menu.setVisibility(actions?View.VISIBLE:View.GONE);
                holder.menu.setEnabled(online && !busy);
                String label=topic.optString("title");
                if(topic.optBoolean("pinned"))label="📌 "+label;
                if(topic.optBoolean("closed"))label+=Texts.get(R.string.ui_closed);
                int unread=topic.optInt("unread");
                if(unread>0)label+=" · "+unread;
                String icon=topic.optString("icon");
                if(icon.isEmpty() || icon.equals("0"))row.setText(label);
                else {
                    SpannableString withIcon=new SpannableString("● "+label);
                    withIcon.setSpan(new RichText.EmojiImage(row,icon),0,1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    row.setText(withIcon);
                }
                return holder.view;
            }
        };
        list.setAdapter(adapter);
        // The overflow button does not take focus away from the list row.
        list.setOnKeyListener((view,code,event)->{
            boolean menu=code==KeyEvent.KEYCODE_MENU && event.hasNoModifiers();
            boolean shortcut=code==KeyEvent.KEYCODE_F10 && event.hasModifiers(KeyEvent.META_SHIFT_ON);
            if(!menu && !shortcut)return false;
            long id=list.getSelectedItemId();
            if(!allowed("menu",id,generation))return false;
            if(event.getAction()==KeyEvent.ACTION_DOWN && event.getRepeatCount()==0)topicMenu(id);
            return true;
        });
        list.setOnItemClickListener((parent,row,position,id)->{
            if(position<items.length() && host.showsForum(this)){
                host.cmd("forumOpen","chat",chat,"generation",generation,"id",id,
                        "openUnread",AppSettings.openUnread(host));
            }
        });
        ui.flex(page,list);
        header.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            @Override public void onViewAttachedToWindow(View view){}
            @Override public void onViewDetachedFromWindow(View view){closeDialog();}
        });
    }

    private final class TopicRow {
        final LinearLayout view=ui.row();
        final TextView label=ui.text("",16,ui.ink,true);
        final View menu;
        long id;
        TopicRow(){
            ui.pad(label,16,14);
            label.setMinHeight(ui.dp(54));
            ui.flex(view,label);
            menu=ui.icon(R.drawable.ic_more,Texts.get(R.string.ui_manage_topic),()->topicMenu(id));
            menu.setFocusable(false);
            view.addView(menu);
            view.setTag(this);
        }
    }

    private JSONObject topic(long id){
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item!=null && item.optLong("id")==id)return item;
        }
        return null;
    }

    private void closeDialog(){
        if(dialog!=null){dialog.dismiss();dialog=null;}
        editorPicker=null;
    }

    private boolean allowed(String action,long id,long scope){
        if(!host.showsForum(this) || generation!=scope || !online || busy)return false;
        if(action.equals("create"))return canCreate;
        if(action.equals("hide") && id==1 && generalHidden)return true;
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item!=null && item.optLong("id")==id){
                switch(action){
                    case "edit":return item.optBoolean("canEdit");
                    case "close":return item.optBoolean("canClose");
                    case "pin":return item.optBoolean("canPin");
                    case "hide":return item.optBoolean("canHide");
                    case "delete":return item.optBoolean("canDelete");
                    case "menu":return item.optBoolean("canEdit") || item.optBoolean("canClose")
                            || item.optBoolean("canPin") || item.optBoolean("canHide") || item.optBoolean("canDelete");
                }
            }
        }
        return false;
    }

    private void topicMenu(long id){
        long scope=generation;
        if(!allowed("menu",id,scope))return;
        JSONObject item=topic(id);
        if(item==null)return;
        ArrayList<String> labels=new ArrayList<>(), actions=new ArrayList<>();
        if(item.optBoolean("canEdit")){labels.add(Texts.get(R.string.ui_edit_2));actions.add("edit");}
        if(item.optBoolean("canClose")){
            labels.add(item.optBoolean("closed")?Texts.get(R.string.ui_open_topic):Texts.get(R.string.ui_close_topic));actions.add("close");
        }
        if(item.optBoolean("canPin")){
            labels.add(item.optBoolean("pinned")?Texts.get(R.string.ui_unpin):Texts.get(R.string.ui_pin));actions.add("pin");
        }
        if(item.optBoolean("canHide")){
            labels.add(Texts.get(R.string.ui_hide_general_topic));actions.add("hide");
        }
        if(item.optBoolean("canDelete")){labels.add(Texts.get(R.string.ui_delete_topic));actions.add("delete");}
        AlertDialog menu=new AlertDialog.Builder(host).setTitle(item.optString("title"))
                .setItems(labels.toArray(new String[0]),(d,index)->{
                    String action=actions.get(index);
                    if(!allowed(action,id,scope))return;
                    if(action.equals("edit")){editName(action,id,item.optString("title"));return;}
                    boolean value=action.equals("close")?!item.optBoolean("closed")
                            :action.equals("pin")?!item.optBoolean("pinned"):true;
                    if(action.equals("delete") || action.equals("hide") || (action.equals("close") && value)){
                        confirmAction(action,id,scope,value);
                    }else sendAction(action,id,scope,value);
                }).create();
        showDialog(menu,"menu",id,scope);
    }

    private void sendAction(String action,long id,long scope,boolean value){
        if(allowed(action,id,scope))
            host.cmd("forumManage","chat",chat,"generation",scope,"action",action,"id",id,
                    "value",value,"confirmed",true);
    }

    private void confirmAction(String action,long id,long scope,boolean value){
        String label=action.equals("delete")?Texts.get(R.string.ui_delete_the_topic_and_all_its_messages)
                :action.equals("hide")?Texts.get(R.string.ui_hide_and_close_general_topic):Texts.get(R.string.ui_close_topic_2);
        AlertDialog prompt=new AlertDialog.Builder(host).setMessage(label)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_confirm),(d,w)->sendAction(action,id,scope,value)).create();
        showDialog(prompt,action,id,scope);
        ui.fitActions(prompt);
    }

    void result(JSONObject event){
        if(!host.showsForum(this) || event.optLong("chat")!=chat
                || event.optLong("generation")!=generation)return;
        switch(event.optString("kind")){
            case "done":host.notice(Texts.get(R.string.ui_changes_applied));break;
            case "error":host.notice(Texts.get(R.string.ui_couldnt_change_topic_refresh_the_list_and));break;
            case "unknown":host.notice(Texts.get(R.string.ui_operation_result_unknown_refresh_the_topic_list));break;
        }
    }

    private void showDialog(AlertDialog prompt,String action,long id,long scope){
        closeDialog();
        dialog=prompt;
        dialogAction=action;
        dialogTopic=id;
        dialogGeneration=scope;
        prompt.setOnDismissListener(ignored->{if(dialog==prompt){dialog=null;editorPicker=null;}});
        prompt.show();
    }

    private static final class IconOption {
        final String label, id;
        final int color;
        final boolean edit;
        IconOption(String label,String id,int color,boolean edit){
            this.label=label;this.id=id;this.color=color;this.edit=edit;
        }
        boolean same(IconOption other){
            return other!=null && id.equals(other.id) && color==other.color && edit==other.edit;
        }
    }

    private final class IconPicker {
        final Spinner view=new Spinner(host);
        final ArrayList<IconOption> options=new ArrayList<>();
        final boolean create;
        String source="";
        IconPicker(boolean create){
            this.create=create;
            view.setContentDescription(Texts.get(R.string.ui_topic_icon));
            view.setMinimumHeight(ui.dp(48));
            update(icons);
        }
        IconOption selected(){
            int position=view.getSelectedItemPosition();
            return options.get(position>=0 && position<options.size()?position:0);
        }
        void update(JSONArray values){
            String next=values.toString();
            if(next.equals(source) && !options.isEmpty())return;
            IconOption previous=options.isEmpty()?null:selected();
            source=next;
            options.clear();
            if(create){
                String[] names={Texts.get(R.string.ui_blue),Texts.get(R.string.ui_yellow),Texts.get(R.string.ui_purple),Texts.get(R.string.ui_green),Texts.get(R.string.ui_pink),Texts.get(R.string.ui_red)};
                int[] colors={0x6FB9F0,0xFFD67E,0xCB86DB,0x8EEE98,0xFF93B2,0xFB6F5F};
                for(int i=0;i<names.length;i++)options.add(new IconOption(names[i],"0",colors[i],false));
            }else{
                options.add(new IconOption(Texts.get(R.string.ui_keep_current_icon),"0",0,false));
                options.add(new IconOption(Texts.get(R.string.ui_remove_icon),"0",0,true));
            }
            for(int i=0;i<values.length();i++){
                JSONObject icon=values.optJSONObject(i);
                if(icon==null || icon.optString("id").isEmpty())continue;
                String emoji=icon.optString("emoji");
                String label=(emoji.isEmpty()?Texts.get(R.string.ui_icon):emoji)+" · "+(i+1);
                options.add(new IconOption(label,icon.optString("id"),0x6FB9F0,!create));
            }
            ArrayList<String> labels=new ArrayList<>();
            int selection=0;
            for(int i=0;i<options.size();i++){
                IconOption option=options.get(i);
                labels.add(option.label);
                if(option.same(previous))selection=i;
            }
            ArrayAdapter<String> adapter=new ArrayAdapter<>(host,android.R.layout.simple_spinner_item,labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            view.setAdapter(adapter);
            view.setSelection(selection);
        }
    }

    private void editName(String action,long id,String initial){
        long scope=generation;
        if(!allowed(action,id,scope))return;
        EditText name=new EditText(host);
        name.setSingleLine(true);
        name.setHint(Texts.get(R.string.ui_topic_name));
        name.setText(initial);
        name.setSelection(name.length());
        boolean creating=action.equals("create");
        IconPicker picker=creating || id!=1 ? new IconPicker(creating) : null;
        LinearLayout form=ui.col();
        ui.pad(form,20,8);
        form.addView(name);
        if(picker!=null)form.addView(picker.view);
        AlertDialog prompt=new AlertDialog.Builder(host)
                .setTitle(action.equals("create")?Texts.get(R.string.ui_new_topic):Texts.get(R.string.ui_edit_topic))
                .setView(form).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(action.equals("create")?Texts.get(R.string.ui_create):Texts.get(R.string.ui_save),null).create();
        showDialog(prompt,action,id,scope);
        editorPicker=picker;
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=name.getText().toString().trim();
            IconOption selected=picker==null?null:picker.selected();
            boolean editIcon=selected!=null && selected.edit;
            if((value.isEmpty() && !editIcon) || value.length()>128){
                name.setError(Texts.get(R.string.ui_enter_1_to_128_characters));
                return;
            }
            if(allowed(action,id,scope))
                host.cmd("forumManage","chat",chat,"generation",scope,"action",action,"id",id,"title",value,
                        "editIcon",editIcon,"icon",selected==null?"0":selected.id,
                        "color",selected==null?0x6FB9F0:selected.color);
            prompt.dismiss();
        });
        ui.fitActions(prompt);
    }

    private void request(boolean refresh){
        if(host.showsForum(this))host.cmd("forumPage","chat",chat,"generation",generation,"refresh",refresh);
    }

    void render(JSONObject event){
        if(event.optLong("generation")<generation)return;
        generation=event.optLong("generation");
        online=event.optBoolean("online");
        canCreate=event.optBoolean("canCreate");
        busy=event.optBoolean("busy");
        generalHidden=event.optBoolean("generalHidden");
        title.setText(event.optString("title"));
        title.setContentDescription(Texts.get(R.string.ui_open_profile)+title.getText());
        items=event.optJSONArray("items");
        if(items==null)items=new JSONArray();
        icons=event.optJSONArray("icons");
        if(icons==null)icons=new JSONArray();
        if(dialog!=null && !allowed(dialogAction,dialogTopic,dialogGeneration))closeDialog();
        if(editorPicker!=null)editorPicker.update(icons);
        create.setVisibility(canCreate && online?View.VISIBLE:View.GONE);
        create.setEnabled(!busy);
        restoreGeneral.setVisibility(online && generalHidden?View.VISIBLE:View.GONE);
        restoreGeneral.setEnabled(!busy);
        retry=event.optBoolean("failed");
        boolean loading=event.optBoolean("loading");
        long previous=window;
        window=event.optLong("window");
        refresh.setText(window==0?Texts.get(R.string.ui_refresh):Texts.get(R.string.ui_go_to_beginning));
        refresh.setEnabled(!loading);
        status.setVisibility(items.length()==0||retry?View.VISIBLE:View.GONE);
        status.setText(retry?Texts.get(R.string.ui_couldnt_load_topics):loading?Texts.get(R.string.ui_loading_topics):Texts.get(R.string.ui_no_topics_yet));
        next.setText(retry?Texts.get(R.string.ui_retry):Texts.get(R.string.ui_more_topics));
        next.setVisibility(retry||event.optBoolean("more")?View.VISIBLE:View.GONE);
        next.setEnabled(!loading);
        adapter.notifyDataSetChanged();
        if(window!=previous)list.setSelection(0);
    }
}
