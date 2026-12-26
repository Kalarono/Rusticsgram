package io.rustics.gram;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.net.Uri;
import android.provider.OpenableColumns;
import androidx.exifinterface.media.ExifInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import org.json.JSONArray;

/** A private, bounded copy owned by the caller until cleanup. Run prepare off the main thread. */
public final class UploadFile {
    private static final long LIMIT = 32L * 1024 * 1024;
    final File file;
    final int width;
    final int height;
    int duration;

    private UploadFile(File file, int width, int height) {
        this.file = file;
        this.width = width;
        this.height = height;
    }

    static UploadFile videoNote(File file) throws IOException {
        android.media.MediaMetadataRetriever retriever=new android.media.MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            int width=Integer.parseInt(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height=Integer.parseInt(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            long ms=Long.parseLong(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION));
            if(width<=0 || width>640 || width!=height || ms<=0 || ms>60000 || file.length()==0 || file.length()>LIMIT)throw new IOException();
            UploadFile result=new UploadFile(file,width,height);
            result.duration=(int)((ms+999)/1000);
            return result;
        } catch(RuntimeException e) { throw new IOException(e); }
        finally { retriever.release(); }
    }

    static File newDirectory(Context context) throws IOException {
        File root = new File(context.getNoBackupFilesDir(), "uploads").getCanonicalFile();
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory())
            throw new IOException(Texts.get(R.string.ui_couldnt_create_the_downloads_directory));
        File dir = new File(root, UUID.randomUUID().toString());
        if (!dir.mkdir()) throw new IOException(Texts.get(R.string.ui_couldnt_create_download_directory));
        return dir;
    }

    static UploadFile prepare(Context context, Uri uri, boolean photo, boolean story) throws IOException {
        if (uri == null || !"content".equals(uri.getScheme()))
            throw new IOException(Texts.get(R.string.ui_only_files_from_the_app_are_supported));
        ContentResolver resolver = context.getContentResolver();
        File dir = newDirectory(context);
        File source = new File(dir, ".source");
        File target = null;
        boolean success = false;
        try {
            String name = photo ? "photo.jpg" : safeName(displayName(resolver, uri));
            target = new File(dir, name);
            try (InputStream input = resolver.openInputStream(uri);
                 OutputStream output = new FileOutputStream(source)) {
                if (input == null) throw new IOException(Texts.get(R.string.ui_file_unavailable));
                copyLimited(input, output);
            }
            if (source.length() == 0) throw new IOException(Texts.get(R.string.ui_file_is_empty));
            int width = 0, height = 0;
            if (photo) {
                Bitmap result = renderPhoto(source, story);
                try {
                    width = result.getWidth();
                    height = result.getHeight();
                    try (OutputStream output = new FileOutputStream(target)) {
                        if (!result.compress(Bitmap.CompressFormat.JPEG, 88, output))
                            throw new IOException(Texts.get(R.string.ui_couldnt_save_the_photo));
                    }
                } finally { result.recycle(); }
                if (!source.delete()) throw new IOException(Texts.get(R.string.ui_couldnt_delete_source_photo));
            } else if (!source.renameTo(target)) {
                throw new IOException(Texts.get(R.string.ui_couldnt_save_the_file_2));
            }
            success = true;
            return new UploadFile(target, width, height);
        } catch (SecurityException | OutOfMemoryError e) {
            throw new IOException(Texts.get(R.string.ui_couldnt_read_file), e);
        } finally {
            if (!success) {
                source.delete();
                if (target != null) target.delete();
                dir.delete();
            }
        }
    }

    static String safeName(String name) {
        if (name == null) return "file";
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < name.length() && safe.length() < 80;) {
            int c = name.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == '_' || c == ' ')
                safe.appendCodePoint(c);
            else safe.append('_');
        }
        String value = safe.toString().trim();
        while (value.startsWith(".")) value = value.substring(1);
        return value.isEmpty() ? "file" : value;
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (RuntimeException ignored) { }
        return "file";
    }

    static void copyLimited(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        while ((n = input.read(buffer)) != -1) {
            total += n;
            if (total > LIMIT) throw new IOException(Texts.get(R.string.ui_file_exceeds_32_mib));
            output.write(buffer, 0, n);
        }
    }

    private static Bitmap renderPhoto(File source, boolean story) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(source.getAbsolutePath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0)
            throw new IOException(Texts.get(R.string.ui_invalid_image_format));
        int orientation;
        try {
            orientation = new ExifInterface(source.getAbsolutePath())
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) { orientation = ExifInterface.ORIENTATION_NORMAL; }
        int max = story ? 1920 : 1600;
        int sample = 1;
        while (Math.max(options.outWidth / sample, options.outHeight / sample) > max * 3 / 2)
            sample *= 2;
        options.inJustDecodeBounds = false;
        options.inSampleSize = sample;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeFile(source.getAbsolutePath(), options);
        if (decoded == null) throw new IOException(Texts.get(R.string.ui_couldnt_decode_the_photo));
        try {
            Matrix matrix = new Matrix();
            switch (orientation) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
                case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
                case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(-90); matrix.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(-90); break;
                default: break;
            }
            // Draw the EXIF transform straight into the output, avoiding a second full-size copy.
            android.graphics.RectF bounds = new android.graphics.RectF(0,0,decoded.getWidth(),decoded.getHeight());
            matrix.mapRect(bounds);
            int w = Math.round(bounds.width()), h = Math.round(bounds.height());
            float scale = story ? Math.min(1080f / w, 1920f / h) : Math.min(1f, 1600f / Math.max(w, h));
            int sw = Math.max(1, Math.round(w * scale)), sh = Math.max(1, Math.round(h * scale));
            Bitmap result = Bitmap.createBitmap(story ? 1080 : sw, story ? 1920 : sh, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            canvas.drawColor(story ? Color.rgb(24, 24, 24) : Color.WHITE);
            float left = (result.getWidth() - sw) / 2f, top = (result.getHeight() - sh) / 2f;
            matrix.postTranslate(-bounds.left,-bounds.top);
            matrix.postScale((float)sw/w,(float)sh/h);
            matrix.postTranslate(left,top);
            canvas.drawBitmap(decoded,matrix,new Paint(Paint.FILTER_BITMAP_FLAG));
            return result;
        } finally {
            decoded.recycle();
        }
    }

    private static boolean owned(Context context, File file) throws IOException {
        if (file == null || !file.getAbsoluteFile().equals(file.getCanonicalFile())) return false;
        File dir = file.getParentFile();
        if (dir == null || !new File(context.getNoBackupFilesDir(), "uploads").getCanonicalFile()
                .equals(dir.getParentFile())) return false;
        try { return UUID.fromString(dir.getName()).toString().equals(dir.getName()); }
        catch (IllegalArgumentException ex) { return false; }
    }

    // A durable marker separates a confirmed send from a recording or unfinished picker.
    // Created on the transport thread before passing the local path to TDLib.
    static synchronized boolean mark(Context context, File file, int account) {
        try {
            return account>=1 && account<=3 && owned(context,file) && file.isFile()
                    && !pending(file)
                    && new File(file.getParentFile(),".pending-"+account).createNewFile();
        } catch (IOException | SecurityException ex) { return false; }
    }

    static synchronized boolean markAlbum(Context context, JSONArray items, int account) {
        if(items==null || items.length()<2 || items.length()>10)return false;
        // A replay, a missing part or a file owned by another profile must not
        // transfer ownership of the rest of the draft to TDLib.
        int marked=0;
        for(;marked<items.length();marked++){
            if(items.optJSONObject(marked)==null)break;
            File file=new File(items.optJSONObject(marked).optString("file"));
            if(file.length()<=0 || file.length()>LIMIT || pending(file) || !mark(context,file,account))break;
        }
        if(marked==items.length())return true;
        for(int i=0;i<marked;i++)reclaim(context,new File(items.optJSONObject(i).optString("file")),account);
        return false;
    }

    static synchronized void discardAlbum(Context context, JSONArray items){
        if(items!=null)for(int i=0;i<items.length();i++){
            if(items.optJSONObject(i)!=null)discardDraft(context,new File(items.optJSONObject(i).optString("file")));
        }
    }

    // A rejected scheduled upload belongs to the composer again. Only its
    // original account may remove the marker and make an explicit retry possible.
    static synchronized boolean reclaim(Context context, File file, int account) {
        try {
            return account>=1 && account<=3 && owned(context,file) && file.isFile()
                    && !file.getName().startsWith(".pending-")
                    && owner(file.getParentFile().listFiles())==account
                    && new File(file.getParentFile(),".pending-"+account).delete();
        } catch (IOException | SecurityException ex) { return false; }
    }

    static UploadFile restore(File file, String kind, int width, int height, int duration) {
        UploadFile upload=new UploadFile(file,width,height);
        if("videoNote".equals(kind) || "video".equals(kind))upload.duration=duration;
        return upload;
    }

    static synchronized JSONArray recover(Context context, int account, boolean coldStart) {
        JSONArray pending=new JSONArray();
        long cutoff=System.currentTimeMillis()-7L*24*60*60*1000;
        try {
            File root=new File(context.getNoBackupFilesDir(),"uploads").getCanonicalFile();
            File[] dirs=root.listFiles();
            if(dirs==null)return pending;
            for(File dir:dirs){
                if(!dir.isDirectory() || !owned(context,new File(dir,".source")))continue;
                File[] files=dir.listFiles();
                if(files==null)continue;
                int accountOwner=owner(files);
                // Ambiguous or malformed markers cannot authorize recovery or deletion.
                if(accountOwner<0)continue;
                File marker=accountOwner==0?null:new File(dir,".pending-"+accountOwner);
                // Never sweep another account, or an active picker on an account change.
                if(marker==null && !coldStart)continue;
                if(marker!=null && !marker.getName().equals(".pending-"+account))continue;
                for(File item:files){
                    if(item.equals(marker) || !item.isFile() || !owned(context,item))continue;
                    if(marker==null)item.delete();
                    else pending.put(Native.obj("path",item.getPath(),"stale",marker.lastModified()>0 && marker.lastModified()<cutoff));
                }
                if(marker!=null && files.length==1)marker.delete();
                dir.delete(); // succeeds for empty directories only
            }
        } catch(IOException | SecurityException ignored) { /* retry on next open */ }
        return pending;
    }

    private static int owner(File[] files){
        if(files==null)return -1;
        int owner=0;
        for(File item:files){
            if(!item.getName().startsWith(".pending-"))continue;
            if(owner!=0 || !item.isFile())return -1;
            try{
                if(!item.getAbsoluteFile().equals(item.getCanonicalFile()))return -1;
            }catch(IOException | SecurityException ex){return -1;}
            for(int i=1;i<=3;i++)if(item.getName().equals(".pending-"+i))owner=i;
            if(owner==0)return -1;
        }
        return owner;
    }

    private static boolean pending(File file){
        return file==null || file.getParentFile()==null || owner(file.getParentFile().listFiles())!=0;
    }

    static synchronized void discardDraft(Context context, File file) {
        if(!pending(file))cleanup(context,file);
    }

    static synchronized void cleanup(Context context, File file) {
        try {
            if(!owned(context,file) || file.getName().startsWith(".pending-"))return;
            File dir=file.getParentFile();
            if(owner(dir.listFiles())<0)return;
            if(file.exists() && (!file.isFile() || !file.delete()))return;
            for(int i=1;i<=3;i++)new File(dir,".pending-"+i).delete();
            dir.delete();
        } catch (IOException | SecurityException ignored) { }
    }
}
