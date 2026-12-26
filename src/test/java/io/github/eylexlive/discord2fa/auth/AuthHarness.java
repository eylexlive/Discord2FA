package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.core.SessionRegistry;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import io.github.eylexlive.discord2fa.testing.InMemoryStorage;
import io.github.eylexlive.discord2fa.testing.ManualScheduler;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Wires a real {@link AuthService} to the shared fixtures plus Mockito players. */
final class AuthHarness {

    static final String SALT = "00112233445566778899aabbccddeeff";
    static final String IP = "203.0.113.7";
    static final String DISCORD_ID = "123456789012345678";
    static final String OTHER_DISCORD_ID = "223456789012345678";
    static final String ADMIN_ID = "323456789012345678";

    final MutableClock clock = new MutableClock();
    final ManualScheduler scheduler = ManualScheduler.deferred();
    final InMemoryStorage storage = new InMemoryStorage();
    final FakeGateway gateway = new FakeGateway();
    final SessionRegistry sessions = new SessionRegistry();
    final CodeGenerator codes = new CodeGenerator();
    final LinkRequests linkRequests = new LinkRequests(codes, clock, Duration.ofMinutes(5));
    final RecordCache records = new RecordCache(clock);
    final FakePlatform platform = new FakePlatform();
    final Server server = mock(Server.class);
    final PluginManager pluginManager = mock(PluginManager.class);
    final ConsoleCommandSender console = mock(ConsoleCommandSender.class);
    final List<Event> events = new CopyOnWriteArrayList<>();
    final List<String> consoleCommands = new CopyOnWriteArrayList<>();
    final List<String> order = new CopyOnWriteArrayList<>();
    final List<LogRecord> logs = new CopyOnWriteArrayList<>();
    final Logger logger = Logger.getAnonymousLogger();
    final Spec spec = new Spec();
    volatile Settings settings;
    /** Not final: a test may swap in other texts (the AuthService reads it through a supplier). */
    volatile Messages messages;
    final Seat seat;
    final AuthService auth;

    /** Mutable view of the settings used by tests. */
    static final class Spec {
        Settings.Mode mode = Settings.Mode.BUTTON;
        int timeoutSeconds = 60;
        int maxAttempts = 5;
        int windowMinutes = 30;
        List<String> onFailCommands = Java8.listOf();
        boolean trustedIp = true;
        int trustedHours = 24;
        Settings.FailurePolicy onBotUnavailable = Settings.FailurePolicy.DENY;
        Settings.FailurePolicy onStorageFailure = Settings.FailurePolicy.DENY;
        boolean selfService = true;
        int linkMinutes = 5;
        boolean discordSrvLinks = false;
        List<String> adminIds = Java8.listOf();
        int loadTimeoutSeconds = 5;
        Settings.HoldStyle holdStyle = Settings.HoldStyle.SIT;
        // hardening phase (spec A3)
        List<String> onDenyCommands = Java8.listOf();
        String fallbackChannel = "";
        Settings.BedrockPolicy bedrockPolicy = Settings.BedrockPolicy.STAFF_ONLY;
        // spec A4: the v3 command whitelist (canceled-events.command-use.whitelisted-commands); the tests whitelist
        // login commands too, as an owner would, to exercise the namespace and /discord2fa rules
        List<String> allowedCommands = Java8.listOf("auth", "dcauth", "discord2fa", "dc2fa", "d2fa", "login",
                "register", "l", "reg");
        Settings.CodeType codeType = Settings.CodeType.NUMERIC;
        boolean generateNewCodeAlways = true;
        Settings.Whitelists whitelists = Settings.Whitelists.NONE;
        // A6: chat spacing, reminder style / interval, titles, sounds (bundled defaults)
        Settings.Presentation presentation = Settings.Presentation.DEFAULTS;
    }

