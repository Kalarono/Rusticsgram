package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StoryPublicationTest {
    public static class PhotoProvider extends UploadFileTest.Provider {
        static File source;
        @Override public String getType(Uri uri){return "image/jpeg";}
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws java.io.FileNotFoundException {
            return ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY);
        }
    }
    public static class Host extends ScreenTest.OfflineActivity {
        long check;
        @Override void cmd(String command,Object... fields){
            if(command.equals("checkStory"))check=obj(fields).optLong("token");
            else super.cmd(command,fields);
        }
    }
    private static class Encoder implements StoryVideoEncoder.Backend {
        StoryVideoEncoder.Listener listener;
        File file;
        boolean canceled,failInspection;
        @Override public StoryVideoEncoder.Export start(android.content.Context context,Uri uri,File output,
                                                         StoryVideoEncoder.Listener listener){
            this.listener=listener;file=output;
            try(FileOutputStream out=new FileOutputStream(file)){out.write(42);}catch(IOException e){throw new AssertionError(e);}
            return ()->canceled=true;
        }
        @Override public StoryVideoEncoder.Info inspect(File output) throws IOException {
            if(failInspection || !output.isFile())throw new IOException();
            return new StoryVideoEncoder.Info(12.375,true,Bitmap.createBitmap(72,128,Bitmap.Config.ARGB_8888));
        }
    }
    private ActivityController<Host> controller;
    private Host host;
    private final Encoder encoder=new Encoder();
    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.attachments=new Attachments(host,encoder);
    }
    @After public void stop() throws Exception {
        if(controller!=null)controller.pause().stop().destroy();
        drain();
        if(encoder.file!=null)UploadFile.cleanup(host,encoder.file);
    }
    private static void drain() throws Exception {
        Media.DECODER.submit(()->{}).get(15,TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }
    private void pickVideo() throws Exception {
        host.attachments.checkStory();
        host.attachments.storyAllowed(obj("token",host.check,"owner",9));
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(1);
        ShadowActivity.IntentForResult picker=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
        assertEquals("video/*",picker.intent.getType());
        host.onActivityResult(picker.requestCode,Host.RESULT_OK,new Intent().setData(Uri.parse("content://story-test/video")));
        drain();
        assertNotNull(encoder.listener);
    }
    private AlertDialog complete() throws Exception {
        encoder.listener.done(true);
        drain();
        AlertDialog preview=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(preview.isShowing());
        return preview;
    }
    @Test public void onlyExplicitConfirmationPublishesAndRetainsTheFile() throws Exception {
        pickVideo();
        assertEquals(0,host.uploads);
        AlertDialog preview=complete();
        assertEquals(0,host.uploads);
        preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.uploads);
        assertEquals("video",host.submitted.getString("storyKind"));
        assertEquals(12.375,host.submitted.getDouble("duration"),0);
        assertTrue(host.submitted.getBoolean("animation"));
        assertEquals(9,host.submitted.getLong("owner"));
        assertTrue(UploadFile.mark(host,encoder.file,1));
        UploadFile.discardDraft(host,encoder.file);
        controller.pause().stop().destroy();controller=null;
        assertTrue(encoder.file.isFile());
    }
    @Test public void cancelingPreparationOrPreviewNeverPublishes() throws Exception {
        pickVideo();
        AlertDialog progress=ShadowAlertDialog.getLatestAlertDialog();
        progress.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();drain();
        assertTrue(encoder.canceled);
        encoder.listener.done(true);drain();
        assertEquals(0,host.uploads);assertFalse(encoder.file.exists());

        encoder.canceled=false;
        pickVideo();
        AlertDialog preview=complete();
        preview.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();drain();
        assertEquals(0,host.uploads);assertFalse(encoder.file.exists());
    }
    @Test public void rotationCancelsExportAndIgnoresLateCompletion() throws Exception {
        pickVideo();
        controller.pause().stop().destroy();controller=null;
        assertTrue(encoder.canceled);
        encoder.listener.done(true);
        drain();
        assertEquals(0,host.uploads);
        assertFalse(encoder.file.exists());
    }
    @Test public void failedInspectionNeverPublishes() throws Exception {
        pickVideo();
        encoder.failInspection=true;
        encoder.listener.done(true);
        drain();
        assertEquals(0,host.uploads);
        assertFalse(encoder.file.exists());
    }
    @Test public void changingAccountBeforeConsentDiscardsTheDraft() throws Exception {
        pickVideo();
        AlertDialog preview=complete();
        ReflectionHelpers.setField(host.client,"epoch",host.client.epoch()+1);
        preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();drain();
        assertEquals(0,host.uploads);
        assertFalse(encoder.file.exists());
    }
    @Test public void photoStoriesStillRequireConfirmation() throws Exception {
        File source=File.createTempFile("story-photo-",".jpg",host.getCacheDir());
        PhotoProvider.source=source;
        Bitmap bitmap=Bitmap.createBitmap(96,64,Bitmap.Config.ARGB_8888);
        try(FileOutputStream out=new FileOutputStream(source)){assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,90,out));}
        finally{bitmap.recycle();}
        Robolectric.setupContentProvider(PhotoProvider.class,"story-photo");
        File sent=null;
        try {
            for(boolean confirm:new boolean[]{false,true}){
                host.attachments.checkStory();
                host.attachments.storyAllowed(obj("token",host.check,"owner",9));
                Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
                ShadowActivity.IntentForResult picker=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
                host.onActivityResult(picker.requestCode,Host.RESULT_OK,new Intent().setData(Uri.parse("content://story-photo/item")));
                drain();
                AlertDialog preview=ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(preview.isShowing());assertEquals(0,host.uploads);
                preview.getButton(confirm?AlertDialog.BUTTON_POSITIVE:AlertDialog.BUTTON_NEGATIVE).performClick();
                ShadowLooper.idleMainLooper();drain();
                assertEquals(confirm?1:0,host.uploads);
            }
            sent=new File(host.submitted.getString("file"));
            assertTrue(sent.isFile());
            assertFalse(host.submitted.has("storyKind"));
        }finally{
            if(sent!=null)UploadFile.cleanup(host,sent);
            source.delete();PhotoProvider.source=null;
        }
    }
}
