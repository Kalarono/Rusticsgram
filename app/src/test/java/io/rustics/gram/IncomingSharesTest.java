package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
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
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class IncomingSharesTest {
    public static class Host extends MainActivity {
        JSONObject search,send;
        int sends;
        String note;
        boolean scope=true;
        @Override void connect(){}
        @Override boolean connectionScope(int slot,int epoch){
            return scope && slot==client.slot() && epoch==client.epoch();
        }
        @Override void notice(String text){note=text;}
        @Override void cmd(String name,Object... fields){
            if(name.equals("recipientsSearch"))search=obj(fields);
            if(name.equals("shareDocument")){send=obj(fields);sends++;}
        }
    }

    private static Intent share(){
        return new Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM,Uri.parse("content://external.provider/abc"))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra("id",1234567L).putExtra(Intent.EXTRA_TEXT,"ignored caption");
    }

    private ActivityController<Host> controller;
    private Host host;
    private volatile File copy;
    private int reads;

    @Before public void setup(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.incomingShares=new IncomingShares(host,source->{
            reads++;
            File file=new File(UploadFile.newDirectory(host),"prepared.pdf");
            try(FileOutputStream output=new FileOutputStream(file)){output.write(new byte[]{1,2,3});}
            copy=file;
            return UploadFile.restore(file,"file",0,0,0);
        });
    }

    @After public void close(){
        controller.pause().stop().destroy();
        if(copy!=null && copy.exists())UploadFile.cleanup(host,copy);
    }

    private void ready(){
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",8,"name","My account"));
        ShadowLooper.idleMainLooper();
    }

    private static ListView list(View root){
        if(root instanceof ListView)return (ListView)root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                ListView nested=list(group.getChildAt(i));
                if(nested!=null)return nested;
            }
        }
        return null;
    }

    private static boolean contains(View root,String text){
        if(root instanceof TextView && ((TextView)root).getText().toString().contains(text))return true;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++)if(contains(group.getChildAt(i),text))return true;
        }
        return false;
    }

    private void choose(){
        assertNotNull("Choose the recipient before reading",host.search);
        assertEquals(0,reads);
        host.onEvent(obj("event","recipients","session",host.search.optLong("session"),
                "serial",host.search.optLong("serial"),"items",new JSONArray().put(obj("id",43,"title","Chosen"))));
        ListView list=list(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView());
        assertNotNull(list);
        assertEquals(1,list.getCount());
        list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
    }

    private AlertDialog confirmation() throws Exception {
        choose();
        Thread worker=host.incomingShares.worker;
        if(worker!=null){
            worker.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(worker.isAlive());
        }
        ShadowLooper.idleMainLooper();
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(confirm);
        assertTrue(confirm.isShowing());
        View root=confirm.getWindow().getDecorView();
        assertTrue(contains(root,"Chosen"));
        assertTrue(contains(root,"My account"));
        assertTrue(contains(root,"application/pdf"));
        assertTrue(contains(root,"43"));
        assertEquals(0,host.sends);
        return confirm;
    }

    @Test public void onlyWhitelistedStreamsAreAdvertised(){
        for(String type:new String[]{"application/pdf","image/jpeg","image/png","image/webp",
                "image/gif","audio/ogg","audio/mpeg","video/mp4"})
            assertNotNull(type,share().setType(type).setPackage(host.getPackageName())
                    .resolveActivity(host.getPackageManager()));
        for(String type:new String[]{"application/vnd.android.package-archive","text/plain","application/zip"})
            assertNull(type,share().setType(type).setPackage(host.getPackageName())
                    .resolveActivity(host.getPackageManager()));
    }

    @Test public void validatesAccountAndTargetBeforeSubmittingOnlyThePrivateFile() throws Exception {
        host.onNewIntent(share());
        assertNull(host.search);
        ready();
        AlertDialog confirm=confirmation();
        assertTrue(copy.isFile());
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.sends);
        assertEquals(43,host.send.optLong("id"));
        assertEquals("Chosen",host.send.optString("title"));
        assertEquals(8,host.send.optLong("owner"));
        assertEquals(host.client.epoch(),host.send.optInt("epoch",-1));
        assertEquals(copy.getAbsolutePath(),host.send.optString("file"));
        assertFalse(host.send.has("caption"));
        assertFalse(host.send.toString().contains("external.provider"));
        assertTrue(copy.isFile());
    }

    @Test @Config(sdk=23) public void cancellingRemovesOnlyThePrivateCopy() throws Exception {
        ready();
        host.onNewIntent(share());
        AlertDialog confirm=confirmation();
        confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertFalse(copy.exists());
        assertEquals(0,host.sends);
        assertNull(host.recipients);
    }

    @Test public void switchAfterConfirmationAppearsInvalidatesTheFile() throws Exception {
        ready();
        host.onNewIntent(share());
        AlertDialog confirm=confirmation();
        host.scope=false;
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,host.sends);
        assertFalse(copy.exists());
    }

    @Test public void oldDialogCannotSubmitAfterANewIntent() throws Exception {
        ready();
        host.onNewIntent(share());
        AlertDialog confirm=confirmation();
        host.onNewIntent(new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.org")));
        assertFalse(confirm.isShowing());
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,host.sends);
        assertFalse(copy.exists());
    }

    @Test public void aShareCancelsAnUnrelatedLinkBeforeEitherCanBeConfirmed(){
        ready();
        host.onNewIntent(new Intent(Intent.ACTION_VIEW,Uri.parse("https://t.me/addstickers/SomePack")));
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirm.isShowing());
        host.onNewIntent(share());
        assertFalse(confirm.isShowing());
        assertNotNull(host.search);
        assertEquals(0,reads);
    }

    @Test public void coldStartUsesTheRestoredAccountOnlyAndNeverReplaysTheShare(){
        ActivityController<Host> another=Robolectric.buildActivity(Host.class,share()).setup();
        Host cold=another.get();
        try{
            assertNull(cold.search);
            cold.onEvent(obj("event","auth","stage","Ready"));
            assertNull(cold.search);
            cold.onEvent(obj("event","me","id",9,"name","Restored"));
            assertNotNull(cold.search);
            cold.recipients.dismiss();
            ShadowLooper.idleMainLooper();
            cold.search=null;
            another.pause().stop().start().resume();
            cold.onEvent(obj("event","auth","stage","Ready"));
            cold.onEvent(obj("event","me","id",9,"name","Restored"));
            assertNull(cold.search);
            assertEquals(0,cold.sends);
        }finally{another.pause().stop().destroy();}
    }

    @Test public void invalidGrantAndTaskHistoryCannotOpenPicker(){
        ready();
        host.onNewIntent(share().setFlags(0));
        assertNotNull(host.note);
        host.onNewIntent(share().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY));
        assertNull(host.search);
        assertEquals(0,reads);
        assertEquals(0,host.sends);
    }
}
