package io.rustics.gram;

import android.app.AlertDialog;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import static io.rustics.gram.Texts.get;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** One secure window per attached activity. Keep leave reachable while the participant list scrolls. */
final class GroupWindow {
    private final GroupSession call;
    private final GroupCapture capture;
    private final Ui ui;
    private final AlertDialog dialog;
    private final ScrollView scroll;
    private final TextView eyebrow,title,detail,watchLabel;
    private final Button leave;
    private final LinearLayout controls,people,footer,player;
    private final LinkedHashMap<Long,LinearLayout> rows=new LinkedHashMap<>();
    private AlertDialog output;
    private CallVideoView video;
    private boolean closed,prompt;
    private List<?> lastControls;
    private GroupSession.Phase rendered;

    GroupWindow(GroupSession call){
        this.call=call;
        capture=call.capture;
        ui=call.host.ui;
        LinearLayout root=ui.col();
        root.setBackgroundColor(ui.panel);
        scroll=new ScrollView(ui.ctx);
        scroll.setClipToPadding(false);
        LinearLayout content=ui.col();
        ui.pad(content,16,14);
        scroll.addView(content,FILL,WRAP);
        root.addView(scroll,new LinearLayout.LayoutParams(FILL,WRAP,1));
        eyebrow=line(content,"",14,ui.accent,true);
        title=line(content,"",21,ui.ink,true);
        detail=line(content,"",15,ui.muted,false);
        player=section(content);
        watchLabel=line(player,"",15,ui.ink,true);
        controls=section(content);
        people=section(content);
        footer=section(content);
        View divider=new View(ui.ctx);
        divider.setBackgroundColor(ui.divider);
        root.addView(divider,FILL,ui.dp(1));
        leave=button(root,get(R.string.ui_cancel),false,call::hangUp);
        dialog=Dialogs.alert(call.host).setView(root).setCancelable(false).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private static String format(int label,Object... args){return String.format(Texts.locale(),get(label),args);}
    private LinearLayout section(LinearLayout parent){
        LinearLayout box=ui.col();
        parent.addView(box,FILL,WRAP);
        return box;
    }
    private TextView line(LinearLayout parent,String text,int size,int color,boolean bold){
        TextView label=ui.text(text,size,color,bold);
        ui.pad(label,2,4);
        parent.addView(label,FILL,WRAP);
        return label;
    }
    private Button button(LinearLayout parent,String text,boolean primary,Runnable action){
        Button b=ui.button(text,primary,action);
        b.setSingleLine(false);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(view->{
            if(!closed && view.isAttachedToWindow() && view.isEnabled())action.run();
        });
        parent.addView(b,FILL,WRAP);
        return b;
    }
    private void action(int label,boolean primary,Runnable task){button(controls,get(label),primary,task);}
    private static void set(TextView view,String text){if(!text.contentEquals(view.getText()))view.setText(text);}
    private String name(JSONObject row){
        String name=row.optString("name").trim();
        return name.isEmpty()?Long.toString(row.optLong("id")):name;
    }

    CallVideoView refresh(){
        boolean live=call.phase==GroupSession.Phase.LIVE;
        boolean broadcast=call.channel || call.stream;
        set(eyebrow,get(broadcast?R.string.group_live:R.string.group_status));
        set(title,call.title);
        set(leave,get(!live?R.string.ui_cancel:broadcast?R.string.group_close_stream:R.string.group_stop));
        leave.setTextColor(live?ui.warning:ui.accent);
        if(rendered!=call.phase){
            rendered=call.phase;
            controls.removeAllViews();
            scroll.scrollTo(0,0);
            switch(rendered){
                case CHECK:set(detail,get(R.string.group_check));break;
                case OFFER:offer(call.offer);break;
                case JOIN:set(detail,get(R.string.group_dial));break;
                case CONNECT:set(detail,get(R.string.group_waiting));break;
                default:break;
            }
        }
        if(!live){
            player.setVisibility(View.GONE);
            return null;
        }
        if(call.reconnecting){
            set(detail,get(R.string.group_reconnecting));
            player.setVisibility(View.GONE);
            return null;
        }
        set(detail,format(R.string.group_members,call.count));
        display();
        actions();
        participants();
        return video;
    }

    private void offer(JSONObject offer){
        boolean create=offer.optBoolean("create");
        String label=offer.optString("label");
        set(detail,create?get(call.channel?R.string.group_create_channel:R.string.group_create_group):
                (label.isEmpty()?"":label+"\n")+format(R.string.group_members,call.count));
        String me=offer.optString("name").trim();
        if(me.isEmpty())me=get(R.string.group_you);
        ui.gap(controls,8);
        LinearLayout identity=section(controls);
        ui.touch(identity,ui.tint,14);
        ui.pad(identity,10,8);
        line(identity,format(R.string.group_identity,me,call.owner),15,ui.ink,true);
        if(!create || !call.channel)
            line(identity,get(call.stream?R.string.group_viewer:R.string.group_joining),15,ui.ink,false);
        ui.gap(controls,14);
        int start=create?(call.channel?R.string.group_start_live:R.string.group_start):
                (call.stream?R.string.group_watch:R.string.group_join);
        action(start,true,()->call.join(offer));
    }

    private void display(){
        JSONObject remote=call.people.get(call.watching);
        boolean broadcast=!call.rtc;
        if(!broadcast && remote==null){
            player.setVisibility(View.GONE);
            if(video!=null){video.close();player.removeView(video);video=null;}
            return;
        }
        player.setVisibility(View.VISIBLE);
        if(video==null){
            video=new CallVideoView(ui.ctx);
            video.setBackgroundColor(android.graphics.Color.BLACK);
            android.content.res.Configuration config=ui.ctx.getResources().getConfiguration();
            int fit=Math.min((config.screenWidthDp-64)*9/16,config.screenHeightDp-150);
            player.addView(video,FILL,ui.dp(Math.max(100,Math.min(fit,320))));
            player.post(()->{if(!closed)scroll.scrollTo(0,player.getTop());});
            if(broadcast){
                CallVideoView current=video;
                set(watchLabel,get(R.string.group_audio_only));
                video.onFirstFrame=()->{if(!closed && video==current)set(watchLabel,get(R.string.group_live));};
            }
        }
        if(!broadcast)set(watchLabel,format(R.string.group_playing,name(remote)));
        video.setContentDescription(watchLabel.getText());
    }

    private void actions(){
        int selected=call.audio.routes.selectedId();
        CallRoutes.Route current=null;
        for(CallRoutes.Route route:call.audio.routes.options())if(route.id==selected)current=route;
        String routeName=current==null?get(R.string.call_audio_auto):Calls.routeName(current);
        if(!call.canPublish() || !call.canVideo)prompt=false;
        List<?> key=java.util.Arrays.asList(call.rtc,call.canVideo,call.watching,call.watchKind,routeName,
                capture.mic,capture.lens,capture.sharing(),capture.seen,capture.canSpeak,capture.raised,
                capture.waiting(),capture.needsConfirmation(),capture.pending("mic"),capture.pending("camera"),capture.pending("share"),prompt);
        if(key.equals(lastControls))return;
        lastControls=key;
        controls.removeAllViews();
        if(call.watching!=0)action(R.string.group_no_video,false,call::unwatch);
        if(capture.sharing() || capture.pending("share")){
            if(capture.sharing())line(controls,get(R.string.group_displaying),16,ui.warning,true);
            action(R.string.group_end_display,true,capture::stopShare);
        }
        String status=get(call.canPublish()?R.string.group_connected:R.string.group_listeners);
        if(call.canPublish())status+=" · "+get(capture.mic?R.string.group_speaking:R.string.group_muted);
        line(controls,status,15,capture.mic?ui.accent:ui.ink,true);
        if(capture.camera())line(controls,get(capture.lens==CallMedia.Lens.FRONT?
                R.string.group_front:R.string.group_back),15,ui.accent,true);
        if(capture.needsConfirmation()){
            line(controls,format(R.string.group_confirm_help,call.title),15,ui.ink,false);
            action(R.string.group_display,true,capture::confirmApproval);
            action(R.string.ui_cancel,false,capture::cancelApproval);
        }else if(capture.waiting())line(controls,get(R.string.group_sending),14,ui.muted,false);
        if(capture.mic || capture.pending("mic"))action(R.string.group_disable_mic,true,()->capture.off("mic"));
        else if(call.canPublish() && capture.canSpeak && !capture.waiting())
            action(R.string.group_enable_mic,true,()->capture.enable("mic"));
        if(!call.stream && capture.seen && (!capture.canSpeak || capture.raised)){
            if(!capture.canSpeak)line(controls,get(R.string.group_hand_hint),15,ui.muted,false);
            if(!capture.waiting()){
                boolean up=!capture.raised;
                action(up?R.string.group_up:R.string.group_down,true,()->capture.hand(up));
            }
        }
        if(capture.camera() || capture.pending("camera")){
            action(R.string.group_disable_video,false,()->capture.off("camera"));
            if(capture.camera() && !capture.waiting())action(R.string.group_switch_video,false,capture::flip);
        }else if(call.canPublish() && call.canVideo && !capture.waiting())
            action(R.string.group_enable_video,false,()->capture.enable("camera"));
        if(call.canPublish() && call.canVideo && !capture.waiting() && !capture.sharing()){
            if(prompt){
                line(controls,format(R.string.group_display_help,call.title),15,ui.ink,false);
                action(R.string.group_display_prompt,true,()->{prompt=false;capture.pick();});
                action(R.string.ui_cancel,false,()->{prompt=false;actions();});
            }else action(R.string.group_display,false,()->{prompt=true;actions();});
        }
        button(controls,format(R.string.group_route,routeName),false,this::routes);
        line(controls,get(R.string.group_attendees),17,ui.ink,true);
    }

    private void participants(){
        for(long id:new ArrayList<>(rows.keySet())){
            if(!call.people.containsKey(id))people.removeView(rows.remove(id));
        }
        for(Map.Entry<Long,JSONObject> entry:call.people.entrySet()){
            JSONObject person=entry.getValue();
            LinearLayout row=rows.get(entry.getKey());
            if(row!=null && row.getTag()==person)continue;
            if(row==null){row=section(people);rows.put(entry.getKey(),row);}
            row.removeAllViews();
            row.setTag(person);
            boolean me=person.optBoolean("self");
            String label=name(person)+(me?" · "+get(R.string.group_you):"");
            if(person.optBoolean("raised"))label+=" · "+get(R.string.group_raised);
            line(row,label,15,ui.ink,false);
            if(call.rtc && !me){
                watch(row,person,"video",R.string.group_watch_video);
                watch(row,person,"screen",R.string.group_watch_screen);
            }
        }
        footer.removeAllViews();
        if(!call.all && call.people.size()<100 && !call.paging)
            button(footer,get(R.string.group_next),false,call::loadMore);
        line(footer,get(R.string.group_partial),14,ui.muted,false);
    }
    private void watch(LinearLayout row,JSONObject person,String kind,int label){
        JSONObject info=person.optJSONObject(kind);
        if(info==null || info.optBoolean("is_paused"))return;
        button(row,format(label,name(person)),false,()->call.watch(person,kind));
    }

    private void routes(){
        if(!call.interactive())return;
        List<CallRoutes.Route> choices=call.audio.routes.options();
        String[] labels=new String[choices.size()];
        int selected=-1;
        for(int i=0;i<choices.size();i++){
            CallRoutes.Route route=choices.get(i);
            labels[i]=Calls.routeName(route);
            if(route.id==call.audio.routes.selectedId())selected=i;
        }
        output=Dialogs.alert(ui.ctx).setTitle(get(R.string.call_audio_output))
                .setSingleChoiceItems(labels,selected,(d,index)->{
                    if(closed || d!=output || !call.interactive() || index<0 || index>=choices.size())return;
                    output=null;
                    d.dismiss();
                    if(!call.audio.routes.select(choices.get(index).id))call.notice(R.string.call_route_failed);
                    call.refresh();
                }).setNegativeButton(get(R.string.ui_cancel),null).create();
        output.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        output.show();
    }

    void close(){
        closed=true;
        if(output!=null)output.dismiss();
        if(video!=null)video.close();
        dialog.dismiss();
    }
}
