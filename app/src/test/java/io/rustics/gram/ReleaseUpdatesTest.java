package io.rustics.gram;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class ReleaseUpdatesTest {
    private static View find(View view,String label){
        if(view instanceof TextView && ((TextView)view).getText().toString().contains(label))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static View ui(Activity host,String label){
        return find(host.getWindow().getDecorView(),label);
    }

    public static class Offline extends ReleaseUpdates {
        String requested;
        int checks;
        boolean rate,empty;
        Runnable pending;
        @Override GithubReleases.Release latest(String channel) throws java.io.IOException {
            checks++;
            requested=channel;
            if(rate)throw new ReleaseClient.RateLimit();
            if(empty)return null;
            try{return ReleaseClientTest.release();}
            catch(Exception e){throw new AssertionError(e);}
        }
        @Override Thread start(Runnable task){
            pending=task;
            return new Thread();
        }
        void finishRequest(){
            assertNotNull(pending);
            Runnable run=pending;
            pending=null;
            run.run();
        }
    }

    private static View visible(Activity host,String label){
        View view=ui(host,label);
        return view!=null && view.isShown()?view:null;
    }

    @Test public void checkIsManualAndPreviewOnlyDisplaysOfficialReleaseNotes(){
        ActivityController<Offline> controller=Robolectric.buildActivity(Offline.class).setup();
        Offline host=controller.get();
        try{
            assertNull(host.pending);
            assertNotNull(visible(host,"Проверить обновления"));
            assertNotNull(visible(host,BuildConfig.VERSION_NAME));
            visible(host,"Только стабильные").performClick();
            visible(host,"Проверить обновления").performClick();
            assertNotNull(visible(host,"Проверяем GitHub"));
            host.finishRequest();
            assertEquals("stable",host.requested);
            assertEquals(1,host.checks);
            assertNotNull(visible(host,"Three changes"));
            assertNotNull(visible(host,"9.1.1"));
            assertNotNull(visible(host,"тестовой сборке"));
            assertNull(visible(host,"Скачать и проверить APK"));
            assertNull(visible(host,"Перейти к установке"));
            assertNull(Shadow.<ShadowActivity>extract(host).getNextStartedActivity());
        }finally{controller.pause().stop().destroy();}
    }

    @Test @Config(sdk=23) public void switchingChannelsAndCancellingInvalidateOldResults(){
        ActivityController<Offline> controller=Robolectric.buildActivity(Offline.class).setup();
        Offline host=controller.get();
        try{
            visible(host,"Только стабильные").performClick();
            visible(host,"Проверить обновления").performClick();
            visible(host,"Beta и стабильные").performClick();
            host.finishRequest();
            assertNull(visible(host,"Three changes"));
            assertEquals("beta",ReleaseCheckJob.channel(host));
            visible(host,"Проверить обновления").performClick();
            visible(host,"Отменить").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"Действие отменено"));
            assertNull(visible(host,"Three changes"));
            host.rate=true;
            visible(host,"Проверить обновления").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"ограничил запросы"));
            host.rate=false;
            host.empty=true;
            visible(host,"Проверить обновления").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"Более новых версий"));
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void notificationOnlyOpensMetadataAndCannotSupplyInstallParameters(){
        Intent intent=new Intent().putExtra("check",true).putExtra("url","https://example.com");
        ActivityController<Offline> controller=Robolectric.buildActivity(Offline.class,intent).setup();
        Offline host=controller.get();
        try{
            host.finishRequest();
            assertEquals(1,host.checks);
            assertNotNull(visible(host,"Three changes"));
            assertNull(visible(host,"example.com"));
            assertNull(Shadow.<ShadowActivity>extract(host).getNextStartedActivity());
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void signedOutSettingsOpenThePrivateUpdater() throws Exception {
        ActivityController<InterfaceSettingsTest.OfflineActivity> controller=Robolectric.buildActivity(
                InterfaceSettingsTest.OfflineActivity.class).setup();
        MainActivity host=controller.get();
        try{
            new AppSettings(host).show(false);
            View root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            View label=find(root,"Обновления приложения");
            assertNotNull(label);
            ((View)label.getParent()).performClick();
            Intent open=Shadow.<ShadowActivity>extract(host).getNextStartedActivity();
            assertNotNull(open);
            assertEquals("io.rustics.gram.ReleaseUpdates",open.getComponent().getClassName());
            assertFalse(host.getPackageManager().getActivityInfo(open.getComponent(),0).exported);
        }finally{controller.pause().stop().destroy();}
    }
}
