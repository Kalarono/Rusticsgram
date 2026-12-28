package io.rustics.gram;

import android.content.ComponentCallbacks2;
import android.content.Context;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Disposable, offline process-death fixture. No TDLib send is executed. */
final class RoomRecoveryProbe {
    private static final String TAG="RusticsRecovery";
    private static final String PENDING="simulation · pending";
    private static final String QUEUED="simulation · queued";
    private static final String NEXT="> **simulation** · unsent";
    private final BenchmarkActivity host;
    private final boolean restart;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private RoomStore store;
    private int sends;
    private boolean trimming;

    RoomRecoveryProbe(BenchmarkActivity host,boolean restart){
        this.host=host;
        this.restart=restart;
    }

    void start(){
        JSONObject auth=obj("event","auth","stage","Ready");
        JSONObject me=obj("event","me","id",123,"name","Offline");
        worker.execute(()->{
            try{
                Vault vault=new Vault(host,host.getSharedPreferences("offline-benchmark",Context.MODE_PRIVATE));
                store=new RoomStore(host,vault,host.client.slot(),host.client.epoch());
                // Reset only the synthetic room fixture on a fresh run. The second
                // process must read the exact pending sends left by the first one.
                if(!restart)store.event(obj("event","auth","stage","WaitPhoneNumber"));
                store.event(auth);
                store.event(me);
                host.main.post(()->{
                    host.onEvent(auth);
                    host.onEvent(me);
                    host.onEvent(obj("event","connection","state","connectionStateWaitingForNetwork"));
                    open(restart?9:7);
                });
            }catch(Exception e){Log.e(TAG,"storage setup failed");}
        });
    }

    private void open(int topic){
        JSONObject history=obj("event","history","generation",topic,"topic",topic,
                "chat",obj("id",-77,"title","Offline","write",true),"items",new JSONArray());
        worker.execute(()->{
            store.event(history);
            host.main.post(()->host.onEvent(history));
        });
    }

    void command(String cmd,JSONObject c){
        if("text".equals(cmd)){
            sends++;
            boolean queued=sends==1;
            require(!restart && sends<=2 && (queued?QUEUED:PENDING).equals(c.optString("text")));
            worker.execute(()->{
                require(store.command(c.optJSONObject("local"))==null);
                if(queued){
                    // This copy must survive even after the composer has been cleared.
                    JSONObject ack=obj("event","sent","chat",-77,"token",c.optLong("token"),"ok",true,"pendingId",700);
                    JSONObject result=store.event(ack);
                    require(result!=null && result.isNull("uncertain") && !result.optBoolean("error"));
                    host.main.post(()->{
                        host.onEvent(ack);
                        host.onEvent(result);
                        require(((EditText)find(host.getWindow().getDecorView(),null)).length()==0);
                        open(8);
                    });
                }else host.main.post(()->open(9)); // No sendMessage response at all.
            });
        }else if("roomData".equals(cmd)){
            boolean duringTrim=trimming;
            worker.execute(()->{
                JSONObject result=store.command(c);
                if("read".equals(c.optString("action"))){
                    require(result!=null && !result.optBoolean("error"));
                    host.main.post(()->afterRead(result));
                }else if(duringTrim && "save".equals(c.optString("action"))){
                    require(result!=null && !result.optBoolean("error") && !restart && c.optInt("topic")==9
                            && result.optLong("revision")>0 && result.optLong("revision")==c.optLong("revision"));
                    Log.i(TAG,"pending=true trimSaved=true");
                }
            });
        }
    }

    private void afterRead(JSONObject data){
        host.onEvent(data);
        View root=host.getWindow().getDecorView();
        EditText text=(EditText)find(root,null);
        require(text!=null);
        if(data.optInt("topic")==9){
            if(restart){
                require(NEXT.contentEquals(text.getText()));
                open(8);
            }else{
                text.setText(NEXT);
                trimming=true;
                host.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
                trimming=false;
            }
        }else if(!restart){
            text.setText(data.optInt("topic")==7?QUEUED:PENDING);
            View send=find(root,Texts.get(R.string.ui_send));
            require(send!=null && send.performClick());
        }else{
            boolean queued=data.optInt("topic")==7;
            JSONObject held=data.optJSONObject("uncertain");
            require(text.length()==0 && held!=null && (queued?QUEUED:PENDING).equals(held.optString("text")));
            View review=find(root,Texts.get(R.string.room_review));
            require(review!=null && review.isEnabled() && review.getVisibility()==View.VISIBLE);
            if(!queued){open(7);return;}
            require(held.optLong("pendingId")==700);
            host.onEvent(obj("event","connection","state","connectionStateReady"));
            host.main.postDelayed(()->{
                require(sends==0 && text.length()==0);
                Log.i(TAG,"draft=true review=true reconnected=true sends=0 queued=true");
            },700);
        }
    }

    private View find(View view,String label){
        if(label==null && view instanceof EditText)return view;
        if(label!=null && (android.text.TextUtils.equals(label,view.getContentDescription())
                || view instanceof TextView && label.contentEquals(((TextView)view).getText())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static void require(boolean valid){if(!valid)throw new AssertionError("Offline room fixture failed");}
    void close(){worker.shutdownNow();}
}
