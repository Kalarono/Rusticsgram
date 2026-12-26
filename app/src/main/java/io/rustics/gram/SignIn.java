package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** One instance per TDLib authorization prompt, including every QR refresh. */
final class SignIn {
    private final MainActivity host;
    private final Ui ui;
    private final int slot, epoch;
    final long revision;
    private AlertDialog prompt;
    private boolean accepted;

    SignIn(MainActivity host,long revision) {
        this.host=host;
        ui=host.ui;
        this.revision=revision;
        slot=host.client.slot();
        epoch=host.client.epoch();
    }

    boolean current(){
        return host.showsSignIn(this) && host.client.currentConnection(slot,epoch);
    }

    void close(){
        if(prompt!=null){prompt.dismiss();prompt=null;}
    }

    private void show(AlertDialog.Builder builder){
        close();
        prompt=builder.create();
        if(prompt.getWindow()!=null)prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.show();
        ui.fitActions(prompt);
    }

    void confirmPhone(String number){
        if(!current())return;
        show(new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_is_the_number_correct)).setMessage(number)
            .setPositiveButton(Texts.get(R.string.ui_yes_get_code),(d,w)->{
                if(current())host.cmd("auth","value",number,"revision",revision);
            }).setNegativeButton(Texts.get(R.string.ui_edit),null));
    }

    void requestQr(){
        if(current())host.cmd("qrLogin","revision",revision);
    }

    private void confirmCancel(){
        if(!current())return;
        show(new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_cancel_login))
            .setMessage(Texts.get(R.string.ui_telegram_will_reset_the_login_in_this))
            .setNegativeButton(Texts.get(R.string.ui_back),null)
            .setPositiveButton(Texts.get(R.string.ui_cancel_login_2),(d,w)->{
                if(current())host.cmd("cancelLogin","revision",revision,"confirmed",true);
            }));
    }

    void alternate(LinearLayout form,JSONObject event){
        if("WaitRegistration".equals(event.optString("stage")))registration(form,event);
        else {
            JSONArray rows=event.optJSONArray("qr");
            if(valid(rows))form.addView(new QrView(host,rows),FILL,ui.dp(266));
            else form.addView(ui.text(Texts.get(R.string.ui_couldnt_show_code_wait_for_the_update),16,ui.warning,false));
            ui.gap(form,16);
            host.fields(form);
        }
        form.addView(ui.button(Texts.get(R.string.ui_cancel_login_2),false,this::confirmCancel),FILL,WRAP);
    }

    private void registration(LinearLayout form,JSONObject event){
        String terms=event.optString("terms");
        boolean webTerms=event.optBoolean("webTerms");
        if(!webTerms && terms.trim().isEmpty()){
            form.addView(ui.text(Texts.get(R.string.ui_couldnt_get_telegrams_terms_try_logging_in),16,ui.warning,false));
            return;
        }
        int type=InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PERSON_NAME|InputType.TYPE_TEXT_FLAG_CAP_WORDS;
        EditText first=ui.field(Texts.get(R.string.ui_name_2),type,128);
        EditText last=ui.field(Texts.get(R.string.ui_last_name_optional),type,128);
        host.fields(form,first,last);
        TextView status=ui.text(Texts.get(R.string.ui_terms_not_accepted_yet),15,ui.muted,false);
        Runnable read=()->{
            if(!current())return;
            show(new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_telegram_terms_of_service))
                .setMessage(terms).setNegativeButton(Texts.get(R.string.ui_i_dont_accept),(d,w)->{
                    if(!current())return;
                    accepted=false;
                    status.setText(Texts.get(R.string.ui_terms_not_accepted_yet));
                })
                .setPositiveButton(Texts.get(R.string.ui_i_accept),(d,w)->{
                    if(!current())return;
                    accepted=true;
                    status.setText(Texts.get(R.string.ui_terms_accepted));
                }));
        };
        if(webTerms){
            form.addView(ui.button(Texts.get(R.string.ui_terms_on_telegram_org),false,()->{
                if(current())host.openUrl("https://telegram.org/tos");
            }),FILL,WRAP);
            CheckBox agree=check(Texts.get(R.string.ui_i_accept_telegrams_terms),false);
            agree.setOnCheckedChangeListener((box,on)->{if(current())accepted=on;});
            form.addView(agree,FILL,WRAP);
        }else{
            form.addView(ui.button(Texts.get(R.string.ui_read_telegrams_terms),false,read),FILL,WRAP);
            form.addView(status,FILL,WRAP);
        }
        int minimum=event.optInt("minAge");
        CheckBox age=check(Texts.get(R.string.ui_i_am_at_least)+minimum,false);
        if(minimum>0)form.addView(age,FILL,WRAP);
        CheckBox silent=check(Texts.get(R.string.ui_dont_notify_contacts_about_registration),true);
        form.addView(silent,FILL,WRAP);
        ui.gap(form,12);
        form.addView(ui.button(Texts.get(R.string.ui_create_account),true,()->{
            if(!current())return;
            String name=first.getText().toString().trim(),family=last.getText().toString().trim();
            if(name.isEmpty() || name.codePointCount(0,name.length())>64 || family.codePointCount(0,family.length())>64){
                host.notice(Texts.get(R.string.ui_enter_your_first_name_first_and_last));
                return;
            }
            if(!accepted){host.notice(Texts.get(R.string.ui_read_and_accept_telegrams_terms_first));return;}
            if(minimum>0 && !age.isChecked()){host.notice(Texts.get(R.string.ui_confirm_your_age));return;}
            host.cmd("register","revision",revision,"first",name,"last",family,"accepted",true,
                    "ageConfirmed",age.isChecked(),"silent",silent.isChecked());
        }),FILL,WRAP);
        if(!webTerms && event.optBoolean("showPopup"))read.run();
    }

    private CheckBox check(String label,boolean checked){
        CheckBox box=new CheckBox(host);
        box.setTextColor(ui.ink);
        box.setText(label);
        box.setTextSize(16);
        box.setChecked(checked);
        box.setMinHeight(ui.dp(48));
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setSaveEnabled(false);
        return box;
    }

    private static boolean valid(JSONArray rows){
        int n=rows==null?0:rows.length();
        if(n<21 || n>177 || (n-21)%4!=0)return false;
        for(int i=0;i<n;i++){
            String row=rows.optString(i);
            if(row.length()!=n)return false;
            for(int j=0;j<n;j++)if(row.charAt(j)!='0' && row.charAt(j)!='1')return false;
        }
        return true;
    }

    // Whole pixels and a four-module quiet zone keep the code legible at any density.
    private static final class QrView extends View {
        private final JSONArray rows;
        private final Paint ink=new Paint();
        QrView(MainActivity host,JSONArray rows){
            super(host);
            this.rows=rows;
            ink.setColor(Color.BLACK);
            setContentDescription(Texts.get(R.string.ui_qr_code_to_log_in_to_telegram));
            setSaveEnabled(false);
        }
        @Override protected void onDraw(Canvas canvas){
            canvas.drawColor(Color.WHITE);
            int size=rows.length(),unit=Math.min(getWidth(),getHeight())/(size+8);
            int x=(getWidth()-size*unit)/2,y=(getHeight()-size*unit)/2;
            for(int r=0;r<size;r++){
                String bits=rows.optString(r);
                for(int c=0;c<size;c++)if(bits.charAt(c)=='1'){
                    canvas.drawRect(x+c*unit,y+r*unit,x+(c+1)*unit,y+(r+1)*unit,ink);
                }
            }
        }
    }
}
