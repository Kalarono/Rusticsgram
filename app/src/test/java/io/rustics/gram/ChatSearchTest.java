package io.rustics.gram;

import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class ChatSearchTest {
    @Test public void searchFocusIsVisibleAndDoesNotFollowRecycledRows() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        JSONArray items=new JSONArray().put(obj("id",10,"text","before")).put(obj("id",11,"text","hit"));
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Chat"),"items",items,
            "generation",3,"focus",11,"detached",true));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        android.widget.ListView list=ReflectionHelpers.getField(room,"list");
        android.view.View hit=rows.getView(1,null,list);
        assertNotNull(hit.getBackground());
        assertNull(rows.getView(0,hit,list).getBackground());
    }

    @Test public void controlsIgnoreStaleResultsAndClose() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Chat"),"items",new JSONArray(),"generation",3));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        LinearLayout page=ReflectionHelpers.getField(host,"page");
        ChatSearch search=new ChatSearch(host,room,3,page,false); search.open();
        EditText query=ReflectionHelpers.getField(search,"query"); query.setText("hello");
        ReflectionHelpers.callInstanceMethod(search,"find");
        long token=ReflectionHelpers.getField(search,"token");
        Button next=ReflectionHelpers.getField(search,"next");
        search.event(obj("generation",3,"token",token-1,"index",1,"count",2));
        assertFalse(next.isEnabled());
        search.event(obj("generation",3,"token",token,"index",1,"count",2));
        assertTrue(next.isEnabled());
        search.close();
        assertNull(ReflectionHelpers.getField(search,"box"));
    }
    @Test public void secretSearchDisablesSuggestionsAndKeepsSecureWindow() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Secret","secret",9),"items",new JSONArray(),"generation",3));
        assertTrue((host.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        LinearLayout page=ReflectionHelpers.getField(host,"page");
        ChatSearch search=new ChatSearch(host,room,3,page,true); search.open();
        EditText query=ReflectionHelpers.getField(search,"query");
        assertTrue((query.getInputType() & android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)!=0);
        assertTrue((query.getImeOptions() & android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)!=0);
        assertFalse(query.isSaveEnabled());
        search.close();
    }
}
