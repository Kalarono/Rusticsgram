package io.rustics.gram;

import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ImageButton;
import android.app.AlertDialog;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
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
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class DraftTest {
    public static class RoomActivity extends ScreenTest.OfflineActivity {
        JSONObject read,write,resolve,position,jump;
        int typing;
        @Override void cmd(String command,Object... fields){
            if("resumeReading".equals(command)){jump=obj(fields);return;}
            if("roomData".equals(command)){
                JSONObject request=obj(fields);
                if("read".equals(request.optString("action")))read=request;
                if("save".equals(request.optString("action")))write=request;
                if("resolve".equals(request.optString("action")))resolve=request;
                if("position".equals(request.optString("action")))position=request;
                return;
            }
            if("typing".equals(command))typing++;
            super.cmd(command,fields);
        }
    }

    private ActivityController<RoomActivity> controller;
    private RoomActivity host;

    @Before public void launch(){
        controller=Robolectric.buildActivity(RoomActivity.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
    }
    @After public void close(){controller.pause().stop().destroy();}

    private void open(long topic){
        host.onEvent(obj("event","history","generation",7,"topic",topic,
            "chat",obj("id",-77,"title","Group","write",true),
            "items",new JSONArray().put(obj("id",51,"text","Hi"))));
    }
    private static <T extends View> T find(View root,Class<T> type){
        if(type.isInstance(root))return type.cast(root);
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                T view=find(group.getChildAt(i),type);
                if(view!=null)return view;
            }
        }
        return null;
    }
    private EditText input(){return find(host.getWindow().getDecorView(),EditText.class);}
    private View button(View root,String label){
        if(root instanceof ImageButton && label.contentEquals(root.getContentDescription()==null?"":root.getContentDescription()))return root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                View view=button(group.getChildAt(i),label);
                if(view!=null)return view;
            }
        }
        return null;
    }

    @Test public void aQuickSendSupersedesAutosaveAndLeavesNoOrdinaryDraftOnPause(){
        open(8);
        restore(host.read,null);
        input().setText("do not send twice");
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        assertNotNull(host.lastText);
        JSONObject local=host.lastText.optJSONObject("local");
        assertNotNull("Text must be recoverable before going to TDLib",local);
        assertEquals(8,local.optLong("topic"));
        assertEquals(host.lastText.optLong("token"),local.optLong("token"));
        assertEquals("do not send twice",local.optJSONObject("draft").optString("text"));
        open(9);
        assertNull(host.write);
    }

    @Test public void aFailedLocalSubmissionRestoresAutosaveWithoutSendingAgain(){
        open(8);
        restore(host.read,null);
        input().setText("keep this reply");
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        JSONObject attempt=host.lastText;
        assertNotNull(attempt);
        host.lastText=null;
        host.onEvent(Native.rejectedSubmission(attempt.optJSONObject("local"),obj("error",true)));
        assertEquals("keep this reply",input().getText().toString());
        open(9);
        assertNotNull("A local failure left no durable outgoing copy",host.write);
        assertEquals(8,host.write.optLong("topic"));
        assertEquals("keep this reply",host.write.optJSONObject("draft").optString("text"));
        assertNull(host.lastText);
    }

    @Test public void localFailureMustNotReviveTheSubmittedTextOverLaterTyping(){
        open(8);
        restore(host.read,null);
        input().setText("first");
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        JSONObject attempt=host.lastText;
        host.lastText=null;
        input().setText("second");
        host.onLowMemory();
        JSONObject later=host.write;
        saveResult(later,false);
        host.write=null;
        host.onEvent(Native.rejectedSubmission(attempt.optJSONObject("local"),obj("error",true)));
        assertEquals("second",input().getText().toString());
        open(9);
        assertNull(host.write);
        assertNull(host.lastText);
    }

    @Test public void editsBeforeALocalRejectionKeepTheOriginalReplyTarget(){
        open(8);
        restore(host.read,obj("text","first","reply",51));
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        JSONObject attempt=host.lastText;
        assertEquals(51,attempt.optLong("reply"));
        host.lastText=null;
        input().setText("second");
        host.onLowMemory();
        JSONObject later=host.write;
        assertEquals("second",later.optJSONObject("draft").optString("text"));
        assertEquals(51,later.optJSONObject("draft").optLong("reply"));
        assertEquals(attempt.optLong("token"),later.optLong("afterToken"));
        saveResult(later,false);
        host.onEvent(Native.rejectedSubmission(attempt.optJSONObject("local"),obj("error",true)));
        assertEquals("second",input().getText().toString());
        assertNull(host.lastText);
    }

    @Test public void aRegularRejectionLeavesRecoveryToTheExistingJournal(){
        open(8);
        restore(host.read,null);
        input().setText("try later");
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        JSONObject attempt=host.lastText;
        host.lastText=null;
        host.onEvent(obj("event","sent","chat",-77,"token",attempt.optLong("token"),"ok",false));
        assertEquals("try later",input().getText().toString());
        open(9);
        assertNull(host.write);
        assertNull(host.lastText);
    }

    @Test public void ordinaryTextCannotBypassRecoveryBeforeTheProfileIsKnown(){
        host.onEvent(obj("event","me","id",0));
        open(8);
        input().setText("wait for identity");
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        assertNull(host.lastText);
        assertEquals("wait for identity",input().getText().toString());
        host.onEvent(obj("event","me","id",123,"name","Me"));
        assertNull(host.lastText);
        restore(host.read,null);
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        assertEquals(123,host.lastText.optJSONObject("local").optLong("owner"));
    }

    private void saveResult(JSONObject attempt,boolean error){
        host.onEvent(obj("event","roomData","chat",-77,"topic",8,"request",attempt.optLong("request"),
                "owner",123,"action","save","revision",attempt.optLong("revision"),"error",error));
    }

    @Test public void temporaryStorageFailureRetainsUnsavedInputUntilThatRevisionIsDurable(){
        open(8);
        restore(host.read,null);
        input().setText("keep until saved");
        host.onLowMemory();
        JSONObject first=host.write;
        host.write=null;
        saveResult(first,true);
        host.onLowMemory();
        JSONObject retry=host.write;
        assertNotNull("Retry on the next flush after a transient storage failure",retry);
        assertEquals("keep until saved",retry.optJSONObject("draft").optString("text"));
        assertTrue(retry.optLong("revision")>first.optLong("revision"));
        input().setText("later");
        saveResult(retry,false);
        host.onLowMemory();
        JSONObject next=host.write;
        assertEquals("later",next.optJSONObject("draft").optString("text"));
        saveResult(next,false);
        saveResult(first,true);
        host.write=null;
        host.onLowMemory();
        assertNull(host.write);
    }

    @Test public void waitingForAccountIdentityDoesNotDropEarlyTyping(){
        host.onEvent(obj("event","me","id",0));
        open(8);
        input().setText("while connecting");
        host.onLowMemory();
        assertNull(host.write);
        assertNull(host.read);
        host.onEvent(obj("event","me","id",123,"name","Me"));
        assertNotNull(host.read);
        restore(host.read,obj("text","previous"));
        assertEquals("while connecting",input().getText().toString());
        assertNotNull(host.write);
        assertEquals(123,host.write.optLong("owner"));
        assertEquals("while connecting",host.write.optJSONObject("draft").optString("text"));
    }

    @Test public void memoryPressureFlushesUnsavedInputButNeverPersistsSecretText(){
        open(8);
        restore(host.read,null);
        input().setText("under pressure");
        host.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        assertNotNull(host.write);
        assertEquals("under pressure",host.write.optJSONObject("draft").optString("text"));
        host.write=null;
        host.read=null;
        host.onEvent(obj("event","history","generation",9,"topic",0,"secretState","secretChatStateReady",
                "chat",obj("id",420,"title","Secret","secret",8,"write",true),"items",new JSONArray()));
        input().setText("private");
        host.onLowMemory();
        open(8);
        assertNull(host.write);
        assertEquals(-77,host.read.optLong("chat"));
    }

    @Test public void replyingPreservesTextFormattingEmojiAndReplyTargetWithoutCopyingOtherPeoplesText(){
        open(8);
        restore(host.read,obj("text","> **plan** 🌟","customEmoji",new JSONArray().put(obj("offset",11,"length",2,"id","777"))));
        ListView list=find(host.getWindow().getDecorView(),ListView.class);
        View row=list.getAdapter().getView(1,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,1,51));
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        int i=0;
        while(i<choices.getListView().getCount() && !"Ответить".equals(choices.getListView().getItemAtPosition(i)))i++;
        assertTrue(i<choices.getListView().getCount());
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(i);
        open(9);
        assertNotNull(host.write);
        JSONObject data=host.write.optJSONObject("draft");
        assertFalse(data.toString().contains("Hi"));
        assertEquals(51,data.optLong("reply"));
        open(8);
        restore(host.read,data);
        button(host.getWindow().getDecorView(),"Отправить").performClick();
        assertEquals(51,host.lastText.optLong("reply"));
        assertEquals("> **plan** 🌟",host.lastText.optString("text"));
        JSONObject emoji=host.lastText.optJSONArray("customEmoji").optJSONObject(0);
        assertEquals("777",emoji.optString("id"));
        assertEquals(11,emoji.optInt("offset"));
    }

    private void restore(JSONObject request,JSONObject draft){
        host.onEvent(obj("event","roomData","chat",request.optLong("chat"),"topic",request.optLong("topic"),
                "request",request.optLong("request"),"owner",request.optLong("owner"),"draft",draft));
    }

    private View labelled(View root,String label){
        if(root instanceof android.widget.TextView && label.contentEquals(((android.widget.TextView)root).getText()))return root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                View view=labelled(group.getChildAt(i),label);
                if(view!=null)return view;
            }
        }
        return null;
    }

    @Test public void switchingTopicsDismissesThePrivateReviewDialog(){
        open(8);
        host.onEvent(obj("event","roomData","chat",-77,"topic",8,"owner",123,
                "request",host.read.optLong("request"),"uncertain",obj("token",8,"pendingId",244,"text","private")));
        labelled(host.getWindow().getDecorView(),"Проверить отправку").performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirm.isShowing());
        open(9);
        assertFalse(confirm.isShowing());
        assertNull(host.resolve);
        assertNull(host.lastText);
    }

    @Test public void aRecoveredSendNeedsExplicitReviewAndNeverSendsOnReconnection(){
        open(8);
        JSONObject held=obj("text","Are you there?","reply",51,"token",73);
        host.onEvent(obj("event","roomData","chat",-77,"topic",8,"owner",123,
                "request",host.read.optLong("request"),"uncertain",held));
        host.onEvent(obj("event","connection","state","connectionStateReady"));
        assertNull(host.lastText);
        assertEquals("",input().getText().toString());
        View review=labelled(host.getWindow().getDecorView(),"Проверить отправку");
        assertNotNull(review);
        review.performClick();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNull(host.resolve);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertTrue(host.resolve.optBoolean("restore"));
        assertEquals(73,host.resolve.optLong("token"));
        assertNull(host.lastText);
        restore(host.read,obj("text","Are you there?","reply",51));
        assertEquals("Are you there?",input().getText().toString());
        assertNull(host.lastText);
    }

    private void layout(){
        View decor=host.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,320,640);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
    }

    @Test public void reopeningOffersLocalPositionSeparatelyFromUnreadAndSavesTheVisibleMessage(){
        JSONArray items=new JSONArray();
        for(int i=101;i<=160;i++)items.put(obj("id",i,"text","Message "+i,"sender","Alice"));
        host.onEvent(obj("event","history","generation",7,"topic",8,"chat",obj("id",-77,"title","Group",
                "write",true,"unread",4,"readInbox",156),"items",items));
        host.onEvent(obj("event","roomData","chat",-77,"topic",8,"owner",123,
                "request",host.read.optLong("request"),"message",72,"offset",-12));
        controller.visible().windowFocusChanged(true);
        layout();
        View decor=host.getWindow().getDecorView();
        View resume=labelled(decor,"Продолжить чтение на этом устройстве");
        assertNotNull(resume);
        assertTrue(resume.isShown());
        assertNull(host.jump);
        resume.performClick();
        assertEquals(72,host.jump.optLong("id"));
        assertEquals(-77,host.jump.optLong("chat"));
        assertEquals(8,host.jump.optLong("topic"));
        assertEquals(7,host.jump.optLong("generation"));
        JSONArray older=new JSONArray();
        for(int i=61;i<=120;i++)older.put(obj("id",i,"text","Message "+i,"sender","Alice"));
        host.onEvent(obj("event","history","generation",7,"topic",8,"chat",obj("id",-77,"title","Group",
                "write",true,"unread",4,"readInbox",156),"items",older,"focus",72,"detached",true));
        layout();
        ListView list=find(decor,ListView.class);
        assertEquals(72,list.getItemIdAtPosition(list.getFirstVisiblePosition()));
        list.setSelectionFromTop(25,0);
        layout();
        long expected=list.getItemIdAtPosition(list.getFirstVisiblePosition());
        assertTrue(expected>72 && expected<=85);
        host.back();
        assertNotNull(host.position);
        assertEquals(expected,host.position.optLong("message"));
        assertEquals(8,host.position.optLong("topic"));
    }

    @Test public void leavingSavesLatestInputAndReturningRestoresOnlyTheChosenTopic(){
        open(8);
        JSONObject first=host.read;
        assertNotNull("Open should request the local draft",first);
        restore(first,null);
        input().setText("**tomorrow**\n> first line");
        open(9);
        JSONObject other=host.read;
        assertEquals(123,host.write.optLong("owner"));
        assertEquals(-77,host.write.optLong("chat"));
        assertEquals(8,host.write.optLong("topic"));
        JSONObject saved=host.write.optJSONObject("draft");
        assertEquals("**tomorrow**\n> first line",saved.optString("text"));
        assertEquals(9,other.optLong("topic"));
        restore(first,saved);
        assertEquals("",input().getText().toString());
        open(8);
        int typing=host.typing;
        restore(host.read,saved);
        assertEquals("**tomorrow**\n> first line",input().getText().toString());
        assertEquals(typing,host.typing);
        assertNull(host.lastText);
    }
}
