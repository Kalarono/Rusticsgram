package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import static io.rustics.gram.Ui.*;

/** One picker result, one editor, then one sendMessageAlbum command. */
final class AlbumPicker {
    private static final AtomicLong TOKENS=new AtomicLong();
    private static final int MAX=10;
    private final MainActivity host;
    private final Context app;
    private final Conversation room;
    private final Ui ui;
    private final int epoch, request;
    private final long generation, reply, token;
    private final boolean photo, video;
    private boolean picking, submitted;
    private volatile boolean closed;
    private AlertDialog dialog;

    AlbumPicker(MainActivity host,Conversation room){
        this.host=host;
        this.room=room;
        app=host.getApplicationContext();
        ui=host.ui;
        epoch=host.client.epoch();
        generation=room.attachmentGeneration();
        reply=room.attachmentReply();
        photo=room.canAlbumPhoto();
        video=room.canAlbumVideo();
        token=TOKENS.incrementAndGet();
        request=0x5000+(int)(token & 0x0fff);
    }

    private boolean valid(){
        return !closed && epoch==host.client.epoch() && room.sameAttachmentContext(generation,reply);
    }

    void open(){
        if(!valid() || (!photo && !video))return;
        picking=true;
        Intent pick=new Intent(MediaStore.ACTION_PICK_IMAGES)
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,MAX)
            .putExtra(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(!photo || !video)pick.setType(photo?"image/*":"video/*");
        try{host.startActivityForResult(pick,request);return;}
        catch(ActivityNotFoundException | SecurityException ignored){}
        Intent files=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(photo && video?"*/*":photo?"image/*":"video/mp4")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(photo && video)files.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/mp4"});
        try{host.startActivityForResult(files,request);}
        catch(ActivityNotFoundException | SecurityException e){
            cancel();
            host.notice(Texts.get(R.string.ui_couldnt_open_the_file_picker));
        }
    }

    boolean choosing(){return picking;}
    void cancel(){
        closed=true;
        picking=false;
        if(dialog!=null)dialog.dismiss();
        dialog=null;
    }

