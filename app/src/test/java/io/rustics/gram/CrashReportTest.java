package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CrashReportTest {
    @Test public void showsAnEmptyStateWhenNoReportExists() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        new CrashReport(host).show();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertEquals(host.getString(R.string.crash_report_empty),
                org.robolectric.shadow.api.Shadow.<ShadowAlertDialog>extract(dialog).getMessage().toString());
    }

    @Test public void capturesOnlySafeDiagnosticsAndDelegatesToPreviousHandler() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        int[] delegated = {0};
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> delegated[0]++);
            CrashReport.install(host.getApplication());
            RuntimeException error = new IllegalStateException("TOKEN_SECRET", new Exception("MESSAGE_SECRET"));
            error.setStackTrace(new StackTraceElement[]{
                    new StackTraceElement("CLASS_SECRET", "METHOD_SECRET", "FILE_SECRET", 123)});
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(new Thread("THREAD_SECRET"), error);
            assertEquals(1, delegated[0]);
            new CrashReport(host).show();
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            String report = org.robolectric.shadow.api.Shadow.<ShadowAlertDialog>extract(dialog).getMessage().toString();
            assertTrue(report.contains("IllegalStateException"));
            assertTrue(report.contains("Android API: 34"));
            assertFalse(report.contains("SECRET"));
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original);
        }
    }

    private static void record(Activity host, Throwable error) {
        Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {});
            CrashReport.install(host.getApplication());
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(new Thread("THREAD_SECRET"), error);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original);
        }
    }

    private static String preview(Activity host, CrashReport component) {
        component.show();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        return org.robolectric.shadow.api.Shadow.<ShadowAlertDialog>extract(dialog).getMessage().toString();
    }

    @Test public void showsKnownLocationsWithoutTrustingStackMetadata() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        IllegalArgumentException error = new IllegalArgumentException("MESSAGE_SECRET");
        error.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("io.rustics.gram.MainActivity", "onCreate", "FILE_SECRET", 123456),
                new StackTraceElement("io.rustics.gram.Conversation", "openItem", "FILE_SECRET", 999),
                new StackTraceElement("CLASS_SECRET", "METHOD_SECRET", "FILE_SECRET", 999)});
        record(host, error);
        String report = preview(host, new CrashReport(host));
        assertTrue(report.contains("MainActivity.onCreate"));
        assertTrue(report.contains("Conversation.openItem"));
        assertFalse(report.contains("SECRET"));
        assertFalse(report.contains("123456"));
    }

    @Test public void exportOpensADocumentPickerOnlyAfterPreview() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        record(host, new IllegalStateException("TOKEN_SECRET"));
        CrashReport component = new CrashReport(host);
        preview(host, component);
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        org.robolectric.shadows.ShadowActivity.IntentForResult picker =
                org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowActivity>extract(host)
                        .getNextStartedActivityForResult();
        assertNotNull(picker);
        assertEquals(5103, picker.requestCode);
        assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, picker.intent.getAction());
        assertEquals("text/plain", picker.intent.getType());
        assertFalse(component.result(123, Activity.RESULT_CANCELED, null));
        assertTrue(component.result(5103, Activity.RESULT_CANCELED, null));
    }

    @Test public void deletingRequiresConfirmationAndRemovesTheLocalReport() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        record(host, new IllegalStateException("TOKEN_SECRET"));
        CrashReport component = new CrashReport(host);
        preview(host, component);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(host.getString(R.string.crash_report_empty), preview(host, component));
    }

    @Test public void keepsTheMostRecentCrashAcrossConsecutiveWrites() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        record(host, new IllegalArgumentException("FIRST_SECRET"));
        record(host, new IllegalStateException("SECOND_SECRET"));
        String report = preview(host, new CrashReport(host));
        assertTrue(report.contains("IllegalStateException"));
        assertFalse(report.contains("IllegalArgumentException"));
        assertFalse(report.contains("SECRET"));
    }

    public static class Destination extends android.content.ContentProvider {
        static java.io.File file;
        static volatile boolean openedOnMain;
        static java.util.concurrent.CountDownLatch opened;
        @Override public boolean onCreate() { return true; }
        @Override public android.os.ParcelFileDescriptor openFile(android.net.Uri uri, String mode)
                throws java.io.FileNotFoundException {
            openedOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
            if (opened != null) opened.countDown();
            return android.os.ParcelFileDescriptor.open(file,
                    android.os.ParcelFileDescriptor.MODE_WRITE_ONLY | android.os.ParcelFileDescriptor.MODE_CREATE
                            | android.os.ParcelFileDescriptor.MODE_TRUNCATE);
        }
        @Override public android.database.Cursor query(android.net.Uri uri, String[] projection,
                String selection, String[] args, String sort) { throw new UnsupportedOperationException(); }
        @Override public String getType(android.net.Uri uri) { return "text/plain"; }
        @Override public android.net.Uri insert(android.net.Uri uri, android.content.ContentValues values) {
            throw new UnsupportedOperationException();
        }
        @Override public int delete(android.net.Uri uri, String selection, String[] args) {
            throw new UnsupportedOperationException();
        }
        @Override public int update(android.net.Uri uri, android.content.ContentValues values,
                String selection, String[] args) { throw new UnsupportedOperationException(); }
    }

    private static void requestExport() {
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
    }

    @Test public void exportsExactlyTheViewedReportToTheChosenDocument() throws Exception {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Destination.file = new java.io.File(host.getCacheDir(), "test-export.txt");
        Robolectric.setupContentProvider(Destination.class, "crash-test");
        record(host, new IllegalStateException("TOKEN_SECRET"));
        CrashReport component = new CrashReport(host);
        String viewed = preview(host, component);
        requestExport();
        android.content.Intent result = new android.content.Intent()
                .setData(android.net.Uri.parse("content://crash-test/report"));
        assertTrue(component.result(5103, Activity.RESULT_OK, result));
        long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
        int expectedBytes = viewed.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        while ((!Destination.file.exists() || Destination.file.length() != expectedBytes)
                && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(10);
        String exported = new String(java.nio.file.Files.readAllBytes(Destination.file.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(viewed, exported);
        assertFalse(exported.contains("SECRET"));
    }

    @Test public void rejectsAnExportWhenTheReportChangedWhileThePickerWasOpen() {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Destination.file = new java.io.File(host.getCacheDir(), "stale-export.txt");
        assertFalse(Destination.file.exists());
        Robolectric.setupContentProvider(Destination.class, "crash-test");
        record(host, new IllegalStateException("FIRST_SECRET"));
        CrashReport component = new CrashReport(host);
        preview(host, component);
        requestExport();
        record(host, new IllegalArgumentException("SECOND_SECRET"));
        android.content.Intent result = new android.content.Intent()
                .setData(android.net.Uri.parse("content://crash-test/report"));
        assertTrue(component.result(5103, Activity.RESULT_OK, result));
        assertFalse(Destination.file.exists());
    }

    @Test public void opensTheChosenDocumentOffTheMainThread() throws Exception {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Destination.file = new java.io.File(host.getCacheDir(), "background-export.txt");
        Destination.opened = new java.util.concurrent.CountDownLatch(1);
        Robolectric.setupContentProvider(Destination.class, "crash-test");
        record(host, new IllegalStateException("TOKEN_SECRET"));
        CrashReport component = new CrashReport(host);
        preview(host, component);
        requestExport();
        component.result(5103, Activity.RESULT_OK, new android.content.Intent()
                .setData(android.net.Uri.parse("content://crash-test/report")));
        assertTrue(Destination.opened.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(Destination.openedOnMain);
    }

    @Test public void rejectsTheOldOwnerAfterAnotherScreenShowsTheReport() throws Exception {
        Activity host = Robolectric.buildActivity(Activity.class).setup().get();
        Destination.file = new java.io.File(host.getCacheDir(), "old-owner-export.txt");
        Destination.opened = new java.util.concurrent.CountDownLatch(1);
        Robolectric.setupContentProvider(Destination.class, "crash-test");
        record(host, new IllegalStateException("TOKEN_SECRET"));
        CrashReport old = new CrashReport(host);
        preview(host, old);
        requestExport();
        preview(host, new CrashReport(host));
        old.result(5103, Activity.RESULT_OK, new android.content.Intent()
                .setData(android.net.Uri.parse("content://crash-test/report")));
        assertFalse(Destination.opened.await(1, java.util.concurrent.TimeUnit.SECONDS));
    }
}
