package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Selection belongs to one visible history window. Only IDs are retained. */
final class MessageSelection {
    private static final AtomicLong TOKENS=new AtomicLong();
    private final MainActivity host;
    private final Conversation room;
    private final Ui.Rows rows;
    private final View header, footer;
    private final LinearLayout bar;
    private final TextView count;
    private final ImageButton copy, forward, delete;
    private AlertDialog prompt;
    private final TreeSet<Long> ids=new TreeSet<>();
    private long generation, token, revision;
    private int epoch;
    private boolean allowExport, confirmed;

    MessageSelection(MainActivity host, Conversation room, Ui.Rows rows, LinearLayout page,
                     View header, View footer){
        this.host=host;
        this.room=room;
        this.rows=rows;
        this.header=header;
        this.footer=footer;
        rows.selected=ids;
        Ui ui=host.ui;
        bar=ui.row();
        ui.pad(bar,4,4);
        bar.addView(ui.icon(R.drawable.ic_close,Texts.get(R.string.ui_deselect),this::clear));
        count=ui.text("",16,ui.ink,true);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.flex(bar,count);
        copy=ui.icon(R.drawable.ic_copy,Texts.get(R.string.ui_copy_selected),()->request("copy"));
        bar.addView(copy);
        forward=ui.icon(R.drawable.ic_forward,Texts.get(R.string.ui_forward_selected),this::chooseRecipient);
        bar.addView(forward);
        delete=ui.icon(R.drawable.ic_delete,Texts.get(R.string.ui_delete_selected),()->request("deleteOptions"));
        delete.setColorFilter(ui.warning);
        bar.addView(delete);
        bar.setVisibility(View.GONE);
        page.addView(bar,Ui.FILL,Ui.WRAP);
    }

    static boolean selectable(JSONObject item){
        return item!=null && item.optLong("id")>0 && !item.optBoolean("ad")
            && !item.optBoolean("pending") && !item.optBoolean("timed") && !item.optBoolean("ephemeral");
    }

    boolean active(){return !ids.isEmpty();}

    private boolean visible(){
        return host.showsConversation(room) && host.client.epoch()==epoch;
    }

    void render(long gen,JSONObject chat){
        if((active() || confirmed) && (gen!=generation || !visible()))reset();
        if(active()){
            int present=0;
            for(int i=0;i<rows.getCount();i++){
                if(ids.contains(rows.getItemId(i)) && selectable(rows.getItem(i)))present++;
            }
            if(present!=ids.size())clear();
        }
        generation=gen;
        epoch=host.client.epoch();
        allowExport=chat.optInt("secret")==0 && !chat.optBoolean("protected");
        if(active())refresh();
    }

    void toggle(JSONObject item){
        if(confirmed && visible()){
            host.notice(Texts.get(R.string.ui_wait_for_telegram_to_respond_to_the));
            return;
        }
        if(!selectable(item) || !host.showsConversation(room) || token!=0)return;
        if(!active()){
            epoch=host.client.epoch();
            host.hideKeyboard();
        }
        long id=item.optLong("id");
        if(!ids.remove(id))ids.add(id);
        revision++;
        refresh();
        rows.notifyDataSetChanged();
    }

    private void refresh(){
        header.setVisibility(active()?View.GONE:View.VISIBLE);
        footer.setVisibility(active()?View.GONE:View.VISIBLE);
        bar.setVisibility(active()?View.VISIBLE:View.GONE);
        count.setText(token==0?Texts.get(R.string.ui_selected)+ids.size():Texts.get(R.string.ui_waiting));
        copy.setVisibility(allowExport?View.VISIBLE:View.GONE);
        forward.setVisibility(allowExport?View.VISIBLE:View.GONE);
        copy.setEnabled(token==0);
        forward.setEnabled(token==0);
        delete.setEnabled(token==0);
    }

    void reset(){
        clear(false);
        token=0;
        confirmed=false;
    }

    boolean clear(){return clear(true);}

    private boolean clear(boolean keepResult){
        if(!active())return false;
        revision++;
        if(host.recipients!=null)host.recipients.dismiss();
        if(prompt!=null){prompt.dismiss();prompt=null;}
        // Dismissing highlights cannot recall an operation already confirmed by the user.
        if(confirmed && keepResult && visible()){
            host.notice(Texts.get(R.string.ui_action_confirmed_waiting_for_telegram_to_respond));
        }else{
            if(token!=0 && !confirmed && visible())host.cmd("selection","action","cancel","chat",room.id,
                "generation",generation,"token",token);
            token=0;
            confirmed=false;
        }
        ids.clear();
        refresh();
        rows.notifyDataSetChanged();
        return true;
    }

