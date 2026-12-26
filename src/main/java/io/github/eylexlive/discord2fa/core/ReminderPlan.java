package io.github.eylexlive.discord2fa.core;

import java.util.Collections;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * A6.3 / A6.7: when the chat reminds a waiting player, as a pure function of the reminder style, whether an action
 * bar counts the seconds, the interval and the length of the hold. The start block (the full instruction) is sent
 * when the hold starts and is not part of the plan; the timeout at 0 is not either.
 *
 * <ul>
 *   <li><b>V3</b> (Discord2FA 3, as A5 left it): the full text when the seconds left are a multiple of the interval
 *       (and more than {@value #LAST_SECONDS}), then one short line in each of the last {@value #LAST_SECONDS} seconds
 *       (A5.1.4: never the full text every second). With {@code interval = 10} this is exactly the A5 schedule.</li>
 *   <li><b>COMPACT</b>: one short line when the seconds left are a multiple of the interval and more than
 *       {@value #LAST_SECONDS}; at least {@value #MIN_GAP} seconds after the previous chat line (the start block
 *       counts), so a short hold never gets a reminder right after its instruction.
 *       <ul>
 *         <li>With an action bar: nothing else; the last seconds are counted in the action bar only.</li>
 *         <li>Without one (1.8.8): the short line carries the seconds, plus a last-seconds line at 10 and at 5
 *             seconds left, each only when the previous chat line is at least {@value #MIN_GAP} seconds older
 *             (never more than one line per 5 seconds).</li>
 *       </ul></li>
 * </ul>
 * A hold shorter than the interval: COMPACT with an action bar shows only the start block (and the bar); without an
 * action bar it gets the 10 / 5 second lines that fit; V3 gets the last-seconds lines.
 */
public final class ReminderPlan {

    /** What to send at a second. */
    public enum Line {
        /** The full instruction again (V3 style). */
        FULL,
        /** One short state line with the seconds (COMPACT style). */
        SHORT,
        /** The short countdown line of the last seconds ({@code login.countdown-short}). */
        LAST
    }

    /** Seconds at the end that are "the last seconds". */
    public static final long LAST_SECONDS = 5L;
    /** COMPACT: least seconds between two chat lines of the countdown. */
    public static final long MIN_GAP = 5L;

    private ReminderPlan() {
    }

    /**
     * @param v3        true for {@code reminder-style: V3}, false for COMPACT
     * @param actionBar an action bar shows the seconds to this player
     * @param interval  {@code reminder-interval-seconds} (clamped to 5 - 120)
     * @param total     seconds of the whole hold
     * @return seconds left → line, for every second where something is sent (unmodifiable)
     */
    public static NavigableMap<Long, Line> plan(boolean v3, boolean actionBar, int interval, long total) {
        long every = Math.max(5, Math.min(120, interval));
        TreeMap<Long, Line> out = new TreeMap<>();
        if (v3) {
            for (long left = total - 1; left >= 1; left--) {
                if (left <= LAST_SECONDS) {
                    out.put(left, Line.LAST);
                } else if (left % every == 0) {
                    out.put(left, Line.FULL);
                }
            }
            return Collections.unmodifiableNavigableMap(out);
        }
        long previous = total; // the start block
        for (long left = total - 1; left >= 1; left--) {
            if (previous - left < MIN_GAP) {
                continue;
            }
            if (left > LAST_SECONDS && left % every == 0) {
                out.put(left, Line.SHORT);
                previous = left;
            } else if (!actionBar && (left == 2 * LAST_SECONDS || left == LAST_SECONDS)) {
                out.put(left, Line.LAST);
                previous = left;
            }
        }
        return Collections.unmodifiableNavigableMap(out);
    }

    /**
     * The line due now, allowing for a late timer: the planned line of {@code left}, or else the one of a second the
     * shown countdown jumped over since the previous tick (seen in the labs: 11 → 9 under load), so a reminder is
     * not lost. One line per tick at most.
     *
     * @param plan     the plan of the hold
     * @param left     seconds left now
     * @param previous seconds shown at the previous tick, -1 before the first
     * @return the line to send now, or null
     */
    public static Line due(NavigableMap<Long, Line> plan, long left, long previous) {
        Line now = plan.get(left);
        if (now != null) {
            return now;
        }
        if (previous <= 0 || previous - left < 2) {
            return null;
        }
        java.util.Map.Entry<Long, Line> skipped = plan.higherEntry(left);
        return skipped != null && skipped.getKey() < previous ? skipped.getValue() : null;
    }
}
