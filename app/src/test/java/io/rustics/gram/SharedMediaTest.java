package io.rustics.gram;

import android.widget.Button;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class SharedMediaTest {
    @Test public void ignoresStaleResultsAndHandlesEmptyPageAndErrors() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Chat"),"items",new JSONArray(),"generation",3));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        LinearLayout page=ReflectionHelpers.getField(host,"page");
        SharedMedia media=new SharedMedia(host,room,3,page); media.open();
        long token=ReflectionHelpers.getField(media,"token");
        Button next=ReflectionHelpers.getField(media,"next"), retry=ReflectionHelpers.getField(media,"retry");
        media.event(obj("generation",3,"token",token-1,"category","media","more",true));
        assertFalse(next.isEnabled());
        media.event(obj("generation",3,"token",token,"category","media","more",true,"items",new JSONArray()));
        assertTrue(next.isEnabled());
        media.event(obj("generation",3,"token",token,"category","media","more",true,"error","Ошибка"));
        assertFalse(next.isEnabled()); assertTrue(retry.isEnabled());
        media.close(); assertNull(ReflectionHelpers.getField(media,"box"));
    }
    @Test public void secretChatResultsStayInSecureConversationWindow() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Secret","secret",9),"items",new JSONArray(),"generation",3));
        assertTrue((host.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        LinearLayout page=ReflectionHelpers.getField(host,"page");
        SharedMedia media=new SharedMedia(host,room,3,page); media.open();
        long token=ReflectionHelpers.getField(media,"token");
        media.event(obj("generation",3,"token",token,"category","media","items",
            new JSONArray().put(obj("id",10,"date",10,"text","Скрытое сообщение"))));
        android.widget.ListView items=ReflectionHelpers.getField(media,"items");
        assertEquals(1,items.getAdapter().getCount());
        assertTrue(items.getAdapter().getItem(0).toString().contains("Скрытое сообщение"));
        media.close();
    }
}
