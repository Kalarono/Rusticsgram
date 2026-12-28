package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import java.lang.ref.WeakReference;
import org.json.JSONObject;

/** A grant alone never enables a sender. Each change needs a current user action and a matching TDLib reply. */
final class GroupCapture {
    private final GroupSession call;
    private WeakReference<Activity> requester=new WeakReference<>(null);
    private String permission;
    private int permissionCode=-1,projectionCode=-1;
    private Intent grant;
    private boolean confirmAfterUnlock;
    private long approvedAt;
    private final Runnable expireGrant=this::cancelApproval;
    private Runnable projection;
    private volatile long activeDisplay;
    private volatile Object screenConnection;
    private boolean screenConnected;
    private boolean presentation,screenPublished,starting,advertised;
    private int width,height;
    private long sequence,receipt;
    private String pending="";
    private boolean raise;
    boolean mic,seen,canSpeak,raised;
    CallMedia.Lens lens=CallMedia.Lens.OFF;

    GroupCapture(GroupSession call){this.call=call;}

    boolean camera(){return lens!=CallMedia.Lens.OFF;}
    boolean sharing(){return projection!=null;}
    boolean needsConfirmation(){return grant!=null && confirmAfterUnlock;}
    boolean waiting(){return !pending.isEmpty() || permissionCode>=0 || projectionCode>=0 || grant!=null;}
    boolean pending(String name){return pending.equals(name);}
    private boolean active(){return call.phase==GroupSession.Phase.LIVE;}

    private void updateService(boolean audio,boolean screen,Runnable ready){
        if(!active())return;
        try{call.platform.foreground(call.app,call,audio,screen,ready==null?()->{}:ready);}
        catch(RuntimeException failure){call.serviceFailed();}
    }
    private void sync(){
        if(!active())return;
        try{call.media.sources(mic,lens,width,height);}
        catch(Exception | LinkageError failure){call.fail(R.string.group_cut);return;}
    }

    private boolean granted(String name){
        return call.app.checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED;
    }
    private boolean require(String name){
        if(granted(name))return true;
        requester=new WeakReference<>(call.host);
        permission=name;
        permissionCode=MainActivity.mediaPermissionCode();
        try{call.host.requestPermissions(new String[]{name},permissionCode);}
        catch(RuntimeException denied){clearRequest();call.notice(R.string.group_media_denied);}
        call.refresh();
        return false;
    }
    boolean permission(Activity host,int code,boolean interrupted){
        if(permissionCode<0 || permissionCode!=code || requester.get()!=host)return false;
        boolean granted=!interrupted && granted(permission);
        clearRequest();
        if(active()){
            call.notice(granted?R.string.group_media_ready:R.string.group_media_denied);
            call.refresh();
        }
        return true;
    }
    private void clearRequest(){
        call.main.removeCallbacks(expireGrant);
        confirmAfterUnlock=false;
        requester.clear();
        permissionCode=projectionCode=-1;
        permission=null;
        grant=null;
    }
    void attach(Activity host){
        if(requester.get()!=host)clearRequest();
    }
    void resume(){
        if(!active())return;
        if(mic && !granted(Manifest.permission.RECORD_AUDIO))off("mic");
        if(grant!=null && !confirmAfterUnlock && !pending("share"))startShare();
    }
    void pause(){
        if(camera() || pending("camera"))off("camera");
        if(pending("mic"))off("mic");
        // An established screen share survives switching apps. An unconfirmed one does not.
        if(pending("share") || grant!=null)stopShare();
    }
    void interrupted(){
        clearRequest();
        off("mic");
        videoRevoked();
    }
    void screenState(GroupMedia.Link link){
        Object current=screenConnection;
        if(current==null)return;
        call.main.post(()->{
            if(current!=screenConnection || !active() || !presentation)return;
            if(link==GroupMedia.Link.CONNECTED)screenConnected=true;
            else if(link==GroupMedia.Link.CLOSED || screenConnected)stopShare();
        });
    }
    void self(JSONObject person){
        seen=!person.optBoolean("removed");
        canSpeak=seen && person.optBoolean("canSpeak");
        raised=seen && person.optBoolean("raised");
        if(!canSpeak){
            off("mic");
            videoRevoked();
        }else{
            trackState("mic",!person.optBoolean("muted",true),mic);
            if(presentation && person.has("screenActive")){
                if(person.optBoolean("screenActive"))screenPublished=true;
                else if(screenPublished)stopShare();
            }
        }
    }

