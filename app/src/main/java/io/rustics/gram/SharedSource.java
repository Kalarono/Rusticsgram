package io.rustics.gram;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.Process;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A validated reference to a single incoming document. Parsing never contacts a provider. */
final class SharedSource {
    private static final long LIMIT = 32L * 1024 * 1024;
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    private static final int OTHER_GRANTS = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
    // A provider can block indefinitely. Bound both the caller's wait and the number of such workers.
    private static final ThreadPoolExecutor PROVIDERS = new ThreadPoolExecutor(0, 2, 30,
            TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
                Thread thread = new Thread(r, "shared-document");
                thread.setDaemon(true);
                return thread;
            });

    final String mime;
    private final Uri uri;
    private final String extension;

    private SharedSource(Uri uri, String mime, String extension) {
        this.uri = uri;
        this.mime = mime;
        this.extension = extension;
    }

    static SharedSource parse(Intent intent) throws IOException {
        try {
            if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())
                    || intent.getData() != null || intent.getSelector() != null
                    || (intent.getFlags() & READ) == 0 || (intent.getFlags() & OTHER_GRANTS) != 0)
                throw invalid();
            String mime = normalize(intent.getType());
            String extension = extension(mime);
            Bundle extras = intent.getExtras();
            if (extras == null) throw invalid();
            Object stream = extras.get(Intent.EXTRA_STREAM);
            if (!(stream instanceof Uri)) throw invalid();
            // Text, subjects and referrers are ignored. Never follow nested intents or containers.
            for (String key : extras.keySet()) {
                Object value = extras.get(key);
                if (value != null && !(value instanceof Uri) && !(value instanceof CharSequence)
                        && !(value instanceof Number) && !(value instanceof Boolean)
                        && !(value instanceof Character)) throw invalid();
            }
            Uri uri = (Uri) stream;
            validateUri(uri);
            ClipData clip = intent.getClipData();
            if (clip != null) {
                if (clip.getItemCount() != 1) throw invalid();
                ClipData.Item item = clip.getItemAt(0);
                // Android may copy EXTRA_TEXT into this item. Only its URI is used.
                if (item == null || !uri.equals(item.getUri()) || item.getIntent() != null) throw invalid();
                ClipDescription description = clip.getDescription();
                if (description == null || description.getMimeTypeCount() == 0) throw invalid();
                for (int i = 0; i < description.getMimeTypeCount(); i++) {
                    String type = description.getMimeType(i);
                    if (!"text/uri-list".equalsIgnoreCase(type) && !mime.equals(normalize(type)))
                        throw invalid();
                }
            }
            return new SharedSource(uri, mime, extension);
        } catch (RuntimeException e) {
            // Includes malformed parcelables and framework failures while inspecting the intent.
            throw new IOException("Invalid shared document", e);
        }
    }

    private static IOException invalid() { return new IOException("Invalid shared document"); }

    private static String normalize(String type) throws IOException {
        if (type == null || !type.equals(type.trim())) throw invalid();
        return type.toLowerCase(Locale.US);
    }

    private static String extension(String mime) throws IOException {
        switch (mime) {
            case "image/jpeg": return "jpg";
            case "image/png": return "png";
            case "image/webp": return "webp";
            case "image/gif": return "gif";
            case "application/pdf": return "pdf";
            case "video/mp4": return "mp4";
            case "audio/mpeg": return "mp3";
            case "audio/ogg": return "ogg";
            default: throw invalid();
        }
    }

    private static void validateUri(Uri uri) throws IOException {
        String authority = uri.getEncodedAuthority();
        String path = uri.getEncodedPath();
        if (!uri.isHierarchical() || !"content".equals(uri.getScheme())
                || authority == null || !authority.matches("[A-Za-z0-9._-]+")
                || authority.startsWith(".") || authority.endsWith(".") || authority.contains("..")
                || uri.getEncodedQuery() != null || uri.getEncodedFragment() != null
                || path == null || !path.startsWith("/") || path.length() < 2)
            throw invalid();
        String lower = path.toLowerCase(Locale.US);
        // A DocumentsProvider may use the encoded path within a volume as its document ID.
        boolean documentId = path.startsWith("/document/") && path.indexOf('/', 10) < 0;
        if ((!documentId && lower.contains("%2f")) || lower.contains("%5c") || lower.contains("%25")
                || lower.contains("%3f") || lower.contains("%23")) throw invalid();
        String decoded = uri.getPath();
        if (decoded == null || decoded.indexOf('\\') >= 0 || decoded.contains("//")) throw invalid();
        for (int i = 0; i < decoded.length(); i++)
            if (Character.isISOControl(decoded.charAt(i))) throw invalid();
        for (String segment : decoded.split("/", -1))
            if (".".equals(segment) || "..".equals(segment)) throw invalid();
    }

    /** Call on a worker only, after the user has selected and confirmed the destination. */
    UploadFile prepare(Context context) throws IOException {
        if (context == null || Looper.myLooper() == Looper.getMainLooper())
            throw new IOException("Shared documents must be prepared on a worker");
        checkInterrupted();
        Job job = new Job(context.getApplicationContext());
        Future<?> future;
        try {
            future = PROVIDERS.submit(job);
        } catch (RejectedExecutionException e) {
            throw new IOException("Document providers are busy", e);
        }
        try {
            future.get(30, TimeUnit.SECONDS);
            checkInterrupted();
            return job.take();
        } catch (InterruptedException e) {
            job.abandon();
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Document preparation cancelled");
        } catch (TimeoutException e) {
            job.abandon();
            future.cancel(true);
            throw new IOException("Document provider timed out", e);
        } catch (ExecutionException e) {
            job.abandon();
            Throwable cause = e.getCause();
            if (cause instanceof DocumentFailure) cause = cause.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException("Could not read shared document", cause);
        } catch (IOException e) {
            job.abandon();
            future.cancel(true);
            throw e;
        }
    }

    private final class Job implements Runnable {
        private final Context context;
        private boolean abandoned;
        private UploadFile result;
        private File staged;

        Job(Context context) { this.context = context; }

        @Override public void run() {
            try {
                UploadFile file = copy(context, this);
                synchronized (this) {
                    if (abandoned) UploadFile.cleanup(context, file.file);
                    else result = file;
                    staged = null;
                }
            } catch (IOException e) {
                throw new DocumentFailure(e);
            }
        }

        synchronized UploadFile take() throws IOException {
            if (abandoned || result == null) throw invalid();
            UploadFile file = result;
            result = null;
            return file;
        }

        synchronized void stage(File file) throws IOException {
            if (abandoned) {
                UploadFile.cleanup(context, file);
                throw new InterruptedIOException("Document preparation cancelled");
            }
            staged = file;
        }

        synchronized void abandon() {
            abandoned = true;
            if (staged != null) {
                UploadFile.cleanup(context, staged);
                staged = null;
            }
            if (result != null) {
                UploadFile.cleanup(context, result.file);
                result = null;
            }
        }
    }

    private static final class DocumentFailure extends RuntimeException {
        DocumentFailure(IOException cause) { super(cause); }
    }

    private UploadFile copy(Context context, Job job) throws IOException {
        if (context == null) throw invalid();
        checkInterrupted();
        if (context.checkUriPermission(uri, Process.myPid(), Process.myUid(), READ)
                != PackageManager.PERMISSION_GRANTED) throw new IOException("Read grant required");
        ProviderInfo provider = context.getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
        ApplicationInfo app = provider == null ? null : provider.applicationInfo;
        if (provider == null || app == null || app.uid == Process.myUid()
                || context.getPackageName().equals(provider.packageName))
            throw new IOException("External document provider required");
        ContentResolver resolver = context.getContentResolver();
        if (!mime.equals(normalize(resolver.getType(uri)))) throw new IOException("Document type mismatch");
        checkInterrupted();
        File directory = UploadFile.newDirectory(context);
        File file = new File(directory, java.util.UUID.randomUUID().toString() + "." + extension);
        job.stage(file);
        boolean complete = false;
        try {
            byte[] header = new byte[16];
            int headerSize = 0;
            long total = 0;
            try (InputStream in = resolver.openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(file)) {
                if (in == null) throw invalid();
                byte[] buffer = new byte[8192];
                while (true) {
                    checkInterrupted();
                    int count = in.read(buffer, 0, (int) Math.min(buffer.length, LIMIT - total + 1));
                    checkInterrupted();
                    if (count < 0) break;
                    if (count == 0) throw new IOException("Document stream made no progress");
                    total += count;
                    if (total > LIMIT) throw new IOException("Document is too large");
                    int prefix = Math.min(count, header.length - headerSize);
                    if (prefix > 0) {
                        System.arraycopy(buffer, 0, header, headerSize, prefix);
                        headerSize += prefix;
                    }
                    out.write(buffer, 0, count);
                }
            }
            if (total == 0 || !signature(header, headerSize)) throw new IOException("Invalid document signature");
            checkInterrupted();
            UploadFile upload = UploadFile.restore(file, "file", 0, 0, 0);
            complete = true;
            return upload;
        } finally {
            if (!complete) UploadFile.cleanup(context, file);
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Document preparation cancelled");
    }

    private static boolean bytes(byte[] h, int n, int offset, int... expected) {
        if (n < offset + expected.length) return false;
        for (int i = 0; i < expected.length; i++)
            if ((h[offset + i] & 255) != expected[i]) return false;
        return true;
    }

    private boolean signature(byte[] h, int n) {
        switch (mime) {
            case "image/jpeg": return bytes(h, n, 0, 0xff, 0xd8, 0xff);
            case "image/png": return bytes(h, n, 0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a);
            case "image/gif": return bytes(h, n, 0, 0x47, 0x49, 0x46, 0x38, 0x37, 0x61)
                    || bytes(h, n, 0, 0x47, 0x49, 0x46, 0x38, 0x39, 0x61);
            case "image/webp": return bytes(h, n, 0, 0x52, 0x49, 0x46, 0x46)
                    && bytes(h, n, 8, 0x57, 0x45, 0x42, 0x50)
                    && (bytes(h, n, 12, 0x56, 0x50, 0x38, 0x20)
                    || bytes(h, n, 12, 0x56, 0x50, 0x38, 0x4c)
                    || bytes(h, n, 12, 0x56, 0x50, 0x38, 0x58));
            case "application/pdf": return bytes(h, n, 0, 0x25, 0x50, 0x44, 0x46, 0x2d);
            case "video/mp4": return bytes(h, n, 4, 0x66, 0x74, 0x79, 0x70) && n >= 12
                    && (bytes(h, n, 8, 0x69, 0x73, 0x6f, 0x6d)
                    || (bytes(h, n, 8, 0x69, 0x73, 0x6f) && h[11] >= '2' && h[11] <= '9')
                    || bytes(h, n, 8, 0x6d, 0x70, 0x34, 0x31)
                    || bytes(h, n, 8, 0x6d, 0x70, 0x34, 0x32)
                    || bytes(h, n, 8, 0x61, 0x76, 0x63, 0x31)
                    || bytes(h, n, 8, 0x4d, 0x34, 0x56, 0x20)
                    || bytes(h, n, 8, 0x64, 0x61, 0x73, 0x68));
            case "audio/mpeg": return bytes(h, n, 0, 0x49, 0x44, 0x33) || (n >= 3
                    && (h[0] & 255) == 255 && (h[1] & 0xe0) == 0xe0
                    && (h[1] & 0x18) != 0x08 && (h[1] & 0x06) != 0
                    && (h[2] & 0xf0) != 0xf0 && (h[2] & 0x0c) != 0x0c);
            case "audio/ogg": return bytes(h, n, 0, 0x4f, 0x67, 0x67, 0x53, 0);
            default: return false;
        }
    }
}
