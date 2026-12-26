package io.github.eylexlive.discord2fa;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.auth.JoinListener;
import io.github.eylexlive.discord2fa.auth.Restrictions;
import io.github.eylexlive.discord2fa.auth.Seat;
import io.github.eylexlive.discord2fa.command.AuthCommand;
import io.github.eylexlive.discord2fa.command.MainCommand;
import io.github.eylexlive.discord2fa.compat.BukkitPlatform;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.ConfigMigrator;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.core.SessionRegistry;
import io.github.eylexlive.discord2fa.discord.DiscordGateway;
import io.github.eylexlive.discord2fa.discord.GatewayConfig;
import io.github.eylexlive.discord2fa.discord.JdaGateway;
import io.github.eylexlive.discord2fa.hook.AuthMeInstaller;
import io.github.eylexlive.discord2fa.hook.DiscordSrvHook;
import io.github.eylexlive.discord2fa.hook.LoginPluginHandle;
import io.github.eylexlive.discord2fa.storage.LegacyImporter;
import io.github.eylexlive.discord2fa.storage.SqlStorage;
import io.github.eylexlive.discord2fa.storage.Storage;
import io.github.eylexlive.discord2fa.storage.UnavailableStorage;
import io.github.eylexlive.discord2fa.storage.YamlStorage;
import io.github.eylexlive.discord2fa.util.BukkitTaskScheduler;
import io.github.eylexlive.discord2fa.util.Scheduler;
import io.github.eylexlive.discord2fa.util.UpdateCheck;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.AdvancedPie;
import org.bstats.charts.SimplePie;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.File;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Plugin main: wires everything and owns the lifecycle (package I).
 *
 * <h2>Enable (server thread), in this order</h2>
 * <ol>
 *   <li>{@code platform = new BukkitPlatform(this, getLogger())} FIRST (spec A1.3).</li>
 *   <li>{@code ConfigMigrator.run} → {@code Settings.load(YamlFiles.load(config.yml))} →
 *       {@code Messages.load(..., platform.has(HEX_COLORS))}. Never {@code getConfig()} (1.8.8 platform charset).
 *       A {@code config.yml} that cannot be parsed leaves every setting at its default AND opens no storage (the
 *       storage type is unknown; guessing YAML would make MySQL-linked players look unlinked).</li>
 *   <li>{@code Seat}; {@code seat.removeAllTagged(server)} before anyone can be held (crash leftovers).</li>
 *   <li>Scheduler, code generator, clock, session registry, record cache, link requests (TTL fixed until restart).</li>
 *   <li>Storage ({@code YamlStorage} / {@code SqlStorage}; {@link UnavailableStorage} for an unknown
 *       {@code mysql.enabled} or an unreadable config). {@code init()} is not awaited: startup barrier =
 *       {@code storage.init().thenCompose(v -> importer.runIfNeeded())}, so pre-logins wait for storage and the v3
 *       import; a failed barrier is logged once and every pre-login applies {@code on-storage-failure}. The plugin is
 *       never disabled for a storage failure (that would let everybody in).</li>
 *   <li>{@code JdaGateway} (texts from {@code discord.*}), {@code AuthService}, {@code gateway.setListener(auth)}.
 *       The gateway is started only when a real token is configured; otherwise one instruction is logged and the bot
 *       stays offline, so linked players are handled by {@code on-bot-unavailable}.</li>
 *   <li>{@code Restrictions} object; hooks: AuthMe (only when AuthMe is enabled and {@code authme-support} is on; the
 *       poll predicate is {@code AuthMeHook::isLoginStepDone}, C.md R1 / E.md 1) and DiscordSRV (only when
 *       {@code discordsrv-links} is on and DiscordSRV is installed; a disabled DiscordSRV makes the hook fail
 *       closed). {@code softdepend} in plugin.yml makes both enable before Discord2FA.</li>
 *   <li>Listeners: {@code Restrictions} (+ {@code registerPlatformEvents}, + {@code registerSeatSweeper} once), then
 *       {@code JoinListener} last; commands {@code auth}, {@code discord2fa}; housekeeping every 60 s on the server
 *       thread; bStats (id {@value #BSTATS_ID}) if {@code metrics}; the update check if {@code check-for-updates}.</li>
 *   <li>Players already online (plugin reload): {@code auth.preLogin} async, then on the server thread
 *       {@code auth.onJoin} (and {@code onLoginPluginLogin} when AuthMe already logged them in); a denying pre-login
 *       kicks. They are not held until then (accepted gap, reload only).</li>
 * </ol>
 * An unexpected exception during enable is logged, everything already started is shut down again, and under
 * {@code on-storage-failure: DENY} (the default) a lockdown listener refuses every new login until the cause is
 * fixed: a half-wired 2FA plugin must not let players in unchallenged.
 *
 * <h2>Disable (server thread), every step on its own and exception-safe</h2>
 * bStats off, housekeeping cancelled, {@code auth.shutdown()} (stands held players up and kicks them),
 * {@code seat.removeAllTagged}, the v3 importer cancelled, {@code storage.close()} (bounded; it flushes), {@code gateway.stop()}
 * (bounded), hooks closed, all listeners of this plugin unregistered and its tasks cancelled (so {@code /reload} and
 * plugin managers leave no duplicate listener or timer behind), {@code platform.close()} last.
 *
 * <h2>Reload ({@code /discord2fa reload})</h2>
 * Re-runs the migrator, parses {@code config.yml} (on a parse error the old snapshots stay and the command reports
 * failure; the parser message is never logged because it can quote the token), loads the messages, swaps both
 * snapshots. Storage, gateway, hooks, bStats and the link-code TTL are not restarted; changed keys that need a
 * restart are listed in the log.
 */
public final class Discord2FA extends JavaPlugin {

    /** bStats plugin id (spec 3). */
    public static final int BSTATS_ID = 8019;

    /** Housekeeping period: 60 s. */
    static final long HOUSEKEEPING_TICKS = 20L * 60L;
    /** A pre-login cache entry older than this without an online player is dropped (F.md section I). */
    static final Duration RECORD_MAX_AGE = Duration.ofMinutes(10);
    /** Bounded wait of {@code gateway.stop()}. */
    static final Duration GATEWAY_STOP_TIMEOUT = Duration.ofSeconds(5);

    private static volatile Discord2FA instance;

    private Platform platform;
    private volatile Settings settings;
    private volatile Messages messages;
    private Scheduler scheduler;
    private Storage storage;
    private DiscordGateway gateway;
    private AuthService authService;

    private Seat seat;
    private Restrictions restrictions;
    private RecordCache records;
    private LinkRequests linkRequests;
    private LoginPluginHandle loginPlugin;
    private DiscordSrvHook discordSrvHook;
    /** A5.1.1: why the DiscordSRV links cannot be used when no hook was made (not installed, too old), else null. */
    private volatile String unusableDiscordSrv;
    private volatile boolean discordSrvWarned;
    /** A5.1.1 / A5.1.2: warnings found at enable, repeated by {@code /discord2fa setup}. */
    private volatile List<String> startupWarnings = Collections.emptyList();
    /** A5.1.6: what the last reload could not apply. */
    private volatile List<String> lastReloadRestart = Collections.emptyList();
    /** The v3 importer of this enable (cancelled on disable: FIX threading-v3-import-outlives-disable). */
    private volatile LegacyImporter importer;
    private Metrics metrics;
    private Scheduler.Task housekeeping;
    /** A6.1: counts server ticks for {@code ChatSpacing} (one block per event and moment). */
    private Scheduler.Task chatTicker;
    private volatile List<String> hooksInUse = Collections.emptyList();
    /** Proxy detection made at enable (spec A3.2), for the console block and {@code /discord2fa setup}. */
    private volatile io.github.eylexlive.discord2fa.core.ProxySetup proxySetup =
            io.github.eylexlive.discord2fa.core.ProxySetup.NONE;
    /** Storage / startup-barrier state for {@code /discord2fa setup} (spec A3.6). */
    private volatile io.github.eylexlive.discord2fa.command.SetupDiagnostics.StorageState storageState =
            io.github.eylexlive.discord2fa.command.SetupDiagnostics.StorageState.STARTING;

    @Override
    public void onEnable() {
        instance = this;
        try {
            enable();
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.SEVERE, "Discord2FA could not start because of an unexpected error; everything it"
                    + " had started is being stopped again.", e);
            shutdownComponents();
            enterLockdown();
        }
    }

    private void enable() {
        platform = new BukkitPlatform(this, getLogger());
        // A5.1.3: the server logs every typed command; the code of /auth must not end up in the log (A5-B)
        io.github.eylexlive.discord2fa.util.CommandLogMask.install(this, java.util.Arrays.asList("auth", "dcauth"));
        File folder = getDataFolder();
        if (!folder.isDirectory() && !folder.mkdirs()) {
            getLogger().warning("Could not create the plugin folder " + folder.getPath());
        }

        // 2. configuration and messages
        migrateConfig(folder);
        boolean configReadable = loadSettingsAtStartup(folder);
        messages = Messages.load(folder, this, getLogger(), platform.has(Capability.HEX_COLORS));

        // 3. seats left over by a crash
        seat = new Seat(platform, this::settings, getLogger());
        int removed = seat.removeAllTagged(getServer());
        if (removed > 0) {
            getLogger().info("Removed " + removed + " seat armor stand(s) left over from an earlier run.");
        }

        // 4. core state
        scheduler = new BukkitTaskScheduler(this);
        CodeGenerator codes = new CodeGenerator();
        // server time zone: %time% of the approval message (spec A3.7) shows the server's local time
        Clock clock = Clock.systemDefaultZone();
        SessionRegistry sessions = new SessionRegistry();
        records = new RecordCache(clock);
        linkRequests = new LinkRequests(codes, clock, settings.linking().codeExpiry());

        // 5. storage and the startup barrier
        CompletableFuture<?> barrier = openStorage(folder, configReadable);

        // 6. gateway and the flow
        gateway = new JdaGateway(gatewayConfig(settings, messages), getLogger());
        authService = new AuthService(getServer(), this::settings, this::messages, storage, gateway, scheduler,
                sessions, seat, platform, linkRequests, records, codes, clock, getLogger());
        authService.setStartupBarrier(barrier);
        gateway.setListener(authService);
        startGateway();

        // 7. restrictions object and hooks (both must be set up before the join listener exists)
        restrictions = new Restrictions(getServer(), sessions, this::settings, this::messages, seat, platform,
                scheduler);
        installHooks();
        reportProxySetup();
        warnOfflineDiscordSrv();

        // 8. listeners, commands, housekeeping, bStats, update check
        PluginManager pm = getServer().getPluginManager();
        pm.registerEvents(restrictions, this);
        restrictions.registerPlatformEvents();
        platform.registerSeatSweeper(restrictions);
        pm.registerEvents(new JoinListener(authService), this);
        registerCommand("auth", new AuthCommand(authService, this::messages));
        MainCommand main = new MainCommand(getServer(), this::settings, this::messages, authService,
                storage, gateway, linkRequests, records, scheduler, this::reload);
        main.setClock(clock); // follow-up 22 Nov: the generateBackupCodes confirm window
        pm.registerEvents(main, this); // follow-up 22 Nov: a pending confirm prompt ends at quit
        main.setDiagnostics(new io.github.eylexlive.discord2fa.command.SetupDiagnostics() {
            @Override
            public String storageType() {
                return storage == null ? "-" : storage.type();
            }

            @Override
            public StorageState storageState() {
                return storageState;
            }

            @Override
            public List<String> hooks() {
                return hooksInUse;
            }

            @Override
            public io.github.eylexlive.discord2fa.core.ProxySetup proxy() {
                return proxySetup;
            }

            @Override
            public long seatsSpawned() {
                Seat s = seat;
                return s == null ? 0L : s.spawnedCount();
            }

            @Override
            public long seatsFailed() {
                Seat s = seat;
                return s == null ? 0L : s.failedCount();
            }

            @Override
            public String loginRedirect() {
                LoginPluginHandle login = loginPlugin;
                return login == null ? "" : login.loginRedirect();
            }

            @Override
            public List<String> warnings() {
                return setupWarnings();
            }
        });
        main.setReloadReport(() -> lastReloadRestart);
        registerCommand("discord2fa", main);
        housekeeping = scheduler.runTimer(this::housekeeping, HOUSEKEEPING_TICKS, HOUSEKEEPING_TICKS);
        // A6.1: one blank line between blocks of chat (chat-spacing, read at every line so a reload applies)
        io.github.eylexlive.discord2fa.compat.ChatSpacing.install(() -> settings.presentation().chatSpacing());
        io.github.eylexlive.discord2fa.compat.CommandMentions.install(() -> messages); // A6 follow-up
        chatTicker = scheduler.runTimer(io.github.eylexlive.discord2fa.compat.ChatSpacing::tick, 1L, 1L);
        startMetrics();
        startUpdateCheck();

        // 9. players already online (plugin reload)
        adoptOnlinePlayers();

        getLogger().info("Discord2FA " + getDescription().getVersion() + " enabled: storage " + storage.type()
                + ", verification " + settings.verification().mode() + ", hold style " + settings.holdStyle()
                + ", hooks " + (hooksInUse.isEmpty() ? "none" : String.join(", ", hooksInUse))
                + ", bot " + (settings.bot().tokenConfigured() ? "connecting" : "not configured") + ".");
    }

    // ------------------------------------------------------------------ configuration

    private void migrateConfig(File folder) {
        try {
            new ConfigMigrator(folder, getLogger()).run(() -> getResource("config.yml"));
        } catch (UncheckedIOException e) {
            // only a missing bundled resource or a failed write/backup; the existing file is still read below
            getLogger().severe("config.yml could not be created or updated: " + e.getCause().getClass().getSimpleName()
                    + ". The existing file (if any) is used as it is.");
        }
    }

    /** @return false when config.yml could not be parsed (defaults are used and no storage is opened) */
    private boolean loadSettingsAtStartup(File folder) {
        File file = new File(folder, "config.yml");
        try {
            settings = Settings.load(YamlFiles.load(file), getLogger());
            return true;
        } catch (Exception e) {
            // never the parser message: it can quote the token or the MySQL password
            getLogger().severe("config.yml could not be read" + YamlFiles.errorPosition(e)
                    + "; every setting uses its default and NO storage is opened, so every login is handled by"
                    + " on-storage-failure (default DENY: refused) until the file is fixed and the server restarted.");
            settings = Settings.load(null, getLogger());
            return false;
        }
    }

    /**
     * {@code /discord2fa reload} (server thread). Never restarts storage, the gateway or hooks.
     *
     * @return false if config.yml could not be parsed (the old snapshots stay active)
     */
    boolean reload() {
        Settings old = settings;
        File folder = getDataFolder();
        migrateConfig(folder);
        Settings next;
        try {
            next = Settings.load(YamlFiles.load(new File(folder, "config.yml")), getLogger());
        } catch (Exception e) {
            getLogger().warning("Reload failed: config.yml could not be read" + YamlFiles.errorPosition(e)
                    + "; the old settings stay active.");
            return false;
        }
        Messages nextMessages = Messages.load(folder, this, getLogger(), platform.has(Capability.HEX_COLORS));
        Messages oldMessages = messages;
        settings = next;
        messages = nextMessages;
        List<String> restart = restartNeeded(old, next);
        restart.addAll(restartNeededTexts(oldMessages, nextMessages));
        lastReloadRestart = Collections.unmodifiableList(new ArrayList<>(restart));
        if (!restart.isEmpty()) {
            getLogger().warning("Reloaded. These changes take effect only after a server restart: "
                    + String.join(", ", restart) + ".");
        } else {
            getLogger().info("Configuration and messages reloaded.");
        }
        return true;
    }

    /**
     * A5.1.6: texts the bot received at start-up (command descriptions, button and link error texts); a changed value
     * shows only after a restart.
     */
    static List<String> restartNeededTexts(Messages old, Messages next) {
        List<String> out = new ArrayList<>();
        if (old == null || next == null) {
            return out;
        }
        for (String key : java.util.Arrays.asList(MessageKeys.DISCORD_COMMAND_DESCRIPTION,
                MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION, MessageKeys.DISCORD_BUTTON_ERROR,
                MessageKeys.DISCORD_LINK_ERROR, MessageKeys.DISCORD_REQUEST_INVALID)) {
            if (!Objects.equals(old.raw(key), next.raw(key))) {
                out.add(key);
            }
        }
        return out;
    }

    /** Keys whose new value the running plugin does not apply (they were consumed at start-up). */
    static List<String> restartNeeded(Settings old, Settings next) {
        List<String> out = new ArrayList<>();
        if (old == null || next == null) {
            return out;
        }
        if (!Objects.equals(old.bot().token(), next.bot().token())) {
            out.add("bot-token");
        }
        if (old.bot().activityEnabled() != next.bot().activityEnabled()
                || !Objects.equals(old.bot().activityType(), next.bot().activityType())
                || !Objects.equals(old.bot().activityText(), next.bot().activityText())) {
            out.add("bot-activity");
        }
        if (old.bot().dmIntervalMillis() != next.bot().dmIntervalMillis()
                || old.bot().dmMaxInFlight() != next.bot().dmMaxInFlight()) {
            out.add("bot-dm-pacing");
        }
        if (!Objects.equals(old.bot().proxy(), next.bot().proxy())) {
            out.add("bot-proxy");
        }
        if (old.storage().type() != next.storage().type()
                || !Objects.equals(old.storage().mysql(), next.storage().mysql())) {
            out.add("mysql");
        }
        if (old.linking().codeExpiryMinutes() != next.linking().codeExpiryMinutes()) {
            out.add("link-code-expiry-minutes");
        }
        if (old.authMeHook() != next.authMeHook()) {
            out.add("authme-support");
        }
        if (old.discordSrvLinks() != next.discordSrvLinks() && next.discordSrvLinks()) {
            out.add("discordsrv-links (switching it on)");
        }
        if (old.metrics() != next.metrics()) {
            out.add("metrics");
        }
        return out;
    }

    // ------------------------------------------------------------------ storage

    private CompletableFuture<?> openStorage(File folder, boolean configReadable) {
        Settings.StorageSettings s = settings.storage();
        DataSource legacySql = null;
        if (!configReadable) {
            storage = new UnavailableStorage("config.yml could not be read");
        } else if (s.type() == Settings.StorageType.INVALID) {
            storage = new UnavailableStorage("mysql.enabled in config.yml is not true or false");
        } else if (s.type() == Settings.StorageType.MYSQL) {
            SqlStorage sql = new SqlStorage(s.mysql(), getLogger());
            legacySql = sql.dataSource();
            storage = sql;
        } else {
            storage = new YamlStorage(new File(folder, YamlStorage.FILE_NAME), getLogger());
        }
        CompletableFuture<?> barrier;
        if (storage instanceof UnavailableStorage) {
            barrier = storage.init();
        } else {
            // A.md request 1: never store a v3 link under the name-derived offline UUID on an online-mode server
            LegacyImporter legacy = new LegacyImporter(storage, folder, legacySql,
                    LegacyImporter.rejectingOfflineUuids(name -> getServer().getOfflinePlayer(name).getUniqueId(),
                            getServer().getOnlineMode()), getLogger());
            importer = legacy;
            barrier = storage.init().thenCompose(v -> legacy.runIfNeeded()).thenCompose(v -> restoreLinkCodes());
        }
        final String type = storage.type();
        barrier.whenComplete((result, error) -> {
            storageState = error != null ? io.github.eylexlive.discord2fa.command.SetupDiagnostics.StorageState.FAILED
                    : io.github.eylexlive.discord2fa.command.SetupDiagnostics.StorageState.READY;
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                getLogger().severe("Storage (" + type + ") is not available: "
                        + io.github.eylexlive.discord2fa.core.IpAddresses.redactAddresses(cause.getMessage())
                        + ". Every login is handled by on-storage-failure until this is fixed and the server"
                        + " restarted.");
            } else {
                getLogger().fine("Storage (" + type + ") ready.");
            }
        });
        return barrier;
    }

    /**
     * A7.2: administrators' link codes survive a restart: they are stored as hashes ({@code LinkRequests.Store} →
     * {@code Storage#saveLinkCode}) and put back here, before the first login (part of the startup barrier). A failure
     * only costs the pending codes (logged), never the start.
     */
    private CompletableFuture<Void> restoreLinkCodes() {
        final Storage st = storage;
        final LinkRequests links = linkRequests;
        links.setStore(new LinkRequests.Store() {
            @Override
            public void saved(LinkRequests.Request r) {
                st.saveLinkCode(new io.github.eylexlive.discord2fa.storage.StoredLinkCode(r.playerId(), r.playerName(),
                        r.codeHash(), r.expiresAtMillis())).whenComplete((v, e) -> {
                            if (e != null) {
                                getLogger().warning("Could not store the link code of " + r.playerName()
                                        + "; it works until the server restarts (" + e.getMessage() + ")");
                            }
                        });
            }

            @Override
            public void removed(java.util.UUID playerId) {
                st.deleteLinkCode(playerId).whenComplete((v, e) -> {
                    if (e != null) {
                        getLogger().fine("Could not delete a stored link code: " + e.getMessage());
                    }
                });
            }
        });
        CompletableFuture<Void> done = new CompletableFuture<>();
        st.loadLinkCodes().whenComplete((list, e) -> {
            if (e != null) {
                getLogger().warning("Pending link codes could not be read (" + e.getMessage() + "); they must be"
                        + " issued again");
            } else {
                int n = links.restoreAdmin(list);
                if (n > 0) {
                    getLogger().info("Restored " + n + " pending link code(s) of addToVerifyList.");
                }
            }
            done.complete(null);
        });
        return done;
    }

    // ------------------------------------------------------------------ Discord

    static GatewayConfig gatewayConfig(Settings s, Messages m) {
        Settings.Bot bot = s.bot();
        return new GatewayConfig(bot.tokenConfigured() ? bot.token() : "", bot.activityEnabled(), bot.activityType(),
                bot.activityText(), m.plain(MessageKeys.DISCORD_COMMAND_DESCRIPTION),
                m.plain(MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION), m.plain(MessageKeys.DISCORD_BUTTON_ERROR),
                m.plain(MessageKeys.DISCORD_LINK_ERROR), m.plain(MessageKeys.DISCORD_REQUEST_INVALID),
                GATEWAY_STOP_TIMEOUT, bot.dmIntervalMillis(), bot.dmMaxInFlight(), proxyConfig(bot.proxy()));
    }

    /** {@code bot-proxy.*} → the gateway's Bukkit-free mirror (spec A3.8). */
    static io.github.eylexlive.discord2fa.discord.ProxyConfig proxyConfig(Settings.BotProxy p) {
        if (p == null || !p.enabled()) {
            return io.github.eylexlive.discord2fa.discord.ProxyConfig.NONE;
        }
        io.github.eylexlive.discord2fa.discord.ProxyConfig.Type type = p.type() == Settings.ProxyType.SOCKS5
                ? io.github.eylexlive.discord2fa.discord.ProxyConfig.Type.SOCKS5
                : io.github.eylexlive.discord2fa.discord.ProxyConfig.Type.HTTP;
        return new io.github.eylexlive.discord2fa.discord.ProxyConfig(type, p.host(), p.port(), p.username(),
                p.password());
    }

    private void startGateway() {
        String policy = policyText(settings.onBotUnavailable());
        if (!settings.bot().tokenConfigured()) {
            getLogger().warning("No Discord bot token is set, so the Discord bot is offline. To set it up: create an"
                    + " application and bot at https://discord.com/developers/applications (no privileged gateway"
                    + " intent is needed), copy the bot token into bot-token in plugins/" + getDataFolder().getName()
                    + "/config.yml, invite the bot to your Discord server, then restart the server and run /discord2fa setup. Until then linked"
                    + " players are handled by on-bot-unavailable: " + policy + ".");
            return;
        }
        try {
            gateway.start().whenComplete((ok, error) -> {
                if (error == null) {
                    // the gateway itself logs "Discord bot connected as <name>" (RUNTIME-FINDINGS 1: one line only)
                    getLogger().fine("Discord gateway start completed.");
                } else {
                    getLogger().warning("The Discord bot is not connected; linked players are handled by"
                            + " on-bot-unavailable: " + policy + ".");
                }
            });
        } catch (RuntimeException e) {
            getLogger().log(Level.WARNING, "The Discord bot could not be started; linked players are handled by"
                    + " on-bot-unavailable: " + policy + ".", e);
        }
    }

    private static String policyText(Settings.FailurePolicy policy) {
        return policy == Settings.FailurePolicy.ALLOW ? "ALLOW (let in without verification)"
                : "DENY (held, only a backup code lets them in)";
    }

    // ------------------------------------------------------------------ hooks

    private void installHooks() {
        PluginManager pm = getServer().getPluginManager();
        List<String> used = new ArrayList<>();
        boolean authMeEnabled = pm.isPluginEnabled(AuthMeInstaller.PLUGIN_NAME);
        List<String> warnings = new ArrayList<>();
        if (settings.authMeHook() && !authMeEnabled) {
            // A5.1.2: one clear line (v3 printed an error here)
            getLogger().info("authme-support is true, but AuthMe is not installed or not enabled; the Discord check"
                    + " starts when the player joins.");
        }
        if (!settings.authMeHook() && authMeEnabled) {
            // A5.1.2: without the hook the Discord check starts at join, while AuthMe still waits for the password;
            // AuthMe blocks /auth before its login, so AuthMe's own login commands must pass for held players
            restrictions.setUnhookedLoginPlugin(AuthMeInstaller.PLUGIN_NAME);
            String text = "AuthMe is installed but authme-support is false: the Discord check starts when the player"
                    + " joins, before the AuthMe login. AuthMe's login commands (/login, /register, /2fa, ...) are let"
                    + " through for waiting players so they can still log in. Set authme-support: true and restart, so"
                    + " the Discord check starts after the AuthMe login.";
            getLogger().warning(text);
            warnings.add("AuthMe is installed but authme-support is false (set it to true and restart)");
        }
        if (settings.authMeHook() && authMeEnabled) {
            try {
                loginPlugin = AuthMeInstaller.install(this, authService, restrictions, getLogger());
                used.add(loginPlugin.pluginName());
                getLogger().info("AuthMe hooked: the Discord check starts after the AuthMe login.");
            } catch (RuntimeException | LinkageError e) {
                loginPlugin = null;
                getLogger().log(Level.WARNING, "AuthMe is installed but could not be hooked; the Discord check starts"
                        + " when the player joins instead.", e);
            }
        }
        if (settings.discordSrvLinks()) {
            org.bukkit.plugin.Plugin dsrv = pm.getPlugin("DiscordSRV");
            String version = dsrv == null ? null : dsrv.getDescription().getVersion();
            if (dsrv == null) {
                getLogger().warning("discordsrv-links is on, but DiscordSRV is not installed; DiscordSRV links are"
                        + " not used. Players seen with a DiscordSRV link before are refused until DiscordSRV is back"
                        + " (or discordsrv-links is set to false).");
                unusableDiscordSrv = DiscordSrvHook.STATE_NOT_INSTALLED;
                authService.setExternalLinkSource(unusableSource());
            } else if (!discordSrvVersionSupported(version)) {
                // A5.1.1 (P8): DiscordSRV before 1.27 has another link API; every look-up would fail
                getLogger().warning("DiscordSRV " + version + " is too old for discordsrv-links (1.27 or newer is"
                        + " needed); DiscordSRV links are not used. Players seen with a DiscordSRV link before are"
                        + " refused until DiscordSRV is updated (or discordsrv-links is set to false).");
                unusableDiscordSrv = "DiscordSRV " + version + " is too old (1.27 or newer is needed)";
                authService.setExternalLinkSource(unusableSource());
            } else {
                discordSrvHook = new DiscordSrvHook(getLogger());
                authService.setExternalLinkSource(discordSrvHook);
                used.add("DiscordSRV");
                getLogger().info("DiscordSRV links are used for players without an own link.");
                // A5.1.1 (P3): DiscordSRV disables itself on the first tick without a working bot token, and becomes
                // ready only after its bot connected; look once it had the chance, and once more a minute later
                scheduler.runLater(() -> checkDiscordSrv(false), 40L);
                scheduler.runLater(() -> checkDiscordSrv(true), 20L * 60L);
            }
        }
        startupWarnings = Collections.unmodifiableList(warnings);
        // spec A3.5: Bedrock detection. Always installed: without Floodgate the UUID-prefix rule still recognises
        // Bedrock players forwarded by a Floodgate proxy; with Floodgate its API is used (loaded only then).
        final PluginManager plugins = pm;
        io.github.eylexlive.discord2fa.hook.FloodgateHook floodgate = new io.github.eylexlive.discord2fa.hook.FloodgateHook(
                () -> floodgateEnabled(plugins), getLogger());
        authService.setBedrockCheck(floodgate::isBedrock);
        // A6.2: Bedrock players (Geyser) get no clickable chat: the plain lines that say what to type
        io.github.eylexlive.discord2fa.compat.Clickable.setNoClickCheck(floodgate::isBedrock);
        if (floodgateEnabled(pm)) {
            used.add("Floodgate");
            getLogger().info("Floodgate found: Bedrock players follow bedrock-policy: " + settings.bedrockPolicy() + ".");
        }
        hooksInUse = Collections.unmodifiableList(used);
    }

    /** A5.1.1 (P8): {@code discordsrv-links} needs DiscordSRV 1.27 or newer; an unreadable version is accepted. */
    static boolean discordSrvVersionSupported(String version) {
        if (version == null) {
            return true;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\s*v?(\\d+)\\.(\\d+)").matcher(version);
        if (!m.find()) {
            return true;
        }
        try {
            int major = Integer.parseInt(m.group(1));
            int minor = Integer.parseInt(m.group(2));
            return major > 1 || (major == 1 && minor >= 27);
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** A DiscordSRV link source that cannot answer (not installed, too old): only players seen before are refused. */
    private static io.github.eylexlive.discord2fa.core.ExternalLinkSource unusableSource() {
        return new io.github.eylexlive.discord2fa.core.ExternalLinkSource() {
            @Override
            public String name() {
                return "DiscordSRV";
            }

            @Override
            public boolean isAvailable() {
                return false;
            }

            @Override
            public Lookup lookup(UUID playerId, Duration timeout) {
                return Lookup.failed();
            }
        };
    }

    /** A5.1.1 (P3): the loud warning while {@code discordsrv-links} is on and DiscordSRV is not usable. */
    private void checkDiscordSrv(boolean again) {
        DiscordSrvHook hook = discordSrvHook;
        if (hook == null) {
            return;
        }
        String state = hook.state();
        if (DiscordSrvHook.STATE_READY.equals(state)) {
            if (again && discordSrvWarned) {
                getLogger().info("DiscordSRV links: DiscordSRV is ready now.");
            }
            return;
        }
        if (again && !discordSrvWarned) {
            return; // the first check found it ready; the hook itself logs later problems
        }
        discordSrvWarned = true;
        if (again) {
            getLogger().warning("DiscordSRV links: DiscordSRV is still not usable (" + state + ").");
            return;
        }
        getLogger().warning("**********************************************************************");
        getLogger().warning("discordsrv-links is on, but DiscordSRV is not usable: " + state + ".");
        getLogger().warning("Players with their own Discord2FA link and players never seen with a DiscordSRV");
        getLogger().warning("link are not affected. Players seen with a DiscordSRV link before are refused");
        getLogger().warning("until DiscordSRV works again (on-storage-failure: "
                + settings.onStorageFailure() + "). Run /discord2fa setup to see the state.");
        getLogger().warning("**********************************************************************");
    }

    /** A5.1.1 (P9): DiscordSRV links on an offline-mode server that is not a proxy backend. */
    private void warnOfflineDiscordSrv() {
        if (!settings.discordSrvLinks() || getServer().getOnlineMode() || proxySetup.detected()) {
            return;
        }
        String text = "discordsrv-links is on and this server runs in offline mode: anyone can join under any name,"
                + " and DiscordSRV link codes (also the kick codes of its 'require linked account' option) can be"
                + " created by whoever joins under a name, BEFORE any password is typed. A stranger could link their"
                + " own Discord to that name and become its 2FA approver. On offline-mode servers prefer Discord2FA's"
                + " own linking (discordsrv-links: false).";
        getLogger().warning(text);
        List<String> w = new ArrayList<>(startupWarnings);
        w.add("discordsrv-links on an offline-mode server: DiscordSRV links can be made before the password");
        startupWarnings = Collections.unmodifiableList(w);
    }

    /** @return lines for {@code /discord2fa setup} (A5.1.1, A5.1.2): start-up warnings plus DiscordSRV's state now */
    private List<String> setupWarnings() {
        List<String> out = new ArrayList<>(startupWarnings);
        Settings s = settings;
        if (s != null && s.discordSrvLinks()) {
            DiscordSrvHook hook = discordSrvHook;
            String state = hook != null ? hook.state() : unusableDiscordSrv;
            if (state != null && !DiscordSrvHook.STATE_READY.equals(state)) {
                out.add("DiscordSRV links: " + state + "; players seen with a DiscordSRV link are refused");
            }
        }
        return out;
    }

    private static boolean floodgateEnabled(PluginManager pm) {
        for (String name : io.github.eylexlive.discord2fa.hook.FloodgateHook.pluginNames()) {
            if (pm.isPluginEnabled(name)) {
                return true;
            }
        }
        return false;
    }

    /** spec A3.2: the loud console block on every start while {@code proxy-acknowledged} is false. */
    private void reportProxySetup() {
        io.github.eylexlive.discord2fa.core.ProxySetup found = platform.detectProxy();
        proxySetup = found;
        boolean acknowledged = settings.proxyAcknowledged();
        for (String line : found.consoleLines(acknowledged)) {
            if (acknowledged && !found.directAccessRisk()) {
                getLogger().info(line);
            } else {
                getLogger().warning(line);
            }
        }
        if (!found.unreadable().isEmpty()) {
            getLogger().fine("Proxy detection could not read " + found.unreadable());
        }
    }

    // ------------------------------------------------------------------ commands, timers, metrics

    private void registerCommand(String name, TabExecutor executor) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            getLogger().severe("The command /" + name + " is missing from plugin.yml; it cannot be used.");
            return;
        }
        command.setExecutor(executor);
        command.setTabCompleter(executor);
    }

    private void housekeeping() {
        try {
            records.purgeOlderThan(RECORD_MAX_AGE, uuid -> getServer().getPlayer(uuid) != null);
            linkRequests.purgeExpired();
        } catch (RuntimeException e) {
            getLogger().log(Level.WARNING, "Discord2FA housekeeping failed", e);
        }
    }

    private void startMetrics() {
        if (!settings.metrics()) {
            return;
        }
        try {
            Metrics m = new Metrics(this, BSTATS_ID);
            m.addCustomChart(new SimplePie("storage_type", () -> {
                Settings s = settings;
                return s == null ? null : s.storage().type().name();
            }));
            m.addCustomChart(new SimplePie("verification_mode", () -> {
                Settings s = settings;
                return s == null ? null : s.verification().mode().name();
            }));
            m.addCustomChart(new SimplePie("hold_style", () -> {
                Settings s = settings;
                return s == null ? null : s.holdStyle().name();
            }));
            m.addCustomChart(new SimplePie("language", () -> {
                Settings s = settings;
                return s == null ? null : s.language();
            }));
            m.addCustomChart(new AdvancedPie("hooks", () -> {
                Map<String, Integer> out = new LinkedHashMap<>();
                List<String> used = hooksInUse;
                if (used.isEmpty()) {
                    out.put("none", 1);
                }
                for (String h : used) {
                    out.put(h, 1);
                }
                return out;
            }));
            metrics = m;
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.FINE, "bStats could not be started", e);
        }
    }

    private void startUpdateCheck() {
        if (!settings.checkForUpdates()) {
            return;
        }
        final UpdateCheck check = new UpdateCheck(getDescription().getVersion(), getLogger());
        scheduler.runAsync(check::check);
    }

    private void adoptOnlinePlayers() {
        for (final Player p : new ArrayList<>(getServer().getOnlinePlayers())) {
            final UUID uuid = p.getUniqueId();
            final String name = p.getName();
            InetSocketAddress address = p.getAddress();
            final String ip = address == null || address.getAddress() == null ? null
                    : address.getAddress().getHostAddress();
            final AuthService auth = authService;
            final LoginPluginHandle login = loginPlugin;
            scheduler.runAsync(() -> {
                final AuthService.PreLoginResult result = auth.preLogin(uuid, name, ip);
                scheduler.runSync(() -> {
                    if (!p.isOnline()) {
                        return;
                    }
                    if (!result.allowed()) {
                        p.kickPlayer(result.kickMessage());
                        return;
                    }
                    auth.onJoin(p);
                    if (login != null && login.isAuthenticated(p)) {
                        auth.onLoginPluginLogin(p);
                    }
                });
            });
        }
    }

    // ------------------------------------------------------------------ disable

    @Override
    public void onDisable() {
        shutdownComponents();
        instance = null;
    }

    /** Every step on its own: one failing step never skips the next. Safe after a partial enable. Idempotent. */
    private void shutdownComponents() {
        final Metrics m = metrics;
        metrics = null;
        step("bStats", () -> {
            if (m != null) {
                m.shutdown();
            }
        });
        final Scheduler.Task task = housekeeping;
        housekeeping = null;
        step("housekeeping", () -> {
            if (task != null) {
                task.cancel();
            }
        });
        final Scheduler.Task ticker = chatTicker;
        chatTicker = null;
        step("chat spacing", () -> {
            if (ticker != null) {
                ticker.cancel();
            }
            io.github.eylexlive.discord2fa.compat.ChatSpacing.reset();
            io.github.eylexlive.discord2fa.compat.CommandMentions.reset();
            io.github.eylexlive.discord2fa.compat.Clickable.setNoClickCheck(null);
        });
        final AuthService auth = authService;
        step("held players", () -> {
            if (auth != null) {
                auth.shutdown();
            }
        });
        final Seat s = seat;
        step("seats", () -> {
            if (s != null) {
                s.removeAllTagged(getServer());
            }
        });
        final LegacyImporter legacy = importer;
        importer = null;
        step("v3 import", () -> {
            if (legacy != null) {
                legacy.cancel(); // no more Mojang lookups for a disabled plugin, nothing written to a closed storage
            }
        });
        final Storage st = storage;
        // FIX threading-ondisable-budget: no separate flush step; close() itself waits (bounded) for the final write,
        // so the server thread no longer waits twice for the same write during a disable
        step("storage close", () -> {
            if (st != null) {
                st.close();
            }
        });
        final DiscordGateway g = gateway;
        step("Discord bot", () -> {
            if (g != null) {
                g.stop();
            }
        });
        final LoginPluginHandle login = loginPlugin;
        loginPlugin = null;
        step("AuthMe hook", () -> {
            if (login != null) {
                login.close();
            }
        });
        final DiscordSrvHook srv = discordSrvHook;
        discordSrvHook = null;
        step("DiscordSRV hook", () -> {
            if (srv != null) {
                srv.close();
            }
        });
        step("log mask", io.github.eylexlive.discord2fa.util.CommandLogMask::uninstall);
        step("listeners", () -> HandlerList.unregisterAll(this));
        step("tasks", () -> getServer().getScheduler().cancelTasks(this));
        final Platform p = platform;
        step("platform", () -> {
            if (p != null) {
                p.close();
            }
        });
        hooksInUse = Collections.emptyList();
    }

    private void step(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.WARNING, "Discord2FA shutdown step '" + what + "' failed", e);
        }
    }

    // ------------------------------------------------------------------ lockdown after a failed enable

    private void enterLockdown() {
        Settings s = settings;
        if (s != null && s.onStorageFailure() == Settings.FailurePolicy.ALLOW) {
            getLogger().severe("on-storage-failure is ALLOW, so players are let in WITHOUT Discord verification until"
                    + " Discord2FA starts correctly.");
            return;
        }
        Messages m = messages;
        String text = m != null ? m.get(MessageKeys.LOGIN_STORAGE_UNAVAILABLE)
                : "Discord2FA could not start. Please try again later.";
        try {
            getServer().getPluginManager().registerEvents(new Lockdown(text), this);
            getLogger().severe("Every new login is refused (on-storage-failure: DENY) until Discord2FA starts"
                    + " correctly. Players already online are not protected.");
        } catch (RuntimeException | LinkageError e) {
            getLogger().log(Level.SEVERE, "The login lockdown could not be installed either", e);
        }
    }

    /** Refuses every login while Discord2FA failed to start (fail closed). */
    static final class Lockdown implements Listener {
        private final String message;

        Lockdown(String message) {
            this.message = message;
        }

        @EventHandler(priority = EventPriority.HIGHEST)
        public void onPreLogin(AsyncPlayerPreLoginEvent event) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, message);
        }
    }

    // ------------------------------------------------------------------ accessors

    /**
     * Kept for v3 API compatibility.
     *
     * @return the enabled plugin instance, or null while disabled
     */
    public static Discord2FA getInstance() {
        return instance;
    }

    /** @return the compatibility layer (created first in {@code onEnable}) */
    public Platform platform() {
        return platform;
    }

    /** @return current settings snapshot (use as {@code this::settings} supplier) */
    public Settings settings() {
        return settings;
    }

    /** @return current messages snapshot (use as {@code this::messages} supplier) */
    public Messages messages() {
        return messages;
    }

    /** @return the scheduler */
    public Scheduler scheduler() {
        return scheduler;
    }

    /** @return the storage */
    public Storage storage() {
        return storage;
    }

    /** @return the Discord gateway */
    public DiscordGateway gateway() {
        return gateway;
    }

    /** @return the verification flow (public API for other plugins: {@code isHeld(UUID)}) */
    public AuthService authService() {
        return authService;
    }

    /** @return names of the hooks in use ({@code AuthMe}, {@code DiscordSRV}), for diagnostics */
    public List<String> hooksInUse() {
        return hooksInUse;
    }
}
