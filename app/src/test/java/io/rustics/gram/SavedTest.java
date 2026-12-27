package io.rustics.gram;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import android.app.AlertDialog;
import android.view.View;
import android.widget.ListView;
import android.widget.Button;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=23)
public class SavedTest {
    public static class Activity extends MainActivity {
        String command;
        JSONObject fields;
        @Override void cmd(String command, Object... fields) {
            this.command=command;
            this.fields=obj(fields);
        }
    }
    @Test public void openingRequestsOwnSavedMessages() {
        Activity activity=Robolectric.buildActivity(Activity.class).get();
        activity.ui=new Ui(activity);
        Saved saved=new Saved(activity);
        saved.show();
        assertEquals("saved",activity.command);
        assertEquals("show",activity.fields.optString("action"));
        saved.close();
    }
    @Test public void selectingAGroupedResultOpensItsMessage() throws Exception {
        Activity activity=Robolectric.buildActivity(Activity.class).get();
        activity.ui=new Ui(activity);
        Saved saved=new Saved(activity);
        saved.show();
        saved.event(new JSONObject("{\"token\":1,\"query\":\"\",\"items\":[{\"message\":42,\"source\":\"c:1\",\"title\":\"Source\",\"kind\":\"photo\",\"text\":\"Picture\"}]}"));
        AlertDialog dialog=ReflectionHelpers.getField(saved,"dialog");
        ListView list=findList(dialog.getWindow().getDecorView());
        assertNotNull(list);
        int position=0;
        while(position<list.getCount() && !list.getAdapter().isEnabled(position)) position++;
        assertTrue(position<list.getCount());
        list.performItemClick(list.getAdapter().getView(position,null,list),position,position);
        assertEquals("saved",activity.command);
        assertEquals("open",activity.fields.optString("action"));
        assertEquals(42,activity.fields.optLong("message"));
    }
    @Test public void chatCanBeOpenedAfterItIsReady() throws Exception {
        Activity activity=Robolectric.buildActivity(Activity.class).get();
        activity.ui=new Ui(activity);
        Saved saved=new Saved(activity);
        saved.show();
        Button chat=ReflectionHelpers.getField(saved,"chat");
        assertFalse(chat.isEnabled());
        saved.event(new JSONObject("{\"token\":1,\"query\":\"\",\"chatReady\":true}"));
        assertTrue(chat.isEnabled());
        chat.performClick();
        assertEquals("chat",activity.fields.optString("action"));
    }
    private static ListView findList(View view) {
        if(view instanceof ListView)return (ListView)view;
        if(view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) {
                ListView found=findList(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }
}
