package io.rustics.gram;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** Local Easter egg. Its only stored state is a high score shared by this installation. */
final class RustyGame extends Dialog implements Application.ActivityLifecycleCallbacks {
    private static final int NAVY=0xFF08263C, LIGHT=0xFFE8F9FF, MINT=0xFF77F3DB, GOLD=0xFFFFDC7C;
    private final Activity host;
    private final Ui ui;
    private final SharedPreferences scores;
    private final RustyBoard board;
    private final LinearLayout panel;
    private final ScrollView scroll;
    private final TextView score,level,best,limit,heading,detail,bonus,reset;
    private final Meter meter;
    private final ImageButton pause;
    private final Button start;
    private final Runnable motion=this::motionChanged;
    private int record, initialRecord;
    private boolean playing;

    static View.OnClickListener entry(Activity host){
        return new View.OnClickListener(){
            private int count;
            private long first;
            private boolean opened;
            @Override public void onClick(View icon){
                if(opened || !icon.isShown() || host.isFinishing() || host.isDestroyed())return;
                long now=SystemClock.uptimeMillis();
                if(count==0 || now-first>2000){
                    count=0;
                    first=now;
                }
                if(++count<5)return;
                count=0;
                opened=true;
                RustyGame game=new RustyGame(host);
                game.setOnDismissListener(d->opened=false);
                Dialogs.track(game).show();
            }
        };
    }