    void videoState(boolean enabled){
        if(!call.canVideo){
            if(!presentation && (projectionCode>=0 || grant!=null))clearRequest();
            if(!enabled && pending("camera"))off("camera");
        }
        trackState("camera",enabled,camera());
    }
    private void trackState(String op,boolean enabled,boolean sending){
        // A previous snapshot can arrive before TDLib has processed our enable.
        // Once it advertises that change, a rollback must also win against a delayed receipt.
        if(enabled){
            if(pending(op))advertised=true;
        }else if(sending || (pending(op) && (advertised || starting)))off(op);
    }
    void videoRevoked(){
        if(camera() || pending("camera"))off("camera");
        if(presentation || projectionCode>=0 || grant!=null)stopShare();
    }

    private void reset(){
        pending="";
        starting=advertised=false;
        receipt=0;
    }
    private void ask(String op,boolean enable,String payload){
        pending=op;
        receipt=++sequence;
        if(payload==null)call.command(op,"enable",enable,"seq",receipt);
        else call.command(op,"enable",enable,"seq",receipt,"payload",payload);
        call.refresh();
    }
    void hand(boolean up){
        if(!call.interactive() || waiting() || !seen || call.stream || raised==up)return;
        raise=up;
        ask("hand",up,null);
    }
    void enable(String op){
        if(!call.canPublish() || waiting())return;
        if("mic".equals(op)){
            if(mic || !canSpeak || !require(Manifest.permission.RECORD_AUDIO))return;
        }else if("camera".equals(op)){
            if(camera() || !call.canVideo || !require(Manifest.permission.CAMERA))return;
        }else return;
        ask(op,true,null);
    }
    void flip(){
        if(!call.canPublish() || !camera() || waiting())return;
        if(!granted(Manifest.permission.CAMERA)){off("camera");return;}
        lens=lens==CallMedia.Lens.FRONT?CallMedia.Lens.BACK:CallMedia.Lens.FRONT;
        sync();
        call.refresh();
    }
    void off(String op){
        if(!active())return;
        boolean audio="mic".equals(op);
        boolean sending=audio?mic:camera();
        if(!sending && !pending(op))return;
        if(pending(op))reset();
        if(audio)mic=false;else lens=CallMedia.Lens.OFF;
        if(sending)sync();
        if(audio)updateService(mic,sharing(),null);
        if(active())call.command(op,"enable",false,"seq",++sequence);
        call.refresh();
    }

    void pick(){
        if(!call.canPublish() || !call.canVideo || waiting() || presentation)return;
        projectionCode=MainActivity.projectionCode();
        requester=new WeakReference<>(call.host);
        try{call.platform.pick(call.host,projectionCode);}
        catch(RuntimeException denied){clearRequest();call.notice(R.string.group_media_denied);}
        call.refresh();
    }
    boolean result(Activity host,int code,int result,Intent data){
        if(projectionCode<0 || projectionCode!=code || requester.get()!=host)return false;
        projectionCode=-1;
        if(!active() || result!=Activity.RESULT_OK || data==null || !call.canVideo
                || host.isFinishing() || host.isDestroyed()){
            clearRequest();
            call.refresh();
            return true;
        }
        grant=data;
        approvedAt=android.os.SystemClock.elapsedRealtime();
        confirmAfterUnlock=DeviceLock.enabled(host);
        call.main.postDelayed(expireGrant,60000);
        if(call.interactive() && !confirmAfterUnlock)startShare();
        else call.refresh();
        return true;
    }
    void cancelApproval(){
        if(grant==null)return;
        if(presentation)stopShare();
        else{clearRequest();call.refresh();}
    }
    void confirmApproval(){
        if(!needsConfirmation() || !call.interactive())return;
        confirmAfterUnlock=false;
        startShare();
    }
    private boolean fresh(){
        return grant!=null && !confirmAfterUnlock && android.os.SystemClock.elapsedRealtime()-approvedAt<60000;
    }
    private void startShare(){
        if(!fresh() || requester.get()!=call.host || !call.canPublish() || !call.canVideo
                || !pending.isEmpty() || presentation){clearRequest();call.refresh();return;}
        try{
            screenConnection=new Object();
            String payload=call.media.presentation();
            presentation=true;
            ask("share",true,payload);
        }catch(Exception | LinkageError failure){
            screenConnection=null;
            clearRequest();
            call.notice(R.string.group_denied);
            call.refresh();
        }
    }

