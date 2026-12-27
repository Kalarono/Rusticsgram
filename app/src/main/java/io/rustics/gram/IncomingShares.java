package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.text.format.Formatter;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** One share at a time. No incoming text, chat ID or filename is ever used to compose a message. */
final class IncomingShares {
    interface Reader { UploadFile open(SharedSource source) throws IOException; }
    private static final AtomicLong NEXT=new AtomicLong();
    private final MainActivity host;
    private final Reader reader;
    private SharedSource pending;
    private int pendingSlot,slot,epoch;
    private long owner,request;
    private String name="";
    private boolean ready,invalid,signedOut;
    private Recipients picker;
    private AlertDialog dialog;
    private UploadFile copy;
    Thread worker;

    IncomingShares(MainActivity host,Reader reader){
        this.host=host;
        this.reader=reader;
    }

    void receive(Intent intent){
        cancel();
        if(intent==null || !Intent.ACTION_SEND.equals(intent.getAction())
                || (intent.getFlags()&Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)!=0)return;
        try{
            pending=SharedSource.parse(intent);
            pendingSlot=host.client.slot();
        }catch(IOException e){invalid=true;}
        resume();
    }

    void auth(String stage){
        ready="Ready".equals(stage);
        if(ready){signedOut=false;resume();return;}
        signedOut="WaitPhoneNumber".equals(stage) || "LoggingOut".equals(stage)
                || "WaitCode".equals(stage) || "WaitPassword".equals(stage) || "Closed".equals(stage);
        if(owner!=0 || signedOut){
            boolean notify=pending!=null;
            cancel();
            owner=0;
            name="";
            if(notify)host.notice(Texts.get(R.string.incoming_signin));
        }
    }

    void account(long id,String title){
        if(owner!=0 && (owner!=id || !host.connectionScope(slot,epoch)))cancel();
        slot=host.client.slot();
        epoch=host.client.epoch();
        owner=id;
        name=title;
        resume();
    }

    private boolean valid(long ticket){
        return ticket!=0 && ticket==request && ready && owner>0 && host.connectionScope(slot,epoch);
    }

    void resume(){
        if(invalid){
            // A cold start will retry this notice once Native has attached.
            if(!host.connectionScope(host.client.slot(),host.client.epoch()))return;
            invalid=false;
            host.notice(Texts.get(R.string.incoming_unsupported));
            return;
        }
        if(pending==null)return;
        if(signedOut || pendingSlot!=host.client.slot()){
            cancel();
            host.notice(Texts.get(R.string.incoming_signin));
            return;
        }
        if(!ready || owner<=0 || !host.connectionScope(slot,epoch))return;
        if(host.recipients!=null)host.recipients.dismiss();
        SharedSource source=pending;
        pending=null;
        long ticket=request=NEXT.incrementAndGet();
        String title=Texts.get(R.string.incoming_pick)+"\n"+label(name,owner)+" · "+source.mime;
        picker=Recipients.show(host,title,true,new LinkedHashSet<>(),new LinkedHashSet<>(),null,row->{
            if(!valid(ticket))return;
            picker=null;
            long chat=row.optLong("id");
            String titleText=row.optString("title");
            if(chat==0 || titleText.isEmpty()){cancel();return;}
            prepare(ticket,source,chat,titleText);
        });
        picker.whenCancelled(()->{if(request==ticket)cancel();});
    }

    private static String label(String title,long id){
        String visible=title.replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
        return visible+" · "+id;
    }

    private void prepare(long ticket,SharedSource source,long chat,String title){
        AlertDialog loading=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.incoming_prepare))
                .setNegativeButton(android.R.string.cancel,null).create();
        dialog=loading;
        loading.setOnDismissListener(d->{if(dialog==d && request==ticket)cancel();});
        loading.show();
        worker=new Thread(()->{
            try{
                UploadFile file=reader.open(source);
                host.main.post(()->{
                    if(!valid(ticket) || dialog!=loading || !loading.isShowing()){
                        UploadFile.discardDraft(host.getApplicationContext(),file.file);
                        if(request==ticket)cancel();
                        return;
                    }
                    worker=null;
                    dialog=null;
                    loading.dismiss();
                    copy=file;
                    confirm(ticket,source,chat,title);
                });
            }catch(IOException | RuntimeException e){
                host.main.post(()->{
                    if(request!=ticket)return;
                    boolean notify=valid(ticket);
                    cancel();
                    if(notify)host.notice(Texts.get(R.string.incoming_unavailable));
                });
            }
        },"share-prepare");
        worker.start();
    }

    private void confirm(long ticket,SharedSource source,long chat,String title){
        String text=Texts.get(R.string.incoming_recipient)+"\n"+label(title,chat)+"\n\n"
                +Texts.get(R.string.incoming_profile)+"\n"+label(name,owner)+"\n\n"
                +source.mime+" · "+Formatter.formatFileSize(host,copy.file.length())+"\n\n"
                +Texts.get(R.string.incoming_metadata);
        TextView details=host.ui.text(text,16,host.ui.ink,false);
        host.ui.pad(details,22,12);
        ScrollView scroll=new ScrollView(host);
        scroll.addView(details,Ui.FILL,Ui.WRAP);
        AlertDialog prompt=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.incoming_confirm))
                .setView(scroll).setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(Texts.get(R.string.incoming_send),(d,which)->{
                    if(d!=dialog || !dialog.isShowing() || !valid(ticket) || copy==null || !copy.file.isFile()){
                        if(ticket==request)cancel();
                        return;
                    }
                    UploadFile send=copy;
                    copy=null;
                    cancel();
                    host.cmd("shareDocument","token",ticket,"id",chat,"title",title,
                            "epoch",epoch,"slot",slot,"owner",owner,"file",send.file.getAbsolutePath());
                    host.notice(Texts.get(R.string.incoming_sending));
                }).create();
        dialog=prompt;
        prompt.setOnDismissListener(d->{if(dialog==d && request==ticket)cancel();});
        prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prompt.show();
        host.ui.fitActions(prompt);
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void cancel(){
        request=0;
        pending=null;
        invalid=false;
        if(worker!=null){worker.interrupt();worker=null;}
        if(picker!=null){Recipients previous=picker;picker=null;previous.dismiss();}
        if(dialog!=null){AlertDialog previous=dialog;dialog=null;previous.dismiss();}
        if(copy!=null){UploadFile.discardDraft(host.getApplicationContext(),copy.file);copy=null;}
    }

    void stop(){
        cancel();
        owner=0;
        name="";
        ready=false;
        signedOut=false;
    }
}
