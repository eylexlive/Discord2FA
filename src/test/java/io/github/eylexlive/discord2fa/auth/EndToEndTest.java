package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.command.MainCommand;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.core.SessionRegistry;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;
import io.github.eylexlive.discord2fa.event.AuthFailEvent;
import io.github.eylexlive.discord2fa.storage.LegacyImporter;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.storage.YamlStorage;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import io.github.eylexlive.discord2fa.testing.ManualScheduler;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.bukkit.Server;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * End-to-end flow (package I, task step 5) without a server: the real {@link AuthService}, the real
 * {@link YamlStorage} on a temporary data folder, the real {@link LegacyImporter} behind the startup barrier, the
 * real {@link MainCommand}, the shared {@link FakeGateway} and a deferred
 * {@link ManualScheduler} (production order: storage continuations hop to the "server thread" queue). What these
 * scenarios add over the unit tests is the disk: after each scenario a second {@code YamlStorage} is opened on the
 * same {@code data.yml} and the persisted link, attempts, trusted IP and backup hashes are checked there.
 */
class EndToEndTest {

    static final String DISCORD_ID = "123456789012345678";
    static final String LOG_CHANNEL = "423456789012345678";
    static final String IP = "203.0.113.7";
    static final String OTHER_IP = "198.51.100.20";

    @TempDir
    Path folder;

    final MutableClock clock = new MutableClock();
    final ManualScheduler scheduler = ManualScheduler.deferred();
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
    final Map<UUID, Session> online = new ConcurrentHashMap<>();
    final Logger logger = Logger.getAnonymousLogger();
    final Messages messages = taggedMessages();

    volatile Settings settings;
    Settings.Mode mode = Settings.Mode.BUTTON;
    int maxAttempts = 5;
    List<String> onFailCommands = Java8.listOf();

    YamlStorage storage;
    AuthService auth;
    MainCommand mainCommand;

