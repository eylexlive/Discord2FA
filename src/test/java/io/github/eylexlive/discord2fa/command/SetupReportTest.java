package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.ProxySetup;
import io.github.eylexlive.discord2fa.discord.GatewayStatus;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FIX ux-config-docs-setup-false-ready, RUNTIME-FINDINGS 6 (seat result in setup) and
 * regressions-issue2-authme-redirect (AuthMe's login redirect in setup).
 */
class SetupReportTest {

    private static final String ID = "123456789012345678";

    private static SetupDiagnostics diagnostics(long spawned, long failed, String redirect) {
        return new SetupDiagnostics() {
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
                return ProxySetup.NONE;
            }

            @Override
            public long seatsSpawned() {
                return spawned;
            }

            @Override
            public long seatsFailed() {
                return failed;
            }

            @Override
            public String loginRedirect() {
                return redirect;
            }
        };
    }

    private static CommandHarness freshInstall(SetupDiagnostics d) {
        CommandHarness h = new CommandHarness();
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.ONLINE, "Bot", "823456789012345678",
                GatewayStatus.CommandState.REGISTERED));
        h.main.setDiagnostics(d);
        return h;
    }

    private static Settings with(Settings d, Settings.HoldStyle hold, boolean proxyAcknowledged) {
        return new Settings(d.language(), d.serverName(), d.bot(), d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), d.linking(), d.authMeHook(), d.discordSrvLinks(),
                d.notifications(), d.storage(), d.allowedCommands(), hold, d.checkForUpdates(), d.metrics(),
                d.fallbackChannelId(), d.bedrockPolicy(), proxyAcknowledged);
    }

    private static List<String> last(List<String> out) {
        return out.subList(out.size() - 1, out.size());
    }

    @Test
    void consoleWithoutAnyDmTestNeverSaysEverythingIsReady() {
        CommandHarness h = freshInstall(diagnostics(0, 0, ""));
        ConsoleCommandSender c = h.console();
        List<String> out = h.run(c, "setup");
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_TEST_IN_GAME)),
                last(out), out.toString());
    }

    /** 24 Nov: once the member search shows the bot is in a Discord server, no step says "invite the bot". */
    @Test
    void noInviteStepWhenTheBotIsAlreadyInAServer() {
        CommandHarness h = freshInstall(diagnostics(0, 0, ""));
        h.gateway.setReady(true);
        h.gateway.setSearchResult(new io.github.eylexlive.discord2fa.discord.MemberSearch(
                io.github.eylexlive.discord2fa.discord.MemberSearch.Status.OK,
                java.util.Collections.<io.github.eylexlive.discord2fa.discord.MemberSearch.Member>emptyList(), 3, ""));
        List<String> out = h.run(h.console(), "setup");
        String step = h.messages.get().plain(MessageKeys.SETUP_STEP_TEST_IN_GAME_JOINED);
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", step), last(out), out.toString());
        assertFalse(step.contains("invite"), step);

        Player a = h.player("Admin", true);
        h.records.put(a.getUniqueId(), null, null);
        h.settings.set(MainCommandA5Test.selfService(false));
        out = h.run(a, "setup");
        step = h.messages.get().plain(MessageKeys.SETUP_STEP_ADD_YOURSELF);
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", step), last(out), out.toString());
        assertFalse(step.contains("invite"), step);
        assertTrue(step.contains("/discord2fa add "), step);
    }

    @Test
    void unlinkedAdminIsToldToInviteTheBotFirst() {
        CommandHarness h = freshInstall(diagnostics(0, 0, ""));
        Player a = h.player("Admin", true);
        h.records.put(a.getUniqueId(), null, null);
        List<String> out = h.run(a, "setup");
        String step = h.messages.get().plain(MessageKeys.SETUP_STEP_LINK);
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", step), last(out));
        assertTrue(step.contains("invite the bot"), step);
        assertTrue(step.contains("/discord2fa add "), "A7 (owner): the short names are shown: " + step);
    }

    @Test
    void aLinkedAdminWithASentTestDmStillSeesDone() {
        CommandHarness h = freshInstall(diagnostics(2, 0, ""));
        Player a = h.player("Admin", true);
        h.records.put(a.getUniqueId(), PlayerRecord.linked(a.getUniqueId(), "Admin", ID), null);
        List<String> out = h.run(a, "setup");
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_DONE)),
                last(out), out.toString());
    }

    @Test
    void seatResultIsShown() {
        CommandHarness h = freshInstall(diagnostics(3, 1, ""));
        List<String> out = h.run(h.console(), "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_SEATS, "spawned", "3", "failed", "1")), out.toString());

        h.settings.set(with(h.settings.get(), Settings.HoldStyle.FREEZE, false));
        out = h.run(h.console(), "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_SEATS_OFF)), out.toString());
        assertFalse(out.containsAll(h.text(MessageKeys.SETUP_SEATS, "spawned", "3", "failed", "1")));
    }

    @Test
    void authMeLoginRedirectIsAMissingStepUntilAcknowledged() {
        CommandHarness h = freshInstall(diagnostics(0, 0, "lobby"));
        Player a = h.player("Admin", true);
        h.records.put(a.getUniqueId(), PlayerRecord.linked(a.getUniqueId(), "Admin", ID), null);
        List<String> out = h.run(a, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_LOGIN_REDIRECT, "server", "lobby")), out.toString());
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step",
                h.messages.get().plain(MessageKeys.SETUP_STEP_LOGIN_REDIRECT, "server", "lobby")), last(out));

        h.settings.set(with(h.settings.get(), Settings.HoldStyle.SIT, true));
        out = h.run(a, "setup");
        assertTrue(out.containsAll(h.text(MessageKeys.SETUP_LOGIN_REDIRECT, "server", "lobby")), out.toString());
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_DONE)),
                last(out));

        // no redirect: no line
        CommandHarness none = freshInstall(diagnostics(0, 0, ""));
        List<String> plain = none.run(none.console(), "setup");
        assertFalse(plain.containsAll(none.text(MessageKeys.SETUP_LOGIN_REDIRECT, "server", "")), plain.toString());
    }

    /** The console fallback step must not hide a real missing step found later (storage, redirect). */
    @Test
    void consoleStillNamesAStorageFailureAndAnAuthMeRedirect() {
        CommandHarness h = new CommandHarness();
        h.gateway.setStatus(new GatewayStatus(GatewayStatus.State.ONLINE, "Bot", "823456789012345678",
                GatewayStatus.CommandState.REGISTERED));
        h.main.setDiagnostics(new SetupDiagnostics() {
            @Override
            public String storageType() {
                return "YAML";
            }

            @Override
            public StorageState storageState() {
                return StorageState.FAILED;
            }

            @Override
            public List<String> hooks() {
                return Java8.listOf();
            }

            @Override
            public ProxySetup proxy() {
                return ProxySetup.NONE;
            }
        });
        List<String> out = h.run(h.console(), "setup");
        assertEquals(h.text(MessageKeys.SETUP_NEXT, "step", h.messages.get().plain(MessageKeys.SETUP_STEP_STORAGE)),
                last(out), out.toString());

        CommandHarness r = freshInstall(diagnostics(0, 0, "lobby"));
        out = r.run(r.console(), "setup");
        assertEquals(r.text(MessageKeys.SETUP_NEXT, "step",
                r.messages.get().plain(MessageKeys.SETUP_STEP_LOGIN_REDIRECT, "server", "lobby")), last(out),
                out.toString());
    }
}
