package io.rustics.gram;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import static android.media.AudioManager.*;

/** Focus, communication mode and the routing request belong to one call. */
final class CallAudio {
    interface Listener {
        void focus(boolean available);
        void lost();
        void routesChanged();
    }

    private final AudioManager manager;
    private final Listener listener;
    final CallRoutes routes;
    private final OnAudioFocusChangeListener change=this::changed;
    private AudioFocusRequest request;
    private int previousMode;
    private boolean open, changedMode, interrupted;

    CallAudio(Context app,Listener listener){
        manager=app.getSystemService(AudioManager.class);
        this.listener=listener;
        routes=new CallRoutes(manager,listener::routesChanged);
    }

    @SuppressWarnings("deprecation")
    boolean start(){
        if(manager==null || manager.getMode()==MODE_IN_CALL)return false;
        int result;
        if(Build.VERSION.SDK_INT>=26){
            AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            request=new AudioFocusRequest.Builder(AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
                    .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(change).build();
            result=manager.requestAudioFocus(request);
        }else result=manager.requestAudioFocus(change,STREAM_VOICE_CALL,AUDIOFOCUS_GAIN_TRANSIENT);
        if(result!=AUDIOFOCUS_REQUEST_GRANTED)return false;
        open=true;
        previousMode=manager.getMode();
        if(previousMode!=MODE_IN_COMMUNICATION){
            manager.setMode(MODE_IN_COMMUNICATION);
            changedMode=true;
        }
        routes.start();
        return true;
    }

    boolean available(){return open && !interrupted;}

    private void changed(int state){
        if(!open)return;
        if(state==AUDIOFOCUS_LOSS){
            listener.lost();
        }else if(state==AUDIOFOCUS_GAIN && interrupted){
            interrupted=false;
            listener.focus(true);
        }else if(!interrupted && (state==AUDIOFOCUS_LOSS_TRANSIENT || state==AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)){
            interrupted=true;
            listener.focus(false);
        }
    }

    @SuppressWarnings("deprecation")
    void close(){
        if(!open)return;
        open=false;
        routes.close();
        try{
            if(changedMode && manager.getMode()==MODE_IN_COMMUNICATION)manager.setMode(previousMode);
        }catch(RuntimeException ignored){}
        try{
            if(Build.VERSION.SDK_INT>=26)manager.abandonAudioFocusRequest(request);
            else manager.abandonAudioFocus(change);
        }catch(RuntimeException ignored){}
    }
}
