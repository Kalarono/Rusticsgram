package io.rustics.gram;

import android.graphics.Bitmap;
import android.media.MediaCodecInfo;
import android.media.MediaMetadataRetriever;
import android.media.MediaCodecList;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import androidx.core.content.FileProvider;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Disposable emulator fixtures only. No account, picker, network or camera. */
final class StoryProbe {
    private static final String TAG="RusticsStory";
    private final BenchmarkActivity host;
    private long token;
    private boolean closed;

    StoryProbe(BenchmarkActivity host){
        this.host=host;
    }

    void command(String action,JSONObject request){
        if(!"secretMedia".equals(action))return;
        if("prepare".equals(request.optString("action")))token=request.optLong("token");
        if("close".equals(request.optString("action")))closed=true;
    }

    void run(){
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",90,"secret",4,"title","Проверка","write",true);
        host.onEvent(obj("event","history","generation",6,"chat",chat,
                "secretState","secretChatStateReady","items",new JSONArray().put(
                obj("id",23,"ephemeral",true,"text","Фото","secretMedia","photo"))));
    }

    void room(Conversation room){
        if(room.id!=90 || token!=0)return;
        host.main.postDelayed(()->{
            try{hold(room);}catch(Exception e){Log.e(TAG,"FAIL secure frame",e);}
        },250);
    }

