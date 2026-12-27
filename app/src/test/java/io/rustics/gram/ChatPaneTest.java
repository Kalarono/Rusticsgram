package io.rustics.gram;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.Switch;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w1000dp-h640dp-land-mdpi")
public class ChatPaneTest {
    public static class Host extends DraftTest.RoomActivity {
        JSONObject request,opened;
        int subscriptions,opens;
        boolean connected;
        @Override void connect(){
            if(connected)client.attach(this);
            else {super.connect();connected=true;}
        }
        @Override void cmd(String command,Object... fields){
            if("chatPane".equals(command)){
                request=obj(fields);
                if(request.optBoolean("enabled"))subscriptions++;
            }else if("chatPaneOpen".equals(command)){
                opened=obj(fields);
                opens++;
            }else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> screen;
    private Host host;
    private FrameLayout root;

    @Before public void start(){
        AppSettings.preferences(RuntimeEnvironment.getApplication()).edit()
                .remove("ui.twoPanes").remove("resources.mode").apply();
        screen=Robolectric.buildActivity(Host.class).setup();
        host=screen.get();
        root=ReflectionHelpers.getField(host,"root");
        Shadow.<ShadowActivityManager>extract(host.getSystemService(ActivityManager.class)).setIsLowRamDevice(false);
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
    }
    @After public void stop(){
        AppSettings.preferences(host).edit().remove("ui.twoPanes").remove("resources.mode").apply();
        screen.pause().stop().destroy();
    }

    private void idle(){ShadowLooper.idleMainLooper(80,TimeUnit.MILLISECONDS);}
    private void size(int w,int h){
        ViewGroup.LayoutParams lp=root.getLayoutParams();
        lp.width=w;
        lp.height=h;
        root.setLayoutParams(lp);
        idle();
    }
    private void enable(){AppSettings.preferences(host).edit().putBoolean("ui.twoPanes",true).apply();}
    private void room(long id,long generation,int secret,long topic){
        host.onEvent(obj("event","history","generation",generation,"topic",topic,
                "chat",obj("id",id,"title","Переписка","user",42,"write",true,"secret",secret),
                "items",new JSONArray().put(obj("id",5,"text","Сообщение"))));
        idle();
    }
    private void render(JSONObject request,String title){
        host.onEvent(obj("event","chatPane","chat",request.optLong("chat"),
                "token",request.optLong("token"),"generation",request.optLong("generation"),
                "items",new JSONArray().put(obj("id",77,"title","Переписка","unread",0))
                    .put(obj("id",-100888L,"title",title,"unread",3))));
        idle();
    }
    private View page(){return ReflectionHelpers.getField(host,"page");}
    private EditText draft(){return ReflectionHelpers.getField(ReflectionHelpers.getField(host,"conversation"),"draft");}
    private ListView sidebar(){return sidebar(root);}
    private ListView sidebar(View view){
        // ListView is GONE while its empty view displays the loading state.
        if(view instanceof ListView && "Чаты в текущей папке".contentEquals(
                String.valueOf(view.getContentDescription())))return (ListView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=sidebar(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test @Config(sdk={23,34}) public void defaultIsSingleAndSettingsEnableSecondPaneOnlyAtTheThreshold(){
        room(77,4,0,0);
        assertNull(sidebar());
        assertEquals(0,host.subscriptions);
        new AppSettings(host).show(false);
        AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
        ArrayList<View> controls=new ArrayList<>();
        settings.getWindow().getDecorView().findViewsWithText(controls,"Две панели",View.FIND_VIEWS_WITH_TEXT);
        Switch toggle=null;
        for(View control:controls)if(control instanceof Switch)toggle=(Switch)control;
        assertNotNull("Две панели",toggle);
        toggle.performClick();
        settings.dismiss();
        idle();
        assertNotNull(sidebar());
        size(839,580);
        assertNull(sidebar());
        assertEquals(839,page().getWidth());
        size(840,479);
        assertNull(sidebar());
        size(840,480);
        assertNotNull(sidebar());
        assertEquals(559,page().getWidth());
        assertEquals(281,page().getLeft());
        assertEquals(2,host.subscriptions);
    }

    @Test public void updateAndResizeDoNotReplaceConversationAndSelectingSavesDraft(){
        enable();
        room(77,6,0,0);
        assertNotNull(host.request);
        assertTrue(host.request.optBoolean("enabled"));
        assertEquals(77,host.request.optLong("chat"));
        assertEquals(6,host.request.optLong("generation"));
        long token=host.request.optLong("token");
        assertTrue(token>0);
        EditText input=draft();
        input.setText("Мой черновик");
        render(host.request,"Книга");
        ListView list=sidebar();
        assertNotNull(list);
        assertEquals(2,list.getCount());
        assertTrue(list.getChildAt(0).getContentDescription().toString().contains("Открыт"));
        assertTrue(list.getChildAt(1).getContentDescription().toString().contains("3"));
        assertTrue(list.getChildAt(1).getHeight()>=48);
        list.performItemClick(list.getChildAt(0),0,77);
        assertNull(host.opened);
        render(host.request,"Новое название");
        assertTrue(list.getChildAt(1).getContentDescription().toString().startsWith("Новое название"));
        assertSame(input,draft());
        assertEquals("Мой черновик",input.getText().toString());
        assertEquals(1,host.subscriptions);
        list.performItemClick(list.getChildAt(1),1,-100888);
        assertNotNull(host.write);
        assertEquals("Мой черновик",host.write.optJSONObject("draft").optString("text"));
        assertEquals(77,host.opened.optLong("chat"));
        assertEquals(-100888,host.opened.optLong("id"));
        assertEquals(token,host.opened.optLong("token"));
        assertTrue(host.opened.optBoolean("openUnread"));
        size(555,610);
        assertFalse(host.request.optBoolean("enabled"));
        assertSame(input,draft());
        assertEquals("Мой черновик",draft().getText().toString());
        assertNull(sidebar());
        assertEquals(555,page().getWidth());
    }

    @Test public void backgroundAndNewGenerationsDropBothOldResultsAndOldClicks(){
        enable();
        room(77,4,0,0);
        JSONObject initial=host.request;
        render(initial,"Первый");
        ListView old=sidebar();
        View row=old.getChildAt(1);
        screen.pause().stop();
        assertNull(sidebar());
        assertFalse(host.request.optBoolean("enabled"));
        assertEquals(initial.optLong("token"),host.request.optLong("token"));
        screen.start().resume().visible();
        idle();
        assertNotNull(sidebar());
        assertTrue(host.request.optBoolean("enabled"));
        assertNotEquals(initial.optLong("token"),host.request.optLong("token"));
        JSONObject resumed=host.request;
        render(initial,"Первый");
        assertEquals(0,sidebar().getCount());
        old.performItemClick(row,1,-100888);
        assertEquals(0,host.opens);
        room(77,5,0,0);
        render(resumed,"Второй");
        assertEquals(0,sidebar().getCount());
        assertEquals(5,host.request.optLong("generation"));
        render(host.request,"Третий");
        assertEquals(2,sidebar().getCount());
    }

    @Test public void keyboardKeepsExistingPaneButCompactHeightAndLargeTextUseOne(){
        enable();
        room(77,6,0,0);
        EditText input=draft();
        input.setText("Черновик");
        ListView original=sidebar();
        ReflectionHelpers.callInstanceMethod(host,"imeVisibility",ReflectionHelpers.ClassParameter.from(boolean.class,true));
        size(900,320);
        assertSame(original,sidebar());
        ReflectionHelpers.callInstanceMethod(host,"imeVisibility",ReflectionHelpers.ClassParameter.from(boolean.class,false));
        idle();
        assertNull(sidebar());
        size(900,490);
        assertNotNull(sidebar());
        float scale=host.getResources().getConfiguration().fontScale;
        try {
            host.getResources().getConfiguration().fontScale=1.3f;
            host.refreshChatPane();
            assertNull(sidebar());
        } finally {host.getResources().getConfiguration().fontScale=scale;}
        assertSame(input,draft());
        assertEquals("Черновик",input.getText().toString());
    }

    @Test public void blankTitleAndRecyclingDoNotMislabelChatOrInterruptAnEdit(){
        enable();
        room(77,4,0,0);
        render(host.request,"  ");
        ListView list=sidebar();
        View second=list.getChildAt(1);
        assertTrue(second.getContentDescription().toString().startsWith("Чат -100888"));
        Conversation chat=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.setField(chat,"editId",5L);
        list.performItemClick(second,1,-100888);
        assertEquals(0,host.opens);
        ReflectionHelpers.setField(chat,"editId",0L);
        list.performItemClick(second,0,77);
        list.performItemClick(list.getChildAt(0),1,-100888);
        assertEquals(0,host.opens);
        list.performItemClick(second,1,-100888);
        assertEquals(1,host.opens);
    }

    @Test public void excludesLowMemorySecretAndTopicsAndRejectsLateResponses(){
        enable();
        ShadowActivityManager manager=Shadow.extract(host.getSystemService(ActivityManager.class));
        manager.setIsLowRamDevice(true);
        room(77,1,0,0);
        assertEquals(0,host.subscriptions);
        manager.setIsLowRamDevice(false);
        room(78,2,7,0);
        assertEquals(0,host.subscriptions);
        assertTrue((host.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        room(-81,3,0,8);
        assertEquals(0,host.subscriptions);
        room(77,4,0,0);
        assertNotNull(host.request);
        JSONObject old=host.request;
        render(old,"Первый");
        ListView previous=sidebar();
        View stale=previous.getChildAt(1);
        room(95,5,0,0);
        JSONObject current=host.request;
        assertNotEquals(old.optLong("token"),current.optLong("token"));
        render(old,"Первый");
        assertEquals(0,sidebar().getCount());
        previous.performItemClick(stale,1,-100888);
        assertNull(host.opened);
        AppSettings.preferences(host).edit().putString("resources.mode","ultra").apply();
        idle();
        assertNull(sidebar());
        render(current,"Второй");
        assertNull(sidebar());
        AppSettings.preferences(host).edit().remove("resources.mode").apply();
        idle();
        assertNotNull(sidebar());
        assertNotEquals(current.optLong("token"),host.request.optLong("token"));
    }
}
