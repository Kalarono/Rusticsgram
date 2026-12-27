package io.rustics.gram;

import android.app.AlertDialog;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAccessibilityManager;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w320dp-h640dp-mdpi")
public class MessageActionsTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject pin, media, jump, selection, chooserRequest, openedMedia;
        String notice;
        boolean connected;
        @Override void connect(){
            if(connected)client.attach(this);
            else super.connect();
            connected=true;
        }
        @Override void notice(String text){notice=text;}
        @Override void cmd(String command,Object... fields){
            if(command.equals("pinMessage"))pin=obj(fields);
            else if(command.equals("selection"))selection=obj(fields);
            else if(command.equals("recipientsSearch"))chooserRequest=obj(fields);
            else if(command.equals("sharedMedia"))media=obj(fields);
            else if(command.equals("media"))openedMedia=obj(fields);
            else if(command.equals("sharedMediaJump"))jump=obj(fields);
            else super.cmd(command,fields);
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private ListView list;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        history(3,new JSONArray().put(obj("id",12,"text","Первое")).put(obj("id",23,"text","Второе")));
    }
    @After public void stop(){controller.pause().stop().destroy();}

    private void history(int generation,JSONArray rows){
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",77,"user",77,"title","Чат","write",true),"items",rows));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        list=ReflectionHelpers.getField(room,"list");
    }

    private void longPress(int position){
        View row=list.getAdapter().getView(position,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,position,list.getItemIdAtPosition(position)));
    }

    private static void choose(String label){
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        ListView choices=menu.getListView();
        for(int i=0;i<choices.getCount();i++){
            if(label.equals(choices.getItemAtPosition(i).toString())){
                Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(i);
                return;
            }
        }
        fail("Missing item: "+label);
    }

    private static View find(View v,String label){
        if(label.contentEquals(String.valueOf(v.getContentDescription()))
                || v instanceof TextView && label.contentEquals(((TextView)v).getText()))return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private void tap(String label){
        View v=find(host.getWindow().getDecorView(),label);
        assertNotNull(label,v);
        assertTrue(v.performClick());
    }

    @Test public void privatePinRequiresConfirmationAndStaleUnpinDoesNothing(){
        longPress(1);
        choose("Закрепить");
        assertNull(host.pin);
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(host.pin.optBoolean("pinned"));
        assertTrue(host.pin.optBoolean("onlySelf"));
        assertEquals(12,host.pin.optLong("id"));
        assertEquals(3,host.pin.optInt("generation"));
        host.pin=null;
        JSONArray pinned=new JSONArray().put(obj("id",12,"text","Первое","pinned",true));
        history(3,pinned);
        longPress(1);
        choose("Открепить");
        AlertDialog outdated=ShadowAlertDialog.getLatestAlertDialog();
        history(4,pinned);
        outdated.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.pin);
    }

    private void tapMessage(int position){
        View row=list.getAdapter().getView(position,null,list);
        list.performItemClick(row,position,list.getItemIdAtPosition(position));
    }

    private static void point(Ui.Rows rows,int action,float x,float y){
        MotionEvent event=MotionEvent.obtain(0,20,action,x,y,0);
        try{rows.captureTap(event);}finally{event.recycle();}
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void accessibilityClickAfterScrollingDoesNotRevealTheSpoilerUnderTheFinger(){
        ShadowAccessibilityManager manager=Shadow.extract(host.getSystemService(AccessibilityManager.class));
        manager.setEnabled(true);
        history(4,new JSONArray().put(obj("id",12,"text","Тайна!","spoiler",true,
                "entities",new JSONArray().put(obj("offset",0,"length",5,
                "type",obj("@type","textEntityTypeSpoiler"))))));
        focusFirstMessage();
        View row=list.getSelectedView();
        TextView text=(TextView)find(row,"Тайна!");
        assertNotNull(text);
        int[] location=new int[2];
        text.getLocationOnScreen(location);
        float x=location[0]+text.getTotalPaddingLeft()+text.getLayout().getLineWidth(0)/2f;
        float y=location[1]+text.getTotalPaddingTop()+text.getLayout().getLineBottom(0)/2f;
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        point(rows,MotionEvent.ACTION_DOWN,x,y-80);
        point(rows,MotionEvent.ACTION_MOVE,x,y);
        point(rows,MotionEvent.ACTION_UP,x,y);
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));
        assertTrue("Scroll release exposed the spoiler",RichText.hasHiddenText(text));
        point(rows,MotionEvent.ACTION_DOWN,x,y);
        point(rows,MotionEvent.ACTION_UP,x,y);
        assertTrue(row.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));
        assertTrue("Accessibility click reused a previous tap",RichText.hasHiddenText(text));
        point(rows,MotionEvent.ACTION_DOWN,x,y);
        point(rows,MotionEvent.ACTION_CANCEL,x,y);
        point(rows,MotionEvent.ACTION_UP,x,y);
        assertTrue(list.performItemClick(row,1,12));
        assertTrue("Cancelled touch exposed the spoiler",RichText.hasHiddenText(text));
        point(rows,MotionEvent.ACTION_DOWN,x,y);
        point(rows,MotionEvent.ACTION_UP,x,y);
        assertTrue(list.performItemClick(row,1,12));
        assertFalse("Direct touch should still reveal the spoiler",RichText.hasHiddenText(text));
    }

    @Test public void enterLetsTheReaderChooseAVisibleLinkBeforeConfirmingItsAddress(){
        JSONArray links=new JSONArray();
        for(int i=0;i<3;i++)links.put(obj("offset",i*4,"length",3,"type",
                obj("@type","textEntityTypeTextUrl","url","https://example.org/"+i)));
        links.put(obj("offset",8,"length",3,"type",obj("@type","textEntityTypeSpoiler")));
        history(4,new JSONArray().put(obj("id",1,"text","one two hid","media",JSONObject.NULL,"entities",links)));
        focusFirstMessage();
        list.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
        list.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
        ShadowLooper.idleMainLooper();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(choices);
        assertNotNull(choices.getListView());
        assertEquals(2,choices.getListView().getCount());
        assertNull(find(choices.getWindow().getDecorView(),"Открыть сообщение"));
        choose("two");
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(dialog.getWindow().getDecorView(),"https://example.org/1"));
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        assertNull(activity.getNextStartedActivity());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("https://example.org/1",activity.getNextStartedActivity().getDataString());
    }

    private void focusFirstMessage(){
        ShadowLooper.idleMainLooper();
        assertTrue(list.requestFocusFromTouch());
        list.setSelection(1);
        ShadowLooper.idleMainLooper();
        assertNotNull(list.getSelectedView());
    }

    private void rowMenu(){
        for(int action:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP})
            list.dispatchKeyEvent(new KeyEvent(1,1,action,KeyEvent.KEYCODE_F10,0,KeyEvent.META_SHIFT_ON));
        ShadowLooper.idleMainLooper();
    }

    @Test @Config(sdk={23,34}) public void keyboardBotActionsKeepIndicesAndCannotFollowTheUserToAnotherChat(){
        JSONObject button=obj("text","Готово","type","inlineKeyboardButtonTypeCallback","value","YWJj");
        JSONArray keyboard=new JSONArray().put(new JSONArray()
                .put(obj("text","Запрещено","type","inlineKeyboardButtonTypeUrl","value","file:///local"))
                .put(button));
        JSONArray items=new JSONArray().put(obj("id",88,"text","Выберите действие","inlineKeyboard",keyboard));
        history(4,items);
        focusFirstMessage();
        rowMenu();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(choices);
        assertEquals(1,choices.getListView().getCount());
        assertNull(host.lastInline);
        choose("Бот · Готово");
        assertEquals(88,host.lastInline.optLong("id"));
        assertEquals(4,host.lastInline.optLong("generation"));
        assertEquals(0,host.lastInline.optInt("row",-1));
        assertEquals(1,host.lastInline.optInt("column",-1));
        assertEquals("YWJj",host.lastInline.optJSONObject("button").optString("value"));
        host.lastInline=null;
        rowMenu();
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(choices,stale);
        host.onEvent(obj("event","history","generation",5,"chat",
                obj("id",19,"title","Другой чат","write",true),"items",items));
        Shadow.<ShadowAlertDialog>extract(stale).clickOnItem(0);
        assertNull(host.lastInline);
    }

    @Test @Config(sdk={23,34}) public void keyboardRevealsSpoilerOnlyAfterChoosingTheLabel(){
        history(4,new JSONArray().put(obj("id",12,"text","Тайна","spoiler",true,
                "entities",new JSONArray().put(obj("offset",0,"length",5,
                "type",obj("@type","textEntityTypeSpoiler"))))));
        focusFirstMessage();
        View text=find(list.getSelectedView(),"Тайна");
        assertNotNull(text);
        rowMenu();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(choices);
        assertEquals(1,choices.getListView().getCount());
        assertNull(text.createAccessibilityNodeInfo().getText());
        choose("Показать скрытый текст");
        assertEquals("Тайна",text.createAccessibilityNodeInfo().getText().toString());
    }

    @Test public void protectedMessagesDoNotOfferRowActionsEvenWithAnInlineKeyboard(){
        JSONObject button=obj("text","Готово","type","inlineKeyboardButtonTypeCallback","value","YWJj");
        JSONArray keyboard=new JSONArray().put(new JSONArray().put(button));
        for(String flag:new String[]{"timed","ephemeral"}){
            history(4,new JSONArray().put(obj("id",23,"text","Тайна",flag,true,"inlineKeyboard",keyboard,
                    "entities",new JSONArray().put(obj("offset",0,"length",5,
                    "type",obj("@type","textEntityTypeSpoiler"))))));
            focusFirstMessage();
            rowMenu();
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            assertNull(host.lastInline);
        }
    }

    @Test public void linkConfirmationDoesNotOutliveItsMessageOrChat(){
        // The Rust bridge serializes an explicit null media value for ordinary text.
        JSONArray original=new JSONArray().put(obj("id",42,"text","link","media",JSONObject.NULL,
                "entities",new JSONArray().put(obj("offset",0,"length",4,
                "type",obj("@type","textEntityTypeTextUrl","url","https://example.org")))));
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        for(boolean switchChat:new boolean[]{false,true}){
            history(switchChat?5:4,original);
            focusFirstMessage();
            list.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_ENTER));
            list.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_ENTER));
            ShadowLooper.idleMainLooper();
            AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(find(prompt.getWindow().getDecorView(),"https://example.org"));
            if(switchChat)host.onEvent(obj("event","history","generation",6,"chat",
                    obj("id",19,"title","Другой чат","write",true),"items",original));
            else history(4,new JSONArray().put(obj("id",42,"text","Изменено","timed",true)));
            ShadowLooper.idleMainLooper();
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(activity.getNextStartedActivity());
        }
    }

    @Test public void botUrlChecksTheExactButtonAgainOnConfirmation(){
        String url="https://example.org";
        JSONObject button=obj("text","Сайт","type","inlineKeyboardButtonTypeUrl","value",url);
        JSONArray buttons=new JSONArray().put(new JSONArray().put(button));
        JSONArray items=new JSONArray().put(obj("id",42,"text","Выбор","inlineKeyboard",buttons));
        history(4,items);
        ShadowLooper.idleMainLooper();
        JSONObject answer=obj("event","inlineAnswer","chat",77,"generation",4,"url",url,
                "source",obj("id",42,"row",0,"column",0,"button",button));
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        host.onEvent(answer);
        AlertDialog prompt=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(prompt.getWindow().getDecorView(),url));
        history(4,new JSONArray().put(obj("id",42,"text","Нет кнопок")));
        prompt.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(activity.getNextStartedActivity());
        host.onEvent(answer);
        assertSame(prompt,ShadowAlertDialog.getLatestAlertDialog());
        history(4,items);
        host.onEvent(answer);
        AlertDialog current=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(prompt,current);
        current.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(url,activity.getNextStartedActivity().getDataString());
    }

    @Test public void captionLinksKeepAnAttachmentActionOnlyForTheCurrentMessage(){
        JSONArray messages=new JSONArray().put(obj("id",42,"text","link","media",obj("kind","audio"),
                "entities",new JSONArray().put(obj("offset",0,"length",4,
                "type",obj("@type","textEntityTypeTextUrl","url","https://example.org")))));
        history(4,messages);
        tapMessage(1);
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertNull(host.openedMedia);
        assertEquals("Открыть сообщение",choices.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());
        choices.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(42,host.openedMedia.optLong("id"));
        assertTrue(host.openedMedia.optBoolean("playlist"));
        host.openedMedia=null;
        tapMessage(1);
        AlertDialog previous=ShadowAlertDialog.getLatestAlertDialog();
        history(5,messages);
        previous.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(host.openedMedia);
    }

    private void selectPair(){
        longPress(2);
        choose("Выбрать");
        tapMessage(1);
    }

    @Test public void copiesOnlyAfterMatchingResultAndBackKeepsDraft(){
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        android.widget.EditText draft=ReflectionHelpers.getField(room,"draft");
        draft.setText("Мой черновик");
        selectPair();
        View selected=list.getAdapter().getView(1,null,list);
        assertTrue(selected.isActivated());
        tap("Копировать выбранные");
        JSONObject request=host.selection;
        assertEquals("copy",request.optString("action"));
        assertEquals("[12,23]",request.optJSONArray("ids").toString());
        long token=request.optLong("token");
        android.content.ClipboardManager clipboard=host.getSystemService(android.content.ClipboardManager.class);
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("test","Исходный текст"));
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,"token",token+1,
            "ok",true,"text","Старый ответ"));
        assertEquals("Исходный текст",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "ok",true,"text","Первое\nВторое"));
        assertEquals("Первое\nВторое",clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        assertFalse(list.getAdapter().getView(1,selected,list).isActivated());
        selectPair();
        host.back();
        assertSame(room,ReflectionHelpers.getField(host,"conversation"));
        assertFalse(list.getAdapter().getView(1,null,list).isActivated());
        assertEquals("Мой черновик",draft.getText().toString());
    }

    private void confirm(AlertDialog dialog){
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
    }

    @Test public void deletingRequiresACommonChoiceAndFreshConfirmation(){
        selectPair();
        tap("Удалить выбранные");
        JSONObject request=host.selection;
        assertEquals("deleteOptions",request.optString("action"));
        long token=request.optLong("token");
        host.onEvent(obj("event","selectionDeleteChoices","chat",77,"generation",3,"token",token,
            "local",false,"all",true));
        AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals(1,options.getListView().getCount());
        choose("У всех");
        assertSame(request,host.selection);
        confirm(ShadowAlertDialog.getLatestAlertDialog());
        assertEquals("delete",host.selection.optString("action"));
        assertTrue(host.selection.optBoolean("revoke"));
        assertEquals(token,host.selection.optLong("token"));
        assertEquals("[12,23]",host.selection.optJSONArray("ids").toString());
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "ok",false,"error","Нет прав"));
        tap("Удалить выбранные");
        token=host.selection.optLong("token");
        host.onEvent(obj("event","selectionDeleteChoices","chat",77,"generation",3,"token",token,
            "local",true,"all",false));
        choose("У меня");
        AlertDialog stale=ShadowAlertDialog.getLatestAlertDialog();
        history(4,new JSONArray().put(obj("id",12,"text","Другая тема")));
        host.selection=null;
        confirm(stale);
        assertNull(host.selection);
    }

    @Test public void losingSelectedRowsNeverSilentlyChangesTheMessageSet(){
        selectPair();
        tap("Удалить выбранные");
        long token=host.selection.optLong("token");
        history(3,new JSONArray().put(obj("id",12,"text","Первое")));
        assertEquals("cancel",host.selection.optString("action"));
        assertEquals(token,host.selection.optLong("token"));
        assertFalse(list.getAdapter().getView(1,null,list).isActivated());
    }

    private ListView choices(View v){
        if(v instanceof ListView)return (ListView)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=choices(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    private AlertDialog chooseTarget(){
        tap("Переслать выбранные");
        JSONObject request=host.chooserRequest;
        assertTrue(request.optBoolean("forward"));
        host.onEvent(obj("event","recipients","session",request.optLong("session"),
            "serial",request.optLong("serial"),"items",new JSONArray().put(obj("id",55,"title","Папа"))));
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        ListView targets=choices(dialog.getWindow().getDecorView());
        targets.performItemClick(targets.getAdapter().getView(0,null,targets),0,0);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test @Config(sdk=23) public void forwardConfirmsOnceAndReportsPartialAcceptanceOnAndroidSix(){
        selectPair();
        AlertDialog question=chooseTarget();
        assertNull(host.selection);
        confirm(question);
        assertEquals("forward",host.selection.optString("action"));
        assertEquals(55,host.selection.optLong("target"));
        assertEquals("[12,23]",host.selection.optJSONArray("ids").toString());
        long token=host.selection.optLong("token");
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "ok",false,"forwarded",1,"total",2));
        assertTrue(host.notice.contains("1 из 2"));
        assertFalse(list.getAdapter().getView(1,null,list).isActivated());
    }

    @Test public void changedAccountCannotConfirmForward(){
        selectPair();
        AlertDialog question=chooseTarget();
        int epoch=host.client.epoch();
        try{
            ReflectionHelpers.setField(host.client,"epoch",epoch+1);
            confirm(question);
            assertNull(host.selection);
        }finally{
            ReflectionHelpers.setField(host.client,"epoch",epoch);
        }
    }

    @Test public void toolbarFitsNarrowScreensAndProtectedChatsOnlyOfferDeletion(){
        selectPair();
        View decor=host.getWindow().getDecorView();
        int width=320, height=640;
        decor.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        decor.layout(0,0,width,height);
        int end=0;
        for(String label:new String[]{"Снять выделение","Выбрано 2","Копировать выбранные",
                "Переслать выбранные","Удалить выбранные"}){
            View v=find(decor,label);
            assertNotNull(label,v);
            assertTrue(label,v.isShown());
            int[] location=new int[2];
            v.getLocationInWindow(location);
            assertTrue(label,location[0]>=end);
            end=location[0]+v.getWidth();
            assertTrue(label,end<=width);
            assertTrue(label,v.getWidth()>=48);
        }
        host.onEvent(obj("event","history","generation",3,"chat",
            obj("id",77,"title","Чат","user",77,"protected",true),
            "items",new JSONArray().put(obj("id",12,"text","X")).put(obj("id",23,"text","Y"))));
        assertFalse(find(decor,"Копировать выбранные").isShown());
        assertFalse(find(decor,"Переслать выбранные").isShown());
        assertTrue(find(decor,"Удалить выбранные").isShown());
    }

    @Test public void secretChatKeepsDeleteOnlyAndProtectsTheConfirmation(){
        host.onEvent(obj("event","history","generation",5,"chat",obj("id",90,"secret",1,"title","Закрытый"),
            "items",new JSONArray().put(obj("id",12,"text","X")).put(obj("id",23,"text","Y"))));
        list=ReflectionHelpers.getField(ReflectionHelpers.getField(host,"conversation"),"list");
        selectPair();
        View decor=host.getWindow().getDecorView();
        assertFalse(find(decor,"Копировать выбранные").isShown());
        assertFalse(find(decor,"Переслать выбранные").isShown());
        tap("Удалить выбранные");
        host.onEvent(obj("event","selectionDeleteChoices","chat",90,"generation",5,
            "token",host.selection.optLong("token"),"all",true));
        int secure=android.view.WindowManager.LayoutParams.FLAG_SECURE;
        assertTrue((ShadowAlertDialog.getLatestAlertDialog().getWindow().getAttributes().flags & secure)!=0);
        choose("У всех");
        assertTrue((ShadowAlertDialog.getLatestAlertDialog().getWindow().getAttributes().flags & secure)!=0);
    }

    @Test public void dismissingSelectionAfterForwardStillReportsPartialAcceptance(){
        selectPair();
        confirm(chooseTarget());
        JSONObject forward=host.selection;
        long token=forward.optLong("token");
        host.back();
        assertSame(forward,host.selection);
        assertFalse(list.getAdapter().getView(1,null,list).isActivated());
        longPress(1);
        choose("Выбрать");
        assertFalse(list.getAdapter().getView(1,null,list).isActivated());
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "ok",false,"forwarded",1,"total",2));
        assertTrue(host.notice.contains("1 из 2"));
        selectPair();
        assertTrue(list.getAdapter().getView(1,null,list).isActivated());
    }

    private void deliver(JSONObject event){
        ReflectionHelpers.callInstanceMethod(host.client,"deliver",
            from(JSONObject.class,event),from(int.class,host.client.epoch()));
    }

    @Test public void backgroundForwardReceiptIsShownOnceWhenTheChatReturns(){
        selectPair();
        confirm(chooseTarget());
        long token=host.selection.optLong("token");
        host.notice=null;
        controller.pause().stop();
        deliver(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "receipt",true,"ok",false,"forwarded",1,"total",2));
        deliver(obj("event","selectionResult","chat",77,"generation",3,"token",token-1,
            "ok",true,"text","Содержимое буфера обмена"));
        assertNull(host.notice);
        controller.restart().start().resume();
        assertEquals("Принято к пересылке 1 из 2",host.notice);
        host.notice=null;
        controller.pause().stop();
        ReflectionHelpers.callInstanceMethod(host.client,"deliver",from(JSONObject.class,
            obj("event","selectionResult","chat",77,"generation",3,"token",token,
                "receipt",true,"ok",false,"error","Другой профиль")),from(int.class,host.client.epoch()-1));
        controller.restart().start().resume();
        assertNull(host.notice);
    }

    @Test public void lateDeletionFailureDoesNotClearANewSelectionAfterResume(){
        selectPair();
        tap("Удалить выбранные");
        long token=host.selection.optLong("token");
        host.onEvent(obj("event","selectionDeleteChoices","chat",77,"generation",3,
            "token",token,"local",true));
        choose("У меня");
        confirm(ShadowAlertDialog.getLatestAlertDialog());
        controller.pause().stop();
        controller.restart().start().resume();
        selectPair();
        host.notice=null;
        deliver(obj("event","selectionResult","chat",77,"generation",2,"token",token,
            "receipt",true,"ok",false,"error","Другая тема"));
        assertNull(host.notice);
        deliver(obj("event","selectionResult","chat",77,"generation",3,"token",token,
            "receipt",true,"ok",false,"error","Удаление не подтверждено"));
        assertEquals("Удаление не подтверждено",host.notice);
        assertTrue(list.getAdapter().getView(1,null,list).isActivated());
    }

    @Test public void rowRemovalDoesNotSwallowTheResultOfConfirmedDeletion(){
        selectPair();
        tap("Удалить выбранные");
        long token=host.selection.optLong("token");
        host.onEvent(obj("event","selectionDeleteChoices","chat",77,"generation",3,
            "token",token,"local",true));
        choose("У меня");
        confirm(ShadowAlertDialog.getLatestAlertDialog());
        history(3,new JSONArray());
        assertEquals("delete",host.selection.optString("action"));
        host.onEvent(obj("event","selectionResult","chat",77,"generation",3,
            "token",token,"ok",false,"error","Удаление не подтверждено"));
        assertEquals("Удаление не подтверждено",host.notice);
    }

    @Test public void opensPinnedMessagesFromChatMenuAndJumpsToTheRefreshedRow(){
        tap("Действия с чатом");
        choose("Закреплённые сообщения");
        assertEquals("pinned",host.media.optString("category"));
        assertEquals(77,host.media.optLong("chat"));
        assertEquals(3,host.media.optLong("generation"));
        long token=host.media.optLong("token");
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        SharedMedia pins=ReflectionHelpers.getField(room,"sharedMedia");
        ListView results=ReflectionHelpers.getField(pins,"items");
        JSONArray old=new JSONArray().put(obj("id",12,"text","Первое"));
        host.onEvent(obj("event","sharedMedia","chat",77,"generation",3,"category","pinned",
            "token",token,"items",old));
        assertTrue(results.getItemAtPosition(0).toString().startsWith("Первое"));
        host.onEvent(obj("event","sharedMedia","chat",77,"generation",3,"category","pinned",
            "token",token,"items",old,"loading",true));
        assertFalse(results.isEnabled());
        host.onEvent(obj("event","sharedMedia","chat",77,"generation",3,"category","pinned",
            "token",token,"items",new JSONArray().put(obj("id",23,"text","Второе"))));
        host.onEvent(obj("event","sharedMedia","chat",77,"generation",3,"category","pinned",
            "token",token-1,"items",old));
        assertTrue(results.isEnabled());
        assertTrue(results.getItemAtPosition(0).toString().startsWith("Второе"));
        assertTrue(results.performItemClick(results.getAdapter().getView(0,null,results),0,0));
        assertEquals(23,host.jump.optLong("id"));
        assertEquals(token,host.jump.optLong("token"));
    }
}
