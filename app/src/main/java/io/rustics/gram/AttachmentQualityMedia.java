package io.rustics.gram;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.provider.OpenableColumns;
import androidx.exifinterface.media.ExifInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Reads the selected URI without changing it. All methods run off the UI thread. */
final class AttachmentQualityMedia {
    interface Check { boolean cancelled(); }
    static final class Info {
        final boolean video, audio;
        final int width,height;
        final long durationMs,bytes;
        Info(boolean video,boolean audio,int width,int height,long durationMs,long bytes){
            this.video=video;this.audio=audio;this.width=width;this.height=height;
            this.durationMs=durationMs;this.bytes=bytes;
        }
    }
    static Info inspect(Context context,Uri uri) throws IOException {
        if(uri==null || !"content".equals(uri.getScheme()))throw new IOException();
        String mime=context.getContentResolver().getType(uri);
        if(mime==null)throw new IOException();
        long bytes=-1;
        try(Cursor c=context.getContentResolver().query(uri,new String[]{OpenableColumns.SIZE},null,null,null)){
            if(c!=null && c.moveToFirst() && !c.isNull(0))bytes=c.getLong(0);
        }catch(RuntimeException ignored){}
        if(mime.startsWith("image/")){
            if(!mime.equals("image/jpeg") && !mime.equals("image/png")
                    && !mime.equals("image/heic") && !mime.equals("image/heif"))throw new IOException();
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            try(InputStream in=context.getContentResolver().openInputStream(uri)){
                if(in==null)throw new IOException();
                BitmapFactory.decodeStream(in,null,options);
            }
            if(options.outWidth<=0 || options.outHeight<=0)throw new IOException();
            int orientation=orientation(context,uri);
            boolean swap=orientation==5 || orientation==6 || orientation==7 || orientation==8;
            return new Info(false,false,swap?options.outHeight:options.outWidth,
                    swap?options.outWidth:options.outHeight,0,bytes);
        }
        if(!mime.startsWith("video/"))throw new IOException();
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(context,uri,null);
            int w=0,h=0;long duration=0;boolean audio=false;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat f=extractor.getTrackFormat(i);
                String type=f.getString(MediaFormat.KEY_MIME);
                if(type==null)continue;
                if(type.startsWith("audio/"))audio=true;
                if(type.startsWith("video/") && w==0){
                    w=f.getInteger(MediaFormat.KEY_WIDTH);h=f.getInteger(MediaFormat.KEY_HEIGHT);
                    duration=(f.getLong(MediaFormat.KEY_DURATION)+999)/1000;
                    if(f.containsKey(MediaFormat.KEY_ROTATION) && f.getInteger(MediaFormat.KEY_ROTATION)%180!=0){
                        int t=w;w=h;h=t;
                    }
                }
            }
            if(w<=0 || h<=0 || duration<=0 || duration>Integer.MAX_VALUE*1000L)throw new IOException();
            return new Info(true,audio,w,h,duration,bytes);
        }catch(RuntimeException e){throw new IOException(e);}
        finally{extractor.release();}
    }
    private static int orientation(Context context,Uri uri) throws IOException {
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException();
            try{return new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);}
            catch(IOException ignored){return 1;}
        }
    }
    static UploadFile photo(Context context,Uri uri,AttachmentQualitySpec.Profile profile,Check check) throws IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException();
            BitmapFactory.decodeStream(in,null,options);
        }
        if(options.outWidth<=0 || options.outHeight<=0 || profile.edge<=0)throw new IOException();
        int orientation=orientation(context,uri),sample=1;
        while(Math.max(options.outWidth/sample,options.outHeight/sample)>profile.edge*3/2)sample*=2;
        options.inJustDecodeBounds=false;options.inSampleSize=sample;
        Bitmap input;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){
            if(in==null)throw new IOException();
            input=BitmapFactory.decodeStream(in,null,options);
        }
        if(input==null)throw new IOException();
        Bitmap output=null;File file=null;boolean success=false;
        try{
            if(check.cancelled())throw new IOException();
            Matrix matrix=new Matrix();
            switch(orientation){
                case 2: matrix.setScale(-1,1);break;
                case 3: matrix.setRotate(180);break;
                case 4: matrix.setScale(1,-1);break;
                case 5: matrix.setRotate(90);matrix.postScale(-1,1);break;
                case 6: matrix.setRotate(90);break;
                case 7: matrix.setRotate(-90);matrix.postScale(-1,1);break;
                case 8: matrix.setRotate(-90);break;
                default: break;
            }
            RectF bounds=new RectF(0,0,input.getWidth(),input.getHeight());
            matrix.mapRect(bounds);
            float scale=Math.min(1f,profile.edge/Math.max(bounds.width(),bounds.height()));
            int w=Math.max(1,Math.round(bounds.width()*scale)),h=Math.max(1,Math.round(bounds.height()*scale));
            output=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(output);canvas.drawColor(Color.WHITE);
            matrix.postTranslate(-bounds.left,-bounds.top);matrix.postScale(scale,scale);
            canvas.drawBitmap(input,matrix,new Paint(Paint.FILTER_BITMAP_FLAG));
            file=new File(UploadFile.newDirectory(context),"photo.jpg");
            try(OutputStream out=new LimitedOutput(new FileOutputStream(file),check)){
                if(!output.compress(Bitmap.CompressFormat.JPEG,profile.jpeg,out))throw new IOException();
            }
            if(check.cancelled() || !AttachmentQualitySpec.fits(file.length()))throw new IOException();
            success=true;
            return UploadFile.restore(file,"photo",w,h,0);
        }catch(RuntimeException | OutOfMemoryError e){throw new IOException(e);}
        finally{
            input.recycle();if(output!=null)output.recycle();
            if(!success && file!=null)UploadFile.discardDraft(context,file);
        }
    }
    static UploadFile videoResult(File file,Info source) throws IOException {
        if(!AttachmentQualitySpec.fits(file.length()))throw new IOException();
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(file.getAbsolutePath());
            int w=0,h=0;long ms=0;boolean audio=false;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat f=extractor.getTrackFormat(i);String type=f.getString(MediaFormat.KEY_MIME);
                if(type==null)continue;
                if(type.startsWith("audio/"))audio=true;
                if(type.equals(MediaFormat.MIMETYPE_VIDEO_AVC)){
                    w=f.getInteger(MediaFormat.KEY_WIDTH);h=f.getInteger(MediaFormat.KEY_HEIGHT);
                    ms=(f.getLong(MediaFormat.KEY_DURATION)+999)/1000;
                    if(f.containsKey(MediaFormat.KEY_ROTATION) && f.getInteger(MediaFormat.KEY_ROTATION)%180!=0){
                        int t=w;w=h;h=t;
                    }
                }
            }
            if(w<=0 || h<=0 || ms<=0 || (source.audio && !audio)
                    || Math.abs(ms-source.durationMs)>Math.max(1000,source.durationMs/100))throw new IOException();
            return UploadFile.restore(file,"video",w,h,(int)((ms+999)/1000));
        }catch(RuntimeException e){throw new IOException(e);}
        finally{extractor.release();}
    }
    private static final class LimitedOutput extends FilterOutputStream {
        private final Check check;private long count;
        LimitedOutput(OutputStream out,Check check){super(out);this.check=check;}
        private void reserve(int n) throws IOException {
            if(check.cancelled() || count+n>AttachmentQualitySpec.LIMIT)throw new IOException();
            count+=n;
        }
        @Override public void write(int b) throws IOException {reserve(1);out.write(b);}
        @Override public void write(byte[] b,int off,int len) throws IOException {reserve(len);out.write(b,off,len);}
    }
}
