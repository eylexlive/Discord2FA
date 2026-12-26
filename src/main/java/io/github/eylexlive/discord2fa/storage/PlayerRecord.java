package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.core.Java8;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Everything stored about one player. Immutable; "with" methods return copies. No Bukkit or JDA imports.
 *
 * <p>Keys are UUIDs; {@code lastName} is for display and for resolving offline players in admin commands only
 * (spec section 7). Nothing in a record is clear-text secret: the IP and the backup codes are SHA-256 hashes
 * ({@link io.github.eylexlive.discord2fa.core.Hashing}).
 *
 * @param uuid              player UUID, the storage key (never null)
 * @param lastName          last known player name (never null; may be empty for imported unknowns)
 * @param discordId         linked Discord user id (validated snowflake), or null when not linked
 * @param ipHash            salted hash of the last verified IP, or null
 * @param ipTrustedUntil    epoch millis until which {@code ipHash} skips the challenge; 0 = not trusted
 * @param backupHashes      SHA-256 hashes of unused backup codes (immutable copy, never null)
 * @param failedAttempts    wrong codes counted in the current attempt window (spec 5.3.4), &gt;= 0
 * @param failedWindowStart epoch millis of the first failure in the current window; 0 = none
 * @param discordSrvId      the DiscordSRV link last seen for this player (A5.1.1), or null: a player with a value
 *                          was "seen with a DiscordSRV link" (refused while DiscordSRV is unusable), and a change of
 *                          it is a change of the Discord account behind the login (trusted IP and backup codes go)
 */
public final class PlayerRecord {
    private final UUID uuid;
    private final String lastName;
    private final String discordId;
    private final String ipHash;
    private final long ipTrustedUntil;
    private final List<String> backupHashes;
    private final int failedAttempts;
    private final long failedWindowStart;
    private final String discordSrvId;
    /** A7: small optional facts (see the {@code EXTRA_*} keys); immutable, sorted, never null. */
    private final java.util.SortedMap<String, String> extras;

    /** A7: when the current own link was made (epoch millis, decimal); absent for older links. */
    public static final String EXTRA_LINKED_AT = "linked-at";
    /** A7: random reference of the current own link (the {@code [This isn't me]} button names it); admin links only. */
    public static final String EXTRA_LINK_REF = "link-ref";
    /** A7: the Discord {@code @username} of the current own link as last seen (display only, may be stale). */
    public static final String EXTRA_DISCORD_NAME = "discord-name";
    /** A7.1.4: an administrator linked this player; tell them once at the next join (value: the {@code @username}). */
    public static final String EXTRA_NOTICE = "notice";
    /** A7.4 (F2): consecutive "not linked" answers of DiscordSRV while a DiscordSRV link is stored. */
    public static final String EXTRA_DISCORDSRV_MISSES = "discordsrv-misses";
    /** Longest stored extra value (the SQL column is VARCHAR(255)). */
    public static final int EXTRA_MAX = 255;
    /** The keys that belong to the current own link (dropped when the link changes or goes). */
    private static final List<String> LINK_EXTRAS = Java8.listOf(EXTRA_LINKED_AT, EXTRA_LINK_REF, EXTRA_DISCORD_NAME,
            EXTRA_NOTICE);

    public PlayerRecord(UUID uuid, String lastName, String discordId, String ipHash, long ipTrustedUntil, List<String> backupHashes, int failedAttempts, long failedWindowStart) {
        this(uuid, lastName, discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart, null);
    }

    public PlayerRecord(UUID uuid, String lastName, String discordId, String ipHash, long ipTrustedUntil, List<String> backupHashes, int failedAttempts, long failedWindowStart, String discordSrvId) {
        this(uuid, lastName, discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart,
                discordSrvId, null);
    }

