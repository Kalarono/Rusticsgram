package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.SystemClock;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.io.IOException;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import org.json.JSONObject;
import static io.rustics.gram.Ui.*;

/** A selection belongs to one screen and account. A picker result never sends anything. */
final class Attachments {
    private static final int PHOTO=101, FILE=102, STORY=103, SAVE=104, VIDEO=105, CAMERA=106;
    private final MainActivity host;
    private final Context app;
    private final Ui ui;
    private Conversation room;
    private int generation, epoch, picker;
    private long owner, checkToken;
    private AlertDialog dialog;
    private JSONObject document;
    private Uri destination;
    private long exportTicket;
    private Runnable cancelVideo;
    private File videoInput, videoOutput;
    private AlbumPicker album;
    Attachments(MainActivity host){
        this.host=host;
        app=host.getApplicationContext();
        ui=host.ui;
    }
    void offer(Conversation target){
        if(!host.canAttach(target))return;
        long opened=target.attachmentGeneration(), reply=target.attachmentReply();
        int account=host.client.epoch();
        boolean limited=target.mediaOnly();
        String[] labels=choices(target).keySet().toArray(new String[0]);
        if(labels.length==0)return;
        target.showDialog(new AlertDialog.Builder(host).setTitle(limited?Texts.get(R.string.ui_available_attachments):Texts.get(R.string.ui_attachments))
            .setItems(labels,(d,i)->{
                if(account!=host.client.epoch() || !target.sameAttachmentContext(opened,reply))return;
                Runnable current=choices(target).get(labels[i]);
                if(current!=null)current.run();
            }));
    }
    private LinkedHashMap<String,Runnable> choices(Conversation target){
        boolean limited=target.mediaOnly();
        LinkedHashMap<String,Runnable> items=new LinkedHashMap<>();
        if(target.canUpload("photo"))items.put(Texts.get(R.string.ui_compressed_photo),()->choose(PHOTO,target,0));
        if(target.canUpload("file"))items.put(Texts.get(R.string.ui_send_as_file),()->choose(FILE,target,0));
        if(!limited)items.put(Texts.get(R.string.ui_recent_stickers),()->host.cmd("stickers"));
        if(target.canUpload("videoNote")){
            items.put(Texts.get(R.string.ui_choose_video_message),()->choose(VIDEO,target,0));
            items.put(Texts.get(R.string.ui_record_video_message),()->choose(CAMERA,target,0));
        }
        if(!limited)items.put(Texts.get(R.string.ui_sticker_packs),()->host.cmd("stickerSets","chat",target.id));
        if(limited && target.canUpload("voice"))items.put(Texts.get(R.string.ui_record_voice_message),()->host.microphone(0));
        if(target.canAlbumPhoto() || target.canAlbumVideo())items.put(Texts.get(R.string.ui_album),()->{
            reset();
            album=new AlbumPicker(host,target);
            album.open();
        });
        if(target.canSendPoll())items.put(Texts.get(R.string.ui_poll),()->Polls.compose(host,target));
        if(!limited && target.attachmentOptionsAllowed()){
            items.put(Texts.get(R.string.ui_contact),()->MessageCards.compose(host,target,false));
            items.put(Texts.get(R.string.ui_location),()->MessageCards.compose(host,target,true));
        }
        return items;
    }
    boolean albumResult(int code,int result,Intent data){return album!=null && album.result(code,result,data);}
    void checkStory(){
        if(!host.canAttach(null))return;
        checkToken=SystemClock.elapsedRealtimeNanos();
        host.cmd("checkStory","token",checkToken);
    }
    void storyAllowed(JSONObject e){
        if(checkToken==0 || e.optLong("token")!=checkToken || !host.canAttach(null))return;
        checkToken=0;
        if(e.optLong("owner")>0)choose(STORY,null,e.optLong("owner"));
    }
    private void choose(int code,Conversation target,long author){
        reset();
        room=target;
        owner=author;
        epoch=host.client.epoch();
        picker=code;
        Intent intent=code==CAMERA ? new Intent(android.provider.MediaStore.ACTION_VIDEO_CAPTURE)
                .putExtra(android.provider.MediaStore.EXTRA_DURATION_LIMIT,60)
                .putExtra(android.provider.MediaStore.EXTRA_SIZE_LIMIT,32L*1024*1024)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(code==FILE?"*/*":code==VIDEO?"video/*":"image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(code==PHOTO || code==STORY){
            Intent photoPicker=new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {host.startActivityForResult(photoPicker,code);return;}
            catch(android.content.ActivityNotFoundException | SecurityException ignored){}
        }
        try {host.startActivityForResult(intent,code);}
        catch(android.content.ActivityNotFoundException | SecurityException ex){
            reset();
            host.notice(Texts.get(R.string.ui_couldnt_open_the_file_picker));
        }
    }
    void pause(){
        checkToken=0;
        // The system picker temporarily stops our Activity.
        if(picker==0 && (album==null || !album.choosing()))reset();
    }
    void reset(){
        generation++;
        if(album!=null){album.cancel();album=null;}
        if(cancelVideo!=null){cancelVideo.run();cancelVideo=null;}
        if(videoInput!=null){discardFile(videoInput);videoInput=null;}
        if(videoOutput!=null){discardFile(videoOutput);videoOutput=null;}
        room=null;
        owner=checkToken=0;
        picker=0;
        document=null;
        destination=null;
        exportTicket=0;
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    private boolean valid(int ticket){
        return generation==ticket && epoch==host.client.epoch() && host.canAttach(room);
    }
    void result(int code,Uri uri){
        if(picker==0 || picker!=code)return;
        picker=0;
        int ticket=generation;
        if(code==SAVE){
            if(uri==null || !"content".equals(uri.getScheme()) || document==null ||
                    epoch!=host.client.epoch()){reset();return;}
            destination=uri;
            JSONObject src=document.optJSONObject("source");
            exportTicket=SystemClock.elapsedRealtimeNanos();
            host.cmd("export","chat",src.optLong("chat"),"id",src.optLong("message"),
                "file",src.optLong("file"),"ticket",exportTicket);
            return;
        }
        if(uri==null || !valid(ticket)){
            boolean camera=code==CAMERA && uri==null;
            reset();
            if(camera)host.notice(Texts.get(R.string.ui_recording_was_canceled_or_the_camera_returned));
            return;
        }
        dialog=new AlertDialog.Builder(host).setMessage(Texts.get(R.string.ui_preparing_attachment))
                .setNegativeButton(Texts.get(R.string.ui_cancel),(d,w)->reset()).setOnCancelListener(d->reset()).show();
        Media.DECODER.execute(()->{
            UploadFile upload=null;
            try {
                upload=UploadFile.prepare(app,uri,code!=FILE && code!=VIDEO && code!=CAMERA,code==STORY);
                if(code==VIDEO || code==CAMERA){
                    UploadFile input=upload;
                    host.main.post(()->encodeVideo(ticket,input));
                    return;
                }
                Bitmap preview=null;
                if(code!=FILE){
                    BitmapFactory.Options opts=new BitmapFactory.Options();
                    opts.inSampleSize=4;
                    preview=BitmapFactory.decodeFile(upload.file.getPath(),opts);
                    if(preview==null)throw new IOException();
                }
                UploadFile chosen=upload;
                String size=Formatter.formatFileSize(app,chosen.file.length());
                Bitmap thumbnail=preview;
                host.main.post(()->confirm(ticket,chosen,thumbnail,size));
            }catch(IOException | RuntimeException | OutOfMemoryError ex){
                if(upload!=null)UploadFile.cleanup(app,upload.file);
                host.main.post(()->{
                    if(ticket!=generation)return;
                    reset();
                    host.notice(Texts.get(R.string.ui_couldnt_prepare_attachment_check_the_format_and));
                });
            }
        });
    }
    void save(JSONObject event,Conversation target){
        reset();
        room=target;
        epoch=host.client.epoch();
        picker=SAVE;
        document=event;
        String name=UploadFile.safeName(event.optJSONObject("source").optString("name"));
        Intent create=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,name);
        try {host.startActivityForResult(create,SAVE);}
        catch(android.content.ActivityNotFoundException | SecurityException ex){
            reset();host.notice(Texts.get(R.string.ui_couldnt_open_the_folder_picker));
        }
    }
    void exportFile(long ticket){
        if(document==null || destination==null || ticket!=exportTicket || ticket==0 ||
                epoch!=host.client.epoch())return;
        File file=new File(document.optString("path"));
        Uri to=destination;
        File files=new File(app.getNoBackupFilesDir(),"account-"+host.client.slot()+"/files");
        reset();
        int current=generation;
        Media.DECODER.execute(()->{
            boolean ok=false;
            try{
                if(!file.getCanonicalPath().startsWith(files.getCanonicalPath()+File.separator) ||
                        !file.isFile() || file.length()>32L*1024*1024)throw new IOException();
                try(FileInputStream in=new FileInputStream(file);
                    OutputStream out=app.getContentResolver().openOutputStream(to,"w")){
                    if(out==null)throw new IOException();
                    UploadFile.copyLimited(in,out);
                }
                ok=true;
            }catch(IOException | RuntimeException ignored){}
            String text=ok?Texts.get(R.string.ui_file_saved):Texts.get(R.string.ui_couldnt_save_the_file);
            host.main.post(()->{if(generation==current)host.notice(text);});
        });
    }
    private void discard(UploadFile upload){
        Media.DECODER.execute(()->UploadFile.cleanup(app,upload.file));
    }
    private void discardFile(File file){ Media.DECODER.execute(()->UploadFile.cleanup(app,file)); }
    private void encodeVideo(int ticket,UploadFile input){
        if(!valid(ticket)){discard(input);return;}
        try {
            videoInput=input.file;
            videoOutput=new File(UploadFile.newDirectory(app),"video-note.mp4");
            File output=videoOutput;
            cancelVideo=VideoNoteEncoder.encode(app,input.file,output,ok->{
                if(ticket==generation)cancelVideo=null;
                if(videoInput==input.file)videoInput=null;
                discard(input);
                if(!valid(ticket) || !ok){
                    if(videoOutput==output)videoOutput=null;
                    discardFile(output);
                    if(ticket==generation){reset();host.notice(Texts.get(R.string.ui_couldnt_prepare_the_video_message_up_to));}
                    return;
                }
                Media.DECODER.execute(()->{
                    try {
                        UploadFile prepared=UploadFile.videoNote(output);
                        android.media.MediaMetadataRetriever r=new android.media.MediaMetadataRetriever();
                        Bitmap preview;
                        try {r.setDataSource(output.getPath());preview=r.getFrameAtTime(0);}
                        finally {r.release();}
                        Bitmap image=preview;
                        host.main.post(()->{ if(videoOutput==output)videoOutput=null; confirm(ticket,prepared,image,Formatter.formatFileSize(app,output.length())); });
                    } catch(Exception e){host.main.post(()->{if(videoOutput==output)videoOutput=null;discardFile(output);if(ticket==generation){reset();host.notice(Texts.get(R.string.ui_couldnt_prepare_video_message));}});}
                });
            });
        } catch(IOException | RuntimeException e){reset();host.notice(Texts.get(R.string.ui_couldnt_prepare_video_message));}
    }
    boolean retry(Conversation target,JSONObject event,File file){
        if(picker!=0 || dialog!=null || cancelVideo!=null || videoOutput!=null)return false;
        reset();
        room=target;
        epoch=host.client.epoch();
        UploadFile upload=UploadFile.restore(file,event.optString("kind"),event.optInt("width"),
            event.optInt("height"),event.optInt("duration"));
        confirm(generation,upload,null,Formatter.formatFileSize(app,file.length()),event.optString("caption"));
        return true;
    }
    private void confirm(int ticket,UploadFile upload,Bitmap preview,String size){
        confirm(ticket,upload,preview,size,"");
    }
    private void confirm(int ticket,UploadFile upload,Bitmap preview,String size,String initialCaption){
        if(!valid(ticket)){
            if(ticket==generation)reset();
            discard(upload);
            return;
        }
        if(dialog!=null)dialog.dismiss();
        boolean story=room==null;
        ScrollView scroll=new ScrollView(host);
        LinearLayout form=ui.col();
        ui.pad(form,22,12);
        scroll.addView(form,FILL,WRAP);
        String destination=story?Texts.get(R.string.ui_my_contacts_24_hours):Texts.get(R.string.ui_to)+room.destination();
        form.addView(ui.text(destination,16,ui.ink,true));
        ui.gap(form,10);
        if(preview!=null){
            ImageView image=new ImageView(host);
            image.setImageBitmap(preview);
            image.setScaleType(upload.duration>0?ImageView.ScaleType.CENTER_CROP:ImageView.ScaleType.FIT_CENTER);
            if(upload.duration>0){
                image.setOutlineProvider(new android.view.ViewOutlineProvider(){
                    @Override public void getOutline(android.view.View view,android.graphics.Outline outline){outline.setOval(0,0,view.getWidth(),view.getHeight());}
                });
                image.setClipToOutline(true);
                LinearLayout.LayoutParams circle=new LinearLayout.LayoutParams(ui.dp(180),ui.dp(180));
                circle.gravity=android.view.Gravity.CENTER_HORIZONTAL;
                form.addView(image,circle);
            } else form.addView(image,FILL,ui.dp(story?260:180));
        }
        form.addView(ui.text((upload.duration>0?Texts.get(R.string.ui_video_message)+upload.duration+Texts.get(R.string.ui_seconds_suffix):preview==null?upload.file.getName():Texts.get(R.string.ui_photo))+" · "+size,14,ui.muted,false));
        if(upload.duration>0)form.addView(ui.text(Texts.get(R.string.ui_cropped_to_a_circle_from_the_center),13,ui.muted,false));
        ui.gap(form,12);
        EditText caption=ui.field(Texts.get(R.string.ui_caption),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,story?200:1024);
        caption.setText(initialCaption);
        caption.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_ACTION_DONE);
        form.addView(caption,FILL,WRAP);
        if(upload.duration>0)caption.setVisibility(android.view.View.GONE);
        boolean[] submitted={false};
        Conversation target=room;
        long openedGeneration=story?0:target.attachmentGeneration();
        long openedReply=story?0:target.attachmentReply();
        String kind=upload.duration>0?"videoNote":upload.width>0?"photo":"file";
        SchedulePicker.Delivery send=(silent,when)->{
            if(!valid(ticket) || submitted[0] || (!story && !target.sameAttachmentContext(openedGeneration,openedReply)))return;
            if(!story && !target.canUpload(kind)){host.notice(Texts.get(R.string.ui_this_attachment_type_is_no_longer_available));return;}
            submitted[0]=true;
            String text=caption.getText().toString();
            if(story)host.cmd("postStory","owner",owner,"file",upload.file.getPath(),"caption",text);
            else if(upload.duration>0)target.sendVideoNote(upload,silent,when);
            else target.sendFile(upload,text,silent,when);
        };
        AlertDialog.Builder builder=new AlertDialog.Builder(host).setTitle(story?Texts.get(R.string.ui_new_story):Texts.get(R.string.ui_send_attachment))
                .setView(scroll).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(story?Texts.get(R.string.ui_publish):Texts.get(R.string.ui_send),(d,w)->send.send(false,null));
        if(!story && target.attachmentOptionsAllowed())builder.setNeutralButton(Texts.get(R.string.ui_more),null);
        dialog=builder.create();
        dialog.setOnDismissListener(d->{
            if(!submitted[0])discard(upload);
            if(dialog==d){dialog=null;room=null;owner=0;generation++;}
        });
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        if(!story && target.attachmentOptionsAllowed()){
            AlertDialog previewDialog=dialog;
            previewDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                String text=caption.getText().toString();
                SchedulePicker.Guard guard=()->valid(ticket) && !submitted[0] && dialog==previewDialog
                    && target.canUpload(kind)
                    && target.sameAttachmentContext(openedGeneration,openedReply)
                    && text.contentEquals(caption.getText());
                if(!guard.valid())return;
                SchedulePicker.options(host,guard,(silent,when)->{
                    send.send(silent,when);
                    previewDialog.dismiss();
                });
            });
        }
    }
}
