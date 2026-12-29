package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.crypto.Cipher;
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

/** Exercises Android's on-disk account contracts with synthetic profiles, offline. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class AlphaUpgradeTest {
    private Context app;
    private SharedPreferences prefs;
    private SecretKey master;

    @Before public void setup()throws Exception{
        app=RuntimeEnvironment.getApplication();
        prefs=app.getSharedPreferences("private",Context.MODE_PRIVATE);
        master=KeyGenerator.getInstance("AES").generateKey();
    }

    // Independent writer for the shared-preference format used in alpha.6 (60ec592)
    // and alpha.7 (062b973). Only test accounts and a per-test key are used.
    private String previousSeal(String name,String value)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,master);
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)+"."
                +Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
    }

    private String oldAccount(int slot,long id)throws Exception{
        byte[] bytes=new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        String database=Base64.encodeToString(bytes,Base64.NO_WRAP);
        assertTrue(prefs.edit().putString("db."+slot,previousSeal("db."+slot,database))
                .putString("qr.user."+slot,previousSeal("qr.user."+slot,Long.toString(id))).commit());
        return database;
    }

    @Test public void alphaSixKeepsSettingsActiveProfileAndDatabasePathsAcrossAnUpgrade()throws Exception{
        String first=oldAccount(1,1111),third=oldAccount(3,3333);
        assertTrue(prefs.edit().putInt("slot",3).putString("ui.language","en").putString("theme","dark")
                .putInt("ui.scale",110).putInt("chat.textSize",2).putBoolean("chat.openUnread",false)
                .putBoolean("accessibility.highContrast",true).putBoolean("accessibility.reduceMotion",true).commit());
        java.util.Map<String,?> original=prefs.getAll();
        Texts.configure(app);
        assertEquals(3,AppSettings.selectedSlot(app));
        assertEquals("en",Texts.code());
        assertEquals(110,AppSettings.interfaceScale(app));
        assertEquals(19,AppSettings.messageSize(app));
        assertFalse(AppSettings.openUnread(app));
        assertTrue(AppSettings.highContrast(app));
        assertTrue(AppSettings.reduceMotion(app));
        JSONObject exported=new JSONObject(new String(SettingsFile.snapshot(prefs,null).encode(),StandardCharsets.UTF_8));
        assertEquals("dark",exported.getJSONObject("interface").getString("theme"));
        for(int slot:new int[]{3,1,3}){
            Vault reopened=new Vault(app,AppSettings.preferences(app),master);
            JSONObject input=reopened.account(slot);
            assertEquals("start",input.getString("cmd"));
            assertEquals("en",input.getString("uiLanguage"));
            assertEquals(new java.io.File(app.getNoBackupFilesDir(),"account-"+slot).getAbsolutePath(),
                    input.getString("dir"));
            assertEquals(slot==3?third:first,input.getString("key"));
            assertEquals(slot==3?"[1111]":"[3333]",reopened.otherUsers(slot).toString());
        }
        assertEquals(original,prefs.getAll());
    }

    private void oldRooms(int slot,long owner,String text)throws Exception{
        String name="rooms.v1."+slot;
        JSONObject room=obj("draft",obj("text",text,"reply",73),"message",101,"offset",-18);
        JSONObject uncertain=obj("text","Check delivery","reply",78,"token",910);
        JSONObject previous=obj("owner",owner,"rooms",obj("-77:4",room,"-77:5",obj("uncertain",uncertain)));
        assertTrue(app.getSharedPreferences(name,Context.MODE_PRIVATE).edit()
                .putString("sealed",previousSeal(name,previous.toString())).commit());
    }

    private static JSONObject command(int slot,long id,int topic){
        return obj("action","read","slot",slot,"epoch",11,"owner",id,"chat",-77,
                "topic",topic,"request",30+topic);
    }

    private RoomStore open(Context context,int slot,long id,int topic){
        RoomStore store=new RoomStore(context,new Vault(app,prefs,master),slot,11);
        store.event(obj("event","auth","stage","Ready"));
        store.event(obj("event","me","id",id));
        store.event(obj("event","history","chat",obj("id",-77),"topic",topic));
        return store;
    }

    @Test public void alphaSevenRestoresTheCorrectTopicAfterChangingProfilesWithoutResending()throws Exception{
        oldRooms(1,1111,"Первый");
        oldRooms(3,3333,"Third");
        for(int slot:new int[]{1,3,1}){
            long owner=slot*1111L;
            RoomStore room=open(app,slot,owner,4);
            JSONObject restored=room.command(command(slot,owner,4));
            assertEquals(slot==1?"Первый":"Third",restored.getJSONObject("draft").getString("text"));
            assertEquals(73,restored.getJSONObject("draft").getLong("reply"));
            assertEquals(101,restored.getLong("message"));
            assertEquals(-18,restored.getInt("offset"));
            assertNull(room.command(command(slot,owner,4).put("epoch",10)));
            assertNull(room.command(command(slot,owner,5)));
            JSONObject review=open(app,slot,owner,5).command(command(slot,owner,5));
            assertEquals("Check delivery",review.getJSONObject("uncertain").getString("text"));
            assertFalse(review.has("cmd"));
            assertFalse(review.getBoolean("waiting"));
            assertTrue(review.isNull("draft"));
        }
        assertTrue(open(app,1,3333,4).command(command(1,3333,4)).isNull("draft"));
    }

    private Context withRoomStorage(SharedPreferences storage){
        return new android.content.ContextWrapper(app){
            @Override public SharedPreferences getSharedPreferences(String name,int mode){
                return "rooms.v1.1".equals(name)?storage:super.getSharedPreferences(name,mode);
            }
        };
    }

    @Test public void lastSaveCanSurviveOneFailedCommitAfterTheConversationCloses()throws Exception{
        oldRooms(1,1111,"Previous");
        SharedPreferences rooms=app.getSharedPreferences("rooms.v1.1",Context.MODE_PRIVATE);
        AtomicInteger writes=new AtomicInteger();
        Context busy=withRoomStorage(failingCommits(rooms,()->writes.incrementAndGet()==1));
        RoomStore room=open(busy,1,1111,4);
        room.command(command(1,1111,4));
        // The screen has already gone away. No listener can request a second save.
        room.command(command(1,1111,4).put("action","save").put("revision",22)
                .put("draft",obj("text","Last edit","reply",87,"markdown",true)));
        JSONObject reopened=open(app,1,1111,4).command(command(1,1111,4));
        assertEquals("Last edit",reopened.getJSONObject("draft").getString("text"));
        assertEquals(87,reopened.getJSONObject("draft").getLong("reply"));
        assertTrue(reopened.getJSONObject("draft").getBoolean("markdown"));
        assertEquals(3,writes.get()); // failed write, rollback, retry
        assertEquals(910,open(app,1,1111,5).command(command(1,1111,5)).getJSONObject("uncertain").getLong("token"));
    }

    @Test public void transientJournalFailureDoesNotDuplicateAnOutgoingAttempt()throws Exception{
        oldRooms(1,1111,"Previous");
        SharedPreferences rooms=app.getSharedPreferences("rooms.v1.1",Context.MODE_PRIVATE);
        AtomicInteger writes=new AtomicInteger();
        RoomStore room=open(withRoomStorage(failingCommits(rooms,()->writes.incrementAndGet()==1)),1,1111,4);
        room.command(command(1,1111,4));
        JSONObject attempt=command(1,1111,4).put("action","sending").put("token",23)
                .put("draft",obj("text","Last edit"));
        assertNull(room.command(attempt));
        assertEquals(3,writes.get());
        assertTrue(room.command(attempt).getBoolean("error"));
        assertTrue(room.command(command(1,1111,4)).getBoolean("waiting"));
        assertEquals(3,writes.get());
        JSONObject reopened=open(app,1,1111,4).command(command(1,1111,4));
        assertEquals(23,reopened.getJSONObject("uncertain").getLong("token"));
        assertTrue(reopened.isNull("draft"));
        assertFalse(reopened.getBoolean("waiting"));
    }

    @Test public void rejectedSubmissionRecoversAsADraftEvenAfterLeavingBeforeTheCallback()throws Exception{
        oldRooms(1,1111,"Previous");
        SharedPreferences rooms=app.getSharedPreferences("rooms.v1.1",Context.MODE_PRIVATE);
        AtomicInteger writes=new AtomicInteger();
        RoomStore room=open(withRoomStorage(failingCommits(rooms,()->{
            int attempt=writes.incrementAndGet();
            return attempt==1 || attempt==3;
        })),1,1111,4);
        room.command(command(1,1111,4));
        JSONObject attempt=command(1,1111,4).put("action","sending").put("token",23)
                .put("draft",obj("text","Last edit","reply",87));
        JSONObject rejected=room.command(attempt);
        assertTrue(rejected.getBoolean("error"));
        assertTrue(rejected.getBoolean("draftSaved"));
        assertFalse(Native.rejectedSubmission(attempt,rejected).getBoolean("needsDraftSave"));
        // No callback reaches the old composer and no submission goes to TDLib.
        JSONObject reopened=open(app,1,1111,4).command(command(1,1111,4));
        assertEquals("Last edit",reopened.getJSONObject("draft").getString("text"));
        assertEquals(87,reopened.getJSONObject("draft").getLong("reply"));
        assertTrue(reopened.isNull("uncertain"));
        assertNull(room.event(obj("event","sent","chat",-77,"token",23,"ok",true)));
        room.command(command(1,1111,4).put("action","save").put("afterToken",23)
                .put("draft",obj("text","Newer edit","reply",87)));
        JSONObject newer=open(app,1,1111,4).command(command(1,1111,4)).getJSONObject("draft");
        assertEquals("Newer edit",newer.getString("text"));
        assertEquals(87,newer.getLong("reply"));
    }

    @Test public void aFailedRetryStopsAndPreservesTheLastDurableDraft()throws Exception{
        oldRooms(1,1111,"Previous");
        SharedPreferences rooms=app.getSharedPreferences("rooms.v1.1",Context.MODE_PRIVATE);
        String previous=rooms.getString("sealed",null);
        AtomicInteger writes=new AtomicInteger();
        Context busy=withRoomStorage(failingCommits(rooms,()->{
            int attempt=writes.incrementAndGet();
            return attempt==1 || attempt==3;
        }));
        RoomStore room=open(busy,1,1111,4);
        room.command(command(1,1111,4));
        JSONObject result=room.command(command(1,1111,4).put("action","save").put("revision",22)
                .put("draft",obj("text","Last edit")));
        assertTrue(result.getBoolean("error"));
        assertEquals(22,result.getLong("revision"));
        assertEquals(4,writes.get());
        assertEquals(previous,rooms.getString("sealed",null));
    }

    @Test public void noSpaceDuringUpgradeOrDraftEditPreservesThePreviousData()throws Exception{
        String database=oldAccount(1,1111);
        oldRooms(1,1111,"Сохранённый черновик");
        SharedPreferences rooms=app.getSharedPreferences("rooms.v1.1",Context.MODE_PRIVATE);
        String previous=rooms.getString("sealed",null);
        Context low=withRoomStorage(diskFull(rooms));
        assertThrows(ReleaseDownload.NoSpace.class,()->ReleaseDownload.checkSpace(1024,12_000_000));
        RoomStore room=open(low,1,1111,4);
        room.command(command(1,1111,4));
        JSONObject error=room.command(command(1,1111,4).put("action","save").put("revision",22)
                .put("draft",obj("text","Новая правка")));
        assertTrue(error.getBoolean("error"));
        assertEquals(22,error.getLong("revision"));
        assertEquals(previous,rooms.getString("sealed",null));
        assertEquals(database,new Vault(app,prefs,master).account(1).getString("key"));
        assertEquals("Сохранённый черновик",open(app,1,1111,4).command(command(1,1111,4))
                .getJSONObject("draft").getString("text"));
    }

    // Android may update in-memory preferences even if writing them to disk failed.
    private static SharedPreferences diskFull(SharedPreferences memory){
        return failingCommits(memory,()->true);
    }

    private static SharedPreferences failingCommits(SharedPreferences memory,BooleanSupplier fail){
        return (SharedPreferences)Proxy.newProxyInstance(AlphaUpgradeTest.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},(ignored,method,args)->{
            if(!"edit".equals(method.getName()))return method.invoke(memory,args);
            SharedPreferences.Editor transaction=memory.edit();
            return Proxy.newProxyInstance(AlphaUpgradeTest.class.getClassLoader(),
                    new Class<?>[]{SharedPreferences.Editor.class},(editor,operation,values)->{
                if("commit".equals(operation.getName()) && fail.getAsBoolean()){
                    transaction.apply();
                    return false;
                }
                Object result=operation.invoke(transaction,values);
                return result==transaction?editor:result;
            });
        });
    }

    @Test public void existingDatabaseWithoutItsStoredKeyIsNeverTreatedAsANewInstallation()throws Exception{
        java.io.File database=new java.io.File(app.getNoBackupFilesDir(),"account-2/db");
        assertTrue(database.mkdirs());
        java.io.File marker=new java.io.File(database,"test-data");
        assertTrue(marker.createNewFile());
        String original=oldAccount(1,1111);
        Vault upgraded=new Vault(app,prefs,master);
        assertThrows(IOException.class,()->upgraded.account(2));
        assertTrue(marker.isFile());
        assertFalse(prefs.contains("db.2"));
        assertEquals(original,upgraded.account(1).getString("key"));
    }

    @Test public void storageFailureMustNotStartANewProfileWithAnUnpersistedKey()throws Exception{
        Vault first=new Vault(app,prefs,master);
        String existing=first.account(1).getString("key");
        Vault full=new Vault(app,diskFull(prefs),master);
        assertThrows(IOException.class,()->full.account(2));
        assertFalse("A retry must persist its key before asking TDLib to open a database",prefs.contains("db.2"));
        assertThrows(IOException.class,()->full.account(2));
        assertEquals(existing,full.account(1).getString("key"));
        String second=new Vault(app,prefs,master).account(2).getString("key");
        assertNotEquals(existing,second);
        assertEquals(second,new Vault(app,prefs,master).account(2).getString("key"));
    }

    @Test public void failedIdentityWriteInvalidatesTheIndexUntilTheProfileIsKnownAgain()throws Exception{
        Vault first=new Vault(app,prefs,master);
        first.account(1);
        first.rememberIdentity(1,obj("event","me","id",1234));
        Vault full=new Vault(app,diskFull(prefs),master);
        assertThrows(IOException.class,()->full.rememberIdentity(1,obj("event","me","id",4321)));
        assertThrows(IllegalStateException.class,()->new Vault(app,prefs,master).otherUsers(2));
        first.rememberIdentity(1,obj("event","me","id",4321));
        assertEquals("[4321]",first.otherUsers(2).toString());
    }
}
