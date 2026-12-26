package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.ExternalLinkSource;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Amendment A5 behaviour of {@link AuthService} (DiscordSRV policy, countdown, texts, admin link codes). */
class A5FlowTest {

    private final AuthHarness h = new AuthHarness();
    private final AtomicInteger lookups = new AtomicInteger();
    private volatile ExternalLinkSource.Lookup next = ExternalLinkSource.Lookup.failed();

    private void discordSrv() {
        h.spec.discordSrvLinks = true;
        h.apply();
        h.auth.setExternalLinkSource(new ExternalLinkSource() {
            @Override
            public String name() {
                return "DiscordSRV";
            }

            @Override
            public boolean isAvailable() {
                return next.status() != Lookup.Status.FAILED;
            }

            @Override
            public Lookup lookup(UUID playerId, Duration timeout) {
                lookups.incrementAndGet();
                return next;
            }
        });
    }

    private PlayerRecord stored(UUID id) throws Exception {
        return h.storage.load(id).get(5, TimeUnit.SECONDS).orElse(null);
    }

    // ------------------------------------------------------------------ A5.1.1

    @Test
    void unusableDiscordSrvRefusesOnlyPlayersSeenWithADiscordSrvLink() {
        discordSrv();
        next = ExternalLinkSource.Lookup.failed();
        TestPlayer bob = h.player("Bob"); // never linked anywhere
        assertTrue(bob.join().allowed(), "never seen with a DiscordSRV link: joins as not linked");
        assertFalse(h.sessions.isHeld(bob.id));

        TestPlayer carol = h.player("Carol"); // seen with a DiscordSRV link before
        h.store(PlayerRecord.empty(carol.id, "Carol").withDiscordSrvId(AuthHarness.OTHER_DISCORD_ID));
        AuthService.PreLoginResult refused = carol.preLogin();
        assertFalse(refused.allowed());
        assertTrue(refused.kickMessage().startsWith("[" + MessageKeys.LOGIN_DISCORDSRV_UNAVAILABLE + "]"),
                refused.kickMessage());

        TestPlayer erin = h.player("Erin"); // own Discord2FA link: DiscordSRV is never asked
        h.link(erin);
        int before = lookups.get();
        assertTrue(erin.join().allowed());
        assertEquals(before, lookups.get(), "own link wins: no DiscordSRV look-up");
        assertTrue(h.sessions.isHeldAs(erin.id, AuthSession.Kind.CHALLENGE));
    }

    @Test
    void underAllowASeenPlayerStillJoinsAsBefore() {
        discordSrv();
        h.spec.onStorageFailure = Settings.FailurePolicy.ALLOW;
        h.apply();
        next = ExternalLinkSource.Lookup.failed();
        TestPlayer carol = h.player("Carol");
        h.store(PlayerRecord.empty(carol.id, "Carol").withDiscordSrvId(AuthHarness.OTHER_DISCORD_ID));
        assertTrue(carol.join().allowed());
        assertFalse(h.sessions.isHeld(carol.id));
    }

    @Test
    void theDiscordSrvLinkIsRememberedAndAChangeClearsTrustAndBackupCodes() throws Exception {
        discordSrv();
        TestPlayer carol = h.player("Carol");
        next = ExternalLinkSource.Lookup.linked(AuthHarness.DISCORD_ID);
        assertTrue(carol.preLogin().allowed());
        assertEquals(AuthHarness.DISCORD_ID, stored(carol.id).discordSrvId(), "first sighting is stored");
        h.records.remove(carol.id);

        // codes and a trusted IP made under that DiscordSRV account
        h.store(stored(carol.id).withBackupHashes(Java8.listOf(Hashing.hashBackupCode("AAAAAAAAAA")))
                .withTrustedIp(h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L));
        assertTrue(carol.preLogin().allowed());
        assertEquals(1, stored(carol.id).backupHashes().size(), "same account: nothing cleared");
        h.records.remove(carol.id);

        next = ExternalLinkSource.Lookup.linked(AuthHarness.OTHER_DISCORD_ID); // moved to another Discord account
        assertTrue(carol.join().allowed());
        PlayerRecord after = stored(carol.id);
        assertEquals(AuthHarness.OTHER_DISCORD_ID, after.discordSrvId());
        assertTrue(after.backupHashes().isEmpty(), "codes of the old account no longer work");
        assertNull(after.ipHash(), "the trusted IP of the old account no longer skips Discord");
        assertTrue(h.sessions.isHeldAs(carol.id, AuthSession.Kind.CHALLENGE), "challenged on the new account");
        assertEquals(AuthHarness.OTHER_DISCORD_ID, h.calls(io.github.eylexlive.discord2fa.testing.FakeGateway.Kind.APPROVAL)
                .get(0).target());
        carol.quit();

        next = ExternalLinkSource.Lookup.notLinked(); // link removed in DiscordSRV
        TestPlayer again = h.samePlayerAgain(carol);
        assertTrue(again.join().allowed());
        // A7.4 (F2, changed on purpose): one "not linked" answer only counts; the link (and the stored fact) stay
        PlayerRecord once = stored(carol.id);
        assertEquals(AuthHarness.OTHER_DISCORD_ID, once.discordSrvId(), "one answer is not enough");
        assertEquals(1, once.discordSrvMisses());
        again.quit();
        assertTrue(h.samePlayerAgain(carol).join().allowed()); // the same answer on a second login
        PlayerRecord gone = stored(carol.id);
        assertTrue(gone == null || (gone.discordSrvId() == null && !gone.hasData()), "nothing left: " + gone);
        assertFalse(h.sessions.isHeld(carol.id));
    }

