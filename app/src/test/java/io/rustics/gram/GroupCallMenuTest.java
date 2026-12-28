package io.rustics.gram;

import android.app.AlertDialog;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class GroupCallMenuTest {
    ActivityController<ScreenTest.OfflineActivity> screen;
    ScreenTest.OfflineActivity host;
    Native client;
    Calls previous;
    final ArrayList<JSONObject> sent=new ArrayList<>();

    @Before public void setup(){
        var app=RuntimeEnvironment.getApplication();
        client=Native.get(app);
        previous=ReflectionHelpers.getField(client,"callSession");
        Calls calls=new Calls(app,new Calls.Sink(){
            public void send(JSONObject e){fail("unexpected private call");}
            public void group(JSONObject e){sent.add(e);}
            public void error(String text){}
        });
        ReflectionHelpers.setField(client,"callSession",calls);
        screen=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        host=screen.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        deliver(obj("event","me","id",7,"name","Alex"),client.epoch());
    }
    @After public void close(){
        host.calls.stop();
        screen.pause().stop().destroy();
        ReflectionHelpers.setField(client,"callSession",previous);
    }
    void deliver(JSONObject e,int epoch){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,e),from(int.class,epoch));
    }
    void history(JSONObject chat,long generation,long topic){
        host.onEvent(obj("event","history","generation",generation,"topic",topic,"chat",chat,"items",new JSONArray()));
    }
    AlertDialog menu(){
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.callInstanceMethod(room,"chatMenu");
        return ShadowAlertDialog.getLatestAlertDialog();
    }
    int find(AlertDialog dialog,int label){
        for(int i=0;i<dialog.getListView().getAdapter().getCount();i++)
            if(Texts.get(label).equals(dialog.getListView().getAdapter().getItem(i)))return i;
        return -1;
    }
    JSONObject last(String op){
        JSONObject result=null;
        for(JSONObject cmd:sent)
            if("groupCall".equals(cmd.optString("cmd")) && op.equals(cmd.optString("op")))result=cmd;
        return result;
    }
    JSONObject group(){return obj("id",-77,"basicGroup",77,"title","Chess players");}

    @Test public void onlyCallsCanProjectTheScreenAndNeitherVariantCanUseABackgroundCamera()throws Exception{
        var pkg=host.getPackageManager().getPackageInfo(host.getPackageName(),android.content.pm.PackageManager.GET_PERMISSIONS);
        java.util.List<String> permissions=java.util.Arrays.asList(pkg.requestedPermissions);
        assertFalse(permissions.contains("android.permission.FOREGROUND_SERVICE_CAMERA"));
        assertEquals(Calls.available(),permissions.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"));
        assertEquals(Calls.available(),permissions.contains("android.permission.CAMERA"));
    }

    @Test public void menuUsesCallsFlavorAndOnlyWholeGroupsOrChannels(){
        JSONObject[] chats={group(),obj("id",-120,"channel",true,"supergroup",120,"title","News","write",false),
                obj("id",25,"user",25,"title","Lee"),obj("id",-10,"direct",true,"supergroup",10,"title","DM"),
                obj("id",-8,"supergroup",8,"title","Topic")};
        for(int i=0;i<chats.length;i++){
            history(chats[i],i+1,i==4?3:0);
            AlertDialog menu=menu();
            assertEquals(Calls.available() && i==0,find(menu,R.string.group_menu)>=0);
            assertEquals(Calls.available() && i==1,find(menu,R.string.group_menu_live)>=0);
            menu.dismiss();
        }
        assertNull(last("prepare"));
    }

    @Test public void staleMenusAndOtherAccountUpdatesDoNotOwnThisCall()throws Exception{
        history(group(),3,0);
        AlertDialog stale=menu();
        int at=find(stale,R.string.group_menu);
        if(!Calls.available()){
            assertEquals(-1,at);
            stale.dismiss();
            host.calls.openGroup(7,-77,3,"Chess players");
            assertNull(last("prepare"));
            assertFalse(host.calls.active());
            return;
        }
        assertTrue(at>=0);
        history(group(),4,0);
        Shadow.<ShadowAlertDialog>extract(stale).clickOnItem(at);
        assertNull(last("prepare"));
        AlertDialog fresh=menu();
        Shadow.<ShadowAlertDialog>extract(fresh).clickOnItem(find(fresh,R.string.group_menu));
        JSONObject cmd=last("prepare");
        assertNotNull(cmd);
        assertEquals(4,cmd.optLong("generation"));
        assertEquals(-77,cmd.optLong("chat"));
        assertEquals(7,cmd.optLong("owner"));
        assertTrue(host.calls.active());
        assertNull(last("join"));
        JSONObject event=obj("event","groupCall","stage","error","chat",-77,"generation",4,
                "owner",7,"session",cmd.optLong("session"));
        deliver(event,client.epoch()+1);
        deliver(event.put("owner",88),client.epoch());
        assertTrue(host.calls.active());
        deliver(event.put("owner",7),client.epoch());
        assertFalse(host.calls.active());
        assertNull(last("join"));
        fresh=menu();
        Shadow.<ShadowAlertDialog>extract(fresh).clickOnItem(find(fresh,R.string.group_menu));
        assertTrue(host.calls.active());
        deliver(obj("event","me","id",321,"name","Different"),client.epoch());
        assertFalse(host.calls.active());
        assertNotNull(last("leave"));
    }
}
