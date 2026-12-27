package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaExtractor;
import org.robolectric.shadows.util.DataSource;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AlbumTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject album;
        int sent;
        String notice;
        @Override void notice(String text){notice=text;}
        @Override void cmd(String command,Object... fields){
            if(command.equals("album")){album=obj(fields);sent++;}
            else super.cmd(command,fields);
        }
    }

    public static class Photos extends UploadFileTest.Provider {
        File file;
        @Override public String getType(Uri uri){
            return "/bad".equals(uri.getPath())?"application/pdf":"image/jpeg";
        }
        @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws java.io.FileNotFoundException {
            return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private Conversation room;
    private File source;

    @Before public void start() throws Exception {
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        history(3,obj("id",77,"title","Группа","write",true),new JSONArray());
        source=File.createTempFile("photo-",".jpg",host.getCacheDir());
        Bitmap photo=Bitmap.createBitmap(96,64,Bitmap.Config.ARGB_8888);
        try(FileOutputStream file=new FileOutputStream(source)){
            assertTrue(photo.compress(Bitmap.CompressFormat.JPEG,90,file));
        }finally{photo.recycle();}
        Robolectric.setupContentProvider(Photos.class,"album-test").file=source;
    }

    @After public void stop() throws Exception {
        controller.pause().stop().destroy();
        finishPreparation();
        if(host.album!=null){
            JSONArray items=host.album.optJSONArray("items");
            for(int i=0;i<items.length();i++)UploadFile.cleanup(host,new File(items.getJSONObject(i).getString("file")));
        }
        source.delete();
    }

    private void history(int generation,JSONObject chat,JSONArray items) {
        host.onEvent(obj("event","history","generation",generation,"chat",chat,"items",items));
        room=ReflectionHelpers.getField(host,"conversation");
    }

    private static void finishPreparation() throws Exception {
        Media.DECODER.submit(()->{}).get(15,TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    private static int option(AlertDialog menu,String name){
        ListView list=menu.getListView();
        for(int i=0;i<list.getCount();i++)if(name.equals(list.getItemAtPosition(i)))return i;
        return -1;
    }

    private AlertDialog quality(int profile) throws Exception {
        host.attachments.offer(room);
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int item=option(menu,Texts.get(R.string.attachment_quality_title));
        assertTrue("Quality picker missing",item>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(item);
        ShadowActivity.IntentForResult picker=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
        assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
        host.attachments.pause();
        host.onActivityResult(picker.requestCode,Host.RESULT_OK,new Intent().setData(Uri.parse("content://album-test/0")));
        finishPreparation();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        View root=choices.getWindow().getDecorView();
        View choice=find(root,Texts.get(profile));
        assertNotNull(host.notice,choice);
        assertNotNull(find(root,Texts.get(R.string.attachment_quality_estimate)));
        choice.performClick();
        choices.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        finishPreparation();
        AlertDialog review=ShadowAlertDialog.getLatestAlertDialog();
        root=review.getWindow().getDecorView();
        assertNotNull(host.notice,find(root,"Группа"));
        assertNotNull(find(root,Texts.get(R.string.attachment_quality_bytes)));
        return review;
    }

    @Test public void qualityOriginalConfirmsAnUnmodifiedPrivateCopy() throws Exception {
        AlertDialog review=quality(R.string.attachment_quality_original);
        assertEquals(0,host.uploads);
        review.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.uploads);
        assertEquals(0,host.submitted.optInt("width"));
        assertEquals(77,host.submitted.optLong("chat"));
        File copy=new File(host.submitted.getString("file"));
        try{
            assertNotEquals(source,copy);
            assertArrayEquals(java.nio.file.Files.readAllBytes(source.toPath()),java.nio.file.Files.readAllBytes(copy.toPath()));
        }finally{UploadFile.discardDraft(host,copy);}
    }

    @Test public void qualityCancelOrChatChangeDiscardsOnlyThePreparedCopy() throws Exception {
        byte[] before=java.nio.file.Files.readAllBytes(source.toPath());
        AlertDialog review=quality(R.string.attachment_quality_economy);
        review.cancel();
        ShadowLooper.idleMainLooper();
        finishPreparation();
        assertEquals(0,host.uploads);
        assertArrayEquals(before,java.nio.file.Files.readAllBytes(source.toPath()));
        File[] pending=new File(host.getNoBackupFilesDir(),"uploads").listFiles();
        assertTrue(pending==null || pending.length==0);
        review=quality(R.string.attachment_quality_balanced);
        history(4,obj("id",79,"title","Other","write",true),new JSONArray());
        review.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        finishPreparation();
        assertEquals(0,host.uploads);
        assertArrayEquals(before,java.nio.file.Files.readAllBytes(source.toPath()));
        pending=new File(host.getNoBackupFilesDir(),"uploads").listFiles();
        assertTrue(pending==null || pending.length==0);
    }

    @Test public void qualityReviewNamesTheChosenProfileAndSendsAPhoto() throws Exception {
        AlertDialog review=quality(R.string.attachment_quality_economy);
        assertNotNull(find(review.getWindow().getDecorView(),Texts.get(R.string.attachment_quality_economy)));
        review.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.uploads);
        assertEquals(96,host.submitted.optInt("width"));
        assertEquals(64,host.submitted.optInt("height"));
        File copy=new File(host.submitted.getString("file"));
        try{
            assertNotEquals(source,copy);
            assertTrue(copy.length()>0);
        }finally{UploadFile.discardDraft(host,copy);}
    }

    @Test public void qualityReviewRechecksPhotoRightsBeforeSending() throws Exception {
        AlertDialog review=quality(R.string.attachment_quality_balanced);
        history(3,obj("id",77,"title","Группа","write",true,"deniedMedia",new JSONArray().put("can_send_photos")),new JSONArray());
        review.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        finishPreparation();
        assertEquals(0,host.uploads);
        assertTrue(source.isFile());
        File[] pending=new File(host.getNoBackupFilesDir(),"uploads").listFiles();
        assertTrue(pending==null || pending.length==0);
    }

    private ShadowActivity.IntentForResult pick(){
        host.attachments.offer(room);
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int pos=option(menu,"Альбом");
        assertTrue("Album option missing",pos>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(pos);
        return Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
    }

    private static Intent selected(int count){
        ClipData data=ClipData.newRawUri("album",Uri.parse("content://album-test/0"));
        for(int i=1;i<count;i++)data.addItem(new ClipData.Item(Uri.parse("content://album-test/"+i)));
        Intent intent=new Intent();
        intent.setClipData(data);
        return intent;
    }

    private AlertDialog preview(int count) throws Exception {
        ShadowActivity.IntentForResult picker=pick();
        host.attachments.pause();
        host.onActivityResult(picker.requestCode,Host.RESULT_OK,selected(count));
        finishPreparation();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue("preview missing: "+host.notice,dialog.isShowing());
        return dialog;
    }

    private static View find(View view,String part){
        if(part.contentEquals(String.valueOf(view.getContentDescription()))
            || (view instanceof TextView && ((TextView)view).getText().toString().contains(part)))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View hit=find(group.getChildAt(i),part);
                if(hit!=null)return hit;
            }
        }
        return null;
    }

    @Test public void uploadsFollowEffectivePermissionsWhenTheRoleChanges(){
        history(3,obj("id",77,"title","Group","write",true,"deniedMedia",new JSONArray()
                .put("can_send_documents").put("can_send_voice_notes").put("can_send_video_notes")),new JSONArray());
        assertTrue(room.canUpload("photo"));
        for(String kind:new String[]{"file","voice","videoNote"})assertFalse(kind,room.canUpload(kind));
        history(3,obj("id",77,"title","Group","write",true),new JSONArray());
        for(String kind:new String[]{"photo","file","voice","videoNote"})assertTrue(kind,room.canUpload(kind));
        history(3,obj("id",77,"title","Group","write",false,"mediaOnly",obj("file",true)),new JSONArray());
        assertTrue(room.canUpload("file"));
        assertFalse(room.canUpload("photo"));
        assertFalse(room.canUpload("videoNote"));
    }

    @Test public void menuFollowsChatAndMediaRights(){
        host.attachments.offer(room);
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        for(String label:new String[]{"Альбом","Опрос","Контакт","Геопозиция"})assertTrue(label,option(menu,label)>=0);
        menu.dismiss();
        history(3,obj("id",77,"title","Группа","write",true,"deniedMedia",new JSONArray()
            .put("can_send_photos").put("can_send_videos").put("can_send_polls")),new JSONArray());
        host.attachments.offer(room);
        menu=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(-1,option(menu,"Альбом"));
        assertEquals(-1,option(menu,"Опрос"));
        menu.dismiss();
        history(3,obj("id",77,"title","Группа","write",false,"mediaOnly",obj("poll",true)),new JSONArray());
        host.attachments.offer(room);
        menu=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1,menu.getListView().getCount());
        assertEquals(0,option(menu,"Опрос"));
    }

    @Test public void menuCannotLaunchAPickerAfterPermissionIsRevoked(){
        history(3,obj("id",77,"title","Группа","write",false,"mediaOnly",obj("photo",true)),new JSONArray());
        host.attachments.offer(room);
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int photo=option(menu,"Фото со сжатием");
        assertTrue(photo>=0);
        history(3,obj("id",77,"title","Группа","write",false,"mediaOnly",obj("poll",true)),new JSONArray());
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(photo);
        assertNull(Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult());
    }

    @Test public void videoMetadataRespectsRotationDurationAndCodec() throws Exception {
        UploadFile original=UploadFile.restore(source,"file",0,0,0);
        MediaFormat format=MediaFormat.createVideoFormat("video/avc",1280,720);
        format.setLong(MediaFormat.KEY_DURATION,2100000);
        format.setInteger(MediaFormat.KEY_ROTATION,90);
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(source.getAbsolutePath()),format,new byte[1]);
        UploadFile movie=AlbumPicker.videoMetadata(original);
        assertEquals(720,movie.width);
        assertEquals(1280,movie.height);
        assertEquals(3,movie.duration);
        File other=new File(host.getCacheDir(),"hevc.mp4");
        ShadowMediaExtractor.addTrack(DataSource.toDataSource(other.getAbsolutePath()),
                MediaFormat.createVideoFormat("video/hevc",1280,720),new byte[1]);
        assertThrows(IOException.class,()->AlbumPicker.videoMetadata(UploadFile.restore(other,"file",0,0,0)));
    }

    @Test public void badOrDuplicateItemCannotLeaveAPartialDraft() throws Exception {
        for(String bad:new String[]{"content://album-test/bad","content://album-test/0","file:///local.jpg"}){
            ShadowActivity.IntentForResult picker=pick();
            Intent data=selected(1);
            data.getClipData().addItem(new ClipData.Item(Uri.parse(bad)));
            host.notice=null;
            host.onActivityResult(picker.requestCode,Host.RESULT_OK,data);
            finishPreparation();
            assertNotNull(host.notice);
            assertEquals(0,host.sent);
            File[] drafts=new File(host.getNoBackupFilesDir(),"uploads").listFiles();
            assertTrue(drafts==null || drafts.length==0);
        }
    }

    @Test public void pickerAcceptsOnlyTwoToTenItemsAndFallsBackToDocuments() throws Exception {
        ShadowActivity.IntentForResult picker=pick();
        assertEquals(MediaStore.ACTION_PICK_IMAGES,picker.intent.getAction());
        assertEquals(10,picker.intent.getIntExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,0));
        for(int count:new int[]{1,11}){
            host.notice=null;
            host.onActivityResult(picker.requestCode,Host.RESULT_OK,selected(count));
            assertNotNull(host.notice);
            assertEquals(0,host.sent);
            host.noPhotoPicker=true;
            picker=pick();
            assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
            assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false));
        }
        host.onActivityResult(picker.requestCode,Host.RESULT_CANCELED,null);
        assertEquals(0,host.sent);
    }

    @Test public void reorderingKeepsEachCaptionWithItsPhotoAndSendsOnlyOnConfirmation() throws Exception {
        AlertDialog dialog=preview(3);
        View panel=dialog.getWindow().getDecorView();
        assertEquals(0,host.sent);
        ((EditText)find(panel,"Подпись 1")).setText("Один");
        ((EditText)find(panel,"Подпись 2")).setText("Два");
        find(panel,"Выше 2").performClick();
        find(panel,"Убрать 3").performClick();
        assertEquals("Два",((EditText)find(panel,"Подпись 1")).getText().toString());
        assertEquals(0,host.sent);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.sent);
        assertEquals(77,host.album.getLong("chat"));
        assertEquals(3,host.album.getLong("generation"));
        JSONArray files=host.album.getJSONArray("items");
        assertEquals(2,files.length());
        assertEquals("Два",files.getJSONObject(0).getString("caption"));
        assertEquals("Один",files.getJSONObject(1).getString("caption"));
        assertEquals(96,files.getJSONObject(0).getInt("width"));
        assertNotEquals(files.getJSONObject(0).getString("file"),files.getJSONObject(1).getString("file"));
        finishPreparation();
        for(int i=0;i<2;i++)assertTrue(new File(files.getJSONObject(i).getString("file")).isFile());
    }

    @Test public void stalePreviewAndPermissionLossDiscardPreparedFiles() throws Exception {
        for(boolean revoke:new boolean[]{false,true}){
            history(3,obj("id",77,"title","Группа","write",true),new JSONArray());
            AlertDialog dialog=preview(2);
            history(revoke?3:4,obj("id",77,"title","Группа","write",true,
                "deniedMedia",new JSONArray().put(revoke?"can_send_photos":"can_send_videos")),new JSONArray());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            finishPreparation();
            assertEquals(0,host.sent);
            assertEquals(0,new File(host.getNoBackupFilesDir(),"uploads").list().length);
        }
    }

    @Test public void uploadProgressAndErrorsDoNotLeakIntoARecycledRow(){
        history(3,obj("id",77,"title","Группа","write",true),new JSONArray()
            .put(obj("id",1,"text","Фото","album",true,"pending",true,"uploadProgress",25))
            .put(obj("id",2,"text","Видео","album",true,"pending",true,"failed",true))
            .put(obj("id",3,"text","Готово")));
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        ListView list=ReflectionHelpers.getField(room,"list");
        View row=rows.getView(0,null,list);
        assertNotNull(find(row,"Загрузка 25%"));
        row=rows.getView(1,row,list);
        assertNotNull(find(row,"Не отправлено"));
        assertNull(find(row,"Загрузка"));
        row=rows.getView(2,row,list);
        assertNull(find(row,"Альбом"));
        assertNull(find(row,"Не отправлено"));
    }
}
