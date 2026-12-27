package io.rustics.gram;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Transfers for the current account and connection. */
final class Transfers {
    private static final AtomicLong SERIAL = new AtomicLong();
    private final MainActivity host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<Long, Row> rows = new LinkedHashMap<>();
    private AlertDialog dialog;
    private AlertDialog confirmation;
    private LinearLayout list;
    private TextView empty;
    private long ticket, owner, requestedAt;
    private int slot, epoch;
    private boolean pending;

    Transfers(MainActivity host) { this.host = host; }

    private boolean currentScope() {
        return owner > 0 && owner == host.currentUser && host.connectionScope(slot, epoch);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (dialog == null) return;
            if (!currentScope()) { close(); return; }
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    void show() {
        close();
        if (host.client == null || host.currentUser <= 0) return;
        slot = host.client.slot();
        epoch = host.client.epoch();
        owner = host.currentUser;
        if (!currentScope()) return;
        ticket = SERIAL.incrementAndGet();
        ScrollView scroll = new ScrollView(host);
        LinearLayout content = host.ui.col();
        host.ui.pad(content, 20, 16);
        content.setBackgroundColor(host.ui.surface);
        scroll.addView(content, Ui.FILL, Ui.WRAP);
        content.addView(host.ui.text(Texts.get(R.string.transfers_title), 20, host.ui.ink, true), Ui.FILL, Ui.WRAP);
        host.ui.gap(content, 8);
        content.addView(host.ui.text(Texts.get(R.string.transfers_scope), 14, host.ui.muted, false), Ui.FILL, Ui.WRAP);
        host.ui.gap(content, 12);
        empty = host.ui.text(Texts.get(R.string.transfers_empty), 16, host.ui.muted, false);
        content.addView(empty, Ui.FILL, Ui.WRAP);
        list = host.ui.col();
        content.addView(list, Ui.FILL, Ui.WRAP);
        AlertDialog window = new AlertDialog.Builder(host).setView(scroll)
                .setNegativeButton(Texts.get(R.string.transfers_close), (d, w) -> close()).create();
        dialog = window;
        window.setOnDismissListener(d -> { if (dialog == window) close(); });
        window.show();
        refresh();
        handler.postDelayed(tick, 1000);
    }

    private void refresh() {
        if (dialog == null || !currentScope()) return;
        long now = SystemClock.uptimeMillis();
        // A missing response must not permanently stop polling.
        if (pending && now - requestedAt < 5000) return;
        pending = true;
        requestedAt = now;
        host.cmd("transfers", "ticket", ticket, "action", "list");
    }

    private static String format(int id, Object... args) {
        return String.format(Texts.locale(), Texts.get(id), args);
    }

    private String bytes(long value) {
        return Formatter.formatShortFileSize(host, Math.max(0, value));
    }

    private int kind(String value) {
        switch (value) {
            case "photo": return R.string.transfers_photo;
            case "document": return R.string.transfers_document;
            case "video": return R.string.transfers_video;
            case "voice": return R.string.transfers_voice;
            case "videoNote": return R.string.transfers_video_note;
            case "audio": return R.string.transfers_audio;
            case "gif": return R.string.transfers_gif;
            default: return R.string.transfers_file;
        }
    }

    private int state(String value) {
        switch (value) {
            case "active": return R.string.transfers_active;
            case "waiting": return R.string.transfers_waiting;
            case "failed": return R.string.transfers_failed;
            case "done": return R.string.transfers_done;
            case "stopped": return R.string.transfers_stopped;
            default: return R.string.transfers_unknown;
        }
    }

    private final class Row {
        final LinearLayout box = host.ui.col();
        final TextView title = host.ui.text("", 17, host.ui.ink, true);
        final TextView detail = host.ui.text("", 14, host.ui.muted, false);
        final TextView progress = host.ui.text("", 15, host.ui.ink, false);
        final ProgressBar bar = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        final TextView error = host.ui.text("", 15, host.ui.ink, false);
        final Button stop, retry;
        boolean canCancel, canRetry, upload;

        Row(long key) {
            host.ui.pad(box, 0, 10);
            box.addView(title, Ui.FILL, Ui.WRAP);
            box.addView(detail, Ui.FILL, Ui.WRAP);
            box.addView(progress, Ui.FILL, Ui.WRAP);
            bar.setMax(100);
            box.addView(bar, Ui.FILL, Ui.WRAP);
            box.addView(error, Ui.FILL, Ui.WRAP);
            stop = host.ui.button(Texts.get(R.string.transfers_stop), false, () -> confirm(key, false));
            retry = host.ui.button(Texts.get(R.string.transfers_retry), false, () -> confirm(key, true));
            stop.setSingleLine(false);
            retry.setSingleLine(false);
            box.addView(stop, Ui.FILL, Ui.WRAP);
            box.addView(retry, Ui.FILL, Ui.WRAP);
        }

        void update(JSONObject item) {
            upload = item.optBoolean("upload");
            canCancel = item.optBoolean("canCancel");
            canRetry = item.optBoolean("canRetry");
            stop.setVisibility(canCancel ? View.VISIBLE : View.GONE);
            retry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
            String chat = item.optString("title");
            String name = (chat.isEmpty() ? Texts.get(R.string.transfers_unknown_chat) : chat)
                    + " · #" + item.optLong("key");
            stop.setContentDescription(format(R.string.transfers_action_for, Texts.get(R.string.transfers_stop), name));
            retry.setContentDescription(format(R.string.transfers_action_for, Texts.get(R.string.transfers_retry), name));
            title.setText(name);
            detail.setText(Texts.get(item.optBoolean("upload") ? R.string.transfers_upload : R.string.transfers_download)
                    + " · " + Texts.get(kind(item.optString("kind"))) + " · " + Texts.get(state(item.optString("state"))));
            long done = Math.max(0, item.optLong("done"));
            long total = Math.max(0, item.optLong("total"));
            long rate = Math.max(0, item.optLong("rate"));
            int percent = total == 0 ? 0 : (int)Math.min(100, 100.0 * done / total);

            if (total > 0) progress.setText(format(R.string.transfers_progress, percent, bytes(done), bytes(total))
                    + "\n" + format(R.string.transfers_remaining, bytes(Math.max(0, total - done)))
                    + (rate > 0 ? " · " + format(R.string.transfers_rate, bytes(rate)) : ""));
            else progress.setText(bytes(done) + (rate > 0 ? " · " + format(R.string.transfers_rate, bytes(rate)) : ""));
            bar.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
            bar.setProgress(percent);
            String message = item.optString("error", "");
            error.setText(message);
            error.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    private void confirm(long key, boolean retry) {
        if (dialog == null || !currentScope()) { close(); return; }
        Row row = rows.get(key);
        if (row == null || (retry ? !row.canRetry : !row.canCancel) || confirmation != null) return;
        long screen = ticket;
        boolean upload = row.upload;
        int message = retry
                ? (upload ? R.string.transfers_retry_upload_confirm : R.string.transfers_retry_download_confirm)
                : (upload ? R.string.transfers_stop_upload_confirm : R.string.transfers_stop_download_confirm);
        AlertDialog prompt = new AlertDialog.Builder(host)
                .setTitle(row.title.getText())
                .setMessage(Texts.get(message))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(Texts.get(retry ? R.string.transfers_retry : R.string.transfers_stop), (d, w) -> {
                    Row latest = rows.get(key);
                    if (dialog == null || ticket != screen || !currentScope()
                            || latest != row || (retry ? !latest.canRetry : !latest.canCancel)) return;
                    host.cmd("transfers", "ticket", ticket, "action", retry ? "retry" : "stop", "key", key);
                }).create();
        confirmation = prompt;
        prompt.setOnDismissListener(d -> { if (confirmation == prompt) confirmation = null; });
        prompt.show();
    }

    void event(JSONObject event) {
        if (dialog == null) return;
        if (!currentScope()) { close(); return; }
        if (event.optLong("ticket") != ticket || event.optLong("owner") != owner) return;
        JSONArray items = event.optJSONArray("items");
        if (items == null) return;
        pending = false;
        HashSet<Long> present = new HashSet<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            long key = item.optLong("key");
            if (key <= 0 || !present.add(key)) continue;
            Row row = rows.get(key);
            if (row == null) {
                row = new Row(key);
                rows.put(key, row);
                list.addView(row.box, Ui.FILL, Ui.WRAP);
            }
            row.update(item);
        }
        for (Long key : new HashSet<>(rows.keySet())) {
            if (!present.contains(key)) {
                Row removed = rows.remove(key);
                list.removeView(removed.box);
            }
        }
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    void close() {
        handler.removeCallbacksAndMessages(null);
        AlertDialog prompt = confirmation;
        confirmation = null;
        if (prompt != null) prompt.dismiss();
        AlertDialog previous = dialog;
        dialog = null;
        list = null;
        empty = null;
        rows.clear();
        ticket = 0;
        owner = 0;
        pending = false;
        if (previous != null) previous.dismiss();
    }
}
