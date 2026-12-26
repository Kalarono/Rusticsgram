package io.rustics.gram;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashMap;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class MediaCache {
    private static long next;
    private final String[][] cacheTypes={
        {"photo",Texts.get(R.string.ui_photos_and_live_photos)},{"video",Texts.get(R.string.ui_video)},{"gif","GIF"},{"audio",Texts.get(R.string.ui_music)},
        {"voice",Texts.get(R.string.ui_voice_messages)},{"round",Texts.get(R.string.ui_video_messages)},{"document",Texts.get(R.string.ui_documents)},
        {"sticker",Texts.get(R.string.ui_stickers)},{"preview",Texts.get(R.string.ui_thumbnails_and_avatars)},{"story",Texts.get(R.string.ui_stories)},{"other",Texts.get(R.string.ui_other)}
    };
    private final MainActivity host;
    private final Ui ui;
    private final AutoDownload downloads;
    private final HashMap<String,CheckBox> choices=new HashMap<>();
    private AlertDialog dialog,child;
    private LinearLayout rows,profiles;
    private Button clear;
    private long token,snapshot;
    private int epoch,slot;
    private JSONObject data;
    private boolean loading;

    MediaCache(MainActivity host,AutoDownload downloads){
        this.host=host;
        this.ui=host.ui;
        this.downloads=downloads;
    }

    void show(){
        close();
        slot=host.client.slot();
        epoch=host.client.epoch();
        ScrollView scroll=new ScrollView(host);
        rows=ui.col();
        ui.pad(rows,16,8);
        scroll.addView(rows,FILL,WRAP);
        dialog=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_data_and_storage)).setView(scroll)
                .setPositiveButton(Texts.get(R.string.ui_done),null).show();
        dialog.setOnDismissListener(d->{if(d==dialog)close();});
        read();
    }

    void close(){
        if(dialog==null)return;
        if(child!=null)child.dismiss();
        child=null;
        dialog.dismiss();
        dialog=null;
        rows=profiles=null;
        choices.clear();
        data=null;
        clear=null;
        if(epoch==host.client.epoch() && slot==host.client.slot())host.cmd("cacheClose","token",token);
        token=0;
    }

    private boolean active(){
        return dialog!=null && dialog.isShowing() && epoch==host.client.epoch() && slot==host.client.slot();
    }

    private void read(){
        if(!active())return;
        token=++next;
        snapshot=0;
        busy(Texts.get(R.string.ui_calculating_cache_size));
        host.cmd("cacheOpen","token",token);
    }

    private void busy(String text){
        loading=true;
        profiles=null;
        rows.removeAllViews();
        choices.clear();
        clear=null;
        text(text,16,ui.ink,false);
    }

    void render(JSONObject event){
        if(!active() || token!=event.optLong("token") || !loading)return;
        if("cacheError".equals(event.optString("event"))){
            loading=false;
            rows.removeAllViews();
            text(event.optString("text"),16,ui.warning,false);
            rows.addView(ui.button(Texts.get(R.string.ui_retry),false,this::read),FILL,WRAP);
            networks();
            return;
        }
        if(event.optLong("snapshot")<=snapshot)return;
        loading=false;
        snapshot=event.optLong("snapshot");
        data=event;
        rows.removeAllViews();
        text(Texts.get(R.string.ui_media_cache_account)+slot,14,ui.accent,true);
        text(bytes(data.optLong("total")),26,ui.ink,true);
        JSONObject items=event.optJSONObject("items");
        if(items!=null)for(String[] type:cacheTypes){
            JSONObject usage=items.optJSONObject(type[0]);
            if(usage==null)continue;
            String title=type[1]+"\n"+bytes(usage.optLong("bytes"))+" · "+files(usage.optLong("count"));
            if(type[0].equals("other")){
                text(title+Texts.get(R.string.ui_not_included_in_manual_clearing),14,ui.muted,false);
                continue;
            }
            CheckBox box=new CheckBox(host);
            SpannableString label=new SpannableString(title);
            int detail=title.indexOf('\n')+1;
            label.setSpan(new ForegroundColorSpan(ui.muted),detail,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            label.setSpan(new RelativeSizeSpan(.9f),detail,title.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            box.setText(label);
            box.setButtonTintList(ColorStateList.valueOf(ui.accent));
            box.setTextColor(ui.ink);
            box.setTextSize(15);
            box.setMinHeight(ui.dp(56));
            ui.pad(box,4,6);
            box.setOnCheckedChangeListener((b,on)->selection(false));
            choices.put(type[0],box);
            rows.addView(box,FILL,WRAP);
        }
        if(!choices.isEmpty()){
            clear=ui.button(Texts.get(R.string.ui_clear_selected),false,()->selection(true));
            rows.addView(clear,FILL,WRAP);
            selection(false);
        }
        limits();
        networks();
    }

    private void text(String label,int size,int color,boolean bold){
        TextView view=ui.text(label,size,color,bold);
        ui.pad(view,8,6);
        rows.addView(view,FILL,WRAP);
    }

    private void selection(boolean confirm){
        if(!active() || loading || clear==null)return;
        long size=0;
        JSONArray types=new JSONArray();
        StringBuilder names=new StringBuilder();
        for(String[] type:cacheTypes){
            CheckBox box=choices.get(type[0]);
            if(box==null || !box.isChecked())continue;
            size+=data.optJSONObject("items").optJSONObject(type[0]).optLong("bytes");
            types.put(type[0]);
            names.append("\n• ").append(type[1]);
        }
        boolean any=types.length()>0;
        String total=bytes(size);
        clear.setEnabled(any);
        clear.setTextColor(any?ui.warning:ui.muted);
        clear.setText(any?Texts.get(R.string.ui_clear)+total:Texts.get(R.string.ui_clear_selected));
        if(confirm && any)confirm(types,total,names);
    }

    private void confirm(JSONArray types,String total,CharSequence names){
        String message=Texts.get(R.string.ui_account)+slot+" · "+total+"\n"+names+
                Texts.get(R.string.ui_local_copies_in_the_telegram_cache_will);
        long current=token,version=snapshot;
        child=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_clear_cache)).setMessage(message)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_clear_2),(d,w)->{
                    if(!active() || d!=child || current!=token || version!=snapshot || loading)return;
                    busy(Texts.get(R.string.ui_clearing_cache));
                    host.cmd("cacheClear","token",token,"snapshot",snapshot,"types",types,"confirmed",true);
                }).show();
        ui.fitActions(child);
        child.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(ui.warning);
    }

    private void limits(){
        text(Texts.get(R.string.ui_automatic_cleanup),14,ui.accent,true);
        limit(Texts.get(R.string.ui_cache_limit),"size",new long[]{0,262144,524288,1048576,2097152},
                new String[]{Texts.get(R.string.ui_default_100_mib),Texts.get(R.string.ui_256_mib),Texts.get(R.string.ui_512_mib),Texts.get(R.string.ui_1_gib),Texts.get(R.string.ui_2_gib)});
        limit(Texts.get(R.string.ui_keep_for),"age",new long[]{0,86400,259200,604800,2592000},
                new String[]{Texts.get(R.string.ui_default_23_hours),Texts.get(R.string.ui_1_day),Texts.get(R.string.ui_3_days),Texts.get(R.string.ui_7_days),Texts.get(R.string.ui_30_days)});
        text(Texts.get(R.string.ui_tdlib_periodically_deletes_old_files_age_is),14,ui.muted,false);
    }

    private void limit(String title,String field,long[] values,String[] labels){
        long value=data.optLong(field);
        int index=-1;
        for(int i=0;i<values.length;i++)if(value==values[i])index=i;
        String summary=index>=0?labels[index]:value+(field.equals("age")?Texts.get(R.string.ui_seconds_suffix):Texts.get(R.string.ui_kib));
        final int selected=index;
        AppSettings.addRow(ui,rows,title,summary,ui.ink,()->{
            if(!active() || loading)return;
            child=new AlertDialog.Builder(host).setTitle(title).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setSingleChoiceItems(labels,selected,(d,i)->{
                        d.dismiss();
                        if(!active() || d!=child || loading || selected==i)return;
                        busy(Texts.get(R.string.ui_saving_limit));
                        host.cmd("cacheLimit","token",token,"snapshot",snapshot,"field",field,"value",values[i]);
                    }).show();
        });
    }

    private void networks(){
        text(Texts.get(R.string.ui_auto_download_attachments),14,ui.accent,true);
        profiles=ui.col();
        rows.addView(profiles,FILL,WRAP);
        refreshProfiles();
        text(Texts.get(R.string.ui_only_for_incoming_messages_on_screen_auto),14,ui.muted,false);
    }

    void refreshProfiles(){
        if(!active() || profiles==null)return;
        profiles.removeAllViews();
        for(boolean wifi:new boolean[]{true,false}){
            AppSettings.addRow(ui,profiles,wifi?"Wi-Fi":Texts.get(R.string.ui_mobile_data),downloads.summary(wifi),ui.ink,
                    ()->downloads.edit(wifi,this::refreshProfiles));
        }
    }

    private static String files(long count){
        return Texts.quantity(R.plurals.cache_files,count);
    }

    static String bytes(long value){
        if(value<1024)return value+Texts.get(R.string.ui_b);
        long unit=1024;
        String suffix=Texts.get(R.string.ui_kib);
        if(value>=1024*1024){unit=1024*1024;suffix=Texts.get(R.string.ui_mib);}
        if(value>=1024L*1024*1024){unit=1024L*1024*1024;suffix=Texts.get(R.string.ui_gib);}
        return (value%unit==0?Long.toString(value/unit):String.format(Texts.locale(),"%.1f",(double)value/unit))+suffix;
    }
}
