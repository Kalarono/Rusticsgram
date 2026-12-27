package io.rustics.gram;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.widget.CheckBox;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.ArrayList;
import java.util.LinkedHashSet;

/** Edits a full TDLib folder so that unexposed settings and explicit chat lists survive. */
final class FolderEditor {
    private static final String[] KEYS = {"include_contacts", "include_non_contacts", "include_bots",
            "include_groups", "include_channels", "exclude_muted", "exclude_read", "exclude_archived"};
    private static final int[] LABELS = {R.string.ui_contacts, R.string.ui_non_contacts, R.string.ui_bots, R.string.ui_groups, R.string.ui_channels,
            R.string.ui_exclude_muted, R.string.ui_exclude_read, R.string.ui_exclude_archived};

    static void show(MainActivity activity, JSONObject event) {
        JSONObject original=event.optJSONObject("folder");
        if(original==null)return;
        final JSONObject folder;
        try { folder=new JSONObject(original.toString()); }
        catch(Exception ignored) { return; }
        folder.remove("@extra");
        int epoch=activity.client.epoch();
        long id=event.optLong("id");
        JSONObject name=folder.optJSONObject("name");
        JSONObject formatted=name==null?null:name.optJSONObject("text");
        String oldName=formatted==null?"":formatted.optString("text");
        LinearLayout form=new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(20*activity.getResources().getDisplayMetrics().density);
        form.setPadding(pad,pad,pad,pad);
        EditText title=new EditText(activity);
        title.setSingleLine(true);
        title.setHint(Texts.get(R.string.ui_folder_name));
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        title.setText(oldName);
        form.addView(title);
        LinkedHashSet<Long> included=ids(folder.optJSONArray("included_chat_ids"));
        LinkedHashSet<Long> excluded=ids(folder.optJSONArray("excluded_chat_ids"));
        LinkedHashSet<Long> pinned=ids(folder.optJSONArray("pinned_chat_ids"));
        Button includeButton=new Button(activity);
        includeButton.setText(Texts.get(R.string.ui_included_chats));
        includeButton.setOnClickListener(v->choose(activity,Texts.get(R.string.ui_included_chats),pinned,included,excluded));
        form.addView(includeButton);
        Button excludeButton=new Button(activity);
        excludeButton.setText(Texts.get(R.string.ui_excluded_chats));
        excludeButton.setEnabled(!folder.optBoolean("is_shareable"));
        excludeButton.setOnClickListener(v->choose(activity,Texts.get(R.string.ui_excluded_chats),pinned,excluded,included));
        form.addView(excludeButton);
        Button pinButton=new Button(activity);
        pinButton.setText(Texts.get(R.string.ui_pinned_chats));
        pinButton.setOnClickListener(v->choosePinned(activity,pinned,included,excluded));
        form.addView(pinButton);
        CheckBox[] checks=new CheckBox[KEYS.length];
        for(int i=0;i<KEYS.length;i++){
            checks[i]=new CheckBox(activity);
            checks[i].setText(Texts.get(LABELS[i]));
            checks[i].setChecked(folder.optBoolean(KEYS[i]));
            checks[i].setEnabled(!folder.optBoolean("is_shareable"));
            form.addView(checks[i]);
        }
        ScrollView scroll=new ScrollView(activity);
        scroll.addView(form);
        AlertDialog.Builder builder=new AlertDialog.Builder(activity)
                .setTitle(id==0?Texts.get(R.string.ui_new_folder):Texts.get(R.string.ui_edit_folder))
                .setView(scroll).setPositiveButton(Texts.get(R.string.ui_save),null)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null);
        if(id>0)builder.setNeutralButton(Texts.get(R.string.ui_delete),null);
        AlertDialog dialog=builder.create();
        dialog.setOnShowListener(unused->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(epoch!=activity.client.epoch()){dialog.dismiss();return;}
                String value=title.getText().toString().trim();
                if(value.isEmpty()){
                    title.setError(Texts.get(R.string.ui_enter_a_name));
                    return;
                }
                if(value.codePointCount(0,value.length())>12 || value.indexOf('\n')>=0 || value.indexOf('\r')>=0){
                    title.setError(Texts.get(R.string.ui_up_to_12_characters_on_one_line));
                    return;
                }
                try {
                    if(!value.equals(oldName)){
                        JSONObject currentName=folder.getJSONObject("name");
                        currentName.put("text",Native.obj("@type","formattedText","text",value,"entities",new org.json.JSONArray()));
                    }
                    for(int i=0;i<KEYS.length;i++)folder.put(KEYS[i],checks[i].isChecked());
                    folder.put("included_chat_ids",new JSONArray(included));
                    folder.put("excluded_chat_ids",new JSONArray(excluded));
                    folder.put("pinned_chat_ids",new JSONArray(pinned));
                } catch(Exception failure) {
                    Toast.makeText(activity,Texts.get(R.string.ui_couldnt_prepare_the_folder),Toast.LENGTH_SHORT).show();
                    return;
                }
                activity.cmd("folderSave","id",id,"folder",folder);
                dialog.dismiss();
            });
            if(id>0)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->
                new AlertDialog.Builder(activity).setTitle(Texts.get(R.string.ui_delete_folder))
                    .setMessage(Texts.get(R.string.ui_chats_will_remain_in_telegram))
                    .setPositiveButton(Texts.get(R.string.ui_delete),(d,w)->{
                        if(epoch==activity.client.epoch())activity.cmd("folderDelete","id",id);
                        dialog.dismiss();
                    })
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null).show());
        });
        dialog.show();
    }
    private static LinkedHashSet<Long> ids(JSONArray array){
        LinkedHashSet<Long> result=new LinkedHashSet<>();
        if(array!=null)for(int i=0;i<array.length();i++)result.add(array.optLong(i));
        return result;
    }
    private static void choose(MainActivity activity,String title,LinkedHashSet<Long> pinned,
                               LinkedHashSet<Long> selected,LinkedHashSet<Long> opposite){
        Recipients.show(activity,title,false,selected,pinned,(id,checked)->{
            if(checked){selected.add(id);opposite.remove(id);}
            else selected.remove(id);
        },null);
    }

    private static void choosePinned(MainActivity activity,LinkedHashSet<Long> pinned,
                                    LinkedHashSet<Long> included,LinkedHashSet<Long> excluded){
        Recipients.show(activity,Texts.get(R.string.ui_pinned_chats),false,pinned,new LinkedHashSet<>(),(id,checked)->{
            if(checked){
                pinned.add(id);
                included.remove(id);
                excluded.remove(id);
            }else if(pinned.remove(id)){
                included.add(id);
            }
        },null);
    }
    private FolderEditor() {}
}
