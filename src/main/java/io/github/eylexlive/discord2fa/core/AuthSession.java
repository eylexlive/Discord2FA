package io.github.eylexlive.discord2fa.core;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One pending verification of one player (spec 5.3). No Bukkit or JDA imports.
 *
 * <h2>State machine</h2>
 * A session starts <b>pending</b> and is resolved <b>exactly once</b> to a {@link Resolution}. Every path that
 * can end a session (button approve, button deny, correct code, backup code, attempt exhaustion, timeout, admin
 * release, quit/shutdown, link completion) goes through one compare-and-set on the same atomic reference, so
 * when several race (a click on a JDA thread while the timeout fires on the server thread) exactly one call
 * reports success and only that caller may perform the consequences (release, kick, events, Discord edit).
 *
 * <p>Rule for callers: <i>whoever gets {@code true} from {@link #resolve(Resolution)}, or an outcome documented as
 * "this call resolved the session", owns the side effects; everybody else does nothing.</i>
 *
 * <h2>Threading</h2>
 * All methods are thread-safe and non-blocking. Time is passed in explicitly ({@code nowMillis}, epoch millis)
 * so tests never sleep; production code passes {@code clock.millis()}.
 *
 * <h2>Codes</h2>
 * The session code (CODE / BOTH mode) is kept in memory only and compared in constant time. Backup codes are
 * checked against the stored SHA-256 hashes passed in by the caller; consuming the matched hash in storage is
 * the caller's job ({@link io.github.eylexlive.discord2fa.storage.Storage#consumeBackupHash}).
 *
 * <p><b>Backup codes fail closed (contract for {@code AuthService}):</b> {@link CodeOutcome#CORRECT_BACKUP}
 * resolves the session, but the matched hash was found in a cached snapshot. The caller keeps the session
 * registered (so the player stays held) and releases the player only when {@code consumeBackupHash} completes
 * with {@code true}. If it yields {@code false} (stale snapshot: codes regenerated or used concurrently) or
 * completes exceptionally, the player is kicked with {@code v4-messages.login.backup-failed-kick}, no
 * {@code AuthCompleteEvent} fires, no trusted IP is stored, and a log line is written without the code.
 * Otherwise a backup code could stay reusable.
 */
public final class AuthSession {

    /** Why the player is held. */
    public enum Kind {
        /** Linked player must approve on Discord or enter a code/backup code (spec 5.3, 5.4). */
        CHALLENGE(true),
        /** Unlinked player with {@code discord2fa.required}: held until linked (spec 5.1). No code, no Discord id. */
        LINK_REQUIRED(true),
        /** Online, already verified player confirming {@code /discord2fa unlink} on Discord. Not held. */
        UNLINK_CONFIRM(false),
        /**
         * Login plugin mode (AuthMe hooked): a player who will have to be challenged (or linked) after the password
         * step is held from {@code PlayerJoinEvent} until the login plugin reports the login. No Discord id, no
         * code; buttons and codes do not apply. Ends by being replaced ({@code SessionRegistry#register}) with a
         * CHALLENGE / LINK_REQUIRED session, or by {@code resolve(CANCELLED)} + removal when the player passes
         * without one (trusted IP, link removed meanwhile). See {@code AuthService#onJoin} for how it can end when
         * the login plugin never fires its event.
         */
        AWAITING_LOGIN_PLUGIN(true);

        private final boolean holdsPlayer;

        Kind(boolean holdsPlayer) {
            this.holdsPlayer = holdsPlayer;
        }

        /** @return true if a pending session of this kind freezes the player ({@code Restrictions}) */
        public boolean holdsPlayer() {
            return holdsPlayer;
        }
    }

    /** Terminal state of a session. */
    public enum Resolution {
        /** Approve button pressed by the linked Discord user. */
        APPROVED(true),
        /** Correct session code entered with {@code /auth}. */
        CODE(true),
        /** Valid backup code entered with {@code /auth}. */
        BACKUP_CODE(true),
        /** Released by an administrator ({@code /discord2fa release}). */
        ADMIN_RELEASE(true),
        /** LINK_REQUIRED session ended because the player linked an account. */
        LINKED(true),
        /** Deny button pressed by the linked Discord user. */
        DENIED(false),
        /** Timeout reached ({@code auth-countdown}). */
        TIMED_OUT(false),
        /** Wrong codes reached {@code number-of-rights}. */
        ATTEMPTS_EXHAUSTED(false),
        /** Player quit, session replaced, or plugin disabled. No player-facing consequence. */
        CANCELLED(false);

        private final boolean success;

        Resolution(boolean success) {
            this.success = success;
        }

        /** @return true if the player passed (release them), false if they failed or left */
        public boolean isSuccess() {
            return success;
        }
    }

    /** Result of a button press ({@link #approve} / {@link #deny}). */
    public enum PressResult {
        /** This call resolved the session as {@link Resolution#APPROVED}. */
        APPROVED,
        /** This call resolved the session as {@link Resolution#DENIED}. */
        DENIED,
        /** Clicker is not the linked Discord user. Session unchanged. Reply "no longer valid" (spec 5.3.7). */
        WRONG_USER,
        /** Session was already resolved, has no Discord id, or its kind has no buttons. Reply "no longer valid". */
        NOT_PENDING,
        /** The deadline had passed: this call resolved the session as {@link Resolution#TIMED_OUT}; caller kicks. */
        EXPIRED
    }

    /** Result of {@link #submitCode}. */
    public enum CodeOutcome {
        /** Session code matched; this call resolved the session as {@link Resolution#CODE}. */
        CORRECT_CODE,
        /** A backup hash matched; this call resolved as {@link Resolution#BACKUP_CODE}; consume {@code matchedBackupHash}. */
        CORRECT_BACKUP,
        /** Wrong; one attempt consumed; {@code attemptsLeft > 0}. */
        WRONG,
        /** Wrong and that was the last attempt; this call resolved as {@link Resolution#ATTEMPTS_EXHAUSTED}. */
        EXHAUSTED,
        /** The deadline had passed: this call resolved the session as {@link Resolution#TIMED_OUT}; caller kicks. */
        EXPIRED,
        /** Session already resolved; nothing changed. */
        NOT_PENDING,
        /** Session kind does not accept codes (LINK_REQUIRED, UNLINK_CONFIRM, AWAITING_LOGIN_PLUGIN); nothing changed. */
        NOT_APPLICABLE
    }

    /**
     * Result of {@link #submitCode}.
     *
     * @param outcome           what happened
     * @param attemptsLeft      attempts left after this call (0 when exhausted)
     * @param matchedBackupHash the stored hash that matched, only for {@link CodeOutcome#CORRECT_BACKUP}, else null
     */
    public static final class CodeResult {
        private final CodeOutcome outcome;
        private final int attemptsLeft;
        private final String matchedBackupHash;

        public CodeResult(CodeOutcome outcome, int attemptsLeft, String matchedBackupHash) {
            Objects.requireNonNull(outcome, "outcome");

            this.outcome = outcome;
            this.attemptsLeft = attemptsLeft;
            this.matchedBackupHash = matchedBackupHash;
        }

        public CodeOutcome outcome() {
            return outcome;
        }

        public int attemptsLeft() {
            return attemptsLeft;
        }

        public String matchedBackupHash() {
            return matchedBackupHash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CodeResult)) {
                return false;
            }
            CodeResult that = (CodeResult) o;
            return Objects.equals(outcome, that.outcome)
                    && attemptsLeft == that.attemptsLeft
                    && Objects.equals(matchedBackupHash, that.matchedBackupHash);
        }

        @Override
        public int hashCode() {
            return Objects.hash(outcome, attemptsLeft, matchedBackupHash);
        }

        @Override
        public String toString() {
            return "CodeResult[outcome=" + outcome + ", attemptsLeft=" + attemptsLeft + ", matchedBackupHash=" + matchedBackupHash + "]";
        }
    }

    private final String id;
    private final Kind kind;
    private final UUID playerId;
    private final String playerName;
    private final String discordId;
    private final String code;
    private final String ipHash;
    private final String connectionId;
    private final long createdAtMillis;
    private final long expiresAtMillis;
    private final AtomicInteger attemptsLeft;
    private final AtomicReference<Resolution> resolution = new AtomicReference<>();
    private volatile Object delivery;

    private AuthSession(Builder b) {
        this.id = Objects.requireNonNull(b.id, "id");
        this.kind = Objects.requireNonNull(b.kind, "kind");
        this.playerId = Objects.requireNonNull(b.playerId, "playerId");
        this.playerName = Objects.requireNonNull(b.playerName, "playerName");
        this.discordId = b.discordId;
        this.code = b.code;
        this.ipHash = b.ipHash;
        this.connectionId = b.connectionId;
        this.createdAtMillis = b.createdAtMillis;
        this.expiresAtMillis = b.expiresAtMillis;
        if (b.expiresAtMillis < b.createdAtMillis) {
            throw new IllegalArgumentException("expiresAt before createdAt");
        }
        if (kind == Kind.CHALLENGE && b.attempts < 1) {
            throw new IllegalArgumentException("a CHALLENGE needs at least one attempt");
        }
        if (kind == Kind.UNLINK_CONFIRM && discordId == null) {
            throw new IllegalArgumentException("UNLINK_CONFIRM needs a discordId");
        }
        this.attemptsLeft = new AtomicInteger(Math.max(0, b.attempts));
    }

    /**
     * Starts a builder.
     *
     * @param id         random session id ({@link CodeGenerator#sessionId()}), used in button ids
     * @param kind       session kind
     * @param playerId   player UUID
     * @param playerName player name (display only)
     * @return a builder
     */
    public static Builder builder(String id, Kind kind, UUID playerId, String playerName) {
        return new Builder(id, kind, playerId, playerName);
    }

    /** Builder for {@link AuthSession}. Not thread-safe; build once. */
    public static final class Builder {
        private final String id;
        private final Kind kind;
        private final UUID playerId;
        private final String playerName;
        private String discordId;
        private String code;
        private String ipHash;
        private String connectionId;
        private long createdAtMillis;
        private long expiresAtMillis = Long.MAX_VALUE;
        private int attempts = 1;

        private Builder(String id, Kind kind, UUID playerId, String playerName) {
            this.id = id;
            this.kind = kind;
            this.playerId = playerId;
            this.playerName = playerName;
        }

        /** @param discordId the Discord user allowed to press the buttons; null for LINK_REQUIRED / AWAITING_LOGIN_PLUGIN */
        public Builder discordId(String discordId) {
            this.discordId = discordId;
            return this;
        }

        /** @param code numeric code for CODE/BOTH mode; null for BUTTON mode or bot unavailable (backup only) */
        public Builder code(String code) {
            this.code = code;
            return this;
        }

        /** @param ipHash salted hash of the login IP, stored as trusted IP on success; may be null */
        public Builder ipHash(String ipHash) {
            this.ipHash = ipHash;
            return this;
        }

        /**
         * @param connectionId the random per-join nonce of the connection this session belongs to (spec A3.1,
         *                     hardening). The approval of a session may only ever release that connection; the
         *                     owner checks {@link #isBoundTo(String)} before acting on a result. May be null for
         *                     sessions created outside a connection (tests, legacy callers).
         */
        public Builder connection(String connectionId) {
            this.connectionId = connectionId;
            return this;
        }

        /**
         * @param createdAtMillis start time (epoch millis)
         * @param expiresAtMillis deadline (epoch millis); {@link Long#MAX_VALUE} means no timeout
         */
        public Builder window(long createdAtMillis, long expiresAtMillis) {
            this.createdAtMillis = createdAtMillis;
            this.expiresAtMillis = expiresAtMillis;
            return this;
        }

        /**
         * @param attempts wrong codes allowed in this session, already reduced by the player's persisted
         *                 failures ({@link io.github.eylexlive.discord2fa.storage.PlayerRecord#attemptsInWindow});
         *                 must be &gt;= 1 for CHALLENGE
         */
        public Builder attempts(int attempts) {
            this.attempts = attempts;
            return this;
        }

        /** @return the new pending session */
        public AuthSession build() {
            return new AuthSession(this);
        }
    }

    /** @return the per-join nonce of the owning connection, or null (spec A3.1) */
    public String connectionId() {
        return connectionId;
    }

    /**
     * Connection binding (spec A3.1): an approval, code or backup code accepted for this session may only release
     * the connection whose nonce was given to the builder.
     *
     * @param connectionNonce nonce of the connection about to be released
     * @return true if this session belongs to that connection (a session without a nonce matches none but null)
     */
    public boolean isBoundTo(String connectionNonce) {
        return connectionId == null ? connectionNonce == null
                : connectionNonce != null && CodeGenerator.constantTimeEquals(connectionId, connectionNonce);
    }

    /** @return random session id (button ids carry it) */
    public String id() {
        return id;
    }

    /** @return session kind */
    public Kind kind() {
        return kind;
    }

    /** @return player UUID */
    public UUID playerId() {
        return playerId;
    }

    /** @return player name at session start (display only) */
    public String playerName() {
        return playerName;
    }

    /** @return the Discord id allowed to press the buttons, or null (LINK_REQUIRED, AWAITING_LOGIN_PLUGIN) */
    public String discordId() {
        return discordId;
    }

    /** @return true if a session code exists (CODE/BOTH mode with the bot available) */
    public boolean hasCode() {
        return code != null;
    }

    /**
     * @return the session code, for composing the Discord message only. Never log it (spec section 7).
     */
    public String code() {
        return code;
    }

    /** @return salted IP hash of the login, or null */
    public String ipHash() {
        return ipHash;
    }

    /** @return creation time, epoch millis */
    public long createdAtMillis() {
        return createdAtMillis;
    }

    /** @return deadline, epoch millis ({@link Long#MAX_VALUE} = none) */
    public long expiresAtMillis() {
        return expiresAtMillis;
    }

    /** @return wrong-code attempts left */
    public int attemptsLeft() {
        return attemptsLeft.get();
    }

    /** @return true while unresolved */
    public boolean isPending() {
        return resolution.get() == null;
    }

    /** @return the resolution, empty while pending */
    public Optional<Resolution> resolution() {
        return Optional.ofNullable(resolution.get());
    }

    /**
     * Last delivery result reported for this session's Discord message. Typed as {@code Object} on purpose to
     * keep {@code core} independent of {@code discord}; callers store a
     * {@link io.github.eylexlive.discord2fa.discord.DeliveryResult}.
     *
     * @param result the result, may be null
     */
    public void setDelivery(Object result) {
        this.delivery = result;
    }

    /** @return the value stored with {@link #setDelivery(Object)}, or null */
    public Object delivery() {
        return delivery;
    }

    /**
     * The single atomic transition out of pending.
     *
     * @param target terminal state
     * @return true if THIS call resolved the session (caller owns the consequences); false if already resolved
     */
    public boolean resolve(Resolution target) {
        Objects.requireNonNull(target, "target");
        return resolution.compareAndSet(null, target);
    }

    /**
     * @param nowMillis current time
     * @return true if the deadline has passed (regardless of state)
     */
    public boolean isExpired(long nowMillis) {
        return nowMillis >= expiresAtMillis;
    }

    /**
     * Resolves as {@link Resolution#TIMED_OUT} if the deadline has passed.
     *
     * @param nowMillis current time
     * @return true if THIS call timed the session out (caller kicks)
     */
    public boolean expireIfDue(long nowMillis) {
        return isExpired(nowMillis) && resolve(Resolution.TIMED_OUT);
    }

    /**
     * Seconds left, rounded up, never negative.
     *
     * @param nowMillis current time
     * @return seconds until the deadline ({@link Long#MAX_VALUE} / 1000 when there is none)
     */
    public long secondsLeft(long nowMillis) {
        if (expiresAtMillis == Long.MAX_VALUE) {
            return Long.MAX_VALUE / 1000;
        }
        long ms = expiresAtMillis - nowMillis;
        if (ms <= 0) {
            return 0;
        }
        return (ms + 999) / 1000;
    }

    /**
     * v3 reminder rule (spec 5.3.3): remind every 10 seconds and every second of the last 5, but not at the very
     * start (the start message already says the full time) and not at 0.
     *
     * @param secondsLeft  seconds left
     * @param totalSeconds configured timeout
     * @return true if a countdown reminder should be sent for this second
     */
    public static boolean shouldRemind(long secondsLeft, long totalSeconds) {
        if (secondsLeft <= 0 || secondsLeft >= totalSeconds) {
            return false;
        }
        return (secondsLeft % 10 == 0 && secondsLeft > 6) || secondsLeft < 6;
    }

    /**
     * Approve button pressed.
     *
     * @param clickerDiscordId id of the Discord user who clicked
     * @param nowMillis        current time
     * @return see {@link PressResult}
     */
    public PressResult approve(String clickerDiscordId, long nowMillis) {
        return press(true, clickerDiscordId, nowMillis);
    }

    /**
     * Deny button pressed.
     *
     * @param clickerDiscordId id of the Discord user who clicked
     * @param nowMillis        current time
     * @return see {@link PressResult}
     */
    public PressResult deny(String clickerDiscordId, long nowMillis) {
        return press(false, clickerDiscordId, nowMillis);
    }

    private PressResult press(boolean approve, String clicker, long nowMillis) {
        if (!isPending() || discordId == null || (kind != Kind.CHALLENGE && kind != Kind.UNLINK_CONFIRM)) {
            return PressResult.NOT_PENDING;
        }
        if (!CodeGenerator.constantTimeEquals(discordId, clicker)) {
            return PressResult.WRONG_USER;
        }
        if (isExpired(nowMillis)) {
            return resolve(Resolution.TIMED_OUT) ? PressResult.EXPIRED : PressResult.NOT_PENDING;
        }
        if (approve) {
            return resolve(Resolution.APPROVED) ? PressResult.APPROVED : PressResult.NOT_PENDING;
        }
        return resolve(Resolution.DENIED) ? PressResult.DENIED : PressResult.NOT_PENDING;
    }

    /**
     * {@code /auth <input>}: checks the session code first, then the backup hashes, otherwise consumes one
     * attempt. Input is normalised with {@link CodeGenerator#normalize(String)}. Blank input counts as a wrong
     * code ({@code /auth} without argument must be rejected by the command before calling this).
     *
     * @param input        what the player typed
     * @param backupHashes the player's stored backup code hashes (may be null or empty)
     * @param nowMillis    current time
     * @return the result; see {@link CodeOutcome} for who owns the consequences
     */
    public CodeResult submitCode(String input, Collection<String> backupHashes, long nowMillis) {
        return submitCode(input, backupHashes, null, nowMillis);
    }

    /**
     * As {@link #submitCode(String, Collection, long)}, but a backup code matches its unsalted hash (codes written
     * before the hardening phase) OR its salted hash {@link Hashing#hashBackupCode(String, String)} (spec A3.9).
     * Both comparisons always run, each in constant time.
     *
     * @param input        what the player typed
     * @param backupHashes stored hashes (both forms may be mixed)
     * @param salt         server salt, null = unsalted only
     * @param nowMillis    current time
     * @return the result
     */
    public CodeResult submitCode(String input, Collection<String> backupHashes, String salt, long nowMillis) {
        if (kind != Kind.CHALLENGE) {
            return new CodeResult(CodeOutcome.NOT_APPLICABLE, attemptsLeft.get(), null);
        }
        if (!isPending()) {
            return new CodeResult(CodeOutcome.NOT_PENDING, attemptsLeft.get(), null);
        }
        if (isExpired(nowMillis)) {
            boolean mine = resolve(Resolution.TIMED_OUT);
            return new CodeResult(mine ? CodeOutcome.EXPIRED : CodeOutcome.NOT_PENDING, attemptsLeft.get(), null);
        }
        String normalized = CodeGenerator.normalize(input);
        if (code != null && !normalized.isEmpty() && CodeGenerator.constantTimeEquals(code, normalized)) {
            boolean mine = resolve(Resolution.CODE);
            return new CodeResult(mine ? CodeOutcome.CORRECT_CODE : CodeOutcome.NOT_PENDING, attemptsLeft.get(), null);
        }
        if (!normalized.isEmpty()) {
            String plain = Hashing.findMatch(backupHashes, Hashing.hashBackupCode(normalized));
            String salted = salt == null || salt.isEmpty() ? null
                    : Hashing.findMatch(backupHashes, Hashing.hashBackupCode(salt, normalized));
            String match = plain != null ? plain : salted;
            if (match != null) {
                boolean mine = resolve(Resolution.BACKUP_CODE);
                return new CodeResult(mine ? CodeOutcome.CORRECT_BACKUP : CodeOutcome.NOT_PENDING,
                        attemptsLeft.get(), mine ? match : null);
            }
        }
        while (true) {
            if (!isPending()) {
                return new CodeResult(CodeOutcome.NOT_PENDING, attemptsLeft.get(), null);
            }
            int current = attemptsLeft.get();
            if (current <= 0) {
                boolean mine = resolve(Resolution.ATTEMPTS_EXHAUSTED);
                return new CodeResult(mine ? CodeOutcome.EXHAUSTED : CodeOutcome.NOT_PENDING, 0, null);
            }
            if (attemptsLeft.compareAndSet(current, current - 1)) {
                int left = current - 1;
                if (left == 0) {
                    boolean mine = resolve(Resolution.ATTEMPTS_EXHAUSTED);
                    return new CodeResult(mine ? CodeOutcome.EXHAUSTED : CodeOutcome.NOT_PENDING, 0, null);
                }
                return new CodeResult(CodeOutcome.WRONG, left, null);
            }
        }
    }

    @Override
    public String toString() {
        // Never include the code (spec section 7).
        return "AuthSession{" + kind + ", player=" + playerName + ", resolution=" + resolution.get() + '}';
    }
}
