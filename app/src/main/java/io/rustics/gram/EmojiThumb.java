package io.rustics.gram;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small process cache. All state except bitmap decoding is confined to the main thread. */
final class EmojiThumb {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private static final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(2*1024*1024){
        protected int sizeOf(String key,Bitmap bitmap){return bitmap.getByteCount();}
    };
    private static final LinkedHashMap<String,Request> requests=new LinkedHashMap<>();
    private static final LruCache<String,Long> missing=new LruCache<>(128);
    private static final long RETRY_MS=30000;
    private static long serial;
    private static int active, epoch=-1;
    private static Native client;
    private static final class Request {
        final String id; final long token; final int epoch;
        boolean started, decoding;
        final ArrayList<WeakReference<TextView>> views=new ArrayList<>();
        Request(String id,long token,int epoch){this.id=id;this.token=token;this.epoch=epoch;}
        boolean visible(){
            boolean any=false;
            for(Iterator<WeakReference<TextView>> it=views.iterator();it.hasNext();){
                TextView v=it.next().get();
                if(v==null || !v.isAttachedToWindow() || !v.isShown() || !RichText.hasEmoji(v,id))it.remove(); else any=true;
            }
            return any;
        }
    }
    static void reset(){
        epoch=-1; client=null; active=0; requests.clear(); cache.evictAll(); missing.evictAll(); serial++;
    }
    static Bitmap get(TextView view,String id){
        Native n=Native.get(view.getContext());
        if(epoch!=n.epoch() || client!=n){reset();epoch=n.epoch();client=n;}
        Bitmap bitmap=cache.get(id);
        if(bitmap!=null || !view.isAttachedToWindow() || !view.isShown())return bitmap;
        Long retryAt=missing.get(id);
        if(retryAt!=null){
            if(android.os.SystemClock.uptimeMillis()<retryAt)return null;
            missing.remove(id);
        }
        Request request=requests.get(id);
        if(request==null){
            if(requests.size()>=64)return null;
            request=new Request(id,++serial,epoch);requests.put(id,request);
        }
        boolean found=false;
        for(WeakReference<TextView> ref:request.views)if(ref.get()==view){found=true;break;}
        if(!found)request.views.add(new WeakReference<>(view));
        pump();
        return null;
    }
    private static void pump(){
        if(client==null)return;
        Iterator<Request> it=requests.values().iterator();
        while(it.hasNext() && active<2){
            Request r=it.next();
            if(r.started)continue;
            if(!r.visible()){it.remove();continue;}
            r.started=true;active++;
            client.submit(Native.obj("cmd","emojiThumb","emoji",r.id,"token",r.token));
            main.postDelayed(()->{
                if(!r.decoding)finish(r,null);
            },30000);
        }
    }
    static void deliver(JSONObject event){
        String id=event.optString("emoji"), path=event.optString("path");
        String format=event.optString("format");
        Request r=requests.get(id);
        if(r==null || !r.started || r.decoding || r.token!=event.optLong("token") || r.epoch!=epoch)return;
        if(path.isEmpty()){finish(r,null);return;}
        r.decoding=true;
        decoder.execute(()->{
            Bitmap result=decode(path,format);
            main.post(()->finish(r,result));
        });
    }
    // Call on a background thread: file I/O and media decoding can be expensive.
    static Bitmap decode(String path,String format){
        return decode(path,format,131072,128);
    }

    static Bitmap decode(String path,String format,int byteLimit,int edge){
        try {
            File file=new File(path);
            if(!file.isFile() || file.length()<=0 || file.length()>byteLimit)return null;
            if("stickerFormatTgs".equals(format))return decodeTgs(file,edge);
            if("stickerFormatWebm".equals(format))return decodeVideo(path,edge);
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(path,bounds);
            if(bounds.outWidth<=0 || bounds.outHeight<=0 || bounds.outWidth>4096 || bounds.outHeight>4096)return null;
            BitmapFactory.Options opts=new BitmapFactory.Options();
            opts.inSampleSize=1;
            while(bounds.outWidth/opts.inSampleSize>edge || bounds.outHeight/opts.inSampleSize>edge)opts.inSampleSize*=2;
            return BitmapFactory.decodeFile(path,opts);
        } catch(Exception ignored) { return null; }
    }
    private static Bitmap decodeTgs(File file,int edge) throws java.io.IOException {
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        try(java.io.InputStream in=new java.util.zip.GZIPInputStream(new java.io.FileInputStream(file))){
            byte[] buf=new byte[4096]; int n;
            while((n=in.read(buf))!=-1){
                if(data.size()+n>512*1024)return null;
                data.write(buf,0,n);
            }
        }
        com.airbnb.lottie.LottieComposition composition=com.airbnb.lottie.LottieCompositionFactory
                .fromJsonStringSync(new String(data.toByteArray(),java.nio.charset.StandardCharsets.UTF_8),null).getValue();
        if(composition==null || composition.getBounds().width()<=0 || composition.getBounds().height()<=0 ||
                composition.getBounds().width()>4096 || composition.getBounds().height()>4096)return null;
        com.airbnb.lottie.LottieDrawable drawable=new com.airbnb.lottie.LottieDrawable();
        drawable.setComposition(composition);drawable.setBounds(0,0,edge,edge);
        Bitmap result=Bitmap.createBitmap(edge,edge,Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas=new android.graphics.Canvas(result);
        int[] pixels=new int[edge*edge];
        for(float progress:new float[]{0f,0.2f,0.5f,0.8f}){
            result.eraseColor(android.graphics.Color.TRANSPARENT);
            drawable.setProgress(progress);
            drawable.draw(canvas);
            result.getPixels(pixels,0,edge,0,0,edge,edge);
            for(int pixel:pixels)if((pixel >>> 24)!=0)return result;
        }
        result.recycle();
        return null;
    }
    private static Bitmap decodeVideo(String path,int edge){
        if(android.os.Build.VERSION.SDK_INT<27)return null;
        android.media.MediaMetadataRetriever video=new android.media.MediaMetadataRetriever();
        try {
            video.setDataSource(path);
            int width=Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height=Integer.parseInt(video.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if(width<=0 || height<=0 || width>4096 || height>4096)return null;
            return video.getScaledFrameAtTime(0,android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,edge,edge);
        } finally { try {video.release();}catch(Exception ignored){} }
    }
    private static void finish(Request r,Bitmap bitmap){
        if(requests.get(r.id)!=r || r.epoch!=epoch)return;
        requests.remove(r.id);active--;
        if(r.visible()){
            if(bitmap==null){
                long retryAt=android.os.SystemClock.uptimeMillis()+RETRY_MS;
                missing.put(r.id,retryAt);
                main.postDelayed(()->{
                    if(r.epoch!=epoch || !Long.valueOf(retryAt).equals(missing.get(r.id)))return;
                    missing.remove(r.id);
                    for(WeakReference<TextView> ref:r.views){
                        TextView v=ref.get();
                        if(v!=null && v.isAttachedToWindow() && v.isShown() && RichText.hasEmoji(v,r.id))v.invalidate();
                    }
                },RETRY_MS);
            }else cache.put(r.id,bitmap);
        }
        for(WeakReference<TextView> ref:r.views){TextView v=ref.get();if(v!=null && v.isAttachedToWindow())v.invalidate();}
        pump();
    }
}
