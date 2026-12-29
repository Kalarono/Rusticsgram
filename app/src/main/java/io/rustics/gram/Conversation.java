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
import java.util.ArrayList;
import java.util.HashSet;

import static io.rustics.gram.Ui.*;

final class Conversation {
    final long id;
    private final MainActivity host;
    private final LinearLayout page;
    private final Ui ui;
    private final Ui.Rows rows;
    private final MessageSelection selection;
    private final TextView title, status, reply;
    private final Button older, newer, unread, latest, mediaOnlyButton;
    private JSONObject mediaOnly;
    private boolean allowPoll, allowPhoto, allowVideo, allowSticker;
    private boolean allowFile, allowVoice, allowVideoNote;
    private final ImageButton action;
    private final ImageButton botToggle, formatButton;
    private final BotReplyKeyboard botKeyboard;
    private final BotShare botShare;
    private final BotMini mini;
    private final InlineSearch inlineSearch;
    private boolean chatBot,botMiniMenu;
    private final ScheduledMessages scheduled;
    private ChatSearch search;
    private SharedMedia sharedMedia;
    private StickerCatalog stickerCatalog;
    private boolean showBotKeyboard=true;
    private ImageButton callButton;
    private final EditText draft;
    private static long nextRoomRequest;
    private long roomRequest,owner;
    private int roomEpoch,roomSlot;
    private boolean restoring,modified,loaded,editedWhileSending;
    private long nextSave,pendingSave;
    private boolean retriedSave;
    private boolean changedBeforeRead;
    private JSONObject uncertain;
    private AlertDialog sendReview;
    private final Button recover;
    private final Button resumeReading;
    private long positionId,requestedPosition;
    private int positionOffset;
    private boolean scrolled;
    private Boolean restoredMarkdown;
    private final Runnable saveLater=this::saveDraft;
    private final LinearLayout compose;
    private final ListView list;
    private final long user;
    private final boolean secret;
    private boolean secretReady;
    private SecretMedia secretViewer;
    private final boolean channel;
    private boolean inlinePost;
    private String inlineChatTitle="";
    private final boolean linkableChat, groupChat;
    private final HashSet<Long> adViews = new HashSet<>();
    private boolean typing, detached, protectedContent;
    // TDLib can finish after the user has opened another topic of the same chat.
    // The main thread assigns each submission a process-wide ID, including retries.
    private static long nextSendToken;
    private PaidReaction paidReaction;
    private long typedAt, generation, replyId, token, reactionToken, deleteToken, actionToken;
    private static long nextReplyToken;
    private long replyToken;
    private long topic, historyPage, lastUnreadPage=-1;
    private String pending, subtitle, keyHash="";
    private int timer;
    private long editId;
    private CharSequence beforeEdit;
    private final Portrait portrait;
    private final Runnable stopTyping = () -> typing(false);
    private final Runnable endTyping;
    private final Runnable checkVisible = this::visible;
    private static final class CustomEmoji extends RichText.EmojiImage {
        final String fallback;
        CustomEmoji(TextView view,String id,String fallback){super(view,id);this.fallback=fallback;}
        @Override public int getSize(android.graphics.Paint paint,CharSequence text,int start,int end,android.graphics.Paint.FontMetricsInt fm){
            return text.subSequence(start,end).toString().equals(fallback) ? super.getSize(paint,text,start,end,fm) : (int)Math.ceil(paint.measureText(text,start,end));
        }
        @Override public void draw(android.graphics.Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,android.graphics.Paint paint){
            if(!text.subSequence(start,end).toString().equals(fallback))canvas.drawText(text,start,end,x,y,paint);
            else super.draw(canvas,text,start,end,x,top,y,bottom,paint);
        }
    }

