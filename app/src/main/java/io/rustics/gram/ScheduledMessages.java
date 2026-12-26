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
        show(base().setMessage("Загрузка…"));
        host.cmd("scheduledList","chat",room.id,"generation",generation,"token",token);
    }

    void close(){
        token++;
        if(dialog!=null)dialog.dismiss();
        dialog=null;
    }

    private AlertDialog.Builder base(){
        return new AlertDialog.Builder(host).setTitle("Отложенные сообщения").setNegativeButton("Закрыть",null);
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
            host.notice(e.optBoolean("ok")?"Время отправки изменено":"Не удалось перенести отправку. Проверьте список");
            open(generation);
            return;
        }
        if(e.optString("event").equals("scheduledCancelResult")){
            host.notice(e.optBoolean("ok")?"Отправка отменена":"Не удалось отменить отправку. Проверьте список");
            open(generation);
            return;
        }
        JSONArray items=e.optJSONArray("items");
        AlertDialog.Builder list=base().setNeutralButton("Обновить",(d,i)->{
            if(current(request))open(generation);
        });
        if(!e.optBoolean("ok") || items==null)list.setMessage("Не удалось загрузить отложенные сообщения");
        else if(items.length()==0)list.setMessage("Нет отложенных сообщений");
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
                    .setNegativeButton("Назад",(back,which)->{if(current(request))open(generation);})
                    .setPositiveButton("Отменить отправку",(confirm,which)->{
                        if(!current(request))return;
                        show(base().setMessage("Отмена отправки…"));
                        host.cmd("cancelScheduled","chat",room.id,"id",item.optLong("id"),
                            "generation",generation,"token",request);
                    });
                if(item.optBoolean("movable"))detail.setNeutralButton("Перенести",null);
                show(detail);
                if(item.optBoolean("movable")){
                    AlertDialog original=dialog;
                    SchedulePicker.Guard guard=()->current(request) && dialog==original && original.isShowing();
                    original.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                        if(!guard.valid())return;
                        SchedulePicker.show(host,guard,item,seconds->{
                            show(base().setMessage("Перенос отправки…"));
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
            return state.optLong("repeat_period")>0?label+" · с повтором":label;
        }
        if("messageSchedulingStateSendWhenOnline".equals(state.optString("@type")))return "Когда собеседник будет в сети";
        if("messageSchedulingStateSendWhenVideoProcessed".equals(state.optString("@type")))return "После обработки видео";
        return "Отложенное сообщение";
    }
}
