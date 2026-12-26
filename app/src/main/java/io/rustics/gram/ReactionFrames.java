package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.os.SystemClock;
import com.airbnb.lottie.LottieComposition;
import com.airbnb.lottie.LottieDrawable;
import java.io.File;

/** Small, shared frame strips keep decoding out of TextView.draw and off the UI thread. */
final class ReactionFrames {
    private static final int SIDE=64, MAX_FRAMES=36;
    private final Bitmap[] frames;
    private final long duration;
    private final long start=SystemClock.uptimeMillis();

    private ReactionFrames(Bitmap[] frames,long duration){
        this.frames=frames;
        this.duration=duration;
    }

    int bytes(){return frames.length*SIDE*SIDE*4;}
    Bitmap poster(){
        int[] pixels=new int[SIDE*SIDE];
        for(Bitmap frame:frames){
            int width=frame.getWidth(),height=frame.getHeight();
            frame.getPixels(pixels,0,width,0,0,width,height);
            for(int i=0;i<width*height;i++)if((pixels[i]>>>24)!=0)return frame;
        }
        return null;
    }

    boolean animated(){
        for(int i=1;i<frames.length;i++)if(!frames[i].sameAs(frames[0]))return true;
        return false;
    }

    Bitmap current(){
        long elapsed=(SystemClock.uptimeMillis()-start)%duration;
        return frames[(int)(elapsed*frames.length/duration)];
    }

    interface Cancelled {boolean get();}

    static ReactionFrames load(String path,String format,Cancelled cancelled){
        File file=new File(path);
        if(!file.isFile() || file.length()<=0 || file.length()>131072 || cancelled.get())return null;
        if("stickerFormatWebm".equals(format))return video(path,cancelled);
        if(!"stickerFormatTgs".equals(format))return null;
        LottieComposition composition=StickerMotion.readTgs(path);
        if(composition==null)return null;
        long duration=(long)composition.getDuration();
        if(duration<1)return null;
        LottieDrawable drawable=new LottieDrawable();
        drawable.setComposition(composition);
        drawable.setBounds(0,0,SIDE,SIDE);
        Bitmap[] frames=new Bitmap[count(duration)];
        for(int i=0;i<frames.length;i++){
            if(cancelled.get())return null;
            frames[i]=Bitmap.createBitmap(SIDE,SIDE,Bitmap.Config.ARGB_8888);
            drawable.setProgress((float)i/frames.length);
            drawable.draw(new Canvas(frames[i]));
        }
        return new ReactionFrames(frames,duration);
    }

    private static ReactionFrames video(String path,Cancelled cancelled){
        MediaMetadataRetriever video=new MediaMetadataRetriever();
        try{
            video.setDataSource(path);
            int width=Integer.parseInt(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height=Integer.parseInt(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            long duration=Long.parseLong(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if(width<=0 || height<=0 || width>512 || height>512 || duration<=0 || duration>30000)return null;
            Bitmap[] frames=new Bitmap[count(duration)];
            for(int i=0;i<frames.length;i++){
                if(cancelled.get())return null;
                long us=i*duration*1000L/frames.length;
                Bitmap frame=Build.VERSION.SDK_INT>=27
                        ?video.getScaledFrameAtTime(us,MediaMetadataRetriever.OPTION_CLOSEST,SIDE,SIDE)
                        :video.getFrameAtTime(us,MediaMetadataRetriever.OPTION_CLOSEST);
                if(frame==null)return null;
                if(frame.getWidth()>SIDE || frame.getHeight()>SIDE){
                    Bitmap small=Bitmap.createScaledBitmap(frame,SIDE,SIDE,true);
                    if(small!=frame)frame.recycle();
                    frame=small;
                }
                frames[i]=frame;
            }
            return new ReactionFrames(frames,duration);
        }catch(RuntimeException ignored){return null;}
        finally{try{video.release();}catch(Exception ignored){}}
    }

    private static int count(long duration){
        return Math.max(2,Math.min(MAX_FRAMES,Math.round(duration*12f/1000f)));
    }
}
