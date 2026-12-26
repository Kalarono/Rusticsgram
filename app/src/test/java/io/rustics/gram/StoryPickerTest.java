package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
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
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StoryPickerTest {
    public static class Host extends ScreenTest.OfflineActivity {
        long check;
        @Override void cmd(String command,Object... fields){
            if(command.equals("checkStory"))check=obj(fields).optLong("token");
            else super.cmd(command,fields);
        }
    }
    private ActivityController<Host> controller;
    private Host host;
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    @Test public void videoChoiceOpensTheDocumentPickerWithoutPublishing(){
        host.attachments.checkStory();
        assertTrue(host.check>0);
        host.attachments.storyAllowed(obj("token",host.check,"owner",9));
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(choices.getListView());
        int video=-1;
        for(int i=0;i<choices.getListView().getCount();i++)
            if("Видео".equals(choices.getListView().getItemAtPosition(i)))video=i;
        assertTrue(video>=0);
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(video);
        ShadowActivity.IntentForResult picker=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
        assertEquals("video/*",picker.intent.getType());
        host.onActivityResult(picker.requestCode,Host.RESULT_CANCELED,null);
        assertEquals(0,host.uploads);
    }

    @Test public void accountChangeWhileChoosingDoesNotOpenTheOldPicker(){
        host.attachments.checkStory();
        host.attachments.storyAllowed(obj("token",host.check,"owner",9));
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        ReflectionHelpers.setField(host.client,"epoch",host.client.epoch()+1);
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(1);
        assertNull(Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult());
        assertEquals(0,host.uploads);
    }
}
