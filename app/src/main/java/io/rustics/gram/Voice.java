package io.rustics.gram;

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

/** Owns the recording until the conversation accepts it or the user cancels. */
final class Voice {
    private final MainActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaRecorder recorder;
    private File draft;
    private AlertDialog dialog;
    private TextView timer;
    private long started;

    Voice(MainActivity activity) {
        this.activity = activity;
    }

    boolean recording(){return recorder!=null;}

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (recorder == null || timer == null) return;
            long seconds = (SystemClock.elapsedRealtime() - started) / 1000;
            timer.setText(String.format(Texts.locale(), "%02d:%02d", seconds / 60, seconds % 60));
            handler.postDelayed(this, 250);
        }
    };

    @SuppressWarnings("deprecation")
    public void start(Conversation target) {
        int epoch=activity.client.epoch();
        long generation=target.attachmentGeneration(), reply=target.attachmentReply();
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
                    activity.notice(Texts.get(R.string.ui_microphone_error_recording_canceled));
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
            AlertDialog.Builder recording = new AlertDialog.Builder(activity)
                    .setTitle(Texts.get(R.string.ui_voice_message))
                    .setView(timer)
                    .setNegativeButton(Texts.get(R.string.ui_cancel_2), (d, w) -> cancel())
                    .setPositiveButton(Texts.get(R.string.ui_send), (d, w) -> finish(target,epoch,generation,reply,false));
            if(target.attachmentOptionsAllowed())recording.setNeutralButton(Texts.get(R.string.ui_more),
                (d,w)->finish(target,epoch,generation,reply,true));
            dialog = recording.create();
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
            activity.notice(Texts.get(R.string.ui_couldnt_start_recording_check_microphone_access));
        }
    }

    private void finish(Conversation target,int epoch,long generation,long reply,boolean options) {
        if (recorder == null || draft == null) return;
        if(activity.client.epoch()!=epoch || !target.sameAttachmentContext(generation,reply) || !target.canUpload("voice")){
            cancel();
            return;
        }
        int seconds = (int) Math.max(1, (SystemClock.elapsedRealtime() - started) / 1000);
        File result = draft;
        try {
            recorder.stop();
            if (!result.isFile() || result.length() == 0) throw new IOException("Empty recording");
        } catch (Exception e) {
            cancel();
            activity.notice(Texts.get(R.string.ui_recording_is_too_short_or_corrupted_try));
            return;
        }
        release();
        draft = null;
        dismiss();
        if(options)offerRecorded(result,seconds,target,epoch,generation,reply);
        else target.sendVoice(result,seconds,false,null);
    }

    boolean retry(File file,int seconds,Conversation target) {
        if(recorder!=null || dialog!=null || draft!=null || !target.attachmentOptionsAllowed() || !target.canUpload("voice"))return false;
        offerRecorded(file,seconds,target,activity.client.epoch(),target.attachmentGeneration(),target.attachmentReply());
        return draft==file;
    }

    private void offerRecorded(File file,int seconds,Conversation target,int epoch,long generation,long reply) {
        draft=file;
        SchedulePicker.Guard guard=()->draft==file && activity.client.epoch()==epoch && target.canUpload("voice")
            && target.sameAttachmentContext(generation,reply);
        if(!guard.valid()){discard();return;}
        AlertDialog preview=new AlertDialog.Builder(activity)
            .setTitle(Texts.get(R.string.ui_voice_message))
            .setMessage(target.destination()+" · "+seconds+Texts.get(R.string.ui_seconds_suffix))
            .setNegativeButton(Texts.get(R.string.ui_cancel),null)
            .setNeutralButton(Texts.get(R.string.ui_silent),null)
            .setPositiveButton(Texts.get(R.string.ui_later),null).create();
        dialog=preview;
        preview.setOnDismissListener(d->{if(dialog==d){dialog=null;discard();}});
        preview.show();
        SchedulePicker.Delivery send=(silent,when)->{
            if(!guard.valid() || !preview.isShowing())return;
            draft=null;
            target.sendVoice(file,seconds,silent,when);
            preview.dismiss();
        };
        preview.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->send.send(true,null));
        preview.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(guard.valid())SchedulePicker.show(activity,guard,when->send.send(false,when));
        });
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
