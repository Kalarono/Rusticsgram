package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.ArrayList;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class BotInlineTest {
    @Test public void chosenForumRequiresTopicBeforeSearchConsent(){
        JSONObject button=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Choose",
            "value","query","choose",true,"types",obj("allowGroupChats",true));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",true),"items",
            new JSONArray().put(obj("id",99,"inlineKeyboard",new JSONArray().put(new JSONArray().put(button))))));
        search().fromButton(99,0,0,button);
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        Recipients chooser=ReflectionHelpers.getField(search(),"chooser");
        long session=ReflectionHelpers.getField(chooser,"session");
        long serial=ReflectionHelpers.getField(chooser,"serial");
        host.onEvent(obj("event","recipients","session",session,"serial",serial,"items",
            new JSONArray().put(obj("id",-55,"title","Forum"))));
        AlertDialog choices=ReflectionHelpers.getField(chooser,"dialog");
        listView(choices.getWindow().getDecorView()).performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        assertEquals("botInlinePrepare",host.commands.get(0));
        assertEquals(-55,host.payloads.get(0).optLong("target"));
        long inlineSession=host.payloads.get(0).optLong("session");
        host.onEvent(obj("event","botInline","chat",7,"generation",3,"topic",0,"session",inlineSession,
            "owner",123,"stage","topics","target",-55,"title","Forum","page",1,"more",false,
            "topics",new JSONArray().put(obj("id",2,"name","Open"))));
        AlertDialog topics=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(topics.getListView());
        topics.getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        assertEquals("botInlineTopic",host.commands.get(1));
        assertEquals(2,host.payloads.get(1).optLong("topic"));
        assertFalse(host.commands.contains("botInlineSearch"));
        host.onEvent(obj("event","botInline","chat",7,"generation",3,"topic",0,"session",inlineSession,
            "owner",123,"stage","review","target",-55,"title","Forum","targetType","group",
            "username","samplebot","bot",42,"query","query","destinationTopic",2,
            "destinationTopicName","Open"));
        AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(containsText(consent.getWindow().getDecorView(),"Open (ID 2)"));
        assertFalse(host.commands.contains("botInlineSearch"));
        clickPositive(consent);
        assertEquals("botInlineSearch",host.commands.get(2));
    }
    private boolean containsText(View view,String text){
        if(view instanceof android.widget.TextView
                && ((android.widget.TextView)view).getText().toString().contains(text))return true;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)if(containsText(group.getChildAt(i),text))return true;
        }
        return false;
    }
    public static class Host extends ScreenTest.OfflineActivity {
        final ArrayList<String> commands=new ArrayList<>();
        final ArrayList<JSONObject> payloads=new ArrayList<>();
        @Override void cmd(String command,Object... values){
            if(command.startsWith("botInline")){
                commands.add(command);
                payloads.add(obj(values));
            }else super.cmd(command,values);
        }
    }
    ActivityController<Host> controller;
    Host host;
    Conversation room;
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
                obj("id",7,"title","Alice","write",true),"items",new org.json.JSONArray()));
        room=ReflectionHelpers.getField(host,"conversation");
    }
    @After public void stop(){controller.pause().stop().destroy();}

    @Test public void searchInTheCurrentForumShowsTheGroupAndTheTopicSeparately(){
        host.onEvent(obj("event","history","generation",4,"topic",2,"chat",
            obj("id",7,"title","Topic","inlineChatTitle","Forum","write",true),"items",new JSONArray()));
        room=ReflectionHelpers.getField(host,"conversation");
        assertEquals("Topic",room.destination());
        search().open();
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
        field(editor.getWindow().getDecorView(),R.string.bot_inline_username).setText("samplebot");
        field(editor.getWindow().getDecorView(),R.string.bot_inline_query).setText("hello");
        clickPositive(editor);
        assertEquals(2,host.payloads.get(0).optLong("topic"));
        host.onEvent(obj("event","botInline","chat",7,"generation",4,"topic",2,"session",
            host.payloads.get(0).optLong("session"),"owner",123,"stage","review","target",7,
            "title","Forum","targetType","group","username","samplebot","bot",42,"query","hello",
            "destinationTopic",2,"destinationTopicName","Topic"));
        AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(containsText(consent.getWindow().getDecorView(),"Forum (ID 7)"));
        assertTrue(containsText(consent.getWindow().getDecorView(),"Topic (ID 2)"));
        assertEquals(1,host.commands.size());
        clickPositive(consent);
        assertEquals("botInlineSearch",host.commands.get(1));
    }

    @Test public void channelPublishersCanSearchWithoutOpeningTheRegularComposer(){
        for(boolean allowed:new boolean[]{false,true,false}){
            host.onEvent(obj("event","history","generation",4,"topic",0,"chat",
                obj("id",-55,"title","Channel","channel",true,"write",false,"inlinePost",allowed),
                "items",new JSONArray()));
            room=ReflectionHelpers.getField(host,"conversation");
            assertFalse(room.canAttach());
            ReflectionHelpers.callInstanceMethod(room,"chatMenu");
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            boolean found=false;
            for(int i=0;i<menu.getListView().getAdapter().getCount();i++){
                if(host.getText(R.string.bot_inline_title).equals(menu.getListView().getAdapter().getItem(i)))found=true;
            }
            assertEquals(allowed,found);
            menu.dismiss();
        }
    }

    @Test public void menuOffersBotSearchInOrdinaryChats(){
        ReflectionHelpers.callInstanceMethod(room,"chatMenu");
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(menu);
        boolean found=false;
        for(int i=0;i<menu.getListView().getAdapter().getCount();i++){
            String label=String.valueOf(menu.getListView().getAdapter().getItem(i));
            if(label.equals(host.getText(R.string.bot_inline_title)))found=true;
        }
        assertTrue("Ordinary chat menu must offer bot search",found);
    }

    private InlineSearch search(){
        return ReflectionHelpers.getField(room,"inlineSearch");
    }
    private EditText field(View view,int hint){
        if(view instanceof EditText && host.getText(hint).equals(((EditText)view).getHint()))return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=field(group.getChildAt(i),hint);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private void clickPositive(AlertDialog dialog){
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
    }
    private ListView listView(View view){
        if(view instanceof ListView)return (ListView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=listView(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }
    @Test public void visibleLabelsRemainLinkedToPrefilledFields(){
        EditText draft=ReflectionHelpers.getField(room,"draft");
        draft.setText("@samplebot original phrase");
        search().open();
        View screen=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        for(int hint:new int[]{R.string.bot_inline_username,R.string.bot_inline_query}){
            EditText input=field(screen,hint);
            assertNotEquals(View.NO_ID,input.getId());
            ViewGroup group=(ViewGroup)input.getParent();
            boolean found=false;
            for(int i=0;i<group.getChildCount();i++){
                View label=group.getChildAt(i);
                if(label instanceof android.widget.TextView && label.getLabelFor()==input.getId()
                        && host.getText(hint).equals(((android.widget.TextView)label).getText()))found=true;
            }
            assertTrue("missing label above prefilled text",found);
        }
    }

    private void preview(long session,long page,int index){
        assertEquals("botInlinePreview",host.commands.get(host.commands.size()-1));
        assertFalse(host.commands.contains("botInlineSend"));
        JSONObject event=response(session,"preview");
        try{
            event.put("page",page);event.put("index",index);
            event.put("token",871);event.put("summary","Text instead of a picture");
        }catch(org.json.JSONException impossible){throw new AssertionError(impossible);}
        host.onEvent(event);
        ShadowLooper.idleMainLooper();
        assertTrue(containsText(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),
            "Text instead of a picture"));
        assertFalse(host.commands.contains("botInlineSend"));
    }

    @Test public void actualMessageRequiresConfirmationAndCancelReturnsToResults(){
        long session=startSearch();
        host.onEvent(results(session,1,false,"Picture"));
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        preview(session,1,0);
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("botInlineBack",host.commands.get(3));
        assertNotNull(ShadowAlertDialog.getLatestAlertDialog().getListView());
        assertFalse(host.commands.contains("botInlineSend"));
    }

    @Test public void mismatchedPreviewDoesNotArmTheSendButton() throws Exception {
        long session=startSearch();
        host.onEvent(results(session,1,false,"Picture"));
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        assertEquals("botInlinePreview",host.commands.get(2));
        host.onEvent(response(session,"preview").put("page",1).put("index",1).put("token",781).put("summary","Other result"));
        assertEquals("botInlineClose",host.commands.get(3));
        assertFalse(host.commands.contains("botInlineSend"));
    }

    @Test public void actualPreviewKeepsNewlinesAndHidesSpoilersUntilRevealed() throws Exception {
        long session=startSearch();
        host.onEvent(results(session,1,false,"Picture"));
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        String full=new String(new char[3200]).replace('\0','x')+"\nLast line: https://example.org/end";
        host.onEvent(response(session,"preview").put("page",1).put("index",0).put("token",72)
            .put("summary",full).put("spoiler",true).put("media",true));
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        View decor=confirm.getWindow().getDecorView();
        assertFalse(containsText(decor,"https://example.org/end"));
        assertFalse(confirm.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        confirm.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        confirm=ShadowAlertDialog.getLatestAlertDialog();
        decor=confirm.getWindow().getDecorView();
        assertTrue(containsText(decor,full));
        assertTrue(confirm.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        assertFalse(host.commands.contains("botInlineSend"));
    }

    @Test public void waitingForDeliveryDoesNotOfferToRecallTheMessage(){
        long session=startSearch();
        host.onEvent(results(session,1,false,"First"));
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        preview(session,1,0);
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        AlertDialog sent=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(host.getText(R.string.ui_close),sent.getButton(AlertDialog.BUTTON_NEGATIVE).getText());
    }

    @Test public void typingDoesNotContactBotAndDraftIsPreserved(){
        EditText draft=ReflectionHelpers.getField(room,"draft");
        draft.setText("@samplebot original phrase");
        search().open();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        EditText name=field(dialog.getWindow().getDecorView(),R.string.bot_inline_username);
        EditText query=field(dialog.getWindow().getDecorView(),R.string.bot_inline_query);
        assertNotNull(name);
        assertNotNull(query);
        assertEquals("samplebot",name.getText().toString());
        assertEquals("original phrase",query.getText().toString());
        name.setText("@anotherbot");
        query.setText("new phrase");
        assertTrue(host.commands.isEmpty());
        clickPositive(dialog);
        assertEquals("botInlinePrepare",host.commands.get(0));
        JSONObject request=host.payloads.get(0);
        assertEquals(7,request.optLong("chat"));
        assertEquals(3,request.optLong("generation"));
        assertEquals(0,request.optLong("topic"));
        assertTrue(request.optLong("session")>0);
        assertEquals("anotherbot",request.optString("username"));
        assertEquals("new phrase",request.optString("query"));
        assertEquals("@samplebot original phrase",draft.getText().toString());
    }
    @Test public void reviewRequiresConsentAndRejectsLateEvents(){
        search().open();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        field(dialog.getWindow().getDecorView(),R.string.bot_inline_username).setText("samplebot");
        field(dialog.getWindow().getDecorView(),R.string.bot_inline_query).setText("hello");
        clickPositive(dialog);
        long session=host.payloads.get(0).optLong("session");
        JSONObject review=obj("event","botInline","chat",7,"generation",3,"topic",0,"session",session,
                "owner",123,"stage","review","username","samplebot","bot",42,"target",7,
                "title","Alice","targetType","user","query","hello","needsLocation",true);
        host.onEvent(review);
        assertEquals(1,host.commands.size());
        AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(consent);
        clickPositive(consent);
        assertEquals("botInlineSearch",host.commands.get(1));
        search().close();
        host.onEvent(review);
        assertEquals("botInlineClose",host.commands.get(2));
        assertEquals(3,host.commands.size());
    }
    private long startSearch(){
        search().open();
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
        field(editor.getWindow().getDecorView(),R.string.bot_inline_username).setText("samplebot");
        field(editor.getWindow().getDecorView(),R.string.bot_inline_query).setText("hello");
        clickPositive(editor);
        long session=host.payloads.get(host.payloads.size()-1).optLong("session");
        host.onEvent(response(session,"review"));
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        return session;
    }
    private JSONObject response(long session,String stage){
        return obj("event","botInline","chat",7,"generation",3,"topic",0,"session",session,
            "owner",123,"stage",stage,"username","samplebot","bot",42,"target",7,
            "title","Alice","targetType","user","query","hello","needsLocation",false);
    }
    private JSONObject results(long session,long page,boolean more,String title){
        JSONObject e=response(session,"results");
        try{
            e.put("page",page);e.put("more",more);
            e.put("items",new JSONArray().put(obj("title",title,"detail","Details","kind","Photo","thumb","")));
        }catch(org.json.JSONException impossible){throw new AssertionError(impossible);}
        return e;
    }
    @Test @Config(qualifiers="ru-rRU-w280dp-h460dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void consentActionsStayVisibleOnNarrowScreens(){
        search().open();
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
        field(editor.getWindow().getDecorView(),R.string.bot_inline_username).setText("samplebot");
        field(editor.getWindow().getDecorView(),R.string.bot_inline_query).setText("hello");
        clickPositive(editor);
        host.onEvent(response(host.payloads.get(0).optLong("session"),"review"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View decor=dialog.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(280,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(460,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,280,460);
        ShadowLooper.idleMainLooper(100,java.util.concurrent.TimeUnit.MILLISECONDS);
        decor.measure(View.MeasureSpec.makeMeasureSpec(280,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(460,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,280,460);
        int[] primary=new int[2];
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).getLocationInWindow(primary);
        for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE}){
            View action=dialog.getButton(id);
            int[] pos=new int[2];action.getLocationInWindow(pos);
            assertEquals("actions must fit in the same row "+dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText(),primary[1],pos[1]);
            assertTrue(action.getHeight()>=44 && action.getWidth()>=48);
            assertTrue("action clipped at "+(pos[1]+action.getHeight()),pos[1]+action.getHeight()<=460);
            assertTrue(pos[0]>=0 && pos[0]+action.getWidth()<=280);
        }
    }

    @Test public void revokingTheTargetAlsoClosesIdleResults(){
        long session=startSearch();
        host.onEvent(results(session,1,true,"First"));
        AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(response(session,"error"));
        ShadowLooper.idleMainLooper();
        assertFalse(list.isShowing());
        assertEquals("botInlineClose",host.commands.get(2));
        list.getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        assertEquals(3,host.commands.size());
    }

    @Test public void separatorsCannotDisguiseAnInlineQueryAsADialogHeading(){
        assertFalse(InlineSearch.validQuery("name\u2028next"));
        assertFalse(InlineSearch.validQuery("name\u2029next"));
    }

    @Test public void paginationAndSendRequireSeparateConfirmation(){
        long session=startSearch();
        host.onEvent(results(session,0,true,"First"));
        AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1,list.getListView().getAdapter().getCount());
        clickPositive(list);
        assertEquals("botInlineMore",host.commands.get(2));
        assertEquals(0,host.payloads.get(2).optLong("page",-1));
        host.onEvent(results(session,1,false,"Second"));
        list=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(2,list.getListView().getAdapter().getCount());
        list.getListView().performItemClick(null,1,1);
        ShadowLooper.idleMainLooper();
        assertEquals(4,host.commands.size());
        preview(session,1,0);
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        clickPositive(confirm);
        assertEquals("botInlineSend",host.commands.get(4));
        assertEquals(1,host.payloads.get(4).optLong("page"));
        assertEquals(0,host.payloads.get(4).optInt("index",-1));
        assertEquals(871,host.payloads.get(4).optLong("token"));
        host.onEvent(response(session,"sent"));
        assertEquals("botInlineClose",host.commands.get(5));
        host.onEvent(response(session,"sent"));
        assertEquals(6,host.commands.size());
    }
    @Test public void queryLimitsCountUnicodeCharactersAndUtf8Bytes(){
        assertTrue(InlineSearch.validQuery(new String(new char[256]).replace('\0','a')));
        assertFalse(InlineSearch.validQuery(new String(new char[257]).replace('\0','a')));
        assertTrue(InlineSearch.validQuery(new String(new char[256]).replace("\0","я")));
        assertFalse(InlineSearch.validQuery(new String(new char[257]).replace("\0","я")));
        assertFalse(InlineSearch.validQuery("\ud800"));
        assertFalse(InlineSearch.validQuery("query\u202e"));
        assertFalse(InlineSearch.validQuery("query\n"));
        assertTrue(InlineSearch.validQuery("👩‍💻"));
        assertFalse(InlineSearch.validQuery(new String(new char[171]).replace("\0","界")));
    }
    @Test public void queryEditorRejectsBidiControlsWithoutChangingExistingText(){
        search().open();
        EditText query=field(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),R.string.bot_inline_query);
        query.setText("hello");
        query.getText().replace(0,5,"safe\u202etext");
        assertEquals("hello",query.getText().toString());
        assertTrue(host.commands.isEmpty());
    }
    @Test public void earlierPageKeepsItsOwnIndexAfterLoadingMore(){
        long session=startSearch();
        host.onEvent(results(session,0,true,"First"));
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        host.onEvent(results(session,1,false,"Second"));
        ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        preview(session,0,0);
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        JSONObject send=host.payloads.get(4);
        assertEquals("botInlineSend",host.commands.get(4));
        assertEquals(0,send.optLong("page",-1));
        assertEquals(0,send.optInt("index",-1));
    }
    @Test public void timeoutClosesSessionAndIgnoresLateReview(){
        search().open();
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
        field(editor.getWindow().getDecorView(),R.string.bot_inline_username).setText("samplebot");
        clickPositive(editor);
        long session=host.payloads.get(0).optLong("session");
        org.robolectric.shadows.ShadowLooper looper=org.robolectric.shadow.api.Shadow.extract(android.os.Looper.getMainLooper());
        looper.idleFor(java.time.Duration.ofSeconds(31));
        assertEquals("botInlineClose",host.commands.get(1));
        host.onEvent(response(session,"review"));
        assertEquals(2,host.commands.size());
    }
    @Test public void sendTimeoutClosesAndDoesNotRetry(){
        long session=startSearch();
        host.onEvent(results(session,0,false,"First"));
        AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();
        list.getListView().performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        preview(session,0,0);
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        assertEquals("botInlineSend",host.commands.get(3));
        org.robolectric.shadows.ShadowLooper looper=org.robolectric.shadow.api.Shadow.extract(android.os.Looper.getMainLooper());
        looper.idleFor(java.time.Duration.ofSeconds(31));
        assertEquals("botInlineClose",host.commands.get(4));
        host.onEvent(response(session,"sent"));
        assertEquals(5,host.commands.size());
    }
    @Test public void mediaOnlyGroupsOfferInlineSearchOnlyWhenOtherMessagesAreAllowed(){
        for(boolean allowed:new boolean[]{false,true}){
            host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
                obj("id",7,"title","Group","write",false,"mediaOnly",obj("photo",true,"sticker",allowed)),
                "items",new JSONArray()));
            ReflectionHelpers.callInstanceMethod(room,"chatMenu");
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            boolean found=false;
            for(int i=0;i<menu.getListView().getAdapter().getCount();i++){
                if(host.getText(R.string.bot_inline_title).equals(menu.getListView().getAdapter().getItem(i)))found=true;
            }
            assertEquals(allowed,found);
            menu.dismiss();
        }
    }

    @Test public void readOnlyChatOmitsTheCurrentChatSearchAction(){
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",false),"items",new JSONArray()));
        ReflectionHelpers.callInstanceMethod(room,"chatMenu");
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        for(int i=0;i<menu.getListView().getAdapter().getCount();i++){
            assertNotEquals(host.getText(R.string.bot_inline_title),menu.getListView().getAdapter().getItem(i));
        }
    }

    @Test public void unavailableSwitchKeepsItsPlaceAndDoesNotDisableOtherButtons(){
        int[] actions={0};
        InlineButtons grid=new InlineButtons(host.ui,new InlineButtons.Press(){
            @Override public void button(long id,int row,int column,JSONObject value){actions[0]++;}
            @Override public boolean switchInline(boolean choose){return choose;}
        },host.ui.dp(300));
        JSONObject find=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Find",
            "choose",true,"types",obj("allowUserChats",true),"value",JSONObject.NULL);
        JSONObject copy=obj("type","inlineKeyboardButtonTypeCopyText","text","Copy","value","ok");
        grid.bind(99,new JSONArray().put(new JSONArray().put(find).put(copy)));
        ViewGroup row=(ViewGroup)grid.getChildAt(0);
        assertFalse(row.getChildAt(0).isEnabled());
        assertTrue(row.getChildAt(1).isEnabled());
        row.getChildAt(1).performClick();
        assertEquals(1,actions[0]);
        JSONObject known=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Find",
            "choose",true,"types",obj("allowUserChats",true),"value","q");
        grid.bind(100,new JSONArray().put(new JSONArray().put(known).put(copy)));
        assertTrue(((ViewGroup)grid.getChildAt(0)).getChildAt(0).isEnabled());
    }

    @Test public void readOnlySourceCanSwitchToAnExplicitlyChosenWritableChat(){
        JSONObject button=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Choose",
            "value","query","choose",true,"types",obj("allowUserChats",true));
        JSONArray keyboard=new JSONArray().put(new JSONArray().put(button));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",false),"items",new JSONArray().put(obj("id",99,"inlineKeyboard",keyboard))));
        search().fromButton(99,0,0,button);
        AlertDialog edit=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(edit);
        clickPositive(edit);
        Recipients chooser=ReflectionHelpers.getField(search(),"chooser");
        assertNotNull(chooser);
        assertTrue(host.commands.isEmpty());
    }

    @Test public void switchButtonStopsWhenSourceDisappears(){
        JSONObject button=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Search",
            "value","original","choose",false);
        JSONArray keyboard=new JSONArray().put(new JSONArray().put(button));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",true),"items",
            new JSONArray().put(obj("id",99,"inlineKeyboard",keyboard))));
        search().fromButton(99,0,0,button);
        AlertDialog editor=ShadowAlertDialog.getLatestAlertDialog();
        EditText query=field(editor.getWindow().getDecorView(),R.string.bot_inline_query);
        assertNotNull(query);
        assertEquals("original",query.getText().toString());
        query.setText("edited");
        clickPositive(editor);
        JSONObject request=host.payloads.get(0);
        assertEquals(99,request.optJSONObject("source").optLong("id"));
        assertEquals("edited",request.optString("query"));
        assertFalse(request.has("username"));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",true),"items",new JSONArray()));
        assertEquals("botInlineClose",host.commands.get(1));
        host.onEvent(response(request.optLong("session"),"review"));
        assertEquals(2,host.commands.size());
    }
    @Test public void switchChooseSendsSelectedDestinationForReview(){
        JSONObject button=obj("type","inlineKeyboardButtonTypeSwitchInline","text","Choose",
            "value","query","choose",true,"types",obj("allowUserChats",true));
        JSONArray keyboard=new JSONArray().put(new JSONArray().put(button));
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",7,"title","Alice","write",true),"items",
            new JSONArray().put(obj("id",99,"inlineKeyboard",keyboard))));
        search().fromButton(99,0,0,button);
        clickPositive(ShadowAlertDialog.getLatestAlertDialog());
        Recipients chooser=ReflectionHelpers.getField(search(),"chooser");
        assertNotNull(chooser);
        long session=ReflectionHelpers.getField(chooser,"session");
        long serial=ReflectionHelpers.getField(chooser,"serial");
        host.onEvent(obj("event","recipients","session",session,"serial",serial,"items",
            new JSONArray().put(obj("id",8,"title","Bob"))));
        AlertDialog choices=ReflectionHelpers.getField(chooser,"dialog");
        ListView list=listView(choices.getWindow().getDecorView());
        assertNotNull(list);
        list.performItemClick(null,0,0);
        ShadowLooper.idleMainLooper();
        JSONObject request=host.payloads.get(0);
        assertEquals(8,request.optLong("target"));
        assertEquals("Bob",request.optString("targetTitle"));
        assertEquals("query",request.optString("query"));
        assertTrue(request.has("source"));
    }
}
