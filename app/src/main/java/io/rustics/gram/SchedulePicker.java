package io.rustics.gram;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.text.format.DateFormat;
import java.util.Calendar;
import java.util.Date;

final class SchedulePicker {
    interface Guard { boolean valid(); }
    interface Selection { void send(long seconds); }
    interface Delivery { void send(boolean silent,Long sendAt); }

    static void options(MainActivity host,Guard guard,Delivery delivery){
        Dialogs.alert(host).setNegativeButton(Texts.get(R.string.ui_cancel),null)
            .setItems(new String[]{Texts.get(R.string.ui_send_silently),Texts.get(R.string.ui_send_later)},(d,i)->{
                if(!guard.valid())return;
                if(i==0)delivery.send(true,null);
                else show(host,guard,seconds->delivery.send(false,seconds));
            }).show();
    }

    static void show(MainActivity host,Guard guard,Selection selection){
        show(host,guard,null,selection);
    }

    static void show(MainActivity host,Guard guard,org.json.JSONObject item,Selection selection){
        Calendar initial=Calendar.getInstance();
        long now=initial.getTimeInMillis();
        long previous=item==null?0:item.optJSONObject("state").optLong("send_date");
        if(previous>now/1000 && previous<=now/1000+367L*86400)initial.setTimeInMillis(previous*1000);
        else initial.add(Calendar.MINUTE,10);
        DatePickerDialog date=new DatePickerDialog(host,(picker,year,month,day)->{
            if(!guard.valid())return;
            Dialogs.track(new TimePickerDialog(host,(clock,hour,minute)->{
                if(!guard.valid())return;
                Calendar chosen=Calendar.getInstance();
                chosen.clear();
                chosen.setLenient(false);
                chosen.set(year,month,day,hour,minute);
                long seconds;
                try {seconds=chosen.getTimeInMillis()/1000;}
                catch(IllegalArgumentException ex){
                    host.notice(Texts.get(R.string.ui_this_local_time_does_not_exist_choose));
                    return;
                }
                if(valid(host,seconds))confirm(host,guard,item,selection,seconds,false);
            },initial.get(Calendar.HOUR_OF_DAY),initial.get(Calendar.MINUTE),DateFormat.is24HourFormat(host))).show();
        },initial.get(Calendar.YEAR),initial.get(Calendar.MONTH),initial.get(Calendar.DAY_OF_MONTH));
        date.getDatePicker().setMinDate(now);
        date.getDatePicker().setMaxDate(now+367L*86400000);
        Dialogs.track(date).show();
    }

    private static void confirm(MainActivity host,Guard guard,org.json.JSONObject item,
                                Selection selection,long seconds,boolean changed){
        String displayed=label(host,seconds);
        String message=changed?Texts.get(R.string.ui_schedule_local_time_changed)+"\n\n"+displayed:displayed;
        if(item!=null && item.optBoolean("grouped"))
            message+=Texts.get(R.string.ui_the_time_will_also_change_for_messages);
        Dialogs.alert(host).setTitle(item==null?Texts.get(R.string.ui_send_later_2):Texts.get(R.string.ui_reschedule_sending))
            .setMessage(message)
            .setNegativeButton(Texts.get(R.string.ui_cancel),null)
            .setPositiveButton(item==null?Texts.get(R.string.ui_schedule):Texts.get(R.string.ui_reschedule),(d,i)->{
                if(!guard.valid() || !valid(host,seconds))return;
                if(!displayed.equals(label(host,seconds))){
                    confirm(host,guard,item,selection,seconds,true);
                    return;
                }
                selection.send(seconds);
            }).show();
    }

    private static boolean valid(MainActivity host,long seconds){
        if(inWindow(seconds,System.currentTimeMillis()/1000))return true;
        host.notice(Texts.get(R.string.ui_choose_a_time_between_one_minute_and));
        return false;
    }

    static boolean inWindow(long seconds,long now){
        long delay=seconds-now;
        return delay>=60 && delay<=367L*86400 && seconds<=Integer.MAX_VALUE;
    }

    static String label(MainActivity host,long seconds){
        Date date=new Date(seconds*1000);
        return DateFormat.getMediumDateFormat(host).format(date)+" · "+DateFormat.getTimeFormat(host).format(date);
    }
}
