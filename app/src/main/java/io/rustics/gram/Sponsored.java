package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.File;
import java.util.concurrent.Future;
import org.json.JSONObject;

/** A separate recycled row keeps media work out of ordinary text messages. */
final class Sponsored extends LinearLayout {
    private final MainActivity host;
    private final Runnable ready;
    private final ImageView logo, image;
    private final TextView label, text, button;
    private final LinearLayout content;
    private JSONObject row;
    private boolean loaded;
    private Future<?> job;
    private int token;

    Sponsored(MainActivity activity,Runnable ready) {
        super(activity);
        this.ready=ready;
        host=activity;
        Ui ui=host.ui;
        setOrientation(VERTICAL);
        ui.pad(this,12,4);
        content=ui.col();
        content.setBackground(ui.rounded(ui.panel,15));
        ui.pad(content,14,10);
        addView(content,Ui.FILL,Ui.WRAP);
        LinearLayout header=ui.row();
        logo=new ImageView(host);
        header.addView(logo,ui.dp(36),ui.dp(36));
        label=ui.text("",15,ui.accent,true);
        ui.flex(header,label);
        content.addView(header,Ui.FILL,Ui.WRAP);
        image=new ImageView(host);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(image,Ui.FILL,ui.dp(154));
        text=ui.text("",15,ui.ink,false);
        text.setPadding(0,ui.dp(6),0,ui.dp(4));
        content.addView(text,Ui.FILL,Ui.WRAP);
        button=ui.text("",15,ui.accent,true);
        button.setGravity(Gravity.CENTER);
        content.addView(button,Ui.FILL,ui.dp(48));
        content.setOnClickListener(v->follow(false));
        image.setOnClickListener(v->{
            if("video".equals(row.optString("kind")))
                host.media.show("video",row.optString("asset"),row.optString("text"),null);
            else follow(true);
        });
    }

    private void follow(boolean media){
        if(!loaded)return;
        JSONObject current=row;
        String link=current.optString("url");
        new AlertDialog.Builder(host).setTitle(current.optString("title")).setMessage(link)
            .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_open),(d,w)->{
                if(host.openUrl(link))host.cmd("adClick","id",current.optLong("id"),
                        "chat",current.optLong("chat"),"media",media);
            }).show();
    }

    void bind(JSONObject model){
        if(row!=null && row.optLong("id")==model.optLong("id") && loaded)return;
        reset();
        row=model;
        String body=row.optString("text");
        for(String k:new String[]{"info","extra"})if(!row.optString(k).isEmpty())body+="\n"+row.optString(k);
        label.setText((row.optBoolean("recommended")?Texts.get(R.string.ui_recommendation):Texts.get(R.string.ui_ad))+row.optString("title"));
        text.setText(body);
        button.setText(row.optString("button"));
        boolean movie="video".equals(row.optString("kind"));
        image.setContentDescription(movie?Texts.get(R.string.ui_play_video):Texts.get(R.string.ui_open_ad));
        image.setVisibility(row.has("asset")?VISIBLE:GONE);
        logo.setVisibility(row.has("logo")?VISIBLE:GONE);
        if(!row.has("asset")&&!row.has("logo"))show();
        else if(isAttachedToWindow())load();
    }

    private void load(){
        if(row==null || loaded || job!=null)return;
        int guard=token;
        String path=row.optString("asset"), icon=row.optString("logo");
        boolean movie="video".equals(row.optString("kind"));
        job=Media.DECODER.submit(()->{
            try {
                Bitmap symbol=icon.isEmpty()?null:Media.decodeImage(new File(icon),128);
                Bitmap poster=path.isEmpty()?null:movie?videoFrame(path):Media.decodeImage(new File(path),800);
                if(movie && poster==null)return;
                host.main.post(()->{
                    if(token!=guard)return;
                    logo.setImageBitmap(symbol);
                    image.setImageBitmap(poster);
                    show();
                });
            }catch(Exception | OutOfMemoryError unavailable){
                // An incomplete creative is never counted as a view.
            }
        });
    }
    private static Bitmap videoFrame(String path) throws Exception {
        MediaMetadataRetriever video=new MediaMetadataRetriever();
        try{
            video.setDataSource(path);
            if(Build.VERSION.SDK_INT>=27)return video.getScaledFrameAtTime(0,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,800,540);
            return video.getFrameAtTime(0);
        }finally{video.release();}
    }
    private void show(){
        loaded=true;
        content.setVisibility(VISIBLE);
        post(ready);
    }
    static boolean visible(View v){
        Rect clip=new Rect();
        return v.isShown() && v.getHeight()>0 && v.getWidth()>0 && v.getLocalVisibleRect(clip)
            && clip.top<=0 && clip.left<=0 && clip.bottom>=v.getHeight() && clip.right>=v.getWidth();
    }
    boolean fullyVisible(){return loaded && visible(label) && visible(text);}
    private void reset(){
        token++;
        if(job!=null)job.cancel(true);
        job=null;
        loaded=false;
        content.setVisibility(INVISIBLE);
        logo.setImageDrawable(null);
        image.setImageDrawable(null);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();load();}
    @Override protected void onDetachedFromWindow(){reset();super.onDetachedFromWindow();}
}