    /** A6: the A5 / Discord2FA 3 reminder schedule (V3 style, every 10 s) for the tests written before A6. */
    void v3Reminders() {
        spec.presentation = new Settings.Presentation(false, Settings.ReminderStyle.V3, 10, true, true);
        apply();
    }

    AuthHarness() {
        try {
            storage.init().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        Map<String, String> map = new LinkedHashMap<>();
        for (String key : MessageKeys.ALL) {
            map.put(key, "[" + key + "] s=%seconds% a=%attempts% c=%count% p=%player% code=%code% ip=%ip%"
                    + " d=%discord_name% m=%method% t=%time% st=%ip_status% r=%reason% end");
        }
        map.put(MessageKeys.PREFIX, "");
        messages = new Messages("en", map);
        apply();
        when(server.getPluginManager()).thenReturn(pluginManager);
        when(server.getConsoleSender()).thenReturn(console);
        doAnswer(i -> {
            Event e = i.getArgument(0);
            events.add(e);
            order.add("event:" + e.getEventName());
            return null;
        }).when(pluginManager).callEvent(any(Event.class));
        when(server.dispatchCommand(any(), anyString())).thenAnswer(i -> {
            consoleCommands.add(i.getArgument(1));
            order.add("command:" + i.getArgument(1));
            return true;
        });
        seat = new Seat(platform, () -> settings, logger);
        auth = new AuthService(server, () -> settings, () -> messages, storage, gateway, scheduler, sessions, seat,
                platform, linkRequests, records, codes, clock, logger);
        gateway.setListener(auth);
    }

    /** Rebuilds the settings snapshot from {@link #spec}. */
    void apply() {
        Settings d = Settings.defaults();
        settings = new Settings(d.language(), "Test Server", d.bot(),
                new Settings.Verification(spec.mode, spec.timeoutSeconds, spec.maxAttempts, spec.windowMinutes,
                        spec.onFailCommands, spec.onDenyCommands),
                6, new Settings.TrustedIp(spec.trustedIp, spec.trustedHours), spec.onBotUnavailable,
                spec.onStorageFailure, new Settings.Linking(spec.selfService, spec.linkMinutes), d.authMeHook(),
                spec.discordSrvLinks,
                new Settings.Notifications(spec.adminIds, "", true, true, true, true),
                new Settings.StorageSettings(Settings.StorageType.YAML, spec.loadTimeoutSeconds, d.storage().mysql()),
                spec.allowedCommands, spec.holdStyle, false, false, spec.fallbackChannel, spec.bedrockPolicy, false,
                spec.codeType, spec.generateNewCodeAlways, spec.whitelists).withPresentation(spec.presentation);
    }

    /** A Mockito player with state. */
    final class TestPlayer {
        final UUID id;
        final String name;
        final Player player = mock(Player.class);
        final AtomicBoolean online = new AtomicBoolean(true);
        final Set<String> permissions = new HashSet<>();
        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<String> kicks = new CopyOnWriteArrayList<>();
        final AtomicReference<Entity> foreignVehicle = new AtomicReference<>();
        volatile String ip = IP;

        TestPlayer(UUID id, String name) {
            this.id = id;
            this.name = name;
            when(player.getUniqueId()).thenReturn(id);
            when(player.getName()).thenReturn(name);
            when(player.isOnline()).thenAnswer(i -> online.get());
            when(player.hasPermission(anyString())).thenAnswer(i -> permissions.contains(i.<String>getArgument(0)));
            when(player.getAddress()).thenAnswer(i -> address(ip));
            when(player.getVehicle()).thenAnswer(i -> {
                Entity seatStand = platform.vehicleOf(player);
                return seatStand != null ? seatStand : foreignVehicle.get();
            });
            when(player.isInsideVehicle()).thenAnswer(i -> platform.vehicleOf(player) != null
                    || foreignVehicle.get() != null);
            when(player.leaveVehicle()).thenAnswer(i -> {
                order.add("leaveVehicle");
                Entity v = platform.vehicleOf(player);
                if (v != null) {
                    platform.dropPassenger(v);
                }
                return foreignVehicle.getAndSet(null) != null || v != null;
            });
            doAnswer(i -> {
                messages.add(i.getArgument(0));
                return null;
            }).when(player).sendMessage(anyString());
            doAnswer(i -> {
                kicks.add(i.getArgument(0));
                order.add("kick");
                if (online.getAndSet(false)) {
                    auth.onQuit(player); // CraftBukkit fires PlayerQuitEvent synchronously inside kickPlayer
                }
                return null;
            }).when(player).kickPlayer(anyString());
        }

        /** Pre-login then join, like the server does; runs pending continuations. */
        AuthService.PreLoginResult join() {
            AuthService.PreLoginResult r = preLogin();
            if (r.allowed()) {
                auth.onJoin(player);
            }
            scheduler.runPending();
            afterJoinBroadcast();
            return r;
        }

        /**
         * A6 follow-up: the server broadcasts the join line after the join handlers; the start text of a hold begun
         * in the join event comes one tick later. Runs that tick (and what it hops to).
         */
        void afterJoinBroadcast() {
            scheduler.tick(1);
            scheduler.runPending();
        }

        AuthService.PreLoginResult preLogin() {
            return auth.preLogin(id, name, ip);
        }

        void quit() {
            online.set(false);
            auth.onQuit(player);
            scheduler.runPending();
        }

        boolean got(String key) {
            return messages.stream().anyMatch(m -> m.startsWith("[" + key + "]"));
        }

        long count(String key) {
            return messages.stream().filter(m -> m.startsWith("[" + key + "]")).count();
        }

        boolean kickedWith(String key) {
            return kicks.stream().anyMatch(m -> m.startsWith("[" + key + "]"));
        }

        void auth(String code) {
            auth.submitCode(player, code);
            scheduler.runPending();
        }
    }

    TestPlayer player(String name) {
        return new TestPlayer(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes()), name);
    }

