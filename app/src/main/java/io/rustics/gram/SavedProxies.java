package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** An account-local TDLib proxy list. Row actions take an ID, never credentials. */
final class SavedProxies {
    private static final AtomicLong SERIAL=new AtomicLong();
    private static final int PAGE=12;
    private final MainActivity host;
    private AlertDialog dialog,confirmation;
    private LinearLayout content;
    private ScrollView scroll;
    private int slot,epoch,offset;
    private long token,revision,view;
    private boolean waiting;
    private JSONArray rows;
    private String operation;

    SavedProxies(MainActivity host){this.host=host;}

    void show(String server,String port,String secret){
        close();
        slot=host.client.slot();
        epoch=host.client.epoch();
        if(!host.connectionScope(slot,epoch))return;
        scroll=new ScrollView(host);
        Ui ui=host.ui;
        content=ui.col();
        content.setBackgroundColor(ui.surface);
        ui.pad(content,20,16);
        scroll.addView(content,FILL,WRAP);
        AlertDialog current=new AlertDialog.Builder(host).setView(scroll).create();
        dialog=current;
        secure(current);
        current.setOnDismissListener(d->{if(dialog==current)close();});
        current.show();
        offset=0;
        token=SERIAL.incrementAndGet();
        operation=server==null?"list":"save";
        busy(server==null?Texts.get(R.string.ui_loading_list):Texts.get(R.string.ui_saving_proxy));
        if(server==null)host.cmd("savedProxies","action","list","token",token);
        else host.cmd("savedProxies","action","save","token",token,"host",server,"port",port,"secret",secret);
    }

    private static void secure(AlertDialog dialog){
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private boolean valid(long current){
        return view==current && dialog!=null && dialog.isShowing() && host.connectionScope(slot,epoch);
    }

    void close(){
        if(dialog==null)return;
        long old=token;
        token=0;
        view++;
        AlertDialog previous=dialog;
        dialog=null;
        if(confirmation!=null){confirmation.dismiss();confirmation=null;}
        previous.dismiss();
        content=null;
        scroll=null;
        rows=null;
        if(old>0 && host.connectionScope(slot,epoch))host.cmd("savedProxies","action","close","token",old);
    }

    private void heading(String title,String message){
        view++;
        Ui ui=host.ui;
        content.removeAllViews();
        scroll.scrollTo(0,0);
        content.addView(ui.text(title,20,ui.ink,true),FILL,WRAP);
        if(!message.isEmpty()){
            ui.gap(content,10);
            TextView status=ui.text(message,15,ui.muted,false);
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            content.addView(status,FILL,WRAP);
        }
        ui.gap(content,12);
    }

    private void button(String text,Runnable run){
        long current=view;
        Button button=host.ui.button(text,false,()->{if(valid(current))run.run();});
        button.setSingleLine(false);
        button.setHorizontallyScrolling(false);
        button.setMaxLines(Integer.MAX_VALUE);
        content.addView(button,FILL,WRAP);
    }

    private void busy(String text){
        waiting=true;
        heading(Texts.get(R.string.ui_saved_proxies),text);
        button(Texts.get(R.string.ui_close),this::close);
    }

    private static String label(JSONObject row){
        String server=row.optString("server");
        if(server.contains(":") && !server.startsWith("["))server="["+server+"]";
        return row.optString("kind")+" · "+server+":"+row.optInt("port");
    }

    void event(JSONObject event){
        if(!waiting || dialog==null || event.optLong("token")!=token)return;
        if(!valid(view)){close();return;}
        waiting=false;
        revision=event.optLong("revision");
        rows=event.optJSONArray("items");
        if(rows==null)rows=new JSONArray();
        String reason=event.optString("reason"),status="";
        if(!reason.isEmpty())status=ConnectionDiagnostics.reason(reason);
        else if("save".equals(operation))status=Texts.get(R.string.ui_proxy_saved_connection_method_unchanged);
        else if("ping".equals(operation) && !event.isNull("ms")){
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row!=null && row.optLong("id")==event.optLong("id")){
                    status=label(row)+Texts.get(R.string.ui_latency_to_telegram)+event.optLong("ms")+Texts.get(R.string.ui_ms);
                    break;
                }
            }
        }
        list(status);
    }

    private void list(String status){
        if(offset>=rows.length())offset=Math.max(0,((rows.length()-1)/PAGE)*PAGE);
        if(status.isEmpty() && rows.length()==0)status=Texts.get(R.string.ui_this_account_has_no_saved_proxies_yet);
        heading(Texts.get(R.string.ui_saved_proxies),status);
        for(int i=offset;i<Math.min(rows.length(),offset+PAGE);i++){
            JSONObject row=rows.optJSONObject(i);
            if(row!=null)button((row.optBoolean("active")?Texts.get(R.string.ui_enabled):"")+label(row),()->choose(row));
        }
        if(offset>0)button(Texts.get(R.string.ui_previous_2),()->{offset-=PAGE;list("");});
        if(offset+PAGE<rows.length())button(Texts.get(R.string.ui_next_3),()->{offset+=PAGE;list("");});
        button(Texts.get(R.string.ui_refresh),()->show(null,null,null));
        button(Texts.get(R.string.ui_add_proxy),host::proxy);
        button(Texts.get(R.string.ui_close),this::close);
    }

    private void choose(JSONObject row){
        boolean active=row.optBoolean("active"),web="Web".equals(row.optString("kind"));
        heading(label(row),web?ConnectionDiagnostics.reason("unsupported"):active?Texts.get(R.string.ui_enabled_2):Texts.get(R.string.ui_not_in_use));
        if(!web)button(Texts.get(R.string.ui_check),()->act(row,"ping"));
        if(active || !web)button(active?Texts.get(R.string.ui_disconnect):Texts.get(R.string.ui_enable),()->act(row,active?"disable":"enable"));
        button(Texts.get(R.string.ui_delete),()->{
            long current=view;
            confirmation=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_remove_proxy))
                .setMessage(label(row)+(active?Texts.get(R.string.ui_telegram_will_switch_to_a_direct_connection):""))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_delete),(d,w)->{
                    if(valid(current) && confirmation==d)act(row,"remove");
                }).create();
            secure(confirmation);
            confirmation.show();
        });
        button(Texts.get(R.string.ui_back_to_list),()->list(""));
    }

    private void act(JSONObject row,String verb){
        operation=verb;
        busy(verb.equals("ping")?Texts.get(R.string.ui_checking_proxy):Texts.get(R.string.ui_updating_settings));
        host.cmd("savedProxies","action",verb,"id",row.optLong("id"),"token",token,
                "revision",revision,"confirmed",verb.equals("remove"));
    }
}
