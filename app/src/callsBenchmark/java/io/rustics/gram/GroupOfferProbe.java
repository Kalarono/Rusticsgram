package io.rustics.gram;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;
import org.json.JSONObject;

/** Calls benchmark only. No account, peer, credentials, capture, or INTERNET permission. */
public final class GroupOfferProbe extends Activity {
    private static final String TAG="RusticsGroup";

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        boolean network=granted(Manifest.permission.INTERNET);
        boolean mic=granted(Manifest.permission.RECORD_AUDIO);
        boolean camera=granted(Manifest.permission.CAMERA);
        if(network || mic || camera){
            Log.e(TAG,"Unexpected permissions");
            return;
        }
        new Thread(()->{
            try{
                boolean ok=prepare();
                Log.i(TAG,"offer="+ok+" internet="+network+" micPermission="+mic+" cameraPermission="+camera);
            }catch(Throwable failure){
                // Native messages and ICE credentials must stay out of public CI logs.
                Log.e(TAG,"Offer failed in "+failure.getClass().getSimpleName());
            }
        },"bench-group").start();
    }

    private boolean granted(String permission){
        return checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    private boolean prepare()throws Exception{
        GroupRtc rtc=new GroupRtc();
        try{
            String payload=rtc.create(getApplicationContext(),-1000000000042L,new GroupMedia.Events(){
                public void state(boolean presentation,GroupMedia.Link link){}
                public void frame(byte[] data,int w,int h,int rotation,boolean screen,long ssrc){}
                public void clock(){}
                public void segment(long id,int part,long time,int scale,int channel,String quality){}
                public void participants(){}
            });
            JSONObject offer=new JSONObject(payload);
            long source=offer.getLong("ssrc");
            return source!=0 && source>=Integer.MIN_VALUE && source<=0xffffffffL
                    && !offer.getString("ufrag").isEmpty() && !offer.getString("pwd").isEmpty()
                    && offer.getJSONArray("fingerprints").length()>0
                    && offer.getJSONArray("ssrc-groups").length()>0;
        }finally{
            rtc.stop();
        }
    }
}
