package io.rustics.gram;

import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.ListView;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=23)
public class GlobalSearchTest {
    public static class Activity extends MainActivity {
        String command;
        JSONObject fields;
        @Override void cmd(String command, Object... fields) {
            this.command=command;
            this.fields=obj(fields);
        }
    }

    @Test public void ignoresPreviousQueryAndOpensSelectedMessage() throws Exception {
        Activity activity=Robolectric.buildActivity(Activity.class).get();
        activity.ui=new Ui(activity);
        GlobalSearch search=new GlobalSearch(activity);
        search.show();
        EditText query=ReflectionHelpers.getField(search,"query");
        query.setText("current");
        search.render(new JSONObject("{\"query\":\"old\",\"items\":[{\"chat\":1,\"message\":2}]}"));
        AlertDialog dialog=ReflectionHelpers.getField(search,"dialog");
        ListView list=findList(dialog.getWindow().getDecorView());
        assertEquals(0,list.getCount());
        search.render(new JSONObject("{\"query\":\"current\",\"items\":[{\"chat\":7,\"message\":8,\"title\":\"Chat\",\"text\":\"Text\"}]}"));
        assertEquals(1,list.getCount());
        list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
        assertEquals("globalOpen",activity.command);
        assertEquals(7,activity.fields.optLong("chat"));
        assertEquals(8,activity.fields.optLong("message"));
    }

    private static ListView findList(android.view.View view) {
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
