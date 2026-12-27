package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.ExternalLinkSource;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;
import io.github.eylexlive.discord2fa.event.AuthFailEvent;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Package C flow tests: the whole challenge through {@link AuthService} with the shared fixtures (deferred
 * {@code ManualScheduler}, {@code MutableClock}, {@code InMemoryStorage}, {@code FakeGateway}) and Mockito players.
 * Kicks re-enter {@code onQuit} synchronously, as CraftBukkit does.
 */
class AuthServiceFlowTest {

    private final AuthHarness h = new AuthHarness();

    private ButtonResponse click(ButtonIds.Action action, String sessionId, String clicker) {
        return h.gateway.click(action, sessionId, clicker);
    }

    // ------------------------------------------------------------------ button

    @Test
    void approveReleasesOnceStoresTrustedIpAndFiresEvent() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "held in the join tick");
        assertTrue(p.got(MessageKeys.CHALLENGE_START_BUTTON));
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size());
        FakeGateway.Call dm = h.calls(FakeGateway.Kind.APPROVAL).get(0);
        assertEquals(AuthHarness.DISCORD_ID, dm.target());
        assertTrue(dm.text().contains("ip=203.0.x.x"), "masked IP only: " + dm.text());
        assertFalse(dm.text().contains(AuthHarness.IP));
        assertTrue(h.platform.refreshed.contains(p.player), "command list refreshed on hold");

        ButtonResponse r = click(ButtonIds.Action.APPROVE, dm.sessionId(), AuthHarness.DISCORD_ID);
        assertTrue(r.accepted());
        assertTrue(r.messageText().startsWith("[" + MessageKeys.DISCORD_APPROVED + "]"));
        assertTrue(h.sessions.isHeld(p.id), "held until the server thread ran the consequences");
        h.scheduler.runPending();

        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.CHALLENGE_APPROVED));
        List<AuthCompleteEvent> complete = h.events(AuthCompleteEvent.class);
        assertEquals(1, complete.size());
        assertEquals(AuthCompleteEvent.Method.BUTTON, complete.get(0).getMethod());
        PlayerRecord stored = h.storage.peek(p.id).get();
        assertEquals(h.ipHash(AuthHarness.IP), stored.ipHash());
        assertEquals(h.clock.millis() + Duration.ofHours(24).toMillis(), stored.ipTrustedUntil());
        assertEquals(stored, h.records.get(p.id).get().record(), "cache mirrors storage");
        assertTrue(h.auth.isVerifiedThisSession(p.id));
        assertTrue(h.auth.hasFreshChallenge(p.id));
        assertTrue(p.got(MessageKeys.BACKUP_NO_CODES_NOTICE), "linked without backup codes gets the notice");
        assertEquals(0, h.scheduler.activeTimedTasks(), "timer cancelled");

        ButtonResponse again = click(ButtonIds.Action.APPROVE, dm.sessionId(), AuthHarness.DISCORD_ID);
        assertFalse(again.accepted(), "second click: no longer valid");
        h.scheduler.runPending();
        assertEquals(1, h.events(AuthCompleteEvent.class).size());
    }

    @Test
    void clickByAnotherDiscordUserIsRejectedAndChangesNothing() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String id = h.sessionIdOf(p);
        ButtonResponse r = click(ButtonIds.Action.APPROVE, id, AuthHarness.OTHER_DISCORD_ID);
        assertFalse(r.accepted());
        assertTrue(r.ephemeralText().startsWith("[" + MessageKeys.DISCORD_REQUEST_INVALID + "]"));
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        assertTrue(h.gateway.isTracked(id), "rejected click keeps the message tracked");
        assertFalse(click(ButtonIds.Action.APPROVE, "unknown", AuthHarness.DISCORD_ID).accepted());
    }

    @Test
    void denyKicksFiresFailEventFirstInvalidatesTrustedIpAndNotifies() {
        h.spec.adminIds = Java8.listOf(AuthHarness.ADMIN_ID);
        h.apply();
        TestPlayer p = h.player("Steve");
        // trusted for another IP: still challenged here, and the deny must drop it
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash("198.51.100.1"), h.clock.millis() + 3_600_000L));
        p.join();
        ButtonResponse r = click(ButtonIds.Action.DENY, h.sessionIdOf(p), AuthHarness.DISCORD_ID);
        assertTrue(r.accepted());
        assertTrue(r.messageText().startsWith("[" + MessageKeys.DISCORD_DENIED + "]"));
        h.scheduler.runPending();

        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_DENIED_KICK));
        List<AuthFailEvent> fail = h.events(AuthFailEvent.class);
        assertEquals(1, fail.size());
        assertEquals(AuthFailEvent.Reason.DENIED, fail.get(0).getReason());
        assertTrue(h.order.indexOf("event:AuthFailEvent") < h.order.indexOf("kick"), "event before the kick");
        assertNull(h.storage.peek(p.id).get().ipHash(), "trusted IP invalidated");
        assertTrue(h.calls(FakeGateway.Kind.ADMIN).stream()
                .anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_ADMIN_DENIED + "]")));
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).isEmpty(), "the click edited the DM; quit must not overwrite it");
        assertFalse(h.records.get(p.id).isPresent(), "cache entry dropped on the kick's quit");
    }

    // ------------------------------------------------------------------ code

    @Test
    void codeModeWrongThenCorrectPersistsAndResetsAttempts() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(p.got(MessageKeys.CHALLENGE_START_CODE));
        FakeGateway.Call dm = h.calls(FakeGateway.Kind.CODE).get(0);
        String code = AuthHarness.codeIn(dm.text());
        assertEquals(6, code.length());

        p.auth("000000".equals(code) ? "111111" : "000000");
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_WRONG_CODE + "] s=%seconds% a=4")));
        assertEquals(1, h.storage.peek(p.id).get().failedAttempts());

        p.auth(code);
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.CHALLENGE_CODE_ACCEPTED));
        assertEquals(AuthCompleteEvent.Method.CODE, h.events(AuthCompleteEvent.class).get(0).getMethod());
        assertEquals(0, h.storage.peek(p.id).get().failedAttempts());
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(dm.sessionId())
                && c.text().startsWith("[" + MessageKeys.DISCORD_VERIFIED_IN_GAME + "]")));
    }

    @Test
    void bothModeSendsOneMessageWithCodeAndButtons() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(p.got(MessageKeys.CHALLENGE_START_BOTH));
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size());
        assertTrue(h.calls(FakeGateway.Kind.CODE).isEmpty());
        String text = h.calls(FakeGateway.Kind.APPROVAL).get(0).text();
        assertTrue(text.startsWith("[" + MessageKeys.DISCORD_APPROVAL_REQUEST_WITH_CODE + "]"));
        p.auth(AuthHarness.codeIn(text));
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void wrongCodesToExhaustionRunFailCommandsAndPersistAcrossRejoin() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.maxAttempts = 3;
        h.spec.onFailCommands = Java8.listOf("/tempban %player% 10m", "say %player% failed");
        h.spec.adminIds = Java8.listOf(AuthHarness.ADMIN_ID);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        p.auth("1");
        p.auth("2");
        assertTrue(h.consoleCommands.isEmpty());
        p.auth("3");
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertEquals(Java8.listOf("tempban Steve 10m", "say Steve failed"), h.consoleCommands);
        assertEquals(AuthFailEvent.Reason.ATTEMPTS_EXHAUSTED, h.events(AuthFailEvent.class).get(0).getReason());
        assertTrue(h.order.indexOf("event:AuthFailEvent") < h.order.indexOf("kick"));
        assertEquals(3, h.storage.peek(p.id).get().failedAttempts());
        assertTrue(h.calls(FakeGateway.Kind.ADMIN).stream()
                .anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED + "]")));

        // rejoin inside the window (FIX security-attempt-exhaustion-lockout, contract change of spec 5.3.4): no
        // fresh attempts; the challenge is LOCKED (no session code, an Approve button even in CODE mode, one guess
        // for a backup code); a wrong guess kicks without a second fail event, command run or admin notice
        TestPlayer again = h.samePlayerAgain(p);
        int dms = h.calls(FakeGateway.Kind.CODE).size();
        int approvals = h.calls(FakeGateway.Kind.APPROVAL).size();
        int admin = h.calls(FakeGateway.Kind.ADMIN).size();
        again.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        assertNull(h.sessions.byPlayer(p.id).get().code());
        assertEquals(dms, h.calls(FakeGateway.Kind.CODE).size(), "no code DM");
        assertEquals(approvals + 1, h.calls(FakeGateway.Kind.APPROVAL).size(), "an Approve button instead");
        again.auth("4");
        assertTrue(again.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(Java8.listOf("tempban Steve 10m", "say Steve failed"), h.consoleCommands);
        assertEquals(1, h.events(AuthFailEvent.class).size());
        assertEquals(admin, h.calls(FakeGateway.Kind.ADMIN).size());

        // after the window: a fresh challenge with all attempts
        h.clock.advance(Duration.ofMinutes(31));
        TestPlayer later = h.samePlayerAgain(p);
        later.join();
        assertEquals(3, h.sessions.byPlayer(p.id).get().attemptsLeft());
    }

    @Test
    void attemptsSurviveARejoinWithinTheWindow() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        p.auth("1");
        p.auth("2");
        p.quit();
        TestPlayer again = h.samePlayerAgain(p);
        again.join();
        assertEquals(3, h.sessions.byPlayer(p.id).get().attemptsLeft());
    }

    // ------------------------------------------------------------------ backup codes

    private TestPlayer playerWithBackup(String code) {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withBackupHashes(Java8.listOf(Hashing.hashBackupCode(code), Hashing.hashBackupCode("ZZZZZZZZZZ"))));
        return p;
    }

    @Test
    void backupLoginShowsOneConfirmationAndClearsTheCountdown() {
        h.messages = A6FlowTest.bundled();
        h.gateway.setReady(false);
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        p.messages.clear();
        p.auth("abcde-fghjk");
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(1, p.messages.stream().filter(line -> line.contains("Signed in with a backup code.")).count());
        assertFalse(p.messages.stream().anyMatch(line -> line.contains("Login verified.")));
        assertEquals("", h.platform.actionBars.get(h.platform.actionBars.size() - 1));
    }

    @Test
    void backupCodeIsConsumedBeforeRelease() {
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        String sid = h.sessionIdOf(p);
        p.auth("abcde-fghjk");
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(1, h.storage.peek(p.id).get().backupHashes().size(), "consumed");
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_BACKUP_ACCEPTED + "]")
                && m.contains("c=1 ")));
        assertEquals(AuthCompleteEvent.Method.BACKUP_CODE, h.events(AuthCompleteEvent.class).get(0).getMethod());
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)));
        assertEquals(h.ipHash(AuthHarness.IP), h.storage.peek(p.id).get().ipHash());
        assertEquals(1, h.records.get(p.id).get().record().backupHashes().size(), "cache mirrored");
        assertFalse(p.got(MessageKeys.BACKUP_NO_CODES_NOTICE));
    }

    @Test
    void staleBackupSnapshotFailsClosed() {
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        // codes regenerated elsewhere after the pre-login snapshot
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID));
        p.auth("ABCDEFGHJK");
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_BACKUP_FAILED_KICK));
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
        assertNull(h.storage.peek(p.id).get().ipHash(), "no trusted IP");
        assertTrue(h.logged(Level.WARNING, "could not be consumed"));
        assertFalse(h.logs.stream().anyMatch(r -> r.getMessage().contains("ABCDEFGHJK")), "never log the code");
    }

    @Test
    void failingBackupConsumeFailsClosed() {
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        h.storage.setFailing(true);
        p.auth("ABCDEFGHJK");
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_BACKUP_FAILED_KICK));
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void hangingBackupConsumeKicksAtTheDeadlineAndALateTrueDoesNotRelease() {
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        h.storage.setHanging(true);
        p.auth("ABCDEFGHJK");
        assertTrue(h.sessions.isHeld(p.id), "held while the consume is pending");
        assertTrue(p.kicks.isEmpty());
        h.seconds(61);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_BACKUP_FAILED_KICK));
        h.storage.setHanging(false);
        h.storage.releaseHanging();
        h.scheduler.runPending();
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
        assertFalse(h.sessions.isHeld(p.id));
    }

    // ------------------------------------------------------------------ timeout and countdown

    @Test
    void timeoutKicksResolvesTheDmAndCountsDown() {
        h.spec.mode = Settings.Mode.BOTH; // a code was sent: the reminders are the v3 format-2
        h.v3Reminders(); // A6: reminder-style V3, reminder-interval-seconds 10 (the schedule of this test)
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        h.seconds(59);
        assertTrue(h.sessions.isHeld(p.id));
        List<String> reminders = new ArrayList<>();
        for (String m : p.messages) {
            if (m.startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN + "]")) {
                reminders.add(m.substring(m.indexOf("s=") + 2, m.indexOf(' ', m.indexOf("s="))));
            }
        }
        // A5.1.4 (changed from "50 .. 10, 5 .. 1"): the full v3 format-2 at 50 .. 10; in the last five seconds only the
        // one-line countdown, never the multi-line text every second
        assertEquals(Java8.listOf("50", "40", "30", "20", "10"), reminders);
        List<String> shortLines = new ArrayList<>();
        for (String m : p.messages) {
            if (m.startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN_SHORT + "]")) {
                shortLines.add(m);
            }
        }
        assertEquals(5, shortLines.size(), p.messages.toString());
        // v3 auth-message.format-2: %seconds% is "50 seconds" / "1 second" (legacy-v3 getAuthMessage)
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN + "] s=50 seconds a=")),
                p.messages.toString());
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN_SHORT + "] s=1 second")),
                p.messages.toString());
        assertTrue(h.platform.actionBars.size() >= 59, "action bar every second");
        h.seconds(1);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)
                && c.text().startsWith("[" + MessageKeys.DISCORD_EXPIRED + "]")));
        assertEquals(1, h.calls(FakeGateway.Kind.RESOLVE).size(), "quit inside the kick does not overwrite EXPIRED");
        assertTrue(h.events(AuthFailEvent.class).isEmpty(), "no fail event for a timeout");
        assertEquals(0, h.scheduler.activeTimedTasks());
    }

    // ------------------------------------------------------------------ quit

    @Test
    void quitMidFlowCleansEverything() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        h.linkRequests.create(p.id, p.name);
        p.quit();
        assertFalse(h.sessions.isHeld(p.id));
        assertFalse(h.sessions.byId(sid).isPresent());
        assertFalse(h.records.get(p.id).isPresent());
        assertFalse(h.linkRequests.pendingFor(p.id).isPresent());
        assertFalse(h.auth.isVerifiedThisSession(p.id));
        assertEquals(0, h.scheduler.activeTimedTasks());
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)
                && c.text().startsWith("[" + MessageKeys.DISCORD_CANCELLED + "]")));
        assertFalse(click(ButtonIds.Action.APPROVE, sid, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(h.events.isEmpty());
    }

    @Test
    void quitBeforeTheDmWasDeliveredLeavesNoLiveButtons() {
        h.gateway.setDeferredSends(true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        p.quit();
        assertTrue(h.gateway.hasTombstone(sid));
        h.gateway.completePendingSends();
        h.scheduler.runPending();
        assertFalse(h.gateway.isTracked(sid));
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)));
        assertTrue(p.messages.stream().noneMatch(m -> m.startsWith("[delivery.")));
    }

    // ------------------------------------------------------------------ races

    @Test
    void approveAfterTheDeadlineLosesToTheTimeout() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        h.clock.advance(Duration.ofSeconds(61)); // timer not run yet
        ButtonResponse r = click(ButtonIds.Action.APPROVE, sid, AuthHarness.DISCORD_ID);
        assertTrue(r.accepted());
        assertTrue(r.messageText().startsWith("[" + MessageKeys.DISCORD_EXPIRED + "]"));
        h.scheduler.runPending();
        h.scheduler.tick(40);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertEquals(1, p.kicks.size());
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void timeoutFirstThenApproveIsRejected() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        h.seconds(60);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertFalse(click(ButtonIds.Action.APPROVE, sid, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void denyClickBeforeTheServerThreadRanBeatsACorrectCode() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String text = h.calls(FakeGateway.Kind.APPROVAL).get(0).text();
        assertTrue(click(ButtonIds.Action.DENY, h.sessionIdOf(p), AuthHarness.DISCORD_ID).accepted());
        // the code arrives on the server thread before the deny's consequences ran
        h.auth.submitCode(p.player, AuthHarness.codeIn(text));
        assertTrue(p.got(MessageKeys.CHALLENGE_NO_PENDING));
        assertTrue(h.sessions.isHeld(p.id), "still held: resolved but not removed");
        h.scheduler.runPending();
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_DENIED_KICK));
        assertEquals(1, h.events(AuthFailEvent.class).size());
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void correctCodeBeatsALaterDenyClick() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        p.auth(AuthHarness.codeIn(h.calls(FakeGateway.Kind.APPROVAL).get(0).text()));
        assertFalse(click(ButtonIds.Action.DENY, sid, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(p.kicks.isEmpty());
        assertEquals(1, h.events(AuthCompleteEvent.class).size());
        assertTrue(h.events(AuthFailEvent.class).isEmpty());
    }

    @Test
    void concurrentClicksResolveExactlyOnce() throws Exception {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ButtonResponse>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            ButtonIds.Action action = i % 2 == 0 ? ButtonIds.Action.APPROVE : ButtonIds.Action.DENY;
            results.add(pool.submit(() -> {
                start.await();
                return h.auth.onButton(action, sid, AuthHarness.DISCORD_ID);
            }));
        }
        start.countDown();
        int accepted = 0;
        for (Future<ButtonResponse> f : results) {
            if (f.get(10, TimeUnit.SECONDS).accepted()) {
                accepted++;
            }
        }
        pool.shutdownNow();
        assertEquals(1, accepted);
        h.scheduler.runPending();
        assertEquals(1, h.events.size(), "exactly one of AuthCompleteEvent / AuthFailEvent");
        assertFalse(h.sessions.isHeld(p.id));
    }

    // ------------------------------------------------------------------ delivery failures

    @Test
    void deliveryFailureIsReportedPreciselyAndTheBackupCodeStillWorks() {
        h.gateway.setDeliveryResult(DeliveryResult.NO_MUTUAL_GUILD);
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        assertTrue(p.got(MessageKeys.DELIVERY_NO_MUTUAL_GUILD));
        assertTrue(p.got(MessageKeys.DELIVERY_BACKUP_HINT));
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        assertEquals(DeliveryResult.NO_MUTUAL_GUILD, h.sessions.byPlayer(p.id).get().delivery());
        p.auth("ABCDEFGHJK");
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void everyDeliveryFailureHasItsOwnText() {
        DeliveryResult[] results = {DeliveryResult.DMS_CLOSED, DeliveryResult.UNKNOWN_USER, DeliveryResult.ERROR,
                DeliveryResult.BOT_UNAVAILABLE};
        String[] keys = {MessageKeys.DELIVERY_DMS_CLOSED, MessageKeys.DELIVERY_UNKNOWN_USER, MessageKeys.DELIVERY_ERROR,
                MessageKeys.DELIVERY_BOT_UNAVAILABLE};
        for (int i = 0; i < results.length; i++) {
            AuthHarness local = new AuthHarness();
            local.gateway.setDeliveryResult(results[i]);
            TestPlayer p = local.player("P" + i);
            local.link(p);
            p.join();
            assertTrue(p.got(keys[i]), keys[i]);
            assertTrue(local.sessions.isHeld(p.id));
            // A4 fix pass M2: the v3 msg-send-failed text comes first, then the specific reason (once each)
            int first = indexOf(p, MessageKeys.DELIVERY_ERROR);
            assertTrue(first >= 0, p.messages.toString());
            assertEquals(1, p.count(MessageKeys.DELIVERY_ERROR), p.messages.toString());
            if (!keys[i].equals(MessageKeys.DELIVERY_ERROR)) {
                assertEquals(first + 1, indexOf(p, keys[i]), p.messages.toString());
            }
        }
    }

    private static int indexOf(TestPlayer p, String key) {
        for (int i = 0; i < p.messages.size(); i++) {
            if (p.messages.get(i).startsWith("[" + key + "]")) {
                return i;
            }
        }
        return -1;
    }

    /** A4 fix pass M2: a customised (e.g. translated) msg-send-failed is what the player sees first. */
    @Test
    void customisedMsgSendFailedIsShownBeforeTheReason() {
        java.util.Map<String, String> texts = new java.util.LinkedHashMap<>();
        for (String key : MessageKeys.ALL) {
            texts.put(key, "[" + key + "]");
        }
        texts.put(MessageKeys.DELIVERY_ERROR, "&cDiscord mesaji gonderilemedi!");
        h.messages = new io.github.eylexlive.discord2fa.config.Messages("en", texts);
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        int at = p.messages.indexOf("\u00a7cDiscord mesaji gonderilemedi!");
        assertTrue(at >= 0, p.messages.toString());
        assertEquals("[" + MessageKeys.DELIVERY_DMS_CLOSED + "]", p.messages.get(at + 1));
    }

    // ------------------------------------------------------------------ bot unavailable

    @Test
    void botDownDenyHoldsWithoutDmAndOnlyABackupCodePasses() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        h.gateway.setReady(false);
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        assertTrue(p.got(MessageKeys.CHALLENGE_BOT_UNAVAILABLE));
        assertFalse(h.sessions.byPlayer(p.id).get().hasCode(), "no code without a bot");
        assertTrue(h.gateway.calls().isEmpty());
        p.auth("123456");
        assertTrue(h.sessions.isHeld(p.id));
        p.auth("ABCDEFGHJK");
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void botDownAllowLetsInAndWarnsEveryTime() {
        h.spec.onBotUnavailable = Settings.FailurePolicy.ALLOW;
        h.apply();
        h.gateway.setReady(false);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(h.logged(Level.WARNING, "on-bot-unavailable: ALLOW"));
        assertTrue(h.events.isEmpty());
        assertFalse(h.auth.hasFreshChallenge(p.id));
    }

    @Test
    void unlinkedPlayersAreNeverAffectedByTheBot() {
        h.gateway.setReady(false);
        TestPlayer p = h.player("Alex");
        p.join();
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.messages.isEmpty());
    }

    // ------------------------------------------------------------------ trusted IP

    @Test
    void trustedIpSkipsTheChallengeUntilItExpires() {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        p.join();
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.LOGIN_TRUSTED_IP));
        assertTrue(h.auth.isVerifiedThisSession(p.id));
        assertFalse(h.auth.hasFreshChallenge(p.id));
        assertTrue(h.events.isEmpty(), "no AuthCompleteEvent for a trusted IP");
        assertFalse(h.auth.shouldChallenge(p.player));
        p.quit();

        h.clock.advance(Duration.ofHours(2));
        TestPlayer later = h.samePlayerAgain(p);
        later.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "expired trust");
    }

    @Test
    void trustedIpFromAnotherAddressOrDisabledDoesNotSkip() {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        p.ip = "198.51.100.9";
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        p.quit();

        h.spec.trustedIp = false;
        h.apply();
        TestPlayer same = h.samePlayerAgain(p);
        same.join();
        assertTrue(h.sessions.isHeld(p.id), "trusted-ip.enabled: false");
    }

    @Test
    void noAddressMeansNoTrustAndNoCrash() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.ip = null;
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertNull(h.storage.peek(p.id).get().ipHash());
        assertTrue(h.calls(FakeGateway.Kind.APPROVAL).get(0).text().contains("ip=unknown"));
    }

    // ------------------------------------------------------------------ required without link

    @Test
    void requiredWithoutLinkIsHeldUntilLinkedThroughDiscord() {
        // A7.3: the pre-A7 self-enrolment of required players, reachable through LinkPolicy decision point (a)
        io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(false, true);
        try {
            TestPlayer p = h.player("Mod");
            p.permissions.add(AuthService.PERMISSION_REQUIRED);
            p.join();
            assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.LINK_REQUIRED));
            assertTrue(h.auth.isAwaitingLink(p.id));
            assertTrue(p.got(MessageKeys.LINK_REQUIRED));
            assertTrue(p.messages.stream().anyMatch(m -> m.contains("s=300 ")));
    
            LinkRequests.Request request = h.linkRequests.create(p.id, p.name);
            CompletableFuture<String> reply = h.gateway.listener().onLinkCommand(request.code().toLowerCase(),
                    AuthHarness.DISCORD_ID, "modname");
            assertTrue(reply.join().startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"));
            h.scheduler.runPending();
            assertFalse(h.sessions.isHeld(p.id));
            assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.LINK_SUCCESS + "]")
                    && m.contains("d=modname ")));
            assertEquals(AuthHarness.DISCORD_ID, h.storage.peek(p.id).get().discordId());
            assertEquals(AuthHarness.DISCORD_ID, h.records.get(p.id).get().effectiveDiscordId());
            assertTrue(h.events.isEmpty(), "no AuthCompleteEvent for linking");
            assertTrue(h.auth.isVerifiedThisSession(p.id));
        } finally {
            io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(true, true);
        }
    }

    @Test
    void requiredWithoutLinkTimesOut() {
        // A7.3: the pre-A7 self-enrolment of required players, reachable through LinkPolicy decision point (a)
        io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(false, true);
        try {
            h.spec.linkMinutes = 1;
            h.apply();
            TestPlayer p = h.player("Mod");
            p.permissions.add(AuthService.PERMISSION_REQUIRED);
            p.join();
            h.seconds(30);
            assertTrue(p.got(MessageKeys.LINK_COUNTDOWN));
            h.seconds(30);
            assertTrue(p.kickedWith(MessageKeys.LINK_REQUIRED_KICK));
        } finally {
            io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(true, true);
        }
    }

    @Test
    void linkCommandAnswersInvalidRateLimitedAndDisabled() {
        assertTrue(h.auth.onLinkCommand("NOPE12", AuthHarness.DISCORD_ID, "x").join()
                .startsWith("[" + MessageKeys.DISCORD_LINK_INVALID + "]"));
        for (int i = 0; i < 5; i++) {
            h.auth.onLinkCommand("NOPE12", AuthHarness.OTHER_DISCORD_ID, "x").join();
        }
        assertTrue(h.auth.onLinkCommand("NOPE12", AuthHarness.OTHER_DISCORD_ID, "x").join()
                .startsWith("[" + MessageKeys.DISCORD_LINK_RATE_LIMITED + "]"));
        h.spec.selfService = false;
        h.apply();
        assertTrue(h.auth.onLinkCommand("NOPE12", AuthHarness.DISCORD_ID, "x").join()
                .startsWith("[" + MessageKeys.DISCORD_LINK_DISABLED + "]"));
    }

    @Test
    void bypassIsNeverChallenged() {
        TestPlayer p = h.player("Owner");
        p.permissions.add(AuthService.PERMISSION_BYPASS);
        p.permissions.add(AuthService.PERMISSION_REQUIRED);
        h.link(p);
        p.join();
        assertFalse(h.sessions.isHeld(p.id));
        assertFalse(h.auth.shouldChallenge(p.player));
        // bypass needs no data: even without a pre-login entry
        TestPlayer q = h.player("Owner2");
        q.permissions.add(AuthService.PERMISSION_BYPASS);
        h.auth.onJoin(q.player);
        assertTrue(q.kicks.isEmpty());
    }

    // ------------------------------------------------------------------ pre-login and the cache

    @Test
    void absentCacheEntryFailsClosed() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        h.auth.onJoin(p.player); // no pre-login for this connection
        assertTrue(p.kickedWith(MessageKeys.LOGIN_STORAGE_UNAVAILABLE));
        assertFalse(h.sessions.isHeld(p.id));
        TestPlayer unlinked = h.player("Alex");
        h.auth.onJoin(unlinked.player);
        assertTrue(unlinked.kickedWith(MessageKeys.LOGIN_STORAGE_UNAVAILABLE), "absence is never 'unlinked'");
    }

    @Test
    void storageFailureDenyRefusesTheLogin() {
        TestPlayer p = h.player("Steve");
        h.storage.setFailing(true);
        AuthService.PreLoginResult r = p.preLogin();
        assertFalse(r.allowed());
        assertTrue(r.kickMessage().startsWith("[" + MessageKeys.LOGIN_STORAGE_UNAVAILABLE + "]"));
        assertFalse(h.records.get(p.id).isPresent());
    }

    @Test
    void storageFailureAllowFailsOpenAsUnlinked() {
        h.spec.onStorageFailure = Settings.FailurePolicy.ALLOW;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        h.storage.setFailing(true);
        assertTrue(p.join().allowed());
        assertTrue(h.records.get(p.id).get().failedOpen());
        assertFalse(h.sessions.isHeld(p.id));
        TestPlayer mod = h.player("Mod");
        mod.permissions.add(AuthService.PERMISSION_REQUIRED);
        mod.join();
        assertTrue(h.sessions.isHeldAs(mod.id, AuthSession.Kind.LINK_REQUIRED));
    }

    @Test
    void preLoginWaitIsBounded() {
        h.spec.loadTimeoutSeconds = 1;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.storage.setHanging(true);
        long start = System.nanoTime();
        AuthService.PreLoginResult r = p.preLogin();
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertFalse(r.allowed());
        assertTrue(ms >= 900 && ms < 5_000, "bounded by storage.load-timeout-seconds: " + ms);
    }

    @Test
    void failedStartupBarrierAppliesTheStoragePolicy() {
        CompletableFuture<Void> barrier = new CompletableFuture<>();
        barrier.completeExceptionally(new IllegalStateException("init failed"));
        h.auth.setStartupBarrier(barrier);
        assertFalse(h.player("Steve").preLogin().allowed());
    }

    @Test
    void externalLinksAreUsedAndTheirFailureFailsClosed() {
        h.spec.discordSrvLinks = true;
        h.apply();
        ExternalLinkSource.Lookup[] next = {ExternalLinkSource.Lookup.linked(AuthHarness.OTHER_DISCORD_ID)};
        h.auth.setExternalLinkSource(new ExternalLinkSource() {
            @Override
            public String name() {
                return "DiscordSRV";
            }

            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public Lookup lookup(UUID playerId, Duration timeout) {
                return next[0];
            }
        });
        TestPlayer p = h.player("Steve");
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        assertEquals(AuthHarness.OTHER_DISCORD_ID, h.calls(FakeGateway.Kind.APPROVAL).get(0).target());
        assertEquals(RecordCache.LinkSource.EXTERNAL, h.records.get(p.id).get().linkSource());
        p.quit();

        next[0] = ExternalLinkSource.Lookup.failed();
        assertFalse(h.samePlayerAgain(p).preLogin().allowed(), "FAILED → on-storage-failure DENY");

        h.spec.onStorageFailure = Settings.FailurePolicy.ALLOW;
        h.apply();
        h.link(p);
        TestPlayer allowed = h.samePlayerAgain(p);
        assertTrue(allowed.join().allowed());
        assertFalse(h.records.get(p.id).get().failedOpen(), "record kept, only the external id dropped");
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "own link still challenged");
    }

    // Since the hardening phase (spec A3.1) a second connection is refused at pre-login while the first one is
    // held as CHALLENGE (HardeningFlowTest), so the duplicate-login token rules are exercised with an old
    // connection that already passed (approved, trusted IP off so the new one is challenged again).
    private void approveCurrent(TestPlayer p) {
        assertTrue(click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void duplicateLoginQuitOfTheOldConnectionKeepsTheNewOne() {
        h.spec.trustedIp = false;
        h.apply();
        TestPlayer old = h.player("Steve");
        h.link(old);
        old.join();
        approveCurrent(old);
        TestPlayer fresh = h.samePlayerAgain(old);
        assertTrue(fresh.preLogin().allowed());
        long newToken = h.records.get(old.id).get().token();
        old.quit();
        assertTrue(h.records.get(old.id).isPresent(), "new connection's entry survives the old quit");
        assertEquals(newToken, h.records.get(old.id).get().token());
        h.auth.onJoin(fresh.player);
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(old.id, AuthSession.Kind.CHALLENGE));
        assertTrue(fresh.kicks.isEmpty());
    }

    @Test
    void duplicateLoginJoinBeforeOldQuitKeepsTheNewHold() {
        h.spec.trustedIp = false;
        h.apply();
        TestPlayer old = h.player("Steve");
        h.link(old);
        old.join();
        String oldSession = h.sessionIdOf(old);
        approveCurrent(old);
        TestPlayer fresh = h.samePlayerAgain(old);
        fresh.join();
        String newSession = h.sessionIdOf(fresh);
        assertNotNull(newSession);
        assertFalse(newSession.equals(oldSession));
        old.quit();
        assertTrue(h.sessions.isHeldAs(old.id, AuthSession.Kind.CHALLENGE), "the stale quit does not release");
        assertEquals(newSession, h.sessionIdOf(fresh));
        assertTrue(h.records.get(old.id).isPresent());
        // the stale quit never resolves the new connection's DM
        assertFalse(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(newSession)));
    }

    // ------------------------------------------------------------------ AuthMe mode

    @Test
    void loginPluginModeHoldsFromJoinAndChallengesOnTheSignal() {
        h.auth.setLoginPluginActive(true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.AWAITING_LOGIN_PLUGIN));
        assertTrue(p.messages.isEmpty(), "no texts while the login plugin talks");
        assertTrue(h.gateway.calls().isEmpty());
        assertTrue(h.platform.spawned.isEmpty() && !h.platform.log.contains("spawn"), "no seat while awaiting");
        h.auth.onLoginPluginLogin(p.player);
        h.scheduler.runPending();
        // A5.1.5: still frozen as AWAITING for two ticks (AuthMe teleports and greets first), then the challenge
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.AWAITING_LOGIN_PLUGIN), "held while AuthMe finishes");
        h.auth.onLoginPluginLogin(p.player); // a second signal (the poll) does not schedule a second start
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "replaced atomically");
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size());
        assertTrue(p.messages.size() >= 2 && p.messages.get(0).startsWith("[" + MessageKeys.LOGIN_AFTER_LOGIN_PLUGIN
                + "]"), "step-2 line first, then the start text: " + p.messages);
        h.auth.onLoginPluginLogin(p.player); // a second signal changes nothing
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size());
    }

    @Test
    void loginPluginPollIsTheFallbackForAMissingEvent() {
        h.auth.setLoginPluginActive(true);
        boolean[] authenticated = {false};
        h.auth.setLoginPluginAuthCheck(pl -> authenticated[0]);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(3);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.AWAITING_LOGIN_PLUGIN));
        authenticated[0] = true;
        h.seconds(1);
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
    }

    /** E.md request 4 (integration): the poll advanced first, the challenge ended, then AuthMe's event arrives. */
    @Test
    void lateLoginPluginEventAfterThePollAndACompletedChallengeChangesNothing() {
        h.auth.setLoginPluginActive(true);
        h.auth.setLoginPluginAuthCheck(pl -> true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(1);
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "the poll started the challenge");
        String sid = h.sessionIdOf(p);
        assertTrue(click(ButtonIds.Action.APPROVE, sid, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(p.id));
        int approvals = h.calls(FakeGateway.Kind.APPROVAL).size();
        h.auth.onLoginPluginLogin(p.player); // AuthMe's LoginEvent, late
        h.scheduler.runPending();
        h.seconds(2);
        assertFalse(h.sessions.isHeld(p.id), "no second hold");
        assertEquals(approvals, h.calls(FakeGateway.Kind.APPROVAL).size(), "no second challenge");
        assertTrue(p.kicks.isEmpty(), "no kick");
        assertEquals(1, h.events(AuthCompleteEvent.class).size());

        // the same for a trusted-IP pass ended by the poll
        TestPlayer t = h.player("Alex");
        h.store(PlayerRecord.linked(t.id, t.name, AuthHarness.OTHER_DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        t.join();
        h.seconds(1);
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        assertFalse(h.sessions.isHeld(t.id));
        h.auth.onLoginPluginLogin(t.player);
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(t.id));
        assertTrue(t.kicks.isEmpty());
        assertEquals(approvals, h.calls(FakeGateway.Kind.APPROVAL).size());
    }

    @Test
    void loginPluginModeTrustedOrUnlinkedEndsTheWait() {
        h.auth.setLoginPluginActive(true);
        TestPlayer trusted = h.player("Steve");
        h.store(PlayerRecord.linked(trusted.id, trusted.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        trusted.join();
        assertTrue(h.sessions.isHeld(trusted.id));
        h.auth.onLoginPluginLogin(trusted.player);
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        assertFalse(h.sessions.isHeld(trusted.id));
        assertTrue(trusted.got(MessageKeys.LOGIN_TRUSTED_IP));

        TestPlayer unlinked = h.player("Alex");
        unlinked.join();
        assertFalse(h.sessions.isHeld(unlinked.id), "unlinked and not required: never held");
    }

    @Test
    void adminReleaseOfAnAwaitingPlayerWaivesTheDiscordStep() {
        h.auth.setLoginPluginActive(true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.auth.adminRelease(p.player, h.console));
        assertFalse(h.sessions.isHeld(p.id));
        h.auth.onLoginPluginLogin(p.player);
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(h.gateway.calls(FakeGateway.Kind.APPROVAL).isEmpty());
        assertEquals(AuthCompleteEvent.Method.ADMIN, h.events(AuthCompleteEvent.class).get(0).getMethod());
    }

    @Test
    void loginEventBeforeTheJoinEventIsNotUndoneByTheJoin() {
        h.auth.setLoginPluginActive(true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        assertTrue(p.preLogin().allowed());
        h.auth.onLoginPluginLogin(p.player);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
        h.auth.onJoin(p.player);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE));
    }

    // ------------------------------------------------------------------ admin and lifecycle

    @Test
    void adminReleaseOfAChallenge() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String sid = h.sessionIdOf(p);
        assertTrue(h.auth.adminRelease(p.player, h.console));
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.CHALLENGE_RELEASED_BY_ADMIN));
        assertEquals(AuthCompleteEvent.Method.ADMIN, h.events(AuthCompleteEvent.class).get(0).getMethod());
        assertNull(h.storage.peek(p.id).get().ipHash(), "an admin release stores no trusted IP");
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)
                && c.text().startsWith("[" + MessageKeys.DISCORD_CANCELLED + "]")));
        assertTrue(h.auth.isVerifiedThisSession(p.id));
        assertFalse(h.auth.hasFreshChallenge(p.id));
        assertFalse(h.auth.adminRelease(p.player, h.console), "not held any more");
    }

    @Test
    void unlinkOfAHeldPlayerReleasesOrSwitchesToLinkRequired() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.auth.unlink(p.id).join());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(AuthCompleteEvent.Method.ADMIN, h.events(AuthCompleteEvent.class).get(0).getMethod(),
                "AuthService#unlink contract: consequences of adminRelease");
        assertTrue(p.got(MessageKeys.CHALLENGE_RELEASED_BY_ADMIN));
        assertFalse(h.storage.peek(p.id).isPresent() && h.storage.peek(p.id).get().isLinked());

        TestPlayer mod = h.player("Mod");
        mod.permissions.add(AuthService.PERMISSION_REQUIRED);
        h.link(mod);
        mod.join();
        h.auth.unlink(mod.id).join();
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(mod.id, AuthSession.Kind.LINK_REQUIRED), "held throughout, now as LINK_REQUIRED");
        assertTrue(mod.kicks.isEmpty());
    }

    @Test
    void requestUnlinkWithAndWithoutAFreshChallenge() {
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        p.join(); // trusted: verified, not fresh
        h.auth.requestUnlink(p.player);
        h.scheduler.runPending();
        assertTrue(p.got(MessageKeys.LINK_UNLINK_CONFIRM_SENT));
        assertFalse(h.sessions.isHeld(p.id), "UNLINK_CONFIRM does not hold");
        String sid = h.sessionIdOf(p);
        assertTrue(click(ButtonIds.Action.APPROVE, sid, AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertTrue(p.got(MessageKeys.LINK_UNLINKED));
        assertFalse(h.storage.peek(p.id).map(PlayerRecord::isLinked).orElse(false));

        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        click(ButtonIds.Action.APPROVE, h.sessionIdOf(q), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        h.auth.requestUnlink(q.player); // fresh challenge: at once
        h.scheduler.runPending();
        assertTrue(q.got(MessageKeys.LINK_UNLINKED));
        assertFalse(q.got(MessageKeys.LINK_UNLINK_CONFIRM_SENT));
    }

    @Test
    void regeneratedBackupCodesAreStoredAsHashesOnly() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        List<String> clear = h.auth.regenerateBackupCodes(p.id, p.name).join();
        assertEquals(5, clear.size());
        List<String> stored = h.storage.peek(p.id).get().backupHashes();
        assertEquals(5, stored.size());
        for (String c : clear) {
            // spec A3.9: new codes are stored with the server salt
            assertTrue(stored.contains(Hashing.hashBackupCode(AuthHarness.SALT, c)));
            assertFalse(stored.contains(Hashing.hashBackupCode(c)));
            assertFalse(stored.contains(c));
        }
        assertEquals(stored, h.records.get(p.id).get().record().backupHashes());
    }

    @Test
    void shutdownKicksHeldPlayersAndClearsEverything() {
        TestPlayer held = h.player("Steve");
        h.link(held);
        held.join();
        TestPlayer free = h.player("Alex");
        free.join();
        h.auth.shutdown();
        assertTrue(held.kickedWith(MessageKeys.LOGIN_SHUTDOWN_KICK));
        assertTrue(free.kicks.isEmpty());
        assertEquals(0, h.sessions.size());
        assertEquals(0, h.records.size());
        assertEquals(0, h.scheduler.activeTimedTasks());
    }

    // ------------------------------------------------------------------ seat and vehicles

    @Test
    void seatIsSpawnedInTheJoinTickAndRemovedBeforeTheRelease() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(1, h.platform.spawned.size());
        assertTrue(h.seat.isSeated(p.player));
        click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertFalse(h.seat.hasStand(p.player));
        assertTrue(h.platform.valid.isEmpty(), "stand removed");
        List<String> log = h.platform.log;
        assertTrue(log.indexOf("untag") < log.indexOf("eject"), "untag before eject");
    }

    @Test
    void seatFailureStillHolds() {
        h.platform.spawnFails = true;
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        assertFalse(h.seat.hasStand(p.player));
        assertTrue(h.logged(Level.FINE, "freeze only"));
    }

    @Test
    void seatIsRemovedOnQuitKickAndShutdown() {
        TestPlayer a = h.player("A");
        h.link(a);
        a.join();
        a.quit();
        TestPlayer b = h.player("B");
        h.link(b);
        b.join();
        h.seconds(60);
        TestPlayer c = h.player("C");
        h.link(c);
        c.join();
        h.auth.shutdown();
        assertEquals(3, h.platform.spawned.size());
        assertTrue(h.platform.valid.isEmpty(), "no stand left: " + h.platform.valid.size());
        assertEquals(0, h.seat.trackedCount());
    }

    @Test
    void foreignVehicleIsLeftAtHoldStartInEveryStyle() {
        h.spec.holdStyle = Settings.HoldStyle.FREEZE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.foreignVehicle.set(mock(Entity.class));
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        assertNull(p.foreignVehicle.get(), "left the minecart/boat");
        assertTrue(h.platform.spawned.isEmpty(), "FREEZE spawns nothing");

        h.auth.setLoginPluginActive(true);
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.foreignVehicle.set(mock(Entity.class));
        q.join();
        assertTrue(h.sessions.isHeldAs(q.id, AuthSession.Kind.AWAITING_LOGIN_PLUGIN));
        assertNull(q.foreignVehicle.get());
    }

    // ------------------------------------------------------------------ small rules

    @Test
    void onFailCommandsNeedACommandSafeName() {
        assertTrue(AuthService.isCommandSafeName("Steve_01"));
        assertTrue(AuthService.isCommandSafeName(".BedrockGuy"));
        assertFalse(AuthService.isCommandSafeName("a b"));
        assertFalse(AuthService.isCommandSafeName("x;y"));
        assertFalse(AuthService.isCommandSafeName("@a"));
        assertFalse(AuthService.isCommandSafeName(""));
        assertFalse(AuthService.isCommandSafeName(null));

        h.spec.mode = Settings.Mode.CODE;
        h.spec.maxAttempts = 1;
        h.spec.onFailCommands = Java8.listOf("ban %player%");
        h.apply();
        TestPlayer p = h.player("bad name");
        h.link(p);
        p.join();
        p.auth("x");
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK));
        assertTrue(h.consoleCommands.isEmpty());
        assertTrue(h.logged(Level.WARNING, "rights-reached-console-command skipped"));
    }

    /** A5.1.6 (changed): a player without 2FA hears that; a linked, verified player keeps the v3 text. */
    @Test
    void submitCodeWithoutChallengeSaysNothingPending() {
        TestPlayer p = h.player("Alex");
        p.join();
        p.auth("123456");
        assertTrue(p.got(MessageKeys.LOGIN_NOTHING_TO_VERIFY));
        assertFalse(p.got(MessageKeys.CHALLENGE_NO_PENDING));

        TestPlayer linked = h.player("Steve");
        h.store(PlayerRecord.linked(linked.id, linked.name, AuthHarness.DISCORD_ID)
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        linked.join();
        assertFalse(h.sessions.isHeld(linked.id));
        linked.auth("123456");
        assertTrue(linked.got(MessageKeys.CHALLENGE_NO_PENDING));
    }

    @Test
    void timersNeverOutliveTheirSession() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.auth.begin(p.player); // replaces the challenge
        assertEquals(1, h.scheduler.activeTimedTasks());
        p.quit();
        h.scheduler.tick(40);
        assertEquals(0, h.scheduler.activeTimedTasks());
    }

    // ------------------------------------------------------------------ kicks that do not take effect

    /** A kick another plugin cancels: the player stays online. */
    private void cancelledKicks(TestPlayer p) {
        org.mockito.Mockito.doAnswer(i -> {
            p.kicks.add(i.getArgument(0));
            return null;
        }).when(p.player).kickPlayer(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void aCancelledKickKeepsThePlayerFrozenAndRetries() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        cancelledKicks(p);
        String sid = h.sessionIdOf(p);
        click(ButtonIds.Action.DENY, sid, AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertEquals(1, p.kicks.size());
        assertTrue(h.sessions.isHeld(p.id), "a kick that did not happen must not release");
        assertFalse(h.logged(Level.WARNING, "did not take effect"), "not in the kick's own tick (RUNTIME-FINDINGS 4)");
        h.scheduler.tick(1);
        h.scheduler.runPending();
        assertTrue(h.logged(Level.WARNING, "did not take effect"), "still online a tick later: now it is real");
        h.seconds(2);
        assertTrue(p.kicks.size() >= 3, "kicked again every second");
        assertTrue(h.sessions.isHeld(p.id));
        p.online.set(false);
        h.seconds(1);
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(0, h.scheduler.activeTimedTasks());
    }

    /** RUNTIME-FINDINGS 4: Paper finishes the disconnect after kickPlayer returns; that is no failed kick. */
    @Test
    void aKickThatCompletesOnALaterTickLogsNoWarning() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        org.mockito.Mockito.doAnswer(i -> {
            p.kicks.add(i.getArgument(0));
            return null; // still "online" when kickPlayer returns
        }).when(p.player).kickPlayer(org.mockito.ArgumentMatchers.anyString());
        click(ButtonIds.Action.DENY, h.sessionIdOf(p), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        p.quit(); // the disconnect completes before the next tick
        h.scheduler.tick(1);
        h.scheduler.runPending();
        h.seconds(2);
        assertFalse(h.logged(Level.WARNING, "did not take effect"));
        assertEquals(1, p.kicks.size(), "no second kick");
        assertFalse(h.sessions.isHeld(p.id));
    }

    @Test
    void aCancelledFailClosedKickHoldsAPlayerWithoutCacheEntry() {
        TestPlayer p = h.player("Alex");
        cancelledKicks(p);
        h.auth.onJoin(p.player); // no pre-login entry
        assertTrue(p.kickedWith(MessageKeys.LOGIN_STORAGE_UNAVAILABLE));
        assertTrue(h.sessions.isHeld(p.id), "frozen until the kick works");
        h.auth.submitCode(p.player, "123456");
        assertTrue(p.got(MessageKeys.CHALLENGE_NO_PENDING), "nothing to pass with");
        p.online.set(false);
        h.auth.onQuit(p.player);
        assertFalse(h.sessions.isHeld(p.id));
        h.seconds(1);
        assertEquals(0, h.scheduler.activeTimedTasks());
    }

    @Test
    void aCancelledTimeoutKickKeepsTheHold() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        cancelledKicks(p);
        h.seconds(60);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertTrue(h.sessions.isHeld(p.id));
        assertFalse(h.seat.hasStand(p.player), "seat removed anyway; the freeze holds");
    }

    @Test
    void quitWhileABackupCodeIsBeingConsumedResolvesTheDm() {
        TestPlayer p = playerWithBackup("ABCDEFGHJK");
        p.join();
        String sid = h.sessionIdOf(p);
        h.storage.setHanging(true);
        p.auth("ABCDEFGHJK");
        p.quit();
        assertTrue(h.calls(FakeGateway.Kind.RESOLVE).stream().anyMatch(c -> c.sessionId().equals(sid)
                && c.text().startsWith("[" + MessageKeys.DISCORD_CANCELLED + "]")));
        h.storage.setHanging(false);
        h.storage.releaseHanging();
        h.scheduler.runPending();
        assertTrue(h.events.isEmpty());
    }

    // ------------------------------------------------------------------ Discord2FA 3 settings (spec A4 item 5)

    @Test
    void v3CodeTypeAlphanumericIsUpperCaseAndAcceptedInAnyCase() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.codeType = Settings.CodeType.ALPHANUMERIC;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String code = AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(0).text());
        assertTrue(code.matches("[A-Z0-9]{6}"), code);
        p.auth(code.toLowerCase(java.util.Locale.ROOT));
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.got(MessageKeys.CHALLENGE_CODE_ACCEPTED));
    }

    @Test
    void v3CodeTypeAlphabeticHasLettersOnly() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.codeType = Settings.CodeType.ALPHABETIC;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(0).text()).matches("[A-Z]{6}"));
    }

    /** generate-new-code-always: false: the same code on the next login (as in v3), a new one once it was used. */
    @Test
    void v3GenerateNewCodeAlwaysFalseReusesTheCodeUntilItIsUsed() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.generateNewCodeAlways = false;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String first = AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(0).text());
        p.quit();
        TestPlayer again = h.samePlayerAgain(p);
        again.join();
        String second = AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(1).text());
        assertEquals(first, second, "the code of the earlier login is used again");
        again.auth(second);
        assertFalse(h.sessions.isHeld(p.id));
        again.quit();
        h.clock.advance(Duration.ofHours(25)); // past the trusted-IP window, so the next login is checked
        TestPlayer third = h.samePlayerAgain(p);
        third.join();
        assertTrue(h.sessions.isHeld(p.id));
        String fresh = AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(2).text());
        assertNotEquals(first, fresh, "a used code is never handed out again (1 in a million to collide)");
    }

    /** The bound of the reuse: never longer than attempt-window-minutes (security, A4 item 5). */
    @Test
    void v3ReusedCodeExpiresWithTheAttemptWindow() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.generateNewCodeAlways = false;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String first = AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(0).text());
        p.quit();
        h.clock.advance(Duration.ofMinutes(31));
        TestPlayer again = h.samePlayerAgain(p);
        again.join();
        assertNotEquals(first, AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(1).text()));
    }

    @Test
    void generateNewCodeAlwaysTrueGivesANewCodeEveryLogin() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 5; i++) {
            TestPlayer t = i == 0 ? p : h.samePlayerAgain(p);
            t.join();
            seen.add(AuthHarness.codeIn(h.calls(FakeGateway.Kind.CODE).get(i).text()));
            t.quit();
        }
        assertTrue(seen.size() > 1, "codes are not reused: " + seen);
    }

    /** A4 item 5 / A3.7: the v3 discord-message first, then the login details line, buttons attached. */
    @Test
    void loginDmIsTheV3TextFollowedByTheDetailsLine() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String text = h.calls(FakeGateway.Kind.APPROVAL).get(0).text();
        String[] lines = text.split("\n");
        assertEquals(2, lines.length, text);
        assertTrue(lines[0].startsWith("[" + MessageKeys.DISCORD_APPROVAL_REQUEST_WITH_CODE + "]"), text);
        assertTrue(lines[1].startsWith("[" + MessageKeys.DISCORD_LOGIN_DETAILS + "]"), text);
        assertTrue(lines[1].contains("p=Steve") && lines[1].contains("ip=") && !lines[1].contains("ip= "), text);
    }

    /** v3 kick-message shows the rights left (%rights%). */
    @Test
    void timeoutKickCarriesTheRightsLeft() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(61);
        assertTrue(p.kicks.stream().anyMatch(k -> k.startsWith("[" + MessageKeys.CHALLENGE_TIMEOUT_KICK + "]")
                && k.contains(" a=5 ")), p.kicks.toString());
    }

    /** A4 fix pass L2: without a code (BUTTON only, bot offline) the reminder never asks for a code. */
    @Test
    void remindersWithoutACodeRepeatTheFittingStartText() {
        h.v3Reminders(); // A6: the full start text at every reminder is the V3 style
        TestPlayer p = h.player("Steve"); // harness default mode: BUTTON
        h.link(p);
        p.join();
        h.seconds(50);
        assertFalse(p.got(MessageKeys.CHALLENGE_COUNTDOWN), "format-2 (\"we sent a code\") only when a code exists");
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_START_BUTTON + "] s=10 ")),
                p.messages.toString());

        h.gateway.setReady(false);
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        long before = q.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE);
        h.seconds(50);
        assertFalse(q.got(MessageKeys.CHALLENGE_COUNTDOWN));
        assertTrue(q.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE) > before, q.messages.toString());
    }
}
