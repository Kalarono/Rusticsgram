package io.rustics.gram;

import android.app.AlertDialog;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class Community {
    private static long nextSession;
    private final long session=++nextSession;
    final MainActivity host;
    final Ui ui;
    private final int slot,epoch;
    final long chat;
    private final CommunityInvites invites;
    private final CommunityMembers members;
    private final AlertDialog dialog;
    private final ScrollView scroll;
    final LinearLayout body;
    private final TextView context,status;
    private boolean busy, closed;
    private int revision;

    Community(MainActivity host,long chat){
        this.host=host;
        this.chat=chat;
        ui=host.ui;
        invites=new CommunityInvites(this);
        members=new CommunityMembers(this);
        slot=host.client.slot();
        epoch=host.client.epoch();
        scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        ui.pad(content,host.getResources().getConfiguration().screenWidthDp<360?12:20,16);
        content.setBackgroundColor(ui.surface);
        context=ui.text("",14,ui.accent,true);
        context.setVisibility(View.GONE);
        ui.pad(context,12,8);
        context.setBackground(ui.rounded(ui.tint,12));
        content.addView(context,FILL,WRAP);
        body=ui.col();
        status=ui.text("",15,ui.muted,false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(View.GONE);
        ui.pad(status,0,8);
        content.addView(status,FILL,WRAP);
        content.addView(body,FILL,WRAP);
        content.addView(ui.button(Texts.get(R.string.ui_close),false,this::close),FILL,WRAP);
        scroll.addView(content);
        dialog=new AlertDialog.Builder(host).setView(scroll).create();
        dialog.setOnDismissListener(d->close());
        dialog.show();
        if(chat==0)createForm();
        else send("open");
    }

    boolean active(){
        return !closed && dialog.isShowing() && host.connectionScope(slot,epoch);
    }

    void close(){
        if(closed)return;
        closed=true;
        if(host.client.currentConnection(slot,epoch))
            host.cmd("community","action","close","chat",chat,"session",session);
        dialog.dismiss();
    }

    Button button(String text,boolean primary,Runnable click){
        int page=revision;
        Button b=ui.button(text,primary,()->{
            if(page==revision && active() && !busy)click.run();
        });
        b.setSingleLine(false);
        b.setHorizontallyScrolling(false);
        if(!primary){
            ui.pad(b,4,8);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        }
        return b;
    }

    private void title(String text){
        TextView heading=ui.text(text,21,ui.ink,true);
        ui.pad(heading,0,8);
        body.addView(heading,FILL,WRAP);
    }

    void page(String heading){
        revision++;
        body.removeAllViews();
        status.setVisibility(View.GONE);
        scroll.scrollTo(0,0);
        title(heading);
    }

    void action(String label,Runnable click){
        body.addView(button(label,false,click),FILL,WRAP);
    }

    void home(){send("open");}

    void note(String text){
        TextView t=ui.text(text,15,ui.muted,false);
        ui.pad(t,0,6);
        body.addView(t,FILL,WRAP);
    }

    private void home(JSONObject event){
        context.setText((event.optBoolean("channel")?Texts.get(R.string.ui_channel):Texts.get(R.string.ui_group))+event.optString("title"));
        context.setVisibility(View.VISIBLE);
        page(Texts.get(R.string.ui_manage));
        action(Texts.get(R.string.ui_members),()->send("members"));
        action(Texts.get(R.string.ui_administrators),()->send("members","filter","admins"));
        if(event.optBoolean("restrict") && !event.optBoolean("basic"))
            action(Texts.get(R.string.ui_bans),()->send("members","filter","banned"));
        if(event.optBoolean("invite")){
            action(Texts.get(R.string.ui_add_member),()->send("contacts"));
            action(Texts.get(R.string.ui_invites),()->send("links"));
        }
    }

    RadioButton option(RadioGroup group,String name){
        RadioButton radio=new RadioButton(host);
        radio.setId(View.generateViewId());
        radio.setText(name);
        radio.setTextColor(ui.ink);
        radio.setMinHeight(ui.dp(48));
        group.addView(radio,FILL,WRAP);
        return radio;
    }

    private void createForm(){
        title(Texts.get(R.string.ui_new_group_or_channel));
        RadioGroup type=new RadioGroup(host);
        RadioButton group=option(type,Texts.get(R.string.ui_group_2));
        RadioButton channel=option(type,Texts.get(R.string.ui_channel_2));
        group.setChecked(true);
        body.addView(type,FILL,WRAP);
        TextView purpose=ui.text("",14,ui.muted,false);
        body.addView(purpose,FILL,WRAP);
        ui.gap(body,16);
        EditText name=ui.field(Texts.get(R.string.ui_name),InputType.TYPE_CLASS_TEXT,128);
        EditText about=ui.field(Texts.get(R.string.ui_description),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE,255);
        about.setSingleLine(false);
        about.setMaxLines(5);
        body.addView(name,FILL,WRAP);
        ui.gap(body,8);
        body.addView(about,FILL,WRAP);
        ui.gap(body,16);
        Button create=button(Texts.get(R.string.ui_create_group),true,()->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){
                name.setError(Texts.get(R.string.ui_enter_a_name));
                name.requestFocus();
                return;
            }
            send("create","title",value,"description",about.getText().toString().trim(),"channel",channel.isChecked());
        });
        Runnable update=()->{
            boolean broadcast=channel.isChecked();
            create.setText(broadcast?Texts.get(R.string.ui_create_channel):Texts.get(R.string.ui_create_group));
            purpose.setText(broadcast?Texts.get(R.string.ui_administrators_can_publish_posts_you_can_invite):
                    Texts.get(R.string.ui_members_can_talk_to_each_other_invite));
        };
        type.setOnCheckedChangeListener((g,id)->update.run());
        update.run();
        body.addView(create,FILL,WRAP);
    }

    void send(String action,Object... fields){
        if(!active() || busy)return;
        busy=true;
        status.setVisibility(View.VISIBLE);
        status.setTextColor(ui.muted);
        status.setText(Texts.get(R.string.ui_sending_request));
        Object[] args=new Object[6+fields.length];
        args[0]="action";args[1]=action;
        args[2]="chat";args[3]=chat;
        args[4]="session";args[5]=session;
        System.arraycopy(fields,0,args,6,fields.length);
        host.cmd("community",args);
    }

    void event(JSONObject event){
        if(!active() || event.optLong("chat",Long.MIN_VALUE)!=chat ||
                event.optLong("session")!=session)return;
        if("rightsChanged".equals(event.optString("kind"))){
            busy=false;
            page(Texts.get(R.string.ui_your_permissions_have_changed));
            action(Texts.get(R.string.ui_check_permissions),this::home);
            return;
        }
        if(!busy)return;
        busy=false;
        status.setVisibility(View.GONE);
        String kind=event.optString("kind");
        if(kind.equals("links") || kind.equals("requests") || kind.startsWith("invite")){
            invites.event(event);
            return;
        }
        switch(event.optString("kind")){
            case "home":home(event);break;
            case "members":members.show(event);break;
            case "contacts":members.contacts(event);break;
            case "done":
                page(event.optString("text"));
                action(Texts.get(R.string.ui_manage_2),this::home);
                break;
            case "denied":
                page(Texts.get(R.string.ui_management_unavailable));
                note(Texts.get(R.string.ui_administrator_permissions_are_required_to_manage_this));
                break;
            case "created":
                long id=event.optLong("id");
                if(chat==0 && id!=0){
                    close();
                    host.cmd("open","id",id);
                }
                break;
            case "error":
                status.setVisibility(View.VISIBLE);
                status.setTextColor(ui.warning);
                status.setText(event.optString("text"));
                if(body.getChildCount()==0)action(Texts.get(R.string.ui_retry),this::home);
                scroll.scrollTo(0,0);
                break;
        }
    }
}
