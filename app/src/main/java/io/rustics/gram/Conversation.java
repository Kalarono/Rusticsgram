package io.rustics.gram;

import android.app.AlertDialog;
import android.graphics.Color;
import android.os.SystemClock;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.json.*;
import java.io.File;
import java.util.HashSet;

import static io.rustics.gram.Ui.*;

final class Conversation {
    final long id;
    private final MainActivity host;
    private final Ui ui;
    private final Ui.Rows rows;
    private final TextView title, status, reply;
    private final Button older, latest;
    private final ImageButton action;
    private final EditText draft;
    private final LinearLayout compose;
    private final ListView list;
    private final long user;
    private final boolean secret;
    private final boolean channel;
    private final HashSet<Long> adViews = new HashSet<>();
    private boolean typing, detached;
    private long typedAt, generation, replyId, token, reactionToken;
    private String pending, subtitle, keyHash="";
    private int timer;
    private long editId;
    private String beforeEdit;
    private final Portrait portrait;
    private final Runnable stopTyping = () -> typing(false);
    private final Runnable endTyping;
    private final Runnable checkVisible = this::visible;

    Conversation(MainActivity host,LinearLayout page,JSONObject chat) {
        this.host=host;
        ui=host.ui;
        id=chat.optLong("id");
        user=chat.optLong("user");
        secret=chat.optInt("secret")!=0;
        channel=chat.optBoolean("channel");
        LinearLayout bar=ui.row();
        ui.pad(bar,4,4);
        bar.addView(ui.icon(R.drawable.ic_back,"Назад",host::back));
        portrait=new Portrait(ui,false);
        portrait.setTextSize(15);
        portrait.bind(chat);
        bar.addView(portrait,ui.dp(39),ui.dp(39));
        LinearLayout heading=ui.col();
        ui.pad(heading,10,0);
        title=ui.text(chat.optString("title"),18,ui.ink,true);
        ui.line(title);
        heading.addView(title);
        status=ui.text("",13,ui.muted,false);
        ui.line(status);
        heading.addView(status);
        endTyping=()->status.setText(subtitle);
        ui.flex(bar,heading);
        heading.setMinimumHeight(ui.dp(48));
        heading.setFocusable(true);
        heading.setContentDescription("Открыть профиль · "+chat.optString("title"));
        heading.setOnClickListener(v->host.profile(chat));
        portrait.setOnClickListener(v->host.profile(chat));
        if(secret)bar.addView(ui.icon(R.drawable.ic_more,"Настройки секретного чата",this::secretMenu));
        if(user>0 && Calls.available()){
            bar.addView(ui.icon(R.drawable.ic_call,"Голосовой звонок",()->
                new AlertDialog.Builder(host).setTitle("Позвонить?")
                    .setMessage(title.getText()).setNegativeButton("Отмена",null)
                    .setPositiveButton("Позвонить",(dialog,i)->host.microphone(user)).show()));
        }
        if(user>0 && !secret)bar.addView(ui.icon(R.drawable.ic_more,"Действия с чатом",()->
            new AlertDialog.Builder(host).setTitle("Начать секретный чат?")
                .setMessage("Переписка будет доступна только на устройствах участников, с которых начат чат.")
                .setNegativeButton("Отмена",null).setPositiveButton("Начать",(d,i)->host.cmd("secret","id",user)).show()));
        page.addView(bar,FILL,WRAP);
        list=ui.list();
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setStackFromBottom(true);
        if(AppSettings.preferences(host).getBoolean("chat.pattern",true))list.setBackground(ChatPaper.make(ui));
        list.setClipToPadding(false);
        list.setPadding(0,ui.dp(3),0,ui.dp(7));
        older=ui.button("Предыдущие сообщения",false,()->host.cmd("older"));
        older.setVisibility(View.GONE);
        list.addHeaderView(older,null,false);
        rows=ui.new Rows(true,this::scheduleRead);
        if(!secret)rows.openReactions=this::chooseReaction;
        if(channel)rows.openComments=post->host.comments(id,post);
        list.setAdapter(rows);
        list.setOnTouchListener((v,e)->{rows.captureTap(e);return false;});
        list.setOnItemClickListener((parent,v,pos,key)->{
            JSONObject row=rows.getItem(pos-1);
            if(row==null || rows.tap(v))return;
            if(!row.optBoolean("ad") && row.optJSONObject("media")!=null)host.cmd("media","id",row.optLong("id"));
        });
        list.setOnItemLongClickListener((parent,v,pos,key)->{
            JSONObject item=rows.getItem(pos-1);
            if(item==null || item.optBoolean("ad") || item.optBoolean("ephemeral") || item.optBoolean("timed"))return false;
            actions(item);
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){ if(state==SCROLL_STATE_IDLE)scheduleRead(); }
            public void onScroll(AbsListView v,int first,int count,int total){scheduleRead();}
        });
        ui.flex(page,list);
        latest=ui.button("К новым сообщениям",false,()->host.cmd("latest"));
        latest.setVisibility(View.GONE);
        page.addView(latest,FILL,WRAP);
        reply=ui.text("",14,ui.accent,false);
        ui.line(reply);ui.pad(reply,16,12);
        reply.setContentDescription("Отменить ответ");
        reply.setVisibility(View.GONE);
        reply.setOnClickListener(v->clearReply());
        page.addView(reply,FILL,WRAP);
        compose=ui.row();
        ui.pad(compose,7,6);
        compose.setBackgroundColor(ui.dark?0xff0e1c25:0xffe3efe9);
        LinearLayout pill=ui.row();
        pill.setBackground(ui.rounded(ui.panel,24));
        pill.addView(ui.icon(R.drawable.ic_attach,"Прикрепить фото или файл",()->{
            if(editId!=0){host.notice("Сначала завершите редактирование");return;}
            host.attachments.offer(this);
        }));
        draft=ui.field("Сообщение",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,4096);
        draft.setSingleLine(false);
        draft.setMaxLines(5);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setBackground(null);
        ui.pad(draft,1,9);
        ui.flex(pill,draft);
        pill.addView(ui.icon(R.drawable.ic_aa,"Формат текста",this::format));
        ui.flex(compose,pill);
        action=ui.icon(R.drawable.ic_mic,"Записать голосовое",this::send);
        action.setColorFilter(Color.WHITE);
        ui.touch(action,0xFF008574,24);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(ui.dp(48),ui.dp(48));
        lp.leftMargin=ui.dp(6);
        compose.addView(action,lp);
        draft.addTextChangedListener(new MainActivity.Watch(){
            @Override public void afterTextChanged(Editable s){
                boolean has=s.length()>0;
                action.setImageResource(has?R.drawable.ic_send2:R.drawable.ic_mic);
                action.setContentDescription(has?"Отправить":"Записать голосовое");
                typing(has);
            }
        });
        page.addView(compose,FILL,WRAP);
        draft.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode m,Menu menu){
                menu.add(0,7101,0,"Формат");return true;
            }
            public boolean onPrepareActionMode(ActionMode m,Menu menu){return false;}
            public boolean onActionItemClicked(ActionMode m,MenuItem item){
                if(item.getItemId()!=7101)return false;
                format();return true;
            }
            public void onDestroyActionMode(ActionMode m){}
        });
    }

    private void secretMenu(){
        int[] seconds={0,10,30,60,3600,86400,604800};
        String[] times={"Выключено","10 секунд","30 секунд","1 минута","1 час","1 день","1 неделя"};
        String now=timer+" с";
        for(int i=0;i<seconds.length;i++)if(seconds[i]==timer)now=times[i];
        new AlertDialog.Builder(host).setTitle("Секретный чат")
            .setItems(new String[]{"Сверить отпечаток ключа","Самоуничтожение · "+now},(d,i)->{
                if(i==0){fingerprint();return;}
                new AlertDialog.Builder(host).setTitle("Самоуничтожение сообщений")
                    .setItems(times,(d2,j)->{
                        if(seconds[j]==timer)return;
                        new AlertDialog.Builder(host).setTitle("Изменить таймер?")
                            .setMessage("Для новых сообщений обоих участников после прочтения — "+times[j]+".")
                            .setNegativeButton("Отмена",null)
                            .setPositiveButton("Изменить",(dd,w)->host.cmd("timer","chat",id,"seconds",seconds[j])).show();
                    }).show();
            }).show();
    }
    private void fingerprint(){
        if(keyHash.isEmpty()){host.notice("Ключ пока недоступен");return;}
        byte[] bytes=android.util.Base64.decode(keyHash,android.util.Base64.DEFAULT);
        StringBuilder text=new StringBuilder("Сравните этот отпечаток с отпечатком у собеседника при личной встрече.\n\n");
        for(int i=0;i<bytes.length;i++){
            text.append(String.format(java.util.Locale.ROOT,"%02X",bytes[i]&255));
            if((i+1)%8==0)text.append('\n');
            else if((i+1)%2==0)text.append(' ');
        }
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Ключ секретного чата")
                .setMessage(text.toString()).setPositiveButton("Закрыть",null).create();
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    private void actions(JSONObject item){
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        if(channel && !item.optBoolean("pending"))labels.add("Комментарии");
        if(!secret && item.optBoolean("canViewReactors"))labels.add("Кто отреагировал");
        if(!secret && !item.optBoolean("pending"))labels.add("Реакция");
        if(!composeHidden() && pending==null)labels.add("Ответить");
        if(!composeHidden() && pending==null && item.optBoolean("editable") && !item.optBoolean("spoiler") && !secret)
            labels.add("Изменить");
        if(!secret && !item.optBoolean("spoiler"))labels.add("Копировать");
        if(!secret && !item.optBoolean("pending") && !item.optBoolean("timed") && !item.optBoolean("ephemeral"))labels.add("Переслать");
        if(labels.isEmpty())return;
        new AlertDialog.Builder(host).setItems(labels.toArray(new String[0]),(d,i)->{
            switch(labels.get(i)){
                case "Комментарии":host.comments(id,item.optLong("id"));break;
                case "Реакция":chooseReaction(item.optLong("id"));break;
                case "Кто отреагировал":reactionPeople(item.optLong("id"),"");break;
                case "Ответить":quote(item);break;
                case "Копировать":host.cmd("copy","id",item.optLong("id"),"chat",id);break;
                case "Переслать":host.cmd("forwardList","id",item.optLong("id"),"chat",id);break;
                case "Изменить":
                    clearReply();
                    editId=item.optLong("id");
                    beforeEdit=draft.getText().toString();
                    draft.setText(item.optString("text"));draft.setSelection(draft.length());
                    reply.setText("Изменение текста · формат задаётся заново     ×");
                    reply.setVisibility(View.VISIBLE);draft.requestFocus();break;
            }
        }).show();
    }
    private void chooseReaction(long message){
        host.cmd("reactionChoices","chat",id,"id",message,"token",++reactionToken);
    }

    private void reactionPeople(long message,String offset){
        host.cmd("reactionPeople","chat",id,"id",message,"offset",offset,"token",++reactionToken);
    }

    private void showReactionPeople(JSONObject event){
        long message=event.optLong("message");
        if(event.optLong("token")!=reactionToken || event.optLong("generation")!=generation || rows.index(message)<0)return;
        JSONArray people=event.optJSONArray("items");
        if(people==null || people.length()==0){
            host.notice("Нет доступных реакций");
            return;
        }
        String[] labels=new String[people.length()];
        for(int i=0;i<people.length();i++){
            JSONObject item=people.optJSONObject(i);
            labels[i]=Reactions.label(item.optJSONObject("type"))+"  "+item.optString("name");
        }
        String next=event.optString("next");
        AlertDialog.Builder list=new AlertDialog.Builder(host).setTitle("Кто отреагировал")
                .setItems(labels,null).setNegativeButton("Закрыть",null);
        if(!next.isEmpty())list.setPositiveButton("Ещё",(dialog,choice)->reactionPeople(message,next));
        list.show();
    }

    private void forwardChoices(JSONObject e){
        JSONArray items=e.optJSONArray("items");
        if(items==null || items.length()==0){host.notice("Нет доступных чатов");return;}
        android.widget.LinearLayout box=new android.widget.LinearLayout(host);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        android.widget.EditText search=new android.widget.EditText(host);
        search.setHint("Поиск чата");box.addView(search);
        android.widget.ListView choices=new android.widget.ListView(host);box.addView(choices);
        java.util.ArrayList<JSONObject> visible=new java.util.ArrayList<>();
        java.util.ArrayList<String> names=new java.util.ArrayList<>();
        android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<>(host,android.R.layout.simple_list_item_1,names);
        choices.setAdapter(adapter);
        Runnable filter=()->{
            visible.clear();names.clear();String q=search.getText().toString().toLowerCase(java.util.Locale.ROOT);
            for(int i=0;i<items.length();i++){
                JSONObject chat=items.optJSONObject(i);
                if(chat!=null && chat.optString("title").toLowerCase(java.util.Locale.ROOT).contains(q)){
                    visible.add(chat);names.add(chat.optString("title"));
                }
            }
            adapter.notifyDataSetChanged();
        };
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){filter.run();}
            public void afterTextChanged(android.text.Editable s){}
        });
        filter.run();
        AlertDialog dialog=new AlertDialog.Builder(host).setTitle("Переслать в чат").setView(box).setNegativeButton("Отмена",null).create();
        choices.setOnItemClickListener((parent,view,position,rowId)->{
            JSONObject target=visible.get(position);dialog.dismiss();
            new AlertDialog.Builder(host).setTitle("Переслать сообщение?")
                .setMessage("Получатель: "+target.optString("title"))
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Переслать",(d,w)->host.cmd("forward","chat",id,"id",e.optLong("message"),
                    "generation",e.optLong("generation"),"target",target.optLong("id"))).show();
        });
        dialog.show();
    }
    private void format(){
        int a=Math.max(0,Math.min(draft.getSelectionStart(),draft.getSelectionEnd()));
        int b=Math.max(a,Math.max(draft.getSelectionStart(),draft.getSelectionEnd()));
        String[] names={"Жирный","Курсив","Подчёркнутый","Зачёркнутый","Спойлер","Код","Блок кода","Ссылка","Цитата"};
        String[] left={"**","__","++","~~","||","`","```\n","[","> "};
        String[] right={"**","__","++","~~","||","`","\n```","](https://)",""};
        if(!host.markdown()){
            new AlertDialog.Builder(host).setTitle("Включить Markdown?").setMessage("Разметка будет применяться к сообщениям и подписям.")
                .setPositiveButton("Включить",(d,i)->{host.client.prefs.edit().putBoolean("markdown",true).apply();format();})
                .setNegativeButton("Отмена",null).show();return;
        }
        new AlertDialog.Builder(host).setTitle("Формат текста")
            .setItems(secret?java.util.Arrays.copyOf(names,8):names,(dialog,i)->{
                Editable text=draft.getText();
                if(text.length()<b)return;
                String prefix=left[i],suffix=right[i];
                if(i==8 && a>0 && text.charAt(a-1)!='\n')prefix="\n"+prefix;
                if(text.length()+prefix.length()+suffix.length()>4096){host.notice("Слишком длинное сообщение");return;}
                text.replace(a,b,prefix+text.subSequence(a,b).toString()+suffix);
                int start=a+prefix.length(),end=b+prefix.length();
                draft.requestFocus();
                if(i==7 && a!=b)draft.setSelection(end+suffix.length()-1);
                else draft.setSelection(start,end);
            }).show();
    }
    private void quote(JSONObject item){
        clearReply();
        replyId=item.optLong("id");
        reply.setText("Ответ  ·  "+(item.optBoolean("spoiler")?"Скрытый текст":item.optString("text"))+"     ×");
        reply.setVisibility(View.VISIBLE);
        draft.requestFocus();
    }
    private boolean composeHidden(){return compose.getVisibility()!=View.VISIBLE;}
    boolean canAttach(){return !composeHidden();}
    String destination(){return title.getText().toString();}
    void sendFile(UploadFile upload,String caption){
        if(detached)host.cmd("latest");
        host.cmd(upload.width>0?"photo":"file","chat",id,"file",upload.file.getAbsolutePath(),
            "width",upload.width,"height",upload.height,"caption",caption,"reply",replyId);
        clearReply();
    }
    void sendVideoNote(UploadFile upload){
        if(detached)host.cmd("latest");
        host.cmd("videoNote","chat",id,"file",upload.file.getAbsolutePath(),"duration",upload.duration,"length",upload.width,"reply",replyId);
        clearReply();
    }
    private void clearReply(){
        reply.setVisibility(View.GONE);replyId=0;
        if(editId!=0){
            editId=0;draft.setText(beforeEdit);draft.setSelection(draft.length());beforeEdit=null;
        }
    }
    private void typing(boolean active){
        host.main.removeCallbacks(stopTyping);
        long now=SystemClock.elapsedRealtime();
        if(active!=typing || (active && now-typedAt>=4200)){
            host.cmd("typing","active",active);
            typedAt=now;typing=active;
        }
        if(active)host.main.postDelayed(stopTyping,4500);
    }
    void pause(){
        host.main.removeCallbacks(checkVisible);
        host.main.removeCallbacks(endTyping);
        typing(false);
    }
    private void send(){
        if(draft.length()==0){if(editId==0)host.microphone(0);else host.notice("Введите текст");return;}
        String text=draft.getText().toString();
        if(text.trim().isEmpty() || pending!=null)return;
        if(detached && editId==0)host.cmd("latest");
        pending=text;
        token=SystemClock.elapsedRealtimeNanos();
        action.setEnabled(false);
        if(editId!=0){
            draft.setEnabled(false);reply.setEnabled(false);
            host.cmd("edit","chat",id,"id",editId,"text",text,"token",token);
        }else host.cmd("text","chat",id,"text",text,"reply",replyId,"token",token);
        typing(false);
    }
    void sendVoice(File file,int seconds){
        if(detached)host.cmd("latest");
        host.cmd("voice","chat",id,"file",file.getAbsolutePath(),"duration",seconds,"reply",replyId);
        clearReply();
    }
    private void scheduleRead(){
        host.main.removeCallbacks(checkVisible);
        host.main.postDelayed(checkVisible,180);
    }
    private void visible(){
        if(!list.isShown() || !list.hasWindowFocus())return;
        JSONArray ids=new JSONArray();
        for(int p=Math.max(list.getFirstVisiblePosition(),1);p<=list.getLastVisiblePosition();p++){
            JSONObject row=rows.getItem(p-1);
            if(row==null)continue;
            long mid=row.optLong("id");
            if(row.optBoolean("ad")){
                View ad=list.getChildAt(p-list.getFirstVisiblePosition());
                if(ad instanceof Sponsored && ((Sponsored)ad).fullyVisible() && adViews.add(mid))
                    host.cmd("adSeen","id",mid,"chat",id);
            } else if(!row.optBoolean("out") && !row.optBoolean("ephemeral")) ids.put(mid);
        }
        if(ids.length()>0)host.cmd("seen","chat",id,"ids",ids);
    }

    void render(JSONObject e){
        JSONObject chat=e.optJSONObject("chat");
        title.setText(chat.optString("title"));
        portrait.bind(chat);
        rows.readOutbox=chat.optLong("outbox");
        boolean writable=chat.optBoolean("write");
        if(secret){
            timer=chat.optInt("timer");
            keyHash=e.optString("keyHash","");
            String state=e.optString("secretState");
            boolean ready="secretChatStateReady".equals(state);
            writable&=ready;
            subtitle=ready?"Секретный чат":"secretChatStateClosed".equals(state)?"Чат закрыт":"Ожидание подтверждения";
        }else subtitle=chat.optBoolean("channel")?"Канал":user!=0?"Личная переписка":"Группа";
        if(e.optBoolean("loading") && rows.getCount()==0)subtitle="Загрузка…";
        status.setText(subtitle);
        compose.setVisibility(writable?View.VISIBLE:View.GONE);
        int start=list.getFirstVisiblePosition();
        int anchorIndex=Math.max(1,start);
        View anchorView=list.getChildAt(anchorIndex-start);
        long anchor=rows.getCount()>=anchorIndex?rows.getItemId(anchorIndex-1):0;
        int offset=anchorView==null?0:anchorView.getTop();
        boolean bottom=rows.getCount()==0 || generation!=e.optLong("generation") ||
                (!detached && list.getLastVisiblePosition()>=rows.getCount() && start>0);
        long updatedGeneration=e.optLong("generation");
        if(generation!=updatedGeneration)reactionToken++;
        generation=updatedGeneration;
        detached=e.optBoolean("detached");
        older.setVisibility(e.optBoolean("older")&&!e.optBoolean("loading")?View.VISIBLE:View.GONE);
        latest.setVisibility(detached?View.VISIBLE:View.GONE);
        rows.set(e.optJSONArray("items"));
        int found=rows.index(anchor);
        if(bottom && !detached)list.setSelection(rows.getCount());
        else if(found>=0)list.setSelectionFromTop(found+1,offset);
        scheduleRead();
    }

    void event(JSONObject e){
        switch(e.optString("event")){
            case "reactionPeople":showReactionPeople(e);break;
            case "reactionChoices":
                if(e.optLong("token")!=reactionToken || e.optLong("generation")!=generation)return;
                int reactionIndex=rows.index(e.optLong("message"));
                if(reactionIndex<0)return;
                long reactionMessage=e.optLong("message"), reactionGeneration=generation, requestToken=reactionToken;
                Reactions.show(host,e.optJSONObject("available"),rows.getItem(reactionIndex).optJSONArray("reactions"),(type,remove)->{
                    if(requestToken!=reactionToken || reactionGeneration!=generation || rows.index(reactionMessage)<0)return;
                    host.cmd("reaction","chat",id,"id",reactionMessage,"generation",reactionGeneration,"reaction",type,"remove",remove);
                });break;
            case "forwardChoices":forwardChoices(e);break;
            case "forwardResult":host.notice(e.optBoolean("ok")?"Сообщение отправлено на пересылку":"Не удалось переслать сообщение");break;
            case "copied":
                host.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                    android.content.ClipData.newPlainText("Rusticsgram",e.optString("text")));
                if(android.os.Build.VERSION.SDK_INT<33)host.notice("Скопировано");
                break;
            case "typing":
                host.main.removeCallbacks(endTyping);
                status.setText(e.optBoolean("active")?"Печатает…":subtitle);
                host.main.postDelayed(endTyping,5500);break;
            case "sent":
                if(token!=e.optLong("token"))return;
                if(e.optBoolean("ok")){
                    if(draft.getText().toString().equals(pending))draft.setText("");
                    clearReply();
                    if(!detached)list.setSelection(rows.getCount());
                }
                draft.setEnabled(true);reply.setEnabled(true);
                pending=null;
                action.setEnabled(true);break;
            case "stickers":
                JSONArray items=e.optJSONArray("items");
                if(items.length()==0){host.notice("Нет недавних стикеров");return;}
                String[] labels=new String[items.length()];
                for(int i=0;i<items.length();i++){
                    JSONObject s=items.optJSONObject(i);
                    labels[i]=s.optString("emoji")+"   "+(s.optBoolean("animated")?"Анимированный стикер":"Стикер")+"  "+(i+1);
                }
                new AlertDialog.Builder(host).setTitle("Отправить стикер").setItems(labels,(d,i)->{
                    JSONObject s=items.optJSONObject(i);
                    if(detached)host.cmd("latest");
                    host.cmd("sticker","chat",id,"file",s.optInt("file"),"width",s.optInt("width"),
                        "height",s.optInt("height"),"emoji",s.optString("emoji"),"reply",replyId);
                    clearReply();
                }).show();
        }
    }
}
