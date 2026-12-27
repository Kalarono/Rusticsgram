package io.rustics.gram;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListView;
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
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ChatEntryPointsTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject savedCommand,linkCommand,mediaCommand;
        @Override void cmd(String cmd,Object... fields){
            if(cmd.equals("saved"))savedCommand=obj(fields);
            else if(cmd.equals("messageLink"))linkCommand=obj(fields);
            else if(cmd.equals("media"))mediaCommand=obj(fields);
            else super.cmd(cmd,fields);
        }
    }

    private ActivityController<Host> controller;
    public static class RestoringHost extends Host {
        @Override void connect(){
            // OfflineActivity has already started the test client. Replay the two events below.
            client.attach(this);
        }
    }
    private Host host;
    @Before public void launch(){
        controller=Robolectric.buildActivity(Host.class).setup();
        host=controller.get();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",123,"name","Me"));
    }
    @After public void close(){controller.pause().stop().destroy();}
    private static int option(AlertDialog dialog,String label){
        ListView choices=dialog.getListView();
        for(int i=0;i<choices.getCount();i++)if(label.equals(choices.getItemAtPosition(i)))return i;
        return -1;
    }
    private AlertDialog menu(){
        View menu=CommunityTest.find(host.getWindow().getDecorView(),Texts.get(R.string.ui_accounts_and_settings));
        assertNotNull(menu);
        menu.performClick();
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    private ListView timeline(View root){
        if(root instanceof ListView)return (ListView)root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                ListView found=timeline(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        return null;
    }

    private AlertDialog actions(boolean protect){
        host.onEvent(obj("event","history","generation",7,"chat",obj("id",-77,"title","Group",
                "supergroup",77,"protected",protect),"items",new JSONArray().put(obj("id",88,"text","Post"))));
        ListView list=timeline(host.getWindow().getDecorView());
        View row=list.getAdapter().getView(1,null,list);
        assertTrue(list.getOnItemLongClickListener().onItemLongClick(list,row,1,88));
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test public void ordinaryVoiceNotesStartTheQueueWhileRestrictedOnesStayInTheViewer(){
        for(boolean protect:new boolean[]{false,true}){
            host.mediaCommand=null;
            host.onEvent(obj("event","history","generation",7,"chat",obj("id",protect?78:77,
                    "title","Group","protected",protect),"items",new JSONArray().put(obj("id",88,
                    "text","Voice","media",obj("kind","voice","file",42)))));
            ListView list=timeline(host.getWindow().getDecorView());
            int pos=list.getHeaderViewsCount();
            list.performItemClick(list.getAdapter().getView(pos,null,list),pos,list.getItemIdAtPosition(pos));
            assertNotNull(host.mediaCommand);
            assertEquals(!protect,host.mediaCommand.optBoolean("playlist"));
            assertEquals(88,host.mediaCommand.optLong("id"));
            assertEquals(7,host.mediaCommand.optLong("generation"));
        }
    }

    @Test public void copyLinkIsOfferedOnlyForEligibleMessagesAndAsksForPermission(){
        String label=Texts.get(R.string.ml_copy);
        AlertDialog choices=actions(false);
        int index=option(choices,label);
        assertTrue("Missing message link action",index>=0);
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(index);
        assertEquals("copy",host.linkCommand.optString("action"));
        assertEquals(-77,host.linkCommand.optLong("chat"));
        assertEquals(88,host.linkCommand.optLong("message"));
        assertEquals(7,host.linkCommand.optLong("generation"));
        assertEquals(-1,option(actions(true),label));
    }

    private static Intent viewLink(String url){
        return new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE);
    }

    private void confirmExternalFromMessage(String url,boolean accessible){
        android.widget.TextView label=new android.widget.TextView(host);
        host.addContentView(label,new ViewGroup.LayoutParams(200,100));
        JSONObject item=obj("text","See post","entities",new JSONArray().put(obj("offset",0,"length",8,
                "type",obj("@type","textEntityTypeTextUrl","url",url))));
        RichText.bind(label,item,host.ui);
        if(accessible){
            RichText.Links actions=new RichText.Links();
            actions.add(label);
            assertTrue("Missing accessibility link",actions.show(host,null));
        }else{
            android.text.Spanned text=(android.text.Spanned)label.getText();
            android.text.style.ClickableSpan[] links=text.getSpans(0,8,android.text.style.ClickableSpan.class);
            assertEquals(1,links.length);
            links[0].onClick(label);
        }
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        assertNull(host.linkCommand);
        assertNull(activity.getNextStartedActivity());
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(url,confirm);
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        Intent chooser=activity.getNextStartedActivity();
        assertNotNull(url,chooser);
        assertEquals(Intent.ACTION_CHOOSER,chooser.getAction());
        Intent target=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertEquals(url,target.getDataString());
        assertEquals(new android.content.ComponentName(host,MainActivity.class),
                chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)[0]);
        assertNull(activity.getNextStartedActivity());
    }

    @Test public void stickerPackInAMessageSkipsTheClientAfterOneConfirmation(){
        confirmExternalFromMessage("https://t.me/addstickers/SomePack",false);
    }

    @Test public void postParametersCanBeOpenedFromTheAccessibleMessageMenu(){
        confirmExternalFromMessage("tg://resolve?domain=ExampleGroup&post=33&single",true);
    }

    @Test public void receivingANewIntentDismissesTheInMessageConfirmation(){
        android.widget.TextView label=new android.widget.TextView(host);
        host.addContentView(label,new ViewGroup.LayoutParams(200,100));
        String url="https://t.me/addstickers/SomePack";
        RichText.bind(label,obj("text",url,"entities",new JSONArray().put(obj("offset",0,"length",url.length(),
                "type",obj("@type","textEntityTypeUrl")))),host.ui);
        RichText.Links actions=new RichText.Links();
        actions.add(label);
        assertTrue(actions.show(host,null));
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirm.isShowing());
        host.onNewIntent(viewLink("https://t.me/ExampleGroup/123"));
        ShadowLooper.idleMainLooper();
        assertFalse(confirm.isShowing());
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
    }

    @Test public void inChatTelegramLinksResolveInTheClientAndNeverStartABrowser(){
        android.widget.TextView label=new android.widget.TextView(host);
        host.addContentView(label,new ViewGroup.LayoutParams(200,100));
        for(String url:new String[]{"https://t.me/ExampleGroup/17","tg://privatepost?channel=1234&post=33"}){
            JSONObject item=obj("text","See post","entities",new JSONArray().put(obj("offset",0,"length",8,
                    "type",obj("@type","textEntityTypeTextUrl","url",url))));
            RichText.bind(label,item,host.ui);
            android.text.Spanned text=(android.text.Spanned)label.getText();
            android.text.style.ClickableSpan[] links=text.getSpans(0,8,android.text.style.ClickableSpan.class);
            assertEquals(1,links.length);
            links[0].onClick(label);
            assertNotNull("Open via TDLib",host.linkCommand);
            assertEquals("resolve",host.linkCommand.optString("action"));
            assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
            host.linkCommand=null;
        }
    }

    private boolean handles(String url){
        Intent view=viewLink(url).setPackage(host.getPackageName());
        return !host.getPackageManager().queryIntentActivities(view,android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).isEmpty();
    }

    @Test @Config(sdk={23,34,35}) public void registeredOpenActionsDoNotClaimNonMessageTelegramSchemes(){
        assertTrue(handles("https://t.me/ExampleGroup/17"));
        assertTrue(handles("tg://privatepost?channel=1234&post=33"));
        assertTrue(handles("tg:resolve?domain=ExampleGroup&post=17"));
        assertFalse(handles("tg://resolve?domain=ExampleGroup&start=promo"));
        assertFalse(handles("tg://join?invite=abc"));
        assertFalse(handles("https://t.me/ExampleGroup"));
    }

    @Test public void aMessageIntentIsResolvedOnceAndDoesNotNavigateWithoutConfirmation(){
        host.onNewIntent(viewLink("tg://resolve?domain=SampleGroup&post=42"));
        ShadowLooper.idleMainLooper();
        assertNotNull("Expected a TDLib lookup",host.linkCommand);
        assertEquals("resolve",host.linkCommand.optString("action"));
        assertEquals("https://t.me/SampleGroup/42",host.linkCommand.optString("url"));
        assertNull(host.lastText);
        host.linkCommand=null;
        host.onEvent(obj("event","me","id",123,"name","Me"));
        ShadowLooper.idleMainLooper();
        assertNull(host.linkCommand);
    }

    @Test public void accountSwitchBetweenAnIntentAndDispatchDropsTheOldLink(){
        host.onNewIntent(viewLink("https://t.me/c/157291/73"));
        host.onEvent(obj("event","me","id",456,"name","Other"));
        ShadowLooper.idleMainLooper();
        assertNull(host.linkCommand);
    }

    @Test public void aColdLaunchWaitsForBothTheProfileAndTheInbox(){
        ActivityController<RestoringHost> cold=Robolectric.buildActivity(RestoringHost.class,
                viewLink("https://t.me/ExampleGroup/17")).setup();
        try {
            Host restoring=cold.get();
            restoring.onEvent(obj("event","me","id",123,"name","Me"));
            ShadowLooper.idleMainLooper();
            assertNull(restoring.linkCommand);
            restoring.onEvent(obj("event","auth","stage","Ready"));
            ShadowLooper.idleMainLooper();
            assertNotNull("Resolve once the inbox is available",restoring.linkCommand);
            assertEquals("https://t.me/ExampleGroup/17",restoring.linkCommand.optString("url"));
        } finally {
            cold.pause().stop().destroy();
        }
    }

    @Test public void unrelatedTelegramActionsAndLookalikeWebHostsAreIgnored(){
        for(String url:new String[]{"tg://resolve?domain=SampleGroup&start=promo",
                "tg://join?invite=abc","https://t.me.example.com/PublicGroup/15",
                "https://t.me/c/10/42?comment=7","https://t.me@other.example/NameHere/15"}){
            host.onNewIntent(viewLink(url));
            ShadowLooper.idleMainLooper();
            assertNull(host.linkCommand);
        }
    }

    @Test public void unhandledTelegramLinksOfferAnExternalAppWithoutReopeningRusticsgram(){
        org.robolectric.shadows.ShadowActivity activity=Shadow.extract(host);
        for(String url:new String[]{"https://t.me/addstickers/SomePack","https://t.me/ExampleGroup/123?single",
                "tg://resolve?domain=ExampleGroup&post=33&comment=8"}){
            host.onNewIntent(viewLink(url).putExtra("incoming","do not forward").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
            ShadowLooper.idleMainLooper();
            assertNull(host.linkCommand);
            assertNull(activity.getNextStartedActivity());
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(url,confirm);
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            Intent chooser=activity.getNextStartedActivity();
            assertNotNull(url,chooser);
            assertEquals(Intent.ACTION_CHOOSER,chooser.getAction());
            Intent launched=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
            assertEquals(Intent.ACTION_VIEW,launched.getAction());
            assertEquals(url,launched.getDataString());
            assertNull(launched.getExtras());
            assertEquals(0,launched.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION);
            assertEquals(new android.content.ComponentName(host,MainActivity.class),
                chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)[0]);
        }
        assertTrue(host.openUrl("https://t.me/addstickers/SomePack"));
        assertEquals(Intent.ACTION_CHOOSER,activity.getNextStartedActivity().getAction());
    }

    @Test public void unrelatedExplicitIntentsDoNotCreateExternalHandoffs(){
        for(String url:new String[]{"https://t.me.evil.org/addstickers/pack","https://t.me@other.example/a/b",
                "tg://join?invite=abc","file:///tmp/test","tg://resolve?domain=ExampleGroup&start=promo"}){
            host.onNewIntent(viewLink(url));
            ShadowLooper.idleMainLooper();
            assertNull(host.linkCommand);
            assertNull(ShadowAlertDialog.getLatestAlertDialog());
            assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
        }
    }

    @Test @Config(sdk=23) public void androidSixChooserHasOnlyExternalExplicitComponents(){
        String url="https://t.me/addstickers/SomePack";
        android.content.pm.ResolveInfo info=new android.content.pm.ResolveInfo();
        info.activityInfo=new android.content.pm.ActivityInfo();
        info.activityInfo.packageName="org.example.browser";
        info.activityInfo.name="Browser";
        info.activityInfo.enabled=true;
        info.activityInfo.exported=true;
        info.isDefault=true;
        Shadow.<org.robolectric.shadows.ShadowPackageManager>extract(host.getPackageManager())
            .addResolveInfoForIntent(viewLink(url),info);
        assertTrue(host.openUrl(url));
        Intent chooser=Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity();
        assertEquals(Intent.ACTION_CHOOSER,chooser.getAction());
        Intent target=chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertEquals("org.example.browser",target.getComponent().getPackageName());
        assertNull(chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS));
    }

    @Test public void aNewLinkInvalidatesThePreviousExternalConfirmation(){
        host.onNewIntent(viewLink("https://t.me/addstickers/SomePack"));
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(confirm);
        host.onNewIntent(viewLink("https://t.me.fake/addstickers/SomePack"));
        ShadowLooper.idleMainLooper();
        assertFalse(confirm.isShowing());
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(host).getNextStartedActivity());
    }

    @Test public void menuOpensSavedMessagesAndRequiresTheSameProfile(){
        AlertDialog choices=menu();
        int index=option(choices,Texts.get(R.string.saved_title));
        assertTrue("Missing Saved Messages",index>=0);
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(index);
        assertEquals("show",host.savedCommand.optString("action"));
        host.saved.close();
        choices=menu();
        host.savedCommand=null;
        host.onEvent(obj("event","me","id",456,"name","Other"));
        Shadow.<ShadowAlertDialog>extract(choices).clickOnItem(index);
        assertNull(host.savedCommand);
    }
}
