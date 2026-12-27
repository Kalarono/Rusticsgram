package io.rustics.gram;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ChatAlertsTest {
    static class Host extends ScreenTest.OfflineActivity {
        JSONObject last;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("chatAlerts")) last=obj(fields);
        }
    }

    private Host host(long topic) {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Chat"),"items",new org.json.JSONArray(),"generation",3,"topic",topic));
        return host;
    }

    @Test public void openingRequestsCurrentChatSettings() {
        Host host=host(0);
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ChatAlerts alerts=new ChatAlerts(host);
        alerts.show(room);
        assertNotNull(host.last);
        assertEquals("load",host.last.optString("action"));
        assertEquals(77,host.last.optLong("chat"));
        assertEquals(3,host.last.optLong("generation"));
        alerts.close();
    }

    @Test public void menuLoadsCurrentRoomAndConfirmsBeforeChangingPreview() {
        Host host=host(8);
        android.view.View button=find(host.getWindow().getDecorView(),Texts.get(R.string.ui_chat_actions));
        assertNotNull(button);
        button.performClick();
        android.app.AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int index=-1;
        for(int i=0;i<menu.getListView().getCount();i++){
            if(Texts.get(R.string.chat_alerts_title).equals(menu.getListView().getItemAtPosition(i)))index=i;
        }
        assertTrue("Chat notifications must remain available",index>=0);
        click(menu,index);
        assertEquals("load",host.last.optString("action"));
        assertEquals(8,host.last.optLong("topic"));
        long token=host.last.optLong("token");
        ChatAlerts alerts=host.chatAlerts;
        alerts.event(obj("event","chatAlerts","chat",77,"topic",8,"generation",3,"token",token-1,
            "stage","settings","ok",true,"mute","default","preview","on"));
        assertEquals("load",host.last.optString("action"));
        alerts.event(obj("event","chatAlerts","chat",77,"topic",8,"generation",3,"token",token,
            "stage","settings","ok",true,"mute","default","preview","off"));
        click(ShadowAlertDialog.getLatestAlertDialog(),1);
        click(ShadowAlertDialog.getLatestAlertDialog(),0);
        assertEquals("load",host.last.optString("action"));
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals("set",host.last.optString("action"));
        assertEquals("preview",host.last.optString("field"));
        assertEquals("on",host.last.optString("value"));
        alerts.close();
    }

    private static void click(android.app.AlertDialog dialog,int position) {
        android.widget.ListView list=dialog.getListView();
        list.performItemClick(list.getAdapter().getView(position,null,list),position,list.getAdapter().getItemId(position));
    }

    private static android.view.View find(android.view.View view,String description) {
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) {
                android.view.View match=find(group.getChildAt(i),description);
                if(match!=null)return match;
            }
        }
        return null;
    }
}
