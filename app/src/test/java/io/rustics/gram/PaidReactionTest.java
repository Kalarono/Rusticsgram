package io.rustics.gram;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static io.rustics.gram.Native.obj;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class PaidReactionTest {
    private JSONObject available(String key, boolean premium) {
        return obj(key,new JSONArray().put(obj("type",obj("@type","reactionTypePaid"),"needs_premium",premium)));
    }
    @Test public void paidChoiceRequiresExplicitAvailability() throws Exception {
        assertTrue(PaidReaction.available(available("top_reactions",false)));
        assertTrue(PaidReaction.available(available("recent_reactions",false)));
        assertTrue(PaidReaction.available(available("popular_reactions",false)));
        assertFalse(PaidReaction.available(available("top_reactions",true)));
        JSONObject tags=available("top_reactions",false); tags.put("are_tags",true);
        assertFalse(PaidReaction.available(tags));
        JSONObject blocked=available("top_reactions",false); blocked.put("unavailability_reason",obj("@type","unavailable"));
        assertFalse(PaidReaction.available(blocked));
        assertFalse(PaidReaction.available(null));
    }
    @Test public void amountMustBeAnExplicitWholeNumberWithinBalanceAndLimit() {
        assertEquals(0,PaidReaction.amount("",100,50));
        assertEquals(0,PaidReaction.amount("0",100,50));
        assertEquals(0,PaidReaction.amount("1.5",100,50));
        assertEquals(0,PaidReaction.amount("-1",100,50));
        assertEquals(0,PaidReaction.amount("51",100,50));
        assertEquals(0,PaidReaction.amount("51",50,100));
        assertEquals(0,PaidReaction.amount("999999999999999999999",100,50));
        assertEquals(50,PaidReaction.amount("50",100,50));
        assertEquals(1,PaidReaction.amount("1",1,100));
    }
    public static class Host extends ScreenTest.OfflineActivity {
        final java.util.ArrayList<String> commands=new java.util.ArrayList<>();
        final java.util.ArrayList<JSONObject> payloads=new java.util.ArrayList<>();
        String notice;
        @Override void cmd(String command,Object... fields){
            if(command.startsWith("paidReaction") || command.equals("reaction")){commands.add(command);payloads.add(obj(fields));}
            else super.cmd(command,fields);
        }
        @Override void notice(String text){notice=text;}
    }

    private org.robolectric.android.controller.ActivityController<Host> controller;
    private Host host;
    private PaidReaction flow;
    private boolean current;
    @org.junit.Before public void setup(){
        controller=org.robolectric.Robolectric.buildActivity(Host.class).setup();
        host=controller.get(); current=true;
        flow=new PaidReaction(host,()->current,77,12,3,42);
        flow.start();
    }
    @org.junit.After public void stop(){flow.cancel(); controller.pause().stop().destroy();}
    private JSONObject event(String stage) throws Exception {
        return obj("event","paidReaction","stage",stage,"session",host.payloads.get(0).optLong("session"),
                "chat",77,"id",12,"generation",3,"owner",42,"title","Channel","post","Preview",
                "stars",100,"nanos",123,"max",50,"senders",new JSONArray()
                        .put(obj("id",0,"name","Anonymous")).put(obj("id",42,"name","Me"))
                        .put(obj("id",-77,"name","Channel")));
    }
    private android.app.AlertDialog dialog(){
        return org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
    }
    private void click(){
        dialog().getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
    }
    private <T extends android.view.View> T find(android.view.View view,Class<T> cls){
        if(cls.isInstance(view))return cls.cast(view);
        if(view instanceof android.view.ViewGroup){
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                T found=find(group.getChildAt(i),cls); if(found!=null)return found;
            }
        }
        return null;
    }
    private void enter() throws Exception {
        flow.event(event("options"));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        android.view.View decor=dialog().getWindow().getDecorView();
        assertTrue((dialog().getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        android.widget.EditText amount=find(decor,android.widget.EditText.class);
        android.widget.RadioGroup senders=find(decor,android.widget.RadioGroup.class);
        assertEquals(-1,senders.getCheckedRadioButtonId());
        click();
        assertEquals(1,host.commands.size());
        amount.setText("25"); click();
        assertEquals(1,host.commands.size());
        senders.check(senders.getChildAt(1).getId()); click();
        assertEquals("paidReactionReview",host.commands.get(1));
        assertEquals(25,host.payloads.get(1).optInt("count"));
        assertEquals(42,host.payloads.get(1).optLong("sender"));
    }
    private void acknowledgeVisibility(android.app.AlertDialog d){
        android.widget.Button pay=d.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        assertFalse("read and confirm the privacy change before spending",pay.isEnabled());
        pay.performClick();
        assertFalse(host.commands.contains("paidReactionPay"));
        android.widget.CheckBox grant=find(d.getWindow().getDecorView(),android.widget.CheckBox.class);
        assertNotNull(grant);
        assertFalse(grant.isChecked());
        grant.performClick();
        assertTrue(pay.isEnabled());
        grant.performClick();
        assertFalse(pay.isEnabled());
        grant.performClick();
        assertTrue(pay.isEnabled());
    }

    @Test @Config(qualifiers="w280dp-h460dp-mdpi")
    public void rejectingVisibilityClosesWithoutCharging() throws Exception {
        enter();
        flow.event(event("review").put("count",25).put("sender",42).put("token",123));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        android.app.AlertDialog d=dialog();
        assertFalse(d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled());
        assertTrue(d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).getText().toString().contains("25"));
        d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertFalse(host.commands.contains("paidReactionPay"));
        assertEquals("paidReactionCancel",host.commands.get(2));
    }

    @Test public void explicitReviewAndSingleCharge() throws Exception {
        enter();
        JSONObject review=event("review"); review.put("count",25);review.put("sender",42);review.put("token",123);
        flow.event(review);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(2,host.commands.size());
        android.app.AlertDialog confirm=dialog();
        assertTrue((confirm.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
        acknowledgeVisibility(confirm);
        android.view.View button=confirm.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        button.performClick(); button.performClick();
        assertEquals("paidReactionPay",host.commands.get(2));
        assertEquals(3,host.commands.size());
        assertEquals(123,host.payloads.get(2).optLong("token"));
        flow.event(event("sent"));
        assertFalse(flow.active());
    }
    @Test public void actualChannelPickerNeverRoutesPaidThroughTheEmojiCommand() throws Exception {
        flow.cancel();
        host.commands.clear(); host.payloads.clear();
        host.onEvent(obj("event","auth","stage","Ready"));
        host.onEvent(obj("event","me","id",42,"name","Me"));
        long chat=-1000000000042L;
        host.onEvent(obj("event","history","generation",3,"topic",0,"chat",
            obj("id",chat,"title","Channel","channel",true,"write",false),
            "items",new JSONArray().put(obj("id",12,"text","News","date",1700000000))));
        Conversation room=org.robolectric.util.ReflectionHelpers.getField(host,"conversation");
        org.robolectric.util.ReflectionHelpers.callInstanceMethod(room,"chooseReaction",
            org.robolectric.util.ReflectionHelpers.ClassParameter.from(long.class,12L));
        long token=org.robolectric.util.ReflectionHelpers.getField(room,"reactionToken");
        JSONObject choices=available("top_reactions",false);
        choices.getJSONArray("top_reactions").put(obj("type",obj("@type","reactionTypeEmoji","emoji","❤")));
        host.onEvent(obj("event","reactionChoices","generation",3,"chat",chat,
            "token",token,"message",12,"available",choices));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        android.widget.ListView menu=dialog().getListView();
        assertEquals(2,menu.getCount());
        menu.performItemClick(null,1,1);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(java.util.Collections.singletonList("paidReactionPrepare"),host.commands);
        assertEquals(42,host.payloads.get(0).optLong("owner"));
        assertEquals(chat,host.payloads.get(0).optLong("chat"));
        JSONObject options=event("options").put("chat",chat);
        host.onEvent(options);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertNotNull(find(dialog().getWindow().getDecorView(),android.widget.RadioGroup.class));
        android.app.AlertDialog before=dialog();
        host.onEvent(obj("event","history","generation",4,"topic",0,"chat",
            obj("id",7,"title","Another chat","write",true),"items",new JSONArray()));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertFalse(before.isShowing());
        assertEquals("paidReactionCancel",host.commands.get(1));
        assertEquals(2,host.commands.size());
        host.onEvent(options);
        assertEquals(2,host.commands.size());
    }

    @Test public void aTimeoutNeverRetriesOrClaimsAPaymentWasCancelled() throws Exception {
        enter();
        flow.event(event("review").put("count",25).put("sender",42).put("token",123));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        acknowledgeVisibility(dialog());
        click();
        assertEquals("paidReactionPay",host.commands.get(2));
        org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowLooper>extract(
                android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(61));
        assertFalse(flow.active());
        assertEquals(host.getString(R.string.pr_unknown),host.notice);
        assertEquals("paidReactionCancel",host.commands.get(3));
        flow.event(event("sent"));
        assertEquals(4,host.commands.size());
        assertEquals(host.getString(R.string.pr_unknown),host.notice);
    }

    @Test public void changedReviewAndStaleScopeNeverCharge() throws Exception {
        enter();
        JSONObject review=event("review"); review.put("count",25);review.put("sender",42);review.put("token",123);
        review.put("stars",99); flow.event(review);
        assertEquals("paidReactionCancel",host.commands.get(2));
        assertFalse(host.commands.contains("paidReactionPay"));
    }
    @Test public void foreignEventsAreIgnoredAndScopeLossCancels() throws Exception {
        JSONObject foreign=event("options"); foreign.put("owner",43); flow.event(foreign);
        assertTrue(flow.active());
        current=false; flow.validate();
        assertFalse(flow.active());
        assertEquals("paidReactionCancel",host.commands.get(1));
        flow.event(event("options"));
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        assertEquals(2,host.commands.size());
    }
}
