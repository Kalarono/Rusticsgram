package io.rustics.gram;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AccountBoundaryTest {
    private final List<String> visible=new ArrayList<>();
    private final Native.Listener screen=e->visible.add(e.optString("event"));
    private Native client;

    @Before public void connectOffline(){
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        client=Native.get(RuntimeEnvironment.getApplication());
        ReflectionHelpers.setField(client,"started",true);
        client.attach(screen);
    }

    @After public void close(){
        client.detach(screen);
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
    }

    private void receive(JSONObject message){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,message),
            from(int.class,client.epoch()));
    }

    @Test public void aDetachedReceiptIsNeverReplayedIntoTheSelectedAccount(){
        client.detach(screen);
        receive(obj("event","sent","chat",7,"token",3,"ok",true));
        client.change(2,false);
        client.attach(screen);
        assertTrue(visible.toString(),visible.isEmpty());
    }

    @Test public void delayedErrorCannotReopenThePreviousAccountWhileItIsClosing(){
        JSONObject history=obj("event","history","chat",obj("id",7));
        receive(history);
        assertEquals(java.util.Collections.singletonList("history"),visible);
        visible.clear();
        client.change(2,false);
        receive(obj("event","error","text","Ответ из предыдущего аккаунта"));
        receive(history);
        receive(obj("event","me","name","Прежний профиль"));
        client.detach(screen);
        client.attach(screen);
        assertTrue(visible.toString(),visible.isEmpty());
    }
}