    /**
     * @param extras A7: optional facts by key ({@code EXTRA_*}); null or blank values are dropped, values longer than
     *               {@link #EXTRA_MAX} are cut, keys must be 1..32 characters of {@code [a-z0-9-]} (others dropped)
     */
    public PlayerRecord(UUID uuid, String lastName, String discordId, String ipHash, long ipTrustedUntil, List<String> backupHashes, int failedAttempts, long failedWindowStart, String discordSrvId,
                        java.util.Map<String, String> extras) {
        Objects.requireNonNull(uuid, "uuid");
        if (discordSrvId != null && Java8.isBlank(discordSrvId)) {
            discordSrvId = null;
        }
        lastName = lastName == null ? "" : lastName;
        if (discordId != null && Java8.isBlank(discordId)) {
            discordId = null;
        }
        if (ipHash != null && Java8.isBlank(ipHash)) {
            ipHash = null;
        }
        if (ipHash == null) {
            ipTrustedUntil = 0L;
        }
        ipTrustedUntil = Math.max(0L, ipTrustedUntil);
        backupHashes = backupHashes == null ? Java8.listOf() : Java8.listCopyOf(backupHashes);
        failedAttempts = Math.max(0, failedAttempts);
        failedWindowStart = failedAttempts == 0 ? 0L : Math.max(0L, failedWindowStart);

        this.uuid = uuid;
        this.lastName = lastName;
        this.discordId = discordId;
        this.ipHash = ipHash;
        this.ipTrustedUntil = ipTrustedUntil;
        this.backupHashes = backupHashes;
        this.failedAttempts = failedAttempts;
        this.failedWindowStart = failedWindowStart;
        this.discordSrvId = discordSrvId == null ? null : discordSrvId.trim();
        java.util.TreeMap<String, String> clean = new java.util.TreeMap<>();
        if (extras != null) {
            for (java.util.Map.Entry<String, String> e : extras.entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (validExtraKey(k) && v != null && !Java8.isBlank(v)) {
                    clean.put(k, v.length() > EXTRA_MAX ? v.substring(0, EXTRA_MAX) : v);
                }
            }
        }
        this.extras = java.util.Collections.unmodifiableSortedMap(clean);
    }

