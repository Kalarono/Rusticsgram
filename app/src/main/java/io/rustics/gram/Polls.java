package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

final class Polls {
    private Polls() {}

    static boolean canVote(JSONObject poll) {
        if(poll==null || poll.optBoolean("closed") || poll.optBoolean("restricted"))return false;
        JSONArray options=poll.optJSONArray("options");
        if(options==null || options.length()==0)return false;
        boolean chosen=false;
        for(int i=0;i<options.length();i++){
            JSONObject o=options.optJSONObject(i);
            if(o==null || o.optBoolean("choosing"))return false;
            chosen|=o.optBoolean("chosen");
        }
        return !chosen || poll.optBoolean("revote");
    }

    static boolean validSelection(JSONObject poll,JSONArray choices) {
        if(!canVote(poll) || choices==null)return false;
        JSONArray options=poll.optJSONArray("options");
        TreeSet<Integer> selected=new TreeSet<>(),old=new TreeSet<>();
        for(int i=0;i<choices.length();i++){
            Object value=choices.opt(i);
            if(!(value instanceof Integer) && !(value instanceof Long))return false;
            long index=((Number)value).longValue();
            if(index<0 || index>=options.length() || !selected.add((int)index))return false;
        }
        for(int i=0;i<options.length();i++)if(options.optJSONObject(i).optBoolean("chosen"))old.add(i);
        return (poll.optBoolean("multiple") || selected.size()<=1) && !old.equals(selected);
    }

    static String validateDraft(String question,List<String> options,int correct) {
        if(question==null || question.trim().isEmpty() || length(question.trim())>255)
            return "Введите вопрос до 255 символов";
        if(options==null || options.size()<2 || options.size()>12)return "Нужно от 2 до 12 вариантов";
        for(String o:options)if(o==null || o.trim().isEmpty() || length(o.trim())>100)
            return "Введите каждый вариант до 100 символов";
        if(correct < -1 || correct>=options.size())return "Выберите правильный ответ";
        return null;
    }

    private static int length(String s) { return s.codePointCount(0,s.length()); }

    private static int[] order(JSONObject poll,JSONArray options) {
        JSONArray order=poll.optJSONArray("order");
        if(order==null || order.length()!=options.length())return null;
        int[] result=new int[order.length()];
        boolean[] seen=new boolean[order.length()];
        for(int i=0;i<order.length();i++){
            int index=order.optInt(i,-1);
            if(index<0 || index>=result.length || seen[index])return null;
            seen[index]=true;
            result[i]=index;
        }
        return result;
    }

    private static String label(JSONObject option,boolean results) {
        String s=option.optString("text","Вариант");
        if(option.optBoolean("correct"))s+=" · верный ответ";
        if(results && option.has("percent"))s+=" · "+option.optInt("percent")+"%";
        return s;
    }

    private static boolean current(MainActivity host,Conversation room,long generation,int epoch,
                                   long id,String key) {
        if(!host.showsConversation(room) || host.client.epoch()!=epoch ||
                room.attachmentGeneration()!=generation)return false;
        JSONObject row=room.currentItem(id);
        if(row==null || row.optBoolean("pending") || row.optBoolean("ephemeral") ||
                row.optBoolean("timed") || row.optBoolean("ad"))return false;
        JSONObject poll=row.optJSONObject("poll");
        return poll!=null && !key.isEmpty() && key.equals(poll.optString("key"));
    }