    @BeforeEach
    void setUp() {
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);
        apply();
        when(server.getPluginManager()).thenReturn(pluginManager);
        when(server.getConsoleSender()).thenReturn(console);
        doAnswer(i -> {
            events.add(i.getArgument(0));
            return null;
        }).when(pluginManager).callEvent(any(Event.class));
        when(server.dispatchCommand(any(), anyString())).thenAnswer(i -> {
            consoleCommands.add(i.getArgument(1));
            return true;
        });
        when(server.getPlayer(any(UUID.class))).thenAnswer(i -> {
            Session s = online.get(i.<UUID>getArgument(0));
            return s == null ? null : s.player;
        });
        when(server.getPlayerExact(anyString())).thenAnswer(i -> online.values().stream()
                .filter(s -> s.name.equals(i.getArgument(0))).map(s -> s.player).findFirst().orElse(null));
    }

    @AfterEach
    void tearDown() {
        if (storage != null) {
            storage.close();
        }
    }

    /** Boots the plugin's core the way {@code Discord2FA.enable} wires it (barrier = init + v3 import). */
    void boot(java.util.function.Function<String, UUID> nameToUuid) {
        File dataFolder = folder.toFile();
        storage = new YamlStorage(new File(dataFolder, YamlStorage.FILE_NAME), logger);
        LegacyImporter importer = new LegacyImporter(storage, dataFolder, null, nameToUuid, logger);
        Seat seat = new Seat(platform, () -> settings, logger);
        auth = new AuthService(server, () -> settings, () -> messages, storage, gateway, scheduler, sessions, seat,
                platform, linkRequests, records, codes, clock, logger);
        auth.setStartupBarrier(storage.init().thenCompose(v -> importer.runIfNeeded()));
        gateway.setListener(auth);
        mainCommand = new MainCommand(server, () -> settings, () -> messages, auth, storage, gateway, linkRequests,
                records, scheduler, () -> true);
    }

    void boot() {
        boot(name -> UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)));
    }

    // ------------------------------------------------------------------ the scenarios of task step 5

    @Test
    void selfLinkThenApproveDenyCodeExhaustionTimeoutAndBotDownWithBackupCode() throws Exception {
        boot();
        Session steve = new Session("Steve", IP);

        // 1. link by self-service code: /discord2fa link in game, /link code:<code> in Discord
        assertTrue(steve.join().allowed());
        assertFalse(sessions.isHeld(steve.id), "unlinked players are never held");
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"link"});
        settle();
        String linkCode = valueIn(steve.last(MessageKeys.LINK_CODE), "code");
        String reply = gateway.listener().onLinkCommand(linkCode.toLowerCase(java.util.Locale.ROOT), DISCORD_ID,
                "steve_discord").get(5, TimeUnit.SECONDS);
        settle();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), reply);
        assertTrue(steve.got(MessageKeys.LINK_SUCCESS));
        assertEquals(DISCORD_ID, onDisk(steve.id).discordId(), "link written to data.yml");
        steve.quit();

        // 2. login -> held -> approve -> released (trusted IP stored)
        steve.join();
        assertTrue(sessions.isHeldAs(steve.id, io.github.eylexlive.discord2fa.core.AuthSession.Kind.CHALLENGE));
        FakeGateway.Call dm = gateway.calls(FakeGateway.Kind.APPROVAL).get(0);
        assertEquals(DISCORD_ID, dm.target());
        ButtonResponse wrongUser = gateway.click(ButtonIds.Action.APPROVE, dm.sessionId(), "223456789012345678");
        assertFalse(wrongUser.accepted(), "only the linked Discord user may approve");
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, dm.sessionId(), DISCORD_ID).accepted());
        settle();
        assertFalse(sessions.isHeld(steve.id), "released");
        assertEquals(AuthCompleteEvent.Method.BUTTON, last(AuthCompleteEvent.class).getMethod());
        PlayerRecord disk = onDisk(steve.id);
        assertTrue(disk.isIpTrusted(Hashing.hashIp(storage.serverSalt(), IP), clock.millis()), "trusted IP on disk");
        steve.quit();

        // same IP again: trusted, no challenge
        steve.join();
        assertFalse(sessions.isHeld(steve.id));
        assertTrue(steve.got(MessageKeys.LOGIN_TRUSTED_IP));
        steve.quit();

        // 3. login from another IP -> deny -> kicked, AuthFailEvent, trusted IP invalidated on disk
        steve.ip = OTHER_IP;
        steve.join();
        String denySession = sessionOf(steve);
        assertTrue(gateway.click(ButtonIds.Action.DENY, denySession, DISCORD_ID).accepted());
        settle();
        assertTrue(steve.kickedWith(MessageKeys.CHALLENGE_DENIED_KICK));
        assertEquals(AuthFailEvent.Reason.DENIED, last(AuthFailEvent.class).getReason());
        assertNull(onDisk(steve.id).ipHash(), "deny invalidates the trusted IP");

        // FIX security-concurrent-hold-lockout: the denied public address is refused for this name for a while
        assertFalse(steve.preLoginAllowed(), "the denied address is refused for the cooldown");

        // 4. login from the own IP (no longer trusted after the Deny) -> code (CODE mode) -> released
        steve.ip = IP;
        mode = Settings.Mode.CODE;
        apply();
        steve.join();
        String code = valueIn(gateway.calls(FakeGateway.Kind.CODE).get(0).text(), "code");
        steve.auth(code);
        assertFalse(sessions.isHeld(steve.id));
        assertEquals(AuthCompleteEvent.Method.CODE, last(AuthCompleteEvent.class).getMethod());
        assertEquals(1, gateway.calls(FakeGateway.Kind.RESOLVE).stream()
                .filter(c -> c.text().startsWith("[" + MessageKeys.DISCORD_VERIFIED_IN_GAME + "]")).count());
        steve.quit();

        // 5. wrong codes to exhaustion: on-fail-commands, AuthFailEvent, kick; attempts persisted across a rejoin
        maxAttempts = 3;
        onFailCommands = Java8.listOf("tempban %player% 10m");
        apply();
        steve.ip = "192.0.2.1";
        steve.join();
        for (int i = 0; i < 3; i++) {
            steve.auth("000000");
        }
        assertTrue(steve.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertEquals(Java8.listOf("tempban Steve 10m"), consoleCommands);
        assertEquals(AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED, last(AuthFailEvent.class).getReason());
        assertEquals(3, onDisk(steve.id).attemptsInWindow(clock.millis(), Duration.ofMinutes(30).toMillis()),
                "attempts persisted in data.yml");
        // rejoin inside the window (FIX security-attempt-exhaustion-lockout, contract change): no fresh attempts and
        // no session code, only Discord approval or one backup-code guess; a wrong guess kicks without running the
        // on-fail-commands a second time
        int kicks = steve.kicks.size();
        steve.join();
        assertTrue(sessions.isHeld(steve.id), "held, code entry locked");
        assertNull(sessions.byPlayer(steve.id).get().code());
        steve.auth("000000");
        assertEquals(kicks + 1, steve.kicks.size(), "kicked after the one guess");
        assertTrue(steve.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertEquals(Java8.listOf("tempban Steve 10m"), consoleCommands, "punished once per window");
        clock.advance(Duration.ofMinutes(31)); // window over
        consoleCommands.clear();

        // 6. timeout
        maxAttempts = 5;
        apply();
        steve.join();
        assertTrue(sessions.isHeld(steve.id));
        String timedOut = sessionOf(steve);
        seconds(61);
        assertTrue(steve.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertTrue(gateway.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(timedOut)
                && c.text().startsWith("[" + MessageKeys.DISCORD_EXPIRED + "]")));

        // 7. bot unavailable + on-bot-unavailable DENY: held, no DM, only a backup code passes
        mode = Settings.Mode.BUTTON;
        apply();
        steve.ip = "192.0.2.50"; // a new address (step 4 trusted IP again), so this is challenged
        steve.join();
        String timeoutRecovery = sessionOf(steve);
        gateway.click(ButtonIds.Action.APPROVE, timeoutRecovery, DISCORD_ID);
        settle();
        assertFalse(sessions.isHeld(steve.id));
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup"});
        settle();
        List<String> backupCodes = steve.all(MessageKeys.BACKUP_LINE).stream().map(m -> valueIn(m, "code"))
                .collect(Collectors.toList());
        assertEquals(CodeGenerator.BACKUP_CODE_COUNT, backupCodes.size());
        assertEquals(5, onDisk(steve.id).backupHashes().size(), "only hashes on disk");
        assertFalse(Files.readAllLines(folder.resolve(YamlStorage.FILE_NAME)).stream()
                .anyMatch(l -> l.contains(backupCodes.get(0))), "no clear-text backup code in data.yml");
        steve.quit();

        gateway.setReady(false);
        steve.ip = "192.0.2.99";
        int dmsBefore = gateway.calls().size();
        steve.join();
        assertTrue(sessions.isHeld(steve.id));
        assertTrue(steve.got(MessageKeys.CHALLENGE_BOT_UNAVAILABLE));
        assertEquals(dmsBefore, gateway.calls().size(), "no DM attempted while the bot is offline");
        steve.auth(backupCodes.get(0).toLowerCase(java.util.Locale.ROOT));
        assertFalse(sessions.isHeld(steve.id), "backup code passes");
        assertEquals(AuthCompleteEvent.Method.BACKUP_CODE, last(AuthCompleteEvent.class).getMethod());
        assertEquals(4, onDisk(steve.id).backupHashes().size(), "backup hash consumed on disk");
        steve.quit();

        // the consumed code does not work twice
        steve.ip = "192.0.2.100";
        steve.join();
        steve.auth(backupCodes.get(0));
        assertTrue(sessions.isHeld(steve.id));
        assertTrue(steve.got(MessageKeys.CHALLENGE_WRONG_CODE));
        steve.quit();
    }

    @Test
    void v3ImportThenFirstLoginIsChallengedAndToldToCreateBackupCodes() throws Exception {
        UUID alexId = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        String v3 = "verify:\n"
                + "  Alex:\n"
                + "    discord: '" + DISCORD_ID + "'\n"
                + "    ip: 203.0.113.7\n"
                + "    backup-codes:\n"
                + "    - PLAINCODE1\n";
        Files.write(folder.resolve(LegacyImporter.V3_FILE), v3.getBytes(StandardCharsets.UTF_8));
        boot(name -> name.equals("Alex") ? alexId : null);

        Session alex = new Session("Alex", alexId, IP);
        assertTrue(alex.join().allowed(), "the pre-login waits for the barrier (init + import)");
        assertTrue(sessions.isHeld(alex.id), "the imported link challenges the first login");
        assertFalse(Files.exists(folder.resolve(LegacyImporter.V3_FILE)), "database.yml renamed");
        assertTrue(Files.exists(folder.resolve(LegacyImporter.V3_FILE_IMPORTED)));
        String text = new String(Files.readAllBytes(folder.resolve(YamlStorage.FILE_NAME)), StandardCharsets.UTF_8);
        assertFalse(text.contains("PLAINCODE1"), "v3 plain backup codes are never imported");
        assertFalse(text.contains("203.0.113.7"), "v3 clear-text IPs are never imported");

        assertTrue(gateway.click(ButtonIds.Action.APPROVE, sessionOf(alex), DISCORD_ID).accepted());
        settle();
        assertFalse(sessions.isHeld(alex.id));
        assertTrue(alex.got(MessageKeys.BACKUP_NO_CODES_NOTICE), "imported players are told to create backup codes");
        assertEquals(DISCORD_ID, onDisk(alexId).discordId());
    }

    /**
     * FIX security-backup-codes-mint-after-trust: a connection let in by a trusted IP (possibly a stranger on a shared
     * address) must not mint backup codes silently. Without a fresh approval in this connection, {@code backup} asks
     * the linked Discord account first; nothing changes until it is approved. Deny keeps the codes and drops the
     * trusted IP.
     */
    @Test
    void aTrustedIpEntryNeedsADiscordConfirmationForNewBackupCodes() throws Exception {
        boot();
        Session steve = new Session("Steve", IP);
        steve.join();
        storage.save(PlayerRecord.linked(steve.id, steve.name, DISCORD_ID)).get(5, TimeUnit.SECONDS);
        steve.quit();
        steve.join();
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, sessionOf(steve), DISCORD_ID).accepted());
        settle();
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup"});
        settle();
        assertEquals(5, steve.all(MessageKeys.BACKUP_LINE).size(), "a fresh approval may create codes at once");
        List<String> before = onDisk(steve.id).backupHashes();
        steve.quit();

        steve.join(); // same IP: trusted, not challenged
        assertTrue(steve.got(MessageKeys.LOGIN_TRUSTED_IP));
        int approvals = gateway.calls(FakeGateway.Kind.APPROVAL).size();
        // A5.2.2: five unused codes are never replaced without "confirm" (this step was added; the rest is unchanged)
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup"});
        settle();
        assertTrue(steve.got(MessageKeys.BACKUP_CONFIRM_REPLACE));
        assertEquals(approvals, gateway.calls(FakeGateway.Kind.APPROVAL).size(), "nothing asked on Discord yet");
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup", "confirm"});
        settle();
        assertEquals(5, steve.all(MessageKeys.BACKUP_LINE).size(), "no codes shown after a trusted-IP entry");
        assertEquals(before, onDisk(steve.id).backupHashes(), "stored codes unchanged");
        assertTrue(steve.got(MessageKeys.BACKUP_CONFIRM_SENT));
        assertEquals(approvals + 1, gateway.calls(FakeGateway.Kind.APPROVAL).size(), "a confirmation DM");
        FakeGateway.Call confirm = gateway.calls(FakeGateway.Kind.APPROVAL).get(approvals);
        assertEquals(DISCORD_ID, confirm.target());
        assertTrue(confirm.text().startsWith("[" + MessageKeys.DISCORD_BACKUP_REQUEST + "]"));
        assertFalse(sessions.isHeld(steve.id), "the player is not held while the confirmation is pending");

        // "not me": codes stay, the trusted IP goes
        ButtonResponse denied = gateway.click(ButtonIds.Action.DENY, confirm.sessionId(), DISCORD_ID);
        assertTrue(denied.accepted());
        assertTrue(denied.messageText().startsWith("[" + MessageKeys.DISCORD_BACKUP_DENIED + "]"));
        settle();
        assertTrue(steve.got(MessageKeys.BACKUP_CONFIRM_DENIED));
        assertEquals(before, onDisk(steve.id).backupHashes(), "Deny never touches the codes");
        assertNull(onDisk(steve.id).ipHash(), "Deny drops the trusted IP");

        // approved: new codes are shown and stored (follow-up 22 Nov: a confirm counts once, so the question is
        // shown again first)
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup", "confirm"});
        settle();
        assertEquals(approvals + 1, gateway.calls(FakeGateway.Kind.APPROVAL).size(), "a used prompt does not count");
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup", "confirm"});
        settle();
        FakeGateway.Call second = gateway.calls(FakeGateway.Kind.APPROVAL).get(approvals + 1);
        ButtonResponse approved = gateway.click(ButtonIds.Action.APPROVE, second.sessionId(), DISCORD_ID);
        assertTrue(approved.messageText().startsWith("[" + MessageKeys.DISCORD_BACKUP_APPROVED + "]"));
        settle();
        assertEquals(10, steve.all(MessageKeys.BACKUP_LINE).size(), "new codes after the approval");
        assertNotEquals(before, onDisk(steve.id).backupHashes());
        assertFalse(auth.hasFreshChallenge(steve.id), "a backup confirmation is not a fresh challenge (unlink)");
    }

    @Test
    void adminCodeLinksOnceAndIsUsedAtTheNextLogin() throws Exception {
        boot();
        Session alex = new Session("Alex", IP);
        LinkRequests.Request request = linkRequests.createAdmin(alex.id, alex.name, Duration.ofHours(24));
        String code = LinkRequests.display(request);
        String linked = gateway.listener().onLinkCommand(code, DISCORD_ID, "alex").get(5, TimeUnit.SECONDS);
        settle();
        assertTrue(linked.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), linked);
        assertEquals(DISCORD_ID, onDisk(alex.id).discordId());
        String replay = gateway.listener().onLinkCommand(code, "223456789012345678", "other")
                .get(5, TimeUnit.SECONDS);
        settle();
        assertFalse(replay.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), replay);
        assertEquals(DISCORD_ID, onDisk(alex.id).discordId());
        assertTrue(alex.join().allowed());
        assertTrue(sessions.isHeld(alex.id));
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, sessionOf(alex), DISCORD_ID).accepted());
        settle();
        assertFalse(sessions.isHeld(alex.id));
        assertEquals(AuthCompleteEvent.Method.BUTTON, last(AuthCompleteEvent.class).getMethod());
    }

    @Test
    void rejectingAnAdminLinkExactlySevenDaysLaterEndsThePendingLoginAfterRestart() throws Exception {
        Session alex = new Session("Alex", IP);
        String button = reopenWithAdminLink(alex, Duration.ofDays(7));
        assertTrue(alex.join().allowed());
        assertTrue(sessions.isHeld(alex.id));
        ButtonResponse reply = gateway.clickNotMe(button, DISCORD_ID);
        assertTrue(reply.accepted());
        assertTrue(reply.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_DONE + "]"));
        settle();
        assertTrue(alex.kickedWith(MessageKeys.LINK_NOT_ME_KICK));
        assertFalse(sessions.isHeld(alex.id));
        assertFalse(events.stream().anyMatch(AuthCompleteEvent.class::isInstance));
        assertFalse(storage.load(alex.id).get(5, TimeUnit.SECONDS).map(PlayerRecord::isLinked).orElse(false));
        assertChannelEvents(MessageKeys.DISCORD_LOG_ADMIN_LINK, MessageKeys.DISCORD_LOG_NOT_ME);
    }

    @Test
    void oneMillisecondPastSevenDaysTheNoticeExpiresWithoutDisturbingTheLogin() throws Exception {
        Session alex = new Session("Alex", IP);
        String button = reopenWithAdminLink(alex, Duration.ofDays(7).plusMillis(1));
        assertTrue(alex.join().allowed());
        String pending = sessionOf(alex);
        ButtonResponse reply = gateway.clickNotMe(button, DISCORD_ID);
        assertTrue(reply.accepted());
        assertTrue(reply.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_EXPIRED + "]"));
        settle();
        assertEquals(DISCORD_ID, onDisk(alex.id).discordId());
        assertChannelEvents(MessageKeys.DISCORD_LOG_ADMIN_LINK);
        assertTrue(sessions.isHeld(alex.id));
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, pending, DISCORD_ID).accepted());
        settle();
        assertFalse(sessions.isHeld(alex.id));
        assertEquals(AuthCompleteEvent.Method.BUTTON, last(AuthCompleteEvent.class).getMethod());
    }

    @Test
    void redeemingAnInvitationDuringLoginNotifiesBothAccountsAndMovesTheApproval() throws Exception {
        Session alex = new Session("Alex", IP);
        String oldButton = reopenWithAdminLink(alex, Duration.ofHours(1));
        assertTrue(alex.join().allowed());
        String first = sessionOf(alex);
        String code = LinkRequests.display(linkRequests.createAdmin(alex.id, alex.name, Duration.ofHours(24)));
        String nextId = AuthHarness.OTHER_DISCORD_ID;
        String reply = gateway.listener().onLinkCommand(code, nextId, "newname").get(5, TimeUnit.SECONDS);
        settle();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), reply);
        assertTrue(gateway.calls(FakeGateway.Kind.DM).stream().anyMatch(call -> nextId.equals(call.target())
                && call.text().startsWith("[" + MessageKeys.DISCORD_LINK_TEST_DM + "]")));
        assertTrue(gateway.calls(FakeGateway.Kind.DM).stream().anyMatch(call -> DISCORD_ID.equals(call.target())
                && call.text().startsWith("[" + MessageKeys.DISCORD_LINK_REPLACED + "]")));
        String next = sessionOf(alex);
        assertNotNull(first);
        assertNotNull(next);
        assertNotEquals(first, next);
        assertTrue(gateway.calls(FakeGateway.Kind.APPROVAL).stream().anyMatch(call -> nextId.equals(call.target())
                && next.equals(call.sessionId())));

        ButtonResponse stale = gateway.clickNotMe(oldButton, DISCORD_ID);
        assertTrue(stale.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_INVALID + "]"));
        settle();
        assertEquals(nextId, onDisk(alex.id).discordId());
        assertChannelEvents(MessageKeys.DISCORD_LOG_ADMIN_LINK, MessageKeys.DISCORD_LOG_CODE_LINK);
        assertTrue(sessions.isHeld(alex.id));
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, next, nextId).accepted());
        settle();
        assertFalse(sessions.isHeld(alex.id));
        assertEquals(AuthCompleteEvent.Method.BUTTON, last(AuthCompleteEvent.class).getMethod());
    }

    /** A self-link proves the Discord account in this connection: backup codes right away. */
    @Test
    void aSelfLinkMayCreateBackupCodesInTheSameConnection() throws Exception {
        boot();
        Session steve = new Session("Steve", IP);
        steve.join();
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"link"});
        settle();
        String code = valueIn(steve.last(MessageKeys.LINK_CODE), "code");
        assertTrue(gateway.listener().onLinkCommand(code, DISCORD_ID, "steve").get(5, TimeUnit.SECONDS)
                .startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"));
        settle();
        mainCommand.onCommand(steve.player, null, "discord2fa", new String[] {"backup"});
        settle();
        assertEquals(5, steve.all(MessageKeys.BACKUP_LINE).size());
    }

    /** After an admin release the "create backup codes" hint would point at a command that asks Discord anyway. */
    @Test
    void noBackupCodeHintAfterAnAdminRelease() throws Exception {
        boot();
        Session steve = new Session("Steve", IP);
        steve.join();
        storage.save(PlayerRecord.linked(steve.id, steve.name, DISCORD_ID)).get(5, TimeUnit.SECONDS);
        steve.quit();
        steve.join();
        assertTrue(auth.adminRelease(steve.player, console));
        settle();
        assertFalse(sessions.isHeld(steve.id));
        assertFalse(steve.got(MessageKeys.BACKUP_NO_CODES_NOTICE));
    }

    @Test
    void pendingDeliveryCompletedAfterShutdownIsANoOp() throws Exception {
        boot();
        Session steve = new Session("Steve", IP);
        steve.join();
        storage.save(PlayerRecord.linked(steve.id, steve.name, DISCORD_ID)).get(5, TimeUnit.SECONDS);
        steve.quit();
        gateway.setDeferredSends(true);
        steve.join();
        assertTrue(sessions.isHeld(steve.id));
        auth.shutdown(); // plugin disable: kicks the held player
        assertTrue(steve.kickedWith(MessageKeys.LOGIN_SHUTDOWN_KICK));
        int before = steve.messages.size();
        gateway.setReady(false);
        assertEquals(1, gateway.completePendingSends()); // what gateway.stop() does on the server thread
        settle();
        assertEquals(before, steve.messages.size(), "no delivery text after shutdown");
        assertEquals(0, sessions.size());
    }

    /** D.md R1 as Discord2FA wires it: unknown storage.type / unreadable config.yml -> no storage -> logins refused. */
    @Test
    void unavailableStorageRefusesEveryLoginUnderDeny() throws Exception {
        boot();
        io.github.eylexlive.discord2fa.storage.UnavailableStorage none =
                new io.github.eylexlive.discord2fa.storage.UnavailableStorage("storage.type is not YAML or MYSQL");
        AuthService refused = new AuthService(server, () -> settings, () -> messages, none, gateway, scheduler,
                new SessionRegistry(), new Seat(platform, () -> settings, logger), platform, linkRequests,
                new RecordCache(clock), codes, clock, logger);
        refused.setStartupBarrier(none.init());
        UUID id = UUID.randomUUID();
        AuthService.PreLoginResult r = refused.preLogin(id, "Steve", IP);
        assertFalse(r.allowed());
        assertTrue(r.kickMessage().startsWith("[" + MessageKeys.LOGIN_STORAGE_UNAVAILABLE + "]"), r.kickMessage());
        assertFalse(none.isEmpty().handle((v, e) -> e == null).get(), "isEmpty never answers, the importer never runs");
    }

    // ------------------------------------------------------------------ helpers

    String reopenWithAdminLink(Session player, Duration age) throws Exception {
        apply(LOG_CHANNEL);
        boot();
        settle();
        assertNull(auth.adminLink(player.id, player.name, DISCORD_ID, "alex", console).get(5, TimeUnit.SECONDS).failure);
        settle();
        String button = gateway.notices.get(0)[2];
        assertNotNull(onDisk(player.id).linkRef());
        auth.shutdown();
        storage.close();
        clock.advance(age);
        boot();
        return button;
    }

    void assertChannelEvents(String... keys) {
        List<FakeGateway.Call> calls = gateway.calls(FakeGateway.Kind.ADMIN);
        assertEquals(keys.length, calls.size(), calls.toString());
        for (int i = 0; i < keys.length; i++) {
            assertEquals("|" + LOG_CHANNEL, calls.get(i).target(), "channel only, no admin DMs");
            assertTrue(calls.get(i).text().startsWith("[" + keys[i] + "]"), calls.get(i).text());
        }
    }

    void apply() {
        apply("");
    }

    void apply(String logsChannel) {
        Settings d = Settings.defaults();
        settings = new Settings(d.language(), "Test Server", d.bot(),
                new Settings.Verification(mode, 60, maxAttempts, 30, onFailCommands), 6,
                new Settings.TrustedIp(true, 24), Settings.FailurePolicy.DENY, Settings.FailurePolicy.DENY,
                new Settings.Linking(true, 5), false, false,
                new Settings.Notifications(Java8.listOf(), logsChannel, true, true, true, true),
                new Settings.StorageSettings(Settings.StorageType.YAML, 5, d.storage().mysql()),
                d.allowedCommands(), Settings.HoldStyle.SIT, false, false);
    }

    /** Runs queued "server thread" work until the storage has written everything and nothing is queued. */
    void settle() throws Exception {
        for (int i = 0; i < 100; i++) {
            storage.flush().get(5, TimeUnit.SECONDS);
            int ran = scheduler.runPending();
            storage.flush().get(5, TimeUnit.SECONDS);
            if (ran == 0 && scheduler.pendingSyncCount() == 0) {
                return;
            }
        }
        throw new AssertionError("did not settle");
    }

    void seconds(int n) throws Exception {
        for (int i = 0; i < n; i++) {
            clock.advance(Duration.ofSeconds(1));
            scheduler.tick(20);
            settle();
        }
    }

    /** The record as a fresh YamlStorage reads it from data.yml. */
    PlayerRecord onDisk(UUID id) throws Exception {
        storage.flush().get(5, TimeUnit.SECONDS);
        YamlStorage second = new YamlStorage(folder.resolve(YamlStorage.FILE_NAME).toFile(), logger);
        try {
            second.init().get(5, TimeUnit.SECONDS);
            Optional<PlayerRecord> r = second.load(id).get(5, TimeUnit.SECONDS);
            assertTrue(r.isPresent(), "record on disk");
            return r.get();
        } finally {
            second.close();
        }
    }

    String sessionOf(Session s) {
        return sessions.byPlayer(s.id).map(x -> x.id()).orElse(null);
    }

    <T extends Event> T last(Class<T> type) {
        List<T> all = events.stream().filter(type::isInstance).map(type::cast).collect(Collectors.toList());
        assertFalse(all.isEmpty(), "no " + type.getSimpleName());
        return all.get(all.size() - 1);
    }

    static Messages taggedMessages() {
        Map<String, String> map = new LinkedHashMap<>();
        for (String key : MessageKeys.ALL) {
            map.put(key, "[" + key + "] code=%code% s=%seconds% a=%attempts% p=%player% end");
        }
        map.put(MessageKeys.PREFIX, "");
        return new Messages("en", map);
    }

    static String valueIn(String text, String name) {
        assertNotNull(text, "no message");
        int i = text.indexOf(name + "=");
        int end = text.indexOf(' ', i);
        return text.substring(i + name.length() + 1, end);
    }

    /** One player connection after another, same Mockito player per connection like a real server. */
    final class Session {
        final UUID id;
        final String name;
        final List<String> messages = new CopyOnWriteArrayList<>();
        final List<String> kicks = new CopyOnWriteArrayList<>();
        volatile String ip;
        Player player;

        Session(String name, String ip) {
            this(name, UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)), ip);
        }

        Session(String name, UUID id, String ip) {
            this.id = id;
            this.name = name;
            this.ip = ip;
        }

        private Player newConnection() {
            Player p = mock(Player.class);
            AtomicBoolean on = new AtomicBoolean(true);
            when(p.getUniqueId()).thenReturn(id);
            when(p.getName()).thenReturn(name);
            when(p.isOnline()).thenAnswer(i -> on.get());
            when(p.hasPermission(anyString())).thenReturn(false);
            final String connectionIp = ip;
            when(p.getAddress()).thenAnswer(i -> AuthHarness.address(connectionIp));
            when(p.getVehicle()).thenAnswer(i -> platform.vehicleOf(p));
            when(p.isInsideVehicle()).thenAnswer(i -> platform.vehicleOf(p) != null);
            when(p.leaveVehicle()).thenAnswer(i -> {
                Entity v = platform.vehicleOf(p);
                if (v != null) {
                    platform.dropPassenger(v);
                }
                return v != null;
            });
            doAnswer(i -> {
                messages.add(i.getArgument(0));
                return null;
            }).when(p).sendMessage(anyString());
            doAnswer(i -> {
                kicks.add(i.getArgument(0));
                if (on.getAndSet(false)) {
                    online.remove(id);
                    auth.onQuit(p); // CraftBukkit fires PlayerQuitEvent inside kickPlayer
                }
                return null;
            }).when(p).kickPlayer(anyString());
            return p;
        }

        AuthService.PreLoginResult join() throws Exception {
            AuthService.PreLoginResult r = auth.preLogin(id, name, ip);
            if (r.allowed()) {
                player = newConnection();
                online.put(id, this);
                auth.onJoin(player);
            }
            settle();
            scheduler.tick(1); // A6 follow-up: the start text comes one tick after the join event
            settle();
            return r;
        }

        boolean preLoginAllowed() {
            return auth.preLogin(id, name, ip).allowed();
        }

        void quit() throws Exception {
            if (player != null && player.isOnline()) {
                online.remove(id);
                when(player.isOnline()).thenReturn(false);
                auth.onQuit(player);
            }
            settle();
        }

        void auth(String code) throws Exception {
            auth.submitCode(player, code);
            settle();
        }

        boolean got(String key) {
            return messages.stream().anyMatch(m -> m.startsWith("[" + key + "]"));
        }

        List<String> all(String key) {
            return messages.stream().filter(m -> m.startsWith("[" + key + "]")).collect(Collectors.toList());
        }

        String last(String key) {
            List<String> all = all(key);
            return all.isEmpty() ? null : all.get(all.size() - 1);
        }

        boolean kickedWith(String key) {
            return kicks.stream().anyMatch(m -> m.startsWith("[" + key + "]"));
        }
    }
}
