package io.github.eylexlive.discord2fa.core;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Pending self-link codes (spec 5.5). No Bukkit or JDA imports. Thread-safe.
 *
 * <p>Flow: the player runs {@code /discord2fa link} (server thread) → {@link #create(UUID, String)} returns a
 * 6-character code ({@link CodeGenerator#LINK_ALPHABET}, look-alike-free since the 22 Nov follow-up) valid for the configured TTL (default 5 minutes). The player runs {@code /link code:<code>} in
 * Discord → the gateway listener (JDA thread) calls {@link #consume(String, String)}; a code is single-use.
 *
 * <p>One code per player: creating a new code invalidates the previous one. Each Discord user may fail
 * {@link #MAX_FAILURES_PER_WINDOW} times per TTL window (sliding: each failure ages out after one TTL); further
 * attempts return {@link Status#RATE_LIMITED} without looking the code up. A successful consume does NOT reset the
 * counter (otherwise alternating wrong guesses with a self-created code would bypass the limit).
 *
 * <p>Guessing (follow-up 22 Nov, alphabet of 22 characters): a self-link code has {@code 22^6 = 1.13e8} values
 * (26.76 bits), an administrator's code {@code 22^8 = 5.49e10} (35.68 bits). With the default 5-minute window one
 * Discord account gets at most 1,440 wrong guesses a day, i.e. a chance of {@code 1440 / 1.13e8 = 1.3e-5} per day per
 * pending self-link code (which itself lives 5 minutes) and {@code 1440 / 5.49e10 = 2.6e-8} per day per pending
 * administrator's code. Worst case (window 1 minute, administrator's code living 168 h): 7,200 guesses a day,
 * {@code 7 * 7200 / 5.49e10 = 9.2e-7} over the code's whole life. A null Discord
 * user id is counted under one shared anonymous key, never exempt. There is deliberately no global cap: it would
 * let a few accounts block linking for everybody.
 */
public final class LinkRequests {

    /** Wrong codes a single Discord user may submit per TTL window. */
    public static final int MAX_FAILURES_PER_WINDOW = 5;
    /** A5.2.1: length of an administrator's link code (it lives hours, not minutes, so it is longer). */
    public static final int ADMIN_CODE_LENGTH = 8;

    /** Rate-limit key for calls without a Discord user id. */
    private static final String ANONYMOUS = "";

    /**
     * A pending link code.
     *
     * @param code            the code (upper case)
     * @param playerId        player who requested it
     * @param playerName      player name at request time (display only)
     * @param expiresAtMillis expiry, epoch millis
     * @param admin           A5.2.1: issued by an administrator ({@code addToVerifyList <player>} without an id):
     *                        valid while self-service is off, survives the player's quit, own lifetime
     */
    public static final class Request {
        private final String code;
        private final UUID playerId;
        private final String playerName;
        private final long expiresAtMillis;
        private final boolean admin;
        private final String codeHash;

        public Request(String code, UUID playerId, String playerName, long expiresAtMillis) {
            this(code, playerId, playerName, expiresAtMillis, false);
        }

        public Request(String code, UUID playerId, String playerName, long expiresAtMillis, boolean admin) {
            this(code, playerId, playerName, expiresAtMillis, admin,
                    admin && code != null ? hashAdminCode(code) : null);
        }

        /**
         * @param code     the code, or null for an administrator's code restored from storage (only its hash is known)
         * @param codeHash A7.2: {@link #hashAdminCode} of the code (administrators' codes), else null
         */
        public Request(String code, UUID playerId, String playerName, long expiresAtMillis, boolean admin,
                       String codeHash) {
            this.code = code;
            this.playerId = playerId;
            this.playerName = playerName;
            this.expiresAtMillis = expiresAtMillis;
            this.admin = admin;
            this.codeHash = codeHash;
        }

        /** @return A7.2: the hash of an administrator's code (the key it is stored and found under), else null */
        public String codeHash() {
            return codeHash;
        }

        /** @return true for an administrator's link code (A5.2.1) */
        public boolean admin() {
            return admin;
        }

        public String code() {
            return code;
        }

        public UUID playerId() {
            return playerId;
        }

        public String playerName() {
            return playerName;
        }

        public long expiresAtMillis() {
            return expiresAtMillis;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Request)) {
                return false;
            }
            Request that = (Request) o;
            return Objects.equals(code, that.code)
                    && Objects.equals(codeHash, that.codeHash)
                    && Objects.equals(playerId, that.playerId)
                    && Objects.equals(playerName, that.playerName)
                    && expiresAtMillis == that.expiresAtMillis
                    && admin == that.admin;
        }

        @Override
        public int hashCode() {
            return Objects.hash(code, codeHash, playerId, playerName, expiresAtMillis, admin);
        }

        @Override
        public String toString() {
            // never the code itself (it would be a working link code in a log)
            return "Request[playerId=" + playerId + ", playerName=" + playerName + ", expiresAtMillis="
                    + expiresAtMillis + ", admin=" + admin + "]";
        }
    }

    /** Status of {@link #consume}. */
    public enum Status {
        /** Code valid; it is now consumed; {@link Result#request()} is set. */
        OK,
        /** Unknown, already used, or expired code. */
        INVALID,
        /** The Discord user failed too often; try later. */
        RATE_LIMITED
    }

    /**
     * Result of {@link #consume}.
     *
     * @param status  status
     * @param request the consumed request, only when {@code status == OK}
     */
    public static final class Result {
        private final Status status;
        private final Request request;

        public Result(Status status, Request request) {
            this.status = status;
            this.request = request;
        }

        public Status status() {
            return status;
        }

        public Request request() {
            return request;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Result)) {
                return false;
            }
            Result that = (Result) o;
            return Objects.equals(status, that.status)
                    && Objects.equals(request, that.request);
        }

        @Override
        public int hashCode() {
            return Objects.hash(status, request);
        }

        @Override
        public String toString() {
            return "Result[status=" + status + ", request=" + request + "]";
        }
    }

    private final CodeGenerator generator;
    private final Clock clock;
    private final Duration ttl;
    private final ConcurrentMap<String, Request> byCode = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, String> codeByPlayer = new ConcurrentHashMap<>();
    /**
     * A5.2.1 / A7.2: administrators' codes by the HASH of the code (they survive a restart through {@link Store},
     * which never sees the code itself), and the hash of each player's one administrator code.
     */
    private final ConcurrentMap<String, Request> adminByHash = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, String> adminCodeByPlayer = new ConcurrentHashMap<>();
    private volatile Store store;

    /**
     * A7.2: where administrators' codes are persisted (hash, target, expiry). Integration passes the storage; calls
     * are made after the in-memory change, never block, and their failures are the store's business (a code that
     * could not be stored still works until a restart).
     */
    public interface Store {
        /** @param request a new (or restored) administrator's code; {@link Request#codeHash()} is set */
        void saved(Request request);

        /** @param playerId the player whose administrator's code is gone (used, cancelled, replaced, expired) */
        void removed(UUID playerId);
    }

    /** @param store the persistence of administrators' codes (null = memory only) */
    public void setStore(Store store) {
        this.store = store;
    }

    /**
     * A7.2: the hash under which an administrator's code is stored and looked up: SHA-256 of a fixed prefix and the
     * normalised code (unsalted on purpose: 35.7 bits are guessable from a hash by anyone who can read the database,
     * salt or not; the hash only keeps the working code out of plain sight in data.yml / MySQL dumps).
     *
     * @param code the code in any form ({@link CodeGenerator#normalize})
     * @return lower-case hex
     */
    public static String hashAdminCode(String code) {
        return Hashing.sha256Hex("d2fa-admin-link:" + CodeGenerator.normalize(code));
    }

    /**
     * A7.2: puts administrators' codes loaded from storage back (startup). Expired ones are dropped (and removed from
     * the store); a player who already has a newer code in memory keeps it.
     *
     * @param stored hash, target, expiry, name
     * @return number of codes restored
     */
    public int restoreAdmin(java.util.Collection<io.github.eylexlive.discord2fa.storage.StoredLinkCode> stored) {
        if (stored == null) {
            return 0;
        }
        long now = clock.millis();
        int n = 0;
        java.util.List<UUID> expired = new java.util.ArrayList<>();
        synchronized (lock) {
            for (io.github.eylexlive.discord2fa.storage.StoredLinkCode c : stored) {
                if (c == null) {
                    continue;
                }
                if (now >= c.expiresAtMillis()) {
                    expired.add(c.playerId());
                    continue;
                }
                if (adminCodeByPlayer.containsKey(c.playerId()) || adminByHash.containsKey(c.codeHash())) {
                    continue;
                }
                Request r = new Request(null, c.playerId(), c.playerName(), c.expiresAtMillis(), true, c.codeHash());
                adminByHash.put(c.codeHash(), r);
                adminCodeByPlayer.put(c.playerId(), c.codeHash());
                n++;
            }
        }
        for (UUID id : expired) {
            removedFromStore(id);
        }
        return n;
    }

    private void savedToStore(Request r) {
        Store s = store;
        if (s != null && r != null && r.admin()) {
            try {
                s.saved(r);
            } catch (RuntimeException ignored) {
                // the code still works in memory
            }
        }
    }

    private void removedFromStore(UUID playerId) {
        Store s = store;
        if (s != null && playerId != null) {
            try {
                s.removed(playerId);
            } catch (RuntimeException ignored) {
                // a stale stored code expires by itself and is dropped at the next start
            }
        }
    }
    private final ConcurrentMap<String, Deque<Long>> failures = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    /**
     * @param generator code source
     * @param clock     time source (tests pass a mutable clock)
     * @param ttl       how long a code stays valid (config {@code link-code-expiry-minutes})
     */
    public LinkRequests(CodeGenerator generator, Clock clock, Duration ttl) {
        this.generator = Objects.requireNonNull(generator, "generator");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
    }

    /** @return configured TTL */
    public Duration ttl() {
        return ttl;
    }

    /**
     * Creates a new code for the player, replacing any previous one.
     *
     * @param playerId   player UUID
     * @param playerName player name (display only)
     * @return the new request (its {@code code} is what the player must type in Discord)
     */
    public Request create(UUID playerId, String playerName) {
        Objects.requireNonNull(playerId, "playerId");
        synchronized (lock) {
            purgeExpired();
            cancel(playerId);
            String code;
            do {
                code = generator.linkCode();
            } while (byCode.containsKey(code));
            Request request = new Request(code, playerId, playerName, clock.millis() + ttl.toMillis());
            byCode.put(code, request);
            codeByPlayer.put(playerId, code);
            return request;
        }
    }

    /**
     * Consumes a code typed in Discord.
     *
     * @param code          code as typed (normalised: trimmed, upper-cased, spaces/dashes removed)
     * @param discordUserId id of the Discord user running {@code /link} (for rate limiting; null counts under a
     *                      shared anonymous key)
     * @return the result
     */
    public Result consume(String code, String discordUserId) {
        String normalized = CodeGenerator.normalize(code);
        long now = clock.millis();
        String user = discordUserId == null ? ANONYMOUS : discordUserId;
        synchronized (lock) {
            if (recentFailures(user, now) >= MAX_FAILURES_PER_WINDOW) {
                return new Result(Status.RATE_LIMITED, null);
            }
            Request request = byCode.get(normalized);
            if (request == null && normalized.length() == ADMIN_CODE_LENGTH) {
                request = adminByHash.get(hashAdminCode(normalized)); // A7.2: administrators' codes by hash
            }
            if (request == null || now >= request.expiresAtMillis()) {
                if (request != null) {
                    forget(request);
                }
                failures.computeIfAbsent(user, k -> new ArrayDeque<>()).addLast(now);
                return new Result(Status.INVALID, null);
            }
            forget(request);
            return new Result(Status.OK, request);
        }
    }

    /** Under {@link #lock}: drops a request from every map (an administrator's code also from the store). */
    private void forget(Request request) {
        if (request.admin()) {
            adminByHash.remove(request.codeHash(), request);
            if (adminCodeByPlayer.remove(request.playerId(), request.codeHash())) {
                removedFromStore(request.playerId());
            }
            return;
        }
        byCode.remove(request.code(), request);
        codeByPlayer.remove(request.playerId(), request.code());
    }

    /**
     * A5.2.1: an administrator's link code for a player (who may never have joined), replacing that player's previous
     * administrator code (not the player's own code). Single use like every code; valid for {@code ttl}, also while
     * self-service is off; kept when the player quits. Longer than a self-link code
     * ({@value #ADMIN_CODE_LENGTH} characters from {@link CodeGenerator#LINK_ALPHABET}), because it lives much longer.
     * {@link Request#code()} is the bare code; show it with {@link #display(Request)}.
     *
     * @param playerId   player UUID
     * @param playerName player name (display)
     * @param ttl        lifetime ({@code admin-link-code-expiry-hours})
     * @return the request
     */
    public Request createAdmin(UUID playerId, String playerName, Duration ttl) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(ttl, "ttl");
        synchronized (lock) {
            purgeExpired();
            cancelAdmin(playerId);
            String code;
            do {
                code = generator.code(ADMIN_CODE_LENGTH, CodeGenerator.LINK_ALPHABET);
            } while (adminByHash.containsKey(hashAdminCode(code)));
            Request request = new Request(code, playerId, playerName, clock.millis() + Math.max(60_000L, ttl.toMillis()),
                    true);
            adminByHash.put(request.codeHash(), request);
            adminCodeByPlayer.put(playerId, request.codeHash());
            savedToStore(request);
            return request;
        }
    }

    /**
     * @param playerId player UUID
     * @return true if an administrator's code of that player was pending and is now cancelled
     */
    public boolean cancelAdmin(UUID playerId) {
        synchronized (lock) {
            String hash = playerId == null ? null : adminCodeByPlayer.remove(playerId);
            if (hash == null) {
                return false;
            }
            Request r = adminByHash.remove(hash);
            removedFromStore(playerId);
            return r != null && clock.millis() < r.expiresAtMillis();
        }
    }

    /** @return the unexpired administrators' codes, sorted by player name (A5.2.1: listed in verifyList) */
    public java.util.List<Request> pendingAdmin() {
        long now = clock.millis();
        java.util.List<Request> out = new java.util.ArrayList<>();
        for (String hash : adminCodeByPlayer.values()) {
            Request r = adminByHash.get(hash);
            if (r != null && now < r.expiresAtMillis()) {
                out.add(r);
            }
        }
        out.sort(java.util.Comparator.comparing((Request r) -> r.playerName() == null ? ""
                : r.playerName().toLowerCase(java.util.Locale.ROOT)).thenComparing(r -> r.playerId().toString()));
        return out;
    }

    /**
     * @param playerId player UUID
     * @return the player's unexpired administrator code
     */
    public Optional<Request> pendingAdminFor(UUID playerId) {
        String hash = playerId == null ? null : adminCodeByPlayer.get(playerId);
        Request r = hash == null ? null : adminByHash.get(hash);
        if (r == null || clock.millis() >= r.expiresAtMillis()) {
            return Optional.empty();
        }
        return Optional.of(r);
    }

    /**
     * Follow-up 22 Nov: how a code is shown in game. An administrator's code is grouped as {@code XXXX-XXXX}; a
     * self-link code (6 characters) is shown as it is. {@link #consume} accepts both forms.
     *
     * @param request a request (null gives {@code ""})
     * @return the display form of its code
     */
    public static String display(Request request) {
        if (request == null || request.code() == null) {
            return "";
        }
        return request.admin() ? CodeGenerator.formatAdminLinkCode(request.code()) : request.code();
    }

    /** @return milliseconds until {@code request} expires (0 when expired), by this object's clock */
    public long remainingMillis(Request request) {
        return request == null ? 0L : Math.max(0L, request.expiresAtMillis() - clock.millis());
    }

    private int recentFailures(String discordUserId, long now) {
        Deque<Long> q = failures.get(discordUserId);
        if (q == null) {
            return 0;
        }
        long cutoff = now - ttl.toMillis();
        while (!q.isEmpty() && q.peekFirst() <= cutoff) {
            q.pollFirst();
        }
        if (q.isEmpty()) {
            failures.remove(discordUserId);
            return 0;
        }
        return q.size();
    }

    /**
     * Puts a request taken by {@link #consume} back, so a link that could not be completed for a reason outside
     * the player's code (spec A3.3: the test DM failed) does not burn the code. Nothing happens if the request
     * expired meanwhile, the player has a newer code, or the code is taken. Does not touch the failure counter.
     *
     * @param request a request returned by {@link #consume}
     * @return true if the code is valid again
     */
    public boolean restore(Request request) {
        if (request == null) {
            return false;
        }
        synchronized (lock) {
            if (request.admin()) {
                if (clock.millis() >= request.expiresAtMillis() || adminCodeByPlayer.containsKey(request.playerId())
                        || request.codeHash() == null || adminByHash.containsKey(request.codeHash())) {
                    return false;
                }
                adminByHash.put(request.codeHash(), request);
                adminCodeByPlayer.put(request.playerId(), request.codeHash());
                savedToStore(request); // A7.2: the consume removed it from the store
                return true;
            }
            if (clock.millis() >= request.expiresAtMillis() || codeByPlayer.containsKey(request.playerId())
                    || byCode.containsKey(request.code())) {
                return false;
            }
            byCode.put(request.code(), request);
            codeByPlayer.put(request.playerId(), request.code());
            return true;
        }
    }

    /**
     * @param playerId player UUID
     * @return the player's unexpired pending request
     */
    public Optional<Request> pendingFor(UUID playerId) {
        String code = playerId == null ? null : codeByPlayer.get(playerId);
        Request r = code == null ? null : byCode.get(code);
        if (r == null || clock.millis() >= r.expiresAtMillis()) {
            return Optional.empty();
        }
        return Optional.of(r);
    }

    /**
     * Drops the player's own pending code (quit, linked). An administrator's code stays (see {@link #cancelAdmin}).
     *
     * @param playerId player UUID
     */
    public void cancel(UUID playerId) {
        synchronized (lock) {
            String code = codeByPlayer.remove(playerId);
            if (code != null) {
                byCode.remove(code);
            }
        }
    }

    /**
     * Removes expired codes and stale failure counters. Called by {@link #create}; may also be called
     * periodically.
     *
     * @return number of codes removed
     */
    public int purgeExpired() {
        long now = clock.millis();
        int removed = 0;
        synchronized (lock) {
            for (Request r : byCode.values()) {
                if (now >= r.expiresAtMillis()) {
                    forget(r);
                    removed++;
                }
            }
            for (Request r : adminByHash.values()) {
                if (now >= r.expiresAtMillis()) {
                    forget(r);
                    removed++;
                }
            }
            for (String user : failures.keySet()) {
                recentFailures(user, now);
            }
        }
        return removed;
    }

    /** @return number of codes currently stored (including not yet purged expired ones) */
    public int size() {
        return byCode.size() + adminByHash.size();
    }
}
