package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.storage.PlayerRecord;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Short-lived, thread-safe cache of the {@link PlayerRecord} of players who are connecting or online
 * (spec 5.3 step 0: "no free window at join"). No Bukkit or JDA imports.
 *
 * <h2>Lifecycle of an entry</h2>
 * <ol>
 *   <li>{@code AsyncPlayerPreLoginEvent} (async thread, blocking allowed): {@code AuthService.preLogin} waits for
 *       the startup barrier, loads the record from storage and asks the {@link ExternalLinkSource} (DiscordSRV) if
 *       enabled, all within one bounded wait, and calls {@link #put}. On failure or timeout it applies
 *       {@code on-storage-failure}: DENY disallows the login (no entry); ALLOW calls {@link #putFailedOpen}.</li>
 *   <li>{@code PlayerJoinEvent} / AuthMe {@code LoginEvent} (server thread): read synchronously with
 *       {@link #get}; no storage call, no waiting. The caller remembers {@link Entry#token()} of the entry it read
 *       for this connection.</li>
 *   <li>While online: whoever writes the player's record to storage (only {@code AuthService}) also calls
 *       {@link #updateRecord} with the stored result, so the cache mirrors storage. The token is preserved.</li>
 *   <li>{@code PlayerQuitEvent}: {@link #remove(UUID, long)} with the token remembered at join, so the quit of an
 *       old connection never deletes the entry a newer connection of the same UUID created in its pre-login
 *       (duplicate login: pre-login(new) can run before quit(old)). Entries whose join never happened (login
 *       denied by another plugin after pre-login) are dropped by {@link #purgeOlderThan}.</li>
 * </ol>
 *
 * <h2>Absent entry = fail closed</h2>
 * A missing entry at join is NEVER read as "unlinked": it means pre-login did not run for this connection, its
 * entry was purged, or it was removed. Callers hold the player and kick with {@code v4-messages.login.storage-unavailable}
 * (only {@code discord2fa.bypass} skips this, because bypass needs no data). Only an entry with
 * {@link Entry#failedOpen()} (explicit {@code on-storage-failure: ALLOW}) is treated as "not linked".
 */
public final class RecordCache {

    /** Where the effective Discord id came from. */
    public enum LinkSource {
        /** No link anywhere. */
        NONE,
        /** Own storage ({@link PlayerRecord#discordId()}). */
        STORAGE,
        /** DiscordSRV account link ({@code discordsrv-links: true}, no own link). */
        EXTERNAL
    }

    /**
     * Cached state of one player.
     *
     * @param uuid              player UUID
     * @param record            stored record, or null if storage has none (always null when failed open)
     * @param externalDiscordId Discord id from the external source (DiscordSRV), or null
     * @param loadedAtMillis    when the entry was created by {@link #put} / {@link #putFailedOpen} (epoch millis)
     * @param token             connection token, unique per {@link #put} / {@link #putFailedOpen} call of this
     *                          cache and kept by {@link #updateRecord}; pass it to {@link #remove(UUID, long)}
     * @param failedOpen        true if pre-login could not load the data and {@code on-storage-failure: ALLOW}
     *                          let the player in; such a player is treated as not linked (see class doc)
     * @param address           normalised clear-text address seen at pre-login (spec A3.1, hardening; memory only,
     *                          never logged and not part of {@link #toString()}); null when unknown
     */
    public static final class Entry {
        private final UUID uuid;
        private final PlayerRecord record;
        private final String externalDiscordId;
        private final long loadedAtMillis;
        private final long token;
        private final boolean failedOpen;
        private final String address;
        /** A7.3 / A7.4 (F1): the external (DiscordSRV) link of this connection could not be checked. */
        private final boolean externalUnchecked;

        /** Entry without a pre-login address. */
        public Entry(UUID uuid, PlayerRecord record, String externalDiscordId, long loadedAtMillis, long token, boolean failedOpen) {
            this(uuid, record, externalDiscordId, loadedAtMillis, token, failedOpen, null);
        }

        public Entry(UUID uuid, PlayerRecord record, String externalDiscordId, long loadedAtMillis, long token, boolean failedOpen,
                     String address) {
            this(uuid, record, externalDiscordId, loadedAtMillis, token, failedOpen, address, false);
        }

        /**
         * @param externalUnchecked A7.4 (F1): the DiscordSRV lookup of this connection failed (or never ran because the
         *                          data could not be loaded), so whether a DiscordSRV link exists is unknown
         */
        public Entry(UUID uuid, PlayerRecord record, String externalDiscordId, long loadedAtMillis, long token, boolean failedOpen,
                     String address, boolean externalUnchecked) {
            Objects.requireNonNull(uuid, "uuid");
            if (failedOpen) {
                record = null;
                externalDiscordId = null;
            }

            this.uuid = uuid;
            this.record = record;
            this.externalDiscordId = externalDiscordId;
            this.loadedAtMillis = loadedAtMillis;
            this.token = token;
            this.failedOpen = failedOpen;
            this.address = address;
            this.externalUnchecked = externalUnchecked || failedOpen;
        }

        /** @return A7.4 (F1): true if the DiscordSRV link of this connection could not be checked */
        public boolean externalUnchecked() {
            return externalUnchecked;
        }

        /** @return the normalised address seen at pre-login, or null */
        public String address() {
            return address;
        }

        public UUID uuid() {
            return uuid;
        }

        public PlayerRecord record() {
            return record;
        }

        public String externalDiscordId() {
            return externalDiscordId;
        }

        public long loadedAtMillis() {
            return loadedAtMillis;
        }

        public long token() {
            return token;
        }

        public boolean failedOpen() {
            return failedOpen;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Entry)) {
                return false;
            }
            Entry that = (Entry) o;
            return Objects.equals(uuid, that.uuid)
                    && Objects.equals(record, that.record)
                    && Objects.equals(externalDiscordId, that.externalDiscordId)
                    && loadedAtMillis == that.loadedAtMillis
                    && token == that.token
                    && failedOpen == that.failedOpen
                    && Objects.equals(address, that.address)
                    && externalUnchecked == that.externalUnchecked;
        }

        @Override
        public int hashCode() {
            return Objects.hash(uuid, record, externalDiscordId, loadedAtMillis, token, failedOpen, address);
        }

        @Override
        public String toString() {
            return "Entry[uuid=" + uuid + ", record=" + record + ", externalDiscordId=" + externalDiscordId + ", loadedAtMillis=" + loadedAtMillis + ", token=" + token + ", failedOpen=" + failedOpen + "]";
        }

        /** @return the stored record if present */
        public Optional<PlayerRecord> storedRecord() {
            return Optional.ofNullable(record);
        }

        /** @return own link first, else the external link, else null */
        public String effectiveDiscordId() {
            if (record != null && record.isLinked()) {
                return record.discordId();
            }
            return externalDiscordId;
        }

        /** @return where {@link #effectiveDiscordId()} comes from */
        public LinkSource linkSource() {
            if (record != null && record.isLinked()) {
                return LinkSource.STORAGE;
            }
            return externalDiscordId != null ? LinkSource.EXTERNAL : LinkSource.NONE;
        }

        /** @return true if the player is linked by either source */
        public boolean isLinked() {
            return effectiveDiscordId() != null;
        }

    }

    private final ConcurrentMap<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final AtomicLong tokens = new AtomicLong();
    private final Clock clock;

    /** @param clock time source */
    public RecordCache(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Uses the system UTC clock. */
    public RecordCache() {
        this(Clock.systemUTC());
    }

    /**
     * Stores the pre-login result, replacing any older entry.
     *
     * @param uuid              player UUID
     * @param record            stored record or null
     * @param externalDiscordId external link or null
     * @return the new entry
     */
    public Entry put(UUID uuid, PlayerRecord record, String externalDiscordId) {
        return put(uuid, record, externalDiscordId, null);
    }

    /**
     * As {@link #put(UUID, PlayerRecord, String)}, remembering the address seen at pre-login (spec A3.1).
     *
     * @param address normalised address of the connection that ran the pre-login, or null
     * @return the new entry
     */
    public Entry put(UUID uuid, PlayerRecord record, String externalDiscordId, String address) {
        Entry e = new Entry(uuid, record, externalDiscordId, clock.millis(), tokens.incrementAndGet(), false, address);
        entries.put(uuid, e);
        return e;
    }

    /**
     * A7.4 (F1): as {@link #put(UUID, PlayerRecord, String, String)} without an external link, marking that the
     * external (DiscordSRV) link of this connection could not be checked.
     *
     * @return the new entry
     */
    public Entry putExternalUnchecked(UUID uuid, PlayerRecord record, String address) {
        Entry e = new Entry(uuid, record, null, clock.millis(), tokens.incrementAndGet(), false, address, true);
        entries.put(uuid, e);
        return e;
    }

    /**
     * Stores the explicit "failed open" marker ({@code on-storage-failure: ALLOW} after a storage, barrier or
     * external-source failure), replacing any older entry. Absence is never used to mean ALLOW.
     *
     * @param uuid player UUID
     * @return the new entry ({@link Entry#failedOpen()} true, no record, no external id)
     */
    public Entry putFailedOpen(UUID uuid) {
        return putFailedOpen(uuid, null);
    }

    /**
     * As {@link #putFailedOpen(UUID)}, remembering the pre-login address.
     *
     * @param address normalised address or null
     * @return the new entry
     */
    public Entry putFailedOpen(UUID uuid, String address) {
        Entry e = new Entry(uuid, null, null, clock.millis(), tokens.incrementAndGet(), true, address);
        entries.put(uuid, e);
        return e;
    }

    /**
     * Replaces the stored record of an existing entry (keeps the external id, load time and token). The record
     * is now known, so a failed-open entry stops being failed open. If no entry exists (player not connected)
     * nothing is cached.
     *
     * @param uuid   player UUID
     * @param record the record now in storage, or null if deleted
     * @return the updated entry, empty if the player had no entry
     */
    public Optional<Entry> updateRecord(UUID uuid, PlayerRecord record) {
        return Optional.ofNullable(entries.computeIfPresent(uuid,
                (k, old) -> new Entry(k, record, old.externalDiscordId(), old.loadedAtMillis(), old.token(), false,
                        old.address(), old.externalUnchecked())));
    }

    /**
     * @param uuid player UUID
     * @return the entry, empty if not loaded
     */
    public Optional<Entry> get(UUID uuid) {
        return uuid == null ? Optional.empty() : Optional.ofNullable(entries.get(uuid));
    }

    /**
     * @param uuid player UUID
     * @return the stored record, empty if not loaded or none stored
     */
    public Optional<PlayerRecord> record(UUID uuid) {
        return get(uuid).map(Entry::record);
    }

    /**
     * @param uuid player UUID
     * @return true if pre-login populated an entry
     */
    public boolean isLoaded(UUID uuid) {
        return uuid != null && entries.containsKey(uuid);
    }

    /**
     * Unconditional removal. Only for paths without a connection identity where the player is certainly gone;
     * {@code PlayerQuitEvent} must use {@link #remove(UUID, long)}.
     *
     * @param uuid player UUID
     * @return the removed entry
     */
    public Optional<Entry> remove(UUID uuid) {
        return uuid == null ? Optional.empty() : Optional.ofNullable(entries.remove(uuid));
    }

    /**
     * Removes the player's entry only if it still carries {@code token} (the token read at join for the quitting
     * connection). An entry created by a newer connection's pre-login is left alone.
     *
     * @param uuid  player UUID
     * @param token {@link Entry#token()} remembered for the connection
     * @return true if an entry was removed
     */
    public boolean remove(UUID uuid, long token) {
        if (uuid == null) {
            return false;
        }
        boolean[] removed = {false};
        entries.computeIfPresent(uuid, (k, cur) -> {
            if (cur.token() == token) {
                removed[0] = true;
                return null;
            }
            return cur;
        });
        return removed[0];
    }

    /**
     * Drops entries older than {@code age} whose UUID is not in {@code keep} (online players). Run it on the
     * server thread (the predicate usually asks Bukkit; the purge is O(cache size) and cheap). Suggested: every
     * 60 s with an age of 10 minutes; a connection whose pre-login is older than {@code age} and that has not
     * joined yet (very long configuration / resource-pack phase) loses its entry and then fails closed at join.
     *
     * @param age  maximum age
     * @param keep predicate: true for UUIDs that must be kept (e.g. {@code uuid -> server.getPlayer(uuid) != null})
     * @return number of removed entries
     */
    public int purgeOlderThan(Duration age, java.util.function.Predicate<UUID> keep) {
        long cutoff = clock.millis() - age.toMillis();
        int[] removed = {0};
        entries.forEach((uuid, e) -> {
            if (e.loadedAtMillis() <= cutoff && !keep.test(uuid) && entries.remove(uuid, e)) {
                removed[0]++;
            }
        });
        return removed[0];
    }

    /** @return number of entries */
    public int size() {
        return entries.size();
    }

    /** Removes everything (disable). */
    public void clear() {
        entries.clear();
    }
}
