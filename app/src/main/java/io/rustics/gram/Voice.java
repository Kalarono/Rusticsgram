package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Call start and cancel on the main thread. The listener owns a file after ready. */
public final class Voice {
    public interface Listener {
        void ready(File file, int seconds);
        void error(String text);
    }

    private final Activity activity;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaRecorder recorder;
    private File draft;
    private AlertDialog dialog;
    private TextView timer;
    private long started;

    public Voice(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (recorder == null || timer == null) return;
            long seconds = (SystemClock.elapsedRealtime() - started) / 1000;
            timer.setText(String.format(Locale.getDefault(), "%02d:%02d", seconds / 60, seconds % 60));
            handler.postDelayed(this, 250);
        }
    };

    @SuppressWarnings("deprecation")
    public void start() {
        if (recorder != null || dialog != null) return;
        boolean opus = Build.VERSION.SDK_INT >= 29;
        try {
            File dir = UploadFile.newDirectory(activity);
            draft = new File(dir, opus ? "voice.ogg" : "voice.m4a");
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(activity) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            if (opus) {
                recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG);
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS);
                recorder.setAudioChannels(1);
            } else {
                // TDLib accepts M4A for inputVoiceNote. MPEG-4 carries AAC audio.
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioChannels(1);
                recorder.setAudioSamplingRate(44100);
                recorder.setAudioEncodingBitRate(64000);
            }
            recorder.setOutputFile(draft.getAbsolutePath());
            recorder.setOnErrorListener((r, what, extra) -> {
                if (r == recorder) {
                    cancel();
                    listener.error("Ошибка микрофона. Запись отменена.");
                }
            });
            recorder.prepare();
            recorder.start();
            started = SystemClock.elapsedRealtime();
            timer = new TextView(activity);
            timer.setGravity(Gravity.CENTER);
            timer.setTextSize(32);
            int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
            timer.setPadding(pad, pad, pad, pad);
            dialog = new AlertDialog.Builder(activity)
                    .setTitle("Голосовое сообщение")
                    .setView(timer)
                    .setNegativeButton("Отменить", (d, w) -> cancel())
                    .setPositiveButton("Отправить", (d, w) -> finish())
                    .create();
            dialog.setOnDismissListener(d -> {
                if (dialog == d) {
                    dialog = null;
                    discard();
                }
            });
            dialog.show();
            tick.run();
        } catch (Exception e) {
            cancel();
            listener.error("Не удалось начать запись. Проверьте доступ к микрофону.");
        }
    }

    private void finish() {
        if (recorder == null || draft == null) return;
        int seconds = (int) Math.max(1, (SystemClock.elapsedRealtime() - started) / 1000);
        File result = draft;
        try {
            recorder.stop();
            if (!result.isFile() || result.length() == 0) throw new IOException("Empty recording");
        } catch (Exception e) {
            cancel();
            listener.error("Запись слишком короткая или повреждена. Попробуйте ещё раз.");
            return;
        }
        release();
        draft = null;
        dismiss();
        listener.ready(result, seconds);
    }

    private void release() {
        handler.removeCallbacks(tick);
        if (recorder != null) {
            recorder.setOnErrorListener(null);
            recorder.release();
            recorder = null;
        }
        timer = null;
    }

    private void discard() {
        if (recorder != null) {
            try { recorder.stop(); } catch (RuntimeException ignored) { }
        }
        release();
        if (draft != null) {
            // Only the uniquely named file created by this instance is removed.
            UploadFile.cleanup(activity,draft);
            draft = null;
        }
    }

    private void dismiss() {
        AlertDialog current = dialog;
        dialog = null;
        if (current != null) current.dismiss();
    }

    public void cancel() {
        dismiss();
        discard();
    }
}
