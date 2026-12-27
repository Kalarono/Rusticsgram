package io.rustics.gram;

import android.view.View;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.text.InputType;
import android.os.Build;
import android.widget.*;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.Calendar;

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
    private Button previous, next, typeButton, senderButton;
    private AlertDialog choiceDialog;
    private DatePickerDialog dateDialog;
    private Calendar selectedDay;
    private Button dateButton;
    private JSONObject sender;
    private boolean choosingSender;
    private boolean memberLookup;
    private long senderToken;
    private int filterIndex;
    private static final String[] FILTERS={"","photo","video","photoVideo","document","audio","voice","videoNote","animation","url"};
    private static final int[] FILTER_NAMES={R.string.cs_all,R.string.cs_photo,R.string.cs_video,R.string.cs_photo_video,
        R.string.cs_document,R.string.cs_audio,R.string.cs_voice,R.string.cs_video_note,R.string.cs_animation,R.string.cs_url};
    private static final java.util.concurrent.atomic.AtomicLong TOKENS=new java.util.concurrent.atomic.AtomicLong();
    private long token;

    ChatSearch(MainActivity host, Conversation room, long generation, LinearLayout page, boolean secret) {
        this.host=host; this.room=room; this.generation=generation; this.page=page; this.secret=secret;
    }
    void open() {
        box=host.ui.col();
        query=host.ui.field(Texts.get(R.string.ui_message_text_2),InputType.TYPE_CLASS_TEXT,256);
        query.setTag("chatSearchQuery");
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
        Button submit=host.ui.button(Texts.get(R.string.ui_find),false,this::find);
        submit.setTag("chatSearchSubmit");
        input.addView(submit);
        box.addView(input);
        LinearLayout filters=host.ui.row();
        boolean narrow=host.getResources().getConfiguration().screenWidthDp<360;
        Button type=typeButton=host.ui.button(Texts.get(R.string.cs_type),false,this::chooseType);
        type.setTag("chatSearchFilter");
        type.setContentDescription(Texts.get(R.string.cs_choose_type));
        type.setSingleLine(true); type.setEllipsize(android.text.TextUtils.TruncateAt.END);
        host.ui.flex(filters,type);
        box.addView(filters);
        if(narrow)filters=host.ui.row();
        if(!secret){
            Button author=senderButton=host.ui.button(Texts.get(R.string.cs_sender),false,this::chooseSender);
            author.setTag("chatSearchSender");
            author.setContentDescription(Texts.get(R.string.cs_choose_sender));
            author.setSingleLine(true); author.setEllipsize(android.text.TextUtils.TruncateAt.END);
            host.ui.flex(filters,author);
        }
        Button date=dateButton=host.ui.button(Texts.get(R.string.cs_date),false,this::chooseDate);
        date.setTag("chatSearchDate");
        date.setContentDescription(Texts.get(R.string.cs_go_date));
        host.ui.flex(filters,date);
        if(narrow || filters.getParent()==null)box.addView(filters);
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
        choosingSender=false; senderToken=0;
        selected=0;
        token=TOKENS.incrementAndGet();
        host.cmd("chatSearch","chat",room.id,"generation",generation,"token",token,"query",query.getText().toString(),
            "filter",FILTERS[filterIndex],"sender",sender);
    }
    private void chooseType() {
        String[] names=new String[FILTER_NAMES.length];
        for(int i=0;i<names.length;i++)names[i]=Texts.get(FILTER_NAMES[i]);
        choiceDialog=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.cs_choose_type))
            .setSingleChoiceItems(names,filterIndex,(d,i)->{
                filterIndex=i; d.dismiss();
                typeButton.setText(i==0?Texts.get(R.string.cs_type):names[i]);
                typeButton.setContentDescription(Texts.get(R.string.cs_choose_type)+", "+names[i]);
                if(i==0 && sender==null && query.length()==0)invalidateResults();
                else find();
            }).setNegativeButton(Texts.get(R.string.ui_close),null).show();
    }
    private void invalidateResults() {
        if(host.showsConversation(room))host.cmd("chatSearchClose","chat",room.id,"generation",generation,"token",token);
        token=TOKENS.incrementAndGet(); selected=0;
        status.setText(""); previous.setEnabled(false); next.setEnabled(false);
    }
    private void chooseSender() {
        if(secret || !host.showsConversation(room))return;
        choosingSender=true;
        memberLookup=false;
        senderToken=TOKENS.incrementAndGet();
        host.cmd("chatSearch","chat",room.id,"generation",generation,"token",senderToken,"listSenders",true);
    }
    private void searchMembers() {
        if(secret || box==null || !host.showsConversation(room))return;
        EditText name=new EditText(host);
        name.setId(android.R.id.edit);
        name.setSingleLine(true);
        name.setHint(Texts.get(R.string.cs_member_name));
        name.setSaveEnabled(false);
        AlertDialog input=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.cs_search_members))
            .setView(name).setPositiveButton(Texts.get(R.string.ui_find),null)
            .setNegativeButton(Texts.get(R.string.ui_close),null).show();
        input.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=name.getText().toString().trim();
            if(value.isEmpty()){name.setError(Texts.get(R.string.cs_member_name));return;}
            if(!host.showsConversation(room) || box==null){input.dismiss();return;}
            input.dismiss();
            choosingSender=true;
            memberLookup=true;
            senderToken=TOKENS.incrementAndGet();
            choiceDialog=new AlertDialog.Builder(host).setMessage(Texts.get(R.string.ui_search))
                .setNegativeButton(Texts.get(R.string.ui_close),(d,i)->cancelSenderLookup()).show();
            choiceDialog.setOnCancelListener(d->cancelSenderLookup());
            host.cmd("chatSearch","chat",room.id,"generation",generation,"token",senderToken,
                "listSenders",true,"senderQuery",value);
        });
        choiceDialog=input;
    }
    private void cancelSenderLookup() {
        choosingSender=false; senderToken=0;
    }
    private void selectSender(JSONObject selectedSender) {
        sender=selectedSender;
        if(senderButton!=null){
            senderButton.setText(sender==null?Texts.get(R.string.cs_sender):sender.optString("name"));
            senderButton.setContentDescription(Texts.get(R.string.cs_choose_sender)+", "+
                (sender==null?Texts.get(R.string.cs_all):sender.optString("name")));
        }
        if(sender==null && filterIndex==0 && query.length()==0)invalidateResults();
        else find();
    }
    private void showSenders(JSONArray senders, String error) {
        if(!choosingSender)return;
        cancelSenderLookup();
        if(choiceDialog!=null)choiceDialog.dismiss();
        if(!error.isEmpty() || senders==null || senders.length()==0){
            AlertDialog.Builder empty=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.cs_choose_sender))
                .setMessage(error.isEmpty()?Texts.get(memberLookup?R.string.cs_no_members:R.string.cs_no_senders):error)
                .setNeutralButton(Texts.get(R.string.cs_search_members),(d,i)->searchMembers())
                .setNegativeButton(Texts.get(R.string.ui_close),null);
            if(sender!=null)empty.setPositiveButton(Texts.get(R.string.cs_all),(d,i)->selectSender(null));
            choiceDialog=empty.show();
            return;
        }
        String[] names=new String[senders.length()+1];
        names[0]=Texts.get(R.string.cs_all);
        int checked=sender==null?0:-1;
        for(int i=0;i<senders.length();i++){
            JSONObject item=senders.optJSONObject(i);
            names[i+1]=item==null?"":item.optString("name");
            if(sender!=null && item!=null && sender.optLong("id")==item.optLong("id") &&
                sender.optString("type").equals(item.optString("type")))checked=i+1;
        }
        choiceDialog=new AlertDialog.Builder(host).setTitle(Texts.get(R.string.cs_choose_sender))
            .setSingleChoiceItems(names,checked,(d,i)->{
                d.dismiss();
                selectSender(i==0?null:senders.optJSONObject(i-1));
            }).setNeutralButton(Texts.get(R.string.cs_search_members),(d,i)->searchMembers())
            .setNegativeButton(Texts.get(R.string.ui_close),null).show();
    }
    private void chooseDate() {
        Calendar now=Calendar.getInstance();
        Calendar initial=selectedDay==null?now:selectedDay;
        dateDialog=new DatePickerDialog(host,(picker,y,m,d)->{
            if(!host.showsConversation(room))return;
            Calendar end=Calendar.getInstance();
            end.clear(); end.set(y,m,d,23,59,59);
            selectedDay=(Calendar)end.clone();
            dateButton.setContentDescription(Texts.get(R.string.cs_go_date)+", "+
                android.text.format.DateFormat.getMediumDateFormat(host).format(end.getTime()));
            long seconds=Math.min(end.getTimeInMillis()/1000,System.currentTimeMillis()/1000);
            selected=0; token=TOKENS.incrementAndGet();
            host.cmd("chatSearch","chat",room.id,"generation",generation,"token",token,"date",seconds);
        },initial.get(Calendar.YEAR),initial.get(Calendar.MONTH),initial.get(Calendar.DAY_OF_MONTH));
        Calendar minimum=Calendar.getInstance();
        minimum.clear(); minimum.set(1970,Calendar.JANUARY,2);
        dateDialog.getDatePicker().setMinDate(minimum.getTimeInMillis());
        dateDialog.getDatePicker().setMaxDate(now.getTimeInMillis());
        dateDialog.setTitle(Texts.get(R.string.cs_go_date));
        dateDialog.show();
    }
    private void step(int direction) {
        if(host.showsConversation(room))host.cmd("chatSearchStep","chat",room.id,"generation",generation,"token",token,"direction",direction);
    }
    void event(JSONObject e) {
        if(box==null || box.getVisibility()!=View.VISIBLE || !host.showsConversation(room) ||
            e.optLong("chat",room.id)!=room.id || e.optLong("generation")!=generation)return;
        if(e.optBoolean("senderList")){
            if(choosingSender && e.optLong("token")==senderToken)showSenders(e.optJSONArray("senders"),e.optString("error"));
            return;
        }
        if(e.optLong("token")!=token)return;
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
        cancelSenderLookup();
        if(choiceDialog!=null)choiceDialog.dismiss();
        if(dateDialog!=null)dateDialog.dismiss();
        query.setText("");
        page.removeView(box); box=null;
        if(host.showsConversation(room))host.cmd("chatSearchClose","chat",room.id,"generation",generation,"token",token);
        token=TOKENS.incrementAndGet();
    }
}
