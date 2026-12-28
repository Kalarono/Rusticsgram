package io.rustics.gram;

import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.util.Base64;
import android.util.LruCache;
import android.view.Gravity;
import android.widget.TextView;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.HashSet;
import java.util.HashMap;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;

@android.annotation.SuppressLint("AppCompatCustomView") // AppTheme uses the platform Material theme.
final class Portrait extends TextView {
    private static final Handler main=new Handler(Looper.getMainLooper());
    private static final WeakHashMap<Portrait,Boolean> views=new WeakHashMap<>();
    private static final HashSet<String> pending=new HashSet<>();
    private static final HashMap<String,Long> failed=new HashMap<>();
    private static boolean moving;
    private static volatile long epoch;
    private static final int[][] PAIRS={
        {0xff36b5a1,0xff00726e},{0xfff49a67,0xffce514c},{0xff65aafa,0xff2961bc},
        {0xffbc92f8,0xff7048bd},{0xffee8eab,0xffc44272},{0xff7abc67,0xff31806a},
        {0xff7188ec,0xff4b50b0},{0xffe6ae50,0xffbf642b}};
    private static final LruCache<String,Bitmap> images=new LruCache<String,Bitmap>(1536*1024){
        protected int sizeOf(String key,Bitmap image){return image.getByteCount()+2*key.length();}
    };
    private final GradientDrawable bg=new GradientDrawable();
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final Rect rect=new Rect();
    private volatile String key="";
    private long boundEpoch;
    private long chatId,fileId;
    private boolean retried;
    private final MainActivity host;
    private final Runnable request=this::request;
    private Bitmap bitmap;
    private final boolean photo;
    private final float initialTextSize;
    Portrait(Ui ui,boolean photo){
        super(ui.ctx);
        host=(MainActivity)ui.ctx;
        this.photo=photo;
        setGravity(Gravity.CENTER);
        setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        setTextSize(photo?14:18);
        initialTextSize=getTextSize();
        setTextColor(Color.WHITE);
        bg.setCornerRadius(ui.dp(photo?12:40));
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        setBackground(bg);
        setClipToOutline(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        if(!photo && length()>0 && MeasureSpec.getMode(widthSpec)==MeasureSpec.EXACTLY){
            // Fit only the decorative initials inside the circular mask. The full
            // name beside the avatar always uses the user's chosen font scale.
            int diameter=MeasureSpec.getSize(widthSpec);
            float width=getPaint().measureText(getText().toString());
            if(diameter>0 && width>0){
                float fit=Math.min(diameter*.54f,diameter*.76f*getTextSize()/width);
                float size=Math.min(initialTextSize,fit);
                if(Math.abs(size-getTextSize())>.5f)setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,size);
            }
        }
        super.onMeasure(widthSpec,heightSpec);
    }

