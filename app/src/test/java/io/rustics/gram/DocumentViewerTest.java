package io.rustics.gram;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h520dp-mdpi")
public class DocumentViewerTest {
    private ActivityController<ProfilePrivacyTest.Host> controller;
    private ProfilePrivacyTest.Host host;
    private File source;
    private final String markdown="# Документ\r\n**текст**\r\n[ссылка](https://example.org)";
    private String format="md";

    @Before public void start() throws Exception {
        controller=Robolectric.buildActivity(ProfilePrivacyTest.Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        File files=new File(host.getNoBackupFilesDir(),"account-1/files");
        assertTrue(files.isDirectory() || files.mkdirs());
        source=File.createTempFile("sample-", ".md",files);
        Files.write(source.toPath(),markdown.getBytes(StandardCharsets.UTF_8));
    }

    @After public void stop(){
        ProfilePrivacyTest.Destination.file=null;
        if(!host.isDestroyed())controller.pause().stop().destroy();
    }

    private void history(boolean secret,boolean locked,boolean restricted,int file){
        host.onEvent(obj("event","history","generation",3,
                "chat",obj("id",77,"title","Тест","user",77,"write",true,
                        "secret",secret?12:0,"secretState","secretChatStateReady","protected",locked),
                "items",new JSONArray().put(obj("id",12,"text","Файл","documentRestricted",restricted,
                        "media",obj("kind","document","file",file,"name","example."+format,"textFormat",format)))));
    }

    private void open(boolean canSave){
        host.onEvent(obj("event","media","kind","document","path",source.getAbsolutePath(),
                "source",obj("chat",77,"message",12,"file",42,"name","example."+format,
                        "generation",3,"topic",0,"textFormat",format,"canSave",canSave)));
    }

    private void drain() throws Exception {
        Media.DECODER.submit(()->{}).get(5,TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    private Dialog viewer() throws Exception {
        drain();
        assertNull("Reading a document cannot start a picker",host.documentPicker);
        Dialog dialog=ShadowDialog.getLatestDialog();
        assertTrue(dialog!=null && dialog.isShowing());
        assertTrue((dialog.getWindow().getAttributes().flags&WindowManager.LayoutParams.FLAG_SECURE)!=0);
        return dialog;
    }

    private void noViewer() throws Exception {
        drain();
        assertNull(host.documentPicker);
        Dialog dialog=ShadowDialog.getLatestDialog();
        assertFalse(dialog!=null && dialog.isShowing());
    }

    private static View find(View view,String label){
        if(!view.isShown())return null;
        if(label.contentEquals(String.valueOf(view.getContentDescription()))
                || (view instanceof TextView && label.contentEquals(((TextView)view).getText())))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static View find(Dialog dialog,String label){
        return find(dialog.getWindow().getDecorView(),label);
    }

    @Test public void opensInAppAndDownloadsOnlyAfterFreshPermissionWithoutReencoding() throws Exception {
        history(false,false,false,42);
        open(true);
        Dialog dialog=viewer();
        TextView body=(TextView)find(dialog,"Документ\nтекст\n[ссылка](https://example.org)");
        assertNotNull(body);
        assertFalse(body.isTextSelectable());
        assertEquals(0,body.getUrls().length);
        find(dialog,"Скачать").performClick();
        assertFalse(dialog.isShowing());
        assertEquals("example.md",host.documentPicker.getStringExtra(Intent.EXTRA_TITLE));
        File output=File.createTempFile("destination-", ".md",host.getCacheDir());
        ProfilePrivacyTest.Destination.file=output;
        Robolectric.setupContentProvider(ProfilePrivacyTest.Destination.class,"document-test");
        choose();
        assertNotNull(host.export);
        assertEquals(0,output.length());
        host.onEvent(obj("event","export","ticket",host.export.optLong("ticket")));
        drain();
        assertArrayEquals(Files.readAllBytes(source.toPath()),Files.readAllBytes(output.toPath()));
    }

    private void choose(){
        host.onActivityResult(host.documentRequest,Activity.RESULT_OK,
                new Intent().setData(Uri.parse("content://document-test/destination")));
    }

    @Test public void protectedOrRestrictedTextCanOnlyBeRead() throws Exception {
        format="txt";
        for(int state=0;state<3;state++){
            history(false,state==1,state==2,42);
            open(state!=0);
            Dialog dialog=viewer();
            assertNotNull(find(dialog,markdown.replace("\r","")));
            assertNull(find(dialog,"Скачать"));
            dialog.dismiss();
        }
    }

    @Test public void aNewProtectionWhileChoosingAnOutputRevokesThePermit() throws Exception {
        history(false,false,false,42);
        open(true);
        find(viewer(),"Скачать").performClick();
        history(false,false,true,42);
        history(false,false,false,42);
        choose();
        assertNull(host.export);
    }

    @Test public void revocationAndReplacementCloseTheViewerAndInvalidateStaleButtons() throws Exception {
        for(int change=0;change<3;change++){
            history(false,false,false,42);
            open(true);
            Dialog dialog=viewer();
            View stale=find(dialog,"Скачать");
            history(false,change==0,change==1,change==2?43:42);
            assertFalse(dialog.isShowing());
            history(false,false,false,42);
            stale.performClick();
            assertNull(host.documentPicker);
        }
    }

    @Test public void secretChatNeverOpens() throws Exception {
        history(true,false,false,42);
        open(true);
        noViewer();
    }

    @Test public void privatePathOutsideAccountNeverOpens() throws Exception {
        history(false,false,false,42);
        source=File.createTempFile("wrong-account-",".md",host.getCacheDir());
        Files.write(source.toPath(),new byte[]{65,66,67});
        open(true);
        noViewer();
    }

    @Test @Config(sdk=23) public void originalAndFormattedViewsAreBothInertOnAndroidSix() throws Exception {
        history(false,false,false,42);
        open(true);
        Dialog reader=viewer();
        View toggle=find(reader,"Исходник");
        assertNotNull(toggle);
        toggle.performClick();
        TextView raw=(TextView)find(reader,markdown.replace("\r",""));
        assertNotNull(raw);
        assertEquals(0,raw.getUrls().length);
        assertFalse(raw.isTextSelectable());
        toggle.performClick();
        assertNotNull(find(reader,"Документ\nтекст\n[ссылка](https://example.org)"));
        assertNull(host.documentPicker);
        find(reader,"Закрыть").performClick();
        assertFalse(reader.isShowing());
    }

    @Test public void fileFromAnotherProfileCannotOpenAfterAConnectionChange() throws Exception {
        history(false,false,false,42);
        open(true);
        org.robolectric.util.ReflectionHelpers.setField(host.client,"epoch",host.client.epoch()+1);
        noViewer();
    }

    @Test public void pausedScreenRejectsLateDecodeAndLateEvents() throws Exception {
        history(false,false,false,42);
        CountDownLatch resume=new CountDownLatch(1);
        Media.DECODER.submit(()->{
            try{resume.await(5,TimeUnit.SECONDS);}
            catch(InterruptedException ex){Thread.currentThread().interrupt();}
        });
        try{
            open(true);
            controller.pause();
            open(true);
        }finally{resume.countDown();}
        noViewer();
        controller.resume();
        open(true);
        Dialog dialog=viewer();
        controller.pause();
        assertFalse(dialog.isShowing());
        controller.resume();
    }

    @Test public void largeFilesPageThroughThePrefixAndExplainTheLimit() throws Exception {
        format="txt";
        history(false,false,false,42);
        byte[] bytes=new byte[DocumentText.MAX_INPUT_BYTES+1024];
        java.util.Arrays.fill(bytes,(byte)'a');
        Files.write(source.toPath(),bytes);
        open(true);
        Dialog dialog=viewer();
        assertNotNull(find(dialog,"Показано только начало файла"));
        View next=find(dialog,"Следующая страница");
        assertNotNull(next);
        View previous=find(dialog,"Предыдущая страница");
        assertFalse(previous.isEnabled());
        next.performClick();
        assertTrue(previous.isEnabled());
        previous.performClick();
        assertFalse(previous.isEnabled());
    }

    @Test public void binaryFileDoesNotBecomeRichContentAndMayStillBeSavedIfAllowed() throws Exception {
        history(false,false,false,42);
        Files.write(source.toPath(),new byte[]{0,1,2,3,4,5});
        open(true);
        Dialog dialog=viewer();
        assertNotNull(find(dialog,"Не удалось прочитать файл как текст"));
        assertNotNull(find(dialog,"Скачать"));
    }
}
