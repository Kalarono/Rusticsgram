package io.rustics.gram;

import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;
import org.json.JSONObject;
import android.app.AlertDialog;
import android.content.ClipboardManager;
import org.robolectric.util.ReflectionHelpers;
import android.content.DialogInterface;
import org.robolectric.shadows.ShadowAlertDialog;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class MessageLinksTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject command;
        String notice;
        @Override void notice(String text) { notice=text; }
        @Override void cmd(String name,Object... fields) {
            if(name.equals("messageLink"))command=Native.obj(fields);
            else super.cmd(name,fields);
        }
    }

    @Test public void openingRequestsResolutionBeforeNavigation() {
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host host=controller.get();
        MessageLinks links=new MessageLinks(host);
        assertTrue(links.open("tg://privatepost?channel=12345&post=67"));
        assertNotNull(host.command);
        assertEquals("resolve",host.command.optString("action"));
        assertEquals("https://t.me/c/12345/67",host.command.optString("url"));
        controller.pause().stop().destroy();
    }

    @Test public void confirmsTargetAndAccountBeforeVisiting() {
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host host=controller.get();
        MessageLinks links=new MessageLinks(host);
        links.open("https://t.me/ExampleChannel/15");
        long request=host.command.optLong("request");
        links.event(Native.obj("event","messageLink","action","resolved","request",request,
                "chat",-1000000001234L,"message",12,"generation",3,"token",7,"title","Example"));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertEquals("resolve",host.command.optString("action"));
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals("visit",host.command.optString("action"));
        assertEquals(7,host.command.optLong("token"));
        assertEquals(12,host.command.optLong("message"));
        links.event(Native.obj("event","messageLink","action","error","request",request));
        assertEquals(Texts.get(R.string.ml_unavailable),host.notice);
        controller.pause().stop().destroy();
    }

    @Test public void copyUsesOnlyTheMatchingAccountAndMessage() {
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host host=controller.get();
        MessageLinks links=new MessageLinks(host);
        links.copy(77,12,3);
        long request=host.command.optLong("request");
        ClipboardManager clipboard=host.getSystemService(ClipboardManager.class);
        links.event(Native.obj("event","messageLink","action","copy","request",request,
                "chat",77,"message",13,"generation",3,"url","https://t.me/c/12345/67"));
        assertFalse(clipboard.hasPrimaryClip());
        int epoch=host.client.epoch();
        ReflectionHelpers.setField(host.client,"epoch",epoch+1);
        links.event(Native.obj("event","messageLink","action","copy","request",request,
                "chat",77,"message",12,"generation",3,"url","https://t.me/c/12345/67"));
        assertFalse(clipboard.hasPrimaryClip());
        ReflectionHelpers.setField(host.client,"epoch",epoch);
        links.event(Native.obj("event","messageLink","action","copy","request",request,
                "chat",77,"message",12,"generation",3,"url","https://t.me/c/12345/67"));
        assertEquals("https://t.me/c/12345/67",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        controller.pause().stop().destroy();
    }

    @Test public void acceptsOnlyMessageLinks() {
        assertTrue(MessageLinks.supported("https://t.me/ExampleChannel/15"));
        assertTrue(MessageLinks.supported("https://t.me/c/12345/67"));
        assertTrue(MessageLinks.supported("tg://resolve?domain=ExampleChannel&post=15"));
        assertTrue(MessageLinks.supported("tg://privatepost?channel=12345&post=67"));
        assertFalse(MessageLinks.supported("tg://join?invite=abc"));
        assertFalse(MessageLinks.supported("https://t.me.evil.example/ExampleChannel/15"));
        assertFalse(MessageLinks.supported("https://t.me/ExampleChannel/15?comment=22"));
        assertFalse(MessageLinks.supported("https://t.me@evil.example/ExampleChannel/15"));
    }
}