    static String initials(String name){
        name=name.trim();
        if(name.isEmpty())return "·";
        int next=name.lastIndexOf(' ')+1;
        String letters=name.substring(0,name.offsetByCodePoints(0,1));
        if(next>0 && next<name.length())letters+=name.substring(next,name.offsetByCodePoints(next,1));
        return letters.toUpperCase(Locale.ROOT);
    }
    void bind(JSONObject model){
        if(photo){
            JSONObject media=model.optJSONObject("media");
            bg.setCornerRadius(media!=null && "videoNote".equals(media.optString("kind")) ? 10000 : getResources().getDisplayMetrics().density*12);
        }
        long id=model.optLong("id");
        bg.setColors(PAIRS[(int)((id^(id>>>32))&7)]);
        setText(photo?"":initials(model.optString("title")));
        String data=model.optString(photo?"thumb":"avatar","");
        if(!photo){
            chatId=id; fileId=model.optLong("avatarFile");
            views.put(this,Boolean.TRUE);
            String wanted="file:"+epoch+":"+id+":"+fileId;
            if(fileId>0){
                if(!wanted.equals(key)){key=wanted;retried=false;bitmap=images.get(wanted);invalidate();}
                removeCallbacks(request);postDelayed(request,250);
                return;
            }
        }
        if(data.equals(key) && boundEpoch==epoch)return;
        long generation=epoch;
        boundEpoch=generation;
        key=data;
        bitmap=data.isEmpty()?null:images.get(data);
        invalidate();
        if(data.isEmpty() || data.length()>16384 || bitmap!=null)return;
        Media.DECODER.execute(()->{
            if(generation!=epoch || !key.equals(data))return;
            Bitmap result=images.get(data);
            if(result==null)try{
                byte[] raw=Base64.decode(data,Base64.DEFAULT);
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(raw,0,raw.length,opts);
                if(opts.outWidth<1 || opts.outHeight<1 || opts.outWidth>160 || opts.outHeight>160)return;
                result=BitmapFactory.decodeByteArray(raw,0,raw.length);
            }catch(RuntimeException invalid){return;}
            Bitmap loaded=result;
            if(loaded==null)return;
            // Commit on the same thread as reset(). A late decoder must not refill
            // the previous account's cache or keep callbacks on a detached row.
            main.post(()->{
                if(generation!=epoch || !key.equals(data))return;
                images.put(data,loaded);
                bitmap=loaded;
                invalidate();
            });
        });
    }
    void clearThumbnail(){
        if(!photo || key.isEmpty())return;
        key="";
        bitmap=null;
        invalidate();
    }
    private void request(){
        if(photo || fileId<=0 || bitmap!=null || !isAttachedToWindow() || moving)return;
        String wanted=key;
        Long retry=failed.get(wanted);
        if(pending.contains(wanted))return;
        if(retry!=null){
            long delay=retry-android.os.SystemClock.elapsedRealtime();
            if(delay>0){
                if(!retried)postDelayed(request,delay);
                return;
            }
            retried=true;
        }
        Bitmap cached=images.get(wanted);
        if(cached!=null){bitmap=cached;invalidate();return;}
        if(pending.size()>=4)return;
        pending.add(wanted);
        host.cmd("avatar","id",chatId,"file",fileId,"token",epoch);
        main.postDelayed(()->{if(pending.remove(wanted)){retryLater(wanted);wake();}},15000);
    }
    private static void retryLater(String wanted){
        if(failed.size()>=128)failed.clear();
        failed.put(wanted,android.os.SystemClock.elapsedRealtime()+30000);
    }
    private static void wake(){for(Portrait p:views.keySet())if(p!=null){p.removeCallbacks(p.request);p.postDelayed(p.request,100);}}
    static void scrolling(boolean active){moving=active;if(!active)wake();}
    static void connected(){
        // One timed retry per binding. After a longer outage, retry when TDLib reconnects
        // instead of polling permanently missing photos on a stationary screen.
        if(failed.isEmpty())return;
        failed.clear();
        for(Portrait p:views.keySet())if(p!=null)p.retried=false;
        if(!moving)wake();
    }
    static void budget(boolean small){images.resize((small?512:1536)*1024);}

    static void reset(){epoch++;pending.clear();failed.clear();images.evictAll();views.clear();moving=false;}
    static void deliver(JSONObject event){
        if(event.optLong("token",-1)!=epoch)return;
        long id=event.optLong("id"),file=event.optLong("file");
        String wanted="file:"+epoch+":"+id+":"+file;
        if(!pending.contains(wanted))return;
        String path=event.optString("path","");
        if(path.isEmpty()){pending.remove(wanted);retryLater(wanted);wake();return;}
        Media.DECODER.execute(()->{
            Bitmap result=null;
            try{
                BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;
                BitmapFactory.decodeFile(path,opts);
                if(opts.outWidth>0 && opts.outHeight>0 && opts.outWidth<=2048 && opts.outHeight<=2048){
                    opts.inJustDecodeBounds=false;opts.inSampleSize=1;
                    while(opts.outWidth/opts.inSampleSize>256 || opts.outHeight/opts.inSampleSize>256)opts.inSampleSize*=2;
                    result=BitmapFactory.decodeFile(path,opts);
                }
            }catch(RuntimeException ignored){}
            Bitmap loaded=result;
            main.post(()->{pending.remove(wanted);if(loaded!=null && wanted.startsWith("file:"+epoch+":")){
                failed.remove(wanted);
                images.put(wanted,loaded);
                for(Portrait p:views.keySet())if(p!=null && p.key.equals(wanted)){p.bitmap=loaded;p.invalidate();}
            }else if(wanted.startsWith("file:"+epoch+":")){retryLater(wanted);}wake();});
        });
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(!photo){views.put(this,Boolean.TRUE);postDelayed(request,250);}}
    @Override protected void onDetachedFromWindow(){removeCallbacks(request);views.remove(this);super.onDetachedFromWindow();}
    @Override protected void onDraw(Canvas canvas){
        if(bitmap==null){super.onDraw(canvas);return;}
        float k=Math.max(getWidth()/(float)bitmap.getWidth(),getHeight()/(float)bitmap.getHeight());
        int w=Math.round(bitmap.getWidth()*k),h=Math.round(bitmap.getHeight()*k);
        rect.set((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
        canvas.drawBitmap(bitmap,null,rect,paint);
    }
}
