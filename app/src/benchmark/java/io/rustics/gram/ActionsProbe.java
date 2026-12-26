package io.rustics.gram;

import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Log;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

import static io.rustics.gram.Native.obj;

/** Synthetic history and a private two-photo picker for physical-device checks. */
final class ActionsProbe {
    private static final String TAG="RusticsBench";

    static void run(BenchmarkActivity host){
        long now=System.currentTimeMillis()/1000;
        JSONObject position=obj("order",1,"is_pinned",true,"list",obj("@type","chatListMain"));
        JSONObject chat=obj("id",905,"title","Тестовый чат","date",now,"text","Проверка действий",
                "write",true,"photo",true,"video",true,"poll",true,
                "positions",new JSONArray().put(position));
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","chats","items",new JSONArray().put(chat),"query","","folder",0));
        if(!ChatPins.canApply(obj("folder",0,"query",""),chat,0,true)){
            Log.e(TAG,"actionsProbe FAIL pin state");
            return;
        }
        JSONArray rows=new JSONArray()
                .put(obj("id",1001,"date",now-80,"text","Первое сообщение","pinned",true))
                .put(obj("id",1002,"date",now-70,"text","Второе сообщение"))
                .put(obj("id",1003,"date",now-60,"text","Опрос про выходные",
                    "poll",obj("key","weekend","question","Куда пойдём?",
                        "anonymous",true,"revote",true,"order",new JSONArray().put(0).put(1),
                        "options",new JSONArray().put(obj("text","В парк")).put(obj("text","В кино")))))
                .put(obj("id",1004,"date",now-50,"text","Тестовая карточка","cardExport",true,
                    "card",obj("kind","contact","firstName","Тест","lastName","Контакт","phone","+1 202 555 0147")))
                .put(obj("id",1005,"date",now-40,"text","Тестовая точка","cardExport",true,
                    "card",obj("kind","location","latitude",37.4219983,"longitude",-122.084)));
        host.main.postDelayed(()->{
            if(host.isFinishing() || host.isDestroyed())return;
            host.onEvent(obj("event","history","chat",chat,"items",rows,"generation",1));
            Log.i(TAG,"actionsProbe READY");
        },1000);
    }

    static void pickAlbum(BenchmarkActivity host,int request){
        Media.DECODER.execute(()->{
            Intent photos=new Intent();
            try{
                ClipData clip=ClipData.newRawUri("album",photo(host,"sea",0xff168587));
                clip.addItem(new ClipData.Item(photo(host,"sun",0xffed9334)));
                photos.setClipData(clip);
            }catch(IOException | RuntimeException error){
                Log.e(TAG,"actionsProbe FAIL picker",error);
            }
            host.main.post(()->{
                if(!host.isFinishing() && !host.isDestroyed())
                    host.onActivityResult(request,photos.getClipData()==null?host.RESULT_CANCELED:host.RESULT_OK,photos);
            });
        });
    }

    private static Uri photo(BenchmarkActivity host,String name,int color) throws IOException {
        File dir=new File(host.getCacheDir(),"album-fixtures");
        if(!dir.isDirectory() && !dir.mkdirs())throw new IOException("fixture directory");
        File file=new File(dir,name+".jpg");
        Bitmap bitmap=Bitmap.createBitmap(320,240,Bitmap.Config.ARGB_8888);
        try(FileOutputStream output=new FileOutputStream(file)){
            bitmap.eraseColor(color);
            if(!bitmap.compress(Bitmap.CompressFormat.JPEG,90,output))throw new IOException("JPEG");
        }finally{bitmap.recycle();}
        return FileProvider.getUriForFile(host,host.getPackageName()+".fixtures",file);
    }
}
