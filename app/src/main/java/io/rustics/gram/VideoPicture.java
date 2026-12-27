package io.rustics.gram;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.Toast;
import android.widget.VideoView;
import java.io.File;
import java.lang.ref.WeakReference;

import static io.rustics.gram.Native.obj;

/** A private, video-only window. Launch and revocation always run on the main thread. */
public class VideoPicture extends Activity {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static Grant active;
    private Grant grant;
    private VideoView video;
    private MediaController controls;
    private boolean resumed, prepared, requested;
    private int width, height;

    private static final class Grant {
        final Native client;
        final int slot, epoch, position;
        final long token, length, modified;
        final File movie;
        WeakReference<VideoPicture> owner;
        final Runnable timeout=()->{if(active==this)stopAll();};

        Grant(MainActivity host,long token,File movie,long length,long modified,int position){
            client=host.client;
            slot=client.slot();
            epoch=client.epoch();
            this.token=token;
            this.movie=movie;
            this.length=length;
            this.modified=modified;
            this.position=position;
        }

        boolean valid(){
            return active==this && client.currentConnection(slot,epoch) && client.readyForPush(slot)
                    && movie.isFile() && movie.canRead() && movie.length()==length
                    && length>0 && movie.lastModified()==modified;
        }
    }

    static boolean supported(Activity host){
        return Build.VERSION.SDK_INT>=26 && !host.isFinishing() && !host.isDestroyed() && !DeviceLock.enabled(host)
                && host.getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
                && (host.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)==0;
    }

    static boolean offer(MainActivity host,long token,File movie,long length,long modified,int position){
        if(!supported(host) || token<=0 || position<0)return false;
        stopAll();
        Grant entry=new Grant(host,token,movie,length,modified,position);
        active=entry;
        if(!entry.valid()){active=null;return false;}
        try{
            MAIN.postDelayed(entry.timeout,15000);
            host.startActivity(new Intent(host,VideoPicture.class).putExtra("token",token));
            return true;
        }catch(RuntimeException refused){
            MAIN.removeCallbacks(entry.timeout);
            active=null;
            return false;
        }
    }

    static boolean active(){return active!=null;}
    static void revoke(long token){
        if(active!=null && active.token==token)end(false);
    }
    static void stopAll(){end(true);}
    private static void end(boolean tellEngine){
        Grant entry=active;
        if(entry==null)return;
        active=null;
        MAIN.removeCallbacks(entry.timeout);
        VideoPicture owner=entry.owner==null?null:entry.owner.get();
        if(owner!=null)owner.release();
        if(tellEngine && entry.client.currentConnection(entry.slot,entry.epoch)){
            entry.client.submit(obj("cmd","picture","action","stop","token",entry.token));
        }
    }

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Grant entry=active;
        if(entry==null || entry.owner!=null || getIntent().getLongExtra("token",0)!=entry.token){
            finish();
            return;
        }
        if(state!=null || !supported(this) || !entry.valid()){
            stopAll();
            finish();
            return;
        }
        grant=entry;
        entry.owner=new WeakReference<>(this);
        if(Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root=new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video=new VideoView(this);
        video.setContentDescription(Texts.get(R.string.ui_video));
        root.addView(video,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        setContentView(root);
        video.setOnErrorListener((mp,what,extra)->{failed();return true;});
        video.setOnCompletionListener(mp->close());
        video.setOnPreparedListener(mp->{
            if(grant!=entry || video==null)return;
            if(!entry.valid()){close();return;}
            width=mp.getVideoWidth();
            height=mp.getVideoHeight();
            if(entry.position>0)video.seekTo(entry.position);
            prepared=true;
            enter();
        });
        try{video.setVideoPath(entry.movie.getAbsolutePath());}
        catch(RuntimeException failure){failed();}
    }

    @Override protected void onResume(){
        super.onResume();
        resumed=true;
        enter();
    }
    @Override protected void onPause(){
        resumed=false;
        super.onPause();
    }
    private void enter(){
        if(!prepared || !resumed || requested || grant==null || video==null)return;
        if(!grant.valid() || Build.VERSION.SDK_INT<26){close();return;}
        requested=true;
        try{
            PictureInPictureParams.Builder params=new PictureInPictureParams.Builder();
            if(width>0 && height>0){
                double aspect=(double)width/height;
                if(aspect>=1/2.39 && aspect<=2.39)params.setAspectRatio(new Rational(width,height));
            }
            if(!enterPictureInPictureMode(params.build())){failed();return;}
            if(grant==null || video==null)return;
            MAIN.removeCallbacks(grant.timeout);
            video.start();
        }catch(RuntimeException failure){failed();}
    }

    @Override public void onPictureInPictureModeChanged(boolean inPicture,Configuration configuration){
        super.onPictureInPictureModeChanged(inPicture,configuration);
        if(grant==null || video==null)return;
        if(!grant.valid()){close();return;}
        if(inPicture){
            if(controls!=null)controls.hide();
            video.setMediaController(null);
        }else{
            if(controls==null)controls=new MediaController(this);
            video.setMediaController(controls);
        }
    }

    private void failed(){
        if(grant==null)return;
        Toast.makeText(this,Texts.get(R.string.viewer_unavailable),Toast.LENGTH_SHORT).show();
        close();
    }
    private void close(){
        if(grant!=null && active==grant)stopAll();
        else release();
    }
    private void release(){
        grant=null;
        if(controls!=null){controls.hide();controls=null;}
        if(video!=null){
            video.setOnPreparedListener(null);
            video.setOnErrorListener(null);
            video.setOnCompletionListener(null);
            video.stopPlayback();
            video=null;
        }
        if(!isFinishing())finish();
    }
    @Override protected void onStop(){close();super.onStop();}
    @Override protected void onDestroy(){close();super.onDestroy();}
}
