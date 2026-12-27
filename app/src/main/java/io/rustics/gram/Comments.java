package io.rustics.gram;

import android.app.Dialog;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class Comments {
    private final MainActivity host;
    private final Ui ui;
    private final long token=SystemClock.elapsedRealtimeNanos();
    private final Dialog dialog;
    private final Ui.Rows rows;
    private final ListView list;
    private final Button earlier, latest, send;
    private final TextView status, reply;
    private final EditText draft;
    private final LinearLayout compose;
    private long replyId;
    private boolean sending;
    private boolean received;
    private boolean loading=true;
    private boolean retryLatest;
    private String sentText;
    private long sentReply;
    private Long scheduledAt;

    Comments(MainActivity host,long chat,long post){
        this.host=host;
        ui=host.ui;
        dialog=new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout page=ui.col();
        page.setBackgroundColor(ui.surface);
        LinearLayout header=ui.row();
        header.addView(ui.icon(R.drawable.ic_back,Texts.get(R.string.ui_close_comments),this::close));
        ui.flex(header,ui.text(Texts.get(R.string.ui_comments),20,ui.ink,true));
        page.addView(header,FILL,WRAP);
        status=ui.text(Texts.get(R.string.ui_loading_discussion),15,ui.muted,false);
        status.setGravity(Gravity.CENTER);
        ui.pad(status,16,16);
        page.addView(status,FILL,WRAP);
        latest=ui.button(Texts.get(R.string.ui_go_to_new_comments),false,()->{
            retryLatest=false;
            request("commentLatest");
        });
        latest.setVisibility(View.GONE);
        page.addView(latest,FILL,WRAP);
        list=new ReplySwipeList(ui,new ReplySwipeList.ReplyAction(){
            @Override public boolean available(long mid){return swipeReplyTarget(mid)!=null;}
            @Override public void reply(long mid){
                JSONObject message=swipeReplyTarget(mid);
                if(message!=null)replyTo(message);
            }
        });
        list.setStackFromBottom(true);
        list.setDivider(null);
        earlier=ui.button(Texts.get(R.string.ui_previous_comments),false,()->request("commentMore"));
        earlier.setVisibility(View.GONE);
        list.addHeaderView(earlier,null,false);
        rows=ui.new Rows(true);
        rows.openInline=(mid,row,column,button)->{
            if(dialog.isShowing()){
                long gen=host.botLoginGeneration();
                if(!host.botLogin.pressed(list,rows,()->dialog.isShowing() && gen==host.botLoginGeneration(),
                        0,token,gen,mid,row,column,button))return;
                host.cmd("inlineButton","thread",token,"id",mid,
                        "loginAttempt",host.botLogin.attempt(),
                        "row",row,"column",column,"button",button);
            }
        };
        list.setAdapter(rows);
        rows.bindInput(list);
        list.setOnItemClickListener((parent,view,pos,key)->rows.tap(view));
        list.setOnItemLongClickListener((parent,view,pos,key)->{
            JSONObject item=rows.getItem(pos-1);
            if(item==null || item.optBoolean("pending") || !canReply())return false;
            replyTo(item);
            return true;
        });
        ui.flex(page,list);
        reply=ui.text("",14,ui.accent,true);
        ui.line(reply);
        ui.pad(reply,14,10);
        reply.setVisibility(View.GONE);
        reply.setOnClickListener(v->clearReply());
        page.addView(reply,FILL,WRAP);
        compose=ui.row();
        ui.pad(compose,8,6);
        draft=ui.field(Texts.get(R.string.ui_comment),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,4096);
        draft.setSingleLine(false);
        draft.setMaxLines(5);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ui.flex(compose,draft);
        send=ui.button(Texts.get(R.string.ui_send),true,this::submit);
        send.setOnLongClickListener(v->sendOptions());
        compose.addView(send,WRAP,WRAP);
        compose.setVisibility(View.GONE);
        page.addView(compose,FILL,WRAP);
        dialog.setContentView(page);
        dialog.setOnDismissListener(ignored->{
            host.botLogin.close();
            host.cmd("commentClose","token",token);
        });
        Window window=dialog.getWindow();
        if(window!=null){
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(FILL,FILL);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        Dialogs.track(dialog).show();
        if(window!=null)window.setLayout(FILL,FILL);
        host.cmd("commentOpen","chat",chat,"id",post,"token",token);
    }

    private boolean canReply(){
        return compose.getVisibility()==View.VISIBLE && !sending;
    }

    private JSONObject swipeReplyTarget(long id){
        if(!canReply())return null;
        JSONObject item=rows.getItem(rows.index(id));
        if(item==null || item.optBoolean("timed") || item.optBoolean("ephemeral") || item.optBoolean("pending"))return null;
        return item;
    }

    private void replyTo(JSONObject item){
        replyId=item.optLong("id");
        reply.setText(Texts.get(R.string.ui_reply)+item.optString("sender",Texts.get(R.string.ui_member))+"  ×");
        reply.setContentDescription(Texts.get(R.string.ui_cancel_reply));
        reply.setVisibility(View.VISIBLE);
        draft.requestFocus();
    }

    private void clearReply(){
        replyId=0;
        reply.setVisibility(View.GONE);
    }

    private void request(String command){
        if(loading)return;
        loading=true;
        earlier.setEnabled(false);
        latest.setEnabled(false);
        host.cmd(command,"token",token);
    }

    private boolean sameDraft(String text,long reply){
        return dialog.isShowing() && canReply() && replyId==reply && text.contentEquals(draft.getText());
    }
    private boolean sendOptions(){
        if(!dialog.isShowing() || !canReply())return false;
        String text=draft.getText().toString();
        if(text.trim().isEmpty())return false;
        long reply=replyId;
        SchedulePicker.options(host,()->sameDraft(text,reply),this::submit);
        return true;
    }
    private void submit(){submit(false,null);}
    private void submit(boolean silent,Long sendAt){
        if(!dialog.isShowing() || !canReply())return;
        String text=draft.getText().toString();
        if(text.trim().isEmpty())return;
        sentText=text;
        sentReply=replyId;
        scheduledAt=sendAt;
        sending=true;
        send.setEnabled(false);
        host.cmd("commentSend","token",token,"reply",replyId,"text",text,"markdown",host.markdown(),
                "silent",silent,"sendAt",sendAt);
    }

    void close(){
        dialog.dismiss();
    }

    void event(JSONObject event){
        if(event.optLong("token")!=token || !dialog.isShowing())return;
        switch(event.optString("event")){
            case "inlineAnswer":
                InlineButtons.answer(host,list,rows,event);
                break;
            case "commentError":
                status.setText(event.optString("text"));
                status.setVisibility(View.VISIBLE);
                break;
            case "commentPageError":
                if(event.optBoolean("retry")){
                    retryLatest=true;
                    status.setText(Texts.get(R.string.ui_couldnt_load_comments));
                    status.setVisibility(View.VISIBLE);
                }else {
                    android.widget.Toast.makeText(host,Texts.get(R.string.ui_couldnt_load_previous_comments),android.widget.Toast.LENGTH_SHORT).show();
                }
                break;
            case "commentSent":
                sending=false;
                send.setEnabled(true);
                if(event.optBoolean("ok")){
                    if(draft.getText().toString().equals(sentText)){
                        draft.setText("");
                        if(replyId==sentReply)clearReply();
                    }
                    if(scheduledAt!=null)host.notice(Texts.get(R.string.ui_scheduled_for)+SchedulePicker.label(host,scheduledAt));
                    else if(rows.getCount()>0)list.setSelection(rows.getCount());
                }else {
                    android.widget.Toast.makeText(host,Texts.get(R.string.ui_couldnt_send_comment),android.widget.Toast.LENGTH_SHORT).show();
                }
                sentText=null;
                scheduledAt=null;
                break;
            case "commentThread":
                render(event);
                break;
            default:
                break;
        }
    }

    private void render(JSONObject event){
        JSONArray values=event.optJSONArray("items");
        if(values==null)return;
        int first=list.getFirstVisiblePosition();
        JSONObject top=rows.getItem(first-1);
        View child=list.getChildAt(0);
        int topOffset=child==null?0:child.getTop();
        boolean atEnd=list.getLastVisiblePosition()>=rows.getCount();
        rows.set(values);
        host.botLogin.validate();
        loading=event.optBoolean("loading");
        boolean detached=event.optBoolean("detached");
        boolean write=event.optBoolean("write");
        earlier.setVisibility(event.optBoolean("older")?View.VISIBLE:View.GONE);
        earlier.setEnabled(!loading);
        latest.setText(retryLatest?Texts.get(R.string.ui_retry_upload):Texts.get(R.string.ui_go_to_new_comments));
        latest.setVisibility(detached || retryLatest?View.VISIBLE:View.GONE);
        latest.setEnabled(!loading);
        compose.setVisibility(write?View.VISIBLE:View.GONE);
        if(!write)clearReply();
        if(rows.getCount()==0){
            status.setVisibility(View.VISIBLE);
            status.setText(loading?Texts.get(R.string.ui_loading_discussion):retryLatest?Texts.get(R.string.ui_couldnt_load_comments):Texts.get(R.string.ui_no_comments_yet));
        }else status.setVisibility(View.GONE);
        if(!received || (atEnd && !detached))list.setSelection(rows.getCount());
        else if(top!=null){
            int restored=rows.index(top.optLong("id"));
            if(restored>=0)list.setSelectionFromTop(restored+1,topOffset);
        }
        if(!loading)received=true;
    }
}
