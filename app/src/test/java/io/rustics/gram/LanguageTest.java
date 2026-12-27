package io.rustics.gram;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class LanguageTest {
    private ActivityController<ScreenTest.OfflineActivity> controller;
    private SharedPreferences prefs;

    @Before public void prepare(){
        prefs=AppSettings.preferences(RuntimeEnvironment.getApplication());
        prefs.edit().remove("ui.language").apply();
    }

    private ScreenTest.OfflineActivity launch(String language){
        prefs.edit().putString("ui.language",language).apply();
        controller=Robolectric.buildActivity(ScreenTest.OfflineActivity.class).setup();
        return controller.get();
    }

    @After public void close(){
        prefs.edit().remove("ui.language").remove("ui.scale").apply();
        if(controller!=null)controller.pause().stop().destroy();
    }

    private TextView text(View v,String value){
        if(v instanceof TextView && value.contentEquals(((TextView)v).getText()))return (TextView)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){
                TextView found=text(group.getChildAt(i),value);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void signedOutUserCanSwitchLanguageAndReopenSettings(){
        ScreenTest.OfflineActivity host=launch("unsupported");
        assertNotNull(text(host.getWindow().getDecorView(),"Получить код"));
        new AppSettings(host).show(false);
        TextView title=text(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),"Язык");
        assertNotNull(title);
        View row=(View)title.getParent();
        assertTrue(row.isFocusable());
        assertTrue(row.performClick());
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("English",choices.getListView().getItemAtPosition(1));
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(1);
        ShadowLooper.idleMainLooper();
        assertEquals("en",prefs.getString("ui.language",""));
        host=controller.get();
        assertNotNull(text(host.getWindow().getDecorView(),"Get code"));
        new AppSettings(host).show(false);
        View settings=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        assertNotNull(text(settings,"Language"));
        assertNotNull(text(settings,"Standard"));
        assertNotNull(text(settings,"System"));
        assertTrue(text(settings,"Accessibility").isAccessibilityHeading());
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE,
                ReflectionHelpers.<TextView>getField(host,"error").getAccessibilityLiveRegion());
    }

    @Test public void signedInUserCanChangeBackWithKeyboardAndKeepSystemScale(){
        prefs.edit().putInt("ui.scale",110).apply();
        ScreenTest.OfflineActivity host=launch("en");
        host.onEvent(obj("event","auth","stage","Ready"));
        assertEquals("1 file",Texts.quantity(R.plurals.cache_files,1));
        assertEquals("21 files",Texts.quantity(R.plurals.cache_files,21));
        new AppSettings(host).show(true);
        View settings=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        ShadowLooper.idleMainLooper();
        settings.measure(View.MeasureSpec.makeMeasureSpec(320,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(568,View.MeasureSpec.EXACTLY));
        settings.layout(0,0,320,568);
        View row=(View)text(settings,"Language").getParent();
        assertEquals("Language, English",row.getContentDescription());
        assertTrue("focusable="+row.isFocusable()+" touch mode="+row.isInTouchMode()
                +" size="+row.getWidth()+"x"+row.getHeight(),row.requestFocusFromTouch());
        int key=android.view.KeyEvent.KEYCODE_DPAD_CENTER;
        assertTrue(row.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN,key)));
        assertTrue(row.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP,key)));
        ShadowLooper.idleMainLooper();
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        assertEquals("Русский",choices.getListView().getItemAtPosition(0));
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(0);
        ShadowLooper.idleMainLooper();
        assertEquals("ru",prefs.getString("ui.language",""));
        assertEquals("21 файл",Texts.quantity(R.plurals.cache_files,21));
        assertEquals("22 файла",Texts.quantity(R.plurals.cache_files,22));
        assertEquals("11 файлов",Texts.quantity(R.plurals.cache_files,11));
        assertEquals(110,AppSettings.interfaceScale(controller.get()));
    }

    @Test @Config(sdk={23,34}) public void deviceToolsWorkBeforeLoginAndAccountControlsRequireSignIn(){
        ScreenTest.OfflineActivity host=launch("ru");
        new AppSettings(host).show(false);
        AlertDialog publicSettings=ShadowAlertDialog.getLatestAlertDialog();
        View publicRows=publicSettings.getWindow().getDecorView();
        assertNull(text(publicRows,"Устройства"));
        assertNull(text(publicRows,"Конфиденциальность"));
        assertNull(text(publicRows,"Мой профиль"));
        assertNotNull(text(publicRows,"Отчёт о сбое"));
        TextView transfer=text(publicRows,"Перенос настроек");
        assertNotNull(transfer);
        ((View)transfer.getParent()).performClick();
        AlertDialog tools=ShadowAlertDialog.getLatestAlertDialog();
        assertNotSame(publicSettings,tools);
        assertEquals(2,tools.getListView().getCount());
        tools.dismiss();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",42,"name","Me"));
        new AppSettings(host).show(true);
        View privateRows=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        for(String label:new String[]{"Устройства","Мой профиль","Конфиденциальность","Отчёт о сбое"}){
            TextView found=text(privateRows,label);
            assertNotNull(label,found);
            View action=(View)found.getParent();
            assertTrue(action.isFocusable());
            assertTrue(action.getContentDescription().toString().startsWith(label+", "));
        }
    }

    @Test public void deliveryStateFollowsTheLanguageAfterProcessRestart(){
        ScreenTest.OfflineActivity host=launch("ru");
        Push.connect(host,"example.synthetic.distributor");
        host.toggleAlerts();
        AlertDialog first=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(text(first.getWindow().getDecorView(),"Уведомления · Регистрация…"));
        first.dismiss();
        controller.pause().stop().destroy();
        host=launch("en");
        host.toggleAlerts();
        AlertDialog after=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(text(after.getWindow().getDecorView(),"Notifications · Registering…"));
        after.dismiss();
        prefs.edit().putString("push.status","UnifiedPush подключён").apply();
        host.toggleAlerts();
        assertNotNull(text(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView(),
                "Notifications · UnifiedPush connected"));
    }

    @Test public void alphaFiveRejectionsSurviveUpgradeInBothLanguages(){
        ScreenTest.OfflineActivity host=launch("en");
        prefs.edit().putString("push.status","Поставщик отклонил регистрацию").apply();
        assertEquals("The distributor rejected registration",Push.statusText(host,"fallback"));
        prefs.edit().putString("push.status","Telegram отклонил регистрацию").apply();
        assertEquals("Telegram rejected registration",Push.statusText(host,"fallback"));
        controller.pause().stop().destroy();
        host=launch("ru");
        assertEquals("Telegram отклонил регистрацию",Push.statusText(host,"fallback"));
        prefs.edit().putString("push.status","Поставщик отклонил регистрацию").apply();
        assertEquals("Поставщик отклонил регистрацию",Push.statusText(host,"fallback"));
        prefs.edit().putString("push.status","unknown legacy status").apply();
        assertEquals("fallback",Push.statusText(host,"fallback"));
    }

    @Test public void customTimersUseSecondsInEnglish(){
        ScreenTest.OfflineActivity host=launch("en");
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","history","generation",7,"items",new JSONArray(),
                "chat",obj("id",77,"secret",1,"timer",12,"title","Alice","write",true),
                "secretState","secretChatStateReady"));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.callInstanceMethod(room,"secretMenu");
        AlertDialog choices=ShadowAlertDialog.getLatestAlertDialog();
        String timer=String.valueOf(choices.getListView().getItemAtPosition(1));
        assertTrue(timer,timer.endsWith("12 s"));
    }

    @Test @Config(sdk={23,34}) public void storyTimesUseTheAppLanguageWhenSystemLocaleIsDifferent(){
        Locale previous=Locale.getDefault();
        try{
            checkStoryTimes("ru",Locale.ENGLISH,"2 минуты назад","2 часа назад","1 день назад","только что");
            // Robolectric 4.14.1's pre-N ShadowNativePluralRules only distinguishes 1 from other.
            if(android.os.Build.VERSION.SDK_INT>=24){
                assertEquals("8 минут назад",Texts.quantity(R.plurals.story_minutes_ago,8));
                assertEquals("21 минуту назад",Texts.quantity(R.plurals.story_minutes_ago,21));
            }
            controller.pause().stop().destroy();
            checkStoryTimes("en",new Locale("ru"),"2 minutes ago","2 hours ago","1 day ago","just now");
        }finally{Locale.setDefault(previous);}
    }

    private void checkStoryTimes(String language,Locale system,String... expected){
        ScreenTest.OfflineActivity host=launch(language);
        host.onEvent(obj("event","auth","stage","Ready"));
        Locale.setDefault(system);
        long now=System.currentTimeMillis()/1000;
        JSONArray items=new JSONArray();
        for(long age:new long[]{150,2*3600+5,86400+60,10})
            items.put(obj("id",1,"story",items.length()+1,"title","Alice","date",now-age));
        long older=now-8*86400;
        items.put(obj("id",1,"story",items.length()+1,"title","Alice","date",older));
        ReflectionHelpers.setField(host,"wantStories",true);
        host.onEvent(obj("event","stories","items",items));
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        for(int i=0;i<expected.length;i++)
            assertEquals("Alice  ·  "+expected[i],picker.getListView().getItemAtPosition(i).toString());
        String date=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM,
                java.text.DateFormat.SHORT,new Locale(language)).format(new java.util.Date(older*1000));
        assertEquals("Alice  ·  "+date,picker.getListView().getItemAtPosition(expected.length).toString());
        picker.dismiss();
        assertEquals(system,Locale.getDefault());
    }

    @Test public void emojiPickerAndNumberedChoicesUseTheSelectedLanguage(){
        checkEmojiDialogs("ru","Выберите эмодзи","Наборы кастомных эмодзи","Открыть кастомный эмодзи","Эмодзи 1");
        controller.pause().stop().destroy();
        checkEmojiDialogs("en","Select emoji","Custom emoji sets","Open custom emoji","Emoji 1");
    }

    private void checkEmojiDialogs(String language,String title,String sets,String open,String first){
        ScreenTest.OfflineActivity host=launch(language);
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject item=obj("id",11,"text","🌟","entities",new JSONArray().put(obj("offset",0,"length",2,
                "type",obj("@type","textEntityTypeCustomEmoji","custom_emoji_id","123"))));
        host.onEvent(obj("event","history","generation",7,"items",new JSONArray().put(item),
                "chat",obj("id",77,"title","Чат","write",true)));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        ReflectionHelpers.callInstanceMethod(room,"emojiPicker");
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(title,text(picker.getWindow().getDecorView(),title));
        assertEquals(sets,picker.getListView().getItemAtPosition(picker.getListView().getCount()-1));
        picker.dismiss();
        ReflectionHelpers.callInstanceMethod(room,"actions",ReflectionHelpers.ClassParameter.from(JSONObject.class,item));
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int index=-1;
        for(int i=0;i<menu.getListView().getCount();i++)
            if(open.equals(menu.getListView().getItemAtPosition(i)))index=i;
        assertTrue(open,index>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(index);
        assertEquals(first,ShadowAlertDialog.getLatestAlertDialog().getListView().getItemAtPosition(0));
    }

    @Test @Config(sdk=23) public void languageOnAndroidSixPreservesChatNamesAndActionRouting(){
        ScreenTest.OfflineActivity host=launch("en");
        assertNotNull(text(host.getWindow().getDecorView(),"Get code"));
        host.onEvent(obj("event","auth","stage","Ready"));
        JSONObject item=obj("id",11,"text","Удалить","sender","Ответить","date",50);
        host.onEvent(obj("event","history","generation",7,"items",new JSONArray().put(item),
                "chat",obj("id",77,"title","Настройки","write",true)));
        Conversation room=ReflectionHelpers.getField(host,"conversation");
        assertNotNull(text(host.getWindow().getDecorView(),"Настройки"));
        assertEquals("Удалить",room.currentItem(11).optString("text"));
        ReflectionHelpers.callInstanceMethod(room,"actions",
                ReflectionHelpers.ClassParameter.from(JSONObject.class,room.currentItem(11)));
        AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        int index=-1;
        for(int i=0;i<menu.getListView().getCount();i++)
            if("Delete".equals(menu.getListView().getItemAtPosition(i)))index=i;
        assertTrue(index>=0);
        Shadow.<ShadowAlertDialog>extract(menu).clickOnItem(index);
        assertEquals(11,host.lastDeleteChoices.optLong("id"));
        assertNull(host.lastDelete);
    }
}