    private RustyGame(Activity host){
        super(host,android.R.style.Theme_Material_NoActionBar);
        this.host=host;
        setOwnerActivity(host);
        ui=new Ui(host);
        scores=host.getSharedPreferences("rusty_round",Context.MODE_PRIVATE);
        record=Math.max(0,scores.getInt("record",0));
        setCanceledOnTouchOutside(false);
        Window window=getWindow();
        window.setStatusBarColor(NAVY);
        window.setNavigationBarColor(NAVY);
        if((host.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0)
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        GameLayout root=new GameLayout(host);
        root.setBackgroundColor(NAVY);
        if(Build.VERSION.SDK_INT>=30){
            window.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets edges=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                v.setPadding(edges.left,edges.top,edges.right,edges.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        LinearLayout bar=ui.row();
        ImageButton quit=ui.icon(R.drawable.ic_close,Texts.get(R.string.rusty_exit),this::dismiss);
        quit.setColorFilter(LIGHT);
        bar.addView(quit,ui.dp(48),ui.dp(48));
        TextView title=label(Texts.get(R.string.rusty_title),18,LIGHT,true);
        ui.line(title);
        ui.flex(bar,title);
        pause=ui.icon(R.drawable.ic_music_pause,Texts.get(R.string.rusty_pause),this::pause);
        pause.setColorFilter(MINT);
        bar.addView(pause,ui.dp(48),ui.dp(48));
        root.addView(bar,FILL,WRAP);

        LinearLayout stats=ui.row();
        ui.pad(stats,8,2);
        score=stat(stats,R.string.rusty_score,GOLD);
        level=stat(stats,R.string.rusty_level,MINT);
        best=stat(stats,R.string.rusty_record,LIGHT);
        root.addView(stats,FILL,WRAP);
        LinearLayout gauge=ui.row();
        ui.pad(gauge,16,8);
        limit=label("",13,LIGHT,true);
        gauge.addView(limit,WRAP,WRAP);
        gauge.addView(new View(host),ui.dp(10),1);
        meter=new Meter(host);
        gauge.addView(meter,new LinearLayout.LayoutParams(0,ui.dp(10),1));
        root.addView(gauge,FILL,WRAP);

        FrameLayout arena=new FrameLayout(host);
        board=new RustyBoard(host,this::refresh);
        arena.addView(board,FILL,FILL);
        panel=ui.col();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        ui.pad(panel,16,14);
        GradientDrawable bg=ui.rounded(0xF808273D,24);
        bg.setStroke(ui.dp(1),0xFF226079);
        panel.setBackground(bg);
        scroll=new ScrollView(host);
        LinearLayout copy=ui.col();
        copy.setGravity(Gravity.CENTER_HORIZONTAL);
        Badge portrait=new Badge(host);
        copy.addView(portrait,FILL,ui.dp(84));
        heading=label("",21,LIGHT,true);
        copy.addView(heading,FILL,WRAP);
        detail=label("",15,0xFFC9DFEE,false);
        detail.setPadding(0,ui.dp(6),0,ui.dp(5));
        copy.addView(detail,FILL,WRAP);
        reset=label(Texts.get(R.string.rusty_reset),15,MINT,true);
        copy.addView(reset,FILL,WRAP);
        bonus=label("",14,0xFFC9DFEE,false);
        copy.addView(bonus,FILL,WRAP);
        scroll.addView(copy,FILL,WRAP);
        panel.addView(scroll,new LinearLayout.LayoutParams(FILL,WRAP,1));
        LinearLayout actions=ui.col();
        Badge horizontal=new Badge(host);
        horizontal.setVisibility(View.GONE);
        actions.addView(horizontal,FILL,ui.dp(74));
        start=ui.button("",true,this::begin);
        ui.touch(start,MINT,16);
        start.setTextColor(NAVY);
        actions.addView(start,FILL,WRAP);
        panel.addView(actions,FILL,WRAP);
        FrameLayout.LayoutParams box=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.CENTER);
        box.setMargins(ui.dp(14),ui.dp(10),ui.dp(14),ui.dp(10));
        arena.addView(panel,box);
        root.arrange=(width,height)->{
            if(width<=ui.dp(28) || height<=0)return;
            boolean wide=height<ui.dp(330) || (width>=ui.dp(460) && height<ui.dp(485));
            if(wide && stats.getParent()==root){
                root.removeView(stats);
                bar.addView(stats,2,new LinearLayout.LayoutParams(0,WRAP,1.3f));
            }else if(!wide && stats.getParent()==bar){
                bar.removeView(stats);
                root.addView(stats,1,new LinearLayout.LayoutParams(FILL,WRAP));
            }
            title.setVisibility(wide && width<ui.dp(530)?View.GONE:View.VISIBLE);
            box.width=Math.min(ui.dp(wide?680:390),width-ui.dp(28));
            panel.setLayoutParams(box);
            panel.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            panel.setGravity(Gravity.CENTER);
            ui.pad(panel,16,wide?10:14);
            portrait.setVisibility(wide || height<ui.dp(445)?View.GONE:View.VISIBLE);
            if(!wide)portrait.setLayoutParams(new LinearLayout.LayoutParams(FILL,ui.dp(height<ui.dp(550)?56:84)));
            horizontal.setVisibility(wide && height>=ui.dp(270)?View.VISIBLE:View.GONE);
            scroll.setLayoutParams(new LinearLayout.LayoutParams(wide?0:FILL,WRAP,1));
            LinearLayout.LayoutParams buttons=new LinearLayout.LayoutParams(
                    wide?Math.min(ui.dp(186),box.width/3):FILL,WRAP);
            if(wide)buttons.setMarginStart(ui.dp(14));else buttons.topMargin=ui.dp(12);
            actions.setLayoutParams(buttons);
        };
        ui.flex(root,arena);
        setContentView(root);
        window.setLayout(FILL,FILL);
        refresh();
        showPanel();
    }

    private TextView label(String text,int size,int color,boolean bold){
        TextView result=ui.text(text,size,color,bold);
        result.setGravity(Gravity.CENTER);
        return result;
    }

    private TextView stat(LinearLayout row,int name,int color){
        LinearLayout column=ui.col();
        TextView text=label(Texts.get(name),12,0xFFACCCDB,false);
        ui.line(text);
        column.addView(text,FILL,WRAP);
        TextView number=label("0",20,color,true);
        ui.line(number);
        column.addView(number,FILL,WRAP);
        ui.flex(row,column);
        return number;
    }

    private void refresh(){
        RustyRound round=board.current();
        int points=round==null?0:round.getScore();
        if(points>record){
            // Write only a new high score, without waiting for the activity to be paused.
            record=points;
            scores.edit().putInt("record",record).apply();
        }
        int stage=round==null?1:round.getLevel();
        int value=round==null?1000:round.getMeter();
        score.setText(String.valueOf(points));
        best.setText(String.valueOf(record));
        level.setText(String.valueOf(stage));
        limit.setText(format(R.string.rusty_meter,(value+9)/10));
        meter.value(value);
        if(playing && round!=null && round.isEnded())pause();
    }

    private void showPanel(){
        RustyRound round=board.current();
        boolean intro=round==null;
        boolean over=!intro && round.isEnded();
        heading.setText(Texts.get(intro?R.string.rusty_intro:over?R.string.rusty_over:R.string.rusty_paused));
        detail.setText(intro?Texts.get(R.string.rusty_how)
                :format(R.string.rusty_result,round.getScore(),round.getLevel()));
        reset.setVisibility(intro?View.VISIBLE:View.GONE);
        bonus.setText(intro?Texts.get(R.string.rusty_bonus):over?
                (record>initialRecord?Texts.get(R.string.rusty_new_best):format(R.string.rusty_record_value,record))
                :Texts.get(R.string.rusty_paused_note));
        start.setText(Texts.get(intro?R.string.rusty_start:over?R.string.rusty_again:R.string.rusty_resume));
        panel.setVisibility(View.VISIBLE);
        pause.setVisibility(View.INVISIBLE);
        scroll.scrollTo(0,0);
        start.requestFocus();
    }

    private String format(int id,Object... values){
        return String.format(Texts.locale(),Texts.get(id),values);
    }

    private void begin(){
        if(playing || !isShowing())return;
        RustyRound round=board.current();
        if(round==null || round.isEnded()){
            round=new RustyRound(SystemClock.elapsedRealtimeNanos());
            initialRecord=record;
        }
        panel.setVisibility(View.GONE);
        pause.setVisibility(View.VISIBLE);
        playing=true;
        board.start(round);
    }

    private void pause(){
        if(!playing)return;
        playing=false;
        board.stop();
        showPanel();
    }

    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_SPACE && e.getRepeatCount()==0){
            if(playing)pause();else begin();
            return true;
        }
        return super.onKeyDown(key,e);
    }

