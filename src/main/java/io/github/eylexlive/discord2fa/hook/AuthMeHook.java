package io.github.eylexlive.discord2fa.hook;

import fr.xephi.authme.events.LoginEvent;
import io.github.eylexlive.discord2fa.auth.AuthService;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * AuthMe integration (spec 5.1). Package E owns the bodies.
 *
 * <p>Contract:
 * <ul>
 *   <li>Compiled against {@code fr.xephi:authme:5.6.0-SNAPSHOT} (provided). This class references AuthMe types,
 *       so Integration must load it only when {@code authme-support: true} and the AuthMe plugin is enabled
 *       ({@code PluginManager#isPluginEnabled("AuthMe")}); otherwise it is never touched. All other AuthMe calls
 *       go through the package-private {@code AuthMeApiAccess}; a {@link LinkageError} from an unexpected AuthMe
 *       version is caught there and degrades the hook (see {@link #isLoginStepDone}). Only members present with
 *       the same descriptor in AuthMe 5.6.0-SNAPSHOT, 5.7.0 and authme-core 6.0.1 are used (docs/v4-notes/E.md).</li>
 *   <li>Listens to {@code fr.xephi.authme.events.LoginEvent} (fired on the server thread after every successful
 *       AuthMe login: password, TOTP, register with auto-login, session resume, force login from the API, the
 *       {@code /authme forcelogin} command and the proxy messaging channel, 6.x premium bypass; not cancellable;
 *       full path list in E.md section A.3) at MONITOR and calls {@link AuthService#onLoginPluginLogin(Player)}.
 *       An asynchronous {@code LoginEvent} (never seen in AuthMe's code; Folia is out of scope) is ignored with
 *       one warning, and the poll picks the player up on the server thread.</li>
 *   <li>Integration calls {@link AuthService#setLoginPluginActive(boolean) setLoginPluginActive(true)} and
 *       {@link AuthService#setLoginPluginAuthCheck setLoginPluginAuthCheck(hook::isLoginStepDone)} after
 *       registering it (CONTRACT REQUEST in E.md: F.md names {@code hook::isAuthenticated}, which leaves players
 *       whom AuthMe never logs in held forever).</li>
 *   <li>{@link #isAuthenticated(Player)} wraps {@code AuthMeApi.getInstance().isAuthenticated(player)}. Used after a
 *       plugin reload for players who were already logged in. Server thread only. Never throws (false on any
 *       error).</li>
 *   <li>{@link #isLoginStepDone(Player)}: the poll predicate for {@code AWAITING_LOGIN_PLUGIN} players. Server
 *       thread only. Never throws.</li>
 *   <li>{@link #close()} on disable (CONTRACT REQUEST): stops the registration-lookup thread.</li>
 * </ul>
 */
public final class AuthMeHook implements Listener {

    /** Consecutive polls on which {@code isAuthenticated} must be true before the poll advances the player. */
    static final int AUTH_DEBOUNCE_POLLS = 2;

    /** Polls between two registration lookups after a failed one. */
    static final int LOOKUP_RETRY_POLLS = 10;

    private static final String CAUSE_UNUSABLE = "unusable";
    private static final String CAUSE_ERROR = "error";
    private static final String CAUSE_ASYNC = "async-event";
    private static final String CAUSE_LOOKUP = "registration-lookup";
    private static final String CAUSE_AUTH_CHECK = "auth-check";
    private static final String CAUSE_CONFIG = "registration-config";

    private final AuthService auth;
    private final Logger logger;
    private final AuthMeAccess access;
    private final ExecutorService lookups;
    private final OnceLog log;
    private final Map<UUID, PollState> states = new ConcurrentHashMap<>();
    /** AuthMe's login destination (FIX regressions-issue2-authme-redirect); written by the lookup thread. */
    private volatile String loginRedirect = "";

    /**
     * @param auth   the flow
     * @param logger plugin logger
     */
    public AuthMeHook(AuthService auth, Logger logger) {
        this(auth, logger, AuthMeApiAccess.create(), newLookupExecutor());
    }

    /** Test seam: the AuthMe API and the executor for the blocking registration lookup. */
    AuthMeHook(AuthService auth, Logger logger, AuthMeAccess access, ExecutorService lookups) {
        this.auth = Objects.requireNonNull(auth, "auth");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.access = Objects.requireNonNull(access, "access");
        this.lookups = Objects.requireNonNull(lookups, "lookups");
        this.log = new OnceLog(logger, "AuthMe hook: ");
    }

    /**
     * AuthMe finished a login for this player. Server thread (AuthMe schedules the sync part of every login on the
     * main thread before firing the event).
     *
     * @param event AuthMe's login event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onAuthMeLogin(LoginEvent event) {
        if (event.isAsynchronous()) {
            log.once(CAUSE_ASYNC, Level.WARNING, "ignored an asynchronous LoginEvent; the once-per-second check "
                    + "will start the Discord step on the server thread instead.");
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        states.remove(player.getUniqueId());
        auth.onLoginPluginLogin(player);
    }

    /** Drops the per-connection poll state. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            states.remove(player.getUniqueId());
        }
    }

    /**
     * @param player online player
     * @return true if AuthMe considers the player logged in
     */
    public boolean isAuthenticated(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return access.usable() && access.isAuthenticated(player);
        } catch (RuntimeException | LinkageError e) {
            log.once(CAUSE_AUTH_CHECK, Level.WARNING, "isAuthenticated failed (" + e.getClass().getName()
                    + "); treating the player as not logged in.");
            return false;
        }
    }

    /**
     * Poll predicate for players held as {@code AWAITING_LOGIN_PLUGIN} (server thread, once per second): true when
     * AuthMe has finished with this connection, so the Discord step may start. The Discord challenge holds the
     * player either way, so every "cannot tell" answer is {@code true} (start the challenge now) rather than
     * {@code false} (hold forever without a message).
     * <ol>
     *   <li>AuthMe unusable (API missing, plugin disabled or replaced by a reload, linkage error) → true, logged once:
     *       the hook degrades to "no login plugin".</li>
     *   <li>Unrestricted name or NPC → true (AuthMe never logs them in).</li>
     *   <li>{@code isAuthenticated} true on {@value #AUTH_DEBOUNCE_POLLS} consecutive polls → true. AuthMe marks the
     *       player authenticated on its async thread up to a tick before its sync part (teleport, inventory
     *       restore, {@code LoginEvent}); the debounce lets the event start the challenge after that part.</li>
     *   <li>Not registered in AuthMe <i>and</i> AuthMe's {@code settings.registration.force} is false → true
     *       (AuthMe never logs such a player in). With forced registration (AuthMe's default) an unregistered
     *       player keeps waiting: AuthMe registers and then logs them in, and starting the Discord step earlier
     *       would block {@code /register} (LINK_REQUIRED lets only {@code /discord2fa link} through, which AuthMe in
     *       turn blocks before login). Both lookups block (AuthMe's database, AuthMe's {@code config.yml}), so they
     *       run once per connection on a hook thread and are read on a later poll; an unreadable config counts as
     *       forced, a failed registration lookup keeps waiting and is retried every
     *       {@value #LOOKUP_RETRY_POLLS} polls.</li>
     *   <li>Otherwise false.</li>
     * </ol>
     *
     * @param player online player
     * @return whether the Discord step may start for this player
     */
    public boolean isLoginStepDone(Player player) {
        if (player == null) {
            return false;
        }
        UUID id = player.getUniqueId();
        try {
            if (!access.usable()) {
                states.remove(id);
                log.once(CAUSE_UNUSABLE, Level.WARNING, "AuthMe is disabled, not ready or was reloaded; players "
                        + "waiting for the AuthMe login get the Discord step now. Restart the server after "
                        + "reloading AuthMe.");
                return true;
            }
            if (access.isUnrestricted(player) || access.isNpc(player)) {
                states.remove(id);
                return true;
            }
            PollState state = stateFor(player);
            if (access.isAuthenticated(player)) {
                if (++state.authenticatedPolls >= AUTH_DEBOUNCE_POLLS) {
                    states.remove(id);
                    return true;
                }
                return false;
            }
            state.authenticatedPolls = 0;
            Registration registration = state.registration;
            if (registration == Registration.ABSENT_OPTIONAL) {
                states.remove(id);
                return true;
            }
            if (registration == Registration.FAILED && ++state.pollsSinceFailure >= LOOKUP_RETRY_POLLS) {
                state.pollsSinceFailure = 0;
                registration = Registration.UNKNOWN;
            }
            if (registration == Registration.UNKNOWN) {
                startLookup(state, player.getName());
            }
            log.recovered(CAUSE_UNUSABLE, CAUSE_ERROR);
            return false;
        } catch (RuntimeException | LinkageError e) {
            states.remove(id);
            log.once(CAUSE_ERROR, Level.WARNING, "AuthMe API call failed (" + e.getClass().getName() + "); players "
                    + "waiting for the AuthMe login get the Discord step now.");
            return true;
        }
    }

    /**
     * FIX regressions-issue2-authme-redirect: reads AuthMe's login redirect once, on the lookup thread (file I/O),
     * and logs one WARNING when AuthMe will move logged-in players to another backend before the Discord approval.
     * Discord2FA does not fight the redirect (AuthMe's own scheduled task); it names it, here and in
     * {@code /discord2fa setup}. An unreadable config is logged at FINE only (the registration read already warns).
     * Any thread; never throws.
     */
    public void checkLoginRedirect() {
        try {
            lookups.execute(() -> {
                String destination;
                try {
                    destination = access.loginRedirect();
                } catch (Exception | LinkageError e) {
                    logger.log(Level.FINE, "AuthMe hook: could not read Hooks.sendPlayerTo from AuthMe's config.yml ("
                            + e.getClass().getName() + ")");
                    return;
                }
                if (destination == null || destination.isEmpty()) {
                    return;
                }
                loginRedirect = destination;
                logger.warning("AuthMe sends logged-in players to the server '" + destination + "' (Hooks.bungeecord"
                        + " + Hooks.sendPlayerTo in AuthMe's config.yml) about half a second after the AuthMe login,"
                        + " BEFORE the Discord approval. The Discord check only protects the server it runs on:"
                        + " install Discord2FA on '" + destination + "' too (same MySQL storage), or turn off"
                        + " Hooks.sendPlayerTo. See /discord2fa setup.");
            });
        } catch (RejectedExecutionException e) {
            logger.fine("AuthMe hook: the login-redirect check could not be queued");
        }
    }

    /** @return AuthMe's login destination as read by {@link #checkLoginRedirect()}, empty if none or not read yet */
    public String loginRedirect() {
        return loginRedirect;
    }

    /** Stops the registration-lookup thread and forgets all poll state. Idempotent. */
    public void close() {
        lookups.shutdown();
        states.clear();
    }

    /** @return number of tracked connections (tests) */
    int trackedConnections() {
        return states.size();
    }

    private PollState stateFor(Player player) {
        UUID id = player.getUniqueId();
        PollState state = states.get(id);
        if (state == null || state.player != player) {
            state = new PollState(player);
            states.put(id, state);
        }
        return state;
    }

    private void startLookup(PollState state, String name) {
        state.registration = Registration.PENDING;
        try {
            lookups.execute(() -> {
                Registration result;
                try {
                    result = access.isRegistered(name) ? Registration.PRESENT : absentRegistration();
                } catch (RuntimeException | LinkageError e) {
                    log.once(CAUSE_LOOKUP, Level.WARNING, "AuthMe registration lookup failed ("
                            + e.getClass().getName() + "); still waiting for the AuthMe login, retrying.");
                    result = Registration.FAILED;
                }
                state.registration = result;
            });
        } catch (RejectedExecutionException e) {
            // Queue full or closed: try again on the next poll.
            state.registration = Registration.UNKNOWN;
        }
    }

    /** Lookup thread: the player has no AuthMe account; does AuthMe force registration? */
    private Registration absentRegistration() {
        try {
            return access.registrationOptional() ? Registration.ABSENT_OPTIONAL : Registration.ABSENT_FORCED;
        } catch (Exception | LinkageError e) {
            log.once(CAUSE_CONFIG, Level.WARNING, "could not read settings.registration.force from AuthMe's "
                    + "config.yml (" + e.getClass().getName() + "); assuming forced registration (AuthMe default).");
            return Registration.ABSENT_FORCED;
        }
    }

    private static ExecutorService newLookupExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(64), runnable -> {
                    Thread thread = new Thread(runnable, "Discord2FA-AuthMe-lookup");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** AuthMe registration of the connection's name, as far as the hook knows. */
    enum Registration {
        /** Not looked up yet (or retry due). */
        UNKNOWN,
        /** Lookup queued or running. */
        PENDING,
        /** Registered: AuthMe will log the player in (password, session, ...). */
        PRESENT,
        /** Not registered and AuthMe forces registration: AuthMe will register and log the player in. */
        ABSENT_FORCED,
        /** Not registered and registration is optional: AuthMe never logs this player in. */
        ABSENT_OPTIONAL,
        /** The registration lookup failed; retried after {@value AuthMeHook#LOOKUP_RETRY_POLLS} polls. */
        FAILED
    }

    /** Per-connection poll state; {@code registration} is written by the lookup thread. */
    static final class PollState {
        final Player player;
        int authenticatedPolls;
        int pollsSinceFailure;
        volatile Registration registration = Registration.UNKNOWN;

        PollState(Player player) {
            this.player = player;
        }
    }
}
