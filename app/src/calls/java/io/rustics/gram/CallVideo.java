package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.rustics.gram.CallMedia.Lens;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** A single peer's video. A new Activity gets a fresh surface with the camera off. */
final class CallVideo {
    private final CallMedia media;
    private final Calls.Sink sink;
    private final Runnable fail;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Activity host;
    private CallVideoView screen,output,thumbnail;
    private Capture capture;
    private boolean transmitting;
    private static final long FRAME_TIMEOUT_MS=8000;
    private TextView hint,local,status;
    private Button first,second;
    private int permission=-1;
    private Lens lens=Lens.OFF;
    private boolean active,connected,receiveFailed;
    // Signalling and decoded frames arrive independently. Keep this for the entire call, even across rebinds.
    private boolean remoteOff;

    CallVideo(CallMedia media,Calls.Sink sink,Runnable fail){
        this.media=media;
        this.sink=sink;
        this.fail=fail;
    }

    View bind(Activity activity){
        host=activity;
        Ui ui=new Ui(activity);
        ScrollView scroll=new ScrollView(activity);
        int height=activity.getResources().getConfiguration().screenHeightDp;
        int width=activity.getResources().getConfiguration().screenWidthDp;
        boolean side=width>=480 && height<440;
        LinearLayout container=side?ui.row():ui.col();
        ui.pad(container,side?10:16,6);
        scroll.addView(container,MATCH_PARENT,WRAP_CONTENT);
        FrameLayout display=new FrameLayout(activity);
        screen=new CallVideoView(activity);
        screen.setContentDescription(Texts.get(R.string.video_call_remote));
        display.addView(screen,MATCH_PARENT,MATCH_PARENT);
        hint=ui.text(Texts.get(R.string.video_call_waiting),15,Color.WHITE,false);
        hint.setGravity(Gravity.CENTER);
        display.addView(hint,MATCH_PARENT,MATCH_PARENT);
        thumbnail=new CallVideoView(activity,true);
        android.graphics.drawable.GradientDrawable outline=ui.rounded(Color.TRANSPARENT,2);
        outline.setStroke(ui.dp(1),Color.WHITE);
        thumbnail.setForeground(outline);
        thumbnail.setContentDescription(Texts.get(R.string.video_call_preview));
        thumbnail.setVisibility(View.INVISIBLE);
        int edge=ui.dp(side || width<320?56:76);
        FrameLayout.LayoutParams corner=new FrameLayout.LayoutParams(edge,edge*3/4,Gravity.BOTTOM|Gravity.END);
        corner.bottomMargin=corner.rightMargin=ui.dp(4);
        display.addView(thumbnail,corner);
        int preview=side?height-156:(height<520?height/3:height*2/5);
        container.addView(display,new LinearLayout.LayoutParams(side?0:MATCH_PARENT,
                ui.dp(Math.max(100,Math.min(360,preview))),side?1:0));
        LinearLayout body=ui.col();
        if(side){
            body.setPadding(ui.dp(10),0,0,0);
            ui.flex(container,body);
        }else container.addView(body,MATCH_PARENT,WRAP_CONTENT);
        status=ui.text("",15,ui.ink,false);
        status.setGravity(Gravity.CENTER);
        ui.pad(status,0,side?1:6);
        body.addView(status,MATCH_PARENT,WRAP_CONTENT);
        local=ui.text("",15,ui.ink,true);
        local.setGravity(Gravity.CENTER);
        local.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(local,MATCH_PARENT,WRAP_CONTENT);
        ui.gap(body,side?2:8);
        CallVideoView bound=screen;
        bound.onFirstFrame=()->{if(screen==bound && active)hint.setVisibility(View.GONE);};
        thumbnail.onFirstFrame=()->{
            if(screen==bound && capture!=null)thumbnail.setVisibility(View.VISIBLE);
        };
        first=ui.button("",true,()->{
            if(screen!=bound || !canChangeCamera())return;
            if(lens!=Lens.OFF)sources(true,Lens.OFF);
            else if(permitted())sources(true,Lens.FRONT);
            else requestCamera();
        });
        second=ui.button("",false,()->{
            if(screen!=bound || !canChangeCamera())return;
            if(!permitted()){sources(true,Lens.OFF);return;}
            sources(true,lens==Lens.BACK?Lens.FRONT:Lens.BACK);
        });
        body.addView(first,MATCH_PARENT,WRAP_CONTENT);
        body.addView(second,MATCH_PARENT,WRAP_CONTENT);
        for(Button button:new Button[]{first,second}){
            button.setSingleLine(false);
            button.setMinWidth(ui.dp(48));
            if(side)ui.pad(button,4,4);
        }
        controls();
        return scroll;
    }

    private boolean permitted(){
        return host!=null && host.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED;
    }

    private void requestCamera(){
        permission=MainActivity.mediaPermissionCode();
        controls();
        try{host.requestPermissions(new String[]{Manifest.permission.CAMERA},permission);}
        catch(RuntimeException denied){permission=-1;controls();sink.error(Texts.get(R.string.video_call_denied));}
    }

    boolean permission(Activity activity,int code,boolean interrupted){
        if(permission<0 || permission!=code || host!=activity)return false;
        permission=-1;
        // A permission grant only enables the buttons. It never enables capture.
        controls();
        if(!permitted() && !interrupted)sink.error(Texts.get(R.string.video_call_denied));
        return true;
    }

