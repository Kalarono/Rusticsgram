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

    public static class Signed extends Offline {
        boolean allowed,bad,low,stageFull;
        int downloads,commits,abandoned;
        ReleaseDownload downloaded;
        @Override boolean installBuild(){return true;}
        @Override boolean installationAllowed(){return allowed;}
        @Override ReleaseDownload fetch(GithubReleases.Release release,ReleaseClient.Progress progress) throws java.io.IOException {
            downloads++;
            if(low)throw new ReleaseDownload.NoSpace();
            if(bad)throw new ReleaseClient.Invalid();
            return downloaded=ReleaseDownload.fetch(this,release,new ReleaseClientTest.Fake(
                    ReleaseClientTest.HASH+"  "+ReleaseClientTest.APK+"\n","abc"),progress);
        }
        @Override int stage(ReleaseDownload download)throws java.io.IOException{
            assertSame(downloaded,download);
            if(stageFull)throw new ReleaseDownload.NoSpace();
            return 71;
        }
        @Override void commit(int id){assertEquals(71,id);commits++;}
        @Override void abandon(int id){assertEquals(71,id);abandoned++;}
    }

    private static void available(Signed host){
        visible(host,"Проверить обновления").performClick();
        host.finishRequest();
        assertNull(visible(host,"Перейти к установке"));
        visible(host,"Скачать и проверить APK").performClick();
        host.finishRequest();
    }

    @Test public void recreatingThePermissionScreenKeepsTheFileWithoutStartingInstall(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            available(host);
            ReleaseDownload file=host.downloaded;
            visible(host,"Перейти к установке").performClick();
            visible(host,"Открыть разрешения Android").performClick();
            controller.recreate();
            Signed restored=controller.get();
            assertNotSame(host,restored);
            assertTrue(file.apk.isFile());
            assertNotNull(visible(restored,"Открыть разрешения Android"));
            assertNotNull(visible(restored,"Three changes"));
            assertNull(visible(restored,"Скачать и проверить APK"));
            assertNull(restored.pending);
            assertEquals(0,restored.checks);
            assertEquals(0,restored.downloads);
            controller.pause();
            restored.allowed=true;
            controller.resume();
            assertNotNull(visible(restored,"Перейти к установке"));
            assertNull(visible(restored,"Открыть разрешения Android"));
            assertNull(restored.pending);
            assertEquals(0,restored.commits);
            visible(restored,"Только стабильные").performClick();
            assertFalse(file.apk.exists());
            assertNull(visible(restored,"Перейти к установке"));
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void returningFromSettingsWithoutTheCachedFileRequiresANewDownload(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            available(host);
            visible(host,"Перейти к установке").performClick();
            controller.pause();
            host.downloaded.close();
            host.allowed=true;
            controller.resume();
            assertNull(visible(host,"Перейти к установке"));
            assertNull(visible(host,"Открыть разрешения Android"));
            assertNotNull(visible(host,"Загрузка прервана"));
            assertNotNull(visible(host,"Скачать и проверить APK"));
            assertEquals(1,host.checks);
            assertNull(host.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void channelChangeWhileInSettingsDropsTheOldDownloadOnResume(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            available(host);
            visible(host,"Перейти к установке").performClick();
            controller.pause();
            ReleaseCheckJob.channel(host,"stable");
            host.allowed=true;
            controller.resume();
            assertFalse(host.downloaded.apk.exists());
            assertNull(visible(host,"Перейти к установке"));
            assertNull(visible(host,"Three changes"));
            assertTrue(((android.widget.RadioButton)visible(host,"Только стабильные")).isChecked());
            assertNull(host.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void aDifferentChannelWhileInSettingsInvalidatesThePermissionHandoff(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            available(host);
            visible(host,"Перейти к установке").performClick();
            ReleaseCheckJob.channel(host,"stable");
            controller.recreate();
            Signed restored=controller.get();
            assertFalse(host.downloaded.apk.exists());
            assertNull(visible(restored,"Открыть разрешения Android"));
            assertNull(visible(restored,"Перейти к установке"));
            assertNull(visible(restored,"Three changes"));
            assertNull(restored.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void processRestorationDoesNotTrustAnOldPermissionOrAnIntent(){
        ActivityController<Signed> original=Robolectric.buildActivity(Signed.class).setup();
        Signed host=original.get();
        android.os.Bundle state=new android.os.Bundle();
        available(host);
        visible(host,"Перейти к установке").performClick();
        original.pause().saveInstanceState(state).stop().destroy();
        assertFalse(host.downloaded.apk.exists());
        Intent intent=new Intent().putExtra("check",true).putExtra("url","https://example.com");
        ActivityController<Signed> next=Robolectric.buildActivity(Signed.class,intent)
                .create(state).start().restoreInstanceState(state).resume().visible();
        Signed restored=next.get();
        try{
            assertNotNull(visible(restored,"Проверить обновления"));
            assertNotNull(visible(restored,"проверьте обновления заново"));
            assertNull(visible(restored,"example.com"));
            assertNull(visible(restored,"Скачать и проверить APK"));
            assertNull(visible(restored,"Перейти к установке"));
            assertNull(restored.pending);
            assertEquals(0,restored.commits);
            available(restored);
            assertEquals(1,restored.checks);
            assertEquals(1,restored.downloads);
        }finally{next.pause().stop().destroy();}
    }

    @Test public void permissionAndSystemPromptEachRequireAnExplicitAction(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        try{
            available(host);
            assertEquals(1,host.downloads);
            assertEquals(0,host.commits);
            assertNull(activity.getNextStartedActivity());
            assertNotNull(visible(host,"Проверено"));
            visible(host,"Перейти к установке").performClick();
            assertNull(activity.getNextStartedActivity());
            visible(host,"Открыть разрешения Android").performClick();
            assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    activity.getNextStartedActivity().getAction());
            controller.pause();
            host.allowed=true;
            controller.resume();
            assertNull(host.pending);
            assertEquals(0,host.commits);
            visible(host,"Перейти к установке").performClick();
            host.finishRequest();
            assertEquals(1,host.commits);
            assertFalse(host.downloaded.apk.exists());
            Intent prompt=new Intent("system-confirm");
            assertFalse(host.confirm(70,prompt));
            assertNull(activity.getNextStartedActivity());
            assertTrue(host.confirm(71,prompt));
            assertEquals("system-confirm",activity.getNextStartedActivity().getAction());
            host.finished(71,R.string.update_cancelled);
            assertNotNull(visible(host,"Действие отменено"));
            assertFalse(host.confirm(71,prompt));
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void cancelledInstallerKeepsReleaseDetailsButRequiresAFreshDownload(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            host.allowed=true;
            available(host);
            visible(host,"Перейти к установке").performClick();
            host.finishRequest();
            host.finished(70,R.string.update_cancelled);
            assertNull(visible(host,"Скачать и проверить APK"));
            host.finished(71,R.string.update_cancelled);
            assertFalse(host.downloaded.apk.exists());
            assertNotNull(visible(host,"Действие отменено"));
            assertNotNull(visible(host,"Three changes"));
            assertNotNull(visible(host,"9.1.1"));
            assertNotNull(visible(host,ReleaseClientTest.APK));
            assertNull(visible(host,"Перейти к установке"));
            assertNull(host.pending);
            host.finished(71,R.string.update_complete);
            host.bad=true;
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"не прошли проверку"));
            assertNull(visible(host,"Перейти к установке"));
            assertEquals(1,host.commits);
            host.bad=false;
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            assertEquals(1,host.checks);
            assertEquals(3,host.downloads);
            assertEquals(1,host.commits);
            visible(host,"Перейти к установке").performClick();
            host.finishRequest();
            assertEquals(2,host.commits);
            host.finished(71,R.string.update_complete);
            assertNotNull(visible(host,"Обновление установлено"));
            assertNull(visible(host,"Скачать и проверить APK"));
            assertNull(visible(host,"Three changes"));
        }finally{controller.pause().stop().destroy();}
    }

    @Test @Config(sdk=23) public void failedInstallAllowsRetryUntilTheChannelChanges(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            host.allowed=true;
            available(host);
            visible(host,"Перейти к установке").performClick();
            host.finishRequest();
            host.finished(71,R.string.update_no_space);
            assertNotNull(visible(host,"Недостаточно места"));
            assertNotNull(visible(host,"Скачать и проверить APK"));
            assertNull(visible(host,"Перейти к установке"));
            visible(host,"Только стабильные").performClick();
            assertNull(visible(host,"Three changes"));
            assertNull(visible(host,"Скачать и проверить APK"));
            assertNull(host.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void badFilesOrStorageErrorsBlockInstallationAndCanBeRetried(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            host.low=true;
            available(host);
            assertNotNull(visible(host,"Недостаточно места"));
            assertNull(visible(host,"Перейти к установке"));
            host.low=false;
            host.bad=true;
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"не прошли проверку"));
            assertNull(visible(host,"Перейти к установке"));
            host.bad=false;
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            assertNotNull(visible(host,"Перейти к установке"));
            visible(host,"Только стабильные").performClick();
            assertFalse(host.downloaded.apk.exists());
            assertNull(visible(host,"Перейти к установке"));
            assertEquals(0,host.commits);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void stagingFailureDiscardsTheFileAndOffersANewDownload(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            host.allowed=true;
            host.stageFull=true;
            available(host);
            visible(host,"Перейти к установке").performClick();
            host.finishRequest();
            assertFalse(host.downloaded.apk.exists());
            assertEquals(0,host.commits);
            assertNotNull(visible(host,"Недостаточно места"));
            assertNull(visible(host,"Перейти к установке"));
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            assertEquals(1,host.checks);
            assertEquals(2,host.downloads);
            assertNotNull(visible(host,"Перейти к установке"));
            assertEquals(0,host.commits);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void leavingTheScreenDuringStagingNeverStartsInstallationInBackground(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            host.allowed=true;
            available(host);
            visible(host,"Перейти к установке").performClick();
            controller.pause();
            host.finishRequest();
            assertEquals(0,host.commits);
            assertEquals(1,host.abandoned);
            assertFalse(host.downloaded.apk.exists());
            assertFalse(host.confirm(71,new Intent("system-confirm")));
            controller.resume();
            assertNotNull(visible(host,"Скачать и проверить APK"));
            assertNull(visible(host,"Перейти к установке"));
            assertNull(host.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void cancelledDownloadAndLateCallbackLeaveNoUsableFile(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            visible(host,"Проверить обновления").performClick();
            host.finishRequest();
            visible(host,"Скачать и проверить APK").performClick();
            visible(host,"Отменить").performClick();
            host.finishRequest();
            assertFalse(host.downloaded.apk.exists());
            assertNull(visible(host,"Перейти к установке"));
            assertNotNull(visible(host,"Действие отменено"));
            assertNotNull(visible(host,"Скачать и проверить APK"));
            assertNotNull(visible(host,"Three changes"));
            assertNull(host.pending);
        }finally{controller.pause().stop().destroy();}
    }

    @Test public void aCancelledDownloadCannotReplaceItsSuccessfulRetry(){
        ActivityController<Signed> controller=Robolectric.buildActivity(Signed.class).setup();
        Signed host=controller.get();
        try{
            visible(host,"Проверить обновления").performClick();
            host.finishRequest();
            visible(host,"Скачать и проверить APK").performClick();
            Runnable stale=host.pending;
            visible(host,"Отменить").performClick();
            visible(host,"Скачать и проверить APK").performClick();
            host.finishRequest();
            ReleaseDownload current=host.downloaded;
            stale.run();
            assertFalse(host.downloaded.apk.exists());
            assertTrue(current.apk.isFile());
            assertNotNull(visible(host,"Перейти к установке"));
            assertNull(visible(host,"Скачать и проверить APK"));
            assertEquals(1,host.checks);
            assertEquals(0,host.commits);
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