    static boolean open(MainActivity host,Conversation room,JSONObject row) {
        if(row==null)return false;
        JSONObject poll=row.optJSONObject("poll");
        if(poll==null)return false;
        if(row.optBoolean("pending") || row.optBoolean("ephemeral") || row.optBoolean("timed") ||
                row.optBoolean("ad"))return true;
        long id=row.optLong("id"),generation=room.attachmentGeneration();
        int epoch=host.client.epoch();
        String key=poll.optString("key");
        if(id==0 || !current(host,room,generation,epoch,id,key))return true;
        JSONArray options=poll.optJSONArray("options");
        if(options==null)return true;
        int[] order=order(poll,options);
        if(order==null)return true;
        String[] labels=new String[order.length];
        boolean[] selected=new boolean[order.length];
        int checked=-1;
        boolean hasChoice=false;
        for(int i=0;i<order.length;i++){
            JSONObject option=options.optJSONObject(order[i]);
            if(option==null)return true;
            labels[i]=label(option,poll.optBoolean("results"));
            selected[i]=option.optBoolean("chosen");
            if(selected[i]){checked=i;hasChoice=true;}
        }
        Ui ui=host.ui;
        LinearLayout header=ui.col();
        ui.pad(header,20,12);
        boolean anonymous=poll.optBoolean("anonymous");
        header.addView(ui.text(anonymous?"Анонимное голосование":"Ваш голос виден другим",
                14,anonymous?ui.muted:ui.warning,true));
        TextView title=ui.text(poll.optString("question","Опрос"),18,ui.ink,true);
        title.setMaxLines(5);
        title.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
        header.addView(title);
        AlertDialog.Builder builder=new AlertDialog.Builder(host).setCustomTitle(header)
                .setNegativeButton("Закрыть",null);
        if(!canVote(poll)){
            StringBuilder text=new StringBuilder();
            for(int i=0;i<labels.length;i++){
                if(i>0)text.append('\n');
                text.append(selected[i]?"✓ ":"• ").append(labels[i]);
            }
            if(poll.optBoolean("closed"))text.append("\nОпрос закрыт");
            else if(poll.optBoolean("restricted"))text.append('\n').append(poll.optString("reason","Голосование недоступно"));
            else if(hasChoice)text.append("\nГолос уже учтён");
            if(poll.optBoolean("results"))text.append("\nГолосов: ").append(poll.optInt("total"));
            if(!poll.optString("explanation").isEmpty())text.append("\n\n").append(poll.optString("explanation"));
            room.showDialog(builder.setMessage(text.toString()));
            return true;
        }
        if(poll.optBoolean("multiple")){
            builder.setMultiChoiceItems(labels,selected,(d,i,on)->{
                selected[i]=on;
                updateVote((AlertDialog)d,poll,order,selected);
            });
        }else{
            builder.setSingleChoiceItems(labels,checked,(d,i)->{
                for(int j=0;j<selected.length;j++)selected[j]=i==j;
                updateVote((AlertDialog)d,poll,order,selected);
            });
        }
        builder.setPositiveButton("Проголосовать",(d,w)->
                vote(host,room,generation,epoch,id,key,poll,choices(order,selected)));
        if(hasChoice && poll.optBoolean("revote"))
            builder.setNeutralButton("Снять голос",(d,w)->vote(host,room,generation,epoch,id,key,poll,new JSONArray()));
        AlertDialog dialog=room.showDialog(builder);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        return true;
    }

    private static JSONArray choices(int[] order,boolean[] selected) {
        JSONArray result=new JSONArray();
        for(int i=0;i<order.length;i++)if(selected[i])result.put(order[i]);
        return result;
    }

    private static void updateVote(AlertDialog dialog,JSONObject poll,int[] order,boolean[] selected) {
        JSONArray choices=choices(order,selected);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(choices.length()>0 && validSelection(poll,choices));
    }

    private static void vote(MainActivity host,Conversation room,long generation,int epoch,long id,
                             String key,JSONObject poll,JSONArray choices) {
        if(!current(host,room,generation,epoch,id,key) || !validSelection(poll,choices))return;
        host.cmd("votePoll","chat",room.id,"id",id,"generation",generation,"key",key,"options",choices);
    }

    static void compose(MainActivity host,Conversation room) {
        if(!room.canSendPoll())return;
        new Draft(host,room).show();
    }

    private static final class Draft {
        final MainActivity host;
        final Conversation room;
        final long generation,reply;
        final int epoch;
        final EditText question;
        final CheckBox anonymous,multiple,quiz;
        final LinearLayout body,choices;
        final Button add;
        final ArrayList<Choice> options=new ArrayList<>();
        RadioButton correct;

        Draft(MainActivity host,Conversation room) {
            this.host=host;
            this.room=room;
            generation=room.attachmentGeneration();
            reply=room.attachmentReply();
            epoch=host.client.epoch();
            body=new LinearLayout(host);
            body.setOrientation(LinearLayout.VERTICAL);
            int padding=(int)(16*host.getResources().getDisplayMetrics().density);
            body.setPadding(padding,0,padding,0);
            question=new EditText(host);
            question.setHint("Вопрос");
            question.setMinLines(2);
            body.addView(question);
            choices=new LinearLayout(host);
            choices.setOrientation(LinearLayout.VERTICAL);
            body.addView(choices);
            add=new Button(host);
            add.setText("Добавить вариант");
            add.setOnClickListener(v->{if(options.size()<12)addOption();});
            body.addView(add);
            anonymous=new CheckBox(host);
            anonymous.setText("Анонимное голосование");
            anonymous.setChecked(true);
            body.addView(anonymous);
            multiple=new CheckBox(host);
            multiple.setText("Несколько ответов");
            body.addView(multiple);
            quiz=new CheckBox(host);
            quiz.setText("Викторина");
            body.addView(quiz);
            quiz.setOnCheckedChangeListener((v,on)->{
                if(on)multiple.setChecked(false);
                multiple.setEnabled(!on);
                updateOptions();
            });
            addOption();
            addOption();
        }