    TestPlayer samePlayerAgain(TestPlayer old) {
        return new TestPlayer(old.id, old.name);
    }

    /** Stores a linked record for the player. */
    PlayerRecord link(TestPlayer p) {
        PlayerRecord r = PlayerRecord.linked(p.id, p.name, DISCORD_ID);
        storage.save(r);
        return r;
    }

    void store(PlayerRecord r) {
        storage.save(r);
    }

    String ipHash(String ip) {
        return Hashing.hashIp(SALT, ip);
    }

    /** Advances clock and ticks second by second. */
    void seconds(int n) {
        for (int i = 0; i < n; i++) {
            clock.advance(Duration.ofSeconds(1));
            scheduler.tick(20);
            scheduler.runPending();
        }
    }

    List<FakeGateway.Call> calls(FakeGateway.Kind kind) {
        return gateway.calls(kind);
    }

    String sessionIdOf(TestPlayer p) {
        return sessions.byPlayer(p.id).map(s -> s.id()).orElse(null);
    }

    <T extends Event> List<T> events(Class<T> type) {
        return events.stream().filter(type::isInstance).map(type::cast).collect(Collectors.toList());
    }

    boolean logged(Level level, String fragment) {
        return logs.stream().anyMatch(r -> r.getLevel().equals(level) && r.getMessage() != null
                && r.getMessage().contains(fragment));
    }

    static String codeIn(String text) {
        int i = text.indexOf("code=");
        int end = text.indexOf(' ', i);
        return text.substring(i + 5, end);
    }

    static InetSocketAddress address(String ip) {
        if (ip == null) {
            return null;
        }
        try {
            String[] parts = ip.split("\\.");
            byte[] b = new byte[4];
            for (int i = 0; i < 4; i++) {
                b[i] = (byte) Integer.parseInt(parts[i]);
            }
            return new InetSocketAddress(InetAddress.getByAddress(b), 25565);
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<String> list(String... s) {
        return new ArrayList<>(java.util.Arrays.asList(s));
    }
}
