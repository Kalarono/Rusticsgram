package io.rustics.gram;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;
import java.io.File;
import java.util.Collections;

/** Run on the main looper. The caller owns the output directory and cancellation. */
@UnstableApi
final class AttachmentQualityVideo {
    private AttachmentQualityVideo(){}

    static Transformer start(Context context,Uri source,File file,AttachmentQualityMedia.Info info,
            AttachmentQualitySpec.Profile p,Transformer.Listener listener){
        double scale=Math.min(1.0,(double)p.edge/Math.max(info.width,info.height));
        int w=Math.max(2,((int)Math.round(info.width*scale)/2)*2);
        int h=Math.max(2,((int)Math.round(info.height*scale)/2)*2);
        EditedMediaItem item=new EditedMediaItem.Builder(MediaItem.fromUri(source))
                .setEffects(new Effects(Collections.emptyList(),Collections.singletonList(
                        Presentation.createForWidthAndHeight(w,h,Presentation.LAYOUT_SCALE_TO_FIT))))
                .build();
        DefaultEncoderFactory encoders=new DefaultEncoderFactory.Builder(context)
                .setEnableFallback(false).setRequestedVideoEncoderSettings(
                        new VideoEncoderSettings.Builder().setBitrate(p.bitrate).build()).build();
        Transformer transformer=new Transformer.Builder(context).setUsePlatformDiagnostics(false)
                .setPortraitEncodingEnabled(true).setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC).setEncoderFactory(encoders)
                .addListener(listener).build();
        try{
            transformer.start(item,file.getAbsolutePath());
            return transformer;
        }catch(RuntimeException | LinkageError failure){
            try{transformer.cancel();}catch(RuntimeException ignored){}
            throw failure;
        }
    }
}