    private void motionChanged(){board.economy(MotionSettings.blocked());}
    @Override protected void onStart(){
        super.onStart();
        host.getApplication().registerActivityLifecycleCallbacks(this);
        MotionSettings.watch(host,motion);
        motionChanged();
    }
    @Override protected void onStop(){
        pause();
        board.stop();
        MotionSettings.unwatch(motion);
        host.getApplication().unregisterActivityLifecycleCallbacks(this);
        super.onStop();
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused)pause();
    }
    @Override public void onActivityPaused(Activity a){if(a==host)pause();}
    @Override public void onActivityStopped(Activity a){if(a==host)pause();}
    @Override public void onActivityDestroyed(Activity a){if(a==host)dismiss();}
    @Override public void onActivityResumed(Activity a){}
    @Override public void onActivityCreated(Activity a,Bundle b){}
    @Override public void onActivityStarted(Activity a){}
    @Override public void onActivitySaveInstanceState(Activity a,Bundle b){}

    // Choose the arrangement before measuring children. A dialog can change size without recreation.
    private static final class GameLayout extends LinearLayout {
        interface Arrange { void size(int width,int height); }
        Arrange arrange;
        int width,height;
        GameLayout(Context c){super(c);setOrientation(VERTICAL);}
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int w=MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
            int h=MeasureSpec.getSize(heightSpec)-getPaddingTop()-getPaddingBottom();
            if(arrange!=null && (width!=w || height!=h)){
                width=w;
                height=h;
                arrange.size(w,h);
            }
            super.onMeasure(widthSpec,heightSpec);
        }
    }

    private static final class Badge extends View {
        private final RustyArt art=new RustyArt();
        Badge(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onDraw(Canvas c){
            float w=getWidth(), h=getHeight(), span=Math.min(h,w*.35f);
            art.crab(c,w/2,h*.57f,span*1.35f,0,0);
            art.token(c,w/2-span,h*.4f,span*.16f,false);
            art.token(c,w/2+span,h*.6f,span*.16f,true);
        }
    }

    private static final class Meter extends View {
        private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        private int current;
        Meter(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void value(int v){current=v;invalidate();}
        @Override protected void onDraw(Canvas c){
            int w=getWidth(),h=getHeight();
            p.setColor(0xFF20485F);
            c.drawRoundRect(0,0,w,h,h/2f,h/2f,p);
            p.setColor(current<250?0xFFFF815E:MINT);
            c.drawRoundRect(0,0,w*current/1000f,h,h/2f,h/2f,p);
        }
    }
}
