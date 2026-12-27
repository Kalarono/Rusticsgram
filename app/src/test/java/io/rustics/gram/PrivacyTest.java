package io.rustics.gram;

import android.app.AlertDialog;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PrivacyTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject lastPrivacy;
        String lastCommand;
        @Override void cmd(String command,Object... fields) {
            if(command.startsWith("privacy")) {lastCommand=command; lastPrivacy=obj(fields);}
            else super.cmd(command,fields);
        }
    }
    @Test public void showsOnlyRulesForTheOpenSession() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        Privacy privacy=new Privacy(host);
        privacy.show();
        assertEquals("privacyOpen",host.lastCommand);
        long token=host.lastPrivacy.optLong("token");
        JSONObject event=obj("event","privacy","kind","rules","token",token+1,"key","phone",
            "revision",10,"base","contacts","rules",new JSONArray().put(obj("@type","userPrivacySettingRuleAllowContacts")));
        privacy.event(event);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        android.widget.Button phone=dialog.getWindow().getDecorView().findViewWithTag("privacy_phone");
        assertTrue(phone.getText().toString().contains(Texts.get(R.string.privacy_loading)));
        try {event.put("token",token);} catch(Exception e) {throw new AssertionError(e);}
        privacy.event(event);
        android.widget.Button updated=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView().findViewWithTag("privacy_phone");
        assertTrue(updated.getText().toString().contains(Texts.get(R.string.privacy_contacts)));
        privacy.close();
        assertEquals("privacyClose",host.lastCommand);
    }

    @Test public void summaryWarnsAboutExceptionsToTheDefaultRule() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        Privacy privacy=new Privacy(host);
        privacy.show();
        privacy.event(obj("event","privacy","kind","rules","token",host.lastPrivacy.optLong("token"),"key","phone",
            "revision",10,"base","nobody","exceptions",true,"rules",new JSONArray().put(
                obj("@type","userPrivacySettingRuleAllowUsers","user_ids",new JSONArray().put(123)))));
        AlertDialog page=ShadowAlertDialog.getLatestAlertDialog();
        android.widget.Button phone=page.getWindow().getDecorView().findViewWithTag("privacy_phone");
        assertTrue(phone.getText().toString().contains("с исключениями"));
        privacy.close();
    }

    @Test public void changingBaseRequiresExplicitConfirmation() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        Privacy privacy=new Privacy(host);
        privacy.show();
        long token=host.lastPrivacy.optLong("token");
        privacy.event(obj("event","privacy","kind","rules","token",token,"key","phone",
            "revision",10,"base","all","rules",new JSONArray().put(obj("@type","userPrivacySettingRuleAllowAll"))));
        AlertDialog page=ShadowAlertDialog.getLatestAlertDialog();
        page.getWindow().getDecorView().findViewWithTag("privacy_phone").performClick();
        page.getWindow().getDecorView().findViewWithTag("privacy_base_nobody").performClick();
        assertNotEquals("privacyChange",host.lastCommand);
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals("privacyChange",host.lastCommand);
        assertTrue(host.lastPrivacy.optBoolean("confirmed"));
        assertEquals("nobody",host.lastPrivacy.optString("base"));
        privacy.close();
    }

    @Test public void changedBlockedPageDismissesOldConfirmation() {
        Host host=Robolectric.buildActivity(Host.class).setup().get();
        Privacy privacy=new Privacy(host);
        privacy.show();
        long token=host.lastPrivacy.optLong("token");
        AlertDialog page=ShadowAlertDialog.getLatestAlertDialog();
        page.getWindow().getDecorView().findViewWithTag("privacy_blocked").performClick();
        privacy.event(obj("event","privacy","kind","blocked","token",token,"revision",20,
            "offset",0,"total",1,"rows",new JSONArray().put(obj("name","Ada"))));
        page.getWindow().getDecorView().findViewWithTag("privacy_block_0").performClick();
        AlertDialog confirmation=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirmation.isShowing());
        privacy.event(obj("event","privacy","kind","blocked","token",token,"revision",21,
            "offset",0,"total",1,"rows",new JSONArray().put(obj("name","Bea"))));
        assertFalse(confirmation.isShowing());
        assertNotEquals("privacyUnblock",host.lastCommand);
        privacy.close();
    }
}
