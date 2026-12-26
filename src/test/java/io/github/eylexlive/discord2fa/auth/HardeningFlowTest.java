package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hardening phase (spec Amendment A3): connection-bound approvals (A3.1), fallback channel and link-time test DM
 * (A3.3), trusted IP per group (A3.4), Bedrock policy (A3.5), approval message and deny (A3.7), salted backup codes
 * (A3.9). The attacker model of A3.1: an offline-mode server, the attacker knows a staff member's name and
 * password and joins at the moment the real staff member is being challenged or has just approved.
 */
class HardeningFlowTest {

    private static final String ATTACKER_IP = "198.51.100.66";

    private final AuthHarness h = new AuthHarness();

    private ButtonResponse click(ButtonIds.Action action, String sessionId, String clicker) {
        return h.gateway.click(action, sessionId, clicker);
    }

    private TestPlayer attackerAs(TestPlayer victim) {
        TestPlayer a = h.samePlayerAgain(victim);
        a.ip = ATTACKER_IP;
        return a;
    }

    // ------------------------------------------------------------------ A3.1 connection binding

    @Test
    void concurrentSameNameJoinIsRefusedWhileTheChallengeIsPendingOrJustApproved() {
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        String session = h.sessionIdOf(staff);
        long token = h.records.get(staff.id).get().token();

        TestPlayer attacker = attackerAs(staff);
        AuthService.PreLoginResult refused = attacker.preLogin();
        assertFalse(refused.allowed(), "a second connection never replaces a pending challenge");
        assertTrue(refused.kickMessage().startsWith("[" + MessageKeys.LOGIN_CONCURRENT_PENDING + "]"));
        assertEquals(token, h.records.get(staff.id).get().token(), "the refused pre-login left the cache alone");
        assertEquals(session, h.sessionIdOf(staff));

        // offline mode: every spelling of the name has its own UUID, the name decides
        TestPlayer otherCase = h.player("sTAFF");
        assertNotEquals(staff.id, otherCase.id);
        assertFalse(otherCase.preLogin().allowed(), "case variant of the name is refused too");

        // "has just approved": the click resolved the session, the release has not run on the server thread yet
        assertTrue(click(ButtonIds.Action.APPROVE, session, AuthHarness.DISCORD_ID).accepted());
        assertFalse(attacker.preLogin().allowed(), "approved but not yet released: still refused");
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(staff.id));
        assertTrue(attacker.preLogin().allowed(), "after the release the name is free again (vanilla kicks the old one)");
    }

    @Test
    void anApprovalThatRacesAReconnectNeverReleasesTheNewConnection() {
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        String session = h.sessionIdOf(staff);
        assertTrue(click(ButtonIds.Action.APPROVE, session, AuthHarness.DISCORD_ID).accepted());
        // before the release runs on the server thread: the staff connection drops and the attacker joins
        staff.online.set(false);
        h.auth.onQuit(staff.player);
        TestPlayer attacker = attackerAs(staff);
        assertTrue(attacker.preLogin().allowed());
        h.auth.onJoin(attacker.player);
        h.scheduler.runPending();

        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE), "the attacker is held");
        assertNotEquals(session, h.sessionIdOf(attacker), "the attacker has its own session and DM");
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty(), "nothing was released");
        assertFalse(attacker.got(MessageKeys.CHALLENGE_APPROVED));
        PlayerRecord stored = h.storage.peek(staff.id).get();
        assertFalse(stored.isIpTrusted(h.ipHash(ATTACKER_IP), h.clock.millis()), "no trust for the attacker's address");
        // the attacker's own DM shows a new IP
        List<FakeGateway.Call> dms = h.calls(FakeGateway.Kind.APPROVAL);
        assertTrue(dms.get(dms.size() - 1).text().contains("st=[" + MessageKeys.DISCORD_IP_NEW + "]"));
    }

    @Test
    void theTrustedIpGrantIsTheChallengedConnectionsAddress() {
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        assertTrue(click(ButtonIds.Action.APPROVE, h.sessionIdOf(staff), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        PlayerRecord stored = h.storage.peek(staff.id).get();
        assertEquals(h.ipHash(AuthHarness.IP), stored.ipHash());
        assertTrue(stored.isIpTrusted(h.ipHash(AuthHarness.IP), h.clock.millis()));
        staff.quit();

        TestPlayer attacker = attackerAs(staff);
        attacker.join();
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE), "another address is challenged");
        assertFalse(attacker.got(MessageKeys.LOGIN_TRUSTED_IP));
    }

    @Test
    void anApprovalIsNotAppliedWhenTheConnectionsAddressChanged() {
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        String session = h.sessionIdOf(staff);
        staff.ip = ATTACKER_IP; // the connection no longer has the address that was challenged
        assertTrue(click(ButtonIds.Action.APPROVE, session, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(staff.kickedWith(MessageKeys.LOGIN_STORAGE_UNAVAILABLE), "fail closed: kicked, not released");
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
        assertNull(h.storage.peek(staff.id).get().ipHash(), "no trusted IP stored");
        assertTrue(h.logged(Level.SEVERE, "does not belong to the connection"));
    }

    @Test
    void everySessionCarriesItsConnectionsNonce() {
        h.spec.trustedIp = false;
        h.apply();
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        AuthSession first = h.sessions.byPlayer(staff.id).get();
        assertNotNull(first.connectionId());
        assertTrue(click(ButtonIds.Action.APPROVE, first.id(), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        staff.quit();
        TestPlayer again = h.samePlayerAgain(staff);
        again.join();
        AuthSession second = h.sessions.byPlayer(staff.id).get();
        assertNotNull(second.connectionId());
        assertNotEquals(first.connectionId(), second.connectionId(), "a fresh nonce per join");
        assertFalse(second.isBoundTo(first.connectionId()));
    }

    @Test
    void twoPreLoginsFromDifferentAddressesStillBindTheChallengeToTheJoiningConnection() {
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        assertTrue(staff.preLogin().allowed());
        TestPlayer attacker = attackerAs(staff);
        assertTrue(attacker.preLogin().allowed(), "both pass while nobody is held yet");
        h.auth.onJoin(staff.player); // the cache entry is the attacker's pre-login now
        h.scheduler.runPending();
        assertTrue(h.logged(Level.WARNING, "passed the pre-login from different addresses"));
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE));
        assertTrue(click(ButtonIds.Action.APPROVE, h.sessionIdOf(staff), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertEquals(h.ipHash(AuthHarness.IP), h.storage.peek(staff.id).get().ipHash(),
                "trust goes to the joined connection's own address, not to the other pre-login");
    }

    @Test
    void anAwaitingLoginPluginHolderDoesNotBlockTheName() {
        h.auth.setLoginPluginActive(true);
        TestPlayer staff = h.player("Staff");
        h.link(staff);
        staff.join();
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.AWAITING_LOGIN_PLUGIN));
        // nobody has proven anything yet: refusing here would let a name-only attacker lock the owner out
        assertTrue(attackerAs(staff).preLogin().allowed());
    }

    @Test
    void aLinkRequiredHolderBlocksTheNameOnlyAfterTheLoginPlugin() {
        TestPlayer staff = h.player("Staff");
        staff.permissions.add("discord2fa.required");
        staff.join();
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.LINK_REQUIRED));
        assertTrue(attackerAs(staff).preLogin().allowed(),
                "no login plugin: the holder proved nothing and has no Deny button, so a name-only lock-out is avoided");
        staff.quit();

        h.auth.setLoginPluginActive(true);
        TestPlayer withAuthMe = h.player("Staff2");
        withAuthMe.permissions.add("discord2fa.required");
        withAuthMe.join();
        h.auth.onLoginPluginLogin(withAuthMe.player); // passed the AuthMe password
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS); // A5.1.5: the Discord step starts 2 ticks later
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(withAuthMe.id, AuthSession.Kind.LINK_REQUIRED));
        assertFalse(attackerAs(withAuthMe).preLogin().allowed(), "after the password step the name is held");
    }

    // ------------------------------------------------------------------ A3.4 trusted IP per group

    @Test
    void alwaysAskIgnoresTheTrustedIpAndStoresTheAddressAsKnownOnly() {
        TestPlayer staff = h.player("Staff");
        staff.permissions.add("discord2fa.alwaysask");
        h.store(PlayerRecord.linked(staff.id, staff.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + Duration.ofHours(5).toMillis()));
        staff.join();
        assertTrue(h.sessions.isHeldAs(staff.id, AuthSession.Kind.CHALLENGE), "trusted IP does not apply");
        assertFalse(staff.got(MessageKeys.LOGIN_TRUSTED_IP));
        assertTrue(h.calls(FakeGateway.Kind.APPROVAL).get(0).text().contains("st=[" + MessageKeys.DISCORD_IP_KNOWN + "]"));
        assertTrue(click(ButtonIds.Action.APPROVE, h.sessionIdOf(staff), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        PlayerRecord stored = h.storage.peek(staff.id).get();
        assertEquals(h.ipHash(AuthHarness.IP), stored.ipHash(), "remembered for the new-IP flag");
        assertFalse(stored.isIpTrusted(h.ipHash(AuthHarness.IP), h.clock.millis()), "but never trusted");
        assertTrue(h.auth.shouldChallenge(staff.player));
    }

    @Test
    void untrustRemovesTheGrantAndTheNextLoginIsChallenged() {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + Duration.ofHours(5).toMillis()));
        p.join();
        assertTrue(p.got(MessageKeys.LOGIN_TRUSTED_IP));
        assertTrue(h.auth.untrust(p.id).join());
        assertNull(h.storage.peek(p.id).get().ipHash());
        assertNull(h.records.get(p.id).get().record().ipHash(), "cache mirrored");
        assertFalse(h.auth.untrust(p.id).join(), "nothing left to remove");
        p.quit();
        h.samePlayerAgain(p).join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
    }

    @Test
    void unlinkRemovesTheTrustedIp() {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + Duration.ofHours(5).toMillis()));
        assertTrue(h.auth.unlink(p.id).join());
        assertFalse(h.storage.peek(p.id).isPresent() && h.storage.peek(p.id).get().ipHash() != null);
    }

    // ------------------------------------------------------------------ A3.7 message and deny

    @Test
    void theApprovalMessageCarriesTimeAndTheNewIpFlag() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String text = h.calls(FakeGateway.Kind.APPROVAL).get(0).text();
        assertTrue(text.contains("p=Steve"));
        assertTrue(text.contains("ip=203.0.x.x"), "masked IP only");
        assertFalse(text.contains(AuthHarness.IP));
        assertTrue(text.contains("st=[" + MessageKeys.DISCORD_IP_NEW + "]"));
        assertTrue(text.matches("(?s).*t=\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} .*"), text);
    }

    @Test
    void denyRunsTheDenyCommandsClearsTrustAndNotifiesAdmins() {
        h.spec.onDenyCommands = Java8.listOf("ban-ip %ip% denied", "/say %player% denied");
        // 203.0.113.7 is a public documentation address; loopback/private ones are refused (see below)
        h.spec.adminIds = Java8.listOf(AuthHarness.ADMIN_ID);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash("192.0.2.1"), h.clock.millis() + Duration.ofHours(5).toMillis()));
        p.join();
        assertTrue(click(ButtonIds.Action.DENY, h.sessionIdOf(p), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(h.consoleCommands.contains("ban-ip " + AuthHarness.IP + " denied"), h.consoleCommands.toString());
        assertTrue(h.consoleCommands.contains("say Steve denied"));
        assertNull(h.storage.peek(p.id).get().ipHash(), "every trusted IP of the player is gone");
        assertTrue(h.calls(FakeGateway.Kind.ADMIN).stream()
                .anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_ADMIN_DENIED + "]")));
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_DENIED_KICK));
        assertFalse(h.logs.stream().anyMatch(r -> r.getMessage() != null && r.getMessage().contains(AuthHarness.IP)),
                "the clear IP is never logged");
    }

    @Test
    void aDenyAfterThePlayerLeftSkipsOnlyTheCommandsThatNeedTheAddress() {
        h.spec.onDenyCommands = Java8.listOf("ban-ip %ip% denied", "say %player% denied");
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String session = h.sessionIdOf(p);
        assertTrue(click(ButtonIds.Action.DENY, session, AuthHarness.DISCORD_ID).accepted());
        p.online.set(false);
        h.auth.onQuit(p.player);
        h.scheduler.runPending();
        assertEquals(Java8.listOf("say Steve denied"), h.consoleCommands);
        assertTrue(h.logged(Level.WARNING, "uses %ip%"));
    }

    // ------------------------------------------------------------------ A3.3 fallback channel and test DM

    @Test
    void aFailedDmFallsBackToTheChannelWithButtonsAndNeverTheCode() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.fallbackChannel = "923456789012345678";
        h.apply();
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String code = h.sessions.byPlayer(p.id).get().code();
        assertNotNull(code);
        List<FakeGateway.Call> posts = h.calls(FakeGateway.Kind.CHANNEL);
        assertEquals(1, posts.size());
        assertEquals("923456789012345678|" + AuthHarness.DISCORD_ID, posts.get(0).target());
        assertEquals(h.sessionIdOf(p), posts.get(0).sessionId());
        assertFalse(posts.get(0).text().contains(code), "the channel never sees the code");
        assertTrue(posts.get(0).text().startsWith("[" + MessageKeys.DISCORD_APPROVAL_REQUEST + "]"));
        assertTrue(p.got(MessageKeys.DELIVERY_DMS_CLOSED), "the exact reason is still told");
        assertTrue(p.got(MessageKeys.DELIVERY_FALLBACK_CHANNEL));
        // only the linked user may press the buttons there
        assertFalse(click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.OTHER_DISCORD_ID).accepted());
        assertTrue(h.sessions.isHeld(p.id));
        assertTrue(click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void theChannelFallbackIsSkippedForUnknownUsersAndReportsItsOwnFailure() {
        h.spec.fallbackChannel = "923456789012345678";
        h.apply();
        h.gateway.setDeliveryResult(DeliveryResult.UNKNOWN_USER);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.calls(FakeGateway.Kind.CHANNEL).isEmpty(), "a channel post cannot help an unknown user");
        assertTrue(p.got(MessageKeys.DELIVERY_UNKNOWN_USER));

        h.gateway.setDeliveryResult(DeliveryResult.NO_MUTUAL_GUILD);
        h.gateway.setChannelResult(DeliveryResult.MISSING_ACCESS);
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        assertEquals(1, h.calls(FakeGateway.Kind.CHANNEL).size());
        assertTrue(q.got(MessageKeys.DELIVERY_NO_MUTUAL_GUILD));
        assertTrue(q.got(MessageKeys.DELIVERY_BACKUP_HINT));
        assertFalse(q.got(MessageKeys.DELIVERY_FALLBACK_CHANNEL));
    }

    @Test
    void everyDmFailureHasItsOwnTextIncludingTheNewResults() {
        for (DeliveryResult r : DeliveryResult.values()) {
            if (r.isSuccess()) {
                assertNull(MessageKeys.forDelivery(r));
                assertNull(MessageKeys.reasonFor(r));
            } else {
                assertNotNull(MessageKeys.forDelivery(r), r.name());
                assertNotNull(MessageKeys.reasonFor(r), r.name());
            }
        }
        assertEquals(MessageKeys.DELIVERY_RATE_LIMITED, MessageKeys.forDelivery(DeliveryResult.RATE_LIMITED));
        assertEquals(MessageKeys.DELIVERY_MISSING_ACCESS, MessageKeys.forDelivery(DeliveryResult.MISSING_ACCESS));
        assertTrue(AuthService.fallbackApplies(DeliveryResult.RATE_LIMITED));
        assertFalse(AuthService.fallbackApplies(DeliveryResult.BOT_UNAVAILABLE));
    }

    @Test
    void aFailedTestDmRefusesTheLinkKeepsTheCodeAndSaysWhy() {
        TestPlayer p = h.player("Steve");
        p.join();
        LinkRequests.Request request = h.linkRequests.create(p.id, p.name);
        h.gateway.setDirectMessageResult(DeliveryResult.NO_MUTUAL_GUILD);
        String reply = h.auth.onLinkCommand(request.code(), AuthHarness.DISCORD_ID, "staffer").join();
        h.scheduler.runPending();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_TEST_FAILED + "]"), reply);
        assertTrue(reply.contains("r=[" + MessageKeys.REASON_NO_MUTUAL_GUILD + "]"));
        assertFalse(h.storage.peek(p.id).isPresent() && h.storage.peek(p.id).get().isLinked(), "not linked");
        assertTrue(p.got(MessageKeys.LINK_TEST_DM_FAILED));
        assertTrue(h.linkRequests.pendingFor(p.id).isPresent(), "the code was not burnt");

        h.gateway.setDirectMessageResult(DeliveryResult.SENT);
        String ok = h.auth.onLinkCommand(request.code(), AuthHarness.DISCORD_ID, "staffer").join();
        h.scheduler.runPending();
        assertTrue(ok.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), ok);
        assertTrue(h.storage.peek(p.id).get().isLinked());
        List<FakeGateway.Call> dms = h.calls(FakeGateway.Kind.DM);
        assertTrue(dms.get(dms.size() - 1).text().startsWith("[" + MessageKeys.DISCORD_LINK_TEST_DM + "]"));
    }

    @Test
    void anUnansweredTestDmCountsAsFailedAfterTheBound() {
        java.util.concurrent.CompletableFuture<DeliveryResult> never = new java.util.concurrent.CompletableFuture<>();
        io.github.eylexlive.discord2fa.discord.DiscordGateway silent = org.mockito.Mockito.mock(
                io.github.eylexlive.discord2fa.discord.DiscordGateway.class);
        org.mockito.Mockito.when(silent.sendDirectMessage(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(never);
        AuthService auth = new AuthService(h.server, () -> h.settings, () -> h.messages, h.storage, silent,
                h.scheduler, h.sessions, h.seat, h.platform, h.linkRequests, h.records, h.codes, h.clock, h.logger);
        java.util.concurrent.CompletableFuture<DeliveryResult> result =
                auth.testDirectMessage(AuthHarness.DISCORD_ID, "test");
        assertFalse(result.isDone());
        h.scheduler.tick((int) AuthService.TEST_DM_TIMEOUT_TICKS);
        h.scheduler.runPending();
        assertEquals(DeliveryResult.ERROR, result.join());
    }

    // ------------------------------------------------------------------ A3.5 Bedrock

    @Test
    void bedrockPolicyTable() {
        Settings.BedrockPolicy exempt = Settings.BedrockPolicy.EXEMPT;
        Settings.BedrockPolicy staff = Settings.BedrockPolicy.STAFF_ONLY;
        Settings.BedrockPolicy require = Settings.BedrockPolicy.REQUIRE;
        assertFalse(AuthService.bedrockExempt(exempt, false, false, false, false), "Java players are never exempt");
        assertTrue(AuthService.bedrockExempt(exempt, true, true, true, true));
        assertFalse(AuthService.bedrockExempt(require, true, false, false, false));
        assertTrue(AuthService.bedrockExempt(staff, true, false, false, false));
        assertFalse(AuthService.bedrockExempt(staff, true, true, false, false), "H1: a linked Bedrock player is checked");
        assertFalse(AuthService.bedrockExempt(staff, true, false, true, false));
        assertFalse(AuthService.bedrockExempt(staff, true, false, false, true));
    }

    @Test
    void staffOnlyExemptsOnlyUnlinkedBedrockPlayers() {
        h.auth.setBedrockCheck(uuid -> uuid.getMostSignificantBits() == 0L);
        TestPlayer bedrock = h.new TestPlayer(new UUID(0L, 42L), ".Steve");
        bedrock.join();
        assertFalse(h.sessions.isHeld(bedrock.id), "STAFF_ONLY: an unlinked Bedrock player passes");
        assertTrue(h.auth.isVerifiedThisSession(bedrock.id));
        assertTrue(h.calls(FakeGateway.Kind.APPROVAL).isEmpty());

        // A4 fix pass H1: a LINKED Bedrock player (admin-added or self-linked) is always challenged under STAFF_ONLY
        TestPlayer linkedBedrock = h.new TestPlayer(new UUID(0L, 44L), ".Linked");
        h.link(linkedBedrock);
        linkedBedrock.join();
        assertTrue(h.sessions.isHeldAs(linkedBedrock.id, AuthSession.Kind.CHALLENGE), "linked Bedrock player is checked");
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size());

        TestPlayer bedrockStaff = h.new TestPlayer(new UUID(0L, 43L), ".Admin");
        bedrockStaff.permissions.add("discord2fa.required");
        h.link(bedrockStaff);
        bedrockStaff.join();
        assertTrue(h.sessions.isHeldAs(bedrockStaff.id, AuthSession.Kind.CHALLENGE), "staff on Bedrock is challenged");

        TestPlayer java = h.player("JavaSteve");
        h.link(java);
        java.join();
        assertTrue(h.sessions.isHeldAs(java.id, AuthSession.Kind.CHALLENGE), "Java players are unaffected");
    }

    @Test
    void exemptAndRequirePolicies() {
        h.auth.setBedrockCheck(uuid -> true);
        h.spec.bedrockPolicy = Settings.BedrockPolicy.EXEMPT;
        h.apply();
        TestPlayer staff = h.player("Staff");
        staff.permissions.add("discord2fa.required");
        staff.join();
        assertFalse(h.sessions.isHeld(staff.id), "EXEMPT: not even held to link");

        h.spec.bedrockPolicy = Settings.BedrockPolicy.REQUIRE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));

        h.auth.setBedrockCheck(uuid -> {
            throw new IllegalStateException("broken hook");
        });
        h.spec.bedrockPolicy = Settings.BedrockPolicy.EXEMPT;
        h.apply();
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        assertTrue(h.sessions.isHeldAs(q.id, AuthSession.Kind.CHALLENGE), "a failing check means Java rules");
    }

    // ------------------------------------------------------------------ A3.9 salted backup codes

    @Test
    void legacyUnsaltedAndNewSaltedBackupCodesBothPass() {
        h.spec.trustedIp = false; // the second join must be challenged again
        h.apply();
        h.gateway.setReady(false); // bot down: only a backup code passes
        TestPlayer p = h.player("Steve");
        String legacy = "ABCDEFGH23";
        String salted = "ZYXWVUTS98";
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID).withBackupHashes(Java8.listOf(
                Hashing.hashBackupCode(legacy), Hashing.hashBackupCode(AuthHarness.SALT, salted))));
        p.join();
        p.auth(legacy);
        assertFalse(h.sessions.isHeld(p.id), "a code stored before the hardening phase still works");
        assertEquals(Java8.listOf(Hashing.hashBackupCode(AuthHarness.SALT, salted)),
                h.storage.peek(p.id).get().backupHashes(), "consumed");
        p.quit();
        TestPlayer again = h.samePlayerAgain(p);
        again.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        again.auth(salted);
        assertFalse(h.sessions.isHeld(p.id), "a salted code works");
        assertTrue(h.storage.peek(p.id).get().backupHashes().isEmpty());
    }

    @Test
    void aSaltedHashFromAnotherServerDoesNotPass() {
        h.gateway.setReady(false);
        TestPlayer p = h.player("Steve");
        String code = "ZYXWVUTS98";
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withBackupHashes(Java8.listOf(Hashing.hashBackupCode("ffeeddccbbaa99887766554433221100", code))));
        p.join();
        p.auth(code);
        assertTrue(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.CHALLENGE_WRONG_CODE));
    }

    /** RUNTIME-FINDINGS 5: one INFO line per held login and per outcome; never a code or the full IP. */
    @Test
    void heldLoginsAndOutcomesAreLoggedWithoutSecrets() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String code = h.sessions.byPlayer(p.id).get().code();
        assertTrue(h.logged(Level.INFO, "Discord check started for Steve (both)"));
        p.auth(code);
        assertTrue(h.logged(Level.INFO, "Steve passed the Discord check (code)"));
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        assertTrue(click(ButtonIds.Action.DENY, h.sessionIdOf(q), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(h.logged(Level.INFO, "Alex failed the Discord check: denied in Discord"));
        for (java.util.logging.LogRecord r : h.logs) {
            String msg = String.valueOf(r.getMessage());
            assertFalse(msg.contains(code), "no code in the log: " + msg);
            assertFalse(msg.contains(AuthHarness.IP), "no full IP in the log: " + msg);
        }
    }

    /** A backend without IP forwarding sees the proxy's address: banning it would ban everyone. */
    @Test
    void denyCommandsNeverUseALoopbackOrPrivateAddress() {
        h.spec.onDenyCommands = Java8.listOf("ban-ip %ip% denied", "say %player% denied");
        h.apply();
        TestPlayer p = h.player("Steve");
        p.ip = "127.0.0.1";
        h.link(p);
        p.join();
        assertTrue(click(ButtonIds.Action.DENY, h.sessionIdOf(p), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertEquals(Java8.listOf("say Steve denied"), h.consoleCommands);
        assertFalse(AuthService.isPublicAddress("10.1.2.3"));
        assertFalse(AuthService.isPublicAddress("192.168.0.4"));
        assertFalse(AuthService.isPublicAddress("::1"));
        assertTrue(AuthService.isPublicAddress("203.0.113.7"));
        assertTrue(AuthService.isPublicAddress("2001:db8::1"));
        // FIX (security-trusted-ip-nonpublic-address): carrier-grade NAT and IPv6 unique-local are shared too
        assertFalse(AuthService.isPublicAddress("100.64.0.1"));
        assertFalse(AuthService.isPublicAddress("100.127.255.254"));
        assertTrue(AuthService.isPublicAddress("100.128.0.1"));
        assertFalse(AuthService.isPublicAddress("fd12:3456::1"));
        assertFalse(AuthService.isPublicAddress("0.0.0.0"));
    }

    /**
     * FIX security-trusted-ip-nonpublic-address: behind a tunnel or a proxy without IP forwarding every connection
     * has the same loopback / private address, so one approval must not let any same-name connection skip Discord.
     */
    @Test
    void anApprovalFromASharedAddressIsNeverTrusted() {
        for (String shared : new String[] {"127.0.0.1", "10.0.0.5", "192.168.1.2", "172.16.4.4", "100.64.1.1"}) {
            AuthHarness hh = new AuthHarness();
            TestPlayer staff = hh.player("Staff");
            hh.link(staff);
            staff.ip = shared;
            staff.join();
            assertTrue(hh.gateway.click(ButtonIds.Action.APPROVE, hh.sessionIdOf(staff), AuthHarness.DISCORD_ID)
                    .accepted());
            hh.scheduler.runPending();
            assertFalse(hh.sessions.isHeld(staff.id), shared + ": the owner is released");
            PlayerRecord stored = hh.storage.peek(staff.id).get();
            assertNotNull(stored.ipHash(), shared + ": the hash is kept as 'known'");
            assertFalse(stored.isIpTrusted(stored.ipHash(), hh.clock.millis()), shared + ": but never trusted");
            staff.quit();

            TestPlayer other = hh.samePlayerAgain(staff);
            other.ip = shared;
            other.join();
            assertTrue(hh.sessions.isHeld(other.id), shared + ": the same-name connection is challenged");
            assertFalse(other.got(MessageKeys.LOGIN_TRUSTED_IP), shared);
            assertTrue(hh.logged(Level.WARNING, "trusted IP is not used"), shared + ": one warning explains it");
        }
    }

    /** A stored trusted hash of a shared address (written by an older build) is not honoured either. */
    @Test
    void anOldTrustedHashOfASharedAddressIsIgnored() {
        TestPlayer staff = h.player("Staff");
        staff.ip = "127.0.0.1";
        h.store(PlayerRecord.linked(staff.id, staff.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash("127.0.0.1"), h.clock.millis() + Duration.ofHours(5).toMillis()));
        staff.join();
        assertTrue(h.sessions.isHeld(staff.id));
        assertFalse(staff.got(MessageKeys.LOGIN_TRUSTED_IP));
    }
}
