package io.rustics.gram;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.text.format.DateFormat;
import java.util.Calendar;
import java.util.Date;

final class SchedulePicker {
    interface Selection { void send(long seconds); }

    static void show(MainActivity host,Conversation room,Selection selection){
        Calendar initial=Calendar.getInstance();
        long now=initial.getTimeInMillis();
        initial.add(Calendar.MINUTE,10);
        DatePickerDialog date=new DatePickerDialog(host,(picker,year,month,day)->{
            if(!host.canAttach(room))return;
            new TimePickerDialog(host,(clock,hour,minute)->{
                if(!host.canAttach(room))return;
                Calendar chosen=Calendar.getInstance();
                chosen.clear();
                chosen.setLenient(false);
                chosen.set(year,month,day,hour,minute);
                long seconds;
                try {seconds=chosen.getTimeInMillis()/1000;}
                catch(IllegalArgumentException ex){
                    host.notice("Такого местного времени нет. Выберите другое время");
                    return;
                }
                if(!valid(host,seconds))return;
                new AlertDialog.Builder(host).setTitle("Отправить позже?")
                    .setMessage(label(host,seconds))
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Запланировать",(d,i)->{
                        if(host.canAttach(room) && valid(host,seconds))selection.send(seconds);
                    }).show();
            },initial.get(Calendar.HOUR_OF_DAY),initial.get(Calendar.MINUTE),DateFormat.is24HourFormat(host)).show();
        },initial.get(Calendar.YEAR),initial.get(Calendar.MONTH),initial.get(Calendar.DAY_OF_MONTH));
        date.getDatePicker().setMinDate(now);
        date.getDatePicker().setMaxDate(now+367L*86400000);
        date.show();
    }

    private static boolean valid(MainActivity host,long seconds){
        long delay=seconds-System.currentTimeMillis()/1000;
        if(delay>=60 && delay<=367L*86400 && seconds<=Integer.MAX_VALUE)return true;
        host.notice("Выберите время от одной минуты до 367 дней вперёд");
        return false;
    }

    static String label(MainActivity host,long seconds){
        Date date=new Date(seconds*1000);
        return DateFormat.getMediumDateFormat(host).format(date)+" · "+DateFormat.getTimeFormat(host).format(date);
    }
}
