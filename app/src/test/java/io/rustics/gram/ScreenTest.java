package io.rustics.gram;

import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.TimeZone;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.util.DataSource;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class ScreenTest {
    public static class OfflineActivity extends MainActivity {
        int uploads;
        JSONObject submitted;
        JSONObject lastComment;
        JSONObject lastDeleteChoices;
        JSONObject lastDelete;
        JSONObject lastInline;
        JSONObject lastBotKey;
        JSONObject lastText;
        JSONObject scheduledList, scheduledCancel, rescheduled;
        boolean noPhotoPicker;
        @Override public void startActivityForResult(android.content.Intent intent,int request){
            if(noPhotoPicker && android.provider.MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())){
                throw new android.content.ActivityNotFoundException();
            }
            super.startActivityForResult(intent,request);
        }
        @Override void cmd(String command,Object... fields){
            if(command.equals("file") || command.equals("photo") || command.equals("videoNote") || command.equals("voice") || command.equals("postStory")){
                uploads++;
                submitted=obj(fields);
            }else if(command.startsWith("comment")){
                lastComment=obj(fields);
            }else if(command.equals("deleteChoices")){
                lastDeleteChoices=obj(fields);
            }else if(command.equals("deleteMessage")){
                lastDelete=obj(fields);
            }else if(command.equals("inlineButton")){
                lastInline=obj(fields);
            }else if(command.equals("replyKeyboardPress")){
                lastBotKey=obj(fields);
            }else if(command.equals("scheduledList")){
                scheduledList=obj(fields);
            }else if(command.equals("cancelScheduled")){
                scheduledCancel=obj(fields);
            }else if(command.equals("reschedule")){
                rescheduled=obj(fields);
            }else if(command.equals("text")){
                lastText=obj(fields);
                super.cmd(command,fields);
            }else super.cmd(command,fields);
        }
        @Override void connect(){
            ReflectionHelpers.setField(client,"started",true);
            client.attach(this);
            onEvent(obj("event","auth","stage","WaitPhoneNumber"));
        }
    }
    @Test public void connectionRestoredRetriesVisiblePhotosAfterTimeout(){
        Portrait view=new Portrait(activity.ui,false);
        view.bind(obj("id",1,"title","Тест","avatarFile",77));
        ReflectionHelpers.setField(view,"retried",true);
        String key=ReflectionHelpers.getField(view,"key");
        java.util.Map<String,Long> failures=ReflectionHelpers.getStaticField(Portrait.class,"failed");
        failures.put(key,Long.MAX_VALUE);
        activity.onEvent(obj("event","connection","state","connectionStateReady"));
        assertFalse(failures.containsKey(key));
        assertEquals(Boolean.FALSE,ReflectionHelpers.getField(view,"retried"));
    }
    @Test public void recycledAvatarClearsOldFaceAndIgnoresLateResponse(){
        Portrait view=new Portrait(activity.ui,false);
        view.bind(obj("id",77,"title","Вера Лис","avatarFile",3));
        String old=ReflectionHelpers.getField(view,"key");
        ReflectionHelpers.setField(view,"bitmap",android.graphics.Bitmap.createBitmap(8,8,android.graphics.Bitmap.Config.ARGB_8888));
        view.bind(obj("id",77,"title","Вера Лис","avatarFile",4));
        assertNull(ReflectionHelpers.getField(view,"bitmap"));
        assertNotEquals(old,ReflectionHelpers.getField(view,"key"));
        view.bind(obj("id",55,"title","Лена","avatarFile",0));
        Portrait.deliver(obj("id",77,"file",3,"token",0,"path",""));
        assertEquals("Л",view.getText().toString());
        assertNull(ReflectionHelpers.getField(view,"bitmap"));
    }
    @Test public void lateThumbnailCannotRefillCacheAfterAccountReset() throws Exception {
        Portrait view=new Portrait(activity.ui,true);
        android.graphics.Bitmap image=android.graphics.Bitmap.createBitmap(8,8,android.graphics.Bitmap.Config.ARGB_8888);
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,data));
        String thumb=android.util.Base64.encodeToString(data.toByteArray(),android.util.Base64.NO_WRAP);
        JSONObject item=obj("id",1,"thumb",thumb);
        android.util.LruCache<String,android.graphics.Bitmap> cache=ReflectionHelpers.getStaticField(Portrait.class,"images");
        Portrait.reset();
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        Media.DECODER.execute(()->{
            try{release.await(5,java.util.concurrent.TimeUnit.SECONDS);}
            catch(InterruptedException e){Thread.currentThread().interrupt();}
        });
        try{
            view.bind(item);
            Portrait.reset();
        }finally{release.countDown();}
        Media.DECODER.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
        assertNull(cache.get(thumb));
        assertNull(ReflectionHelpers.getField(view,"bitmap"));
        view.bind(item);
        Media.DECODER.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
        assertNotNull(cache.get(thumb));
        assertNotNull(ReflectionHelpers.getField(view,"bitmap"));
        view.clearThumbnail();
        assertNull(ReflectionHelpers.getField(view,"bitmap"));
        assertEquals("",ReflectionHelpers.getField(view,"key"));
    }

    @Test public void partialInboxDoesNotClaimEverythingIsRead(){
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONArray chats=new JSONArray().put(obj("id",9,"title","Никита","unread",0));
        activity.onEvent(obj("event","chats","items",chats,"query","","more",true));
        activity.chooseChatFilter();
        android.app.AlertDialog filter=ShadowAlertDialog.getLatestAlertDialog();
        filter.getListView().performItemClick(null,1,1);
        assertEquals(View.VISIBLE,label("Среди загруженных чатов нет непрочитанных").getVisibility());
        View more=ReflectionHelpers.getField(activity,"more");
        assertEquals(View.VISIBLE,more.getVisibility());
    }
    @Test public void narrowRowReservesSpaceForTitleAndMessage(){
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",9,"title","Никита","text","Привет","date",50,"unread",1200);
        activity.onEvent(obj("event","chats","items",new JSONArray().put(chat),"query",""));
        ListView list=first(ListView.class);
        View row=list.getAdapter().getView(0,null,list);
        row.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        TextView title=ReflectionHelpers.getField(row.getTag(),"title");
        TextView preview=ReflectionHelpers.getField(row.getTag(),"preview");
        assertTrue(title.getMeasuredWidth()>90);
        assertTrue(preview.getMeasuredWidth()>90);
        assertTrue(label("Все").getPaddingLeft()>0);
    }

    @Test @Config(qualifiers="w320dp-h568dp-mdpi")
    public void messageBubblesMeasureTheWholeTextBeforePositioningTheTimestamp(){
        Ui.Rows rows=activity.ui.new Rows(true);
        ListView parent=new ListView(activity);
        View row=null;
        String text="Проверяем, что сообщение переносится по ширине пузыря. ".repeat(6)+"\nПоследняя строка";
        for(boolean outgoing:new boolean[]{false,true}){
            for(String value:new String[]{"Да",text}){
                JSONObject message=obj("id",9,"text",value,"out",outgoing,"date",1000);
                rows.set(new JSONArray().put(message));
                row=rows.getView(0,row,parent);
                row.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                row.layout(0,0,row.getMeasuredWidth(),row.getMeasuredHeight());
                TextView preview=ReflectionHelpers.getField(row.getTag(),"preview");
                LinearLayout bubble=ReflectionHelpers.getField(row.getTag(),"body");
                assertTrue(bubble.getLeft()>=0 && bubble.getRight()<=320);
                if(value.equals(text)){
                    assertTrue("Long message width: "+preview.getWidth(),preview.getWidth()>=220);
                    assertTrue(preview.getLineCount()>1);
                }else assertTrue("Short message should stay compact",bubble.getWidth()<180);
                assertEquals(value.length(),preview.getLayout().getLineEnd(preview.getLineCount()-1));
                assertTrue(preview.getHeight()>=preview.getLayout().getHeight());
                assertTrue(preview.getBottom()<=bubble.getHeight()-bubble.getPaddingBottom());
            }
        }
    }

    @Test public void audioPlaybackCanPauseResumeAndClose() throws Exception {
        java.io.File file=java.io.File.createTempFile("track",".ogg",activity.getCacheDir());
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.getAbsolutePath()),
                new ShadowMediaPlayer.MediaInfo(60000,0));
        Media media=new Media(activity,Assert::fail);
        int[] displayed={0};
        try {
            media.show("audio",file.getAbsolutePath(),"Подпись","Запись","Автор",()->displayed[0]++);
            ShadowLooper.idleMainLooper();
            android.media.MediaPlayer player=ReflectionHelpers.getField(media,"player");
            Object controls=ReflectionHelpers.getField(media,"music");
            Button toggle=ReflectionHelpers.getField(controls,"toggle");
            SeekBar progress=ReflectionHelpers.getField(controls,"position");
            assertTrue(player.isPlaying());
            assertTrue(progress.isEnabled());
            assertEquals(60000,progress.getMax());
            toggle.performClick();
            assertFalse(player.isPlaying());
            toggle.performClick();
            assertTrue(player.isPlaying());
            assertEquals(1,displayed[0]);
        } finally {
            media.close();
            file.delete();
        }
        ShadowLooper.idleMainLooper();
        assertNull(ReflectionHelpers.getField(media,"player"));
        assertNull(ReflectionHelpers.getField(media,"music"));
    }

    @Test public void customReactionImagesKeepTheirIdsAndClearOnReuse(){
        String first="5700000000000000001",second="5700000000000000002";
        JSONObject custom=obj("@type","reactionTypeCustomEmoji","custom_emoji_id",first);
        JSONObject other=obj("@type","reactionTypeCustomEmoji","custom_emoji_id",second);
        JSONObject plain=obj("@type","reactionTypeEmoji","emoji","👍");
        JSONArray reactions=new JSONArray().put(obj("type",custom,"total_count",12,"is_chosen",true))
                .put(obj("type",other,"total_count",1)).put(obj("type",plain,"total_count",4));
        Ui.Rows rows=activity.ui.new Rows(true);
        rows.set(new JSONArray().put(obj("id",1,"text","Hi","reactions",reactions)).put(obj("id",2,"text","Ok")));
        ListView parent=new ListView(activity);
        View row=rows.getView(0,null,parent);
        TextView summary=ReflectionHelpers.getField(row.getTag(),"reactionText");
        assertTrue(RichText.hasEmoji(summary,first));
        assertTrue(RichText.hasEmoji(summary,second));
        assertTrue(summary.getText().toString().contains("12 ✓"));
        assertTrue(summary.getText().toString().contains("👍 4"));
        rows.getView(1,row,parent);
        assertEquals(View.GONE,summary.getVisibility());
        assertFalse(RichText.hasEmoji(summary,first));
        assertFalse(RichText.hasEmoji(summary,second));

        Reactions.show(activity,obj("top_reactions",reactions),reactions,(type,remove)->{});
        ListAdapter choices=ShadowAlertDialog.getLatestAlertDialog().getListView().getAdapter();
        assertEquals(3,choices.getCount());
        TextView item=(TextView)choices.getView(0,null,parent);
        assertTrue(RichText.hasEmoji(item,first));
        assertTrue(item.getText().toString().endsWith("✓"));
        choices.getView(1,item,parent);
        assertFalse(RichText.hasEmoji(item,first));
        assertTrue(RichText.hasEmoji(item,second));
        choices.getView(2,item,parent);
        assertFalse(RichText.hasEmoji(item,second));
        assertEquals("👍",item.getText().toString());
    }

    @Test public void channelCommentButtonUsesPostAndIgnoresUnrelatedThread(){
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONObject post=obj("id",88,"text","Публикация","comments",4);
        JSONObject chat=obj("id",-100,"title","Канал","channel",true,"write",false);
        activity.onEvent(obj("event","history","chat",chat,"items",new JSONArray().put(post),"generation",3));
        ListView list=first(ListView.class);
        View row=list.getAdapter().getView(1,null,list);
        TextView link=ReflectionHelpers.getField(row.getTag(),"commentLink");
        assertEquals("Комментарии · 4",link.getText().toString());
        assertTrue(link.performClick());
        long token=controller.get().lastComment.optLong("token");
        assertEquals(88,controller.get().lastComment.optLong("id"));
        assertEquals(-100,controller.get().lastComment.optLong("chat"));
        Comments comments=ReflectionHelpers.getField(activity,"comments");
        TextView status=ReflectionHelpers.getField(comments,"status");
        activity.onEvent(obj("event","commentError","token",token+1,"text","Чужой ответ"));
        assertEquals("Загружаем обсуждение…",status.getText().toString());
        activity.onEvent(obj("event","commentError","token",token,"text","Комментарии недоступны"));
        assertEquals("Комментарии недоступны",status.getText().toString());
    }

    @Test public void deletingRequiresAChoiceAndConfirmation(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"generation",3,
                "items",new JSONArray().put(obj("id",88,"text","Сообщение"))));
        ListView list=first(ListView.class);
        View row=list.getAdapter().getView(1,null,list);
        for(boolean revoke:new boolean[]{false,true}){
            assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,1,88));
            android.app.AlertDialog actions=ShadowAlertDialog.getLatestAlertDialog();
            int delete=0;
            while(delete<actions.getListView().getCount()
                    && !"Удалить".contentEquals((CharSequence)actions.getListView().getItemAtPosition(delete)))delete++;
            assertTrue(delete<actions.getListView().getCount());
            Shadow.<ShadowAlertDialog>extract(actions).clickOnItem(delete);
            assertEquals(88,host.lastDeleteChoices.optLong("id"));
            long token=host.lastDeleteChoices.optLong("token");
            host.onEvent(obj("event","deleteChoices","chat",7,"message",88,"generation",3,
                    "token",token-1,"local",true,"all",true));
            assertSame(actions,ShadowAlertDialog.getLatestAlertDialog());
            host.onEvent(obj("event","deleteChoices","chat",7,"message",88,"generation",3,
                    "token",token,"local",true,"all",true));
            Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(revoke?1:0);
            assertNull(host.lastDelete);
            ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNotNull(host.lastDelete);
            assertEquals(88,host.lastDelete.optLong("id"));
            assertEquals(revoke,host.lastDelete.optBoolean("revoke"));
            host.lastDelete=null;
        }
    }

    @Test public void leftSwipeSelectsReplyAndRightSwipeDoesNot(){
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        activity.onEvent(obj("event","history","chat",chat,"generation",3,
                "items",new JSONArray().put(obj("id",88,"text","Сообщение"))));
        ReplySwipeList list=first(ReplySwipeList.class);
        list.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),
                     View.MeasureSpec.makeMeasureSpec(480,View.MeasureSpec.EXACTLY));
        list.layout(0,0,360,480);
        View row=list.getChildAt(1-list.getFirstVisiblePosition());
        assertNotNull(row);
        int y=(row.getTop()+row.getBottom())/2;
        swipe(list,100,y,210,y);
        Conversation room=ReflectionHelpers.getField(activity,"conversation");
        long reply=ReflectionHelpers.getField(room,"replyId");
        assertEquals(0,reply);
        swipe(list,220,y,110,y);
        reply=ReflectionHelpers.getField(room,"replyId");
        assertEquals(88,reply);
    }

    private static void swipe(View view,int x,int y,int endX,int endY){
        int[] actions={android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_MOVE,android.view.MotionEvent.ACTION_UP};
        long start=android.os.SystemClock.uptimeMillis();
        for(int i=0;i<actions.length;i++){
            android.view.MotionEvent event=android.view.MotionEvent.obtain(start,start+i*20,actions[i],
                    x+(endX-x)*i/2f,y+(endY-y)*i/2f,0);
            view.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    @Test public void replyKeyboardUsesSnapshotAndPreservesDraft(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",7,"title","Автоответчик","user",42,"bot",true,"write",true);
        JSONArray items=new JSONArray().put(obj("id",8,"text","Выберите действие"));
        JSONArray buttons=new JSONArray().put(obj("text","👍","enabled",true))
                .put(obj("text","Номер телефона","enabled",false));
        JSONObject markup=obj("message",8,"revision",12,"isPersistent",true,"placeholder","Выбрать",
                "rows",new JSONArray().put(buttons));
        host.onEvent(obj("event","history","chat",chat,"generation",3,"items",items,"replyKeyboard",markup));
        BotReplyKeyboard keyboard=first(BotReplyKeyboard.class);
        assertEquals(View.VISIBLE,keyboard.getVisibility());
        EditText draft=first(EditText.class);
        assertEquals("Выбрать",draft.getHint().toString());
        draft.setText("Мой черновик");
        ViewGroup strip=(ViewGroup)((ViewGroup)keyboard.getChildAt(0)).getChildAt(0);
        assertFalse(strip.getChildAt(1).isEnabled());
        strip.getChildAt(0).performClick();
        assertEquals(12,host.lastBotKey.optLong("revision"));
        assertEquals(8,host.lastBotKey.optLong("message"));
        assertEquals(0,host.lastBotKey.optInt("column",-1));
        assertEquals("Мой черновик",draft.getText().toString());
        ReflectionHelpers.callInstanceMethod(host,"imeVisibility",from(boolean.class,true));
        assertEquals(View.GONE,keyboard.getVisibility());
        ReflectionHelpers.callInstanceMethod(host,"imeVisibility",from(boolean.class,false));
        assertEquals(View.VISIBLE,keyboard.getVisibility());
        host.onEvent(obj("event","history","chat",chat,"generation",3,"items",items));
        assertEquals(View.GONE,keyboard.getVisibility());
    }

    @Test public void standaloneEmojiRecognizesSequencesAndResetsRecycledRows(){
        assertEquals(1,EmojiRuns.count("👨‍👩‍👧‍👦",null));
        assertEquals(3,EmojiRuns.count("👍🏽 🇫🇮 1️⃣",null));
        assertEquals(1,EmojiRuns.count("❤️",null));
        assertEquals(0,EmojiRuns.count("1 # *",null));
        assertEquals(0,EmojiRuns.count("Ок 👍",null));
        JSONArray custom=new JSONArray().put(obj("offset",0,"length",2,
                "type",obj("@type","textEntityTypeCustomEmoji","custom_emoji_id","42")));
        assertEquals(1,EmojiRuns.count("👍",custom));
        Ui.Rows rows=activity.ui.new Rows(true);
        rows.set(new JSONArray().put(obj("id",2,"text","👍","entities",custom))
                .put(obj("id",3,"text","Ок 👍")));
        View row=rows.getView(0,null,new ListView(activity));
        Object holder=row.getTag();
        TextView preview=ReflectionHelpers.getField(holder,"preview");
        assertTrue(RichText.hasEmoji(preview,"42"));
        float large=preview.getTextSize();
        rows.getView(1,row,new ListView(activity));
        assertTrue(preview.getTextSize()<large);
        assertFalse(RichText.hasEmoji(preview,"42"));
    }

    @Test public void inlineRowsDispatchSupportedButtonsAndHideOnReuse(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",7,"title","Автоответчик","user",42,"bot",true,"write",true);
        JSONObject button=obj("text","Готово","type","inlineKeyboardButtonTypeCallback","value","YWJj");
        JSONObject item=obj("id",88,"text","Выберите действие",
                "inlineKeyboard",new JSONArray().put(new JSONArray().put(button)));
        host.onEvent(obj("event","history","chat",chat,"generation",3,"items",
                new JSONArray().put(item).put(obj("id",99,"text","Привет"))));
        assertNotNull(label("Бот"));
        if(Calls.available()){
            Conversation room=ReflectionHelpers.getField(host,"conversation");
            ImageButton call=ReflectionHelpers.getField(room,"callButton");
            assertEquals(View.GONE,call.getVisibility());
        }
        ListView list=first(ListView.class);
        ViewGroup row=(ViewGroup)list.getAdapter().getView(1,null,list);
        InlineButtons keyboard=(InlineButtons)row.getChildAt(row.getChildCount()-1);
        View active=((ViewGroup)keyboard.getChildAt(0)).getChildAt(0);
        active.performClick();
        assertEquals(88,host.lastInline.optLong("id"));
        assertEquals(3,host.lastInline.optLong("generation"));
        assertEquals("Готово",host.lastInline.optJSONObject("button").optString("text"));
        list.getAdapter().getView(2,row,list);
        assertEquals(View.GONE,keyboard.getVisibility());
    }

    @Test public void folderTabsShowServerOrderAndUnreadCount(){
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONObject folder=obj("id",7,"name",obj("text",obj("text","Работа")));
        activity.onEvent(obj("event","chats","items",new JSONArray(),"folders",new JSONArray().put(folder),
                "folder",7,"mainPosition",1,"folderCounts",obj("7",3)));
        TextView work=label("Работа  3");
        LinearLayout tabs=(LinearLayout)work.getParent();
        assertSame(work,tabs.getChildAt(0));
        assertTrue(work.isSelected());
        assertEquals("Все",((TextView)tabs.getChildAt(1)).getText().toString());
        assertNotNull(label("Архив"));
    }
    @Test public void distributorNeedsMatchingTokenAndHttpsEndpoint(){
        assertFalse(Push.validEndpoint("http://host.example/a"));
        assertFalse(Push.validEndpoint("https://fake@example.org/test"));
        assertTrue(Push.validEndpoint("https://host.example/abc"));
        activity.client.prefs.edit().putString("push.token","selected").apply();
        new Push().onReceive(activity,new android.content.Intent(Push.CONNECTOR+"NEW_ENDPOINT")
                .putExtra("token","wrong").putExtra("endpoint","https://example.org/a"));
        assertFalse(activity.client.prefs.contains("push.endpoint"));
        activity.client.prefs.edit().remove("push.token").apply();
    }
    ActivityController<OfflineActivity> controller;
    MainActivity activity;
    @Before public void start(){
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        activity=controller.get();
    }
    @After public void finish(){if(controller!=null)controller.pause().stop().destroy();}
    private List<View> views(){
        List<View> views=new ArrayList<>();
        views.add(activity.findViewById(android.R.id.content));
        for(int i=0;i<views.size();i++){
            if(views.get(i) instanceof ViewGroup){
                ViewGroup group=(ViewGroup)views.get(i);
                for(int j=0;j<group.getChildCount();j++)views.add(group.getChildAt(j));
            }
        }
        return views;
    }
    private TextView label(String name){
        for(View v:views())if(v instanceof TextView && name.contentEquals(((TextView)v).getText()))return (TextView)v;
        throw new AssertionError("Missing "+name);
    }
    private <T> T first(Class<T> type){
        for(View v:views())if(type.isInstance(v))return type.cast(v);
        throw new AssertionError("Missing "+type);
    }
    private boolean secure(){
        return (activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0;
    }
    private TextView dialogLabel(String text){
        View root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        ArrayList<View> matches=new ArrayList<>();
        root.findViewsWithText(matches,text,View.FIND_VIEWS_WITH_TEXT);
        for(View match:matches)if(match instanceof TextView && text.contentEquals(((TextView)match).getText()))return (TextView)match;
        throw new AssertionError("Missing dialog label "+text);
    }

    @Test public void aboutShowsContributorsAndOpensTheirGitHubProfiles(){
        for(boolean signedIn:new boolean[]{false,true}){
            new AppSettings(activity).show(signedIn);
            android.app.AlertDialog settings=ShadowAlertDialog.getLatestAlertDialog();
            dialogLabel("Rusticsgram "+BuildConfig.VERSION_NAME);
            assertTrue(((View)dialogLabel("О приложении").getParent()).performClick());
            dialogLabel("Участники проекта");
            dialogLabel((Calls.available()?"Calls":"Lite")+" · "+BuildConfig.VERSION_NAME);
            dialogLabel("Автор проекта");
            for(String name:new String[]{"Kalarono","artkovalsky"}){
                assertTrue(((View)dialogLabel(name).getParent()).performClick());
                android.content.Intent intent=Shadow.<ShadowActivity>extract(activity).getNextStartedActivity();
                assertEquals(android.content.Intent.ACTION_VIEW,intent.getAction());
                assertEquals("https://github.com/"+name,intent.getDataString());
                assertTrue(intent.hasCategory(android.content.Intent.CATEGORY_BROWSABLE));
            }
            ShadowAlertDialog.getLatestAlertDialog().dismiss();
            assertTrue(settings.isShowing());
            settings.dismiss();
        }
    }

    @Test public void chatPreferencesControlRenderedTextSize(){
        AppSettings.preferences(activity).edit().putInt("chat.textSize",2).apply();
        Ui.Rows rows=activity.ui.new Rows(true);
        rows.set(new JSONArray().put(obj("id",1,"text","Сообщение")));
        ListView parent=new ListView(activity);
        View row=rows.getView(0,null,parent);
        TextView text=ReflectionHelpers.getField(row.getTag(),"preview");
        float expected=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,19,
                activity.getResources().getDisplayMetrics());
        assertEquals(expected,text.getTextSize(),.01f);
        AppSettings.preferences(activity).edit().remove("chat.textSize").apply();
    }

    @Test public void phoneIsTheOnlySignInField(){
        assertTrue(secure());
        assertNotNull(label("Номер телефона"));
        int fields=0;
        for(View v:views())if(v instanceof EditText)fields++;
        assertEquals(1,fields);
        assertTrue(label("Получить код").performClick());
        assertNotNull(label("Заполните поле"));
        first(EditText.class).setText("123");
        assertTrue(label("Получить код").performClick());
        assertNotNull(label("Проверьте номер и код страны"));
        assertEquals("+79991234567",MainActivity.phone("8 (999) 123-45-67"));
        assertEquals("+442071234567",MainActivity.phone("0044 20 7123 4567"));
        assertEquals("",MainActivity.phone("0"));
        assertFalse(activity.client.prefs.contains("api"));
    }
    @Test public void passwordAndProxyAvailableBeforeLogin(){
        activity.onEvent(obj("event","auth","stage","WaitPhoneNumber"));
        assertNotNull(label("Настроить MTProto-прокси"));
        activity.onEvent(obj("event","auth","stage","WaitPassword","hint","test"));
        assertNotNull(label("Облачный пароль"));
        assertFalse(first(EditText.class).isSaveEnabled());
        assertTrue(secure());
    }
    @Test public void longPressConfirmsSilentSendForOneMessageOnly(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        EditText draft=first(EditText.class);
        assertFalse(send.isLongClickable());
        draft.setText("Доброй ночи");
        assertTrue(send.performLongClick());
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.lastText);
        assertEquals("Доброй ночи",draft.getText().toString());

        assertTrue(send.performLongClick());
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
        ShadowLooper.idleMainLooper();
        assertNotNull(host.lastText);
        assertEquals("Доброй ночи",host.lastText.optString("text"));
        assertTrue(host.lastText.optBoolean("silent"));
        assertFalse(send.isEnabled());
        host.onEvent(obj("event","sent","chat",7,"token",host.lastText.optLong("token"),"ok",true));
        assertEquals("",draft.getText().toString());
        draft.setText("Доброе утро");
        send.performClick();
        assertEquals("Доброе утро",host.lastText.optString("text"));
        assertFalse(host.lastText.optBoolean("silent"));
    }

    @Test public void silentSendConfirmationExpiresWhenTopicChanges(){
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Группа","write",true);
        host.onEvent(obj("event","history","chat",chat,"topic",11,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        first(EditText.class).setText("Для первой темы");
        assertTrue(send.performLongClick());
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","history","chat",chat,"topic",12,"items",new JSONArray(),"generation",2));
        Shadow.<ShadowAlertDialog>extract(prompt).clickOnItem(0);
        ShadowLooper.idleMainLooper();
        assertNull(host.lastText);
    }

    private void pickSendTime(ImageButton send,Calendar when){
        assertTrue(send.performLongClick());
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        ShadowLooper.idleMainLooper();
        pickTime(when);
    }

    private void pickTime(Calendar when){
        DatePickerDialog date=(DatePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
        date.getDatePicker().updateDate(when.get(Calendar.YEAR),when.get(Calendar.MONTH),when.get(Calendar.DAY_OF_MONTH));
        date.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        TimePickerDialog time=(TimePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
        time.updateTime(when.get(Calendar.HOUR_OF_DAY),when.get(Calendar.MINUTE));
        time.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test public void scheduledTextUsesLocalTimeAndPreservesDraftOnFailure(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        EditText draft=first(EditText.class);
        draft.setText("До завтра!");
        Calendar when=Calendar.getInstance();
        when.add(Calendar.DAY_OF_MONTH,1);
        when.set(Calendar.HOUR_OF_DAY,13);
        when.set(Calendar.MINUTE,15);
        when.set(Calendar.SECOND,0);
        pickSendTime(send,when);
        assertNull(host.lastText);
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNotNull(host.lastText);
        assertEquals(when.getTimeInMillis()/1000,host.lastText.optLong("sendAt"));
        assertFalse(host.lastText.optBoolean("silent"));
        assertFalse(send.isEnabled());
        host.onEvent(obj("event","sent","chat",7,"token",host.lastText.optLong("token"),"ok",false,
            "sendAt",host.lastText.optLong("sendAt")));
        assertEquals("До завтра!",draft.getText().toString());
        assertTrue(send.isEnabled());
        send.performClick();
        assertFalse(host.lastText.has("sendAt"));
    }

    @Test public void schedulingRequiresFreshConfirmationWhenTheLocalTimeChanges(){
        OfflineActivity host=(OfflineActivity)activity;
        host.onEvent(obj("event","me","id",123,"name","Me"));
        host.onEvent(obj("event","history","chat",obj("id",7,"title","Диалог","write",true),
                "items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        EditText draft=first(EditText.class);
        draft.setText("Встреча");
        TimeZone original=TimeZone.getDefault();
        try{
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            Calendar when=Calendar.getInstance();
            when.add(Calendar.DAY_OF_MONTH,1);
            when.set(Calendar.HOUR_OF_DAY,22);
            when.set(Calendar.MINUTE,15);
            when.set(Calendar.SECOND,0);
            pickSendTime(send,when);
            android.app.AlertDialog first=ShadowAlertDialog.getLatestAlertDialog();
            String previous=Shadow.<ShadowAlertDialog>extract(first).getMessage().toString();
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+05:30"));
            first.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(host.lastText);
            assertEquals("Встреча",draft.getText().toString());
            android.app.AlertDialog updated=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(first,updated);
            assertTrue(updated.isShowing());
            long seconds=when.getTimeInMillis()/1000;
            String prompt=Shadow.<ShadowAlertDialog>extract(updated).getMessage().toString();
            assertNotEquals(previous,SchedulePicker.label(host,seconds));
            assertTrue(prompt.contains(Texts.get(R.string.ui_schedule_local_time_changed)));
            assertTrue(prompt.contains(SchedulePicker.label(host,seconds)));
            updated.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(seconds,host.lastText.optLong("sendAt"));
        }finally{TimeZone.setDefault(original);}
    }

    @Test public void scheduleWindowTracksForwardAndBackwardClockChanges(){
        long delivery=1_900_000_000L;
        assertTrue(SchedulePicker.inWindow(delivery,delivery-60));
        assertFalse(SchedulePicker.inWindow(delivery,delivery-59));
        assertFalse(SchedulePicker.inWindow(delivery,delivery+1));
        long earliest=delivery-367L*86400;
        assertTrue(SchedulePicker.inWindow(delivery,earliest));
        assertFalse(SchedulePicker.inWindow(delivery,earliest-1));
        assertFalse(SchedulePicker.inWindow(Integer.MAX_VALUE+1L,Integer.MAX_VALUE-600L));
    }

    @Test public void scheduleRejectsPastTimeAndStaleConfirmation(){
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Группа","write",true);
        host.onEvent(obj("event","history","chat",chat,"topic",11,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        EditText draft=first(EditText.class);
        draft.setText("Для первой темы");
        Calendar when=Calendar.getInstance();
        when.set(Calendar.HOUR_OF_DAY,0);
        when.set(Calendar.MINUTE,0);
        pickSendTime(send,when);
        assertNull(host.lastText);
        assertEquals("Для первой темы",draft.getText().toString());
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());

        when.add(Calendar.DAY_OF_MONTH,2);
        pickSendTime(send,when);
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","history","chat",chat,"topic",12,"items",new JSONArray(),"generation",2));
        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.lastText);
    }

    private android.app.AlertDialog openScheduled(OfflineActivity host){
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",5));
        for(View v:views())if("Действия с чатом".contentEquals(String.valueOf(v.getContentDescription())))v.performClick();
        android.app.AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Отложенные сообщения",menu.getListView().getItemAtPosition(0));
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(0);
        ShadowLooper.idleMainLooper();
        assertEquals(7,host.scheduledList.optLong("chat"));
        assertEquals(5,host.scheduledList.optLong("generation"));
        long token=host.scheduledList.optLong("token");
        JSONObject item=obj("id",82,"text","Напомнить про встречу","movable",true,"state",
            obj("@type","messageSchedulingStateSendAtDate","send_date",System.currentTimeMillis()/1000+3600));
        host.onEvent(obj("event","scheduledList","chat",7,"token",token,"generation",5,
            "ok",true,"items",new JSONArray().put(item)));
        android.app.AlertDialog list=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(list.getListView().getItemAtPosition(0).toString().contains("Напомнить про встречу"));
        Shadow.<ShadowAlertDialog>extract(list).clickOnItem(0);
        ShadowLooper.idleMainLooper();
        assertNull(host.scheduledCancel);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test @Config(sdk=23)
    public void changedTimeZoneAllowsCancellingARescheduleWithoutChangingTheQueue(){
        OfflineActivity host=(OfflineActivity)activity;
        TimeZone original=TimeZone.getDefault();
        try{
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            android.app.AlertDialog detail=openScheduled(host);
            detail.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
            ShadowLooper.idleMainLooper();
            Calendar when=Calendar.getInstance();
            when.add(Calendar.DAY_OF_MONTH,2);
            pickTime(when);
            TimeZone.setDefault(TimeZone.getTimeZone("GMT-04:00"));
            android.app.AlertDialog first=ShadowAlertDialog.getLatestAlertDialog();
            first.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            android.app.AlertDialog updated=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(first,updated);
            updated.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertTrue(detail.isShowing());
            assertNull(host.rescheduled);
            assertNull(host.scheduledCancel);
        }finally{TimeZone.setDefault(original);}
    }

    @Test public void reschedulingRefreshesOnlyAfterTheServerResponds(){
        OfflineActivity host=(OfflineActivity)activity;
        android.app.AlertDialog detail=openScheduled(host);
        long token=host.scheduledList.optLong("token");
        detail.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        Calendar when=Calendar.getInstance();
        when.add(Calendar.DAY_OF_MONTH,2);
        when.set(Calendar.SECOND,0);
        pickTime(when);
        assertNull(host.rescheduled);
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(82,host.rescheduled.optLong("id"));
        assertEquals(when.getTimeInMillis()/1000,host.rescheduled.optLong("sendAt"));
        assertEquals(token,host.rescheduled.optLong("token"));
        assertEquals(token,host.scheduledList.optLong("token"));
        assertNull(host.scheduledCancel);
        host.onEvent(obj("event","scheduledMoveResult","chat",7,"generation",5,"token",token,"ok",true));
        assertNotEquals(token,host.scheduledList.optLong("token"));
    }

    @Test public void cancellingScheduledMessageRequiresConfirmationAndRefreshesTheList(){
        OfflineActivity host=(OfflineActivity)activity;
        android.app.AlertDialog detail=openScheduled(host);
        long token=host.scheduledList.optLong("token");
        detail.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(82,host.scheduledCancel.optLong("id"));
        assertEquals(token,host.scheduledCancel.optLong("token"));
        host.onEvent(obj("event","scheduledCancelResult","chat",7,"generation",5,"token",token,"ok",true));
        assertNotEquals(token,host.scheduledList.optLong("token"));
        host.onEvent(obj("event","scheduledList","chat",7,"token",host.scheduledList.optLong("token"),
            "generation",5,"ok",true,"items",new JSONArray()));
        assertEquals("Нет отложенных сообщений",Shadow.<ShadowAlertDialog>extract(
            ShadowAlertDialog.getLatestAlertDialog()).getMessage().toString());
    }

    @Test public void staleTimePickerCannotRescheduleAfterChangingChats(){
        OfflineActivity host=controller.get();
        android.app.AlertDialog detail=openScheduled(host);
        detail.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        Calendar when=Calendar.getInstance();
        when.add(Calendar.DAY_OF_YEAR,1);
        pickTime(when);
        android.app.AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","history","chat",obj("id",8,"title","Другой","write",true),
            "generation",6,"items",new JSONArray()));
        confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.rescheduled);
        assertNull(host.scheduledCancel);
    }

    @Test public void scheduledConfirmationCannotCancelInAnotherChat(){
        OfflineActivity host=(OfflineActivity)activity;
        android.app.AlertDialog detail=openScheduled(host);
        host.onEvent(obj("event","history","chat",obj("id",8,"title","Другой","write",true),
            "generation",6,"items",new JSONArray()));
        assertFalse(detail.isShowing());
        detail.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.scheduledCancel);
    }

    @Test public void backFromScheduledMessageKeepsItAndIgnoresStaleResults(){
        OfflineActivity host=(OfflineActivity)activity;
        android.app.AlertDialog detail=openScheduled(host);
        long token=host.scheduledList.optLong("token");
        detail.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.scheduledCancel);
        android.app.AlertDialog loading=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","scheduledList","chat",7,"token",token,"generation",5,
            "ok",true,"items",new JSONArray()));
        assertSame(loading,ShadowAlertDialog.getLatestAlertDialog());
        host.onEvent(obj("event","scheduledList","chat",7,"token",host.scheduledList.optLong("token"),
            "generation",5,"ok",false,"items",new JSONArray()));
        android.app.AlertDialog error=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Не удалось загрузить отложенные сообщения",Shadow.<ShadowAlertDialog>extract(error).getMessage().toString());
        error.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        assertNotSame(error,ShadowAlertDialog.getLatestAlertDialog());
        assertNull(host.scheduledCancel);
    }

    @Test public void acceptedMessageWhileDetachedCannotBeSentAgain(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        activity.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        EditText draft=first(EditText.class);
        draft.setText("проверка");
        Conversation room=ReflectionHelpers.getField(activity,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        send.performClick();
        long token=ReflectionHelpers.getField(room,"token");
        assertFalse(send.isEnabled());
        room.pause();
        activity.client.detach(activity);
        assertFalse(send.isEnabled());
        JSONObject sent=obj("event","sent","chat",7,"token",token,"ok",true);
        ReflectionHelpers.callInstanceMethod(activity.client,"deliver",from(JSONObject.class,sent),from(int.class,activity.client.epoch()));
        assertEquals("проверка",draft.getText().toString());
        activity.client.attach(activity);
        assertEquals("",draft.getText().toString());
        assertTrue(send.isEnabled());
    }

    @Test public void lateDeliveryCannotClearTheDraftSentFromADifferentTopic(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Группа","write",true);
        host.onEvent(obj("event","history","chat",chat,"topic",11,"items",new JSONArray(),"generation",1));
        first(EditText.class).setText("Из первой темы");
        sendTextButton().performClick();
        long stale=host.lastText.optLong("token");
        host.onEvent(obj("event","connection","state","connectionStateWaitingForNetwork"));
        host.onEvent(obj("event","history","chat",chat,"topic",22,"items",new JSONArray(),"generation",2));
        EditText next=first(EditText.class);
        next.setText("Для второй темы");
        ImageButton send=sendTextButton();
        send.performClick();
        long current=host.lastText.optLong("token");
        host.onEvent(obj("event","connection","state","connectionStateReady"));
        host.onEvent(obj("event","sent","chat",7,"token",stale,"ok",true));
        assertEquals("Для второй темы",next.getText().toString());
        assertFalse(send.isEnabled());
        host.onEvent(obj("event","sent","chat",7,"token",current,"ok",false));
        assertTrue(send.isEnabled());
        assertEquals("Для второй темы",next.getText().toString());
    }

    private ImageButton sendTextButton(){
        for(View v:views())if(v instanceof ImageButton && "Отправить".contentEquals(
                String.valueOf(v.getContentDescription())))return (ImageButton)v;
        throw new AssertionError("Send button not found");
    }

    @Test public void searchResultKeepsItsScopeUntilSubmissionIsValidated(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        OfflineActivity host=(OfflineActivity)activity;
        JSONObject chat=obj("id",7,"title","Тема","write",true);
        host.onEvent(obj("event","history","chat",chat,"topic",11,"detached",true,
            "items",new JSONArray(),"generation",17));
        first(EditText.class).setText("Из результатов поиска");
        sendTextButton().performClick();
        assertEquals(17,host.lastText.optLong("generation"));
        assertTrue(host.lastText.optBoolean("latest"));
        host.onEvent(obj("event","sent","chat",7,"token",host.lastText.optLong("token"),"ok",true));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        room.sendVoice(new java.io.File(host.getCacheDir(),"voice.ogg"),2,false,null);
        assertEquals(17,host.submitted.optLong("generation"));
        assertTrue(host.submitted.optBoolean("latest"));
        room.sendVoice(new java.io.File(host.getCacheDir(),"later.ogg"),2,false,1914062400L);
        assertFalse(host.submitted.optBoolean("latest"));
    }

    @Test public void localRejectionKeepsTheDraftAndEnablesRetry(){
        activity.onEvent(obj("event","me","id",123,"name","Me"));
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        activity.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        EditText draft=first(EditText.class);
        Conversation room=ReflectionHelpers.getField(activity,"conversation");
        ImageButton send=ReflectionHelpers.getField(room,"action");
        draft.setText("\u00a0");
        send.performClick();
        long token=ReflectionHelpers.getField(room,"token");
        assertFalse(send.isEnabled());
        activity.onEvent(obj("event","sent","chat",7,"token",token,"ok",false));
        assertTrue(send.isEnabled());
        assertEquals("\u00a0",draft.getText().toString());
        draft.setText("Исправлено");
        send.performClick();
        assertFalse(send.isEnabled());
        long retry=ReflectionHelpers.getField(room,"token");
        activity.onEvent(obj("event","sent","chat",7,"token",retry,"ok",true));
        assertTrue(send.isEnabled());
        assertEquals("",draft.getText().toString());
    }

    @Test public void partialSponsoredTextDoesNotCount(){
        FrameLayout root=new FrameLayout(activity);
        TextView text=new TextView(activity);
        text.setText("Объявление");
        root.addView(text,150,90);
        activity.setContentView(root);
        root.measure(View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200,View.MeasureSpec.EXACTLY));
        root.layout(0,0,300,200);
        text.layout(0,-10,150,80);
        assertFalse(Sponsored.visible(text));
        text.layout(0,5,150,95);
        assertTrue(Sponsored.visible(text));
    }
    @Test public void usesSystemPhotoPickerWithDocumentFallback(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ShadowActivity shadow=Shadow.extract(host);
        for(boolean unavailable:new boolean[]{false,true}){
            host.noPhotoPicker=unavailable;
            host.attachments.offer(room);
            Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
            ShadowActivity.IntentForResult picker=shadow.getNextStartedActivityForResult();
            assertEquals(unavailable?android.content.Intent.ACTION_OPEN_DOCUMENT:
                    android.provider.MediaStore.ACTION_PICK_IMAGES,picker.intent.getAction());
            assertEquals("image/*",picker.intent.getType());
        }
    }

    private void recordVideoNote(OfflineActivity host){
        host.attachments.offer(ReflectionHelpers.getField(host,"conversation"));
        android.app.AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        android.widget.ListView items=choices.getListView();
        String action=Texts.get(R.string.ui_record_video_message);
        for(int i=0;i<items.getCount();i++)if(action.equals(items.getItemAtPosition(i))){
            Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(i);
            ShadowLooper.idleMainLooper();
            return;
        }
        fail(action);
    }

    private ShadowActivity.PermissionsRequest videoNoteRequest(ShadowActivity screen){
        ShadowActivity.PermissionsRequest asked=screen.getLastRequestedPermission();
        assertNotNull(asked);
        assertArrayEquals(new String[]{android.Manifest.permission.CAMERA},asked.requestedPermissions);
        ShadowActivity.IntentForResult request=screen.getNextStartedActivityForResult();
        if(request!=null)assertEquals("android.content.pm.action.REQUEST_PERMISSIONS",request.intent.getAction());
        assertNull(screen.getNextStartedActivityForResult());
        return asked;
    }

    @Test public void videoNoteUsesSystemCameraAndOnlyCallsNeedsAnAndroidGrant(){
        OfflineActivity host=controller.get();
        ShadowActivity screen=Shadow.extract(host);
        ShadowApplication app=Shadow.extract(host.getApplication());
        String camera=android.Manifest.permission.CAMERA;
        app.denyPermissions(camera);
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        recordVideoNote(host);
        if(Calls.available()){
            ShadowActivity.PermissionsRequest asked=videoNoteRequest(screen);
            app.grantPermissions(camera);
            host.onRequestPermissionsResult(asked.requestCode,asked.requestedPermissions,new int[]{0});
            assertNull(screen.getNextStartedActivityForResult());
            android.app.AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(confirm.isShowing());
            confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
        }else assertNull(screen.getLastRequestedPermission());
        assertEquals(android.provider.MediaStore.ACTION_VIDEO_CAPTURE,
                screen.getNextStartedActivityForResult().intent.getAction());
        assertEquals(0,host.uploads);
    }

    @Test public void decliningVideoNotePermissionDoesNotOpenCamera(){
        if(!Calls.available())return;
        OfflineActivity host=controller.get();
        ShadowActivity screen=Shadow.extract(host);
        Shadow.<ShadowApplication>extract(host.getApplication()).denyPermissions(android.Manifest.permission.CAMERA);
        host.onEvent(obj("event","history","chat",obj("id",7,"title","Чат","user",42,"write",true),
                "items",new JSONArray(),"generation",1));
        recordVideoNote(host);
        ShadowActivity.PermissionsRequest asked=videoNoteRequest(screen);
        host.onRequestPermissionsResult(asked.requestCode,asked.requestedPermissions,new int[]{-1});
        assertNull(screen.getNextStartedActivityForResult());
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
        assertEquals(0,host.uploads);
    }

    @Test public void grantingVideoNotePermissionAfterLeavingCannotOpenCamera(){
        if(!Calls.available())return;
        OfflineActivity host=controller.get();
        ShadowActivity screen=Shadow.extract(host);
        ShadowApplication app=Shadow.extract(host.getApplication());
        String camera=android.Manifest.permission.CAMERA;
        app.denyPermissions(camera);
        host.onEvent(obj("event","history","chat",obj("id",7,"title","Чат","user",42,"write",true),
                "items",new JSONArray(),"generation",1));
        recordVideoNote(host);
        ShadowActivity.PermissionsRequest asked=videoNoteRequest(screen);
        host.onEvent(obj("event","chats","items",new JSONArray(),"query",""));
        app.grantPermissions(camera);
        host.onRequestPermissionsResult(asked.requestCode,asked.requestedPermissions,new int[]{0});
        assertNull(screen.getNextStartedActivityForResult());
        assertFalse(ShadowAlertDialog.getLatestAlertDialog().isShowing());
    }

    @Test public void documentPickerRequiresConfirmationAndCannotSendToAnotherChat(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Диалог","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        Attachments files=host.attachments;
        files.offer(room);
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        ShadowActivity.IntentForResult picker=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
        assertEquals(android.content.Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());
        assertEquals("*/*",picker.intent.getType());
        files.pause();
        int ticket=ReflectionHelpers.getField(files,"generation");
        UploadFile upload=ReflectionHelpers.callConstructor(UploadFile.class,
            from(java.io.File.class,new java.io.File(host.getCacheDir(),"example.txt")),from(int.class,0),from(int.class,0));
        ReflectionHelpers.callInstanceMethod(files,"confirm",from(int.class,ticket),from(UploadFile.class,upload),
            from(android.graphics.Bitmap.class,null),from(String.class,"1 КБ"));
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(prompt.isShowing());
        assertEquals(0,host.uploads);
        host.onEvent(obj("event","chats","items",new JSONArray(),"query",""));
        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,host.uploads);
    }
    private android.app.AlertDialog attachmentPrompt(OfflineActivity host,Conversation room,int width,int duration){
        Attachments files=host.attachments;
        files.offer(room);
        android.app.AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();
        String label=duration>0?"Выбрать видеокружок":width>0?"Фото со сжатием":"Файл без изменений";
        ListView list=options.getListView();
        int index=0;
        while(index<list.getCount() && !label.equals(list.getItemAtPosition(index)))index++;
        assertTrue(label,index<list.getCount());
        Shadow.<ShadowAlertDialog>extract(options).clickOnItem(index);
        files.pause();
        int ticket=ReflectionHelpers.getField(files,"generation");
        UploadFile upload=ReflectionHelpers.callConstructor(UploadFile.class,
            from(java.io.File.class,new java.io.File(host.getCacheDir(),"example.txt")),from(int.class,width),from(int.class,width));
        ReflectionHelpers.setField(upload,"duration",duration);
        ReflectionHelpers.callInstanceMethod(files,"confirm",from(int.class,ticket),from(UploadFile.class,upload),
            from(android.graphics.Bitmap.class,null),from(String.class,"1 KB"));
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Config(sdk=23, qualifiers="w320dp-h640dp-mdpi")
    @Test public void attachmentSilentSendPreservesCaptionAndGeneration(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",7));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        android.app.AlertDialog prompt=attachmentPrompt(host,room,100,0);
        ViewGroup custom=prompt.findViewById(android.R.id.custom);
        android.widget.ScrollView scroll=(android.widget.ScrollView)custom.getChildAt(0);
        ViewGroup form=(ViewGroup)scroll.getChildAt(0);
        EditText caption=(EditText)form.getChildAt(form.getChildCount()-1);
        caption.setText("Caption");
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
        assertEquals(1,host.uploads);
        assertTrue(host.submitted.optBoolean("silent"));
        assertFalse(host.submitted.has("sendAt"));
        assertEquals("Caption",host.submitted.optString("caption"));
        assertEquals(7,host.submitted.optLong("generation"));
        assertFalse(prompt.isShowing());
    }

    @Test public void photoOnlyGroupShowsNoTextInputAndRespectsRevocation(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Group","write",false,"mediaOnly",obj("photo",true));
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",7));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        assertTrue(room.canAttach());
        android.view.View compose=ReflectionHelpers.getField(room,"compose");
        assertEquals(View.GONE,compose.getVisibility());
        android.widget.Button media=ReflectionHelpers.getField(room,"mediaOnlyButton");
        assertEquals(View.VISIBLE,media.getVisibility());
        media.performClick();
        android.app.AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(3,options.getListView().getCount());
        assertEquals("Фото со сжатием",options.getListView().getItemAtPosition(0));
        assertEquals("Альбом",options.getListView().getItemAtPosition(1));
        assertEquals(Texts.get(R.string.attachment_quality_photo),options.getListView().getItemAtPosition(2));
        options.dismiss();
        android.app.AlertDialog prompt=attachmentPrompt(host,room,100,0);
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(0);
        assertEquals(1,host.uploads);
        assertTrue(host.submitted.optBoolean("silent"));
        chat.remove("mediaOnly");
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",7));
        assertFalse(room.canAttach());
        assertEquals(View.GONE,media.getVisibility());
    }

    @Test public void attachmentScheduleWaitsForFinalConfirmation(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",3));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        android.app.AlertDialog prompt=attachmentPrompt(host,room,0,0);
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        Calendar when=Calendar.getInstance();
        when.add(Calendar.DAY_OF_YEAR,1);
        when.set(Calendar.SECOND,0);
        pickTime(when);
        assertEquals(0,host.uploads);
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.uploads);
        assertFalse(host.submitted.optBoolean("silent"));
        assertEquals(when.getTimeInMillis()/1000,host.submitted.optLong("sendAt"));
        assertEquals(3,host.submitted.optLong("generation"));
    }

    @Test public void recordedVoiceCanBeSentSilentlyAndCancelled() throws Exception {
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        java.io.File file=new java.io.File(UploadFile.newDirectory(host),"voice.ogg");
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(1);}
        ReflectionHelpers.callInstanceMethod(host.voice,"offerRecorded",from(java.io.File.class,file),from(int.class,3),
            from(Conversation.class,room),from(int.class,host.client.epoch()),from(long.class,1L),from(long.class,0L));
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        assertEquals(1,host.uploads);
        assertTrue(host.submitted.optBoolean("silent"));
        assertEquals(1,host.submitted.optLong("generation"));
        assertTrue(file.exists());
        UploadFile.cleanup(host,file);
        java.io.File cancelled=new java.io.File(UploadFile.newDirectory(host),"voice.ogg");
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(cancelled)){out.write(1);}
        ReflectionHelpers.callInstanceMethod(host.voice,"offerRecorded",from(java.io.File.class,cancelled),from(int.class,3),
            from(Conversation.class,room),from(int.class,host.client.epoch()),from(long.class,1L),from(long.class,0L));
        host.voice.cancel();
        assertFalse(cancelled.exists());
    }

    @Test public void rejectedPhotoRestoresCaptionAndReplyWithoutResending() throws Exception {
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Group","write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.setField(room,"replyId",42L);
        java.io.File file=new java.io.File(UploadFile.newDirectory(host),"photo.jpg");
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(1);}
        try {
            room.sendFile(UploadFile.restore(file,"photo",80,120,0),"Черновик",false,System.currentTimeMillis()/1000+3600);
            assertEquals(42,room.attachmentReply());
            assertTrue(UploadFile.mark(host,file,1));
            assertTrue(UploadFile.reclaim(host,file,1));
            JSONObject failure=obj("event","retryUpload","kind","photo","chat",7,"generation",1,
                "path",file.getPath(),"reply",42,"width",80,"height",120,"caption","Черновик");
            assertTrue(host.retryUpload(failure,file));
            assertEquals(1,host.uploads);
            android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
            prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(2,host.uploads);
            assertEquals(file.getPath(),host.submitted.optString("file"));
            assertEquals("Черновик",host.submitted.optString("caption"));
            assertEquals(42,host.submitted.optLong("reply"));
            assertEquals(80,host.submitted.optLong("width"));
            assertEquals(120,host.submitted.optLong("height"));
            assertEquals(0,room.attachmentReply());
        } finally {UploadFile.cleanup(host,file);}
    }

    @Test public void failedScheduledVoiceCanBeRetriedOnlyAfterConfirmation() throws Exception {
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        java.io.File file=new java.io.File(UploadFile.newDirectory(host),"voice.ogg");
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(file)){out.write(1);}
        try {
            assertTrue(UploadFile.mark(host,file,1));
            assertFalse(UploadFile.reclaim(host,file,2));
            JSONObject failure=obj("event","retryUpload","kind","voice","chat",7,"generation",1,"path",file.getPath(),"duration",3,"reply",0);
            assertFalse(host.retryUpload(obj("chat",7,"generation",2),file));
            assertFalse(host.retryUpload(obj("chat",8,"generation",1),file));
            assertTrue(UploadFile.reclaim(host,file,1));
            assertTrue(host.retryUpload(failure,file));
            assertEquals(0,host.uploads);
            assertFalse("released marker",new java.io.File(file.getParentFile(),".pending-1").exists());
            assertEquals(file,ReflectionHelpers.getField(host.voice,"draft"));
            assertTrue(file.exists());
            android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(prompt.isShowing());
            prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
            assertEquals(1,host.uploads);
            assertEquals(file.getPath(),host.submitted.optString("file"));
            assertTrue(UploadFile.mark(host,file,1));
        } finally {UploadFile.cleanup(host,file);}
    }

    @Test public void recordedVoiceOptionsRejectChangedGeneration(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        java.io.File file=new java.io.File(host.getCacheDir(),"voice.ogg");
        ReflectionHelpers.callInstanceMethod(host.voice,"offerRecorded",from(java.io.File.class,file),from(int.class,3),
            from(Conversation.class,room),from(int.class,host.client.epoch()),from(long.class,1L),from(long.class,0L));
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",2));
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        assertTrue(prompt.isShowing());
        assertEquals(0,host.uploads);
        host.voice.cancel();
        assertFalse(prompt.isShowing());
    }

    @Test public void attachmentSilentOptionRejectsChangedGeneration(){
        OfflineActivity host=controller.get();
        JSONObject chat=obj("id",7,"title","Test chat","user",42,"write",true);
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",1));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        android.app.AlertDialog prompt=attachmentPrompt(host,room,0,0);
        prompt.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).performClick();
        android.app.AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","history","chat",chat,"items",new JSONArray(),"generation",2));
        Shadow.<ShadowAlertDialog>extract(options).clickOnItem(0);
        assertEquals(0,host.uploads);
        assertTrue(prompt.isShowing());
    }
    @Test public void storyRequiresCurrentEligibilityAndPositiveConfirmation(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        Attachments files=host.attachments;
        files.checkStory();
        long token=ReflectionHelpers.getField(files,"checkToken");
        ShadowActivity shadow=Shadow.extract(host);
        android.app.AlertDialog previous=ShadowAlertDialog.getLatestAlertDialog();
        host.onEvent(obj("event","pickStory","token",token+1,"owner",42));
        assertSame(previous,ShadowAlertDialog.getLatestAlertDialog());
        assertNull(shadow.getNextStartedActivityForResult());
        host.onEvent(obj("event","pickStory","token",token,"owner",42));
        android.app.AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(previous,choices);
        assertEquals("Фото",choices.getListView().getItemAtPosition(0));
        assertNull(shadow.getNextStartedActivityForResult());
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(0);
        ShadowActivity.IntentForResult picker=shadow.getNextStartedActivityForResult();
        assertNotNull(picker);
        assertEquals("image/*",picker.intent.getType());
        files.pause();
        int ticket=ReflectionHelpers.getField(files,"generation");
        UploadFile upload=ReflectionHelpers.callConstructor(UploadFile.class,
            from(java.io.File.class,new java.io.File(host.getCacheDir(),"photo.jpg")),from(int.class,1080),from(int.class,1920));
        ReflectionHelpers.callInstanceMethod(files,"confirm",from(int.class,ticket),from(UploadFile.class,upload),
            from(android.graphics.Bitmap.class,null),from(String.class,"1 КБ"));
        android.app.AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(0,host.uploads);
        assertEquals("Опубликовать",prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).getText().toString());
        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.uploads);
        assertEquals(42,host.submitted.optLong("owner"));
    }
    @Test public void rowsAreRecycledAndSecretChatIsProtected() throws Exception {
        activity.onEvent(obj("event","auth","stage","Ready"));
        JSONObject chat=obj("id",7,"title","Лена","user",42,"write",true,"secret",1);
        JSONArray chats=new JSONArray().put(chat).put(obj("id",9,"title","Никита","unread",4));
        activity.onEvent(obj("event","chats","items",chats,"query",""));
        ListView list=first(ListView.class);
        View row=list.getAdapter().getView(0,null,list);
        assertSame(row,list.getAdapter().getView(1,row,list));
        JSONArray messages=new JSONArray().put(obj("id",16,"text","Привет","date",50));
        activity.onEvent(obj("event","history","chat",chat,"secretState","secretChatStateReady",
                "items",messages,"ads",new JSONArray(),"generation",1));
        assertTrue(secure());
        assertNotNull(label("Секретный чат"));
        first(EditText.class).setText("ответ");
        boolean send=false;
        for(View v:views())if("Отправить".contentEquals(String.valueOf(v.getContentDescription())))send=true;
        assertTrue(send);
        ListView history=first(ListView.class);
        assertNotNull(history.getAdapter().getView(1,null,history));
        activity.onEvent(obj("event","chats","items",chats,"query",""));
        assertFalse(secure());
    }
    @Test @Config(qualifiers="w320dp-h568dp-night-mdpi")
    public void narrowNightLayoutKeepsTheFormReachable(){
        assertTrue(activity.ui.dark);
        ScrollView scroll=first(ScrollView.class);
        scroll.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(520, View.MeasureSpec.EXACTLY));
        scroll.layout(0,0,320,520);
        assertTrue(label("Получить код").getHeight()>=48);
        assertTrue(first(EditText.class).getWidth()<=320);
    }
    @Test public void scheduledCommentPreservesNewerDraftAndWaitsForConfirmation(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        Comments comments=new Comments(host,-100,88);
        long token=host.lastComment.optLong("token");
        comments.event(obj("event","commentThread","token",token,"items",new JSONArray(),"write",true));
        EditText draft=ReflectionHelpers.getField(comments,"draft");
        Button send=ReflectionHelpers.getField(comments,"send");
        draft.setText("Встречаемся завтра");
        host.lastComment=null;
        assertTrue(send.performLongClick());
        Shadow.<ShadowAlertDialog>extract(ShadowAlertDialog.getLatestAlertDialog()).clickOnItem(1);
        Calendar when=Calendar.getInstance();
        when.add(Calendar.DAY_OF_YEAR,1);
        when.set(Calendar.SECOND,0);
        pickTime(when);
        assertNull(host.lastComment);
        ShadowAlertDialog.getLatestAlertDialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(when.getTimeInMillis()/1000,host.lastComment.optLong("sendAt"));
        assertFalse(send.isEnabled());
        draft.setText("Другой комментарий");
        comments.event(obj("event","commentSent","token",token,"ok",true));
        assertEquals("Другой комментарий",draft.getText().toString());
        assertTrue(send.isEnabled());
        comments.close();
    }

    @Test public void commentSendOptionsKeepDraftOnFailureAndIgnoreStaleChoice(){
        OfflineActivity host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        Comments comments=new Comments(host,-100,88);
        long token=host.lastComment.optLong("token");
        comments.event(obj("event","commentThread","token",token,"items",new JSONArray(),"write",true));
        EditText draft=ReflectionHelpers.getField(comments,"draft");
        Button send=ReflectionHelpers.getField(comments,"send");
        draft.setText("reply");
        assertTrue(send.performLongClick());
        android.app.AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();
        Shadow.<ShadowAlertDialog>extract(options).clickOnItem(0);
        assertTrue(host.lastComment.optBoolean("silent"));
        comments.event(obj("event","commentSent","token",token,"ok",false));
        assertEquals("reply",draft.getText().toString());
        assertTrue(send.performLongClick());
        options=ShadowAlertDialog.getLatestAlertDialog();
        draft.setText("changed");
        host.lastComment=null;
        Shadow.<ShadowAlertDialog>extract(options).clickOnItem(0);
        assertNull(host.lastComment);
        comments.close();
    }

}
