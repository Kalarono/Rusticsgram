package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import io.github.pytgcalls.ConnectionInfo;
import io.github.pytgcalls.ConnectionKind;
import io.github.pytgcalls.ConnectionState;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,34},qualifiers="w320dp-h580dp-mdpi")
public class GroupSessionTest {
    static final class Peer implements GroupMedia {
        Events events;
        int stopped,connects,presentations,ends,frames,inputs;
        long watched,clock,segment,part;
        boolean rtc=true,mic,screen;
        String status;
        CallMedia.Lens camera=CallMedia.Lens.OFF;
        byte[] bytes;
        JSONArray sources;
        @Override public String create(Context c,long chat,Events e){
            assertEquals(-42,chat);
            assertNull(events);
            events=e;
            return "{\"ssrc\":7}";
        }
        @Override public void connect(String payload,boolean share){
            assertEquals("{\"transport\":{}}",payload);
            connects++;
            GroupRtc.reportConnection(events,new ConnectionInfo(
                    ConnectionState.CONNECTING,share?ConnectionKind.PRESENTATION:
                    ConnectionKind.NORMAL));
            events.state(share,GroupMedia.Link.CONNECTED);
        }
        @Override public boolean rtc(){return rtc;}
        @Override public void sources(boolean mic,CallMedia.Lens camera,int w,int h){
            inputs++;this.mic=mic;this.camera=camera;screen=w>0 && h>0;
        }
        @Override public String presentation(){presentations++;return "{\"ssrc\":8}";}
        @Override public void endPresentation(){ends++;}
        @Override public void share(byte[] frame,int w,int h,long time){frames++;}
        @Override public void watch(long id,JSONObject info){watched=info==null?0:id;}
        @Override public void participants(JSONArray list){sources=list;}
        @Override public void clock(long time){clock=time;}
        @Override public void segment(long id,int part,String status,byte[] data){
            segment=id;this.part=part;this.status=status;bytes=data;
        }
        @Override public void stop(){stopped++;mic=screen=false;camera=CallMedia.Lens.OFF;}
    }
    static final class Platform extends GroupSession.Platform {
        final List<String> services=new ArrayList<>();
        int ended,projectionCode,projections,released;
        Runnable delayed;
        boolean defer;
        GroupProjection.Sink display;
        @Override void foreground(Context app,GroupCallService.Owner owner,boolean mic,boolean share,Runnable ready){
            services.add(mic+"/"+share);
            if(defer)delayed=ready;else ready.run();
        }
        @Override void finish(Context app,GroupCallService.Owner owner){ended++;}
        @Override void pick(Activity host,int code){projectionCode=code;}
        @Override Runnable project(Context context,Intent consent,GroupProjection.Sink sink){
            assertNotNull(consent);
            assertTrue(services.get(services.size()-1).endsWith("/true"));
            projections++;display=sink;
            return ()->released++;
        }
    }