    private void request(String action){
        if(!active() || !visible() || token!=0 || ("copy".equals(action) && !allowExport))return;
        token=TOKENS.incrementAndGet();
        refresh();
        host.cmd("selection","action",action,"chat",room.id,"generation",generation,
            "token",token,"ids",new JSONArray(ids));
    }

    private void chooseRecipient(){
        if(!active() || !visible() || token!=0 || !allowExport)return;
        long start=++revision;
        Recipients.show(host,Texts.get(R.string.ui_forward_to_chat),true,new LinkedHashSet<>(),new LinkedHashSet<>(),null,target->{
            if(start!=revision || !visible() || !allowExport)return;
            prompt=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_forward_selected_messages))
                .setMessage(Texts.get(R.string.ui_to_chat)+target.optString("title")+Texts.get(R.string.ui_messages_selected)+ids.size())
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_forward),(d,w)->{
                    if(start!=revision || !visible() || token!=0 || !allowExport)return;
                    prompt=null;
                    confirmed=true;
                    token=TOKENS.incrementAndGet();
                    refresh();
                    host.cmd("selection","action","forward","chat",room.id,"generation",generation,
                        "token",token,"ids",new JSONArray(ids),"target",target.optLong("id"));
                }).show();
        });
    }

    private void cancelPrompt(long request){
        if(token!=request || !visible())return;
        host.cmd("selection","action","cancel","chat",room.id,"generation",generation,"token",token);
        token=0;
        prompt=null;
        refresh();
    }

    private AlertDialog.Builder question(String title,long request){
        return new AlertDialog.Builder(host).setTitle(title)
            .setOnCancelListener(d->cancelPrompt(request))
            .setNegativeButton(Texts.get(R.string.ui_cancel),(d,w)->cancelPrompt(request));
    }

    private void deletionOptions(JSONObject event){
        long request=token;
        ArrayList<String> labels=new ArrayList<>();
        if(event.optBoolean("local"))labels.add(Texts.get(R.string.ui_for_me));
        if(event.optBoolean("all"))labels.add(Texts.get(R.string.ui_for_everyone));
        if(labels.isEmpty()){
            host.notice(Texts.get(R.string.ui_no_common_way_to_delete_the_selected));
            cancelPrompt(request);
            return;
        }
        prompt=room.showDialog(question(Texts.get(R.string.ui_delete_selected_messages),request).setItems(labels.toArray(new String[0]),(d,i)->{
            if(!visible() || request!=token)return;
            boolean revoke=event.optBoolean("all") && (!event.optBoolean("local") || i==1);
            prompt=room.showDialog(question(revoke?Texts.get(R.string.ui_delete_for_everyone):Texts.get(R.string.ui_delete_for_me),request)
                .setMessage(Texts.get(R.string.ui_messages_selected_2)+ids.size())
                .setPositiveButton(Texts.get(R.string.ui_delete),(dialog,which)->{
                    if(!visible() || request!=token || confirmed)return;
                    prompt=null;
                    confirmed=true;
                    host.cmd("selection","action","delete","chat",room.id,"generation",generation,
                        "token",token,"ids",new JSONArray(ids),"revoke",revoke);
                }));
        }));
    }

    private void reportReceipt(JSONObject event){
        if(event.has("forwarded")){
            int sent=event.optInt("forwarded"), total=event.optInt("total");
            host.notice(sent==0?Texts.get(R.string.ui_forwarding_unconfirmed):Texts.get(R.string.ui_accepted_for_forwarding)+sent+Texts.get(R.string.ui_of)+total);
        }else host.notice(event.optBoolean("ok")?Texts.get(R.string.ui_deletion_confirmed):event.optString("error"));
    }

    void event(JSONObject event){
        if(!visible() || generation!=event.optLong("generation"))return;
        if(token==0 || token!=event.optLong("token")){
            // A receipt can outlive the highlights. Never apply it to a new selection.
            if(event.optBoolean("receipt") && event.isNull("text"))reportReceipt(event);
            return;
        }
        if("selectionDeleteChoices".equals(event.optString("event"))){
            if(!confirmed)deletionOptions(event);
            return;
        }
        token=0;
        confirmed=false;
        if(event.optBoolean("receipt") || event.has("forwarded")){
            reportReceipt(event);
            if(event.optBoolean("ok") || event.optInt("forwarded")>0)clear(); else refresh();
            return;
        }
        if(!event.optBoolean("ok")){
            host.notice(event.optString("error"));
            refresh();
            return;
        }
        if(allowExport && !event.isNull("text")){
            host.getSystemService(ClipboardManager.class).setPrimaryClip(
                ClipData.newPlainText("Rusticsgram",event.optString("text")));
            if(android.os.Build.VERSION.SDK_INT<33)host.notice(Texts.get(R.string.ui_copied));
        }else if(event.isNull("text"))host.notice(Texts.get(R.string.ui_deletion_confirmed));
        clear();
    }
}
