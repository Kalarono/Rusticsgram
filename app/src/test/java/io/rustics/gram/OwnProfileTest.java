package io.rustics.gram;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import android.app.AlertDialog;
import android.widget.EditText;
import org.robolectric.shadows.ShadowAlertDialog;
import android.view.View;
import android.content.Intent;
import android.app.Activity;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class OwnProfileTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject command;
        int picker;
        @Override public void startActivityForResult(Intent intent,int request) { picker=request; }
        @Override void cmd(String name, Object... fields) {
            if ("ownProfile".equals(name)) command=obj(fields);
            else super.cmd(name,fields);
        }
    }
    private ActivityController<Host> controller;
    private Host host;
    private OwnProfile profile;
    @Before public void start() {
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.currentUser=8;
        profile=new OwnProfile(host);
    }
    @After public void stop() { profile.close(); controller.pause().stop().destroy(); }
    @Test public void openingRequestsTheCurrentAccount() {
        profile.show();
        assertNotNull(host.command);
        assertEquals("open",host.command.optString("action"));
        assertEquals(8,host.command.optLong("owner"));
        assertTrue(host.command.optLong("session")>0);
    }

    @Test public void nameFormSendsOnlyAfterExplicitSave() {
        profile.show();
        long session=host.command.optLong("session");
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","base",
                "first","Ada","last","L","username","ada","avatar",""));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","bio","bio","Hello"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        View first=CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_first));
        assertTrue(first instanceof EditText);
        ((EditText)first).setText("Grace");
        assertEquals("open",host.command.optString("action"));
        View save=CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_save_name));
        assertNotNull(save);
        save.performClick();
        assertEquals("name",host.command.optString("action"));
        assertEquals("Grace",host.command.optString("first"));
    }

    @Test public void photoPickerSurvivesStopAndRejectsAnOldSession() {
        profile.show();
        long session=host.command.optLong("session");
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","base",
                "first","Ada","last","L","username","ada","avatar",""));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","bio","bio","Hello"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View photo=CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_photo));
        assertNotNull(photo);
        photo.performClick();
        assertEquals(5104,host.picker);
        profile.pause();
        profile.resume();
        assertEquals("open",host.command.optString("action"));
        assertNotEquals(session,host.command.optLong("session"));
        assertTrue(profile.result(5104,Activity.RESULT_CANCELED,null));
        assertTrue(dialog.isShowing());
    }

    @Test public void failedLoadOffersRetryAndIgnoresAnotherAccount() {
        profile.show();
        long session=host.command.optLong("session");
        profile.event(obj("event","ownProfile","owner",9,"session",session,"kind","base",
                "first","Other","last","","username","","avatar",""));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","loadError"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View error=CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_load_error));
        assertNotNull(error);
        View retry=CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_retry));
        assertNotNull(retry);
        retry.performClick();
        assertEquals("open",host.command.optString("action"));
        assertNotEquals(session,host.command.optLong("session"));
    }

    @Test public void savedNameUsesTheServerValueAndKeepsAnUnrelatedDraft() {
        profile.show();
        long session=host.command.optLong("session");
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","base",
                "first","Ada","last","L","username","ada","avatar",""));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","bio","bio","Hello"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        EditText first=(EditText)CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_first));
        EditText bio=(EditText)CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_bio));
        first.setText(" Grace ");
        bio.setText("Draft");
        CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_save_name)).performClick();
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","saved","field","name"));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","base",
                "first","Grace","last","L","username","ada","avatar",""));
        assertEquals("Grace",first.getText().toString());
        assertEquals("Draft",bio.getText().toString());
    }

    @Test public void multilineBioDoesNotLeaveTheFormWaitingForARejectedCommand() {
        profile.show();
        long session=host.command.optLong("session");
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","base",
                "first","Ada","last","L","username","ada","avatar",""));
        profile.event(obj("event","ownProfile","owner",8,"session",session,"kind","bio","bio","Hello"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        EditText bio=(EditText)CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_bio));
        bio.setText("Hello\nWorld");
        CommunityTest.find(dialog.getWindow().getDecorView(),Texts.get(R.string.own_profile_save_bio)).performClick();
        assertEquals("open",host.command.optString("action"));
    }
}
