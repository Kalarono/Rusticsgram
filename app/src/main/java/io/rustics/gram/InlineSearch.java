package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.InputFilter;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONArray;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A query is disclosed only after the user has reviewed the bot and destination. */
final class InlineSearch {
    private enum Stage { EDIT, CHOOSE, PREPARE, TOPICS, TOPIC_MORE, REVIEW, SEARCH, RESULTS, MORE, PREVIEW, CONFIRM, SEND }
    private static final long TIMEOUT_MS=30000;
    private static long nextSession;
    private static final Pattern NAME=Pattern.compile("[A-Za-z0-9_]{1,32}");
    private static final Pattern DRAFT=Pattern.compile("^@([A-Za-z0-9_]{1,32})\\s+([\\s\\S]*)$");
    private final MainActivity host;
    private final Conversation room;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final ArrayList<Result> results=new ArrayList<>();
    private AlertDialog dialog;
    private Recipients chooser;
    private Stage stage;
    private Result selected;
    private long session, account, generation, topic, target, bot, page, destinationTopic, topicPage;
    private int slot, epoch;
    private JSONObject source;
    private String username="", query="", title="", targetType="", destinationTopicName="";
    private boolean prepared, more;
    private Runnable timeout;

    private static final class Result {
        final long page;
        final int index;
        final String title, detail, kind;
        final Bitmap thumb;
        Result(long page,int index,JSONObject item){
            this.page=page;this.index=index;
            title=safe(item.optString("title"));
            detail=safe(item.optString("detail"));
            kind=safe(item.optString("kind"));
            thumb=thumbnail(item.optString("thumb"));
        }
    }

