package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={23,34},qualifiers="w280dp-h640dp-night-xxhdpi")
public class WalletTest {
    public static class Host extends ScreenTest.OfflineActivity {
        final List<JSONObject> commands=new ArrayList<>();
        final List<String> links=new ArrayList<>();
        @Override void cmd(String command,Object... fields){
            if(command.startsWith("wallet")){
                JSONObject data=obj(fields);
                try{data.put("cmd",command);}catch(Exception e){throw new AssertionError(e);}
                commands.add(data);
            }else super.cmd(command,fields);
        }
        @Override boolean openUrl(String link){links.add(link);return true;}
        JSONObject last(String cmd){
            for(int i=commands.size()-1;i>=0;i--)
                if(cmd.equals(commands.get(i).optString("cmd")))return commands.get(i);
            return null;
        }
        int count(String cmd){
            int count=0;
            for(JSONObject c:commands)if(cmd.equals(c.optString("cmd")))count++;
            return count;
        }
    }
    private ActivityController<Host> controller;
    private Host start(){
        controller=Robolectric.buildActivity(Host.class).setup();
        Host h=controller.get();
        h.onEvent(obj("event","auth","stage","Ready"));
        h.onEvent(obj("event","me","id",123,"name","Alice"));
        h.wallet.show();
        return h;
    }
    @After public void stop(){if(controller!=null)controller.pause().stop().destroy();}
    private static Button button(View v,String label){
        if(v instanceof Button && label.contentEquals(((Button)v).getText()))return (Button)v;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){
                Button found=button(g.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static AlertDialog dialog(){return ShadowAlertDialog.getLatestAlertDialog();}
    private static boolean label(View v,String value){
        if(v instanceof TextView && value.contentEquals(((TextView)v).getText()))return true;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)if(label(g.getChildAt(i),value))return true;
        }
        return false;
    }
    private static boolean label(int id){return label(dialog().getWindow().getDecorView(),Texts.get(id));}
    private static View described(View v,String value){
        if(value.contentEquals(String.valueOf(v.getContentDescription())))return v;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){
                View found=described(g.getChildAt(i),value);
                if(found!=null)return found;
            }
        }
        return null;
    }
    private static void click(int label){
        Button b=button(dialog().getWindow().getDecorView(),Texts.get(label));
        assertNotNull(Texts.get(label),b);
        b.performClick();
        ShadowLooper.idleMainLooper();
    }
    private static void event(Host h,long session,String section,String stage,Object... extra){
        JSONObject e=obj("event","wallet","session",session,"owner",123,"section",section,"stage",stage);
        JSONObject fields=obj(extra);
        try{
            java.util.Iterator<String> keys=fields.keys();
            while(keys.hasNext()){String k=keys.next();e.put(k,fields.get(k));}
        }catch(Exception ex){throw new AssertionError(ex);}
        h.onEvent(e);
    }
    private static long openSession(Host h){return h.last("walletOpen").optLong("session");}
    private static JSONObject pack(){return obj("index",0,"stars",100,"currency","JPY","amount",120,"additional",false);}
    private static long packs(Host h){
        long home=openSession(h);
        event(h,home,"home","data","premiumKnown",false,"premium",false,"starsKnown",false,"stars",0,"nanos",0);
        click(R.string.wallet_packs);
        long s=openSession(h);
        assertTrue(s>home);
        event(h,s,"packs","data","items",new JSONArray().put(pack()));
        return s;
    }

    @Test public void sessionBoundSelectionRequiresMatchingReviewAndExplicitConfirmation(){
        Host h=start();
        long s=packs(h);
        assertTrue((dialog().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)!=0);
        click(R.string.wallet_select);
        assertEquals(1,h.count("walletChoose"));
        assertEquals(s,h.last("walletChoose").optLong("session"));
        event(h,s,"packs","review","item",obj("index",0,"stars",999,"currency","JPY","amount",120,"additional",false),"token",4,"page",1);
        assertEquals(0,h.count("walletConfirm"));
        assertTrue(h.links.isEmpty());
    }

    @Test public void externalOnlyAfterConfirmationAndOnlyFixedAddress(){
        Host h=start();
        long s=packs(h);
        click(R.string.wallet_select);
        event(h,s,"packs","review","item",pack(),"token",4,"page",1);
        assertTrue(h.links.isEmpty());
        event(h,s,"packs","external");
        assertTrue(h.links.isEmpty());
        click(R.string.wallet_open_bot);
        assertEquals(1,h.count("walletConfirm"));
        event(h,s,"packs","external","page",1,"index",0,"token",99);
        assertTrue(h.links.isEmpty());
        event(h,s,"packs","external","page",1,"index",0,"token",4,"url","https://example.org/?owner=123");
        assertEquals(java.util.Collections.singletonList("https://t.me/PremiumBot"),h.links);
        event(h,s,"packs","external","page",1,"index",0,"token",4);
        assertEquals(1,h.links.size());
    }

    @Test public void pauseAndOwnerChangeInvalidateActionsAndPrivateDialogs(){
        Host h=start();
        long s=packs(h);
        click(R.string.wallet_select);
        event(h,s,"packs","review","item",pack(),"token",5,"page",1);
        AlertDialog confirm=dialog();
        Button stale=button(confirm.getWindow().getDecorView(),Texts.get(R.string.wallet_open_bot));
        assertNotNull(stale);
        h.onEvent(obj("event","me","id",456,"name","Other"));
        stale.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0,h.count("walletConfirm"));
        event(h,s,"packs","external");
        assertTrue(h.links.isEmpty());
        controller.pause();
        controller=null;
        assertNotNull(h.last("walletClose"));
    }

    @Test public void exactAmountsAndUnknownCurrency(){
        assertEquals("JPY 120",WalletFormat.price("JPY",120,Locale.ENGLISH));
        assertEquals("KWD 0.125",WalletFormat.price("KWD",125,Locale.ENGLISH));
        assertEquals("USD 1.05",WalletFormat.price("USD",105,Locale.ENGLISH));
        assertEquals("USD 92,233,720,368,547,758.07",WalletFormat.price("USD",Long.MAX_VALUE,Locale.ENGLISH));
        assertNull(WalletFormat.price("XXX",100,Locale.ENGLISH));
        assertNull(WalletFormat.price("bad",100,Locale.ENGLISH));
        assertEquals("-0.000000001",WalletFormat.stars(0,-1,Locale.ENGLISH));
        assertEquals("-12.500000001",WalletFormat.stars(-12,-500000001,Locale.ENGLISH));
        assertEquals("9,223,372,036,854,775,807.999999999",WalletFormat.stars(Long.MAX_VALUE,999999999,Locale.ENGLISH));
    }

    private static JSONObject subscription(boolean canceled){
        return obj("index",0,"chat",789,"title","Channel","expires",1700000000L,
                "stars",100,"period",2592000,"canceled",canceled,"expiring",false,"editable",true);
    }
    private static long subscriptions(Host h,boolean canceled){
        long home=openSession(h);
        event(h,home,"home","data","premiumKnown",true,"premium",true,"starsKnown",true,"stars",200,"nanos",1);
        click(R.string.wallet_subscriptions);
        long s=openSession(h);
        event(h,s,"subscriptions","data","page",1,"more",false,
                "items",new JSONArray().put(subscription(canceled)));
        return s;
    }
    @Test public void renewalRequiresSpecificReviewAndUnknownForcesStatusRefresh(){
        Host h=start();
        long s=subscriptions(h,true);
        click(R.string.wallet_select);
        event(h,s,"subscriptions","review","page",1,"token",8,"item",subscription(true));
        assertTrue(label(R.string.wallet_enable_warning));
        assertEquals(0,h.count("walletConfirm"));
        click(R.string.wallet_enable);
        assertEquals(1,h.count("walletConfirm"));
        event(h,s,"subscriptions","unknown","page",1,"index",0,"token",8);
        long next=openSession(h);
        assertTrue(next>s);
        assertTrue(label(R.string.wallet_unknown));
        assertEquals(1,h.count("walletConfirm"));
    }
    @Test public void paginationAndCancelDoNotConfirm(){
        Host h=start();
        long home=openSession(h);
        event(h,home,"home","data","premiumKnown",false,"premium",false,"starsKnown",false,"stars",0,"nanos",0);
        click(R.string.wallet_history);
        long s=openSession(h);
        event(h,s,"history","data","page",1,"more",true,"items",new JSONArray());
        click(R.string.wallet_next_page);
        assertEquals(1,h.last("walletMore").optInt("page"));
        event(h,s,"history","data","page",2,"more",false,"items",new JSONArray());
        click(R.string.wallet_back);
        long homeAgain=openSession(h);
        assertTrue(homeAgain>s);
        event(h,homeAgain,"home","data","premiumKnown",true,"premium",false,"starsKnown",true,"stars",0,"nanos",0);
        click(R.string.wallet_subscriptions);
        s=openSession(h);
        event(h,s,"subscriptions","data","page",1,"more",false,"items",new JSONArray().put(subscription(false)));
        click(R.string.wallet_select);
        event(h,s,"subscriptions","review","page",1,"token",9,"item",subscription(false));
        assertTrue(label(R.string.wallet_disable_warning));
        click(R.string.wallet_cancel);
        assertTrue(openSession(h)>s);
        assertEquals(0,h.count("walletConfirm"));
    }
    @Test public void requestTimeoutClosesAndAllowsLeaving(){
        Host h=start();
        long s=openSession(h);
        ShadowLooper.idleMainLooper(31,TimeUnit.SECONDS);
        assertEquals(s,h.last("walletClose").optLong("session"));
        assertTrue(label(R.string.wallet_timeout));
        click(R.string.wallet_close);
        assertFalse(dialog().isShowing());
        event(h,s,"home","data","premiumKnown",true,"premium",false,"starsKnown",true,"stars",0,"nanos",0);
        assertNull(h.last("walletConfirm"));
    }
    @Test public void unrecognizedCurrencyAndCurrentPlanCannotBeSelected(){
        Host h=start();
        long home=openSession(h);
        event(h,home,"home","data","premiumKnown",true,"premium",true,"starsKnown",true,"stars",0,"nanos",0);
        click(R.string.wallet_premium);
        long s=openSession(h);
        JSONObject current=obj("index",0,"months",1,"currency","USD","amount",100,"discount",0,"current",true,"upgrade",false);
        JSONObject invalid=obj("index",1,"months",3,"currency","ZZZ","amount",100,"discount",0,"current",false,"upgrade",false);
        event(h,s,"premium","data","description","Text","features",new JSONArray(),"items",new JSONArray().put(current).put(invalid));
        assertTrue(label(R.string.wallet_disclaimer));
        assertNull(button(dialog().getWindow().getDecorView(),Texts.get(R.string.wallet_select)));
        assertEquals(0,h.count("walletChoose"));
    }
    @Test public void duplicateIndexesAndMalformedAmountsFailClosed(){
        Host h=start();
        long home=openSession(h);
        event(h,home,"home","data","premiumKnown",false,"premium",false,"starsKnown",false,"stars",0,"nanos",0);
        click(R.string.wallet_packs);
        long s=openSession(h);
        event(h,s,"packs","data","items",new JSONArray().put(pack()).put(
                obj("index",0,"stars",200,"currency","USD","amount",200,"additional",true)));
        assertTrue(label(R.string.wallet_invalid));
        assertNull(button(dialog().getWindow().getDecorView(),Texts.get(R.string.wallet_select)));
        click(R.string.wallet_retry);
        s=openSession(h);
        event(h,s,"packs","data","items",new JSONArray().put(
                obj("index",0,"stars",100,"currency","USD","amount","100","additional",false)));
        assertTrue(label(R.string.wallet_invalid));
    }
    @Test public void dispatchedSubscriptionTimeoutRequiresRecheckAndNeverRepeats(){
        Host h=start();
        long s=subscriptions(h,false);
        click(R.string.wallet_select);
        event(h,s,"subscriptions","review","page",1,"token",7,"item",subscription(false));
        click(R.string.wallet_disable);
        shadowTimer(91);
        assertTrue(label(R.string.wallet_unknown));
        assertEquals(1,h.count("walletConfirm"));
        click(R.string.wallet_retry);
        assertTrue(openSession(h)>s);
        assertEquals(1,h.count("walletConfirm"));
    }
    private static void shadowTimer(int seconds){ShadowLooper.idleMainLooper(seconds,TimeUnit.SECONDS);}
    @Test public void settingsEntryIsSignedInAndBoundToTheOriginalOwner(){
        Host h=start();
        h.wallet.close();
        int opens=h.count("walletOpen");
        new AppSettings(h).show(false);
        assertFalse(label(R.string.wallet_title));
        dialog().dismiss();
        new AppSettings(h).show(true);
        String description=Texts.get(R.string.wallet_title)+", "+Texts.get(R.string.wallet_summary);
        View row=described(dialog().getWindow().getDecorView(),description);
        assertNotNull(row);
        h.onEvent(obj("event","me","id",456,"name","Other"));
        row.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(opens,h.count("walletOpen"));
    }
    private static ScrollView scroll(View v){
        android.view.ViewParent parent=v.getParent();
        while(parent instanceof View){
            if(parent instanceof ScrollView)return (ScrollView)parent;
            parent=parent.getParent();
        }
        return null;
    }
    @Test public void narrowDarkReviewRemainsScrollableAtLargeFontScale(){
        Host h=start();
        android.content.res.Configuration config=new android.content.res.Configuration(h.getResources().getConfiguration());
        config.fontScale=2;
        android.util.DisplayMetrics metrics=h.getResources().getDisplayMetrics();
        metrics.scaledDensity=metrics.density*2;
        h.getResources().updateConfiguration(config,metrics);
        assertTrue(h.ui.dark);
        long s=packs(h);
        click(R.string.wallet_select);
        event(h,s,"packs","review","page",1,"token",4,"item",pack());
        View decor=dialog().getWindow().getDecorView();
        Button action=button(decor,Texts.get(R.string.wallet_open_bot));
        assertNotNull(action);
        ScrollView scroll=scroll(action);
        assertNotNull(scroll);
        scroll.measure(View.MeasureSpec.makeMeasureSpec(h.ui.dp(220),View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h.ui.dp(120),View.MeasureSpec.EXACTLY));
        scroll.layout(0,0,scroll.getMeasuredWidth(),scroll.getMeasuredHeight());
        assertTrue(action.getMeasuredWidth()<=scroll.getMeasuredWidth());
        assertTrue(action.getMeasuredHeight()>=h.ui.dp(50));
        assertTrue(action.getTextSize()>metrics.density*16*1.4f);
        assertTrue(scroll.getChildAt(0).getMeasuredHeight()>scroll.getMeasuredHeight());
        scroll.scrollTo(0,scroll.getChildAt(0).getMeasuredHeight());
        assertTrue(scroll.getScrollY()>0);
        assertEquals(0,h.count("walletConfirm"));
    }
    @Test public void reviewedPlanIsNamedForTalkBackAndPricesPrecedeTheLongBenefitsList(){
        Host h=start();
        event(h,openSession(h),"home","data","premiumKnown",false,"premium",false,
                "starsKnown",false,"stars",0,"nanos",0);
        click(R.string.wallet_premium);
        JSONObject plan=obj("index",0,"months",12,"currency","KWD","amount",3210,
                "discount",10,"current",false,"upgrade",false);
        JSONArray features=new JSONArray();
        for(int i=1;i<=29;i++)features.put("Benefit "+i);
        event(h,openSession(h),"premium","data","items",new JSONArray().put(plan),
                "description","Premium","features",features);
        View decor=dialog().getWindow().getDecorView();
        Button detail=button(decor,Texts.get(R.string.wallet_select));
        assertNotNull(detail);
        String label=String.valueOf(detail.getContentDescription());
        assertTrue(label,label.contains(WalletFormat.price("KWD",3210,Texts.locale())));
        assertTrue(label,label.contains(String.format(Texts.locale(),Texts.get(R.string.wallet_plan),12)));
        LinearLayout body=(LinearLayout)scroll(detail).getChildAt(0);
        int price=-1,benefits=-1;
        for(int i=0;i<body.getChildCount();i++){
            View child=body.getChildAt(i);
            if(button(child,Texts.get(R.string.wallet_select))!=null)price=i;
            if(label(child,Texts.get(R.string.wallet_benefits)))benefits=i;
        }
        assertTrue(price>=0 && benefits>price);
    }

    @Test public void noticesForExpiredAndProviderTerminatedPlansDoNotClaimRenewalIsActive() throws Exception {
        Host h=start();
        event(h,openSession(h),"home","data","premiumKnown",false,"premium",false,
                "starsKnown",false,"stars",0,"nanos",0);
        click(R.string.wallet_subscriptions);
        JSONObject old=subscription(false).put("editable",false).put("expired",true);
        JSONObject ended=subscription(false).put("index",1).put("editable",false).put("stoppedByBot",true);
        event(h,openSession(h),"subscriptions","data","page",1,"more",false,
                "items",new JSONArray().put(old).put(ended));
        assertFalse(label(R.string.wallet_renewing));
        assertTrue(label(R.string.wallet_expired));
        assertTrue(label(R.string.wallet_stopped_by_bot));
        assertNull(button(dialog().getWindow().getDecorView(),Texts.get(R.string.wallet_select)));
    }

    @Test public void homeBalanceUpdatesArePartialTypedAndSessionBound(){
        Host h=start();
        long s=openSession(h);
        event(h,s,"home","balance","starsKnown",true,"stars",42,"nanos",500000000);
        assertTrue(label(R.string.wallet_loading));
        event(h,s,"home","data","premiumKnown",false,"premium",false,"starsKnown",false,"stars",0,"nanos",0);
        event(h,s,"home","balance","starsKnown",true,"stars",42,"nanos",500000000);
        String balance=String.format(Texts.locale(),Texts.get(R.string.wallet_balance),
                WalletFormat.stars(42,500000000,Texts.locale()));
        assertTrue(label(dialog().getWindow().getDecorView(),balance));
        event(h,s,"home","balance","premiumKnown",true,"premium",true);
        assertTrue(label(R.string.wallet_premium_on));
        assertTrue(label(dialog().getWindow().getDecorView(),balance));
        event(h,s,"home","balance","starsKnown",true,"stars","99","nanos",0);
        assertTrue(label(dialog().getWindow().getDecorView(),balance));
        event(h,s+1,"home","balance","premiumKnown",true,"premium",false);
        assertTrue(label(R.string.wallet_premium_on));
        click(R.string.wallet_packs);
        long packs=openSession(h);
        event(h,packs,"packs","balance","premiumKnown",true,"premium",true);
        assertTrue(label(R.string.wallet_loading));
    }
}
