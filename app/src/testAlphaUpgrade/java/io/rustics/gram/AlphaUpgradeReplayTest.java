package io.rustics.gram;
import android.content.Context;
import android.content.SharedPreferences;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AlphaUpgradeReplayTest {
    @Test public void alphaSixAccountsAndAlphaSevenDraftsSurviveUpgradeAndProfileChanges()throws Exception{
        Context app=RuntimeEnvironment.getApplication();
        SharedPreferences store=app.getSharedPreferences("private",0);
        SecretKey key=KeyGenerator.getInstance("AES").generateKey();
        // These three historical classes come from the pinned release commits.
        SixVault old=new SixVault(app,store,key);
        assertTrue(store.edit().putInt("slot",3).putString("ui.language","en").putString("theme","dark")
                .putInt("ui.scale",110).putInt("chat.textSize",2).commit());
        Texts.configure(app);
        java.util.Map<Integer,String> keys=new java.util.HashMap<>();
        for(int slot:new int[]{1,3}){
            keys.put(slot,old.account(slot).getString("key"));
            old.rememberIdentity(slot,obj("event","me","id",1111L*slot));
        }
        SevenVault seven=new SevenVault(app,store,key);
        for(int slot:new int[]{3,1,3}){
            long owner=1111L*slot;
            assertEquals(keys.get(slot),seven.account(slot).getString("key"));
            assertEquals(slot==3?"[1111]":"[3333]",seven.otherUsers(slot).toString());
            SevenRoomStore before=new SevenRoomStore(app,seven,slot,6);
            before.event(obj("event","auth","stage","Ready"));
            before.event(obj("event","me","id",owner));
            before.event(obj("event","history","chat",obj("id",-77),"topic",4));
            JSONObject read=obj("action","read","slot",slot,"epoch",6,"owner",owner,"chat",-77,
                    "topic",4,"request",13);
            assertNotNull(before.command(read));
            assertNull(before.command(new JSONObject(read.toString()).put("action","save")
                    .put("draft",obj("text","previous-"+slot,"reply",73))));
            assertNull(before.command(new JSONObject(read.toString()).put("action","position")
                    .put("message",101).put("offset",-18)));
        }
        Vault upgraded=new Vault(app,store,key);
        assertEquals(3,AppSettings.selectedSlot(app));
        assertEquals(110,AppSettings.interfaceScale(app));
        assertEquals(19,AppSettings.messageSize(app));
        for(int slot:new int[]{1,3,1}){
            long owner=1111L*slot;
            assertEquals(keys.get(slot),upgraded.account(slot).getString("key"));
            assertEquals(slot==3?"[1111]":"[3333]",upgraded.otherUsers(slot).toString());
            RoomStore after=new RoomStore(app,upgraded,slot,11);
            after.event(obj("event","auth","stage","Ready"));
            after.event(obj("event","me","id",owner));
            after.event(obj("event","history","chat",obj("id",-77),"topic",4));
            JSONObject check=after.command(obj("action","read","slot",slot,"epoch",11,"owner",owner,"chat",-77,
                    "topic",4,"request",30));
            assertEquals("previous-"+slot,check.getJSONObject("draft").getString("text"));
            assertEquals(73,check.getJSONObject("draft").getLong("reply"));
            assertEquals(101,check.getLong("message"));
            assertEquals(-18,check.getInt("offset"));
        }
    }
}