    Conversation(MainActivity host,LinearLayout page,JSONObject chat) {
        this.host=host;
        botShare=new BotShare(host,this);
        mini=new BotMini(host,this);
        inlineSearch=new InlineSearch(host,this);
        chatBot=chat.optBoolean("bot");
        this.page=page;
        ui=host.ui;
        id=chat.optLong("id");
        user=chat.optLong("user");
        secret=chat.optInt("secret")!=0;
        channel=chat.optBoolean("channel");
        linkableChat=!secret && (channel || chat.optLong("supergroup")!=0);
        groupChat=!secret && id<0 && !chat.optBoolean("direct")
                && (chat.optLong("basicGroup")>0 || chat.optLong("supergroup")>0);
        scheduled=new ScheduledMessages(host,this);
        LinearLayout bar=ui.row();
        ui.pad(bar,4,4);
        bar.addView(ui.icon(R.drawable.ic_back,Texts.get(R.string.ui_back),host::back));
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
        heading.setContentDescription(Texts.get(R.string.ui_open_profile)+chat.optString("title"));
        heading.setOnClickListener(v->host.profile(chat));
        portrait.setOnClickListener(v->host.profile(chat));
        if(secret)bar.addView(ui.icon(R.drawable.ic_more,Texts.get(R.string.ui_secret_chat_settings),this::secretMenu));
        if(user>0 && Calls.available()){
            callButton=ui.icon(R.drawable.ic_call,Texts.get(R.string.ui_call_3),()->
                ui.fitActions(Dialogs.alert(host).setTitle(Texts.get(R.string.ui_call_2))
                    .setMessage(title.getText()+"\n\n"+Texts.get(R.string.video_call_choice))
                    .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                    .setNeutralButton(Texts.get(R.string.video_call_start),(dialog,i)->{
                        if(host.showsConversation(this) && canCall(user))host.microphone(user,true);
                    })
                    .setPositiveButton(Texts.get(R.string.video_call_audio),(dialog,i)->{
                        if(host.showsConversation(this) && canCall(user))host.microphone(user);
                    }).show()));
            bar.addView(callButton);
        }
        if(!secret)bar.addView(ui.icon(R.drawable.ic_more,Texts.get(R.string.ui_chat_actions),this::chatMenu));
        page.addView(bar,FILL,WRAP);
        list=new ReplySwipeList(ui,new ReplySwipeList.ReplyAction(){
            @Override public boolean available(long mid){return swipeReplyTarget(mid)!=null;}
            @Override public void reply(long mid){
                JSONObject message=swipeReplyTarget(mid);
                if(message!=null)quote(message);
            }
        });
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(android.R.color.transparent);
        list.setStackFromBottom(true);
        if(AppSettings.preferences(host).getBoolean("chat.pattern",true))list.setBackground(ChatPaper.make(ui));
        list.setClipToPadding(false);
        list.setPadding(0,ui.dp(3),0,ui.dp(7));
        older=ui.button(Texts.get(R.string.ui_previous_messages),false,()->host.cmd("older"));
        older.setVisibility(View.GONE);
        list.addHeaderView(older,null,false);
        newer=ui.button(Texts.get(R.string.ui_read_more),false,()->navigate("newer"));
        newer.setVisibility(View.GONE);
        rows=ui.new Rows(true,this::scheduleRead);
        rows.chatId=id;
        LinearLayout footer=ui.col();
        selection=new MessageSelection(host,this,rows,page,bar,footer);
        rows.openInline=new InlineButtons.Press(){
          @Override public boolean miniApp(){return chatBot && !secret && user==id && topic==0;}
          @Override public boolean switchInline(boolean choose){
              return !secret && !protectedContent && (choose || canUseInline());
          }
          @Override public void button(long mid,int row,int column,JSONObject button){
            if(host.showsConversation(Conversation.this)){
                long gen=generation;
                if(BotMini.inline(button)){
                    mini.press("inline",mid,0,row,column,button);
                    return;
                }
                if(InlineButtons.switchInline(button)){
                    inlineSearch.fromButton(mid,row,column,button);
                    return;
                }
                if(!host.botLogin.pressed(list,rows,()->generation==gen && !secret,
                        id,0,gen,mid,row,column,button))return;
                host.cmd("inlineButton","chat",id,"id",mid,
                        "loginAttempt",host.botLogin.attempt(),
                        "generation",generation,"row",row,"column",column,"button",button);
            }
          }
        };
        if(!secret)rows.openReactions=this::chooseReaction;
        if(channel)rows.openComments=post->host.comments(id,post);
        list.setAdapter(rows);
        if(!secret){
            int slot=host.client.slot(), epoch=host.client.epoch();
            rows.quickTap=new QuickTap(ViewConfiguration.get(host));
            rows.textTap=row->{
                if(host.connectionScope(slot,epoch))quickReaction(row);
                else rows.quickTap.reset();
            };
        }
        rows.bindInput(list);
        list.setOnItemClickListener((parent,v,pos,key)->{
            JSONObject row=rows.getItem(pos-1);
            if(selection.active()){rows.resetTap();selection.toggle(row);return;}
            if(row==null){rows.resetTap();return;}
            long gen=generation;
            boolean attachment=row.optJSONObject("media")!=null || row.optJSONObject("card")!=null
                    || row.optJSONObject("poll")!=null;
            if(rows.tap(v,attachment?()->{
                if(host.showsConversation(this) && generation==gen && !selection.active()
                        && rows.getItem(rows.index(row.optLong("id")))==row)openItem(row);
            }:null))return;
            if(row.optBoolean("ephemeral")){
                long message=row.optLong("id");
                if(canShowSecret(message)){
                    closeSecret();
                    secretViewer=Dialogs.track(new SecretMedia(host,this,message));
                    secretViewer.open();
                }
                return;
            }
            openItem(row);
        });
        list.setOnItemLongClickListener((parent,v,pos,key)->{
            rows.resetTap();
            JSONObject item=rows.getItem(pos-1);
            if(selection.active()){selection.toggle(item);return true;}
            if(item==null || item.optBoolean("ad") || item.optBoolean("ephemeral"))return false;
            if(item.optBoolean("timed")){host.cmd("deleteChoices","chat",id,"id",item.optLong("id"),"token",++deleteToken);return true;}
            actions(item);
            return true;
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){
                rows.scrolling(state!=SCROLL_STATE_IDLE);
                if(host.showsConversation(Conversation.this))MotionSettings.scrolling(state!=SCROLL_STATE_IDLE);
                if(state==SCROLL_STATE_IDLE){
                    scheduleRead();
                    if(scrolled)savePosition();
                }else if(host.showsConversation(Conversation.this))scrolled=true;
            }
            public void onScroll(AbsListView v,int first,int count,int total){scheduleRead();}
        });
        ui.flex(page,list);
        LinearLayout navigation=ui.row();
        unread=ui.button(Texts.get(R.string.ui_jump_to_unread),false,()->navigate("unread"));
        ui.pad(unread,4,8);
        unread.setVisibility(View.GONE);
        latest=ui.button(Texts.get(R.string.ui_go_to_new_messages),false,()->{
            if(host.showsConversation(this))host.cmd("latest");
        });
        latest.setMinWidth(ui.dp(48));
        latest.setMinimumWidth(ui.dp(48));
        ui.pad(latest,8,8);
        latest.setVisibility(View.GONE);
        page.addView(footer,FILL,WRAP);
        ui.flex(navigation,unread);
        navigation.addView(latest,WRAP,WRAP);
        navigation.setGravity(Gravity.CENTER);
        footer.addView(navigation,FILL,WRAP);
        resumeReading=ui.button(Texts.get(R.string.room_resume),false,this::resumeReading);
        resumeReading.setVisibility(View.GONE);
        footer.addView(resumeReading,FILL,WRAP);
        recover=ui.button(Texts.get(R.string.room_review),false,this::reviewSend);
        recover.setVisibility(View.GONE);
        footer.addView(recover,FILL,WRAP);
        reply=ui.text("",14,ui.accent,false);
        reply.setMaxLines(2);
        reply.setEllipsize(TextUtils.TruncateAt.END);
        ui.pad(reply,16,12);
        reply.setContentDescription(Texts.get(R.string.ui_cancel_reply));
        reply.setVisibility(View.GONE);
        reply.setOnClickListener(v->clearReply());
        footer.addView(reply,FILL,WRAP);
        compose=ui.row();
        ui.pad(compose,7,6);
        compose.setBackgroundColor(ui.dark?0xff0e1c25:0xffe3efe9);
        LinearLayout pill=ui.row();
        pill.setBackground(ui.rounded(ui.panel,24));
        pill.addView(ui.icon(R.drawable.ic_attach,Texts.get(R.string.ui_attach_photo_or_file),()->{
            if(editId!=0){host.notice(Texts.get(R.string.ui_finish_editing_first));return;}
            host.attachments.offer(this);
        }));
        draft=ui.field(Texts.get(R.string.ui_message),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,4096);
        draft.setSingleLine(false);
        draft.setMaxLines(5);
        draft.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        draft.setBackground(null);
        ui.pad(draft,1,9);
        ui.flex(pill,draft);
        pill.addView(ui.icon(R.drawable.ic_emoji,Texts.get(R.string.ui_choose_emoji),this::emojiPicker));
        formatButton=ui.icon(R.drawable.ic_aa,Texts.get(R.string.ui_text_formatting),this::format);
        pill.addView(formatButton);
        botToggle=ui.icon(R.drawable.ic_bot_keyboard,Texts.get(R.string.ui_bot_buttons),this::toggleBotKeyboard);
        botToggle.setVisibility(View.GONE);
        pill.addView(botToggle);
        ui.flex(compose,pill);
        action=ui.icon(R.drawable.ic_mic,Texts.get(R.string.ui_record_voice_message),()->send(false,null));
        action.setOnLongClickListener(v->sendOptions());
        action.setLongClickable(false);
        action.setColorFilter(Color.WHITE);
        ui.touch(action,0xFF008574,24);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(ui.dp(48),ui.dp(48));
        lp.leftMargin=ui.dp(6);
        compose.addView(action,lp);
        draft.addTextChangedListener(new MainActivity.Watch(){
            @Override public void afterTextChanged(Editable s){
                boolean has=s.length()>0;
                action.setImageResource(has?R.drawable.ic_send2:R.drawable.ic_mic);
                action.setContentDescription(has?Texts.get(R.string.ui_send):Texts.get(R.string.ui_record_voice_message));
                action.setLongClickable(has && !secret && editId==0);
                if(!restoring){
                    typing(has);
                    draftChanged();
                }
            }
        });
        footer.addView(compose,FILL,WRAP);
        mediaOnlyButton=ui.button(Texts.get(R.string.ui_send_attachment_2),false,()->host.attachments.offer(this));
        mediaOnlyButton.setVisibility(View.GONE);
        footer.addView(mediaOnlyButton,FILL,WRAP);
        botKeyboard=new BotReplyKeyboard(ui,this::pressBotKey);
        footer.addView(botKeyboard,FILL,WRAP);
        draft.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode m,Menu menu){
                menu.add(0,7101,0,Texts.get(R.string.ui_format));return true;
            }
            public boolean onPrepareActionMode(ActionMode m,Menu menu){return false;}
            public boolean onActionItemClicked(ActionMode m,MenuItem item){
                if(item.getItemId()!=7101)return false;
                format();return true;
            }
            public void onDestroyActionMode(ActionMode m){}
        });
    }

    private enum Action {
        SCHEDULED(R.string.ui_scheduled_messages),
        START_SECRET(R.string.ui_start_secret_chat),
        SEARCH(R.string.ui_search_chat),
        BOT_SEARCH(R.string.bot_inline_title),
        MINI_APP(R.string.mini_menu),
        GROUP_CALL(R.string.group_menu),
        GROUP_STREAM(R.string.group_menu_live),
        ALERTS(R.string.chat_alerts_title),
        TRANSFERS(R.string.transfers_title),
        SHARED_MEDIA(R.string.ui_shared_media),
        PINNED_MESSAGES(R.string.ui_pinned_messages),
        COMMENTS(R.string.ui_comments),
        REACTORS(R.string.ui_who_reacted),
        REACT(R.string.ui_reaction),
        REPLY(R.string.ui_reply_2),
        EDIT(R.string.ui_edit),
        COPY(R.string.ui_copy_2),
        COPY_LINK(R.string.ml_copy),
        CUSTOM_EMOJI(R.string.ui_open_custom_emoji),
        FORWARD(R.string.ui_forward),
        UNPIN(R.string.ui_unpin),
        PIN(R.string.ui_pin),
        SELECT(R.string.ui_select),
        DELETE(R.string.ui_delete);

        final int label;
        Action(int label){this.label=label;}
    }

    private static String[] titles(Action[] actions){
        String[] result=new String[actions.length];
        for(int i=0;i<actions.length;i++)result[i]=Texts.get(actions[i].label);
        return result;
    }

    private void quickReaction(JSONObject row){
        long message=row.optLong("id");
        if(selection.active() || !host.showsConversation(this) || message<=0 ||
                row.optJSONObject("media")!=null || row.optJSONObject("card")!=null || row.optJSONObject("poll")!=null ||
                row.optBoolean("ad") || row.optBoolean("timed") || row.optBoolean("ephemeral")
                || row.optBoolean("pending") || row.optString("text").isEmpty()){
            rows.quickTap.reset();
            return;
        }
        String emoji=AppSettings.quickReaction(host);
        if(emoji.isEmpty()){rows.quickTap.reset();return;}
        if(!rows.quickTap.click(message,generation))return;
        host.cmd("quickReaction","chat",id,"id",message,"generation",generation,"emoji",emoji);
    }

    private void openItem(JSONObject row){
        if(row.optBoolean("ad") || MessageCards.open(host,this,row) || Polls.open(host,this,row))return;
        JSONObject media=row.optJSONObject("media");
        if(media!=null)host.cmd("media","id",row.optLong("id"),"chat",id,"generation",generation,
                "playlist",!secret && !protectedContent && ("audio".equals(media.optString("kind"))
                        || "voice".equals(media.optString("kind"))));
    }

    private boolean groupReady(){
        return groupChat && Calls.available() && owner>0 && generation>0 && topic==0
                && owner==host.currentUser && host.connectionScope(roomSlot,roomEpoch)
                && host.botShareScreen(this) && !host.audioBusy() && !Calls.ringing();
    }

    private void chatMenu(){
        long menuGeneration=generation,menuOwner=owner;
        ArrayList<Action> entries=new ArrayList<>();
        entries.add(Action.SCHEDULED);
        if(user>0)entries.add(Action.START_SECRET);
        entries.add(Action.SEARCH);
        if(inlineReady(null))entries.add(Action.BOT_SEARCH);
        if(botMiniMenu && miniReady())entries.add(Action.MINI_APP);
        entries.add(Action.SHARED_MEDIA);
        entries.add(Action.PINNED_MESSAGES);
        entries.add(Action.ALERTS);
        entries.add(Action.TRANSFERS);
        if(groupReady())entries.add(channel?Action.GROUP_STREAM:Action.GROUP_CALL);
        Action[] actions=entries.toArray(new Action[0]);
        Dialogs.alert(host).setItems(titles(actions),(dialog,index)->{
            if(!host.showsConversation(this))return;
            switch(actions[index]){
                case SCHEDULED:scheduled.open(generation);break;
                case SEARCH:openChatSearch();break;
                case BOT_SEARCH:inlineSearch.open();break;
                case MINI_APP:if(botMiniMenu && miniReady())mini.press("menu",0,0,0,0,null);break;
                case ALERTS:host.chatAlerts.show(this);break;
                case TRANSFERS:host.transfers.show();break;
                case GROUP_CALL:case GROUP_STREAM:
                    if(menuGeneration==generation && menuOwner==owner && groupReady())
                        host.calls.openGroup(owner,id,generation,destination());
                    break;
                case SHARED_MEDIA:openSharedMedia(false);break;
                case PINNED_MESSAGES:openSharedMedia(true);break;
                case START_SECRET:
                    Dialogs.alert(host).setTitle(Texts.get(R.string.ui_start_secret_chat_2))
                        .setMessage(Texts.get(R.string.ui_this_chat_will_only_be_available_on))
                        .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_start),(d,i)->host.cmd("secret","id",user)).show();
                    break;
            }
        }).show();
    }

    private void secretMenu(){
        int[] seconds={0,10,30,60,3600,86400,604800};
        String[] times={Texts.get(R.string.ui_off),Texts.get(R.string.ui_10_seconds),Texts.get(R.string.ui_30_seconds),Texts.get(R.string.ui_1_minute),Texts.get(R.string.ui_1_hour),Texts.get(R.string.ui_1_day),Texts.get(R.string.ui_1_week)};
        String now=timer+Texts.get(R.string.ui_seconds_suffix);
        for(int i=0;i<seconds.length;i++)if(seconds[i]==timer)now=times[i];
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_secret_chat))
            .setItems(new String[]{Texts.get(R.string.ui_verify_key_fingerprint),Texts.get(R.string.ui_self_destruct)+now,Texts.get(R.string.ui_search_chat),Texts.get(R.string.ui_shared_media)},(d,i)->{
                if(i==0){fingerprint();return;}
                if(i==2){openChatSearch();return;}
                if(i==3){openSharedMedia(false);return;}
                Dialogs.alert(host).setTitle(Texts.get(R.string.ui_self_destruct_timer))
                    .setItems(times,(d2,j)->{
                        if(seconds[j]==timer)return;
                        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_change_timer))
                            .setMessage(Texts.get(R.string.ui_for_new_messages_from_either_participant_after)+times[j]+".")
                            .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                            .setPositiveButton(Texts.get(R.string.ui_edit),(dd,w)->host.cmd("timer","chat",id,"seconds",seconds[j])).show();
                    }).show();
            }).show();
    }
    private void closeSearchPanels(){
        if(search!=null){search.close();search=null;}
        if(sharedMedia!=null){sharedMedia.close();sharedMedia=null;}
    }
    private void openChatSearch(){
        if(!host.showsConversation(this))return;
        closeSearchPanels();
        search=new ChatSearch(host,this,generation,page,secret); search.open();
    }
    private void openSharedMedia(boolean pinned){
        if(!host.showsConversation(this))return;
        closeSearchPanels();
        sharedMedia=new SharedMedia(host,this,generation,page); sharedMedia.open(pinned);
    }
    private void fingerprint(){
        if(keyHash.isEmpty()){host.notice(Texts.get(R.string.ui_key_is_not_available_yet));return;}
        byte[] bytes=android.util.Base64.decode(keyHash,android.util.Base64.DEFAULT);
        StringBuilder text=new StringBuilder(Texts.get(R.string.ui_compare_this_fingerprint_with_the_one_on));
        for(int i=0;i<bytes.length;i++){
            text.append(String.format(java.util.Locale.ROOT,"%02X",bytes[i]&255));
            if((i+1)%8==0)text.append('\n');
            else if((i+1)%2==0)text.append(' ');
        }
        AlertDialog dialog=Dialogs.alert(host).setTitle(Texts.get(R.string.ui_secret_chat_key))
                .setMessage(text.toString()).setPositiveButton(Texts.get(R.string.ui_close),null).create();
        if(dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    AlertDialog showDialog(AlertDialog.Builder builder){
        AlertDialog dialog=builder.create();
        if(secret && dialog.getWindow()!=null)dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        return dialog;
    }

    private void actions(JSONObject item){
        long request=++actionToken, gen=generation;
        int epoch=host.client.epoch();
        java.util.ArrayList<Action> labels=new java.util.ArrayList<>();
        if(channel && !item.optBoolean("pending"))labels.add(Action.COMMENTS);
        if(!secret && item.optBoolean("canViewReactors"))labels.add(Action.REACTORS);
        if(!secret && !item.optBoolean("pending"))labels.add(Action.REACT);
        if(!composeHidden() && pending==null)labels.add(Action.REPLY);
        if(!composeHidden() && pending==null && item.optBoolean("editable") && !item.optBoolean("spoiler") && !secret)
            labels.add(Action.EDIT);
        if(!secret && !protectedContent && !item.optBoolean("spoiler"))labels.add(Action.COPY);
        if(linkableChat && !protectedContent && !item.optBoolean("pending") && item.optLong("id")>0 &&
                !item.optBoolean("timed") && !item.optBoolean("ephemeral") && !item.optBoolean("ad"))
            labels.add(Action.COPY_LINK);
        if(!item.optBoolean("spoiler") && customEmojiIds(item).length()>0)labels.add(Action.CUSTOM_EMOJI);
        if(!secret && !protectedContent && !item.optBoolean("pending") && !item.optBoolean("timed") && !item.optBoolean("ephemeral"))labels.add(Action.FORWARD);
        if(!secret && !item.optBoolean("pending"))
            labels.add(item.optBoolean("pinned")?Action.UNPIN:Action.PIN);
        if(MessageSelection.selectable(item))labels.add(Action.SELECT);
        labels.add(Action.DELETE);
        showDialog(Dialogs.alert(host).setItems(titles(labels.toArray(new Action[0])),(d,i)->{
            if(!host.showsConversation(this) || request!=actionToken || gen!=generation || epoch!=host.client.epoch())return;
            switch(labels.get(i)){
                case SELECT:
                    closeSearchPanels();
                    selection.toggle(rows.getItem(rows.index(item.optLong("id"))));
                    break;
                case PIN:case UNPIN:confirmPin(item,request,gen,epoch);break;
                case COMMENTS:host.comments(id,item.optLong("id"));break;
                case REACT:chooseReaction(item.optLong("id"));break;
                case REACTORS:reactionPeople(item.optLong("id"),"");break;
                case REPLY:quote(item);break;
                case COPY:host.cmd("copy","id",item.optLong("id"),"chat",id);break;
                case COPY_LINK:
                    if(!protectedContent && currentItem(item.optLong("id"))==item)
                        host.messageLinks.copy(id,item.optLong("id"),gen);
                    break;
                case CUSTOM_EMOJI:
                    JSONArray ids=customEmojiIds(item);
                    String[] entries=new String[ids.length()];
                    for(int j=0;j<ids.length();j++)entries[j]=Texts.get(R.string.ui_emoji)+(j+1);
                    Dialogs.alert(host).setTitle(Texts.get(R.string.ui_open_emoji)).setItems(entries,(dialog,j)->
                        host.cmd("openCustomEmoji","chat",id,"id",item.optLong("id"),"emoji",ids.optString(j))).show();
                    break;
                case FORWARD:host.cmd("forwardList","id",item.optLong("id"),"chat",id);break;
                case DELETE:host.cmd("deleteChoices","chat",id,"id",item.optLong("id"),"token",++deleteToken);break;
                case EDIT:
                    saveDraft();
                    clearReply();
                    editId=item.optLong("id");
                    beforeEdit=new SpannableString(draft.getText());
                    draft.setText(item.optString("text"));restoreCustomEmoji(item);draft.setSelection(draft.length());
                    reply.setText(Texts.get(R.string.ui_edit_text_formatting_will_be_reset));
                    reply.setVisibility(View.VISIBLE);draft.requestFocus();break;
            }
        }));
    }
    private void confirmPin(JSONObject item,long request,long gen,int epoch){
        boolean pin=!item.optBoolean("pinned");
        long message=item.optLong("id");
        String action=pin?Texts.get(R.string.ui_pin):Texts.get(R.string.ui_unpin);
        AlertDialog.Builder prompt=Dialogs.alert(host).setTitle(action+Texts.get(R.string.ui_message_2))
            .setNegativeButton(Texts.get(R.string.ui_cancel),null);
        CheckBox both=new CheckBox(host);
        if(pin && user>0){
            both.setText(Texts.get(R.string.ui_also_pin_for_the_other_person));
            prompt.setView(both);
        }else if(pin)prompt.setMessage(Texts.get(R.string.ui_the_message_will_be_pinned_without_notifying));
        prompt.setPositiveButton(action,(dialog,which)->{
            if(!host.showsConversation(this) || gen!=generation || request!=actionToken || epoch!=host.client.epoch())return;
            JSONObject row=rows.getItem(rows.index(message));
            if(row==null || row.optBoolean("pinned")==pin)return;
            actionToken++;
            host.cmd("pinMessage","chat",id,"id",message,"generation",gen,"pinned",pin,
                "onlySelf",pin && user>0 && !both.isChecked());
        }).show();
    }

    private JSONArray customEmojiIds(JSONObject item){
        JSONArray out=new JSONArray(), entities=item.optJSONArray("entities");
        if(entities!=null)for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i), type=entity==null?null:entity.optJSONObject("type");
            if(type!=null && type.optString("@type").equals("textEntityTypeCustomEmoji"))out.put(type.optString("custom_emoji_id"));
        }
        return out;
    }
    private void restoreCustomEmoji(JSONObject item){
        restoreEmojiSpans(item.optJSONArray("entities"),false);
    }

    private void restoreEmojiSpans(JSONArray entities,boolean local){
        if(entities==null)return;
        Editable text=draft.getText();
        for(int i=0;i<entities.length();i++){
            JSONObject entity=entities.optJSONObject(i), type=entity==null?null:entity.optJSONObject("type");
            if(entity==null || !local && (type==null || !type.optString("@type").equals("textEntityTypeCustomEmoji")))continue;
            int start=entity.optInt("offset",-1), length=entity.optInt("length",0);
            if(start<0 || length<=0 || start>text.length() || length>text.length()-start)continue;
            String id=local?entity.optString("id"):type.optString("custom_emoji_id");
            text.setSpan(new CustomEmoji(draft,id,text.subSequence(start,start+length).toString()),start,start+length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }
    private void deleteChoices(JSONObject e){
        long message=e.optLong("message"), gen=e.optLong("generation"), request=e.optLong("token");
        if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
        java.util.ArrayList<String> labels=new java.util.ArrayList<>();
        if(e.optBoolean("local"))labels.add(Texts.get(R.string.ui_for_me));
        if(e.optBoolean("all"))labels.add(Texts.get(R.string.ui_for_everyone));
        if(labels.isEmpty()){host.notice(Texts.get(R.string.ui_deletion_unavailable));return;}
        showDialog(Dialogs.alert(host).setTitle(Texts.get(R.string.ui_delete_message)).setItems(labels.toArray(new String[0]),(d,i)->{
            if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
            boolean revoke=e.optBoolean("all") && (!e.optBoolean("local") || i==1);
            showDialog(Dialogs.alert(host).setTitle(Texts.get(R.string.ui_delete_message_2)+(revoke?Texts.get(R.string.ui_for_everyone_2):Texts.get(R.string.ui_for_me_2))+"?")
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_delete),(dialog,which)->{
                    if(request!=deleteToken || gen!=generation || rows.index(message)<0)return;
                    deleteToken++;
                    host.cmd("deleteMessage","chat",id,"id",message,"generation",gen,"revoke",revoke);
                }));
        }).setNegativeButton(Texts.get(R.string.ui_cancel),null));
    }
    private boolean paidEligible(long message,long gen,long account,int slot,int epoch){
        if(!channel || secret || message<=0 || gen<=0 || gen!=generation || account<=0
                || account!=owner || account!=host.currentUser || slot!=roomSlot || epoch!=roomEpoch
                || !host.connectionScope(slot,epoch) || !host.showsConversation(this)
                || !host.botLoginScreen(false))return false;
        JSONObject row=currentItem(message);
        return row!=null && !row.optBoolean("ad") && !row.optBoolean("pending")
                && !row.optBoolean("timed") && !row.optBoolean("ephemeral")
                && !row.optBoolean("failed") && !row.optBoolean("spoiler");
    }
    void closePaidReaction(){
        if(paidReaction!=null){paidReaction.cancel();paidReaction=null;}
    }
    private void startPaidReaction(long message,long gen){
        long account=owner; int slot=roomSlot,epoch=roomEpoch;
        if(!paidEligible(message,gen,account,slot,epoch) || (paidReaction!=null && paidReaction.active()))return;
        paidReaction=new PaidReaction(host,()->paidEligible(message,gen,account,slot,epoch),
                id,message,gen,account);
        paidReaction.start();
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
            host.notice(Texts.get(R.string.ui_no_reactions_available));
            return;
        }
        ArrayList<JSONObject> types=new ArrayList<>(people.length());
        String[] names=new String[people.length()];
        for(int i=0;i<people.length();i++){
            JSONObject item=people.optJSONObject(i);
            types.add(item.optJSONObject("type"));
            names[i]="  "+item.optString("name");
        }
        String next=event.optString("next");
        AlertDialog.Builder list=Dialogs.alert(host).setTitle(Texts.get(R.string.ui_who_reacted))
                .setAdapter(Reactions.rows(host,types,names),null).setNegativeButton(Texts.get(R.string.ui_close),null);
        if(!next.isEmpty())list.setPositiveButton(Texts.get(R.string.ui_more),(dialog,choice)->reactionPeople(message,next));
        Reactions.showList(list);
    }

    private void forwardChoices(JSONObject e){
        int epoch=host.client.epoch();
        Recipients.show(host,Texts.get(R.string.ui_forward_to_chat),true,new java.util.LinkedHashSet<>(),new java.util.LinkedHashSet<>(),null,target->{
            if(epoch!=host.client.epoch())return;
            Dialogs.alert(host).setTitle(Texts.get(R.string.ui_forward_message))
                .setMessage(Texts.get(R.string.ui_recipient)+target.optString("title"))
                .setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setPositiveButton(Texts.get(R.string.ui_forward),(d,w)->{
                    if(epoch==host.client.epoch())host.cmd("forward","chat",id,"id",e.optLong("message"),
                        "generation",e.optLong("generation"),"target",target.optLong("id"));
                }).show();
        });
    }
    private void format(){
        int a=Math.max(0,Math.min(draft.getSelectionStart(),draft.getSelectionEnd()));
        int b=Math.max(a,Math.max(draft.getSelectionStart(),draft.getSelectionEnd()));
        String[] names={Texts.get(R.string.ui_bold),Texts.get(R.string.ui_italic),Texts.get(R.string.ui_underlined),Texts.get(R.string.ui_strikethrough),Texts.get(R.string.ui_spoiler),Texts.get(R.string.ui_code),Texts.get(R.string.ui_code_block),Texts.get(R.string.ui_link),Texts.get(R.string.ui_quote)};
        String[] left={"**","__","++","~~","||","`","```\n","[","> "};
        String[] right={"**","__","++","~~","||","`","\n```","](https://)",""};
        if(!usesMarkdown()){
            Dialogs.alert(host).setTitle(Texts.get(R.string.ui_enable_markdown)).setMessage(Texts.get(R.string.ui_formatting_will_apply_to_messages_and_captions))
                .setPositiveButton(Texts.get(R.string.ui_enable),(d,i)->{host.client.prefs.edit().putBoolean("markdown",true).apply();restoredMarkdown=null;format();})
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).show();return;
        }
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_text_formatting))
            .setItems(secret?java.util.Arrays.copyOf(names,8):names,(dialog,i)->{
                Editable text=draft.getText();
                if(text.length()<b)return;
                String prefix=left[i],suffix=right[i];
                if(i==8 && a>0 && text.charAt(a-1)!='\n')prefix="\n"+prefix;
                if(text.length()+prefix.length()+suffix.length()>4096){host.notice(Texts.get(R.string.ui_message_too_long));return;}
                text.replace(a,b,prefix+text.subSequence(a,b).toString()+suffix);
                int start=a+prefix.length(),end=b+prefix.length();
                draft.requestFocus();
                if(i==7 && a!=b)draft.setSelection(end+suffix.length()-1);
                else draft.setSelection(start,end);
            }).show();
    }
    private void quote(JSONObject item){
        clearReply();
        setReply(item.optLong("id"),item);
        draftChanged();
        draft.requestFocus();
    }
    private void setReply(long target,JSONObject item){
        replyId=target;
        replyToken=++nextReplyToken;
        String label=item==null?Texts.get(R.string.ui_message)
                :item.optBoolean("spoiler")?Texts.get(R.string.ui_spoiler_2):item.optString("text");
        reply.setText(Texts.get(R.string.ui_reply_3)+label);
        reply.setVisibility(View.VISIBLE);
    }
    private JSONObject swipeReplyTarget(long id){
        if(pending!=null || !host.canAttach(this))return null;
        JSONObject item=rows.getItem(rows.index(id));
        if(item==null || item.optBoolean("ad") || item.optBoolean("timed")
                || item.optBoolean("ephemeral") || item.optBoolean("pending"))return null;
        return item;
    }
    private boolean composeHidden(){return compose.getVisibility()!=View.VISIBLE;}
    boolean canAttach(){return !selection.active() && (!composeHidden() || mediaOnly!=null);}
    boolean canUpload(String kind){
        switch(kind){
            case "photo":return allowPhoto;
            case "file":return allowFile;
            case "voice":return allowVoice;
            case "videoNote":return allowVideoNote;
            default:return false;
        }
    }
    boolean mediaOnly(){return mediaOnly!=null;}
    boolean canCall(long target){
        return user==target && callButton!=null && callButton.getVisibility()==View.VISIBLE;
    }
    boolean canReadText(){return !secret;}
    boolean cardsExportAllowed(){return !secret && !protectedContent;}
    boolean canSendPoll(){return allowPoll && host.canAttach(this);}
    boolean canSendSticker(){return allowSticker && editId==0 && host.canAttach(this);}
    boolean canAlbumPhoto(){return allowPhoto && host.canAttach(this);}
    boolean canAlbumVideo(){return allowVideo && host.canAttach(this);}
    private boolean allowed(JSONObject chat,String kind,String permission){
        if(channel)return false;
        if(mediaOnly!=null)return mediaOnly.optBoolean(kind);
        if(composeHidden())return false;
        JSONArray denied=chat.optJSONArray("deniedMedia");
        if(denied!=null)for(int i=0;i<denied.length();i++)if(permission.equals(denied.optString(i)))return false;
        return true;
    }
    JSONObject currentItem(long id){return rows.getItem(rows.index(id));}
    private boolean visibleAlbumItem(JSONObject item){
        if(item==null || item.optLong("id")<=0 || item.optBoolean("ad")
                || item.optBoolean("timed") || item.optBoolean("ephemeral")
                || item.optBoolean("spoiler") || item.optBoolean("pending")
                || item.optBoolean("failed"))return false;
        JSONObject media=item.optJSONObject("media");
        return media!=null && media.optLong("file")>0 &&
                ("photo".equals(media.optString("kind")) || "video".equals(media.optString("kind")));
    }
    JSONObject albumNeighbor(long mid,int direction){
        if(secret || protectedContent || Math.abs(direction)!=1)return null;
        int from=rows.index(mid);
        JSONObject item=rows.getItem(from);
        if(!visibleAlbumItem(item))return null;
        String album=item.optString("albumId","");
        if(album.isEmpty() || "0".equals(album))return null;
        for(int i=from+direction;i>=0 && i<rows.getCount();i+=direction){
            JSONObject next=rows.getItem(i);
            if(visibleAlbumItem(next) && album.equals(next.optString("albumId","")))return next;
        }
        return null;
    }
    boolean canShowPicture(long mid){
        JSONObject row=currentItem(mid);
        return !secret && !protectedContent && timer==0 && visibleAlbumItem(row)
                && row.optBoolean("picture") && "video".equals(row.optJSONObject("media").optString("kind"));
    }
    void afterExtraSend(){
        if(detached)host.cmd("latest");
        clearReply();
    }
    String destination(){return title.getText().toString();}
    boolean attachmentOptionsAllowed(){return !secret;}
    long attachmentGeneration(){return generation;}
    long attachmentTopic(){return topic;}
    boolean canPlayQueue(JSONObject queue){
        return !secret && !protectedContent && id==queue.optLong("chat")
                && generation==queue.optLong("generation");
    }
    long attachmentReply(){return replyId;}
    long catalogTopic(){return topic;}
    void openStickerCatalog(boolean emoji){
        if(!host.canAttach(this))return;
        if(stickerCatalog!=null)stickerCatalog.close();
        stickerCatalog=new StickerCatalog(host,this,emoji);
        stickerCatalog.open();
    }
    boolean canSelectCatalogItem(boolean emoji){
        return emoji?host.canAttach(this) && !composeHidden():canSendSticker();
    }
    void selectCatalogItem(JSONObject item,boolean emoji){
        if(!canSelectCatalogItem(emoji))return;
        if(emoji){
            String customId=item.optString("customId","");
            if(validCustomId(customId))insertEmoji(emojiFallback(item),customId);
        }else sendSticker(item);
    }
    private void sendSticker(JSONObject item){
        if(!canSendSticker() || item.optInt("file")<=0)return;
        host.cmd("sticker","chat",id,"file",item.optInt("file"),"width",item.optInt("width"),
            "height",item.optInt("height"),"emoji",item.optString("emoji"),"reply",replyId,
            "generation",generation,"topic",topic,"latest",detached,"replyToken",replyToken);
    }
    boolean sameAttachmentContext(long openedGeneration,long openedReply){
        return generation==openedGeneration && replyId==openedReply && host.canAttach(this);
    }
    void sendQuality(UploadFile upload,String caption){
        if(upload.duration<=0){
            sendFile(upload,caption,false,null);
            return;
        }
        host.cmd("video","chat",id,"file",upload.file.getAbsolutePath(),
            "width",upload.width,"height",upload.height,"duration",upload.duration,
            "caption",caption,"reply",replyId,"generation",generation,"latest",detached);
        afterUpload(null);
    }
    void sendFile(UploadFile upload,String caption,boolean silent,Long sendAt){
        host.cmd(upload.width>0?"photo":"file","chat",id,"file",upload.file.getAbsolutePath(),
            "width",upload.width,"height",upload.height,"caption",caption,"reply",replyId,
            "generation",generation,"latest",detached && sendAt==null,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    void sendVideoNote(UploadFile upload,boolean silent,Long sendAt){
        host.cmd("videoNote","chat",id,"file",upload.file.getAbsolutePath(),"duration",upload.duration,"length",upload.width,"reply",replyId,
            "generation",generation,"latest",detached && sendAt==null,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    private void afterUpload(Long sendAt){
        if(sendAt!=null)return; // Keep the reply until Telegram accepts the schedule.
        clearReply();
    }
    private void clearReply(){
        if(replyId!=0)draftChanged();
        reply.setVisibility(View.GONE);replyId=0;replyToken=0;
        if(editId!=0){
            editId=0;draft.setText(beforeEdit);draft.setSelection(draft.length());beforeEdit=null;
        }
    }
    private void pressBotKey(long message,long revision,int row,int column){
        if(!host.canAttach(this) || botKeyboard.getVisibility()!=View.VISIBLE || pending!=null || editId!=0
                || botKeyboard.message()!=message || botKeyboard.revision()!=revision)return;
        JSONObject key=botKeyboard.button(row,column);
        if(key!=null && "webApp".equals(key.optString("kind"))){
            mini.press("keyboard",message,revision,row,column,key);
            return;
        }
        botShare.pressed(message,revision,row,column,botKeyboard.shareKind(row,column));
        host.cmd("replyKeyboardPress","chat",id,"message",message,"generation",generation,
                "revision",revision,"row",row,"column",column);
    }

    boolean shareContext(int slot,int epoch,long account,long scope,long message,long revision,
                         int row,int column,String kind,long bot){
        return host.botShareScreen(this) && host.connectionScope(slot,epoch)
            && owner==account && account>0 && host.currentUser==account
            && roomSlot==slot && roomEpoch==epoch && chatBot && user==bot && bot>0
            && !secret && topic==0 && generation==scope && replyId==0 && editId==0
            && pending==null && uncertain==null && !selection.active() && !composeHidden()
            && botKeyboard.message()==message && message>0 && botKeyboard.revision()==revision
            && kind.equals(botKeyboard.shareKind(row,column)) && !kind.isEmpty();
    }

    long shareBotId(){return user;}
    void botShareEvent(JSONObject event){botShare.receive(event);}
    // TDLib groups permission to use inline bots with stickers and other messages.
    private boolean canUseInline(){return channel?inlinePost:allowSticker;}
    String inlineDestination(){return inlineChatTitle;}
    boolean inlineReady(JSONObject origin){
        JSONObject button=origin==null?null:origin.optJSONObject("button");
        boolean choose=button!=null && button.optBoolean("choose");
        return host.botLoginScreen(false) && !secret && (choose || canUseInline()) && !selection.active()
            && pending==null && uncertain==null && editId==0 && replyId==0
            && owner==host.currentUser && owner>0 && host.connectionScope(roomSlot,roomEpoch);
    }
    String inlineDraft(){return draft.getText().toString();}
    boolean inlineSourceCurrent(JSONObject source){return !protectedContent && InlineButtons.currentSwitch(rows,source);}
    boolean miniReady(){return chatBot && id>0 && user==id && topic==0 && !composeHidden() && inlineReady(null);}
    boolean miniSource(String kind,JSONObject source){
        if("menu".equals(kind))return botMiniMenu && source==null;
        if(source==null)return false;
        int r=source.optInt("row",-1),c=source.optInt("column",-1);
        long message=source.optLong("id");
        JSONObject original=source.optJSONObject("button");
        if(original==null || message<=0)return false;
        if("keyboard".equals(kind)){
            JSONObject now=botKeyboard.button(r,c);
            return botKeyboard.message()==message && botKeyboard.revision()==source.optLong("revision")
                && now!=null && now.optBoolean("enabled") && "webApp".equals(now.optString("kind"))
                && now.toString().equals(original.toString());
        }
        JSONObject item=currentItem(message);
        if(item==null || item.optBoolean("pending") || item.optBoolean("timed")
                || item.optBoolean("ephemeral") || item.optBoolean("spoiler"))return false;
        JSONArray keyboard=item.optJSONArray("inlineKeyboard");
        JSONArray line=keyboard==null?null:keyboard.optJSONArray(r);
        JSONObject now=line==null?null:line.optJSONObject(c);
        return "inline".equals(kind) && BotMini.inline(now) && now.toString().equals(original.toString());
    }
    void closeInline(){inlineSearch.close();mini.close();}
    private void toggleBotKeyboard(){
        if(botKeyboard.getVisibility()==View.VISIBLE){
            showBotKeyboard=botKeyboard.persistent();
            draft.requestFocus();
            host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(draft,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        }else{
            showBotKeyboard=true;
            host.hideKeyboard();
        }
        updateBotKeyboard();
    }
    void imeVisibility(boolean visible){
        if(visible && !botKeyboard.persistent())showBotKeyboard=false;
        updateBotKeyboard();
    }
    private void updateBotKeyboard(){
        boolean available=botKeyboard.message()!=0 && !composeHidden();
        boolean visible=available && showBotKeyboard && !host.imeVisible();
        botKeyboard.setVisibility(visible?View.VISIBLE:View.GONE);
        botToggle.setVisibility(available?View.VISIBLE:View.GONE);
        botToggle.setContentDescription(visible?Texts.get(R.string.ui_switch_to_android_keyboard):Texts.get(R.string.ui_show_bot_buttons));
        int width=page.getWidth()>0?page.getWidth():host.getResources().getDisplayMetrics().widthPixels;
        formatButton.setVisibility(available && width<ui.dp(400)?View.GONE:View.VISIBLE);
        String placeholder=visible?botKeyboard.placeholder():"";
        draft.setHint(placeholder.isEmpty()?(width<ui.dp(310)?Texts.get(R.string.ui_text):Texts.get(R.string.ui_message)):placeholder);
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
    boolean clearSelection(){return selection.clear();}
    boolean canShowChatPane(){
        return !secret && topic==0 && owner>0 && owner==host.currentUser
                && host.connectionScope(roomSlot,roomEpoch);
    }
    boolean preparePaneSwitch(){
        if(!canShowChatPane() || selection.active() || editId!=0 || pending!=null || host.voice.recording())return false;
        saveDraft();
        savePosition();
        return true;
    }
    boolean canShowSecret(long message){
        JSONObject row=currentItem(message);
        return secret && secretReady && host.showsConversation(this) && !host.audioBusy()
                && row!=null && row.optBoolean("ephemeral") && !row.optBoolean("pending")
                && !row.optString("secretMedia").isEmpty();
    }
    void closeSecret(){
        if(secretViewer!=null)secretViewer.dismiss();
    }
    void secretClosed(SecretMedia viewer){if(secretViewer==viewer)secretViewer=null;}
    void bindRoom(){
        if(secret || roomRequest!=0 || host.currentUser<=0)return;
        owner=host.currentUser;
        roomSlot=host.client.slot();
        roomEpoch=host.client.epoch();
        roomRequest=++nextRoomRequest;
        roomCommand("read",null);
        // A debounce or memory callback can run before the first account event.
        if(modified && (pending==null || editedWhileSending))saveDraft();
    }

    private void roomCommand(String action,JSONObject content){
        host.cmd("roomData","action",action,"chat",id,"topic",topic,"request",roomRequest,
                "owner",owner,"slot",roomSlot,"epoch",roomEpoch,"draft",content,"revision",pendingSave,
                "afterToken",editedWhileSending && pending!=null?token:0);
    }

    private void draftChanged(){
        if(secret || editId!=0)return;
        if(!loaded)changedBeforeRead=true;
        if(pending!=null)editedWhileSending=true;
        if(draft.length()==0)restoredMarkdown=null;
        modified=true;
        pendingSave=0;
        retriedSave=false;
        host.main.removeCallbacks(saveLater);
        host.main.postDelayed(saveLater,350);
    }

    void saveDraft(){
        host.main.removeCallbacks(saveLater);
        if(!modified || pendingSave!=0 || editId!=0 || roomRequest==0 || owner!=host.currentUser)return;
        pendingSave=++nextSave;
        roomCommand("save",snapshot(draft.getText().toString(),customSpans()));
    }

    private JSONObject snapshot(String text,JSONArray custom){
        return Native.obj("text",text,"reply",replyId,
                "customEmoji",custom,"markdown",usesMarkdown());
    }

    private void roomData(JSONObject event){
        if(roomRequest==0 || roomRequest!=event.optLong("request") || owner!=event.optLong("owner")
                || owner!=host.currentUser || topic!=event.optLong("topic")
                || !host.connectionScope(roomSlot,roomEpoch))return;
        if("save".equals(event.optString("action"))){
            if(pendingSave==0 || event.optLong("revision")!=pendingSave)return;
            pendingSave=0;
            if(!event.optBoolean("error")){
                modified=false;
                retriedSave=false;
                return;
            }
            if(!retriedSave){
                retriedSave=true;
                host.main.postDelayed(saveLater,1000);
                return;
            }
        }
        if(event.optBoolean("error")){
            host.notice(Texts.get(event.optBoolean("draftSaved")?R.string.ui_not_sent_2:R.string.room_save_error));
            return;
        }
        JSONObject next=event.optJSONObject("uncertain");
        boolean resolving=uncertain!=null && (next==null ||
                uncertain.optLong("pendingId")!=next.optLong("pendingId") || uncertain.optLong("token")!=next.optLong("token"));
        if(uncertain==null || resolving || next!=null && uncertain.optBoolean("rejected")!=next.optBoolean("rejected")){
            closeSendReview();
            uncertain=next;
        }
        boolean waiting=event.optBoolean("waiting");
        recover.setVisibility(uncertain!=null && pending==null?View.VISIBLE:View.GONE);
        recover.setEnabled(!waiting);
        recover.setText(Texts.get(waiting?R.string.room_waiting:R.string.room_review));
        if(loaded && !resolving)return;
        if(!loaded){
            positionId=event.optLong("message");
            positionOffset=event.optInt("offset");
            resumeReading.setVisibility(positionId>0?View.VISIBLE:View.GONE);
        }
        loaded=true;
        JSONObject saved=event.optJSONObject("draft");
        if(saved==null || modified || changedBeforeRead && !resolving || draft.length()!=0
                || editId!=0 || replyId!=0 || pending!=null)return;
        restoring=true;
        try{
            restoredMarkdown=saved.optBoolean("markdown",host.markdown());
            draft.setText(saved.optString("text"));
            restoreEmojiSpans(saved.optJSONArray("customEmoji"),true);
            long target=saved.optLong("reply");
            if(target>0)setReply(target,currentItem(target));
            draft.setSelection(draft.length());
        }finally{restoring=false;}
    }

    private void resumeReading(){
        if(!host.showsConversation(this) || selection.active() || positionId<=0 ||
                !host.connectionScope(roomSlot,roomEpoch) || owner!=host.currentUser)return;
        closeSearchPanels();
        host.main.removeCallbacks(checkVisible);
        requestedPosition=positionId;
        host.cmd("resumeReading","chat",id,"topic",topic,"generation",generation,"id",positionId);
    }

    private void savePosition(){
        if(secret || roomRequest==0 || owner!=host.currentUser || list.getChildCount()==0 ||
                !scrolled && positionId!=0)return;
        boolean bottom=!detached && list.getLastVisiblePosition()>=rows.getCount();
        long message=0;
        int offset=0;
        if(!bottom){
            int first=list.getFirstVisiblePosition();
            for(int p=Math.max(first,1);p<=list.getLastVisiblePosition();p++){
                JSONObject row=rows.getItem(p-1);
                View view=list.getChildAt(p-first);
                if(row==null || view==null || view.getBottom()<=0 || row.optBoolean("ad")
                        || row.optBoolean("pending") || row.optBoolean("timed") || row.optBoolean("ephemeral")
                        || row.optLong("id")<=0)continue;
                message=row.optLong("id");
                offset=Math.min(0,Math.round((view.getTop()-list.getPaddingTop())/host.getResources().getDisplayMetrics().density));
                break;
            }
            if(message==0)return;
        }
        if(positionId==message && positionOffset==offset)return;
        positionId=message;
        positionOffset=offset;
        resumeReading.setVisibility(View.GONE);
        host.cmd("roomData","action","position","request",roomRequest,"owner",owner,"chat",id,"topic",topic,
                "slot",roomSlot,"epoch",roomEpoch,"message",message,"offset",offset);
    }

    private boolean canRestore(){
        return draft.length()==0 && editId==0 && replyId==0 && pending==null;
    }

    private void reviewSend(){
        JSONObject held=uncertain;
        if(held==null || !recover.isEnabled() || !host.showsConversation(this))return;
        String message=Texts.get(held.optBoolean("rejected")?R.string.room_rejected:R.string.room_unknown);
        String text=held.optString("text");
        if(!text.isEmpty())message+="\n\n"+(text.length()>240?text.substring(0,240)+"…":text);
        if(!canRestore())message+="\n\n"+Texts.get(R.string.room_occupied);
        AlertDialog.Builder confirm=Dialogs.alert(host).setTitle(Texts.get(R.string.room_review))
                .setMessage(message).setNegativeButton(Texts.get(R.string.ui_cancel),null)
                .setNeutralButton(Texts.get(R.string.room_discard),(d,i)->resolveSend(held,false));
        if(canRestore())confirm.setPositiveButton(Texts.get(R.string.room_restore),(d,i)->resolveSend(held,true));
        closeSendReview();
        sendReview=confirm.show();
        sendReview.setOnDismissListener(dialog->{if(sendReview==dialog)sendReview=null;});
    }

    private void closeSendReview(){
        if(sendReview!=null)sendReview.dismiss();
        sendReview=null;
    }

    private void resolveSend(JSONObject held,boolean restore){
        if(uncertain!=held || restore && !canRestore() || !host.showsConversation(this)
                || !host.connectionScope(roomSlot,roomEpoch) || owner!=host.currentUser)return;
        saveDraft();
        host.cmd("roomData","action","resolve","request",roomRequest,"owner",owner,"chat",id,"topic",topic,
                "slot",roomSlot,"epoch",roomEpoch,"token",held.optLong("token"),
                "pendingId",held.optLong("pendingId"),"restore",restore);
    }

    void pause(){
        closePaidReaction();
        closeInline();
        host.botLogin.close();
        botShare.close();
        rows.scrolling(false);
        rows.resetTap();
        host.chatAlerts.close();
        closeSendReview();
        savePosition();
        saveDraft();
        // A final delivery (including a failure) can arrive with no attached activity.
        roomRequest=0;
        pendingSave=0;
        closeSecret();
        if(stickerCatalog!=null){stickerCatalog.close();stickerCatalog=null;}
        selection.reset();
        actionToken++;
        scheduled.close();
        closeSearchPanels();
        deleteToken++;
        host.main.removeCallbacks(checkVisible);
        host.main.removeCallbacks(endTyping);
        typing(false);
    }
    private void insertEmoji(String value,String customId){
        Editable text=draft.getText();
        int a=Math.max(0,Math.min(draft.getSelectionStart(),draft.getSelectionEnd()));
        int b=Math.max(a,Math.max(draft.getSelectionStart(),draft.getSelectionEnd()));
        text.replace(a,b,value);
        if(customId!=null)text.setSpan(new CustomEmoji(draft,customId,value),a,a+value.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        draft.setSelection(a+value.length());draft.requestFocus();
    }
    private void emojiPicker(){
        String[] choices={"😀","😂","🥰","😍","😊","😉","😭","😎","🤔","😮","😢","😡","👍","👎","👏","🙏","❤️","🔥","🎉","✨",Texts.get(R.string.ui_custom_emoji_sets)};
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_select_emoji)).setItems(choices,(d,i)->{
            if(i==choices.length-1)openStickerCatalog(true);else insertEmoji(choices[i],null);
        }).show();
    }

    private void showCustomEmoji(JSONArray items){
        BaseAdapter adapter=new BaseAdapter(){
            @Override public int getCount(){return items.length();}
            @Override public JSONObject getItem(int position){return items.optJSONObject(position);}
            @Override public long getItemId(int position){return position;}
            @Override public View getView(int position,View convert,ViewGroup parent){
                TextView row=convert instanceof TextView ? (TextView)convert : ui.text("",24,ui.ink,false);
                ui.pad(row,24,10);
                row.setMinHeight(ui.dp(48));
                JSONObject item=getItem(position);
                String fallback=emojiFallback(item);
                SpannableString visual=new SpannableString(fallback);
                String customId=item.optString("customId","");
                if(validCustomId(customId)){
                    visual.setSpan(new RichText.EmojiImage(row,customId),0,visual.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                row.setText(visual);
                row.setContentDescription(Texts.get(R.string.ui_emoji)+fallback+" · "+(position+1));
                return row;
            }
        };
        long openedGeneration=generation;
        Dialogs.alert(host).setTitle(Texts.get(R.string.ui_select_emoji)).setAdapter(adapter,(dialog,index)->{
            if(generation!=openedGeneration || !host.canAttach(this))return;
            JSONObject item=items.optJSONObject(index);
            String customId=item.optString("customId","");
            if(validCustomId(customId))insertEmoji(emojiFallback(item),customId);
            else host.notice(Texts.get(R.string.ui_emoji_unavailable));
        }).show();
    }

    private static String emojiFallback(JSONObject item){
        String text=item.optString("emoji","");
        return text.isEmpty()?"✨":text;
    }

    private static boolean validCustomId(String value){
        return !value.isEmpty() && !value.equals("null") && !value.equals("0");
    }
    private boolean sendOptions(){
        if(!action.isLongClickable() || pending!=null || !host.canAttach(this))return false;
        String text=draft.getText().toString();
        if(text.trim().isEmpty())return false;
        long reply=replyId;
        long openedGeneration=generation;
        SchedulePicker.options(host,()->generation==openedGeneration && sameDraft(text,reply),this::send);
        return true;
    }

    private boolean sameDraft(String text,long reply){
        return !composeHidden() && host.canAttach(this) && pending==null && editId==0 && replyId==reply && text.contentEquals(draft.getText());
    }

    private boolean usesMarkdown(){return restoredMarkdown!=null && editId==0?restoredMarkdown:host.markdown();}

    private JSONArray customSpans(){
        JSONArray custom=new JSONArray();
        Editable editable=draft.getText();
        for(CustomEmoji span:editable.getSpans(0,editable.length(),CustomEmoji.class)){
            int start=editable.getSpanStart(span), end=editable.getSpanEnd(span);
            if(start<0 || end<=start || !editable.subSequence(start,end).toString().equals(span.fallback))continue;
            custom.put(Native.obj("offset",start,"length",end-start,"id",span.id));
        }
        return custom;
    }

    private void send(boolean silent,Long sendAt){
        if(draft.length()==0){if(editId==0)host.microphone(0);else host.notice(Texts.get(R.string.ui_enter_text));return;}
        String text=draft.getText().toString();
        if(text.trim().isEmpty() || pending!=null)return;
        if(editId==0 && !secret && (roomRequest==0 || owner!=host.currentUser ||
                !host.connectionScope(roomSlot,roomEpoch))){
            host.notice(Texts.get(R.string.room_wait_profile));
            return;
        }
        if(editId==0 && uncertain!=null){
            if(recover.isEnabled())reviewSend();
            else host.notice(Texts.get(R.string.room_waiting));
            return;
        }
        pending=text;
        editedWhileSending=false;
        token=++nextSendToken;
        action.setEnabled(false);
        JSONArray custom=customSpans();
        if(editId!=0){
            draft.setEnabled(false);reply.setEnabled(false);
            host.cmd("edit","chat",id,"id",editId,"text",text,"customEmoji",custom,"token",token,
                "generation",generation);
        }else{
            JSONObject local=null;
            if(!secret){
                host.main.removeCallbacks(saveLater);
                modified=false;
                pendingSave=0;
                local=Native.obj("action","sending","request",roomRequest,"slot",roomSlot,"owner",owner,
                        "epoch",roomEpoch,"chat",id,"topic",topic,"token",token,"draft",snapshot(text,custom));
            }
            host.cmd("text","chat",id,"text",text,"customEmoji",custom,"reply",replyId,"token",token,
                "generation",generation,"latest",detached && sendAt==null,"silent",silent,"sendAt",sendAt,
                "markdown",usesMarkdown(),"local",local);
        }
        typing(false);
    }
    void sendVoice(File file,int seconds,boolean silent,Long sendAt){
        host.cmd("voice","chat",id,"file",file.getAbsolutePath(),"duration",seconds,"reply",replyId,
            "generation",generation,"latest",detached && sendAt==null,"silent",silent,"sendAt",sendAt);
        afterUpload(sendAt);
    }
    private void navigate(String command){
        if(!host.showsConversation(this) || selection.active())return;
        host.main.removeCallbacks(checkVisible);
        host.cmd(command,"chat",id,"generation",generation,"topic",topic);
    }

    private void updateNavigation(JSONObject event,int count){
        boolean loading=event.optBoolean("loading");
        boolean more=event.optBoolean("newer");
        if(more!=(newer.getVisibility()==View.VISIBLE)){
            newer.setVisibility(more?View.VISIBLE:View.GONE);
            if(more)list.addFooterView(newer,null,false);
            else list.removeFooterView(newer);
        }
        newer.setEnabled(!loading);
        unread.setVisibility(count>0?View.VISIBLE:View.GONE);
        unread.setEnabled(!loading);
        if(count>0){
            unread.setText(Texts.get(R.string.ui_unread)+(count>999?"999+":count));
            unread.setContentDescription(Texts.get(R.string.ui_jump_to_first_unread_message_remaining)+count);
        }
        latest.setText(count>0?Texts.get(R.string.ui_go_to_end):Texts.get(R.string.ui_go_to_new_messages));
        latest.setVisibility(detached?View.VISIBLE:View.GONE);
    }

    private void scheduleRead(){
        host.main.removeCallbacks(checkVisible);
        host.main.postDelayed(checkVisible,180);
    }
    private void visible(){
        if(!host.showsConversation(this) || !list.isShown() || !list.hasWindowFocus())return;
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
        host.cmd("seen","chat",id,"generation",generation,"topic",topic,
                "page",historyPage,"ids",ids);
    }

    void render(JSONObject e){
        JSONObject chat=e.optJSONObject("chat");
        chatBot=chat.optBoolean("bot");
        botMiniMenu=chat.optBoolean("botMiniMenu");
        title.setText(chat.optString("title"));
        inlineChatTitle=chat.optString("inlineChatTitle",chat.optString("title"));
        inlinePost=chat.optBoolean("inlinePost");
        portrait.bind(chat);
        rows.readOutbox=chat.optLong("outbox");
        protectedContent=chat.optBoolean("protected");
        boolean writable=chat.optBoolean("write");
        if(callButton!=null)callButton.setVisibility(chat.has("bot")&&!chat.optBoolean("bot")?View.VISIBLE:View.GONE);
        timer=chat.optInt("timer");
        if(secret){
            keyHash=e.optString("keyHash","");
            String state=e.optString("secretState");
            boolean ready="secretChatStateReady".equals(state);
            secretReady=ready && chat.optInt("secret")!=0;
            writable&=ready;
            subtitle=ready?Texts.get(R.string.ui_secret_chat):"secretChatStateClosed".equals(state)?Texts.get(R.string.ui_chat_closed):Texts.get(R.string.ui_waiting_for_confirmation);
        }else subtitle=chat.optBoolean("channel")?Texts.get(R.string.ui_channel_2):chat.optBoolean("bot")?Texts.get(R.string.ui_bot):user!=0?Texts.get(R.string.ui_direct_messages):Texts.get(R.string.ui_group_2);
        if(e.optBoolean("loading") && rows.getCount()==0)subtitle=Texts.get(R.string.ui_loading);
        status.setText(subtitle);
        compose.setVisibility(writable?View.VISIBLE:View.GONE);
        mediaOnly=writable || secret || channel?null:chat.optJSONObject("mediaOnly");
        allowPhoto=allowed(chat,"photo","can_send_photos");
        allowVideo=allowed(chat,"video","can_send_videos");
        allowFile=allowed(chat,"file","can_send_documents");
        allowVoice=allowed(chat,"voice","can_send_voice_notes");
        allowVideoNote=allowed(chat,"videoNote","can_send_video_notes");
        allowSticker=allowed(chat,"sticker","can_send_other_messages");
        allowPoll=!secret && allowed(chat,"poll","can_send_polls") && !chat.optBoolean("direct")
            && (user==0 || chat.optBoolean("bot") || chat.optBoolean("saved"));
        mediaOnlyButton.setVisibility(mediaOnly!=null?View.VISIBLE:View.GONE);
        int start=list.getFirstVisiblePosition();
        int anchorIndex=Math.max(1,start);
        View anchorView=list.getChildAt(anchorIndex-start);
        long anchor=rows.getCount()>=anchorIndex?rows.getItemId(anchorIndex-1):0;
        int offset=anchorView==null?0:anchorView.getTop();
        boolean bottom=rows.getCount()==0 || generation!=e.optLong("generation") ||
                (!detached && list.getLastVisiblePosition()>=rows.getCount() && start>0);
        long updatedGeneration=e.optLong("generation");
        topic=e.optLong("topic");
        historyPage=e.optLong("page");
        long focusId=e.optLong("focus");
        if(generation!=updatedGeneration){lastUnreadPage=-1;rows.unreadStart=0;}
        if(focusId>0 && e.optBoolean("unreadFocus")){
            // Native replays the cached screen on resume. Keep the current reading position.
            if(lastUnreadPage==historyPage)focusId=0;
            else {lastUnreadPage=historyPage;rows.unreadStart=focusId;}
        }
        if(focusId!=0 || generation!=updatedGeneration)rows.focus(focusId,list);
        if(generation!=updatedGeneration){
            closePaidReaction();
            reactionToken++;deleteToken++;scheduled.close();closeSearchPanels();
            if(stickerCatalog!=null){stickerCatalog.close();stickerCatalog=null;}
        }
        generation=updatedGeneration;
        topic=e.optLong("topic");
        long keyboardMessage=botKeyboard.message();
        botKeyboard.bind(e.optJSONObject("replyKeyboard"));
        botShare.validate();
        if(keyboardMessage!=botKeyboard.message())showBotKeyboard=true;
        updateBotKeyboard();
        detached=e.optBoolean("detached");
        older.setVisibility(e.optBoolean("older")&&!e.optBoolean("loading")?View.VISIBLE:View.GONE);
        updateNavigation(e,chat.optInt("unread"));
        rows.set(e.optJSONArray("items"));
        if(paidReaction!=null)paidReaction.validate();
        host.botLogin.validate();
        bindRoom();
        if(secretViewer!=null)secretViewer.validate();
        host.checkMedia(this);
        host.attachments.documentChanged(this);
        selection.render(generation,chat);
        inlineSearch.validate();
        mini.validate();
        int focus=focusId>0?rows.index(focusId):-1;
        int found=rows.index(anchor);
        if(focus>=0 && focusId==requestedPosition && !e.optBoolean("unreadFocus")){
            resumeReading.setVisibility(View.GONE);
            requestedPosition=0;
            scrolled=true;
            int y=ui.dp(positionOffset);
            long page=historyPage,scope=generation,target=focusId;
            list.setSelectionFromTop(focus+1,y);
            // Removing the resume button changes the list height on the next layout.
            list.post(()->{
                if(host.showsConversation(this) && generation==scope && historyPage==page && rows.index(target)==focus)
                    list.setSelectionFromTop(focus+1,y);
            });
        }
        else if(focus>=0)list.setSelectionFromTop(focus+1,ui.dp(60));
        else if(bottom && !detached)list.setSelection(rows.getCount());
        else if(found>=0)list.setSelectionFromTop(found+1,offset);
        scheduleRead();
    }

    void event(JSONObject e){
        switch(e.optString("event")){
            case "botInline":inlineSearch.event(e);break;
            case "botMini":mini.event(e);break;
            case "roomData":roomData(e);break;
            case "secretMedia":if(secretViewer!=null)secretViewer.event(e);break;
            case "stickerCatalog":if(stickerCatalog!=null)stickerCatalog.event(e);break;
            case "selectionDeleteChoices":case "selectionResult":selection.event(e);break;
            case "chatSearch":if(search!=null)search.event(e);break;
            case "sharedMedia":if(sharedMedia!=null)sharedMedia.event(e);break;
            case "scheduledList":case "scheduledCancelResult":case "scheduledMoveResult":scheduled.event(e);break;
            case "scheduledUploadResult":
                if(e.optLong("generation")!=generation)return;
                if(e.optBoolean("ok") && !e.isNull("reply") && replyId==e.optLong("reply")
                        && replyId!=0 && editId==0)clearReply();
                host.notice(e.optBoolean("ok")?Texts.get(R.string.ui_scheduled_for)+SchedulePicker.label(host,e.optLong("sendAt"))
                    :Texts.get(R.string.ui_couldnt_schedule_the_attachment));
                break;
            case "deleteChoices":deleteChoices(e);break;
            case "paidReaction":if(paidReaction!=null)paidReaction.event(e);break;
            case "reactionPeople":showReactionPeople(e);break;
            case "reactionChoices":
                if(e.optLong("token")!=reactionToken || e.optLong("generation")!=generation)return;
                int reactionIndex=rows.index(e.optLong("message"));
                if(reactionIndex<0)return;
                long reactionMessage=e.optLong("message"), reactionGeneration=generation, requestToken=reactionToken;
                Reactions.show(host,e.optJSONObject("available"),rows.getItem(reactionIndex).optJSONArray("reactions"),(type,remove)->{
                    if(requestToken!=reactionToken || reactionGeneration!=generation || rows.index(reactionMessage)<0)return;
                    host.cmd("reaction","chat",id,"id",reactionMessage,"generation",reactionGeneration,"reaction",type,"remove",remove);
                },paidEligible(reactionMessage,reactionGeneration,owner,roomSlot,roomEpoch)
                    ?()->{if(requestToken==reactionToken)startPaidReaction(reactionMessage,reactionGeneration);}:null);break;
            case "forwardChoices":forwardChoices(e);break;
            case "inlineAnswer":
                if(e.has("copy") && !cardsExportAllowed())break;
                if(e.optLong("generation")==generation && host.showsConversation(this))InlineButtons.answer(host,list,rows,e);
                break;
            case "forwardResult":host.notice(e.optBoolean("ok")?Texts.get(R.string.ui_message_queued_for_forwarding):Texts.get(R.string.ui_couldnt_forward_the_message));break;
            case "copied":
                if(!cardsExportAllowed() || !host.showsConversation(this))break;
                host.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(
                    android.content.ClipData.newPlainText("Rusticsgram",e.optString("text")));
                if(android.os.Build.VERSION.SDK_INT<33)host.notice(Texts.get(R.string.ui_copied));
                break;
            case "typing":
                host.main.removeCallbacks(endTyping);
                status.setText(e.optBoolean("active")?Texts.get(R.string.ui_typing):subtitle);
                host.main.postDelayed(endTyping,5500);break;
            case "stickerSent":
                // A send from search can be acknowledged before the new timeline is rendered.
                if(e.optLong("topic")==topic && (e.optLong("generation")==generation || e.optLong("origin")==generation)
                        && replyToken!=0 && e.optLong("replyToken")==replyToken
                        && e.optLong("reply")==replyId && editId==0)clearReply();
                break;
            case "sent":
                if(pending==null || token!=e.optLong("token"))return;
                long sendAt=e.optLong("sendAt");
                if(e.optBoolean("ok")){
                    if(!editedWhileSending && draft.getText().toString().equals(pending))draft.setText("");
                    clearReply();
                    if(sendAt!=0)host.notice(Texts.get(R.string.ui_scheduled_for)+SchedulePicker.label(host,sendAt));
                    else if(!detached)list.setSelection(rows.getCount());
                }else if(sendAt!=0)host.notice(Texts.get(R.string.ui_couldnt_schedule_message));
                draft.setEnabled(true);reply.setEnabled(true);
                pending=null;
                // Resume autosave if neither the outgoing copy nor the draft was written.
                if(!e.optBoolean("ok") && e.optBoolean("needsDraftSave") && !editedWhileSending)draftChanged();
                action.setEnabled(true);break;
            case "emojiSets":
                if(e.optLong("generation")!=generation)return;
                JSONArray emojiSets=e.optJSONArray("items");
                if(emojiSets==null || emojiSets.length()==0){host.notice(Texts.get(R.string.ui_no_sticker_packs_installed));return;}
                String[] emojiSetLabels=new String[emojiSets.length()];
                for(int i=0;i<emojiSets.length();i++)emojiSetLabels[i]=emojiSets.optJSONObject(i).optString("title");
                long emojiGeneration=generation;
                Dialogs.alert(host).setTitle(Texts.get(R.string.ui_emoji_sets)).setItems(emojiSetLabels,(d,i)->{
                    if(generation!=emojiGeneration || !host.canAttach(this))return;
                    host.cmd("emojiSet","chat",id,"set",emojiSets.optJSONObject(i).optString("id"));
                }).show();
                break;
            case "emojiSet":
                if(e.optLong("generation")!=generation)return;
                JSONArray emojiItems=e.optJSONArray("items");
                if(emojiItems==null || emojiItems.length()==0){host.notice(Texts.get(R.string.ui_no_emoji_in_this_pack));return;}
                showCustomEmoji(emojiItems);
                break;
            case "stickerSets":
                if(e.optLong("generation")!=generation)return;
                JSONArray sets=e.optJSONArray("items");
                if(sets==null || sets.length()==0){host.notice(Texts.get(R.string.ui_no_installed_sticker_sets));return;}
                String[] setLabels=new String[sets.length()];
                for(int i=0;i<sets.length();i++)setLabels[i]=sets.optJSONObject(i).optString("title");
                long setGeneration=generation;
                Dialogs.alert(host).setTitle(Texts.get(R.string.ui_sticker_packs)).setItems(setLabels,(d,i)->{
                    if(generation!=setGeneration || !host.canAttach(this))return;
                    host.cmd("stickerSet","chat",id,"set",sets.optJSONObject(i).optString("id"));
                }).show();
                break;
            case "stickers":
                if(e.optLong("generation")!=generation)return;
                JSONArray items=e.optJSONArray("items");
                if(items.length()==0){host.notice(Texts.get(R.string.ui_no_recent_stickers));return;}
                String[] labels=new String[items.length()];
                for(int i=0;i<items.length();i++){
                    JSONObject s=items.optJSONObject(i);
                    labels[i]=s.optString("emoji")+"   "+(s.optBoolean("animated")?Texts.get(R.string.ui_animated_sticker):Texts.get(R.string.ui_sticker))+"  "+(i+1);
                }
                long stickerGeneration=generation;
                Dialogs.alert(host).setTitle(Texts.get(R.string.ui_send_sticker)).setItems(labels,(d,i)->{
                    if(generation==stickerGeneration)sendSticker(items.optJSONObject(i));
                }).show();
        }
    }
}
