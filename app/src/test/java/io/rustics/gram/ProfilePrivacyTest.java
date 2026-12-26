package io.rustics.gram;

import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ListView;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ProfilePrivacyTest {
    public static class Destination extends UploadFileTest.Provider {
        static File file;
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws java.io.FileNotFoundException {
            return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_WRITE_ONLY |
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
        }
    }

    public static class Host extends ScreenTest.OfflineActivity {
        Intent documentPicker;
        int documentRequest;
        JSONObject export;
        JSONObject copy;
        @Override public void startActivityForResult(Intent intent,int request) {
            if(Intent.ACTION_CREATE_DOCUMENT.equals(intent.getAction())) {
                documentPicker=intent;
                documentRequest=request;
            }
            else super.startActivityForResult(intent,request);
        }
        @Override void cmd(String command,Object... fields) {
            if(command.equals("export")) export=obj(fields);
            else if(command.equals("copy")) copy=obj(fields);
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;

    @Before public void start() {
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
    }

    @After public void stop() { controller.pause().stop().destroy(); }

    private void history(boolean secret,boolean protectedChat) { history(secret,protectedChat,42); }

    private void history(boolean secret,boolean protectedChat,long file) {
        history(secret,protectedChat,file,3);
    }

    private void history(boolean secret,boolean protectedChat,long file,int generation) {
        JSONObject chat=obj("id",77,"title","Тест","user",77,"write",true,
                "secret",secret?12:0,"secretState","secretChatStateReady","protected",protectedChat);
        JSONArray items=new JSONArray().put(obj("id",12,"text","Файл",
                "media",obj("kind","document","file",file,"name","test.txt")));
        host.onEvent(obj("event","history","generation",generation,"chat",chat,"items",items));
    }

    private void document() { document("/synthetic/test.txt"); }

    private void document(String path) { document(path,42); }

    private void document(String path,long file) { document(path,file,3,0); }

    private void document(String path,long file,long generation,long topic) {
        host.onEvent(obj("event","media","kind","document","path",path,
                "source",obj("chat",77,"message",12,"file",file,"name","test.txt",
                        "generation",generation,"topic",topic)));
    }

    private static ListView findList(View view) {
        if(view instanceof ListView)return (ListView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=findList(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void delayedBotButtonCannotCopyIntoTheClipboardAfterProtectionChanges() {
        history(false,false);
        ClipboardManager clipboard=host.getSystemService(ClipboardManager.class);
        host.onEvent(obj("event","inlineAnswer","chat",77,"generation",3,"copy","Первая кнопка"));
        assertEquals("Первая кнопка",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        history(false,true);
        host.onEvent(obj("event","inlineAnswer","chat",77,"generation",3,"copy","Вторая кнопка"));
        assertEquals("Первая кнопка",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test public void delayedCopyDoesNotWriteAfterChatBecomesProtected() {
        history(false,false);
        ListView list=findList(host.getWindow().getDecorView());
        assertNotNull(list);
        View row=list.getAdapter().getView(1,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,1,list.getItemIdAtPosition(1)));
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        ListView choices=menu.getListView();
        boolean clicked=false;
        for(int i=0;i<choices.getCount();i++){
            if("Копировать".contentEquals(choices.getItemAtPosition(i).toString())){
                choices.performItemClick(null,i,i);
                clicked=true;
                break;
            }
        }
        assertTrue(clicked);
        assertNotNull(host.copy);
        ClipboardManager clipboard=host.getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText("test","original"));
        history(false,true);
        host.onEvent(obj("event","copied","chat",77,"text","private"));
        assertEquals("original",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
    }

    @Test public void secretChatDoesNotOfferDocumentExport() {
        history(true,false);
        assertTrue((host.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        document();
        assertNull("Secret chats must not open the system save picker",host.documentPicker);
        assertNull(host.export);
    }

    @Test public void exportIsCancelledWhenChatBecomesProtectedWhilePickerIsOpen() {
        history(false,false);
        document();
        assertNotNull(host.documentPicker);
        history(false,true);
        host.onActivityResult(host.documentRequest,Activity.RESULT_OK,
                new Intent().setData(Uri.parse("content://synthetic/destination")));
        assertNull("A newly protected chat must not request export",host.export);
    }

    @Test public void revokedPickerDoesNotResumeWhenProtectionIsRemoved() {
        history(false,false);
        document();
        assertNotNull(host.documentPicker);
        history(false,true);
        history(false,false);
        host.onActivityResult(host.documentRequest,Activity.RESULT_OK,
                new Intent().setData(Uri.parse("content://synthetic/destination")));
        assertNull("A revoked picker needs a new request",host.export);
    }

    @Test public void aLateDownloadCannotOfferAnOldFileFromTheSameMessage() {
        history(false,false);
        document("/synthetic/old.txt",43);
        assertNull("A replaced document must not open the save picker",host.documentPicker);
    }

    @Test public void returningToTheSameChatDoesNotAcceptAnOldDocumentEvent() {
        history(false,false);
        host.onEvent(obj("event","history","generation",4,"chat",
                obj("id",88,"title","Другой чат","write",true),"items",new JSONArray()));
        history(false,false,42,5);
        document();
        assertNull("A previous chat generation must not open the picker",host.documentPicker);
    }

    @Test public void anotherTopicCannotOfferItsDocumentForExport() {
        history(false,false);
        document("/synthetic/other-topic.txt",42,3,9);
        assertNull("A different topic must not open the picker",host.documentPicker);
    }

    @Test public void replacedDocumentCannotBeExportedAfterChoosingDestination() {
        history(false,false);
        document();
        assertNotNull(host.documentPicker);
        history(false,false,43);
        host.onActivityResult(host.documentRequest,Activity.RESULT_OK,
                new Intent().setData(Uri.parse("content://synthetic/destination")));
        assertNull("A replaced document must not request export",host.export);
    }

    @Test public void exportDoesNotWriteAfterProtectionChangesDuringPermissionCheck() throws Exception {
        exportAfterPermission(1);
    }

    @Test public void exportDoesNotWriteAReplacedDocumentAfterPermissionCheck() throws Exception {
        exportAfterPermission(2);
    }

    @Test public void authorizedCurrentDocumentIsSavedToTheChosenDestination() throws Exception {
        exportAfterPermission(0);
    }

    @Test public void queuedExportIsCancelledIfTheChatBecomesProtected() throws Exception {
        exportAfterPermission(3);
    }

    @Test public void revokedExportDoesNotResumeWhenProtectionIsRemoved() throws Exception {
        exportAfterPermission(4);
    }

    private void exportAfterPermission(int change) throws Exception {
        File files=new File(host.getNoBackupFilesDir(),"account-1/files");
        assertTrue(files.isDirectory() || files.mkdirs());
        File source=File.createTempFile("privacy-", ".txt",files);
        File destination=File.createTempFile("privacy-destination-", ".txt",host.getCacheDir());
        CountDownLatch resume=new CountDownLatch(1);
        try {
            Files.write(source.toPath(),new byte[]{42});
            Files.write(destination.toPath(),new byte[]{7});
            Destination.file=destination;
            Robolectric.setupContentProvider(Destination.class,"privacy-test");
            history(false,false);
            document(source.getPath());
            host.onActivityResult(host.documentRequest,Activity.RESULT_OK,
                    new Intent().setData(Uri.parse("content://privacy-test/destination")));
            assertNotNull(host.export);
            assertEquals(3,host.export.optLong("generation"));
            assertEquals(0,host.export.optLong("topic",-1));
            long ticket=host.export.optLong("ticket");
            if(change==1)history(false,true);
            if(change==2)history(false,false,43);
            if(change>=3){
                CountDownLatch started=new CountDownLatch(1);
                Media.DECODER.submit(()->{
                    started.countDown();
                    try{resume.await(5,TimeUnit.SECONDS);}
                    catch(InterruptedException ex){Thread.currentThread().interrupt();}
                });
                assertTrue(started.await(5,TimeUnit.SECONDS));
            }
            host.onEvent(obj("event","export","ticket",ticket));
            if(change>=3)history(false,true);
            if(change==4)history(false,false);
            resume.countDown();
            Media.DECODER.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertArrayEquals("Unexpected document contents",new byte[]{(byte)(change==0?42:7)},
                    Files.readAllBytes(destination.toPath()));
        } finally {
            resume.countDown();
            Destination.file=null;
            source.delete();
            destination.delete();
        }
    }
}
