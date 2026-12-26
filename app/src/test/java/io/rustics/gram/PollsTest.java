package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import java.util.ArrayList;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w360dp-h720dp-mdpi")
public class PollsTest {
    public static class PollActivity extends ScreenTest.OfflineActivity {
        JSONObject vote,send;
        @Override void cmd(String command,Object... fields) {
            if(command.equals("votePoll"))vote=obj(fields);
            else if(command.equals("sendPoll"))send=obj(fields);
            else super.cmd(command,fields);
        }
    }

    private JSONObject poll() throws Exception {
        return new JSONObject("{\"closed\":false,\"restricted\":false,\"multiple\":false,"+
            "\"revote\":true,\"quiz\":false,\"options\":[{\"text\":\"А\",\"chosen\":true},{\"text\":\"Б\"}]}");
    }

    @Test public void choicesRespectPollStateAndType() throws Exception {
        JSONObject p=poll();
        assertTrue(Polls.canVote(p));
        assertTrue(Polls.validSelection(p,new JSONArray().put(1)));
        assertTrue(Polls.validSelection(p,new JSONArray()));
        assertFalse(Polls.validSelection(p,new JSONArray().put(0).put(1)));
        assertFalse(Polls.validSelection(p,new JSONArray().put(2)));
        p.put("revote",false);
        assertFalse(Polls.validSelection(p,new JSONArray()));
        p.put("closed",true);
        assertFalse(Polls.canVote(p));
        p.put("closed",false).put("restricted",true);
        assertFalse(Polls.canVote(p));
        p.put("restricted",false).put("options",new JSONArray().put(obj("text","Иду")));
        assertTrue(Polls.validSelection(p,new JSONArray().put(0)));
    }

    @Test public void validatesDraftWithoutGuessingQuizAnswer() {
        assertNull(Polls.validateDraft("Вопрос",Arrays.asList("А","Б"),-1));
        assertNotNull(Polls.validateDraft("",Arrays.asList("А","Б"),-1));
        assertNotNull(Polls.validateDraft("Вопрос",Arrays.asList("А"," "),-1));
        assertNotNull(Polls.validateDraft("Вопрос",Arrays.asList("А","Б"),2));
    }

    private JSONObject row(String key) {
        JSONObject p=obj("question","Выбор?","key",key,"order",new JSONArray().put(1).put(0),
                "options",new JSONArray().put(obj("text","А")).put(obj("text","Б")),
                "multiple",false,"revote",true,"results",false);
        return obj("id",10,"text","Опрос","poll",p);
    }

    private Conversation history(PollActivity host,String key,long generation) {
        host.onEvent(obj("event","history","chat",obj("id",77,"title","Чат","write",true),
                "items",new JSONArray().put(row(key)),"generation",generation));
        return ReflectionHelpers.getField(host,"conversation");
    }

    private AlertDialog clickPoll(Conversation room) {
        ListView list=ReflectionHelpers.getField(room,"list");
        Ui.Rows rows=ReflectionHelpers.getField(room,"rows");
        int position=list.getHeaderViewsCount();
        View view=rows.getView(0,null,list);
        list.getOnItemClickListener().onItemClick(list,view,position,10);
        return ShadowAlertDialog.getLatestAlertDialog();
    }

    @Test public void clickingPollUsesOriginalOptionIndicesAndRejectsChangedCards() {
        ActivityController<PollActivity> controller=Robolectric.buildActivity(PollActivity.class).setup();
        try {
            PollActivity host=controller.get();
            Conversation room=history(host,"v1",3);
            AlertDialog dialog=clickPoll(room);
            assertNotNull(dialog);
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            ArrayList<View> privacy=new ArrayList<>();
            dialog.getWindow().getDecorView().findViewsWithText(privacy,"голос виден другим",View.FIND_VIEWS_WITH_TEXT);
            assertFalse(privacy.isEmpty());
            Shadow.<ShadowAlertDialog>extract(dialog).clickOnItem(0);
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNotNull(host.vote);
            assertEquals(1,host.vote.optJSONArray("options").optInt(0));
            assertEquals("v1",host.vote.optString("key"));

            host.vote=null;
            dialog=clickPoll(room);
            Shadow.<ShadowAlertDialog>extract(dialog).clickOnItem(1);
            history(host,"v2",3);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(host.vote);
        } finally {controller.pause().stop().destroy();}
    }

    private void edits(View view,ArrayList<EditText> result) {
        if(view instanceof EditText)result.add((EditText)view);
        else if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)edits(group.getChildAt(i),result);
        }
    }

    @Test public void multipleChoiceUsesDisplayedOrderAndCanRetract() throws Exception {
        ActivityController<PollActivity> controller=Robolectric.buildActivity(PollActivity.class).setup();
        try {
            PollActivity host=controller.get();
            Conversation room=history(host,"v1",3);
            JSONObject poll=room.currentItem(10).getJSONObject("poll");
            poll.put("multiple",true).put("anonymous",true);
            poll.getJSONArray("options").getJSONObject(0).put("chosen",true);
            AlertDialog dialog=clickPoll(room);
            ShadowLooper.idleMainLooper();
            ListView list=dialog.getListView();
            assertTrue(list.isItemChecked(1));
            list.performItemClick(list.getAdapter().getView(0,null,list),0,0);
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals("[1,0]",host.vote.getJSONArray("options").toString());
            host.vote=null;
            dialog=clickPoll(room);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            ShadowLooper.idleMainLooper();
            assertEquals(0,host.vote.getJSONArray("options").length());
        } finally {controller.pause().stop().destroy();}
    }

    @Test public void composeConfirmsDestinationAndRejectsChangedConversation() {
        ActivityController<PollActivity> controller=Robolectric.buildActivity(PollActivity.class).setup();
        try {
            PollActivity host=controller.get();
            Conversation room=history(host,"v1",3);
            Polls.compose(host,room);
            AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            ArrayList<EditText> fields=new ArrayList<>();
            edits(dialog.getWindow().getDecorView(),fields);
            assertEquals(3,fields.size());
            fields.get(0).setText("Вопрос?");
            fields.get(1).setText("А");
            fields.get(2).setText("Б");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(dialog,confirm);
            String summary=Shadow.<ShadowAlertDialog>extract(confirm).getMessage().toString();
            assertTrue(summary.contains("Анонимн"));
            assertTrue(summary.contains("Чат"));
            assertTrue(summary.contains("Б"));
            confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(host.send);
            assertTrue(dialog.isShowing());
            assertEquals("Вопрос?",fields.get(0).getText().toString());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            confirm=ShadowAlertDialog.getLatestAlertDialog();
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertFalse(dialog.isShowing());
            assertNotNull(host.send);
            assertEquals(77,host.send.optLong("chat"));
            assertEquals(2,host.send.optJSONArray("options").length());

            host.send=null;
            Polls.compose(host,room);
            dialog=ShadowAlertDialog.getLatestAlertDialog();
            fields.clear();
            edits(dialog.getWindow().getDecorView(),fields);
            fields.get(0).setText("Ещё?");
            fields.get(1).setText("Да");
            fields.get(2).setText("Нет");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            confirm=ShadowAlertDialog.getLatestAlertDialog();
            history(host,"v2",4);
            confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            ShadowLooper.idleMainLooper();
            assertNull(host.send);
        } finally {controller.pause().stop().destroy();}
    }
}
