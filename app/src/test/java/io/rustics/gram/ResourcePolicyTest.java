package io.rustics.gram;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ComponentCallbacks2;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class ResourcePolicyTest {
    public static class Host extends MainActivity {
        final ArrayList<JSONObject> policies=new ArrayList<>();
        @Override void connect(){onEvent(obj("event","auth","stage","Ready"));}
        @Override void cmd(String name,Object... fields){
            if(name.equals("resourcePolicy"))policies.add(obj(fields));
        }
    }

    private ActivityController<Host> screen;
    private Host host;
    private SharedPreferences prefs;
    private final Runnable observer=()->{};

    @Before public void setup(){
        prefs=AppSettings.preferences(RuntimeEnvironment.getApplication());
        clear();
        screen=Robolectric.buildActivity(Host.class).setup();
        host=screen.get();
        MotionSettings.watch(host,observer);
    }

    private void clear(){
        prefs.edit().remove("resources.mode").remove("resources.storiesOff")
                .remove("accessibility.reduceMotion").apply();
    }

    @After public void close(){
        clear();
        MotionSettings.unwatch(observer);
        screen.pause().stop().destroy();
    }

    private JSONObject last(){return host.policies.get(host.policies.size()-1);}
    private static View find(View view,String label){
        if(label.contentEquals(String.valueOf(view.getContentDescription())))return view;
        if(view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static View setting(String name){return find(dialog().getWindow().getDecorView(),name);}
    private void choose(int index){
        new AppSettings(host).show(true);
        View title=setting("Режим экономии");
        assertNotNull("Режим экономии",title);
        ((View)title.getParent()).performClick();
        Shadow.<ShadowAlertDialog>extract(dialog()).clickOnItem(index);
        ShadowLooper.idleMainLooper();
        dialog().dismiss();
    }

    private static int bytes(Class<?> owner,String field){
        LruCache<?,?> cache=ReflectionHelpers.getStaticField(owner,field);
        return cache.maxSize();
    }
    private static int budget(){
        return bytes(Portrait.class,"images")+bytes(EmojiThumb.class,"cache")
                +bytes(EmojiThumb.class,"frames")+bytes(StickerThumb.class,"images");
    }

    @Test @Config(sdk={23,34}) public void ultralightReducesImageMemoryAndCanBeReversed(){
        assertEquals(10752*1024,budget());
        assertFalse(MotionSettings.blocked());
        choose(2);
        assertEquals("ultra",prefs.getString("resources.mode",""));
        assertTrue(last().optBoolean("lightweight"));
        assertEquals(2304*1024,budget());
        assertTrue(MotionSettings.blocked());
        assertFalse(prefs.getBoolean("accessibility.reduceMotion",false));
        screen.recreate();
        host=screen.get();
        assertEquals(2304*1024,budget());
        assertTrue(MotionSettings.blocked());
        prefs.edit().putBoolean("accessibility.reduceMotion",true).apply();
        choose(0);
        assertEquals(10752*1024,budget());
        assertTrue(MotionSettings.blocked());
        assertFalse(last().optBoolean("lightweight"));
    }

    @Test public void actualCachedThumbnailsAreEvictedOnMemoryPressureWithoutChangingThePreference(){
        LruCache<String,Bitmap> portraits=ReflectionHelpers.getStaticField(Portrait.class,"images");
        LruCache<Long,Bitmap> stickers=ReflectionHelpers.getStaticField(StickerThumb.class,"images");
        LruCache<String,EmojiThumb.Image> emoji=ReflectionHelpers.getStaticField(EmojiThumb.class,"cache");
        try{
            portraits.evictAll();
            stickers.evictAll();
            emoji.evictAll();
            for(int i=100;i<164;i++){
                String key=String.valueOf(i);
                portraits.put(key,Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888));
                stickers.put((long)i,Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888));
                emoji.put(key,new EmojiThumb.Image(Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888),null,false));
            }
            int before=portraits.size()+stickers.size()+emoji.size();
            Shadow.<ShadowActivityManager>extract(host.getSystemService(ActivityManager.class)).setIsLowRamDevice(false);
            Shadow.<ShadowBatteryManager>extract(host.getSystemService(BatteryManager.class)).setIsCharging(true);
            choose(1);
            assertEquals(before,portraits.size()+stickers.size()+emoji.size());
            host.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            int after=portraits.size()+stickers.size()+emoji.size();
            System.out.println("Cached thumbnail bytes standard="+before+" reduced="+after);
            assertTrue(before>7*1024*1024 && after<=2*1024*1024);
            assertEquals("auto",prefs.getString("resources.mode",""));
            assertNotNull(portraits.get("163"));
            assertNotNull(stickers.get(163L));
            assertNotNull(emoji.get("163"));
            assertTrue(MotionSettings.blocked());
            screen.pause().stop().restart().start().resume();
            assertEquals(10752*1024,budget());
            assertFalse(MotionSettings.blocked());
        }finally{
            portraits.evictAll();
            stickers.evictAll();
            emoji.evictAll();
        }
    }

    @Test public void hidingStoriesIsIndependentAndChangesTheVisibleAction(){
        View root=host.getWindow().getDecorView();
        View stories=find(root,"Истории");
        assertNotNull(stories);
        assertEquals(View.VISIBLE,stories.getVisibility());
        new AppSettings(host).show(true);
        View toggle=setting("Скрыть истории");
        assertTrue(toggle instanceof Switch);
        toggle.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE,stories.getVisibility());
        assertTrue(last().optBoolean("storiesOff"));
        assertFalse(last().optBoolean("lightweight"));
        toggle.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE,stories.getVisibility());
        assertFalse(last().optBoolean("storiesOff"));
        dialog().dismiss();
    }

    private void power(boolean saving){
        Shadow.<ShadowPowerManager>extract(host.getSystemService(PowerManager.class)).setIsPowerSaveMode(saving);
        host.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
        ShadowLooper.idleMainLooper();
    }

    @Test public void automaticPolicyRespondsToMemoryPowerAndBatteryAndRespectsManualSettings(){
        ShadowActivityManager am=Shadow.extract(host.getSystemService(ActivityManager.class));
        ShadowBatteryManager battery=Shadow.extract(host.getSystemService(BatteryManager.class));
        ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
        info.availMem=512L*1024*1024;
        info.threshold=128L*1024*1024;
        am.setMemoryInfo(info);
        am.setIsLowRamDevice(false);
        battery.setIsCharging(false);
        battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY,85);
        choose(1);
        assertFalse(last().optBoolean("lightweight"));
        power(true);
        assertTrue(last().optBoolean("lightweight"));
        assertTrue(MotionSettings.blocked());
        power(false);
        assertFalse(last().optBoolean("lightweight"));
        battery.setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY,12);
        host.sendBroadcast(new Intent(Intent.ACTION_BATTERY_LOW));
        ShadowLooper.idleMainLooper();
        assertTrue(last().optBoolean("lightweight"));
        battery.setIsCharging(true);
        host.sendBroadcast(new Intent(Intent.ACTION_POWER_CONNECTED));
        ShadowLooper.idleMainLooper();
        assertFalse(last().optBoolean("lightweight"));
        info.availMem=info.threshold+1024;
        am.setMemoryInfo(info);
        screen.pause().stop().restart().start().resume();
        assertEquals(2304*1024,budget());
        info.availMem=512L*1024*1024;
        am.setMemoryInfo(info);
        am.setIsLowRamDevice(true);
        screen.pause().stop().restart().start().resume();
        assertEquals(2304*1024,budget());
        choose(0);
        assertEquals(10752*1024,budget());
        power(true);
        assertEquals(10752*1024,budget());
        assertTrue(MotionSettings.blocked());
        power(false);
    }
}
