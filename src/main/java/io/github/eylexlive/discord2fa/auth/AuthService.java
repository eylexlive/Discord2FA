package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.compat.ChatSpacing;
import io.github.eylexlive.discord2fa.compat.ChatStyle;
import io.github.eylexlive.discord2fa.compat.Clickable;
import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AddressGuard;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.DiscordIds;
import io.github.eylexlive.discord2fa.core.ExternalLinkSource;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.IpAddresses;
import io.github.eylexlive.discord2fa.core.LinkPolicy;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.Placeholders;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.core.ReminderPlan;
import io.github.eylexlive.discord2fa.core.SafeText;
import io.github.eylexlive.discord2fa.core.SessionRegistry;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.DiscordGateway;
import io.github.eylexlive.discord2fa.discord.GatewayListener;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;
import io.github.eylexlive.discord2fa.event.AuthFailEvent;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.storage.Storage;
import io.github.eylexlive.discord2fa.util.Scheduler;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The verification flow (spec 5.1 - 5.7). Package C owns the bodies; package F fixed the public surface that
 * packages D (commands), E (hooks) and I (wiring) call. Also the {@link GatewayListener} for button clicks and
 * {@code /link}.
 *
 * <h2>Responsibilities</h2>
 * <ul>
 *   <li>Pre-login: load the record into {@link RecordCache} (bounded wait, {@code on-storage-failure}).</li>
 *   <li>Join / login-plugin login: decide and start the challenge in the same tick (held before the event
 *       returns), or the LINK_REQUIRED hold, or the trusted-IP skip.</li>
 *   <li>Sessions: create {@code AuthSession}s, register them in {@link SessionRegistry}, run the countdown with a
 *       {@link Scheduler#runTimer} task, deliver via {@link DiscordGateway}, report delivery failures in game.</li>
 *   <li>Outcomes: whoever wins {@code AuthSession.resolve} performs the consequences on the server thread
 *       (re-check {@code player.isOnline()} and that the session is still the registered one), fires
 *       {@code AuthCompleteEvent} / {@code AuthFailEvent}, runs {@code on-fail-commands}, kicks, stores trusted IP
 *       and attempt counters, notifies admins, calls {@link DiscordGateway#resolveRequest} for non-click endings,
 *       then {@code sessions.remove(session)}. After a successful challenge, a player linked in own storage with
 *       no backup hashes gets {@code v4-messages.backup.no-codes-notice} (covers v3-imported players, spec 5.10).</li>
 *   <li>Single writer: AuthService is the only component that writes {@link PlayerRecord}s of online players;
 *       after every storage write it mirrors the stored result into {@link RecordCache#updateRecord}. Commands use
 *       {@link #link}, {@link #unlink}, {@link #regenerateBackupCodes}.</li>
 *   <li>Seat (spec 5.3.1): {@link Seat#sit} right after registering a CHALLENGE or LINK_REQUIRED hold (same tick);
 *       {@link Seat#stand} as the FIRST statement of every path that ends a hold (release, kick, quit, shutdown)
 *       and before an unseated kind replaces a seated one. Server thread only.</li>
 *   <li>Backup codes fail closed: on {@code CORRECT_BACKUP} the player stays held until
 *       {@code storage.consumeBackupHash} yields true; false or failure → kick with
 *       {@code v4-messages.login.backup-failed-kick}, no event, no trusted IP (see {@code AuthSession} class doc).</li>
 * </ul>
 *
 * <h2>Countdown (spec 5.3.3, A1.3, A5.1.4, A6.3)</h2>
 * One {@link Scheduler#runTimer} task per holding session, period 20 ticks:
 * <ul>
 *   <li>Chat: the start block (the full instruction) when the hold starts; after that the {@link ReminderPlan} of
 *       the hold ({@code reminder-style}, {@code reminder-interval-seconds}, whether an action bar shows the
 *       seconds): COMPACT short lines, or the v3 {@code format-2} text (V3); see {@link #remind}.</li>
 *   <li>Action bar, in addition, every second while held: {@code platform.sendActionBar(player,
 *       messages.get(challenge.countdown-bar / link.countdown-bar, "seconds", n))}; ignore a {@code false} result
 *       (no action bar on 1.8.8: {@code Capability.ACTION_BAR} absent there in the matrix; chat covers it).
 *       An empty template disables the bar.</li>
 *   <li>A6.4: a title when a CHALLENGE starts and when it is passed ({@code titles}), a sound on success and on a
 *       wrong code ({@code sounds}); never for Bedrock players. AWAITING_LOGIN_PLUGIN gets no texts.</li>
 *   <li>A6.1: every event's chat is one block ({@code ChatSpacing.begin}: hold, reminder, delivery, auth, success,
 *       notice, link).</li>
 *   <li>At 0: {@code expireIfDue}. Cancel the task when the session ends.</li>
 * </ul>
 *
 * <h2>Threading</h2>
 * Methods taking a {@link Player} or {@link CommandSender} must be called on the server thread. {@link #preLogin}
 * is called on the async pre-login thread. {@link GatewayListener} methods are called on JDA threads. Methods
 * returning futures complete on storage/JDA threads; callers hop with {@link Scheduler#runSync}.
 */
public final class AuthService implements GatewayListener {

    /**
     * Outcome of {@link #preLogin}.
     *
     * @param allowed     false to disallow the login ({@code AsyncPlayerPreLoginEvent.Result.KICK_OTHER})
     * @param kickMessage rendered message when not allowed, else null
     */
    public static final class PreLoginResult {
        private final boolean allowed;
        private final String kickMessage;

        public PreLoginResult(boolean allowed, String kickMessage) {
            this.allowed = allowed;
            this.kickMessage = kickMessage;
        }

        public boolean allowed() {
            return allowed;
        }

        public String kickMessage() {
            return kickMessage;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PreLoginResult)) {
                return false;
            }
            PreLoginResult that = (PreLoginResult) o;
            return allowed == that.allowed
                    && Objects.equals(kickMessage, that.kickMessage);
        }

        @Override
        public int hashCode() {
            return Objects.hash(allowed, kickMessage);
        }

        @Override
        public String toString() {
            return "PreLoginResult[allowed=" + allowed + ", kickMessage=" + kickMessage + "]";
        }

        /** @return an allowing result */
        public static PreLoginResult allow() {
            return new PreLoginResult(true, null);
        }

        /** @return a denying result with the given message */
        public static PreLoginResult deny(String kickMessage) {
            return new PreLoginResult(false, Objects.requireNonNull(kickMessage, "kickMessage"));
        }

    }

    /** Permission: never challenged (spec 5.8). */
    static final String PERMISSION_BYPASS = "discord2fa.bypass";
    /** Permission: must have a link (spec 5.1). */
    static final String PERMISSION_REQUIRED = "discord2fa.required";
    /** Permission: the trusted-IP window never applies (spec A3.4, hardening). */
    static final String PERMISSION_ALWAYS_ASK = "discord2fa.alwaysask";
    /** Bound on a test DM (link time, admin add, setup) in ticks: the {@code /link} reply itself is capped at 10 s. */
    static final long TEST_DM_TIMEOUT_TICKS = 160L;
    /** Grace for a backup-code consume that started right before the deadline. */
    static final long BACKUP_CONSUME_GRACE_MILLIS = 5_000L;
    private static final long NO_TOKEN = Long.MIN_VALUE;
    /**
     * A5.1.5: ticks between the login plugin's login and the start of the Discord step. AuthMe 6.0.1 teleports one
     * tick after its {@code LoginEvent} and prints its welcome text in the same tick; the player stays frozen
     * (AWAITING_LOGIN_PLUGIN) meanwhile, so the seat lands on the final place and the instruction comes last.
     */
    static final long LOGIN_PLUGIN_DELAY_TICKS = 2L;
    /** A5.1.4: in the last seconds the chat reminder is one short line, never the full text. */
    static final long LAST_SECONDS = 5L;

    private final Server server;
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final Storage storage;
    private final DiscordGateway gateway;
    private final Scheduler scheduler;
    private final SessionRegistry sessions;
    private final LinkRequests linkRequests;
    private final RecordCache records;
    private final CodeGenerator codes;
    private final Clock clock;
    private final Logger logger;
    private final Seat seat;
    private final Platform platform;
    private volatile ExternalLinkSource externalLinks;
    private volatile boolean loginPluginActive;
    private volatile Predicate<Player> loginPluginAuthCheck;
    private volatile Predicate<UUID> bedrockCheck;
    private volatile CompletableFuture<?> startupBarrier = CompletableFuture.completedFuture(null);
    /**
     * Per-connection state by UUID. Written on the server thread only; read from any thread (flags are volatile).
     * Every entry belongs to one {@link Player} object: a quit only touches the entry of the same object, so the
     * quit of an old connection never clears a newer connection of the same UUID (duplicate login).
     */
    private final ConcurrentMap<UUID, Connection> connections = new ConcurrentHashMap<>();
    /** Holds of players whose kick did not take effect yet (see {@link #kickAndHold}); by Player object. */
    private final java.util.Map<Player, AuthSession> kickHolds = new java.util.IdentityHashMap<>();
    /** One warning per start about shared (non-public) addresses ({@link #warnIfShared}). */
    private final AtomicBoolean sharedAddressWarned = new AtomicBoolean(false);
    /**
     * FIX security-dm-flood-hit-and-run / security-concurrent-hold-lockout: memory-only refusals of one name from one
     * PUBLIC address (too many unconfirmed Discord requests; a recent Deny). See {@link AddressGuard}.
     */
    private final AddressGuard guard;

    /**
     * @param server       server (events, console commands, online players)
     * @param settings     current settings snapshot supplier
     * @param messages     current messages snapshot supplier
     * @param storage      initialised storage
     * @param gateway      Discord gateway (may be not ready)
     * @param scheduler    scheduler
     * @param sessions     session registry (shared with {@link Restrictions})
     * @param seat         seat presentation (shared with {@link Restrictions})
     * @param platform     compatibility layer (spec A1.3): {@code refreshCommands(player)} after EVERY change of an
     *                     online player's holding kind (right after registering a CHALLENGE, LINK_REQUIRED or
     *                     AWAITING_LOGIN_PLUGIN session, after AWAITING_LOGIN_PLUGIN is replaced, and after
     *                     {@code sessions.remove} ends the hold; no-op on 1.8.8/1.12.2), and
     *                     {@code sendActionBar} for the countdown bar (see the class doc, "Countdown")
     * @param linkRequests pending link codes (shared with {@code MainCommand})
     * @param records      pre-login record cache (shared with {@code MainCommand} for reads)
     * @param codes        secret generator
     * @param clock        time source
     * @param logger       plugin logger
     */
    public AuthService(Server server, Supplier<Settings> settings, Supplier<Messages> messages, Storage storage,
                       DiscordGateway gateway, Scheduler scheduler, SessionRegistry sessions, Seat seat,
                       Platform platform, LinkRequests linkRequests, RecordCache records, CodeGenerator codes, Clock clock,
                       Logger logger) {
        this.server = Objects.requireNonNull(server, "server");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.seat = Objects.requireNonNull(seat, "seat");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.linkRequests = Objects.requireNonNull(linkRequests, "linkRequests");
        this.records = Objects.requireNonNull(records, "records");
        this.codes = Objects.requireNonNull(codes, "codes");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.guard = new AddressGuard(clock);
    }

    /**
     * Sets the DiscordSRV link source ({@code discordsrv-links}); null = none. Called by Integration after
     * hook detection, before players can join.
     *
     * @param source the source or null
     */
    public void setExternalLinkSource(ExternalLinkSource source) {
        this.externalLinks = source;
    }

    /**
     * Startup barrier: completes when storage is initialised AND the one-time v3 import has finished. Integration
     * passes {@code storage.init().thenCompose(v -> importer.runIfNeeded())} before registering listeners.
     * {@link #preLogin} waits on it (within its single bounded wait) before touching storage, so a v3-linked
     * player can never join as "unlinked" while the import is still running. Under {@code on-storage-failure: DENY}
     * logins are refused with {@code v4-messages.login.storage-unavailable} until the barrier completes (a slow import with
     * Mojang lookups refuses logins for its duration); under ALLOW they fail open (explicit ALLOW opt-in). A
     * barrier that completes exceptionally counts as a storage failure for every pre-login. Default: completed.
     *
     * @param barrier the barrier, not null
     */
    public void setStartupBarrier(CompletableFuture<?> barrier) {
        this.startupBarrier = Objects.requireNonNull(barrier, "barrier");
    }

    /**
     * When true (AuthMe hooked, spec 5.1), the challenge starts from {@link #onLoginPluginLogin}; {@link #onJoin}
     * only holds the players who will need one as {@code AWAITING_LOGIN_PLUGIN} (see {@link #onJoin}).
     *
     * @param active whether a login plugin hook is active
     */
    public void setLoginPluginActive(boolean active) {
        this.loginPluginActive = active;
    }

    /**
     * Fallback for login paths that never fire the login plugin's event: the hold timer of every
     * {@code AWAITING_LOGIN_PLUGIN} session asks this predicate once per second (server thread) and, when it
     * returns true, proceeds exactly as {@link #onLoginPluginLogin}. Integration passes
     * {@code authMeHook::isLoginStepDone} (C.md R1 / E.md request 1: it also ends the wait for unregistered players
     * under optional registration, unrestricted names and a disabled AuthMe, which {@code isAuthenticated} never
     * does). Null = no fallback (then only the event ends the wait, plus quit).
     *
     * @param isAuthenticated predicate, server thread, must not throw; may be null
     */
    public void setLoginPluginAuthCheck(Predicate<Player> isAuthenticated) {
        this.loginPluginAuthCheck = isAuthenticated;
    }

    /**
     * Bedrock detection for {@code bedrock-policy} (spec A3.5, hardening; Integration passes
     * {@code FloodgateHook::isBedrock}). Null = nobody is a Bedrock player. Must not throw (an exception counts as
     * "not Bedrock", i.e. the player is treated like a Java player).
     *
     * @param check predicate on the player UUID, any thread
     */
    public void setBedrockCheck(Predicate<UUID> check) {
        this.bedrockCheck = check;
    }

    /** @return whether a login plugin hook is active */
    public boolean isLoginPluginActive() {
        return loginPluginActive;
    }

    // ------------------------------------------------------------------ join flow

    /**
     * {@code AsyncPlayerPreLoginEvent} (async thread; blocking allowed). One deadline
     * {@code now + storage-load-timeout-seconds} bounds everything:
     * <ol>
     *   <li>wait for the startup barrier ({@link #setStartupBarrier});</li>
     *   <li>{@code storage.load(uuid)};</li>
     *   <li>if {@code discordsrv-links}, a source is set and the record has no own link (A5.1.1):
     *       {@code externalLinks.lookup(uuid, remaining)} (a missing source while the switch is on means DiscordSRV
     *       is not hooked: no external link); a changed answer is stored ({@link PlayerRecord#withDiscordSrvId});</li>
     *   <li>{@code records.put(uuid, record, externalIdOrNull)} and allow.</li>
     * </ol>
     * Barrier failure, load failure or timeout apply {@code on-storage-failure}: DENY →
     * {@code PreLoginResult.deny(login.storage-unavailable)} and no entry; ALLOW → {@link RecordCache#putFailedOpen};
     * then allow. An external {@code FAILED} lookup refuses only players seen with an external link before
     * (A5.1.1, see {@code externalUnusable}). Never calls {@code storage.serverSalt()}.
     *
     * @param uuid player UUID
     * @param name player name
     * @param ip   clear-text IP (never stored or logged)
     * @return whether to allow the login
     */
    public PreLoginResult preLogin(UUID uuid, String name, String ip) {
        Objects.requireNonNull(uuid, "uuid");
        Settings current = settings.get();
        String pending = concurrentHold(uuid, name);
        if (pending != null) {
            // spec A3.1: a second connection with the same name never inherits, consumes or replaces a pending
            // challenge; on offline-mode servers the UUID is name-derived, so the name decides
            logger.info("Login of " + name + " refused: another connection of this account is held as " + pending
                    + " (waiting for Discord)");
            return PreLoginResult.deny(messages.get().get(MessageKeys.LOGIN_CONCURRENT_PENDING));
        }
        String address = ip == null ? null : IpAddresses.normalize(ip);
        AddressGuard.Verdict verdict = guard.check(name, guardAddress(address));
        if (verdict.refused()) {
            boolean denied = verdict.reason() == AddressGuard.Reason.DENIED;
            logger.info("Login of " + name + " refused for " + verdict.retryAfterMinutes() + " min: "
                    + (denied ? "a login of this account from the same address was denied in Discord"
                    : "too many unconfirmed Discord requests for this account from the same address"));
            return PreLoginResult.deny(messages.get().get(denied ? MessageKeys.LOGIN_RECENTLY_DENIED
                    : MessageKeys.LOGIN_TOO_MANY_REQUESTS, "minutes", String.valueOf(verdict.retryAfterMinutes())));
        }
        long deadline = System.nanoTime() + current.storage().loadTimeout().toNanos();
        PlayerRecord record;
        try {
            startupBarrier.get(remaining(deadline), TimeUnit.NANOSECONDS);
            record = storage.load(uuid).get(remaining(deadline), TimeUnit.NANOSECONDS).orElse(null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return preLoginFailure(current, uuid, name, null, false, "interrupted", address);
        } catch (TimeoutException e) {
            return preLoginFailure(current, uuid, name, null, false, "timed out", address);
        } catch (ExecutionException | RuntimeException e) {
            return preLoginFailure(current, uuid, name, null, false, describe(e), address);
        }
        String external = null;
        ExternalLinkSource source = externalLinks;
        // A5.1.1 (P1): an own Discord2FA link always wins, so its owner never depends on DiscordSRV
        if (current.discordSrvLinks() && source != null && (record == null || !record.isLinked())) {
            ExternalLinkSource.Lookup lookup;
            try {
                lookup = source.lookup(uuid, Duration.ofNanos(Math.max(0L, remaining(deadline))));
            } catch (RuntimeException e) {
                lookup = null;
            }
            if (lookup == null || lookup.status() == ExternalLinkSource.Lookup.Status.FAILED) {
                return externalUnusable(current, uuid, name, record, source.name(), address);
            }
            String now = lookup.status() == ExternalLinkSource.Lookup.Status.LINKED ? lookup.discordId() : null;
            String stored = record == null ? null : record.discordSrvId();
            java.util.function.UnaryOperator<PlayerRecord> change = null;
            if (now == null && stored != null) {
                // A7.4 (F2): one "not linked" answer is not enough to drop a DiscordSRV link (with it the backup codes
                // and the "seen" fact): the first one only clears the trusted IP and is counted; the second one in a
                // row (a separate login) clears it. A LINKED answer in between resets the count.
                change = record.discordSrvMisses() < 1
                        ? r -> r.isLinked() || r.discordSrvId() == null ? r
                                : r.withoutTrustedIp().withExtra(PlayerRecord.EXTRA_DISCORDSRV_MISSES, "1")
                        : r -> r.isLinked() ? r : r.withDiscordSrvId(null);
                if (record.discordSrvMisses() < 1) {
                    logger.info(name + ": " + source.name() + " answered 'not linked' although a link was seen before;"
                            + " the trusted IP is removed now, the link is forgotten only if the next login says the"
                            + " same");
                }
            } else if (!java.util.Objects.equals(now, stored)) {
                // A5.1.1 (P5, P13): remember the DiscordSRV link; a changed or removed one clears the trusted IP and
                // the backup codes (PlayerRecord#withDiscordSrvId) BEFORE the record reaches the cache
                final String seenNow = now;
                change = r -> r.isLinked() ? r : r.withDiscordSrvId(seenNow);
            } else if (now != null && record.discordSrvMisses() > 0) {
                change = r -> r.withExtra(PlayerRecord.EXTRA_DISCORDSRV_MISSES, null);
            }
            if (change != null) {
                final java.util.function.UnaryOperator<PlayerRecord> mutator = change;
                try {
                    record = storage.update(uuid, name, mutator)
                            .get(remaining(deadline), TimeUnit.NANOSECONDS).orElse(null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return preLoginFailure(current, uuid, name, null, false, "interrupted", address);
                } catch (TimeoutException e) {
                    return preLoginFailure(current, uuid, name, null, false, "storing the " + source.name()
                            + " link timed out", address);
                } catch (ExecutionException | RuntimeException e) {
                    return preLoginFailure(current, uuid, name, null, false, "storing the " + source.name()
                            + " link failed: " + describe(e), address);
                }
                if (record != null && record.isLinked()) {
                    now = null; // an own link was made meanwhile: it wins
                }
            }
            external = now;
        }
        records.put(uuid, record, external, address);
        return PreLoginResult.allow();
    }

    /**
     * A5.1.1: the external link source (DiscordSRV) could not answer. Only a player who was seen with a link there
     * before ({@link PlayerRecord#discordSrvId()}) depends on it: under {@code on-storage-failure: DENY} that player
     * is refused with {@code v4-messages.login.discordsrv-unavailable}; under ALLOW they join with only the own
     * link known (unchanged ALLOW meaning). Everyone else joins as not linked through DiscordSRV, so an outage of
     * DiscordSRV no longer locks the whole server.
     */
    private PreLoginResult externalUnusable(Settings current, UUID uuid, String name, PlayerRecord record,
                                            String source, String address) {
        boolean seen = record != null && record.discordSrvId() != null;
        if (!seen) {
            // A7.4 (F1): the fail-open of A5.1.1, said loudly; the connection is marked, so no own link can be made
            // in exactly this window (MainCommand.link, onLinkCommand)
            logger.warning(name + " joins without a Discord check of a possible " + source + " link: " + source
                    + " is not usable and this player was never seen with a " + source + " link (discordsrv-links"
                    + " fails open for such players; self-linking is refused for this connection)");
            records.putExternalUnchecked(uuid, record, address);
            return PreLoginResult.allow();
        }
        if (current.onStorageFailure() == Settings.FailurePolicy.ALLOW) {
            logger.warning(source + " is not usable, so the " + source + " link of " + name + " cannot be checked;"
                    + " on-storage-failure: ALLOW lets the login through without a Discord check");
            records.putExternalUnchecked(uuid, record, address);
            return PreLoginResult.allow();
        }
        logger.warning("Login of " + name + " refused: this player has a " + source + " link, and " + source
                + " is not usable right now (see the " + source + " lines above)");
        return PreLoginResult.deny(messages.get().get(MessageKeys.LOGIN_DISCORDSRV_UNAVAILABLE));
    }

    /**
     * @return the holding kind of an online connection with the same UUID or the same name (case-insensitive: on
     * offline-mode servers each spelling has its own UUID) whose CHALLENGE or LINK_REQUIRED session is still
     * registered (pending, or resolved and not yet released: "has just approved"), else null. LINK_REQUIRED blocks
     * only with a login plugin (the holder passed its password); without one the holder proved nothing and there
     * is no Deny button to end the hold, so blocking would let a name-only attacker lock a required staff name for
     * the whole link window, again and again. Not for AWAITING_LOGIN_PLUGIN for the same reason (spec A3.1
     * decisions, docs/v4-notes/H.md).
     */
    private String concurrentHold(UUID uuid, String name) {
        for (Connection c : connections.values()) {
            boolean same = c.uuid.equals(uuid) || (name != null && name.equalsIgnoreCase(c.name));
            if (!same) {
                continue;
            }
            AuthSession s = c.session;
            // no Bukkit call here (async pre-login thread): onQuit removes the connection of a player who left
            boolean blocking = s != null && isRegistered(s) && (s.kind() == AuthSession.Kind.CHALLENGE
                    || (s.kind() == AuthSession.Kind.LINK_REQUIRED && loginPluginActive));
            if (blocking) {
                return s.kind().name();
            }
        }
        return null;
    }

    private PreLoginResult preLoginFailure(Settings current, UUID uuid, String name, PlayerRecord loaded,
                                           boolean onlyExternalFailed, String why, String address) {
        if (current.onStorageFailure() == Settings.FailurePolicy.ALLOW) {
            logger.warning("Player data of " + name + " could not be loaded (" + why
                    + "); on-storage-failure: ALLOW lets the login through without a Discord check");
            if (onlyExternalFailed) {
                records.put(uuid, loaded, null, address);
            } else {
                records.putFailedOpen(uuid, address);
            }
            return PreLoginResult.allow();
        }
        logger.warning("Login of " + name + " refused: player data could not be loaded (" + why + ")");
        return PreLoginResult.deny(messages.get().get(MessageKeys.LOGIN_STORAGE_UNAVAILABLE));
    }

    private static long remaining(long deadlineNanos) {
        return Math.max(0L, deadlineNanos - System.nanoTime());
    }

    /**
     * {@code PlayerJoinEvent} (always called by {@link JoinListener}, in both modes). Server thread, never waits.
     * The player is in the held set before this returns if they must be held. Rules, in order:
     * <ol>
     *   <li>{@code discord2fa.bypass} → nothing.</li>
     *   <li>Read {@code records.get(uuid)} and remember the entry's {@code token} for this connection (used by
     *       {@link #onQuit}). <b>Absent entry → fail closed:</b> kick with {@code v4-messages.login.storage-unavailable}
     *       (it is never read as "unlinked"; see {@link RecordCache}). A {@code failedOpen} entry → not linked.</li>
     *   <li>Login plugin mode ({@link #isLoginPluginActive()}): if the player is linked, or unlinked with
     *       {@code discord2fa.required}, register an {@code AWAITING_LOGIN_PLUGIN} session (no timeout of its own,
     *       no seat, no texts: the login plugin talks to the player) and start its one-second timer, which polls
     *       {@link #setLoginPluginAuthCheck the auth check}; otherwise nothing. The challenge itself starts in
     *       {@link #onLoginPluginLogin}.</li>
     *   <li>Otherwise: trusted IP ({@code Hashing.hashIp(storage.serverSalt(), ip)}; safe here because a
     *       non-failed-open entry implies the startup barrier, hence {@code init()}, completed) → let in with
     *       {@code messages.auto-verify-success-message}; linked → CHALLENGE; unlinked with {@code discord2fa.required} →
     *       LINK_REQUIRED; else nothing.</li>
     * </ol>
     * Package C: any unexpected exception here kicks the player with {@code v4-messages.login.storage-unavailable} (fail
     * closed) instead of leaving them unheld.
     *
     * @param player joining player
     */
    public void onJoin(Player player) {
        try {
            join(player);
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Discord2FA could not process the join of " + player.getName()
                    + "; the player is kicked (fail closed)", e);
            kickAndHold(null, player, null, MessageKeys.LOGIN_STORAGE_UNAVAILABLE);
        }
    }

    private void join(Player player) {
        UUID id = player.getUniqueId();
        if (!player.isOnline()) {
            // FIX threading-stale-connection-lockout: another plugin kicked the player inside PlayerJoinEvent before
            // this LOWEST handler ran, and the quit already fired. Creating state now would leave a held connection
            // that nothing ever removes (the name refused until restart). Fail-safe in case isOnline() is ever false
            // only during the join event: look again one tick later and hold the player then if online.
            scheduleLateJoin(player);
            return;
        }
        boolean bedrockExempt = !player.hasPermission(PERMISSION_BYPASS) && isBedrockExempt(player);
        if (player.hasPermission(PERMISSION_BYPASS) || bedrockExempt) {
            if (bedrockExempt) {
                logger.fine(player.getName() + " is a Bedrock player exempt by bedrock-policy; not challenged");
            }
            RecordCache.Entry entry = records.get(id).orElse(null);
            if (!bedrockExempt && ((entry != null && entry.isLinked()) || player.hasPermission(PERMISSION_REQUIRED)
                    || player.hasPermission(PERMISSION_ALWAYS_ASK))) {
                // FIX ux-config-docs-bypass-wildcard: bypass overrides required/alwaysask silently otherwise, and a
                // permission plugin's wildcard grant may include it
                logger.info(player.getName() + " skipped the Discord check: discord2fa.bypass (it overrides"
                        + " discord2fa.required and discord2fa.alwaysask; a wildcard permission may grant it)");
            }
            Connection c = new Connection(player, entry == null ? NO_TOKEN : entry.token(), null,
                    normalizedAddress(player), codes.sessionId());
            c.verified = true;
            putConnection(c);
            return;
        }
        Connection existing = connections.get(id);
        Connection c = existing != null && existing.player == player ? existing : openConnection(player);
        if (c == null) {
            return;
        }
        RecordCache.Entry entry = records.get(id).orElse(null);
        if (entry == null) {
            failClosed(player);
            return;
        }
        refreshLastName(player, entry);
        if (loginPluginActive) {
            if (c.session != null || c.waived || c.verified) {
                return; // the login plugin's event was seen before the join event for this connection
            }
            if (entry.isLinked() || player.hasPermission(PERMISSION_REQUIRED)) {
                AuthSession awaiting = AuthSession.builder(codes.sessionId(), AuthSession.Kind.AWAITING_LOGIN_PLUGIN,
                        id, player.getName()).connection(c.nonce).window(clock.millis(), Long.MAX_VALUE).build();
                startHold(c, awaiting);
            }
            return;
        }
        c.inJoinEvent = true; // A6 follow-up: start texts wait for the join broadcast (startBlock)
        try {
            decide(c, entry);
        } finally {
            c.inJoinEvent = false;
        }
    }

    private void scheduleLateJoin(Player player) {
        try {
            scheduler.runLater(() -> {
                Connection now = connections.get(player.getUniqueId());
                if (player.isOnline() && (now == null || now.player != player)) {
                    logger.warning(player.getName() + " was reported offline during the join event but is online;"
                            + " the Discord check starts now");
                    onJoin(player);
                }
            }, 1L);
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not schedule the late join check of " + player.getName(), e);
        }
    }

    /** Reads the cache entry, kicks on absence, creates and registers the connection state. Null if kicked. */
    private Connection openConnection(Player player) {
        RecordCache.Entry entry = records.get(player.getUniqueId()).orElse(null);
        if (entry == null) {
            failClosed(player);
            return null;
        }
        String ipHash = null;
        String ip = normalizedAddress(player);
        String preLoginAddress = entry.address();
        if (ip != null && preLoginAddress != null && !preLoginAddress.equals(ip)) {
            // spec A3.1: two connections of this name passed the pre-login from different addresses. The record
            // data is per UUID (identical for both), and every session is bound to THIS connection's own nonce and
            // address, so continuing is safe; only a failed-open entry (no data) must not be trusted.
            logger.warning("Two connections of " + player.getName() + " passed the pre-login from different"
                    + " addresses; the Discord check is bound to the connection that joined");
            if (entry.failedOpen()) {
                failClosed(player);
                return null;
            }
        }
        if (ip != null && !entry.failedOpen()) {
            try {
                ipHash = Hashing.hashIp(storage.serverSalt(), ip);
            } catch (RuntimeException e) {
                logger.log(Level.FINE, "Server salt unavailable; trusted IP not used for " + player.getName(), e);
            }
        }
        Connection c = new Connection(player, entry.token(), ipHash, ip, codes.sessionId());
        putConnection(c);
        return c;
    }

    private void putConnection(Connection c) {
        Connection old = connections.put(c.player.getUniqueId(), c);
        if (old != null && old != c) {
            // a newer connection of the same UUID replaces an older one whose quit was not seen yet
            safely(() -> seat.stand(old.player));
            cancelTimer(old);
            AuthSession s = old.session;
            old.session = null;
            if (s != null) {
                cancelSession(s);
            }
        }
    }

    private void failClosed(Player player) {
        logger.warning("No pre-login data for " + player.getName()
                + " (pre-login did not run, timed out or the entry expired); the player is kicked (fail closed)");
        Connection c = connections.get(player.getUniqueId());
        kickAndHold(c != null && c.player == player ? c : null, player, null, MessageKeys.LOGIN_STORAGE_UNAVAILABLE);
    }

    private void refreshLastName(Player player, RecordCache.Entry entry) {
        PlayerRecord record = entry.record();
        String name = player.getName();
        if (record == null || !record.hasData() || name == null || name.equals(record.lastName())) {
            return;
        }
        UUID id = player.getUniqueId();
        storage.update(id, name, r -> r.hasData() && !name.equals(r.lastName()) ? r.withLastName(name) : r)
                .whenComplete((stored, error) -> {
                    if (error != null) {
                        logger.log(Level.FINE, "Could not store the new name of " + name, error);
                    } else {
                        mirror(id, stored);
                    }
                });
    }

    /** Trusted IP / CHALLENGE / LINK_REQUIRED / nothing (server thread). Ends an AWAITING hold that is not needed. */
    private void decide(Connection c, RecordCache.Entry entry) {
        decideHold(c, entry);
        showPendingNotice(c, entry); // A7.1.4: "an administrator linked you", once
    }

    private void decideHold(Connection c, RecordCache.Entry entry) {
        Player player = c.player;
        if (entry.isLinked()) {
            warnIfShared(c, entry);
            if (isTrusted(c, entry) && !player.hasPermission(PERMISSION_ALWAYS_ASK)) {
                endAwaiting(c);
                c.verified = true;
                logger.info(player.getName() + " skipped the Discord check: trusted IP");
                messages.get().send(player, MessageKeys.LOGIN_TRUSTED_IP);
                return;
            }
            beginChallenge(c, entry);
        } else if (player.hasPermission(PERMISSION_REQUIRED)) {
            beginLinkRequired(c);
        } else {
            endAwaiting(c);
        }
    }

    /**
     * FIX (security-trusted-ip-nonpublic-address): a trusted IP counts only for a connection with a public address.
     * Behind a TCP tunnel or a proxy without IP forwarding every connection shows the same loopback / private
     * address, so a trusted hash of that address would let any same-name connection skip Discord.
     */
    private boolean isTrusted(Connection c, RecordCache.Entry entry) {
        Settings current = settings.get();
        PlayerRecord record = entry.record();
        return c != null && c.trustable && current.trustedIp().enabled() && c.ipHash != null && record != null
                && record.isIpTrusted(c.ipHash, clock.millis());
    }

    /** One WARNING per start the first time a linked player joins from a shared (non-public) address. */
    private void warnIfShared(Connection c, RecordCache.Entry entry) {
        if (c.trustable || c.address == null || !settings.get().trustedIp().enabled()
                || !sharedAddressWarned.compareAndSet(false, true)) {
            return;
        }
        logger.warning("A linked player joined from a loopback / private address (a TCP tunnel, or a proxy without"
                + " IP forwarding?); trusted IP is not used for such addresses, every login from them is checked on"
                + " Discord. Enable IP forwarding (BungeeCord/Velocity) or the PROXY protocol of your tunnel so the"
                + " server sees the real player address.");
    }

    /**
     * Login plugin entry point (AuthMe {@code LoginEvent}, after password and after session resume; also reached
     * from the auth-check fallback). Server thread. Uses the cache entry read at join (absent → kick with
     * {@code v4-messages.login.storage-unavailable}). Replaces an {@code AWAITING_LOGIN_PLUGIN} session atomically with
     * CHALLENGE / LINK_REQUIRED (player stays held), or ends it ({@code resolve(CANCELLED)}, remove) when the
     * player passes (trusted IP, not linked). Does nothing if a CHALLENGE / LINK_REQUIRED session already exists.
     * Package C: also does nothing once this connection passed (challenge, trusted IP, admin release); an
     * AuthMe re-login after {@code /logout} in the same connection is not challenged again.
     *
     * @param player player who passed the password step
     */
    public void onLoginPluginLogin(Player player) {
        try {
            if (!player.isOnline() || player.hasPermission(PERMISSION_BYPASS)) {
                return;
            }

            UUID id = player.getUniqueId();
            Connection existing = connections.get(id);
            Connection c = existing != null && existing.player == player ? existing : openConnection(player);
            if (c == null) {
                return;
            }
            if (c.waived || c.verified) {
                endAwaiting(c);
                return;
            }
            AuthSession current = c.session;
            if (current != null && isRegistered(current) && (current.kind() == AuthSession.Kind.CHALLENGE
                    || current.kind() == AuthSession.Kind.LINK_REQUIRED)) {
                return;
            }
            RecordCache.Entry entry = records.get(id).orElse(null);
            if (entry == null) {
                failClosed(player);
                return;
            }
            if (c.decidePending) {
                return; // the event and the poll both saw the login: one delayed start is enough
            }
            if (current == null || current.kind() != AuthSession.Kind.AWAITING_LOGIN_PLUGIN || !isRegistered(current)) {
                decide(c, entry); // not frozen by us (no AWAITING hold): nothing to wait for
                return;
            }
            // A5.1.5: AuthMe's own teleport and welcome text come first; the player stays frozen meanwhile
            c.decidePending = true;
            scheduler.runLater(() -> afterLoginPlugin(c), LOGIN_PLUGIN_DELAY_TICKS);
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Discord2FA could not start the check of " + player.getName()
                    + " after the login plugin; the player is kicked (fail closed)", e);
            Connection c = connections.get(player.getUniqueId());
            kickAndHold(c != null && c.player == player ? c : null, player, null, MessageKeys.LOGIN_STORAGE_UNAVAILABLE);
        }
    }

    /** A5.1.5: the delayed part of {@link #onLoginPluginLogin} (server thread). */
    private void afterLoginPlugin(Connection c) {
        c.decidePending = false;
        Player player = c.player;
        try {
            if (connections.get(c.uuid) != c || !player.isOnline()) {
                return;
            }
            if (c.waived || c.verified) {
                endAwaiting(c);
                return;
            }
            AuthSession current = c.session;
            if (current != null && isRegistered(current) && (current.kind() == AuthSession.Kind.CHALLENGE
                    || current.kind() == AuthSession.Kind.LINK_REQUIRED)) {
                return;
            }
            RecordCache.Entry entry = records.get(c.uuid).orElse(null);
            if (entry == null) {
                failClosed(player);
                return;
            }
            c.afterLoginPlugin = true;
            try {
                decide(c, entry);
            } finally {
                c.afterLoginPlugin = false;
            }
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Discord2FA could not start the check of " + player.getName()
                    + " after the login plugin; the player is kicked (fail closed)", e);
            kickAndHold(connections.get(c.uuid) == c ? c : null, player, null, MessageKeys.LOGIN_STORAGE_UNAVAILABLE);
        }
    }

    /**
     * {@code PlayerQuitEvent}: {@link Seat#stand} first, then cancels the session (resolve CANCELLED, stop the
     * timer, resolve the Discord message with {@code v4-messages.discord.cancelled}), drops the link request, forgets
     * "verified this session", and removes the cache entry with {@link RecordCache#remove(UUID, long)} using the
     * token remembered at join (never the unconditional remove: on a duplicate login the new connection's
     * pre-login entry already exists when the old connection quits). All per-connection state keyed by UUID
     * (token, verified flags) is dropped only if it belongs to this connection.
     *
     * @param player quitting player
     */
    public void onQuit(Player player) {
        safely(() -> seat.stand(player));
        AuthSession kickHold = kickHolds.remove(player);
        if (kickHold != null) {
            sessions.remove(kickHold);
        }
        UUID id = player.getUniqueId();
        Connection c = connections.get(id);
        if (c == null || c.player != player) {
            return;
        }
        connections.remove(id, c);
        cancelTimer(c);
        cancelStartBlock(c);
        boolean backupPending = c.backupPending;
        c.backupPending = false;
        AuthSession s = c.session;
        c.session = null;
        if (s != null) {
            if (backupPending && s.discordId() != null) {
                resolveRequest(s, MessageKeys.DISCORD_CANCELLED); // resolved as BACKUP_CODE, so cancel cannot win
            }
            cancelSession(s);
        }
        linkRequests.cancel(id);
        if (c.token != NO_TOKEN) {
            records.remove(id, c.token);
        }
    }

    /**
     * @param player online player
     * @return true if the player would be challenged now (linked by storage or external source, not
     * {@code discord2fa.bypass}, no valid trusted IP); false for unlinked players (LINK_REQUIRED is separate)
     */
    public boolean shouldChallenge(Player player) {
        if (player.hasPermission(PERMISSION_BYPASS)) {
            return false;
        }
        RecordCache.Entry entry = records.get(player.getUniqueId()).orElse(null);
        if (entry == null || !entry.isLinked()) {
            return false;
        }
        Connection c = connections.get(player.getUniqueId());
        return player.hasPermission(PERMISSION_ALWAYS_ASK) || !isTrusted(c != null && c.player == player ? c : null, entry);
    }

    /**
     * Starts a challenge for {@code player} now (server thread), replacing any existing session.
     *
     * @param player online, linked player
     */
    public void begin(Player player) {
        UUID id = player.getUniqueId();
        Connection existing = connections.get(id);
        Connection c = existing != null && existing.player == player ? existing : openConnection(player);
        if (c == null) {
            return;
        }
        RecordCache.Entry entry = records.get(id).orElse(null);
        if (entry == null || !entry.isLinked()) {
            logger.warning("begin(" + player.getName() + ") ignored: the player is not linked");
            return;
        }
        beginChallenge(c, entry);
    }

    /**
     * @param playerId player UUID
     * @return true if the player is held ({@link SessionRegistry#isHeld})
     */
    public boolean isHeld(UUID playerId) {
        return sessions.isHeld(playerId);
    }

    /**
     * @param playerId player UUID
     * @return true if the player is held as LINK_REQUIRED (the only held state in which {@code /discord2fa link} is
     * allowed; see the held-sender rule in {@code MainCommand} and {@link Restrictions})
     */
    public boolean isAwaitingLink(UUID playerId) {
        return sessions.isHeldAs(playerId, AuthSession.Kind.LINK_REQUIRED);
    }

    /**
     * Lock-free like {@link #isHeld} (added by I for D.md request R2, so {@code MainCommand} can answer a held
     * CHALLENGE player and stay silent for an AWAITING_LOGIN_PLUGIN one).
     *
     * @param playerId player UUID
     * @return the kind of the session that holds the player, or empty when the player is not held
     */
    public Optional<AuthSession.Kind> heldKind(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        AuthSession s = sessions.byPlayer(playerId).orElse(null); // one read of the concurrent map
        return s != null && s.kind().holdsPlayer() ? Optional.of(s.kind()) : Optional.<AuthSession.Kind>empty();
    }

    // ------------------------------------------------------------------ holds

    /** Replace a pending check atomically, including when a Discord response was already queued. */
    private boolean refreshApprover(Connection c, AuthSession old) {
        RecordCache.Entry latest = records.get(old.playerId()).orElse(null);
        if (latest == null || !latest.isLinked() || Objects.equals(old.discordId(), latest.effectiveDiscordId())) {
            return false;
        }
        reusableCodes.remove(old.playerId());
        beginChallenge(c, latest);
        return true;
    }

    private void beginChallenge(Connection c, RecordCache.Entry entry) {
        Player player = c.player;
        Settings current = settings.get();
        Settings.Verification verification = current.verification();
        long now = clock.millis();
        PlayerRecord record = entry.record();
        int used = record == null ? 0 : record.attemptsInWindow(now, verification.attemptWindow().toMillis());
        int attempts = verification.maxAttempts() - used;
        // FIX security-attempt-exhaustion-lockout (contract change of spec 5.3.4 / F.md: no kick at begin): the
        // attempt window may have been used up by a stranger who only knows the name. An exhausted window stops
        // code guessing, not the Discord approval the stranger cannot produce: the challenge starts LOCKED (no
        // session code, one attempt for a backup code, Approve button in every mode). on-fail-commands, the admin
        // notice and AuthFailEvent ran when the window was exhausted and do not run again for this connection.
        boolean locked = attempts <= 0;
        if (locked) {
            attempts = 1;
        }
        boolean ready = gateway.isReady();
        // A change of approver cannot release an existing hold, even if the bot just went offline.
        boolean replacingCheck = c.session != null && c.session.kind() == AuthSession.Kind.CHALLENGE;
        if (!ready && !replacingCheck && current.onBotUnavailable() == Settings.FailurePolicy.ALLOW) {
            logger.warning("The Discord bot is unavailable; on-bot-unavailable: ALLOW lets " + player.getName()
                    + " in without a Discord check");
            endAwaiting(c);
            return;
        }
        Settings.Mode mode = locked ? Settings.Mode.BUTTON : verification.mode();
        String code = ready && mode.usesCode() ? challengeCode(player.getUniqueId(), current, now) : null;
        AuthSession session = AuthSession.builder(codes.sessionId(), AuthSession.Kind.CHALLENGE, player.getUniqueId(),
                        player.getName())
                .discordId(entry.effectiveDiscordId())
                .code(code)
                .ipHash(c.ipHash)
                .connection(c.nonce)
                .window(now, now + verification.timeout().toMillis())
                .attempts(attempts)
                .build();
        startHold(c, session);
        c.lockedSession = locked ? session : null;
        // RUNTIME-FINDINGS 5: one INFO line per held login (never a code or a full IP)
        logger.info("Discord check started for " + player.getName() + " ("
                + (ready ? mode.name().toLowerCase(java.util.Locale.ROOT) : "bot unavailable: backup code only")
                + (locked ? "; attempt window used up: code entry locked, Discord approval or a backup code only" : "")
                + ")");
        Messages m = messages.get();
        String seconds = String.valueOf(verification.timeoutSeconds());
        if (!ready) {
            session.setDelivery(DeliveryResult.BOT_UNAVAILABLE);
        }
        final boolean afterLogin = c.afterLoginPlugin;
        final long timeoutSeconds = verification.timeoutSeconds();
        final String startKey = !ready ? MessageKeys.CHALLENGE_BOT_UNAVAILABLE : locked
                ? MessageKeys.CHALLENGE_START_LOCKED : mode == Settings.Mode.CODE ? MessageKeys.CHALLENGE_START_CODE
                : mode == Settings.Mode.BOTH ? MessageKeys.CHALLENGE_START_BOTH : MessageKeys.CHALLENGE_START_BUTTON;
        final boolean approveHint = ready && !locked && mode == Settings.Mode.BOTH;
        // A6 follow-up (22 Nov, evening): inside PlayerJoinEvent the chat lines and the title wait for the server's
        // join broadcast (next tick); the hold, the seat, the timer and the Discord message above / below do not
        startBlock(c, session, () -> {
            Messages texts = messages.get();
            List<String> start = ready ? texts.lines(startKey, "seconds", seconds) : texts.lines(startKey);
            // A6 follow-up: the v4 lines of this block take the indent of the start text (v3 format-1: one space)
            String indent = ChatSpacing.indentOf(start);
            ChatSpacing.begin(player, "hold"); // A6.1: the whole instruction is one block
            if (afterLogin) {
                sendAligned(player, texts, indent, MessageKeys.LOGIN_AFTER_LOGIN_PLUGIN); // A5.1.5: "step 2"
            }
            holdTitle(player, !ready);
            // A6.2: the "/auth <code>" hint of the v3 text is clickable (puts "/auth " in the chat box) where possible
            for (String line : start) {
                ChatSpacing.sendLine(player, line); // commands in it are clickable (CommandMentions)
            }
            if (!ready) {
                countdownLine(c, timeoutSeconds, indent); // A5.1.4: the seconds, also without an action bar
            }
            if (approveHint) {
                sendAligned(player, texts, indent, MessageKeys.LOGIN_APPROVE_HINT); // A5.1.6: Approve works too
            }
        });
        if (!ready) {
            return;
        }
        boolean knownIp = record != null && c.ipHash != null && record.ipHash() != null
                && Hashing.hashEquals(record.ipHash(), c.ipHash);
        deliver(c, session, mode, current, m, seconds, knownIp);
    }

    /** A code kept for reuse ({@code generate-new-code-always: false}, v3). */
    private static final class ReusableCode {
        final String code;
        final Settings.CodeType type;
        final long expiresAt;

        ReusableCode(String code, Settings.CodeType type, long expiresAt) {
            this.code = code;
            this.type = type;
            this.expiresAt = expiresAt;
        }
    }

    /** {@code generate-new-code-always: false} (v3): the last code per player, until it expires or is used up. */
    private final java.util.concurrent.ConcurrentMap<UUID, ReusableCode> reusableCodes =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The session code: v3 {@code code-type} and {@code code-length}; with {@code generate-new-code-always: false}
     * the previous code of the player is used again (v3 behaviour) as long as it is younger than
     * {@code attempt-window-minutes} (security bound, A4 item 5: v3 kept it until the player passed). Cleared on a
     * successful check, a Deny and used-up rights.
     */
    private String challengeCode(UUID id, Settings current, long now) {
        if (!current.generateNewCodeAlways()) {
            ReusableCode r = reusableCodes.get(id);
            if (r != null && r.expiresAt > now && r.type == current.codeType()
                    && r.code.length() == current.codeLength()) {
                return r.code;
            }
        }
        String code;
        switch (current.codeType()) {
            case ALPHANUMERIC:
                code = codes.code(current.codeLength(), CodeGenerator.ALPHANUMERIC_ALPHABET);
                break;
            case ALPHABETIC:
                code = codes.code(current.codeLength(), CodeGenerator.ALPHABETIC_ALPHABET);
                break;
            default:
                code = codes.numericCode(current.codeLength());
        }
        if (current.generateNewCodeAlways()) {
            reusableCodes.remove(id);
        } else {
            if (reusableCodes.size() > 1000) {
                reusableCodes.values().removeIf(r -> r.expiresAt <= now);
            }
            reusableCodes.put(id, new ReusableCode(code, current.codeType(),
                    now + current.verification().attemptWindow().toMillis()));
        }
        return code;
    }

    /** {@code %time%} of the approval message (spec A3.7): server time zone, minutes. */
    private String timeText(long millis) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                .withZone(clock.getZone() == null ? java.time.ZoneId.systemDefault() : clock.getZone())
                .format(java.time.Instant.ofEpochMilli(millis));
    }

    private void deliver(Connection c, AuthSession s, Settings.Mode mode, Settings current, Messages m, String seconds,
                         boolean knownIp) {
        String ipStatus = m.plain(knownIp ? MessageKeys.DISCORD_IP_KNOWN : MessageKeys.DISCORD_IP_NEW);
        String time = timeText(s.createdAtMillis());
        String[] placeholders = {"player", s.playerName(), "ip", c.maskedIp, "server", current.serverName(),
                "seconds", seconds, "code", s.code() == null ? "" : s.code(), "time", time, "ip_status", ipStatus};
        // the channel fallback never carries a code (spec A3.3): the button text without %code%
        String channelText = withDetails(m, MessageKeys.DISCORD_APPROVAL_REQUEST, "player", s.playerName(), "ip",
                c.maskedIp, "server", current.serverName(), "seconds", seconds, "code", "", "time", time, "ip_status",
                ipStatus);
        guard.noteRequest(c.name, guardAddress(c.address)); // FIX security-dm-flood-hit-and-run
        CompletableFuture<DeliveryResult> sent;
        try {
            if (mode == Settings.Mode.CODE) {
                sent = gateway.sendCode(s.discordId(), s.id(), withDetails(m, MessageKeys.DISCORD_CODE_MESSAGE,
                        placeholders));
            } else {
                String key = mode == Settings.Mode.BOTH ? MessageKeys.DISCORD_APPROVAL_REQUEST_WITH_CODE
                        : MessageKeys.DISCORD_APPROVAL_REQUEST;
                sent = gateway.sendApprovalRequest(s.discordId(), s.id(), withDetails(m, key, placeholders),
                        m.plain(MessageKeys.DISCORD_BUTTON_APPROVE), m.plain(MessageKeys.DISCORD_BUTTON_DENY));
            }
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Discord message for " + s.playerName() + " could not be sent", e);
            sent = null;
        }
        if (sent == null) {
            onDelivered(c, s, DeliveryResult.ERROR, channelText);
            return;
        }
        sent.whenComplete((result, error) -> scheduler.runSync(
                () -> onDelivered(c, s, error != null || result == null ? DeliveryResult.ERROR : result, channelText)));
    }

    /**
     * A login DM: the v3-style first text ({@code messages.discord-message} with the code, or the button request),
     * then {@code v4-messages.discord.login-details} on its own line (spec A3.7: server, masked IP, new/known, time;
     * kept under A4 so the owner can still tell which login to approve). An empty text is left out.
     */
    private static String withDetails(Messages m, String key, String... placeholders) {
        String main = m.plain(key, placeholders);
        String details = m.plain(MessageKeys.DISCORD_LOGIN_DETAILS, placeholders);
        if (details.trim().isEmpty()) {
            return main;
        }
        return main.trim().isEmpty() ? details : main + "\n" + details;
    }

    /**
     * Server thread: report a failed delivery to the player, who stays held (spec 5.3.8). For a DM that could not
     * reach the user (no shared server, DMs closed, rate limit, missing access, other error) and a configured
     * {@code fallback-channel-id}, the request is posted there first (spec A3.3); the player hears the
     * reason and where the request went.
     */
    private void onDelivered(Connection c, AuthSession s, DeliveryResult result, String channelText) {
        s.setDelivery(result);
        if (result.isSuccess() || !s.isPending() || !isCurrent(c, s)) {
            return;
        }
        logger.info("Discord message for " + s.playerName() + " not delivered: " + result);
        String channel = settings.get().fallbackChannelId();
        if (channelText != null && !channel.isEmpty() && fallbackApplies(result) && s.discordId() != null) {
            Messages m = messages.get();
            CompletableFuture<DeliveryResult> posted;
            try {
                posted = gateway.sendApprovalToChannel(channel, s.discordId(), s.id(), channelText,
                        m.plain(MessageKeys.DISCORD_BUTTON_APPROVE), m.plain(MessageKeys.DISCORD_BUTTON_DENY));
            } catch (RuntimeException e) {
                posted = CompletableFuture.completedFuture(DeliveryResult.ERROR);
            }
            posted.whenComplete((r, error) -> scheduler.runSync(() -> {
                DeliveryResult outcome = error != null || r == null ? DeliveryResult.ERROR : r;
                if (!s.isPending() || !isCurrent(c, s)) {
                    return;
                }
                if (outcome.isSuccess()) {
                    s.setDelivery(DeliveryResult.SENT);
                    c.channelSession = s;
                } else {
                    logger.info("Fallback channel post for " + s.playerName() + " failed too: " + outcome);
                }
                chat(c, () -> { // A6 follow-up: never before the start block
                    if (!s.isPending() || !isCurrent(c, s)) {
                        return;
                    }
                    Messages now = messages.get();
                    ChatSpacing.begin(c.player, "delivery");
                    String indent = sendDeliveryFailure(now, c.player, result);
                    sendAligned(c.player, now, indent, outcome.isSuccess() ? MessageKeys.DELIVERY_FALLBACK_CHANNEL
                            : MessageKeys.DELIVERY_BACKUP_HINT);
                });
            }));
            return;
        }
        chat(c, () -> { // A6 follow-up: queued behind the start block while it waits for the join broadcast
            if (!s.isPending() || !isCurrent(c, s)) {
                return;
            }
            Messages m = messages.get();
            ChatSpacing.begin(c.player, "delivery"); // A6.1: the report is its own block
            String indent = sendDeliveryFailure(m, c.player, result);
            sendAligned(c.player, m, indent, MessageKeys.DELIVERY_BACKUP_HINT);
        });
    }

    /**
     * A failed Discord message (A4 fix pass M2): the owner's v3 {@code messages.msg-send-failed} first (so a
     * customised or translated text is always shown, as in v3), then the line with the specific reason
     * ({@code v4-messages.delivery.*}) when there is one. Nothing for a success.
     */
    private static String sendDeliveryFailure(Messages m, Player to, DeliveryResult result) {
        String key = MessageKeys.forDelivery(result);
        if (key == null) {
            return "";
        }
        List<String> first = m.lines(MessageKeys.DELIVERY_ERROR);
        String indent = ChatSpacing.indentOf(first); // A6 follow-up: the v4 lines follow the v3 text's indent
        for (String line : first) {
            ChatSpacing.sendLine(to, line);
        }
        if (!MessageKeys.DELIVERY_ERROR.equals(key)) {
            sendAligned(to, m, indent, key);
        }
        return indent;
    }

    /** @return true for DM failures a channel post can work around (not for an unknown user or an offline bot) */
    static boolean fallbackApplies(DeliveryResult result) {
        switch (result) {
            case NO_MUTUAL_GUILD:
            case DMS_CLOSED:
            case RATE_LIMITED:
            case MISSING_ACCESS:
            case ERROR:
                return true;
            default:
                return false;
        }
    }

    private void beginLinkRequired(Connection c) {
        Player player = c.player;
        Settings current = settings.get();
        long now = clock.millis();
        long ttl = current.linking().codeExpiry().toMillis();
        AuthSession session = AuthSession.builder(codes.sessionId(), AuthSession.Kind.LINK_REQUIRED,
                player.getUniqueId(), player.getName()).connection(c.nonce).window(now, now + ttl).build();
        startHold(c, session);
        logger.info(player.getName() + " must link a Discord account (discord2fa.required); held until linked");
        // FIX ux-config-docs-link-required-dead-end: the text follows the state; the hold itself stays (an admin can
        // run /discord2fa add while the player waits)
        String seconds = String.valueOf(ttl / 1000L);
        // A7.3 (LinkPolicy decision point a): a required player is enrolled by an administrator
        final boolean selfService = LinkPolicy.requiredMaySelfLink(current.linking().selfService());
        if (!selfService && waitingAnnounced(player.getName(), now)) {
            // A7.3: the admins who are online hear that someone waits, with [Add] (puts the command in the chat box);
            // at most once per name in WAITING_NOTICE_MILLIS (a reconnecting name never spams them)
            Messages am = messages.get();
            tellOnlineAdmins(null, MessageKeys.ADMIN_ANNOUNCE_WAITING, ChatStyle.button(am, MessageKeys.BUTTON_ADD,
                    am.get(MessageKeys.HELP_HOVER_SUGGEST)).suggest("/discord2fa add " + player.getName()
                    + " "), "player", player.getName());
        }
        startBlock(c, session, () -> { // A6 follow-up: after the join broadcast when started in PlayerJoinEvent
            Messages m = messages.get();
            List<String> start = m.lines(selfService ? MessageKeys.LINK_REQUIRED : MessageKeys.LINK_REQUIRED_ADMIN,
                    "seconds", seconds);
            ChatSpacing.begin(player, "hold");
            for (String line : start) {
                ChatSpacing.sendLine(player, line);
            }
            if (selfService && !gateway.isReady()) {
                sendAligned(player, m, ChatSpacing.indentOf(start), MessageKeys.LINK_BOT_OFFLINE);
            }
        });
    }

    /** A7.3: the waiting notice for one name at most this often. */
    static final long WAITING_NOTICE_MILLIS = 5L * 60_000L;
    private final ConcurrentMap<String, Long> waitingNotices = new ConcurrentHashMap<>();

    /** @return true if the waiting notice for {@code name} may be sent now (and records it) */
    private boolean waitingAnnounced(String name, long now) {
        String key = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (waitingNotices.size() > 1000) {
            waitingNotices.clear();
        }
        Long last = waitingNotices.get(key);
        if (last != null && now - last >= 0 && now - last < WAITING_NOTICE_MILLIS) {
            return false;
        }
        waitingNotices.put(key, now);
        return true;
    }

    // ------------------------------------------------------------------ start block (A6 follow-up, 22 Nov evening)

    /**
     * Sends the chat lines (and the title) of a hold start. Inside {@code PlayerJoinEvent} the server broadcasts
     * "X joined the game" only after every join handler returned, so lines sent there land above that line, glued to
     * it. Started inside the join event, the block therefore waits one tick (the hold, seat, timer and Discord message
     * are all in place already); elsewhere (login plugin, admin, late join) it is sent at once. The deferred block is
     * dropped when the player left, the connection or session changed, or the player passed meanwhile; chat of this
     * connection that comes in between is kept behind it ({@link #chat}), and a release drops it
     * ({@link #cancelStartBlock}).
     */
    private void startBlock(Connection c, AuthSession session, Runnable lines) {
        Runnable guarded = () -> {
            if (connections.get(c.uuid) != c || !c.player.isOnline() || c.verified || c.session != session
                    || !isRegistered(session)) {
                return;
            }
            lines.run();
        };
        if (!c.inJoinEvent) {
            cancelStartBlock(c); // an older start of this connection never shows after a newer one
            guarded.run();
            return;
        }
        boolean scheduled = c.pendingStart != null;
        c.pendingStart = guarded;
        if (c.pendingAfterStart == null) {
            c.pendingAfterStart = new ArrayList<>();
        }
        if (scheduled) {
            return;
        }
        try {
            scheduler.runLater(() -> flushStartBlock(c), 1L);
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not defer the start text of " + c.name + "; sent now", e);
            flushStartBlock(c);
        }
    }

    /**
     * Chat to a connection that must never come before its start block: queued behind a start block that waits for
     * the join broadcast while still inside the join event; after the event the start block is sent first.
     */
    private void chat(Connection c, Runnable lines) {
        if (c.pendingStart != null) {
            if (c.inJoinEvent) {
                c.pendingAfterStart.add(lines);
                return;
            }
            flushStartBlock(c);
        }
        lines.run();
    }

    /** Sends a waiting start block now, then what was queued behind it (server thread; idempotent). */
    private void flushStartBlock(Connection c) {
        Runnable start = c.pendingStart;
        List<Runnable> after = c.pendingAfterStart;
        c.pendingStart = null;
        c.pendingAfterStart = null;
        if (start == null) {
            return;
        }
        safely(start);
        if (after != null) {
            for (Runnable r : after) {
                safely(r);
            }
        }
    }

    /** Drops a waiting start block and what was queued behind it (release, quit). */
    private void cancelStartBlock(Connection c) {
        c.pendingStart = null;
        c.pendingAfterStart = null;
    }

    /** A6 follow-up: sends a message with every line aligned to {@code indent} (commands clickable). */
    private static void sendAligned(Player to, Messages m, String indent, String key, String... placeholders) {
        for (String line : ChatSpacing.align(m.lines(key, placeholders), indent)) {
            ChatSpacing.sendLine(to, line);
        }
    }

    /**
     * Registers a session for the connection and starts its hold in the same tick: vehicle left, seat for the seated
     * kinds, command list refreshed, timer started.
     */
    private void startHold(Connection c, AuthSession session) {
        Player player = c.player;
        Optional<AuthSession> replaced = sessions.register(session);
        cancelTimer(c);
        c.session = session;
        c.countdownVisibleUntil = 0L;
        c.lastShown = -1L;
        c.backupPending = false;
        if (replaced.isPresent() && replaced.get() != session) {
            AuthSession old = replaced.get();
            if (old.discordId() != null && old.resolution().orElse(null) == AuthSession.Resolution.CANCELLED) {
                resolveRequest(old, MessageKeys.DISCORD_CANCELLED);
            }
        }
        if (session.kind().holdsPlayer()) {
            leaveForeignVehicle(player);
        }
        if (isSeatedKind(session.kind())) {
            safely(() -> seat.sit(player));
        }
        if (session.kind().holdsPlayer()) {
            safely(() -> platform.refreshCommands(player));
        }
        c.plan = planFor(session);
        Scheduler.Task[] self = new Scheduler.Task[1];
        self[0] = scheduler.runTimer(() -> tick(c, session, self[0]), 20L, 20L);
        c.timer = self[0];
        if (isSeatedKind(session.kind())) {
            actionBar(c, session, session.secondsLeft(clock.millis()));
        }
    }

    private void leaveForeignVehicle(Player player) {
        try {
            if (seat.removeUntrackedSeat(player)) {
                return; // a leftover stand of ours (crash restore), removed instead of left in the world
            }
            if (player.isInsideVehicle()) {
                Entity vehicle = player.getVehicle();
                if (vehicle == null || !seat.isSeat(vehicle)) {
                    player.leaveVehicle();
                }
            }
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not take " + player.getName() + " out of a vehicle", e);
        }
    }

    /** The one-second timer of a holding session (server thread). */
    private void tick(Connection c, AuthSession s, Scheduler.Task self) {
        if (c.session != s || !isRegistered(s) || !c.player.isOnline()) {
            // stale timer: session replaced or ended, or the player is gone
            if (self != null) {
                self.cancel();
            }
            if (c.timer == self) {
                c.timer = null;
            }
            if (!c.player.isOnline() && connections.get(c.uuid) == c) {
                // FIX threading-stale-connection-lockout: the quit of this connection was never seen (or came before
                // its join handler); run the quit cleanup now, so the session, the DM and the name are freed
                logger.fine("Missed quit of " + c.name + " cleaned up");
                onQuit(c.player);
            }
            return;
        }
        long now = clock.millis();
        if (s.kind() == AuthSession.Kind.AWAITING_LOGIN_PLUGIN) {
            Predicate<Player> check = loginPluginAuthCheck;
            boolean done = false;
            try {
                done = s.isPending() && check != null && check.test(c.player);
            } catch (RuntimeException e) {
                logger.log(Level.FINE, "Login plugin auth check failed for " + c.player.getName(), e);
            }
            if (done) {
                onLoginPluginLogin(c.player);
            }
            return;
        }
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM) {
            if (s.expireIfDue(now)) {
                boolean backup = isBackupConfirm(s);
                resolveRequest(s, MessageKeys.DISCORD_EXPIRED);
                confirmationNotGiven(c, s, backup);
            }
            return;
        }
        if (!s.isPending()) {
            if (c.backupPending && now >= c.backupDeadline) {
                backupFailed(c, s, "no answer from storage before the deadline");
            }
            return;
        }
        long left = s.secondsLeft(now);
        if (left <= 0) {
            if (s.expireIfDue(now)) {
                timedOut(c, s, true);
            }
            return;
        }
        if (left != c.lastShown) {
            long previous = c.lastShown;
            c.lastShown = left;
            ReminderPlan.Line line = ReminderPlan.due(c.plan, left, previous); // A6.3: style, interval, bar
            if (line != null) {
                remind(c, s, left, line);
            }
            actionBar(c, s, left);
        }
    }

    /**
     * A5.1.4: a reminder is due on a reminder second, and also when the timer ran late and the shown countdown
     * jumped over one (seen in the labs: 11 → 9 under load), so the 10 s / 5 s reminders are not lost. One reminder
     * per tick at most.
     *
     * @param left     seconds left now
     * @param previous seconds shown at the previous tick, -1 before the first
     * @param total    seconds of the whole hold
     */
    static boolean reminderDue(long left, long previous, long total) {
        if (AuthSession.shouldRemind(left, total)) {
            return true;
        }
        for (long skipped = left + 1; previous > 0 && skipped < previous; skipped++) {
            if (AuthSession.shouldRemind(skipped, total)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A6.3: the reminder plan of a hold: {@code reminder-style}, {@code reminder-interval-seconds}, whether an action
     * bar shows the seconds, and the length of the hold ({@link ReminderPlan}).
     */
    private java.util.NavigableMap<Long, ReminderPlan.Line> planFor(AuthSession session) {
        if (!session.kind().holdsPlayer() || session.kind() == AuthSession.Kind.AWAITING_LOGIN_PLUGIN) {
            return java.util.Collections.emptyNavigableMap();
        }
        Settings.Presentation p = settings.get().presentation();
        long total = Math.max(1L, (session.expiresAtMillis() - session.createdAtMillis() + 999L) / 1000L);
        boolean bar = hasActionBar(session.kind() == AuthSession.Kind.LINK_REQUIRED
                ? MessageKeys.LINK_COUNTDOWN_BAR : MessageKeys.CHALLENGE_COUNTDOWN_BAR);
        return ReminderPlan.plan(p.reminderStyle() == Settings.ReminderStyle.V3, bar, p.reminderIntervalSeconds(),
                total);
    }

    /** @return true when the action bar shows the seconds (the API exists and the owner did not empty the text) */
    private boolean hasActionBar(String barKey) {
        return platform.has(io.github.eylexlive.discord2fa.compat.Capability.ACTION_BAR)
                && !messages.get().get(barKey, "seconds", "1").isEmpty();
    }

    /**
     * One chat reminder of a holding session (server thread); its own block (A6.1).
     * <ul>
     *   <li>LINK_REQUIRED: {@code v4-messages.link.countdown} (one line with the seconds).</li>
     *   <li>{@link ReminderPlan.Line#LAST}: {@code v4-messages.login.countdown-short}, one line (A5.1.4).</li>
     *   <li>{@link ReminderPlan.Line#SHORT} (COMPACT, A6.3): one short line that follows the state
     *       ({@link #compactReminderKey}) and carries the seconds.</li>
     *   <li>{@link ReminderPlan.Line#FULL} (V3): a code was sent and nothing went wrong: the v3
     *       {@code auth-message.format-2} (it carries the seconds); otherwise the text of the state (A4 fix pass L2;
     *       A5.1.6: never "we sent" after a failed DM): bot offline, locked, the failure reason of the DM, the fallback
     *       channel, or the button text; plus the short countdown line where no action bar shows the seconds.</li>
     * </ul>
     * The {@code /auth <code>} hints are clickable where the player can click (A6.2).
     */
    private void remind(Connection c, AuthSession s, long left, ReminderPlan.Line line) {
        Messages m = messages.get();
        Player player = c.player;
        flushStartBlock(c); // A6 follow-up: a reminder never comes before the start block
        ChatSpacing.begin(player, "reminder");
        if (s.kind() == AuthSession.Kind.LINK_REQUIRED) {
            m.send(player, MessageKeys.LINK_COUNTDOWN, "seconds", String.valueOf(left));
            return;
        }
        if (line == ReminderPlan.Line.LAST) {
            m.send(player, MessageKeys.CHALLENGE_COUNTDOWN_SHORT, "seconds", secondsText(left));
            return;
        }
        Object stored = s.delivery();
        DeliveryResult delivery = stored instanceof DeliveryResult ? (DeliveryResult) stored : null;
        boolean failed = delivery != null && !delivery.isSuccess();
        if (line == ReminderPlan.Line.SHORT) {
            ChatStyle.sendWithAuthHint(player, m, compactReminderKey(c, s, delivery, failed), "seconds",
                    secondsText(left));
            return;
        }
        if (s.code() != null && !failed && c.channelSession != s) {
            // v3 auth-message.format-2: %seconds% is "N seconds" / "1 second" (legacy-v3 getAuthMessage)
            ChatStyle.sendWithAuthHint(player, m, MessageKeys.CHALLENGE_COUNTDOWN, "seconds", secondsText(left));
            return;
        }
        // A6 follow-up: the lines after the state's text (backup hint, countdown) take its indent
        List<String> main;
        if (DeliveryResult.BOT_UNAVAILABLE.equals(delivery)) {
            main = m.lines(MessageKeys.CHALLENGE_BOT_UNAVAILABLE, "seconds", String.valueOf(left));
        } else if (c.lockedSession == s) {
            main = m.lines(MessageKeys.CHALLENGE_START_LOCKED, "seconds", String.valueOf(left));
        } else if (failed) {
            String reason = MessageKeys.forDelivery(delivery);
            main = reason == null ? Collections.<String>emptyList() : m.lines(reason);
        } else if (c.channelSession == s) {
            main = m.lines(MessageKeys.DELIVERY_FALLBACK_CHANNEL);
        } else {
            main = m.lines(MessageKeys.CHALLENGE_START_BUTTON, "seconds", String.valueOf(left));
        }
        String indent = ChatSpacing.indentOf(main);
        for (String text : main) {
            ChatSpacing.sendLine(player, text);
        }
        if (failed && !DeliveryResult.BOT_UNAVAILABLE.equals(delivery) && c.lockedSession != s) {
            sendAligned(player, m, indent, MessageKeys.DELIVERY_BACKUP_HINT);
        }
        countdownLine(c, left, indent);
    }

    /**
     * A6.3: the COMPACT reminder line of the current state: bot offline or a failed DM → backup code; locked →
     * Approve or a backup code; request in the fallback channel → that channel; otherwise by mode (code, both,
     * button).
     */
    private String compactReminderKey(Connection c, AuthSession s, DeliveryResult delivery, boolean failed) {
        if (DeliveryResult.BOT_UNAVAILABLE.equals(delivery)) {
            return MessageKeys.LOGIN_REMINDER_BACKUP;
        }
        if (c.lockedSession == s) {
            return MessageKeys.LOGIN_REMINDER_LOCKED;
        }
        if (c.channelSession == s) {
            return MessageKeys.LOGIN_REMINDER_CHANNEL;
        }
        if (failed) {
            return MessageKeys.LOGIN_REMINDER_BACKUP;
        }
        if (s.code() == null) {
            return MessageKeys.LOGIN_REMINDER;
        }
        return settings.get().verification().mode() == Settings.Mode.CODE ? MessageKeys.LOGIN_REMINDER_CODE
                : MessageKeys.LOGIN_REMINDER_BOTH;
    }

    /**
     * A5.1.4: the short countdown line, only where no action bar shows the seconds (no action bar API, as on 1.8.8,
     * or the owner emptied {@code v4-messages.login.countdown-bar}).
     */
    private void countdownLine(Connection c, long left, String indent) {
        if (!hasActionBar(MessageKeys.CHALLENGE_COUNTDOWN_BAR)) {
            // A6 follow-up: aligned to the text it follows in the same block
            sendAligned(c.player, messages.get(), indent, MessageKeys.CHALLENGE_COUNTDOWN_SHORT, "seconds",
                    secondsText(left));
        }
    }

    /** v3 wording of {@code %seconds%} in {@code auth-message.format-2}: "N seconds" / "1 second". */
    private static String secondsText(long left) {
        return left + " second" + (left == 1 ? "" : "s");
    }

    private void actionBar(Connection c, AuthSession s, long seconds) {
        String text = messages.get().get(s.kind() == AuthSession.Kind.LINK_REQUIRED
                ? MessageKeys.LINK_COUNTDOWN_BAR : MessageKeys.CHALLENGE_COUNTDOWN_BAR, "seconds", String.valueOf(seconds));
        c.countdownVisibleUntil = 0L;
        if (!text.isEmpty() && platform.has(io.github.eylexlive.discord2fa.compat.Capability.ACTION_BAR)) {
            safely(() -> {
                if (platform.sendActionBar(c.player, text)) {
                    // The client fades a single action bar after 60 ticks. Never clear an expired countdown.
                    c.countdownVisibleUntil = clock.millis() + 3000L;
                }
            });
        }
    }

    // ------------------------------------------------------------------ outcomes (server thread)

    /** Success: stand up, end the hold, then messages, storage, event, notifications. */
    private void release(Connection c, AuthSession s, AuthCompleteEvent.Method method, String messageKey,
                         String... placeholders) {
        release(c, s, method, false, messageKey, placeholders);
    }

    /**
     * @param wasLinked true when the player counts as linked for the event although the cache says otherwise (the
     *                  {@link #unlink} of a held player: the AuthService contract gives that release the ADMIN event)
     */
    private void release(Connection c, AuthSession s, AuthCompleteEvent.Method method, boolean wasLinked,
                         String messageKey, String... placeholders) {
        Player player = c.player;
        boolean proven = method == AuthCompleteEvent.Method.BUTTON || method == AuthCompleteEvent.Method.CODE
                || method == AuthCompleteEvent.Method.BACKUP_CODE;
        if (proven && !bound(c, s)) {
            // spec A3.1: an approval / code belongs to the connection (nonce + address) that was challenged; it
            // never releases another one. Unreachable through the normal paths (connectionOf / isCurrent check the
            // nonce); this is the last line.
            logger.severe("A Discord approval for " + s.playerName() + " does not belong to the connection that is"
                    + " online now (nonce or address differs); the player is kicked instead of released");
            safely(() -> seat.stand(player));
            cancelTimer(c);
            c.backupPending = false;
            kickAndHold(c, player, s, MessageKeys.LOGIN_STORAGE_UNAVAILABLE);
            return;
        }
        if (proven && refreshApprover(c, s)) {
            return;
        }
        safely(() -> seat.stand(player));
        cancelTimer(c);
        c.backupPending = false;
        // Clear before other plugins receive AuthCompleteEvent and may display their own action bars.
        if (c.session == s && clock.millis() < c.countdownVisibleUntil && player.isOnline()) {
            c.countdownVisibleUntil = 0L;
            safely(() -> platform.sendActionBar(player, ""));
        }
        removeSession(c, s);
        c.verified = true;
        if (method != null) {
            logger.info(player.getName() + " passed the Discord check ("
                    + method.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ') + ")");
        }
        if (method == AuthCompleteEvent.Method.BUTTON || method == AuthCompleteEvent.Method.CODE
                || method == AuthCompleteEvent.Method.BACKUP_CODE) {
            c.fresh = true;
            guard.noteSuccess(c.name, guardAddress(c.address));
        }
        if (proven) {
            reusableCodes.remove(player.getUniqueId());
        }
        Messages m = messages.get();
        cancelStartBlock(c); // A6 follow-up: passed before the start text was shown: the success text alone
        ChatSpacing.begin(player, "success"); // A6.1: the result is its own block
        if (messageKey != null) {
            m.send(player, messageKey, placeholders);
        }
        if (proven) {
            successFeedback(player); // A6.4: title and sound where the server has them
        }
        RecordCache.Entry entry = records.get(player.getUniqueId()).orElse(null);
        boolean linked = wasLinked || (entry != null && entry.isLinked());
        if (method == null || !linked) {
            return;
        }
        storeSuccess(player.getUniqueId(), player.getName(), method == AuthCompleteEvent.Method.ADMIN ? null : s.ipHash(),
                c.trustable && !player.hasPermission(PERMISSION_ALWAYS_ASK));
        fire(new AuthCompleteEvent(player, method));
        Settings current = settings.get();
        if (current.notifications().verified()) {
            notifyAdmins(current, m.plain(MessageKeys.DISCORD_ADMIN_VERIFIED, "player", player.getName(),
                    "ip", c.maskedIp, "method", m.plain(MessageKeys.forMethod(method))));
        }
        PlayerRecord record = entry == null ? null : entry.record();
        if (method != AuthCompleteEvent.Method.ADMIN && entry != null
                && entry.linkSource() == RecordCache.LinkSource.STORAGE && record != null
                && record.backupHashes().isEmpty() && player.isOnline()) {
            // A6.1 / A6.2: its own block, with a [Get backup codes] button where the player can click
            ChatSpacing.begin(player, "notice");
            ChatStyle.sendPrompt(player, m, MessageKeys.BACKUP_NO_CODES_NOTICE, MessageKeys.BACKUP_NO_CODES_NOTICE_CLICK,
                    new Clickable.Part[] {getBackupCodesButton(m)});
        }
    }

    /**
     * One write after a success: attempt counter reset and (unless admin release) the IP hash of the CHALLENGED
     * connection (spec A3.1/A3.4: bound to UUID + that hash + expiry). With {@code auto-verification} and without
     * {@code discord2fa.alwaysask} it is trusted for {@code auto-verification-hours}; otherwise it is stored already
     * expired ("known, not trusted"), only so the next approval message can say whether the IP is new (A3.7).
     */
    private void storeSuccess(UUID id, String name, String ipHash, boolean mayTrust) {
        Settings current = settings.get();
        long now = clock.millis();
        long until = current.trustedIp().enabled() && mayTrust ? now + current.trustedIp().duration().toMillis() : now;
        storage.update(id, name, r -> {
            PlayerRecord next = r;
            if (next.failedAttempts() > 0) {
                next = next.withAttemptsReset();
            }
            if (ipHash != null) {
                next = next.withTrustedIp(ipHash, until);
            }
            return next;
        }).whenComplete((stored, error) -> {
            if (error != null) {
                logger.log(Level.WARNING, "Could not store the verification result of " + name, error);
            } else {
                mirror(id, stored);
            }
        });
    }

    /** Failure that kicks: stand up, event, on-fail commands, notification, kick, end the hold. */
    private void failAndKick(Connection c, AuthSession s, AuthFailEvent.Reason reason, String kickKey) {
        failAndKick(c, s, reason, kickKey, true);
    }

    /**
     * @param consequences false for the exhaustion of a LOCKED challenge (window already used up): the kick only;
     *                     no event, no on-fail-commands, no admin notice (they ran when the window was exhausted)
     */
    private void failAndKick(Connection c, AuthSession s, AuthFailEvent.Reason reason, String kickKey,
                             boolean consequences) {
        Player player = c.player;
        safely(() -> seat.stand(player));
        cancelTimer(c);
        c.backupPending = false;
        Settings current = settings.get();
        Messages m = messages.get();
        logger.info(player.getName() + " failed the Discord check: " + failureText(reason, kickKey)
                + (consequences ? "" : " (attempt window already used up; on-fail-commands not run again)"));
        if (reason != null) {
            reusableCodes.remove(player.getUniqueId());
        }
        if (reason != null && consequences) {
            fire(new AuthFailEvent(player, reason));
        }
        if (reason == AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED && consequences) {
            runFailCommands(player, c.address, current);
            if (current.notifications().attemptsExhausted()) {
                notifyAdmins(current, m.plain(MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED, "player", player.getName(),
                        "ip", c.maskedIp));
            }
        }
        kickAndHold(c, player, s, kickKey);
    }

    private static String failureText(AuthFailEvent.Reason reason, String kickKey) {
        if (reason == AuthFailEvent.Reason.DENIED) {
            return "denied in Discord";
        }
        if (reason == AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED) {
            return "too many wrong codes";
        }
        if (MessageKeys.CHALLENGE_TIMEOUT_KICK.equals(kickKey) || MessageKeys.LINK_REQUIRED_KICK.equals(kickKey)
                || MessageKeys.LINK_REQUIRED_KICK_ADMIN.equals(kickKey)) {
            return "timed out";
        }
        if (MessageKeys.CHALLENGE_BACKUP_FAILED_KICK.equals(kickKey)) {
            return "backup code could not be confirmed";
        }
        if (MessageKeys.LINK_NOT_ME_KICK.equals(kickKey)) {
            return "the linked Discord account says it is not this player (link removed)";
        }
        return "kicked";
    }

    /** Timeout (timer or an expired click). The click already edited the DM; the timer resolves it here. */
    private void timedOut(Connection c, AuthSession s, boolean editDiscordMessage) {
        if (editDiscordMessage && s.discordId() != null) {
            resolveRequest(s, MessageKeys.DISCORD_EXPIRED);
        }
        String kick = MessageKeys.CHALLENGE_TIMEOUT_KICK;
        if (s.kind() == AuthSession.Kind.LINK_REQUIRED) {
            kick = LinkPolicy.requiredMaySelfLink(settings.get().linking().selfService()) ? MessageKeys.LINK_REQUIRED_KICK
                    : MessageKeys.LINK_REQUIRED_KICK_ADMIN;
        }
        failAndKick(c, s, null, kick);
    }

    private void backupFailed(Connection c, AuthSession s, String why) {
        logger.warning("A backup code of " + s.playerName() + " matched but could not be consumed (" + why
                + "); the player is kicked");
        resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
        failAndKick(c, s, null, MessageKeys.CHALLENGE_BACKUP_FAILED_KICK);
    }

    /**
     * {@code rights-reached-console-command}: {@code %player%} and (FIX) {@code %ip%}, the address of the connection
     * that typed the codes, under the same rule as {@link #runDenyCommands} (a command using {@code %ip%} runs only
     * for a public IP literal). On a server without a login plugin and without online mode, {@code %player%} names the
     * account a stranger used, i.e. it punishes the owner; the config comment says so and suggests {@code %ip%}.
     */
    private void runFailCommands(Player player, String address, Settings current) {
        List<String> commands = current.verification().onFailCommands();
        if (commands.isEmpty()) {
            return;
        }
        String name = player.getName();
        if (!isCommandSafeName(name)) {
            logger.warning("rights-reached-console-command skipped: the player name contains characters that are not"
                    + " allowed in a command argument");
            return;
        }
        boolean ipUsable = address != null && IpAddresses.isCommandSafeLiteral(address) && isPublicAddress(address);
        for (String template : commands) {
            if (template.contains("%ip%") && !ipUsable) {
                logger.warning("A rights-reached-console-command entry uses %ip% but the address is not usable (not a"
                        + " plain IP, or a loopback / private address such as a proxy's without IP forwarding);"
                        + " that command was skipped");
                continue;
            }
            String command = Placeholders.apply(template, "player", name, "ip",
                    ipUsable ? IpAddresses.normalize(address) : "").trim();
            while (command.startsWith("/")) {
                command = command.substring(1);
            }
            if (command.isEmpty()) {
                continue;
            }
            try {
                server.dispatchCommand(server.getConsoleSender(), command);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "An on-fail command failed (" + e.getClass().getSimpleName() + ")");
            }
        }
    }

    /**
     * {@code denied-console-commands} (spec A3.7): console commands after a Deny click, with {@code %player%}
     * and {@code %ip%} (clear-text address of the denied connection). The name must pass
     * {@link #isCommandSafeName}; a command that uses {@code %ip%} runs only when the address is a plain IP literal
     * ({@link IpAddresses#isCommandSafeLiteral}); otherwise that command is skipped with a warning. The command line
     * is never logged (it may carry the clear IP).
     */
    private void runDenyCommands(String name, String address, Settings current) {
        List<String> commands = current.verification().onDenyCommands();
        if (commands.isEmpty()) {
            return;
        }
        if (!isCommandSafeName(name)) {
            logger.warning("denied-console-commands skipped: the player name contains characters that are not"
                    + " allowed in a command argument");
            return;
        }
        boolean ipUsable = address != null && IpAddresses.isCommandSafeLiteral(address) && isPublicAddress(address);
        for (String template : commands) {
            if (template.contains("%ip%") && !ipUsable) {
                logger.warning("A denied-console-commands entry uses %ip% but the address of the denied login is"
                        + " not usable (player already gone, not a plain IP, or a loopback / private address such as"
                        + " a proxy's without IP forwarding); that command was skipped");
                continue;
            }
            String command = Placeholders.apply(template, "player", name, "ip",
                    ipUsable ? IpAddresses.normalize(address) : "").trim();
            while (command.startsWith("/")) {
                command = command.substring(1);
            }
            if (command.isEmpty()) {
                continue;
            }
            try {
                server.dispatchCommand(server.getConsoleSender(), command);
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "An on-deny command failed (" + e.getClass().getSimpleName() + ")");
            }
        }
    }

    /**
     * @return false for loopback, private (site-local), link-local, wildcard, carrier-grade NAT (100.64.0.0/10) and
     * IPv6 unique-local (fc00::/7) addresses: on a backend without IP forwarding every player has the proxy's
     * address, and banning or trusting it would ban or trust everyone. Literals only (anything else is not public),
     * so no DNS lookup happens.
     */
    /** @return the normalised address when it is public ({@link #isPublicAddress}), else null (never refused) */
    static String guardAddress(String address) {
        return address != null && isPublicAddress(address) ? IpAddresses.normalize(address) : null;
    }

    static boolean isPublicAddress(String literal) {
        if (literal == null || !IpAddresses.isCommandSafeLiteral(literal)) {
            return false; // never a host name: no DNS lookup
        }
        try {
            java.net.InetAddress a = java.net.InetAddress.getByName(IpAddresses.normalize(literal));
            if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()) {
                return false;
            }
            byte[] b = a.getAddress();
            if (b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64) {
                return false; // 100.64.0.0/10 carrier-grade NAT: one address for many subscribers
            }
            if (b.length == 16 && (b[0] & 0xFE) == 0xFC) {
                return false; // fc00::/7 IPv6 unique-local
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * @param name server-provided player name
     * @return true if it can be pasted into a console command as one argument: 1..32 characters out of
     * {@code [A-Za-z0-9_.-]} (Java names, plus the dot that Bedrock bridges commonly prefix)
     */
    static boolean isCommandSafeName(String name) {
        if (name == null || name.isEmpty() || name.length() > 32) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '.' || ch == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code /auth <code>} (server thread): session code, else backup code, else one attempt consumed; sends
     * every result message itself ({@code challenge.*}). Players without a pending CHALLENGE get
     * {@code messages.auth-command.already-verified-message}. {@code CORRECT_BACKUP}: keep the player held, call
     * {@code storage.consumeBackupHash(uuid, matchedHash)}, release only when it yields true (then mirror the
     * stored record into the cache); on false or failure kick with {@code v4-messages.login.backup-failed-kick} and log
     * without the code.
     *
     * @param player the player
     * @param input  the code as typed (non-blank; the command shows usage for blank input)
     */
    public void submitCode(Player player, String input) {
        UUID id = player.getUniqueId();
        Messages m = messages.get();
        Connection c = connections.get(id);
        if (c != null && c.player == player) {
            flushStartBlock(c); // A6 follow-up: the answer never comes before the start text
        }
        ChatSpacing.begin(player, "auth"); // A6.1: the answer to /auth is its own block
        AuthSession s = c == null || c.player != player ? null : c.session;
        if (s == null || s.kind() != AuthSession.Kind.CHALLENGE || !isRegistered(s)) {
            m.send(player, noPendingKey(id));
            return;
        }
        RecordCache.Entry entry = records.get(id).orElse(null);
        PlayerRecord record = entry == null ? null : entry.record();
        List<String> hashes = record == null ? Collections.<String>emptyList() : record.backupHashes();
        long now = clock.millis();
        AuthSession.CodeResult result = s.submitCode(input, hashes, saltOrNull(), now);
        Settings current = settings.get();
        switch (result.outcome()) {
            case CORRECT_CODE:
                resolveRequest(s, MessageKeys.DISCORD_VERIFIED_IN_GAME);
                release(c, s, AuthCompleteEvent.Method.CODE, MessageKeys.CHALLENGE_CODE_ACCEPTED);
                break;
            case CORRECT_BACKUP:
                consumeBackup(c, s, result.matchedBackupHash(), hashes.size() - 1);
                break;
            case WRONG:
                persistFailure(id, player.getName(), now, current);
                m.send(player, MessageKeys.CHALLENGE_WRONG_CODE, "attempts", String.valueOf(result.attemptsLeft()));
                wrongCodeFeedback(player); // A6.4
                if (current.notifications().wrongCode()) {
                    notifyAdmins(current, m.plain(MessageKeys.DISCORD_ADMIN_WRONG_CODE, "player", player.getName(),
                            "attempts", String.valueOf(result.attemptsLeft())));
                }
                break;
            case EXHAUSTED:
                boolean locked = c.lockedSession == s;
                if (!locked) {
                    persistFailure(id, player.getName(), now, current);
                }
                resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
                failAndKick(c, s, AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED, MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK,
                        !locked);
                break;
            case EXPIRED:
                timedOut(c, s, true);
                break;
            case NOT_PENDING:
            case NOT_APPLICABLE:
            default:
                m.send(player, noPendingKey(id));
                break;
        }
    }

    /**
     * A5.1.6: {@code /auth} with nothing to answer. A player without Discord 2FA hears that (the v3 "already
     * verified" text is wrong for them); a linked player gets the v3 text.
     */
    private String noPendingKey(UUID id) {
        RecordCache.Entry entry = records.get(id).orElse(null);
        return entry != null && !entry.failedOpen() && !entry.isLinked() ? MessageKeys.LOGIN_NOTHING_TO_VERIFY
                : MessageKeys.CHALLENGE_NO_PENDING;
    }

    private void consumeBackup(Connection c, AuthSession s, String hash, int left) {
        c.backupPending = true;
        c.backupDeadline = Math.max(s.expiresAtMillis(), clock.millis() + BACKUP_CONSUME_GRACE_MILLIS);
        UUID id = s.playerId();
        CompletableFuture<Boolean> consumed;
        try {
            consumed = storage.consumeBackupHash(id, hash);
        } catch (RuntimeException e) {
            consumed = io.github.eylexlive.discord2fa.core.Java8.failedFuture(e);
        }
        consumed.whenComplete((ok, error) -> {
            if (error == null && Boolean.TRUE.equals(ok)) {
                records.get(id).ifPresent(e -> {
                    if (e.record() != null) {
                        records.updateRecord(id, e.record().withoutBackupHash(hash));
                    }
                });
            }
            scheduler.runSync(() -> {
                boolean current = c.backupPending && isCurrent(c, s);
                if (!current) {
                    if (error == null && Boolean.TRUE.equals(ok) && isRegistered(s)) {
                        // player gone or kicked meanwhile: the code is used up, the request is no longer active
                        resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
                    }
                    return;
                }
                c.backupPending = false;
                if (error == null && Boolean.TRUE.equals(ok)) {
                    resolveRequest(s, MessageKeys.DISCORD_VERIFIED_IN_GAME);
                    release(c, s, AuthCompleteEvent.Method.BACKUP_CODE, MessageKeys.CHALLENGE_BACKUP_ACCEPTED,
                            "count", String.valueOf(Math.max(0, left)));
                    if (left > 0 && c.player.isOnline()) {
                        // A5.2.2: how many are left (at 0 the no-backup-codes notice of release() speaks)
                        messages.get().send(c.player, MessageKeys.LOGIN_BACKUP_CODES_LEFT, "count",
                                String.valueOf(left));
                    }
                } else {
                    backupFailed(c, s, error != null ? describe(error) : "already used or replaced");
                }
            });
        });
    }

    private void persistFailure(UUID id, String name, long now, Settings current) {
        long window = current.verification().attemptWindow().toMillis();
        storage.update(id, name, r -> r.withFailedAttempt(now, window)).whenComplete((stored, error) -> {
            if (error != null) {
                logger.log(Level.WARNING, "Could not store a failed attempt of " + name, error);
            } else {
                mirror(id, stored);
            }
        });
    }

    /**
     * {@code /discord2fa release <player>} (server thread): resolves ADMIN_RELEASE, releases, fires
     * {@code AuthCompleteEvent(ADMIN)}, notifies admins. For a CHALLENGE or LINK_REQUIRED target this ends the
     * hold. For an AWAITING_LOGIN_PLUGIN target the Discord step is waived for this connection: the session ends
     * and a later {@link #onLoginPluginLogin} (or the auth-check poll) does not start a challenge; it counts as
     * "verified this session" but not as a fresh challenge, like every admin release. The login plugin's own
     * password step is not affected. Package C: the event and the notification only for linked players (the event
     * is never fired for players without a link).
     *
     * @param target held player
     * @param by     command sender (for the log line)
     * @return true if the player was held and is now released
     */
    public boolean adminRelease(Player target, CommandSender by) {
        UUID id = target.getUniqueId();
        AuthSession s = sessions.byPlayer(id).orElse(null);
        if (s == null || !s.kind().holdsPlayer()) {
            return false;
        }
        Connection c = connections.get(id);
        if (!s.resolve(AuthSession.Resolution.ADMIN_RELEASE)) {
            // already resolved: e.g. a matched backup code is being consumed (fail-closed rule) or a click won
            return false;
        }
        logger.info((by == null ? "?" : by.getName()) + " released " + target.getName() + " from verification");
        if (c == null || c.player != target) {
            sessions.remove(s);
            safely(() -> seat.stand(target));
            safely(() -> platform.refreshCommands(target));
            return true;
        }
        if (s.kind() == AuthSession.Kind.AWAITING_LOGIN_PLUGIN) {
            c.waived = true;
        }
        if (s.discordId() != null) {
            resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
        }
        release(c, s, s.kind() == AuthSession.Kind.LINK_REQUIRED ? null : AuthCompleteEvent.Method.ADMIN,
                MessageKeys.CHALLENGE_RELEASED_BY_ADMIN);
        return true;
    }

    /**
     * @param playerId player UUID
     * @return true if, during the current connection, the player passed a challenge or was let in by a valid
     * trusted IP. Package C: also true for {@code discord2fa.bypass} players, for an admin release, after a
     * LINK_REQUIRED hold ended by linking, and after a self-link in the current connection. FIX
     * (security-backup-codes-mint-after-trust): no longer gates {@code /discord2fa backup}, which needs
     * {@link #hasFreshChallenge} or a Discord confirmation ({@link #requestBackupConfirmation}); kept as API.
     */
    public boolean isVerifiedThisSession(UUID playerId) {
        Connection c = playerId == null ? null : connections.get(playerId);
        return c != null && c.verified;
    }

    /**
     * @param playerId player UUID
     * @return true if the player passed an actual challenge (button / code / backup code, not trusted IP and not
     * admin release) or self-linked during the current connection (gates self-unlink, spec 5.5, and, since the fix
     * phase, {@code /discord2fa backup} without a Discord confirmation)
     */
    public boolean hasFreshChallenge(UUID playerId) {
        Connection c = playerId == null ? null : connections.get(playerId);
        return c != null && c.fresh;
    }

    // ------------------------------------------------------------------ links and backup codes

    /**
     * Links a player (admin add, self-link). Updates storage and cache; if the player is online and held as
     * LINK_REQUIRED, resolves that session as LINKED and releases them; cancels their pending link code.
     *
     * @param playerId  player UUID
     * @param name      player name (stored as last name)
     * @param discordId validated Discord id
     * @return the stored record (completes on a storage thread; exceptionally on storage failure)
     */
    public CompletableFuture<PlayerRecord> link(UUID playerId, String name, String discordId) {
        return storeLink(playerId, name, discordId, null, LinkOrigin.PLAIN, null, null)
                .thenApply(outcome -> outcome.record);
    }

    /** A7: who made a link (what is announced, whether the player gets the one-time notice). */
    public enum LinkOrigin {
        /** {@link #link(UUID, String, String)}: API callers and older tests; nothing is announced (pre-A7). */
        PLAIN,
        /** {@code addToVerifyList <player> <id>} / name / pick list. */
        ADMIN,
        /** An administrator's link code redeemed in Discord. */
        ADMIN_CODE,
        /** The player's own code ({@code enable} + {@code /link}). */
        SELF
    }

    /** A7.1.4: what a stored link replaced and who else the Discord account approves (for the admin's answer). */
    public static final class LinkOutcome {
        /** The stored record. */
        public final PlayerRecord record;
        /** The Discord id linked before (another account), or null. */
        public final String previousId;
        /** The {@code @username} last seen for {@link #previousId}, or null. */
        public final String previousName;
        /** Names of the other players this Discord account approves (sorted, may be empty). */
        public final List<String> others;

        public LinkOutcome(PlayerRecord record, String previousId, String previousName, List<String> others) {
            this.record = record;
            this.previousId = previousId;
            this.previousName = previousName;
            this.others = others == null ? Collections.<String>emptyList() : others;
        }
    }

    /** A7.1.4: the answer of {@link #adminLink}. */
    public static final class AdminLinkResult {
        /** null when linked, else the reason the notice DM failed (nothing was linked). */
        public final DeliveryResult failure;
        /** The link (only when {@link #failure} is null). */
        public final LinkOutcome outcome;

        public AdminLinkResult(DeliveryResult failure, LinkOutcome outcome) {
            this.failure = failure;
            this.outcome = outcome;
        }
    }

    /**
     * A7.1.4 + coordinator addition: an administrator links {@code playerId} to {@code discordId} (id form, name form,
     * pick list). The Discord account first gets the informative notice ({@link #adminLinkNotice}: server, player,
     * "login approvals for this player arrive here", one {@code [This isn't me]} button); the link exists only once
     * that DM was delivered (as the A3.3 test DM before). Then: the player hears it now (online) or once at the next
     * join, the old approver is told by DM when the link replaced another account, other online admins and the log
     * channel get a line. The acting admin's own answer is printed by the caller from the result.
     *
     * @param playerId   target
     * @param playerName target name
     * @param discordId  validated Discord id (it exists: {@code lookupUser} FOUND)
     * @param username   the account's username from Discord (display), may be null
     * @param admin      the acting administrator (excluded from the broadcast), may be null
     * @return never completes exceptionally except on a storage failure
     */
    public CompletableFuture<AdminLinkResult> adminLink(UUID playerId, String playerName, String discordId,
                                                        String username, CommandSender admin) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(discordId, "discordId");
        String ref = codes.sessionId().substring(0, 16);
        String safeName = SafeText.username(username);
        String[] notice = adminLinkNotice(playerId, playerName, ref);
        CompletableFuture<DeliveryResult> sent;
        try {
            sent = gateway.sendLinkNotice(discordId, notice[0], notice[1], notice[2]);
        } catch (RuntimeException e) {
            sent = CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        return bounded(sent).thenCompose(delivered -> {
            if (!delivered.isSuccess()) {
                return CompletableFuture.completedFuture(new AdminLinkResult(delivered, null));
            }
            return storeLink(playerId, playerName, discordId, safeName.isEmpty() ? null : safeName, LinkOrigin.ADMIN,
                    ref, admin).thenApply(outcome -> new AdminLinkResult(null, outcome));
        });
    }

    /**
     * Decision point (b) of {@link LinkPolicy}: the DM of an administrator's link, in one place.
     *
     * @return {text, custom id or null, button label or null}
     */
    String[] adminLinkNotice(UUID playerId, String playerName, String ref) {
        Messages m = messages.get();
        String server = settings.get().serverName();
        String player = playerName == null ? "" : playerName;
        if (!LinkPolicy.notMeButton()) {
            return new String[] {m.plain(MessageKeys.DISCORD_ADMIN_LINK_NOTICE, "server", server, "player", player),
                    null, null};
        }
        String days = String.valueOf(LinkPolicy.NOT_ME_VALIDITY_MILLIS / 86_400_000L);
        return new String[] {m.plain(MessageKeys.DISCORD_ADMIN_LINK_NOTICE_BUTTON, "server", server, "player", player,
                "days", days), ButtonIds.notMe(notMeReference(playerId, ref)), m.plain(MessageKeys.DISCORD_BUTTON_NOT_ME)};
    }

    /** @return {@code <uuid without dashes>.<ref>} (the custom id names the player and the link, no secret) */
    static String notMeReference(UUID playerId, String ref) {
        return playerId.toString().replace("-", "") + "." + ref;
    }

    /** A DM future bounded by {@link #TEST_DM_TIMEOUT_TICKS} (unanswered = ERROR); never completes exceptionally. */
    private CompletableFuture<DeliveryResult> bounded(CompletableFuture<DeliveryResult> sent) {
        CompletableFuture<DeliveryResult> out = new CompletableFuture<>();
        sent.whenComplete((r, e) -> out.complete(e != null || r == null ? DeliveryResult.ERROR : r));
        if (!out.isDone()) {
            try {
                scheduler.runLater(() -> out.complete(DeliveryResult.ERROR), TEST_DM_TIMEOUT_TICKS);
            } catch (RuntimeException e) {
                logger.log(Level.FINE, "Could not bound the DM", e);
            }
        }
        return out;
    }

    /**
     * Stores a link (one atomic update) with its A7 facts, mirrors it, and schedules {@link #afterLink} and the
     * announcements. The previous account and the other players of this account are reported in the outcome.
     */
    private CompletableFuture<LinkOutcome> storeLink(UUID playerId, String name, String discordId, String discordName,
                                                     LinkOrigin origin, String ref, CommandSender admin) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(discordId, "discordId");
        String[] previous = new String[2];
        long now = clock.millis();
        boolean notice = origin == LinkOrigin.ADMIN || origin == LinkOrigin.ADMIN_CODE;
        String shown = discordName != null ? discordName : discordId;
        return storage.update(playerId, name, r -> {
            previous[0] = r.discordId();
            previous[1] = r.discordName();
            PlayerRecord next = r.withDiscordId(discordId);
            if (name != null && !name.isEmpty() && !name.equals(next.lastName())) {
                next = next.withLastName(name);
            }
            if (origin != LinkOrigin.PLAIN) {
                next = next.withLinkFacts(now, origin == LinkOrigin.ADMIN ? ref : null, discordName,
                        notice ? shown : null);
            }
            return next;
        }).thenCompose(stored -> {
            PlayerRecord record = stored.orElseThrow(() -> new IllegalStateException("link was not stored"));
            records.updateRecord(playerId, record);
            String before = previous[0] != null && !previous[0].equals(discordId) ? previous[0] : null;
            String beforeName = before == null ? null : previous[1];
            CompletableFuture<List<String>> others = origin == LinkOrigin.PLAIN
                    ? CompletableFuture.completedFuture(Collections.<String>emptyList())
                    : otherPlayers(discordId, playerId);
            return others.thenApply(list -> {
                LinkOutcome outcome = new LinkOutcome(record, before, beforeName, list);
                scheduler.runSync(() -> {
                    afterLink(playerId, discordId, discordName, origin);
                    if (origin != LinkOrigin.PLAIN) {
                        announceLink(origin, record.lastName().isEmpty() ? name : record.lastName(), discordId,
                                shown, outcome, admin);
                    }
                });
                return outcome;
            });
        });
    }

    /** @return names of the other players linked to {@code discordId} (never fails: empty on a storage error) */
    private CompletableFuture<List<String>> otherPlayers(String discordId, UUID except) {
        CompletableFuture<List<String>> out = new CompletableFuture<>();
        try {
            storage.findByDiscordId(discordId).whenComplete((list, err) -> {
                List<String> names = new ArrayList<>();
                if (err == null && list != null) {
                    for (PlayerRecord r : list) {
                        if (!r.uuid().equals(except)) {
                            names.add(r.lastName().isEmpty() ? r.uuid().toString() : r.lastName());
                        }
                    }
                }
                Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
                out.complete(names);
            });
        } catch (RuntimeException e) {
            out.complete(Collections.<String>emptyList());
        }
        return out;
    }

    /**
     * Server thread, after a stored link: cancel the codes; release a LINK_REQUIRED hold; tell a self-linker (and,
     * A5.2.1, a player linked through an administrator's code); offer backup codes (A5.2.2). A7.1.4: a player linked
     * by an administrator (any form) hears it once, now if online (the stored notice is then cleared), else at the
     * next join ({@link #showPendingNotice}).
     */
    private void afterLink(UUID playerId, String discordId, String discordName, LinkOrigin origin) {
        linkRequests.cancel(playerId);
        linkRequests.cancelAdmin(playerId);
        reusableCodes.remove(playerId);
        Connection c = connections.get(playerId);
        if (c == null || !c.player.isOnline()) {
            return;
        }
        boolean adminCode = origin == LinkOrigin.ADMIN_CODE;
        // the Discord user proved control through a code the PLAYER made (self-link); an administrator's code proves
        // nothing about the player in game, so it does not count as a fresh approval
        boolean selfLink = origin == LinkOrigin.SELF;
        AuthSession s = c.session;
        // A replacement link must not leave the previous account in charge of a pending login.
        if (s != null && isRegistered(s) && s.discordId() != null && !discordId.equals(s.discordId())) {
            if (s.kind() == AuthSession.Kind.CHALLENGE) {
                refreshApprover(c, s);
            } else if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM) {
                cancelTimer(c);
                cancelSession(s);
                c.session = null;
                c.backupConfirm = null;
                c.backupAction = null;
            }
        }
        boolean released = false;
        if (s != null && s.kind() == AuthSession.Kind.LINK_REQUIRED && isRegistered(s)
                && s.resolve(AuthSession.Resolution.LINKED)) {
            release(c, s, null, null);
            released = true;
        }
        if (selfLink) {
            // the player just proved control of this Discord account through the /link code (FIX
            // security-backup-codes-mint-after-trust: counts as a fresh approval, so backup codes work right away)
            c.verified = true;
            c.fresh = true;
        }
        if (selfLink || released || adminCode) {
            ChatSpacing.begin(c.player, "link");
            messages.get().send(c.player, MessageKeys.LINK_SUCCESS, "discord_name",
                    discordName != null ? discordName : discordId);
        }
        if (origin == LinkOrigin.ADMIN || adminCode) {
            tellAdminLinked(c.player, discordName != null ? discordName : discordId);
        }
        if (selfLink || released || adminCode) {
            offerBackupCodes(c.player);
        }
    }

    /** A7.1.4: the one-time "an administrator turned on Discord 2FA for you" line; clears the stored notice. */
    private void tellAdminLinked(Player player, String username) {
        ChatSpacing.begin(player, "link-notice");
        messages.get().send(player, MessageKeys.LINK_ADMIN_NOTICE, "discord_name", username);
        clearNotice(player.getUniqueId());
    }

    private void clearNotice(UUID playerId) {
        storage.update(playerId, null, r -> r.pendingNotice() == null ? r : r.withExtra(PlayerRecord.EXTRA_NOTICE, null))
                .whenComplete((stored, error) -> {
                    if (error == null) {
                        mirror(playerId, stored);
                    }
                });
    }

    /**
     * A7.1.4: a stored "an administrator linked you" notice is shown once at the next join (after the start block of
     * a hold, so it never comes first), then cleared.
     */
    private void showPendingNotice(Connection c, RecordCache.Entry entry) {
        PlayerRecord r = entry == null ? null : entry.record();
        String notice = r == null || !r.isLinked() ? null : r.pendingNotice();
        if (notice == null) {
            return;
        }
        Runnable show = () -> {
            if (c.player.isOnline() && connections.get(c.uuid) == c) {
                tellAdminLinked(c.player, notice);
            }
        };
        if (c.pendingStart != null) {
            chat(c, show);
        } else if (c.inJoinEvent) {
            try {
                scheduler.runLater(show, 1L); // after the join broadcast
            } catch (RuntimeException e) {
                show.run();
            }
        } else {
            show.run();
        }
    }

    /**
     * A7.1.4 / A7.2 / A7.3: a link is announced to the online admins (not the acting one, who gets the full answer;
     * never to a held admin), the console and the v3 log channel ({@code logs.admin-ids}, {@code logs-channel-id});
     * the old approver of a replaced link is told by DM that it no longer approves this player. Server thread.
     */
    private void announceLink(LinkOrigin origin, String playerName, String discordId, String username,
                              LinkOutcome outcome, CommandSender admin) {
        Messages m = messages.get();
        String key = origin == LinkOrigin.SELF ? MessageKeys.ADMIN_ANNOUNCE_SELF_LINK
                : origin == LinkOrigin.ADMIN_CODE ? MessageKeys.ADMIN_ANNOUNCE_CODE_LINK : MessageKeys.ADMIN_ANNOUNCE_LINK;
        String by = admin == null ? "?" : admin.getName();
        tellOnlineAdmins(admin, key, undoButton(m, playerName, discordId), "player", playerName, "discord_name",
                username, "admin", by);
        logger.info(m.plain(key, "player", playerName, "discord_name", username, "admin", by)
                .replaceAll("(?i)[&\u00A7][0-9a-fk-or]", ""));
        String discordKey = origin == LinkOrigin.SELF ? MessageKeys.DISCORD_LOG_SELF_LINK
                : origin == LinkOrigin.ADMIN_CODE ? MessageKeys.DISCORD_LOG_CODE_LINK : MessageKeys.DISCORD_LOG_ADMIN_LINK;
        notifyAdmins(settings.get(), m.plain(discordKey, "player", playerName, "discord_name", username, "admin", by));
        if (outcome.previousId != null) {
            tellOldApprover(outcome.previousId, playerName);
        }
    }

    /** A7.2 / A7.6 row 1, 7: the account that approved {@code playerName} until now is told it no longer does. */
    private void tellOldApprover(String oldDiscordId, String playerName) {
        try {
            gateway.sendDirectMessage(oldDiscordId, messages.get().plain(MessageKeys.DISCORD_LINK_REPLACED,
                    "player", playerName, "server", settings.get().serverName()));
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not tell the old approver of " + playerName, e);
        }
    }

    /**
     * A7: {@code [Undo]}: suggests {@code /discord2fa removeFromVerifyList <player> <discord id>}; with the id the
     * removal happens only while that account is still the link (a late click never removes a newer link).
     */
    public static Clickable.Part undoButton(Messages m, String playerName, String discordId) {
        return ChatStyle.button(m, MessageKeys.BUTTON_UNDO, m.get(MessageKeys.BUTTON_UNDO_HOVER))
                .suggest("/discord2fa remove " + playerName + " " + discordId);
    }

    /**
     * Sends a line (plus an optional button for those who can click) to every online admin except {@code except}
     * who is not held. Server thread.
     */
    void tellOnlineAdmins(CommandSender except, String key, Clickable.Part button, String... placeholders) {
        Messages m = messages.get();
        for (Player p : new ArrayList<Player>(server.getOnlinePlayers())) {
            if (p == null || p == except || !p.hasPermission("discord2fa.admin") || sessions.isHeld(p.getUniqueId())) {
                continue;
            }
            ChatSpacing.begin(p);
            if (button == null) {
                m.send(p, key, placeholders);
            } else {
                ChatStyle.sendWithButtons(p, m, key, new Clickable.Part[] {button}, placeholders);
            }
        }
    }

    /**
     * A5.2.2: right after a link the player is told how to get backup codes (a suggest_command click where the server
     * has clickable chat; the text names the command either way).
     */
    private void offerBackupCodes(Player player) {
        Messages m = messages.get();
        ChatSpacing.begin(player, "notice"); // A6.1: its own block after the link text
        ChatStyle.sendPrompt(player, m, MessageKeys.BACKUP_OFFER, MessageKeys.BACKUP_OFFER_CLICK,
                new Clickable.Part[] {getBackupCodesButton(m)});
    }

    /** A6.2: {@code [Get backup codes]}: runs {@code /discord2fa generateBackupCodes} (no unused codes to lose). */
    public static Clickable.Part getBackupCodesButton(Messages m) {
        return ChatStyle.button(m, MessageKeys.BUTTON_GET_BACKUP_CODES, m.get(MessageKeys.BUTTON_GET_BACKUP_CODES_HOVER))
                .run("/discord2fa backup");
    }

    // ------------------------------------------------------------------ A6.4 titles and sounds

    /** A6.4: the hold title ({@code titles}), not for Bedrock players. */
    private void holdTitle(Player player, boolean backupOnly) {
        if (!settings.get().presentation().titles() || isBedrock(player)) {
            return;
        }
        Messages m = messages.get();
        String title = m.get(MessageKeys.TITLE_HOLD);
        String subtitle = m.get(backupOnly ? MessageKeys.TITLE_HOLD_SUBTITLE_BACKUP : MessageKeys.TITLE_HOLD_SUBTITLE);
        if (!title.isEmpty() || !subtitle.isEmpty()) {
            safely(() -> platform.sendTitle(player, title, subtitle, 10, 50, 15));
        }
    }

    /** A6.4: title and sound of a passed check ({@code titles}, {@code sounds}), not for Bedrock players. */
    private void successFeedback(Player player) {
        if (isBedrock(player)) {
            return;
        }
        Settings.Presentation p = settings.get().presentation();
        if (p.titles()) {
            Messages m = messages.get();
            String title = m.get(MessageKeys.TITLE_SUCCESS);
            String subtitle = m.get(MessageKeys.TITLE_SUCCESS_SUBTITLE);
            if (!title.isEmpty() || !subtitle.isEmpty()) {
                safely(() -> platform.sendTitle(player, title, subtitle, 5, 30, 10));
            }
        }
        if (p.sounds()) {
            safely(() -> platform.playSound(player, Platform.Cue.SUCCESS));
        }
    }

    /** A6.4: the sound of a wrong code ({@code sounds}), not for Bedrock players. */
    private void wrongCodeFeedback(Player player) {
        if (settings.get().presentation().sounds() && !isBedrock(player)) {
            safely(() -> platform.playSound(player, Platform.Cue.WRONG_CODE));
        }
    }

    /** @return true if the Bedrock check (Floodgate) says this is a Bedrock player; unknown = false */
    private boolean isBedrock(Player player) {
        Predicate<UUID> check = bedrockCheck;
        if (check == null) {
            return false;
        }
        try {
            return check.test(player.getUniqueId());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Removes a player's link, trusted IP and backup codes (admin remove, confirmed self-unlink). Updates storage
     * and cache. Then, on the server thread, if the player is online:
     * <ul>
     *   <li>held as CHALLENGE (typical: lost Discord account, admin runs {@code remove}): the session is resolved
     *       as ADMIN_RELEASE with the consequences of {@link #adminRelease} (release, {@code AuthCompleteEvent
     *       (ADMIN)}, admin notification), except that a player with {@code discord2fa.required} is held as
     *       LINK_REQUIRED instead of released; the Discord DM is resolved with {@code v4-messages.discord.cancelled};</li>
     *   <li>a pending UNLINK_CONFIRM session is cancelled and its DM resolved with {@code v4-messages.discord.cancelled};</li>
     *   <li>not held, with {@code discord2fa.required}: held as LINK_REQUIRED.</li>
     * </ul>
     * Only the own-storage link is removed; a DiscordSRV link stays (D answers {@code v4-messages.link.unlink-external} when
     * the effective link is external).
     *
     * @param playerId player UUID
     * @return true if the player was linked
     */
    public CompletableFuture<Boolean> unlink(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        AtomicBoolean wasLinked = new AtomicBoolean(false);
        return storage.update(playerId, null, r -> {
            if (!r.isLinked()) {
                return r;
            }
            wasLinked.set(true);
            return r.unlinked();
        }).thenApply(stored -> {
            if (wasLinked.get()) {
                records.updateRecord(playerId, stored.orElse(null));
                scheduler.runSync(() -> afterUnlink(playerId));
            }
            return wasLinked.get();
        });
    }

    /** Server thread, after a removed link (see {@link #unlink}). */
    private void afterUnlink(UUID playerId) {
        afterUnlink(playerId, false);
    }

    /**
     * @param notMe true after {@code [This isn't me]}: a login that was waiting for that Discord account was never
     *              approved, so it is ended (kicked with {@code link.not-me-kick}) and not let in; no "verified"
     *              record, event or log line. An administrator's removal ({@code false}) keeps letting the player in.
     */
    private void afterUnlink(UUID playerId, boolean notMe) {
        Connection c = connections.get(playerId);
        if (c == null || !c.player.isOnline()) {
            return;
        }
        Player player = c.player;
        boolean required = player.hasPermission(PERMISSION_REQUIRED) && !player.hasPermission(PERMISSION_BYPASS);
        RecordCache.Entry entry = records.get(playerId).orElse(null);
        boolean stillLinked = entry != null && entry.isLinked();
        AuthSession s = c.session;
        if (s != null && isRegistered(s)) {
            boolean endLogin = notMe && !(required && !stillLinked);
            if (s.kind() == AuthSession.Kind.CHALLENGE && s.resolve(endLogin ? AuthSession.Resolution.CANCELLED
                    : AuthSession.Resolution.ADMIN_RELEASE)) {
                resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
                if (endLogin) {
                    reusableCodes.remove(playerId);
                    failAndKick(c, s, null, MessageKeys.LINK_NOT_ME_KICK);
                } else if (required && !stillLinked) {
                    beginLinkRequired(c); // replaces the CHALLENGE atomically: held throughout
                } else {
                    release(c, s, AuthCompleteEvent.Method.ADMIN, true, MessageKeys.CHALLENGE_RELEASED_BY_ADMIN);
                }
                return;
            }
            if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM && s.resolve(AuthSession.Resolution.CANCELLED)) {
                cancelTimer(c);
                removeSession(c, s);
                resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
            }
            if (s.kind().holdsPlayer()) {
                return;
            }
        }
        if (required && !stillLinked && !sessions.isHeld(playerId)) {
            beginLinkRequired(c);
        }
    }

    /**
     * {@code /discord2fa unlink} by the player (server thread). If {@link #hasFreshChallenge} → unlink at once and
     * tell the player. Otherwise send a Discord confirmation with Approve/Deny (UNLINK_CONFIRM session, player not
     * held) and tell the player {@code messages.discord2fa-command.player-auth-confirm-code-sent}; delivery failures are reported like challenges.
     *
     * @param player linked, verified player
     */
    public void requestUnlink(Player player) {
        UUID id = player.getUniqueId();
        Messages m = messages.get();
        Connection c = connections.get(id);
        if (c == null || c.player != player || sessions.isHeld(id)) {
            return;
        }
        RecordCache.Entry entry = records.get(id).orElse(null);
        PlayerRecord record = entry == null ? null : entry.record();
        if (record == null || !record.isLinked()) {
            m.send(player, entry != null && entry.linkSource() == RecordCache.LinkSource.EXTERNAL
                    ? MessageKeys.LINK_UNLINK_EXTERNAL : MessageKeys.LINK_NOT_LINKED);
            return;
        }
        if (c.fresh) {
            unlinkAndTell(player);
            return;
        }
        if (confirmationPending(c, player, MessageKeys.LINK_UNLINK_CONFIRM_SENT, false)) {
            return;
        }
        Settings current = settings.get();
        long now = clock.millis();
        AuthSession s = AuthSession.builder(codes.sessionId(), AuthSession.Kind.UNLINK_CONFIRM, id, player.getName())
                .discordId(record.discordId())
                .connection(c.nonce)
                .window(now, now + current.verification().timeout().toMillis())
                .build();
        startHold(c, s);
        m.send(player, MessageKeys.LINK_UNLINK_CONFIRM_SENT);
        CompletableFuture<DeliveryResult> sent;
        try {
            sent = gateway.sendApprovalRequest(record.discordId(), s.id(),
                    m.plain(MessageKeys.DISCORD_UNLINK_REQUEST, "player", player.getName(), "server", current.serverName()),
                    m.plain(MessageKeys.DISCORD_BUTTON_APPROVE), m.plain(MessageKeys.DISCORD_BUTTON_DENY));
        } catch (RuntimeException e) {
            sent = CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        sent.whenComplete((result, error) -> scheduler.runSync(() -> {
            DeliveryResult r = error != null || result == null ? DeliveryResult.ERROR : result;
            s.setDelivery(r);
            if (r.isSuccess() || !isCurrent(c, s) || !s.resolve(AuthSession.Resolution.CANCELLED)) {
                return;
            }
            cancelTimer(c);
            removeSession(c, s);
            sendDeliveryFailure(messages.get(), player, r);
        }));
    }

    /**
     * FIX security-backup-codes-mint-after-trust (overrides spec 5.6 "verified this session" and F.md decision 8):
     * {@code /discord2fa backup} without a fresh approval in this connection (trusted IP, admin release, bypass) asks
     * the linked Discord account first, like {@link #requestUnlink}: a non-holding confirmation session with
     * Approve / Deny. Approve runs {@code onApproved} on the server thread (the caller creates and shows the codes);
     * Deny keeps the codes, removes the stored trusted IP ("not me") and tells the player; expiry and delivery
     * failures are reported like for unlink. Server thread.
     *
     * @param player     online, linked player without a fresh approval
     * @param onApproved runs on the server thread after Approve while the player is still online
     */
    public void requestBackupConfirmation(Player player, Runnable onApproved) {
        Objects.requireNonNull(onApproved, "onApproved");
        UUID id = player.getUniqueId();
        Messages m = messages.get();
        Connection c = connections.get(id);
        if (c == null || c.player != player || sessions.isHeld(id)) {
            m.send(player, MessageKeys.BACKUP_NEEDS_VERIFICATION);
            return;
        }
        RecordCache.Entry entry = records.get(id).orElse(null);
        String discordId = entry == null ? null : entry.effectiveDiscordId();
        if (discordId == null) {
            m.send(player, MessageKeys.BACKUP_NOT_LINKED);
            return;
        }
        if (confirmationPending(c, player, MessageKeys.BACKUP_CONFIRM_SENT, true)) {
            return;
        }
        Settings current = settings.get();
        long now = clock.millis();
        AuthSession s = AuthSession.builder(codes.sessionId(), AuthSession.Kind.UNLINK_CONFIRM, id, player.getName())
                .discordId(discordId)
                .connection(c.nonce)
                .window(now, now + current.verification().timeout().toMillis())
                .build();
        startHold(c, s);
        c.backupConfirm = s;
        c.backupAction = onApproved;
        m.send(player, MessageKeys.BACKUP_CONFIRM_SENT);
        CompletableFuture<DeliveryResult> sent;
        try {
            sent = gateway.sendApprovalRequest(discordId, s.id(),
                    m.plain(MessageKeys.DISCORD_BACKUP_REQUEST, "player", player.getName(), "server", current.serverName()),
                    m.plain(MessageKeys.DISCORD_BUTTON_APPROVE), m.plain(MessageKeys.DISCORD_BUTTON_DENY));
        } catch (RuntimeException e) {
            sent = CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        sent.whenComplete((result, error) -> scheduler.runSync(() -> {
            DeliveryResult r = error != null || result == null ? DeliveryResult.ERROR : result;
            s.setDelivery(r);
            if (r.isSuccess() || !isCurrent(c, s) || !s.resolve(AuthSession.Resolution.CANCELLED)) {
                return;
            }
            cancelTimer(c);
            removeSession(c, s);
            sendDeliveryFailure(messages.get(), player, r);
        }));
    }

    /**
     * FIX (one DM per confirmation): while an unlink / backup confirmation of this connection is still pending, a
     * repeated request sends no second DM (a trusted-IP connection could otherwise flood the owner's DMs, and the old
     * DM would keep live buttons). The player is told again where the confirmation is.
     *
     * @return true when one is pending (the caller stops)
     */
    private boolean confirmationPending(Connection c, Player player, String sentKey, boolean backup) {
        AuthSession pending = c.session;
        if (pending == null || pending.kind() != AuthSession.Kind.UNLINK_CONFIRM || !pending.isPending()
                || !isRegistered(pending)) {
            return false;
        }
        boolean samePurpose = (c.backupConfirm == pending) == backup;
        messages.get().send(player, samePurpose ? sentKey : MessageKeys.GENERAL_CONFIRMATION_PENDING);
        return true;
    }

    /** @return true if {@code s} is a pending confirmation for new backup codes (any thread) */
    private boolean isBackupConfirm(AuthSession s) {
        if (s.kind() != AuthSession.Kind.UNLINK_CONFIRM) {
            return false;
        }
        Connection c = connections.get(s.playerId());
        return c != null && c.backupConfirm == s;
    }

    /** Ends a confirmation that was not approved (Deny, expiry): tells the player with the matching text. */
    private void confirmationNotGiven(Connection c, AuthSession s, boolean backup) {
        cancelTimer(c);
        removeSession(c, s);
        if (backup) {
            c.backupConfirm = null;
            c.backupAction = null;
        }
        if (c.player.isOnline()) {
            messages.get().send(c.player, backup ? MessageKeys.BACKUP_CONFIRM_DENIED : MessageKeys.LINK_UNLINK_DENIED);
        }
    }

    private void unlinkAndTell(Player player) {
        unlink(player.getUniqueId()).whenComplete((was, error) -> scheduler.runSync(() -> {
            if (!player.isOnline()) {
                return;
            }
            if (error != null) {
                logger.log(Level.WARNING, "Could not remove the link of " + player.getName(), error);
                messages.get().send(player, MessageKeys.GENERAL_STORAGE_ERROR);
            } else {
                messages.get().send(player, Boolean.TRUE.equals(was) ? MessageKeys.LINK_UNLINKED : MessageKeys.LINK_NOT_LINKED);
            }
        }));
    }

    /**
     * Generates {@code CodeGenerator.BACKUP_CODE_COUNT} new backup codes, stores only their hashes (replacing older
     * ones) and returns the clear codes for one-time display (spec 5.6). The caller checks permissions and
     * "verified this session".
     *
     * @param playerId player UUID
     * @param name     player name
     * @return the clear codes (never log them)
     */
    public CompletableFuture<List<String>> regenerateBackupCodes(UUID playerId, String name) {
        Objects.requireNonNull(playerId, "playerId");
        List<String> clear = codes.backupCodes(CodeGenerator.BACKUP_CODE_COUNT);
        List<String> hashes = new ArrayList<>(clear.size());
        String salt = saltOrNull(); // spec A3.9: new codes are stored salted (unsalted only if storage has no salt)
        for (String code : clear) {
            hashes.add(Hashing.hashBackupCode(salt, code));
        }
        List<String> shown = new ArrayList<>(clear.size());
        for (String code : clear) {
            shown.add(CodeGenerator.formatBackupCode(code)); // A5.2.2: XXXXX-XXXXX (the dash is never part of the hash)
        }
        return storage.update(playerId, name, r -> r.withBackupHashes(hashes)).thenApply(stored -> {
            mirror(playerId, stored);
            return Collections.unmodifiableList(shown);
        });
    }

    /**
     * A5.2.2: sends new backup codes to the player's linked Discord account as a copy (the request was approved on
     * Discord or made in a verified session; an administrator's request goes to the account owner's own DMs). Never
     * logs the codes. Never completes exceptionally.
     *
     * @param discordId the player's Discord account (own link, else DiscordSRV link), may be null
     * @param name      player name (shown in the DM)
     * @param clear     the clear codes as shown in game
     * @return the delivery result ({@link DeliveryResult#UNKNOWN_USER} without an account, BOT_UNAVAILABLE offline)
     */
    public CompletableFuture<DeliveryResult> sendBackupCodesToDiscord(String discordId, String name, List<String> clear) {
        if (discordId == null || clear == null || clear.isEmpty()) {
            return CompletableFuture.completedFuture(DeliveryResult.UNKNOWN_USER);
        }
        if (!gateway.isReady()) {
            return CompletableFuture.completedFuture(DeliveryResult.BOT_UNAVAILABLE);
        }
        StringBuilder list = new StringBuilder();
        for (String code : clear) {
            list.append(list.length() == 0 ? "" : " ").append('`').append(code).append('`');
        }
        String text = messages.get().plain(MessageKeys.DISCORD_BACKUP_CODES, "player", name == null ? "" : name,
                "server", settings.get().serverName(), "codes", list.toString());
        return testDirectMessage(discordId, text);
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Plugin disable (server thread): for every held player {@link Seat#stand} first, then cancels timers, kicks
     * held players with {@code v4-messages.login.shutdown-kick}, clears sessions, link requests and the cache. Does not touch
     * storage or the gateway (Integration flushes and stops them afterwards, and calls
     * {@code seat.removeAllTagged} right after this).
     */
    public void shutdown() {
        java.util.Set<UUID> handled = new java.util.HashSet<>();
        for (Connection c : new ArrayList<>(connections.values())) {
            handled.add(c.player.getUniqueId());
            safely(() -> seat.stand(c.player));
            cancelTimer(c);
            c.backupPending = false;
            AuthSession s = c.session;
            boolean held = s != null && s.kind().holdsPlayer() && isRegistered(s);
            if (s != null && s.resolve(AuthSession.Resolution.CANCELLED) && s.discordId() != null) {
                resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
            }
            if (held && c.player.isOnline()) {
                kick(c.player, MessageKeys.LOGIN_SHUTDOWN_KICK);
            }
            linkRequests.cancel(c.player.getUniqueId());
        }
        for (AuthSession s : sessions.clear()) {
            if (handled.contains(s.playerId())) {
                continue;
            }
            Player p = server.getPlayer(s.playerId());
            if (p != null) {
                safely(() -> seat.stand(p));
                if (s.kind().holdsPlayer() && p.isOnline()) {
                    kick(p, MessageKeys.LOGIN_SHUTDOWN_KICK);
                }
            }
        }
        linkRequests.purgeExpired();
        records.clear();
        connections.clear();
    }

    // ------------------------------------------------------------------ GatewayListener (JDA threads)

    @Override
    public ButtonResponse onButton(ButtonIds.Action action, String sessionId, String clickerDiscordId) {
        Messages m = messages.get();
        AuthSession s = sessions.byId(sessionId).orElse(null);
        if (s == null || action == null) {
            return ButtonResponse.rejected(m.plain(MessageKeys.DISCORD_REQUEST_INVALID));
        }
        long now = clock.millis();
        AuthSession.PressResult result = action == ButtonIds.Action.APPROVE
                ? s.approve(clickerDiscordId, now) : s.deny(clickerDiscordId, now);
        boolean backup = isBackupConfirm(s);
        boolean unlink = s.kind() == AuthSession.Kind.UNLINK_CONFIRM && !backup;
        String name = s.playerName();
        switch (result) {
            case APPROVED:
                scheduler.runSync(() -> onApprovedClick(s));
                return ButtonResponse.accepted(m.plain(backup ? MessageKeys.DISCORD_BACKUP_APPROVED
                        : unlink ? MessageKeys.DISCORD_UNLINK_APPROVED : MessageKeys.DISCORD_APPROVED, "player", name));
            case DENIED:
                scheduler.runSync(() -> onDeniedClick(s));
                return ButtonResponse.accepted(m.plain(backup ? MessageKeys.DISCORD_BACKUP_DENIED
                        : unlink ? MessageKeys.DISCORD_UNLINK_DENIED : MessageKeys.DISCORD_DENIED, "player", name));
            case EXPIRED:
                scheduler.runSync(() -> onExpiredClick(s));
                return ButtonResponse.accepted(m.plain(MessageKeys.DISCORD_EXPIRED, "player", name));
            case WRONG_USER:
            case NOT_PENDING:
            default:
                return ButtonResponse.rejected(m.plain(MessageKeys.DISCORD_REQUEST_INVALID));
        }
    }

    private void onApprovedClick(AuthSession s) {
        if (!isRegistered(s)) {
            return;
        }
        Connection c = connectionOf(s);
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM && c != null && c.backupConfirm == s) {
            Runnable action = c.backupAction;
            c.backupConfirm = null;
            c.backupAction = null;
            cancelTimer(c);
            removeSession(c, s);
            if (c.player.isOnline() && action != null) {
                logger.info(s.playerName() + " confirmed new backup codes on Discord");
                action.run();
            }
            return;
        }
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM) {
            if (c != null) {
                cancelTimer(c);
                removeSession(c, s);
                if (c.player.isOnline()) {
                    unlinkAndTell(c.player);
                    return;
                }
            } else {
                sessions.remove(s);
            }
            unlink(s.playerId()); // confirmed by the account owner; the player left meanwhile
            return;
        }
        if (c == null || !c.player.isOnline()) {
            sessions.remove(s);
            return;
        }
        release(c, s, AuthCompleteEvent.Method.BUTTON, MessageKeys.CHALLENGE_APPROVED);
    }

    private void onDeniedClick(AuthSession s) {
        Connection c = connectionOf(s);
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM && c != null && c.backupConfirm == s) {
            // "not me": a connection that was let in without a Discord approval asked for new codes
            logger.info("New backup codes for " + s.playerName() + " were denied on Discord; the trusted IP is removed");
            UUID id = s.playerId();
            storage.invalidateTrustedIp(id).whenComplete((stored, error) -> {
                if (error != null) {
                    logger.log(Level.WARNING, "Could not invalidate the trusted IP of " + s.playerName(), error);
                } else {
                    mirror(id, stored);
                }
            });
            confirmationNotGiven(c, s, true);
            return;
        }
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM) {
            if (c != null) {
                cancelTimer(c);
                removeSession(c, s);
                if (c.player.isOnline()) {
                    messages.get().send(c.player, MessageKeys.LINK_UNLINK_DENIED);
                }
            } else {
                sessions.remove(s);
            }
            return;
        }
        // "not me": the trusted IP goes and admins hear about it even if the player already left
        UUID id = s.playerId();
        storage.invalidateTrustedIp(id).whenComplete((stored, error) -> {
            if (error != null) {
                logger.log(Level.WARNING, "Could not invalidate the trusted IP of " + s.playerName(), error);
            } else {
                mirror(id, stored);
            }
        });
        Settings current = settings.get();
        if (c != null) {
            guard.noteDenied(s.playerName(), guardAddress(c.address)); // FIX security-concurrent-hold-lockout
        }
        runDenyCommands(s.playerName(), c == null ? null : c.address, current);
        if (current.notifications().denied()) {
            notifyAdmins(current, messages.get().plain(MessageKeys.DISCORD_ADMIN_DENIED, "player", s.playerName(),
                    "ip", c == null ? "unknown" : c.maskedIp));
        }
        if (c == null || !c.player.isOnline()) {
            sessions.remove(s);
            return;
        }
        failAndKick(c, s, AuthFailEvent.Reason.DENIED, MessageKeys.CHALLENGE_DENIED_KICK);
    }

    private void onExpiredClick(AuthSession s) {
        Connection c = connectionOf(s);
        if (c == null || !c.player.isOnline()) {
            sessions.remove(s);
            return;
        }
        if (s.kind() == AuthSession.Kind.UNLINK_CONFIRM) {
            confirmationNotGiven(c, s, c.backupConfirm == s);
            return;
        }
        timedOut(c, s, false);
    }

    @Override
    public CompletableFuture<String> onLinkCommand(String code, String discordUserId, String discordUserName) {
        Messages m = messages.get();
        boolean selfService = settings.get().linking().selfService();
        // A5.2.1: with self-service off only an administrator's code links; without any such code the old answer
        if (!selfService && linkRequests.pendingAdmin().isEmpty()) {
            return CompletableFuture.completedFuture(m.plain(MessageKeys.DISCORD_LINK_DISABLED));
        }
        if (!DiscordIds.isValidSnowflake(discordUserId)) {
            return io.github.eylexlive.discord2fa.core.Java8.failedFuture(
                    new IllegalArgumentException("invalid Discord user id"));
        }
        LinkRequests.Result result = linkRequests.consume(code, discordUserId);
        switch (result.status()) {
            case RATE_LIMITED:
                return CompletableFuture.completedFuture(m.plain(MessageKeys.DISCORD_LINK_RATE_LIMITED));
            case INVALID:
                return CompletableFuture.completedFuture(m.plain(selfService ? MessageKeys.DISCORD_LINK_INVALID
                        : MessageKeys.DISCORD_LINK_INVALID_ADMIN));
            case OK:
            default:
                break;
        }
        LinkRequests.Request request = result.request();
        if (!request.admin() && !selfService) {
            // the player's own code, made before self-service was switched off
            return CompletableFuture.completedFuture(m.plain(MessageKeys.DISCORD_LINK_DISABLED));
        }
        if (!request.admin()) {
            String blocked = selfLinkBlock(request.playerId());
            if (blocked != null) {
                // A7.3 / A7.4 (F1): no own link in a window in which the DiscordSRV link could not be checked, and
                // never over a DiscordSRV link; the code stays valid (it is the player's, nothing was guessed)
                linkRequests.restore(request);
                logger.info("Self-link of " + request.playerName() + " refused: " + blocked);
                return CompletableFuture.completedFuture(m.plain(MessageKeys.DISCORD_LINK_UNCHECKED));
            }
        }
        String shownName = discordUserName == null || discordUserName.isEmpty() ? discordUserId : discordUserName;
        // spec A3.3: prove that approval DMs will reach this user BEFORE the link exists; a failure keeps the code
        String testText = m.plain(MessageKeys.DISCORD_LINK_TEST_DM, "server", settings.get().serverName(),
                "player", request.playerName());
        return testDirectMessage(discordUserId, testText).thenCompose(delivered -> {
            if (delivered.isSuccess()) {
                if (request.admin()) {
                    logger.info(request.playerName() + " was linked to a Discord account with an administrator's link"
                            + " code");
                }
                String username = SafeText.username(discordUserName);
                return storeLink(request.playerId(), request.playerName(), discordUserId,
                        username.isEmpty() ? null : username,
                        request.admin() ? LinkOrigin.ADMIN_CODE : LinkOrigin.SELF, null, null)
                        .thenApply(outcome -> messages.get().plain(MessageKeys.DISCORD_LINK_SUCCESS, "player",
                                outcome.record.lastName().isEmpty() ? request.playerName()
                                        : outcome.record.lastName()));
            }
            linkRequests.restore(request);
            Messages now = messages.get();
            String reason = now.plain(MessageKeys.reasonFor(delivered));
            logger.info("Link of " + request.playerName() + " refused: the test DM was not delivered (" + delivered + ")");
            scheduler.runSync(() -> {
                Connection c = connections.get(request.playerId());
                if (c != null && c.player.isOnline()) {
                    messages.get().send(c.player, MessageKeys.LINK_TEST_DM_FAILED, "reason", reason);
                }
            });
            return CompletableFuture.completedFuture(now.plain(MessageKeys.DISCORD_LINK_TEST_FAILED, "reason", reason));
        });
    }

    /**
     * A7.3 / A7.4 (F1) and the extra hole of the A7.6 table (row 4): why a player may not link themselves right now,
     * or null. Thread-safe (reads the cache only).
     *
     * @param playerId player
     * @return a reason for the console, or null when allowed
     */
    public String selfLinkBlock(UUID playerId) {
        if (!settings.get().discordSrvLinks()) {
            return null;
        }
        RecordCache.Entry e = records.get(playerId).orElse(null);
        if (e == null || e.externalUnchecked()) {
            return "the DiscordSRV link of this connection could not be checked";
        }
        if (e.externalDiscordId() != null && (e.record() == null || !e.record().isLinked())) {
            return "the player's link comes from DiscordSRV";
        }
        if (e.record() != null && !e.record().isLinked() && e.record().discordSrvId() != null) {
            // A7.4 (F2): DiscordSRV said "not linked" once for a player seen with a DiscordSRV link; until the
            // second answer forgets that link, no own link may replace it
            return "the player was seen with a DiscordSRV link that DiscordSRV did not confirm in this login";
        }
        return null;
    }

    /** A7: outcome of {@link #adminUnlink}. */
    public enum UnlinkResult {
        /** The link is gone. */
        REMOVED,
        /** The player was not linked. */
        NOT_LINKED,
        /** Linked, but not to the expected account (a late {@code [Undo]}): nothing removed. */
        OTHER_ACCOUNT
    }

    /**
     * A7 ({@code removeFromVerifyList}, {@code [Undo]}): removes the link as {@link #unlink} does (trusted IP and
     * backup codes go) and announces it: the player if online, the old approver by DM, other online admins, the
     * console and the log channel. With {@code expectedId} the link is removed only while it is that account.
     *
     * @param playerId   player
     * @param playerName name (texts)
     * @param expectedId Discord id that must still be the link, or null for any
     * @param admin      acting administrator (excluded from the broadcast), may be null
     * @return the result and the removed id; completes exceptionally on a storage failure
     */
    public CompletableFuture<Object[]> adminUnlink(UUID playerId, String playerName, String expectedId,
                                                   CommandSender admin) {
        Objects.requireNonNull(playerId, "playerId");
        Object[] out = {UnlinkResult.NOT_LINKED, null};
        String[] oldName = {null};
        return storage.update(playerId, null, r -> {
            if (!r.isLinked()) {
                return r;
            }
            if (expectedId != null && !expectedId.equals(r.discordId())) {
                out[0] = UnlinkResult.OTHER_ACCOUNT;
                out[1] = r.discordId();
                return r;
            }
            out[0] = UnlinkResult.REMOVED;
            out[1] = r.discordId();
            oldName[0] = r.discordName();
            return r.unlinked();
        }).thenApply(stored -> {
            if (out[0] == UnlinkResult.REMOVED) {
                records.updateRecord(playerId, stored.orElse(null));
                String removedId = (String) out[1];
                scheduler.runSync(() -> {
                    afterUnlink(playerId);
                    announceUnlink(playerId, playerName, removedId, oldName[0], admin, false);
                });
            }
            return out;
        });
    }

    /**
     * A7.6 rows 7, 15: a removed link is told to the player (online), the old approver (DM; not after
     * {@code [This isn't me]}, the approver pressed it), the other online admins, the console and the log channel.
     */
    private void announceUnlink(UUID playerId, String playerName, String oldDiscordId, String oldDiscordName,
                                CommandSender admin, boolean notMe) {
        Messages m = messages.get();
        // by UUID: on an offline-mode server another spelling of the name is another account
        Connection c = connections.get(playerId);
        Player online = c != null && c.player.isOnline() ? c.player : null;
        if (playerName == null || playerName.isEmpty()) {
            playerName = online != null ? online.getName() : playerId.toString();
        }
        if (online != null) {
            ChatSpacing.begin(online, "unlink-notice");
            m.send(online, notMe ? MessageKeys.LINK_NOT_ME_REMOVED : MessageKeys.LINK_ADMIN_REMOVED);
        }
        String by = admin == null ? "?" : admin.getName();
        String key = notMe ? MessageKeys.ADMIN_ANNOUNCE_NOT_ME : MessageKeys.ADMIN_ANNOUNCE_UNLINK;
        // the name stored with the link (the memory is empty after a restart), else what is known, else the id
        String storedName = oldDiscordName == null ? "" : SafeText.username(oldDiscordName);
        String name = storedName.isEmpty() ? discordNameOf(oldDiscordId) : storedName;
        tellOnlineAdmins(admin, key, null, "player", playerName, "admin", by, "discord_name", name);
        logger.info(m.plain(key, "player", playerName, "admin", by, "discord_name", name)
                .replaceAll("(?i)[&\\u00A7][0-9a-fk-or]", ""));
        notifyAdmins(settings.get(), m.plain(notMe ? MessageKeys.DISCORD_LOG_NOT_ME : MessageKeys.DISCORD_LOG_UNLINK,
                "player", playerName, "admin", by, "discord_name", name));
        if (!notMe && oldDiscordId != null) {
            tellOldApprover(oldDiscordId, playerName);
        }
    }

    /** Memory of {@code @username}s seen at link time or looked up (display only; id when unknown). */
    private final ConcurrentMap<String, String> discordNames = new ConcurrentHashMap<>();

    /**
     * A7.1.5: the {@code @username} of a Discord id if known (from a link made with A7, or an earlier lookup), else
     * the id; never blocks. An unknown id is looked up in the background for the next time.
     *
     * @param discordId Discord id, may be null
     * @return the name to show (without {@code @}) or the id
     */
    public String discordNameOf(String discordId) {
        if (discordId == null) {
            return "";
        }
        String known = discordNames.get(discordId);
        if (known != null) {
            return known;
        }
        if (discordNames.size() < 10_000 && gateway.isReady()) {
            try {
                gateway.lookupUser(discordId).whenComplete((lookup, err) -> {
                    if (err == null && lookup != null && lookup.status() == io.github.eylexlive.discord2fa.discord.UserLookup.Status.FOUND) {
                        String n = SafeText.username(lookup.userName());
                        if (!n.isEmpty()) {
                            discordNames.put(discordId, n);
                        }
                    }
                });
            } catch (RuntimeException ignored) {
                // display only
            }
        }
        return discordId;
    }

    /** @param discordId id @param username its username as seen (display memory, A7.1.5) */
    public void rememberDiscordName(String discordId, String username) {
        String n = SafeText.username(username);
        if (discordId != null && !n.isEmpty()) {
            discordNames.put(discordId, n);
        }
    }

    /**
     * Coordinator addition to A7.1.4: {@code [This isn't me]}. The reference names the player and the link
     * ({@link #notMeReference}); the link is removed in ONE storage update only when the clicker is still the approver,
     * the reference is the current link's, and the link is younger than {@link LinkPolicy#NOT_ME_VALIDITY_MILLIS}.
     * Then the player (online), the other admins, the console and the log channel are told. JDA thread; never blocks.
     */
    @Override
    public CompletableFuture<ButtonResponse> onNotMe(String reference, String clickerDiscordId) {
        Messages m = messages.get();
        UUID playerId = null;
        String ref = null;
        int dot = reference == null ? -1 : reference.indexOf('.');
        if (dot == 32 && reference.length() > 33) {
            try {
                String h = reference.substring(0, 32);
                playerId = new UUID(Long.parseUnsignedLong(h.substring(0, 16), 16),
                        Long.parseUnsignedLong(h.substring(16), 16));
                ref = reference.substring(33);
            } catch (RuntimeException e) {
                playerId = null;
            }
        }
        if (playerId == null || !DiscordIds.isValidSnowflake(clickerDiscordId)) {
            return CompletableFuture.completedFuture(ButtonResponse.accepted(m.plain(MessageKeys.DISCORD_NOT_ME_INVALID)));
        }
        final UUID id = playerId;
        final String linkRef = ref;
        final long now = clock.millis();
        final String[] outcome = {"invalid", null, null};
        return storage.update(id, null, r -> {
            if (!r.isLinked() || !linkRef.equals(r.linkRef())) {
                return r; // removed or re-linked meanwhile: this button is stale
            }
            outcome[1] = r.lastName();
            if (!clickerDiscordId.equals(r.discordId())) {
                outcome[0] = "wrong-user"; // never removes a link the clicker does not approve
                return r;
            }
            if (r.linkedAt() <= 0 || now - r.linkedAt() > LinkPolicy.NOT_ME_VALIDITY_MILLIS) {
                outcome[0] = "expired";
                return r;
            }
            outcome[0] = "removed";
            outcome[2] = r.discordName();
            return r.unlinked();
        }).handle((stored, error) -> {
            if (error != null) {
                logger.log(Level.WARNING, "Could not remove a link after 'This isn't me'", error);
                return ButtonResponse.rejected(messages.get().plain(MessageKeys.DISCORD_BUTTON_ERROR));
            }
            Messages now2 = messages.get();
            String player = outcome[1] == null ? "" : outcome[1];
            switch (outcome[0]) {
                case "removed":
                    records.updateRecord(id, stored.orElse(null));
                    scheduler.runSync(() -> {
                        afterUnlink(id, true);
                        announceUnlink(id, player, clickerDiscordId, outcome[2], null, true);
                    });
                    return ButtonResponse.accepted(now2.plain(MessageKeys.DISCORD_NOT_ME_DONE, "player", player,
                            "server", settings.get().serverName()));
                case "wrong-user":
                    return ButtonResponse.rejected(now2.plain(MessageKeys.DISCORD_REQUEST_INVALID));
                case "expired":
                    return ButtonResponse.accepted(now2.plain(MessageKeys.DISCORD_NOT_ME_EXPIRED, "player", player,
                            "server", settings.get().serverName()));
                default:
                    return ButtonResponse.accepted(now2.plain(MessageKeys.DISCORD_NOT_ME_INVALID));
            }
        });
    }

    /**
     * Sends a plain test DM (spec A3.3 link time, admin add, A3.6 setup) and reports the real outcome, bounded by
     * {@link #TEST_DM_TIMEOUT_TICKS} (a paced DM can wait longer than the 10 s the {@code /link} reply has; an
     * unanswered test counts as {@link DeliveryResult#ERROR}). Never completes exceptionally.
     *
     * @param discordId recipient
     * @param text      rendered text
     * @return the delivery result
     */
    public CompletableFuture<DeliveryResult> testDirectMessage(String discordId, String text) {
        CompletableFuture<DeliveryResult> out = new CompletableFuture<>();
        CompletableFuture<DeliveryResult> sent;
        try {
            sent = gateway.sendDirectMessage(discordId, text);
        } catch (RuntimeException e) {
            sent = CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        sent.whenComplete((r, e) -> out.complete(e != null || r == null ? DeliveryResult.ERROR : r));
        if (!out.isDone()) {
            try {
                scheduler.runLater(() -> out.complete(DeliveryResult.ERROR), TEST_DM_TIMEOUT_TICKS);
            } catch (RuntimeException e) {
                logger.log(Level.FINE, "Could not bound the test DM", e);
            }
        }
        return out;
    }

    /**
     * {@code /discord2fa untrust <player>} (spec A3.4): removes the stored IP hash and its expiry, so the next login
     * from any address is checked on Discord. Mirrors the result into the cache.
     *
     * @param playerId player UUID
     * @return true if a trusted (or known) IP was stored
     */
    public CompletableFuture<Boolean> untrust(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        AtomicBoolean had = new AtomicBoolean(false);
        return storage.update(playerId, null, r -> {
            if (r.ipHash() == null) {
                return r;
            }
            had.set(true);
            return r.withoutTrustedIp();
        }).thenApply(stored -> {
            if (stored != null && stored.isPresent()) {
                guard.clearName(stored.get().lastName()); // an owner who pressed Deny by mistake is let back in
            }
            if (had.get()) {
                mirror(playerId, stored);
            }
            return had.get();
        });
    }

    // ------------------------------------------------------------------ helpers

    /** Ends an AWAITING_LOGIN_PLUGIN hold that turned out not to be needed (server thread). */
    private void endAwaiting(Connection c) {
        AuthSession s = c.session;
        if (s == null || s.kind() != AuthSession.Kind.AWAITING_LOGIN_PLUGIN) {
            return;
        }
        s.resolve(AuthSession.Resolution.CANCELLED);
        cancelTimer(c);
        removeSession(c, s);
    }

    /** Removes the session if it is still registered and refreshes the command list of an online player. */
    private void removeSession(Connection c, AuthSession s) {
        boolean removed = sessions.remove(s);
        if (c.session == s) {
            c.session = null;
        }
        if (removed && s.kind().holdsPlayer() && c.player.isOnline()) {
            safely(() -> platform.refreshCommands(c.player));
        }
    }

    /** Cancels a session of an ended connection: resolve CANCELLED (DM edited only if this call won), remove. */
    private void cancelSession(AuthSession s) {
        if (s.resolve(AuthSession.Resolution.CANCELLED) && s.discordId() != null) {
            resolveRequest(s, MessageKeys.DISCORD_CANCELLED);
        }
        sessions.remove(s);
    }

    private void resolveRequest(AuthSession s, String key) {
        try {
            gateway.resolveRequest(s.id(), messages.get().plain(key, "player", s.playerName()));
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not resolve the Discord request of " + s.playerName(), e);
        }
    }

    private void notifyAdmins(Settings current, String text) {
        Settings.Notifications n = current.notifications();
        if (!n.hasRecipients()) {
            return;
        }
        try {
            gateway.notifyAdmins(n.adminIds(), n.channelId(), text);
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Admin notification failed", e);
        }
    }

    private void fire(Event event) {
        try {
            server.getPluginManager().callEvent(event);
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "A listener of " + event.getEventName() + " failed", e);
        }
    }

    /** @return true if the player is offline afterwards (a cancelled or failed kick returns false) */
    private boolean kick(Player player, String key, String... placeholders) {
        try {
            if (player.isOnline()) {
                player.kickPlayer(messages.get().get(key, placeholders));
            }
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "Could not kick " + player.getName(), e);
        }
        return !player.isOnline();
    }

    /**
     * Kicks and makes sure the player stays frozen until gone: when the kick does not take effect
     * ({@code PlayerKickEvent} cancelled by another plugin, an exception), the given session stays registered, or a
     * resolved holding session is registered for the player, and the kick is repeated every second. Only when the
     * player is offline is the hold removed. Server thread.
     */
    private void kickAndHold(Connection c, Player player, AuthSession s, String key) {
        // v3 kick-message shows the rights left (%rights%)
        String[] placeholders = s == null ? new String[0]
                : new String[] {"attempts", String.valueOf(Math.max(0, s.attemptsLeft()))};
        if (kick(player, key, placeholders)) {
            if (s != null) {
                if (c != null) {
                    removeSession(c, s);
                } else {
                    sessions.remove(s);
                }
            }
            return;
        }
        AuthSession hold = s;
        if (hold == null || !isRegistered(hold)) {
            long now = clock.millis();
            hold = AuthSession.builder(codes.sessionId(), AuthSession.Kind.CHALLENGE, player.getUniqueId(),
                    player.getName()).window(now, now).attempts(1).build();
            hold.resolve(AuthSession.Resolution.CANCELLED); // no buttons, no codes: a frozen player waiting for the kick
            sessions.register(hold);
            if (c != null) {
                c.session = hold;
            }
        }
        kickHolds.put(player, hold);
        // RUNTIME-FINDINGS 4: on current Paper the disconnect completes after kickPlayer returns, so "still online"
        // right after the kick is normal. Only a player still online one tick later (or a second later) means the
        // kick really did not happen; only then warn.
        AuthSession held = hold;
        boolean[] warned = {false};
        Runnable stillThere = () -> {
            if (!warned[0] && isRegistered(held) && player.isOnline()) {
                warned[0] = true;
                logger.warning("The kick of " + player.getName() + " did not take effect (cancelled by another"
                        + " plugin?); the player stays frozen and is kicked again every second");
            }
        };
        try {
            scheduler.runLater(stillThere, 1L);
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not schedule the kick check", e);
        }
        Scheduler.Task[] self = new Scheduler.Task[1];
        self[0] = scheduler.runTimer(() -> {
            if (!isRegistered(held)) {
                self[0].cancel();
                kickHolds.remove(player, held);
                return;
            }
            stillThere.run();
            if (kick(player, key, placeholders)) {
                self[0].cancel();
                kickHolds.remove(player, held);
                sessions.remove(held);
                if (c != null && c.session == held) {
                    c.session = null;
                }
            }
        }, 20L, 20L);
        if (c != null) {
            cancelTimer(c);
            c.timer = self[0];
        }
    }

    private void mirror(UUID id, Optional<PlayerRecord> stored) {
        records.updateRecord(id, stored == null ? null : stored.orElse(null));
    }

    private boolean isRegistered(AuthSession s) {
        return sessions.byPlayer(s.playerId()).orElse(null) == s;
    }

    /** @return true if {@code s} is the connection's registered session and the player is online */
    private boolean isCurrent(Connection c, AuthSession s) {
        return c.session == s && s.isBoundTo(c.nonce) && isRegistered(s) && connections.get(s.playerId()) == c
                && c.player.isOnline();
    }

    private Connection connectionOf(AuthSession s) {
        Connection c = connections.get(s.playerId());
        return c != null && c.session == s && s.isBoundTo(c.nonce) ? c : null;
    }

    /** spec A3.1: the session belongs to this connection (nonce) and the connection's address did not change. */
    private boolean bound(Connection c, AuthSession s) {
        return s.isBoundTo(c.nonce) && Objects.equals(c.address, normalizedAddress(c.player));
    }

    /** @return the server salt, or null when storage has none yet (unsalted backup hashes then) */
    private String saltOrNull() {
        try {
            String salt = storage.serverSalt();
            return salt == null || salt.isEmpty() ? null : salt;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@code bedrock-policy} (spec A3.5): true if this Bedrock player is not challenged at all. */
    private boolean isBedrockExempt(Player player) {
        Predicate<UUID> check = bedrockCheck;
        if (check == null) {
            return false;
        }
        boolean bedrock;
        try {
            bedrock = check.test(player.getUniqueId());
        } catch (RuntimeException e) {
            bedrock = false; // unknown = Java rules (challenged)
        }
        RecordCache.Entry entry = records.get(player.getUniqueId()).orElse(null);
        return bedrockExempt(settings.get().bedrockPolicy(), bedrock, entry != null && entry.isLinked(),
                player.hasPermission(PERMISSION_REQUIRED), player.hasPermission(PERMISSION_ALWAYS_ASK));
    }

    /**
     * @return true if {@code bedrock-policy} exempts a player: EXEMPT → every Bedrock player; REQUIRE → nobody;
     * STAFF_ONLY → Bedrock players WITHOUT a link (own or DiscordSRV) and without {@code discord2fa.required} /
     * {@code discord2fa.alwaysask}. A linked Bedrock player is always challenged under STAFF_ONLY (A4 fix pass H1:
     * Discord2FA 3 challenged every linked player, and the appended default must not remove that protection).
     */
    static boolean bedrockExempt(Settings.BedrockPolicy policy, boolean bedrock, boolean linked, boolean required,
                                 boolean alwaysAsk) {
        if (!bedrock || policy == null) {
            return false;
        }
        switch (policy) {
            case EXEMPT:
                return true;
            case STAFF_ONLY:
                return !linked && !required && !alwaysAsk;
            case REQUIRE:
            default:
                return false;
        }
    }

    private static boolean isSeatedKind(AuthSession.Kind kind) {
        return kind == AuthSession.Kind.CHALLENGE || kind == AuthSession.Kind.LINK_REQUIRED;
    }

    private static void cancelTimer(Connection c) {
        Scheduler.Task t = c.timer;
        c.timer = null;
        if (t != null) {
            t.cancel();
        }
    }

    private void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Discord2FA presentation step failed", e);
        }
    }

    private static String addressOf(Player player) {
        try {
            InetSocketAddress address = player.getAddress();
            InetAddress inet = address == null ? null : address.getAddress();
            return inet == null ? null : inet.getHostAddress();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String normalizedAddress(Player player) {
        String ip = addressOf(player);
        return ip == null ? null : IpAddresses.normalize(ip);
    }

    private static String describe(Throwable t) {
        Throwable cause = t;
        while ((cause instanceof ExecutionException || cause instanceof java.util.concurrent.CompletionException)
                && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
    }

    /** State of one connection (one Player object). Fields are written on the server thread. */
    private static final class Connection {
        private final Player player;
        private final UUID uuid;
        private final String name;
        private final long token;
        private final String ipHash;
        /** Normalised clear-text address (memory only, never stored or logged; deny commands, binding check). */
        private final String address;
        private final String maskedIp;
        /** Random per-join nonce (spec A3.1); every session of this connection carries it. */
        private final String nonce;
        /** Public address: a trusted IP may be granted and honoured (FIX security-trusted-ip-nonpublic-address). */
        private final boolean trustable;
        private volatile AuthSession session;
        private volatile Scheduler.Task timer;
        private volatile boolean verified;
        private volatile boolean fresh;
        private volatile boolean waived;
        private volatile boolean backupPending;
        private volatile long backupDeadline;
        /** The CHALLENGE started with the attempt window used up (FIX: no second punishment), or null. */
        private volatile AuthSession lockedSession;
        /** Pending confirmation for new backup codes (an UNLINK_CONFIRM-kind session) and what Approve runs. */
        private volatile AuthSession backupConfirm;
        private volatile Runnable backupAction;
        /** A5.1.5: a delayed start after the login plugin's login is scheduled. */
        private volatile boolean decidePending;
        /** A5.1.5: the CHALLENGE now being started follows the login plugin's login ("step 2" line). */
        private volatile boolean afterLoginPlugin;
        /** A5.1.6: the request of this session went to the fallback channel, not to the DMs. */
        private volatile AuthSession channelSession;
        private long lastShown = -1L;
        /** Set only after a successful countdown send for the current hold. Server thread only. */
        private long countdownVisibleUntil;
        /** A6 follow-up: {@link #join} is deciding this connection inside {@code PlayerJoinEvent}. */
        private boolean inJoinEvent;
        /** A6 follow-up: the start block waiting for the join broadcast, and the chat queued behind it. */
        private Runnable pendingStart;
        private List<Runnable> pendingAfterStart;
        /** A6.3: when the chat reminds during the current hold (made at the start of the hold). */
        private java.util.NavigableMap<Long, ReminderPlan.Line> plan = java.util.Collections.emptyNavigableMap();

        private Connection(Player player, long token, String ipHash, String address, String nonce) {
            this.player = player;
            this.uuid = player.getUniqueId();
            this.name = player.getName();
            this.token = token;
            this.ipHash = ipHash;
            this.address = address;
            this.maskedIp = address == null ? "unknown" : IpAddresses.mask(address);
            this.nonce = nonce;
            this.trustable = address != null && isPublicAddress(address);
        }
    }
}