    // ------------------------------------------------------------------ A5.1.4 / A5.1.6 countdown and texts

    @Test
    void withoutAnActionBarTheReminderCarriesTheSeconds() {
        h.v3Reminders(); // A6: this is the V3 schedule (A6ReminderTest covers COMPACT)
        h.platform.missing.add(Capability.ACTION_BAR);
        h.gateway.setReady(false); // bot offline: no code, the bot-unavailable text has no seconds
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(p.got(MessageKeys.CHALLENGE_BOT_UNAVAILABLE));
        assertEquals(1, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT), "seconds right at the start");
        h.seconds(10); // 50 s left
        assertEquals(2, p.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE));
        assertEquals(2, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT));
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN_SHORT
                + "] s=50 seconds")), p.messages.toString());
        h.seconds(45); // 5 s left: one short line per second, never the full text again
        long full = p.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE);
        h.seconds(4);
        assertEquals(full, p.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE));
    }

    @Test
    void withAnActionBarNoExtraCountdownLine() {
        h.gateway.setReady(false);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(10);
        assertEquals(0, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT));
    }

    @Test
    void bothModeMentionsTheApproveButtonAndAFailedDmIsNeverCalledSent() {
        h.spec.mode = Settings.Mode.BOTH;
        h.v3Reminders(); // A6: V3 style repeats the failure reason (COMPACT: A6ReminderTest)
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(p.got(MessageKeys.CHALLENGE_START_BOTH));
        assertTrue(p.got(MessageKeys.LOGIN_APPROVE_HINT));
        h.seconds(10);
        assertEquals(0, p.count(MessageKeys.CHALLENGE_COUNTDOWN), "no 'we sent a code' after a failed DM");
        assertTrue(p.count(MessageKeys.DELIVERY_DMS_CLOSED) >= 2, p.messages.toString());
    }

    @Test
    void aBackupCodeTellsHowManyAreLeft() {
        h.gateway.setReady(false);
        TestPlayer p = h.player("Steve");
        h.store(PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID).withBackupHashes(Java8.listOf(
                Hashing.hashBackupCode(AuthHarness.SALT, "ACDEFHJKMN"), Hashing.hashBackupCode(AuthHarness.SALT,
                        "PRTUVWXY34"))));
        p.join();
        p.auth("ACDEF-HJKMN");
        assertFalse(h.sessions.isHeld(p.id));
        assertTrue(p.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.LOGIN_BACKUP_CODES_LEFT
                + "] s=%seconds% a=%attempts% c=1 ")), p.messages.toString());
    }

    @Test
    void newBackupCodesAreShownGrouped() throws Exception {
        TestPlayer p = h.player("Steve");
        h.link(p);
        java.util.List<String> codes = h.auth.regenerateBackupCodes(p.id, p.name).get(5, TimeUnit.SECONDS);
        for (String c : codes) {
            assertTrue(c.matches("[A-Z0-9]{5}-[A-Z0-9]{5}"), c);
        }
        assertEquals(Hashing.hashBackupCode(AuthHarness.SALT, codes.get(0)), stored(p.id).backupHashes().get(0),
                "the dash is not part of the hash");
    }

    // ------------------------------------------------------------------ A5.2.1 administrators' link codes

    @Test
    void anAdminCodeLinksWhileSelfServiceIsOffOnceAndSurvivesAQuit() throws Exception {
        h.spec.selfService = false;
        h.apply();
        TestPlayer staff = h.player("Staff");
        LinkRequests.Request code = h.linkRequests.createAdmin(staff.id, staff.name, Duration.ofHours(24));
        assertEquals(LinkRequests.ADMIN_CODE_LENGTH, code.code().length());
        staff.join();
        staff.quit(); // a quit cancels only the player's own code
        assertTrue(h.linkRequests.pendingAdminFor(staff.id).isPresent());

        // follow-up 22 Nov: typed as shown (XXXX-XXXX) in lower case with spaces around still works
        String typed = "  " + LinkRequests.display(code).toLowerCase(java.util.Locale.ROOT) + " ";
        assertTrue(typed.trim().matches("[acdefhjkmnprtuvwxy3479]{4}-[acdefhjkmnprtuvwxy3479]{4}"), typed);
        String reply = h.auth.onLinkCommand(typed, AuthHarness.OTHER_DISCORD_ID, "staffer")
                .get(5, TimeUnit.SECONDS);
        h.scheduler.runPending();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), reply);
        assertEquals(AuthHarness.OTHER_DISCORD_ID, stored(staff.id).discordId());
        assertFalse(h.linkRequests.pendingAdminFor(staff.id).isPresent());
        assertTrue(h.logged(java.util.logging.Level.INFO, "administrator's link code"));

        // used once: a second /link with it is refused, while self-service is off with the admin wording
        h.linkRequests.createAdmin(UUID.randomUUID(), "Other", Duration.ofHours(1)); // keeps /link open
        String again = h.auth.onLinkCommand(code.code(), "323456789012345678", "x").get(5, TimeUnit.SECONDS);
        assertTrue(again.startsWith("[" + MessageKeys.DISCORD_LINK_INVALID_ADMIN + "]"), again);
    }

    @Test
    void withSelfServiceOffAndNoAdminCodeLinkStaysClosed() throws Exception {
        h.spec.selfService = false;
        h.apply();
        String reply = h.auth.onLinkCommand("ABCDEF", AuthHarness.OTHER_DISCORD_ID, "x").get(5, TimeUnit.SECONDS);
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_DISABLED + "]"), reply);
    }

    @Test
    void anAdminCodeExpiresAndCanBeCancelled() {
        TestPlayer staff = h.player("Staff");
        LinkRequests.Request code = h.linkRequests.createAdmin(staff.id, staff.name, Duration.ofHours(2));
        assertEquals(1, h.linkRequests.pendingAdmin().size());
        assertTrue(h.linkRequests.cancelAdmin(staff.id));
        assertFalse(h.linkRequests.cancelAdmin(staff.id));
        assertEquals(LinkRequests.Status.INVALID, h.linkRequests.consume(code.code(), "1").status());
        h.linkRequests.createAdmin(staff.id, staff.name, Duration.ofHours(2));
        h.clock.advance(Duration.ofHours(2).plusSeconds(1));
        assertTrue(h.linkRequests.pendingAdmin().isEmpty(), "own lifetime");
    }

    @Test
    void afterALinkBackupCodesAreOffered() throws Exception {
        TestPlayer p = h.player("Steve");
        p.join();
        LinkRequests.Request own = h.linkRequests.create(p.id, p.name);
        h.auth.onLinkCommand(own.code(), AuthHarness.DISCORD_ID, "steve").get(5, TimeUnit.SECONDS);
        h.scheduler.runPending();
        assertTrue(p.got(MessageKeys.LINK_SUCCESS));
        assertTrue(p.got(MessageKeys.BACKUP_OFFER));
    }

    /** A5.1.4: a late timer that jumps over a reminder second still reminds (once). */
    @Test
    void aSkippedReminderSecondStillReminds() {
        assertTrue(AuthService.reminderDue(10, 11, 60));
        assertTrue(AuthService.reminderDue(9, 11, 60), "10 was skipped");
        assertTrue(AuthService.reminderDue(4, 6, 60), "5 was skipped");
        assertFalse(AuthService.reminderDue(8, 9, 60));
        assertFalse(AuthService.reminderDue(58, -1, 60), "first tick");
        assertFalse(AuthService.reminderDue(57, 59, 60));
    }
}
