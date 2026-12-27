package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.AlertDialog;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.content.Context;
import java.util.ArrayList;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class CallSessionTest {
    public static class Host extends ScreenTest.OfflineActivity {
        @Override void connect(){
            ReflectionHelpers.setField(client,"started",true);
            client.attach(this);
            onEvent(obj("event","auth","stage","Ready"));
        }
    }

    private static final class Peer implements CallMedia {
        Events events;
        int opens,starts,stops,signals;
        final ArrayList<Boolean> devices=new ArrayList<>();
        @Override public void prepare(Context app){}
        @Override public JSONObject protocol(){return obj("@type","callProtocol");}
        @Override public void open(long id,Events listener){opens++;events=listener;}
        @Override public void start(JSONObject state,boolean outgoing){
            starts++;devices.add(true);
        }
        @Override public void audio(boolean enabled){devices.add(enabled);}
        @Override public void signal(byte[] data){signals++;}
        @Override public void stop(){stops++;}
    }

    private final Peer peer=new Peer();
    private final ArrayList<JSONObject> sent=new ArrayList<>();
    private final ArrayList<String> errors=new ArrayList<>();
    private Calls owner,previous;
    private Native client;
    private ActivityController<Host> screen;
    private AudioManager manager;
    private ShadowAudioManager audio;

    @Before public void setup(){
        Application app=RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        client=Native.get(app);
        previous=ReflectionHelpers.getField(client,"callSession");
        owner=new Calls(app,new Calls.Sink(){
            public void send(JSONObject message){sent.add(message);}
            public void error(String text){errors.add(text);}
        },peer);
        ReflectionHelpers.setField(client,"callSession",owner);
        manager=app.getSystemService(AudioManager.class);
        audio=Shadow.extract(manager);
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        screen=Robolectric.buildActivity(Host.class).setup();
    }

    @After public void close(){
        owner.stop();
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        screen.pause().stop().destroy();
        ReflectionHelpers.setField(client,"callSession",previous);
    }

    private JSONObject last(){return sent.get(sent.size()-1);}
    private JSONObject state(int id,boolean outgoing,String state){
        return obj("@type","updateCall","call",obj("id",id,"user_id",42,"is_outgoing",outgoing,
                "state",obj("@type",state)));
    }
    private void deliver(JSONObject value){
        ReflectionHelpers.callInstanceMethod(client,"deliver",from(JSONObject.class,obj("event","call","value",value)),
                from(int.class,client.epoch()));
    }
    private void outgoing(int id){
        owner.dial(42);
        assertEquals("createCall",last().optString("@type"));
        deliver(obj("@type","callId","id",id,"@extra",last().optString("@extra")));
        deliver(state(id,true,"callStateReady"));
        peer.events.connected();
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
    }
    private AudioManager.OnAudioFocusChangeListener listener(){
        return audio.getLastAudioFocusRequest().listener;
    }

    @Test public void actualScreenRecreationKeepsAudioAndSignalsAndRejectsRetiredControls(){
        outgoing(31);
        Host old=screen.get();
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        screen.recreate();
        assertNotSame(old,screen.get());
        assertSame(owner,screen.get().calls);
        assertSame(screen.get(),ReflectionHelpers.getField(owner,"activity"));
        assertTrue(owner.active());
        assertEquals(1,peer.opens);
        assertEquals(1,peer.starts);
        assertEquals(0,peer.stops);
        assertFalse(stale.isShowing());
        stale.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
        assertEquals(1,sent.size());
        screen.pause().stop();
        assertNull(ReflectionHelpers.getField(owner,"activity"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",31,"data","AQI="));
        assertEquals(1,peer.signals);
        peer.events.signaling(new byte[]{1,2});
        ShadowLooper.idleMainLooper();
        assertEquals("sendCallSignalingData",last().optString("@type"));
        assertEquals(31,last().optInt("call_id"));
        screen.restart().start().resume();
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(current.isShowing());
        current.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        assertEquals(3,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(31,last().optInt("call_id"));
        assertTrue(errors.isEmpty());
    }

    @Test @Config(sdk={23,34}) public void transientFocusLossDetachesBothStreamsAndPermanentLossEndsOnce(){
        int before=manager.getMode();
        outgoing(32);
        assertEquals(AudioManager.MODE_IN_COMMUNICATION,manager.getMode());
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        assertEquals(Arrays.asList(true,false),peer.devices);
        assertTrue(owner.active());
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(Arrays.asList(true,false,true),peer.devices);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        assertFalse(owner.active());
        assertEquals(before,manager.getMode());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(1,peer.stops);
        assertEquals(2,sent.size());
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(3,peer.devices.size());
        assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
    }

    @Test public void focusDeniedNeverCreatesACallOrLeavesAService(){
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        owner.dial(42);
        assertFalse(owner.active());
        assertTrue(sent.isEmpty());
        assertFalse(errors.isEmpty());
        assertNull(ReflectionHelpers.getStaticField(CallService.class,"owner"));
    }

    @Test public void asynchronousFailureOrMediaCallbackCannotEndTheNextSession(){
        outgoing(33);
        AudioManager.OnAudioFocusChangeListener old=listener();
        CallMedia.Events events=peer.events;
        events.signaling(new byte[]{1,3});
        ShadowLooper.idleMainLooper();
        String extra=last().optString("@extra");
        owner.stop();
        outgoing(34);
        int requestCount=sent.size();
        old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        events.failed();
        events.signaling(new byte[]{4});
        deliver(obj("@type","error","@extra",extra,"code",500));
        ShadowLooper.idleMainLooper();
        assertTrue(owner.active());
        assertEquals(requestCount,sent.size());
        assertEquals(1,peer.stops);
        assertTrue(errors.isEmpty());
    }

    @Test public void onlyTheAcknowledgedCallCanUseEarlyUpdatesDuringRedial(){
        outgoing(31);
        owner.stop();
        owner.dial(42);
        String pending=last().optString("@extra");
        deliver(state(31,true,"callStateDiscarded"));
        assertTrue(owner.active());
        deliver(state(31,true,"callStateReady"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",31,"data","AQI="));
        deliver(obj("@type","updateNewCallSignalingData","call_id",39,"data","AgM="));
        deliver(state(39,true,"callStateReady"));
        assertEquals(1,peer.starts);
        assertEquals(0,peer.signals);
        deliver(obj("@type","callId","id",39,"@extra",pending));
        assertEquals(2,peer.starts);
        assertEquals(1,peer.signals);
        assertTrue(owner.active());
        assertTrue(errors.isEmpty());
    }

    @Test public void cancelledDialReceivesItsIdAfterRecreationAndHangsUpOnlyOnce(){
        owner.dial(42);
        String tag=last().optString("@extra");
        owner.stop();
        screen.recreate();
        deliver(obj("@type","callId","id",41,"@extra",tag));
        deliver(obj("@type","callId","id",41,"@extra",tag));
        assertEquals(2,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(41,last().optInt("call_id"));
        assertFalse(owner.active());
    }

    @Test public void incomingAcceptanceAndBackgroundTerminationNeverRedial(){
        deliver(state(45,false,"callStatePending"));
        assertTrue(sent.isEmpty());
        AlertDialog offer=ShadowAlertDialog.getLatestAlertDialog();
        offer.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("acceptCall",last().optString("@type"));
        screen.recreate();
        screen.pause().stop();
        deliver(state(45,false,"callStateReady"));
        assertEquals(1,peer.starts);
        deliver(state(45,false,"callStateDiscarded"));
        assertFalse(owner.active());
        assertEquals(1,peer.stops);
        screen.restart().start().resume();
        assertEquals(1,sent.size());
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    private void room(long chat,long user,int generation,boolean bot){
        screen.get().onEvent(obj("event","history","generation",generation,"chat",
                obj("id",chat,"user",user,"title","Чат","write",true,"bot",bot),"items",new org.json.JSONArray()));
    }

    private int microphoneRequest(){
        ShadowActivity screenShadow=Shadow.extract(screen.get());
        ShadowActivity.PermissionsRequest permission=screenShadow.getLastRequestedPermission();
        assertArrayEquals(new String[]{Manifest.permission.RECORD_AUDIO},permission.requestedPermissions);
        return permission.requestCode;
    }

    @Test public void microphoneConsentCannotMoveToAnotherChatOrOverrideABotUpdate(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        for(int change=0;change<3;change++){
            room(77,42,3,false);
            app.denyPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().microphone(42);
            int request=microphoneRequest();
            if(change==0)room(55,43,4,false);
            if(change==1)room(77,42,3,true);
            if(change==2)room(77,42,4,false);
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(request,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue("Unexpected call after change "+change,sent.isEmpty());
            assertFalse(owner.active());
        }
    }

    @Test public void lateMicrophoneResultCannotAnswerAnotherCall(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            deliver(state(51,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int first=microphoneRequest();
            assertTrue(sent.toString(),sent.isEmpty());
            deliver(state(51,false,"callStateDiscarded"));
            screen.pause().stop().destroy();
            screen=Robolectric.buildActivity(Host.class).setup();
            deliver(state(52,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int second=microphoneRequest();
            assertTrue(sent.toString(),sent.isEmpty());
            assertNotEquals(first,second);
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(first,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue(sent.toString(),sent.isEmpty());
            screen.get().onRequestPermissionsResult(second,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertEquals("acceptCall",last().optString("@type"));
            assertEquals(52,last().optInt("call_id"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void overlappingAndroidPermissionPromptLeavesTheSecondOfferOpen(){
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            deliver(state(53,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            int previous=microphoneRequest();
            deliver(state(53,false,"callStateDiscarded"));
            deliver(state(54,false,"callStatePending"));
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertTrue(sent.toString(),sent.isEmpty());
            app.grantPermissions(Manifest.permission.RECORD_AUDIO);
            screen.get().onRequestPermissionsResult(previous,new String[]{Manifest.permission.RECORD_AUDIO},new int[]{0});
            assertTrue(sent.toString(),sent.isEmpty());
            AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(current.isShowing());
            current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals("acceptCall",last().optString("@type"));
            assertEquals(54,last().optInt("call_id"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void restoredIncomingOfferRequiresFreshConsentAfterRotation(){
        deliver(state(78,false,"callStatePending"));
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        screen.recreate();
        assertTrue(owner.active());
        assertTrue(sent.isEmpty());
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(stale,current);
        assertTrue(current.isShowing());
        stale.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(sent.isEmpty());
        current.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,sent.size());
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(78,last().optInt("call_id"));
    }

    @Test @Config(sdk=23) public void chooseSpeakerFromCurrentDialogAndRestoreAfterEnd(){
        manager.setSpeakerphoneOn(false);
        outgoing(88);
        AlertDialog call=ShadowAlertDialog.getLatestAlertDialog();
        call.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        AlertDialog routes=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Громкая связь",routes.getListView().getItemAtPosition(1));
        Shadow.<ShadowAlertDialog>extract(routes).clickOnItem(1);
        ShadowLooper.idleMainLooper();
        assertTrue(manager.isSpeakerphoneOn());
        assertTrue(call.isShowing());
        owner.stop();
        assertFalse(manager.isSpeakerphoneOn());
        assertTrue(errors.isEmpty());
    }

    @Test @Config(shadows=CallRoutesTest.DeviceShadow.class)
    public void routePickerFollowsConnectionAndRemovalWhileOpen() throws Exception {
        AudioDeviceInfo speaker=CallRoutesTest.device(7,AudioDeviceInfo.TYPE_BUILTIN_SPEAKER);
        AudioDeviceInfo headset=CallRoutesTest.device(9,AudioDeviceInfo.TYPE_USB_HEADSET);
        audio.setAvailableCommunicationDevices(Arrays.asList(speaker));
        outgoing(99);
        AlertDialog call=ShadowAlertDialog.getLatestAlertDialog();
        call.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(2,picker.getListView().getCount());
        audio.setAvailableCommunicationDevices(Arrays.asList(headset,speaker));
        audio.addOutputDevice(headset,true);
        ShadowLooper.idleMainLooper();
        assertTrue(picker.isShowing());
        CallAudio session=ReflectionHelpers.getField(owner,"audio");
        assertEquals("route model after insert",3,session.routes.options().size());
        assertEquals("adapter after insert",3,picker.getListView().getAdapter().getCount());
        assertEquals(3,picker.getListView().getCount());
        assertEquals("USB-гарнитура",picker.getListView().getItemAtPosition(1));
        audio.setAvailableCommunicationDevices(Arrays.asList(speaker));
        audio.removeOutputDevice(headset,true);
        ShadowLooper.idleMainLooper();
        assertEquals(2,picker.getListView().getCount());
        assertEquals("Громкая связь",picker.getListView().getItemAtPosition(1));
        picker.getListView().performItemClick(null,1,1);
        ShadowLooper.idleMainLooper();
        assertSame(speaker,manager.getCommunicationDevice());
        assertFalse(picker.isShowing());
        assertTrue(errors.isEmpty());
    }

    @Test public void anInterruptionBeforeConnectionCannotStartTheMicrophone(){
        owner.dial(42);
        deliver(obj("@type","callId","id",91,"@extra",last().optString("@extra")));
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        deliver(state(91,true,"callStateReady"));
        assertEquals(0,peer.starts);
        ShadowApplication app=Shadow.extract(RuntimeEnvironment.getApplication());
        app.denyPermissions(Manifest.permission.RECORD_AUDIO);
        try{
            focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            assertFalse(owner.active());
            assertEquals(0,peer.starts);
            assertEquals("discardCall",last().optString("@type"));
        }finally{app.grantPermissions(Manifest.permission.RECORD_AUDIO);}
    }

    @Test public void earlyConnectionWaitsForFocusAndRestoresSignalsOnlyOnce(){
        owner.dial(42);
        deliver(obj("@type","callId","id",93,"@extra",last().optString("@extra")));
        AudioManager.OnAudioFocusChangeListener focus=listener();
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        deliver(state(93,true,"callStateReady"));
        deliver(obj("@type","updateNewCallSignalingData","call_id",93,"data","AQI="));
        assertEquals(0,peer.starts);
        assertEquals(0,peer.signals);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals(1,peer.starts);
        assertEquals(1,peer.signals);
        assertEquals(Arrays.asList(true),peer.devices);
    }

    @Test public void aLateDiscardErrorMustNotStopANewCall(){
        owner.dial(42);
        String previous=last().optString("@extra");
        owner.stop();
        outgoing(92);
        deliver(obj("@type","callId","id",89,"@extra",previous));
        assertEquals("discardCall",last().optString("@type"));
        assertEquals(89,last().optInt("call_id"));
        deliver(obj("@type","error","code",400,"@extra",last().optString("@extra")));
        assertTrue(owner.active());
        assertTrue(errors.isEmpty());
    }

    @Test public void signOutStopsMediaAndIgnoresLaterFocusOrTransportEvents(){
        outgoing(46);
        CallMedia.Events listener=peer.events;
        owner.resetAccount();
        assertFalse(owner.active());
        int count=sent.size();
        listener.signaling(new byte[]{1});
        listener.connected();
        ShadowLooper.idleMainLooper();
        assertEquals(count,sent.size());
        assertEquals(1,peer.stops);
    }
}
