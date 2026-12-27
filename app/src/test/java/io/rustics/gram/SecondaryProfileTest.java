package io.rustics.gram;

import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.*;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SecondaryProfileTest {
    private Context app;
    private SharedPreferences prefs;
    private SecondaryProfile side;
    private final ArrayList<JSONObject> sent=new ArrayList<>();
    private ShadowBatteryManager battery;
    private ShadowPowerManager power;
    private ShadowActivityManager memory;
    private ConnectivityManager manager;
    private ShadowConnectivityManager network;
    private NotificationManager notifications;

    @Before public void setup()throws Exception{
        app=RuntimeEnvironment.getApplication();
        Shadow.<ShadowApplication>extract(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        prefs=AppSettings.preferences(app);
        prefs.edit().putBoolean("alerts",true).putBoolean("direct",true).putInt("slot",1)
                .putString("db.2","fixture").putString("qr.user.2","known")
                .putString("db.3","fixture").putString("qr.user.3","known")
                .putString("resources.mode","standard").apply();
        notifications=app.getSystemService(NotificationManager.class);
        memory=Shadow.extract(app.getSystemService(ActivityManager.class));
        memory.setIsLowRamDevice(false);
        ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
        info.availMem=1L<<30;
        info.lowMemory=false;
        memory.setMemoryInfo(info);
        power=Shadow.extract(app.getSystemService(PowerManager.class));
        power.setIsPowerSaveMode(false);
        battery=Shadow.extract(app.getSystemService(BatteryManager.class));
        battery.setIsCharging(true);
        manager=app.getSystemService(ConnectivityManager.class);
        network=Shadow.extract(manager);
        network.setActiveNetworkInfo(ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                ConnectivityManager.TYPE_WIFI,0,true,true));
        caps(true);
        side=new SecondaryProfile(app,sent::add);
    }
    private void caps(boolean unmetered)throws Exception{
        Network active=manager.getActiveNetwork();
        NetworkCapabilities caps=ShadowNetworkCapabilities.newInstance();
        caps.getClass().getMethod("addTransportType",int.class).invoke(caps,NetworkCapabilities.TRANSPORT_WIFI);
        for(int feature:new int[]{NetworkCapabilities.NET_CAPABILITY_INTERNET,NetworkCapabilities.NET_CAPABILITY_VALIDATED})
            caps.getClass().getMethod("addCapability",int.class).invoke(caps,feature);
        caps.getClass().getMethod(unmetered?"addCapability":"removeCapability",int.class)
                .invoke(caps,NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        network.setNetworkCapabilities(active,caps);
    }
    private void available(){
        side.session(1,7,true);
        side.service(true);
    }
    private JSONObject last(){return sent.get(sent.size()-1);}
    private JSONObject begin(){
        available();
        assertTrue(side.select(2));
        assertEquals(1,sent.size());
        assertEquals("secondaryStart",last().optString("cmd"));
        assertEquals(7,last().optInt("epoch"));
        assertEquals(1,last().optInt("primary"));
        assertEquals(2,last().optInt("slot"));
        assertTrue(last().optLong("token")>0);
        assertFalse(last().has("key"));
        return last();
    }
    private JSONObject event(JSONObject request,String stage){
        return obj("event","secondaryState","stage",stage,"slot",request.optInt("slot"),"token",request.optLong("token"));
    }
    private JSONObject message(JSONObject request){
        return obj("event","secondaryAlert","slot",request.optInt("slot"),"token",request.optLong("token"),
                "group",4,"count",1,"added",true,"ids",new JSONArray().put(7));
    }
    private Intent tap(JSONObject request){
        return new Intent(SecondaryAlerts.ACTION).putExtra("secondarySlot",request.optInt("slot"))
                .putExtra("secondaryToken",request.optLong("token"));
    }
    @After public void close(){if(side!=null)side.forget();}

    @Test public void visibleSettingAndNotificationBothRequireFreshConsent(){
        // A previous Robolectric application may have left its process-wide client alive.
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        ActivityController<ScreenTest.OfflineActivity> screen=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity host=screen.get();
        try{
            host.onEvent(obj("event","auth","stage","Ready"));
            host.onEvent(obj("event","me","id",91,"name","Me"));
            host.onEvent(obj("event","chats","items",new JSONArray()));
            SecondaryProfile live=host.client.secondary;
            live.session(host.client.slot(),host.client.epoch(),true);
            live.service(true);
            new AppSettings(host).show(true);
            AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
            ArrayList<View> rows=new ArrayList<>();
            settings.getWindow().getDecorView().findViewsWithText(rows,"Уведомления второго аккаунта",View.FIND_VIEWS_WITH_TEXT);
            assertFalse(rows.isEmpty());
            ((View)rows.get(0).getParent()).performClick();
            AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(settings,picker);
            assertEquals(3,picker.getListView().getAdapter().getCount());
            assertEquals("Аккаунт 2",picker.getListView().getAdapter().getItem(1));
            Shadow.<ShadowAlertDialog>extract(picker).clickOnItem(1);
            ShadowLooper.idleMainLooper();
            AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(consent,picker);
            assertEquals(0,live.selected());
            consent.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(2,live.selected());
            long key=ReflectionHelpers.getField(live,"token");
            JSONObject request=obj("slot",2,"token",key);
            live.accept(event(request,"ready"));
            assertTrue(live.matches(tap(request)));
            host.onNewIntent(tap(request).putExtra("secondaryToken",key+1));
            ShadowLooper.idleMainLooper();
            assertSame(consent,ShadowAlertDialog.getLatestAlertDialog());
            host.onNewIntent(tap(request));
            ShadowLooper.idleMainLooper();
            AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(consent,prompt);
            assertEquals(1,host.client.slot());
            assertTrue(live.select(3));
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(1,host.client.slot());
            request=obj("slot",3,"token",(long)ReflectionHelpers.getField(live,"token"));
            live.accept(event(request,"ready"));
            host.onNewIntent(tap(request));
            ShadowLooper.idleMainLooper();
            assertNotSame(prompt,ShadowAlertDialog.getLatestAlertDialog());
            ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(3,host.client.slot());
            assertEquals(0,live.selected());
        } finally {
            host.client.secondary.forget();
            screen.pause().stop().destroy();
            ReflectionHelpers.setStaticField(Native.class,"instance",null);
        }
    }

    @Test @Config(sdk={23,34}) public void onlyOneVerifiedSecondaryProfileCanNotifyOrOpen(){
        JSONObject first=begin();
        side.refresh();
        assertEquals(1,sent.size());
        assertFalse(side.matches(tap(first)));
        side.accept(message(first));
        assertEquals(0,notifications.getActiveNotifications().length);
        side.accept(event(first,"ready"));
        side.accept(message(first));
        assertEquals(1,notifications.getActiveNotifications().length);
        assertTrue(side.matches(tap(first)));
        assertFalse(side.matches(tap(first).putExtra("secondarySlot",1)));
        assertTrue(side.select(3));
        assertEquals(3,sent.size());
        assertEquals("secondaryStop",sent.get(1).optString("cmd"));
        assertEquals(first.optLong("token"),sent.get(1).optLong("token"));
        assertEquals(3,last().optInt("slot"));
        JSONObject second=last();
        assertNotEquals(first.optLong("token"),second.optLong("token"));
        assertEquals(0,notifications.getActiveNotifications().length);
        side.accept(event(first,"closed"));
        side.accept(message(first));
        assertFalse(side.matches(tap(first)));
        assertEquals(0,notifications.getActiveNotifications().length);
        side.accept(event(second,"ready"));
        assertTrue(side.matches(tap(second)));
        side.forget();
        assertEquals(0,side.selected());
        assertFalse(side.matches(tap(second)));
        assertEquals("secondaryStop",last().optString("cmd"));
    }

    @Test public void withoutNotificationPermissionNoSecondClientIsNeeded(){
        available();
        Shadow.<ShadowApplication>extract(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        assertTrue(side.select(2));
        assertTrue(sent.isEmpty());
        Shadow.<ShadowApplication>extract(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS);
        side.refresh();
        assertEquals("secondaryStart",last().optString("cmd"));
    }

    @Test public void signedOutEmptyAndCurrentSlotsNeverStartAnotherClient(){
        available();
        assertEquals(0,side.selected());
        assertFalse(side.select(1));
        assertFalse(side.select(4));
        prefs.edit().remove("db.2").putString("qr.user.3","").apply();
        assertFalse(side.select(2));
        assertFalse(side.select(3));
        assertEquals(0,sent.size());
    }

    @Test public void directServiceAndReadySessionAreBothRequired(){
        side.session(1,7,true);
        assertTrue(side.select(2));
        assertEquals(0,sent.size());
        side.session(1,7,false);
        side.service(true);
        assertEquals(0,sent.size());
        side.session(1,7,true);
        assertEquals("secondaryStart",last().optString("cmd"));
        side.service(false);
        assertEquals("secondaryStop",last().optString("cmd"));
        prefs.edit().putBoolean("direct",false).apply();
        side.service(true);
        assertEquals(2,sent.size());
        prefs.edit().putBoolean("direct",true).apply();
        ShadowLooper.idleMainLooper();
        assertEquals("secondaryStart",last().optString("cmd"));
        prefs.edit().putBoolean("alerts",false).apply();
        ShadowLooper.idleMainLooper();
        assertEquals("secondaryStop",last().optString("cmd"));
    }

    @Test @Config(sdk={23,34}) public void chargingUnmeteredAndMemoryLimitsStopAndRearmWithoutDuplicating()throws Exception{
        JSONObject first=begin();
        battery.setIsCharging(false);
        app.sendBroadcast(new Intent(Intent.ACTION_POWER_DISCONNECTED));
        ShadowLooper.idleMainLooper();
        assertEquals("secondaryStop",last().optString("cmd"));
        battery.setIsCharging(true);
        caps(false);
        side.refresh();
        assertEquals(2,sent.size());
        caps(true);
        side.refresh();
        assertEquals("secondaryStart",last().optString("cmd"));
        assertNotEquals(first.optLong("token"),last().optLong("token"));
        side.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
        assertEquals(3,sent.size());
        side.onLowMemory();
        assertEquals("secondaryStop",last().optString("cmd"));
        side.refresh();
        assertEquals(4,sent.size());
        ShadowLooper.idleMainLooper(61,TimeUnit.SECONDS);
        assertEquals("secondaryStart",last().optString("cmd"));
        power.setIsPowerSaveMode(true);
        side.refresh();
        assertEquals("secondaryStop",last().optString("cmd"));
        power.setIsPowerSaveMode(false);
        memory.setIsLowRamDevice(true);
        side.refresh();
        assertEquals(6,sent.size());
        memory.setIsLowRamDevice(false);
        prefs.edit().putString("resources.mode","ultra").apply();
        side.refresh();
        assertEquals(6,sent.size());
        prefs.edit().putString("resources.mode","standard").apply();
        ShadowLooper.idleMainLooper();
        assertEquals("secondaryStart",last().optString("cmd"));
        side.select(0);
        assertEquals("secondaryStop",last().optString("cmd"));
        assertEquals(0,network.getNetworkCallbacks().size());
    }

    @Test public void autoModeCanResumeOnPowerWithoutReopeningTheActivity(){
        prefs.edit().putString("resources.mode","auto").apply();
        power.setIsPowerSaveMode(true);
        ReflectionHelpers.setStaticField(Native.class,"instance",null);
        ActivityController<ScreenTest.OfflineActivity> screen=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        screen.pause().stop();
        try{
            available();
            assertTrue(side.select(2));
            assertTrue(sent.isEmpty());
            power.setIsPowerSaveMode(false);
            app.sendBroadcast(new Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
            ShadowLooper.idleMainLooper();
            assertEquals(2,sent.size());
            assertEquals("resourcePolicy",sent.get(0).optString("cmd"));
            assertFalse(sent.get(0).optBoolean("lightweight",true));
            assertEquals("secondaryStart",last().optString("cmd"));
        }finally{
            side.forget();
            power.setIsPowerSaveMode(false);
            prefs.edit().putString("resources.mode","standard").apply();
            screen.restart().start().resume().pause().stop().destroy();
            ReflectionHelpers.setStaticField(Native.class,"instance",null);
        }
    }

    @Test public void errorOrRevokedSessionCannotRestartInALoop(){
        JSONObject one=begin();
        side.accept(event(one,"error"));
        side.refresh();
        side.refresh();
        assertFalse(side.matches(tap(one)));
        assertEquals("secondaryStop",last().optString("cmd"));
        assertTrue(side.select(2));
        JSONObject second=last();
        side.accept(event(second,"invalid"));
        assertEquals(0,side.selected());
        side.refresh();
        assertEquals("secondaryStop",last().optString("cmd"));
    }

    @Test public void workerNeverCreatesANewDatabaseOrReusesTheActiveIdentity()throws Exception{
        SharedPreferences store=app.getSharedPreferences("secondary_test",0);
        javax.crypto.SecretKey key=javax.crypto.KeyGenerator.getInstance("AES").generateKey();
        Vault vault=new Vault(app,store,key);
        vault.rememberIdentity(1,obj("event","me","id",91));
        vault.rememberIdentity(2,obj("event","me","id",92));
        assertThrows(IllegalStateException.class,()->vault.secondary(1,2,45));
        assertFalse(store.contains("db.2"));
        JSONObject original=vault.account(2);
        java.io.File dir=new java.io.File(original.getString("dir"),"db");
        dir.mkdirs();
        assertThrows(IllegalStateException.class,()->vault.secondary(1,2,45));
        assertTrue(new java.io.File(dir,"test-data").createNewFile());
        JSONObject existing=vault.secondary(1,2,45);
        assertEquals(original.optString("key"),existing.optString("key"));
        assertEquals(92,existing.optLong("owner"));
        assertEquals("secondaryStart",existing.optString("cmd"));
        assertEquals(45,existing.optLong("token"));
        assertThrows(IllegalStateException.class,()->vault.secondary(2,2,46));
        vault.rememberIdentity(2,obj("event","me","id",91));
        assertThrows(IllegalStateException.class,()->vault.secondary(1,2,47));
        vault.rememberIdentity(2,obj("event","auth","stage","LoggingOut"));
        assertThrows(IllegalStateException.class,()->vault.secondary(1,2,48));
    }
}
