package io.rustics.gram;

import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.text.InputType;
import android.os.Build;
import android.widget.*;
import org.json.JSONObject;

/** Search controls retain only the currently active room and request. */
final class ChatSearch {
    private final MainActivity host;
    private final Conversation room;
    private final long generation;
    private final boolean secret;
    private int selected;
    private final LinearLayout page;
    private LinearLayout box;
    private EditText query;
    private TextView status;
    private Button previous, next;
    private static final java.util.concurrent.atomic.AtomicLong TOKENS=new java.util.concurrent.atomic.AtomicLong();
    private long token;

    ChatSearch(MainActivity host, Conversation room, long generation, LinearLayout page, boolean secret) {
        this.host=host; this.room=room; this.generation=generation; this.page=page; this.secret=secret;
    }
    void open() {
        box=host.ui.col();
        query=host.ui.field(Texts.get(R.string.ui_message_text_2),InputType.TYPE_CLASS_TEXT,256);
        query.setSaveEnabled(false);
        if(secret){
            query.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            query.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            if(Build.VERSION.SDK_INT>=26)query.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        query.setImeOptions(query.getImeOptions() | EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v,action,key)->{
            if(action!=EditorInfo.IME_ACTION_SEARCH)return false;
            find();
            return true;
        });
        LinearLayout input=host.ui.row();
        host.ui.flex(input,query);
        input.addView(host.ui.button(Texts.get(R.string.ui_find),false,this::find));
        box.addView(input);
        status=host.ui.text("",14,host.ui.muted,false); box.addView(status);
        LinearLayout buttons=host.ui.row();
        previous=host.ui.button(Texts.get(R.string.ui_newer),false,()->step(-1));
        next=host.ui.button(Texts.get(R.string.ui_older),false,()->step(1));
        previous.setEnabled(false); next.setEnabled(false);
        host.ui.flex(buttons,previous);
        host.ui.flex(buttons,next);
        host.ui.flex(buttons,host.ui.button(Texts.get(R.string.ui_close),false,this::close));
        box.addView(buttons);
        page.addView(box,1);
        query.requestFocus();
    }
    private void find() {
        if(!host.showsConversation(room))return;
        selected=0;
        token=TOKENS.incrementAndGet();
        host.cmd("chatSearch","chat",room.id,"generation",generation,"token",token,"query",query.getText().toString());
    }
    private void step(int direction) {
        if(host.showsConversation(room))host.cmd("chatSearchStep","chat",room.id,"generation",generation,"token",token,"direction",direction);
    }
    void event(JSONObject e) {
        if(box==null || box.getVisibility()!=View.VISIBLE || e.optLong("generation")!=generation || e.optLong("token")!=token)return;
        boolean loading=e.optBoolean("loading");
        int index=e.optInt("index"), count=e.optInt("count");
        String error=e.optString("error");
        if(!loading && index>0 && index!=selected){
            query.clearFocus();
            InputMethodManager keyboard=(InputMethodManager)host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if(keyboard!=null)keyboard.hideSoftInputFromWindow(query.getWindowToken(),0);
        }
        if(index>0)selected=index;
        status.setText(!error.isEmpty()?error:loading?Texts.get(R.string.ui_search):count==0?(e.optBoolean("more")?Texts.get(R.string.ui_no_matches_on_this_page):Texts.get(R.string.ui_no_matches)):index+" / "+count+(e.optBoolean("limited")?Texts.get(R.string.ui_first_500):e.optBoolean("more")?"+":""));
        previous.setEnabled(!loading && index>1);
        next.setEnabled(!loading && (index<count || e.optBoolean("more")));
    }
    void close() {
        if(box==null)return;
        query.setText("");
        page.removeView(box); box=null;
        if(host.showsConversation(room))host.cmd("chatSearchClose","chat",room.id,"generation",generation,"token",token);
        token++;
    }
}
