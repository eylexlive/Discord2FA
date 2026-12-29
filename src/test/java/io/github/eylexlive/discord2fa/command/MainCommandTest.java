package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.GatewayStatus;
import io.github.eylexlive.discord2fa.discord.UserLookup;
import io.github.eylexlive.discord2fa.core.ProxySetup;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@link MainCommand}: permission matrix, held-sender rule, console guards, offline targets, paging, tab completion. */
class MainCommandTest {

    private static final String ID = "123456789012345678";

    private static Settings selfService(boolean on) {
        Settings d = Settings.defaults();
        return new Settings(d.language(), d.serverName(), d.bot(), d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), new Settings.Linking(on, 5), d.authMeHook(),
                d.discordSrvLinks(), d.notifications(), d.storage(), d.allowedCommands(), d.holdStyle(),
                d.checkForUpdates(), d.metrics());
    }

    /** The v3 "Bot status" line the admin help starts with. */
    private static String botStatus(CommandHarness h) {
        return h.gateway.status().state() == io.github.eylexlive.discord2fa.discord.GatewayStatus.State.ONLINE
                ? MessageKeys.GENERAL_BOT_STATUS_CONNECTED : MessageKeys.GENERAL_BOT_STATUS_FAILED;
    }

    // ------------------------------------------------------------------ permissions and console

    @Test
    void nonAdminsCannotRunAnyAdminSubcommand() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        Player other = h.player("Alex", false);
        String[][] cases = {{"add", "Alex", ID}, {"remove", "Alex"}, {"list"}, {"info", "Alex"},
                {"release", "Alex"}, {"reload"}, {"backup", "Alex"}};
        for (String[] c : cases) {
            assertEquals(h.text(MessageKeys.GENERAL_NO_PERMISSION), h.run(p, c), String.join(" ", c));
        }
        verify(h.auth, never()).link(any(), anyString(), anyString());
        verify(h.auth, never()).unlink(any());
        verify(h.auth, never()).adminRelease(any(), any());
        verify(h.auth, never()).regenerateBackupCodes(any(), anyString());
        assertEquals(0, h.reloads.get());
        assertNotNull(other);
    }

    @Test
    void consoleGetsPlayerOnlyForPlayerSubcommandsAndForAdminBackup() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        h.player("Alex", false);
        for (String sub : new String[] {"link", "unlink", "backup", "status"}) {
            assertEquals(h.text(MessageKeys.GENERAL_PLAYER_ONLY), h.run(c, sub), sub);
        }
        assertEquals(h.text(MessageKeys.BACKUP_CONSOLE_REFUSED), h.run(c, "backup", "Alex"),
                "backup codes must never reach the console log");
        verify(h.auth, never()).regenerateBackupCodes(any(), anyString());
        assertEquals(h.text(MessageKeys.ADMIN_LIST, "list", "Verify list empty."), h.run(c, "list"),
                "v3: the verify list line with the v3 'Verify list empty.' text");
        assertEquals(reloaded(h), h.run(c, "reload"));
        List<String> consoleHelp = new ArrayList<>(h.text(botStatus(h)));
        consoleHelp.addAll(groupedHelp(h, true, null));
        assertEquals(consoleHelp, h.run(c), "console help: v3 bot status line + the grouped help (A5.2.3)");
    }

    /** A5.1.6: the in-game answer of a reload (the v3 line, then what was reloaded). */
    static List<String> reloaded(CommandHarness h) {
        List<String> out = new ArrayList<>(h.text(MessageKeys.GENERAL_RELOADED));
        out.addAll(h.text(MessageKeys.GENERAL_RELOAD_SCOPE));
        return out;
    }

    /**
     * A5.2.3: the grouped help as plain lines (the harness has no clickable chat, so this is also the plain-text
     * fallback). {@code own}: null for the console, else the lines of the player's own section.
     */
    static List<String> groupedHelp(CommandHarness h, boolean admin, List<String> own) {
        List<String> out = new ArrayList<>(h.text(MessageKeys.HELP_HEADER));
        if (admin) {
            for (String k : new String[] {MessageKeys.HELP_GROUP_PLAYERS, MessageKeys.HELP_ADD, MessageKeys.HELP_REMOVE,
                    MessageKeys.HELP_LIST, MessageKeys.HELP_INFO, MessageKeys.HELP_GROUP_LOGINS,
                    MessageKeys.HELP_RELEASE, MessageKeys.HELP_UNTRUST, MessageKeys.HELP_BACKUP_OTHER,
                    MessageKeys.HELP_GROUP_SERVER, MessageKeys.HELP_SETUP, MessageKeys.HELP_RELOAD}) {
                out.addAll(h.text(k));
            }
        }
        if (own != null) {
            out.addAll(h.text(MessageKeys.HELP_GROUP_YOU));
            out.addAll(own);
        }
        out.addAll(h.text(MessageKeys.HELP_FOOTER));
        if (own != null) {
            out.addAll(h.text(MessageKeys.HELP_CLICK_HINT)); // A6 follow-up: players here can click
        }
        return out;
    }

    /** Follow-up 22 Nov: the plain footer line of help page {@code page} of {@code pages}. */
    static String nav(CommandHarness h, int page, int pages) {
        io.github.eylexlive.discord2fa.config.Messages m = h.messages.get();
        String line = m.get(MessageKeys.HELP_PAGE, "page", String.valueOf(page), "pages", String.valueOf(pages));
        if (page > 1) {
            line += " " + m.get(MessageKeys.HELP_PREVIOUS, "page", String.valueOf(page - 1));
        }
        if (page < pages) {
            line += " " + m.get(MessageKeys.HELP_NEXT, "page", String.valueOf(page + 1));
        }
        return line;
    }

    /**
     * Page 1 of the admin help in game (players: the most used commands). A6 follow-up (22 Nov, evening): the
     * players here can click, so a page has 8 content lines plus the click hint, and the admin help has 3 pages.
     */
    static List<String> adminPage1(CommandHarness h) {
        List<String> out = new ArrayList<>(h.text(MessageKeys.HELP_HEADER));
        out.addAll(keys(h, MessageKeys.HELP_GROUP_PLAYERS, MessageKeys.HELP_ADD, MessageKeys.HELP_REMOVE,
                MessageKeys.HELP_LIST, MessageKeys.HELP_INFO));
        out.add(nav(h, 1, 3));
        out.addAll(h.text(MessageKeys.HELP_CLICK_HINT));
        return out;
    }

    /** Page 2 of the admin help in game (logins and server). */
    static List<String> adminPage2(CommandHarness h) {
        List<String> out = new ArrayList<>(h.text(MessageKeys.HELP_HEADER));
        out.addAll(keys(h, MessageKeys.HELP_GROUP_LOGINS, MessageKeys.HELP_RELEASE, MessageKeys.HELP_UNTRUST,
                MessageKeys.HELP_BACKUP_OTHER, MessageKeys.HELP_GROUP_SERVER, MessageKeys.HELP_SETUP,
                MessageKeys.HELP_RELOAD));
        out.add(nav(h, 2, 3));
        out.addAll(h.text(MessageKeys.HELP_CLICK_HINT));
        return out;
    }

    /** Page 3 of the admin help in game (the admin's own commands). */
    static List<String> adminPage3(CommandHarness h, List<String> own) {
        List<String> out = new ArrayList<>(h.text(MessageKeys.HELP_HEADER));
        out.addAll(keys(h, MessageKeys.HELP_GROUP_YOU));
        out.addAll(own);
        out.add(nav(h, 3, 3));
        out.addAll(h.text(MessageKeys.HELP_CLICK_HINT));
        return out;
    }

    static List<String> keys(CommandHarness h, String... keys) {
        List<String> out = new ArrayList<>();
        for (String k : keys) {
            out.addAll(h.text(k));
        }
        return out;
    }

    @Test
    void helpAndUnknownSubcommand() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        Player a = h.player("Admin", true);
        // A5.2.3 (changed): the help text is still the default, so the grouped help with descriptions is shown
        List<String> notLinked = keys(h, MessageKeys.HELP_ENABLE, MessageKeys.HELP_AUTH);
        assertEquals(groupedHelp(h, false, notLinked), h.run(p));
        // follow-up 22 Nov (changed): the admin help comes in two pages with a clickable next/back footer line
        List<String> admin = new ArrayList<>(h.text(botStatus(h)));
        admin.addAll(adminPage1(h));
        List<String> got = h.run(a);
        assertEquals(admin, got);
        List<String> page2 = adminPage2(h);
        assertEquals(page2, h.run(a, "help", "2"), "page 2 without the bot status line");
        List<String> page3 = adminPage3(h, notLinked);
        assertEquals(page3, h.run(a, "help", "3"));
        assertEquals(page3, h.run(a, "help", "9"), "a page after the last shows the last");
        assertEquals(admin, h.run(a, "help", "x"), "not a number: page 1");
        String all = String.join("\n", got) + "\n" + String.join("\n", page2) + "\n" + String.join("\n", page3);
        assertTrue(all.contains("/discord2fa add <player> [name]"), all); // A7: the name form, the short name
        assertFalse(all.contains("removeFromVerifyList <player> <discord id>"), "A5.1.6: no <discord id> for remove");
        assertEquals(h.text(MessageKeys.GENERAL_UNKNOWN_SUBCOMMAND, "label", "discord2fa"), h.run(p, "frobnicate"));

        // linked: status / backup / disable instead of enable
        h.storage.save(PlayerRecord.linked(p.getUniqueId(), "Steve", ID)).join();
        assertEquals(groupedHelp(h, false, keys(h, MessageKeys.HELP_STATUS, MessageKeys.HELP_BACKUP,
                MessageKeys.HELP_DISABLE, MessageKeys.HELP_AUTH)), h.run(p));
        // self-service off: never "enable" (A5.1.6), never "disable"
        h.settings.set(selfService(false));
        Player q = h.player("Quinn", false);
        assertEquals(groupedHelp(h, false, keys(h, MessageKeys.HELP_ENABLE_ADMIN, MessageKeys.HELP_AUTH)), h.run(q));
        assertEquals(groupedHelp(h, false, keys(h, MessageKeys.HELP_STATUS, MessageKeys.HELP_BACKUP,
                MessageKeys.HELP_AUTH)), h.run(p));
    }

    /** A5.2.3: a customised help text is shown as written, followed by one add-on line. */
    @Test
    void customisedHelpIsKeptWithOneAddOnLine() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        Player a = h.player("Admin", true);
        java.util.Map<String, String> custom = new java.util.LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            custom.put(k, h.messages.get().raw(k));
        }
        custom.put(MessageKeys.HELP_ADMIN, "&6My admin help%nl%&f/dc2fa stuff");
        custom.put(MessageKeys.HELP_PLAYER, "&6My player help");
        h.messages.set(new Messages("en", custom));
        assertEquals(keys(h, MessageKeys.HELP_PLAYER, MessageKeys.HELP_EXTRA_PLAYER), h.run(p));
        List<String> admin = new ArrayList<>(h.text(botStatus(h)));
        admin.addAll(keys(h, MessageKeys.HELP_ADMIN, MessageKeys.HELP_EXTRA_ADMIN));
        assertEquals(admin, h.run(a));
    }

    /** A5.2.3: the Discord2FA 3.5 default and the earlier v4 default both count as "untouched". */
    @Test
    void defaultHelpTextsAreRecognisedWhateverTheWrapping() throws Exception {
        org.bukkit.configuration.file.YamlConfiguration v3 = io.github.eylexlive.discord2fa.config.YamlFiles.load(
                new java.io.File("legacy-v3/src/main/resources/config.yml"));
        assertTrue(MainCommand.isDefaultHelp(v3.getString(MessageKeys.HELP_ADMIN), MainCommand.ADMIN_HELP_DEFAULTS));
        CommandHarness h = new CommandHarness();
        assertTrue(MainCommand.isDefaultHelp(h.messages.get().raw(MessageKeys.HELP_ADMIN),
                MainCommand.ADMIN_HELP_DEFAULTS), "bundled admin help");
        assertTrue(MainCommand.isDefaultHelp(h.messages.get().raw(MessageKeys.HELP_PLAYER),
                MainCommand.PLAYER_HELP_DEFAULTS), "bundled player help");
        assertTrue(MainCommand.isDefaultHelp("  " + h.messages.get().raw(MessageKeys.HELP_PLAYER).replace(" ", "\n  "),
                MainCommand.PLAYER_HELP_DEFAULTS), "re-wrapped");
        assertFalse(MainCommand.isDefaultHelp(h.messages.get().raw(MessageKeys.HELP_PLAYER) + "x",
                MainCommand.PLAYER_HELP_DEFAULTS));
    }

    // ------------------------------------------------------------------ held senders

    @Test
    void heldChallengePlayerCanRunNothingNotEvenAsAdmin() {
        CommandHarness h = new CommandHarness();
        Player op = h.player("Op", true);
        when(h.auth.isHeld(op.getUniqueId())).thenReturn(true);
        when(h.auth.heldKind(op.getUniqueId())).thenReturn(Optional.of(AuthSession.Kind.CHALLENGE));
        String[][] cases = {{}, {"help"}, {"link"}, {"unlink"}, {"backup"}, {"status"}, {"add", "Op", ID},
                {"remove", "Op"}, {"list"}, {"info", "Op"}, {"release", "Op"}, {"reload"}, {"backup", "Op"}, {"x"}};
        for (String[] c : cases) {
            assertEquals(h.text(MessageKeys.CHALLENGE_BLOCKED_COMMAND), h.run(op, c), String.join(" ", c));
        }
        verify(h.auth, never()).adminRelease(any(), any());
        verify(h.auth, never()).unlink(any());
        verify(h.auth, never()).link(any(), anyString(), anyString());
        verify(h.auth, never()).requestUnlink(any());
        assertEquals(0, h.reloads.get());
        assertFalse(h.links.pendingFor(op.getUniqueId()).isPresent());
        assertEquals(Java8.listOf(), h.tab(op, ""), "no completions while held");
        assertEquals(Java8.listOf(), h.tab(op, "release", ""));
    }

    @Test
    void linkRequiredPlayerMayOnlyLink() {
        // A7.3: the pre-A7 self-enrolment of required players, reachable through LinkPolicy decision point (a)
        io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(false, true);
        try {
            CommandHarness h = new CommandHarness();
            Player op = h.player("Op", true);
            when(h.auth.isHeld(op.getUniqueId())).thenReturn(true);
            when(h.auth.isAwaitingLink(op.getUniqueId())).thenReturn(true);
            h.records.put(op.getUniqueId(), null, null);
            for (String[] c : new String[][] {{}, {"release", "Op"}, {"status"}, {"reload"}, {"unlink"}}) {
                assertEquals(h.text(MessageKeys.LINK_BLOCKED_COMMAND), h.run(op, c), String.join(" ", c));
            }
            List<String> out = h.run(op, "LINK");
            String code = h.links.pendingFor(op.getUniqueId()).get().code();
            assertEquals(h.text(MessageKeys.LINK_CODE, "code", code, "minutes", "5"), out);
            assertEquals(Java8.listOf("enable"), h.tab(op, "e"), "the v3 name of link");
            assertEquals(Java8.listOf(), h.tab(op, "r"));
            assertEquals(0, h.reloads.get());
        } finally {
            io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(true, true);
        }
    }

    @Test
    void heldInLoginPluginModeGetsNoTextAndNothingRuns() {
        CommandHarness h = new CommandHarness();
        Player op = h.player("Op", true);
        when(h.auth.isHeld(op.getUniqueId())).thenReturn(true);
        when(h.auth.isLoginPluginActive()).thenReturn(true);
        when(h.auth.heldKind(op.getUniqueId())).thenReturn(Optional.of(AuthSession.Kind.AWAITING_LOGIN_PLUGIN));
        assertEquals(Java8.listOf(), h.run(op, "release", "Op"));
        assertEquals(Java8.listOf(), h.run(op, "link"));
        verify(h.auth, never()).adminRelease(any(), any());
    }

    // ------------------------------------------------------------------ player subcommands

    /** A4 item 4: the Discord2FA 3 subcommand names are the primary ones (any case); the v4 names are aliases. */
    @Test
    void v3SubcommandNamesRunTheCommand() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        assertEquals(reloaded(h), h.run(a, "reloadConfig"));
        assertEquals(reloaded(h), h.run(a, "RELOADCONFIG"));
        assertEquals(reloaded(h), h.run(a, "reload"));
        assertEquals(3, h.reloads.get());
        // A5.2.1 (changed): "add <player>" alone now issues a link code, so the usage shows for "add" without a player
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage", "/discord2fa add <player> [Discord name|id|code]"),
                h.run(a, "addToVerifyList"));
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage", "/discord2fa add <player> [Discord name|id|code]"),
                h.run(a, "add"));
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage", "/discord2fa release <player>"),
                h.run(a, "removefromcheck"));
        assertEquals(h.text(MessageKeys.ADMIN_LIST, "list", "Verify list empty."), h.run(a, "verifyList"));
        assertEquals(h.text(MessageKeys.GENERAL_UNKNOWN_SUBCOMMAND, "label", "discord2fa"), h.run(a, "nonsense"));
    }

    @Test
    void linkWhileTheBotIsOfflineAddsANote() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), null, null);
        h.gateway.setReady(false);
        List<String> out = h.run(p, "link");
        List<String> expected = new java.util.ArrayList<>(h.text(MessageKeys.LINK_CODE, "code",
                h.links.pendingFor(p.getUniqueId()).get().code(), "minutes", "5"));
        expected.addAll(h.text(MessageKeys.LINK_BOT_OFFLINE));
        assertEquals(expected, out);
    }

    @Test
    void linkCodeAlreadyLinkedAndDisabled() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), null, null);
        List<String> out = h.run(p, "link");
        assertEquals(h.text(MessageKeys.LINK_CODE, "code", h.links.pendingFor(p.getUniqueId()).get().code(),
                "minutes", "5"), out);

        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID), null);
        assertEquals(h.text(MessageKeys.LINK_ALREADY_LINKED), h.run(p, "link"));

        h.settings.set(selfService(false));
        assertEquals(keys(h, MessageKeys.LINK_DISABLED, MessageKeys.LINK_DISABLED_HINT), h.run(p, "link"));
    }

    @Test
    void withoutCacheEntryStorageIsAsked() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.storage.save(PlayerRecord.linked(p.getUniqueId(), "Steve", ID)).join();
        assertEquals(h.text(MessageKeys.LINK_ALREADY_LINKED), h.run(p, "link"));
        h.storage.setFailing(true);
        assertEquals(h.text(MessageKeys.GENERAL_STORAGE_ERROR), h.run(p, "status"));
    }

    @Test
    void unlinkByLinkSource() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), null, ID);
        assertEquals(h.text(MessageKeys.LINK_UNLINK_EXTERNAL), h.run(p, "unlink"));
        h.records.put(p.getUniqueId(), null, null);
        assertEquals(h.text(MessageKeys.LINK_NOT_LINKED), h.run(p, "unlink"));
        verify(h.auth, never()).requestUnlink(any());
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID), null);
        h.run(p, "unlink");
        verify(h.auth).requestUnlink(p);
    }

    @Test
    void backupNeedsLinkAndVerification() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), null, null);
        assertEquals(h.text(MessageKeys.BACKUP_NOT_LINKED), h.run(p, "backup"));
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID), null);
        // FIX security-backup-codes-mint-after-trust: "verified this session" (trusted IP) is not enough; without a
        // fresh approval the linked Discord account confirms first and no codes are made here
        when(h.auth.isVerifiedThisSession(p.getUniqueId())).thenReturn(true);
        assertEquals(Java8.listOf(), h.run(p, "backup"));
        verify(h.auth).requestBackupConfirmation(eq(p), any(Runnable.class));
        verify(h.auth, never()).regenerateBackupCodes(any(), any());
        when(h.auth.hasFreshChallenge(p.getUniqueId())).thenReturn(true);
        List<String> codes = Java8.listOf("AAAAAAAAAA", "BBBBBBBBBB");
        when(h.auth.regenerateBackupCodes(p.getUniqueId(), "Steve")).thenReturn(CompletableFuture.completedFuture(codes));
        List<String> expected = new ArrayList<>(h.text(MessageKeys.BACKUP_HEADER));
        for (String c : codes) {
            expected.addAll(h.text(MessageKeys.BACKUP_LINE, "code", c));
        }
        expected.addAll(h.text(MessageKeys.BACKUP_FOOTER));
        assertEquals(expected, h.run(p, "backup"));
    }

    @Test
    void statusShowsLinkTrustedIpAndCodes() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        long until = System.currentTimeMillis() + 3_600_000L;
        PlayerRecord r = PlayerRecord.linked(p.getUniqueId(), "Steve", ID).withTrustedIp("abc", until)
                .withBackupHashes(Java8.listOf("h1", "h2", "h3"));
        h.records.put(p.getUniqueId(), r, null);
        List<String> out = h.run(p, "status");
        List<String> expected = new ArrayList<>(h.text(MessageKeys.STATUS_HEADER));
        expected.addAll(h.text(MessageKeys.STATUS_LINKED, "discord", ID));
        expected.addAll(h.text(MessageKeys.STATUS_TRUSTED_IP, "until", MainCommand.trustedUntil(r)));
        expected.addAll(h.text(MessageKeys.STATUS_BACKUP_CODES, "count", "3"));
        assertEquals(expected, out);
        assertTrue(MainCommand.trustedUntil(r).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}"));

        h.records.put(p.getUniqueId(), null, null);
        List<String> none = new ArrayList<>(h.text(MessageKeys.STATUS_HEADER));
        none.addAll(h.text(MessageKeys.STATUS_NOT_LINKED));
        assertEquals(none, h.run(p, "status"));
    }

    @Test
    void senderWhoLeftGetsNothingLater() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.storage.save(PlayerRecord.linked(p.getUniqueId(), "Steve", ID)).join();
        h.main.onCommand(p, null, "discord2fa", new String[] {"status"});
        when(p.isOnline()).thenReturn(false);
        h.scheduler.runPending();
        assertEquals(Java8.listOf(), h.drain(p));
    }

    // ------------------------------------------------------------------ admin subcommands

    @Test
    void addValidatesThenLooksUpThenLinks() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        // A7 (changed): a short number is searched as a Discord name; an id-like value (15+ digits) that is no
        // snowflake is still refused as an invalid id
        String bad = "123456789012345678901234";
        List<String> invalid = new ArrayList<>(h.text(MessageKeys.ADMIN_ADD_INVALID_ID, "id", bad));
        invalid.addAll(h.text(MessageKeys.ADMIN_INVALID_ID_HINT)); // A5.2.1: how to copy an ID
        assertEquals(invalid, h.run(a, "add", "Target", bad));
        verify(h.auth, never()).link(any(), anyString(), anyString());

        h.gateway.setLookupResult(UserLookup.of(UserLookup.Status.UNKNOWN_USER));
        List<String> unknown = new ArrayList<>(h.text(MessageKeys.ADMIN_ADD_CHECKING));
        unknown.addAll(h.text(MessageKeys.ADMIN_ADD_UNKNOWN_USER, "id", ID));
        assertEquals(unknown, h.run(a, "add", "Target", ID));
        verify(h.auth, never()).link(any(), anyString(), anyString());

        h.gateway.setReady(false);
        List<String> offline = new ArrayList<>(h.text(MessageKeys.ADMIN_ADD_CHECKING));
        offline.addAll(h.text(MessageKeys.ADMIN_ADD_BOT_UNAVAILABLE, "id", ID));
        assertEquals(offline, h.run(a, "add", "Target", ID));

        h.gateway.setReady(true);
        h.gateway.setLookupResult(UserLookup.found("disco"));
        UUID tid = t.getUniqueId();
        when(h.auth.link(tid, "Target", ID)).thenReturn(
                CompletableFuture.completedFuture(PlayerRecord.linked(tid, "Target", ID)));
        List<String> ok = new ArrayList<>(h.text(MessageKeys.ADMIN_ADD_CHECKING));
        ok.addAll(h.text(MessageKeys.ADMIN_ADD_SUCCESS, "player", "Target", "discord_name", "disco", "discord", ID));
        // A7.1.4: then the Discord account (@username and id; [Undo] only for admins who can click)
        ok.addAll(h.text(MessageKeys.ADMIN_LINKED, "discord_name", "disco", "text", " (" + ID + ")"));
        assertEquals(ok, h.run(a, "add", "Target", "<@" + ID + ">"), "mention form is normalised");
        verify(h.auth).link(t.getUniqueId(), "Target", ID);
    }

    @Test
    void addReportsStorageFailureOfTheLink() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        when(h.auth.link(t.getUniqueId(), "Target", ID)).thenReturn(
                Java8.failedFuture(new IllegalStateException("boom")));
        List<String> out = h.run(a, "add", "Target", ID);
        assertEquals(h.text(MessageKeys.GENERAL_STORAGE_ERROR), out.subList(out.size() - 1, out.size()));
    }

    @Test
    void offlineTargetsByStoredNameThenByOfflinePlayerOffTheServerThread() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        UUID stored = UUID.randomUUID();
        h.storage.save(PlayerRecord.linked(stored, "Stored", ID)).join();
        when(h.auth.unlink(stored)).thenReturn(CompletableFuture.completedFuture(true));
        assertEquals(h.text(MessageKeys.ADMIN_REMOVE_SUCCESS, "player", "Stored", "discord", ID),
                h.run(c, "removeFromVerifyList", "stored"), "the v3 text names the removed id (%id%)");
        verify(h.server, never()).getOfflinePlayer(anyString());

        OfflinePlayer ghost = mock(OfflinePlayer.class);
        UUID ghostId = UUID.randomUUID();
        when(ghost.getUniqueId()).thenReturn(ghostId);
        when(ghost.getName()).thenReturn("Ghost");
        when(ghost.hasPlayedBefore()).thenReturn(true);
        when(h.server.getOfflinePlayer("Ghost")).thenReturn(ghost);
        when(h.auth.unlink(ghostId)).thenReturn(CompletableFuture.completedFuture(false));
        h.main.onCommand(c, null, "discord2fa", new String[] {"remove", "Ghost"});
        verify(h.server, never()).getOfflinePlayer(anyString()); // queued as async work, not run inline
        h.scheduler.runPending();
        verify(h.server).getOfflinePlayer("Ghost");
        assertEquals(h.text(MessageKeys.ADMIN_REMOVE_NOT_LINKED, "player", "Ghost"), h.drain(c));

        OfflinePlayer never = mock(OfflinePlayer.class);
        when(never.hasPlayedBefore()).thenReturn(false);
        when(never.getUniqueId()).thenReturn(UUID.randomUUID());
        when(h.server.getOfflinePlayer("Nobody")).thenReturn(never);
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", "Nobody"), h.run(c, "remove", "Nobody"));
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", "two words"),
                h.run(c, "remove", "two words"));
        verify(h.server, never()).getOfflinePlayer("two words");
    }

    @Test
    void namesAreMatchedExactly() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        Player steve = h.player("Steve", false);
        when(h.server.getPlayer("Ste")).thenReturn(steve); // prefix match must not be used
        OfflinePlayer unknown = mock(OfflinePlayer.class);
        when(h.server.getOfflinePlayer("Ste")).thenReturn(unknown);
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", "Ste"), h.run(c, "release", "Ste"));
        verify(h.auth, never()).adminRelease(any(), any());
    }

    @Test
    void listPagesTenPerPage() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        assertEquals(h.text(MessageKeys.ADMIN_LIST, "list", "Verify list empty."), h.run(c, "list"),
                "v3: the verify list line with the v3 'Verify list empty.' text");
        for (int i = 0; i < 25; i++) {
            h.storage.save(PlayerRecord.linked(UUID.randomUUID(), String.format(Locale.ROOT, "p%02d", i), ID)).join();
        }
        List<String> p1 = h.run(c, "verifyList");
        assertEquals(2, p1.size(), "one v3 list line plus the page line");
        assertTrue(p1.get(0).contains("p00/" + ID + ", p01/" + ID), p1.get(0));
        assertEquals(h.text(MessageKeys.ADMIN_LIST_PAGE, "page", "1", "pages", "3", "total", "25").get(0), p1.get(1));
        List<String> p3 = h.run(c, "list", "3");
        assertEquals(2, p3.size());
        assertEquals(h.text(MessageKeys.ADMIN_LIST_PAGE, "page", "3", "pages", "3", "total", "25").get(0), p3.get(1));
        assertEquals(p3, h.run(c, "list", "99"), "a page past the end shows the last page");
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage", "/discord2fa list [page]"), h.run(c, "list", "abc"));
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage", "/discord2fa list [page]"), h.run(c, "list", "0"));
    }

    @Test
    void infoShowsStoredDataOfAnOfflinePlayer() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        UUID id = UUID.randomUUID();
        PlayerRecord r = PlayerRecord.linked(id, "Offline", ID).withBackupHashes(Java8.listOf("h"));
        h.storage.save(r).join();
        String none = h.messages.get().raw(MessageKeys.ADMIN_VALUE_NONE);
        assertEquals(h.text(MessageKeys.ADMIN_INFO, "player", "Offline", "uuid", id.toString(), "discord", ID,
                "until", none, "count", "1", "held", h.messages.get().raw(MessageKeys.ADMIN_VALUE_NO)),
                h.run(a, "info", "Offline"));
    }

    @Test
    void releaseAndReload() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        when(h.server.getOfflinePlayer("Gone")).thenReturn(mock(OfflinePlayer.class));
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", "Gone"), h.run(a, "release", "Gone"));
        when(h.auth.adminRelease(t, a)).thenReturn(true);
        assertEquals(h.text(MessageKeys.ADMIN_RELEASE_SUCCESS, "player", "Target"), h.run(a, "release", "Target"));
        when(h.auth.adminRelease(t, a)).thenReturn(false);
        assertEquals(h.text(MessageKeys.ADMIN_RELEASE_NOT_HELD, "player", "Target"), h.run(a, "release", "Target"));

        java.util.Map<String, String> own = new java.util.LinkedHashMap<>();
        own.put(MessageKeys.GENERAL_RELOADED, "&aReloaded with my own text!");
        own.put(MessageKeys.GENERAL_RELOAD_SCOPE, "&6scope");
        own.put(MessageKeys.GENERAL_RELOAD_RESTART, "&6restart: %keys%");
        h.onReload = () -> h.messages.set(new io.github.eylexlive.discord2fa.config.Messages("en", own));
        List<String> out = h.run(a, "reloadConfig");
        assertEquals(reloaded(h), out, "answered with the reloaded texts");
        assertTrue(out.get(0).contains("my own text"), out.toString());
        // A5.1.6: what needs a restart is told in game too
        h.main.setReloadReport(() -> Java8.listOf("bot-token", "authme-support"));
        List<String> withRestart = reloaded(h);
        withRestart.addAll(h.text(MessageKeys.GENERAL_RELOAD_RESTART, "keys", "bot-token, authme-support"));
        assertEquals(withRestart, h.run(a, "reload"));
        h.main.setReloadReport(null);
        h.reloadResult = false;
        assertEquals(h.text(MessageKeys.GENERAL_RELOAD_FAILED), h.run(a, "reload"));
        h.onReload = () -> {
            throw new IllegalStateException("broken");
        };
        assertEquals(h.text(MessageKeys.GENERAL_RELOAD_FAILED), h.run(a, "reload"));
    }

    @Test
    void adminBackupForAPlayer() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        h.records.put(t.getUniqueId(), null, null);
        assertEquals(h.text(MessageKeys.ADMIN_REMOVE_NOT_LINKED, "player", "Target"), h.run(a, "backup", "Target"));
        h.records.put(t.getUniqueId(), PlayerRecord.linked(t.getUniqueId(), "Target", ID), null);
        when(h.auth.regenerateBackupCodes(t.getUniqueId(), "Target"))
                .thenReturn(CompletableFuture.completedFuture(Java8.listOf("CCCCCCCCCC")));
        List<String> expected = new ArrayList<>(h.text(MessageKeys.BACKUP_GENERATED_FOR, "player", "Target",
                "codes", "[CCCCCCCCCC]"));
        expected.addAll(h.text(MessageKeys.BACKUP_FOOTER));
        assertEquals(expected, h.run(a, "backup", "Target"));
        verify(h.auth).sendBackupCodesToDiscord(ID, "Target", Java8.listOf("CCCCCCCCCC"));
        // A5.2.2 (changed): the target is told that new codes exist, never the codes themselves
        assertEquals(h.text(MessageKeys.BACKUP_ADMIN_GENERATED), h.drain(t), "the target is not shown the admin's codes");
    }

    // ------------------------------------------------------------------ tab completion

    @Test
    void tabCompletionNeverLeaksNamesAndIsNeverNull() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        Player a = h.player("Admin", true);
        Player hidden = h.player("Stealth", false);
        when(a.canSee(hidden)).thenReturn(false);
        ConsoleCommandSender c = h.console();

        // A7 (owner): the short names are offered; a long v3 name completes once the sender starts typing it
        assertEquals(Java8.listOf("enable", "disable", "backup", "status"), h.tab(p, ""));
        assertEquals(Java8.listOf("generateBackupCodes"), h.tab(p, "gen"));
        assertEquals(Java8.listOf("add", "addToVerifyList"), h.tab(a, "ad"), "short first");
        assertEquals(Java8.listOf("removeFromVerifyList", "removeFromCheck"), h.tab(a, "removeF"));
        assertEquals(Java8.listOf(), h.tab(p, "remove", ""), "non-admins never get player names");
        assertEquals(Java8.listOf(), h.tab(p, "backup", "S"));
        assertEquals(Java8.listOf(), h.tab(p));

        assertEquals(Java8.listOf("enable", "disable", "backup", "status", "add", "remove", "list", "release",
                "reload", "info", "untrust", "setup"), h.tab(a, ""), "A7: short names");
        assertEquals(Java8.listOf("remove", "release", "reload", "removeFromVerifyList", "removeFromCheck", "reloadConfig"),
                h.tab(a, "re"), "A7: short names first, then the long ones that match");
        assertEquals(Java8.listOf("Steve"), h.tab(a, "removeFromCheck", "st"));
        assertEquals(Java8.listOf("Steve"), h.tab(a, "remove", "st"), "hidden players are not offered");
        assertEquals(Java8.listOf(), h.tab(a, "list", ""));
        // A7 (changed): the only suggestion for the third argument of add is "code" (never a Discord id)
        assertEquals(Java8.listOf("code"), h.tab(a, "add", "Steve", ""), "Discord ids are never suggested");

        assertEquals(Java8.listOf("add", "remove", "list", "backup", "release", "reload", "info", "untrust", "setup"),
                h.tab(c, ""), "A7: short names on the console too");
        assertEquals(Java8.listOf("Steve"), h.tab(a, "untrust", "st"), "untrust takes a player name");
        assertEquals(Java8.listOf("Steve", "Stealth"), h.tab(c, "info", "ST"));
        assertNotNull(h.tab(c, "a", "b", "c", "d"));
    }

    @Test
    void turkishLocaleDoesNotBreakSubcommands() {
        Locale before = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            CommandHarness h = new CommandHarness();
            Player p = h.player("Steve", false);
            h.records.put(p.getUniqueId(), null, null);
            assertEquals(h.text(MessageKeys.LINK_CODE, "code", "x", "minutes", "5").size(), h.run(p, "LINK").size());
            assertTrue(h.links.pendingFor(p.getUniqueId()).isPresent(), "LINK must not become 'lınk'");
            assertEquals(Java8.listOf("enable"), h.tab(p, "EN"));
            assertEquals(Java8.listOf("disable"), h.tab(p, "DI"), "no dotless i under tr-TR");
        } finally {
            Locale.setDefault(before);
        }
    }

    // ------------------------------------------------------------------ hardening (spec A3)

    @Test
    void addRefusesTheLinkWhenTheTestDmFails() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        h.player("Target", false);
        h.gateway.setLookupResult(UserLookup.found("disco"));
        h.gateway.setDirectMessageResult(DeliveryResult.DMS_CLOSED);
        List<String> out = h.run(a, "add", "Target", ID);
        List<String> expected = new ArrayList<>(h.text(MessageKeys.ADMIN_ADD_CHECKING));
        expected.addAll(h.text(MessageKeys.ADMIN_ADD_DM_FAILED, "player", "Target", "discord_name", "disco",
                "reason", h.messages.get().plain(MessageKeys.REASON_DMS_CLOSED)));
        assertEquals(expected, out);
        verify(h.auth, never()).link(any(), anyString(), anyString());
    }

    @Test
    void untrustNeedsAdminAndAName() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player p = h.player("Steve", false);
        assertEquals(h.text(MessageKeys.GENERAL_NO_PERMISSION), h.run(p, "untrust", "Steve"));
        assertEquals(h.text(MessageKeys.GENERAL_USAGE, "usage",
                h.messages.get().plain(MessageKeys.USAGE_UNTRUST, "label", "discord2fa")), h.run(a, "untrust"));
        when(h.auth.untrust(p.getUniqueId())).thenReturn(CompletableFuture.completedFuture(true));
        assertEquals(h.text(MessageKeys.ADMIN_UNTRUST_SUCCESS, "player", "Steve"), h.run(a, "untrust", "Steve"));
        verify(h.auth).untrust(p.getUniqueId());
    }

    private static SetupDiagnostics diagnostics(SetupDiagnostics.StorageState state, ProxySetup proxy) {
        return new SetupDiagnostics() {
            @Override
            public String storageType() {
                return "YAML";
            }

            @Override
            public StorageState storageState() {
                return state;
            }

            @Override
            public List<String> hooks() {
                return Java8.listOf("AuthMe");
            }

            @Override
            public ProxySetup proxy() {
                return proxy;
            }
        };
    }

    private static boolean contains(List<String> out, List<String> lines) {
        return out.containsAll(lines);
    }

    @Test
    void setupFromTheConsoleNamesTheMissingTokenFirst() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.NO_TOKEN, "", "",
                GatewayStatus.CommandState.NOT_STARTED));
        h.main.setDiagnostics(diagnostics(SetupDiagnostics.StorageState.READY, ProxySetup.NONE));
        List<String> out = h.run(c, "setup");
        assertTrue(contains(out, h.text(MessageKeys.SETUP_BOT_NO_TOKEN)), out.toString());
        assertTrue(contains(out, h.text(MessageKeys.SETUP_INVITE_UNKNOWN)));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_DM_CONSOLE)));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_HOOKS, "hooks", "AuthMe")));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_PROXY_NONE)));
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_TOKEN)),
                out.subList(out.size() - 1, out.size()));
    }

    @Test
    void setupInGameSendsATestDmAndShowsTheInviteUrl() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        String app = "823456789012345678";
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.ONLINE, "D2FA Bot", app,
                GatewayStatus.CommandState.REGISTERED));
        h.main.setDiagnostics(diagnostics(SetupDiagnostics.StorageState.READY, ProxySetup.NONE));
        h.records.put(a.getUniqueId(), PlayerRecord.linked(a.getUniqueId(), "Admin", ID), null);
        List<String> out = h.run(a, "setup");
        assertTrue(contains(out, h.text(MessageKeys.SETUP_BOT_ONLINE, "bot", "D2FA Bot")), out.toString());
        assertTrue(contains(out, h.text(MessageKeys.SETUP_INVITE, "url",
                "https://discord.com/oauth2/authorize?client_id=" + app
                        + "&scope=bot%20applications.commands&permissions=0")));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_COMMAND_REGISTERED)));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_DM_SENT)));
        assertTrue(h.gateway.calls(io.github.eylexlive.discord2fa.testing.FakeGateway.Kind.DM).stream()
                .anyMatch(call -> call.target().equals(ID)), "the test DM went to the admin's own link");
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_DONE)),
                out.subList(out.size() - 1, out.size()));

        // the DM cannot reach the admin: no shared server → invite the bot
        h.gateway.setDirectMessageResult(DeliveryResult.NO_MUTUAL_GUILD);
        out = h.run(a, "setup");
        assertTrue(contains(out, h.text(MessageKeys.SETUP_DM_FAILED, "reason",
                h.messages.get().plain(MessageKeys.REASON_NO_MUTUAL_GUILD))), out.toString());
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_INVITE)),
                out.subList(out.size() - 1, out.size()));
    }

    @Test
    void setupReportsAnUnlinkedAdminStorageFailureAndAnUnacknowledgedProxy() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.ONLINE, "Bot", "823456789012345678",
                GatewayStatus.CommandState.REGISTERED));
        h.records.put(a.getUniqueId(), null, null);
        ProxySetup proxy = new ProxySetup(true, false, false, true, Java8.listOf("spigot.yml"), Java8.listOf());
        h.main.setDiagnostics(diagnostics(SetupDiagnostics.StorageState.FAILED, proxy));
        List<String> out = h.run(a, "setup");
        assertTrue(contains(out, h.text(MessageKeys.SETUP_DM_NOT_LINKED)), out.toString());
        assertTrue(contains(out, h.text(MessageKeys.SETUP_PROXY_DETECTED, "detail", proxy.describe())));
        assertTrue(contains(out, h.text(MessageKeys.SETUP_STORAGE, "type", "YAML", "state",
                h.messages.get().plain(MessageKeys.SETUP_STATE_FAILED))));
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_LINK)),
                out.subList(out.size() - 1, out.size()), "the first missing step wins");
        Player p = h.player("Steve", false);
        assertEquals(h.text(MessageKeys.GENERAL_NO_PERMISSION), h.run(p, "setup"));
    }

    /** RUNTIME-FINDINGS 2: staff are enrolled before their first join; spec 5.5 says add works for offline players. */
    @Test
    void addEnrolsAPlayerWhoNeverJoined() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        h.gateway.setLookupResult(UserLookup.found("disco"));

        // offline-mode server, no proxy: the name-derived UUID of exactly this spelling, with a note
        UUID offlineId = UUID.nameUUIDFromBytes("OfflinePlayer:Skyfal".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        OfflinePlayer fresh = mock(OfflinePlayer.class);
        when(fresh.hasPlayedBefore()).thenReturn(false);
        when(fresh.getUniqueId()).thenReturn(offlineId);
        when(h.server.getOfflinePlayer("Skyfal")).thenReturn(fresh);
        when(h.server.getOnlineMode()).thenReturn(false);
        when(h.auth.link(offlineId, "Skyfal", ID)).thenReturn(
                CompletableFuture.completedFuture(PlayerRecord.linked(offlineId, "Skyfal", ID)));
        List<String> out = h.run(c, "add", "Skyfal", ID);
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_NEVER_JOINED_OFFLINE, "player", "Skyfal")), out.toString());
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_SUCCESS, "player", "Skyfal", "discord_name", "disco",
                "discord", ID)));
        verify(h.auth).link(offlineId, "Skyfal", ID);

        // a Mojang UUID (version 4) is accepted on any server
        UUID mojang = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        OfflinePlayer premium = mock(OfflinePlayer.class);
        when(premium.hasPlayedBefore()).thenReturn(false);
        when(premium.getUniqueId()).thenReturn(mojang);
        when(h.server.getOfflinePlayer("Notch")).thenReturn(premium);
        when(h.server.getOnlineMode()).thenReturn(true);
        when(h.auth.link(mojang, "Notch", ID)).thenReturn(
                CompletableFuture.completedFuture(PlayerRecord.linked(mojang, "Notch", ID)));
        out = h.run(c, "add", "Notch", ID);
        assertTrue(out.containsAll(h.text(MessageKeys.ADMIN_ADD_NEVER_JOINED_ONLINE, "player", "Notch")), out.toString());
        verify(h.auth).link(mojang, "Notch", ID);

        // online mode but only an offline UUID came back (lookup failed): refused with the reason
        OfflinePlayer failed = mock(OfflinePlayer.class);
        when(failed.hasPlayedBefore()).thenReturn(false);
        when(failed.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes("OfflinePlayer:Who".getBytes()));
        when(h.server.getOfflinePlayer("Who")).thenReturn(failed);
        assertEquals(h.text(MessageKeys.ADMIN_ADD_UNRESOLVED, "player", "Who"), h.run(c, "add", "Who", ID));

        // a proxy backend in offline mode cannot know the forwarded UUID: refused too
        when(h.server.getOnlineMode()).thenReturn(false);
        h.main.setDiagnostics(new SetupDiagnostics() {
            @Override
            public String storageType() {
                return "YAML";
            }

            @Override
            public StorageState storageState() {
                return StorageState.READY;
            }

            @Override
            public List<String> hooks() {
                return Java8.listOf();
            }

            @Override
            public ProxySetup proxy() {
                return new ProxySetup(true, false, false, false, Java8.listOf("spigot.yml"), Java8.listOf());
            }
        });
        assertEquals(h.text(MessageKeys.ADMIN_ADD_UNRESOLVED, "player", "Who"), h.run(c, "add", "Who", ID));
        // other commands still need a player who has joined
        assertEquals(h.text(MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", "Skyfal"), h.run(c, "info", "Skyfal"));
    }

    /** v3: "disable" needs authentication-for-players.enabled like "enable" (v4 before A4 let unlink through). */
    @Test
    void disableNeedsSelfServiceLikeEnable() {
        CommandHarness h = new CommandHarness();
        h.settings.set(selfService(false));
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID), null);
        // A5.1.6: followed by who can do it instead
        List<String> disabled = keys(h, MessageKeys.LINK_DISABLED, MessageKeys.LINK_DISABLED_HINT);
        assertEquals(disabled, h.run(p, "disable"));
        assertEquals(disabled, h.run(p, "UNLINK"));
        assertEquals(disabled, h.run(p, "enable"));
        verify(h.auth, never()).requestUnlink(any());
    }
}
