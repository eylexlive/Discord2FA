package io.github.eylexlive.discord2fa.hook;

import io.github.eylexlive.discord2fa.core.DiscordIds;
import io.github.eylexlive.discord2fa.core.ExternalLinkSource;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * DiscordSRV account links as an {@link ExternalLinkSource} (spec 5.5, {@code discordsrv-links}). Package E
 * owns the bodies.
 *
 * <p>Contract:
 * <ul>
 *   <li>Compiled against {@code com.discordsrv:discordsrv:1.29.0} (provided). Integration creates it only when
 *       {@code discordsrv-links: true} and DiscordSRV is enabled. This class itself references no DiscordSRV
 *       type: those live in the package-private {@code DiscordSrvApiAccess}, created lazily inside a
 *       {@code catch (LinkageError)}, so constructing the hook never fails, and a missing or incompatible DiscordSRV
 *       makes every look-up FAILED.</li>
 *   <li>{@link #lookup(UUID, Duration)} → {@code DiscordSRV.getPlugin().getAccountLinkManager()
 *       .getDiscordIdBypassCache(uuid)} ({@code getDiscordId} where the former is missing; both verified in
 *       1.29.0 and 1.30.5). The bypass variant is used because the JDBC back-end caches a null produced by a failed
 *       query for up to 3 minutes (E.md B.2); on the file back-ends both are the same in-memory read. Called only
 *       off the server thread (pre-login). It may block (JDBC), so it runs on the hook's own bounded daemon
 *       executor and the caller waits at most {@code timeout}; a late call is abandoned, never interrupted (an
 *       interrupt could break DiscordSRV's shared JDBC connection). Result mapping:
 *       <ul>
 *         <li>valid snowflake → {@code Lookup.linked(id)};</li>
 *         <li>null from a successful look-up → {@code Lookup.notLinked()};</li>
 *         <li>an invalid Discord id → {@code Lookup.failed()} (logged without the value);</li>
 *         <li>{@code Lookup.failed()} (logged once per cause until a look-up succeeds again, never with ids):
 *             DiscordSRV classes missing or incompatible, plugin not enabled (also an old instance after a reload),
 *             {@code DiscordSRV.isReady == false} before or after the call, no account link manager, any
 *             exception, timeout, non-positive timeout, executor queue full or closed, and <b>DiscordSRV logging an
 *             error on the look-up thread during the call</b> (its JDBC back-end swallows {@code SQLException} and
 *             returns null; see {@code SevereDetector}). If DiscordSRV's logger does not pass SEVERE records the
 *             detector is blind, and a null from a non-file back-end is FAILED as well.</li>
 *       </ul>
 *       On failure, AuthService applies {@code on-storage-failure} to previously observed external
 *       links. Other players still follow the server's required-account policy.</li>
 *   <li>{@link #isAvailable()}: DiscordSRV enabled, {@code DiscordSRV.isReady} and a link manager present; false on
 *       any error. Cheap, any thread.</li>
 *   <li>{@link #close()} on disable (CONTRACT REQUEST in E.md): detaches the log handler from DiscordSRV's logger
 *       and stops the executor; later look-ups are FAILED.</li>
 *   <li>Never uses DiscordSRV's JDA (non-goal).</li>
 * </ul>
 */
public final class DiscordSrvHook implements ExternalLinkSource {

    static final String CAUSE_MISSING = "missing";
    static final String CAUSE_DISABLED = "disabled";
    static final String CAUSE_REPLACED = "replaced";
    static final String CAUSE_NOT_READY = "not-ready";
    static final String CAUSE_NO_MANAGER = "no-manager";
    static final String CAUSE_EXCEPTION = "exception";
    static final String CAUSE_TIMEOUT = "timeout";
    static final String CAUSE_BUSY = "busy";
    static final String CAUSE_ERROR_LOGGED = "error-logged";
    static final String CAUSE_BLIND = "blind";
    static final String CAUSE_INVALID_ID = "invalid-id";
    static final String CAUSE_CLOSED = "closed";
    static final String CAUSE_NOT_INSTALLED = "not-installed";

    /** {@link #state()} answers (plain English, for the console and {@code /discord2fa setup}). */
    public static final String STATE_READY = "ready";
    public static final String STATE_DISABLED = "DiscordSRV is disabled (without a working bot token or after a start-up"
            + " error it disables itself)";
    public static final String STATE_NOT_INSTALLED = "DiscordSRV is not installed";
    public static final String STATE_NOT_READY = "DiscordSRV is not ready (still starting, or its bot is not connected)";
    public static final String STATE_NO_MANAGER = "DiscordSRV has no account link manager";
    public static final String STATE_REPLACED = "DiscordSRV was reloaded; restart the server";
    public static final String STATE_INCOMPATIBLE = "DiscordSRV classes are missing or incompatible";
    public static final String STATE_CLOSED = "the hook is closed";

    /** Causes cleared (with one "working again" line) by an answered look-up. */
    private static final String[] RECOVERABLE = {CAUSE_MISSING, CAUSE_DISABLED, CAUSE_REPLACED, CAUSE_NOT_READY,
            CAUSE_NO_MANAGER, CAUSE_EXCEPTION, CAUSE_TIMEOUT, CAUSE_BUSY, CAUSE_ERROR_LOGGED, CAUSE_NOT_INSTALLED};

    private final Logger logger;
    private final Supplier<DiscordSrvAccess> accessFactory;
    private final Supplier<Boolean> pluginState;
    private final ExecutorService executor;
    private final OnceLog log;
    private final SevereDetector detector = new SevereDetector();
    private final Object attachLock = new Object();

    private volatile DiscordSrvAccess access;
    private Logger attachedTo;
    private volatile boolean closed;

    /** @param logger plugin logger */
    public DiscordSrvHook(Logger logger) {
        // A lambda, not a method reference: DiscordSrvApiAccess is resolved only when the factory runs (inside
        // access(), under catch (LinkageError)), never while this constructor runs.
        this(logger, () -> DiscordSrvApiAccess.create(), DiscordSrvHook::bukkitPluginState, newExecutor());
    }

    /** Test seam: the DiscordSRV access factory and the look-up executor (plugin state: not checked). */
    DiscordSrvHook(Logger logger, Supplier<DiscordSrvAccess> accessFactory, ExecutorService executor) {
        this(logger, accessFactory, () -> Boolean.TRUE, executor);
    }

    /**
     * Test seam.
     *
     * @param pluginState A5.1.1 (P2): DiscordSRV's state through the Bukkit API, asked BEFORE any DiscordSRV class
     *                    is touched (a disabled plugin's classes can no longer be loaded, which used to be reported
     *                    as "classes missing"): null = not installed, FALSE = installed but disabled, TRUE = enabled
     */
    DiscordSrvHook(Logger logger, Supplier<DiscordSrvAccess> accessFactory, Supplier<Boolean> pluginState,
                   ExecutorService executor) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.accessFactory = Objects.requireNonNull(accessFactory, "accessFactory");
        this.pluginState = Objects.requireNonNull(pluginState, "pluginState");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.log = new OnceLog(logger, "DiscordSRV links: ");
    }

    /** Production plugin state (Bukkit API only, no DiscordSRV type). */
    private static Boolean bukkitPluginState() {
        org.bukkit.plugin.Plugin plugin = org.bukkit.Bukkit.getPluginManager().getPlugin("DiscordSRV");
        return plugin == null ? null : plugin.isEnabled();
    }

    /** @return the Bukkit state, TRUE when it cannot be asked (the DiscordSRV checks below still run) */
    private Boolean pluginState() {
        try {
            return pluginState.get();
        } catch (RuntimeException | LinkageError e) {
            return Boolean.TRUE;
        }
    }

    /**
     * A5.1.1 (P3): DiscordSRV's state in plain words, for the start-up warning and {@code /discord2fa setup}. Cheap,
     * any thread, never throws, never logs.
     *
     * @return {@link #STATE_READY} or the reason it is not usable
     */
    public String state() {
        if (closed) {
            return STATE_CLOSED;
        }
        Boolean installed = pluginState();
        if (installed == null) {
            return STATE_NOT_INSTALLED;
        }
        if (!installed) {
            return STATE_DISABLED;
        }
        try {
            DiscordSrvAccess a = access();
            if (a == null) {
                return STATE_INCOMPATIBLE;
            }
            switch (a.snapshot().state) {
                case READY:
                    return STATE_READY;
                case DISABLED:
                    return STATE_DISABLED;
                case REPLACED:
                    return STATE_REPLACED;
                case NO_MANAGER:
                    return STATE_NO_MANAGER;
                default:
                    return STATE_NOT_READY;
            }
        } catch (RuntimeException | LinkageError e) {
            return STATE_INCOMPATIBLE;
        }
    }

    @Override
    public String name() {
        return "DiscordSRV";
    }

    @Override
    public boolean isAvailable() {
        if (closed) {
            return false;
        }
        Boolean installed = pluginState();
        if (installed == null || !installed) {
            return false;
        }
        try {
            DiscordSrvAccess a = access();
            return a != null && a.snapshot().state == DiscordSrvAccess.State.READY;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    @Override
    public Lookup lookup(UUID playerId, Duration timeout) {
        Objects.requireNonNull(playerId, "playerId");
        if (closed) {
            log.once(CAUSE_CLOSED, Level.WARNING, "look-up after shutdown; treated as failed.");
            return Lookup.failed();
        }
        long nanos;
        try {
            nanos = timeout == null ? 0 : timeout.toNanos();
        } catch (ArithmeticException e) {
            nanos = Long.MAX_VALUE;
        }
        if (nanos <= 0) {
            log.once(CAUSE_TIMEOUT, Level.WARNING, "no time left for the look-up (storage.load-timeout-seconds); "
                    + "treated as failed.");
            return Lookup.failed();
        }
        Future<Lookup> future;
        try {
            future = executor.submit(() -> lookupNow(playerId));
        } catch (RejectedExecutionException e) {
            log.once(CAUSE_BUSY, Level.WARNING, "too many look-ups waiting for DiscordSRV; treated as failed.");
            return Lookup.failed();
        }
        try {
            Lookup result = future.get(nanos, TimeUnit.NANOSECONDS);
            return result == null ? Lookup.failed() : result;
        } catch (TimeoutException e) {
            future.cancel(false);
            log.once(CAUSE_TIMEOUT, Level.WARNING, "DiscordSRV did not answer within the look-up timeout; treated as "
                    + "failed (on-storage-failure applies).");
            return Lookup.failed();
        } catch (InterruptedException e) {
            future.cancel(false);
            Thread.currentThread().interrupt();
            return Lookup.failed();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            log.once(CAUSE_EXCEPTION, Level.WARNING, "look-up failed (" + cause.getClass().getName()
                    + "); treated as failed.");
            return Lookup.failed();
        } catch (RuntimeException e) {
            log.once(CAUSE_EXCEPTION, Level.WARNING, "look-up failed (" + e.getClass().getName()
                    + "); treated as failed.");
            return Lookup.failed();
        }
    }

    /**
     * Detaches the log handler and stops the executor without interrupting a running look-up. Idempotent.
     */
    public void close() {
        closed = true;
        executor.shutdown();
        synchronized (attachLock) {
            if (attachedTo != null) {
                try {
                    attachedTo.removeHandler(detector);
                } catch (RuntimeException ignored) {
                    // a logger that refuses removal keeps an inert handler
                }
                attachedTo = null;
            }
        }
    }

    /** Runs on the executor thread. Never throws. */
    Lookup lookupNow(UUID playerId) {
        Boolean installed = pluginState();
        if (installed == null) {
            log.once(CAUSE_NOT_INSTALLED, Level.WARNING, "DiscordSRV is not installed (any more); only players seen"
                    + " with a DiscordSRV link before are refused (on-storage-failure applies to them).");
            return Lookup.failed();
        }
        if (!installed) {
            return notReady(DiscordSrvAccess.State.DISABLED);
        }
        try {
            DiscordSrvAccess a = access();
            if (a == null) {
                return missing(null);
            }
            DiscordSrvAccess.Snapshot snapshot = a.snapshot();
            if (snapshot.state != DiscordSrvAccess.State.READY) {
                return notReady(snapshot.state);
            }
            boolean canSee = attach(snapshot.logger);
            detector.arm();
            String value;
            boolean errorLogged;
            try {
                value = snapshot.query.discordId(playerId);
            } finally {
                errorLogged = detector.disarm();
            }
            if (errorLogged) {
                log.once(CAUSE_ERROR_LOGGED, Level.WARNING, "DiscordSRV logged an error during a link look-up "
                        + "(see its message above); treated as failed, not as 'not linked'.");
                return Lookup.failed();
            }
            if (!snapshot.query.stillReady()) {
                return notReady(DiscordSrvAccess.State.NOT_READY);
            }
            if (value == null) {
                if (!canSee && !snapshot.fileBackend) {
                    log.once(CAUSE_BLIND, Level.WARNING, "DiscordSRV's logger hides SEVERE records, so a database "
                            + "error cannot be told apart from 'not linked'; every 'not linked' answer from its "
                            + "database back-end is treated as failed.");
                    return Lookup.failed();
                }
                log.recovered(RECOVERABLE);
                return Lookup.notLinked();
            }
            String id = value.trim();
            if (!DiscordIds.isValidSnowflake(id)) {
                // A7.4 (F2): a value that is not an id is a broken answer, not "not linked" (which would count
                // towards forgetting the player's DiscordSRV link)
                log.once(CAUSE_INVALID_ID, Level.WARNING, "DiscordSRV returned a value that is not a Discord id; "
                        + "treated as failed, not as 'not linked'.");
                return Lookup.failed();
            }
            log.recovered(RECOVERABLE);
            return Lookup.linked(id);
        } catch (LinkageError e) {
            return missing(e);
        } catch (RuntimeException e) {
            log.once(CAUSE_EXCEPTION, Level.WARNING, "look-up failed (" + e.getClass().getName()
                    + "); treated as failed.");
            return Lookup.failed();
        }
    }

    /** @return whether the detector is attached to {@code target} (tests) */
    boolean isAttachedTo(Logger target) {
        synchronized (attachLock) {
            return target != null && attachedTo == target;
        }
    }

    /** @return the log helper (tests) */
    OnceLog onceLog() {
        return log;
    }

    private Lookup missing(LinkageError e) {
        log.once(CAUSE_MISSING, Level.WARNING, "DiscordSRV classes are missing or incompatible"
                + (e == null ? "" : " (" + e.getClass().getName() + ")") + "; DiscordSRV links cannot be checked: "
                + "players seen with a DiscordSRV link before are refused (on-storage-failure applies to them), "
                + "everyone else joins as not linked through DiscordSRV.");
        return Lookup.failed();
    }

    private Lookup notReady(DiscordSrvAccess.State state) {
        switch (state) {
            case DISABLED:
                log.once(CAUSE_DISABLED, Level.WARNING, "DiscordSRV is installed but disabled (it disables itself "
                        + "without a working bot token or after a start-up error); players seen with a DiscordSRV "
                        + "link before are refused (on-storage-failure applies to them), everyone else joins as not "
                        + "linked through DiscordSRV.");
                break;
            case REPLACED:
                log.once(CAUSE_REPLACED, Level.WARNING, "DiscordSRV was reloaded; Discord2FA is still bound to the "
                        + "old instance, so players seen with a DiscordSRV link before are refused until the server (or "
                        + "Discord2FA) is restarted.");
                break;
            case NO_MANAGER:
                log.once(CAUSE_NO_MANAGER, Level.WARNING, "DiscordSRV has no account link manager; players seen "
                        + "with a DiscordSRV link before are refused (on-storage-failure applies to them).");
                break;
            default:
                log.once(CAUSE_NOT_READY, Level.WARNING, "DiscordSRV is not ready (still starting, or its bot is not "
                        + "connected); players seen with a DiscordSRV link before are refused (on-storage-failure "
                        + "applies to them).");
                break;
        }
        return Lookup.failed();
    }

    /** Creates the access object once; null if DiscordSRV's classes cannot be linked. */
    private DiscordSrvAccess access() {
        DiscordSrvAccess a = access;
        if (a != null) {
            return a;
        }
        try {
            a = accessFactory.get();
        } catch (LinkageError e) {
            return null;
        }
        access = a;
        return a;
    }

    /**
     * Attaches the detector to DiscordSRV's current plugin logger (re-attaches when the logger changed).
     *
     * @return whether the detector can see SEVERE records on that logger
     */
    private boolean attach(Logger target) {
        if (target == null) {
            return false;
        }
        synchronized (attachLock) {
            if (closed) {
                return false;
            }
            if (attachedTo != target) {
                if (attachedTo != null) {
                    attachedTo.removeHandler(detector);
                }
                target.addHandler(detector);
                attachedTo = target;
            }
        }
        return SevereDetector.canSee(target);
    }

    /** The production executor: 2 daemon threads that time out when idle, at most 32 queued look-ups. */
    static ExecutorService newExecutor() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(32), runnable -> {
                    Thread thread = new Thread(runnable, "Discord2FA-DiscordSRV-lookup");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }
}
