package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class BotLoginTest {
    public static class Host extends ScreenTest.OfflineActivity {
        String decision;
        JSONObject fields;
        int decisions,notices;
        String noticeText;
        @Override void notice(String text){notices++;noticeText=text;}
        @Override void cmd(String command,Object... values){
            if(command.equals("botLoginConfirm") || command.equals("botLoginCancel")){
                decision=command;fields=obj(values);decisions++;
            }else super.cmd(command,values);
        }
    }

    ActivityController<Host> controller;
    Host host;
    Conversation room;
    JSONObject button;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
        button=obj("text","Website","type","inlineKeyboardButtonTypeLoginUrl",
                "value","https://example.org/path","buttonId",0);
        history(3,true);
        room=ReflectionHelpers.getField(host,"conversation");
    }

    void history(int generation,boolean hasButton){
        JSONArray keyboard=new JSONArray().put(new JSONArray().put(button));
        JSONObject item=obj("id",8,"text","Choose");
        if(hasButton)try{item.put("inlineKeyboard",keyboard);}catch(Exception e){throw new AssertionError(e);}
        host.onEvent(obj("event","history","generation",generation,"chat",
                obj("id",7,"title","Bot","write",true),"items",new JSONArray().put(item)));
    }

    void press(){
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        rows.openInline.button(8,0,0,button);
        assertNotNull(host.lastInline);
    }

    JSONObject answer(String action,long serial,String mode,String domain,String url,boolean write){
        JSONObject login=obj("action",action,"serial",serial,"domain",domain,"bot",42,
                "owner",123,"mode",mode,"requestWrite",write,"attempt",host.lastInline.optLong("loginAttempt"));
        if(url!=null)try{login.put("url",url);}catch(Exception e){throw new AssertionError(e);}
        return obj("event","inlineAnswer","chat",7,"token",0,"generation",3,
                "source",obj("id",8,"row",0,"column",0,"button",button),"login",login);
    }

    static void click(int which){
        ShadowAlertDialog.getLatestAlertDialog().getButton(which).performClick();
        ShadowLooper.idleMainLooper();
    }

    static CheckBox checkbox(View view){
        if(view instanceof CheckBox)return (CheckBox)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                CheckBox found=checkbox(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    static boolean containsText(View view,String text){
        if(view instanceof TextView && ((TextView)view).getText().toString().contains(text))return true;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)
                if(containsText(group.getChildAt(i),text))return true;
        }
        return false;
    }

    @After public void stop(){controller.pause().stop().destroy();}

    @Test public void acceptsOnlyOrdinaryHttpsDomains() {
        assertEquals("example.org",BotLogin.domain("https://example.org/path?x=1"));
        assertEquals("example.org",BotLogin.domain("https://EXAMPLE.org:443/path"));
        for(String url:new String[]{"http://example.org","https://user@example.org",
                "https://example.org:8443","https://example.org\\@evil.org","https://127.0.0.1",
                "https://localhost","https://example.org%2fevil.org","https://example.org.",
                "https://device.local","https://device.lan","https://device.home.arpa"})
            assertNull(url,BotLogin.domain(url));
    }

    @Test public void showsTheDataSharedAndNamesTheLoginAction(){
        press();
        host.onEvent(answer("review",91,"login","example.org",null,true));
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        View details=prompt.getWindow().getDecorView();
        assertTrue(containsText(details,"фото"));
        assertTrue(containsText(details,"имя"));
        assertEquals("Войти",prompt.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
    }

    static void delay(){
        Shadow.<ShadowLooper>extract(android.os.Looper.getMainLooper())
            .idleFor(java.time.Duration.ofSeconds(31));
    }

    @Test public void timeoutBeforeReviewExplainsRetryAndRejectsLatePrompts(){
        press();
        JSONObject first=answer("review",80,"login","example.org",null,true);
        int start=host.notices;
        delay();
        assertEquals(start+1,host.notices);
        assertFalse(host.noticeText.isEmpty());
        assertEquals("botLoginCancel",host.decision);
        assertTrue(host.fields.optLong("attempt")>0);
        press();
        AlertDialog before=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(first);
        assertSame(before,ShadowAlertDialog.getLatestAlertDialog());
        host.onEvent(answer("review",81,"login","example.org",null,true));
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(prompt.isShowing());
        delay();
        assertTrue(prompt.isShowing());
        assertEquals(start+1,host.notices);
        click(AlertDialog.BUTTON_NEGATIVE);
        delay();
        assertEquals(start+1,host.notices);
    }

    @Test public void timeoutAfterConfirmationCannotLaunchALateUrl(){
        press();
        host.onEvent(answer("review",91,"login","example.org",null,true));
        click(AlertDialog.BUTTON_POSITIVE);
        int start=host.notices;
        delay();
        assertEquals(start+1,host.notices);
        assertEquals("botLoginCancel",host.decision);
        assertEquals(91,host.fields.optLong("serial"));
        host.onEvent(answer("open",91,"login","example.org","https://example.org/signed?secret=1",true));
        ShadowActivity activity=Shadow.extract(host);
        assertNull(activity.getNextStartedActivity());
        assertEquals(start+1,host.notices);
    }

    @Test public void timeoutIsCancelledOnErrorOrScreenChange(){
        press();
        int start=host.notices;
        host.onEvent(answer("failed",93,"login","example.org",null,false));
        assertEquals(start+1,host.notices);
        press();
        history(3,false);
        delay();
        assertEquals(start+1,host.notices);
    }

    @Test public void loginRequiresConsentAndWriteIsOptIn(){
        press();
        JSONObject review=answer("review",91,"login","example.org",null,true);
        host.onEvent(review);
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(prompt);
        View details=prompt.getWindow().getDecorView();
        assertTrue(containsText(details,"example.org"));
        assertTrue(containsText(details,"123"));
        assertTrue(containsText(details,"42"));
        CheckBox write=checkbox(prompt.getWindow().getDecorView());
        assertNotNull(write);
        assertFalse(write.isChecked());
        assertEquals(0,host.decisions);
        host.onEvent(review);
        assertSame(prompt,ShadowAlertDialog.getLatestAlertDialog());
        click(AlertDialog.BUTTON_POSITIVE);
        assertEquals("botLoginConfirm",host.decision);
        assertEquals(91,host.fields.optLong("serial"));
        assertFalse(host.fields.optBoolean("allowWrite"));
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer("open",91,"login","example.org","https://example.org/signed?secret=1",true));
        Intent opened=activity.getNextStartedActivity();
        assertNotNull(opened);
        assertEquals("https://example.org/signed?secret=1",opened.getDataString());
        assertTrue(opened.getSelector().hasCategory(Intent.CATEGORY_APP_BROWSER));
        host.onEvent(answer("open",91,"login","example.org","https://example.org/signed?secret=1",true));
        assertNull(activity.getNextStartedActivity());
    }

    @Test public void cancellationAndChangedMessagesInvalidateConsent(){
        press();
        host.onEvent(answer("review",92,"direct","example.org",null,false));
        click(AlertDialog.BUTTON_NEGATIVE);
        assertEquals("botLoginCancel",host.decision);
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer("open",92,"direct","example.org","https://example.org/signed",false));
        assertNull(activity.getNextStartedActivity());
        press();
        host.onEvent(answer("review",93,"login","example.org",null,false));
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        history(3,false);
        assertFalse(prompt.isShowing());
        host.onEvent(answer("open",93,"login","example.org","https://example.org/signed",false));
        assertNull(activity.getNextStartedActivity());
    }

    @Test public void rejectsDomainSubstitutionAndReviewsFallbackSeparately(){
        press();
        host.onEvent(answer("review",94,"login","evil.org",null,false));
        assertEquals(0,host.decisions);
        host.onEvent(answer("review",95,"login","example.org",null,false));
        click(AlertDialog.BUTTON_POSITIVE);
        host.onEvent(answer("review",96,"link","example.org",null,false));
        AlertDialog fallback=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(fallback.isShowing());
        assertNull(checkbox(fallback.getWindow().getDecorView()));
        click(AlertDialog.BUTTON_POSITIVE);
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer("open",96,"link","example.org","https://evil.org/signed",false));
        assertNull(activity.getNextStartedActivity());
    }

    @Test public void accountChangeRevokesConsentAndAllowsNewSerialSequence(){
        press();
        host.onEvent(answer("review",97,"login","example.org",null,true));
        AlertDialog old=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","me","id",456,"name","Other"));
        assertFalse(old.isShowing());
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer("open",97,"login","example.org","https://example.org/signed",true));
        assertNull(activity.getNextStartedActivity());
        press();
        JSONObject next=answer("review",1,"login","example.org",null,true);
        try{next.getJSONObject("login").put("owner",456);}catch(Exception e){throw new AssertionError(e);}
        host.onEvent(next);
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(prompt.isShowing());
        CheckBox write=checkbox(prompt.getWindow().getDecorView());
        assertNotNull(write);
        write.setChecked(true);
        click(AlertDialog.BUTTON_POSITIVE);
        assertTrue(host.fields.optBoolean("allowWrite"));
    }

    @Test public void acceptsSignedButtonIdsAndRejectsOtherTypes(){
        try{
            button.put("buttonId",-1);
            assertTrue(BotLogin.button(button));
            button.put("buttonId",2147483648L);
            assertFalse(BotLogin.button(button));
            button.put("buttonId","0");
            assertFalse(BotLogin.button(button));
        }catch(Exception e){throw new AssertionError(e);}
    }

    @Test public void ignoresUnmatchedEventsAndRequiresOriginalLinkForFallback(){
        press();
        ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer("open",100,"login","example.org","https://example.org/signed",false));
        assertNull(activity.getNextStartedActivity());
        JSONObject wrong=answer("review",101,"login","example.org",null,false);
        try{wrong.put("generation",4);}catch(Exception e){throw new AssertionError(e);}
        host.onEvent(wrong);
        assertEquals(0,host.decisions);
        wrong=answer("review",102,"login","example.org",null,false);
        try{wrong.getJSONObject("source").put("button",obj("text","Website",
                "type","inlineKeyboardButtonTypeLoginUrl","value","https://example.org/path","buttonId",1));}
        catch(Exception e){throw new AssertionError(e);}
        host.onEvent(wrong);
        assertEquals(0,host.decisions);
        host.onEvent(answer("review",103,"link","example.org",null,false));
        click(AlertDialog.BUTTON_POSITIVE);
        host.onEvent(answer("open",103,"link","example.org","https://example.org/changed",false));
        assertNull(activity.getNextStartedActivity());
    }
}
