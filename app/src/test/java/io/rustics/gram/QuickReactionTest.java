package io.rustics.gram;

import android.app.AlertDialog;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.util.concurrent.TimeUnit;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class QuickReactionTest {
    public static class Host extends MessageActionsTest.Host {
        int count;
        JSONObject gesture;
        @Override void cmd(String command,Object... fields){
            if("quickReaction".equals(command)){gesture=obj(fields);count++;}
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private ListView list;
    private Ui.Rows rows;
    private long time=100;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        show(12,3);
    }
    @After public void stop(){controller.pause().stop().destroy();}

    private void show(long id,long generation){
        history(obj("id",id,"text","Сообщение"),generation);
    }
    private void history(JSONObject row,long generation){
        host.onEvent(obj("event","history","generation",generation,"chat",
                obj("id",77,"user",77,"title","Чат","write",true),"items",new JSONArray().put(row)));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        list=ReflectionHelpers.getField(room,"list");
        rows=ReflectionHelpers.getField(room,"rows");
    }
    private void enable(){
        AppSettings.preferences(host).edit().putString("chat.quickReaction","🔥").apply();
    }

    private void capture(int action,float x,float y,long duration){
        MotionEvent e=MotionEvent.obtain(time,time+duration,action,x,y,0);
        int[] at=new int[2];list.getLocationOnScreen(at);
        e.offsetLocation(-at[0],-at[1]);
        try{rows.captureTap(e);}finally{e.recycle();}
    }

    private void single(){
        ShadowLooper.idleMainLooper();
        View view=list.getChildAt(1-list.getFirstVisiblePosition());
        assertNotNull(view);
        TextView text=view.getTag()==null?null:ReflectionHelpers.getField(view.getTag(),"preview");
        View target=text!=null && text.isShown()?text:view;
        int[] at=new int[2];target.getLocationOnScreen(at);
        float x=at[0]+target.getWidth()/2f,y=at[1]+target.getHeight()/2f;
        click(view,x,y);
    }

    private void click(View view,float x,float y){
        capture(MotionEvent.ACTION_DOWN,x,y,0);
        capture(MotionEvent.ACTION_UP,x,y,35);
        assertTrue(list.performItemClick(view,1,rows.getItemId(0)));
        time+=135;
    }

    private static View find(View view,String label){
        if(view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private void chooseSetting(String emoji){
        new AppSettings(host).show(true);
        AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
        View row=find(settings.getWindow().getDecorView(),"Быстрая реакция");
        assertNotNull(row);
        ((View)row.getParent()).performClick();
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        ListView options=picker.getListView();
        for(int i=0;i<options.getCount();i++){
            if(options.getItemAtPosition(i).toString().startsWith(emoji)){
                Shadow.<ShadowAlertDialog>extract(picker).clickOnItem(i);
                ShadowAlertDialog.getLatestAlertDialog().dismiss();
                return;
            }
        }
        fail("No choice for "+emoji);
    }

    @Test @Config(sdk={23,34}) public void disabledByDefaultAndChosenEmojiIsSavedAndCanBeDisabled(){
        single();single();
        assertNull(host.gesture);
        chooseSetting("🔥");
        single();
        assertNull(host.gesture);
        single();
        assertEquals(1,host.count);
        assertEquals("🔥",host.gesture.optString("emoji"));
        assertEquals(77,host.gesture.optLong("chat"));
        assertEquals(12,host.gesture.optLong("id"));
        assertEquals(3,host.gesture.optLong("generation"));
        chooseSetting("Выключена");
        single();single();
        assertEquals(1,host.count);
    }

    @Test public void resetOnDragKeyboardLongPressRefreshAndSelection(){
        enable();
        single();
        capture(MotionEvent.ACTION_DOWN,8,12,0);
        capture(MotionEvent.ACTION_MOVE,9,180,25);
        capture(MotionEvent.ACTION_UP,9,180,40);
        time+=100;
        single();
        assertEquals("drag",0,host.count);
        show(12,4);
        focus();
        single();
        assertEquals("refresh",0,host.count);
        list.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_CENTER));
        single();
        assertEquals("keyboard",0,host.count);
        View row=list.getAdapter().getView(1,null,list);
        list.getOnItemLongClickListener().onItemLongClick(list,row,1,12);
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        ListView options=menu.getListView();
        int select=-1;
        for(int i=0;i<options.getCount();i++)if("Выбрать".equals(options.getItemAtPosition(i).toString()))select=i;
        assertTrue(select>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(select);
        single();
        assertEquals("selection",0,host.count);
        single();
        assertEquals(0,host.count);
    }

    @Test public void stoppingAFlingIsNotTheFirstTap(){
        enable();
        AbsListView.OnScrollListener listener=Shadow.<org.robolectric.shadows.ShadowListView>extract(list).getOnScrollListener();
        listener.onScrollStateChanged(list,AbsListView.OnScrollListener.SCROLL_STATE_FLING);
        single();
        listener.onScrollStateChanged(list,AbsListView.OnScrollListener.SCROLL_STATE_IDLE);
        single();
        assertNull(host.gesture);
        single();
        assertEquals(1,host.count);
    }

    @Test public void touchExplorationAndAccountSwitchCannotSendReactions(){
        enable();
        android.view.accessibility.AccessibilityManager manager=host.getSystemService(android.view.accessibility.AccessibilityManager.class);
        org.robolectric.shadows.ShadowAccessibilityManager settings=Shadow.extract(manager);
        boolean enabled=manager.isEnabled(),exploring=manager.isTouchExplorationEnabled();
        boolean switching=ReflectionHelpers.getField(host.client,"switching");
        try{
            settings.setEnabled(true);
            settings.setTouchExplorationEnabled(true);
            single();single();
            assertEquals(0,host.count);
            settings.setTouchExplorationEnabled(false);
            ReflectionHelpers.setField(host.client,"switching",true);
            single();single();
            assertEquals(0,host.count);
        }finally{
            ReflectionHelpers.setField(host.client,"switching",switching);
            settings.setTouchExplorationEnabled(exploring);
            settings.setEnabled(enabled);
        }
    }

    @Test public void cannotUseTouchOnDocumentsServiceRowsOrDisappearingMessages(){
        enable();
        history(obj("id",12,"text","File","media",obj("kind","document","file",42)),3);
        single();single();
        assertNotNull(host.openedMedia);
        for(String flag:new String[]{"pending","timed","ephemeral","ad"}){
            history(obj("id",12,"text","SMS",flag,true),3);
            single();single();
        }
        assertEquals(0,host.count);
    }

    private void focus(){
        ShadowLooper.idleMainLooper();
        assertTrue(list.requestFocusFromTouch());
        list.setSelection(1);
        ShadowLooper.idleMainLooper();
        assertNotNull(list.getSelectedView());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void directLinkClicksAreNeverConsumedAndTalkBackCannotReuseTouch(){
        enable();
        history(obj("id",12,"text","адрес","entities",new JSONArray().put(obj("offset",0,"length",5,
                "type",obj("@type","textEntityTypeTextUrl","url","https://example.org")))),4);
        focus();
        View row=list.getSelectedView();
        TextView link=(TextView)find(row,"адрес");
        int[] location=new int[2];link.getLocationOnScreen(location);
        float x=location[0]+link.getTotalPaddingLeft()+link.getLayout().getLineWidth(0)/2;
        float y=location[1]+link.getTotalPaddingTop()+link.getLayout().getLineBottom(0)/2;
        for(int i=0;i<2;i++){
            capture(MotionEvent.ACTION_DOWN,x,y,0);
            capture(MotionEvent.ACTION_UP,x,y,20);
            time+=100;
            list.performItemClick(row,1,12);
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(confirm!=null && confirm.isShowing());
            confirm.dismiss();
        }
        show(12,5);
        focus();
        single();
        capture(MotionEvent.ACTION_DOWN,8,12,0);
        capture(MotionEvent.ACTION_UP,8,12,20);
        list.getSelectedView().performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null);
        assertEquals(0,host.count);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void unrelatedHistoryRefreshKeepsACompleteTapButNeverTargetsNewText(){
        enable();
        single();
        show(12,3);
        single();
        assertEquals(1,host.count);
        single();
        history(obj("id",12,"text","Обновлено"),3);
        single();
        assertEquals(1,host.count);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void dateAndEmptySpaceAreNotPartOfTheMessageText(){
        enable();
        history(obj("id",12,"text","Сообщение","date",1690051200),3);
        focus();
        View row=list.getSelectedView();
        View date=ReflectionHelpers.getField(row.getTag(),"dateChip");
        assertTrue(date.isShown());
        int[] at=new int[2];date.getLocationOnScreen(at);
        for(int i=0;i<2;i++)click(row,at[0]+date.getWidth()/2f,at[1]+date.getHeight()/2f);
        assertEquals("date",0,host.count);
        row.getLocationOnScreen(at);
        for(int i=0;i<2;i++)click(row,at[0]+row.getWidth()-2,at[1]+row.getHeight()-5);
        assertEquals("margin",0,host.count);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void twoRealTouchesTravelThroughListViewWithoutAnExtraTap(){
        enable();
        focus();
        View row=list.getSelectedView();
        View text=find(row,"Сообщение");
        int[] at=new int[2],origin=new int[2];
        text.getLocationOnScreen(at);list.getLocationOnScreen(origin);
        float x=at[0]+text.getWidth()/2f,y=at[1]+text.getHeight()/2f;
        assertEquals("position",1,list.pointToPosition((int)x-origin[0],(int)y-origin[1]));
        ShadowLooper looper=Shadow.extract(Looper.getMainLooper());
        for(int i=0;i<2;i++){
            long now=SystemClock.uptimeMillis();
            MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,x,y,0);
            down.offsetLocation(-origin[0],-origin[1]);
            list.dispatchTouchEvent(down);down.recycle();
            looper.idleFor(35,TimeUnit.MILLISECONDS);
            MotionEvent up=MotionEvent.obtain(now,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,x,y,0);
            up.offsetLocation(-origin[0],-origin[1]);
            list.dispatchTouchEvent(up);up.recycle();
            looper.idleFor(110,TimeUnit.MILLISECONDS);
        }
        assertEquals(1,host.count);
    }
}