    boolean result(int code,int result,Intent data){
        if(!picking || code!=request)return false;
        picking=false;
        if(result!=Activity.RESULT_OK || data==null || !valid()){cancel();return true;}
        ClipData clip=data.getClipData();
        int count=clip==null?0:clip.getItemCount();
        if(count<2 || count>MAX){
            host.notice(Texts.get(R.string.ui_select_2_to_10_photos_or_videos));
            cancel();
            return true;
        }
        ArrayList<Uri> uris=new ArrayList<>(count);
        for(int i=0;i<count;i++){
            Uri uri=clip.getItemAt(i).getUri();
            if(uri==null || !"content".equals(uri.getScheme()) || uris.contains(uri)){
                host.notice(Texts.get(R.string.ui_choose_different_files_from_the_gallery));
                cancel();
                return true;
            }
            uris.add(uri);
        }
        dialog=room.showDialog(new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_preparing_album))
            .setMessage(Texts.get(R.string.ui_1_of)+count).setNegativeButton(Texts.get(R.string.ui_cancel),(d,w)->cancel())
            .setOnCancelListener(d->cancel()));
        Media.DECODER.execute(()->prepare(uris));
        return true;
    }

    private static final class Part {
        final UploadFile upload;
        final Bitmap thumb;
        Part(UploadFile upload,Bitmap thumb){this.upload=upload;this.thumb=thumb;}
    }

    private Part read(Uri uri) throws IOException {
        String mime=app.getContentResolver().getType(uri);
        boolean movie="video/mp4".equals(mime);
        if(movie?!video:!photo || mime==null || !mime.startsWith("image/"))throw new IOException();
        UploadFile upload=UploadFile.prepare(app,uri,!movie,false);
        try{
            Bitmap thumb;
            if(movie){
                upload=videoMetadata(upload);
                thumb=videoThumbnail(upload);
            }else{
                if(upload.file.length()>10000000 || Math.max(upload.width,upload.height)>20*Math.min(upload.width,upload.height))
                    throw new IOException();
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inSampleSize=1;
                while(Math.max(upload.width,upload.height)/opts.inSampleSize>240)opts.inSampleSize*=2;
                thumb=BitmapFactory.decodeFile(upload.file.getPath(),opts);
                if(thumb==null)throw new IOException();
            }
            return new Part(upload,thumb);
        }catch(IOException | RuntimeException | OutOfMemoryError ex){
            UploadFile.discardDraft(app,upload.file);
            throw ex;
        }
    }

    // Keep originals only when they already match the MPEG-4/AVC format expected by TDLib.
    static UploadFile videoMetadata(UploadFile original) throws IOException {
        MediaExtractor extractor=new MediaExtractor();
        try{
            extractor.setDataSource(original.file.getAbsolutePath());
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat track=extractor.getTrackFormat(i);
                if(!MediaFormat.MIMETYPE_VIDEO_AVC.equals(track.getString(MediaFormat.KEY_MIME)))continue;
                int w=track.getInteger(MediaFormat.KEY_WIDTH),h=track.getInteger(MediaFormat.KEY_HEIGHT);
                long us=track.getLong(MediaFormat.KEY_DURATION);
                if(w<=0 || h<=0 || w>10000 || h>10000 || us<=0 || us>1000000L*Integer.MAX_VALUE)throw new IOException();
                if(track.containsKey(MediaFormat.KEY_ROTATION) && track.getInteger(MediaFormat.KEY_ROTATION)%180!=0){
                    int swap=w;w=h;h=swap;
                }
                return UploadFile.restore(original.file,"video",w,h,(int)((us+999999)/1000000));
            }
            throw new IOException();
        }finally{extractor.release();}
    }

    private static Bitmap videoThumbnail(UploadFile upload){
        if(Build.VERSION.SDK_INT<27)return null;
        MediaMetadataRetriever r=new MediaMetadataRetriever();
        try{
            r.setDataSource(upload.file.getAbsolutePath());
            return r.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,160,160);
        }catch(RuntimeException ignored){return null;}
        finally{try{r.release();}catch(IOException ignored){}}
    }

    private void prepare(ArrayList<Uri> uris){
        ArrayList<Part> parts=new ArrayList<>();
        try{
            for(Uri uri:uris){
                if(closed)break;
                int index=parts.size()+1;
                host.main.post(()->{if(!closed && dialog!=null)dialog.setMessage(index+Texts.get(R.string.ui_of)+uris.size());});
                parts.add(read(uri));
            }
        }catch(IOException | RuntimeException | OutOfMemoryError ex){
            int failed=parts.size()+1;
            for(Part part:parts)UploadFile.discardDraft(app,part.upload.file);
            host.main.post(()->{
                if(valid())host.notice(Texts.get(R.string.ui_couldnt_prepare_file)+failed+Texts.get(R.string.ui_choose_a_photo_or_mp4_h_264));
                cancel();
            });
            return;
        }
        host.main.post(()->{
            if(!valid()){discard(parts);cancel();return;}
            if(dialog!=null)dialog.dismiss();
            new Editor(parts).show();
        });
    }

    private void discard(ArrayList<Part> parts){
        Media.DECODER.execute(()->{for(Part part:parts)UploadFile.discardDraft(app,part.upload.file);});
    }

    private final class Editor {
        final ArrayList<Part> parts;
        final ArrayList<EditText> captions=new ArrayList<>();
        final LinearLayout rows=ui.col();
        final CheckBox silent=new CheckBox(host);

        Editor(ArrayList<Part> parts){
            this.parts=parts;
            for(int i=0;i<parts.size();i++){
                EditText caption=ui.field(Texts.get(R.string.ui_caption),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,1024);
                caption.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_ACTION_DONE);
                captions.add(caption);
            }
        }

        void show(){
            ScrollView scroll=new ScrollView(host);
            LinearLayout content=ui.col();
            ui.pad(content,14,8);
            scroll.addView(content,FILL,WRAP);
            content.addView(ui.text(Texts.get(R.string.ui_to)+room.destination(),16,ui.ink,true));
            content.addView(rows,FILL,WRAP);
            if(room.attachmentOptionsAllowed()){
                silent.setText(Texts.get(R.string.ui_silent));
                content.addView(silent);
            }
            render();
            dialog=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.ui_send_album)).setView(scroll)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_send),(d,w)->send()).create();
            dialog.setOnDismissListener(d->{
                if(!submitted)discard(parts);
                closed=true;
                dialog=null;
            });
            if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        }

        void move(int i,int to){
            if(!valid() || submitted || to<0 || to>=parts.size())return;
            java.util.Collections.swap(parts,i,to);
            java.util.Collections.swap(captions,i,to);
            render();
        }

        void remove(int i){
            if(!valid() || submitted || parts.size()<=2)return;
            UploadFile file=parts.remove(i).upload;
            captions.remove(i);
            Media.DECODER.execute(()->UploadFile.discardDraft(app,file.file));
            render();
        }

        void render(){
            rows.removeAllViews();
            for(int i=0;i<parts.size();i++){
                final int index=i;
                Part part=parts.get(i);
                UploadFile upload=part.upload;
                LinearLayout line=ui.row();
                ui.gap(rows,8);
                ImageView image=new ImageView(host);
                image.setImageBitmap(part.thumb);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setBackground(ui.rounded(ui.tint,8));
                String type=upload.duration>0?Texts.get(R.string.ui_video):Texts.get(R.string.ui_photo);
                image.setContentDescription(type+" "+(i+1));
                line.addView(image,ui.dp(48),ui.dp(48));
                String detail=upload.duration>0?upload.duration+Texts.get(R.string.ui_seconds_suffix):Formatter.formatShortFileSize(app,upload.file.length());
                TextView label=ui.text((i+1)+". "+type+"\n"+detail,13,ui.ink,false);
                ui.pad(label,6,0);
                ui.flex(line,label);
                ImageButton up=ui.icon(R.drawable.ic_back,Texts.get(R.string.ui_move_up)+(i+1),()->move(index,index-1));
                ImageButton down=ui.icon(R.drawable.ic_back,Texts.get(R.string.ui_move_down)+(i+1),()->move(index,index+1));
                ImageButton remove=ui.icon(R.drawable.ic_close,Texts.get(R.string.ui_remove)+(i+1),()->remove(index));
                up.setRotation(90);down.setRotation(270);
                up.setEnabled(i>0);down.setEnabled(i+1<parts.size());remove.setEnabled(parts.size()>2);
                for(ImageButton control:new ImageButton[]{up,down,remove}){
                    if(!control.isEnabled())control.setAlpha(0.3f);
                    line.addView(control,ui.dp(48),ui.dp(48));
                }
                rows.addView(line,FILL,WRAP);
                EditText caption=captions.get(i);
                caption.setHint(Texts.get(R.string.ui_caption_2)+(i+1));
                caption.setContentDescription(caption.getHint());
                rows.addView(caption,FILL,WRAP);
            }
        }

        void send(){
            if(!valid() || submitted)return;
            JSONArray items=new JSONArray();
            for(int i=0;i<parts.size();i++){
                UploadFile part=parts.get(i).upload;
                boolean movie=part.duration>0;
                if(movie?!room.canAlbumVideo():!room.canAlbumPhoto()){
                    host.notice(Texts.get(R.string.ui_permission_to_send_albums_has_changed));
                    return;
                }
                items.put(Native.obj("kind",movie?"video":"photo","file",part.file.getAbsolutePath(),
                    "width",part.width,"height",part.height,"duration",part.duration,
                    "caption",captions.get(i).getText().toString()));
            }
            submitted=true;
            host.cmd("album","chat",room.id,"generation",generation,"reply",reply,"epoch",epoch,
                "items",items,"token",token,"silent",silent.isChecked());
            room.afterExtraSend();
        }
    }
}
