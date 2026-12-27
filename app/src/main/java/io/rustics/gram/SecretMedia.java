package io.rustics.gram;

import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import java.io.FileInputStream;
import java.util.concurrent.Future;
import java.io.File;
import java.io.IOException;
import org.json.JSONObject;

import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

/** One gesture, one foreground window. There is deliberately no share or save action. */
final class SecretMedia extends Dialog {
    private static final long ACCESSIBLE_VIEW_MS=5000L;
    private static long serial;
    private final MainActivity host;
    private final Conversation room;
    private final long message, generation, token=++serial;
    private final int slot, epoch;
    private final FrameLayout preview;
    private final String kind;
    private final TextView label;
    private final Button hold;
    private long pressedAt, deadline;
    private boolean ready, held, closed, granted, accessibilityOpen;
    private ImageView image;
    private Future<?> loading;
    private SurfaceView video;
    private MediaPlayer player;
    private GifViewer animation;
    private AudioManager audio;
    private boolean watchingOutput;
    private final BroadcastReceiver unplugged=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))dismiss();
        }
    };
    private final AudioManager.OnAudioFocusChangeListener audioFocus=change->{
        if(change<=0)dismiss();
    };
    private final Runnable tick=this::tick;
    private final Runnable timeout=this::fail;
    private final Runnable accessibilityClose=this::dismiss;

    SecretMedia(MainActivity host,Conversation room,long message){
        super(host,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        this.host=host;
        this.room=room;
        this.message=message;
        kind=room.currentItem(message).optString("secretMedia");
        this.generation=room.attachmentGeneration();
        this.epoch=host.client.epoch();
        this.slot=host.client.slot();
        Window window=getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setWindowAnimations(0);
        setCanceledOnTouchOutside(false);
        Ui ui=host.ui;
        LinearLayout content=ui.col();
        content.setBackgroundColor(Color.BLACK);
        content.setSaveFromParentEnabled(false);
        label=ui.text(Texts.get(R.string.ui_uploading_attachment),16,Color.WHITE,false);
        label.setGravity(Gravity.CENTER);
        label.setMinHeight(ui.dp(48));
        ui.pad(label,12,8);
        content.addView(label,FILL,WRAP);
        preview=new FrameLayout(host);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        preview.setSaveFromParentEnabled(false);
        content.addView(preview,new LinearLayout.LayoutParams(FILL,0,1));
        hold=ui.button(Texts.get(R.string.ui_hold_to_view),true,this::accessibilityClick);
        hold.setTag("secret-hold");
        hold.setEnabled(false);
        hold.setFilterTouchesWhenObscured(true);
        hold.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View view,AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(view,info);
                info.setContentDescription(Texts.get(accessibilityOpen
                        ?R.string.ui_secret_accessible_close:R.string.ui_secret_accessible_description));
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
                if(view.isEnabled())info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK,Texts.get(accessibilityOpen
                        ?R.string.ui_secret_accessible_close:R.string.ui_secret_accessible_open)));
            }
        });
        hold.setOnTouchListener((v,event)->{
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN:beginHold();break;
                case MotionEvent.ACTION_MOVE:
                    if(event.getX()<0 || event.getY()<0 || event.getX()>=v.getWidth() || event.getY()>=v.getHeight())dismiss();
                    break;
                case MotionEvent.ACTION_UP:case MotionEvent.ACTION_CANCEL:case MotionEvent.ACTION_POINTER_DOWN:
                    dismiss();break;
            }
            return true;
        });
        hold.setOnKeyListener((v,key,e)->{
            if(key!=KeyEvent.KEYCODE_DPAD_CENTER && key!=KeyEvent.KEYCODE_ENTER && key!=KeyEvent.KEYCODE_SPACE)return false;
            if(e.getAction()==KeyEvent.ACTION_DOWN && e.getRepeatCount()==0)beginHold();
            else if(e.getAction()==KeyEvent.ACTION_UP)dismiss();
            return true;
        });
        content.addView(hold,FILL,WRAP);
        content.addView(ui.button(Texts.get(R.string.ui_close),false,this::dismiss),FILL,WRAP);
        setContentView(content);
    }

    private void send(String action){
        host.cmd("secretMedia","action",action,"chat",room.id,"id",message,"generation",generation,"token",token);
    }

    void open(){
        if(!current()){dismiss();return;}
        show();
        send("prepare");
        host.main.postDelayed(timeout,120000);
    }

    private boolean current(){
        return !closed && host.showsConversation(room) && slot==host.client.slot()
                && epoch==host.client.epoch() && generation==room.attachmentGeneration()
                && room.canShowSecret(message) && kind.equals(room.currentItem(message).optString("secretMedia"));
    }

    private void accessibilityClick(){
        if(accessibilityOpen && held){dismiss();return;}
        if(!current() || !ready || !isShowing() || held)return;
        accessibilityOpen=true;
        // The limit starts with the command, including time spent waiting for the grant.
        host.main.postDelayed(accessibilityClose,ACCESSIBLE_VIEW_MS);
        beginHold();
    }

    private void beginHold(){
        if(!current() || !ready || !isShowing() || held)return;
        held=true;
        pressedAt=SystemClock.elapsedRealtime();
        label.setText(Texts.get(R.string.ui_checking_timer));
        hold.setText(Texts.get(accessibilityOpen?R.string.ui_close:R.string.ui_release_to_close));
        send("hold");
        host.main.postDelayed(timeout,15000);
    }

    void validate(){if(!current())dismiss();}

    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(!focused)dismiss();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int blocked=MotionEvent.FLAG_WINDOW_IS_OBSCURED;
        if(Build.VERSION.SDK_INT>=29)blocked|=MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
        if((event.getFlags()&blocked)!=0 || event.getPointerCount()>1){
            dismiss();
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    void event(JSONObject e){
        if(closed || e.optLong("chat")!=room.id || e.optLong("generation")!=generation
                || e.optLong("id")!=message || e.optLong("token")!=token)return;
        if(!current()){dismiss();return;}
        switch(e.optString("state")){
            case "ready":
                if(ready)return;
                ready=true;
                host.main.removeCallbacks(timeout);
                label.setText(Texts.get(R.string.ui_time_remaining_is_checked_when_opened));
                hold.setEnabled(true);
                break;
            case "show":
                if(!ready || !held || granted)return;
                granted=true;
                host.main.removeCallbacks(timeout);
                long ms=e.optLong("remainingMs");
                if(ms<=0 || ms>Long.MAX_VALUE-pressedAt || !kind.equals(e.optString("kind"))){fail();return;}
                // Deduct even the time the grant spent travelling from TDLib to this window.
                deadline=pressedAt+(accessibilityOpen?Math.min(ms,ACCESSIBLE_VIEW_MS):ms);
                if(!active())return;
                try{
                    File file=privateFile(e.optString("path"));
                    display(file);
                    tick();
                }catch(IOException | RuntimeException | OutOfMemoryError error){fail();}
                break;
            case "failed":fail();break;
            case "closed":dismiss();break;
        }
    }

    // TDLib can keep encrypted-file types in the database directory. Never
    // accept account databases, staging files, other profiles or external URIs.
    private File privateFile(String path) throws IOException {
        File file=new File(path);
        if(!file.isAbsolute())throw new IOException();
        file=file.getCanonicalFile();
        File bucket=file.getParentFile();
        File root=bucket==null?null:bucket.getParentFile();
        File base=new File(host.getNoBackupFilesDir(),"account-"+slot).getCanonicalFile();
        if(root==null || !base.equals(root.getParentFile())
                || !("db".equals(root.getName()) || "files".equals(root.getName())))throw new IOException();
        switch(bucket.getName()){
            case "secret":case "photos":case "videos":case "voice":case "video_notes":
            case "music":case "documents":case "animations":break;
            default:throw new IOException();
        }
        long mb="voice".equals(kind)?24:
                "photo".equals(kind) || "gif".equals(kind) || "gifVideo".equals(kind)?16:64;
        if(!file.isFile() || file.length()<=0 || file.length()>mb*1024*1024)throw new IOException();
        return file;
    }

    private boolean active(){
        if(!current() || !held || !granted || SystemClock.elapsedRealtime()>=deadline){
            dismiss();
            return false;
        }
        return true;
    }

    private void tick(){
        if(!active())return;
        long remaining=deadline-SystemClock.elapsedRealtime();
        if(remaining<=0){dismiss();return;}
        label.setText(Texts.get(R.string.ui_remaining)+((remaining-1)/1000+1)+Texts.get(R.string.ui_seconds_suffix));
        host.main.postDelayed(tick,Math.min(remaining,250L));
    }

    private void display(File file) throws IOException {
        switch(kind){
            case "photo":
                image=new ImageView(host);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                preview.addView(image,FILL,FILL);
                loading=Media.DECODER.submit(()->{
                    try{
                        Bitmap bitmap=Media.decodeImage(file,1600);
                        host.main.post(()->{
                            if(active())image.setImageBitmap(bitmap);
                            else bitmap.recycle();
                        });
                    }catch(Exception | OutOfMemoryError e){host.main.post(this::fail);}
                });
                break;
            case "gif":case "gifVideo":
                animation=new GifViewer(host);
                preview.addView(animation,FILL,FILL);
                animation.start(file,"gifVideo".equals(kind),this::active,this::fail);
                break;
            case "video":case "videoNote":
                video=new SurfaceView(host);
                video.setSecure(true);
                video.getHolder().addCallback(new SurfaceHolder.Callback(){
                    @Override public void surfaceCreated(SurfaceHolder holder){
                        if(!active())return;
                        try{play(file,holder);}
                        catch(IOException | RuntimeException e){fail();}
                    }
                    @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int height){}
                    @Override public void surfaceDestroyed(SurfaceHolder h){dismiss();}
                });
                preview.addView(video,new FrameLayout.LayoutParams(FILL,FILL,Gravity.CENTER));
                break;
            case "audio":case "voice":
                TextView text=host.ui.text(Texts.get(R.string.ui_audio_playback),18,Color.WHITE,false);
                text.setGravity(Gravity.CENTER);
                preview.addView(text,FILL,FILL);
                play(file,null);
                break;
            default:throw new IOException();
        }
    }

    @SuppressWarnings("deprecation")
    private void play(File file,SurfaceHolder surface) throws IOException {
        if(player!=null || !active())return;
        audio=(AudioManager)host.getSystemService(android.content.Context.AUDIO_SERVICE);
        if(audio==null || audio.requestAudioFocus(audioFocus,AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            throw new IOException();
        MusicService.pauseForOtherAudio();
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)host.registerReceiver(unplugged,filter,Context.RECEIVER_NOT_EXPORTED);
        else host.registerReceiver(unplugged,filter);
        watchingOutput=true;
        player=new MediaPlayer();
        AudioAttributes.Builder attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(surface!=null?AudioAttributes.CONTENT_TYPE_MOVIE:
                        "voice".equals(kind)?AudioAttributes.CONTENT_TYPE_SPEECH:AudioAttributes.CONTENT_TYPE_MUSIC);
        if(Build.VERSION.SDK_INT>=29)attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE);
        player.setAudioAttributes(attributes.build());
        if(surface!=null){
            player.setDisplay(surface);
            player.setOnVideoSizeChangedListener((mp,w,h)->{
                if(w<=0 || h<=0 || player!=mp || !active())return;
                double scale=Math.min((double)preview.getWidth()/w,(double)preview.getHeight()/h);
                if(scale>0)video.setLayoutParams(new FrameLayout.LayoutParams(
                        Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),Gravity.CENTER));
            });
        }
        player.setOnPreparedListener(mp->{
            if(player!=mp || !active())return;
            try{mp.start();}catch(RuntimeException error){fail();}
        });
        player.setOnErrorListener((mp,what,extra)->{fail();return true;});
        player.setOnCompletionListener(mp->dismiss());
        try(FileInputStream in=new FileInputStream(file)){player.setDataSource(in.getFD());}
        player.prepareAsync();
    }

    private void fail(){
        boolean notify=current();
        dismiss();
        if(notify)host.notice(Texts.get(R.string.ui_attachment_unavailable_or_timer_expired));
    }

    @SuppressWarnings("deprecation")
    @Override public void dismiss(){
        if(closed)return;
        closed=true;
        held=false;
        host.main.removeCallbacks(timeout);
        host.main.removeCallbacks(tick);
        host.main.removeCallbacks(accessibilityClose);
        preview.setVisibility(View.INVISIBLE);
        if(loading!=null)loading.cancel(true);
        if(image!=null)image.setImageDrawable(null);
        if(animation!=null)animation.close();
        if(player!=null){player.release();player=null;}
        if(watchingOutput){watchingOutput=false;host.unregisterReceiver(unplugged);}
        if(audio!=null)audio.abandonAudioFocus(audioFocus);
        preview.removeAllViews();
        room.secretClosed(this);
        if(slot==host.client.slot() && epoch==host.client.epoch())send("close");
        super.dismiss();
    }
}
