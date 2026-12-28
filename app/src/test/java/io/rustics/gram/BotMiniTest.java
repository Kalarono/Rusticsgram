package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,34},qualifiers="w320dp-h640dp-mdpi")
public class BotMiniTest {
    public static class Host extends ScreenTest.OfflineActivity {
        final ArrayList<String> commands=new ArrayList<>();
        final ArrayList<JSONObject> payloads=new ArrayList<>();
        String warning="";
        final TestPage page=new TestPage();
        @Override BotMini.Page miniPage(){return page;}
        @Override void cmd(String name,Object... entries){
            if(name.startsWith("botMini") || name.equals("replyKeyboardPress") || name.equals("inlineButton")){
                commands.add(name);payloads.add(obj(entries));
            }else super.cmd(name,entries);
        }
        @Override void notice(String t){warning=t;}
    }
    static final String SITE="https://games.example.org/start";
    static final String SIGNED=SITE+"#tgWebAppData=private_auth";
    ActivityController<Host> controller;
    Host host;
    Conversation room;
    JSONObject key,inline;
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
        key=obj("enabled",true,"kind","webApp","text","Open","value",SITE);
        inline=obj("type","inlineKeyboardButtonTypeWebApp","text","Open","value",SITE);
        history(3,5);
        room=ReflectionHelpers.getField(host,"conversation");
    }
    @After public void stop(){controller.pause().stop().destroy();}
    void history(int generation,int revision){
        JSONArray rows=new JSONArray().put(new JSONArray().put(key));
        JSONArray buttons=new JSONArray().put(new JSONArray().put(inline));
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",7,"title","Sample bot","user",7,"bot",true,"write",true),
            "items",new JSONArray().put(obj("id",9,"text","Mini","inlineKeyboard",buttons)),
            "replyKeyboard",obj("message",8,"revision",revision,"rows",rows)));
    }
    void keyboard(){
        BotReplyKeyboard kb=ReflectionHelpers.getField(room,"botKeyboard");
        ViewGroup strip=(ViewGroup)((ViewGroup)kb.getChildAt(0)).getChildAt(0);
        assertTrue(strip.getChildAt(0).performClick());
    }
    void pressInline(){
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        rows.openInline.button(9,0,0,inline);
    }
    static class TestPage implements BotMini.Page {
        BotMini.Callbacks events;
        String link;
        int opened,closed;
        boolean supported=true;
        @Override public boolean supported(){return supported;}
        @Override public void open(String domain,String url,BotMini.Callbacks events){
            this.events=events;
            assertEquals("games.example.org",domain);
            link=url;opened++;
        }
        @Override public void close(){closed++;}
    }

    long session(){return host.payloads.get(0).optLong("session");}
    JSONObject event(String kind,String stage){
        return obj("event","botMini","chat",7,"generation",3,"owner",123,"session",session(),
            "bot",7,"kind",kind,"stage",stage,"domain","games.example.org","label","Open");
    }
    void review(String kind){host.onEvent(event(kind,"review"));}
    void launch(String kind){
        try{host.onEvent(event(kind,"open").put("url",SIGNED));}
        catch(Exception e){throw new AssertionError(e);}
    }
    void click(int which){
        ShadowAlertDialog.getLatestAlertDialog().getButton(which).performClick();
        ShadowLooper.idleMainLooper();
    }
    AlertDialog latest(){return ShadowAlertDialog.getLatestAlertDialog();}
    static boolean text(View v,String value){
        if(v instanceof TextView && ((TextView)v).getText().toString().contains(value))return true;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)if(text(group.getChildAt(i),value))return true;
        }
        return false;
    }
    @Test public void domainAndCloseStayNativeAndBackAndMainOnlyActOnTap(){
        java.util.ArrayList<String> events=new java.util.ArrayList<>();
        MiniWindow window=new MiniWindow(host,"games.example.org",new MiniWindow.Actions(){
            public void close(){events.add("close");}
            public void send(String name){events.add(name);}
        });
        window.show(new View(host));
        android.app.Dialog dialog=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        assertTrue((dialog.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        View decor=dialog.getWindow().getDecorView();
        assertTrue(text(decor,"games.example.org"));
        assertTrue(text(decor,Texts.get(R.string.mini_loading)));
        window.ready();
        window.main("0Continue");
        assertFalse(window.primary.isEnabled());
        window.main("1Continue");
        window.back(true);
        assertTrue(events.isEmpty());
        assertTrue(window.primary.isEnabled());
        window.primary.performClick();
        window.back.performClick();
        assertEquals(java.util.Arrays.asList("main_button_pressed","back_button_pressed"),events);
        window.reset();
        assertEquals(View.GONE,window.primary.getVisibility());
        assertEquals(View.GONE,window.back.getVisibility());
        window.exit.performClick();
        assertEquals("close",events.get(2));
        window.dismiss();
        assertFalse(dialog.isShowing());
    }

    @Test public void botMenuCannotLaunchFromAReadOnlyChat(){
        host.onEvent(obj("event","history","generation",3,"chat",
            obj("id",7,"title","Sample bot","user",7,"bot",true,"write",false,
                "mediaOnly",obj("sticker",true)),"items",new JSONArray()));
        assertFalse(room.miniReady());
    }

    @Test public void domainAndAccountAppearBeforeTheSignedAppCanLoad(){
        keyboard();
        launch("keyboard");
        assertEquals(0,host.page.opened);
        review("keyboard");
        View content=latest().getWindow().getDecorView();
        assertTrue(text(content,"games.example.org"));
        assertTrue(text(content,"123"));
        assertTrue(text(content,"7"));
        assertFalse(text(content,"private_auth"));
        assertEquals(1,host.commands.size());
        click(AlertDialog.BUTTON_POSITIVE);
        assertEquals("botMiniOpen",host.commands.get(1));
        assertFalse(host.payloads.get(1).optBoolean("allowMessage"));
        assertEquals(0,host.page.opened);
        launch("keyboard");launch("keyboard");
        assertEquals(1,host.page.opened);
        assertEquals(SIGNED,host.page.link);
    }
    @Test public void dataGoesToTheBotOnceAndOnlyAfterASeparateConfirmation(){
        keyboard();review("keyboard");click(AlertDialog.BUTTON_POSITIVE);launch("keyboard");
        BotMini.Callbacks first=host.page.events;
        first.data("the exact text");first.data("substitution");
        assertTrue(text(latest().getWindow().getDecorView(),"the exact text"));
        assertEquals(2,host.commands.size());
        click(AlertDialog.BUTTON_POSITIVE);
        first.data("retry");
        assertEquals(3,host.commands.size());
        assertEquals("botMiniSend",host.commands.get(2));
        assertEquals("the exact text",host.payloads.get(2).optString("data"));
        assertEquals(session(),host.payloads.get(2).optLong("session"));
        host.onEvent(event("keyboard","sent"));
        assertEquals(1,host.page.closed);
        assertFalse(first.current());
    }
    @Test public void cancelAndKeyboardReplacementInvalidateWebRequests(){
        keyboard();review("keyboard");
        click(AlertDialog.BUTTON_NEGATIVE);
        assertEquals("botMiniClose",host.commands.get(1));
        launch("keyboard");
        assertEquals(0,host.page.opened);
        host.commands.clear();host.payloads.clear();
        keyboard();review("keyboard");click(AlertDialog.BUTTON_POSITIVE);launch("keyboard");
        host.page.events.data("pending");
        AlertDialog confirm=latest();
        history(3,6);
        assertFalse(confirm.isShowing());
        host.page.events.data("stale");
        assertEquals("botMiniClose",host.commands.get(2));
        assertEquals(3,host.commands.size());
        assertEquals(1,host.page.closed);
    }
    @Test public void mismatchedDomainOrSessionsCannotOpenTheWebView() throws Exception {
        keyboard();
        host.onEvent(event("keyboard","review").put("session",session()+1));
        host.onEvent(event("keyboard","review").put("bot",8));
        assertEquals(1,host.commands.size());
        review("keyboard");
        click(AlertDialog.BUTTON_POSITIVE);
        host.onEvent(event("keyboard","open").put("url","https://games.example.org.invalid.org/path"));
        assertEquals(0,host.page.opened);
        assertEquals("botMiniClose",host.commands.get(2));
        assertFalse(host.warning.isEmpty());
    }
    void allowBotMessage(){
        View decor=latest().getWindow().getDecorView();
        TextView open=latest().getButton(AlertDialog.BUTTON_POSITIVE);
        assertFalse(open.isEnabled());
        android.widget.CheckBox permission=findPermission(decor);
        assertNotNull(permission);
        assertFalse(permission.isChecked());
        permission.performClick();
        assertTrue(open.isEnabled());
        permission.performClick();
        assertFalse(open.isEnabled());
        permission.performClick();
        assertTrue(open.isEnabled());
    }
    private static android.widget.CheckBox findPermission(View view){
        if(view instanceof android.widget.CheckBox)return (android.widget.CheckBox)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                android.widget.CheckBox result=findPermission(group.getChildAt(i));
                if(result!=null)return result;
            }
        }
        return null;
    }
    @Test public void typedDataStaysReadableAndHiddenFormattingIsVisible(){
        String body="{\"name\":\"Маша\",\"count\":1}";
        assertEquals(body,BotMini.literal(body));
        assertEquals("a\\u202eb\\n\\\\u202e",BotMini.literal("a\u202eb\n\\u202e"));
        assertTrue(BotMini.validData("  exact \n"));
        assertFalse(BotMini.validData("\ud800"));
        assertFalse(BotMini.validData("x\0y"));
    }

    @Test public void cancellingTheBotMessagePermissionDoesNotRequestALaunch(){
        pressInline();review("inline");
        assertFalse(latest().getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
        click(AlertDialog.BUTTON_NEGATIVE);
        launch("inline");
        assertEquals(0,host.page.opened);
        assertFalse(host.commands.contains("botMiniOpen"));
    }

    @Test public void inlineAppReportsSendingAMessageToTheChat(){
        pressInline();review("inline");allowBotMessage();click(AlertDialog.BUTTON_POSITIVE);launch("inline");
        host.onEvent(event("inline","sent"));
        assertEquals(1,host.page.closed);
        assertEquals(host.getString(R.string.mini_chat_sent),host.warning);
    }

    @Test public void noSendDataFromInlineButtonsAndCloseOnPause(){
        pressInline();review("inline");allowBotMessage();click(AlertDialog.BUTTON_POSITIVE);launch("inline");
        assertTrue(host.page.events.current());
        assertTrue(host.payloads.get(1).optBoolean("allowMessage"));
        host.page.events.data("no");
        assertEquals(2,host.commands.size());
        controller.pause();
        assertFalse(host.page.events.current());
        assertEquals(1,host.page.closed);
        controller.resume();
        host.page.events.data("no");
        assertEquals("botMiniClose",host.commands.get(2));
    }
    @Test public void menuFollowsTheVerifiedAvailabilityAndDoesNotUseAnOldAction(){
        assertFalse(hasMiniAction(menuItems()));
        latest().dismiss();
        menuHistory(true);
        android.widget.ListView actions=menuItems();
        assertTrue(hasMiniAction(actions));
        menuHistory(false);
        for(int i=0;i<actions.getCount();i++){
            if(host.getText(R.string.mini_menu).equals(actions.getItemAtPosition(i)))actions.performItemClick(null,i,i);
        }
        ShadowLooper.idleMainLooper();
        assertFalse(host.commands.contains("botMiniPrepare"));
        assertFalse(hasMiniAction(menuItems()));
    }

    private void menuHistory(boolean present){
        host.onEvent(obj("event","history","generation",3,"chat",
            obj("id",7,"title","Sample bot","user",7,"bot",true,"write",true,"botMiniMenu",present),
            "items",new JSONArray()));
    }
    private android.widget.ListView menuItems(){
        ReflectionHelpers.callInstanceMethod(room,"chatMenu");
        return latest().getListView();
    }
    private boolean hasMiniAction(android.widget.ListView actions){
        for(int i=0;i<actions.getCount();i++)
            if(host.getText(R.string.mini_menu).equals(actions.getItemAtPosition(i)))return true;
        return false;
    }

    @Test public void onlyDirectBotMenuUrlsAreOfferedForReview(){
        menuHistory(true);
        ReflectionHelpers.callInstanceMethod(room,"chatMenu");
        android.widget.ListView actions=latest().getListView();
        for(int i=0;i<actions.getCount();i++){
            if(host.getText(R.string.mini_menu).equals(actions.getItemAtPosition(i))){
                actions.performItemClick(null,i,i);
                ShadowLooper.idleMainLooper();
                break;
            }
        }
        assertEquals("botMiniPrepare",host.commands.get(0));
        assertEquals("menu",host.payloads.get(0).optString("kind"));
        assertFalse(host.payloads.get(0).has("source"));
        review("menu");allowBotMessage();click(AlertDialog.BUTTON_POSITIVE);launch("menu");
        assertTrue(host.payloads.get(1).optBoolean("allowMessage"));
        assertEquals(1,host.page.opened);
        host.page.events.close();
        assertEquals("botMiniClose",host.commands.get(2));
    }
    @Test public void unavailableWebViewDoesNotFallBackToAPlainBrowser(){
        // Robolectric has no real Chromium profile or origin-restricted port.
        MiniPage page=new MiniPage(host);
        assertFalse(page.supported());
        final boolean[] failed={false};
        page.open("games.example.org",SIGNED,new BotMini.Callbacks(){
            @Override public boolean current(){return true;}
            @Override public void data(String data){fail();}
            @Override public void failed(){failed[0]=true;}
            @Override public void close(){fail();}
        });
        assertTrue(failed[0]);
        assertNull(org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
        page.close();
    }

    @Test public void oldProvidersDoNotReceiveLaunchData(){
        host.page.supported=false;
        keyboard();review("keyboard");
        if(latest().isShowing())click(AlertDialog.BUTTON_POSITIVE);
        assertFalse(host.commands.contains("botMiniOpen"));
        assertFalse(host.warning.isEmpty());
    }
    @Test public void anExpiredRequestCannotOpenTheApp(){
        keyboard();
        ShadowLooper.idleMainLooper(31,TimeUnit.SECONDS);
        assertEquals("botMiniClose",host.commands.get(1));
        assertFalse(host.warning.isEmpty());
        review("keyboard");launch("keyboard");
        assertEquals(0,host.page.opened);
    }

    @Test public void keyboardRequestsAReviewInsteadOfSendingTheCaption(){
        keyboard();
        assertEquals(1,host.commands.size());
        assertEquals("botMiniPrepare",host.commands.get(0));
        JSONObject cmd=host.payloads.get(0);
        assertEquals(7,cmd.optLong("chat"));
        assertEquals(3,cmd.optLong("generation"));
        assertEquals("keyboard",cmd.optString("kind"));
        assertTrue(cmd.optLong("session")>0);
        assertEquals(8,cmd.optJSONObject("source").optLong("id"));
        assertEquals(5,cmd.optJSONObject("source").optLong("revision"));
        assertEquals(SITE,cmd.optJSONObject("source").optJSONObject("button").optString("value"));
    }
    @Test public void inlineAppIsCheckedAsTheExactButton(){
        pressInline();
        assertEquals("botMiniPrepare",host.commands.get(0));
        JSONObject cmd=host.payloads.get(0);
        assertEquals("inline",cmd.optString("kind"));
        assertEquals(9,cmd.optJSONObject("source").optLong("id"));
        assertEquals(inline.toString(),cmd.optJSONObject("source").optJSONObject("button").toString());
    }
}
