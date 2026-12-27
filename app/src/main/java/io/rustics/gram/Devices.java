package io.rustics.gram;

import android.app.AlertDialog;
import android.text.format.DateFormat;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/** Displays only the session information supplied by the engine. */
final class Devices {
    private static final AtomicLong SERIAL = new AtomicLong();
    private final MainActivity host;
    private AlertDialog dialog, confirmation;
    private LinearLayout content;
    private long token;
    private int slot, epoch;

    Devices(MainActivity host) { this.host = host; }

    private boolean inScope() { return host.connectionScope(slot, epoch); }

    void show() {
        close();
        if (host.client == null) return;
        slot = host.client.slot();
        epoch = host.client.epoch();
        if (!inScope()) return;
        token = SERIAL.incrementAndGet();
        ScrollView scroll = new ScrollView(host);
        content = host.ui.col();
        content.setBackgroundColor(host.ui.surface);
        host.ui.pad(content, 20, 16);
        scroll.addView(content, Ui.FILL, Ui.WRAP);
        loading();
        AlertDialog current = new AlertDialog.Builder(host)
                .setTitle(Texts.get(R.string.devices_title)).setView(scroll)
                .setNegativeButton(Texts.get(R.string.devices_close), null).create();
        dialog = current;
        if (current.getWindow() != null) current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        current.setOnDismissListener(d -> { if (dialog == current) finish(); });
        current.show();
        host.cmd("devicesOpen", "token", token);
    }

    private void label(String value, boolean bold) {
        TextView text = host.ui.text(value, 16, host.ui.ink, bold);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(text, Ui.FILL, Ui.WRAP);
    }

    private void loading() {
        content.removeAllViews();
        label(Texts.get(R.string.devices_loading), false);
    }

    private void button(String value, Runnable click) {
        Button button = host.ui.button(value, false, click);
        button.setSingleLine(false);
        button.setHorizontallyScrolling(false);
        content.addView(button, Ui.FILL, Ui.WRAP);
    }

    private void finish() {
        long previous = token;
        token = 0;
        dialog = null;
        content = null;
        if (confirmation != null) {
            AlertDialog old = confirmation;
            confirmation = null;
            old.dismiss();
        }
        if (previous != 0 && inScope()) host.cmd("devicesClose", "token", previous);
    }

    void close() {
        AlertDialog old = dialog;
        if (old == null) return;
        finish();
        old.dismiss();
    }

    void event(JSONObject event) {
        if (dialog == null || token == 0 || event.optLong("token") != token) return;
        if (!inScope()) { close(); return; }
        switch (event.optString("phase")) {
            case "list": showList(event); break;
            case "confirm": confirm(event); break;
            case "loading":
            case "working": loading(); break;
            case "error":
                content.removeAllViews();
                label(Texts.get(R.string.devices_error), false);
                button(Texts.get(R.string.devices_retry), () -> {
                    if (dialog == null || !inScope()) return;
                    token = SERIAL.incrementAndGet();
                    loading();
                    host.cmd("devicesOpen", "token", token);
                });
                break;
        }
    }

    private void showList(JSONObject event) {
        content.removeAllViews();
        JSONArray rows = event.optJSONArray("sessions");
        long revision = event.optLong("revision");
        long scope = token;
        if (rows == null || revision <= 0) return;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String name = row.optString("device", "").trim();
            if (name.isEmpty()) name = Texts.get(R.string.devices_unknown);
            label(name, true);
            String details = (row.optString("app", "") + " " + row.optString("platform", "")).trim();
            long date = row.optLong("lastActive");
            if (date > 0) {
                String formatted = DateFormat.getDateFormat(host).format(new Date(date * 1000));
                details = details.isEmpty() ? formatted : details + " · " + formatted;
            }
            if (!details.isEmpty()) label(details, false);
            if (row.optBoolean("current", false)) label(Texts.get(R.string.devices_current), false);
            else if (row.has("current") && !row.isNull("current") && !row.optBoolean("current", true)) {
                int index = row.optInt("index", -1);
                button(Texts.get(R.string.devices_terminate), () -> {
                    if (dialog != null && token == scope && inScope())
                        host.cmd("devicesSelect", "token", scope, "revision", revision, "index", index);
                });
            }
            host.ui.gap(content, 12);
        }
    }

    private void confirm(JSONObject event) {
        long action = event.optLong("action"), scope = token;
        if (action <= 0 || confirmation != null) return;
        AlertDialog current = new AlertDialog.Builder(host)
                .setTitle(Texts.get(R.string.devices_terminate))
                .setMessage(event.optString("device", "").isEmpty()
                        ? Texts.get(R.string.devices_warning)
                        : event.optString("device") + "\n\n" + Texts.get(R.string.devices_warning))
                .setNegativeButton(Texts.get(R.string.devices_cancel), (d, w) -> {})
                .setPositiveButton(Texts.get(R.string.devices_terminate), (d, w) -> {
                    confirmation = null;
                    if (dialog != null && token == scope && inScope())
                        host.cmd("devicesConfirm", "token", scope, "action", action);
                }).create();
        confirmation = current;
        if (current.getWindow() != null) current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        current.setOnDismissListener(d -> {
            if (confirmation == current) {
                confirmation = null;
                if (dialog != null && token == scope && inScope())
                    host.cmd("devicesCancel", "token", scope, "action", action);
            }
        });
        current.show();
    }
}
