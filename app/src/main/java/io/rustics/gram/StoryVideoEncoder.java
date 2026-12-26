package io.rustics.gram;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.FrameDropEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.muxer.Mp4Muxer;
import androidx.media3.muxer.Muxer;
import androidx.media3.muxer.MuxerException;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.TransformationRequest;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;
import com.google.common.collect.ImmutableList;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

/** Local HEVC export and independent inspection of the resulting story file. */
@UnstableApi
final class StoryVideoEncoder {
    interface Export { void cancel(); }
    interface Backend {
        Export start(Context context,Uri uri,File output,Listener listener);
        Info inspect(File output) throws IOException;
    }
    static final Backend DEFAULT=new Backend(){
        @Override public Export start(Context context,Uri uri,File output,Listener listener){
            return new Job(context,uri,output,listener);
        }
        @Override public Info inspect(File output) throws IOException{return StoryVideoEncoder.inspect(output);}
    };
    interface Listener {
        void progress(int percent);
        void done(boolean success);
    }

    static final class Info {
        final double duration;
        final boolean animation;
        final Bitmap preview;
        Info(double duration,boolean animation,Bitmap preview){
            this.duration=duration;this.animation=animation;this.preview=preview;
        }
    }

    // Media3 1.8 defaults to the platform muxer. Its muxer module is already
    // included with Transformer and can reserve space for streamable metadata.
    private static final class StreamableMuxer implements Muxer.Factory {
        @Override public Muxer create(String path) throws MuxerException {
            try {
                return new Mp4Muxer.Builder(new FileOutputStream(path))
                        .setAttemptStreamableOutputEnabled(true)
                        .experimentalSetFreeSpaceAfterFileTypeBox(1024*1024).build();
            } catch(IOException e){throw new MuxerException("Cannot open story output",e);}
        }
        @Override public ImmutableList<String> getSupportedSampleMimeTypes(int type){
            if(type==C.TRACK_TYPE_VIDEO)return ImmutableList.of(MimeTypes.VIDEO_H265);
            if(type==C.TRACK_TYPE_AUDIO)return ImmutableList.of(MimeTypes.AUDIO_AAC);
            return ImmutableList.of();
        }
    }

    static final class Job implements Export {
        private final Handler main=new Handler(Looper.getMainLooper());
        private final File output;
        private final Listener listener;
        private final ProgressHolder progress=new ProgressHolder();
        private Transformer transformer;
        private boolean active=true;
        private final Runnable poll=new Runnable(){
            @Override public void run(){
                if(!active || transformer==null)return;
                if(output.length()>StoryVideoSpec.MAX_BYTES){cancel();listener.done(false);return;}
                try {
                    int state=transformer.getProgress(progress);
                    if(state==Transformer.PROGRESS_STATE_AVAILABLE)listener.progress(progress.progress);
                } catch(RuntimeException ignored){}
                if(active)main.postDelayed(this,500);
            }
        };
        Job(Context context,Uri uri,File output,Listener listener){
            this.output=output;this.listener=listener;
            Context app=context.getApplicationContext();
            try {
                MediaItem item=new MediaItem.Builder().setUri(uri)
                        .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                                .setEndPositionMs(60_000).build()).build();
                EditedMediaItem edited=new EditedMediaItem.Builder(item).setEffects(new Effects(
                        Collections.emptyList(),Arrays.asList(
                        Presentation.createForWidthAndHeight(StoryVideoSpec.WIDTH,StoryVideoSpec.HEIGHT,
                                Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                        FrameDropEffect.createDefaultFrameDropEffect(30)))).build();
                DefaultEncoderFactory encoders=new DefaultEncoderFactory.Builder(app).setEnableFallback(false)
                        .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder().setBitrate(3_000_000)
                                .setiFrameIntervalSeconds(1f).build()).build();
                transformer=new Transformer.Builder(app).setPortraitEncodingEnabled(true)
                        .setVideoMimeType(MimeTypes.VIDEO_H265).setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setMuxerFactory(new StreamableMuxer()).setEncoderFactory(encoders)
                        .addListener(new Transformer.Listener(){
                            @Override public void onCompleted(Composition c,ExportResult r){finish(true);}
                            @Override public void onError(Composition c,ExportResult r,ExportException error){finish(false);}
                            @Override public void onFallbackApplied(Composition c,TransformationRequest requested,
                                                                     TransformationRequest fallback){
                                if(active && !MimeTypes.VIDEO_H265.equals(fallback.videoMimeType)){
                                    cancel();listener.done(false);
                                }
                            }
                        }).build();
                transformer.start(edited,output.getAbsolutePath());
                main.post(poll);
            } catch(RuntimeException | LinkageError error){
                if(transformer!=null){try{transformer.cancel();}catch(RuntimeException ignored){} transformer=null;}
                main.post(()->finish(false));
            }
        }
        private void finish(boolean success){
            if(!active)return;
            active=false;main.removeCallbacks(poll);transformer=null;
            listener.done(success && output.length()>0 && output.length()<=StoryVideoSpec.MAX_BYTES);
        }
        @Override public void cancel(){
            if(!active)return;
            active=false;main.removeCallbacks(poll);
            if(transformer!=null){try{transformer.cancel();}catch(RuntimeException ignored){} transformer=null;}
        }
    }

    // Run off the main thread. The exporter can ignore encoder settings, so
    // inspect the finished container, video track and actual sync samples.
    static Info inspect(File file) throws IOException {
        if(file.length()<=0 || file.length()>StoryVideoSpec.MAX_BYTES || !StoryVideoSpec.isStreamableMp4(file))
            throw new IOException("MP4 is not streamable");
        MediaExtractor extractor=new MediaExtractor();
        MediaMetadataRetriever thumbnail=new MediaMetadataRetriever();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            int video=-1;boolean audio=false;long duration=0;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat format=extractor.getTrackFormat(i);
                String mime=format.getString(MediaFormat.KEY_MIME);
                if(mime!=null && mime.startsWith("video/")){
                    if(video!=-1)throw new IOException("Multiple video tracks");
                    duration=format.getLong(MediaFormat.KEY_DURATION);
                    int rotation=format.containsKey(MediaFormat.KEY_ROTATION)?format.getInteger(MediaFormat.KEY_ROTATION):0;
                    if(!StoryVideoSpec.validTrack(mime,format.getInteger(MediaFormat.KEY_WIDTH),
                            format.getInteger(MediaFormat.KEY_HEIGHT),rotation,duration))throw new IOException("Invalid video track");
                    video=i;
                }else if(mime!=null && mime.startsWith("audio/"))audio=true;
            }
            if(video<0)throw new IOException("No video track");
            extractor.selectTrack(video);
            StoryVideoSpec.SyncFrames frames=new StoryVideoSpec.SyncFrames();
            int samples=0;
            while(extractor.getSampleTime()>=0 && samples++<20_000){
                if((extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC)!=0)frames.add(extractor.getSampleTime());
                if(!extractor.advance())break;
            }
            if(samples>=20_000 || !frames.covers(duration))throw new IOException("Invalid key frames");
            thumbnail.setDataSource(file.getAbsolutePath());
            Bitmap preview=android.os.Build.VERSION.SDK_INT>=27
                    ?thumbnail.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,270,480)
                    :thumbnail.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if(preview==null)throw new IOException("No video preview");
            return new Info(duration/1_000_000.0,!audio,preview);
        }catch(RuntimeException e){throw new IOException("Invalid video",e);}
        finally {extractor.release();thumbnail.release();}
    }
}
