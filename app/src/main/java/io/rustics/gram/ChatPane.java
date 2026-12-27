package io.rustics.gram;

import android.app.ActivityManager;
import android.graphics.Color;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** An optional folder list. The conversation remains attached to its original page. */
final class ChatPane {
    static final String SETTING="ui.twoPanes";
    private static long next;
    private final MainActivity host;
    private final Ui ui;
    private final FrameLayout root;
    private final LinearLayout page, panel;
    private final Conversation room;
    private final ListView list;
    private final TextView empty;
    private final Rows rows=new Rows();
    private final long token=++next, generation, account;
    private final int slot, epoch;
    private boolean closed, subscribed;

    static boolean fits(MainActivity host,FrameLayout root,boolean alreadyVisible){
        if(!AppSettings.preferences(host).getBoolean(SETTING,false) || ResourcePolicy.lightweight()
                || host.getResources().getConfiguration().fontScale>=1.3f)return false;
        int width=root.getWidth()-root.getPaddingLeft()-root.getPaddingRight();
        int height=root.getHeight()-root.getPaddingTop()-root.getPaddingBottom();
        if(width<host.ui.dp(840) || (host.imeVisible()?!alreadyVisible:height<host.ui.dp(480)))return false;
        ActivityManager manager=host.getSystemService(ActivityManager.class);
        return manager!=null && !manager.isLowRamDevice();
    }

    ChatPane(MainActivity host,FrameLayout root,LinearLayout page,Conversation room){
        this.host=host;
        this.root=root;
        this.room=room;
        this.page=page;
        ui=host.ui;
        generation=room.attachmentGeneration();
        account=host.currentUser;
        slot=host.client.slot();
        epoch=host.client.epoch();

        panel=ui.row();
        panel.setBackgroundColor(ui.surface);
        LinearLayout content=ui.col();
        TextView heading=ui.text(Texts.get(R.string.ui_chats),21,ui.ink,true);
        ui.pad(heading,16,14);
        if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        content.addView(heading,FILL,WRAP);
        list=ui.list();
        list.setSaveEnabled(false);
        list.setDivider(null);
        list.setContentDescription(Texts.get(R.string.pane_list));
        list.setAdapter(rows);
        list.setOnItemClickListener((parent,view,position,id)->{
            if(!current() || !subscribed || !fits(host,root,true) || id==0 || id==room.id
                    || position<0 || position>=rows.getCount() || rows.getItemId(position)!=id
                    || !(view instanceof Row) || ((Row)view).bound!=id)return;
            if(!room.preparePaneSwitch()){host.notice(Texts.get(R.string.pane_busy));return;}
            host.hideKeyboard();
            host.cmd("chatPaneOpen","chat",room.id,"generation",generation,"token",token,
                    "id",id,"openUnread",AppSettings.openUnread(host));
        });
        ui.flex(content,list);
        empty=ui.text(Texts.get(R.string.ui_loading_chats),14,ui.muted,false);
        ui.pad(empty,16,8);
        ui.flex(content,empty);
        list.setEmptyView(empty);
        content.addView(ui.button(Texts.get(R.string.pane_all),false,()->{
            if(current())host.back();
        }),FILL,WRAP);
        panel.addView(content,ui.dp(280),FILL);
        View divider=new View(host);
        divider.setBackgroundColor(ui.divider);
        panel.addView(divider,ui.dp(1),FILL);
        int width=ui.dp(280)+ui.dp(1);
        root.addView(panel,0,new FrameLayout.LayoutParams(width,FILL,Gravity.START));
        margin(width);
        // attach() can replay cached history before it resumes the Rust client.
        host.main.post(()->{
            if(!current())return;
            subscribed=true;
            subscribe(true);
        });
    }

