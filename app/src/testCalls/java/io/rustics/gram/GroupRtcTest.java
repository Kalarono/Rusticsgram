package io.rustics.gram;

import org.junit.Test;
import io.github.pytgcalls.models.SsrcGroup;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class GroupRtcTest {
    @Test public void acceptsOnlyDisabledOrEvenBoundedScreenSizes() {
        assertTrue(GroupRtc.validScreenSize(0, 0));
        assertTrue(GroupRtc.validScreenSize(720, 404));
        assertTrue(GroupRtc.validScreenSize(404, 720));
        assertFalse(GroupRtc.validScreenSize(0, 2));
        assertFalse(GroupRtc.validScreenSize(721, 400));
        assertFalse(GroupRtc.validScreenSize(722, 400));
        assertFalse(GroupRtc.validScreenSize(-2, -2));
    }

    @Test public void broadcastRepliesRetainQualityUpdateForEachRequestedPart() {
        GroupRtc.Requests requests = new GroupRtc.Requests();
        requests.add(8, 1, true);
        requests.add(8, 2, false);
        requests.add(9, 1, false);
        assertTrue(requests.take(8, 1));
        assertFalse(requests.take(8, 2));
        assertFalse(requests.take(9, 1));
        assertFalse(requests.take(8, 1));
    }

    @Test public void switchingSubscriptionsRejectsOldFramesAndDeduplicates() {
        GroupRtc.Subscriptions subscriptions = new GroupRtc.Subscriptions();
        List<String> operations = new ArrayList<>();
        GroupRtc.Subscriptions.Port port = new GroupRtc.Subscriptions.Port() {
            public int add(long participant, String endpoint, List<SsrcGroup> groups) {
                operations.add("add " + endpoint);
                return groups.get(0).ssrcs.get(0);
            }
            public void remove(String endpoint) { operations.add("remove " + endpoint); }
        };
        List<SsrcGroup> first = Arrays.asList(new SsrcGroup("SIM", Arrays.asList(-1)));
        List<SsrcGroup> second = Arrays.asList(new SsrcGroup("SIM", Arrays.asList(42)));
        subscriptions.select(-10, "a", first, port);
        assertTrue(subscriptions.accepts(0xffffffffL));
        subscriptions.select(-10, "a", first, port);
        subscriptions.select(20, "b", second, port);
        assertFalse(subscriptions.accepts(0xffffffffL));
        assertTrue(subscriptions.accepts(42));
        subscriptions.select(0, "", null, port);
        assertFalse(subscriptions.accepts(42));
        assertEquals(Arrays.asList("add a", "remove a", "add b", "remove b"), operations);
    }

    @Test public void rejectedNativeSubscriptionIsRemovedAndCannotDeliverFrames() {
        GroupRtc.Subscriptions subscriptions = new GroupRtc.Subscriptions();
        List<String> operations = new ArrayList<>();
        GroupRtc.Subscriptions.Port port = new GroupRtc.Subscriptions.Port() {
            public int add(long participant, String endpoint, List<SsrcGroup> groups) {
                operations.add("add " + endpoint);
                return 0;
            }
            public void remove(String endpoint) { operations.add("remove " + endpoint); }
        };
        try {
            subscriptions.select(7, "bad", Arrays.asList(new SsrcGroup("SIM", Arrays.asList(42))), port);
            fail("Invalid native SSRC accepted");
        } catch (IllegalArgumentException expected) { }
        assertFalse(subscriptions.accepts(42));
        assertEquals(Arrays.asList("add bad", "remove bad"), operations);
    }
}