    void receipt(JSONObject e){
        String op=e.optString("op");
        if(!active() || pending.isEmpty() || !pending(op) || e.optLong("seq")!=receipt || starting)return;
        boolean ok=e.optBoolean("ok");
        if(pending("hand")){
            if(ok)raised=raise;
            else call.notice(R.string.group_denied);
            reset();
            return;
        }
        if(!ok || !allowed(op)){
            call.notice(R.string.group_denied);
            if(pending("share"))stopShare();
            else if(ok)off(op);
            else reset();
            return;
        }
        long token=receipt;
        starting=true;
        Runnable ready=()->{
            if(!active() || !starting || receipt!=token)return;
            if(!allowed(op)){
                if(pending("share"))stopShare();else off(op);
                return;
            }
            if(pending("share"))project(e.optString("payload"),token);
            else{
                if(pending("mic"))mic=true;
                else lens=CallMedia.Lens.FRONT;
                reset();
                try{call.media.sources(mic,lens,width,height);}
                catch(Exception | LinkageError failure){
                    off(op);
                    call.notice(R.string.group_denied);
                }
            }
            call.refresh();
        };
        // Camera capture is activity-only and stops on pause. It never needs a camera service.
        if(pending("camera"))ready.run();
        else updateService(mic || pending("mic"),sharing() || pending("share"),ready);
    }

    private boolean allowed(String op){
        if(!call.canPublish())return false;
        switch(op){
            case "mic":return canSpeak && granted(Manifest.permission.RECORD_AUDIO);
            case "camera":return (call.canVideo || advertised) && granted(Manifest.permission.CAMERA);
            // A successful server receipt can follow the update that exhausted capacity.
            case "share":return presentation && requester.get()==call.host && fresh();
            default:return false;
        }
    }

    private void project(String payload,long token){
        Intent consent=grant;
        clearRequest();
        try{
            int[] size=GroupProjection.dimensions(call.app);
            width=size[0];
            height=size[1];
            call.media.sources(mic,lens,width,height);
            call.media.connect(payload,true);
            activeDisplay=token;
            projection=call.platform.project(call.app,consent,new GroupProjection.Sink(){
                public void frame(byte[] data,int w,int h,long timestampMs){
                    if(activeDisplay!=token)return;
                    try{call.media.share(data,w,h,timestampMs);}
                    catch(Exception | LinkageError failure){stopped();}
                }
                public void stopped(){
                    call.main.post(()->{if(activeDisplay==token)stopShare();});
                }
            });
            reset();
        }catch(Exception | LinkageError failure){
            stopShare();
            call.notice(R.string.group_denied);
        }
    }
    private void releaseDisplay(){
        activeDisplay=0;
        Runnable stop=projection;
        projection=null;
        if(stop!=null)stop.run();
        width=height=0;
    }
    void stopShare(){
        if(!active())return;
        if(projectionCode>=0 || grant!=null)clearRequest();
        if(pending("share"))reset();
        if(presentation){
            screenConnection=null;
            presentation=screenPublished=screenConnected=false;
            boolean transmitting=width>0;
            releaseDisplay();
            call.command("endShare","enable",false,"seq",++sequence);
            try{call.media.endPresentation();}
            catch(Exception | LinkageError failure){call.fail(R.string.group_cut);return;}
            if(transmitting)sync();
            updateService(mic,false,null);
        }
        call.refresh();
    }
    void close(){
        screenConnection=null;
        clearRequest();
        reset();
        releaseDisplay();
    }
}
