package io.rustics.gram;

import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.GZIPOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import static io.rustics.gram.Native.obj;

/** Offline device probe for the app MusicService and local sticker animation path. */
final class MediaProbe {
    private static final String TAG = "RusticsBench";
    private static final int RATE = 8000;
    private static final int WAV_MS = 1400;
    private final BenchmarkActivity host;
    private final long session = SystemClock.elapsedRealtime();
    private final File dir;
    private boolean done;
    private int phase;
    private final Runnable timeout = () -> finish(false, "timeout");

    private MediaProbe(BenchmarkActivity host) {
        this.host = host;
        dir = new File(host.getCacheDir(), "media-probe");
    }

    static void run(BenchmarkActivity host) {
        MediaProbe probe = new MediaProbe(host);
        Media.DECODER.execute(probe::fixtures);
    }

    private void fixtures() {
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("fixture dir");
            writeSilence(new File(dir, "1.wav"));
            writeSilence(new File(dir, "2.wav"));
            File tgs = new File(dir,"dot.tgs");
            writeTgs(tgs);
            com.airbnb.lottie.LottieComposition composition = StickerMotion.readTgs(tgs.getPath());
            if (composition == null) throw new IOException("TGS parsing");
            // GIF89a with one pixel, two colours, two frames and 200 ms delay.
            File gif = new File(dir,"colour.gif");
            try (FileOutputStream stream = new FileOutputStream(gif)) {
                stream.write(new byte[]{71,73,70,56,57,97,1,0,1,0,(byte)128,0,0,24,94,100,77,(byte)180,(byte)180});
                for (int i=0; i<2; i++) stream.write(new byte[]{33,(byte)249,4,0,20,0,0,0,44,
                        0,0,0,0,1,0,1,0,0,2,2,(byte)(68+8*i),1,0});
                stream.write(59);
            }
            host.main.post(() -> {
                if (host.isDestroyed()) return;
                host.main.postDelayed(timeout,20000);
                host.media.show("gif",gif.getPath(),"",() -> host.main.postDelayed(() -> {
                    host.media.close();
                    Log.i(TAG,"mediaProbe GIF first frame");
                    animate(composition);
                },600));
            });
        } catch (IOException | RuntimeException error) {
            host.main.post(() -> finish(false,error.toString()));
        }
    }

    private void animate(com.airbnb.lottie.LottieComposition composition) {
        if (done || host.isDestroyed()) return;
        StickerMotion view = new StickerMotion(host,m -> finish(false,"TGS"));
        host.addContentView(view,new android.view.ViewGroup.LayoutParams(320,320));
        view.playTgs(composition);
        android.widget.ImageView image = (android.widget.ImageView)view.getChildAt(0);
        com.airbnb.lottie.LottieDrawable drawable = (com.airbnb.lottie.LottieDrawable)image.getDrawable();
        int initial = drawable.getFrame();
        host.main.postDelayed(() -> {
            boolean moved = image.isShown() && drawable.getFrame()!=initial;
            view.stop();
            ((android.view.ViewGroup)view.getParent()).removeView(view);
            if (!moved) { finish(false,"TGS frame unchanged"); return; }
            Log.i(TAG,"mediaProbe TGS frames advanced");
            JSONArray tracks = new JSONArray()
                    .put(obj("id",701,"title","Offline A"))
                    .put(obj("id",702,"title","Offline B"));
            MusicService.start(host,obj("session",session,"tracks",tracks,"index",0));
            host.main.postDelayed(this::checkQueue,100);
        },650);
    }

    private void checkQueue() {
        if (done || host.isDestroyed()) return;
        MusicService service = MusicService.current();
        if (service != null && service.size()==2) {
            if (phase==0 && service.index()==0 && service.loading()) {
                injectFile(1);
                phase=1;
            } else if (phase==1 && !service.loading() && service.wantsPlay() && service.position()>0) {
                service.play(false);
                if (service.wantsPlay()) { finish(false,"pause"); return; }
                service.play(true);
                if (!service.wantsPlay()) { finish(false,"resume"); return; }
                Log.i(TAG,"mediaProbe pause/resume OK");
                if (!host.moveTaskToBack(true)) { finish(false,"background"); return; }
                phase=2;
            } else if (phase==2 && service.index()==1 && service.loading()) {
                if (host.hasWindowFocus()) { finish(false,"still foreground"); return; }
                Log.i(TAG,"mediaProbe background transition to second track");
                injectFile(2);
                phase=3;
            } else if (phase==3 && !service.loading() && service.wantsPlay() && service.position()>0) {
                phase=4;
            }
        } else if (phase==4) {
            finish(true,"queue ended");
            return;
        }
        host.main.postDelayed(this::checkQueue,100);
    }

    private void injectFile(int token) {
        MusicService.event(obj("event","musicFile","session",session,"token",token,
                "path",new File(dir,token+".wav").getPath()),host.client.epoch());
    }

    private void finish(boolean success,String reason) {
        if (done) return;
        done=true;
        host.main.removeCallbacks(timeout);
        MusicService.stopAll();
        host.media.close();
        Log.i(TAG,"mediaProbe "+(success?"DONE ":"FAIL ")+reason);
    }

    private static void writeSilence(File file) throws IOException {
        int dataBytes = RATE * WAV_MS / 1000 * 2;
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(new byte[] {'R','I','F','F'}); le32(out, 36 + dataBytes);
            out.write(new byte[] {'W','A','V','E','f','m','t',' '}); le32(out, 16);
            le16(out, 1); le16(out, 1); le32(out, RATE); le32(out, RATE * 2); le16(out, 2); le16(out, 16);
            out.write(new byte[] {'d','a','t','a'}); le32(out, dataBytes);
            byte[] silence = new byte[2048];
            for (int left = dataBytes; left > 0; left -= Math.min(left, silence.length)) out.write(silence, 0, Math.min(left, silence.length));
        }
    }
    private static void le16(FileOutputStream out, int v) throws IOException { out.write(v); out.write(v >>> 8); }
    private static void le32(FileOutputStream out, int v) throws IOException { le16(out, v); le16(out, v >>> 16); }

    private static void writeTgs(File file) throws IOException {
        String json = "{\"v\":\"5.7.4\",\"fr\":30,\"ip\":0,\"op\":60,\"w\":128,\"h\":128,\"layers\":[{\"ddd\":0,\"ind\":1,\"ty\":4,\"nm\":\"probe\",\"sr\":1,\"ks\":{\"o\":{\"a\":0,\"k\":100},\"r\":{\"a\":0,\"k\":0},\"p\":{\"a\":1,\"k\":[{\"t\":0,\"s\":[44,64,0],\"e\":[84,64,0]},{\"t\":60,\"s\":[84,64,0]}]},\"a\":{\"a\":0,\"k\":[0,0,0]},\"s\":{\"a\":0,\"k\":[100,100,100]}},\"ao\":0,\"shapes\":[{\"ty\":\"el\",\"p\":{\"a\":0,\"k\":[64,64]},\"s\":{\"a\":0,\"k\":[36,36]},\"nm\":\"circle\"},{\"ty\":\"fl\",\"c\":{\"a\":0,\"k\":[0.2,0.7,1,1]},\"o\":{\"a\":0,\"k\":100},\"r\":1,\"nm\":\"fill\"},{\"ty\":\"tr\",\"p\":{\"a\":0,\"k\":[0,0]},\"a\":{\"a\":0,\"k\":[0,0]},\"s\":{\"a\":0,\"k\":[100,100]},\"r\":{\"a\":0,\"k\":0},\"o\":{\"a\":0,\"k\":100}}],\"ip\":0,\"op\":60,\"st\":0,\"bm\":0}]}";
        try (GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(file))) {
            out.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
