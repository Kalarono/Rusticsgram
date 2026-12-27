package io.rustics.gram;

import android.app.AlertDialog;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class SettingsTransferTest {
    @Test public void menuOffersImportAndExport() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        try {
            new SettingsTransfer(controller.get()).show();
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertEquals(2,dialog.getListView().getAdapter().getCount());
            assertEquals(Texts.get(R.string.transfer_settings_export),dialog.getListView().getAdapter().getItem(0));
            assertEquals(Texts.get(R.string.transfer_settings_import),dialog.getListView().getAdapter().getItem(1));
        } finally { controller.pause().stop().destroy(); }
    }

    @Test public void exportOpensSystemDocumentCreator() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        try {
            ScreenTest.OfflineActivity host=controller.get();
            new SettingsTransfer(host).show();
            ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
            org.robolectric.shadows.ShadowActivity.IntentForResult launch=
                    org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivityForResult();
            assertNotNull(launch);
            assertEquals(5101,launch.requestCode);
            assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT,launch.intent.getAction());
            assertEquals("application/json",launch.intent.getType());
            assertTrue(launch.intent.getBooleanExtra(android.content.Intent.EXTRA_LOCAL_ONLY,false));
        } finally { controller.pause().stop().destroy(); }
    }
    public static class Host extends ScreenTest.OfflineActivity {
        String notice;
        boolean recreated;
        @Override public void recreate() { recreated=true; }
        @Override void notice(String text) { notice=text; }
    }

    @org.junit.Rule public org.junit.rules.TemporaryFolder temporary=new org.junit.rules.TemporaryFolder();

    private void document(String text) throws Exception {
        Documents.file=temporary.newFile();
        java.nio.file.Files.write(Documents.file.toPath(),text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static class Documents extends android.content.ContentProvider {
        static java.io.File file;
        @Override public boolean onCreate(){return true;}
        @Override public android.os.ParcelFileDescriptor openFile(android.net.Uri uri,String mode)
                throws java.io.FileNotFoundException {
            if("/missing".equals(uri.getPath()))throw new java.io.FileNotFoundException();
            return android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.parseMode(mode));
        }
        @Override public android.database.Cursor query(android.net.Uri u,String[] p,String s,String[] a,String o){return null;}
        @Override public String getType(android.net.Uri u){return "application/json";}
        @Override public android.net.Uri insert(android.net.Uri u,android.content.ContentValues v){return null;}
        @Override public int delete(android.net.Uri u,String s,String[] a){return 0;}
        @Override public int update(android.net.Uri u,android.content.ContentValues v,String s,String[] a){return 0;}
    }
    @Test public void rejectsUnknownFieldsFromSelectedDocument() throws Exception {
        document("{\"format\":\"rusticsgram.settings\",\"version\":1,\"interface\":{\"session\":\"secret\"}}");
        rejectedImport("settings");
    }

    @Test public void refusesToApplyAnOversizedButOtherwiseValidFile() throws Exception {
        char[] spaces=new char[8192];
        java.util.Arrays.fill(spaces,' ');
        document(validDocument()+new String(spaces));
        rejectedImport("settings");
    }

    @Test public void reportsAnUnavailableDocumentWithoutApplyingSettings() throws Exception {
        document(validDocument());
        rejectedImport("missing");
    }

    private void rejectedImport(String path) throws Exception {
        org.robolectric.Robolectric.setupContentProvider(Documents.class,"transfer-test");
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        try {
            Host host=controller.get();
            SettingsTransfer transfer=new SettingsTransfer(host);
            transfer.show();
            ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,1,1);
            assertTrue(transfer.result(5102,android.app.Activity.RESULT_OK,
                    new android.content.Intent().setData(android.net.Uri.parse("content://transfer-test/"+path))));
            for(int i=0;i<200 && host.notice==null;i++){
                Thread.sleep(10);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
            }
            assertEquals(Texts.get(R.string.transfer_settings_error),host.notice);
            assertFalse(host.recreated);
            assertFalse(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).isShown());
        } finally { controller.pause().stop().destroy(); }
    }
    private static String validDocument() {
        return "{\"format\":\"rusticsgram.settings\",\"version\":1,\"interface\":{"
                +"\"ui.language\":\"ru\",\"theme\":\"dark\",\"ui.scale\":110,\"chat.textSize\":2,"
                +"\"chat.pattern\":false,\"accessibility.highContrast\":true,\"accessibility.reduceMotion\":true,"
                +"\"chat.openUnread\":false,\"markdown\":false}}";
    }

    @Test public void confirmsBeforeApplyingInterfaceAndPreservesOtherPreferences() throws Exception {
        org.robolectric.Robolectric.setupContentProvider(Documents.class,"transfer-test");
        document(validDocument());

        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        try {
            Host host=controller.get();
            android.content.SharedPreferences prefs=AppSettings.preferences(host);
            prefs.edit().putString("theme","light").putString("unrelated","keep").commit();
            SettingsTransfer transfer=new SettingsTransfer(host);
            transfer.show();
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            menu.getListView().performItemClick(null,1,1);
            transfer.result(5102,android.app.Activity.RESULT_OK,
                    new android.content.Intent().setData(android.net.Uri.parse("content://transfer-test/settings")));
            AlertDialog confirm=null;
            for(int i=0;i<200;i++){
                Thread.sleep(10);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
                AlertDialog latest=ShadowAlertDialog.getLatestAlertDialog();
                if(latest!=menu && latest!=null && latest.isShowing()) { confirm=latest; break; }
            }
            assertNotNull("notice="+host.notice,confirm);
            assertEquals("light",prefs.getString("theme",""));
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            assertEquals("dark",prefs.getString("theme",""));
            assertEquals(110,prefs.getInt("ui.scale",0));
            assertEquals("keep",prefs.getString("unrelated",""));
            assertTrue(host.recreated);
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void exportContainsOnlyAllowedSettingsAndVerifiesTheDocument() throws Exception {
        org.robolectric.Robolectric.setupContentProvider(Documents.class,"transfer-test");
        document("");
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        try {
            Host host=controller.get();
            AppSettings.preferences(host).edit().putString("push.token","secret-marker")
                    .putString("proxy.secret","secret-marker").putString("message","secret-marker").commit();
            SettingsTransfer transfer=new SettingsTransfer(host);
            transfer.show();
            ShadowAlertDialog.getLatestAlertDialog().getListView().performItemClick(null,0,0);
            transfer.result(5101,android.app.Activity.RESULT_OK,
                    new android.content.Intent().setData(android.net.Uri.parse("content://transfer-test/settings")));
            for(int i=0;i<200 && host.notice==null;i++){
                Thread.sleep(10);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
            }
            assertEquals(Texts.get(R.string.transfer_settings_exported),host.notice);
            String exported=new String(java.nio.file.Files.readAllBytes(Documents.file.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(exported.contains("\"ui.scale\""));
            assertFalse(exported.contains("secret-marker"));
            assertFalse(exported.contains("push.token"));
            assertFalse(exported.contains("proxy.secret"));
        } finally { controller.pause().stop().destroy(); }
    }
    @Test public void importsOnlyLimitsForTheConfirmedProfile() throws Exception {
        org.robolectric.Robolectric.setupContentProvider(Documents.class,"transfer-test");
        String base=validDocument();
        document(base.substring(0,base.length()-1)+",\"downloadLimits\":{\"wifi\":1048576,\"mobile\":10485760}}");
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host host=controller.get();
        int slot=host.client.slot(), epoch=host.client.epoch();
        try {
            org.robolectric.util.ReflectionHelpers.setField(host.client,"slot",1);
            org.robolectric.util.ReflectionHelpers.setField(host.client,"epoch",10);
            AutoDownload.clear(host,1);
            host.downloads.account(123);
            android.content.SharedPreferences prefs=host.getSharedPreferences("auto_download",0);
            prefs.edit().putInt("slot.1.wifi.types",3).putInt("slot.1.mobile.types",0).commit();
            SettingsTransfer transfer=new SettingsTransfer(host);
            transfer.show();
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            menu.getListView().performItemClick(null,1,1);
            transfer.result(5102,android.app.Activity.RESULT_OK,
                    new android.content.Intent().setData(android.net.Uri.parse("content://transfer-test/settings")));
            AlertDialog confirm=null;
            for(int i=0;i<200;i++){
                Thread.sleep(10);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
                AlertDialog latest=ShadowAlertDialog.getLatestAlertDialog();
                if(latest!=menu && latest!=null && latest.isShowing()) { confirm=latest; break; }
            }
            assertNotNull(confirm);
            assertFalse(prefs.contains("slot.1.wifi.size"));
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            assertEquals(1048576,prefs.getInt("slot.1.wifi.size",0));
            assertEquals(10485760,prefs.getInt("slot.1.mobile.size",0));
            assertEquals(3,prefs.getInt("slot.1.wifi.types",-1));
            assertEquals(0,prefs.getInt("slot.1.mobile.types",-1));
        } finally {
            host.downloads.account(0);
            AutoDownload.clear(host,1);
            org.robolectric.util.ReflectionHelpers.setField(host.client,"slot",slot);
            org.robolectric.util.ReflectionHelpers.setField(host.client,"epoch",epoch);
            controller.pause().stop().destroy();
        }
    }
    @Test public void rejectsConfirmationAfterTheProfileChanges() throws Exception {
        org.robolectric.Robolectric.setupContentProvider(Documents.class,"transfer-test");
        document(validDocument());
        ActivityController<Host> controller=Robolectric.buildActivity(Host.class).setup();
        Host host=controller.get();
        int slot=host.client.slot(), epoch=host.client.epoch();
        try {
            android.content.SharedPreferences prefs=AppSettings.preferences(host);
            prefs.edit().putString("theme","light").commit();
            SettingsTransfer transfer=new SettingsTransfer(host);
            transfer.show();
            AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
            menu.getListView().performItemClick(null,1,1);
            transfer.result(5102,android.app.Activity.RESULT_OK,
                    new android.content.Intent().setData(android.net.Uri.parse("content://transfer-test/settings")));
            AlertDialog confirm=null;
            for(int i=0;i<200;i++){
                Thread.sleep(10);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
                AlertDialog latest=ShadowAlertDialog.getLatestAlertDialog();
                if(latest!=menu && latest!=null && latest.isShowing()) { confirm=latest; break; }
            }
            assertNotNull(confirm);
            org.robolectric.util.ReflectionHelpers.setField(host.client,"epoch",epoch+1);
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            assertEquals("light",prefs.getString("theme",""));
            assertEquals(Texts.get(R.string.transfer_settings_stale),host.notice);
            assertFalse(host.recreated);
        } finally {
            org.robolectric.util.ReflectionHelpers.setField(host.client,"slot",slot);
            org.robolectric.util.ReflectionHelpers.setField(host.client,"epoch",epoch);
            controller.pause().stop().destroy();
        }
    }}