    private boolean canChangeCamera(){return active && connected && permission==-1;}

    private void controls(){
        if(host==null)return;
        boolean allowed=permitted();
        int label=R.string.video_call_muted;
        if(lens==Lens.FRONT)label=transmitting?R.string.video_call_live_front:R.string.video_call_starting_front;
        if(lens==Lens.BACK)label=transmitting?R.string.video_call_live_back:R.string.video_call_starting_back;
        local.setText(Texts.get(label));
        first.setText(Texts.get(lens!=Lens.OFF?R.string.video_call_off:
                allowed?R.string.video_call_front:R.string.video_call_permission));
        second.setVisibility(allowed?View.VISIBLE:View.GONE);
        second.setText(Texts.get(lens==Lens.OFF?R.string.video_call_back:
                lens==Lens.FRONT?R.string.video_call_switch_back:R.string.video_call_switch_front));
        first.setEnabled(canChangeCamera());
        second.setEnabled(canChangeCamera());
    }

    void update(String label,boolean enabled,boolean connected){
        if(host==null)return;
        this.connected=connected;
        if(!enabled)receiveFailed=false;
        if(receiveFailed)enabled=false;
        hint.setText(Texts.get(receiveFailed?R.string.video_call_unavailable_rx:R.string.video_call_waiting));
        status.setText(label);
        if(active!=enabled || (lens!=Lens.OFF && !permitted()))sources(enabled,Lens.OFF);
        else controls();
    }

    private void sources(boolean receive,Lens next){
        if(next!=Lens.OFF && (!canChangeCamera() || !permitted()))return;
        clearCapture();
        if(!receive)hide();
        try{
            media.video(receive,next);
        }catch(Exception | LinkageError unavailable){
            if(!receive || (next==Lens.OFF && lens!=Lens.OFF)){fail.run();return;}
            // A missing camera must not interrupt the voice channel or leave a previous lens open.
            if(next==Lens.OFF){
                receive=false;
                receiveFailed=true;
                hide();
                hint.setText(Texts.get(R.string.video_call_unavailable_rx));
            }
            try{media.video(receive,Lens.OFF);}
            catch(Exception | LinkageError cannotStop){fail.run();return;}
            sink.error(Texts.get(next==Lens.OFF?R.string.video_call_unavailable_rx:R.string.video_call_unavailable));
            next=Lens.OFF;
        }
        active=receive;
        lens=next;
        synchronized(this){
            output=receive?screen:null;
            if(lens!=Lens.OFF){
                thumbnail.setScaleX(lens==Lens.FRONT?-1f:1f);
                capture=new Capture();
                main.postDelayed(capture,FRAME_TIMEOUT_MS);
            }
        }
        controls();
    }

    // NTgCalls opens the Android camera asynchronously. The first captured frame
    // confirms that opening worked. A stalled stream also needs to be released.
    private final class Capture implements Runnable {
        // NTgCalls stamps local frames with webrtc::TimeMillis() (CLOCK_MONOTONIC
        // on Android). Exclude even the switch millisecond: it may belong to either lens.
        volatile long last=SystemClock.uptimeMillis();
        boolean seen;
        public void run(){
            if(capture!=this)return;
            long remaining=last+FRAME_TIMEOUT_MS-SystemClock.uptimeMillis();
            if(remaining>0 && permitted()){main.postDelayed(this,remaining);return;}
            sources(true,Lens.OFF);
            if(active)sink.error(Texts.get(R.string.video_call_capture_failed));
        }
    }

    synchronized void captured(byte[] data,int width,int height,int rotation,long capturedAt){
        Capture current=capture;
        if(current==null || capturedAt<=current.last
                || capturedAt>SystemClock.uptimeMillis() || !thumbnail.offer(data,width,height,rotation))return;
        current.last=capturedAt;
        if(current.seen)return;
        current.seen=true;
        main.post(()->{
            if(capture!=current)return;
            if(!permitted()){sources(true,Lens.OFF);return;}
            transmitting=true;
            controls();
        });
    }

    private synchronized void clearCapture(){
        if(capture!=null)main.removeCallbacks(capture);
        capture=null;
        transmitting=false;
        if(thumbnail!=null){
            thumbnail.clear();
            thumbnail.setVisibility(View.INVISIBLE);
        }
    }

    synchronized void frame(byte[] data,int width,int height,int rotation){
        if(!remoteOff && output!=null)output.offer(data,width,height,rotation);
    }

    synchronized void remoteCamera(boolean enabled){
        remoteOff=!enabled;
        CallVideoView expected=output;
        if(enabled || expected==null)return;
        expected.discardFrames();
        main.post(()->{
            if(screen==expected && active){expected.invalidate();hint.setVisibility(View.VISIBLE);}
        });
    }

    private synchronized void hide(){
        output=null;
        if(screen!=null){screen.clear();hint.setVisibility(View.VISIBLE);}
    }

    void unbind(boolean ending){
        if(active && !ending)sources(false,Lens.OFF);
        clearCapture();
        hide();
        main.removeCallbacksAndMessages(null);
        if(screen!=null)screen.close();
        if(thumbnail!=null)thumbnail.close();
        screen=thumbnail=null;
        host=null;
        status=hint=local=null;
        first=second=null;
        active=connected=receiveFailed=false;
        lens=Lens.OFF;
        permission=-1;
    }
}
