package io.rustics.gram;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Thumbnail work is limited to attached rows and a small shared bitmap cache. */
final class StickerThumb {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final ExecutorService decoder=Executors.newSingleThreadExecutor();
    private static final LruCache<Long,Bitmap> cache=new LruCache<Long,Bitmap>(4*1024*1024){
        @Override protected int sizeOf(Long key,Bitmap value){return value.getByteCount();}
    };
    private static final LruCache<Long,Long> retryAfter=new LruCache<>(64);
    private static final LinkedHashMap<Long,Request> pending=new LinkedHashMap<>();
    private static long serial;
    private static int epoch=-1;

    private static final class Request {
        final long token,file;
        final int epoch;
        boolean decoding;
        final WeakHashMap<Preview,Boolean> views=new WeakHashMap<>();
        Request(long token,long file,int epoch){this.token=token;this.file=file;this.epoch=epoch;}
    }

    static final class Preview extends FrameLayout {
        private final ImageView image;
        private final TextView fallback;
        private long chat,message,file;
        private int boundEpoch=-1;
        private final Runnable load=this::load;

        Preview(Ui ui){
            super(ui.ctx);
            fallback=ui.text("",42,ui.muted,false);
            fallback.setGravity(Gravity.CENTER);
            fallback.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(fallback,Ui.FILL,Ui.FILL);
            image=new ImageView(ui.ctx);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image,Ui.FILL,Ui.FILL);
        }

        void bind(long chat,long message,long file,String emoji,String description){
            Native client=Native.get(getContext());
            if(epoch!=client.epoch()){reset();epoch=client.epoch();}
            if(this.chat!=chat || this.message!=message || this.file!=file || boundEpoch!=epoch){
                removeCallbacks(load);
                this.chat=chat;
                this.message=message;
                this.file=file;
                boundEpoch=epoch;
                show(cache.get(file));
            }
            if(file==0)return;
            fallback.setText(emoji.isEmpty()?"Стикер":emoji);
            fallback.setTextSize(emoji.isEmpty()?15:42);
            setContentDescription(description);
            schedule();
        }

        void clear(){
            removeCallbacks(load);
            file=0;
            image.setImageDrawable(null);
            setContentDescription(null);
        }

        private void show(Bitmap value){
            image.setImageBitmap(value);
            fallback.setVisibility(value==null?VISIBLE:GONE);
        }

        private void schedule(){
            removeCallbacks(load);
            if(file!=0 && isAttachedToWindow())post(load);
        }

        private void load(){
            if(file==0 || boundEpoch!=epoch || !isAttachedToWindow() || !isShown())return;
            Bitmap value=cache.get(file);
            if(value!=null){show(value);return;}
            Long retry=retryAfter.get(file);
            if(retry!=null && retry>SystemClock.uptimeMillis())return;
            for(Request request:pending.values()){
                if(request.file==file){
                    request.views.put(this,Boolean.TRUE);
                    return;
                }
            }
            if(pending.size()>=4){postDelayed(load,350);return;}
            Request request=new Request(++serial,file,epoch);
            request.views.put(this,Boolean.TRUE);
            pending.put(request.token,request);
            Native.get(getContext()).submit(Native.obj("cmd","stickerThumb","chat",chat,
                    "id",message,"file",file,"token",request.token));
            main.postDelayed(()->finish(request,null),30000);
        }

        @Override protected void onAttachedToWindow(){super.onAttachedToWindow();schedule();}
        @Override protected void onDetachedFromWindow(){removeCallbacks(load);super.onDetachedFromWindow();}
    }

    static void reset(){
        epoch=-1;
        pending.clear();
        cache.evictAll();
        retryAfter.evictAll();
    }

    static void deliver(JSONObject event){
        Request request=pending.get(event.optLong("token"));
        if(request==null || request.epoch!=epoch || request.decoding)return;
        String path=event.optString("path"), format=event.optString("format");
        if(path.isEmpty()){finish(request,null);return;}
        request.decoding=true;
        decoder.execute(()->{
            Bitmap bitmap=EmojiThumb.decode(path,format,262144,192);
            main.post(()->finish(request,bitmap));
        });
    }

    private static void finish(Request request,Bitmap bitmap){
        if(pending.remove(request.token)!=request || request.epoch!=epoch)return;
        if(bitmap!=null)cache.put(request.file,bitmap);
        else retryAfter.put(request.file,SystemClock.uptimeMillis()+15000);
        for(Preview view:request.views.keySet()){
            if(view.isAttachedToWindow() && view.file==request.file && view.boundEpoch==epoch)view.show(bitmap);
        }
    }
}
