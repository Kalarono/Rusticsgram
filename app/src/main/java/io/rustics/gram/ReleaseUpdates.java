package io.rustics.gram;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** This screen and its network code never need a Telegram client. */
public class ReleaseUpdates extends Activity {
    private Ui ui;
    private LinearLayout content;

    @Override protected void attachBaseContext(Context base){
        applyOverrideConfiguration(AppSettings.configuration(base));
        super.attachBaseContext(base);
    }

    private TextView label(int id,int size,boolean heading){
        TextView view=ui.text(Texts.get(id),size,heading?ui.ink:ui.muted,heading);
        ui.pad(view,0,6);
        content.addView(view,Ui.FILL,Ui.WRAP);
        return view;
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        ui=new Ui(this);
        ScrollView scroll=new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(ui.surface);
        content=ui.col();
        ui.pad(content,18,16);
        scroll.addView(content,Ui.FILL,Ui.WRAP);
        setContentView(scroll);
        setTitle(Texts.get(R.string.update_title));
        label(R.string.update_title,23,true);
        label(R.string.update_intro,15,false);
        content.addView(ui.button(Texts.get(R.string.ui_close),false,this::finish),Ui.FILL,Ui.WRAP);
    }
}
