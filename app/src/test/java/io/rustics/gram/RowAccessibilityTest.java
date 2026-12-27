package io.rustics.gram;

import android.content.Context;
import android.content.res.Configuration;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import java.util.Collections;

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h640dp-mdpi")
public class RowAccessibilityTest {
    public static class LargeTextActivity extends ScreenTest.OfflineActivity {
        @Override protected void attachBaseContext(Context base){
            Configuration config=new Configuration(base.getResources().getConfiguration());
            config.fontScale=2f;
            super.attachBaseContext(base.createConfigurationContext(config));
        }
    }

    private static String descriptionContaining(View view,String word) {
        CharSequence description=view.getContentDescription();
        if(description!=null && description.toString().contains(word))return description.toString();
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                String found=descriptionContaining(group.getChildAt(i),word);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static TextView textViewWith(View view,String text) {
        if(view instanceof TextView && text.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                TextView found=textViewWith(group.getChildAt(i),text);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void chatRowsAnnouncePinAndUnreadStateAndResetWhenReused() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity activity=controller.get();
        try {
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(false);
            rows.setChatListContext(0,"");
            rows.set(new JSONArray()
                    .put(obj("id",1,"title","Чат","text","Привет","unread",2,
                            "positions",new JSONArray().put(obj("order",1,"is_pinned",true,
                                    "list",obj("@type","chatListMain")))))
                    .put(obj("id",2,"title","Другой чат","text","Готово","unread",0)));
            FrameLayout parent=new FrameLayout(activity);
            View row=rows.getView(0,null,parent);
            String first=String.valueOf(row.getContentDescription());
            assertTrue(first,first.contains("Чат"));
            assertTrue(first,first.contains("Закреплён"));
            assertTrue(first,first.contains("Непрочитанных сообщений: 2"));
            assertTrue(first,first.contains("Привет"));
            assertSame(row,rows.getView(1,row,parent));
            String second=String.valueOf(row.getContentDescription());
            assertTrue(second,second.contains("Другой чат"));
            assertFalse(second,second.contains("Закреплён"));
            assertFalse(second,second.contains("Непрочитанных"));
            assertFalse(second,second.contains("Привет"));
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void messageRowsAnnounceSelectionPinAndOutgoingReadStateWhenReused() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity activity=controller.get();
        try {
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(true);
            rows.readOutbox=8;
            rows.selected=Collections.singleton(8L);
            rows.set(new JSONArray()
                    .put(obj("id",8,"date",100,"text","Первое","out",true,"pinned",true))
                    .put(obj("id",9,"date",101,"text","Второе","out",true)));
            FrameLayout parent=new FrameLayout(activity);
            View row=rows.getView(0,null,parent);
            String selected=descriptionContaining(row,"Выбрано");
            assertNotNull(selected);
            assertTrue(selected,selected.contains("Закреплённое сообщение"));
            assertTrue(selected,selected.contains("Прочитано"));
            rows.selected=Collections.emptySet();
            assertSame(row,rows.getView(1,row,parent));
            assertNotNull(descriptionContaining(row,"Отправлено"));
            assertNull(descriptionContaining(row,"Выбрано"));
            assertNull(descriptionContaining(row,"Закреплённое сообщение"));
            assertNull(descriptionContaining(row,"Прочитано"));
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void disappearingTextIsHiddenFromAccessibilityAndReusedLinksAndButtonsStillWork() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity activity=controller.get();
        try {
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(true);
            long[] opened={0};
            rows.openComments=id->opened[0]=id;
            rows.set(new JSONArray()
                    .put(obj("id",1,"text","Личный текст","timed",true))
                    .put(obj("id",2,"text","Сайт","comments",3,"entities",new JSONArray().put(
                            obj("offset",0,"length",4,"type",obj("@type","textEntityTypeTextUrl",
                                    "url","https://example.org"))))));
            FrameLayout parent=new FrameLayout(activity);
            View row=rows.getView(0,null,parent);
            TextView secret=textViewWith(row,"Личный текст");
            assertNotNull(secret);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,secret.getImportantForAccessibility());
            assertNotNull(descriptionContaining(row,"Исчезающее сообщение"));
            assertSame(row,rows.getView(1,row,parent));
            TextView link=textViewWith(row,"Сайт");
            assertNotNull(link);
            assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,link.getImportantForAccessibility());
            assertTrue(link.getText() instanceof Spanned);
            ClickableSpan[] links=((Spanned)link.getText()).getSpans(0,4,ClickableSpan.class);
            assertEquals(1,links.length);
            links[0].onClick(link);
            assertNotNull(ShadowAlertDialog.getLatestAlertDialog());
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
            ShadowAlertDialog.getLatestAlertDialog().dismiss();
            TextView comments=textViewWith(row,"Комментарии · 3");
            assertNotNull(comments);
            assertTrue(comments.performClick());
            assertEquals(2,opened[0]);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static int action(TextView view,String label){
        AccessibilityNodeInfo node=view.createAccessibilityNodeInfo();
        try {
            for(AccessibilityNodeInfo.AccessibilityAction action:node.getActionList())
                if(label.contentEquals(String.valueOf(action.getLabel())))return action.getId();
            return 0;
        } finally {node.recycle();}
    }

    @Test @Config(sdk={23,34}) public void messageLinksRequireConfirmationAndDoNotBypassSpoilers(){
        try(ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup()){
            ScreenTest.OfflineActivity host=controller.get();
            Ui ui=new Ui(host);
            Ui.Rows rows=ui.new Rows(true);
            JSONArray links=new JSONArray().put(obj("offset",0,"length",4,
                    "type",obj("@type","textEntityTypeTextUrl","url","https://example.org")));
            rows.set(new JSONArray()
                    .put(obj("id",1,"text","Сайт","spoiler",true,"entities",new JSONArray().put(links.opt(0))
                            .put(obj("offset",0,"length",4,"type",obj("@type","textEntityTypeSpoiler")))))
                    .put(obj("id",2,"text","Сайт","timed",true,"entities",links))
                    .put(obj("id",3,"text","Текст")));
            FrameLayout parent=new FrameLayout(host);
            View row=rows.getView(0,null,parent);
            TextView target=textViewWith(row,"Сайт");
            assertEquals(0,action(target,"Ссылки"));
            assertTrue(target.performAccessibilityAction(action(target,"Показать скрытый текст"),null));
            int open=action(target,"Ссылки");
            assertNotEquals(0,open);
            assertTrue(target.performAccessibilityAction(open,null));
            android.app.AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(textViewWith(dialog.getWindow().getDecorView(),"https://example.org"));
            assertNull(org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
            dialog.dismiss();
            for(int i=1;i<3;i++){
                assertSame(row,rows.getView(i,row,parent));
                assertEquals(0,action(target,"Ссылки"));
                assertFalse(target.performAccessibilityAction(open,null));
            }
        }
    }

    @Test public void disappearingQuotesDoNotRestoreLinksWhenSplitIntoSegments(){
        try(ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup()){
            ScreenTest.OfflineActivity host=controller.get();
            Ui ui=new Ui(host);
            Ui.Rows rows=ui.new Rows(true);
            JSONArray links=new JSONArray().put(obj("offset",0,"length",4,
                    "type",obj("@type","textEntityTypeTextUrl","url","https://example.org")));
            JSONArray entities=new JSONArray().put(links.opt(0)).put(obj("offset",0,"length",4,
                    "type",obj("@type","textEntityTypeExpandableBlockQuote")));
            rows.set(new JSONArray().put(obj("id",3,"timed",true,"text","Сайт","entities",entities,
                    "reply",obj("quote",obj("text","Блог","entities",links)))));
            View row=rows.getView(0,null,new FrameLayout(host));
            for(String label:new String[]{"Сайт","Блог"}){
                TextView view=textViewWith(row,label);
                assertNotNull(view);
                assertEquals(0,action(view,"Ссылки"));
            }
            assertFalse(rows.tap(row));
        }
    }

    @Test public void formattingInAPhotoCaptionDoesNotSuppressTheMediaSpoilerWarning(){
        try(ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup()){
            Ui.Rows rows=new Ui(controller.get()).new Rows(true);
            rows.set(new JSONArray().put(obj("id",1,"text","Фото","spoiler",true,"media",obj("kind","photo"),
                    "entities",new JSONArray().put(obj("offset",0,"length",4,
                    "type",obj("@type","textEntityTypeBold")))))
                    .put(obj("id",2,"text","Фото","media",obj("kind","photo"))));
            FrameLayout parent=new FrameLayout(controller.get());
            View row=rows.getView(0,null,parent);
            assertNotNull(descriptionContaining(row,"Спойлер"));
            assertSame(row,rows.getView(1,row,parent));
            assertNull(descriptionContaining(row,"Спойлер"));
        }
    }

    @Test public void spoilerTextIsAbsentFromAccessibilityNodesUntilRevealed() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity activity=controller.get();
        try {
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(true);
            rows.set(new JSONArray().put(obj("id",1,"text","Тайна","spoiler",true,
                    "entities",new JSONArray().put(obj("offset",0,"length",5,
                            "type",obj("@type","textEntityTypeSpoiler"))))));
            View row=rows.getView(0,null,new FrameLayout(activity));
            TextView spoiler=textViewWith(row,"Тайна");
            assertNotNull(spoiler);
            assertEquals("Сообщение со скрытым текстом",spoiler.getContentDescription());
            assertNotNull(spoiler.getAccessibilityDelegate());
            AccessibilityNodeInfo node=AccessibilityNodeInfo.obtain();
            spoiler.getAccessibilityDelegate().onInitializeAccessibilityNodeInfo(spoiler,node);
            assertNull(node.getText());
            assertEquals("Сообщение со скрытым текстом",node.getContentDescription());
            int reveal=0;
            for(AccessibilityNodeInfo.AccessibilityAction action:node.getActionList())
                if("Показать скрытый текст".equals(action.getLabel()))reveal=action.getId();
            assertNotEquals(0,reveal);
            assertTrue(spoiler.performAccessibilityAction(reveal,null));
            assertNull(spoiler.getContentDescription());
            assertFalse(spoiler.performAccessibilityAction(reveal,null));
            AccessibilityNodeInfo visible=spoiler.createAccessibilityNodeInfo();
            assertEquals("Тайна",visible.getText().toString());
            visible.recycle();
            node.recycle();
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers="w320dp-h640dp-xhdpi")
    public void narrowHeaderKeepsWholeTitleAndInitialsInsideTheirCircle(){
        android.content.SharedPreferences prefs=AppSettings.preferences(org.robolectric.RuntimeEnvironment.getApplication());
        prefs.edit().putInt("ui.scale",120).apply();
        try(ActivityController<LargeTextActivity> controller=Robolectric.buildActivity(LargeTextActivity.class).setup()){
            LargeTextActivity host=controller.get();
            host.onEvent(obj("event","auth","stage","Ready"));
            host.onEvent(obj("event","chats","items",new JSONArray().put(
                    obj("id",7,"title","Новогодние каникулы на Байкале","text","Встретимся завтра?","unread",1204)),
                    "query","","more",false));
            View root=host.getWindow().getDecorView();
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            for(int width:new int[]{640,1120,640}){
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1280,View.MeasureSpec.EXACTLY));
                root.layout(0,0,width,1280);
                TextView heading=textViewWith(root,"Чаты");
                assertNotNull(heading);
                assertEquals(1,heading.getLineCount());
                assertEquals(0,heading.getLayout().getEllipsisCount(0));
                TextView avatar=textViewWith(root,"НБ");
                assertNotNull(avatar);
                assertEquals(1,avatar.getLineCount());
                assertTrue(avatar.getPaint().measureText("НБ")<=.8f*avatar.getWidth());
                assertNotNull(descriptionContaining(root,"Непрочитанных сообщений: 1204"));
            }
        }finally{
            prefs.edit().remove("ui.scale").apply();
        }
    }

    @Test public void largeSystemFontLetsChatTitleAndPreviewWrap() {
        ActivityController<LargeTextActivity> controller=Robolectric.buildActivity(LargeTextActivity.class).setup();
        LargeTextActivity activity=controller.get();
        try {
            assertEquals(2f,activity.getResources().getConfiguration().fontScale,.01f);
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(false);
            String title="Длинное название чата", preview="Длинный текст последнего сообщения";
            rows.set(new JSONArray().put(obj("id",1,"title",title,"text",preview,"unread",12)));
            View row=rows.getView(0,null,new FrameLayout(activity));
            TextView titleView=textViewWith(row,title), previewView=textViewWith(row,preview);
            assertNotNull(titleView);
            assertNotNull(previewView);
            assertTrue(titleView.getMaxLines()>1);
            assertTrue(previewView.getMaxLines()>1);
        } finally {
            controller.pause().stop().destroy();
        }
    }

    @Test public void chatDescriptionsExcludeProtectedAndHiddenPreviews() {
        ActivityController<ScreenTest.OfflineActivity> controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        ScreenTest.OfflineActivity activity=controller.get();
        try {
            Ui ui=new Ui(activity);
            Ui.Rows rows=ui.new Rows(false);
            rows.set(new JSONArray()
                    .put(obj("id",1,"title","Чат","text","Личные данные","secret",1))
                    .put(obj("id",2,"title","Чат","text","Личные данные","protected",true))
                    .put(obj("id",3,"title","Чат","text","Личные данные","spoiler",true))
                    .put(obj("id",4,"title","Чат","text","Личные данные","timed",true))
                    .put(obj("id",5,"title","Чат","text","Личные данные","lastProtected",true)));
            FrameLayout parent=new FrameLayout(activity);
            View row=null;
            for(int i=0;i<rows.getCount();i++){
                row=rows.getView(i,row,parent);
                assertFalse(String.valueOf(row.getContentDescription()).contains("Личные данные"));
            }
            rows.set(new JSONArray().put(obj("id",5,"title","Чат","text","Обычное сообщение","lastProtected",false)));
            assertTrue(String.valueOf(rows.getView(0,row,parent).getContentDescription()).contains("Обычное сообщение"));
        } finally {
            controller.pause().stop().destroy();
        }
    }
}
