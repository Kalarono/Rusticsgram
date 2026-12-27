package io.rustics.gram;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import static android.media.session.PlaybackState.*;

/** MediaSession supplies lock-screen controls on Android 13+ and headset buttons on older devices. */
final class MusicSession extends MediaSession.Callback {
    private static final int ID=944;
    private final MusicService player;
    private final MediaSession session;
    private final NotificationManager manager;
    private boolean foreground;

    MusicSession(MusicService player){
        this.player=player;
        manager=player.getSystemService(NotificationManager.class);
        if(Build.VERSION.SDK_INT>=26){
            NotificationChannel channel=AlertChannel.PLAYBACK.create(NotificationManager.IMPORTANCE_LOW);
            channel.setSound(null,null);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
        session=new MediaSession(player,"Rusticsgram");
        session.setCallback(this);
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS|MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setActive(true);
    }

    @Override public void onPlay(){player.play(true);}
    @Override public void onPause(){player.play(false);}
    @Override public void onStop(){player.stop();}
    @Override public void onSeekTo(long ms){player.seek(ms);}
    @Override public void onSkipToPrevious(){player.select(player.index()-1);}
    @Override public void onSkipToNext(){player.select(player.index()+1);}
    @Override public void onSkipToQueueItem(long id){
        if(DeviceLock.enabled(player))return;
        for(int i=0;i<player.size();i++)if(player.track(i).optLong("id")==id){player.select(i);return;}
    }
    @Override public void onCustomAction(String action,android.os.Bundle extras){
        if("stop".equals(action))onStop();
    }

    void queue(List<JSONObject> tracks){
        session.setQueue(queueItems(tracks,DeviceLock.enabled(player)));
    }

    static List<MediaSession.QueueItem> queueItems(List<JSONObject> tracks,boolean hidden){
        if(hidden)return null;
        List<MediaSession.QueueItem> items=new ArrayList<>();
        for(JSONObject track:tracks){
            MediaDescription description=new MediaDescription.Builder().setTitle(MusicService.title(track))
                    .setSubtitle(track.optString("performer")).build();
            items.add(new MediaSession.QueueItem(description,track.optLong("id")));
        }
        return items;
    }

    static MediaMetadata metadata(JSONObject track,boolean hidden,long duration){
        MediaMetadata.Builder metadata=new MediaMetadata.Builder()
                .putLong(MediaMetadata.METADATA_KEY_DURATION,duration);
        if(!hidden)metadata.putString(MediaMetadata.METADATA_KEY_TITLE,MusicService.title(track))
                .putString(MediaMetadata.METADATA_KEY_ARTIST,track.optString("performer"));
        return metadata.build();
    }

    private PendingIntent action(String name){
        Intent intent=player.command(name);
        // PendingIntent identity ignores extras. Never retarget a delayed button press to a new song.
        intent.setData(Uri.parse("rusticsgram:player/"+intent.getIntExtra("epoch",0)+"/"
                +intent.getLongExtra("session",0)+"/"+intent.getLongExtra("token",0)));
        return PendingIntent.getService(player,0,intent,PendingIntent.FLAG_IMMUTABLE);
    }

    void publish(int state){
        JSONObject track=player.track(player.index());
        boolean hidden=DeviceLock.enabled(player);
        String title=hidden ? Texts.get(R.string.ui_audio) : MusicService.title(track);
        String artist=hidden ? "" : track.optString("performer");
        boolean previous=player.index()>0, next=player.index()+1<player.size();
        long actions=ACTION_STOP|ACTION_PLAY_PAUSE
                |(player.wantsPlay()?ACTION_PAUSE:ACTION_PLAY);
        if(!hidden)actions|=ACTION_SKIP_TO_QUEUE_ITEM;
        if(previous)actions|=ACTION_SKIP_TO_PREVIOUS;
        if(next)actions|=ACTION_SKIP_TO_NEXT;
        if(player.duration()>0)actions|=ACTION_SEEK_TO;
        session.setMetadata(metadata(track,hidden,player.duration()));
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
                .setActiveQueueItemId(hidden ? MediaSession.QueueItem.UNKNOWN_ID : track.optLong("id"))
                .setState(state,player.position(),state==STATE_PLAYING ? player.speed() : 0f)
                .addCustomAction("stop",Texts.get(R.string.ui_stop),R.drawable.ic_close).build());

        Intent open=new Intent(player,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent stop=action("stop");
        Notification.Builder builder=Build.VERSION.SDK_INT>=26 ? new Notification.Builder(player,AlertChannel.PLAYBACK.id)
                : new Notification.Builder(player);
        builder.setContentTitle(title).setContentText(hidden ? null : state==STATE_BUFFERING ? Texts.get(R.string.ui_loading) : artist)
                .setSmallIcon(R.drawable.ic_notify).setCategory(Notification.CATEGORY_TRANSPORT)
                .setShowWhen(false).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOngoing(player.wantsPlay()).setDeleteIntent(stop)
                .setContentIntent(PendingIntent.getActivity(player,0,open,PendingIntent.FLAG_IMMUTABLE))
                .addAction(R.drawable.ic_music_previous,Texts.get(R.string.ui_previous),previous?action("previous"):null)
                .addAction(player.wantsPlay()?R.drawable.ic_music_pause:R.drawable.ic_music_play,
                        player.wantsPlay()?Texts.get(R.string.ui_pause):Texts.get(R.string.ui_continue),action("toggle"))
                .addAction(R.drawable.ic_music_next,Texts.get(R.string.ui_next_2),next?action("next"):null)
                .addAction(R.drawable.ic_close,Texts.get(R.string.ui_stop),stop)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2));
        if(Build.VERSION.SDK_INT>=31)builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        Notification notification=builder.build();
        if(foreground)manager.notify(ID,notification);
        else if(Build.VERSION.SDK_INT>=29)
            player.startForeground(ID,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else player.startForeground(ID,notification);
        foreground=true;
    }

    void close(){
        session.setCallback(null);
        session.setActive(false);
        session.release();
    }
}
