package io.rustics.gram;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import static android.media.AudioManager.*;

/** Audio focus lives only as long as the user's current play request. */
final class MusicFocus extends BroadcastReceiver {
    final AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private final MusicService player;
    private final AudioManager manager;
    private OnAudioFocusChangeListener listener;
    private AudioFocusRequest request;
    private boolean interrupted;

    MusicFocus(MusicService player){
        this.player=player;
        manager=player.getSystemService(AudioManager.class);
        IntentFilter filter=new IntentFilter(ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)player.registerReceiver(this,filter,Context.RECEIVER_NOT_EXPORTED);
        else player.registerReceiver(this,filter);
    }

    @Override public void onReceive(Context context,Intent intent){
        if(ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))player.play(false);
    }

    @SuppressWarnings("deprecation")
    boolean acquire(){
        if(listener!=null && !interrupted)return true;
        release();
        listener=new OnAudioFocusChangeListener(){
            @Override public void onAudioFocusChange(int change){
                if(this!=listener)return;
                if(change==AUDIOFOCUS_GAIN && interrupted){
                    interrupted=false;
                    player.play(true);
                }else if(change==AUDIOFOCUS_LOSS)player.play(false);
                else if(change==AUDIOFOCUS_LOSS_TRANSIENT || change==AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){
                    interrupted=true;
                    player.pauseForFocus();
                }
            }
        };
        int result;
        if(Build.VERSION.SDK_INT>=26){
            request=new AudioFocusRequest.Builder(AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                    .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(listener).build();
            result=manager.requestAudioFocus(request);
        }else result=manager.requestAudioFocus(listener,STREAM_MUSIC,AUDIOFOCUS_GAIN);
        if(result==AUDIOFOCUS_REQUEST_GRANTED)return true;
        request=null;
        listener=null;
        return false;
    }

    @SuppressWarnings("deprecation")
    void release(){
        if(listener==null)return;
        OnAudioFocusChangeListener old=listener;
        listener=null;
        interrupted=false;
        if(Build.VERSION.SDK_INT>=26)manager.abandonAudioFocusRequest(request);
        else manager.abandonAudioFocus(old);
        request=null;
    }

    void close(){
        release();
        player.unregisterReceiver(this);
    }
}
