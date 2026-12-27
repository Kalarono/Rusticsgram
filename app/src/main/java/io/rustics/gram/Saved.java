package io.rustics.gram;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Search and browse the current account's Saved Messages. */
final class Saved {
    private final MainActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<Entry> entries = new ArrayList<>();
    private AlertDialog dialog;
    private EditText query;
    private TextView status;
    private Button more;
    private Button chat;
    private BaseAdapter adapter;
    private long token;
    private boolean selected;
    private boolean active;
    private final Runnable search;

    private static final class Entry {
        final String text;
        final long message;
        Entry(String text, long message) { this.text = text; this.message = message; }
    }

    Saved(MainActivity activity) {
        this.activity = activity;
        search = () -> {
            if (active && query != null) activity.cmd("saved", "action", "search", "token", token,
                    "value", query.getText().toString().trim());
        };
    }

    void show() {
        close();
        token++;
        active = true;
        selected = false;
        entries.clear();
        Ui ui = activity.ui;
        LinearLayout form = ui.col();
        ui.pad(form, 16, 8);
        query = ui.field(Texts.get(R.string.saved_search), InputType.TYPE_CLASS_TEXT, 128);
        form.addView(query);
        status = ui.text(Texts.get(R.string.saved_loading), 14, ui.muted, false);
        form.addView(status);
        ListView list = ui.list();
        adapter = new BaseAdapter() {
            public int getCount() { return entries.size(); }
            public Object getItem(int position) { return entries.get(position); }
            public long getItemId(int position) { return position; }
            public boolean areAllItemsEnabled() { return false; }
            public boolean isEnabled(int position) { return entries.get(position).message > 0; }
            public View getView(int position, View convert, ViewGroup parent) {
                Entry entry = entries.get(position);
                TextView text = ui.text(entry.text, entry.message == 0 ? 14 : 16,
                        entry.message == 0 ? ui.muted : ui.ink, entry.message == 0);
                ui.pad(text, 12, 8);
                text.setMinHeight(ui.dp(48));
                text.setMaxLines(3);
                text.setEllipsize(TextUtils.TruncateAt.END);
                return text;
            }
        };
        list.setAdapter(adapter);
        int height = Math.min(ui.dp(240), activity.getResources().getDisplayMetrics().heightPixels / 3);
        form.addView(list, new LinearLayout.LayoutParams(-1, height));
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= entries.size()) return;
            long message = entries.get(position).message;
            if (message <= 0) return;
            selected = true;
            activity.cmd("saved", "action", "open", "token", token, "message", message);
            close();
        });
        more = new Button(activity);
        more.setText(Texts.get(R.string.saved_more));
        more.setVisibility(View.GONE);
        more.setOnClickListener(v -> activity.cmd("saved", "action", "more", "token", token));
        form.addView(more);
        chat = new Button(activity);
        chat.setText(Texts.get(R.string.saved_open_chat));
        chat.setEnabled(false);
        chat.setOnClickListener(v -> {
            selected = true;
            activity.cmd("saved", "action", "chat", "token", token);
            close();
        });
        form.addView(chat);
        final long current = token;
        dialog = new AlertDialog.Builder(activity).setTitle(Texts.get(R.string.saved_title))
                .setView(form).setNegativeButton(Texts.get(R.string.saved_close), null).create();
        dialog.setOnDismissListener(d -> {
            if (current == token) finish();
        });
        query.addTextChangedListener(new MainActivity.Watch() {
            @Override public void afterTextChanged(Editable text) {
                if (!active || current != token) return;
                handler.removeCallbacks(search);
                entries.clear();
                adapter.notifyDataSetChanged();
                more.setVisibility(View.GONE);
                status.setText(Texts.get(R.string.saved_loading));
                handler.postDelayed(search, 250);
            }
        });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        activity.cmd("saved", "action", "show", "token", token);
    }

    private void finish() {
        if (!active) return;
        active = false;
        handler.removeCallbacks(search);
        if (!selected) activity.cmd("saved", "action", "close", "token", token);
        entries.clear();
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    void close() {
        finish();
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
    }

    private String kind(String kind) {
        switch (kind) {
            case "text": return Texts.get(R.string.saved_text);
            case "photo": return Texts.get(R.string.saved_photo);
            case "video": return Texts.get(R.string.saved_video);
            case "audio": return Texts.get(R.string.saved_audio);
            case "file": return Texts.get(R.string.saved_file);
            case "voice": return Texts.get(R.string.saved_voice);
            case "videoNote": return Texts.get(R.string.saved_video_note);
            case "sticker": return Texts.get(R.string.saved_sticker);
            case "animation": return Texts.get(R.string.saved_animation);
            case "poll": return Texts.get(R.string.saved_poll);
            default: return Texts.get(R.string.saved_other);
        }
    }

    void event(JSONObject event) {
        if (!active || event.optLong("token", -1) != token ||
                !event.optString("query").equals(query.getText().toString().trim())) return;
        chat.setEnabled(event.optBoolean("chatReady"));
        JSONArray items = event.optJSONArray("items");
        Map<String, ArrayList<Entry>> groups = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        if (items != null) for (int i = 0; i < items.length() && i < 200; i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || item.optLong("message") <= 0) continue;
            String type = item.optString("kind");
            String key = item.optString("source") + "|" + type;
            if (!groups.containsKey(key)) {
                groups.put(key, new ArrayList<>());
                labels.put(key, item.optString("title") + " · " + kind(type));
            }
            groups.get(key).add(new Entry(item.optString("text"), item.optLong("message")));
        }
        entries.clear();
        for (String key : groups.keySet()) {
            entries.add(new Entry(labels.get(key), 0));
            entries.addAll(groups.get(key));
        }
        adapter.notifyDataSetChanged();
        status.setText(Texts.get(event.optBoolean("error") ? R.string.saved_error :
                event.optBoolean("loading") ? R.string.saved_loading :
                event.optBoolean("limitReached") ? R.string.saved_limit :
                entries.isEmpty() ? R.string.saved_empty : R.string.saved_title));
        more.setText(Texts.get(event.optBoolean("error") ? R.string.saved_retry : R.string.saved_more));
        more.setVisibility(event.optBoolean("more") && !event.optBoolean("loading") ? View.VISIBLE : View.GONE);
    }
}
