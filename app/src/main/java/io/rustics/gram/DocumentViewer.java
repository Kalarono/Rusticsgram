package io.rustics.gram;

import android.app.Dialog;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.*;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Future;
import org.json.JSONObject;
import static io.rustics.gram.Ui.*;

/** A short-lived reader for an already fetched TDLib document in the active profile. */
final class DocumentViewer extends Dialog {
    private final MainActivity host;
    private final Conversation room;
    private final JSONObject event, source;
    private final int slot, epoch;
    private final boolean protectedChat, restricted, markdown;
    private Future<?> job;
    private boolean closed;
    private ScrollView scroll;
    private TextView body, counter;
    private ImageButton previous, next;
    private List<CharSequence> pages;
    private int page;

    static boolean accepts(JSONObject source){
        String format=source.optString("textFormat");
        return ("md".equals(format) || "txt".equals(format)) && source.has("topic")
                && source.has("generation") && source.optLong("message")>0 && source.optLong("file")>0;
    }

    DocumentViewer(MainActivity host,Conversation room,JSONObject event){
        super(host,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.host=host;
        this.room=room;
        this.event=event;
        source=event.optJSONObject("source");
        slot=host.client.slot();
        epoch=host.client.epoch();
        markdown="md".equals(source.optString("textFormat"));
        protectedChat=!room.cardsExportAllowed();
        JSONObject row=room.currentItem(source.optLong("message"));
        restricted=row==null || row.optBoolean("documentRestricted");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setWindowAnimations(0);
    }

    boolean current(){
        if(closed || !host.connectionScope(slot,epoch) || !host.ordinarySource(room,source)
                || !room.canReadText() || protectedChat==room.cardsExportAllowed())return false;
        JSONObject row=room.currentItem(source.optLong("message"));
        JSONObject media=row==null?null:row.optJSONObject("media");
        return media!=null && !row.optBoolean("pending") && !row.optBoolean("ad")
                && restricted==row.optBoolean("documentRestricted") && "document".equals(media.optString("kind"))
                && source.optString("textFormat").equals(media.optString("textFormat"))
                && source.optString("name").equals(media.optString("name"));
    }

    static boolean local(File file,File files) throws IOException {
        return file.isAbsolute() && file.getCanonicalPath().startsWith(files.getCanonicalPath()+File.separator)
                && file.isFile() && file.canRead() && file.length()<=32L*1024*1024;
    }

    void load(){
        if(!current()){dismiss();return;}
        File file=new File(event.optString("path"));
        File files=new File(host.getNoBackupFilesDir(),"account-"+slot+"/files");
        job=Media.DECODER.submit(()->{
            try{
                if(!local(file,files))throw new IOException();
            }catch(IOException | SecurityException ex){
                host.main.post(()->{
                    if(current())host.notice(Texts.get(R.string.dv_error));
                    dismiss();
                });
                return;
            }
            try{
                DocumentText document=DocumentText.read(file);
                List<CharSequence> formatted=DocumentMarkup.pages(document.text,markdown);
                List<CharSequence> original=markdown?DocumentMarkup.pages(document.text,false):formatted;
                host.main.post(()->display(document,formatted,original));
            }catch(IOException | SecurityException ex){
                host.main.post(()->display(null,null,null));
            }
        });
    }

    private void display(DocumentText document,List<CharSequence> formatted,List<CharSequence> original){
        if(!current()){dismiss();return;}
        Ui ui=host.ui;
        LinearLayout root=ui.col();
        root.setBackgroundColor(ui.surface);
        root.setSaveFromParentEnabled(false);
        if(Build.VERSION.SDK_INT>=26)root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(Build.VERSION.SDK_INT>=30){
            root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view,insets)->{
                android.graphics.Insets edges=insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(edges.left,edges.top,edges.right,edges.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        LinearLayout bar=ui.row();
        bar.setBackgroundColor(ui.panel);
        bar.addView(ui.icon(R.drawable.ic_close,Texts.get(R.string.ui_close),this::dismiss));
        String name=UploadFile.safeName(source.optString("name"));
        TextView title=ui.text(name,17,ui.ink,true);
        ui.line(title);
        ui.flex(bar,title);
        if(!protectedChat && !restricted && source.optBoolean("canSave")){
            Button save=ui.button(Texts.get(R.string.dv_download),false,this::download);
            save.setFilterTouchesWhenObscured(true);
            bar.addView(save);
        }
        root.addView(bar,FILL,WRAP);
        scroll=new ScrollView(host);
        LinearLayout content=ui.col();
        ui.pad(content,16,12);
        scroll.addView(content,FILL,WRAP);
        ui.flex(root,scroll);
        body=ui.text("",16,ui.ink,false);
        body.setTextIsSelectable(false);
        body.setAutoLinkMask(0);
        body.setLinksClickable(false);
        body.setLongClickable(false);
        body.setSaveEnabled(false);
        body.setLineSpacing(0,1.15f);
        if(document==null || document.text.isEmpty()){
            body.setText(Texts.get(document==null?R.string.dv_unreadable:R.string.dv_empty));
        }else{
            pages=formatted;
            LinearLayout info=ui.row();
            ui.flex(info,ui.text(document.encoding,13,ui.muted,false));
            if(markdown){
                CheckBox raw=new CheckBox(host);
                raw.setText(Texts.get(R.string.dv_source));
                raw.setTextColor(ui.ink);
                raw.setMinHeight(ui.dp(48));
                raw.setOnCheckedChangeListener((b,checked)->{
                    pages=checked?original:formatted;
                    body.setTypeface(checked?Typeface.MONOSPACE:Typeface.DEFAULT);
                    showPage(page);
                });
                info.addView(raw);
            }
            content.addView(info,FILL,WRAP);
            if(document.truncated)content.addView(ui.text(Texts.get(R.string.dv_limited),14,ui.muted,true));
            ui.gap(content,10);
            if(pages.size()>1){
                LinearLayout nav=ui.row();
                nav.setBackgroundColor(ui.panel);
                previous=ui.icon(R.drawable.ic_album_previous,Texts.get(R.string.dv_previous),()->showPage(page-1));
                next=ui.icon(R.drawable.ic_album_next,Texts.get(R.string.dv_next),()->showPage(page+1));
                counter=ui.text("",14,ui.ink,false);
                counter.setGravity(Gravity.CENTER);
                counter.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                nav.addView(previous);
                ui.flex(nav,counter);
                nav.addView(next);
                root.addView(nav,FILL,WRAP);
            }
            showPage(0);
        }
        content.addView(body,FILL,WRAP);
        setContentView(root);
        show();
    }

    private void showPage(int index){
        if(!current()){dismiss();return;}
        if(index<0 || index>=pages.size())return;
        page=index;
        body.setText(pages.get(index));
        if(counter!=null){
            counter.setText(String.format(Texts.locale(),Texts.get(R.string.dv_page),page+1,pages.size()));
            previous.setEnabled(page>0);
            next.setEnabled(page+1<pages.size());
            previous.setAlpha(previous.isEnabled()?1f:0.4f);
            next.setAlpha(next.isEnabled()?1f:0.4f);
        }
        scroll.scrollTo(0,0);
    }

    private void download(){
        if(!current() || !isShowing() || protectedChat || restricted || !source.optBoolean("canSave"))return;
        dismiss();
        host.attachments.save(event,room);
    }

    @Override public void dismiss(){
        if(closed)return;
        closed=true;
        if(job!=null)job.cancel(true);
        host.attachments.textClosed(this);
        super.dismiss();
    }
}
