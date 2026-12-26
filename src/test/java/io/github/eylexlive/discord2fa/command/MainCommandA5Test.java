package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.ProxySetup;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.GatewayStatus;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Amendment A5 behaviour of {@code /discord2fa}. */
class MainCommandA5Test {

    private static final String ID = "123456789012345678";

    static Settings selfService(boolean on) {
        Settings d = Settings.defaults();
        return new Settings(d.language(), d.serverName(), d.bot(), d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), new Settings.Linking(on, 5, 12), d.authMeHook(),
                d.discordSrvLinks(), d.notifications(), d.storage(), d.allowedCommands(), d.holdStyle(),
                d.checkForUpdates(), d.metrics(), d.fallbackChannelId(), d.bedrockPolicy(), d.proxyAcknowledged(),
                d.codeType(), d.generateNewCodeAlways(), d.whitelists());
    }

    // ------------------------------------------------------------------ A5.2.1

    @Test
    void addWithoutAnIdIssuesAnAdminCodeEvenWhileSelfServiceIsOff() {
        CommandHarness h = new CommandHarness();
        h.settings.set(selfService(false));
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        // A7.1.3 (changed): the link code is "addToVerifyList <player> code"; the bare form only prompts
        List<String> out = h.run(a, "addToVerifyList", "Target", "code");
        LinkRequests.Request code = h.links.pendingAdminFor(t.getUniqueId()).orElseThrow(AssertionError::new);
        assertTrue(code.admin());
        String shown = LinkRequests.display(code); // follow-up 22 Nov: XXXX-XXXX
        assertTrue(shown.matches("[ACDEFHJKMNPRTUVWXY3479]{4}-[ACDEFHJKMNPRTUVWXY3479]{4}"), shown);
        List<String> expected = new ArrayList<>(h.text(MessageKeys.ADMIN_CODE, "player", "Target", "code", shown,
                "hours", "12"));
        expected.addAll(h.text(MessageKeys.ADMIN_CODE_PASS_ON, "player", "Target", "code", shown,
                "hours", "12"));
        expected.addAll(h.text(MessageKeys.ADMIN_CODE_BEARER, "player", "Target")); // A7.2
        assertEquals(expected, out);
        assertTrue(String.join("\n", out).contains("/link code:" + shown), "a ready sentence");
        assertEquals(12 * 3_600_000L, code.expiresAtMillis() - h.clock.millis(), "own lifetime from the setting");
        verify(h.auth, never()).link(any(), anyString(), anyString());

        // a second code replaces the first; verifyList lists the waiting player (never the code)
        h.run(a, "add", "Target", "code");
        LinkRequests.Request second = h.links.pendingAdminFor(t.getUniqueId()).get();
        assertFalse(second.code().equals(code.code()));
        assertEquals(1, h.links.pendingAdmin().size());
        List<String> list = h.run(a, "verifyList");
        List<String> listExpected = new ArrayList<>(h.text(MessageKeys.ADMIN_LIST, "list", "Verify list empty."));
        listExpected.addAll(h.text(MessageKeys.ADMIN_LIST_PENDING, "list", "Target (12h)"));
        assertEquals(listExpected, list);
        assertFalse(String.join("\n", list).contains(second.code()));

        // removeFromVerifyList cancels it
        when(h.auth.unlink(t.getUniqueId())).thenReturn(CompletableFuture.completedFuture(false));
        assertEquals(h.text(MessageKeys.ADMIN_CODE_CANCELLED, "player", "Target"), h.run(a, "remove", "Target"));
        assertFalse(h.links.pendingAdminFor(t.getUniqueId()).isPresent());
    }

    /** A5.2.1: the code of a player who never joined (offline mode: no name lookup) can still be cancelled. */
    @Test
    void theCodeOfAPlayerWhoNeverJoinedCanBeCancelled() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        java.util.UUID ghost = java.util.UUID.randomUUID();
        h.links.createAdmin(ghost, "Ghost", Duration.ofHours(24));
        when(h.auth.unlink(ghost)).thenReturn(CompletableFuture.completedFuture(false));
        assertEquals(h.text(MessageKeys.ADMIN_CODE_CANCELLED, "player", "Ghost"), h.run(a, "removeFromVerifyList",
                "ghost"));
        assertTrue(h.links.pendingAdmin().isEmpty());
    }

    @Test
    void adminCodesAreNeverPrintedToTheConsole() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
        h.player("Target", false);
        assertEquals(h.text(MessageKeys.ADMIN_CODE_CONSOLE_REFUSED), h.run(c, "add", "Target", "code"));
        assertTrue(h.links.pendingAdmin().isEmpty());
    }

    @Test
    void anAlreadyLinkedPlayerIsNamedBeforeTheCode() {
        CommandHarness h = new CommandHarness();
        Player a = h.player("Admin", true);
        Player t = h.player("Target", false);
        h.records.put(t.getUniqueId(), PlayerRecord.linked(t.getUniqueId(), "Target", ID), null);
        List<String> out = h.run(a, "add", "Target", "code");
        assertEquals(h.text(MessageKeys.ADMIN_CODE_REPLACES_LINK, "player", "Target").get(0), out.get(0));
    }

    // ------------------------------------------------------------------ A5.2.2

    @Test
    void unusedCodesAreReplacedOnlyAfterConfirm() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID)
                .withBackupHashes(Java8.listOf("h1", "h2")), null);
        when(h.auth.hasFreshChallenge(p.getUniqueId())).thenReturn(true);
        assertEquals(h.text(MessageKeys.BACKUP_CONFIRM_REPLACE, "count", "2"), h.run(p, "generateBackupCodes"));
        verify(h.auth, never()).regenerateBackupCodes(any(), any());
        List<String> codes = Java8.listOf("ACDEF-HJKMN");
        when(h.auth.regenerateBackupCodes(p.getUniqueId(), "Steve")).thenReturn(CompletableFuture.completedFuture(codes));
        when(h.auth.sendBackupCodesToDiscord(ID, "Steve", codes))
                .thenReturn(CompletableFuture.completedFuture(DeliveryResult.SENT));
        List<String> out = h.run(p, "generateBackupCodes", "CONFIRM");
        List<String> expected = new ArrayList<>(h.text(MessageKeys.BACKUP_HEADER));
        expected.addAll(h.text(MessageKeys.BACKUP_LINE, "code", "ACDEF-HJKMN")); // plain bold text here
        expected.addAll(h.text(MessageKeys.BACKUP_FOOTER));
        expected.addAll(h.text(MessageKeys.BACKUP_SENT_TO_DISCORD));
        assertEquals(expected, out);
        verify(h.auth).sendBackupCodesToDiscord(eq(ID), eq("Steve"), eq(codes));
    }

    // ------------------------------------------------------------------ A5.1.6

    @Test
    void statusAndSetupNeverSuggestEnableWhileSelfServiceIsOff() {
        CommandHarness h = new CommandHarness();
        h.settings.set(selfService(false));
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), null, null);
        List<String> status = new ArrayList<>(h.text(MessageKeys.STATUS_HEADER));
        status.addAll(h.text(MessageKeys.STATUS_NOT_LINKED_ADMIN));
        assertEquals(status, h.run(p, "status"));

        Player a = h.player("Admin", true);
        h.records.put(a.getUniqueId(), null, null);
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.ONLINE, "Bot", "823456789012345678",
                GatewayStatus.CommandState.REGISTERED));
        List<String> setup = h.run(a, "setup");
        String last = setup.get(setup.size() - 1);
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_LINK_ADMIN))
                .get(0), last);
        assertFalse(last.contains("/discord2fa enable"));
    }

    @Test
    void setupShowsTheWarningsOfTheDiagnostics() {
        CommandHarness h = new CommandHarness();
        ConsoleCommandSender c = h.console();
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
                return Java8.listOf("DiscordSRV");
            }

            @Override
            public ProxySetup proxy() {
                return ProxySetup.NONE;
            }

            @Override
            public List<String> warnings() {
                return Java8.listOf("DiscordSRV links: DiscordSRV is disabled");
            }
        });
        List<String> out = h.run(c, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_WARNING, "warning",
                "DiscordSRV links: DiscordSRV is disabled")), out.toString());
    }

    @Test
    void heldLinkRequiredPlayerWhileSelfServiceIsOffHearsTheAdminText() {
        CommandHarness h = new CommandHarness();
        h.settings.set(selfService(false));
        Player p = h.player("Staff", false);
        when(h.auth.isHeld(p.getUniqueId())).thenReturn(true);
        when(h.auth.isAwaitingLink(p.getUniqueId())).thenReturn(true);
        assertEquals(h.text(MessageKeys.LINK_BLOCKED_COMMAND_ADMIN), h.run(p, "status"));
    }

    @Test
    void adminLinkCodeLifetimeSettingIsClamped() {
        assertEquals(Duration.ofHours(24), Settings.defaults().linking().adminCodeExpiry());
    }

    // ------------------------------------------------------------------ follow-up 22 Nov

    private static Player withUnusedCodes(CommandHarness h, String name) {
        Player p = h.player(name, false);
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), name, ID)
                .withBackupHashes(Java8.listOf("h1", "h2")), null);
        when(h.auth.hasFreshChallenge(p.getUniqueId())).thenReturn(true);
        List<String> codes = Java8.listOf("ACDEF-HJKMN");
        when(h.auth.regenerateBackupCodes(p.getUniqueId(), name)).thenReturn(CompletableFuture.completedFuture(codes));
        when(h.auth.sendBackupCodesToDiscord(any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(DeliveryResult.SENT));
        return p;
    }

    /** "confirm" without a prompt shown before is answered with the prompt (as if "confirm" was not typed). */
    @Test
    void confirmWithoutAPriorPromptOnlyShowsThePrompt() {
        CommandHarness h = new CommandHarness();
        Player p = withUnusedCodes(h, "Steve");
        List<String> prompt = h.text(MessageKeys.BACKUP_CONFIRM_REPLACE, "count", "2");
        assertEquals(prompt, h.run(p, "generateBackupCodes", "confirm"));
        verify(h.auth, never()).regenerateBackupCodes(any(), any());
        // the prompt was shown now: confirm within 60 s replaces, once
        h.clock.advance(Duration.ofSeconds(59));
        assertTrue(h.run(p, "generateBackupCodes", "confirm").containsAll(h.text(MessageKeys.BACKUP_HEADER)));
        verify(h.auth).regenerateBackupCodes(p.getUniqueId(), "Steve");
        assertEquals(prompt, h.run(p, "generateBackupCodes", "confirm"), "a prompt counts once");
        verify(h.auth).regenerateBackupCodes(p.getUniqueId(), "Steve");
    }

    @Test
    void aPromptOlderThanSixtySecondsDoesNotCount() {
        CommandHarness h = new CommandHarness();
        Player p = withUnusedCodes(h, "Steve");
        List<String> prompt = h.text(MessageKeys.BACKUP_CONFIRM_REPLACE, "count", "2");
        assertEquals(prompt, h.run(p, "generateBackupCodes"));
        h.clock.advance(Duration.ofSeconds(61));
        assertEquals(prompt, h.run(p, "generateBackupCodes", "confirm"));
        verify(h.auth, never()).regenerateBackupCodes(any(), any());
        assertEquals(60_000L, MainCommand.CONFIRM_WINDOW_MILLIS);
    }

    @Test
    void aPromptEndsWithTheConnectionAndBelongsToOnePlayer() {
        CommandHarness h = new CommandHarness();
        Player p = withUnusedCodes(h, "Steve");
        Player q = withUnusedCodes(h, "Alex");
        List<String> prompt = h.text(MessageKeys.BACKUP_CONFIRM_REPLACE, "count", "2");
        assertEquals(prompt, h.run(p, "generateBackupCodes"));
        assertEquals(prompt, h.run(q, "generateBackupCodes", "confirm"), "Steve's prompt does not count for Alex");
        h.main.onQuit(new org.bukkit.event.player.PlayerQuitEvent(p, "left"));
        assertEquals(prompt, h.run(p, "generateBackupCodes", "confirm"), "cleared on quit");
        verify(h.auth, never()).regenerateBackupCodes(any(), any());
    }

    @Test
    void withoutUnusedCodesThereIsNoPromptAndNoConfirmNeeded() {
        CommandHarness h = new CommandHarness();
        Player p = h.player("Steve", false);
        h.records.put(p.getUniqueId(), PlayerRecord.linked(p.getUniqueId(), "Steve", ID), null);
        when(h.auth.hasFreshChallenge(p.getUniqueId())).thenReturn(true);
        List<String> codes = Java8.listOf("ACDEF-HJKMN");
        when(h.auth.regenerateBackupCodes(p.getUniqueId(), "Steve")).thenReturn(CompletableFuture.completedFuture(codes));
        when(h.auth.sendBackupCodesToDiscord(any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(DeliveryResult.SENT));
        assertTrue(h.run(p, "generateBackupCodes").containsAll(h.text(MessageKeys.BACKUP_HEADER)));
        assertTrue(h.run(p, "generateBackupCodes", "confirm").containsAll(h.text(MessageKeys.BACKUP_HEADER)));
        verify(h.auth, org.mockito.Mockito.times(2)).regenerateBackupCodes(p.getUniqueId(), "Steve");
    }

    /** The admin.code line: only the code is click-to-copy (value = the shown code); plain bold otherwise. */
    @Test
    void theAdminCodeItselfIsClickToCopy() {
        CommandHarness h = new CommandHarness();
        io.github.eylexlive.discord2fa.config.Messages m = h.messages.get();
        String[] more = {"player", "Target", "hours", "24"};
        List<io.github.eylexlive.discord2fa.compat.Clickable.Part[]> lines =
                MainCommand.codeMessageParts(m, MessageKeys.ADMIN_CODE, "ACDE-FHJK", true, more);
        assertEquals(1, lines.size());
        io.github.eylexlive.discord2fa.compat.Clickable.Part[] parts = lines.get(0);
        int copies = 0;
        StringBuilder text = new StringBuilder();
        for (io.github.eylexlive.discord2fa.compat.Clickable.Part part : parts) {
            text.append(part.text());
            if (part.clickKind() != null) {
                assertEquals("copy", part.clickKind(), "never suggest_command on a code");
                assertEquals("ACDE-FHJK", part.clickValue());
                assertEquals("ACDE-FHJK", part.text());
                copies++;
            }
        }
        assertEquals(1, copies);
        assertEquals(m.lines(MessageKeys.ADMIN_CODE, "player", "Target", "code", "ACDE-FHJK", "hours", "24").get(0),
                text.toString(), "the clickable line reads exactly like the plain one");
        // no copy for this client: one plain part, the bold code from the text
        List<io.github.eylexlive.discord2fa.compat.Clickable.Part[]> plain =
                MainCommand.codeMessageParts(m, MessageKeys.ADMIN_CODE, "ACDE-FHJK", false, more);
        assertEquals(1, plain.get(0).length);
        assertEquals(null, plain.get(0)[0].clickKind());
        assertEquals(text.toString(), plain.get(0)[0].text());
    }

    /** The self-service code line: the code copies the code, the "/link code:" sentence copies the sentence. */
    @Test
    void theSelfServiceCodeLinesAreClickToCopy() {
        CommandHarness h = new CommandHarness();
        io.github.eylexlive.discord2fa.config.Messages m = h.messages.get();
        List<io.github.eylexlive.discord2fa.compat.Clickable.Part[]> lines =
                MainCommand.codeMessageParts(m, MessageKeys.LINK_CODE, "ACDEFH", true, "minutes", "5");
        List<String> expected = m.lines(MessageKeys.LINK_CODE, "code", "ACDEFH", "minutes", "5");
        assertEquals(expected.size(), lines.size());
        List<String> values = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            StringBuilder text = new StringBuilder();
            for (io.github.eylexlive.discord2fa.compat.Clickable.Part part : lines.get(i)) {
                text.append(part.text());
                if (part.clickKind() != null) {
                    assertEquals("copy", part.clickKind());
                    values.add(part.clickValue());
                }
            }
            assertEquals(expected.get(i), text.toString());
        }
        assertEquals(Java8.listOf("ACDEFH", "/link code:ACDEFH"), values);
        // the player sees the plain lines where copy is not possible (the harness client)
        Player p = h.player("Steve", false);
        List<String> out = h.run(p, "enable");
        String code = h.links.pendingFor(p.getUniqueId()).orElseThrow(AssertionError::new).code();
        assertTrue(code.matches("[ACDEFHJKMNPRTUVWXY3479]{6}"), code);
        assertEquals(m.lines(MessageKeys.LINK_CODE, "code", code, "minutes", "5"), out.subList(0, expected.size()));
    }
}
