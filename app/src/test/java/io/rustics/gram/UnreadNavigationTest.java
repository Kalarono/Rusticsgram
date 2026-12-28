package io.rustics.gram;

import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import java.util.concurrent.TimeUnit;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class UnreadNavigationTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject open,forumOpen,unread,newer,seen,sticker;
        int latest;
        @Override void cmd(String command,Object... fields){
            switch(command){
                case "open":open=obj(fields);break;
                case "forumOpen":forumOpen=obj(fields);break;
                case "unread":unread=obj(fields);break;
                case "newer":newer=obj(fields);break;
                case "seen":seen=obj(fields);break;
                case "sticker":sticker=obj(fields);break;
                case "latest":latest++;break;
                default:super.cmd(command,fields);
            }
        }
    }
    private ActivityController<Host> controller;
    private Host host;
    @Before public void setup(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
    }
    @After public void cleanup(){
        AppSettings.preferences(host).edit().remove("chat.openUnread").apply();
        controller.pause().stop().destroy();
    }

    @Test public void openingAChatOrTopicRespectsThePreference(){
        host.onEvent(obj("event","chats","items",new JSONArray().put(obj("id",77,"title","Чат","unread",9)),
                "query",""));
        ListView chats=ReflectionHelpers.getField(host,"chatList");
        chats.performItemClick(null,0,77);
        assertEquals(77,host.open.optLong("id"));
        assertTrue(host.open.optBoolean("openUnread"));
        AppSettings.preferences(host).edit().putBoolean("chat.openUnread",false).apply();
        chats.performItemClick(null,0,77);
        assertFalse(host.open.optBoolean("openUnread",true));
        host.onEvent(obj("event","forum","chat",77,"title","Форум","generation",12,
                "items",new JSONArray().put(obj("id",42,"title","Тема","unread",7))));
        ForumTopics forum=ReflectionHelpers.getField(host,"forum");
        ListView topics=ReflectionHelpers.getField(forum,"list");
        topics.performItemClick(null,0,42);
        assertEquals(42,host.forumOpen.optLong("id"));
        assertEquals(12,host.forumOpen.optLong("generation"));
        assertFalse(host.forumOpen.optBoolean("openUnread",true));
        AppSettings.preferences(host).edit().putBoolean("chat.openUnread",true).apply();
        topics.performItemClick(null,0,42);
        assertTrue(host.forumOpen.optBoolean("openUnread"));
    }

    private JSONObject history(long topic,long page,int count,boolean detached,long focus){
        JSONArray items=new JSONArray();
        for(int i=101;i<=140;i++)items.put(obj("id",i,"text","Сообщение "+i,"sender","Автор","out",i==110));
        return obj("event","history","chat",obj("id",77,"title","Чат","unread",count,"readInbox",110),
                "topic",topic,"generation",15,"items",items,"page",page,"detached",detached,
                "newer",detached,"unreadFocus",focus!=0,"focus",focus);
    }

    private void checkScope(JSONObject request,long topic){
        assertNotNull(request);
        assertEquals(77,request.optLong("chat"));
        assertEquals(15,request.optLong("generation"));
        assertEquals(topic,request.optLong("topic",-1));
    }

    @Test public void stickerWaitsForAcceptanceAndCannotClearANewerQuote() throws Exception {
        JSONObject page=history(42,1,80,true,0);
        page.getJSONObject("chat").put("write",true);
        host.onEvent(page);
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        JSONObject item=room.currentItem(123);
        ReflectionHelpers.callInstanceMethod(room,"quote",ReflectionHelpers.ClassParameter.from(JSONObject.class,item));
        JSONObject choice=obj("event","stickers","chat",77,"generation",15,
                "items",new JSONArray().put(obj("emoji","🙂","file",56,"width",200,"height",200)));
        host.onEvent(choice);
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        assertEquals(123,host.sticker.optLong("reply"));
        assertEquals(123,room.attachmentReply());
        long first=host.sticker.optLong("replyToken");
        assertTrue(first>0);
        JSONObject receipt=obj("event","stickerSent","chat",77,"generation",16,"origin",15,
                "topic",42,"reply",123,"replyToken",first);
        ReflectionHelpers.callInstanceMethod(room,"quote",ReflectionHelpers.ClassParameter.from(JSONObject.class,item));
        host.onEvent(receipt);
        assertEquals(123,room.attachmentReply());
        host.onEvent(choice);
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        long second=host.sticker.optLong("replyToken");
        assertNotEquals(first,second);
        host.onEvent(receipt.put("replyToken",second).put("topic",22));
        assertEquals(123,room.attachmentReply());
        host.onEvent(receipt.put("topic",42));
        assertEquals(0,room.attachmentReply());
    }

    @Test public void aMediaOnlyGroupCanGrantStickersWithoutText() throws Exception {
        JSONObject page=history(42,1,80,true,0);
        page.getJSONObject("chat").put("write",false).put("mediaOnly",obj("sticker",true));
        host.onEvent(page);
        host.onEvent(obj("event","stickers","chat",77,"generation",15,
            "items",new JSONArray().put(obj("emoji","🙂","file",56,"width",200,"height",200))));
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        checkScope(host.sticker,42);
    }

    @Test public void recentStickerCarriesTheOriginalTopicWithoutASeparateJump() throws Exception {
        JSONObject page=history(42,1,80,true,0);
        page.getJSONObject("chat").put("write",true);
        host.onEvent(page);
        JSONObject choice=obj("event","stickers","chat",77,"generation",15,
                "items",new JSONArray().put(obj("emoji","🙂","file",56,"width",200,"height",200)));
        host.onEvent(choice);
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        assertEquals(0,host.latest);
        checkScope(host.sticker,42);
        assertTrue(host.sticker.optBoolean("latest"));
        host.sticker=null;
        host.onEvent(choice);
        android.app.AlertDialog stale=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        JSONObject blocked=history(42,2,80,true,0);
        blocked.getJSONObject("chat").put("write",true).put("deniedMedia",new JSONArray().put("can_send_other_messages"));
        host.onEvent(blocked);
        stale.getListView().performItemClick(null,0,0);
        assertNull(host.sticker);
    }

    @Test public void manualJumpPagingAndLatestStaySeparateAndScopedToTheTopic() throws Exception {
        host.onEvent(history(42,1,80,false,0));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        Button unread=ReflectionHelpers.getField(room,"unread");
        Button latest=ReflectionHelpers.getField(room,"latest");
        Button newer=ReflectionHelpers.getField(room,"newer");
        assertEquals(View.GONE,latest.getVisibility());
        assertEquals(View.GONE,newer.getVisibility());
        assertEquals(View.VISIBLE,unread.getVisibility());
        assertTrue(unread.getText().toString().contains("80"));
        unread.performClick();
        checkScope(host.unread,42);
        host.onEvent(history(42,2,80,true,111));
        assertEquals(View.VISIBLE,latest.getVisibility());
        assertEquals(View.VISIBLE,newer.getVisibility());
        newer.performClick();
        checkScope(host.newer,42);
        assertEquals(0,host.latest);
        latest.performClick();
        assertEquals(1,host.latest);
        host.onEvent(history(42,3,80,true,0).put("loading",true));
        assertFalse(newer.isEnabled());
        assertFalse(unread.isEnabled());
        host.onEvent(history(42,4,0,false,0));
        assertEquals(View.GONE,unread.getVisibility());
        assertEquals(View.GONE,latest.getVisibility());
        assertEquals(View.GONE,newer.getVisibility());
        host.onEvent(history(0,1,9,false,0));
        unread.performClick();
        assertEquals(42,host.unread.optLong("topic"));
        Conversation regular=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.<Button>getField(regular,"unread").performClick();
        checkScope(host.unread,0);
    }

    private void layout(){
        View decor=host.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,320,640);
        ShadowLooper.idleMainLooper();
    }

    @Test public void dateHeadersSeparateYearsAndLocalMidnightOnRecycledRows(){
        Ui.Rows rows=new Ui(host).new Rows(true);
        java.util.Calendar date=java.util.Calendar.getInstance();
        date.clear();
        date.set(2019,java.util.Calendar.DECEMBER,31,23,59,58);
        long first=date.getTimeInMillis()/1000;
        date.add(java.util.Calendar.YEAR,1);
        long second=date.getTimeInMillis()/1000;
        rows.set(new JSONArray()
                .put(obj("id",1,"date",first,"text","a"))
                .put(obj("id",2,"date",second,"text","b"))
                .put(obj("id",3,"date",second+1,"text","c"))
                .put(obj("id",4,"date",second+2,"text","d")));
        ListView parent=new ListView(host);
        View row=rows.getView(0,null,parent);
        TextView chip=ReflectionHelpers.getField(row.getTag(),"dateChip");
        assertTrue(chip.getText().toString().contains("2019"));
        rows.getView(1,row,parent);
        assertEquals(View.VISIBLE,chip.getVisibility());
        assertTrue(chip.getText().toString().contains("2020"));
        rows.getView(2,row,parent);
        assertEquals(View.GONE,chip.getVisibility());
        rows.getView(3,row,parent);
        assertEquals(View.VISIBLE,chip.getVisibility());
        assertTrue(chip.getText().toString().contains("2021"));
    }

    @Test public void firstUnreadGetsOneMarkerAndOnlyVisibleMessagesAreSeen() throws Exception {
        JSONObject event=history(42,7,30,true,111);
        host.onEvent(event);
        controller.visible().windowFocusChanged(true);
        layout();
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ListView list=ReflectionHelpers.getField(room,"list");
        int first=list.getFirstVisiblePosition(),last=list.getLastVisiblePosition();
        assertTrue(first<=11 && last>=11 && last<40);
        View row=list.getChildAt(11-first);
        TextView chip=ReflectionHelpers.getField(row.getTag(),"dateChip");
        assertEquals(View.VISIBLE,chip.getVisibility());
        assertTrue(chip.getText().toString().contains("Непрочитанные"));
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        View recycled=rows.getView(10,null,list);
        rows.getView(11,recycled,list);
        assertEquals(View.GONE,ReflectionHelpers.<TextView>getField(recycled.getTag(),"dateChip").getVisibility());
        ShadowLooper.idleMainLooper(220,TimeUnit.MILLISECONDS);
        checkScope(host.seen,42);
        assertEquals(7,host.seen.optLong("page"));
        JSONArray seen=host.seen.getJSONArray("ids");
        assertTrue(seen.length()>0);
        for(int i=0;i<seen.length();i++){
            long id=seen.getLong(i);
            assertNotEquals(110,id);
            assertTrue(id>=100+first && id<=100+last);
        }
        list.setSelectionFromTop(25,0);
        layout();
        host.onEvent(event);
        layout();
        assertTrue("cached history must not replay the jump",list.getFirstVisiblePosition()>=23);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void largeInterfaceKeepsNavigationAndDefaultHintOnOneLine() throws Exception {
        AppSettings.preferences(host).edit().putInt("ui.scale",120).apply();
        controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        JSONObject event=history(0,1,125,true,111);
        event.getJSONObject("chat").put("write",true);
        host.onEvent(event);
        controller.visible().windowFocusChanged(true);
        layout();
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        Button unread=ReflectionHelpers.getField(room,"unread");
        Button latest=ReflectionHelpers.getField(room,"latest");
        EditText draft=ReflectionHelpers.getField(room,"draft");
        assertEquals(1,unread.getLineCount());
        assertEquals(1,latest.getLineCount());
        assertTrue(draft.getPaint().measureText(draft.getHint().toString())<=
                draft.getWidth()-draft.getPaddingLeft()-draft.getPaddingRight());
    }
}
