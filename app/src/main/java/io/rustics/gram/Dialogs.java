package io.rustics.gram;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.view.Window;
import android.view.WindowManager;
import java.util.ArrayList;
import java.util.WeakHashMap;

/** Dialogs have their own windows. Protect them even when a delayed callback calls show(). */
final class Dialogs {
    private final MainActivity host;
    private final WeakHashMap<Dialog,Boolean> windows=new WeakHashMap<>();

    Dialogs(MainActivity host){this.host=host;}

    static AlertDialog.Builder alert(Context context){
        return new AlertDialog.Builder(context){
            @Override public AlertDialog create(){return track(super.create());}
        };
    }

    static <D extends Dialog> D track(D dialog){
        Context owner=dialog.getContext();
        while(owner instanceof ContextWrapper && !(owner instanceof MainActivity)){
            Context base=((ContextWrapper)owner).getBaseContext();
            if(base==owner)break;
            owner=base;
        }
        if(owner instanceof MainActivity)((MainActivity)owner).dialogs.register(dialog);
        return dialog;
    }

    private void register(Dialog dialog){
        if(!windows.containsKey(dialog))windows.put(dialog,false);
        if(DeviceLock.enabled(host))secure(dialog);
        if(host.deviceLock!=null && host.deviceLock.locked())block(dialog);
    }

    private void secure(Dialog dialog){
        Window window=dialog.getWindow();
        if(window!=null)window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void block(Dialog dialog){
        if(Boolean.TRUE.equals(windows.get(dialog)))return;
        windows.put(dialog,true);
        if(dialog.isShowing())dialog.dismiss();
        // Do not inflate the decor: API 23's AlertController still needs to request window features.
        Window window=dialog.getWindow();
        if(window==null)return;
        WindowManager.LayoutParams params=window.getAttributes();
        params.flags|=WindowManager.LayoutParams.FLAG_SECURE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                |WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        params.alpha=params.dimAmount=0;
        window.setAttributes(params);
        dialog.setOnShowListener(ignored->dialog.dismiss());
    }

    void protectAll(){
        for(Dialog dialog:new ArrayList<>(windows.keySet()))if(dialog!=null)secure(dialog);
    }

    void dismissAll(){
        for(Dialog dialog:new ArrayList<>(windows.keySet())){
            if(dialog==null)continue;
            block(dialog);
        }
    }
}
