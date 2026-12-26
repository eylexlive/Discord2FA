package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

import static io.github.eylexlive.discord2fa.core.ReminderPlan.Line.FULL;
import static io.github.eylexlive.discord2fa.core.ReminderPlan.Line.LAST;
import static io.github.eylexlive.discord2fa.core.ReminderPlan.Line.SHORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A6.3 / A6.7: reminder schedules for COMPACT / V3 x action bar yes / no x intervals x short holds. */
class ReminderPlanTest {

    private static NavigableMap<Long, ReminderPlan.Line> m(Object... pairs) {
        TreeMap<Long, ReminderPlan.Line> out = new TreeMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put(((Number) pairs[i]).longValue(), (ReminderPlan.Line) pairs[i + 1]);
        }
        return out;
    }

    @Test
    void compactWithActionBarDefault60By20IsFortyAndTwentyOnly() {
        // spec A6.7: "with the default 60 s countdown that means chat lines at 40 s and 20 s left (plus the start block)"
        assertEquals(m(40, SHORT, 20, SHORT), ReminderPlan.plan(false, true, 20, 60));
    }

    @Test
    void compactWithoutActionBarAddsTenAndFiveSecondLines() {
        assertEquals(m(40, SHORT, 20, SHORT, 10, LAST, 5, LAST), ReminderPlan.plan(false, false, 20, 60));
    }

    @Test
    void v3StyleWithIntervalTenIsTheA5Schedule() {
        NavigableMap<Long, ReminderPlan.Line> v3 = ReminderPlan.plan(true, true, 10, 60);
        assertEquals(m(50, FULL, 40, FULL, 30, FULL, 20, FULL, 10, FULL, 5, LAST, 4, LAST, 3, LAST, 2, LAST, 1, LAST),
                v3);
        assertEquals(v3, ReminderPlan.plan(true, false, 10, 60), "V3 does not depend on the action bar");
        for (long left = 1; left < 60; left++) {
            assertEquals(AuthSession.shouldRemind(left, 60), v3.containsKey(left), "same seconds as v3 at " + left);
        }
    }

    @Test
    void v3StyleWithIntervalTwenty() {
        assertEquals(m(40, FULL, 20, FULL, 5, LAST, 4, LAST, 3, LAST, 2, LAST, 1, LAST),
                ReminderPlan.plan(true, true, 20, 60));
    }

    @Test
    void holdsShorterThanTheInterval() {
        // 10 s (the smallest auth-countdown) with the default 20 s interval
        assertEquals(m(), ReminderPlan.plan(false, true, 20, 10), "start block + action bar only");
        assertEquals(m(5, LAST), ReminderPlan.plan(false, false, 20, 10), "1.8: the end is still announced");
        assertEquals(m(5, LAST, 4, LAST, 3, LAST, 2, LAST, 1, LAST), ReminderPlan.plan(true, true, 20, 10));
        // the lab: 20 s hold, 20 s interval
        assertEquals(m(), ReminderPlan.plan(false, true, 20, 20));
        assertEquals(m(10, LAST, 5, LAST), ReminderPlan.plan(false, false, 20, 20));
        // 12 s, interval 5: 10 is too close to the start block, 5 is not
        assertEquals(m(5, LAST), ReminderPlan.plan(false, false, 5, 12));
    }

    @Test
    void shortIntervals() {
        assertEquals(m(55, SHORT, 50, SHORT, 45, SHORT, 40, SHORT, 35, SHORT, 30, SHORT, 25, SHORT, 20, SHORT,
                15, SHORT, 10, SHORT), ReminderPlan.plan(false, true, 5, 60));
        NavigableMap<Long, ReminderPlan.Line> noBar = ReminderPlan.plan(false, false, 5, 60);
        assertEquals(SHORT, noBar.get(10L));
        assertEquals(LAST, noBar.get(5L));
        assertEquals(11, noBar.size());
    }

    @Test
    void longHoldsAndOddLengths() {
        // 45 s with 20 s: 40 comes 5 s after the start block (allowed), then 20
        assertEquals(m(40, SHORT, 20, SHORT), ReminderPlan.plan(false, true, 20, 45));
        assertEquals(m(40, FULL, 20, FULL, 5, LAST, 4, LAST, 3, LAST, 2, LAST, 1, LAST),
                ReminderPlan.plan(true, true, 20, 45), "V3 keeps v3's 'multiple of the interval' rule");
        // 43 s: 40 would come 3 s after the start: skipped
        assertEquals(m(20, SHORT), ReminderPlan.plan(false, true, 20, 43));
        // link hold of 5 minutes, 120 s interval
        assertEquals(m(240, SHORT, 120, SHORT), ReminderPlan.plan(false, true, 120, 300));
    }

    @Test
    void theIntervalIsClamped() {
        assertEquals(ReminderPlan.plan(false, true, 5, 60), ReminderPlan.plan(false, true, 1, 60));
        assertEquals(ReminderPlan.plan(false, true, 120, 600), ReminderPlan.plan(false, true, 500, 600));
    }

    @Test
    void compactNeverSendsTwoLinesWithinFiveSecondsAndNothingInTheLastSecondsWithABar() {
        for (int interval = 5; interval <= 120; interval += 5) {
            for (long total = 10; total <= 300; total += 7) {
                for (boolean bar : new boolean[] {true, false}) {
                    NavigableMap<Long, ReminderPlan.Line> plan = ReminderPlan.plan(false, bar, interval, total);
                    long previous = total;
                    for (Map.Entry<Long, ReminderPlan.Line> e : plan.descendingMap().entrySet()) {
                        assertTrue(previous - e.getKey() >= ReminderPlan.MIN_GAP,
                                "gap " + interval + "/" + total + "/" + bar + " at " + e.getKey());
                        assertTrue(e.getKey() > 0 && e.getKey() < total);
                        if (bar) {
                            assertTrue(e.getKey() > ReminderPlan.LAST_SECONDS, "chat in the last seconds with a bar");
                        }
                        previous = e.getKey();
                    }
                }
            }
        }
    }

    @Test
    void aLateTimerStillReminds() {
        NavigableMap<Long, ReminderPlan.Line> plan = ReminderPlan.plan(false, false, 20, 60);
        assertEquals(SHORT, ReminderPlan.due(plan, 40, 41));
        assertEquals(SHORT, ReminderPlan.due(plan, 39, 41), "40 was skipped");
        assertEquals(LAST, ReminderPlan.due(plan, 4, 6), "5 was skipped");
        assertNull(ReminderPlan.due(plan, 38, 39));
        assertNull(ReminderPlan.due(plan, 58, -1), "first tick");
        assertNull(ReminderPlan.due(plan, 41, 43));
    }
}
