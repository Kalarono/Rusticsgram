package io.rustics.gram;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.SeekBar;

/** Main-thread, offline game loop. No bitmaps, services, timers or work while paused. */
final class RustyBoard extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path reef=new Path(), light=new Path();
    private final RustyArt art=new RustyArt();
    private final float density;
    private final Runnable changed;
    private final Runnable frame=this::tick;
    private RustyRound round;
    private boolean economy, watching;
    private long lastFrame, flashUntil, animationTime;
    private float arena, left, crabY, direction;

    RustyBoard(Context context,Runnable changed){
        super(context);
        this.changed=changed;
        density=getResources().getDisplayMetrics().density;
        setContentDescription(Texts.get(R.string.rusty_controls));
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
    }

    private boolean running(){return round!=null && !round.isPaused() && !round.isEnded();}

    RustyRound current(){return round;}

    void start(RustyRound next){
        stop();
        round=next;
        round.setPaused(false);
        direction=0;
        flashUntil=0;
        lastFrame=SystemClock.uptimeMillis();
        watching=true;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        requestFocus();
        changed.run();
        queue();
        invalidate();
    }

    void economy(boolean value){
        economy=value;
        if(watching){
            removeCallbacks(frame);
            queue();
        }
        invalidate();
    }

    void stop(){
        watching=false;
        removeCallbacks(frame);
        if(running())round.setPaused(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private void queue(){
        if(!watching || !running())return;
        if(economy)postDelayed(frame,50);
        else postOnAnimation(frame);
    }

    private void tick(){
        if(!watching || round==null || round.isPaused())return;
        long now=SystemClock.uptimeMillis();
        if(now-lastFrame<15 && !round.isEnded()){queue();return;}
        int score=round.getScore(), meter=round.getMeter(), level=round.getLevel();
        float x=round.getPlayerX();
        long elapsed=now-lastFrame;
        lastFrame=now;
        if(!economy)animationTime+=Math.min(elapsed,250);
        round.advance(elapsed);
        direction=Math.signum(round.getPlayerX()-x);
        if(round.getScore()-score==25){
            flashUntil=now+650;
            announceForAccessibility(Texts.get(R.string.rusty_reset_caught));
        }
        if(round.isEnded())watching=false;
        if(round.isEnded() || score!=round.getScore() || level!=round.getLevel()
                || meter/10!=round.getMeter()/10)changed.run();
        invalidate();
        queue();
    }

    @Override protected void onDetachedFromWindow(){
        stop();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        arena=Math.min(w,Math.max(density*164,h*1.95f));
        left=(w-arena)*.5f;
        crabY=h-Math.max(arena*.078f,h*.095f);
        reef.rewind();
        reef.moveTo(0,h*.93f);
        reef.cubicTo(w*.22f,h*.87f,w*.34f,h*1.01f,w*.55f,h*.95f);
        reef.cubicTo(w*.72f,h*.92f,w*.86f,h*.94f,w,h*.89f);
        reef.lineTo(w,h);
        reef.lineTo(0,h);
        reef.close();
        light.rewind();
        for(int i=0;i<4;i++){
            float x=w*(.16f+.28f*i);
            light.moveTo(x,0);
            light.lineTo(x+w*.08f,0);
            light.lineTo(x-w*.08f,h*.78f);
            light.lineTo(x-w*.24f,h*.78f);
            light.close();
        }
        water=new LinearGradient(0,0,0,Math.max(1,h),0xFF105A71,0xFF051E33,Shader.TileMode.CLAMP);
        rays=new LinearGradient(0,0,0,Math.max(1,h*.78f),0x2274F6E2,0x0074F6E2,Shader.TileMode.CLAMP);
    }

    private LinearGradient water,rays;
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        float w=getWidth(), h=getHeight();
        paint.setAlpha(255);
        paint.setShader(water);
        c.drawRect(0,0,w,h,paint);
        paint.setShader(rays);
        c.drawPath(light,paint);
        paint.setShader(null);
        paint.setColor(0xFF064158);
        c.drawPath(reef,paint);
        paint.setStrokeWidth(1.2f*density);
        for(int i=0;i<23;i++){
            float x=(i*89+13)%101*.01f*w;
            float y=((i*43+7)%97)*.01f*h;
            if(!economy && running())y=(y+h-animationTime%16000*h/16000f)%h;
            paint.setColor(i%4==0?0x428BF7EC:0x2368E5E8);
            paint.setStyle(i%4==0?Paint.Style.STROKE:Paint.Style.FILL);
            c.drawCircle(x,y,density*(1+i%4),paint);
        }
        paint.setStyle(Paint.Style.FILL);
        if(round==null)return;
        float unit=arena/RustyRound.WIDTH;
        float radius=Math.max(7*density,unit*(RustyRound.TOKEN_RADIUS+4));
        for(int i=0;i<round.getTokenCount();i++){
            float y=radius+(crabY-radius)*round.getTokenY(i)/RustyRound.PLAYER_Y;
            art.token(c,left+round.getTokenX(i)*unit,y,radius,round.isReset(i));
        }
        float x=left+round.getPlayerX()*unit;
        float width=unit*RustyRound.PLAYER_HALF_WIDTH*2;
        if(!economy && flashUntil>SystemClock.uptimeMillis()){
            paint.setColor(0x5562FFE2);
            c.drawCircle(x,crabY,width*.72f,paint);
        }
        float stride=economy?0:(float)Math.sin(animationTime*.017)*(direction==0?.24f:1f);
        art.crab(c,x,crabY,width,stride,direction);
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(!running() || arena<=0)return false;
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN || action==MotionEvent.ACTION_MOVE || action==MotionEvent.ACTION_UP){
            round.setTargetX((event.getX()-left)*RustyRound.WIDTH/arena);
            if(action==MotionEvent.ACTION_UP)performClick();
        }
        return true;
    }

    @Override public boolean performClick(){super.performClick();return true;}

    private boolean step(int sign){
        if(!running())return false;
        round.setTargetX(round.getPlayerX()+sign*RustyRound.WIDTH*.12f);
        return true;
    }

    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_DPAD_LEFT || key==KeyEvent.KEYCODE_A)return step(-1);
        if(key==KeyEvent.KEYCODE_DPAD_RIGHT || key==KeyEvent.KEYCODE_D)return step(1);
        return super.onKeyDown(key,e);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo node){
        super.onInitializeAccessibilityNodeInfo(node);
        if(!running())return;
        node.setClassName(SeekBar.class.getName());
        node.setScrollable(true);
        node.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT,0,100,Math.round(round.getPlayerX()/10)));
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action,Bundle args){
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)return step(1);
        if(action==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)return step(-1);
        return super.performAccessibilityAction(action,args);
    }
}
