package io.github.eylexlive.discord2fa.discord;

import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Session id to sent-DM bookkeeping for {@link DiscordGateway#resolveRequest} and the button pre-check (package B,
 * package-private, no JDA types so it is unit-testable). Thread-safe: every transition is one
 * {@link ConcurrentHashMap#compute} on immutable {@link Entry} values.
 *
 * <p>States of one session id:
 * <ul>
 *   <li><b>in flight</b>: {@link #begin} was called (the send is queued or running), no message yet;</li>
 *   <li><b>tombstone</b>: in flight, and {@link #resolve} arrived first; the final text waits for the send;</li>
 *   <li><b>tracked</b>: the send succeeded; channel and message id are known;</li>
 *   <li>absent: never sent, send failed, or forgotten after an accepted click / resolve / purge.</li>
 * </ul>
 * Each {@link #begin} returns a ticket; completion calls carry it, so a stale completion never touches a newer
 * send for the same session id.
 *
 * @param <C> channel handle (JDA {@code MessageChannel} in production)
 */
final class RequestTracker<C> {

    /** Immutable state of one session id. */
    static final class Entry<C> {
        final long ticket;
        final String recipientId;
        final long createdAt;
        final C channel;
        final long messageId;
        final String tombstone;
        final long tombstoneAt;

        Entry(long ticket, String recipientId, long createdAt, C channel, long messageId, String tombstone,
              long tombstoneAt) {
            this.ticket = ticket;
            this.recipientId = recipientId;
            this.createdAt = createdAt;
            this.channel = channel;
            this.messageId = messageId;
            this.tombstone = tombstone;
            this.tombstoneAt = tombstoneAt;
        }

        boolean isTracked() {
            return channel != null;
        }

        boolean isTombstoned() {
            return tombstone != null;
        }
    }

    /** What {@link #sendSucceeded} decided. */
    enum SendOutcome {
        /** The message is tracked now. */
        TRACKED,
        /** A resolve arrived while in flight: edit the new message to {@link Completion#text} at once. */
        APPLY_TOMBSTONE,
        /** The entry is gone (stop, purge or a newer send): nothing to do. */
        STALE
    }

    /** Result of {@link #sendSucceeded}. */
    static final class Completion {
        final SendOutcome outcome;
        final String text;

        Completion(SendOutcome outcome, String text) {
            this.outcome = outcome;
            this.text = text;
        }
    }

    /** What {@link #resolve} decided. */
    enum ResolveOutcome {
        /** Tracked: edit {@link Resolution#entry} now (it was removed). */
        EDIT_NOW,
        /** In flight: the text was stored as a tombstone. */
        TOMBSTONED,
        /** Nothing tracked or in flight. */
        NONE
    }

    /** Result of {@link #resolve}. */
    static final class Resolution<C> {
        final ResolveOutcome outcome;
        final Entry<C> entry;

        Resolution(ResolveOutcome outcome, Entry<C> entry) {
            this.outcome = outcome;
            this.entry = entry;
        }
    }

    private final ConcurrentHashMap<String, Entry<C>> entries = new ConcurrentHashMap<>();
    private final AtomicLong tickets = new AtomicLong();

    /**
     * Marks a send for {@code sessionId} as in flight (replaces any older entry for the same id).
     *
     * @return the ticket of this send
     */
    long begin(String sessionId, String recipientId, long now) {
        Objects.requireNonNull(sessionId, "sessionId");
        long ticket = tickets.incrementAndGet();
        entries.put(sessionId, new Entry<C>(ticket, recipientId, now, null, 0L, null, 0L));
        return ticket;
    }

    /** @return true if this send was resolved before it was fired (skip it and call {@link #abandon}) */
    boolean isTombstoned(String sessionId, long ticket) {
        Entry<C> e = entries.get(sessionId);
        return e != null && e.ticket == ticket && e.isTombstoned();
    }

    /**
     * The send of {@code ticket} succeeded.
     *
     * @return TRACKED, APPLY_TOMBSTONE (entry removed, edit with the text) or STALE
     */
    Completion sendSucceeded(String sessionId, long ticket, C channel, long messageId) {
        Objects.requireNonNull(channel, "channel");
        AtomicReference<Completion> out = new AtomicReference<>(new Completion(SendOutcome.STALE, null));
        entries.computeIfPresent(sessionId, (id, e) -> {
            if (e.ticket != ticket) {
                return e;
            }
            if (e.isTombstoned()) {
                out.set(new Completion(SendOutcome.APPLY_TOMBSTONE, e.tombstone));
                return null;
            }
            out.set(new Completion(SendOutcome.TRACKED, null));
            return new Entry<C>(ticket, e.recipientId, e.createdAt, channel, messageId, null, 0L);
        });
        return out.get();
    }

    /** The send of {@code ticket} failed or was skipped: forget it (only that send). */
    void abandon(String sessionId, long ticket) {
        entries.computeIfPresent(sessionId, (id, e) -> e.ticket == ticket ? null : e);
    }

    /**
     * {@link DiscordGateway#resolveRequest}: removes a tracked entry (returned for editing) or turns an in-flight
     * entry into a tombstone. A second resolve of an in-flight send keeps the first text.
     */
    Resolution<C> resolve(String sessionId, String finalText, long now) {
        AtomicReference<Resolution<C>> out = new AtomicReference<>(new Resolution<C>(ResolveOutcome.NONE, null));
        entries.computeIfPresent(sessionId, (id, e) -> {
            if (e.isTracked()) {
                out.set(new Resolution<C>(ResolveOutcome.EDIT_NOW, e));
                return null;
            }
            out.set(new Resolution<C>(ResolveOutcome.TOMBSTONED, e));
            if (e.isTombstoned()) {
                return e;
            }
            return new Entry<C>(e.ticket, e.recipientId, e.createdAt, null, 0L, finalText, now);
        });
        return out.get();
    }

    /** @return the current entry, or null */
    Entry<C> get(String sessionId) {
        return sessionId == null ? null : entries.get(sessionId);
    }

    /**
     * Forgets the entry after an accepted click (the click's own edit replaces the buttons), only if it is still
     * {@code expected} (a newer send is kept).
     *
     * @return true if it was removed
     */
    boolean forget(String sessionId, Entry<C> expected) {
        return expected != null && entries.remove(sessionId, expected);
    }

    /**
     * Drops old entries: tombstones older than {@code tombstoneTtl}, everything else older than {@code entryTtl}.
     *
     * @return number removed
     */
    int purge(long now, long entryTtl, long tombstoneTtl) {
        int removed = 0;
        for (Iterator<Map.Entry<String, Entry<C>>> it = entries.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Entry<C>> me = it.next();
            Entry<C> e = me.getValue();
            boolean old = e.isTombstoned() ? now - e.tombstoneAt > tombstoneTtl : now - e.createdAt > entryTtl;
            if (old && entries.remove(me.getKey(), e)) {
                removed++;
            }
        }
        return removed;
    }

    /** @return number of entries (tests, diagnostics) */
    int size() {
        return entries.size();
    }

    /** Forgets everything (stop). */
    void clear() {
        entries.clear();
    }
}