    private void margin(int width){
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)page.getLayoutParams();
        params.setMarginStart(width);
        page.setLayoutParams(params);
    }
    private void subscribe(boolean enabled){
        host.cmd("chatPane","enabled",enabled,"chat",room.id,"generation",generation,"token",token);
    }

    boolean current(){
        return !closed && host.showsConversation(room) && host.connectionScope(slot,epoch)
                && host.currentUser==account && room.attachmentGeneration()==generation;
    }

    void close(){
        if(closed)return;
        closed=true;
        if(subscribed && host.connectionScope(slot,epoch))subscribe(false);
        root.removeView(panel);
        margin(0);
    }

    void render(JSONObject event){
        if(!current() || !subscribed || event.optLong("chat")!=room.id
                || event.optLong("token")!=token || event.optLong("generation")!=generation)return;
        JSONArray items=event.optJSONArray("items");
        if(items==null)return;
        int first=list.getFirstVisiblePosition();
        long anchor=first>=0 && first<rows.getCount()?rows.getItemId(first):0;
        int offset=list.getChildCount()==0?0:list.getChildAt(0).getTop();
        rows.items=new JSONArray();
        int restore=-1;
        for(int i=0;i<items.length() && rows.items.length()<48;i++){
            JSONObject row=items.optJSONObject(i);
            if(row==null || row.optLong("id")==0 || row.optInt("secret")!=0)continue;
            if(row.optLong("id")==anchor)restore=rows.items.length();
            rows.items.put(row);
        }
        empty.setText(Texts.get(R.string.pane_empty));
        rows.notifyDataSetChanged();
        if(restore>=0 && first>0)list.setSelectionFromTop(restore,offset);
    }

    private final class Rows extends BaseAdapter {
        JSONArray items=new JSONArray();
        @Override public int getCount(){return items.length();}
        @Override public JSONObject getItem(int i){return items.optJSONObject(i);}
        @Override public long getItemId(int i){return getItem(i).optLong("id");}
        @Override public boolean hasStableIds(){return true;}
        @Override public View getView(int i,View recycled,ViewGroup parent){
            Row row=recycled instanceof Row?(Row)recycled:new Row();
            row.bind(getItem(i));
            return row;
        }
    }

    private final class Row extends LinearLayout {
        final TextView initial, name, badge;
        long bound;
        Row(){
            super(ChatPane.this.host);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(60));
            ui.pad(this,12,8);
            initial=ui.text("",16,ui.accent,true);
            initial.setGravity(Gravity.CENTER);
            initial.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(initial,ui.dp(36),ui.dp(36));
            name=ui.text("",15,ui.ink,true);
            ui.pad(name,10,0);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            ui.flex(this,name);
            badge=ui.text("",12,ui.surface,true);
            badge.setGravity(Gravity.CENTER);
            badge.setMinimumWidth(ui.dp(24));
            badge.setMinimumHeight(ui.dp(24));
            ui.pad(badge,5,0);
            badge.setBackground(ui.rounded(ui.accent,13));
            addView(badge,WRAP,WRAP);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }
        void bind(JSONObject item){
            bound=item.optLong("id");
            String title=item.optString("title").trim();
            if(title.isEmpty())title=Texts.get(R.string.ui_chat)+" "+bound;
            boolean current=bound==room.id;
            name.setText(title);
            name.setTextColor(current?ui.accent:ui.ink);
            initial.setText(title.substring(0,title.offsetByCodePoints(0,1)));
            initial.setBackground(ui.rounded(current?ui.surface:ui.tint,18));
            setBackgroundColor(current?ui.tint:Color.TRANSPARENT);
            setActivated(current);
            int unread=item.optInt("unread");
            badge.setVisibility(unread>0?VISIBLE:GONE);
            badge.setText(unread>999?"999+":Integer.toString(unread));
            setContentDescription(title+(current?", "+Texts.get(R.string.pane_current):"")
                    +(unread>0?", "+Texts.get(R.string.ui_unread_messages)+unread:""));
        }
    }
}
