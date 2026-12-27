package io.rustics.gram;

import android.app.AlertDialog;
import android.view.ViewGroup;
import android.view.View;
import android.widget.EditText;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h720dp-mdpi")
public class BotShareTest {
    public static class Host extends ScreenTest.OfflineActivity {
        String shareCommand;
        JSONObject shareFields;
        int shareCommands;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("botShareConfirm") || command.equals("botShareCancel")){
                shareCommand=command;shareFields=obj(fields);shareCommands++;
            } else super.cmd(command,fields);
        }
    }

    ActivityController<Host> controller;
    Host host;
    Conversation room;
    int currentRevision;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
        history(3,12);
        room=ReflectionHelpers.getField(host,"conversation");
    }

    void history(int generation,int revision){
        history(generation,revision,"contact");
    }

    void history(int generation,int revision,String kind){
        currentRevision=revision;
        JSONObject keyboard=obj("message",8,"revision",revision,"rows",new JSONArray().put(
            new JSONArray().put(obj("text","Произвольная надпись","kind",kind,"enabled",true))));
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",7,"title","Bot","user",42,"bot",true,"write",true),
            "items",new JSONArray(),"replyKeyboard",keyboard));
    }

    void pressKey(){
        BotReplyKeyboard keyboard=ReflectionHelpers.getField(room,"botKeyboard");
        ViewGroup strip=(ViewGroup)((ViewGroup)keyboard.getChildAt(0)).getChildAt(0);
        assertTrue(strip.getChildAt(0).performClick());
        assertNotNull(host.lastBotKey);
    }

    void request(long token){
        request(token,"contact",42);
    }

    void request(long token,String kind,long bot){
        host.onEvent(obj("event","botShare","token",token,"chat",7,"generation",3,
            "message",8,"revision",currentRevision,"row",0,"column",0,"kind",kind,
            "bot",bot,"firstName","Anna","lastName","Lee","phone","+123456"));
    }

    static void click(int button){
        ShadowAlertDialog.getLatestAlertDialog().getButton(button).performClick();
        ShadowLooper.idleMainLooper();
    }

    static EditText field(View view,String hint){
        if(view instanceof EditText && hint.contentEquals(((EditText)view).getHint()))return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=field(group.getChildAt(i),hint);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @After public void stop(){controller.pause().stop().destroy();}

    @Test public void showsTheEntireAccountNameIncludingSupplementaryCharacters(){
        StringBuilder name=new StringBuilder("A");
        for(int i=0;i<41;i++)name.appendCodePoint(0x1f600);
        name.append("Z");
        pressKey();
        host.onEvent(obj("event","botShare","token",91,"chat",7,"generation",3,
            "message",8,"revision",12,"row",0,"column",0,"kind","contact",
            "bot",42,"firstName",name.toString(),"lastName","Lee","phone","+123456"));
        AlertDialog form=ShadowAlertDialog.getLatestAlertDialog();
        String shown=((TextView)form.findViewById(android.R.id.message)).getText().toString();
        assertTrue(shown.contains(name+" Lee"));
        assertEquals(0,host.shareCommands);
    }

    @Test public void contactRequiresExplicitConsentAndPreservesDraft(){
        EditText draft=ReflectionHelpers.getField(room,"draft");
        draft.setText("Keep my draft");
        pressKey();
        request(91);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        String details=((TextView)dialog.findViewById(android.R.id.message)).getText().toString();
        assertTrue(details.contains("42"));
        assertTrue(details.contains("Anna Lee"));
        assertTrue(details.contains("+123456"));
        assertFalse(details.contains("Произвольная надпись"));
        assertEquals(0,host.shareCommands);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("botShareConfirm",host.shareCommand);
        assertEquals(91,host.shareFields.optLong("token"));
        assertFalse(host.shareFields.has("phone"));
        assertEquals("Keep my draft",draft.getText().toString());
        request(91);
        assertEquals(1,host.shareCommands);
    }

    @Test public void cancelAndStaleKeyboardNeverSend(){
        request(90);
        assertEquals("botShareCancel",host.shareCommand);
        pressKey();
        request(91,"contact",99);
        assertEquals("botShareCancel",host.shareCommand);
        pressKey();
        request(92);
        history(3,13);
        ShadowLooper.idleMainLooper();
        assertEquals("botShareCancel",host.shareCommand);
        assertEquals(92,host.shareFields.optLong("token"));
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    private void visibleRecipient(AlertDialog dialog) {
        View decor=dialog.getWindow().getDecorView();
        decor.measure(View.MeasureSpec.makeMeasureSpec(280,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(460,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,280,460);
        java.util.ArrayList<View> lines=new java.util.ArrayList<>();
        decor.findViewsWithText(lines,"ID 42",View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1,lines.size());
        TextView text=(TextView)lines.get(0);
        android.text.Layout layout=text.getLayout();
        assertTrue(text.isShown() && layout!=null && layout.getLineCount()>0);
        for(int i=0;i<layout.getLineCount();i++){
            assertEquals("The bot ID must be readable before sending",0,layout.getEllipsisCount(i));
        }
        assertEquals(text.length(),layout.getLineEnd(layout.getLineCount()-1));
    }

    @Test @Config(qualifiers="w280dp-h460dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void narrowLocationFormAndReviewKeepTheBotIdentityVisible(){
        history(3,13,"location");
        pressKey();
        request(91,"location",42);
        AlertDialog form=ShadowAlertDialog.getLatestAlertDialog();
        visibleRecipient(form);
        View decor=form.getWindow().getDecorView();
        field(decor,Texts.get(R.string.ui_latitude_from_90_to_90)).setText("55.5");
        field(decor,Texts.get(R.string.ui_longitude_from_180_to_180)).setText("37.5");
        click(AlertDialog.BUTTON_POSITIVE);
        AlertDialog review=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(form,review);
        visibleRecipient(review);
        assertEquals(0,host.shareCommands);
    }

    @Test public void locationIsEnteredAndConfirmedSeparately(){
        history(3,13,"location");
        pressKey();
        request(91,"location",42);
        AlertDialog form=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(form);
        EditText latitude=field(form.getWindow().getDecorView(),Texts.get(R.string.ui_latitude_from_90_to_90));
        EditText longitude=field(form.getWindow().getDecorView(),Texts.get(R.string.ui_longitude_from_180_to_180));
        assertNotNull(latitude);assertNotNull(longitude);
        latitude.setText("55.5");longitude.setText("37.5");
        assertEquals(0,host.shareCommands);
        click(AlertDialog.BUTTON_POSITIVE);
        assertNotSame(form,ShadowAlertDialog.getLatestAlertDialog());
        assertEquals(0,host.shareCommands);
        click(AlertDialog.BUTTON_POSITIVE);
        assertEquals("botShareConfirm",host.shareCommand);
        assertEquals("location",host.shareFields.optString("kind"));
        assertEquals(55.5,host.shareFields.optDouble("latitude"),0);
        assertEquals(37.5,host.shareFields.optDouble("longitude"),0);
        assertEquals(0,host.shareFields.optInt("accuracy"));
    }

    @Test public void cancelDoesNotRequestLocationOrSend(){
        history(3,13,"location");
        pressKey();
        request(91,"location",42);
        click(AlertDialog.BUTTON_NEGATIVE);
        assertEquals("botShareCancel",host.shareCommand);
        assertFalse(host.shareFields.has("latitude"));
        assertEquals(1,host.shareCommands);
    }

    @Test public void accountChangeBeforeConsentCannotSend(){
        pressKey();
        request(91);
        host.onEvent(obj("event","me","id",456,"name","Other"));
        click(AlertDialog.BUTTON_POSITIVE);
        assertEquals("botShareCancel",host.shareCommand);
        assertEquals(1,host.shareCommands);
    }
}
