package io.github.eylexlive.discord2fa.discord;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestTrackerTest {

    private final RequestTracker<String> tracker = new RequestTracker<>();

    @Test
    void sendThenResolveEditsAndForgets() {
        long t = tracker.begin("s1", "111", 0L);
        RequestTracker.Completion c = tracker.sendSucceeded("s1", t, "channel", 42L);
        assertEquals(RequestTracker.SendOutcome.TRACKED, c.outcome);
        assertTrue(tracker.get("s1").isTracked());
        RequestTracker.Resolution<String> r = tracker.resolve("s1", "done", 1L);
        assertEquals(RequestTracker.ResolveOutcome.EDIT_NOW, r.outcome);
        assertEquals("channel", r.entry.channel);
        assertEquals(42L, r.entry.messageId);
        assertNull(tracker.get("s1"));
        assertEquals(RequestTracker.ResolveOutcome.NONE, tracker.resolve("s1", "again", 2L).outcome);
    }

    @Test
    void resolveWhileInFlightLeavesTombstoneAppliedOnSuccess() {
        long t = tracker.begin("s1", "111", 0L);
        assertEquals(RequestTracker.ResolveOutcome.TOMBSTONED, tracker.resolve("s1", "expired", 1L).outcome);
        assertEquals(RequestTracker.ResolveOutcome.TOMBSTONED, tracker.resolve("s1", "second", 2L).outcome);
        assertTrue(tracker.isTombstoned("s1", t));
        RequestTracker.Completion c = tracker.sendSucceeded("s1", t, "channel", 42L);
        assertEquals(RequestTracker.SendOutcome.APPLY_TOMBSTONE, c.outcome);
        assertEquals("expired", c.text, "the first final text wins");
        assertNull(tracker.get("s1"), "a tombstoned message is not tracked");
    }

    @Test
    void failedSendIsForgottenAndStaleTicketsAreIgnored() {
        long old = tracker.begin("s1", "111", 0L);
        long fresh = tracker.begin("s1", "111", 1L);
        tracker.abandon("s1", old);
        assertEquals(fresh, tracker.get("s1").ticket);
        assertEquals(RequestTracker.SendOutcome.STALE, tracker.sendSucceeded("s1", old, "c", 1L).outcome);
        tracker.abandon("s1", fresh);
        assertNull(tracker.get("s1"));
        assertEquals(RequestTracker.SendOutcome.STALE, tracker.sendSucceeded("s1", fresh, "c", 1L).outcome);
    }

    @Test
    void forgetOnlyTheExpectedEntry() {
        long t = tracker.begin("s1", "111", 0L);
        tracker.sendSucceeded("s1", t, "c", 1L);
        RequestTracker.Entry<String> e = tracker.get("s1");
        long t2 = tracker.begin("s1", "111", 1L);
        assertFalse(tracker.forget("s1", e));
        assertEquals(t2, tracker.get("s1").ticket);
        assertTrue(tracker.forget("s1", tracker.get("s1")));
        assertEquals(0, tracker.size());
    }

    @Test
    void purgeDropsOldEntriesAndTombstones() {
        long a = tracker.begin("a", "1", 0L);
        tracker.sendSucceeded("a", a, "c", 1L);
        tracker.begin("b", "1", 0L);
        tracker.resolve("b", "x", 50L);
        tracker.begin("c", "1", 90L);
        assertEquals(1, tracker.purge(100L, 60L, 60L));
        assertNull(tracker.get("a"));
        assertTrue(tracker.get("b").isTombstoned());
        assertEquals(1, tracker.purge(111L, 60L, 60L));
        assertNull(tracker.get("b"));
        assertEquals(1, tracker.size());
        tracker.clear();
        assertEquals(0, tracker.size());
    }
}
