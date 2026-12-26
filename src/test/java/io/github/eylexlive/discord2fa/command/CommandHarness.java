package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import io.github.eylexlive.discord2fa.testing.InMemoryStorage;
import io.github.eylexlive.discord2fa.testing.ManualScheduler;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Shared wiring for the command tests: mocked server, players and AuthService; real cache, link codes, storage. */
final class CommandHarness {

    final Server server = mock(Server.class);
    final AuthService auth = mock(AuthService.class);
    final InMemoryStorage storage = new InMemoryStorage();
    final FakeGateway gateway = new FakeGateway();
    final MutableClock clock = new MutableClock();
    final LinkRequests links = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
    final RecordCache records = new RecordCache(clock);
    final ManualScheduler scheduler = ManualScheduler.deferred();
    /** Defaults with self-service on (the v3 default is off; most tests exercise enable/disable). */
    final AtomicReference<Settings> settings = new AtomicReference<>(selfServiceOn());
    final AtomicReference<Messages> messages = new AtomicReference<>(messages("en"));
    final AtomicInteger reloads = new AtomicInteger();
    volatile boolean reloadResult = true;
    volatile Runnable onReload = () -> { };
    final MainCommand main;
    final AuthCommand authCommand;
    private final Map<CommandSender, List<String>> inbox = new IdentityHashMap<>();
    private final List<Player> online = new ArrayList<>();

    CommandHarness() {
        storage.init().join();
        main = new MainCommand(server, settings::get, messages::get, auth, storage, gateway, links, records,
                scheduler, () -> {
                    reloads.incrementAndGet();
                    onReload.run();
                    return reloadResult;
                });
        authCommand = new AuthCommand(auth, messages::get);
        main.setClock(clock); // follow-up 22 Nov: the confirm window
        when(server.getOnlinePlayers()).thenAnswer(inv -> (Collection<? extends Player>) new ArrayList<>(online));
        // hardening (spec A3.3): the test DM goes through the fake gateway, like the real AuthService does
        when(auth.testDirectMessage(anyString(), anyString())).thenAnswer(
                inv -> gateway.sendDirectMessage(inv.getArgument(0), inv.getArgument(1)));
        // A7: the admin link sends its notice DM through the fake gateway and links through the (mocked) link()
        when(auth.adminLink(any(UUID.class), any(), anyString(), any(), any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            String name = inv.getArgument(1);
            String discord = inv.getArgument(2);
            return gateway.sendLinkNotice(discord, "notice for " + name, null, null).thenCompose(r -> r.isSuccess()
                    ? auth.link(id, name, discord).thenApply(rec -> new AuthService.AdminLinkResult(null,
                            new AuthService.LinkOutcome(rec, null, null, java.util.Collections.<String>emptyList())))
                    : java.util.concurrent.CompletableFuture.completedFuture(new AuthService.AdminLinkResult(r, null)));
        });
        // A7: removeFromVerifyList goes through adminUnlink; the mock answers from unlink() and the stored record
        when(auth.adminUnlink(any(UUID.class), any(), any(), any())).thenAnswer(inv -> {
            UUID id = inv.getArgument(0);
            String before = storage.peek(id).map(io.github.eylexlive.discord2fa.storage.PlayerRecord::discordId)
                    .orElse(null);
            java.util.concurrent.CompletableFuture<Boolean> f = auth.unlink(id);
            return f == null ? null : f.thenApply(was -> new Object[] {Boolean.TRUE.equals(was)
                    ? AuthService.UnlinkResult.REMOVED : AuthService.UnlinkResult.NOT_LINKED, before});
        });
    }

    static Settings selfServiceOn() {
        Settings d = Settings.defaults();
        return new Settings(d.language(), d.serverName(), d.bot(), d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), new Settings.Linking(true, d.linking().codeExpiryMinutes()),
                d.authMeHook(), d.discordSrvLinks(), d.notifications(), d.storage(), d.allowedCommands(), d.holdStyle(),
                d.checkForUpdates(), d.metrics(), d.fallbackChannelId(), d.bedrockPolicy(), d.proxyAcknowledged(),
                d.codeType(), d.generateNewCodeAlways(), d.whitelists());
    }

    /** The bundled texts (config.yml, spec A4); {@code lang} is ignored since A4 (there is one language). */
    static Messages messages(String lang) {
        return bundled();
    }

    private static Messages bundled() {
        try (InputStream in = CommandHarness.class.getClassLoader().getResourceAsStream("config.yml")) {
            YamlConfiguration y = YamlFiles.load(in);
            Map<String, String> map = new LinkedHashMap<>();
            for (String k : y.getKeys(true)) {
                if (y.isString(k)) {
                    map.put(k, y.getString(k));
                }
            }
            return new Messages("en", map);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** An online player; {@code admin} grants {@code discord2fa.admin}. */
    Player player(String name, boolean admin) {
        Player p = mock(Player.class);
        UUID id = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        when(p.getUniqueId()).thenReturn(id);
        when(p.getName()).thenReturn(name);
        when(p.isOnline()).thenReturn(true);
        when(p.hasPermission(MainCommand.PERMISSION_ADMIN)).thenReturn(admin);
        when(p.canSee(any(Player.class))).thenReturn(true);
        List<String> box = new ArrayList<>();
        inbox.put(p, box);
        doAnswer(inv -> box.add(inv.getArgument(0))).when(p).sendMessage(anyString());
        when(server.getPlayerExact(name)).thenReturn(p);
        when(server.getPlayer(id)).thenReturn(p);
        online.add(p);
        return p;
    }

    ConsoleCommandSender console() {
        ConsoleCommandSender c = mock(ConsoleCommandSender.class);
        when(c.hasPermission(anyString())).thenReturn(true);
        List<String> box = new ArrayList<>();
        inbox.put(c, box);
        doAnswer(inv -> box.add(inv.getArgument(0))).when(c).sendMessage(anyString());
        return c;
    }

    /** Runs {@code /discord2fa args...}, then all queued thread hops; returns and clears what the sender got. */
    List<String> run(CommandSender sender, String... args) {
        main.onCommand(sender, null, "discord2fa", args);
        scheduler.runPending();
        return drain(sender);
    }

    List<String> drain(CommandSender sender) {
        List<String> box = inbox.get(sender);
        List<String> out = new ArrayList<>(box);
        box.clear();
        return out;
    }

    /** @return the rendered lines of a message in the current language */
    List<String> text(String key, String... placeholders) {
        return messages.get().lines(key, placeholders);
    }

    List<String> tab(CommandSender sender, String... args) {
        return main.onTabComplete(sender, null, "discord2fa", args);
    }
}
