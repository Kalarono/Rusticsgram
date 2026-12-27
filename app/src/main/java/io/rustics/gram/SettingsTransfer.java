package io.rustics.gram;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Map;

/** User-selected document transfer. No account data is included in the document. */
final class SettingsTransfer {
    private static final int EXPORT=5101, IMPORT=5102;
    private final MainActivity host;
    private int pending;
    private long serial;
    private Scope pendingScope;

    SettingsTransfer(MainActivity host) { this.host=host; }

    private static final class Scope {
        final int slot,epoch;
        final long owner;
        Scope(MainActivity host) {
            slot=host.client==null?0:host.client.slot();
            epoch=host.client==null?0:host.client.epoch();
            owner=host.downloads==null?0:host.downloads.portableOwner();
        }
        boolean matches(MainActivity host) {
            Scope now=new Scope(host);
            return slot==now.slot && epoch==now.epoch && owner==now.owner;
        }
    }

    void show() {
        new AlertDialog.Builder(host).setTitle(Texts.get(R.string.transfer_settings_title))
                .setItems(new String[]{Texts.get(R.string.transfer_settings_export),Texts.get(R.string.transfer_settings_import)},
                        (dialog,which)->pick(which==0))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).show();
    }

    private void pick(boolean export) {
        if(pending!=0) return;
        Intent intent=new Intent(export?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        if(export) intent.putExtra(Intent.EXTRA_TITLE,"rusticsgram-settings.json");
        pending=export?EXPORT:IMPORT;
        pendingScope=new Scope(host);
        serial++;
        try { host.startActivityForResult(intent,pending); }
        catch(android.content.ActivityNotFoundException | SecurityException unavailable) {
            pending=0;
            pendingScope=null;
            host.notice(Texts.get(R.string.transfer_settings_error));
        }
    }

    boolean result(int requestCode,int resultCode,Intent data) {
        if(requestCode!=EXPORT && requestCode!=IMPORT) return false;
        // A recreated activity or a superseded picker cannot apply an old result.
        if(pending!=requestCode || pendingScope==null) return true;
        Scope scope=pendingScope;
        long operation=serial;
        pending=0;
        pendingScope=null;
        if(resultCode!=Activity.RESULT_OK) return true;
        if(!current(scope,operation)) {
            if(alive()) host.notice(Texts.get(R.string.transfer_settings_stale));
            return true;
        }
        Uri uri=data==null?null:data.getData();
        if(uri==null || !"content".equals(uri.getScheme())) {
            host.notice(Texts.get(R.string.transfer_settings_error));
            return true;
        }
        if(requestCode==EXPORT) {
            try {
                int[] limits=host.downloads==null?null:host.downloads.portableLimits();
                byte[] bytes=SettingsFile.snapshot(AppSettings.preferences(host),limits).encode();
                ContentResolver resolver=host.getContentResolver();
                new Thread(()->{
                    boolean ok=false, written=false;
                    try {
                        try(OutputStream out=resolver.openOutputStream(uri,"wt")) {
                            if(out==null) throw new IOException();
                            out.write(bytes);
                            out.flush();
                        }
                        written=true;
                        try(InputStream in=resolver.openInputStream(uri)) {
                            if(!Arrays.equals(bytes,readBack(in))) throw new IOException();
                        }
                        ok=true;
                    } catch(IOException | RuntimeException ignored) {}
                    final boolean success=ok, closed=written;
                    host.runOnUiThread(()->{
                        if(current(scope,operation)) host.notice(Texts.get(success?
                                R.string.transfer_settings_exported:closed?R.string.transfer_settings_verify_failed:R.string.transfer_settings_write_failed));
                    });
                },"settings-export").start();
            } catch(IOException | RuntimeException error) {
                host.notice(Texts.get(R.string.transfer_settings_error));
            }
        } else {
            ContentResolver resolver=host.getContentResolver();
            new Thread(()->{
                SettingsFile file=null;
                try(InputStream in=resolver.openInputStream(uri)) { file=SettingsFile.read(in); }
                catch(IOException | RuntimeException ignored) {}
                final SettingsFile parsed=file;
                host.runOnUiThread(()->{
                    if(!alive()) return;
                    if(!current(scope,operation)) {
                        host.notice(Texts.get(R.string.transfer_settings_stale));
                    } else if(parsed==null) {
                        host.notice(Texts.get(R.string.transfer_settings_error));
                    } else if(parsed.limits()!=null && scope.owner==0) {
                        host.notice(Texts.get(R.string.transfer_settings_profile_required));
                    } else confirm(parsed,scope,operation);
                });
            },"settings-import").start();
        }
        return true;
    }

    private static byte[] readBack(InputStream in) throws IOException {
        if(in==null) throw new IOException();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[1024];
        int n;
        while((n=in.read(buffer))!=-1) {
            if(n==0 || out.size()+n>SettingsFile.MAX_BYTES) throw new IOException();
            out.write(buffer,0,n);
        }
        return out.toByteArray();
    }

    private boolean alive() { return !host.isFinishing() && !host.isDestroyed(); }
    private boolean current(Scope scope,long operation) {
        return alive() && serial==operation && scope.matches(host);
    }

    private void confirm(SettingsFile file,Scope scope,long operation) {
        int[] limits=file.limits();
        String message=limits==null?Texts.get(R.string.transfer_settings_confirm_interface):
                String.format(Texts.locale(),Texts.get(R.string.transfer_settings_confirm_limits),limits[0]/1048576,limits[1]/1048576);
        new AlertDialog.Builder(host).setTitle(Texts.get(R.string.transfer_settings_import))
                .setMessage(message).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.transfer_settings_apply),(d,w)->{
                    if(!current(scope,operation)) {
                        host.notice(Texts.get(R.string.transfer_settings_stale));
                        return;
                    }
                    if(host.calls.active()) {
                        host.notice(Texts.get(R.string.transfer_settings_call));
                        return;
                    }
                    apply(file);
                }).show();
    }

    private void apply(SettingsFile file) {
        SharedPreferences prefs=AppSettings.preferences(host);
        Map<String,?> previous=prefs.getAll();
        SharedPreferences.Editor restore=prefs.edit();
        try { SettingsFile.restoreInterface(restore,previous); }
        catch(IllegalStateException invalid) {
            host.notice(Texts.get(R.string.transfer_settings_apply_failed));
            return;
        }
        SharedPreferences.Editor edit=prefs.edit();
        file.writeInterface(edit);
        boolean saved;
        try { saved=edit.commit(); }
        catch(RuntimeException failure) { saved=false; }
        int[] limits=file.limits();
        if(saved && limits!=null) {
            try { saved=host.downloads!=null && host.downloads.applyPortableLimits(limits[0],limits[1]); }
            catch(RuntimeException failure) { saved=false; }
        }
        if(!saved) {
            try { restore.commit(); } catch(RuntimeException ignored) {}
            host.notice(Texts.get(R.string.transfer_settings_apply_failed));
            return;
        }
        String language=prefs.getString("ui.language","ru");
        if(!language.equals(previous.containsKey("ui.language")?previous.get("ui.language"):"ru")) {
            Texts.configure(host);
            MusicService.refreshLanguage();
            host.cmd("language","value",language);
        }
        host.recreate();
    }
}
