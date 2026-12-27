package io.rustics.gram;

import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.DateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** One page of message references; media files are not downloaded. */
final class SharedMedia {
    private static final AtomicLong TOKENS=new AtomicLong();
    private static final String[] KEYS={"media","files","links","audio","voice","pinned"};
    private static final int[] LABELS={R.string.ui_media,R.string.ui_files,R.string.ui_links,R.string.ui_audio,R.string.ui_voice_messages_2,R.string.ui_pinned_messages};
    private static final int PINNED=KEYS.length-1;
    private final MainActivity host;
    private final Conversation room;
    private final long generation;
    private final LinearLayout page;
    private LinearLayout box;
    private ListView items;
    private ArrayAdapter<String> adapter;
    private final ArrayList<Long> ids=new ArrayList<>();
    private TextView status;
    private Button next, retry;
    private long token;
    private int category;
    private boolean more;

    SharedMedia(MainActivity host, Conversation room, long generation, LinearLayout page) {
        this.host=host; this.room=room; this.generation=generation; this.page=page;
    }
    void open(){open(false);}
    void open(boolean pinned) {
        box=host.ui.col();
        if(!pinned){
            HorizontalScrollView categories=new HorizontalScrollView(host);
            LinearLayout row=host.ui.row();
            for(int i=0;i<PINNED;i++) {
                final int selected=i;
                row.addView(host.ui.button(Texts.get(LABELS[i]),false,()->select(selected)));
            }
            categories.addView(row); box.addView(categories);
        }
        status=host.ui.text("",14,host.ui.muted,false); box.addView(status);
        items=new ListView(host);
        adapter=new ArrayAdapter<>(host,android.R.layout.simple_list_item_1,new ArrayList<>());
        items.setAdapter(adapter);
        items.setOnItemClickListener((parent,view,position,id)->{
            if(!host.showsConversation(room) || position<0 || position>=ids.size())return;
            host.cmd("sharedMediaJump","chat",room.id,"generation",generation,"token",token,"id",ids.get(position));
            close();
        });
        box.addView(items,new LinearLayout.LayoutParams(-1,host.ui.dp(200)));
        LinearLayout controls=host.ui.row();
        next=host.ui.button(Texts.get(R.string.ui_older),false,this::next); next.setEnabled(false); host.ui.flex(controls,next);
        retry=host.ui.button(Texts.get(R.string.ui_retry),false,this::retry); retry.setEnabled(false); host.ui.flex(controls,retry);
        host.ui.flex(controls,host.ui.button(Texts.get(R.string.ui_close),false,this::close)); box.addView(controls);
        page.addView(box,1);
        select(pinned?PINNED:0);
    }
    private void select(int selected) {
        if(box==null || !host.showsConversation(room))return;
        category=selected; token=TOKENS.incrementAndGet(); more=false;
        ids.clear(); adapter.clear(); next.setEnabled(false); retry.setEnabled(false);
        host.cmd("sharedMedia","chat",room.id,"generation",generation,"token",token,"category",KEYS[category]);
    }
    private void next() {
        if(box!=null && host.showsConversation(room))
            host.cmd("sharedMediaNext","chat",room.id,"generation",generation,"token",token);
    }
    private void retry() {
        if(more)next(); else select(category);
    }
    void event(JSONObject e) {
        if(box==null || !host.showsConversation(room) || e.optLong("generation")!=generation
            || e.optLong("token")!=token || !KEYS[category].equals(e.optString("category")))return;
        boolean loading=e.optBoolean("loading");
        String error=e.optString("error"); more=e.optBoolean("more");
        JSONArray found=e.optJSONArray("items");
        ids.clear(); adapter.setNotifyOnChange(false); adapter.clear();
        if(found!=null)for(int i=0;i<found.length();i++) {
            JSONObject item=found.optJSONObject(i);
            if(item==null)continue;
            long id=item.optLong("id"), date=item.optLong("date");
            if(id<=0)continue;
            String when=date>0?DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT,Texts.locale()).format(new Date(date*1000L)):Texts.get(R.string.ui_date_unknown);
            String text=item.optString("text",Texts.get(LABELS[category]));
            ids.add(id); adapter.add(text+" · "+when);
        }
        adapter.notifyDataSetChanged();
        if(!loading && error.isEmpty())items.setSelection(0);
        items.setEnabled(!loading);
        int count=found==null?0:found.length();
        status.setText(!error.isEmpty()?error:loading?Texts.get(R.string.ui_loading):count==0?(more?Texts.get(R.string.ui_nothing_on_this_page):Texts.get(R.string.ui_no_messages)):Texts.get(LABELS[category]));
        next.setEnabled(!loading && error.isEmpty() && more);
        retry.setEnabled(!loading && !error.isEmpty());
    }
    void close() {
        if(box==null)return;
        page.removeView(box); box=null;
        if(host.showsConversation(room))host.cmd("sharedMediaClose","chat",room.id,"generation",generation,"token",token);
        token++;
    }
}
