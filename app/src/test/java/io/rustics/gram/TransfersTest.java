package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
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

import static io.rustics.gram.Native.obj;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w360dp-h720dp-mdpi")
public class TransfersTest {
    public static class Host extends ScreenTest.OfflineActivity {
        JSONObject request;
        int lists, actions;
        @Override void cmd(String command, Object... fields) {
            if (command.equals("transfers")) {
                request = obj(fields);
                if ("list".equals(request.optString("action"))) lists++;
                else actions++;
            } else super.cmd(command, fields);
        }
    }

    private ActivityController<Host> controller;
    private Transfers transfers;
    private Host start() {
        controller = Robolectric.buildActivity(Host.class).setup();
        Host host = controller.get();
        host.currentUser = 123;
        transfers = new Transfers(host);
        return host;
    }

    @After public void stop() {
        if (transfers != null) transfers.close();
        if (controller != null) controller.pause().stop().destroy();
    }

    private static View find(View view, String text) {
        if (view instanceof TextView && ((TextView)view).getText().toString().contains(text)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), text);
                if (result != null) return result;
            }
        }
        return null;
    }

    @Test public void aManualDownloadOpensTheTransferListAndStopsRefreshingOnPause() {
        Host host = start();
        host.onEvent(obj("event","loading","transfers",true));
        AlertDialog loading = ShadowAlertDialog.getLatestAlertDialog();
        View button = find(loading.getWindow().getDecorView(), Texts.get(R.string.transfers_title));
        assertNotNull(button);
        button.performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1,host.lists);
        long ticket = host.request.optLong("ticket");
        host.onEvent(obj("event","transfers","ticket",ticket,"owner",123,"items",
                new JSONArray().put(obj("key",32,"title","Image transfer","state","active","kind","photo","canCancel",true))));
        AlertDialog screen = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(screen.getWindow().getDecorView(),"Image transfer"));
        controller.pause().stop();
        ShadowLooper.idleMainLooper(3,java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(screen.isShowing());
        assertEquals(1,host.lists);
        controller.start().resume();
    }

    @Test public void onlyCurrentAccountAndTicketCanDisplayTransferProgress() {
        Host host = start();
        transfers.show();
        long ticket = host.request.optLong("ticket");
        View root = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        JSONArray items = new JSONArray().put(obj("key", 41L, "upload", true,
                "title", "Project chat", "kind", "document", "state", "active",
                "done", 40L, "total", 100L, "rate", 10L, "canCancel", true));
        transfers.event(obj("event", "transfers", "ticket", ticket + 1, "owner", 123L, "items", items));
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 456L, "items", items));
        assertNull(find(root, "Project chat"));
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L, "items", items));
        assertNotNull(find(root, "Project chat"));
        assertNotNull(find(root, "40%"));
    }
    @Test public void stoppingRequiresConfirmationAndUsesOnlyTheSelectedKey() {
        Host host = start();
        transfers.show();
        long ticket = host.request.optLong("ticket");
        JSONArray items = new JSONArray()
                .put(obj("key", 41L, "upload", true, "title", "Outgoing chat", "kind", "photo",
                        "state", "active", "canCancel", true))
                .put(obj("key", 42L, "upload", false, "title", "Incoming chat", "kind", "video",
                        "state", "active", "canCancel", true));
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L, "items", items));
        View root = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        View stop = find(root, Texts.get(R.string.transfers_stop));
        assertNotNull(stop);
        stop.performClick();
        assertEquals(0, host.actions);
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(find(confirm.getWindow().getDecorView(),"Outgoing chat"));
        assertNotNull(find(confirm.getWindow().getDecorView(),"41"));
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, host.actions);
        assertEquals("stop", host.request.optString("action"));
        assertEquals(41L, host.request.optLong("key"));
        assertEquals(ticket, host.request.optLong("ticket"));
    }
    @Test public void failedIncomingTransferCanBeRetriedWithoutTouchingOtherFiles() {
        Host host = start();
        transfers.show();
        long ticket = host.request.optLong("ticket");
        JSONArray items = new JSONArray().put(obj("key", 52L, "upload", false, "title", "Report",
                "kind", "document", "state", "failed", "error", "Network unavailable", "canRetry", true));
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L, "items", items));
        View root = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        assertNotNull(find(root, "Network unavailable"));
        find(root, Texts.get(R.string.transfers_retry)).performClick();
        assertEquals(0, host.actions);
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, host.actions);
        assertEquals("retry", host.request.optString("action"));
        assertEquals(52L, host.request.optLong("key"));
    }
    @Test public void changingAccountInvalidatesAnOpenConfirmationAndClosesTheScreen() {
        Host host = start();
        transfers.show();
        AlertDialog screen = ShadowAlertDialog.getLatestAlertDialog();
        long ticket = host.request.optLong("ticket");
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L,
                "items", new JSONArray().put(obj("key", 41L, "title", "Chat", "canCancel", true))));
        find(screen.getWindow().getDecorView(), Texts.get(R.string.transfers_stop)).performClick();
        AlertDialog confirm = ShadowAlertDialog.getLatestAlertDialog();
        host.currentUser = 456;
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0, host.actions);
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(screen.isShowing());
    }

    @Test public void pollingStopsWhenClosedAndOldSnapshotsCannotReachAReopenedScreen() {
        Host host = start();
        transfers.show();
        long old = host.request.optLong("ticket");
        transfers.event(obj("event", "transfers", "ticket", old, "owner", 123L, "items", new JSONArray()));
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(2, host.lists);
        transfers.close();
        ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(2, host.lists);
        transfers.show();
        assertNotEquals(old, host.request.optLong("ticket"));
        View root = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        transfers.event(obj("event", "transfers", "ticket", old, "owner", 123L,
                "items", new JSONArray().put(obj("key", 1L, "title", "Stale chat"))));
        assertNull(find(root, "Stale chat"));
    }
    @Test public void refreshingKeepsTheExistingActionAndItsFocus() {
        Host host = start();
        transfers.show();
        long ticket = host.request.optLong("ticket");
        View root = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        JSONObject first = obj("key", 41L, "title", "Chat", "state", "active", "canCancel", true,
                "done", 10L, "total", 100L);
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L,
                "items", new JSONArray().put(first)));
        View stop = find(root, Texts.get(R.string.transfers_stop));
        stop.setFocusableInTouchMode(true);
        assertTrue(stop.requestFocus());
        JSONObject next = obj("key", 41L, "title", "Chat", "state", "active", "canCancel", true,
                "done", 20L, "total", 100L);
        transfers.event(obj("event", "transfers", "ticket", ticket, "owner", 123L,
                "items", new JSONArray().put(next)));
        assertSame(stop, find(root, Texts.get(R.string.transfers_stop)));
        assertTrue(stop.hasFocus());
        assertNotNull(find(root, "20%"));
    }
    @Test public void openingRequestsAListWithAPositiveTicket() {
        Host host = start();
        transfers.show();
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing());
        assertEquals(1, host.lists);
        assertTrue(host.request.optLong("ticket") > 0);
    }
}
