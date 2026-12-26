package io.rustics.gram;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.provider.ContactsContract;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ScrollView;
import java.util.concurrent.TimeUnit;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowLocationManager;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class MessageCardsTest {
    public static class Host extends ScreenTest.OfflineActivity {
        int sent;
        JSONObject cardCommand;
        Intent launched;
        String notice;
        boolean missing;
        @Override void cmd(String command,Object... fields){
            if(command.equals("sendCard")){sent++;cardCommand=obj(fields);}
            else super.cmd(command,fields);
        }
        @Override public void startActivity(Intent intent){
            if(missing)throw new ActivityNotFoundException();
            launched=intent;
        }
        @Override void notice(String text){notice=text;}
    }

    public static class PhoneProvider extends UploadFileTest.Provider {
        int queries;
        Uri selected;
        @Override public Cursor query(Uri uri,String[] columns,String selection,String[] args,String sort){
            queries++;
            selected=uri;
            MatrixCursor c=new MatrixCursor(columns);
            c.addRow(new String[]{"Анна","+123456"});
            return c;
        }
    }

    private ActivityController<Host> controller;
    private Host host;
    private Conversation room;

    @Before public void start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        history(3,true,false);
    }
    @After public void stop(){controller.pause().stop().destroy();}

    private void history(int generation,boolean write,boolean protectedChat){
        JSONObject contact=obj("kind","contact","firstName","Анна","lastName","Ли","phone","+123456");
        JSONObject point=obj("kind","venue","title","Парк","address","Улица","latitude",55.5,"longitude",37.5);
        JSONArray items=new JSONArray()
            .put(obj("id",12,"text","Контакт","card",contact,"cardExport",true))
            .put(obj("id",13,"text","Место","card",point,"cardExport",true));
        host.onEvent(obj("event","history","generation",generation,"chat",
            obj("id",77,"title","Диалог","user",77,"write",write,"protected",protectedChat),"items",items));
        room=ReflectionHelpers.getField(host,"conversation");
    }

    private void click(int position){
        ListView list=ReflectionHelpers.getField(room,"list");
        View row=list.getAdapter().getView(position,null,list);
        assertTrue(list.performItemClick(row,position,list.getItemIdAtPosition(position)));
        ShadowLooper.idleMainLooper();
    }

    private static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static void press(int button){
        dialog().getButton(button).performClick();
        ShadowLooper.idleMainLooper();
    }
    private static EditText field(View view,String hint){
        if(view instanceof EditText && hint.contentEquals(((EditText)view).getHint()))return (EditText)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                EditText found=field(group.getChildAt(i),hint);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static void fill(String hint,String value){
        EditText input=field(dialog().getWindow().getDecorView(),hint);
        assertNotNull(hint,input);input.setText(value);
    }
    private static View find(View view,Class<?> type){
        if(type.isInstance(view))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),type);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static Button button(View view,String text){
        if(view instanceof Button && text.contentEquals(((Button)view).getText()))return (Button)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                Button found=button(group.getChildAt(i),text);
                if(found!=null)return found;
            }
        }
        return null;
    }

    @Test public void coordinatesAcceptBoundsAndRejectInvalidInput() {
        assertArrayEquals(new double[]{-90,180}, MessageCards.coordinates("-90", "180"), 0);
        assertNull(MessageCards.coordinates("90.01", "0"));
        assertNull(MessageCards.coordinates("0", "-180.01"));
        assertNull(MessageCards.coordinates("NaN", "0"));
        assertNull(MessageCards.coordinates("Infinity", "0"));
        assertNull(MessageCards.coordinates("", "0"));
        assertArrayEquals(new double[]{-55.5,-37.25},MessageCards.coordinates("-55,5","-37.25"),0);
    }

    @Test public void phoneRejectsDialCodesAndNormalizesFormatting(){
        assertEquals("+1234567",MessageCards.phone("+1 (234) 567"));
        assertNull(MessageCards.phone("*123#"));
        assertNull(MessageCards.phone("123;456"));
        assertNull(MessageCards.phone("+"));
    }

    @Test public void rowActionsRequireAnExplicitTapAndHandleMissingApps(){
        click(1);
        assertNull(host.launched);
        press(AlertDialog.BUTTON_NEUTRAL);
        assertEquals(Intent.ACTION_DIAL,host.launched.getAction());
        assertEquals("tel",host.launched.getData().getScheme());
        assertEquals("+123456",host.launched.getData().getSchemeSpecificPart());
        host.launched=null;
        click(1);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(Intent.ACTION_INSERT,host.launched.getAction());
        assertEquals("Анна Ли",host.launched.getStringExtra(android.provider.ContactsContract.Intents.Insert.NAME));
        host.launched=null;host.missing=true;
        click(2);
        press(AlertDialog.BUTTON_POSITIVE);
        assertNull(host.launched);
        assertEquals("Нет приложения для этого действия",host.notice);
        host.missing=false;
        click(2);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(Intent.ACTION_VIEW,host.launched.getAction());
        assertEquals("geo:55.5,37.5?q=55.5,37.5",host.launched.getDataString());
    }

    @Test public void protectedAndChangedRowsCannotLaunchExternalActions(){
        click(1);
        history(4,true,true);
        press(AlertDialog.BUTTON_NEUTRAL);
        assertNull(host.launched);
        click(1);
        assertNull(host.launched);
        assertEquals("Действия с карточкой недоступны",host.notice);
    }

    @Test public void individualMessageProtectionAlsoStopsAnAlreadyOpenedCard() throws Exception {
        click(2);
        room.currentItem(13).put("cardExport",false);
        press(AlertDialog.BUTTON_POSITIVE);
        assertNull(host.launched);
        click(2);
        assertEquals("Действия с карточкой недоступны",host.notice);
    }

    @Test public void locationRequiresConfirmationAndRejectsChangedContext(){
        MessageCards.compose(host,room,true);
        fill("Широта от −90 до 90","91");
        fill("Долгота от −180 до 180","37.5");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
        fill("Широта от −90 до 90","55,5");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
        history(4,true,false);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
    }

    @Test public void contactSendsOnlyOnceToConfirmedDestination(){
        MessageCards.compose(host,room,false);
        fill("Имя","Анна");fill("Фамилия","Ли");fill("Телефон","+1 234 567");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
        AlertDialog confirm=dialog();
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(1,host.sent);
        assertEquals(77,host.cardCommand.optLong("chat"));
        assertEquals(3,host.cardCommand.optLong("generation"));
        assertEquals("+1234567",host.cardCommand.optString("phone"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.sent);
    }

    @Test public void signedCoordinatesSendOnlyAfterConfirmation(){
        MessageCards.compose(host,room,true);
        assertNotNull(find(dialog().getWindow().getDecorView(),ScrollView.class));
        fill("Широта от −90 до 90","-55,5");
        fill("Долгота от −180 до 180","-37.25");
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(1,host.sent);
        assertEquals(-55.5,host.cardCommand.optDouble("latitude"),0);
        assertEquals(-37.25,host.cardCommand.optDouble("longitude"),0);
    }

    private static final String COARSE=android.Manifest.permission.ACCESS_COARSE_LOCATION;

    private ShadowLocationManager locationManager(){
        ShadowLocationManager manager=Shadow.extract(host.getSystemService(LocationManager.class));
        // On API 23 Robolectric tracks location mode and listener state separately.
        manager.setLocationEnabled(true);
        manager.setProviderEnabled(LocationManager.NETWORK_PROVIDER,true);
        return manager;
    }

    private static void fix(ShadowLocationManager manager){
        Location point=new Location(LocationManager.NETWORK_PROVIDER);
        point.setLatitude(51.5);point.setLongitude(-0.000125);
        point.setAccuracy(1500);
        point.setTime(System.currentTimeMillis());
        point.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
        manager.simulateLocation(point);
        ShadowLooper.idleMainLooper();
    }

    @Test @Config(sdk={23,34}) public void onlyExplicitApproximateLocationFillsTheFormAndNeverAutoSends(){
        ShadowApplication app=Shadow.extract(host.getApplication());
        app.denyPermissions(COARSE);
        ShadowActivity activity=Shadow.extract(host);
        MessageCards.compose(host,room,true);
        View panel=dialog().getWindow().getDecorView();
        assertNull(activity.getLastRequestedPermission());
        Button locate=button(panel,"Определить примерное местоположение");
        assertNotNull(locate);
        locate.performClick();
        ShadowActivity.PermissionsRequest permission=activity.getLastRequestedPermission();
        assertArrayEquals(new String[]{COARSE},permission.requestedPermissions);
        try {
            app.grantPermissions(COARSE);
            ShadowLocationManager manager=locationManager();
            host.onRequestPermissionsResult(permission.requestCode,new String[]{COARSE},new int[]{PackageManager.PERMISSION_GRANTED});
            ShadowLooper.idleMainLooper();
            assertEquals(host.notice,"Отменить поиск",locate.getText().toString());
            fix(manager);
            assertEquals("51.5",field(panel,"Широта от −90 до 90").getText().toString());
            assertEquals("-0.000125",field(panel,"Долгота от −180 до 180").getText().toString());
            assertEquals(0,host.sent);
            press(AlertDialog.BUTTON_POSITIVE);
            assertEquals(0,host.sent);
            assertTrue(Shadow.<ShadowAlertDialog>extract(dialog()).getMessage().toString().contains("1500 м"));
            press(AlertDialog.BUTTON_POSITIVE);
            assertEquals(1,host.sent);
            assertEquals(1500,host.cardCommand.optDouble("accuracy"),0);
            assertEquals(-0.000125,host.cardCommand.optDouble("longitude"),0);
        } finally {app.denyPermissions(COARSE);}
    }

    @Test public void deniedOrCancelledLocationKeepsCoordinatesEditableAndIgnoresLateFix(){
        ShadowApplication app=Shadow.extract(host.getApplication());
        app.denyPermissions(COARSE);
        MessageCards.compose(host,room,true);
        View panel=dialog().getWindow().getDecorView();
        Button locate=button(panel,"Определить примерное местоположение");
        assertNotNull(locate);
        locate.performClick();
        int request=Shadow.<ShadowActivity>extract(host).getLastRequestedPermission().requestCode;
        host.onRequestPermissionsResult(request,new String[]{COARSE},new int[]{PackageManager.PERMISSION_DENIED});
        assertTrue(locate.isEnabled());
        fill("Широта от −90 до 90","23");
        try {
            app.grantPermissions(COARSE);
            ShadowLocationManager manager=locationManager();
            locate.performClick();
            press(AlertDialog.BUTTON_NEGATIVE);
            fix(manager);
            assertEquals("23",field(panel,"Широта от −90 до 90").getText().toString());
            assertEquals(0,host.sent);
        } finally {app.denyPermissions(COARSE);}
    }

    @Test public void accountAndPermissionChangesInvalidateConfirmation(){
        MessageCards.compose(host,room,true);
        fill("Широта от −90 до 90","0");fill("Долгота от −180 до 180","0");
        press(AlertDialog.BUTTON_POSITIVE);
        int epoch=host.client.epoch();
        try {
            ReflectionHelpers.setField(host.client,"epoch",epoch+1);
            press(AlertDialog.BUTTON_POSITIVE);
            assertEquals(0,host.sent);
        } finally {
            ReflectionHelpers.setField(host.client,"epoch",epoch);
        }
        MessageCards.compose(host,room,true);
        fill("Широта от −90 до 90","0");fill("Долгота от −180 до 180","0");
        press(AlertDialog.BUTTON_POSITIVE);
        history(3,false,false);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
    }

    @Test public void systemPickerUsesSelectedContactOnlyAndRejectsOtherProviders(){
        MessageCards.compose(host,room,false);
        Button pick=button(dialog().getWindow().getDecorView(),"Выбрать контакт");
        assertNotNull(pick);
        assertEquals("Выбрать контакт",pick.getText().toString());
        pick.performClick();
        ShadowActivity.IntentForResult result=Shadow.<ShadowActivity>extract(host).getNextStartedActivityForResult();
        assertNotNull(result);
        assertEquals(Intent.ACTION_PICK,result.intent.getAction());
        assertEquals(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,result.intent.getData());
        host.onActivityResult(result.requestCode,android.app.Activity.RESULT_OK,
            new Intent().setData(Uri.parse("content://untrusted/contacts/1")));
        assertEquals("",field(dialog().getWindow().getDecorView(),"Имя").getText().toString());
        assertEquals(0,host.sent);
    }

    @Test public void pickerReadsOnlyTheSelectedNumberAndWaitsForReview() throws Exception {
        PhoneProvider provider=Robolectric.setupContentProvider(PhoneProvider.class,ContactsContract.AUTHORITY);
        MessageCards.compose(host,room,false);
        View panel=dialog().getWindow().getDecorView();
        ShadowActivity activity=Shadow.extract(host);
        Button pick=button(panel,"Выбрать контакт");
        Uri collection=ContactsContract.CommonDataKinds.Phone.CONTENT_URI;
        Uri chosen=Uri.withAppendedPath(ContactsContract.Data.CONTENT_URI,"31");
        for(Uri uri:new Uri[]{collection,chosen}){
            pick.performClick();
            int code=activity.getNextStartedActivityForResult().requestCode;
            host.onActivityResult(code,Host.RESULT_OK,new Intent().setData(uri));
            Media.DECODER.submit(()->{}).get(10,TimeUnit.SECONDS);
            ShadowLooper.idleMainLooper();
            if(uri.equals(collection))assertEquals(0,provider.queries);
        }
        assertEquals(1,provider.queries);
        assertEquals(chosen,provider.selected);
        assertEquals("Анна",field(panel,"Имя").getText().toString());
        assertEquals("+123456",field(panel,"Телефон").getText().toString());
        assertNull(activity.getLastRequestedPermission());
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(0,host.sent);
        press(AlertDialog.BUTTON_POSITIVE);
        assertEquals(1,host.sent);
    }
}
