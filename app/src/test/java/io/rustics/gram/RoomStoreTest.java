package io.rustics.gram;

import android.content.Context;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class RoomStoreTest {
    private Context app;
    private SecretKey key;

    @Before public void init()throws Exception{
        app=RuntimeEnvironment.getApplication();
        key=KeyGenerator.getInstance("AES").generateKey();
    }
    private RoomStore session(int slot,long owner){
        RoomStore store=new RoomStore(app,new Vault(app,AppSettings.preferences(app),key),slot,3);
        store.event(obj("event","auth","stage","Ready"));
        store.event(obj("event","me","id",owner));
        return store;
    }
    private JSONObject read(RoomStore store,int slot,long owner,int topic){
        store.event(obj("event","history","chat",obj("id",-77),"topic",topic));
        return store.command(obj("action","read","slot",slot,"epoch",3,"owner",owner,
                "chat",-77,"topic",topic,"request",9+topic));
    }
    private JSONObject save(RoomStore store,int topic,String text){
        return store.command(obj("action","save","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",topic,"request",9+topic,"draft",obj("text",text)));
    }

    private JSONObject dispatch(RoomStore store,long token){
        return store.command(obj("action","sending","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"token",token,"draft",obj("text","Are you there?","reply",51)));
    }

    @Test public void processDeathBetweenDispatchAndAcknowledgementNeverRequeuesOrLosesTheText(){
        RoomStore before=session(1,123);
        read(before,1,123,8);
        save(before,8,"Are you there?");
        assertNull(dispatch(before,71));
        RoomStore restarted=session(1,123);
        JSONObject state=read(restarted,1,123,8);
        assertTrue("An uncertain send is not a new outgoing draft",state.isNull("draft"));
        assertFalse(state.has("cmd"));
        JSONObject held=state.optJSONObject("uncertain");
        assertNotNull(held);
        assertEquals("Are you there?",held.optString("text"));
        assertEquals(51,held.optLong("reply"));
        assertTrue(dispatch(restarted,72).optBoolean("error"));
        assertEquals(71,read(restarted,1,123,8).optJSONObject("uncertain").optLong("token"));
    }

    @Test public void queueAcceptanceIsNotFinalDeliveryAndDoesNotBlockMoreMessages(){
        RoomStore store=session(1,123);
        read(store,1,123,8);
        assertNull(dispatch(store,51));
        JSONObject ack=store.event(obj("event","sent","chat",-77,"token",51,"ok",true,"pendingId",900));
        assertTrue(ack.isNull("uncertain"));
        assertNull(dispatch(store,52));
        store.event(obj("event","sent","chat",-77,"token",52,"ok",true,"pendingId",901));
        save(store,8,"newer draft");
        store.event(obj("event","roomDelivery","chat",-78,"pendingId",900,"ok",true));
        store.event(obj("event","roomDelivery","chat",-77,"pendingId",901,"ok",true));
        RoomStore after=session(1,123);
        JSONObject state=read(after,1,123,8);
        assertEquals("newer draft",state.optJSONObject("draft").optString("text"));
        assertNotNull("A queued send still needs review after a crash",state.optJSONObject("uncertain"));
        assertEquals(51,state.optJSONObject("uncertain").optLong("token"));
        assertFalse(state.optBoolean("waiting"));
        after.event(obj("event","roomDelivery","chat",-77,"pendingId",900,"ok",true));
        assertTrue(read(session(1,123),1,123,8).isNull("uncertain"));
    }

    @Test public void statusArrivingBeforeQueueAcceptanceIsNotLostOrMatchedByChatAlone(){
        for(boolean success:new boolean[]{true,false}){
            RoomStore store=session(1,123);
            read(store,1,123,8);
            assertNull(dispatch(store,73));
            store.event(obj("event","roomDelivery","chat",-77,"pendingId",900,"ok",!success));
            store.event(obj("event","roomDelivery","chat",-77,"pendingId",901,"ok",success));
            store.event(obj("event","sent","chat",-77,"token",73,"ok",true,"pendingId",901));
            JSONObject state=read(session(1,123),1,123,8);
            assertEquals(success,state.isNull("uncertain"));
            if(!success)assertTrue(state.optJSONObject("uncertain").optBoolean("rejected"));
        }
    }

    @Test public void aDispatchedReplyCannotAttachItsTargetToNewerTyping()throws Exception{
        RoomStore store=session(1,123);
        read(store,1,123,8);
        assertNull(dispatch(store,77));
        // The worker has received the acknowledgement before the UI handles it.
        store.event(obj("event","sent","chat",-77,"token",77,"ok",true));
        store.command(obj("action","save","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"afterToken",77,"draft",obj("text","second","reply",51)));
        JSONObject next=read(session(1,123),1,123,8).getJSONObject("draft");
        assertEquals("second",next.getString("text"));
        assertEquals(0,next.optLong("reply"));
    }

    @Test public void aFailedQueuedMessageMustNotOverwriteLaterTyping(){
        RoomStore store=session(1,123);
        read(store,1,123,8);
        assertNull(dispatch(store,77));
        store.event(obj("event","sent","chat",-77,"token",77,"ok",true,"pendingId",910));
        save(store,8,"other");
        JSONObject data=store.event(obj("event","roomDelivery","chat",-77,"pendingId",910,"ok",false));
        assertTrue(data.optJSONObject("uncertain").optBoolean("rejected"));
        assertEquals("other",data.optJSONObject("draft").optString("text"));
        save(store,8,"");
        assertNotNull(resolve(store,77,false).optJSONObject("uncertain"));
        data=store.command(obj("action","resolve","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"token",77,"pendingId",910,"restore",true));
        assertTrue(data.isNull("uncertain"));
        assertEquals("Are you there?",data.optJSONObject("draft").optString("text"));
    }

    @Test public void deliveryDoesNotClearLaterTypingOrAReplyInADifferentTopic(){
        RoomStore store=session(1,123);
        read(store,1,123,8);
        assertNull(dispatch(store,51));
        assertTrue(read(store,1,123,8).optBoolean("waiting"));
        assertNull(save(store,8,"second draft"));
        read(store,1,123,9);
        assertNull(save(store,9,"ninth"));
        store.event(obj("event","sent","chat",-78,"token",51,"ok",true));
        store.event(obj("event","sent","chat",-77,"token",50,"ok",true));
        assertNotNull(read(store,1,123,8).optJSONObject("uncertain"));
        read(store,1,123,9);
        store.event(obj("event","sent","chat",-77,"token",51,"ok",true));
        RoomStore reopened=session(1,123);
        JSONObject state=read(reopened,1,123,8);
        assertTrue(state.isNull("uncertain"));
        assertEquals("second draft",state.optJSONObject("draft").optString("text"));
        assertEquals("ninth",read(reopened,1,123,9).optJSONObject("draft").optString("text"));
    }

    private JSONObject resolve(RoomStore store,long token,boolean restore){
        return store.command(obj("action","resolve","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"token",token,"restore",restore));
    }

    @Test public void recoveryRequiresTheMatchingAttemptAndNeverOverwritesNewerInput(){
        RoomStore original=session(1,123);
        read(original,1,123,8);
        assertNull(dispatch(original,81));
        resolve(original,81,true);
        assertNotNull(read(original,1,123,8).optJSONObject("uncertain"));
        RoomStore restarted=session(1,123);
        read(restarted,1,123,8);
        resolve(restarted,80,true);
        assertNotNull(read(restarted,1,123,8).optJSONObject("uncertain"));
        save(restarted,8,"other");
        resolve(restarted,81,true);
        assertEquals("other",read(restarted,1,123,8).optJSONObject("draft").optString("text"));
        save(restarted,8,"");
        JSONObject fixed=resolve(restarted,81,true);
        assertNotNull("Only an explicit restore turns it back into a draft",fixed);
        assertTrue(fixed.isNull("uncertain"));
        assertEquals("Are you there?",fixed.optJSONObject("draft").optString("text"));
        assertNull(dispatch(restarted,82));
        RoomStore again=session(1,123);
        read(again,1,123,8);
        resolve(again,82,false);
        JSONObject discarded=read(session(1,123),1,123,8);
        assertTrue(discarded.isNull("uncertain"));
        assertTrue(discarded.isNull("draft"));
    }

    @Test public void readingPositionIsLocalToOneTopicAndDoesNotEvictDrafts(){
        RoomStore store=session(1,123);
        read(store,1,123,8);
        save(store,8,"other work");
        JSONObject mark=obj("action","position","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"message",456,"offset",-18);
        assertNull(store.command(mark));
        RoomStore reopened=session(1,123);
        assertEquals(0,read(reopened,1,123,9).optLong("message"));
        assertEquals(0,read(session(2,123),2,123,8).optLong("message"));
        JSONObject restored=read(reopened,1,123,8);
        assertEquals(456,restored.optLong("message"));
        assertEquals(-18,restored.optInt("offset"));
        assertEquals("other work",restored.optJSONObject("draft").optString("text"));
        assertNull(reopened.command(obj("action","position","slot",1,"epoch",3,"owner",123,"chat",-77,
                "topic",8,"request",17,"message",0)));
        JSONObject cleared=read(session(1,123),1,123,8);
        assertEquals(0,cleared.optLong("message"));
        assertNotNull(cleared.optJSONObject("draft"));
    }

    @Test public void logoutRemovesTheLocalJournalAndLateCommandsCannotRecreateIt(){
        RoomStore before=session(1,123);
        read(before,1,123,8);
        assertNull(dispatch(before,71));
        assertNull(save(before,8,"later text"));
        before.event(obj("event","auth","stage","LoggingOut"));
        before.event(obj("event","sent","chat",-77,"token",71,"ok",false));
        save(before,8,"stale");
        JSONObject data=read(session(1,123),1,123,8);
        assertTrue(data.isNull("uncertain"));
        assertTrue(data.isNull("draft"));
    }

    @Test public void reportsTheSavedRevisionAndPreservesItWhenTheNextWriteIsTooLarge(){
        RoomStore store=session(1,123);
        read(store,1,123,8);
        JSONObject saved=store.command(obj("action","save","slot",1,"epoch",3,"owner",123,
                "chat",-77,"topic",8,"request",17,"revision",42,"draft",obj("text","previous")));
        assertNotNull("No acknowledgement after writing the local draft",saved);
        assertEquals(42,saved.optLong("revision"));
        assertFalse(saved.optBoolean("error"));
        char[] text=new char[820000];
        java.util.Arrays.fill(text,'a');
        JSONObject failed=store.command(obj("action","save","slot",1,"epoch",3,"owner",123,
                "chat",-77,"topic",8,"request",17,"revision",43,"draft",obj("text",new String(text))));
        assertTrue(failed.optBoolean("error"));
        assertEquals(43,failed.optLong("revision"));
        assertEquals("previous",read(session(1,123),1,123,8).optJSONObject("draft").optString("text"));
    }

    @Test public void aSecretRoomOrAnExpiredEpochCannotStartALocalJournal(){
        RoomStore store=session(1,123);
        store.event(obj("event","history","chat",obj("id",-77,"secret",1),"topic",8));
        assertNull(store.command(obj("action","read","slot",1,"epoch",3,"owner",123,
                "chat",-77,"topic",8,"request",17)));
        assertTrue(dispatch(store,77).optBoolean("error"));
        read(store,1,123,8);
        store.command(obj("action","save","slot",1,"epoch",2,"owner",123,"chat",-77,
                "topic",8,"request",17,"draft",obj("text","previous session")));
        JSONObject data=read(session(1,123),1,123,8);
        assertTrue(data.isNull("uncertain"));
        assertTrue(data.isNull("draft"));
    }

    @Test public void reopeningTheSessionRecoversEachDraftOnlyForItsProfileAndTopic(){
        RoomStore first=session(1,123);
        read(first,1,123,8);
        assertNull(save(first,8,"first"));
        read(first,1,123,9);
        assertNull(save(first,9,"second"));
        RoomStore reopened=session(1,123);
        JSONObject result=read(reopened,1,123,8);
        assertNotNull("Expected a reply to the draft request",result);
        assertEquals("first",result.optJSONObject("draft").optString("text"));
        JSONObject second=read(reopened,1,123,9);
        assertNotNull(second.optJSONObject("draft"));
        assertEquals("second",second.optJSONObject("draft").optString("text"));
        assertTrue(read(session(2,123),2,123,8).isNull("draft"));
        assertTrue(read(session(1,555),1,555,8).isNull("draft"));
    }
}
