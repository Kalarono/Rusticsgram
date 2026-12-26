package io.rustics.gram;

import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Global search stays separate from the chat-name search in the inbox. */
final class GlobalSearch {
    private final MainActivity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final EditText query;
    private final TextView status;
    private final Button more;
    private final ArrayAdapter<String> adapter;
    private final AlertDialog dialog;
    private JSONArray items = new JSONArray();
    private boolean closed;
    private boolean selected;
    private final Runnable search;

    GlobalSearch(MainActivity activity) {
        this.activity = activity;
        Ui ui = activity.ui;
        LinearLayout form = ui.col();
        ui.pad(form, 16, 8);
        query = ui.field("Поиск сообщений", InputType.TYPE_CLASS_TEXT, 128);
        search = () -> activity.cmd("globalSearch", "value", query.getText().toString().trim());
        query.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((view, action, event) -> {
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
            handler.removeCallbacks(search);
            search.run();
            android.view.inputmethod.InputMethodManager keyboard =
                    (android.view.inputmethod.InputMethodManager) activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(query.getWindowToken(),0);
            query.clearFocus();
            return true;
        });
        form.addView(query);
        status = ui.text("Введите текст для поиска", 14, ui.muted, false);
        form.addView(status);
        ListView list = ui.list();
        adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, new ArrayList<>());
        list.setAdapter(adapter);
        form.addView(list, new LinearLayout.LayoutParams(-1, ui.dp(160)));
        more = new Button(activity);
        more.setText("Ещё");
        more.setVisibility(View.GONE);
        more.setOnClickListener(v -> activity.cmd("globalMore"));
        form.addView(more);
        dialog = new AlertDialog.Builder(activity).setTitle("Поиск сообщений")
                .setView(form).setNegativeButton("Закрыть", null).create();
        dialog.setOnDismissListener(d -> {
            if (!closed) {
                closed = true;
                handler.removeCallbacks(search);
                if (!selected) activity.cmd("globalClose");
            }
        });
        query.addTextChangedListener(new MainActivity.Watch() {
            @Override public void afterTextChanged(Editable text) {
                handler.removeCallbacks(search);
                items = new JSONArray();
                adapter.clear();
                more.setVisibility(View.GONE);
                status.setText(text.toString().trim().isEmpty() ? "Введите текст для поиска" : "Поиск…");
                handler.postDelayed(search, 250);
            }
        });
        list.setOnItemClickListener((parent, view, position, id) -> {
            JSONObject row = items.optJSONObject(position);
            if (row == null) return;
            selected = true;
            activity.cmd("globalOpen", "chat", row.optLong("chat"), "message", row.optLong("message"));
            dialog.dismiss();
        });
    }

    void show() {
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    void show(String initial) { show(); query.setText(initial); }
    void close() { dialog.dismiss(); }

    void render(JSONObject event) {
        if (closed || !event.optString("query").equals(query.getText().toString().trim())) return;
        JSONArray found = event.optJSONArray("items");
        items = found == null ? new JSONArray() : found;
        adapter.setNotifyOnChange(false);
        adapter.clear();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) adapter.add(item.optString("title", "Чат") + "\n" + item.optString("text"));
        }
        adapter.notifyDataSetChanged();
        boolean loading = event.optBoolean("loading");
        status.setText(event.optBoolean("error") ? "Не удалось выполнить поиск. Попробуйте ещё раз." :
                loading ? "Поиск…" : items.length() == 0 ? "Ничего не найдено" :
                event.optBoolean("limitReached") ? "Уточните запрос, чтобы найти больше сообщений" : "Найденные сообщения");
        more.setVisibility(event.optBoolean("more") && !loading ? View.VISIBLE : View.GONE);
        more.setText(event.optBoolean("error") ? "Повторить" : "Ещё");
    }
}
