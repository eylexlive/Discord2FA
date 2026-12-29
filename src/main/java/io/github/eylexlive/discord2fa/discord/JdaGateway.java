package io.github.eylexlive.discord2fa.discord;

import io.github.eylexlive.discord2fa.core.DiscordIds;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.components.MessageTopLevelComponent;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.User;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.events.StatusChangeEvent;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.events.session.SessionDisconnectEvent;
import net.dv8tion.jda.api.events.session.SessionRecreateEvent;
import net.dv8tion.jda.api.events.session.SessionResumeEvent;
import net.dv8tion.jda.api.events.session.ShutdownEvent;
import net.dv8tion.jda.api.exceptions.InvalidTokenException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.IntegrationType;
import net.dv8tion.jda.api.interactions.InteractionContextType;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.interactions.commands.OptionMapping;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.interactions.commands.build.OptionData;
import net.dv8tion.jda.api.interactions.commands.build.SlashCommandData;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.requests.RestAction;
import net.dv8tion.jda.api.requests.Route;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import net.dv8tion.jda.api.utils.data.DataArray;
import net.dv8tion.jda.api.utils.data.DataObject;
import net.dv8tion.jda.internal.requests.RestActionImpl;
import net.dv8tion.jda.internal.utils.IOUtil;
import net.dv8tion.jda.internal.utils.JDALogger;
import okhttp3.OkHttpClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * JDA 6 implementation of {@link DiscordGateway} (package B).
 *
 * <p>Contract for package B, in addition to the interface Javadoc:
 * <ul>
 *   <li>No Bukkit imports (spec 4 rule). Use the {@link Logger} passed in.</li>
 *   <li>JDA packages (6.7.0): {@code net.dv8tion.jda.api.components.actionrow.ActionRow},
 *       {@code net.dv8tion.jda.api.components.buttons.Button},
 *       {@code net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent}.</li>
 *   <li>Map {@code ErrorResponseException#getErrorCode()} with {@link DeliveryResult#fromDiscordErrorCode(int)}.</li>
 *   <li>Track sent approval/code messages by session id (channel id + message id) for
 *       {@link #resolveRequest}. Forget an entry only after an {@code accepted} {@link ButtonResponse} (the
 *       message was edited) or after {@code resolveRequest}; a {@code rejected} click (wrong user, not pending)
 *       keeps it, so a later {@code resolveRequest} can still remove the buttons. A {@code resolveRequest} that
 *       arrives while the send is still in flight leaves a tombstone (final text, TTL e.g. 10 minutes) that is
 *       applied as soon as the send succeeds (see the interface). A request whose tombstone exists before its
 *       queued DM even started (the session ended while it waited in the pacer queue) is dropped without any
 *       Discord call and completes {@code SENT} (nothing is left to report; review fix, reverses B.md unit 4).</li>
 *   <li>Error texts: when {@link GatewayListener#onButton} throws, reply ephemerally with
 *       {@link GatewayConfig#buttonErrorText()}; when the {@code onLinkCommand} future fails (or the call
 *       throws), answer the deferred reply with {@link GatewayConfig#linkErrorText()}. Log both (no ids, no
 *       codes). The gateway never hard-codes wording.</li>
 *   <li><b>Logging (measured, see docs/v4-notes/F.md section 5):</b> the jar ships the relocated
 *       {@code slf4j-jdk14} provider, so slf4j loggers (HikariCP, JDA) go to java.util.logging. JDA's own
 *       detection uses the thread context class loader and does not see the relocated provider inside a plugin
 *       class loader, so the FIRST JDA call in {@link #start()}, before {@code JDABuilder.createLight}, must be
 *       {@code net.dv8tion.jda.internal.utils.JDALogger.setFallbackLoggerEnabled(false)} (exists in 6.7.0,
 *       checked with javap). Without it JDA prints a "missing SLF4J implementation" banner and logs to stderr
 *       through its fallback logger. Do not use {@code slf4j-nop}: it would silence JDA's errors (login
 *       failure, disconnect reasons).</li>
 * </ul>
 *
 * <h2>Implementation notes (package B)</h2>
 * <ul>
 *   <li><b>Lifecycle.</b> One instance = one bot session: {@link #start()} once (a second call returns the same
 *       future), {@link #stop()} once (idempotent). {@code /discord2fa reload} that changes the token or the
 *       activity must create a new instance. {@code JDABuilder.build()} blocks (token check), so it runs on the
 *       worker thread {@code Discord2FA-Discord-Worker}; a {@code stop()} during login shuts the late instance
 *       down.</li>
 *   <li><b>Threads.</b> The gateway owns every executor it hands to JDA (callback pool
 *       {@code Discord2FA-JDA-Callback}, event pool {@code Discord2FA-JDA-Event}, the OkHttp client) plus the
 *       worker and the DM pacer thread {@code Discord2FA-Discord-DM}; all are daemon threads and all are shut
 *       down by {@link #stop()}. JDA's own rate-limit and gateway pools are shut down by JDA. OkHttp 5's shared
 *       {@code OkHttp TaskRunner} / {@code Okio Watchdog} daemon threads cannot be stopped from outside; they
 *       expire by themselves after about 60 s idle.</li>
 *   <li><b>Listener callbacks</b> ({@link GatewayListener#onButton}, {@link GatewayListener#onLinkCommand}) run on
 *       a {@code Discord2FA-JDA-Event} thread, never on the server thread. Futures returned by this class complete
 *       on {@code Discord2FA-JDA-Callback} threads, on the caller thread (bot unavailable, invalid id or text), on
 *       the DM pacer thread (dropped at stop) or on the thread calling {@link #stop()}.</li>
 *   <li><b>Burst safety.</b> Every DM (approval, code, plain, admin) goes through {@link DmPacer}: at most one
 *       DM start every {@link #DEFAULT_DM_INTERVAL_MILLIS} ms, at most {@link #DEFAULT_DM_MAX_IN_FLIGHT} running,
 *       player DMs before admin DMs; Discord's 40003 ("opening DMs too fast") slows the pacer down and the send
 *       is retried once. Channel posts and edits are not paced (JDA's rate limiter handles them).</li>
 *   <li><b>DM path</b> (as measured with a real bot): {@code retrieveUserById} (10013 = unknown user) →
 *       {@code openPrivateChannel} → {@code sendMessage} (50278 = no mutual guild, 50007 = DMs closed). Every step
 *       carries a deadline of {@link #SEND_DEADLINE_MILLIS} ms, and a safety net completes the send with
 *       {@link DeliveryResult#ERROR} if JDA never answers.</li>
 *   <li><b>Buttons.</b> {@code deferEdit()} is queued first (JDA holds hook requests until the acknowledgement
 *       finished). A click on a tracked message by a user other than its recipient is answered by the gateway
 *       ({@link GatewayConfig#requestInvalidText()}, i.e. {@code v4-messages.discord.request-invalid}) without
 *       calling the listener; otherwise the listener decides (it owns the sessions, so expired / unknown ids are
 *       its call). An accepted response edits through the interaction hook and falls back to editing the message
 *       by id with the bot token when the hook fails.</li>
 *   <li><b>{@link #resolveRequest}</b> edits by channel and message id with the bot token, so the 15-minute
 *       lifetime of interaction tokens does not matter.</li>
 *   <li><b>Channel notifications.</b> With zero intents JDA has no guild or channel cache, and JDA has no public
 *       "post to channel id" call without the cache, so an uncached channel is posted to through JDA's internal
 *       {@code RestActionImpl} with the public {@code Route.Messages.SEND_MESSAGE} (no mentions parsed). This is
 *       pinned to JDA 6.7.0 and only verifiable with a live bot.</li>
 * </ul>
 */
public final class JdaGateway implements DiscordGateway {

    /** Discord's message content limit. */
    static final int MAX_CONTENT_LENGTH = 2000;
    /** Discord's button label limit ({@code Button.LABEL_MAX_LENGTH}). */
    static final int MAX_LABEL_LENGTH = 80;
    /** Discord's slash-command and option description limit. */
    static final int MAX_DESCRIPTION_LENGTH = 100;
    /** Discord's activity name limit. */
    static final int MAX_ACTIVITY_LENGTH = 128;
    /** Upper bound for the typed {@code /link} code (codes are 6 characters; the listener normalises). */
    static final int MAX_LINK_CODE_LENGTH = 32;

    /** Default minimum spacing between two DM starts ({@code bot-dm-pacing.interval-millis}). */
    static final long DEFAULT_DM_INTERVAL_MILLIS = GatewayConfig.DEFAULT_DM_INTERVAL_MILLIS;
    /** Default number of DM sends running at the same time. */
    static final int DEFAULT_DM_MAX_IN_FLIGHT = GatewayConfig.DEFAULT_DM_MAX_IN_FLIGHT;

    /** Deadline of each REST step of a send, from the moment the pacer starts it. */
    static final long SEND_DEADLINE_MILLIS = 30_000L;
    /** If JDA never calls back, the send is completed with ERROR after this long. */
    static final long SEND_SAFETY_NET_MILLIS = 45_000L;
    /** Bound on {@link GatewayListener#onLinkCommand}'s future before {@link GatewayConfig#linkErrorText()}. */
    static final long LINK_REPLY_TIMEOUT_MILLIS = 10_000L;
    /** Tracked messages are forgotten after this long (sessions are much shorter). */
    static final long ENTRY_TTL_MILLIS = TimeUnit.HOURS.toMillis(1);
    /** Tombstones are forgotten after this long (contract: about 10 minutes). */
    static final long TOMBSTONE_TTL_MILLIS = TimeUnit.MINUTES.toMillis(10);
    /** Minimum time between two purges of the tracker. */
    static final long PURGE_INTERVAL_MILLIS = 60_000L;
    /** Cap for waiting on one of our own executors during {@link #stop()}. */
    static final long POOL_WAIT_MILLIS = 1_000L;
    /** FIX discord-login-no-retry: first delay before a failed login is tried again (then doubled). */
    static final long RETRY_INITIAL_MILLIS = 5_000L;
    /** Cap of the login retry delay. */
    static final long RETRY_MAX_MILLIS = 300_000L;
    /**
     * JDA's reconnect back-off cap in seconds (JDA default 900 s, minimum 32; javap of JDABuilder 6.7.0): a
     * security-critical bot should come back within about a minute after the network does (FIX
     * discord-reconnect-delay-900s).
     */
    static final int MAX_RECONNECT_DELAY_SECONDS = 60;

    /** Builds the JDA instance (production: {@link #buildJda}; tests: a mock, never a network call). */
    interface JdaFactory {
        /**
         * @return a JDA instance that is logging in / logged in; may block (token check)
         * @throws Exception login failure ({@link InvalidTokenException} for a rejected token)
         */
        JDA create(String token, OkHttpClient httpClient, ExecutorService callbackPool, ExecutorService eventPool,
                   Activity activity, Object eventListener) throws Exception;

        /**
         * As above with the gateway websocket factory of {@code bot-proxy} (spec A3.8); null = JDA's default.
         * Test factories implement only the six-argument form.
         */
        default JDA create(String token, OkHttpClient httpClient, ExecutorService callbackPool,
                           ExecutorService eventPool, Activity activity, Object eventListener,
                           com.neovisionaries.ws.client.WebSocketFactory websocketFactory) throws Exception {
            return create(token, httpClient, callbackPool, eventPool, activity, eventListener);
        }
    }

    /** Production factory: {@link #buildJda} with the proxy's websocket factory. */
    private static final class ProductionFactory implements JdaFactory {
        @Override
        public JDA create(String token, OkHttpClient httpClient, ExecutorService callbackPool,
                          ExecutorService eventPool, Activity activity, Object eventListener) throws Exception {
            return buildJda(token, httpClient, callbackPool, eventPool, activity, eventListener, null);
        }

        @Override
        public JDA create(String token, OkHttpClient httpClient, ExecutorService callbackPool,
                          ExecutorService eventPool, Activity activity, Object eventListener,
                          com.neovisionaries.ws.client.WebSocketFactory websocketFactory) throws Exception {
            return buildJda(token, httpClient, callbackPool, eventPool, activity, eventListener, websocketFactory);
        }
    }

    private enum Kind {
        APPROVAL("approval request"), CODE("code message"), DIRECT("direct message"),
        ADMIN("admin notification");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private final GatewayConfig config;
    private final Logger logger;
    private final JdaFactory factory;
    private final LongSupplier clock;
    private final long dmIntervalMillis;
    private final int dmMaxInFlight;
    private final long retryInitialMillis;
    private final long retryMaxMillis;
    /** Failed login attempts in the current series (incremented on the worker, reset on ReadyEvent). */
    private volatile int failedLogins;
    /** True while {@link JdaFactory#create} runs: JDA's own ShutdownEvent of a failed login is not logged twice. */
    private volatile boolean creating;

    private final Object lifecycle = new Object();
    private final RequestTracker<MessageChannel> tracker = new RequestTracker<>();
    /** Approval requests posted to {@code fallback-channel-id} (spec A3.3), keyed by session; channel id. */
    private final RequestTracker<Long> channelTracker = new RequestTracker<>();
    private volatile String botName = "";
    private volatile String applicationId = "";
    /** The invite line was logged (once per gateway; FIX ux-config-docs-first-run-console). */
    private volatile boolean inviteLogged;
    private volatile GatewayStatus.CommandState linkCommandState = GatewayStatus.CommandState.NOT_STARTED;
    /** Id of the registered global {@code /link} (A5.1.1), 0 until known. */
    private volatile long linkCommandId;
    private volatile boolean loginFailedFlag;
    private final Map<CompletableFuture<?>, Runnable> outstanding = new ConcurrentHashMap<>();
    private final Events events = new Events();
    private final AtomicBoolean disconnected = new AtomicBoolean();

    private volatile GatewayListener listener;
    private volatile JDA jda;
    private volatile boolean stopped;
    private volatile long lastPurge;

    // guarded by lifecycle
    private CompletableFuture<Void> startFuture;
    private ScheduledExecutorService worker;
    private DmPacer pacer;
    private ExecutorService callbackPool;
    private ExecutorService eventPool;
    private OkHttpClient httpClient;
    private ProxyBridge proxyBridge;

    /**
     * @param config start-up configuration
     * @param logger plugin logger (java.util.logging)
     */
    public JdaGateway(GatewayConfig config, Logger logger) {
        this(config, logger, new ProductionFactory(), JdaGateway::monotonicMillis, config.dmIntervalMillis(),
                config.dmMaxInFlight()); // bot-dm-pacing.* (B.md request 2)
    }

    /** Test seam: JDA factory, clock and pacing. */
    JdaGateway(GatewayConfig config, Logger logger, JdaFactory factory, LongSupplier clock, long dmIntervalMillis,
               int dmMaxInFlight) {
        this(config, logger, factory, clock, dmIntervalMillis, dmMaxInFlight, RETRY_INITIAL_MILLIS, RETRY_MAX_MILLIS);
    }

    /** Test seam with the login retry back-off (milliseconds). */
    JdaGateway(GatewayConfig config, Logger logger, JdaFactory factory, LongSupplier clock, long dmIntervalMillis,
               int dmMaxInFlight, long retryInitialMillis, long retryMaxMillis) {
        this.retryInitialMillis = Math.max(1L, retryInitialMillis);
        this.retryMaxMillis = Math.max(this.retryInitialMillis, retryMaxMillis);
        this.config = Objects.requireNonNull(config, "config");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.dmIntervalMillis = dmIntervalMillis;
        this.dmMaxInFlight = dmMaxInFlight;
        this.lastPurge = clock.getAsLong();
    }

    @Override
    public void setListener(GatewayListener listener) {
        this.listener = listener;
    }

    // ------------------------------------------------------------------------------------------------ lifecycle

    @Override
    public CompletableFuture<Void> start() {
        CompletableFuture<Void> future;
        synchronized (lifecycle) {
            if (startFuture != null) {
                return startFuture;
            }
            future = new CompletableFuture<>();
            startFuture = future;
            if (stopped) {
                future.completeExceptionally(new IllegalStateException("Discord gateway already stopped"));
                return future;
            }
            String token = config.botToken();
            if (token == null || token.trim().isEmpty()) {
                logger.warning("Discord bot token is not set (bot-token); the Discord bot is disabled.");
                future.completeExceptionally(new IllegalStateException("bot token is not set"));
                return future;
            }
            worker = Executors.newSingleThreadScheduledExecutor(daemonThreads("Discord2FA-Discord-Worker"));
            pacer = new DmPacer(dmIntervalMillis, dmMaxInFlight, clock, daemonThreads("Discord2FA-Discord-DM"));
            try {
                worker.execute(() -> login(token.trim(), future));
            } catch (RejectedExecutionException e) {
                future.completeExceptionally(e);
            }
        }
        return future;
    }

    private void login(String token, CompletableFuture<Void> future) {
        ExecutorService callbacks = null;
        ExecutorService eventThreads = null;
        OkHttpClient http = null;
        try {
            // F.md section 5: must be the first JDA call, before JDABuilder (JDA would otherwise log to stderr)
            JDALogger.setFallbackLoggerEnabled(false);
            ProxyConfig proxy = config.proxy();
            ProxyBridge bridge = null;
            if (proxy.type() == ProxyConfig.Type.SOCKS5) {
                bridge = ProxyBridge.start(proxy.host(), proxy.port(), proxy.username(), proxy.password(), logger);
                synchronized (lifecycle) {
                    if (stopped) {
                        bridge.close();
                        throw new IllegalStateException("Discord gateway stopped during login");
                    }
                    proxyBridge = bridge;
                }
            }
            ProxyWiring.Endpoint endpoint = ProxyWiring.endpoint(proxy, bridge);
            if (proxy.enabled()) {
                // never the user name or password
                // privacy: never the proxy's address either (it is often the owner's own VPS, and logs get shared)
                logger.info("Discord connections (REST and gateway) go through the " + proxy.type() + " proxy set in"
                        + " bot-proxy" + (proxy.hasCredentials() ? " with authentication" : "")
                        + (proxy.type() == ProxyConfig.Type.SOCKS5 ? "; Discord's host names are resolved by the proxy"
                        : "") + ".");
            }
            http = ProxyWiring.apply(IOUtil.newHttpClientBuilder(), endpoint).build();
            com.neovisionaries.ws.client.WebSocketFactory websockets = ProxyWiring.websocketFactory(endpoint);
            callbacks = Executors.newFixedThreadPool(2, daemonThreads("Discord2FA-JDA-Callback"));
            eventThreads = Executors.newFixedThreadPool(2, daemonThreads("Discord2FA-JDA-Event"));
            synchronized (lifecycle) {
                if (stopped) {
                    throw new IllegalStateException("Discord gateway stopped during login");
                }
                httpClient = http;
                callbackPool = callbacks;
                eventPool = eventThreads;
            }
            JDA created;
            creating = true;
            try {
                created = factory.create(token, http, callbacks, eventThreads, activity(config, logger), events,
                        websockets);
            } finally {
                creating = false;
            }
            boolean accepted;
            synchronized (lifecycle) {
                accepted = !stopped;
                if (accepted) {
                    jda = created;
                }
            }
            if (!accepted) {
                created.shutdownNow();
                future.completeExceptionally(new IllegalStateException("Discord gateway stopped during login"));
            }
            // completion of the start future: Events.onReady
        } catch (InvalidTokenException e) {
            logger.severe("Discord login failed: the bot token was rejected by Discord (check bot-token).");
            loginFailed(future, e, callbacks, eventThreads, http);
        } catch (Throwable t) {
            // FIX discord-login-no-retry: a network / DNS / Discord outage at start-up is retried with a capped
            // exponential back-off (JDA does not retry a failed first login). Only a rejected token is final.
            boolean retry = !stopped;
            failedLogins++;
            if (!stopped && failedLogins == 1) {
                logger.severe("Discord login failed: " + Failures.describe(t) + "; retrying in "
                        + (retryInitialMillis / 1000L) + " s, then every " + (retryMaxMillis / 1000L)
                        + " s at most, until it works (players are treated as 'bot unavailable' meanwhile).");
            } else if (!stopped) {
                logger.fine("Discord login attempt " + failedLogins + " failed: " + Failures.describe(t));
            }
            loginFailed(future, t, callbacks, eventThreads, http);
            if (retry) {
                scheduleLogin(token, future, backOff(failedLogins, retryInitialMillis, retryMaxMillis));
            }
        }
    }

    /** @return the delay before retry {@code attempt} (1-based): initial, doubled each time, capped */
    static long backOff(int attempt, long initialMillis, long maxMillis) {
        long delay = initialMillis;
        for (int i = 1; i < attempt && delay < maxMillis; i++) {
            delay = delay * 2L;
        }
        return Math.min(delay, maxMillis);
    }

    private void scheduleLogin(String token, CompletableFuture<Void> future, long delayMillis) {
        synchronized (lifecycle) {
            if (stopped || worker == null) {
                return;
            }
            try {
                worker.schedule(() -> {
                    if (!stopped) {
                        login(token, future);
                    }
                }, delayMillis, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException e) {
                // stop() shut the worker down: no retry
            }
        }
    }

    /** Releases what {@link #login} created (stored in the fields or not yet); the gateway stays not ready. */
    private void loginFailed(CompletableFuture<Void> future, Throwable cause, ExecutorService callbacks,
                             ExecutorService eventThreads, OkHttpClient http) {
        loginFailedFlag = true;
        future.completeExceptionally(cause);
        synchronized (lifecycle) {
            if (callbackPool == callbacks) {
                callbackPool = null;
            }
            if (eventPool == eventThreads) {
                eventPool = null;
            }
            if (httpClient == http) {
                httpClient = null;
            }
        }
        shutdownPool(callbacks, 0L);
        shutdownPool(eventThreads, 0L);
        closeHttp(http);
        ProxyBridge bridge;
        synchronized (lifecycle) {
            bridge = proxyBridge;
            proxyBridge = null;
        }
        if (bridge != null) {
            bridge.close();
        }
    }

    /** Production {@link JdaFactory}: zero intents, no caches, our executors, no JVM shutdown hook. */
    static JDA buildJda(String token, OkHttpClient httpClient, ExecutorService callbackPool,
                        ExecutorService eventPool, Activity activity, Object eventListener,
                        com.neovisionaries.ws.client.WebSocketFactory websocketFactory) throws Exception {
        JDABuilder builder = JDABuilder.createLight(token, EnumSet.noneOf(GatewayIntent.class))
                .setEnableShutdownHook(false)
                .setAutoReconnect(true)
                .setMaxReconnectDelay(MAX_RECONNECT_DELAY_SECONDS)
                .setHttpClient(httpClient)
                .setCallbackPool(callbackPool, false)
                .setEventPool(eventPool, false)
                .addEventListeners(eventListener);
        if (activity != null) {
            builder.setActivity(activity);
        }
        if (websocketFactory != null) {
            builder.setWebsocketFactory(websocketFactory); // bot-proxy (spec A3.8): the gateway goes through it too
        }
        return builder.build();
    }

    @Override
    public void stop() {
        JDA instance;
        CompletableFuture<Void> start;
        DmPacer dmPacer;
        ScheduledExecutorService workerThread;
        ExecutorService callbacks;
        ExecutorService eventThreads;
        OkHttpClient http;
        ProxyBridge bridge;
        synchronized (lifecycle) {
            if (stopped) {
                return;
            }
            stopped = true;
            instance = jda;
            jda = null;
            start = startFuture;
            dmPacer = pacer;
            workerThread = worker;
            callbacks = callbackPool;
            eventThreads = eventPool;
            http = httpClient;
            bridge = proxyBridge;
            proxyBridge = null;
        }
        long end = clock.getAsLong() + Math.max(0L, config.shutdownTimeout().toMillis());
        if (start != null) {
            start.completeExceptionally(new IllegalStateException("Discord gateway stopped"));
        }
        if (dmPacer != null) {
            dmPacer.shutdown(Math.min(200L, remaining(end)));
        }
        if (instance != null) {
            try {
                instance.removeEventListener(events);
            } catch (RuntimeException ignored) {
                // best effort; the stopped flag guards every handler anyway
            }
            try {
                instance.shutdown();
                if (!instance.awaitShutdown(remaining(end), TimeUnit.MILLISECONDS)) {
                    logger.warning("Discord shutdown did not finish within " + config.shutdownTimeout().getSeconds()
                            + " s; forcing it.");
                    instance.shutdownNow();
                    instance.awaitShutdown(Math.min(POOL_WAIT_MILLIS, Math.max(100L, remaining(end))),
                            TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                instance.shutdownNow();
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                logger.log(Level.WARNING, "Discord shutdown failed: " + Failures.describe(e));
                try {
                    instance.shutdownNow();
                } catch (RuntimeException ignored) {
                    // nothing else to do
                }
            }
        }
        shutdownPool(workerThread, Math.min(POOL_WAIT_MILLIS, remaining(end)));
        shutdownPool(eventThreads, Math.min(POOL_WAIT_MILLIS, remaining(end)));
        shutdownPool(callbacks, Math.min(POOL_WAIT_MILLIS, remaining(end)));
        closeHttp(http);
        if (bridge != null) {
            bridge.close();
        }
        for (Runnable completer : new ArrayList<>(outstanding.values())) {
            try {
                completer.run();
            } catch (RuntimeException ignored) {
                // a dependent stage threw; the future itself is completed
            }
        }
        outstanding.clear();
        tracker.clear();
        channelTracker.clear();
    }

    @Override
    public boolean isReady() {
        JDA instance = jda;
        if (stopped || instance == null) {
            return false;
        }
        try {
            return instance.getStatus() == JDA.Status.CONNECTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ---------------------------------------------------------------------------------------------------- sends

    @Override
    public CompletableFuture<DeliveryResult> sendApprovalRequest(String discordId, String sessionId, String text,
                                                                 String approveLabel, String denyLabel) {
        ActionRow row;
        try {
            if (!validLabel(approveLabel) || !validLabel(denyLabel)) {
                logger.warning("Discord " + Kind.APPROVAL.label + " not sent: a button label is empty or longer than "
                        + MAX_LABEL_LENGTH + " characters (discord.button-approve / button-deny).");
                return CompletableFuture.completedFuture(DeliveryResult.ERROR);
            }
            row = ActionRow.of(Button.success(ButtonIds.approve(sessionId), approveLabel),
                    Button.danger(ButtonIds.deny(sessionId), denyLabel));
        } catch (RuntimeException e) {
            logger.warning("Discord " + Kind.APPROVAL.label + " not sent: invalid session id or label ("
                    + Failures.describe(e) + ").");
            return CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        return send(Kind.APPROVAL, discordId, sessionId, text, row, DmPacer.Priority.HIGH);
    }

    @Override
    public CompletableFuture<DeliveryResult> sendCode(String discordId, String sessionId, String text) {
        if (sessionId == null || sessionId.isEmpty()) {
            logger.warning("Discord " + Kind.CODE.label + " not sent: missing session id.");
            return CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
        return send(Kind.CODE, discordId, sessionId, text, null, DmPacer.Priority.HIGH);
    }

    @Override
    public CompletableFuture<DeliveryResult> sendDirectMessage(String discordId, String text) {
        return send(Kind.DIRECT, discordId, null, text, null, DmPacer.Priority.HIGH);
    }

    /** Coordinator addition to A7.1.4: plain DM plus one (untracked, stateless) {@code [This isn't me]} button. */
    @Override
    public CompletableFuture<DeliveryResult> sendLinkNotice(String discordId, String text, String customId,
                                                            String buttonLabel) {
        ActionRow row = null;
        if (customId != null && buttonLabel != null && !buttonLabel.trim().isEmpty()) {
            try {
                row = ActionRow.of(Button.danger(customId, buttonLabel.length() > 80 ? buttonLabel.substring(0, 80)
                        : buttonLabel));
            } catch (RuntimeException e) {
                logger.warning("Discord link notice: the button could not be built (" + Failures.describe(e)
                        + "); sent without it");
            }
        }
        return send(Kind.DIRECT, discordId, null, text, row, DmPacer.Priority.HIGH);
    }

    private CompletableFuture<DeliveryResult> send(Kind kind, String discordId, String sessionId, String text,
                                                   ActionRow row, DmPacer.Priority priority) {
        try {
            OptionalLong userId = DiscordIds.parse(discordId);
            if (!userId.isPresent()) {
                logger.warning("Discord " + kind.label + " not sent: '" + safeId(discordId)
                        + "' is not a valid Discord id.");
                return CompletableFuture.completedFuture(DeliveryResult.UNKNOWN_USER);
            }
            if (!validContent(text)) {
                logger.warning("Discord " + kind.label + " not sent: the text is empty or longer than "
                        + MAX_CONTENT_LENGTH + " characters.");
                return CompletableFuture.completedFuture(DeliveryResult.ERROR);
            }
            DmPacer dmPacer;
            synchronized (lifecycle) {
                dmPacer = pacer;
            }
            if (!isReady() || dmPacer == null) {
                if (kind == Kind.ADMIN) {
                    logFailure(kind, adminTarget(discordId), DeliveryResult.BOT_UNAVAILABLE, null);
                } else {
                    // the caller reports BOT_UNAVAILABLE to the player (spec 5.4); no log line per player
                    logger.fine("Discord " + kind.label + " not sent: bot unavailable");
                }
                return CompletableFuture.completedFuture(DeliveryResult.BOT_UNAVAILABLE);
            }
            CompletableFuture<DeliveryResult> result = pending(DeliveryResult.BOT_UNAVAILABLE);
            long ticket = 0L;
            if (sessionId != null) {
                maybePurge();
                ticket = tracker.begin(sessionId, discordId, clock.getAsLong());
            }
            DmJob job = new DmJob(kind, discordId, userId.getAsLong(), sessionId, ticket, text, row, result);
            if (!dmPacer.submit(job, priority)) {
                job.drop();
            }
            return result;
        } catch (RuntimeException e) {
            logger.warning("Discord " + kind.label + " not sent: " + Failures.describe(e));
            return CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
    }

    /** One paced DM: retrieveUserById → openPrivateChannel → sendMessage, each step queued explicitly. */
    private final class DmJob implements DmPacer.Job {
        private final Kind kind;
        private final String discordId;
        private final long userId;
        private final String sessionId;
        private final long ticket;
        private final String text;
        private final ActionRow row;
        private final CompletableFuture<DeliveryResult> result;
        private final AtomicBoolean finished = new AtomicBoolean();
        private volatile boolean retried;

        DmJob(Kind kind, String discordId, long userId, String sessionId, long ticket, String text, ActionRow row,
              CompletableFuture<DeliveryResult> result) {
            this.kind = kind;
            this.discordId = discordId;
            this.userId = userId;
            this.sessionId = sessionId;
            this.ticket = ticket;
            this.text = text;
            this.row = row;
            this.result = result;
        }

        @Override
        public void run(Runnable done) {
            Attempt attempt = new Attempt(done);
            attempt.begin();
        }

        @Override
        public void drop() {
            finish(DeliveryResult.BOT_UNAVAILABLE, null, null);
        }

        private boolean finish(DeliveryResult value, Throwable cause, Runnable done) {
            if (!finished.compareAndSet(false, true)) {
                return false;
            }
            if (sessionId != null && !value.isSuccess()) {
                tracker.abandon(sessionId, ticket);
            }
            if (!value.isSuccess()) {
                logFailure(kind, adminTarget(discordId), value, cause);
            }
            result.complete(value);
            if (done != null) {
                done.run();
            }
            return true;
        }

        /** One run of the job (a 40003 retry is a second run with its own pacer slot). */
        private final class Attempt {
            private final Runnable done;
            private final AtomicBoolean over = new AtomicBoolean();
            private volatile ScheduledFuture<?> safetyNet;

            Attempt(Runnable done) {
                this.done = done;
            }

            void begin() {
                JDA instance = jda;
                if (stopped || instance == null || !isReady()) {
                    end();
                    finish(DeliveryResult.BOT_UNAVAILABLE, null, done);
                    return;
                }
                if (sessionId != null) {
                    RequestTracker.Entry<MessageChannel> entry = tracker.get(sessionId);
                    if (entry != null && entry.ticket == ticket && entry.isTombstoned()) {
                        // FIX security-dm-flood-hit-and-run (reverses B.md unit 4): the session ended before its DM
                        // left the queue. Nobody can answer it any more, so it is dropped without any Discord call:
                        // a join/quit flood cannot spend pacer slots and DM rate limits on dead requests.
                        end();
                        tracker.abandon(sessionId, ticket);
                        finish(DeliveryResult.SENT, null, done);
                        return;
                    }
                }
                armSafetyNet();
                long deadline = System.currentTimeMillis() + SEND_DEADLINE_MILLIS;
                final String body = text;
                final ActionRow buttons = row;
                try {
                    instance.retrieveUserById(userId).deadline(deadline).queue(
                            user -> guarded(() -> openChannel(user, body, buttons, deadline)),
                            this::failed);
                } catch (RuntimeException e) {
                    failed(e);
                }
            }

            private void openChannel(User user, String body, ActionRow buttons, long deadline) {
                user.openPrivateChannel().deadline(deadline).queue(
                        channel -> guarded(() -> {
                            // classic message (content + one action row), never Components V2 (spec A3.3: V2
                            // messages show empty mobile push notifications)
                            MessageCreateAction action = channel.sendMessage(body).useComponentsV2(false);
                            if (buttons != null) {
                                action = action.setComponents(buttons);
                            }
                            action.deadline(deadline).queue(
                                    message -> guarded(() -> succeeded(channel, message)),
                                    this::failed);
                        }),
                        this::failed);
            }

            private void succeeded(MessageChannel channel, Message message) {
                if (!end()) {
                    return;
                }
                if (sessionId != null) {
                    RequestTracker.Completion c = tracker.sendSucceeded(sessionId, ticket, channel,
                            message.getIdLong());
                    if (c.outcome == RequestTracker.SendOutcome.APPLY_TOMBSTONE) {
                        editById(channel, message.getIdLong(), c.text, "late resolve");
                    }
                }
                finish(DeliveryResult.SENT, null, done);
            }

            private void failed(Throwable t) {
                if (!end()) {
                    return;
                }
                if (Failures.isDmTooFast(t) && !retried) {
                    retried = true;
                    logger.info("Discord answered 40003 (opening DMs too fast); slowing DM sends down and retrying.");
                    DmPacer dmPacer;
                    synchronized (lifecycle) {
                        dmPacer = pacer;
                    }
                    if (dmPacer != null) {
                        dmPacer.slowDown();
                        done.run();
                        if (!dmPacer.submitFirst(DmJob.this)) {
                            drop();
                        }
                        return;
                    }
                }
                finish(Failures.delivery(t), t, done);
            }

            private void guarded(Runnable step) {
                try {
                    step.run();
                } catch (RuntimeException e) {
                    failed(e);
                }
            }

            /** @return true for the first caller (success, failure or safety net) */
            private boolean end() {
                if (!over.compareAndSet(false, true)) {
                    return false;
                }
                ScheduledFuture<?> net = safetyNet;
                if (net != null) {
                    net.cancel(false);
                }
                return true;
            }

            private void armSafetyNet() {
                ScheduledExecutorService w;
                synchronized (lifecycle) {
                    w = worker;
                }
                if (w == null) {
                    return;
                }
                try {
                    safetyNet = w.schedule(() -> {
                        if (end()) {
                            finish(DeliveryResult.ERROR, new java.util.concurrent.TimeoutException(), done);
                        }
                    }, SEND_SAFETY_NET_MILLIS, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException ignored) {
                    // stopping: stop() completes the future
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ admin

    @Override
    public CompletableFuture<Void> notifyAdmins(Collection<String> adminIds, String channelId, String text) {
        try {
            if (!validContent(text)) {
                logger.warning("Discord admin notification not sent: the text is empty or longer than "
                        + MAX_CONTENT_LENGTH + " characters.");
                return CompletableFuture.completedFuture(null);
            }
            List<CompletableFuture<?>> parts = new ArrayList<>();
            Set<String> ids = new LinkedHashSet<>();
            if (adminIds != null) {
                for (String raw : adminIds) {
                    String id = DiscordIds.normalize(raw);
                    if (id.isEmpty()) {
                        continue;
                    }
                    if (!DiscordIds.isValidSnowflake(id)) {
                        logger.warning("logs.admin-ids: skipping '" + safeId(id)
                                + "', not a valid Discord id.");
                        continue;
                    }
                    ids.add(id);
                }
            }
            for (String id : ids) {
                parts.add(send(Kind.ADMIN, id, null, text, null, DmPacer.Priority.LOW));
            }
            String channel = channelId == null ? "" : channelId.trim();
            if (!channel.isEmpty()) {
                OptionalLong parsed = DiscordIds.parse(channel);
                if (!parsed.isPresent()) {
                    logger.warning("logs-channel-id: '" + safeId(channel) + "' is not a valid channel id.");
                } else {
                    parts.add(postToChannel(parsed.getAsLong(), text));
                }
            }
            if (parts.isEmpty()) {
                return CompletableFuture.completedFuture(null);
            }
            return CompletableFuture.allOf(parts.toArray(new CompletableFuture<?>[0]))
                    .handle((v, t) -> (Void) null);
        } catch (RuntimeException e) {
            logger.warning("Discord admin notification failed: " + Failures.describe(e));
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Posts {@code text} to a text channel; never fails, logs every failure with its reason. */
    CompletableFuture<DeliveryResult> postToChannel(long channelId, String text) {
        String where = channelTarget(channelId);
        if (!isReady()) {
            logFailure(Kind.ADMIN, where, DeliveryResult.BOT_UNAVAILABLE, null);
            return CompletableFuture.completedFuture(DeliveryResult.BOT_UNAVAILABLE);
        }
        CompletableFuture<DeliveryResult> result = pending(DeliveryResult.BOT_UNAVAILABLE);
        try {
            JDA instance = jda;
            if (instance == null) {
                result.complete(DeliveryResult.BOT_UNAVAILABLE);
                return result;
            }
            long deadline = System.currentTimeMillis() + SEND_DEADLINE_MILLIS;
            RestAction<?> action;
            MessageChannel cached = instance.getChannelById(MessageChannel.class, channelId);
            if (cached != null) {
                action = cached.sendMessage(text).setAllowedMentions(Collections.<Message.MentionType>emptyList());
            } else {
                // zero intents = no channel cache; JDA has no public uncached "send to channel id" call
                DataObject body = DataObject.empty()
                        .put("content", text)
                        .put("allowed_mentions", DataObject.empty().put("parse", DataArray.empty()));
                action = new RestActionImpl<Void>(instance,
                        Route.Messages.SEND_MESSAGE.compile(Long.toUnsignedString(channelId)), body);
            }
            action.deadline(deadline).queue(
                    ok -> result.complete(DeliveryResult.SENT),
                    err -> {
                        DeliveryResult r = Failures.delivery(err);
                        logFailure(Kind.ADMIN, where, r, err);
                        result.complete(r);
                    });
        } catch (RuntimeException e) {
            logFailure(Kind.ADMIN, where, DeliveryResult.ERROR, e);
            result.complete(DeliveryResult.ERROR);
        }
        return result;
    }

    // ------------------------------------------------------------------------------------ status / fallback

    @Override
    public GatewayStatus status() {
        GatewayStatus.State state;
        String token = config.botToken();
        if (token == null || token.trim().isEmpty()) {
            state = GatewayStatus.State.NO_TOKEN;
        } else if (isReady()) {
            state = GatewayStatus.State.ONLINE;
        } else if (stopped || loginFailedFlag) {
            state = GatewayStatus.State.OFFLINE;
        } else {
            state = GatewayStatus.State.CONNECTING;
        }
        return new GatewayStatus(state, botName, applicationId, linkCommandState);
    }

    /**
     * Fallback channel post (spec A3.3): content {@code <@user>} + text, the Approve / Deny row, only that user
     * mentioned ({@code allowed_mentions.users}), classic message. With zero intents there is no channel cache, so
     * the post goes through the internal {@code RestActionImpl} with the public {@code Route.Messages.SEND_MESSAGE}
     * (the same approach as the admin channel notification), and later edits use {@code EDIT_MESSAGE} by id.
     */
    @Override
    public CompletableFuture<DeliveryResult> sendApprovalToChannel(String channelId, String discordId, String sessionId,
                                                                   String text, String approveLabel, String denyLabel) {
        try {
            OptionalLong channel = DiscordIds.parse(channelId);
            OptionalLong user = DiscordIds.parse(discordId);
            if (!channel.isPresent() || !user.isPresent() || sessionId == null || sessionId.isEmpty()) {
                logger.warning("Discord fallback channel post not sent: invalid channel, user or session id.");
                return CompletableFuture.completedFuture(DeliveryResult.ERROR);
            }
            String content = "<@" + Long.toUnsignedString(user.getAsLong()) + ">\n" + (text == null ? "" : text);
            if (!validContent(content) || !validLabel(approveLabel) || !validLabel(denyLabel)) {
                logger.warning("Discord fallback channel post not sent: text or button label too long or empty.");
                return CompletableFuture.completedFuture(DeliveryResult.ERROR);
            }
            JDA instance = jda;
            if (!isReady() || instance == null) {
                return CompletableFuture.completedFuture(DeliveryResult.BOT_UNAVAILABLE);
            }
            ActionRow row = ActionRow.of(Button.success(ButtonIds.approve(sessionId), approveLabel),
                    Button.danger(ButtonIds.deny(sessionId), denyLabel));
            DataObject body = new net.dv8tion.jda.api.utils.messages.MessageCreateBuilder()
                    .setContent(content)
                    .useComponentsV2(false)
                    .setComponents(row)
                    .setAllowedMentions(Collections.<Message.MentionType>emptyList())
                    .mentionUsers(Long.toUnsignedString(user.getAsLong()))
                    .build()
                    .toData();
            maybePurge();
            long ticket = channelTracker.begin(sessionId, discordId, clock.getAsLong());
            CompletableFuture<DeliveryResult> result = pending(DeliveryResult.BOT_UNAVAILABLE);
            long channelIdValue = channel.getAsLong();
            queueSafely(() -> new RestActionImpl<DataObject>(instance,
                    Route.Messages.SEND_MESSAGE.compile(Long.toUnsignedString(channelIdValue)), body,
                    (response, request) -> response.getObject())
                    .deadline(System.currentTimeMillis() + SEND_DEADLINE_MILLIS), data -> {
                long messageId;
                try {
                    messageId = Long.parseUnsignedLong(data.getString("id"));
                } catch (RuntimeException e) {
                    channelTracker.abandon(sessionId, ticket);
                    result.complete(DeliveryResult.SENT);
                    return;
                }
                RequestTracker.Completion c = channelTracker.sendSucceeded(sessionId, ticket, channelIdValue, messageId);
                if (c.outcome == RequestTracker.SendOutcome.APPLY_TOMBSTONE) {
                    editChannelMessage(channelIdValue, messageId, c.text, "late resolve");
                }
                result.complete(DeliveryResult.SENT);
            }, err -> {
                channelTracker.abandon(sessionId, ticket);
                DeliveryResult r = Failures.delivery(err);
                logFailure(Kind.APPROVAL, channelTarget(channelIdValue), r, err);
                result.complete(r);
            });
            return result;
        } catch (RuntimeException e) {
            logger.warning("Discord fallback channel post failed: " + Failures.describe(e));
            return CompletableFuture.completedFuture(DeliveryResult.ERROR);
        }
    }

    /** Edits a fallback-channel message by id (no channel object exists with zero intents). Never fails. */
    private CompletableFuture<Void> editChannelMessage(long channelId, long messageId, String text, String why) {
        CompletableFuture<Void> done = pending(null);
        try {
            JDA instance = jda;
            if (instance == null) {
                done.complete(null);
                return done;
            }
            DataObject body = DataObject.empty().put("content", truncate(text)).put("components", DataArray.empty())
                    .put("allowed_mentions", DataObject.empty().put("parse", DataArray.empty()));
            new RestActionImpl<Void>(instance, Route.Messages.EDIT_MESSAGE.compile(Long.toUnsignedString(channelId),
                    Long.toUnsignedString(messageId)), body).queue(ok -> done.complete(null), err -> {
                        logger.info("Could not edit a Discord request message (" + why + "): " + Failures.describe(err));
                        done.complete(null);
                    });
        } catch (RuntimeException e) {
            logger.info("Could not edit a Discord request message (" + why + "): " + Failures.describe(e));
            done.complete(null);
        }
        return done;
    }

    // -------------------------------------------------------------------------------------- resolve / lookup

    @Override
    public CompletableFuture<Void> resolveRequest(String sessionId, String finalText) {
        try {
            if (sessionId == null || finalText == null || finalText.trim().isEmpty()) {
                return CompletableFuture.completedFuture(null);
            }
            CompletableFuture<Void> channelEdit = CompletableFuture.completedFuture(null);
            RequestTracker.Resolution<Long> posted = channelTracker.resolve(sessionId, finalText, clock.getAsLong());
            if (posted.outcome == RequestTracker.ResolveOutcome.EDIT_NOW && !stopped && jda != null) {
                channelEdit = editChannelMessage(posted.entry.channel, posted.entry.messageId, finalText, "resolve");
            }
            RequestTracker.Resolution<MessageChannel> r = tracker.resolve(sessionId, finalText, clock.getAsLong());
            if (r.outcome != RequestTracker.ResolveOutcome.EDIT_NOW) {
                return channelEdit;
            }
            if (stopped || jda == null) {
                logger.fine("Discord request not edited: bot stopped");
                return channelEdit;
            }
            return CompletableFuture.allOf(channelEdit,
                    editById(r.entry.channel, r.entry.messageId, finalText, "resolve"));
        } catch (RuntimeException e) {
            logger.warning("Could not edit a Discord request: " + Failures.describe(e));
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * Replaces a message's content and removes its components, by channel and message id with the bot token (works
     * after the 15-minute interaction token expired). Never fails.
     */
    private CompletableFuture<Void> editById(MessageChannel channel, long messageId, String text, String why) {
        CompletableFuture<Void> done = pending(null);
        try {
            channel.editMessageById(messageId, truncate(text))
                    .setComponents(Collections.<MessageTopLevelComponent>emptyList())
                    .queue(ok -> done.complete(null), err -> {
                        logger.info("Could not edit a Discord request message (" + why + "): "
                                + Failures.describe(err));
                        done.complete(null);
                    });
        } catch (RuntimeException e) {
            logger.info("Could not edit a Discord request message (" + why + "): " + Failures.describe(e));
            done.complete(null);
        }
        return done;
    }

    @Override
    public CompletableFuture<UserLookup> lookupUser(String discordId) {
        try {
            OptionalLong id = DiscordIds.parse(discordId);
            if (!id.isPresent()) {
                return CompletableFuture.completedFuture(UserLookup.of(UserLookup.Status.INVALID_ID));
            }
            JDA instance = jda;
            if (!isReady() || instance == null) {
                return CompletableFuture.completedFuture(UserLookup.of(UserLookup.Status.BOT_UNAVAILABLE));
            }
            CompletableFuture<UserLookup> result = pending(UserLookup.of(UserLookup.Status.BOT_UNAVAILABLE));
            queueSafely(() -> instance.retrieveUserById(id.getAsLong())
                    .deadline(System.currentTimeMillis() + SEND_DEADLINE_MILLIS),
                    user -> result.complete(UserLookup.found(user.getName())), err -> {
                        UserLookup.Status status = Failures.lookup(err);
                        if (status != UserLookup.Status.UNKNOWN_USER) {
                            logger.warning("Discord user lookup failed: " + Failures.describe(err));
                        }
                        result.complete(UserLookup.of(status));
                    });
            return result;
        } catch (RuntimeException e) {
            logger.warning("Discord user lookup failed: " + Failures.describe(e));
            return CompletableFuture.completedFuture(UserLookup.of(Failures.lookup(e)));
        }
    }

    // ------------------------------------------------------------------------------------------ member search (A7.1)

    /** A7.1: servers searched at most per name search (each one is one REST call). */
    static final int MAX_SEARCH_SERVERS = 10;
    /** A7.1: an admin waits for the answer, so a search gives up sooner than a DM. */
    static final long SEARCH_DEADLINE_MILLIS = 10_000L;
    /** A7.1: how long the list of the bot's servers is reused. */
    static final long GUILD_CACHE_MILLIS = 5L * 60_000L;
    /** A7.1: the member search route (no gateway intent needed; verified on the live bot, A7 spec preamble). */
    static final Route MEMBER_SEARCH = Route.custom(net.dv8tion.jda.api.requests.Method.GET,
            "guilds/{guild_id}/members/search");
    /** Longest untrusted text kept from Discord (names are sanitised and cut again for display). */
    static final int MAX_TEXT = 100;

    /** id → name of the bot's servers, and when they were read. */
    private volatile List<String[]> guildCache;
    private volatile long guildCacheAt;

    @Override
    public CompletableFuture<MemberSearch> searchMembers(String query, int limit) {
        try {
            JDA instance = jda;
            if (!isReady() || instance == null) {
                return CompletableFuture.completedFuture(MemberSearch.of(MemberSearch.Status.BOT_UNAVAILABLE,
                        "bot offline"));
            }
            String q = query == null ? "" : query.trim();
            int n = Math.max(1, Math.min(100, limit));
            return guilds(instance).thenCompose(guilds -> {
                if (guilds == null) {
                    return CompletableFuture.completedFuture(MemberSearch.of(MemberSearch.Status.ERROR,
                            "the list of servers could not be read"));
                }
                if (guilds.isEmpty()) {
                    return CompletableFuture.completedFuture(MemberSearch.of(MemberSearch.Status.NO_SERVERS,
                            "the bot is in no server"));
                }
                List<String[]> searched = guilds.size() > MAX_SEARCH_SERVERS ? guilds.subList(0, MAX_SEARCH_SERVERS)
                        : guilds;
                List<CompletableFuture<Object>> parts = new java.util.ArrayList<>();
                for (String[] g : searched) {
                    parts.add(searchGuild(instance, g[0], g[1], q, n));
                }
                return CompletableFuture.allOf(parts.toArray(new CompletableFuture<?>[0])).thenApply(v -> {
                    List<MemberSearch.Member> all = new java.util.ArrayList<>();
                    Throwable firstError = null;
                    int ok = 0;
                    for (CompletableFuture<Object> f : parts) {
                        Object r = f.join();
                        if (r instanceof Throwable) {
                            firstError = firstError == null ? (Throwable) r : firstError;
                        } else {
                            ok++;
                            @SuppressWarnings("unchecked")
                            List<MemberSearch.Member> m = (List<MemberSearch.Member>) r;
                            all.addAll(m);
                        }
                    }
                    if (ok == 0 && firstError != null) {
                        logger.warning("Discord member search failed: " + Failures.describe(firstError));
                        return MemberSearch.of(isSlow(firstError) ? MemberSearch.Status.SLOW : MemberSearch.Status.ERROR,
                                Failures.describe(firstError));
                    }
                    if (firstError != null) {
                        logger.info("Discord member search failed in some servers: " + Failures.describe(firstError));
                    }
                    return new MemberSearch(MemberSearch.Status.OK, all, searched.size(), "");
                });
            }).exceptionally(t -> MemberSearch.of(isSlow(t) ? MemberSearch.Status.SLOW : MemberSearch.Status.ERROR,
                    Failures.describe(t)));
        } catch (RuntimeException e) {
            logger.warning("Discord member search failed: " + Failures.describe(e));
            return CompletableFuture.completedFuture(MemberSearch.of(MemberSearch.Status.ERROR, Failures.describe(e)));
        }
    }

    private static boolean isSlow(Throwable t) {
        Throwable cur = Failures.unwrap(t);
        return cur instanceof java.util.concurrent.TimeoutException
                || cur instanceof net.dv8tion.jda.api.exceptions.RateLimitedException;
    }

    /** {@code GET /users/@me/guilds} (cached {@link #GUILD_CACHE_MILLIS}); null on failure. */
    private CompletableFuture<List<String[]>> guilds(JDA instance) {
        List<String[]> cached = guildCache;
        if (cached != null && clock.getAsLong() - guildCacheAt < GUILD_CACHE_MILLIS) {
            return CompletableFuture.completedFuture(cached);
        }
        CompletableFuture<List<String[]>> out = pending(null);
        queueSafely(() -> new RestActionImpl<List<String[]>>(instance, Route.Self.GET_GUILDS.compile(),
                (response, request) -> parseGuilds(response.getArray()))
                .deadline(System.currentTimeMillis() + SEARCH_DEADLINE_MILLIS), list -> {
                    guildCache = list;
                    guildCacheAt = clock.getAsLong();
                    out.complete(list);
                }, err -> {
                    logger.warning("Discord: the list of the bot's servers could not be read: " + Failures.describe(err));
                    out.complete(null);
                });
        return out;
    }

    /** @return [id, name] per server, in Discord's order */
    static List<String[]> parseGuilds(DataArray array) {
        List<String[]> out = new java.util.ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            DataObject g = array.getObject(i);
            String id = g.getString("id", null);
            if (id != null && DiscordIds.isValidSnowflake(id)) {
                out.add(new String[] {id, cap(g.getString("name", null))});
            }
        }
        return out;
    }

    /** One server: the member list, or the Throwable (never completes exceptionally). */
    private CompletableFuture<Object> searchGuild(JDA instance, String guildId, String guildName, String query,
                                                  int limit) {
        CompletableFuture<Object> out = pending(new IllegalStateException("bot stopped"));
        queueSafely(() -> new RestActionImpl<List<MemberSearch.Member>>(instance, MEMBER_SEARCH.compile(guildId)
                .withQueryParams("query", query, "limit", Integer.toString(limit)),
                (response, request) -> parseMembers(response.getArray(), guildName))
                .deadline(System.currentTimeMillis() + SEARCH_DEADLINE_MILLIS), out::complete, out::complete);
        return out;
    }

    /** @return the members of one search answer (guild member objects with a nested user) */
    static List<MemberSearch.Member> parseMembers(DataArray array, String guildName) {
        List<MemberSearch.Member> out = new java.util.ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            DataObject m = array.getObject(i);
            if (!m.hasKey("user") || m.isNull("user")) {
                continue;
            }
            DataObject u = m.getObject("user");
            String id = u.getString("id", null);
            if (id == null || !DiscordIds.isValidSnowflake(id)) {
                continue;
            }
            long joined = 0L;
            String joinedAt = m.getString("joined_at", null);
            if (joinedAt != null) {
                try {
                    joined = java.time.OffsetDateTime.parse(joinedAt).toInstant().toEpochMilli();
                } catch (RuntimeException e) {
                    joined = 0L;
                }
            }
            out.add(new MemberSearch.Member(id, cap(u.getString("username", null)), cap(u.getString("global_name", null)),
                    cap(m.getString("nick", null)), guildName, joined, u.getBoolean("bot", false)));
        }
        return out;
    }

    private static String cap(String s) {
        if (s == null) {
            return null;
        }
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
    }

    // ------------------------------------------------------------------------------------------ interactions

    /** Button click (Discord2FA-JDA-Event thread). Package-private for tests. */
    void handleButton(ButtonInteractionEvent event) {
        if (stopped) {
            return;
        }
        Optional<ButtonIds.Parsed> parsed = ButtonIds.parse(event.getComponentId());
        if (!parsed.isPresent()) {
            return; // not ours
        }
        String sessionId = parsed.get().sessionId();
        String clicker = event.getUser().getId();
        // Discord's 3-second rule: acknowledge before anything else; JDA holds hook requests until it is done
        event.deferEdit().queue(ok -> { }, err ->
                logger.info("Could not acknowledge a Discord button click: " + Failures.describe(err)));
        InteractionHook hook = event.getHook();
        if (parsed.get().action() == ButtonIds.Action.NOT_ME) {
            handleNotMe(event, hook, sessionId, clicker);
            return;
        }

        RequestTracker.Entry<MessageChannel> entry = tracker.get(sessionId);
        RequestTracker.Entry<Long> posted = channelTracker.get(sessionId);
        String recipient = entry != null && entry.recipientId != null ? entry.recipientId
                : posted != null ? posted.recipientId : null;
        if (recipient != null && !recipient.equals(clicker)) {
            logger.fine("Discord button clicked by a user other than the recipient; rejected");
            ephemeral(hook, config.requestInvalidText());
            return;
        }
        GatewayListener target = listener;
        ButtonResponse response;
        try {
            if (target == null) {
                throw new IllegalStateException("no gateway listener registered");
            }
            response = target.onButton(parsed.get().action(), sessionId, clicker);
            if (response == null) {
                throw new IllegalStateException("gateway listener returned null");
            }
        } catch (RuntimeException e) {
            logger.warning("Handling a Discord button click failed: " + Failures.describe(e));
            ephemeral(hook, config.buttonErrorText());
            return;
        }
        if (response.accepted()) {
            // forget the tracking (or tombstone a send whose callback has not run yet); the click edits the message
            tracker.resolve(sessionId, response.messageText(), clock.getAsLong());
            RequestTracker.Resolution<Long> other = channelTracker.resolve(sessionId, response.messageText(),
                    clock.getAsLong());
            if (other.outcome == RequestTracker.ResolveOutcome.EDIT_NOW && other.entry.messageId != event.getMessageIdLong()) {
                editChannelMessage(other.entry.channel, other.entry.messageId, response.messageText(), "button");
            }
            editClicked(event, hook, response.messageText());
        } else {
            ephemeral(hook, response.ephemeralText());
        }
    }

    /**
     * Coordinator addition to A7.1.4: {@code [This isn't me]}: no tracker (stateless); the listener decides
     * asynchronously from the reference and the stored link.
     */
    private void handleNotMe(ButtonInteractionEvent event, InteractionHook hook, String reference, String clicker) {
        GatewayListener target = listener;
        CompletableFuture<ButtonResponse> decided;
        try {
            if (target == null) {
                throw new IllegalStateException("no gateway listener registered");
            }
            decided = target.onNotMe(reference, clicker);
            if (decided == null) {
                throw new IllegalStateException("gateway listener returned null");
            }
        } catch (RuntimeException e) {
            logger.warning("Handling a Discord button click failed: " + Failures.describe(e));
            ephemeral(hook, config.buttonErrorText());
            return;
        }
        decided.whenComplete((response, err) -> {
            if (err != null || response == null) {
                logger.warning("Handling a Discord button click failed: "
                        + (err == null ? "no response" : Failures.describe(err)));
                ephemeral(hook, config.buttonErrorText());
            } else if (response.accepted()) {
                editClicked(event, hook, response.messageText());
            } else {
                ephemeral(hook, response.ephemeralText());
            }
        });
    }

    private void editClicked(ButtonInteractionEvent event, InteractionHook hook, String text) {
        String content = truncate(text);
        try {
            hook.editOriginal(content).setComponents(Collections.<MessageTopLevelComponent>emptyList())
                    .queue(ok -> { }, err -> {
                        logger.fine("Editing through the interaction failed (" + Failures.describe(err)
                                + "); editing by message id");
                        editClickedById(event, content);
                    });
        } catch (RuntimeException e) {
            editClickedById(event, content);
        }
    }

    private void editClickedById(ButtonInteractionEvent event, String content) {
        try {
            editById(event.getChannel(), event.getMessageIdLong(), content, "button");
        } catch (RuntimeException e) {
            logger.info("Could not edit a Discord request message (button): " + Failures.describe(e));
        }
    }

    private void ephemeral(InteractionHook hook, String text) {
        try {
            hook.sendMessage(truncate(text)).setEphemeral(true).queue(ok -> { }, err ->
                    logger.info("Could not answer a Discord button click: " + Failures.describe(err)));
        } catch (RuntimeException e) {
            logger.info("Could not answer a Discord button click: " + Failures.describe(e));
        }
    }

    /** {@code /link} (Discord2FA-JDA-Event thread). Package-private for tests. */
    void handleSlash(SlashCommandInteractionEvent event) {
        if (stopped || !GatewayConfig.LINK_COMMAND.equals(event.getName())) {
            return; // other commands of the same bot are not ours to answer
        }
        if (!isOurLinkCommand(event)) {
            // A5.1.1 (P6): a guild command named /link on the same bot token (a DiscordSRV add-on) is not ours
            logger.fine("Ignored a /" + GatewayConfig.LINK_COMMAND + " that is not the global command of Discord2FA");
            return;
        }
        event.deferReply(true).queue(ok -> { }, err ->
                logger.info("Could not acknowledge /" + GatewayConfig.LINK_COMMAND + ": " + Failures.describe(err)));
        InteractionHook hook = event.getHook();
        User user = event.getUser();
        OptionMapping option = event.getOption(GatewayConfig.LINK_OPTION);
        String code = option == null ? "" : option.getAsString();
        AtomicBoolean answered = new AtomicBoolean();

        GatewayListener target = listener;
        CompletableFuture<String> reply;
        try {
            if (target == null) {
                throw new IllegalStateException("no gateway listener registered");
            }
            reply = target.onLinkCommand(code, user.getId(), user.getName());
            if (reply == null) {
                throw new IllegalStateException("gateway listener returned null");
            }
        } catch (RuntimeException e) {
            logger.warning("Handling /" + GatewayConfig.LINK_COMMAND + " failed: " + Failures.describe(e));
            answerLink(hook, answered, config.linkErrorText());
            return;
        }
        ScheduledFuture<?> timeout = scheduleOnWorker(() -> {
            if (!answered.get()) {
                logger.warning("/" + GatewayConfig.LINK_COMMAND + " got no answer within "
                        + (LINK_REPLY_TIMEOUT_MILLIS / 1000) + " s");
                answerLink(hook, answered, config.linkErrorText());
            }
        }, LINK_REPLY_TIMEOUT_MILLIS);
        reply.whenComplete((text, err) -> {
            if (timeout != null) {
                timeout.cancel(false);
            }
            if (err != null || text == null || text.trim().isEmpty()) {
                if (err != null) {
                    logger.warning("Handling /" + GatewayConfig.LINK_COMMAND + " failed: " + Failures.describe(err));
                } else {
                    logger.warning("Handling /" + GatewayConfig.LINK_COMMAND + " returned no text");
                }
                answerLink(hook, answered, config.linkErrorText());
            } else {
                answerLink(hook, answered, text);
            }
        });
    }

    /**
     * A5.1.1 (P6): only the GLOBAL {@code /link} registered by {@link #registerLinkCommand} is answered; a guild
     * command of the same name (another plugin on the same bot token) is left alone. When the id returned by
     * {@code upsertCommand} is known it must match too.
     */
    boolean isOurLinkCommand(SlashCommandInteractionEvent event) {
        try {
            if (event.isGuildCommand()) {
                return false;
            }
            long id = linkCommandId;
            return id == 0L || event.getCommandIdLong() == id;
        } catch (RuntimeException e) {
            return true; // cannot tell: answer as before
        }
    }

    private void answerLink(InteractionHook hook, AtomicBoolean answered, String text) {
        if (!answered.compareAndSet(false, true)) {
            return;
        }
        try {
            // replaces the deferred ephemeral "thinking" response
            hook.editOriginal(truncate(text)).queue(ok -> { }, err ->
                    logger.info("Could not answer /" + GatewayConfig.LINK_COMMAND + ": " + Failures.describe(err)));
        } catch (RuntimeException e) {
            logger.info("Could not answer /" + GatewayConfig.LINK_COMMAND + ": " + Failures.describe(e));
        }
    }

    /** The {@code /link} definition: one required string option; guild and bot-DM contexts; guild install. */
    SlashCommandData linkCommand() {
        OptionData option = new OptionData(OptionType.STRING, GatewayConfig.LINK_OPTION,
                description(config.linkOptionDescription()), true)
                .setMinLength(1)
                .setMaxLength(MAX_LINK_CODE_LENGTH);
        return Commands.slash(GatewayConfig.LINK_COMMAND, description(config.linkCommandDescription()))
                .addOptions(option)
                .setContexts(InteractionContextType.GUILD, InteractionContextType.BOT_DM)
                .setIntegrationTypes(IntegrationType.GUILD_INSTALL);
    }

    /** Registers {@code /link} with {@code upsertCommand} only (never {@code updateCommands}, spec 2b). */
    void registerLinkCommand(JDA instance) {
        if (linkCommandState != GatewayStatus.CommandState.REGISTERED) {
            linkCommandState = GatewayStatus.CommandState.PENDING;
        }
        try {
            instance.upsertCommand(linkCommand()).queue(
                    command -> {
                        linkCommandState = GatewayStatus.CommandState.REGISTERED;
                        try {
                            linkCommandId = command.getIdLong();
                        } catch (RuntimeException e) {
                            linkCommandId = 0L;
                        }
                        logger.fine("Registered the /" + GatewayConfig.LINK_COMMAND + " command");
                    },
                    err -> {
                        linkCommandState = GatewayStatus.CommandState.FAILED;
                        logger.warning("Could not register the /" + GatewayConfig.LINK_COMMAND + " command: "
                                + Failures.describe(err));
                    });
        } catch (RuntimeException e) {
            linkCommandState = GatewayStatus.CommandState.FAILED;
            logger.warning("Could not register the /" + GatewayConfig.LINK_COMMAND + " command: "
                    + Failures.describe(e));
        }
    }

    /** JDA event adapter; every method runs on a Discord2FA-JDA-Event thread. */
    final class Events extends ListenerAdapter {
        @Override
        public void onReady(ReadyEvent event) {
            JDA instance = event.getJDA();
            CompletableFuture<Void> start;
            synchronized (lifecycle) {
                if (stopped) {
                    return;
                }
                jda = instance; // may arrive before build() returned on the worker
                start = startFuture;
            }
            disconnected.set(false);
            String name;
            try {
                name = instance.getSelfUser().getName();
            } catch (RuntimeException e) {
                name = "?";
            }
            botName = name;
            try {
                long app = instance.getSelfUser().getApplicationIdLong();
                applicationId = app == 0L ? "" : Long.toUnsignedString(app);
            } catch (RuntimeException e) {
                applicationId = "";
            }
            loginFailedFlag = false;
            boolean afterRetries = failedLogins > 0;
            failedLogins = 0;
            logger.info("Discord bot connected as " + name + (afterRetries ? " (after failed login attempts)" : "")
                    + ".");
            // FIX ux-config-docs-first-run-console: the next step for a new owner, once per gateway
            String invite = GatewayStatus.inviteUrl(applicationId);
            if (!invite.isEmpty() && !inviteLogged) {
                inviteLogged = true;
                logger.info("Bot invite link (if the bot is not in your Discord server yet): " + invite
                        + " - then run /discord2fa setup in game to check everything.");
            }
            registerLinkCommand(instance);
            if (start != null) {
                start.complete(null);
            }
        }

        @Override
        public void onButtonInteraction(ButtonInteractionEvent event) {
            handleButton(event);
        }

        @Override
        public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
            handleSlash(event);
        }

        @Override
        public void onSessionDisconnect(SessionDisconnectEvent event) {
            if (!stopped && disconnected.compareAndSet(false, true)) {
                logger.warning("Discord connection lost; reconnecting automatically. Players are treated as"
                        + " 'bot unavailable' until it is back.");
            }
        }

        @Override
        public void onSessionResume(SessionResumeEvent event) {
            reconnected();
        }

        @Override
        public void onSessionRecreate(SessionRecreateEvent event) {
            reconnected();
        }

        private void reconnected() {
            if (!stopped && disconnected.compareAndSet(true, false)) {
                logger.info("Discord connection restored.");
            }
        }

        @Override
        public void onStatusChange(StatusChangeEvent event) {
            logger.fine("Discord status " + event.getOldStatus() + " -> " + event.getNewStatus());
        }

        @Override
        public void onShutdown(ShutdownEvent event) {
            CompletableFuture<Void> start;
            synchronized (lifecycle) {
                start = startFuture;
            }
            if (creating) {
                // JDA shuts itself down inside build() when the login fails (verifyToken); the worker's catch
                // logs the real reason once (FIX discord-login-failure-double-severe)
                return;
            }
            if (start != null && start.completeExceptionally(
                    new IllegalStateException("Discord connection closed (code " + event.getCode() + ")"))) {
                logger.severe("Discord connection closed before the bot was ready (close code " + event.getCode()
                        + ").");
            } else if (!stopped) {
                // only configuration close codes end the session for good (4004 token, 4010-4014); a reload does
                // not restart the gateway (I.md B3), so the fix needs a server restart
                logger.severe("Discord connection closed (close code " + event.getCode()
                        + "); the bot stays offline until the server is restarted (check bot-token and the bot's"
                        + " settings in the Discord developer portal; /discord2fa reloadConfig does not restart the bot).");
            }
        }
    }

    /** @return the event adapter (tests) */
    Events events() {
        return events;
    }

    // --------------------------------------------------------------------------------------------- helpers

    /** A synchronous failure while constructing or queuing a REST action needs the same cleanup as a callback. */
    private static <T> void queueSafely(Supplier<RestAction<T>> action, Consumer<T> success, Consumer<Throwable> failure) {
        try {
            action.get().queue(success, failure);
        } catch (RuntimeException e) {
            failure.accept(e);
        }
    }

    private <T> CompletableFuture<T> pending(T stopValue) {
        CompletableFuture<T> f = new CompletableFuture<>();
        outstanding.put(f, () -> f.complete(stopValue));
        f.whenComplete((v, t) -> outstanding.remove(f));
        if (stopped) {
            f.complete(stopValue);
        }
        return f;
    }

    /** @return number of futures not yet completed (tests) */
    int outstandingCount() {
        return outstanding.size();
    }

    /** @return the tracker (tests) */
    RequestTracker<Long> channelTracker() {
        return channelTracker;
    }

    RequestTracker<MessageChannel> tracker() {
        return tracker;
    }

    private void maybePurge() {
        long now = clock.getAsLong();
        if (now - lastPurge >= PURGE_INTERVAL_MILLIS) {
            lastPurge = now;
            tracker.purge(now, ENTRY_TTL_MILLIS, TOMBSTONE_TTL_MILLIS);
            channelTracker.purge(now, ENTRY_TTL_MILLIS, TOMBSTONE_TTL_MILLIS);
        }
    }

    private ScheduledFuture<?> scheduleOnWorker(Runnable task, long delayMillis) {
        ScheduledExecutorService w;
        synchronized (lifecycle) {
            w = worker;
        }
        if (w == null) {
            return null;
        }
        try {
            return w.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return null;
        }
    }

    /**
     * @param recipient for {@link Kind#ADMIN}: an already formatted target ({@link #adminTarget} /
     *                  {@link #channelTarget}); ignored otherwise (player ids are not logged)
     */
    private void logFailure(Kind kind, String recipient, DeliveryResult result, Throwable cause) {
        String reason = cause == null ? result.name() : result.name() + ", " + Failures.describe(cause);
        if (kind == Kind.ADMIN) {
            logger.warning("Discord " + kind.label + " to " + recipient + " failed: " + reason);
            return;
        }
        Level level = result == DeliveryResult.ERROR || result == DeliveryResult.BOT_UNAVAILABLE
                ? Level.WARNING : Level.INFO;
        logger.log(level, "Discord " + kind.label + " not delivered: " + reason);
    }

    static Activity activity(GatewayConfig config, Logger logger) {
        if (!config.activityEnabled()) {
            return null;
        }
        String text = config.activityText() == null ? "" : config.activityText().trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() > MAX_ACTIVITY_LENGTH) {
            text = text.substring(0, MAX_ACTIVITY_LENGTH);
        }
        Activity.ActivityType type;
        try {
            type = Activity.ActivityType.valueOf(config.activityType().trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            logger.warning("bot-activity.type '" + config.activityType() + "' is unknown; using PLAYING.");
            type = Activity.ActivityType.PLAYING;
        }
        try {
            return Activity.of(type, text);
        } catch (RuntimeException e) {
            logger.warning("bot-activity could not be used with type " + type + " (" + Failures.describe(e)
                    + "); using PLAYING.");
            try {
                return Activity.playing(text);
            } catch (RuntimeException e2) {
                return null;
            }
        }
    }

    static String adminTarget(String discordId) {
        return "admin " + safeId(discordId);
    }

    static String channelTarget(long channelId) {
        return "notification channel " + Long.toUnsignedString(channelId);
    }

    static boolean validContent(String text) {
        return text != null && !text.trim().isEmpty() && text.length() <= MAX_CONTENT_LENGTH;
    }

    static boolean validLabel(String label) {
        return label != null && !label.trim().isEmpty() && label.length() <= MAX_LABEL_LENGTH;
    }

    /** Edits and ephemeral answers are never refused for length: cut at Discord's limit. */
    static String truncate(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_CONTENT_LENGTH ? text : text.substring(0, MAX_CONTENT_LENGTH);
    }

    static String description(String text) {
        String d = text == null ? "" : text.trim();
        if (d.isEmpty()) {
            d = "-";
        }
        return d.length() <= MAX_DESCRIPTION_LENGTH ? d : d.substring(0, MAX_DESCRIPTION_LENGTH);
    }

    /** Ids from config/commands in log lines: digits only, bounded, so a pasted secret never lands in a log. */
    static String safeId(String id) {
        if (id == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length() && sb.length() < 24; i++) {
            char c = id.charAt(i);
            sb.append(c >= '0' && c <= '9' ? c : '?');
        }
        return sb.toString();
    }

    private long remaining(long end) {
        return Math.max(0L, end - clock.getAsLong());
    }

    private static void shutdownPool(ExecutorService pool, long waitMillis) {
        if (pool == null) {
            return;
        }
        pool.shutdownNow();
        try {
            pool.awaitTermination(Math.max(0L, waitMillis), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeHttp(OkHttpClient http) {
        if (http == null) {
            return;
        }
        try {
            http.dispatcher().executorService().shutdownNow();
            http.connectionPool().evictAll();
        } catch (RuntimeException ignored) {
            // best effort
        }
    }

    static ThreadFactory daemonThreads(String name) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    private static long monotonicMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }
}
