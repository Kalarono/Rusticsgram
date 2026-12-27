package io.rustics.gram;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;

/** Displays only the sanitized connection information returned by the engine. */
final class ConnectionDiagnostics {
    private static final AtomicLong SERIAL = new AtomicLong();
    private final MainActivity host;
    final SavedProxies saved;
    private AlertDialog dialog;
    private TextView message;
    private long token;
    private long windowSerial;
    private int slot, epoch;
    private boolean editing;

    ConnectionDiagnostics(MainActivity host) {
        this.host = host;
        saved = new SavedProxies(host);
    }

    private boolean begin(boolean editor) {
        close();
        if (host.client == null) return false;
        slot = host.client.slot();
        epoch = host.client.epoch();
        editing = editor;
        return currentScope();
    }

    void show() {
        if (!begin(false)) return;
        long window = ++windowSerial;
        Ui ui = host.ui;
        ScrollView scroll = new ScrollView(host);
        LinearLayout content = ui.col();
        content.setBackgroundColor(ui.surface);
        ui.pad(content, 20, 16);
        scroll.addView(content, Ui.FILL, Ui.WRAP);
        content.addView(ui.text(Texts.get(R.string.ui_connection_diagnostics), 20, ui.ink, true), Ui.FILL, Ui.WRAP);
        ui.gap(content, 12);
        message = ui.text(Texts.get(R.string.ui_checking_connection), 16, ui.ink, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(message, Ui.FILL, Ui.WRAP);
        ui.gap(content, 12);
        content.addView(action(Texts.get(R.string.ui_configure_proxy), () -> {
            if (window != windowSerial) return;
            boolean valid = currentScope();
            close();
            if (valid) host.proxy();
        }), Ui.FILL, Ui.WRAP);
        content.addView(action(Texts.get(R.string.ui_check_again), () -> {
            if (window == windowSerial) refresh();
        }), Ui.FILL, Ui.WRAP);
        content.addView(action(Texts.get(R.string.ui_close), () -> {
            if (window == windowSerial) close();
        }), Ui.FILL, Ui.WRAP);
        AlertDialog current = new AlertDialog.Builder(host).setView(scroll).create();
        dialog = current;
        current.setOnDismissListener(d -> {
            if (dialog == current) finish();
        });
        current.show();
        refresh();
    }

    void editProxy() {
        if (!begin(true)) return;
        long window = ++windowSerial;
        Ui ui = host.ui;
        ScrollView scroll = new ScrollView(host);
        LinearLayout form = ui.col();
        form.setBackgroundColor(ui.surface);
        ui.pad(form, 20, 16);
        scroll.addView(form, Ui.FILL, Ui.WRAP);
        form.addView(ui.text(Texts.get(R.string.ui_mtproto_proxy_2), 20, ui.ink, true), Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_saved_proxies), () -> {
            if (window != windowSerial || !currentScope()) return;
            close();
            saved.show(null,null,null);
        }), Ui.FILL, Ui.WRAP);
        ui.gap(form, 12);
        EditText server = ui.field(Texts.get(R.string.ui_server), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 255);
        EditText port = ui.field(Texts.get(R.string.ui_port), InputType.TYPE_CLASS_NUMBER, 5);
        EditText secret = ui.field(Texts.get(R.string.ui_secret), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 512);
        MainActivity.Watch edited = new MainActivity.Watch() {
            @Override public void afterTextChanged(Editable ignored) {
                if (window != windowSerial || token == 0) return;
                if (currentScope()) host.cmd("connectionDiagnosticsClose", "token", token);
                token = 0;
                message.setText("");
            }
        };
        for (EditText field : new EditText[]{server, port, secret}) {
            field.addTextChangedListener(edited);
            form.addView(field, Ui.FILL, Ui.WRAP);
            ui.gap(form, 8);
        }
        message = ui.text("", 15, ui.muted, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        form.addView(message, Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_check_without_enabling), () -> {
            if (window != windowSerial || !currentScope()) return;
            token = SERIAL.incrementAndGet();
            message.setText(Texts.get(R.string.ui_checking_proxy));
            host.cmd("connectionDiagnostics", "candidate", true, "token", token,
                    "host", server.getText().toString(), "port", port.getText().toString(),
                    "secret", secret.getText().toString());
        }), Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_save_without_enabling), () -> {
            if (window != windowSerial || !currentScope()) return;
            String address=server.getText().toString(), number=port.getText().toString(), key=secret.getText().toString();
            if(address.trim().isEmpty() || number.isEmpty() || key.trim().isEmpty()){
                message.setText(Texts.get(R.string.ui_enter_the_proxy_address_port_and_secret));
                return;
            }
            close();
            saved.show(address,number,key);
        }), Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_enable), () -> {
            if (window != windowSerial || !currentScope()) return;
            host.cmd("proxy", "host", server.getText().toString(), "port", port.getText().toString(),
                    "secret", secret.getText().toString());
            close();
        }), Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_disconnect), () -> {
            if (window != windowSerial || !currentScope()) return;
            host.cmd("noProxy");
            close();
        }), Ui.FILL, Ui.WRAP);
        form.addView(action(Texts.get(R.string.ui_cancel), () -> {
            if (window == windowSerial) close();
        }), Ui.FILL, Ui.WRAP);
        AlertDialog current = new AlertDialog.Builder(host).setView(scroll).create();
        dialog = current;
        if (current.getWindow() != null) current.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        current.setOnDismissListener(d -> {
            if (dialog == current) finish();
            secret.setText("");
        });
        current.show();
    }

    private Button action(String title, Runnable click) {
        Button button = host.ui.button(title, false, click);
        button.setSingleLine(false);
        button.setHorizontallyScrolling(false);
        button.setMaxLines(Integer.MAX_VALUE);
        button.setGravity(Gravity.CENTER);
        return button;
    }

    private boolean currentScope() {
        return host.connectionScope(slot, epoch);
    }

    private void refresh() {
        if (dialog == null) return;
        if (!currentScope()) { close(); return; }
        token = SERIAL.incrementAndGet();
        message.setText(Texts.get(R.string.ui_checking_connection));
        host.cmd("connectionDiagnostics", "token", token);
    }

    private void finish() {
        long previous = token;
        dialog = null;
        message = null;
        token = 0;
        windowSerial++;
        if (previous != 0 && currentScope()) host.cmd("connectionDiagnosticsClose", "token", previous);
    }

    void close() {
        saved.close();
        if (dialog == null) return;
        AlertDialog previous = dialog;
        finish();
        previous.dismiss();
    }

    void event(JSONObject event) {
        if (dialog == null || token == 0 || event.optLong("token") != token) return;
        if (!currentScope()) { close(); return; }
        String state;
        switch (event.optString("state")) {
            case "connectionStateWaitingForNetwork": state = Texts.get(R.string.ui_waiting_for_network_check_your_devices_connection); break;
            case "connectionStateConnectingToProxy": state = Texts.get(R.string.ui_connecting_to_proxy); break;
            case "connectionStateConnecting": state = Texts.get(R.string.ui_connecting_to_telegram); break;
            case "connectionStateUpdating": state = Texts.get(R.string.ui_connected_updating_data); break;
            case "connectionStateReady": state = Texts.get(R.string.ui_connection_to_telegram_is_working); break;
            default: state = Texts.get(R.string.ui_connection_status_is_still_unknown);
        }
        String route = Texts.get(R.string.ui_proxy_hasnt_been_identified_yet);
        if (!event.isNull("proxy")) {
            if (!event.optBoolean("proxy")) route = Texts.get(R.string.ui_direct_connection_no_proxy);
            else {
                String type;
                switch (event.optString("proxyType")) {
                    case "mtproto": type = "MTProto"; break;
                    case "socks5": type = "SOCKS5"; break;
                    case "http": type = "HTTP"; break;
                    case "web": type = "Web"; break;
                    default: type = Texts.get(R.string.ui_of_another_type);
                }
                route = Texts.get(R.string.ui_using_proxy) + type + ".";
            }
        }
        String result;
        switch (event.optString("phase")) {
            case "testing": result = Texts.get(R.string.ui_measuring_latency); break;
            case "done": result = Texts.get(R.string.ui_latency_to_telegram_server) + event.optLong("latencyMs") + Texts.get(R.string.ui_ms); break;
            case "error": result = reason(event.optString("reason")); break;
            default: result = Texts.get(R.string.ui_checking_configuration);
        }
        message.setText(editing ? result : Texts.get(R.string.ui_tdlib_state) + state + "\n\n" + route + "\n" + result);
    }

    static String reason(String reason) {
        switch (reason) {
            case "timeout": return Texts.get(R.string.ui_the_server_didnt_respond_in_time_check);
            case "rateLimit": return Texts.get(R.string.ui_too_many_attempts_try_again_later);
            case "denied": return Texts.get(R.string.ui_the_server_rejected_the_request);
            case "proxy": return Texts.get(R.string.ui_check_the_proxy_settings);
            case "network": return Texts.get(R.string.ui_couldnt_reach_the_server_check_your_network);
            case "invalid": return Texts.get(R.string.ui_telegram_rejected_the_request_parameters);
            case "unsupported": return Texts.get(R.string.ui_web_proxy_checking_is_unavailable_in_this);
            default: return Texts.get(R.string.ui_connection_check_unavailable);
        }
    }
}
