package io.rustics.gram;

import android.app.Dialog;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import static io.rustics.gram.Ui.FILL;
import static io.rustics.gram.Ui.WRAP;

// The site cannot hide the native domain and exit controls or intercept their taps.
final class MiniWindow {
    interface Actions { void send(String name); void close(); }
    final Button primary;
    final ImageButton back,exit;
    private final MainActivity host;
    private final Dialog dialog;
    private final LinearLayout root;
    private final TextView loading;

    MiniWindow(MainActivity host,String site,Actions actions){
        this.host=host;
        Ui ui=host.ui;
        dialog=Dialogs.track(new Dialog(host,R.style.AppTheme));
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d->actions.close());
        root=ui.col();
        root.setBackgroundColor(ui.panel);
        LinearLayout bar=ui.row();
        back=ui.icon(R.drawable.ic_back,Texts.get(R.string.mini_back),()->actions.send("back_button_pressed"));
        bar.addView(back,ui.dp(48),ui.dp(48));
        TextView address=ui.text(site,16,ui.ink,true);
        address.setTextDirection(View.TEXT_DIRECTION_LTR);
        address.setSingleLine(true);
        address.setEllipsize(TextUtils.TruncateAt.START);
        address.setContentDescription(Texts.get(R.string.mini_domain)+" "+site);
        address.setGravity(Gravity.CENTER_VERTICAL);
        ui.pad(address,12,4);
        ui.flex(bar,address);
        exit=ui.icon(R.drawable.ic_close,Texts.get(R.string.mini_close),actions::close);
        bar.addView(exit,ui.dp(48),ui.dp(48));
        root.addView(bar,FILL,WRAP);
        View divider=new View(host);
        divider.setBackgroundColor(ui.divider);
        root.addView(divider,FILL,Math.max(1,ui.dp(1)));
        loading=ui.text(Texts.get(R.string.mini_loading),14,ui.muted,false);
        loading.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(loading,12,6);
        root.addView(loading,FILL,WRAP);
        primary=ui.button("",true,()->actions.send("main_button_pressed"));
        primary.setMaxLines(2);
        primary.setEllipsize(TextUtils.TruncateAt.END);
        reset();
    }

    void show(View web){
        Window window=dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(Build.VERSION.SDK_INT>=30){
            window.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v,insets)->{
                android.graphics.Insets edges=insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(edges.left,edges.top,edges.right,edges.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        host.ui.flex(root,web);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(FILL,WRAP);
        int margin=host.ui.dp(8);
        lp.setMargins(margin,margin,margin,margin);
        root.addView(primary,lp);
        dialog.setContentView(root);
        dialog.show();
        window.setLayout(FILL,FILL);
    }
    void ready(){loading.setVisibility(View.GONE);}
    void back(boolean visible){back.setVisibility(visible?View.VISIBLE:View.GONE);}
    void main(String value){
        primary.setEnabled(!value.isEmpty() && value.charAt(0)=='1');
        primary.setText(value.isEmpty()?"":value.substring(1));
        primary.setAlpha(primary.isEnabled()?1f:.65f);
        primary.setVisibility(value.isEmpty()?View.GONE:View.VISIBLE);
    }
    void reset(){main("");back(false);loading.setVisibility(View.VISIBLE);}
    void dismiss(){
        dialog.setOnDismissListener(null);
        if(dialog.isShowing())dialog.dismiss();
        root.removeAllViews();
    }
}
