package io.rustics.gram;

import android.app.AlertDialog;
import android.text.format.DateUtils;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Notification exceptions for the currently displayed chat or forum topic. */
final class ChatAlerts {
    private static final AtomicLong TOKENS=new AtomicLong();
    private final MainActivity host;
    private Conversation room;
    private long generation, topic, token;
    private String expected="";
    private AlertDialog dialog;

    ChatAlerts(MainActivity host) { this.host=host; }

    void show(Conversation next) {
        close();
        if(next==null || !next.attachmentOptionsAllowed() || !host.showsConversation(next))return;
        room=next;
        generation=next.attachmentGeneration();
        topic=next.attachmentTopic();
        load();
    }

    private boolean current() {
        return room!=null && host.showsConversation(room) && room.attachmentOptionsAllowed()
            && room.attachmentGeneration()==generation && room.attachmentTopic()==topic;
    }

    private String title() {
        return Texts.get(topic==0?R.string.chat_alerts_title:R.string.chat_alerts_topic_title);
    }

    private void command(String action,Object... fields) {
        if(!current())return;
        Object[] args=new Object[10+fields.length];
        Object[] base={"action",action,"chat",room.id,"topic",topic,"generation",generation,"token",token};
        System.arraycopy(base,0,args,0,base.length);
        System.arraycopy(fields,0,args,base.length,fields.length);
        host.cmd("chatAlerts",args);
    }

    private void dismiss() {
        if(dialog!=null) {
            dialog.setOnCancelListener(null);
            dialog.dismiss();
            dialog=null;
        }
    }

    private void present(AlertDialog.Builder builder) {
        dismiss();
        dialog=builder.create();
        dialog.setOnCancelListener(d->close());
        dialog.show();
    }

    private void loading(String stage) {
        token=TOKENS.incrementAndGet();
        expected=stage;
        present(new AlertDialog.Builder(host).setTitle(title())
            .setMessage(Texts.get(R.string.chat_alerts_loading))
            .setNegativeButton(Texts.get(R.string.ui_cancel),(d,i)->close()));
    }

    private void load() {
        if(!current()) { close(); return; }
        loading("settings");
        command("load");
    }

    void close() {
        if(current() && token!=0)command("close");
        dismiss();
        room=null; token=0; expected="";
    }

    void event(JSONObject e) {
        if(!current() || e.optLong("chat")!=room.id || e.optLong("topic")!=topic
                || e.optLong("generation")!=generation || e.optLong("token")!=token
                || !expected.equals(e.optString("stage")))return;
        expected="";
        if(!e.optBoolean("ok")) {
            present(new AlertDialog.Builder(host).setTitle(title())
                .setMessage(Texts.get(R.string.chat_alerts_error))
                .setPositiveButton(Texts.get(R.string.chat_alerts_retry),(d,i)->load())
                .setNegativeButton(Texts.get(R.string.ui_close),(d,i)->close()));
            return;
        }
        if("saved".equals(e.optString("stage"))) {
            Toast.makeText(host,Texts.get(R.string.chat_alerts_saved),Toast.LENGTH_SHORT).show();
            load();
            return;
        }
        String mute=e.optString("mute"), preview=e.optString("preview");
        String muteName=muteName(mute,e.optLong("muteFor"));
        String previewName=previewName(preview);
        if(muteName==null || previewName==null) { close(); return; }
        present(new AlertDialog.Builder(host).setTitle(title())
            .setItems(new String[]{Texts.get(R.string.chat_alerts_mute)+"\n"+muteName,
                Texts.get(R.string.chat_alerts_preview)+"\n"+previewName},(d,i)->{
                if(!current())return;
                if(i==0)chooseMute(mute); else choosePreview(preview);
            }).setNegativeButton(Texts.get(R.string.ui_close),(d,i)->close()));
    }

    private String muteName(String value,long seconds) {
        switch(value) {
            case "default":return Texts.get(R.string.chat_alerts_default);
            case "on":return Texts.get(R.string.chat_alerts_muted);
            case "off":return Texts.get(R.string.chat_alerts_enabled);
            case "hour":return Texts.get(R.string.chat_alerts_hour);
            case "day":return Texts.get(R.string.chat_alerts_day);
            case "custom":return Texts.get(R.string.chat_alerts_remaining)+" "+DateUtils.formatElapsedTime(Math.max(0,seconds));
            default:return null;
        }
    }

    private String previewName(String value) {
        switch(value) {
            case "default":return Texts.get(R.string.chat_alerts_default);
            case "on":return Texts.get(R.string.chat_alerts_show);
            case "off":return Texts.get(R.string.chat_alerts_hide);
            default:return null;
        }
    }

    private void chooseMute(String selected) {
        String[] values={"off","hour","day","on","default"};
        String[] labels={muteName("off",0),muteName("hour",0),muteName("day",0),
            muteName("on",0),muteName("default",0)};
        choose(Texts.get(R.string.chat_alerts_mute),"mute",selected,values,labels);
    }

    private void choosePreview(String selected) {
        String[] values={"on","off","default"};
        String[] labels={previewName("on"),previewName("off"),previewName("default")};
        choose(Texts.get(R.string.chat_alerts_preview),"preview",selected,values,labels);
    }

    private void choose(String title,String field,String selected,String[] values,String[] labels) {
        int checked=-1;
        for(int i=0;i<values.length;i++)if(values[i].equals(selected))checked=i;
        present(new AlertDialog.Builder(host).setTitle(title).setSingleChoiceItems(labels,checked,(d,i)->{
            String value=values[i], label=labels[i];
            present(new AlertDialog.Builder(host).setTitle(title).setMessage(label)
                .setPositiveButton(Texts.get(R.string.ui_confirm),(confirm,which)->{
                    if(!current())return;
                    loading("saved");
                    command("set","field",field,"value",value);
                }).setNegativeButton(Texts.get(R.string.ui_cancel),(cancel,which)->load()));
        }).setNegativeButton(Texts.get(R.string.ui_cancel),(d,i)->load()));
    }
}