    InlineSearch(MainActivity host,Conversation room){this.host=host;this.room=room;}
    private String text(int id){return Texts.get(id);}
    private static boolean unsafe(int c){
        // Joiners are used in ordinary emoji and writing systems.
        return Character.isISOControl(c) || c==0x2028 || c==0x2029
            || (Character.getType(c)==Character.FORMAT && c!=0x200c && c!=0x200d);
    }
    private static String safe(String value){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i);i+=Character.charCount(c);
            if(!unsafe(c))out.appendCodePoint(c);
        }
        return out.toString().trim();
    }
    private static Bitmap thumbnail(String encoded){
        if(encoded.isEmpty() || encoded.length()>2732)return null;
        try{
            byte[] data=Base64.decode(encoded,Base64.DEFAULT);
            if(data.length>2048)return null;
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(data,0,data.length,options);
            if(options.outWidth<=0 || options.outHeight<=0 || options.outWidth>1024 || options.outHeight>1024)return null;
            options.inJustDecodeBounds=false;
            options.inSampleSize=1;
            while(options.outWidth/options.inSampleSize>96 || options.outHeight/options.inSampleSize>96)
                options.inSampleSize*=2;
            return BitmapFactory.decodeByteArray(data,0,data.length,options);
        }catch(RuntimeException ignored){return null;}
    }
    private int dp(int value){return Math.round(value*host.getResources().getDisplayMetrics().density);}
    private boolean valid(){
        return stage!=null && host.showsConversation(room) && room.inlineReady(source)
            && account==host.currentUser && slot==host.client.slot() && epoch==host.client.epoch()
            && generation==room.attachmentGeneration() && topic==room.attachmentTopic()
            && (source==null || room.inlineSourceCurrent(source));
    }
    private boolean begin(JSONObject origin){
        close();
        if(!host.showsConversation(room) || !room.inlineReady(origin)
                || (origin!=null && !room.inlineSourceCurrent(origin)))return false;
        if(nextSession==Long.MAX_VALUE)return false;
        session=++nextSession;
        account=host.currentUser;slot=host.client.slot();epoch=host.client.epoch();
        generation=room.attachmentGeneration();topic=room.attachmentTopic();
        source=origin;target=room.id;title=room.inlineDestination();stage=Stage.EDIT;
        destinationTopic=topic;destinationTopicName="";topicPage=0;
        return true;
    }
    void open(){
        if(!begin(null))return;
        Matcher match=DRAFT.matcher(room.inlineDraft());
        if(match.matches()){username=match.group(1);query=match.group(2);}
        editor();
    }
    void fromButton(long mid,int row,int column,JSONObject button){
        if(!InlineButtons.switchInline(button))return;
        JSONObject origin=Native.obj("id",mid,"row",row,"column",column,"button",button);
        if(!begin(origin))return;
        query=button.optString("value");editor();
    }
    private LinearLayout column(){
        LinearLayout box=new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(host.ui.panel);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));
        return box;
    }
    private EditText input(LinearLayout box,int hint,String value){
        EditText field=host.ui.field(text(hint),InputType.TYPE_CLASS_TEXT,1024);
        if(hint==R.string.bot_inline_query){
            InputFilter[] existing=field.getFilters();
            InputFilter[] filters=java.util.Arrays.copyOf(existing,existing.length+1);
            filters[existing.length]=(incoming,start,end,dest,dstart,dend)->{
                for(int i=start;i<end;){
                    int c=Character.codePointAt(incoming,i);i+=Character.charCount(c);
                    if(unsafe(c)){
                        field.setError(text(R.string.bot_inline_invalid));
                        return dest.subSequence(dstart,dend);
                    }
                }
                return null;
            };
            field.setFilters(filters);
        }
        field.setId(View.generateViewId());
        field.setContentDescription(null);
        TextView label=host.ui.text(text(hint),14,host.ui.muted,true);
        label.setLabelFor(field.getId());
        host.ui.gap(box,8);box.addView(label);host.ui.gap(box,4);
        field.setText(value);
        field.setSelection(field.length());box.addView(field);
        return field;
    }
    private void editor(){
        if(!valid()){close();return;}
        stage=Stage.EDIT;
        LinearLayout box=column();
        EditText name=source==null?input(box,R.string.bot_inline_username,username):null;
        EditText phrase=input(box,R.string.bot_inline_query,query);
        ScrollView scroll=new ScrollView(host);scroll.addView(box);
        AlertDialog d=show(Dialogs.alert(host).setTitle(R.string.bot_inline_title).setView(scroll)
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.bot_inline_check,null));
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(stage!=Stage.EDIT || !valid())return;
            if(name!=null){
                String n=name.getText().toString().trim();
                username=n.startsWith("@")?n.substring(1):n;
            }
            query=phrase.getText().toString();
            if((source==null && !NAME.matcher(username).matches()) || !validQuery(query)){
                if(name!=null && !NAME.matcher(username).matches())name.setError(text(R.string.bot_inline_invalid));
                else phrase.setError(text(R.string.bot_inline_invalid));
                return;
            }
            if(source!=null && source.optJSONObject("button").optBoolean("choose"))choose();
            else prepare();
        });
    }
    static boolean validQuery(String value){
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(Character.isHighSurrogate(c)){
                if(i+1>=value.length() || !Character.isLowSurrogate(value.charAt(++i)))return false;
            }else if(Character.isLowSurrogate(c))return false;
        }
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i);i+=Character.charCount(c);
            if(unsafe(c))return false;
        }
        return value.codePointCount(0,value.length())<=256
            && value.getBytes(StandardCharsets.UTF_8).length<=512;
    }
    private void choose(){
        if(!valid()){close();return;}
        stage=Stage.CHOOSE;dismissDialog();
        final long current=session;
        chooser=Recipients.show(host,text(R.string.bot_inline_choose),true,new LinkedHashSet<>(),
            new LinkedHashSet<>(),null,chat->{
                chooser=null;
                if(session!=current || stage!=Stage.CHOOSE || !valid())return;
                target=chat.optLong("id");title=chat.optString("title");
                destinationTopic=target==room.id?topic:0;destinationTopicName="";
                if(target==0){editor();return;}
                prepare();
            });
        chooser.whenCancelled(()->{
            chooser=null;
            if(session==current && stage==Stage.CHOOSE && valid())editor();
        });
    }
    private void prepare(){
        if(!valid()){close();return;}
        prepared=true;waiting(Stage.PREPARE);
        if(source==null)
            host.cmd("botInlinePrepare","chat",room.id,"generation",generation,"topic",topic,
                "session",session,"username",username,"query",query);
        else if(source.optJSONObject("button").optBoolean("choose"))
            host.cmd("botInlinePrepare","chat",room.id,"generation",generation,"topic",topic,
                "session",session,"source",source,"query",query,"target",target,"targetTitle",title);
        else host.cmd("botInlinePrepare","chat",room.id,"generation",generation,"topic",topic,
                "session",session,"source",source,"query",query);
    }
    private AlertDialog show(AlertDialog.Builder builder){
        dismissDialog();
        AlertDialog d=room.showDialog(builder);dialog=d;
        host.ui.fitActions(d);
        d.setOnDismissListener(ignored->{
            if(dialog==d){dialog=null;close();}
        });
        return d;
    }
    private void dismissDialog(){
        AlertDialog old=dialog;dialog=null;
        if(old!=null && old.isShowing())old.dismiss();
    }
    private void clearTimeout(){
        if(timeout!=null){handler.removeCallbacks(timeout);timeout=null;}
    }
    private void waiting(Stage next){
        clearTimeout();stage=next;
        show(Dialogs.alert(host).setTitle(R.string.bot_inline_title)
            .setMessage(next==Stage.SEND?R.string.bot_inline_delivery:
                next==Stage.PREPARE?R.string.bot_inline_checking:R.string.bot_inline_loading)
            .setNegativeButton(next==Stage.SEND?R.string.ui_close:R.string.ui_cancel,null));
        long current=session;
        timeout=()->{
            if(session!=current || stage!=next)return;
            close();
            toast(next==Stage.SEND?R.string.bot_inline_send_timeout:R.string.bot_inline_timeout);
        };
        handler.postDelayed(timeout,TIMEOUT_MS);
    }
    private ScrollView messageView(String message){
        ScrollView scroll=new ScrollView(host);
        scroll.setBackgroundColor(host.ui.panel);
        TextView content=host.ui.text(message,16,host.ui.ink,false);
        host.ui.pad(content,20,12);scroll.addView(content);
        return scroll;
    }
    private void toast(int id){Toast.makeText(host,id,Toast.LENGTH_LONG).show();}
    private boolean matches(JSONObject e){
        return e.optLong("chat")==room.id && e.optLong("generation")==generation
            && e.optLong("topic")==topic && e.optLong("session")==session
            && e.optLong("owner")==account;
    }
    private String typeName(String type){
        switch(type){
            case "user":return text(R.string.bot_inline_direct);
            case "bot":return text(R.string.bot_inline_bot_chat);
            case "self":return text(R.string.bot_inline_self);
            case "group":return text(R.string.bot_inline_group);
            case "channel":return text(R.string.bot_inline_channel);
            default:return text(R.string.bot_inline_chat);
        }
    }
    private String identity(){
        return text(R.string.bot_inline_account)+"  "+safe(host.botLoginName())+" (ID "+account+")\n"
            +text(R.string.bot_inline_bot)+"  @"+safe(username)+" (ID "+bot+")\n"
            +text(R.string.bot_inline_target)+"  "+safe(title)+" (ID "+target+")\n"
            +text(R.string.bot_inline_type)+"  "+typeName(targetType)
            +(destinationTopic>0?"\n"+text(R.string.bot_inline_topic)+"  "
                +safe(destinationTopicName)+" (ID "+destinationTopic+")":"");
    }
    private void topics(JSONObject e){
        if(source==null || !source.optJSONObject("button").optBoolean("choose")
                || target==room.id || e.optLong("target")!=target
                || !title.equals(e.optString("title")) || e.optJSONArray("topics")==null){
            close();toast(R.string.bot_inline_error);return;
        }
        long incoming=e.optLong("page",0);
        if(incoming!=topicPage+1){close();toast(R.string.bot_inline_error);return;}
        topicPage=incoming;
        JSONArray items=e.optJSONArray("topics");
        ArrayList<Long> ids=new ArrayList<>();
        ArrayList<String> names=new ArrayList<>();
        ArrayList<String> labels=new ArrayList<>();
        for(int i=0;i<items.length() && i<100;i++){
            JSONObject item=items.optJSONObject(i);
            if(item==null)continue;
            long id=item.optLong("id");
            if(id<=0 || ids.contains(id))continue;
            String name=item.optString("name");
            ids.add(id);names.add(name);labels.add(safe(name)+" (ID "+id+")");
        }
        stage=Stage.TOPICS;clearTimeout();
        final long current=session, shown=topicPage;
        AlertDialog.Builder builder=Dialogs.alert(host).setTitle(R.string.bot_inline_choose_topic)
            .setItems(labels.toArray(new String[0]),(d,i)->{
                if(stage!=Stage.TOPICS || session!=current || topicPage!=shown || !valid()
                        || i<0 || i>=ids.size())return;
                destinationTopic=ids.get(i);
                destinationTopicName=names.get(i);
                waiting(Stage.PREPARE);
                host.cmd("botInlineTopic","session",session,"page",shown,"topic",destinationTopic);
            }).setNegativeButton(R.string.ui_cancel,null);
        if(e.optBoolean("more"))builder.setPositiveButton(R.string.bot_inline_more,null);
        AlertDialog d=show(builder);
        if(e.optBoolean("more"))d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(stage!=Stage.TOPICS || session!=current || topicPage!=shown || !valid())return;
            waiting(Stage.TOPIC_MORE);host.cmd("botInlineMoreTopics","session",session,"page",shown);
        });
    }
    private void review(JSONObject e){
        String name=e.optString("username");
        long botId=e.optLong("bot"), destination=e.optLong("target");
        if(!NAME.matcher(name).matches() || botId<=0 || destination!=target
                || !query.equals(e.optString("query"))
                || (source==null && !username.equalsIgnoreCase(name))
                || e.optLong("destinationTopic",0)!=destinationTopic
                || (target!=room.id && destinationTopic>0
                    && !destinationTopicName.equals(e.optString("destinationTopicName")))
                || !title.equals(e.optString("title"))){
            close();toast(R.string.bot_inline_error);return;
        }
        username=name;bot=botId;title=e.optString("title");targetType=e.optString("targetType");
        destinationTopicName=e.optString("destinationTopicName");
        stage=Stage.REVIEW;clearTimeout();
        String message=identity()+"\n\n"+text(R.string.bot_inline_query)+"\n"+query+"\n\n"
            +text(R.string.bot_inline_disclosure)+"\n"+text(R.string.bot_inline_type_disclosure);
        if(e.optBoolean("needsLocation"))message+="\n\n"+text(R.string.bot_inline_location);
        show(Dialogs.alert(host).setTitle(R.string.bot_inline_review).setView(messageView(message))
            .setNegativeButton(R.string.ui_cancel,null).setPositiveButton(R.string.bot_inline_search,(d,w)->{
                if(stage!=Stage.REVIEW || !valid()){close();return;}
                waiting(Stage.SEARCH);host.cmd("botInlineSearch","session",session);
            }));
    }
    private boolean matchesResult(JSONObject e){
        return e.optLong("bot")==bot && e.optLong("target")==target
            && e.optLong("destinationTopic",0)==destinationTopic
            && destinationTopicName.equals(e.optString("destinationTopicName"))
            && username.equals(e.optString("username")) && query.equals(e.optString("query"));
    }
    private void receiveResults(JSONObject e){
        if(!matchesResult(e) || e.optJSONArray("items")==null){
            close();toast(R.string.bot_inline_error);return;
        }
        long incomingPage=e.optLong("page",-1);
        if(incomingPage<0 || (stage==Stage.MORE && incomingPage==page)){
            close();toast(R.string.bot_inline_error);return;
        }
        if(stage==Stage.SEARCH)results.clear();
        page=incomingPage;more=e.optBoolean("more");
        JSONArray items=e.optJSONArray("items");
        for(int i=0;i<items.length();i++){
            JSONObject item=items.optJSONObject(i);
            if(item!=null)results.add(new Result(page,i,item));
        }
        clearTimeout();stage=Stage.RESULTS;resultsDialog();
    }
    private void resultsDialog(){
        if(!valid()){close();return;}
        BaseAdapter adapter=new BaseAdapter(){
            public int getCount(){return results.size();}
            public Object getItem(int i){return results.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View convert,ViewGroup parent){
                Result result=results.get(i);
                LinearLayout row=new LinearLayout(host);
                row.setBackgroundColor(host.ui.panel);
                row.setPadding(dp(12),dp(8),dp(12),dp(8));
                if(result.thumb!=null){
                    ImageView image=new ImageView(host);image.setImageBitmap(result.thumb);
                    image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                    image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    row.addView(image,new LinearLayout.LayoutParams(dp(48),dp(48)));
                }
                LinearLayout labels=new LinearLayout(host);labels.setOrientation(LinearLayout.VERTICAL);
                labels.setPadding(dp(8),0,0,0);
                TextView heading=host.ui.text(result.title.isEmpty()?text(R.string.bot_inline_result):result.title,16,host.ui.ink,true);
                labels.addView(heading);
                TextView detail=host.ui.text("",14,host.ui.muted,false);
                detail.setText((result.kind.isEmpty()?text(R.string.bot_inline_result):result.kind)+"\n"
                    +(result.detail.isEmpty()?text(R.string.bot_inline_no_description):result.detail));
                labels.addView(detail);
                row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
                return row;
            }
        };
        AlertDialog.Builder builder=Dialogs.alert(host).setTitle(R.string.bot_inline_results)
            .setNegativeButton(R.string.ui_close,null)
            .setAdapter(adapter,(d,i)->{
                if(stage==Stage.RESULTS && valid() && i>=0 && i<results.size())preview(results.get(i));
            });
        if(results.isEmpty())builder.setMessage(R.string.bot_inline_empty);
        if(more)builder.setPositiveButton(R.string.bot_inline_more,null);
        AlertDialog d=show(builder);
        if(more)d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(stage!=Stage.RESULTS || !valid())return;
            waiting(Stage.MORE);host.cmd("botInlineMore","session",session,"page",page);
        });
    }
    private void preview(Result result){
        selected=result;
        waiting(Stage.PREVIEW);
        host.cmd("botInlinePreview","session",session,"page",result.page,"index",result.index);
    }
    private static String previewText(String value){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<value.length();){
            int c=value.codePointAt(i);i+=Character.charCount(c);
            if(c=='\n')out.append('\n');
            else if(unsafe(c))out.append("[U+").append(Integer.toHexString(c)).append(']');
            else out.appendCodePoint(c);
        }
        return out.toString();
    }
    private ScrollView previewView(JSONObject e,String summary){
        Ui ui=host.ui;
        ScrollView scroll=new ScrollView(host);scroll.setBackgroundColor(ui.panel);
        LinearLayout box=new LinearLayout(host);box.setOrientation(LinearLayout.VERTICAL);
        ui.pad(box,20,12);scroll.addView(box);
        box.addView(ui.text(identity(),15,ui.ink,false));
        TextView heading=ui.text(text(R.string.bot_inline_preview),16,ui.ink,true);
        heading.setPadding(0,ui.dp(16),0,ui.dp(6));box.addView(heading);
        if(e.optBoolean("media")){
            Bitmap thumb=thumbnail(e.optString("thumb"));
            if(thumb!=null){
                ImageView image=new ImageView(host);image.setImageBitmap(thumb);
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                box.addView(image,new LinearLayout.LayoutParams(-1,ui.dp(104)));
            }
            TextView hint=ui.text(text(thumb==null?R.string.bot_inline_no_media:R.string.bot_inline_thumbnail),14,ui.muted,false);
            hint.setPadding(0,0,0,ui.dp(8));box.addView(hint);
        }
        box.addView(ui.text(summary,16,ui.ink,false));
        TextView info=ui.text(text(R.string.bot_inline_sendDisclosure),14,ui.muted,false);
        info.setPadding(0,ui.dp(16),0,0);box.addView(info);
        return scroll;
    }
    private void backToResults(Result result){
        if(stage==Stage.CONFIRM && selected==result && valid()){
            selected=null;stage=Stage.RESULTS;
            host.cmd("botInlineBack","session",session);
            resultsDialog();
        }
    }
    private void confirm(JSONObject event,boolean revealed){
        Result result=selected;
        long token=event.optLong("token");
        String summary=previewText(event.optString("summary"));
        if(!matchesResult(event) || !title.equals(event.optString("title")) || result==null
                || event.optLong("page",-1)!=result.page || event.optInt("index",-1)!=result.index
                || token<=0 || summary.trim().isEmpty()){
            close();toast(R.string.bot_inline_error);return;
        }
        clearTimeout();stage=Stage.CONFIRM;
        AlertDialog.Builder builder=Dialogs.alert(host).setTitle(R.string.bot_inline_sendTitle)
            .setNegativeButton(R.string.ui_cancel,(d,w)->backToResults(result));
        if(event.optBoolean("spoiler") && !revealed){
            AlertDialog hidden=show(builder.setMessage(R.string.ui_message_with_spoiler)
                .setNeutralButton(R.string.bot_inline_reveal,(d,w)->{
                    if(stage==Stage.CONFIRM && selected==result && valid())confirm(event,true);
                }));
            hidden.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            return;
        }
        show(builder.setView(previewView(event,summary)).setPositiveButton(R.string.ui_send,(d,w)->{
            if(stage!=Stage.CONFIRM || selected!=result || !valid()){close();return;}
            waiting(Stage.SEND);
            host.cmd("botInlineSend","session",session,"page",result.page,"index",result.index,"token",token);
        }));
    }
    void event(JSONObject e){
        if(!prepared || !matches(e))return;
        if(!valid()){close();return;}
        String event=e.optString("stage");
        if("review".equals(event) && stage==Stage.PREPARE)review(e);
        else if("topics".equals(event) && (stage==Stage.PREPARE || stage==Stage.TOPIC_MORE))topics(e);
        else if("results".equals(event) && (stage==Stage.SEARCH || stage==Stage.MORE))receiveResults(e);
        else if("preview".equals(event) && stage==Stage.PREVIEW)confirm(e,false);
        else if("sent".equals(event) && stage==Stage.SEND){close();toast(R.string.bot_inline_sent);}
        else if("error".equals(event)){
            String message=safe(e.optString("text"));close();
            if(message.isEmpty())toast(R.string.bot_inline_error);
            else Toast.makeText(host,message,Toast.LENGTH_LONG).show();
        }
    }
    void validate(){if(stage!=null && !valid())close();}
    void close(){
        clearTimeout();
        long old=session;boolean notify=prepared;
        session=0;prepared=false;stage=null;source=null;chooserDismiss();dismissDialog();
        selected=null;results.clear();username=query=title=targetType="";target=bot=page=0;more=false;
        destinationTopic=topicPage=0;destinationTopicName="";
        if(notify && old>0)host.cmd("botInlineClose","session",old);
    }
    private void chooserDismiss(){
        Recipients old=chooser;chooser=null;
        if(old!=null)old.dismiss();
    }
}
