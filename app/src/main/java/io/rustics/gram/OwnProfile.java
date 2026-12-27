package io.rustics.gram;

import android.content.Intent;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import org.json.JSONObject;

final class OwnProfile {
    private static final java.util.concurrent.atomic.AtomicLong NEXT = new java.util.concurrent.atomic.AtomicLong();
    private final MainActivity host;
    private long owner, session;
    private AlertDialog dialog;
    private EditText first,last,bio,username;
    private ImageView avatar;
    private TextView status;
    private Button saveName,saveBio,saveUsername,photo,retry;
    private boolean baseLoaded,bioLoaded,loadFailed;
    private boolean picking,suspended,restoringBase,restoringBio;
    private int slot,epoch;
    private long preparation;
    private Uri selected;
    private String oldFirst="",oldLast="",oldBio="",oldUsername="",pending="",submitted="",awaiting="";
    private String submittedLast="";
    OwnProfile(MainActivity host) { this.host=host; }
    void show() {
        close();
        if(host.currentUser<=0)return;
        owner=host.currentUser;
        slot=host.client==null?0:host.client.slot();
        epoch=host.client==null?0:host.client.epoch();
        session=NEXT.incrementAndGet();
        command("open");
        form();
    }
    private void command(String action,Object... fields) {
        Object[] args=new Object[6+fields.length];
        args[0]="action"; args[1]=action; args[2]="owner"; args[3]=owner;
        args[4]="session"; args[5]=session;
        System.arraycopy(fields,0,args,6,fields.length);
        host.cmd("ownProfile",args);
    }
    void close() {
        if(session!=0)command("close");
        preparation++;
        owner=session=0;
        AlertDialog old=dialog;
        dialog=null;
        if(old!=null)old.dismiss();
        baseLoaded=bioLoaded=loadFailed=false;
        picking=suspended=restoringBase=restoringBio=false;
        selected=null;
        oldFirst=oldLast=oldBio=oldUsername=pending=submitted=submittedLast=awaiting="";
    }
    void pause() {
        if(!picking || !valid()) { close(); return; }
        command("close");
        session=0;
        suspended=true;
        preparation++;
        if(host.deviceLock.locked() && dialog!=null){
            // The old window is permanently covered. Keep the picker and its unsaved fields.
            AlertDialog old=dialog;
            dialog=null;
            old.dismiss();
        }
    }
    void resume() {
        if(!suspended)return;
        if(!sameAccount()) { close(); return; }
        suspended=false;
        session=NEXT.incrementAndGet();
        restoringBase=restoringBio=true;
        baseLoaded=bioLoaded=loadFailed=false;
        if(dialog==null){
            String given=first.getText().toString(), family=last.getText().toString();
            String about=bio.getText().toString(), handle=username.getText().toString();
            form();
            first.setText(given);
            last.setText(family);
            bio.setText(about);
            username.setText(handle);
        }
        command("open");
        controls();
        if(selected!=null) { Uri uri=selected; selected=null; prepare(uri); }
    }
    private String label(int id) { return Texts.get(id); }
    private int dp(int value) { return Math.round(value*host.getResources().getDisplayMetrics().density); }
    private EditText field(LinearLayout layout,int label,int limit) {
        EditText edit=new EditText(host);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setHint(label(label));
        edit.setContentDescription(label(label));
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        layout.addView(edit);
        return edit;
    }
    private Button button(LinearLayout layout,int label,Runnable action) {
        Button button=new Button(host);
        button.setText(label(label));
        button.setOnClickListener(v->action.run());
        layout.addView(button);
        return button;
    }
    private void form() {
        ScrollView scroll=new ScrollView(host);
        LinearLayout layout=new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20),dp(8),dp(20),dp(12));
        scroll.addView(layout);
        avatar=new ImageView(host);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        layout.addView(avatar, new LinearLayout.LayoutParams(dp(72),dp(72)));
        photo=button(layout,R.string.own_profile_photo,this::pick);
        first=field(layout,R.string.own_profile_first,64);
        last=field(layout,R.string.own_profile_last,64);
        saveName=button(layout,R.string.own_profile_save_name,()->save("name"));
        bio=field(layout,R.string.own_profile_bio,4096);
        saveBio=button(layout,R.string.own_profile_save_bio,()->save("bio"));
        username=field(layout,R.string.own_profile_username,32);
        saveUsername=button(layout,R.string.own_profile_save_username,()->save("username"));
        status=new TextView(host);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(status);
        retry=button(layout,R.string.own_profile_retry,this::retryLoad);
        AlertDialog shown=Dialogs.alert(host).setTitle(label(R.string.own_profile_title))
                .setView(scroll).setNegativeButton(label(R.string.own_profile_close),null).create();
        dialog=shown;
        shown.setOnDismissListener(d->{ if(dialog==shown)close(); });
        controls();
        shown.show();
    }
    private void controls() {
        if(dialog==null)return;
        boolean ready=baseLoaded && bioLoaded && !loadFailed && pending.isEmpty() && awaiting.isEmpty();
        for(View v:new View[]{first,last,bio,username,saveName,saveBio,saveUsername,photo})v.setEnabled(ready);
        retry.setVisibility(loadFailed?View.VISIBLE:View.GONE);
        status.setText(loadFailed?label(R.string.own_profile_load_error):!pending.isEmpty() || !awaiting.isEmpty()?label(R.string.own_profile_saving):
                !baseLoaded || !bioLoaded?label(R.string.own_profile_loading):"");
    }
    private void retryLoad() {
        if(!valid()) { close(); return; }
        command("close");
        session=NEXT.incrementAndGet();
        restoringBase=restoringBio=true;
        baseLoaded=bioLoaded=loadFailed=false;
        awaiting="";
        command("open");
        controls();
    }
    private void save(String field) {
        if(!valid() || !baseLoaded || !bioLoaded || !pending.isEmpty() || !awaiting.isEmpty())return;
        String a=first.getText().toString(), b=last.getText().toString();
        String value=field.equals("bio")?bio.getText().toString():username.getText().toString();
        if(field.equals("name") && (a.trim().isEmpty() || a.length()>64 || b.length()>64 ||
                a.contains("\n") || a.contains("\r") || b.contains("\n") || b.contains("\r"))){
            status.setText(label(R.string.own_profile_invalid_name)); return;
        }
        if(field.equals("bio") && (value.contains("\n") || value.contains("\r"))){
            status.setText(label(R.string.own_profile_invalid_bio)); return;
        }
        if(field.equals("username") && !value.matches("[A-Za-z0-9_]{0,32}")){
            status.setText(label(R.string.own_profile_invalid_username)); return;
        }
        pending=field;
        submitted=field.equals("name")?a:value;
        submittedLast=b;
        controls();
        if(field.equals("name"))command(field,"first",a,"last",b);
        else command(field,field,value);
    }
    private boolean sameAccount() {
        return owner>0 && owner==host.currentUser && (host.client==null?slot==0:
                host.client.slot()==slot && host.client.epoch()==epoch);
    }
    private boolean valid() { return session>0 && sameAccount() && !suspended; }
    private void replace(EditText edit,String previous,String next,boolean force) {
        if(force || edit.getText().toString().equals(previous))edit.setText(next);
    }
    void event(JSONObject event) {
        if(!valid() || event.optLong("owner")!=owner || event.optLong("session")!=session)return;
        String kind=event.optString("kind");
        if(kind.equals("base")) {
            String f=event.optString("first"), l=event.optString("last"), u=event.optString("username");
            boolean nameSaved=awaiting.equals("name"), usernameSaved=awaiting.equals("username");
            replace(first,oldFirst,f,!baseLoaded && !restoringBase || nameSaved && first.getText().toString().equals(submitted));
            replace(last,oldLast,l,!baseLoaded && !restoringBase || nameSaved && last.getText().toString().equals(submittedLast));
            replace(username,oldUsername,u,!baseLoaded && !restoringBase || usernameSaved && username.getText().toString().equals(submitted));
            if(nameSaved || usernameSaved || awaiting.equals("photo"))awaiting="";
            oldFirst=f; oldLast=l; oldUsername=u; baseLoaded=true;
            restoringBase=false;
            String image=event.optString("avatar","");
            try {
                byte[] bytes=Base64.decode(image,Base64.DEFAULT);
                avatar.setImageBitmap(bytes.length==0?null:BitmapFactory.decodeByteArray(bytes,0,bytes.length));
            } catch(IllegalArgumentException ignored) { avatar.setImageDrawable(null); }
        } else if(kind.equals("bio")) {
            String b=event.optString("bio");
            replace(bio,oldBio,b,!bioLoaded && !restoringBio || awaiting.equals("bio") && bio.getText().toString().equals(submitted));
            if(awaiting.equals("bio"))awaiting="";
            oldBio=b; bioLoaded=true;
            restoringBio=false;
        } else if(kind.equals("loadError")) {
            loadFailed=true;
            awaiting="";
        } else if(kind.equals("saved") || kind.equals("error")) {
            if(!pending.equals(event.optString("field")))return;
            if(kind.equals("saved"))awaiting=pending;
            pending="";
            controls();
            status.setText(label(kind.equals("saved")?R.string.own_profile_saved:R.string.own_profile_error));
            if(kind.equals("error"))submitted=submittedLast="";
            return;
        } else return;
        controls();
    }
    private void pick() {
        if(!valid() || !pending.isEmpty() || picking)return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        picking=true;
        try { host.startActivityForResult(intent,5104); }
        catch(android.content.ActivityNotFoundException | SecurityException ex) {
            picking=false;
            status.setText(label(R.string.own_profile_photo_error));
        }
    }
    boolean result(int requestCode,int resultCode,Intent data) {
        if(requestCode!=5104)return false;
        if(!picking)return true;
        picking=false;
        if(!sameAccount()) { close(); return true; }
        if(resultCode==Activity.RESULT_OK && data!=null && data.getData()!=null) {
            if(suspended)selected=data.getData();
            else prepare(data.getData());
        }
        return true;
    }
    private void prepare(Uri uri) {
        if(!valid())return;
        final long ticket=++preparation, origin=session;
        pending="photo";
        controls();
        new Thread(()->{
            UploadFile file=null;
            try { file=UploadFile.prepare(host.getApplicationContext(),uri,true,false); }
            catch(IOException | RuntimeException ignored) { }
            final UploadFile result=file;
            host.runOnUiThread(()->{
                if(ticket!=preparation || session!=origin || !valid()) {
                    if(result!=null)UploadFile.discardDraft(host.getApplicationContext(),result.file);
                    return;
                }
                if(result==null) {
                    pending="";
                    controls();
                    status.setText(label(R.string.own_profile_photo_error));
                    return;
                }
                command("photo","file",result.file.getAbsolutePath());
            });
        },"own-profile-photo").start();
    }
}
