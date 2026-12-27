package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.text.format.Formatter;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;

/** Single attachment quality selection. All entry points and Transformer calls use the main thread. */
@UnstableApi
final class AttachmentQuality {
    interface Sender { void send(UploadFile upload,String caption); }
    private static final int REQUEST=0x6a00;
    private final MainActivity host;
    private final Conversation room;
    private final Sender sender;
    private final int epoch;
    private final long generation,reply,topic,owner;
    private boolean picking,closed;
    private volatile int serial;
    private AlertDialog dialog;
    private Uri uri;
    private AttachmentQualityMedia.Info info;
    private AttachmentQualitySpec.Profile selected=AttachmentQualitySpec.Profile.BALANCED;
    private UploadFile prepared;
    private File exporting;
    private Transformer transformer;
    private String caption="";

    AttachmentQuality(MainActivity host,Conversation room,Sender sender){
        this.host=host;this.room=room;this.sender=sender;
        epoch=host.client.epoch();generation=room.attachmentGeneration();reply=room.attachmentReply();
        topic=room.attachmentTopic();owner=host.currentUser;
    }
    private String text(int id){return Texts.get(id);}
    private boolean valid(){
        return !closed && epoch==host.client.epoch() && room.sameAttachmentContext(generation,reply)
                && owner==host.currentUser && topic==room.attachmentTopic() && room.attachmentOptionsAllowed();
    }
    static String title(Conversation room){
        return Texts.get(!room.canAlbumVideo()?R.string.attachment_quality_photo:
                !room.canAlbumPhoto()?R.string.attachment_quality_video:R.string.attachment_quality_title);
    }
    void open(){
        if(!valid() || (!room.canAlbumPhoto() && !room.canAlbumVideo() && !room.canUpload("file")))return;
        picking=true;
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(room.canAlbumPhoto() && room.canAlbumVideo())
            pick.setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/*"});
        else pick.setType(room.canAlbumPhoto()?"image/*":"video/*");
        try{host.startActivityForResult(pick,REQUEST);}
        catch(ActivityNotFoundException | SecurityException e){
            cancel();host.notice(text(R.string.attachment_quality_picker_error));
        }
    }
    boolean choosing(){return picking;}
    boolean result(int requestCode,int resultCode,Intent data){
        if(!picking || requestCode!=REQUEST)return false;
        picking=false;
        if(!valid() || resultCode!=Activity.RESULT_OK || data==null || data.getData()==null){cancel();return true;}
        uri=data.getData();
        working();
        int job=++serial;
        Media.DECODER.execute(()->{
            try{
                AttachmentQualityMedia.Info found=AttachmentQualityMedia.inspect(host.getApplicationContext(),uri);
                host.main.post(()->{
                    if(!current(job))return;
                    info=found;
                    if(!allowed(AttachmentQualitySpec.Profile.BALANCED) && !allowed(AttachmentQualitySpec.Profile.ORIGINAL)){
                        denied();return;
                    }
                    if(!allowed(selected))selected=AttachmentQualitySpec.Profile.ORIGINAL;
                    profiles();
                });
            }catch(IOException | RuntimeException | OutOfMemoryError e){host.main.post(()->failure(job));}
        });
        return true;
    }
    private boolean current(int job){return job==serial && valid();}
    private boolean allowed(AttachmentQualitySpec.Profile p){
        if(info==null)return false;
        return p==AttachmentQualitySpec.Profile.ORIGINAL?room.canUpload("file")
                :(info.video?room.canAlbumVideo():room.canAlbumPhoto());
    }
    private void closeDialog(){
        if(dialog!=null){dialog.dismiss();dialog=null;}
    }
    private void show(AlertDialog.Builder builder){
        closeDialog();
        dialog=room.showDialog(builder);
        dialog.setOnCancelListener(d->cancel());
    }
    private void working(){
        show(new AlertDialog.Builder(host).setTitle(text(R.string.attachment_quality_title))
                .setMessage(text(R.string.attachment_quality_preparing))
                .setNegativeButton(text(R.string.attachment_quality_cancel),(d,w)->cancel()));
    }
    private String label(AttachmentQualitySpec.Profile p){
        int id=p==AttachmentQualitySpec.Profile.ECONOMY?R.string.attachment_quality_economy:
                p==AttachmentQualitySpec.Profile.BALANCED?R.string.attachment_quality_balanced:R.string.attachment_quality_original;
        return text(id);
    }
    private String size(long bytes){
        return bytes>0?Formatter.formatShortFileSize(host,bytes):text(R.string.attachment_quality_unknown);
    }
    private long estimate(AttachmentQualitySpec.Profile p){
        if(p==AttachmentQualitySpec.Profile.ORIGINAL)return AttachmentQualitySpec.estimateOriginal(info.bytes);
        return info.video?AttachmentQualitySpec.videoBytes(info.durationMs,p)
                :AttachmentQualitySpec.photoBytes(info.width,info.height,p);
    }
    private void profiles(){
        if(!valid()){cancel();return;}
        ArrayList<AttachmentQualitySpec.Profile> options=new ArrayList<>();
        for(AttachmentQualitySpec.Profile p:AttachmentQualitySpec.Profile.values())if(allowed(p))options.add(p);
        if(options.isEmpty()){denied();return;}
        String[] labels=new String[options.size()];
        for(int i=0;i<labels.length;i++){
            AttachmentQualitySpec.Profile p=options.get(i);
            long bytes=estimate(p);
            labels[i]=label(p)+"\n"+(p==AttachmentQualitySpec.Profile.ORIGINAL?size(bytes):
                    text(R.string.attachment_quality_estimate)+" · "+size(bytes))
                    +(bytes>AttachmentQualitySpec.LIMIT
                    ?" · "+text(R.string.attachment_quality_limit):"");
        }
        if(!options.contains(selected))selected=options.get(0);
        LinearLayout body=host.ui.col();
        host.ui.pad(body,14,8);
        body.addView(host.ui.text(text(R.string.attachment_quality_metadata),14,host.ui.ink,false));
        RadioGroup choices=new RadioGroup(host);
        for(int i=0;i<options.size();i++){
            RadioButton button=new RadioButton(host);
            button.setId(android.view.View.generateViewId());
            button.setText(labels[i]);button.setTextColor(host.ui.ink);
            choices.addView(button);
            if(options.get(i)==selected)choices.check(button.getId());
            AttachmentQualitySpec.Profile profile=options.get(i);
            button.setOnClickListener(v->selected=profile);
        }
        body.addView(choices);
        ScrollView scroll=new ScrollView(host);scroll.addView(body);
        show(new AlertDialog.Builder(host).setTitle(title(room)).setView(scroll)
                .setNegativeButton(text(R.string.attachment_quality_cancel),(d,w)->cancel())
                .setPositiveButton(text(R.string.attachment_quality_prepare),(d,w)->prepare()));
    }
    private void prepare(){
        if(!valid() || !allowed(selected)){denied();return;}
        if(estimate(selected)>AttachmentQualitySpec.LIMIT){
            host.notice(text(R.string.attachment_quality_limit));profiles();return;
        }
        working();
        int job=++serial;
        AttachmentQualitySpec.Profile profile=selected;
        Uri source=uri;
        Media.DECODER.execute(()->{
            try{
                if(job!=serial)return;
                if(info.video && profile!=AttachmentQualitySpec.Profile.ORIGINAL){
                    File file=new File(UploadFile.newDirectory(host.getApplicationContext()),"video.mp4");
                    host.main.post(()->{
                        if(!current(job)){discard(file);return;}
                        exporting=file;
                        startVideo(job,profile,source,file);
                    });
                    return;
                }
                UploadFile upload=profile==AttachmentQualitySpec.Profile.ORIGINAL
                        ?UploadFile.prepare(host.getApplicationContext(),source,false,false)
                        :AttachmentQualityMedia.photo(host.getApplicationContext(),source,profile,()->job!=serial);
                host.main.post(()->ready(job,upload));
            }catch(IOException | RuntimeException | OutOfMemoryError e){host.main.post(()->failure(job));}
        });
    }
    private void startVideo(int job,AttachmentQualitySpec.Profile p,Uri source,File file){
        try{
            transformer=AttachmentQualityVideo.start(host.getApplicationContext(),source,file,info,p,
                    new Transformer.Listener(){
                        @Override public void onCompleted(Composition c,ExportResult r){
                            transformer=null;exporting=null;
                            Media.DECODER.execute(()->{
                                try{
                                    UploadFile upload=AttachmentQualityMedia.videoResult(file,info);
                                    host.main.post(()->ready(job,upload));
                                }catch(IOException | RuntimeException e){discard(file);host.main.post(()->failure(job));}
                            });
                        }
                        @Override public void onError(Composition c,ExportResult r,ExportException e){
                            transformer=null;exporting=null;discard(file);failure(job);
                        }
                    });
            host.main.postDelayed(()->poll(job),500);
        }catch(RuntimeException | LinkageError e){
            transformer=null;exporting=null;discard(file);failure(job);
        }
    }
    private void poll(int job){
        if(job!=serial || transformer==null)return;
        if(!valid()){cancel();return;}
        if(exporting!=null && exporting.length()>AttachmentQualitySpec.LIMIT){
            stopVideo();
            File file=exporting;exporting=null;discard(file);failure(job);return;
        }
        host.main.postDelayed(()->poll(job),500);
    }
    private void ready(int job,UploadFile upload){
        if(!current(job) || !allowed(selected)){discard(upload.file);if(job==serial)denied();return;}
        if(!AttachmentQualitySpec.fits(upload.file.length())){discard(upload.file);failure(job);return;}
        prepared=upload;
        review();
    }
    private void review(){
        LinearLayout body=host.ui.col();
        host.ui.pad(body,14,8);
        TextView details=host.ui.text(text(R.string.attachment_quality_to)+" · "+room.destination()
                +"\n"+label(selected)+"\n"+text(R.string.attachment_quality_size)+" · "+size(prepared.file.length())+" ("
                +java.text.NumberFormat.getIntegerInstance(Texts.locale()).format(prepared.file.length())+" "
                +text(R.string.attachment_quality_bytes)+")",16,host.ui.ink,true);
        body.addView(details);
        EditText field=host.ui.field(text(R.string.attachment_quality_caption),
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,1024);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_ACTION_DONE);
        field.setText(caption);body.addView(field);
        ScrollView scroll=new ScrollView(host);scroll.addView(body);
        show(new AlertDialog.Builder(host).setTitle(text(R.string.attachment_quality_review)).setView(scroll)
                .setNegativeButton(text(R.string.attachment_quality_back),(d,w)->{
                    if(!valid() || prepared==null){cancel();return;}
                    caption=field.getText().toString();discard(prepared.file);prepared=null;profiles();
                }).setPositiveButton(text(R.string.attachment_quality_send),(d,w)->{
                    if(!valid() || !allowed(selected)){denied();return;}
                    if(prepared==null || !AttachmentQualitySpec.fits(prepared.file.length())){cancel();return;}
                    UploadFile upload=prepared;prepared=null;closed=true;serial++;
                    sender.send(upload,field.getText().toString());
                }));
    }
    private void discard(File file){
        if(file!=null)Media.DECODER.execute(()->UploadFile.discardDraft(host.getApplicationContext(),file));
    }
    private void failure(int job){
        if(job!=serial || closed)return;
        if(!valid()){cancel();return;}
        host.notice(text(R.string.attachment_quality_error));
        if(info!=null)profiles();else cancel();
    }
    private void denied(){cancel();host.notice(text(R.string.attachment_quality_denied));}
    private void stopVideo(){
        Transformer running=transformer;
        transformer=null;
        if(running!=null)try{running.cancel();}catch(RuntimeException ignored){}
    }
    void cancel(){
        closed=true;serial++;picking=false;closeDialog();
        stopVideo();
        if(exporting!=null){discard(exporting);exporting=null;}
        if(prepared!=null){discard(prepared.file);prepared=null;}
    }
}
