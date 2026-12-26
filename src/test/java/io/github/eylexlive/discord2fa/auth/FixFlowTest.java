package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.event.AuthFailEvent;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Regression tests of the fix phase (docs/v4-notes/FIX.md), one section per review finding. */
class FixFlowTest {

    // ------------------------------------------------------------------ threading-stale-connection-lockout

    /**
     * Another plugin kicks the player inside {@code PlayerJoinEvent} before our LOWEST handler runs; the quit fires
     * synchronously first. No state may be created for the gone player, or the name stays refused until restart.
     */
    @Test
    void aQuitBeforeOurJoinHandlerLeavesNoHeldConnection() {
        for (Settings.Mode mode : new Settings.Mode[] {Settings.Mode.BUTTON, Settings.Mode.CODE}) {
            AuthHarness h = new AuthHarness();
            h.spec.mode = mode;
            h.apply();
            TestPlayer p = h.player("Staff");
            h.link(p);
            assertTrue(p.preLogin().allowed());
            p.online.set(false);
            h.auth.onQuit(p.player);
            h.auth.onJoin(p.player);
            h.scheduler.runPending();
            h.seconds(2);
            assertFalse(h.sessions.isHeld(p.id), mode + ": no session for a gone player");
            assertTrue(h.calls(FakeGateway.Kind.APPROVAL).isEmpty() && h.calls(FakeGateway.Kind.CODE).isEmpty(),
                    mode + ": no DM for a gone player");
            assertTrue(h.samePlayerAgain(p).preLogin().allowed(), mode + ": the owner can log in again");
        }
    }

