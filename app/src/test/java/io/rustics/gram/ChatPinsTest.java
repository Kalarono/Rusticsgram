package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ChatPinsTest {
    public static class PinActivity extends ScreenTest.OfflineActivity {
        JSONObject pin;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("pinChat"))pin=Native.obj(fields);
            else super.cmd(command,fields);
        }
    }

    private JSONObject chat() throws Exception {
        return new JSONObject("{\"id\":42,\"title\":\"Alice\",\"positions\":["+
                "{\"list\":{\"@type\":\"chatListMain\"},\"order\":\"100\",\"is_pinned\":false},"+
                "{\"list\":{\"@type\":\"chatListArchive\"},\"order\":\"90\",\"is_pinned\":true},"+
                "{\"list\":{\"@type\":\"chatListFolder\",\"chat_folder_id\":7},\"order\":\"80\",\"is_pinned\":true}]}");
    }

    @Test public void readsOnlyTheActiveListPosition() throws Exception {
        JSONObject chat=chat();
        assertEquals(Boolean.FALSE,ChatPins.state(chat,0));
        assertEquals(Boolean.TRUE,ChatPins.state(chat,-1));
        assertNull(ChatPins.state(chat,7));
        assertEquals("Alice",chat.getString("title"));
    }

    @Test public void refusesStaleOrUnavailablePositions() throws Exception {
        JSONObject chat=chat();
        JSONObject list=new JSONObject("{\"folder\":-1,\"query\":\"\"}");
        assertTrue(ChatPins.canApply(list,chat,-1,true));
        assertFalse(ChatPins.canApply(list,chat,-1,false));
        assertFalse(ChatPins.canApply(list,chat,0,false));
        assertFalse(ChatPins.canApply(list,chat,7,true));
        chat.getJSONArray("positions").getJSONObject(1).put("order","0");
        assertFalse(ChatPins.canApply(list,chat,-1,true));
    }

    @Test public void longPressUsesCurrentListAndRejectsChangedPosition() throws Exception {
        ActivityController<PinActivity> controller=Robolectric.buildActivity(PinActivity.class).setup();
        try {
            PinActivity host=controller.get();
            host.onEvent(Native.obj("event","auth","stage","Ready"));
            JSONObject chat=chat();
            host.onEvent(Native.obj("event","chats","items",new JSONArray().put(chat),"folder",-1,"query",""));
            ListView list=ReflectionHelpers.getField(host,"chatList");
            View row=list.getAdapter().getView(0,null,list);
            TextView title=ReflectionHelpers.getField(row.getTag(),"title");
            assertTrue(title.getText().toString().contains("📌"));
            assertEquals("Alice",((JSONObject)list.getItemAtPosition(0)).getString("title"));
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,0,42));
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            int action=findAction(menu,"Открепить чат");
            assertTrue(action>=0);
            Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(action);
            assertEquals(42,host.pin.optLong("id"));
            assertEquals(-1,host.pin.optLong("folder"));
            assertTrue(host.pin.optBoolean("wasPinned"));

            host.pin=null;
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,0,42));
            menu=ShadowAlertDialog.getLatestAlertDialog();
            action=findAction(menu,"Открепить чат");
            chat.getJSONArray("positions").getJSONObject(1).put("is_pinned",false);
            host.onEvent(Native.obj("event","chats","items",new JSONArray().put(chat),"folder",-1,"query",""));
            Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(action);
            assertNull(host.pin);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void mainListPinsAndAnOldProfileMenuCannotSubmit() throws Exception {
        ActivityController<PinActivity> controller=Robolectric.buildActivity(PinActivity.class).setup();
        try {
            PinActivity host=controller.get();
            host.onEvent(Native.obj("event","auth","stage","Ready"));
            host.onEvent(Native.obj("event","chats","items",new JSONArray().put(chat()),"folder",0,"query",""));
            ListView list=ReflectionHelpers.getField(host,"chatList");
            View row=list.getAdapter().getView(0,null,list);
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,0,42));
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            int action=findAction(menu,"Закрепить чат");
            assertTrue(action>=0);
            Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(action);
            assertFalse(host.pin.optBoolean("wasPinned"));
            assertEquals(0,host.pin.optLong("folder"));

            host.pin=null;
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,0,42));
            menu=ShadowAlertDialog.getLatestAlertDialog();
            action=findAction(menu,"Закрепить чат");
            int epoch=host.client.epoch();
            try {
                ReflectionHelpers.setField(host.client,"epoch",epoch+1);
                Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(action);
                assertNull(host.pin);
            } finally {
                ReflectionHelpers.setField(host.client,"epoch",epoch);
            }
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private int findAction(AlertDialog dialog,String label) {
        for(int i=0;i<dialog.getListView().getCount();i++)
            if(label.contentEquals((CharSequence)dialog.getListView().getItemAtPosition(i)))return i;
        return -1;
    }
}
