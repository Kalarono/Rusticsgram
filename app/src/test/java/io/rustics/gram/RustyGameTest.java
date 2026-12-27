package io.rustics.gram;

import android.app.Dialog;
import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.time.Duration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class RustyGameTest {
    public static class Host extends InterfaceSettingsTest.OfflineActivity {
        int commands;
        @Override void cmd(String command,Object... fields){commands++;}
    }
    private ActivityController<Host> controller;
    private Host host;
    private View icon;
    private Dialog about, game;

    @Before public void setup(){
        // Drive vsync together with the test clock instead of running the entire round in one idle().
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.getSharedPreferences("rusty_round", Context.MODE_PRIVATE).edit().clear().commit();
        AppSettings.preferences(host).edit().remove("accessibility.reduceMotion").commit();
        new AppSettings(host).show(false);
        View link=find(ShadowDialog.getLatestDialog(),R.string.ui_about);
        while(!link.isClickable())link=(View)link.getParent();
        link.performClick();
        about=ShadowDialog.getLatestDialog();
        icon=find(about,R.string.rusty_icon);
        assertNotNull(icon);
        host.commands=0;
    }
    @After public void close(){
        if(game!=null)game.dismiss();
        if(about!=null)about.dismiss();
        controller.pause().stop().destroy();
        ShadowChoreographer.setPaused(false);
    }
    private View find(Dialog d,int label){return find(d.getWindow().getDecorView(),Texts.get(label));}
    private View find(View view,String label){
        if(label.equals(view.getContentDescription())
                || view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private void waitMs(long ms){
        ShadowLooper looper=Shadow.extract(Looper.getMainLooper());
        // A single large clock jump only produces one vsync. Keep gameplay advancing in frames.
        if(ms<=2500)while(ms>=32){looper.idleFor(Duration.ofMillis(32));ms-=32;}
        looper.idleFor(Duration.ofMillis(ms));
    }
    private void taps(int count){
        for(int i=0;i<count;i++){icon.performClick();waitMs(80);}
    }
    private void unlock(){
        taps(5);
        game=ShadowDialog.getLatestDialog();
        assertNotSame(about,game);
        assertTrue(game.isShowing());
        assertNotNull(find(game,R.string.rusty_start));
    }
    private View play(){
        unlock();
        find(game,R.string.rusty_start).performClick();
        waitMs(50);
        View field=find(game,R.string.rusty_controls);
        assertNotNull(field);
        assertFalse(round(field).isEnded());
        assertFalse(round(field).isPaused());
        return field;
    }
    private RustyRound round(View field){return ReflectionHelpers.getField(field,"round");}

    @Test @Config(qualifiers="w640dp-h320dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void shortLandscapeWindowKeepsInstructionsAndStartVisible(){
        unlock();
        waitMs(100);
        for(int label:new int[]{R.string.rusty_intro,R.string.rusty_how,R.string.rusty_reset,
                R.string.rusty_bonus,R.string.rusty_start}){
            View v=find(game,label);
            android.graphics.Rect visible=new android.graphics.Rect();
            assertTrue(Texts.get(label),v.getGlobalVisibleRect(visible));
            assertEquals(Texts.get(label),v.getHeight(),visible.height());
        }
    }

    @Test @Config(qualifiers="w400dp-h200dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void shortSplitScreenHasAReadableScrollAreaAndUnclippedControls(){
        unlock();
        waitMs(100);
        android.graphics.Rect visible=new android.graphics.Rect();
        View how=find(game,R.string.rusty_intro);
        assertTrue("Instructions have no space in split screen",how.getGlobalVisibleRect(visible));
        assertTrue(visible.height()>=16);
        View start=find(game,R.string.rusty_start);
        assertTrue(start.getGlobalVisibleRect(visible));
        assertEquals(start.getHeight(),visible.height());
        start.performClick();
        waitMs(100);
        View field=find(game,R.string.rusty_controls);
        assertTrue(field.getGlobalVisibleRect(visible));
        assertTrue(visible.height()>=90);
        find(game,R.string.rusty_pause).performClick();
        waitMs(100);
        View resume=find(game,R.string.rusty_resume);
        assertTrue(resume.getGlobalVisibleRect(visible));
        assertEquals(resume.getHeight(),visible.height());
    }

    @Test public void changingMotionWhilePlayingKeepsTheRoundAndSwitchesToEconomy(){
        View board=play();
        RustyRound current=round(board);
        AppSettings.preferences(host).edit().putBoolean("accessibility.reduceMotion",true).commit();
        waitMs(70);
        assertTrue(ReflectionHelpers.<Boolean>getField(board,"economy"));
        assertSame(current,round(board));
        assertFalse(current.isPaused());
        assertFalse(current.isEnded());
        game.onWindowFocusChanged(false);
        assertTrue(current.isPaused());
        game.onWindowFocusChanged(true);
        assertTrue(current.isPaused());
    }

    @Test public void onlyFiveRapidTapsUnlockOneOfflineGame(){
        taps(4);
        assertSame(about,ShadowDialog.getLatestDialog());
        waitMs(2500);
        taps(4);
        assertSame(about,ShadowDialog.getLatestDialog());
        taps(1);
        game=ShadowDialog.getLatestDialog();
        assertNotSame(about,game);
        assertNotNull(find(game,R.string.rusty_title));
        assertNotNull(find(game,R.string.rusty_reset));
        taps(5);
        assertSame(game,ShadowDialog.getLatestDialog());
        assertEquals(0,host.commands);
        find(game,R.string.rusty_exit).performClick();
        assertFalse(game.isShowing());
        assertTrue(about.isShowing());
    }

    @Test public void pausingOrBackgroundingFreezesTheRoundUntilExplicitResume(){
        View field=play();
        RustyRound round=round(field);
        waitMs(900);
        assertFalse(round.isEnded());
        assertTrue(round.getTokenCount()>0);
        find(game,R.string.rusty_pause).performClick();
        assertTrue(round.isPaused());
        int remaining=round.getMeter();
        float y=round.getTokenY(0);
        waitMs(6000);
        assertTrue(round.isPaused());
        assertEquals(remaining,round.getMeter());
        assertEquals(y,round.getTokenY(0),0f);
        find(game,R.string.rusty_resume).performClick();
        waitMs(300);
        assertTrue(round.getMeter()<remaining);
        controller.pause().stop();
        remaining=round.getMeter();
        waitMs(60000);
        controller.restart().start().resume().visible();
        waitMs(300);
        assertTrue(round.isPaused());
        assertEquals(remaining,round.getMeter());
        find(game,R.string.rusty_resume).performClick();
        waitMs(250);
        assertFalse(round.isPaused());
    }

    @Test @Config(sdk=23) public void oldDeviceTouchKeyboardAndAccessibilityAllMoveTheCrab(){
        View field=play();
        field.layout(0,0,320,380);
        RustyRound round=round(field);
        long now=SystemClock.uptimeMillis();
        for(int action:new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}){
            MotionEvent event=MotionEvent.obtain(now,now,action,24f,170f,0);
            try{assertTrue(field.dispatchTouchEvent(event));}finally{event.recycle();}
        }
        waitMs(500);
        float left=round.getPlayerX();
        assertTrue(left<250f);
        assertTrue(field.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_RIGHT)));
        waitMs(200);
        float next=round.getPlayerX();
        assertTrue(next>left);
        assertTrue(field.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
        waitMs(200);
        assertTrue(round.getPlayerX()>next);
        assertTrue(field.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
        waitMs(200);
        assertEquals(next,round.getPlayerX(),1f);
    }

    @Test public void reducedMotionHasASlowerLoopAndExitStopsIt(){
        AppSettings.preferences(host).edit().putBoolean("accessibility.reduceMotion",true).commit();
        View field=play();
        RustyRound round=round(field);
        assertTrue(MotionSettings.blocked());
        assertTrue(ReflectionHelpers.<Boolean>getField(field,"economy"));
        waitMs(600);
        assertTrue(round.getMeter()<1000);
        find(game,R.string.rusty_exit).performClick();
        int remaining=round.getMeter();
        waitMs(5000);
        assertEquals(remaining,round.getMeter());
        assertFalse(game.isShowing());
    }

    @Test public void bestScoreIsLocalAndSurvivesAReplayAndReopen(){
        View field=play();
        RustyRound round=round(field);
        waitMs(500);
        round.setTargetX(round.getTokenX(0));
        waitMs(1650);
        assertFalse("ended before record",round.isEnded());
        assertTrue(round.getScore()>0);
        assertEquals("The high score must not wait for a pause or the end of the game",
                round.getScore(),host.getSharedPreferences("rusty_round",Context.MODE_PRIVATE).getInt("record",0));
        find(game,R.string.rusty_pause).performClick();
        int record=host.getSharedPreferences("rusty_round",Context.MODE_PRIVATE).getInt("record",0);
        assertEquals(round.getScore(),record);
        find(game,R.string.rusty_resume).performClick();
        for(int i=0;i<500 && !round.isEnded();i++){
            if(round.getTokenCount()>0)round.setTargetX(round.getTokenX(0)>500?0:1000);
            round.advance(100);
        }
        waitMs(80);
        assertTrue(round.isEnded());
        assertNotNull(find(game,R.string.rusty_over));
        int finalRecord=host.getSharedPreferences("rusty_round",Context.MODE_PRIVATE).getInt("record",0);
        assertTrue(finalRecord>=record);
        assertEquals(round.getScore(),finalRecord);
        find(game,R.string.rusty_again).performClick();
        assertNotSame(round,round(field));
        assertEquals(0,round(field).getScore());
        find(game,R.string.rusty_exit).performClick();
        waitMs(100);
        unlock();
        assertNotNull(find(game.getWindow().getDecorView(),String.valueOf(finalRecord)));
        assertEquals(0,host.commands);
    }
}
