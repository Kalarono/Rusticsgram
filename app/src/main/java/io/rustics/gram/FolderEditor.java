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
    private static final String[] LABELS = {"Контакты", "Не контакты", "Боты", "Группы", "Каналы",
            "Исключить без звука", "Исключить прочитанные", "Исключить архивные"};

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
        title.setHint("Название папки");
        title.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        title.setText(oldName);
        form.addView(title);
        LinkedHashSet<Long> included=ids(folder.optJSONArray("included_chat_ids"));
        LinkedHashSet<Long> excluded=ids(folder.optJSONArray("excluded_chat_ids"));
        LinkedHashSet<Long> pinned=ids(folder.optJSONArray("pinned_chat_ids"));
        JSONArray chats=event.optJSONArray("chats");
        Button includeButton=new Button(activity);
        includeButton.setText("Включённые чаты");
        includeButton.setOnClickListener(v->choose(activity,"Включённые чаты",chats,pinned,included,excluded));
        form.addView(includeButton);
        Button excludeButton=new Button(activity);
        excludeButton.setText("Исключённые чаты");
        excludeButton.setEnabled(!folder.optBoolean("is_shareable"));
        excludeButton.setOnClickListener(v->choose(activity,"Исключённые чаты",chats,pinned,excluded,included));
        form.addView(excludeButton);
        Button pinButton=new Button(activity);
        pinButton.setText("Закреплённые чаты");
        pinButton.setOnClickListener(v->choosePinned(activity,chats,pinned,included,excluded));
        form.addView(pinButton);
        CheckBox[] checks=new CheckBox[KEYS.length];
        for(int i=0;i<KEYS.length;i++){
            checks[i]=new CheckBox(activity);
            checks[i].setText(LABELS[i]);
            checks[i].setChecked(folder.optBoolean(KEYS[i]));
            checks[i].setEnabled(!folder.optBoolean("is_shareable"));
            form.addView(checks[i]);
        }
        ScrollView scroll=new ScrollView(activity);
        scroll.addView(form);
        AlertDialog.Builder builder=new AlertDialog.Builder(activity)
                .setTitle(id==0?"Новая папка":"Изменить папку")
                .setView(scroll).setPositiveButton("Сохранить",null)
                .setNegativeButton("Отмена",null);
        if(id>0)builder.setNeutralButton("Удалить",null);
        AlertDialog dialog=builder.create();
        dialog.setOnShowListener(unused->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(epoch!=activity.client.epoch()){dialog.dismiss();return;}
                String value=title.getText().toString().trim();
                if(value.isEmpty()){
                    title.setError("Введите название");
                    return;
                }
                if(value.codePointCount(0,value.length())>12 || value.indexOf('\n')>=0 || value.indexOf('\r')>=0){
                    title.setError("До 12 символов в одну строку");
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
                    Toast.makeText(activity,"Не удалось подготовить папку",Toast.LENGTH_SHORT).show();
                    return;
                }
                activity.cmd("folderSave","id",id,"folder",folder);
                dialog.dismiss();
            });
            if(id>0)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->
                new AlertDialog.Builder(activity).setTitle("Удалить папку?")
                    .setMessage("Чаты останутся в Telegram.")
                    .setPositiveButton("Удалить",(d,w)->{
                        if(epoch==activity.client.epoch())activity.cmd("folderDelete","id",id);
                        dialog.dismiss();
                    })
                    .setNegativeButton("Отмена",null).show());
        });
        dialog.show();
    }
    private static LinkedHashSet<Long> ids(JSONArray array){
        LinkedHashSet<Long> result=new LinkedHashSet<>();
        if(array!=null)for(int i=0;i<array.length();i++)result.add(array.optLong(i));
        return result;
    }
    private static void choose(MainActivity activity,String title,JSONArray chats,LinkedHashSet<Long> pinned,
                               LinkedHashSet<Long> selected,LinkedHashSet<Long> opposite){
        chooseChats(activity,title,chats,pinned,selected,(id,checked)->{
            if(checked){selected.add(id);opposite.remove(id);}
            else selected.remove(id);
        });
    }

    private static void choosePinned(MainActivity activity,JSONArray chats,LinkedHashSet<Long> pinned,
                                    LinkedHashSet<Long> included,LinkedHashSet<Long> excluded){
        chooseChats(activity,"Закреплённые чаты",chats,new LinkedHashSet<>(),pinned,(id,checked)->{
            if(checked){
                pinned.add(id);
                included.remove(id);
                excluded.remove(id);
            }else if(pinned.remove(id)){
                included.add(id);
            }
        });
    }

    private interface CheckedChat {
        void set(long id, boolean checked);
    }

    private static void chooseChats(MainActivity activity,String title,JSONArray chats,LinkedHashSet<Long> hidden,
                                    LinkedHashSet<Long> selected,CheckedChat change){
        ArrayList<Long> ids=new ArrayList<>();
        ArrayList<String> labels=new ArrayList<>();
        if(chats!=null)for(int i=0;i<chats.length();i++){
            JSONObject chat=chats.optJSONObject(i);
            if(chat==null)continue;
            long id=chat.optLong("id");
            if(id==0 || hidden.contains(id))continue;
            ids.add(id);labels.add(chat.optString("title","Чат"));
        }
        if(ids.isEmpty()){
            Toast.makeText(activity,"Нет загруженных чатов для выбора",Toast.LENGTH_SHORT).show();
            return;
        }
        boolean[] checked=new boolean[ids.size()];
        for(int i=0;i<ids.size();i++)checked[i]=selected.contains(ids.get(i));
        new AlertDialog.Builder(activity).setTitle(title)
            .setMultiChoiceItems(labels.toArray(new String[0]),checked,(d,which,value)->checked[which]=value)
            .setPositiveButton("Готово",(d,w)->{
                for(int i=0;i<ids.size();i++)change.set(ids.get(i),checked[i]);
            }).setNegativeButton("Отмена",null).show();
    }
    private FolderEditor() {}
}
