package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import android.os.Build;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/** Keeps at most one locally generated, allowlisted Java crash report. */
public final class CrashReport {
    private static final int REQUEST = 5103;
    private static final int MAX_BYTES = 8192;
    private static final String END = "\n[End of report]\n";
    private final Activity host;
    private volatile long generation;
    private volatile String viewed;
    private static Pending pending;
    private static volatile WeakReference<CrashReport> active = new WeakReference<>(null);

    private static final class Pending {
        final WeakReference<CrashReport> owner;
        final long generation;
        final String report;
        Pending(CrashReport owner, long generation, String report) {
            this.owner = new WeakReference<>(owner);
            this.generation = generation;
            this.report = report;
        }
    }

    public static void install(Application context) {
        try {
            Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            if (previous instanceof Handler) return;
            File directory = context.getNoBackupFilesDir();
            if (directory != null) {
                Thread.setDefaultUncaughtExceptionHandler(new Handler(new File(directory, "java-crash-report.txt"), previous));
            }
        } catch (Throwable ignored) {
            // Diagnostics must never prevent application startup.
        }
    }

    private static final class Handler implements Thread.UncaughtExceptionHandler {
        private final File file;
        private final Thread.UncaughtExceptionHandler previous;
        private final AtomicBoolean writing = new AtomicBoolean();

        Handler(File file, Thread.UncaughtExceptionHandler previous) {
            this.file = file;
            this.previous = previous;
        }

        @Override public void uncaughtException(Thread thread, Throwable error) {
            try {
                if (writing.compareAndSet(false, true)) {
                    try {
                        save(file, describe(error));
                    } finally {
                        writing.set(false);
                    }
                }
            } catch (Throwable ignored) {
                // Always delegate, including after allocation or disk failures.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
            }
        }
    }

    private static String describe(Throwable error) {
        StringBuilder report = new StringBuilder("Rusticsgram Java crash report\n");
        report.append("App version code: ").append(BuildConfig.VERSION_CODE).append('\n');
        report.append("Android API: ").append(Build.VERSION.SDK_INT).append('\n');
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'", Locale.US);
        date.setTimeZone(TimeZone.getTimeZone("UTC"));
        report.append("Time: ").append(date.format(new Date())).append('\n');
        for (int depth = 0; error != null && depth < 4; depth++) {
            report.append(depth == 0 ? "Exception: " : "Cause: ").append(category(error)).append('\n');
            StackTraceElement[] frames = error.getStackTrace();
            if (frames != null) {
                int count = 0;
                int examined = 0;
                for (StackTraceElement frame : frames) {
                    if (++examined > 64 || count >= 12) break;
                    if (frame == null) continue;
                    String safe = safeFrame(frame);
                    if (safe != null) {
                        report.append("  at ").append(safe).append('\n');
                        count++;
                    }
                }
            }
            Throwable cause = error.getCause();
            if (cause == error) break;
            error = cause;
        }
        return report.toString();
    }

    private static String category(Throwable error) {
        Class<?> type = error.getClass();
        if (type == NullPointerException.class) return "NullPointerException";
        if (type == IllegalStateException.class) return "IllegalStateException";
        if (type == IllegalArgumentException.class) return "IllegalArgumentException";
        if (type == IndexOutOfBoundsException.class) return "IndexOutOfBoundsException";
        if (type == SecurityException.class) return "SecurityException";
        if (type == OutOfMemoryError.class) return "OutOfMemoryError";
        if (type == StackOverflowError.class) return "StackOverflowError";
        if (type == java.io.IOException.class) return "IOException";
        if (type == RuntimeException.class) return "RuntimeException";
        return "Other";
    }

    private static String safeFrame(StackTraceElement frame) {
        String type = frame.getClassName();
        String method = frame.getMethodName();
        if ("io.rustics.gram.MainActivity".equals(type)) {
            if ("onCreate".equals(method)) return "MainActivity.onCreate";
            if ("onPause".equals(method)) return "MainActivity.onPause";
            if ("onDestroy".equals(method)) return "MainActivity.onDestroy";
            if ("onActivityResult".equals(method)) return "MainActivity.onActivityResult";
            if ("onEvent".equals(method)) return "MainActivity.onEvent";
            if ("connect".equals(method)) return "MainActivity.connect";
        }
        if ("io.rustics.gram.Conversation".equals(type)) {
            if ("openItem".equals(method)) return "Conversation.openItem";
            if ("chatMenu".equals(method)) return "Conversation.chatMenu";
            if ("actions".equals(method)) return "Conversation.actions";
            if ("openSharedMedia".equals(method)) return "Conversation.openSharedMedia";
        }
        if ("io.rustics.gram.Native".equals(type)) {
            if ("start".equals(method)) return "Native.start";
            if ("ensureRunning".equals(method)) return "Native.ensureRunning";
        }
        if ("io.rustics.gram.AppSettings".equals(type) && "show".equals(method)) return "AppSettings.show";
        if ("io.rustics.gram.RusticsApp".equals(type) && "onCreate".equals(method)) {
            return "RusticsApp.onCreate";
        }
        return null;
    }