    /** Fail-safe for the join guard: if {@code isOnline()} were false only during the join event, hold a tick later. */
    @Test
    void aPlayerReportedOfflineDuringTheJoinEventIsHeldOneTickLaterIfOnline() {
        AuthHarness h = new AuthHarness();
        TestPlayer p = h.player("Staff");
        h.link(p);
        assertTrue(p.preLogin().allowed());
        p.online.set(false);
        h.auth.onJoin(p.player);
        p.online.set(true);
        h.scheduler.tick(1);
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "held one tick later");
    }

    /** Defence in depth: a missed quit (the player is gone, the connection is still there) heals within a second. */
    @Test
    void aMissedQuitIsCleanedUpByTheTimer() {
        AuthHarness h = new AuthHarness();
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Staff");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        p.online.set(false); // no onQuit call: the quit event was missed
        h.seconds(2);
        assertFalse(h.sessions.isHeld(p.id), "the timer ran the quit cleanup");
        String sent = h.calls(FakeGateway.Kind.CODE).get(0).sessionId();
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> sent.equals(c.sessionId())),
                "the DM was resolved");
        assertTrue(h.samePlayerAgain(p).preLogin().allowed(), "the owner can log in again");
        assertTrue(p.messages.stream().noneMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_TIMEOUT_KICK + "]")));
    }

    // ------------------------------------------------------------------ security-attempt-exhaustion-lockout

    private static TestPlayer as(AuthHarness h, TestPlayer victim, String ip) {
        TestPlayer a = h.samePlayerAgain(victim);
        a.ip = ip;
        return a;
    }

    /** A stranger types 5 wrong codes: punished once (on-fail-commands with %player% and %ip%), then kicked. */
    private static void exhaust(AuthHarness h, TestPlayer staff) {
        TestPlayer attacker = as(h, staff, "198.51.100.9");
        attacker.join();
        for (int i = 0; i < 5; i++) {
            h.clock.advance(Duration.ofSeconds(1));
            attacker.auth("000000");
        }
        assertTrue(attacker.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertEquals(AuthHarness.list("tempban Staff 20m", "ban-ip 198.51.100.9"), h.consoleCommands);
        assertEquals(1, h.events(AuthFailEvent.class).size());
    }

    private static AuthHarness exhaustionHarness(Settings.Mode mode) {
        AuthHarness h = new AuthHarness();
        h.spec.mode = mode;
        h.spec.onFailCommands = AuthHarness.list("tempban %player% 20m", "ban-ip %ip%");
        h.spec.adminIds = AuthHarness.list(AuthHarness.ADMIN_ID);
        h.apply();
        return h;
    }

    private static long exhaustedNotices(AuthHarness h) {
        return h.calls(FakeGateway.Kind.ADMIN).stream()
                .filter(c -> c.text().startsWith("[" + MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED + "]")).count();
    }

    @Test
    void aStrangersExhaustionDoesNotLockTheOwnerOutOfDiscordApproval() {
        for (Settings.Mode mode : Settings.Mode.values()) {
            AuthHarness h = exhaustionHarness(mode);
            TestPlayer staff = h.player("Staff");
            h.link(staff);
            exhaust(h, staff);
            int dmsBefore = h.calls(FakeGateway.Kind.APPROVAL).size() + h.calls(FakeGateway.Kind.CODE).size();
            h.clock.advance(Duration.ofMinutes(5));
            TestPlayer owner = as(h, staff, AuthHarness.IP);
            owner.join();
            assertFalse(owner.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK), mode + ": not kicked at begin");
            assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE), mode + ": held");
            assertNull(h.sessions.byPlayer(staff.id).get().code(), mode + ": no code to guess while locked");
            assertEquals(1, h.sessions.byPlayer(staff.id).get().attemptsLeft(), mode + ": one attempt");
            assertTrue(owner.got(MessageKeys.CHALLENGE_START_LOCKED), mode + ": told why");
            assertEquals(dmsBefore + 1, h.calls(FakeGateway.Kind.APPROVAL).size() + h.calls(FakeGateway.Kind.CODE).size(),
                    mode + ": one new DM");
            assertEquals(h.sessionIdOf(owner), h.calls(FakeGateway.Kind.APPROVAL)
                    .get(h.calls(FakeGateway.Kind.APPROVAL).size() - 1).sessionId(), mode + ": with an Approve button");
            assertEquals(2, h.consoleCommands.size(), mode + ": no second punishment for a connection that typed nothing");
            assertEquals(1, exhaustedNotices(h), mode + ": no second admin notice");
            assertEquals(1, h.events(AuthFailEvent.class).size(), mode + ": no second fail event");
            assertTrue(h.gateway.click(ButtonIds.Action.APPROVE, h.sessionIdOf(owner), AuthHarness.DISCORD_ID).accepted());
            h.scheduler.runPending();
            assertFalse(h.sessions.isHeld(staff.id), mode + ": Approve releases the owner");
            assertEquals(0, h.storage.peek(staff.id).get().failedAttempts(), mode + ": success resets the window");
        }
    }

    @Test
    void anAttackersRejoinGetsOneGuessAndNoSecondPunishment() {
        AuthHarness h = exhaustionHarness(Settings.Mode.CODE);
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        exhaust(h, staff);
        TestPlayer again = as(h, staff, "198.51.100.9");
        again.join();
        assertTrue(h.sessions.isHeld(staff.id), "held, locked");
        assertNull(h.sessions.byPlayer(staff.id).get().code());
        again.auth("000000");
        assertTrue(again.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertEquals(2, h.consoleCommands.size(), "on-fail-commands run once per exhausted window, not per join");
        assertEquals(1, exhaustedNotices(h));
        assertEquals(1, h.events(AuthFailEvent.class).size());
        // after the window: a normal challenge with every attempt again
        h.clock.advance(Duration.ofMinutes(31));
        TestPlayer later = as(h, staff, AuthHarness.IP);
        later.join();
        assertEquals(5, h.sessions.byPlayer(staff.id).get().attemptsLeft());
        assertTrue(h.sessions.byPlayer(staff.id).get().code() != null, "code mode again");
    }

    @Test
    void aBackupCodeStillPassesALockedChallenge() {
        AuthHarness h = exhaustionHarness(Settings.Mode.BUTTON);
        TestPlayer staff = h.player("Staff");
        h.store(io.github.eylexlive.discord2fa.storage.PlayerRecord.linked(staff.id, staff.name, AuthHarness.DISCORD_ID)
                .withBackupHashes(io.github.eylexlive.discord2fa.core.Java8.listOf(
                        io.github.eylexlive.discord2fa.core.Hashing.hashBackupCode("ABCDEFGHJK"))));
        exhaust(h, staff);
        TestPlayer owner = as(h, staff, AuthHarness.IP);
        owner.join();
        owner.auth("ABCDEFGHJK");
        assertFalse(h.sessions.isHeld(staff.id), "the backup code releases");
    }

    /** %ip% in on-fail-commands follows the same public-address rule as on-deny-commands. */
    @Test
    void onFailCommandsSkipIpCommandsForASharedAddress() {
        AuthHarness h = exhaustionHarness(Settings.Mode.CODE);
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        TestPlayer local = as(h, staff, "127.0.0.1");
        local.join();
        for (int i = 0; i < 5; i++) {
            local.auth("000000");
        }
        assertEquals(AuthHarness.list("tempban Staff 20m"), h.consoleCommands);
    }

    // ------------------------------------------------------------------ security-dm-flood-hit-and-run

    private static final String ATTACKER = "198.51.100.9";

    /** Join/quit in a loop from one address: the owner's DMs are capped, the owner elsewhere still gets his DM. */
    @Test
    void hitAndRunFromOneAddressIsCappedButTheOwnerElsewhereStillGetsHisDm() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        int refused = 0;
        for (int i = 0; i < 12; i++) {
            TestPlayer a = as(h, staff, ATTACKER);
            if (a.join().allowed()) {
                a.quit();
            } else {
                refused++;
                assertTrue(a.preLogin().kickMessage().startsWith("[" + MessageKeys.LOGIN_TOO_MANY_REQUESTS + "]"));
            }
            h.clock.advance(Duration.ofSeconds(2));
        }
        int attackerDms = h.calls(FakeGateway.Kind.APPROVAL).size();
        assertEquals(io.github.eylexlive.discord2fa.core.AddressGuard.MAX_REQUESTS, attackerDms, "capped");
        assertEquals(12 - attackerDms, refused);
        TestPlayer owner = as(h, staff, AuthHarness.IP);
        assertTrue(owner.join().allowed(), "another address is never affected");
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE));
        assertEquals(attackerDms + 1, h.calls(FakeGateway.Kind.APPROVAL).size());
    }

    /** The locked-challenge loop (join, one wrong guess, kicked) is capped the same way. */
    @Test
    void aLockedRejoinLoopIsCappedToo() {
        AuthHarness h = exhaustionHarness(Settings.Mode.BUTTON);
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        exhaust(h, staff); // one DM from ATTACKER
        int allowed = 0;
        for (int i = 0; i < 10; i++) {
            TestPlayer again = as(h, staff, ATTACKER);
            if (again.join().allowed()) {
                allowed++;
                again.auth("000000");
                assertTrue(again.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
            }
            h.clock.advance(Duration.ofSeconds(2));
        }
        assertEquals(io.github.eylexlive.discord2fa.core.AddressGuard.MAX_REQUESTS - 1, allowed);
        assertEquals(io.github.eylexlive.discord2fa.core.AddressGuard.MAX_REQUESTS,
                h.calls(FakeGateway.Kind.APPROVAL).size());
    }

    /** The cap ends when the window has passed, and a success from that address clears the count. */
    @Test
    void theCapEndsAfterTheWindowAndASuccessClearsIt() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        for (int i = 0; i < io.github.eylexlive.discord2fa.core.AddressGuard.MAX_REQUESTS; i++) {
            TestPlayer a = as(h, staff, ATTACKER);
            a.join();
            a.quit();
        }
        assertFalse(as(h, staff, ATTACKER).preLogin().allowed());
        h.clock.advance(Duration.ofMinutes(11));
        TestPlayer back = as(h, staff, ATTACKER);
        assertTrue(back.join().allowed(), "the window has passed");
        assertTrue(h.gateway.click(ButtonIds.Action.APPROVE, h.sessionIdOf(back), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(staff.id));
        back.quit();
        for (int i = 0; i < io.github.eylexlive.discord2fa.core.AddressGuard.MAX_REQUESTS; i++) {
            TestPlayer a = as(h, staff, ATTACKER);
            assertTrue(a.join().allowed(), "the success cleared the count");
            a.quit();
        }
    }

    /** Shared (non-public) addresses are never refused: the owner behind the same proxy address would be refused too. */
    @Test
    void aSharedAddressIsNeverCapped() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        for (int i = 0; i < 10; i++) {
            TestPlayer a = as(h, staff, "127.0.0.1");
            assertTrue(a.join().allowed());
            a.quit();
        }
    }

    // ------------------------------------------------------------------ security-concurrent-hold-lockout

    /** After Deny the denied public address is refused for that name; the owner elsewhere gets in; it ends. */
    @Test
    void aDeniedPublicAddressIsRefusedForTheNameWhileTheOwnerGetsIn() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        TestPlayer attacker = as(h, staff, "198.51.100.66");
        attacker.join();
        assertTrue(h.gateway.click(ButtonIds.Action.DENY, h.sessionIdOf(attacker), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        AuthService.PreLoginResult again = as(h, staff, "198.51.100.66").preLogin();
        assertFalse(again.allowed(), "the denied address is refused");
        assertTrue(again.kickMessage().startsWith("[" + MessageKeys.LOGIN_RECENTLY_DENIED + "]"));
        assertFalse(as(h, h.player("staff"), "198.51.100.66").preLogin().allowed(), "case-insensitive");
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size(), "no second DM");
        TestPlayer owner = as(h, staff, AuthHarness.IP);
        assertTrue(owner.join().allowed());
        owner.quit();
        assertTrue(as(h, h.player("Other"), "198.51.100.66").preLogin().allowed(), "other names are not affected");
        h.clock.advance(Duration.ofMinutes(11));
        assertTrue(as(h, staff, "198.51.100.66").preLogin().allowed(), "the cooldown ends");
    }

    /** {@code /discord2fa untrust} lets an owner who pressed Deny by mistake back in at once. */
    @Test
    void untrustClearsTheDenyCooldown() throws Exception {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        h.gateway.click(ButtonIds.Action.DENY, h.sessionIdOf(staff), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertFalse(h.samePlayerAgain(staff).preLogin().allowed());
        h.auth.untrust(staff.id).get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(h.samePlayerAgain(staff).preLogin().allowed());
    }

    @Test
    void aPrivateAddressIsNeverCooledDownAndATimeoutNeverCoolsDown() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        TestPlayer local = as(h, staff, "10.0.0.5");
        local.join();
        h.gateway.click(ButtonIds.Action.DENY, h.sessionIdOf(local), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertTrue(as(h, staff, "10.0.0.5").preLogin().allowed(), "private address: never refused");
        TestPlayer slow = as(h, staff, AuthHarness.IP);
        slow.join();
        h.seconds(61);
        assertTrue(slow.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertTrue(as(h, staff, AuthHarness.IP).preLogin().allowed(), "a timeout never cools down");
    }

    // ------------------------------------------------------------------ security-backup-codes-mint-after-trust (DMs)

    /** A repeated backup / unlink request while a confirmation is pending sends no second DM. */
    @Test
    void aPendingConfirmationIsNotSentTwice() {
        AuthHarness h = new AuthHarness();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        h.gateway.click(ButtonIds.Action.APPROVE, h.sessionIdOf(staff), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        staff.quit();
        TestPlayer trusted = h.samePlayerAgain(staff);
        trusted.join();
        assertTrue(trusted.got(MessageKeys.LOGIN_TRUSTED_IP));
        int before = h.calls(FakeGateway.Kind.APPROVAL).size();
        h.auth.requestBackupConfirmation(trusted.player, () -> { });
        h.scheduler.runPending();
        h.auth.requestBackupConfirmation(trusted.player, () -> { });
        h.scheduler.runPending();
        h.auth.requestUnlink(trusted.player);
        h.scheduler.runPending();
        assertEquals(before + 1, h.calls(FakeGateway.Kind.APPROVAL).size(), "one confirmation DM");
        assertEquals(2, trusted.count(MessageKeys.BACKUP_CONFIRM_SENT));
        assertTrue(trusted.got(MessageKeys.GENERAL_CONFIRMATION_PENDING));
    }
    // ------------------------------------------------------------------ ux-config-docs-link-required-dead-end

    /** Self-service off: the required player is still held (fail closed) but told an administrator links him. */
    @Test
    void requiredWithoutLinkAndSelfServiceOffPointsToAnAdmin() {
        AuthHarness h = new AuthHarness();
        h.spec.selfService = false;
        h.spec.linkMinutes = 1;
        h.apply();
        TestPlayer p = h.player("Mod");
        p.permissions.add(AuthService.PERMISSION_REQUIRED);
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.LINK_REQUIRED), "the hold stays");
        assertFalse(p.got(MessageKeys.LINK_REQUIRED), "no 'type /discord2fa link' when players cannot link");
        assertTrue(p.got(MessageKeys.LINK_REQUIRED_ADMIN));
        h.seconds(61);
        assertTrue(p.kickedWith(MessageKeys.LINK_REQUIRED_KICK_ADMIN), p.messages.toString());
        assertFalse(p.kickedWith(MessageKeys.LINK_REQUIRED_KICK));
    }

    /** Bot offline: the player keeps the normal text (the code works once the bot is back) plus a bot-offline note. */
    @Test
    void requiredWithoutLinkWhileBotOfflineSaysSo() {
        // A7.3: the pre-A7 self-enrolment of required players, reachable through LinkPolicy decision point (a)
        io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(false, true);
        try {
            AuthHarness h = new AuthHarness();
            h.gateway.setReady(false);
            TestPlayer p = h.player("Mod");
            p.permissions.add(AuthService.PERMISSION_REQUIRED);
            p.join();
            assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.LINK_REQUIRED));
            assertTrue(p.got(MessageKeys.LINK_REQUIRED));
            assertTrue(p.got(MessageKeys.LINK_BOT_OFFLINE));
    
            AuthHarness online = new AuthHarness();
            TestPlayer q = online.player("Mod");
            q.permissions.add(AuthService.PERMISSION_REQUIRED);
            q.join();
            assertFalse(q.got(MessageKeys.LINK_BOT_OFFLINE), "no note while the bot is online");
        } finally {
            io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(true, true);
        }
    }
    // ------------------------------------------------------------------ ux-config-docs-bypass-wildcard

    /** A linked or required player let in by discord2fa.bypass is logged (a wildcard grant may include it). */
    @Test
    void aLinkedPlayerSkippingTheCheckThroughBypassIsLogged() {
        AuthHarness h = new AuthHarness();
        TestPlayer p = h.player("Staff");
        h.link(p);
        p.permissions.add(AuthService.PERMISSION_BYPASS);
        p.permissions.add(AuthService.PERMISSION_REQUIRED);
        p.join();
        assertFalse(h.sessions.isHeld(p.id), "bypass still lets the player in (unchanged contract)");
        assertTrue(h.logged(java.util.logging.Level.INFO, "discord2fa.bypass"), "the skip is visible in the console");

        AuthHarness plain = new AuthHarness();
        TestPlayer q = plain.player("Guest");
        q.permissions.add(AuthService.PERMISSION_BYPASS);
        q.join();
        assertFalse(plain.logged(java.util.logging.Level.INFO, "discord2fa.bypass"), "no line for unlinked players");
    }
}