    /** @return true for a storable extra key: 1..32 characters of {@code [a-z0-9-]} */
    public static boolean validExtraKey(String k) {
        if (k == null || k.isEmpty() || k.length() > 32) {
            return false;
        }
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-')) {
                return false;
            }
        }
        return true;
    }

    public UUID uuid() {
        return uuid;
    }

    public String lastName() {
        return lastName;
    }

    public String discordId() {
        return discordId;
    }

    public String ipHash() {
        return ipHash;
    }

    public long ipTrustedUntil() {
        return ipTrustedUntil;
    }

    public List<String> backupHashes() {
        return backupHashes;
    }

    public int failedAttempts() {
        return failedAttempts;
    }

    public long failedWindowStart() {
        return failedWindowStart;
    }

    /** @return the DiscordSRV link last seen for this player (A5.1.1), or null */
    public String discordSrvId() {
        return discordSrvId;
    }

    /** @return A7: the optional facts (immutable, sorted by key) */
    public java.util.SortedMap<String, String> extras() {
        return extras;
    }

    /** @return the extra value of {@code key}, or null */
    public String extra(String key) {
        return extras.get(key);
    }

    /** @return when the current own link was made, or 0 when unknown (links made before A7) */
    public long linkedAt() {
        return parseLong(extras.get(EXTRA_LINKED_AT));
    }

    /** @return the reference of the current own link, or null */
    public String linkRef() {
        return extras.get(EXTRA_LINK_REF);
    }

    /** @return the Discord {@code @username} of the current own link as last seen, or null */
    public String discordName() {
        return extras.get(EXTRA_DISCORD_NAME);
    }

    /** @return the pending "an administrator linked you" notice (the {@code @username}), or null */
    public String pendingNotice() {
        return extras.get(EXTRA_NOTICE);
    }

    /** @return A7.4: consecutive "not linked" answers of DiscordSRV while a DiscordSRV link is stored */
    public int discordSrvMisses() {
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, parseLong(extras.get(EXTRA_DISCORDSRV_MISSES))));
    }

    private static long parseLong(String v) {
        if (v == null) {
            return 0L;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    /**
     * @param key   extra key
     * @param value new value, null removes it
     * @return copy with the extra set (this when nothing changes)
     */
    public PlayerRecord withExtra(String key, String value) {
        if (Objects.equals(extras.get(key), value == null || Java8.isBlank(value) ? null : value)) {
            return this;
        }
        java.util.TreeMap<String, String> next = new java.util.TreeMap<>(extras);
        if (value == null || Java8.isBlank(value)) {
            next.remove(key);
        } else {
            next.put(key, value);
        }
        return copy(discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart, discordSrvId,
                next);
    }

    /**
     * A7: the facts of a new own link (call after {@link #withDiscordId}).
     *
     * @param atMillis when it was made
     * @param ref      its reference ({@code [This isn't me]}), or null
     * @param name     the Discord {@code @username}, or null
     * @param notice   the one-time player notice (the {@code @username}), or null for none
     * @return the copy
     */
    public PlayerRecord withLinkFacts(long atMillis, String ref, String name, String notice) {
        java.util.TreeMap<String, String> next = new java.util.TreeMap<>(extras);
        next.keySet().removeAll(LINK_EXTRAS);
        if (atMillis > 0) {
            next.put(EXTRA_LINKED_AT, Long.toString(atMillis));
        }
        if (ref != null) {
            next.put(EXTRA_LINK_REF, ref);
        }
        if (name != null) {
            next.put(EXTRA_DISCORD_NAME, name);
        }
        if (notice != null) {
            next.put(EXTRA_NOTICE, notice);
        }
        return copy(discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart, discordSrvId,
                next);
    }

    /** One place that copies every field (A7: so a new field is never dropped by a "with" method). */
    private PlayerRecord copy(String discordId, String ipHash, long ipTrustedUntil, List<String> backupHashes,
                              int failedAttempts, long failedWindowStart, String discordSrvId,
                              java.util.Map<String, String> extras) {
        return new PlayerRecord(uuid, lastName, discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts,
                failedWindowStart, discordSrvId, extras);
    }

    private java.util.Map<String, String> withoutLinkExtras() {
        java.util.TreeMap<String, String> next = new java.util.TreeMap<>(extras);
        next.keySet().removeAll(LINK_EXTRAS);
        return next;
    }

    private java.util.Map<String, String> withoutMisses() {
        java.util.TreeMap<String, String> next = new java.util.TreeMap<>(extras);
        next.remove(EXTRA_DISCORDSRV_MISSES);
        return next;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PlayerRecord)) {
            return false;
        }
        PlayerRecord that = (PlayerRecord) o;
        return Objects.equals(uuid, that.uuid)
                && Objects.equals(lastName, that.lastName)
                && Objects.equals(discordId, that.discordId)
                && Objects.equals(ipHash, that.ipHash)
                && ipTrustedUntil == that.ipTrustedUntil
                && Objects.equals(backupHashes, that.backupHashes)
                && failedAttempts == that.failedAttempts
                && failedWindowStart == that.failedWindowStart
                && Objects.equals(discordSrvId, that.discordSrvId)
                && extras.equals(that.extras);
    }

    @Override
    public int hashCode() {
        return Objects.hash(uuid, lastName, discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart, discordSrvId, extras);
    }

    /**
     * @param uuid player UUID
     * @param name player name
     * @return a record with nothing linked or stored
     */
    public static PlayerRecord empty(UUID uuid, String name) {
        return new PlayerRecord(uuid, name, null, null, 0L, Java8.listOf(), 0, 0L);
    }

    /**
     * @param uuid      player UUID
     * @param name      player name
     * @param discordId Discord id
     * @return a fresh linked record
     */
    public static PlayerRecord linked(UUID uuid, String name, String discordId) {
        return new PlayerRecord(uuid, name, discordId, null, 0L, Java8.listOf(), 0, 0L);
    }

    /** @return true if a Discord id is stored */
    public boolean isLinked() {
        return discordId != null;
    }

    /**
     * @return true if the record holds anything worth persisting (a link, a trusted IP, backup codes or
     * failures, or a DiscordSRV link seen before). Storage may delete records for which this is false.
     */
    public boolean hasData() {
        return discordId != null || ipHash != null || !backupHashes.isEmpty() || failedAttempts > 0
                || discordSrvId != null;
    }

    /**
     * Trusted-IP check (spec 5.2), constant-time on the hash.
     *
     * @param currentIpHash salted hash of the current login IP
     * @param nowMillis     current time
     * @return true if the hash matches and has not expired
     */
    public boolean isIpTrusted(String currentIpHash, long nowMillis) {
        return ipHash != null && nowMillis < ipTrustedUntil
                && io.github.eylexlive.discord2fa.core.Hashing.hashEquals(ipHash, currentIpHash);
    }

    /** @return copy with a new display name */
    public PlayerRecord withLastName(String name) {
        return new PlayerRecord(uuid, name, discordId, ipHash, ipTrustedUntil, backupHashes, failedAttempts, failedWindowStart,
                discordSrvId, extras);
    }

    /**
     * Links to a Discord id. Changing the id drops the trusted IP (the new account never approved it). Replacing
     * one Discord id by ANOTHER also drops the backup codes: codes generated while the old account was linked
     * (possibly by an attacker who controlled it) must not bypass the new owner's check; the no-backup-codes
     * notice then tells the player to regenerate. A first link (no previous id) keeps existing codes, unless a
     * different DiscordSRV link was the account behind the login until now (A5.1.1: a change of the Discord account
     * behind the login clears the trusted IP and the backup codes). Failure counters are kept.
     *
     * @param id validated Discord id, not null
     * @return copy linked to {@code id}
     */
    public PlayerRecord withDiscordId(String id) {
        Objects.requireNonNull(id, "id");
        boolean same = id.equals(discordId);
        String before = discordId != null ? discordId : discordSrvId;
        boolean replaced = before != null && !id.equals(before);
        // A7: the facts of the old link (time, reference, name, notice) never carry over to another account
        return copy(id, same ? ipHash : null, same ? ipTrustedUntil : 0L,
                replaced ? Java8.listOf() : backupHashes, failedAttempts, failedWindowStart, discordSrvId,
                same ? extras : withoutLinkExtras());
    }

    /** @return copy with link, trusted IP and backup codes removed (failure counters and the DiscordSRV fact kept) */
    public PlayerRecord unlinked() {
        return copy(null, null, 0L, Java8.listOf(), failedAttempts, failedWindowStart, discordSrvId,
                withoutLinkExtras());
    }

    /**
     * Records the DiscordSRV link seen at a login of a player without an own link (A5.1.1). A change of that
     * account (another id, or the link removed) is a change of the Discord account behind the login: the trusted
     * IP and the backup codes are dropped, as {@link #withDiscordId} does for own links. The first sighting (no id
     * stored yet, e.g. right after the update to this version) keeps both, so an update does not wipe codes that
     * were made under the same DiscordSRV link.
     *
     * @param id the DiscordSRV link now, or null for "not linked in DiscordSRV"
     * @return the updated copy (this when nothing changes)
     */
    public PlayerRecord withDiscordSrvId(String id) {
        String next = id == null || Java8.isBlank(id) ? null : id.trim();
        if (Objects.equals(next, discordSrvId)) {
            return this;
        }
        boolean changed = discordSrvId != null;
        return copy(discordId, changed ? null : ipHash, changed ? 0L : ipTrustedUntil,
                changed ? Java8.listOf() : backupHashes, failedAttempts, failedWindowStart, next, withoutMisses());
    }

    /**
     * @param hash         salted IP hash
     * @param untilMillis  expiry, epoch millis
     * @return copy trusting {@code hash} until {@code untilMillis}
     */
    public PlayerRecord withTrustedIp(String hash, long untilMillis) {
        return copy(discordId, hash, untilMillis, backupHashes, failedAttempts, failedWindowStart, discordSrvId, extras);
    }

    /** @return copy without trusted IP (spec 5.3.5: deny invalidates it) */
    public PlayerRecord withoutTrustedIp() {
        return copy(discordId, null, 0L, backupHashes, failedAttempts, failedWindowStart, discordSrvId, extras);
    }

    /** @param hashes new backup hashes (replace older ones, spec 5.6) */
    public PlayerRecord withBackupHashes(List<String> hashes) {
        return copy(discordId, ipHash, ipTrustedUntil, hashes, failedAttempts, failedWindowStart, discordSrvId, extras);
    }

    /**
     * @param hash hash to remove (exact match)
     * @return copy without that hash (same content if absent)
     */
    public PlayerRecord withoutBackupHash(String hash) {
        List<String> copy = new ArrayList<>(backupHashes);
        copy.remove(hash);
        return withBackupHashes(copy);
    }

    /**
     * Wrong codes still counted at {@code nowMillis} (spec 5.3.4).
     *
     * @param nowMillis    current time
     * @param windowMillis {@code attempt-window-minutes} in millis
     * @return failures in the window, 0 if the window is over
     */
    public int attemptsInWindow(long nowMillis, long windowMillis) {
        if (failedAttempts == 0 || nowMillis >= failedWindowStart + windowMillis) {
            return 0;
        }
        return failedAttempts;
    }

    /**
     * Counts one wrong code: starts a new window if the old one is over.
     *
     * @param nowMillis    current time
     * @param windowMillis window length
     * @return updated copy
     */
    public PlayerRecord withFailedAttempt(long nowMillis, long windowMillis) {
        int current = attemptsInWindow(nowMillis, windowMillis);
        long start = current == 0 ? nowMillis : failedWindowStart;
        return copy(discordId, ipHash, ipTrustedUntil, backupHashes, current + 1, start, discordSrvId, extras);
    }

    /** @return copy with failure counter cleared (after a successful verification) */
    public PlayerRecord withAttemptsReset() {
        return copy(discordId, ipHash, ipTrustedUntil, backupHashes, 0, 0L, discordSrvId, extras);
    }

    @Override
    public String toString() {
        return "PlayerRecord{" + uuid + ", " + lastName + ", linked=" + isLinked()
                + ", trustedIp=" + (ipHash != null) + ", backupCodes=" + backupHashes.size()
                + ", failedAttempts=" + failedAttempts + ", discordSrv=" + (discordSrvId != null)
                + ", extras=" + extras.keySet() + '}';
    }
}