    private static void save(File file, String report) {
        // A complete footer lets readers reject interrupted writes without
        // relying on a rename during the crash handler.
        byte[] bytes = (report + END).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) return;
        try (FileOutputStream out = new FileOutputStream(file, false)) {
            out.write(bytes);
        } catch (Exception ignored) {
            // The previous uncaught handler still runs.
        }
    }
    private static File file(Activity host) {
        File directory = host.getNoBackupFilesDir();
        return directory == null ? null : new File(directory, "java-crash-report.txt");
    }

    private static String read(Activity host) {
        File file = file(host);
        if (file == null) return null;
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (bytes.size() + n > MAX_BYTES) return null;
                bytes.write(buffer, 0, n);
            }
            String report = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            if (!report.startsWith("Rusticsgram Java crash report\n") || !report.endsWith(END)) return null;
            return report.substring(0, report.length() - END.length());
        } catch (Exception ignored) {
            return null;
        }
    }

    public CrashReport(Activity host) { this.host = host; }

    public void show() {
        active = new WeakReference<>(this);
        long current = ++generation;
        viewed = read(host);
        AlertDialog.Builder dialog = new AlertDialog.Builder(host).setTitle(R.string.crash_report_title);
        if (viewed == null) {
            dialog.setMessage(R.string.crash_report_empty).setPositiveButton(R.string.crash_report_close, null);
        } else {
            dialog.setMessage(viewed)
                    .setPositiveButton(R.string.crash_report_export, (d, which) -> export(current))
                    .setNegativeButton(R.string.crash_report_close, null)
                    .setNeutralButton(R.string.crash_report_delete, (d, which) -> confirmDelete(current));
        }
        dialog.show();
    }

    private void confirmDelete(long current) {
        if (current != generation || viewed == null) return;
        new AlertDialog.Builder(host).setTitle(R.string.crash_report_delete)
                .setMessage(R.string.crash_report_delete_confirm)
                .setNegativeButton(R.string.crash_report_close, null)
                .setPositiveButton(R.string.crash_report_delete, (dialog, which) -> {
                    if (current != generation || viewed == null || !viewed.equals(read(host))) return;
                    ++generation;
                    viewed = null;
                    File reportFile = file(host);
                    if (reportFile != null) reportFile.delete();
                    notice(read(host) == null ? R.string.crash_report_deleted : R.string.crash_report_delete_failed);
                }).show();
    }

    private void notice(int message) {
        Toast.makeText(host, message, Toast.LENGTH_SHORT).show();
    }

    private void export(long current) {
        if (current != generation || viewed == null || !viewed.equals(read(host))) return;
        // A request code can be reused only after its result is consumed. This also
        // prevents an old picker result from being assigned to a newer preview.
        if (pending != null) {
            notice(R.string.crash_report_busy);
            return;
        }
        Pending request = new Pending(this, current, viewed);
        pending = request;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "rusticsgram-crash-report.txt");
        try {
            host.startActivityForResult(intent, REQUEST);
        } catch (RuntimeException e) {
            if (pending == request) pending = null;
            notice(R.string.crash_report_export_failed);
        }
    }

    public boolean result(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST) return false;
        Pending request = pending;
        pending = null;
        if (request == null || request.owner.get() != this || request.generation != generation
                || resultCode != Activity.RESULT_OK) return true;
        if (data == null) return true;
        Uri uri;
        try {
            uri = data.getData();
        } catch (RuntimeException ignored) {
            return true;
        }
        if (uri == null || !"content".equals(uri.getScheme())) return true;
        android.content.ContentResolver resolver = host.getApplicationContext().getContentResolver();
        WeakReference<CrashReport> owner = new WeakReference<>(this);
        new Thread(() -> writeDocument(owner, request.generation, request.report, resolver, uri),
                "crash-report-export").start();
        return true;
    }

    private static boolean current(WeakReference<CrashReport> owner, long generation, String report) {
        CrashReport component = owner.get();
        return component != null && active.get() == component
                && !component.host.isFinishing() && !component.host.isDestroyed()
                && component.generation == generation && report.equals(component.viewed);
    }

    private static boolean currentDocument(WeakReference<CrashReport> owner, long generation, String report) {
        CrashReport component = owner.get();
        return current(owner, generation, report) && component != null && report.equals(read(component.host));
    }

    private static void writeDocument(WeakReference<CrashReport> owner, long generation, String report,
                                      android.content.ContentResolver resolver, Uri uri) {
        if (!currentDocument(owner, generation, report)) return;
        int message;
        try (OutputStream out = resolver.openOutputStream(uri, "wt")) {
            if (out == null) throw new java.io.IOException();
            if (!currentDocument(owner, generation, report)) return;
            out.write(report.getBytes(StandardCharsets.UTF_8));
            message = R.string.crash_report_exported;
        } catch (Exception ignored) {
            message = R.string.crash_report_export_failed;
        }
        final int notification = message;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            if (current(owner, generation, report)) {
                CrashReport component = owner.get();
                if (component != null && component.host.hasWindowFocus()) component.notice(notification);
            }
        });
    }
}
