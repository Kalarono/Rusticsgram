package io.rustics.gram;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashSet;

/** A compact, independently searched chooser shared by forwarding and folder editing. */
final class Recipients {
    interface Change { void set(long id, boolean checked); }
    interface Pick { void pick(JSONObject chat); }
    private static long nextSession;
    private final android.os.Handler handler=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable delayedSearch=this::request;
    private final MainActivity host;
    private final int epoch;
    private final long session;
    private final boolean forward;
    private final LinkedHashSet<Long> selected, original, hidden;
    private final ArrayList<JSONObject> rows = new ArrayList<>();
    private final ArrayList<String> labels = new ArrayList<>();
    private final ArrayAdapter<String> adapter;
    private final EditText search;
    private final TextView status;
    private final AlertDialog dialog;
    private long serial;
    private boolean picked;
    private Runnable dismissed;

    static Recipients show(MainActivity host, String title, boolean forward, LinkedHashSet<Long> selected,
                     LinkedHashSet<Long> hidden, Change change, Pick pick) {
        if(host.recipients!=null) host.recipients.dismiss();
        Recipients chooser=new Recipients(host,title,forward,selected,hidden,change,pick);
        host.recipients=chooser;
        chooser.dialog.show();
        chooser.request();
        return chooser;
    }
    private Recipients(MainActivity host, String title, boolean forward, LinkedHashSet<Long> selected,
                       LinkedHashSet<Long> hidden, Change change, Pick pick) {
        this.host=host; this.epoch=host.client.epoch(); this.session=++nextSession;
        this.forward=forward; this.selected=new LinkedHashSet<>(selected);
        this.original=new LinkedHashSet<>(selected); this.hidden=new LinkedHashSet<>(hidden);
        LinearLayout box=new LinearLayout(host); box.setOrientation(LinearLayout.VERTICAL);
        search=new EditText(host); search.setSingleLine(true); search.setHint(Texts.get(R.string.ui_search_chats)); box.addView(search);
        status=new TextView(host); box.addView(status);
        ListView list=new ListView(host); box.addView(list,new LinearLayout.LayoutParams(-1,(int)(320*host.getResources().getDisplayMetrics().density)));
        adapter=new ArrayAdapter<>(host,android.R.layout.simple_list_item_1,labels); list.setAdapter(adapter);
        AlertDialog.Builder builder=new AlertDialog.Builder(host).setTitle(title).setView(box).setNegativeButton(Texts.get(R.string.ui_cancel),null);
        if(!forward) builder.setPositiveButton(Texts.get(R.string.ui_done),(d,w)->{
            if(epoch!=host.client.epoch())return;
            LinkedHashSet<Long> all=new LinkedHashSet<>(original); all.addAll(this.selected);
            for(long id:all) if(original.contains(id)!=this.selected.contains(id)) change.set(id,this.selected.contains(id));
        });
        dialog=builder.create();
        list.setOnItemClickListener((parent,view,position,id)->{
            if(host.recipients!=this || !dialog.isShowing() || epoch!=host.client.epoch()
                    || position<0 || position>=rows.size())return;
            JSONObject row=rows.get(position); long chat=row.optLong("id");
            if(forward){ picked=true; dialog.dismiss(); pick.pick(row); }
            else { if(!this.selected.remove(chat))this.selected.add(chat); refreshLabels(); }
        });
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){
                serial++; rows.clear(); refreshLabels(); status.setText(Texts.get(R.string.ui_search));
                handler.removeCallbacks(delayedSearch); handler.postDelayed(delayedSearch,250);
            }
            public void afterTextChanged(Editable s){}
        });
        dialog.setOnDismissListener(d->{
            handler.removeCallbacks(delayedSearch);
            if(host.recipients==this)host.recipients=null;
            if(epoch==host.client.epoch())host.cmd("recipientsClose","session",session);
            if(!picked && dismissed!=null)dismissed.run();
        });
    }
    void whenCancelled(Runnable callback){dismissed=callback;}
    private void request(){
        if(epoch!=host.client.epoch()) { dialog.dismiss(); return; }
        serial++; rows.clear(); refreshLabels(); status.setText(Texts.get(R.string.ui_search));
        host.cmd("recipientsSearch","session",session,"serial",serial,"query",search.getText().toString(),
                 "forward",forward,"selected",new JSONArray(selected));
    }
    static void event(MainActivity host,JSONObject event){
        Recipients a=host.recipients;
        if(a==null || a.host!=host || a.epoch!=host.client.epoch() || event.optLong("session")!=a.session || event.optLong("serial")!=a.serial)return;
        a.rows.clear(); JSONArray items=event.optJSONArray("items");
        if(items!=null)for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);
            if(row!=null && !a.hidden.contains(row.optLong("id")))a.rows.add(row);
        }
        a.status.setText(event.optBoolean("error")?Texts.get(R.string.ui_couldnt_load_some_chats):
            event.optBoolean("truncated")?Texts.get(R.string.ui_not_all_chats_are_shown_refine_your):"");
        a.refreshLabels();
    }
    void dismiss(){ dialog.dismiss(); }
    private void refreshLabels(){
        labels.clear();
        for(JSONObject row:rows) labels.add((!forward?(selected.contains(row.optLong("id"))?"☑ ":"☐ "):"")+row.optString("title",Texts.get(R.string.ui_chat)));
        adapter.notifyDataSetChanged();
    }
}