        private final class Choice {
            final LinearLayout line;
            final EditText text;
            final RadioButton mark;
            final Button remove;
            Choice(int index) {
                line=new LinearLayout(host);
                line.setGravity(android.view.Gravity.CENTER_VERTICAL);
                mark=new RadioButton(host);
                mark.setContentDescription("Правильный ответ");
                mark.setOnClickListener(v->{
                    if(correct!=null && correct!=mark)correct.setChecked(false);
                    correct=mark;
                    mark.setChecked(true);
                });
                line.addView(mark);
                text=new EditText(host);
                text.setSingleLine(true);
                text.setHint("Вариант "+(index+1));
                line.addView(text,new LinearLayout.LayoutParams(0,-2,1));
                remove=new Button(host);
                remove.setText("×");
                remove.setContentDescription("Удалить вариант");
                remove.setOnClickListener(v->{
                    if(options.size()<=2)return;
                    if(correct==mark)correct=null;
                    options.remove(this);
                    choices.removeView(line);
                    updateOptions();
                });
                line.addView(remove);
            }
        }

        private void addOption() {
            Choice item=new Choice(options.size());
            options.add(item);
            choices.addView(item.line);
            updateOptions();
        }

        private void updateOptions() {
            for(int i=0;i<options.size();i++){
                Choice item=options.get(i);
                item.text.setHint("Вариант "+(i+1));
                item.mark.setVisibility(quiz.isChecked()?View.VISIBLE:View.GONE);
                item.remove.setVisibility(options.size()>2?View.VISIBLE:View.GONE);
            }
            add.setEnabled(options.size()<12);
        }

        private boolean current() {
            return host.showsConversation(room) && host.client.epoch()==epoch &&
                    room.sameAttachmentContext(generation,reply) && room.canSendPoll();
        }

        void show() {
            ScrollView scroll=new ScrollView(host);
            scroll.addView(body);
            AlertDialog dialog=room.showDialog(new AlertDialog.Builder(host).setTitle("Новый опрос")
                    .setView(scroll).setNegativeButton("Отмена",null).setPositiveButton("Далее",null));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(!current()){dialog.dismiss();return;}
                String q=question.getText().toString().trim();
                ArrayList<String> values=new ArrayList<>();
                int answer=-1;
                for(int i=0;i<options.size();i++){
                    Choice option=options.get(i);
                    values.add(option.text.getText().toString().trim());
                    if(option.mark==correct)answer=i;
                }
                String error=validateDraft(q,values,quiz.isChecked()?answer:-1);
                if(error==null && quiz.isChecked() && answer<0)error="Выберите правильный ответ";
                if(error!=null){host.notice(error);return;}
                boolean anon=anonymous.isChecked(),multi=multiple.isChecked(),isQuiz=quiz.isChecked();
                int right=answer;
                String destination=room.destination();
                StringBuilder summary=new StringBuilder("Кому — ").append(destination).append('\n')
                        .append(anon?"Анонимное голосование":"Голоса видны другим");
                if(multi)summary.append(" · несколько ответов");
                if(isQuiz)summary.append(" · викторина");
                summary.append("\n\n").append(q);
                for(int i=0;i<values.size();i++)summary.append(isQuiz && i==right?"\n✓ ":"\n• ").append(values.get(i));
                room.showDialog(new AlertDialog.Builder(host).setTitle("Отправить опрос?")
                        .setMessage(summary.toString())
                        .setNegativeButton("Назад",null).setPositiveButton("Отправить",(d,w)->{
                            if(!dialog.isShowing() || !current() || !destination.equals(room.destination()))return;
                            dialog.dismiss();
                            JSONArray opts=new JSONArray(),correctIds=new JSONArray();
                            for(String value:values)opts.put(value);
                            if(isQuiz)correctIds.put(right);
                            host.cmd("sendPoll","chat",room.id,"generation",generation,"reply",reply,
                                    "question",q,"options",opts,"anonymous",anon,"multiple",multi,"correct",correctIds);
                            room.afterExtraSend();
                        }));
            });
        }
    }
}
