package io.rustics.gram;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import androidx.exifinterface.media.ExifInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.Robolectric;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UploadFileTest {
    private Context context;
    private File source;
    private final List<File> copies = new ArrayList<>();
    private static File providerFile;
    private static final Uri URI = Uri.parse("content://upload-test/item");

    public static class Provider extends ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME});
            cursor.addRow(new String[]{"../../report.txt"});
            return cursor;
        }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
            return ParcelFileDescriptor.open(providerFile, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public String getType(Uri uri) { return "application/octet-stream"; }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            throw new UnsupportedOperationException();
        }
    }

    @Before public void setup() throws Exception {
        context = RuntimeEnvironment.getApplication();
        source = File.createTempFile("upload-test-", ".tmp", context.getCacheDir());
        providerFile = source;
        Robolectric.setupContentProvider(Provider.class, "upload-test");
    }

    @After public void tearDown() {
        for (File file : copies) UploadFile.cleanup(context, file);
        if (source != null) source.delete();
        providerFile = null;
    }

    private UploadFile prepare(boolean photo, boolean story) throws IOException {
        UploadFile upload = UploadFile.prepare(context, URI, photo, story);
        copies.add(upload.file);
        return upload;
    }

    @Test public void namesAndCleanupAreConfined() throws Exception {
        assertEquals("file", UploadFile.safeName(".."));
        String name = UploadFile.safeName("../../a" + (char) 0 + "/b.txt");
        assertFalse(name.contains("/"));
        assertFalse(name.indexOf(0) >= 0);
        assertFalse(name.startsWith("."));
        assertTrue(UploadFile.safeName("x".repeat(500)).length() <= 80);
        try (FileOutputStream out = new FileOutputStream(source)) { out.write(42); }
        UploadFile upload = prepare(false, false);
        assertEquals(1, upload.file.length());
        assertEquals(0, upload.width);
        UploadFile.cleanup(context, source);
        assertTrue(source.exists());
        File parent = upload.file.getParentFile();
        UploadFile.cleanup(context, upload.file);
        assertFalse("Expected cleanup of "+upload.file+" (canonical "+upload.file.getCanonicalPath()+")",upload.file.exists());
        assertFalse(parent.exists());
    }

    @Test public void albumMarkersBelongToOneAccountAndNeverPartiallyCommit() throws Exception {
        try(FileOutputStream file=new FileOutputStream(source)){file.write(1);}
        File a=prepare(false,false).file;
        File b=prepare(false,false).file;
        File other=prepare(false,false).file;
        assertTrue(UploadFile.mark(context,other,2));
        org.json.JSONArray items=new org.json.JSONArray()
            .put(Native.obj("file",a.getPath())).put(Native.obj("file",other.getPath()));
        assertFalse(UploadFile.markAlbum(context,items,1));
        assertEquals(0,UploadFile.recover(context,1,false).length());
        assertEquals(1,UploadFile.recover(context,2,false).length());
        items.put(1,Native.obj("file",a.getPath()));
        assertFalse(UploadFile.markAlbum(context,items,1));
        assertEquals(0,UploadFile.recover(context,1,false).length());
        items.put(1,Native.obj("file",b.getPath()));
        assertTrue(UploadFile.markAlbum(context,items,1));
        assertFalse(UploadFile.markAlbum(context,items,1));
        assertFalse(UploadFile.markAlbum(context,items,2));
        UploadFile.discardDraft(context,a);
        UploadFile.discardDraft(context,b);
        assertTrue(a.isFile() && b.isFile());
        assertEquals(2,UploadFile.recover(context,1,true).length());
        assertEquals(1,UploadFile.recover(context,2,true).length());
    }

    @Test public void aConfirmedUploadCannotBeClaimedByAnotherAccount() throws Exception {
        try(FileOutputStream out=new FileOutputStream(source)){out.write(42);}
        File file=prepare(false,false).file;
        assertTrue(UploadFile.mark(context,file,1));
        assertFalse("A confirmed file must keep its original account",UploadFile.mark(context,file,2));
        assertFalse(UploadFile.reclaim(context,file,2));
        assertEquals(file.getPath(),UploadFile.recover(context,1,false).getJSONObject(0).getString("path"));
        assertEquals(0,UploadFile.recover(context,2,false).length());
    }

    @Test public void ambiguousLegacyUploadIsNotRecoveredOrReclaimedByEitherAccount() throws Exception {
        try(FileOutputStream out=new FileOutputStream(source)){out.write(42);}
        File file=prepare(false,false).file;
        assertTrue(UploadFile.mark(context,file,1));
        File secondMarker=new File(file.getParentFile(),".pending-2");
        assertTrue(secondMarker.createNewFile()); // State left by an older version.
        try {
            assertEquals(0,UploadFile.recover(context,1,true).length());
            assertEquals(0,UploadFile.recover(context,2,true).length());
            assertFalse(UploadFile.reclaim(context,file,1));
            assertFalse(UploadFile.reclaim(context,file,2));
            UploadFile.cleanup(context,file);
            assertTrue(file.isFile());
            assertTrue(secondMarker.isFile());
            assertTrue(new File(file.getParentFile(),".pending-1").isFile());
        } finally {
            secondMarker.delete();
        }
    }

    @Test public void discardingADraftCannotDeleteAConcurrentlyConfirmedUpload() throws Exception {
        try(FileOutputStream out=new FileOutputStream(source)){out.write(42);}
        File file=prepare(false,false).file;
        CountDownLatch snapshot=new CountDownLatch(1), resume=new CountDownLatch(1);
        CountDownLatch marking=new CountDownLatch(1), marked=new CountDownLatch(1);
        AtomicBoolean first=new AtomicBoolean(true);
        File delayedDirectory=new File(file.getParent()) {
            @Override public File[] listFiles() {
                File[] files=super.listFiles();
                if(first.compareAndSet(true,false)){
                    snapshot.countDown();
                    try {
                        if(!resume.await(5,TimeUnit.SECONDS))throw new IllegalStateException("Timed out");
                    } catch(InterruptedException ex){
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                }
                return files;
            }
        };
        File delayedFile=new File(file.getPath()) {
            @Override public File getParentFile() { return delayedDirectory; }
        };
        ExecutorService threads=Executors.newFixedThreadPool(2);
        try {
            Future<?> discard=threads.submit(()->UploadFile.discardDraft(context,delayedFile));
            assertTrue(snapshot.await(5,TimeUnit.SECONDS));
            Future<Boolean> mark=threads.submit(()->{
                marking.countDown();
                try{return UploadFile.mark(context,file,1);}
                finally{marked.countDown();}
            });
            assertTrue(marking.await(5,TimeUnit.SECONDS));
            marked.await(1,TimeUnit.SECONDS);
            resume.countDown();
            discard.get(5,TimeUnit.SECONDS);
            if(mark.get(5,TimeUnit.SECONDS)){
                assertTrue("A confirmed file must survive draft cleanup",file.isFile());
                assertEquals(1,UploadFile.recover(context,1,false).length());
            }
        } finally {
            resume.countDown();
            threads.shutdownNow();
        }
    }

    @Test public void rejectsWrongSchemeAndOversizedStream() throws Exception {
        try {
            UploadFile.prepare(context, Uri.parse("file:///tmp/file"), false, false);
            fail("file scheme accepted");
        } catch (IOException expected) { }
        InputStreamOfZeros input = new InputStreamOfZeros(32L * 1024 * 1024 + 1);
        try {
            UploadFile.copyLimited(input, new OutputStream() {
                @Override public void write(int b) { }
                @Override public void write(byte[] b, int off, int len) { }
            });
            fail("oversized input accepted");
        } catch (IOException expected) { }
    }

    private static class InputStreamOfZeros extends java.io.InputStream {
        private long remaining;
        InputStreamOfZeros(long size) { remaining = size; }
        @Override public int read() { if (remaining == 0) return -1; remaining--; return 0; }
        @Override public int read(byte[] b, int off, int len) {
            if (remaining == 0) return -1;
            int n = (int) Math.min(remaining, len);
            remaining -= n;
            return n;
        }
    }

    @Test public void rotatesPhotoAndProducesFixedStoryWithoutExif() throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888);
        try (FileOutputStream out = new FileOutputStream(source)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out));
        }
        bitmap.recycle();
        ExifInterface exif = new ExifInterface(source.getAbsolutePath());
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, "6");
        exif.saveAttributes();
        UploadFile photo = prepare(true, false);
        assertEquals(40, photo.width);
        assertEquals(80, photo.height);
        ExifInterface stripped = new ExifInterface(photo.file.getAbsolutePath());
        assertEquals(ExifInterface.ORIENTATION_UNDEFINED,
                stripped.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED));
        UploadFile story = prepare(true, true);
        assertEquals(1080, story.width);
        assertEquals(1920, story.height);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(story.file.getAbsolutePath(), bounds);
        assertEquals(1080, bounds.outWidth);
        assertEquals(1920, bounds.outHeight);
    }

    @Test public void coldStartCleansDraftsButIsolatesConfirmedSends() throws Exception {
        try(FileOutputStream out=new FileOutputStream(source)){out.write(42);}
        File abandoned=prepare(false,false).file;
        File sent=prepare(false,false).file;
        File other=new File(UploadFile.newDirectory(context),"voice.ogg");
        assertTrue(other.createNewFile());
        copies.add(other);
        assertTrue(UploadFile.mark(context,sent,1));
        assertTrue(UploadFile.mark(context,other,2));
        assertFalse(UploadFile.mark(context,source,1));
        assertFalse(UploadFile.mark(context,sent,1));
        UploadFile.discardDraft(context,sent);
        assertTrue(sent.isFile());
        assertEquals(1,UploadFile.recover(context,1,false).length());
        assertTrue(abandoned.exists());
        org.json.JSONArray first=UploadFile.recover(context,1,true);
        assertEquals(1,first.length());
        assertEquals(sent.getPath(),first.getJSONObject(0).getString("path"));
        assertFalse(first.getJSONObject(0).getBoolean("stale"));
        assertFalse(abandoned.exists());
        assertTrue(sent.isFile());
        assertTrue(other.isFile());
        File marker=new File(other.getParentFile(),".pending-2");
        assertTrue(marker.setLastModified(System.currentTimeMillis()-8L*24*60*60*1000));
        org.json.JSONArray second=UploadFile.recover(context,2,false);
        assertEquals(1,second.length());
        assertTrue(second.getJSONObject(0).getBoolean("stale"));
        assertTrue(other.isFile());
        UploadFile.cleanup(context,other);
        assertFalse(other.getParentFile().exists());
        assertTrue(sent.isFile());
        assertTrue(source.isFile());
    }

    @Test public void invalidPhotoFails() throws Exception {
        try (FileOutputStream out = new FileOutputStream(source)) { out.write(new byte[]{1, 2, 3}); }
        try { prepare(true, false); fail("invalid image accepted"); }
        catch (IOException expected) { }
    }
}