    final ArrayList<JSONObject> commands=new ArrayList<>();
    final ArrayList<String> errors=new ArrayList<>();
    final Peer peer=new Peer();
    final Platform platform=new Platform();
    final Calls.Sink sink=new Calls.Sink(){
        public void send(JSONObject req){fail("unexpected 1:1 call");}
        public void group(JSONObject req){commands.add(req);}
        public void error(String msg){errors.add(msg);}
    };
    ActivityController<ScreenTest.OfflineActivity> screen;
    ScreenTest.OfflineActivity host;
    Application app;
    GroupSession session;
    int ended;
    long id;
    @Before public void setup(){
        app=RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.CAMERA);
        Shadow.<ShadowAudioManager>extract(app.getSystemService(AudioManager.class))
            .setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        screen=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        host=screen.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",7,"name","Alex"));
        host.onEvent(obj("event","history","chat",obj("id",-42,"title","Hiking club","supergroup",42),
                "items",new JSONArray(),"generation",3));
        session=new GroupSession(host,7,-42,3,"Hiking club",sink,peer,platform,()->ended++);
        session.open();
        id=last("prepare").optLong("session");
        assertTrue(id>0);
    }
    @After public void close(){
        if(session!=null)session.hangUp();
        if(screen!=null)screen.pause().stop().destroy();
    }
    JSONObject last(String op){
        for(int i=commands.size()-1;i>=0;i--)if(op.equals(commands.get(i).optString("op")))return commands.get(i);
        throw new AssertionError(op+" "+commands);
    }
    int count(String op){
        int n=0;
        for(JSONObject c:commands)if(op.equals(c.optString("op")))n++;
        return n;
    }
    JSONObject message(String stage,Object... values)throws Exception{
        JSONObject event=obj("event","groupCall","stage",stage,"chat",-42,"session",id,
                "generation",3,"owner",7,"callId",99);
        for(int i=0;i<values.length;i+=2)event.put((String)values[i],values[i+1]);
        return event;
    }
    void deliver(String stage,Object... values)throws Exception{session.event(message(stage,values));idle();}
    void idle(){Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();}
    AlertDialog dialog(){idle();return ShadowAlertDialog.getLatestAlertDialog();}
    Button find(View v,String label){
        if(v instanceof Button && label.contentEquals(((Button)v).getText()))return (Button)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                Button b=find(group.getChildAt(i),label);if(b!=null)return b;
            }
        }
        return null;
    }
    Button button(int label){
        return find(dialog().getWindow().getDecorView(),Texts.get(label));
    }
    void click(int label){
        Button b=button(label);assertNotNull(Texts.get(label),b);assertTrue(b.isEnabled());b.performClick();idle();
    }
    void offer(boolean stream)throws Exception{
        deliver("offer","token",13,"title","Hiking club","label","Updates","name","Alex",
                "stream",stream,"create",false,"channel",stream,"count",42);
    }
    void join(boolean stream)throws Exception{
        peer.rtc=!stream;
        offer(stream);
        click(stream?R.string.group_watch:R.string.group_join);
        assertEquals(1,count("join"));
        JSONObject join=last("join");
        assertEquals(13,join.optLong("token"));
        assertEquals("{\"ssrc\":7}",join.optString("payload"));
        assertEquals("false/false",platform.services.get(0));
        assertEquals(0,peer.inputs);
        deliver("joined","payload","{\"transport\":{}}","stream",stream,"canVideo",!stream,
                "count",42,"all",false);
        if(!stream)self(true,true);
        assertEquals(1,peer.connects);
        assertEquals(0,peer.inputs);
    }
    void self(boolean muted,boolean canSpeak)throws Exception{
        deliver("participant","id",7,"name","Alex","source",7,"self",true,
                "removed",false,"muted",muted,"raised",false,"canSpeak",canSpeak);
    }
    void ack(String op,boolean ok)throws Exception{
        deliver("action","op",op,"seq",last(op).optLong("seq"),"ok",ok,
                "payload",op.equals("share")?"{\"transport\":{}}":"");
    }

    @Test public void noMediaServiceOrJoinBeforeConfirmedOfferAndCancellationPreventsLateStart()throws Exception{
        offer(false);
        assertNull(peer.events);
        assertTrue(platform.services.isEmpty());
        assertEquals(0,count("join"));
        assertTrue((dialog().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        Button stale=button(R.string.group_join);
        assertNotNull(stale);
        click(R.string.ui_cancel);
        stale.performClick();
        offer(false);
        assertEquals(1,count("leave"));
        assertEquals(0,count("join"));
        assertEquals(1,ended);
    }

    @Test public void microphoneRequiresForegroundConsentAndAckAndRevocationStopsCapture()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        assertFalse(peer.mic);
        assertEquals(1,count("mic"));
        ack("mic",true);
        assertTrue(peer.mic);
        assertTrue(platform.services.contains("true/false"));
        self(false,true);
        self(true,false);
        assertFalse(peer.mic);
        assertNull(button(R.string.group_enable_mic));
        click(R.string.group_up);
        assertEquals(true,last("hand").optBoolean("enable"));
        session.hangUp();
        session.hangUp();
        assertEquals(1,count("leave"));
        assertEquals(1,peer.stopped);
        assertEquals(1,ended);
        assertEquals(1,platform.ended);
    }

    @Test public void pauseHidesCameraAndAStaleReceiptNeverRestartsIt()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        ack("camera",true);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        click(R.string.group_switch_video);
        assertEquals(CallMedia.Lens.BACK,peer.camera);
        JSONObject old=message("action","op","camera","seq",last("camera").optLong("seq"),"ok",true);
        session.foreground(host,false);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        session.foreground(host,true);
        session.event(old);
        idle();
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(peer.mic);
    }
    @Test public void screenUsesOneApprovalAndStopsIndependentlyOfTheCall()throws Exception{
        join(false);
        click(R.string.group_display);
        assertEquals(0,platform.projectionCode);
        click(R.string.group_display_prompt);
        int request=platform.projectionCode;
        assertTrue(request>0);
        assertTrue(session.result(host,request,Activity.RESULT_CANCELED,null));
        assertEquals(0,platform.projections);
        assertEquals(0,count("share"));
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        int grant=platform.projectionCode;
        assertNotEquals(request,grant);
        session.foreground(host,false);
        assertTrue(session.result(host,grant,Activity.RESULT_OK,new Intent("approved")));
        assertEquals(0,count("share"));
        session.foreground(host,true);
        idle();
        assertEquals(1,count("share"));
        assertEquals("{\"ssrc\":8}",last("share").optString("payload"));
        ack("share",true);
        assertTrue(peer.screen);
        assertEquals(1,platform.projections);
        session.result(host,grant,Activity.RESULT_OK,new Intent("late"));
        assertEquals(1,platform.projections);
        platform.display.frame(new byte[6],2,2,23);
        assertEquals(1,peer.frames);
        platform.display.stopped();
        idle();
        assertEquals(1,count("endShare"));
        assertFalse(peer.screen);
        assertEquals(1,peer.ends);
        assertEquals(0,count("leave"));
        platform.display.frame(new byte[6],2,2,24);
        assertEquals(1,peer.frames);
    }
    @Test public void viewerSendsNoCaptureButForwardsStreamPartsAndIgnoresLaterResponses()throws Exception{
        join(true);
        assertNull(button(R.string.group_enable_mic));
        assertNull(button(R.string.group_enable_video));
        assertNull(button(R.string.group_display));
        peer.events.clock();
        peer.events.segment(199L,3,1798330000000L,0,2,"full");
        idle();
        JSONObject part=last("segment");
        assertEquals(2,part.optInt("channel"));
        assertEquals("full",part.optString("quality"));
        deliver("segment","request",part.optLong("request"),"status","success","data","AQID");
        assertArrayEquals(new byte[]{1,2,3},peer.bytes);
        assertEquals(199L,peer.segment);
        assertEquals(3,peer.part);
        deliver("clock","request",last("clock").optLong("request"),"time",1798330000200L);
        assertEquals(1798330000200L,peer.clock);
        click(R.string.group_close_stream);
        peer.events.clock();
        deliver("segment","request",part.optLong("request"),"status","notReady");
        assertEquals("success",peer.status);
        assertEquals(1,count("clock"));
        assertEquals(0,peer.inputs);
        assertEquals(1,ended);
    }
    @Test public void oneRemoteVideoAtATimeAndDefunctParticipantsAreRemoved()throws Exception{
        join(false);
        JSONObject video=obj("endpoint_id","123","is_paused",false,
                "source_groups",new JSONArray().put(obj("semantics","SIM","source_ids",new JSONArray().put(3))));
        deliver("participant","id",88,"self",false,"source",44,"name","Ann","video",video);
        String label=String.format(Texts.locale(),Texts.get(R.string.group_watch_video),"Ann");
        Button open=find(dialog().getWindow().getDecorView(),label);
        assertNotNull(open);
        open.performClick();idle();
        assertEquals(88,peer.watched);
        deliver("participant","id",88,"self",false,"removed",true,"source",44,"name","Ann");
        open.performClick();idle();
        assertEquals(0,peer.watched);
        assertNull(find(dialog().getWindow().getDecorView(),label));
    }
    @Test public void serviceReadyAfterHangUpAndWrongAccountMessagesDoNothing()throws Exception{
        offer(false);
        platform.defer=true;
        click(R.string.group_join);
        assertEquals(0,count("join"));
        assertNotNull(platform.delayed);
        session.hangUp();
        platform.delayed.run();
        assertEquals(0,count("join"));
        assertEquals(1,count("leave"));
        assertEquals(1,ended);
    }
    @Test public void delayedMicAndPermissionCallbacksRequireVisibleConfirmedSession()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        session.event(message("action","op","mic","seq",last("mic").optLong("seq"),"ok",true,"owner",77));
        assertFalse(peer.mic);
        session.foreground(host,false);
        ack("mic",true);
        assertFalse(peer.mic);
        session.foreground(host,true);
        assertFalse(peer.mic);
        assertEquals(0,ended);
    }
    @Test public void delayedVideoRejectionTurnsOffCameraWithoutCuttingAudio()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        ack("mic",true);
        self(false,true);
        click(R.string.group_enable_video);
        deliver("info","count",4,"all",true,"canVideo",true,"cameraActive",true);
        ack("camera",true);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        deliver("info","count",4,"all",true,"canVideo",true,"cameraActive",false);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        assertTrue(peer.mic);
        assertEquals(0,ended);
        deliver("info","count",4,"all",true,"canVideo",true,"cameraActive",true);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
    }

    @Test public void micPermissionRequiresAnotherTapAndADelayedServiceCanBeCancelled()throws Exception{
        join(false);
        Shadow.<ShadowApplication>extract(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        click(R.string.group_enable_mic);
        assertEquals(0,count("mic"));
        ShadowActivity.PermissionsRequest request=Shadow.<ShadowActivity>extract(host).getLastRequestedPermission();
        assertArrayEquals(new String[]{Manifest.permission.RECORD_AUDIO},request.requestedPermissions);
        Shadow.<ShadowApplication>extract(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        session.foreground(host,false);
        assertTrue(session.permission(host,request.requestCode,false));
        session.foreground(host,true);
        idle();
        assertEquals(0,count("mic"));
        assertFalse(peer.mic);
        click(R.string.group_enable_mic);
        platform.defer=true;
        ack("mic",true);
        Runnable ready=platform.delayed;
        assertNotNull(ready);
        assertFalse(peer.mic);
        click(R.string.group_disable_mic);
        ready.run();
        assertFalse(peer.mic);
        assertFalse(last("mic").optBoolean("enable"));
    }

    @Test public void cameraCanOccupyTheLastSlotUntilItIsActuallyRevoked()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        deliver("info","count",7,"canVideo",false,"cameraActive",true);
        ack("camera",true);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        deliver("info","count",8,"canVideo",false,"cameraActive",true);
        click(R.string.group_switch_video);
        assertEquals(CallMedia.Lens.BACK,peer.camera);
        assertNull(button(R.string.group_display));
        deliver("info","count",8,"canVideo",false,"cameraActive",false);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        assertNull(button(R.string.group_enable_video));
        assertEquals(0,ended);
    }

    private void screen(boolean active)throws Exception{
        deliver("participant","id",7,"name","Alex","source",7,"self",true,
                "removed",false,"muted",true,"raised",false,"canSpeak",true,"screenActive",active);
    }

    @Test public void acceptedPresentationOccupiesLastSlotEvenDuringServiceStartup()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("accepted"));
        screen(false);
        deliver("info","count",4,"canVideo",false,"cameraActive",false);
        platform.defer=true;
        ack("share",true);
        Runnable ready=platform.delayed;
        assertNotNull(ready);
        screen(true);
        deliver("info","count",4,"canVideo",false,"cameraActive",false);
        platform.defer=false;
        ready.run();
        assertTrue(peer.screen);
        assertEquals(0,count("endShare"));
        assertNull(button(R.string.group_enable_video));
        screen(false);
        assertFalse(peer.screen);
        assertEquals(1,platform.released);
        assertEquals(1,count("endShare"));
        assertEquals(0,ended);
    }

    @Test public void capacityChangeBeforeAcceptanceDiscardsSystemScreenConsent()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        int request=platform.projectionCode;
        deliver("info","count",7,"canVideo",false,"cameraActive",false);
        deliver("info","count",7,"canVideo",true,"cameraActive",false);
        session.result(host,request,Activity.RESULT_OK,new Intent("expired"));
        assertEquals(0,count("share"));
        assertEquals(0,peer.presentations);
        assertEquals(0,platform.projections);
        assertNotNull(button(R.string.group_display));
    }

    @Test public void lostPresentationWithdrawsPendingServiceStart()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("approved"));
        screen(true);
        platform.defer=true;
        ack("share",true);
        Runnable ready=platform.delayed;
        assertNotNull(ready);
        platform.defer=false;
        screen(false);
        ready.run();
        assertEquals(0,platform.projections);
        assertEquals(0,peer.inputs);
        assertEquals(1,count("endShare"));
        assertEquals(0,ended);
    }

    @Test public void moderatorMuteKeepsVideoAndSharingOffEvenWithCapacity()throws Exception{
        join(false);
        self(true,false);
        deliver("info","count",4,"canVideo",true,"cameraActive",false);
        assertNull(button(R.string.group_enable_video));
        assertNull(button(R.string.group_display));
        assertNotNull(button(R.string.group_up));
        self(true,true);
        click(R.string.group_enable_video);
        ack("camera",true);
        self(true,false);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
    }

    @Test public void remoteControlRevocationEndsOnlySharingAndDiscardsOldProjectionCallbacks()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("first"));
        ack("share",true);
        GroupProjection.Sink first=platform.display;
        session.foreground(host,false);
        assertTrue(peer.screen);
        session.foreground(host,true);
        screen(true);
        deliver("info","all",true,"canVideo",false);
        assertTrue(peer.screen);
        screen(false);
        assertFalse(peer.screen);
        assertEquals(1,platform.released);
        assertEquals(1,count("endShare"));
        assertEquals(0,ended);
        deliver("info","all",true,"canVideo",true);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("second"));
        ack("share",true);
        first.stopped();
        first.frame(new byte[6],2,2,70);
        idle();
        assertEquals(0,peer.frames);
        assertTrue(peer.screen);
        assertEquals(1,platform.released);
        session.stopPresentation();
        assertEquals(2,platform.released);
        assertEquals(2,count("endShare"));
    }

    @Test public void delayedServiceAndJoinForAStaleHistoryDoNotTouchMedia()throws Exception{
        offer(false);
        platform.defer=true;
        click(R.string.group_join);
        host.onEvent(obj("event","history","chat",obj("id",-42,"title","Hiking club","supergroup",42),
                "items",new JSONArray(),"generation",4));
        platform.delayed.run();
        assertNull(peer.events);
        assertEquals(0,count("join"));
        assertEquals(1,ended);
    }

    @Test public void lateClockAndPartAfterTimeoutCannotSupersedeTheNextPart()throws Exception{
        join(true);
        peer.events.segment(111,4,1798330000000L,0,2,"full");
        idle();
        long first=last("segment").optLong("request");
        ShadowLooper.idleMainLooper(11,TimeUnit.SECONDS);
        assertEquals("notReady",peer.status);
        peer.events.segment(222,5,1798330001000L,0,2,"full");
        idle();
        long next=last("segment").optLong("request");
        deliver("clock","request",next,"time",999);
        deliver("segment","request",first,"status","success","data","AQID");
        assertEquals(111,peer.segment);
        assertEquals(0,peer.clock);
        deliver("segment","request",next,"status","success","data","BAU=");
        assertEquals(222,peer.segment);
        assertArrayEquals(new byte[]{4,5},peer.bytes);
        assertEquals(5,peer.part);
    }

    @Test public void projectionChooserNeverUsesAnAlbumOrQualityRequestCode()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        assertTrue(platform.projectionCode>=0x8000 && platform.projectionCode<0xc000);
        assertFalse(session.result(host,0x5001,Activity.RESULT_OK,new Intent("album")));
        assertFalse(session.result(host,0x6a00,Activity.RESULT_OK,new Intent("quality")));
        assertEquals(0,count("share"));
    }

    @Test public void unlockingAfterAndroidApprovalRequiresFreshConfirmation()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.foreground(host,false);
        host.deviceLock.pause();
        android.content.SharedPreferences prefs=AppSettings.preferences(app);
        try{
            prefs.edit().putBoolean("security.deviceLock",true).apply();
            assertTrue(host.deviceLock.locked());
            assertTrue(session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("locked")));
            assertEquals(0,count("share"));
        }finally{
            prefs.edit().remove("security.deviceLock").apply();
        }
        session.foreground(host,true);
        idle();
        assertEquals(0,count("share"));
        click(R.string.group_display);
        assertEquals(1,count("share"));
        ack("share",true);
        assertTrue(peer.screen);
    }

    @Test public void leavingTheParticipantListDisablesLocalSenders()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        ack("camera",true);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        deliver("participant","id",7,"self",true,"removed",true,"source",7);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertNull(button(R.string.group_enable_video));
        assertNull(button(R.string.group_display));
    }

    @Test public void unusedGrantExpiresAndAnUnrelatedPickerDoesNotUnlockIt()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        int request=platform.projectionCode;
        session.foreground(host,false);
        assertTrue(session.result(host,request,Activity.RESULT_OK,new Intent("expired")));
        ShadowLooper.idleMainLooper(61,TimeUnit.SECONDS);
        session.foreground(host,true);
        idle();
        assertEquals(0,count("share"));
        assertNotNull(button(R.string.group_display));
        assertFalse(session.result(host,request,Activity.RESULT_OK,new Intent("late")));
        assertEquals(0,platform.projections);
    }

    private void connection(boolean screen,ConnectionState state){
        GroupRtc.reportConnection(peer.events,new ConnectionInfo(state,
            screen?ConnectionKind.PRESENTATION:ConnectionKind.NORMAL));
        idle();
    }

    private void seconds(int seconds){
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(seconds,TimeUnit.SECONDS);
    }

    @Test public void brokenLinkStopsAllPublishingAndRepeatedConnectingCannotExtendTheDeadline()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        ack("mic",true);
        click(R.string.group_enable_video);
        ack("camera",true);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("approved"));
        ack("share",true);
        assertTrue(peer.mic && peer.screen);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        connection(false,ConnectionState.CONNECTING);
        assertFalse(peer.mic || peer.screen);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertEquals(1,platform.released);
        assertEquals(0,ended);
        assertNotNull(button(R.string.group_stop));
        assertNull(button(R.string.group_enable_mic));
        seconds(9);
        connection(false,ConnectionState.CONNECTING);
        assertEquals(0,ended);
        seconds(1);
        assertEquals(1,ended);
        assertEquals(1,count("leave"));
        assertEquals(1,platform.ended);
        assertEquals(1,peer.stopped);
        assertTrue(errors.contains(Texts.get(R.string.group_cut)));
        connection(false,ConnectionState.CONNECTED);
        assertEquals(1,ended);
    }

    @Test public void quickRecoveryDoesNotRestartCaptureOrAcceptAPreviousReply()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        long old=last("mic").optLong("seq");
        connection(false,ConnectionState.CONNECTING);
        assertFalse(last("mic").optBoolean("enable"));
        seconds(2);
        connection(false,ConnectionState.CONNECTED);
        deliver("action","op","mic","seq",old,"ok",true);
        seconds(11);
        assertEquals(0,ended);
        assertFalse(peer.mic);
        click(R.string.group_enable_mic);
        ack("mic",true);
        assertTrue(peer.mic);
    }

    @Test public void broadcastCanRecoverAndThenTimeOutOnASecondLoss()throws Exception{
        join(true);
        connection(false,ConnectionState.CONNECTING);
        seconds(4);
        connection(false,ConnectionState.CONNECTED);
        seconds(11);
        assertEquals(0,ended);
        connection(false,ConnectionState.CONNECTING);
        seconds(10);
        assertEquals(1,ended);
        assertEquals(1,count("leave"));
        assertEquals(0,peer.inputs);
    }

    @Test public void presentationLossOnlyAfterItConnectedStopsJustThatDisplay()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("approved"));
        connection(true,ConnectionState.CONNECTING);
        assertEquals(0,count("endShare"));
        ack("share",true);
        assertTrue(peer.screen);
        connection(true,ConnectionState.CONNECTING);
        assertFalse(peer.screen);
        assertEquals(1,count("endShare"));
        assertEquals(1,platform.released);
        assertEquals(0,ended);
        assertNotNull(button(R.string.group_enable_mic));
    }

    @Test public void audioInterruptionStopsAllTracksAndLateCallbacksCannotReopenThem()throws Exception{
        join(false);
        click(R.string.group_enable_mic);
        ack("mic",true);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("approved"));
        ack("share",true);
        assertTrue(peer.mic && peer.screen);
        session.focus(false);
        assertFalse(peer.mic || peer.screen);
        assertEquals(1,platform.released);
        assertEquals(1,platform.ended);
        assertEquals(1,count("leave"));
        session.focus(true);
        peer.events.state(false,GroupMedia.Link.CONNECTED);
        platform.display.stopped();
        ack("share",true);
        assertEquals(1,ended);
        assertEquals(1,platform.projections);
        assertEquals(1,peer.stopped);
    }

    @Test public void administrativeMuteWhileWaitingForScreenShareRejectsALateReceipt()throws Exception{
        join(false);
        click(R.string.group_display);
        click(R.string.group_display_prompt);
        session.result(host,platform.projectionCode,Activity.RESULT_OK,new Intent("approved"));
        assertEquals(1,count("share"));
        self(true,false);
        ack("share",true);
        assertEquals(1,count("endShare"));
        assertEquals(0,platform.projections);
        assertEquals(0,peer.inputs);
        assertNotNull(button(R.string.group_up));
        assertEquals(0,ended);
    }

    private void visibleLeave(int width,int height,int label){
        View decor=dialog().getWindow().getDecorView();
        for(int pass=0;pass<2;pass++){
            decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
            decor.layout(0,0,width,height);
            idle();
        }
        Button leave=button(label);
        assertNotNull(leave);
        android.graphics.Rect visible=new android.graphics.Rect();
        assertTrue(leave.getGlobalVisibleRect(visible));
        assertTrue(visible.height()>=48 && visible.width()>=48);
        assertEquals(leave.getHeight(),visible.height());
        assertEquals(leave.getWidth(),visible.width());
        int[] p=new int[2];
        leave.getLocationInWindow(p);
        assertTrue(p[1]>=0 && p[1]+leave.getHeight()<=height-16);
    }

    @Test @Config(sdk=34,qualifiers="w280dp-h460dp-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void leaveIsReachableOnANarrowScreenEvenDuringConsent()throws Exception{
        join(false);
        click(R.string.group_display);
        visibleLeave(280,460,R.string.group_stop);
        click(R.string.group_stop);
        assertEquals(1,ended);
    }

    @Test @Config(sdk=34,qualifiers="w600dp-h300dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void leaveIsReachableWhileWatchingALandscapeStream()throws Exception{
        join(true);
        visibleLeave(600,300,R.string.group_close_stream);
        click(R.string.group_close_stream);
        assertEquals(1,ended);
    }

    @Test public void visibleCameraNeverChangesTheBackgroundServiceOrRestartsOnResume()throws Exception{
        join(false);
        int notifications=platform.services.size();
        click(R.string.group_enable_video);
        ack("camera",true);
        click(R.string.group_switch_video);
        assertEquals(CallMedia.Lens.BACK,peer.camera);
        assertEquals(notifications,platform.services.size());
        session.foreground(host,false);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertEquals(notifications,platform.services.size());
        session.foreground(host,true);
        click(R.string.group_enable_video);
        Shadow.<ShadowApplication>extract(app).denyPermissions(Manifest.permission.CAMERA);
        ack("camera",true);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        assertEquals(0,ended);
    }

    @Test public void preToggleStatusDoesNotCancelNewMicAndCameraRequests()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        deliver("info","count",43,"all",false,"canVideo",true,"cameraActive",false);
        assertEquals(1,count("camera"));
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        deliver("info","count",43,"all",false,"canVideo",true,"cameraActive",true);
        ack("camera",true);
        assertEquals(CallMedia.Lens.FRONT,peer.camera);
        click(R.string.group_enable_mic);
        self(true,true);
        assertEquals(1,count("mic"));
        assertFalse(peer.mic);
        self(false,true);
        ack("mic",true);
        assertTrue(peer.mic);
    }

    @Test public void rollbackAfterAdvertisedEnableSupersedesAnOlderSuccessfulReceipt()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        long camera=last("camera").optLong("seq");
        deliver("info","count",1,"canVideo",true,"cameraActive",true);
        deliver("info","count",2,"canVideo",true,"cameraActive",false);
        deliver("action","op","camera","seq",camera,"ok",true);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        click(R.string.group_enable_mic);
        long mic=last("mic").optLong("seq");
        self(false,true);
        self(true,true);
        deliver("action","op","mic","seq",mic,"ok",true);
        assertFalse(peer.mic);
        assertFalse(last("mic").optBoolean("enable"));
        assertEquals(0,peer.inputs);
    }

    @Test public void lackOfVideoRightsCancelsEvenBeforeTheFirstOptimisticUpdate()throws Exception{
        join(false);
        click(R.string.group_enable_video);
        long seq=last("camera").optLong("seq");
        deliver("info","count",7,"canVideo",false,"cameraActive",false);
        deliver("action","op","camera","seq",seq,"ok",true);
        assertEquals(CallMedia.Lens.OFF,peer.camera);
        assertFalse(last("camera").optBoolean("enable"));
        assertEquals(0,peer.inputs);
    }

    @Test public void expiredOfferIsNotReused()throws Exception{
        offer(false);
        Button button=button(R.string.group_join);
        assertNotNull(button);
        ShadowLooper.idleMainLooper(95,TimeUnit.SECONDS);
        button.performClick();
        assertEquals(1,ended);
        assertEquals(0,count("join"));
        assertEquals(1,count("leave"));
    }
}
