package io.rustics.gram;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.ListView;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import java.util.LinkedHashSet;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=23)
public class RecipientsTest {
    @Test public void searchRejectsStaleResultsAndRetainsSelection() {
        ScreenTest.OfflineActivity host=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup().get();
        LinkedHashSet<Long> changed=new LinkedHashSet<>();
        Recipients.show(host,"Чаты",false,new LinkedHashSet<>(),new LinkedHashSet<>(),
            (id,checked)->{if(checked)changed.add(id);else changed.remove(id);},null);
        Object chooser=host.recipients;
        long session=ReflectionHelpers.getField(chooser,"session");
        long serial=ReflectionHelpers.getField(chooser,"serial");
        AlertDialog dialog=ReflectionHelpers.getField(chooser,"dialog");
        ListView list=findList(dialog.getWindow().getDecorView());
        Recipients.event(host,obj("session",session,"serial",serial,"items",new JSONArray().put(obj("id",7,"title","First"))));
        list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
        EditText search=ReflectionHelpers.getField(chooser,"search"); search.setText("second");
        Recipients.event(host,obj("session",session,"serial",serial,"items",new JSONArray().put(obj("id",99,"title","Old"))));
        assertEquals(0,list.getCount());
        org.robolectric.shadows.ShadowLooper looper=org.robolectric.shadow.api.Shadow.extract(android.os.Looper.getMainLooper());
        looper.idleFor(250,java.util.concurrent.TimeUnit.MILLISECONDS);
        long current=ReflectionHelpers.getField(chooser,"serial");
        Recipients.event(host,obj("session",session,"serial",current,"items",new JSONArray().put(obj("id",8,"title","Second"))));
        list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        looper.idle();
        assertTrue(changed.contains(7L)); assertTrue(changed.contains(8L));
    }
    private static ListView findList(android.view.View view) {
        if(view instanceof ListView)return (ListView)view;
        if(view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) { ListView found=findList(group.getChildAt(i)); if(found!=null)return found; }
        }
        return null;
    }
}
