package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w320dp-h640dp-mdpi")
public class ChatFiltersTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject searchCommand;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("chatSearch"))searchCommand=obj(fields);
            else super.cmd(command,fields);
        }
    }
    private ChatSearch open(Host host, boolean secret) {
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Chat","secret",secret?9:0),
            "items",new JSONArray(),"generation",3));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        LinearLayout page=ReflectionHelpers.getField(host,"page");
        ChatSearch search=new ChatSearch(host,room,3,page,secret);
        search.open();
        return search;
    }
    @Test public void datePickerRemembersTheChosenDay() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        ChatSearch search=open(host,false);
        View date=host.findViewById(android.R.id.content).findViewWithTag("chatSearchDate");
        date.performClick();
        android.app.DatePickerDialog picker=(android.app.DatePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
        picker.getDatePicker().updateDate(2020,0,2);
        picker.onClick(picker,AlertDialog.BUTTON_POSITIVE);
        assertTrue(host.searchCommand.optLong("date")>0);
        date.performClick();
        picker=(android.app.DatePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(2020,picker.getDatePicker().getYear());
        assertEquals(0,picker.getDatePicker().getMonth());
        assertEquals(2,picker.getDatePicker().getDayOfMonth());
        search.close();
    }
    @Test public void senderPickerIgnoresOtherChatsAndSubmitsTheNamedSender() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        ChatSearch search=open(host,false);
        host.findViewById(android.R.id.content).findViewWithTag("chatSearchSender").performClick();
        assertTrue(host.searchCommand.optBoolean("listSenders"));
        long token=host.searchCommand.optLong("token");
        JSONArray people=new JSONArray().put(obj("type","user","id",42,"name","Alice"));
        search.event(obj("chat",88,"generation",3,"token",token,"senderList",true,"senders",people));
        search.event(obj("chat",77,"generation",3,"token",token,"senderList",true,"senders",people));
        ListView list=ShadowAlertDialog.getLatestAlertDialog().getListView();
        list.performItemClick(null,1,list.getAdapter().getItemId(1));
        assertEquals(42,host.searchCommand.optJSONObject("sender").optLong("id"));
        assertEquals("user",host.searchCommand.optJSONObject("sender").optString("type"));
        search.close();
    }
    @Test public void attachmentChoiceSubmitsTheSelectedFilter() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        ChatSearch search=open(host,false);
        View filter=host.findViewById(android.R.id.content).findViewWithTag("chatSearchFilter");
        assertNotNull(filter);
        filter.performClick();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        ListView list=dialog.getListView();
        list.performItemClick(null,1,list.getAdapter().getItemId(1));
        assertTrue(filter.getContentDescription().toString().contains(Texts.get(R.string.cs_photo)));
        EditText query=host.findViewById(android.R.id.content).findViewWithTag("chatSearchQuery");
        query.setText("holiday");
        host.findViewById(android.R.id.content).findViewWithTag("chatSearchSubmit").performClick();
        assertEquals("photo",host.searchCommand.optString("filter"));
        assertEquals("holiday",host.searchCommand.optString("query"));
        search.close();
    }
}
