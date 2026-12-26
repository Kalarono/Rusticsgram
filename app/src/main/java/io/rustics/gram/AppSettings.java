package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

final class AppSettings {
    private static final String[] THEMES={"Системная", "Светлая", "Тёмная"};
    private static final String[] MODES={"system", "light", "dark"};
    private static final String[] SIZES={"Компактный", "Стандартный", "Крупный"};
    private static final int[] POINTS={14,16,19};
    private static final int[] SCALES={90,100,110,120};
    private static final String[] SCALE_LABELS={"90%","100%","110%","120%"};

    static SharedPreferences preferences(Context context){
        return context.getSharedPreferences("private",Context.MODE_PRIVATE);
    }

    static int messageSize(Context context){
        return POINTS[sizeIndex(preferences(context))];
    }

    static boolean reduceMotion(Context context){
        return preferences(context).getBoolean("accessibility.reduceMotion",false);
    }

    static boolean openUnread(Context context){
        return preferences(context).getBoolean("chat.openUnread",true);
    }

    static boolean highContrast(Context context){
        return preferences(context).getBoolean("accessibility.highContrast",false);
    }

    static int interfaceScale(Context context){
        return SCALES[scaleIndex(preferences(context))];
    }

    private static int scaleIndex(SharedPreferences prefs){
        int scale=prefs.getInt("ui.scale",100);
        for(int i=0;i<SCALES.length;i++)if(SCALES[i]==scale)return i;
        return 1;
    }

    private static int sizeIndex(SharedPreferences prefs){
        return Math.max(0,Math.min(POINTS.length-1,prefs.getInt("chat.textSize",1)));
    }

    private final MainActivity host;
    private final Ui ui;
    private final SharedPreferences prefs;
    private AlertDialog dialog;
    private LinearLayout rows;

    AppSettings(MainActivity host){
        this.host=host;
        ui=host.ui;
        prefs=preferences(host);
    }

    void show(boolean signedIn){
        ScrollView scroll=new ScrollView(host);
        rows=ui.col();
        ui.pad(rows,12,8);
        scroll.addView(rows,FILL,WRAP);
        section("Оформление");
        row("Тема",THEMES[themeIndex()],this::chooseTheme);
        row("Масштаб интерфейса",SCALE_LABELS[scaleIndex(prefs)],this::chooseScale);
        row("Текст сообщений",SIZES[sizeIndex(prefs)],()->chooseSize(signedIn));
        toggle("Узор в переписке","chat.pattern");
        section("Доступность");
        toggle("Повышенная контрастность","accessibility.highContrast",false);
        hint("Усиливает контраст текста, значков и разделителей.");
        toggle("Уменьшить движение","accessibility.reduceMotion",false);
        hint("Останавливает анимацию стикеров и эмодзи в реакциях.");
        section("Сообщения");
        toggle("Открывать с первого непрочитанного","chat.openUnread",true);
        hint("При входе в чат показывает первое непрочитанное сообщение.");
        toggle("Обрабатывать Markdown","markdown");
        section("Подключение");
        if(signedIn)row("Уведомления и звонки","Способ доставки и разрешения Android",()->{
            dialog.dismiss();
            host.toggleAlerts();
        });
        row("MTProto-прокси","Сервер, порт и секрет",()->{
            dialog.dismiss();
            host.proxy();
        });
        TextView version=ui.text("Rusticsgram "+BuildConfig.VERSION_NAME,13,ui.muted,false);
        ui.pad(version,12,14);
        rows.addView(version,FILL,WRAP);
        dialog=new AlertDialog.Builder(host).setTitle("Настройки").setView(scroll)
                .setPositiveButton("Готово",null).show();
    }

    private int themeIndex(){
        String mode=prefs.getString("theme","system");
        for(int i=1;i<MODES.length;i++)if(MODES[i].equals(mode))return i;
        return 0;
    }

    private void chooseTheme(){
        new AlertDialog.Builder(host).setTitle("Тема")
                .setSingleChoiceItems(THEMES,themeIndex(),(choice,index)->{
                    choice.dismiss();
                    if(index==themeIndex())return;
                    if(host.calls.active()){
                        host.notice("Тему можно сменить после завершения звонка");
                        return;
                    }
                    prefs.edit().putString("theme",MODES[index]).apply();
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton("Отмена",null).show();
    }

    private void chooseSize(boolean signedIn){
        new AlertDialog.Builder(host).setTitle("Текст сообщений")
                .setSingleChoiceItems(SIZES,sizeIndex(prefs),(choice,index)->{
                    prefs.edit().putInt("chat.textSize",index).apply();
                    choice.dismiss();
                    dialog.dismiss();
                    show(signedIn);
                }).setNegativeButton("Отмена",null).show();
    }

    private void chooseScale(){
        new AlertDialog.Builder(host).setTitle("Масштаб интерфейса")
                .setSingleChoiceItems(SCALE_LABELS,scaleIndex(prefs),(choice,index)->{
                    choice.dismiss();
                    if(index==scaleIndex(prefs))return;
                    if(host.calls.active()){
                        host.notice("Масштаб можно изменить после завершения звонка");
                        return;
                    }
                    prefs.edit().putInt("ui.scale",SCALES[index]).apply();
                    dialog.dismiss();
                    host.recreate();
                }).setNegativeButton("Отмена",null).show();
    }

    private void section(String title){
        TextView heading=ui.text(title,13,ui.accent,true);
        ui.pad(heading,12,8);
        rows.addView(heading,FILL,WRAP);
    }

    private void hint(String text){
        TextView summary=ui.text(text,14,ui.muted,false);
        summary.setPadding(ui.dp(12),0,ui.dp(12),ui.dp(8));
        rows.addView(summary,FILL,WRAP);
    }

    private void row(String title,String summary,Runnable action){
        LinearLayout row=ui.col();
        row.setMinimumHeight(ui.dp(56));
        ui.pad(row,12,8);
        ui.touch(row,android.graphics.Color.TRANSPARENT,12);
        row.setFocusable(true);
        row.setContentDescription(title+", "+summary);
        row.addView(ui.text(title,16,ui.ink,true),FILL,WRAP);
        row.addView(ui.text(summary,14,ui.muted,false),FILL,WRAP);
        row.setOnClickListener(v->action.run());
        rows.addView(row,FILL,WRAP);
    }

    private void toggle(String title,String key){
        toggle(title,key,true);
    }

    private void toggle(String title,String key,boolean defaultValue){
        Switch control=new Switch(host);
        control.setText(title);
        control.setSingleLine(false);
        control.setSwitchPadding(ui.dp(8));
        control.setTextSize(16);
        control.setTextColor(ui.ink);
        ui.pad(control,12,8);
        control.setMinimumHeight(ui.dp(52));
        control.setChecked(prefs.getBoolean(key,defaultValue));
        control.setOnCheckedChangeListener((button,checked)->{
            if(key.equals("accessibility.highContrast")){
                if(host.calls.active()){
                    button.setChecked(!checked);
                    host.notice("Контрастность можно изменить после завершения звонка");
                    return;
                }
                prefs.edit().putBoolean(key,checked).apply();
                dialog.dismiss();
                host.recreate();
            }else prefs.edit().putBoolean(key,checked).apply();
        });
        rows.addView(control,FILL,WRAP);
    }
}