    private static boolean imageVisible(View v){
        if(v instanceof ImageView && v.isShown() && ((ImageView)v).getDrawable()!=null)return true;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++)if(imageVisible(group.getChildAt(i)))return true;
        }
        return false;
    }

    private void hold(Conversation room) throws IOException {
        File dir=new File(host.getNoBackupFilesDir(),"account-"+host.client.slot()+"/db/secret");
        if(!dir.isDirectory() && !dir.mkdirs())throw new IOException();
        File file=new File(dir,"offline-frame.png");
        Bitmap bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(0xff208090);
        try(FileOutputStream output=new FileOutputStream(file)){bitmap.compress(Bitmap.CompressFormat.PNG,100,output);}
        bitmap.recycle();
        SecretMedia dialog=new SecretMedia(host,room,23);
        dialog.open();
        int secure=WindowManager.LayoutParams.FLAG_SECURE;
        if(token==0 || (dialog.getWindow().getAttributes().flags&secure)==0
                || (host.getWindow().getAttributes().flags&secure)==0)throw new IOException();
        View root=dialog.getWindow().getDecorView();
        dialog.event(obj("event","secretMedia","state","ready","chat",90,"generation",6,"id",23,"token",token));
        View hold=root.findViewWithTag("secret-hold");
        hold.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
        long start=SystemClock.elapsedRealtime();
        dialog.event(obj("event","secretMedia","state","show","chat",90,"generation",6,"id",23,
                "token",token,"kind","photo","path",file.getPath(),"remainingMs",3000));
        host.main.postDelayed(new Runnable(){
            boolean seen;
            @Override public void run(){
                seen|=imageVisible(root);
                long elapsed=SystemClock.elapsedRealtime()-start;
                if(dialog.isShowing() && elapsed<4000){host.main.postDelayed(this,80);return;}
                if(!closed || !seen || elapsed<2900 || dialog.isShowing()){
                    Log.e(TAG,"FAIL secure frame seen="+seen+" elapsed="+elapsed+" closed="+closed);
                    return;
                }
                Log.i(TAG,"secure=true decoded=true expired=true");
                Media.DECODER.execute(StoryProbe.this::fixtures);
            }
        },80);
    }

    private File clip(String name) throws IOException {
        File dir=new File(host.getCacheDir(),"album-fixtures");
        if(!dir.isDirectory() && !dir.mkdirs())throw new IOException("input");
        File input=new File(dir,name);
        try(InputStream source=host.getAssets().open("story-probe/"+name);
            FileOutputStream sink=new FileOutputStream(input)){
            byte[] buffer=new byte[16384];
            for(int n;(n=source.read(buffer))>0;){
                if(input.length()+n>2097152)throw new IOException("unexpected input");
                sink.write(buffer,0,n);
            }
        }
        return input;
    }

    private void fixtures(){
        try{
            StoryVideoEncoder.Info info=StoryVideoEncoder.DEFAULT.inspect(clip("reference.mp4"));
            if(!info.animation || Math.abs(info.duration-2.4)>0.1)throw new IOException("reference");
            info.preview.recycle();
            Log.i(TAG,"reference=true noAudio=true");
            File input=clip("landscape.mp4");
            Uri uri=FileProvider.getUriForFile(host,host.getPackageName()+".fixtures",input);
            boolean supported=hasEncoder();
            Uri matching=FileProvider.getUriForFile(host,host.getPackageName()+".fixtures",clip("with-audio.mp4"));
            AttachmentQualityMedia.Info source=AttachmentQualityMedia.inspect(host,uri);
            if(!source.video || !source.audio || source.width!=1280 || source.height!=720)throw new IOException("video");
            host.main.post(()->remux(matching,()->quality(uri,source,()->export(uri,supported))));
        }catch(Exception e){Log.e(TAG,"FAIL reference or input",e);}
    }

    private static boolean hasEncoder(){
        for(MediaCodecInfo codec:new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()){
            if(!codec.isEncoder())continue;
            for(String type:codec.getSupportedTypes())if("video/hevc".equalsIgnoreCase(type)){
                MediaCodecInfo.VideoCapabilities video=codec.getCapabilitiesForType(type).getVideoCapabilities();
                if(video!=null && video.areSizeAndRateSupported(720,1280,30))return true;
            }
        }
        return false;
    }

    private void remux(Uri uri,Runnable next){
        File output=new File(host.getCacheDir(),"story-probe-remux.mp4");
        StoryVideoEncoder.DEFAULT.start(host,uri,output,new StoryVideoEncoder.Listener(){
            @Override public void progress(int percent){}
            @Override public void diagnostic(String phase,Throwable failure){Log.i(TAG,phase,failure);}
            @Override public void done(boolean success){
                if(!success){Log.e(TAG,"FAIL remux on matching HEVC input");return;}
                Media.DECODER.execute(()->{
                    try{
                        StoryVideoEncoder.Info result=StoryVideoEncoder.DEFAULT.inspect(output);
                        if(result.animation || Math.abs(result.duration-2.4)>0.15)throw new IOException("remux");
                        result.preview.recycle();
                        MediaMetadataRetriever metadata=new MediaMetadataRetriever();
                        try{
                            metadata.setDataSource(output.getPath());
                            if(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)!=null)
                                throw new IOException("location");
                        }finally{metadata.release();}
                        Log.i(TAG,"remux=true audio=true location=false");
                        host.main.post(next);
                    }catch(Exception e){Log.e(TAG,"FAIL rejected remux",e);}
                });
            }
        });
    }

    @UnstableApi
    private void quality(Uri uri,AttachmentQualityMedia.Info source,Runnable next){
        File output;
        try{output=new File(UploadFile.newDirectory(host),"quality.mp4");}
        catch(IOException e){Log.e(TAG,"FAIL quality output",e);return;}
        try{
            AttachmentQualityVideo.start(host,uri,output,source,AttachmentQualitySpec.Profile.ECONOMY,
                    new Transformer.Listener(){
                        @Override public void onCompleted(Composition c,ExportResult r){
                            Media.DECODER.execute(()->{
                                try{
                                    UploadFile result=AttachmentQualityMedia.videoResult(output,source);
                                    if(result.width!=960 || result.height!=540 || result.duration!=3)
                                        throw new IOException("quality dimensions or duration");
                                    Log.i(TAG,"quality=true audio=true size=960x540 bytes="+output.length());
                                    host.main.post(next);
                                }catch(Exception e){Log.e(TAG,"FAIL quality validation",e);}
                                finally{UploadFile.discardDraft(host,output);}
                            });
                        }
                        @Override public void onError(Composition c,ExportResult r,ExportException e){
                            UploadFile.discardDraft(host,output);
                            Log.e(TAG,"FAIL quality export",e);
                        }
                    });
        }catch(RuntimeException e){
            UploadFile.discardDraft(host,output);
            Log.e(TAG,"FAIL quality start",e);
        }
    }

    private void export(Uri uri,boolean supported){
        File output=new File(host.getCacheDir(),"story-probe-output.mp4");
        StoryVideoEncoder.DEFAULT.start(host,uri,output,new StoryVideoEncoder.Listener(){
            @Override public void progress(int percent){}
            @Override public void diagnostic(String phase,Throwable failure){
                if(supported)Log.i(TAG,phase,failure);
            }
            @Override public void done(boolean success){
                if(!success){
                    if(supported)Log.e(TAG,"FAIL HEVC encoder advertised but export failed");
                    else Log.i(TAG,"DONE noEncoder=true export=false");
                    return;
                }
                Media.DECODER.execute(()->{
                    try{
                        StoryVideoEncoder.Info result=StoryVideoEncoder.DEFAULT.inspect(output);
                        if(result.animation || Math.abs(result.duration-2.4)>0.15)throw new IOException("output");
                        result.preview.recycle();
                        Log.i(TAG,"DONE export=true audio=true");
                    }catch(Exception e){Log.e(TAG,"FAIL rejected export",e);}
                });
            }
        });
    }
}
