package io.rustics.gram;

import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.concurrent.FutureTask;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SharedSourceTest {
    private static final Uri URI = Uri.parse("content://external-test/item");
    private static final byte[] PDF = "%PDF-1.7\nexample".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static File source;
    private static String providerMime;
    private static int opens;
    private Context context;
    private boolean granted;
    private int checkedUid;

    public static class Provider extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return providerMime; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
            opens++;
            return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
        @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
    }

    @Before public void setup() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        context = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public int checkUriPermission(Uri uri, int pid, int uid, int flags) {
                checkedUid = uid;
                return granted && URI.equals(uri) && flags == Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
            }
        };
        source = File.createTempFile("shared-source-", ".tmp", app.getCacheDir());
        write(PDF);
        providerMime = "application/pdf";
        opens = 0;
        granted = false;
        Robolectric.setupContentProvider(Provider.class, "external-test");
        ProviderInfo info = new ProviderInfo();
        info.name = Provider.class.getName();
        info.authority = "external-test";
        info.packageName = "external.test";
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = info.packageName;
        info.applicationInfo.uid = Process.myUid() + 10000;
        ((ShadowPackageManager) Shadow.extract(app.getPackageManager())).addOrUpdateProvider(info);
    }

    @After public void teardown() { if (source != null) source.delete(); }

    private static void write(byte[] bytes) throws IOException {
        try (FileOutputStream out = new FileOutputStream(source)) { out.write(bytes); }
    }

    private Intent intent() {
        return new Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, URI).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private UploadFile prepare(Intent intent) throws Exception {
        SharedSource shared = SharedSource.parse(intent);
        FutureTask<UploadFile> task = new FutureTask<>(() -> shared.prepare(context));
        new Thread(task, "shared-test-worker").start();
        try { return task.get(); }
        catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
            throw e;
        }
    }

    private void rejected(Intent intent) throws Exception {
        try { UploadFile f = prepare(intent); UploadFile.cleanup(context, f.file); fail("accepted"); }
        catch (IOException expected) { }
    }

    @Test public void copiesOnlyAfterGrantAndUsesDocument() throws Exception {
        rejected(intent());
        assertEquals(0, opens);
        assertEquals(Process.myUid(), checkedUid);
        granted = true;
        UploadFile f = prepare(intent().putExtra(Intent.EXTRA_TEXT, "ignored caption"));
        try {
            assertEquals(PDF.length, f.file.length());
            assertEquals(0, f.width);
            assertEquals(0, f.height);
            assertEquals(1, opens);
        } finally { UploadFile.cleanup(context, f.file); }
    }

    @Test public void rejectsAmbiguousAndUnsafeIntentsWithoutOpening() throws Exception {
        granted = true;
        rejected(new Intent(intent()).setAction(Intent.ACTION_SEND_MULTIPLE));
        rejected(new Intent(intent()).putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///tmp/x")));
        rejected(new Intent(intent()).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://10@external-test/item")));
        rejected(new Intent(intent()).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://external-test/item?secret=x")));
        Intent conflict = intent();
        conflict.setClipData(ClipData.newRawUri("other", Uri.parse("content://external-test/other")));
        rejected(conflict);
        assertEquals(0, opens);
    }

    @Test public void acceptsStandardDocumentIdsAndIgnoresAndroidCaptionCopies() throws Exception {
        Uri document=Uri.parse("content://external-test/document/primary%3ADownload%2Fpaper.pdf");
        Intent request=intent().putExtra(Intent.EXTRA_STREAM,document);
        assertEquals("application/pdf",SharedSource.parse(request).mime);
        ClipData data=new ClipData("paper",new String[]{"application/pdf"},
                new ClipData.Item("not a caption",null,null,document));
        request.setClipData(data);
        assertEquals("application/pdf",SharedSource.parse(request).mime);
        assertEquals(0,opens);
        for(String encoded:new String[]{"primary%3ADownload%2F..%2Frestricted","primary%3ADownload%2F%2Ffile"}){
            Intent unsafe=intent().putExtra(Intent.EXTRA_STREAM,Uri.parse("content://external-test/document/"+encoded));
            assertThrows(IOException.class,()->SharedSource.parse(unsafe));
        }
    }

    @Test public void rejectsWrongMimeAndEmptyOrInvalidContent() throws Exception {
        granted = true;
        providerMime = "image/png";
        rejected(intent());
        providerMime = "application/pdf";
        write(new byte[0]);
        rejected(intent());
        write("not a PDF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        rejected(intent());
    }

    @Test public void supportsOnlyDocumentedSignatures() throws Exception {
        granted = true;
        String[] types = {"image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf",
                "video/mp4", "audio/mpeg", "audio/ogg"};
        String[] headers = {"ffd8ff", "89504e470d0a1a0a", "52494646000000005745425056503820",
                "474946383961", "255044462d", "000000186674797069736f6d", "494433", "4f67675300"};
        for (int i = 0; i < types.length; i++) {
            byte[] data = new byte[headers[i].length() / 2];
            for (int j = 0; j < data.length; j++)
                data[j] = (byte) Integer.parseInt(headers[i].substring(j * 2, j * 2 + 2), 16);
            write(data);
            providerMime = types[i];
            Intent request = intent().setType(types[i]);
            request.setClipData(ClipData.newRawUri("document", URI));
            UploadFile file = prepare(request);
            try { assertArrayEquals(data, Files.readAllBytes(file.file.toPath())); }
            finally { UploadFile.cleanup(context, file.file); }
            write(new byte[]{1, 2, 3});
            rejected(request);
        }
    }

    @Test public void limitsActualBytesAndCleansPartialCopy() throws Exception {
        granted = true;
        try (RandomAccessFile file = new RandomAccessFile(source, "rw")) {
            file.setLength(32L * 1024 * 1024 + 1);
        }
        rejected(intent());
        File uploads = new File(context.getNoBackupFilesDir(), "uploads");
        String[] children = uploads.list();
        assertTrue(children == null || children.length == 0);
    }

    @Test public void rejectsUnsafeFlagsExtrasAndOwnProvider() throws Exception {
        granted = true;
        rejected(new Intent(intent()).setFlags(0));
        rejected(new Intent(intent()).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION));
        rejected(new Intent(intent()).addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
        rejected(new Intent(intent()).putExtra(Intent.EXTRA_INTENT, new Intent(Intent.ACTION_VIEW)));
        rejected(new Intent(intent()).setType("*/*"));
        ProviderInfo info = context.getPackageManager().resolveContentProvider("external-test", 0);
        assertNotNull(info);
        info.applicationInfo.uid = Process.myUid();
        rejected(intent());
        assertEquals(0, opens);
    }

    @Test public void parsingDoesNotContactProviderAndCancellationDoesNotOpen() throws Exception {
        granted = true;
        SharedSource shared = SharedSource.parse(intent());
        assertEquals("application/pdf", shared.mime);
        assertEquals(0, opens);
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            Thread.currentThread().interrupt();
            try { shared.prepare(context); return false; }
            catch (IOException expected) { return true; }
        });
        new Thread(task).start();
        assertTrue(task.get());
        assertEquals(0, opens);
    }
}
