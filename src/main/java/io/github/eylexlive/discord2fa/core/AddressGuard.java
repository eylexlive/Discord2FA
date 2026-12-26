package io.github.eylexlive.discord2fa.core;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Short-lived, memory-only refusals of one account name from one address (review fixes
 * {@code security-dm-flood-hit-and-run} and {@code security-concurrent-hold-lockout}, docs/v4-notes/FIX.md). No
 * Bukkit or JDA imports. Thread-safe (synchronized): pre-login reads it on the async pre-login thread, the server
 * thread writes it.
 *
 * <p>Two rules, both keyed by the lower-cased name plus the normalised address (the caller passes only PUBLIC
 * addresses: on a backend without IP forwarding every player has the proxy's address, and a refusal of that address
 * would refuse the account owner too; a null address is ignored):
 * <ul>
 *   <li><b>Unconfirmed requests:</b> every Discord request (approval or code DM) of a challenge counts. After
 *       {@link #MAX_REQUESTS} requests inside {@link #REQUEST_WINDOW_MILLIS}, further logins of that name from that
 *       address are refused until the oldest request leaves the window. A successful verification from that address
 *       clears its count. This caps the owner's DMs that a name-only stranger can cause by joining and leaving (or
 *       joining and typing one wrong code) in a loop; another address is never affected.</li>
 *   <li><b>Deny:</b> after a Deny click the name is refused from the denied address for
 *       {@link #DENY_COOLDOWN_MILLIS}. Never after a timeout (the owner may simply have missed the DM). Cleared by
 *       {@link #clearName} ({@code /discord2fa untrust}), so an owner who pressed Deny by mistake can be let back in.
 *       A second address defeats it: it only raises the cost of an attack.</li>
 * </ul>
 * Expired entries are purged on every write.
 */
public final class AddressGuard {

    /** Unconfirmed Discord requests per name and address inside {@link #REQUEST_WINDOW_MILLIS}. */
    public static final int MAX_REQUESTS = 5;
    /** Window of the request count: 10 minutes. */
    public static final long REQUEST_WINDOW_MILLIS = 10L * 60_000L;
    /** Refusal after a Deny click: 10 minutes. */
    public static final long DENY_COOLDOWN_MILLIS = 10L * 60_000L;

    /** Why a login is refused. */
    public enum Reason {
        /** Not refused. */
        NONE,
        /** A login of this name from this address was denied on Discord recently. */
        DENIED,
        /** Too many unconfirmed Discord requests of this name from this address. */
        TOO_MANY_REQUESTS
    }

    /** Result of {@link #check}. */
    public static final class Verdict {
        private static final Verdict ALLOWED = new Verdict(Reason.NONE, 0L);
        private final Reason reason;
        private final long retryAfterMillis;

        private Verdict(Reason reason, long retryAfterMillis) {
            this.reason = reason;
            this.retryAfterMillis = retryAfterMillis;
        }

        /** @return the reason ({@link Reason#NONE} when allowed) */
        public Reason reason() {
            return reason;
        }

        /** @return true when the login is refused */
        public boolean refused() {
            return reason != Reason.NONE;
        }

        /** @return milliseconds until the refusal ends (0 when allowed) */
        public long retryAfterMillis() {
            return retryAfterMillis;
        }

        /** @return whole minutes until the refusal ends, rounded up, at least 1 (0 when allowed) */
        public long retryAfterMinutes() {
            return refused() ? Math.max(1L, (retryAfterMillis + 59_999L) / 60_000L) : 0L;
        }

        @Override
        public String toString() {
            return "Verdict[reason=" + reason + ", retryAfterMillis=" + retryAfterMillis + "]";
        }
    }

    private static final class Entry {
        final Deque<Long> requests = new ArrayDeque<>();
        long deniedUntil;

        boolean expired(long now) {
            while (!requests.isEmpty() && requests.peekFirst() <= now - REQUEST_WINDOW_MILLIS) {
                requests.pollFirst();
            }
            return requests.isEmpty() && deniedUntil <= now;
        }
    }

    private final Clock clock;
    /** Guarded by {@code this}: contention is low (one call per pre-login, join and click). */
    private final Map<String, Entry> entries = new HashMap<>();

    /** @param clock time source */
    public AddressGuard(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @param name    account name (case-insensitive)
     * @param address normalised PUBLIC address, or null (then always allowed)
     * @return whether a login of {@code name} from {@code address} is refused now, and for how long
     */
    public synchronized Verdict check(String name, String address) {
        String key = key(name, address);
        Entry e = key == null ? null : entries.get(key);
        if (e == null) {
            return Verdict.ALLOWED;
        }
        long now = clock.millis();
        if (e.expired(now)) {
            entries.remove(key);
            return Verdict.ALLOWED;
        }
        if (e.deniedUntil > now) {
            return new Verdict(Reason.DENIED, e.deniedUntil - now);
        }
        if (e.requests.size() >= MAX_REQUESTS) {
            return new Verdict(Reason.TOO_MANY_REQUESTS,
                    Math.max(1L, e.requests.peekFirst() + REQUEST_WINDOW_MILLIS - now));
        }
        return Verdict.ALLOWED;
    }

    /** Counts one Discord request (approval or code DM) of {@code name} from {@code address}. */
    public synchronized void noteRequest(String name, String address) {
        String key = key(name, address);
        if (key == null) {
            return;
        }
        long now = clock.millis();
        purge(now);
        Entry e = entries.get(key);
        if (e == null) {
            e = new Entry();
            entries.put(key, e);
        }
        e.requests.addLast(now);
    }

    /** A Deny click for a login of {@code name} from {@code address}: refuse that pair for the cooldown. */
    public synchronized void noteDenied(String name, String address) {
        String key = key(name, address);
        if (key == null) {
            return;
        }
        long now = clock.millis();
        purge(now);
        Entry e = entries.get(key);
        if (e == null) {
            e = new Entry();
            entries.put(key, e);
        }
        e.deniedUntil = Math.max(e.deniedUntil, now + DENY_COOLDOWN_MILLIS);
    }

    /** A successful verification of {@code name} from {@code address}: its request count starts again (a Deny stays). */
    public synchronized void noteSuccess(String name, String address) {
        String key = key(name, address);
        Entry e = key == null ? null : entries.get(key);
        if (e == null) {
            return;
        }
        e.requests.clear();
        if (e.deniedUntil <= clock.millis()) {
            entries.remove(key);
        }
    }

    /** Forgets every refusal of {@code name} from every address ({@code /discord2fa untrust}). */
    public synchronized void clearName(String name) {
        if (name == null) {
            return;
        }
        String prefix = name.toLowerCase(Locale.ROOT) + "|";
        entries.keySet().removeIf(k -> k.startsWith(prefix));
    }

    /** @return number of remembered name/address pairs (tests, diagnostics) */
    public synchronized int size() {
        return entries.size();
    }

    private void purge(long now) {
        Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            if (it.next().expired(now)) {
                it.remove();
            }
        }
    }

    private static String key(String name, String address) {
        if (name == null || name.isEmpty() || address == null || address.isEmpty()) {
            return null;
        }
        return name.toLowerCase(Locale.ROOT) + "|" + address;
    }
}
