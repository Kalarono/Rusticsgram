package io.rustics.gram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.net.Uri;
import androidx.media3.common.Effect;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.FrameDropEffect;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;
import java.io.File;
import java.util.Arrays;
import java.util.Collections;

/** Hardware decode/encode with a centered crop and a baked-in opaque border. */
@UnstableApi
final class VideoNoteEncoder {
    static final int SIDE=384;
    static final int MAX_SECONDS=60;
    static final long MAX_BYTES=12L*1024*1024;

    interface Callback { void done(boolean ok); }

    static Runnable encode(Context context,File input,File output,Callback callback){
        Context app=context.getApplicationContext();
        Transformer transformer;
        try{
            MediaItem item=new MediaItem.Builder().setUri(Uri.fromFile(input))
                    .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                            .setEndPositionMs(MAX_SECONDS*1000L).build()).build();
            Effect crop=Presentation.createForWidthAndHeight(SIDE,SIDE,Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP);
            Effect frameRate=FrameDropEffect.createDefaultFrameDropEffect(30);
            Effect mask=new OverlayEffect(Collections.singletonList(BitmapOverlay.createStaticBitmapOverlay(circleMask())));
            EditedMediaItem edited=new EditedMediaItem.Builder(item)
                    .setEffects(new Effects(Collections.emptyList(),Arrays.asList(crop,frameRate,mask))).build();
            DefaultEncoderFactory encoders=new DefaultEncoderFactory.Builder(app).setEnableFallback(false)
                    .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder().setBitrate(850_000).build()).build();
            transformer=new Transformer.Builder(app).setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setVideoMimeType(MimeTypes.VIDEO_H264).setEncoderFactory(encoders)
                    .addListener(new Transformer.Listener(){
                        @Override public void onCompleted(Composition c,ExportResult r){
                            callback.done(r.width==SIDE && r.height==SIDE && output.length()>0 && output.length()<=MAX_BYTES);
                        }
                        @Override public void onError(Composition c,ExportResult r,ExportException error){
                            callback.done(false);
                        }
                    }).build();
            transformer.start(edited,output.getAbsolutePath());
        }catch(RuntimeException | LinkageError error){
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->callback.done(false));
            return ()->{};
        }
        return transformer::cancel;
    }

    private static Bitmap circleMask(){
        Bitmap mask=Bitmap.createBitmap(SIDE,SIDE,Bitmap.Config.ARGB_8888);
        mask.eraseColor(Color.BLACK);
        Paint clear=new Paint();
        clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        new Canvas(mask).drawCircle(SIDE/2f,SIDE/2f,SIDE/2f-2,clear);
        return mask;
    }
}
