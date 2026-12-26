package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w320dp-h640dp-mdpi")
public class MessageActionsTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject pin, media;
        @Override void cmd(String command,Object... fields){
            if(command.equals("pinMessage"))pin=obj(fields);
            else if(command.equals("sharedMedia"))media=obj(fields);
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private ListView list;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        history(3,new JSONArray().put(obj("id",12,"text","Первое")).put(obj("id",23,"text","Второе")));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    private void history(int generation,JSONArray rows){
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",77,"user",77,"title","Чат","write",true),"items",rows));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        list=ReflectionHelpers.getField(room,"list");
    }

    private void longPress(int position){
        View row=list.getAdapter().getView(position,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,position,list.getItemIdAtPosition(position)));
    }

    private static void choose(String label){
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        ListView choices=menu.getListView();
        for(int i=0;i<choices.getCount();i++){
            if(label.equals(choices.getItemAtPosition(i).toString())){
                Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(i);
                return;
            }
        }
        fail("Missing item: "+label);
    }

    private static View find(View v,String label){
        if(label.contentEquals(String.valueOf(v.getContentDescription()))
                || v instanceof TextView && label.contentEquals(((TextView)v).getText()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private void tap(String label){
        View v=find(host.getWindow().getDecorView(),label);
        assertNotNull(label,v);
        assertTrue(v.performClick());
    }

    @Test public void privatePinRequiresConfirmationAndStaleUnpinDoesNothing(){
        longPress(1);
        choose("Закрепить");
        assertNull(host.pin);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(host.pin.optBoolean("pinned"));
        assertTrue(host.pin.optBoolean("onlySelf"));
        assertEquals(12,host.pin.optLong("id"));
        assertEquals(3,host.pin.optInt("generation"));
        host.pin=null;
        JSONArray pinned=new JSONArray().put(obj("id",12,"text","Первое","pinned",true));
        history(3,pinned);
        longPress(1);
        choose("Открепить");
        AlertDialog outdated=ShadowAlertDialog.getLatestAlertDialog();
        history(4,pinned);
        outdated.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.pin);
    }

    @Test public void opensPinnedMessagesDirectlyFromChatMenu(){
        tap("Действия с чатом");
        choose("Закреплённые сообщения");
        assertEquals("pinned",host.media.optString("category"));
        assertEquals(77,host.media.optLong("chat"));
        assertEquals(3,host.media.optLong("generation"));
    }
}
