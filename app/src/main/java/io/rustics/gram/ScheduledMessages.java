package io.rustics.gram;

import android.app.AlertDialog;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;

final class ScheduledMessages {
    private final MainActivity host;
    private final Conversation room;
    private AlertDialog dialog;
    private long generation,token;

    ScheduledMessages(MainActivity host,Conversation room){
        this.host=host;
        this.room=room;
    }

    void open(long generation){
        this.generation=generation;
        token=Math.max(token+1,SystemClock.elapsedRealtimeNanos());
        show(base().setMessage(Texts.get(R.string.ui_loading)));
        host.cmd("scheduledList","chat",room.id,"generation",generation,"token",token);
    }

    void close(){
        token++;
        if(dialog!=null)dialog.dismiss();
        dialog=null;
    }

    private AlertDialog.Builder base(){
        return new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_scheduled_messages)).setNegativeButton(Texts.get(R.string.ui_close),null);
    }

    private void show(AlertDialog.Builder builder){
        if(dialog!=null)dialog.dismiss();
        dialog=builder.show();
        dialog.setOnDismissListener(d->{if(dialog==d)dialog=null;});
    }

    private boolean current(long request){
        return request==token && dialog!=null && host.showsConversation(room);
    }

    void event(JSONObject e){
        long request=e.optLong("token");
        if(!current(request) || e.optLong("generation")!=generation || !dialog.isShowing())return;
        if(e.optString("event").equals("scheduledMoveResult")){
            host.notice(e.optBoolean("ok")?Texts.get(R.string.ui_send_time_changed):Texts.get(R.string.ui_couldnt_reschedule_sending_check_the_list));
            open(generation);
            return;
        }
        if(e.optString("event").equals("scheduledCancelResult")){
            host.notice(e.optBoolean("ok")?Texts.get(R.string.ui_sending_canceled):Texts.get(R.string.ui_couldnt_cancel_sending_check_the_list));
            open(generation);
            return;
        }
        JSONArray items=e.optJSONArray("items");
        AlertDialog.Builder list=base().setNeutralButton(Texts.get(R.string.ui_refresh),(d,i)->{
            if(current(request))open(generation);
        });
        if(!e.optBoolean("ok") || items==null)list.setMessage(Texts.get(R.string.ui_couldnt_load_scheduled_messages));
        else if(items.length()==0)list.setMessage(Texts.get(R.string.ui_no_scheduled_messages));
        else {
            String[] labels=new String[items.length()];
            for(int i=0;i<labels.length;i++){
                JSONObject item=items.optJSONObject(i);
                String text=item.optString("text").replace('\n',' ').replace('\r',' ');
                if(text.codePointCount(0,text.length())>90)text=text.substring(0,text.offsetByCodePoints(0,90))+"…";
                labels[i]=time(item)+"\n"+text;
            }
            list.setItems(labels,(d,i)->{
                if(!current(request))return;
                JSONObject item=items.optJSONObject(i);
                AlertDialog.Builder detail=new AlertDialog.Builder(host).setTitle(time(item)).setMessage(item.optString("text"))
                    .setNegativeButton(Texts.get(R.string.ui_back),(back,which)->{if(current(request))open(generation);})
                    .setPositiveButton(Texts.get(R.string.ui_cancel_sending),(confirm,which)->{
                        if(!current(request))return;
                        show(base().setMessage(Texts.get(R.string.ui_canceling_send)));
                        host.cmd("cancelScheduled","chat",room.id,"id",item.optLong("id"),
                            "generation",generation,"token",request);
                    });
                if(item.optBoolean("movable"))detail.setNeutralButton(Texts.get(R.string.ui_reschedule),null);
                show(detail);
                if(item.optBoolean("movable")){
                    AlertDialog original=dialog;
                    SchedulePicker.Guard guard=()->current(request) && dialog==original && original.isShowing();
                    original.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                        if(!guard.valid())return;
                        SchedulePicker.show(host,guard,item,seconds->{
                            show(base().setMessage(Texts.get(R.string.ui_rescheduling)));
                            host.cmd("reschedule","chat",room.id,"id",item.optLong("id"),
                                "generation",generation,"token",request,"sendAt",seconds);
                        });
                    });
                }
            });
        }
        show(list);
    }

    private String time(JSONObject item){
        JSONObject state=item.optJSONObject("state");
        if(state.optLong("send_date")>0){
            String label=SchedulePicker.label(host,state.optLong("send_date"));
            return state.optLong("repeat_period")>0?label+Texts.get(R.string.ui_recurring):label;
        }
        if("messageSchedulingStateSendWhenOnline".equals(state.optString("@type")))return Texts.get(R.string.ui_when_the_other_person_is_online);
        if("messageSchedulingStateSendWhenVideoProcessed".equals(state.optString("@type")))return Texts.get(R.string.ui_after_video_processing);
        return Texts.get(R.string.ui_scheduled_message);
    }
}
