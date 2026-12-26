package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.ExternalLinkSource;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkPolicy;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * A7 flows on the real AuthService: admin links and their notifications (A7.1.4), the [This isn't me] button
 * (coordinator addition), link codes (A7.2), self-link rules and announcements (A7.3), DiscordSRV F1/F2 (A7.4).
 */
class A7FlowTest {

    final AuthHarness h = new AuthHarness();
    final List<Player> online = new ArrayList<>();

    @AfterEach
    void restorePolicy() {
        LinkPolicy.setForTests(true, true);
    }

    /** An online admin (permission discord2fa.admin) the AuthService can broadcast to. */
    TestPlayer admin(String name) {
        TestPlayer a = h.player(name);
        a.permissions.add("discord2fa.admin");
        online(a);
        return a;
    }

    void online(TestPlayer p) {
        online.add(p.player);
        when(h.server.getOnlinePlayers()).thenAnswer(i -> (Collection<? extends Player>) new ArrayList<>(online));
        when(h.server.getPlayerExact(p.name)).thenReturn(p.player);
    }

    void logChannel() {
        h.spec.adminIds = Java8.listOf(AuthHarness.ADMIN_ID);
        h.apply();
    }

    AuthService.AdminLinkResult adminLink(TestPlayer target, String discordId, String username, TestPlayer by) {
        CompletableFuture<AuthService.AdminLinkResult> f = h.auth.adminLink(target.id, target.name, discordId,
                username, by == null ? null : by.player);
        h.scheduler.runPending();
        return f.join();
    }

    List<FakeGateway.Call> adminCalls() {
        return h.calls(FakeGateway.Kind.ADMIN);
    }

    // ------------------------------------------------------------------ A7.1.4 + [This isn't me] DM

    @Test
    void anAdminLinkSendsTheNoticeWithTheButtonAndLinksOnlyWhenDelivered() {
        TestPlayer t = h.player("Target");
        h.gateway.setDirectMessageResult(DeliveryResult.DMS_CLOSED);
        AuthService.AdminLinkResult r = adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        assertEquals(DeliveryResult.DMS_CLOSED, r.failure);
        assertFalse(h.storage.peek(t.id).isPresent(), "not linked when the DM failed");

        h.gateway.setDirectMessageResult(null);
        r = adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        assertNull(r.failure);
        String[] notice = h.gateway.notices.get(h.gateway.notices.size() - 1);
        assertEquals(AuthHarness.DISCORD_ID, notice[0]);
        assertTrue(notice[1].startsWith("[" + MessageKeys.DISCORD_ADMIN_LINK_NOTICE_BUTTON + "]"), notice[1]);
        assertTrue(notice[1].contains("p=Target "), "names the player");
        assertTrue(notice[3].startsWith("[" + MessageKeys.DISCORD_BUTTON_NOT_ME + "]"), "the button label");
        ButtonIds.Parsed id = ButtonIds.parse(notice[2]).get();
        assertEquals(ButtonIds.Action.NOT_ME, id.action());
        assertTrue(id.sessionId().startsWith(t.id.toString().replace("-", "") + "."), "names the player, no secret");
        PlayerRecord stored = h.storage.peek(t.id).get();
        assertEquals(AuthHarness.DISCORD_ID, stored.discordId());
        assertEquals("alice", stored.discordName());
        assertEquals(h.clock.millis(), stored.linkedAt());
        assertEquals(id.sessionId().substring(33), stored.linkRef());
        assertEquals("alice", stored.pendingNotice(), "offline player: told at the next join");

        LinkPolicy.setForTests(true, false); // decision point (b): no button
        adminLink(t, AuthHarness.OTHER_DISCORD_ID, "bob", null);
        notice = h.gateway.notices.get(h.gateway.notices.size() - 1);
        assertTrue(notice[1].startsWith("[" + MessageKeys.DISCORD_ADMIN_LINK_NOTICE + "]"), notice[1]);
        assertNull(notice[2]);
    }

    @Test
    void theAdminLinkIsAnnouncedToThePlayerOtherAdminsTheLogAndTheOldApprover() {
        logChannel();
        TestPlayer actor = admin("Actor");
        TestPlayer other = admin("Watcher");
        TestPlayer t = h.player("Target");
        h.store(PlayerRecord.linked(t.id, "Target", AuthHarness.OTHER_DISCORD_ID)
                .withLinkFacts(1L, null, "oldname", null));
        h.store(PlayerRecord.linked(h.player("Alt").id, "Alt", AuthHarness.DISCORD_ID));
        t.join(); // online, challenged on the old account
        online(t);
        h.scheduler.runPending();
        int dmsBefore = h.calls(FakeGateway.Kind.DM).size();

        AuthService.AdminLinkResult r = adminLink(t, AuthHarness.DISCORD_ID, "alice", actor);
        assertNull(r.failure);
        assertEquals(AuthHarness.OTHER_DISCORD_ID, r.outcome.previousId, "replaced: said to the admin");
        assertEquals("oldname", r.outcome.previousName);
        assertEquals(Java8.listOf("Alt"), r.outcome.others, "the account approves others too");
        assertTrue(t.got(MessageKeys.LINK_ADMIN_NOTICE), "the player is told now");
        assertTrue(t.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.LINK_ADMIN_NOTICE + "]")
                && m.contains("d=alice ")));
        assertNull(h.storage.peek(t.id).get().pendingNotice(), "told once: the stored notice is cleared");
        assertTrue(other.got(MessageKeys.ADMIN_ANNOUNCE_LINK), "other online admins hear it");
        assertFalse(actor.got(MessageKeys.ADMIN_ANNOUNCE_LINK), "the acting admin gets the full answer instead");
        assertTrue(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_LOG_ADMIN_LINK
                + "]")), "log channel");
        List<FakeGateway.Call> dms = h.calls(FakeGateway.Kind.DM);
        assertTrue(dms.subList(dmsBefore, dms.size()).stream().anyMatch(c -> c.target().equals(
                AuthHarness.OTHER_DISCORD_ID) && c.text().startsWith("[" + MessageKeys.DISCORD_LINK_REPLACED + "]")),
                "the old approver is told it no longer approves this player");
    }

    @Test
    void changingTheApproverReplacesThePendingCheckWithoutReleasingThePlayer() {
        TestPlayer target = h.player("Target");
        h.store(PlayerRecord.linked(target.id, target.name, AuthHarness.OTHER_DISCORD_ID));
        target.join();
        online(target);
        h.scheduler.runPending();
        AuthSession first = h.sessions.byPlayer(target.id).get();
        adminLink(target, AuthHarness.DISCORD_ID, "alice", null);
        AuthSession next = h.sessions.byPlayer(target.id).get();
        assertEquals(AuthSession.Kind.CHALLENGE, next.kind());
        assertEquals(AuthHarness.DISCORD_ID, next.discordId());
        assertFalse(h.gateway.click(ButtonIds.Action.APPROVE, first.id(), AuthHarness.OTHER_DISCORD_ID).accepted());
        assertTrue(h.sessions.isHeld(target.id));
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
        assertTrue(h.gateway.click(ButtonIds.Action.APPROVE, next.id(), AuthHarness.DISCORD_ID).accepted());
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(target.id));
        assertEquals(1, h.events(AuthCompleteEvent.class).size());
    }

    @Test
    void queuedApprovalCannotReleaseAReassignedLoginEvenIfTheBotGoesOffline() {
        h.spec.onBotUnavailable = Settings.FailurePolicy.ALLOW;
        h.apply();
        TestPlayer target = h.player("Target");
        h.link(target);
        target.join();
        online(target);
        h.scheduler.runPending();
        AuthSession first = h.sessions.byPlayer(target.id).get();
        assertTrue(h.gateway.click(ButtonIds.Action.APPROVE, first.id(), AuthHarness.DISCORD_ID).accepted());

        // Storage finishes before the server thread handles the click and the link notification.
        h.gateway.setReady(false);
        h.auth.link(target.id, target.name, AuthHarness.OTHER_DISCORD_ID).join();
        assertEquals(AuthHarness.OTHER_DISCORD_ID, h.records.get(target.id).get().effectiveDiscordId());
        assertTrue(h.sessions.isHeld(target.id));
        h.scheduler.runPending();

        assertTrue(h.sessions.isHeld(target.id));
        assertEquals(AuthHarness.OTHER_DISCORD_ID, h.sessions.byPlayer(target.id).get().discordId());
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void anOfflinePlayerIsToldOnceAtTheNextJoin() {
        TestPlayer t = h.player("Target");
        adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        assertEquals("alice", h.storage.peek(t.id).get().pendingNotice());
        t.join();
        h.scheduler.runPending();
        assertEquals(1, t.count(MessageKeys.LINK_ADMIN_NOTICE));
        assertTrue(h.sessions.isHeldAs(t.id, AuthSession.Kind.CHALLENGE), "and checked on the new account");
        assertNull(h.storage.peek(t.id).get().pendingNotice());
        t.quit();
        TestPlayer again = h.samePlayerAgain(t);
        again.join();
        h.scheduler.runPending();
        assertEquals(0, again.count(MessageKeys.LINK_ADMIN_NOTICE), "only once");
    }

    @Test
    void anAdminRemovalIsAnnouncedAndALateUndoNeverRemovesANewerLink() throws Exception {
        logChannel();
        TestPlayer actor = admin("Actor");
        TestPlayer watcher = admin("Watcher");
        TestPlayer t = h.player("Target");
        h.store(PlayerRecord.linked(t.id, "Target", AuthHarness.DISCORD_ID).withBackupHashes(Java8.listOf("h1")));
        online(t);
        t.join();

        Object[] other = h.auth.adminUnlink(t.id, "Target", AuthHarness.OTHER_DISCORD_ID, actor.player).get();
        h.scheduler.runPending();
        assertEquals(AuthService.UnlinkResult.OTHER_ACCOUNT, other[0], "[Undo] of an older link: nothing removed");
        assertEquals(AuthHarness.DISCORD_ID, h.storage.peek(t.id).get().discordId());

        Object[] out = h.auth.adminUnlink(t.id, "Target", AuthHarness.DISCORD_ID, actor.player).get();
        h.scheduler.runPending();
        assertEquals(AuthService.UnlinkResult.REMOVED, out[0]);
        assertEquals(AuthHarness.DISCORD_ID, out[1]);
        PlayerRecord after = h.storage.peek(t.id).orElse(null);
        assertTrue(after == null || (!after.isLinked() && after.backupHashes().isEmpty()));
        assertTrue(t.got(MessageKeys.LINK_ADMIN_REMOVED), "the player is told");
        assertTrue(watcher.got(MessageKeys.ADMIN_ANNOUNCE_UNLINK), "other admins are told");
        assertFalse(actor.got(MessageKeys.ADMIN_ANNOUNCE_UNLINK));
        assertTrue(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_LOG_UNLINK + "]")));
        assertTrue(h.calls(FakeGateway.Kind.DM).stream().anyMatch(c -> c.target().equals(AuthHarness.DISCORD_ID)
                && c.text().startsWith("[" + MessageKeys.DISCORD_LINK_REPLACED + "]")), "the old approver is told");

        Object[] none = h.auth.adminUnlink(t.id, "Target", null, actor.player).get();
        assertEquals(AuthService.UnlinkResult.NOT_LINKED, none[0]);
    }

    @Test
    void anOnlineUnheldPlayerLinkedByAnAdminIsNotChallengedMidSession() {
        TestPlayer t = h.player("Target");
        t.join();
        online(t);
        assertFalse(h.sessions.isHeld(t.id));
        adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        assertFalse(h.sessions.isHeld(t.id), "owner decision (a): checked from the next login on");
        assertTrue(t.got(MessageKeys.LINK_ADMIN_NOTICE));
    }

    // ------------------------------------------------------------------ [This isn't me]

    String notMeId(TestPlayer t) {
        adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        return h.gateway.notices.get(h.gateway.notices.size() - 1)[2];
    }

    @Test
    void notMeRemovesExactlyThatLinkAndTellsAdminsTheLogAndThePlayer() {
        logChannel();
        TestPlayer a = admin("Watcher");
        TestPlayer t = h.player("Target");
        TestPlayer bystander = h.player("Other");
        h.store(PlayerRecord.linked(bystander.id, "Other", AuthHarness.DISCORD_ID));
        String button = notMeId(t);
        h.store(h.storage.peek(t.id).get().withBackupHashes(Java8.listOf("h1")).withTrustedIp("ip", h.clock.millis()
                + 3_600_000L));
        online(t);
        h.records.put(t.id, h.storage.peek(t.id).get(), null);
        t.join();
        h.scheduler.runPending();

        ButtonResponse r = h.gateway.clickNotMe(button, AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertTrue(r.accepted(), "the message is edited and the button goes");
        assertTrue(r.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_DONE + "]"), r.messageText());
        PlayerRecord after = h.storage.peek(t.id).orElse(null);
        assertTrue(after == null || (!after.isLinked() && after.backupHashes().isEmpty() && after.ipHash() == null),
                "removed with its trusted IP and backup codes: " + after);
        assertEquals(AuthHarness.DISCORD_ID, h.storage.peek(bystander.id).get().discordId(),
                "another player of the same account keeps the link");
        assertTrue(a.got(MessageKeys.ADMIN_ANNOUNCE_NOT_ME));
        assertTrue(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_LOG_NOT_ME + "]")));
        // 24 Nov (owner): the login that was waiting for that account was never approved: it is ended, not let in
        assertTrue(t.kickedWith(MessageKeys.LINK_NOT_ME_KICK), "the waiting login is kicked: " + t.kicks);
        assertFalse(t.got(MessageKeys.CHALLENGE_RELEASED_BY_ADMIN), "no administrator released anyone");
        assertFalse(h.sessions.isHeld(t.id), "the challenge to that account ended");
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty(), "nobody passed the check: no event");
        assertFalse(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_ADMIN_VERIFIED
                + "]")), "and no 'account was authenticated' log line");
    }

    @Test
    void notMeTellsAnOnlinePlayerWhoIsNotWaitingAndLeavesThemInTheGame() {
        TestPlayer t = h.player("Target");
        t.join(); // not linked yet: in the game, not held
        online(t);
        String button = notMeId(t);
        h.scheduler.runPending();
        ButtonResponse r = h.gateway.clickNotMe(button, AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertTrue(r.accepted());
        assertTrue(t.got(MessageKeys.LINK_NOT_ME_REMOVED), "the player is told in chat");
        assertTrue(t.kicks.isEmpty(), "nobody was waiting: no kick");
    }

    @Test
    void notMeKeepsARequiredPlayerHeldForAnAdministrator() {
        TestPlayer t = h.player("Target");
        t.permissions.add("discord2fa.required");
        String button = notMeId(t);
        online(t);
        h.records.put(t.id, h.storage.peek(t.id).get(), null);
        t.join();
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(t.id, AuthSession.Kind.CHALLENGE));
        h.gateway.clickNotMe(button, AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(t.id, AuthSession.Kind.LINK_REQUIRED), "held until an administrator adds them");
        assertTrue(t.kicks.isEmpty(), t.kicks.toString());
        assertTrue(h.events(AuthCompleteEvent.class).isEmpty());
    }

    @Test
    void anAdminRemovalStillLetsAWaitingPlayerIn() {
        TestPlayer actor = admin("Actor");
        TestPlayer t = h.player("Target");
        h.store(PlayerRecord.linked(t.id, "Target", AuthHarness.DISCORD_ID));
        online(t);
        t.join();
        h.scheduler.runPending();
        assertTrue(h.sessions.isHeldAs(t.id, AuthSession.Kind.CHALLENGE));
        h.auth.adminUnlink(t.id, "Target", null, actor.player).join();
        h.scheduler.runPending();
        assertFalse(h.sessions.isHeld(t.id));
        assertTrue(t.got(MessageKeys.CHALLENGE_RELEASED_BY_ADMIN), "the administrator's own removal: unchanged");
        assertTrue(t.kicks.isEmpty());
    }

    @Test
    void notMeRefusesAWrongUserAStaleLinkAndAnExpiredButton() {
        TestPlayer t = h.player("Target");
        String button = notMeId(t);
        ButtonResponse wrong = h.gateway.clickNotMe(button, AuthHarness.OTHER_DISCORD_ID);
        assertFalse(wrong.accepted(), "someone else: ephemeral answer, nothing removed");
        assertEquals(AuthHarness.DISCORD_ID, h.storage.peek(t.id).get().discordId());

        // the player was re-linked meanwhile: the old button names a link that is gone
        adminLink(t, AuthHarness.DISCORD_ID, "alice", null);
        ButtonResponse stale = h.gateway.clickNotMe(button, AuthHarness.DISCORD_ID);
        assertTrue(stale.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_INVALID + "]"), stale.messageText());
        assertTrue(h.storage.peek(t.id).get().isLinked(), "the newer link stays");

        String fresh = h.gateway.notices.get(h.gateway.notices.size() - 1)[2];
        h.clock.advance(Duration.ofDays(7).plusMinutes(1));
        ButtonResponse expired = h.gateway.clickNotMe(fresh, AuthHarness.DISCORD_ID);
        assertTrue(expired.accepted(), "the button is removed");
        assertTrue(expired.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_EXPIRED + "]"));
        assertTrue(h.storage.peek(t.id).get().isLinked());

        ButtonResponse junk = h.gateway.listener().onNotMe("not-a-reference", AuthHarness.DISCORD_ID).join();
        assertTrue(junk.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_INVALID + "]"));
    }

    @Test
    void notMeWorksAfterARestart() {
        TestPlayer t = h.player("Target");
        String button = notMeId(t);
        // a new AuthService on the same storage (the restart): no memory of the DM, only the stored link
        AuthHarness after = new AuthHarness();
        PlayerRecord stored = h.storage.peek(t.id).get();
        after.store(stored);
        after.clock.advanceMillis(h.clock.millis() - after.clock.millis());
        TestPlayer watcher = after.player("Watcher");
        watcher.permissions.add("discord2fa.admin");
        when(after.server.getOnlinePlayers()).thenAnswer(i -> (Collection<? extends Player>) Java8.listOf(watcher.player));
        ButtonResponse r = after.gateway.clickNotMe(button, AuthHarness.DISCORD_ID);
        after.scheduler.runPending();
        assertTrue(r.messageText().startsWith("[" + MessageKeys.DISCORD_NOT_ME_DONE + "]"), r.messageText());
        assertFalse(after.storage.peek(t.id).map(PlayerRecord::isLinked).orElse(false));
        // 24 Nov: the @username stored with the link is used; the name memory is empty after a restart
        assertTrue(watcher.messages.stream().anyMatch(m -> m.startsWith("[" + MessageKeys.ADMIN_ANNOUNCE_NOT_ME + "]")
                && m.contains("d=alice ")), "the announcement names @alice, not the id: " + watcher.messages);
    }

    @Test
    void codeAndSelfLinksGetNoButton() {
        TestPlayer t = h.player("Target");
        LinkRequests.Request code = h.linkRequests.createAdmin(t.id, "Target", Duration.ofHours(24));
        h.auth.onLinkCommand(LinkRequests.display(code), AuthHarness.DISCORD_ID, "alice").join();
        h.scheduler.runPending();
        assertTrue(h.gateway.notices.isEmpty(), "a redeemed code keeps the plain test DM");
        assertNull(h.storage.peek(t.id).get().linkRef(), "no reference: no button can name this link");
    }

    // ------------------------------------------------------------------ A7.2 link codes

    @Test
    void aRedeemedCodeIsAnnouncedWithUndoAndTheOldApproverIsTold() {
        logChannel();
        TestPlayer a = admin("Watcher");
        TestPlayer t = h.player("Target");
        h.store(PlayerRecord.linked(t.id, "Target", AuthHarness.OTHER_DISCORD_ID));
        LinkRequests.Request code = h.linkRequests.createAdmin(t.id, "Target", Duration.ofHours(24));
        String reply = h.auth.onLinkCommand(LinkRequests.display(code), AuthHarness.DISCORD_ID, "alice").join();
        h.scheduler.runPending();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_SUCCESS + "]"), reply);
        assertTrue(a.got(MessageKeys.ADMIN_ANNOUNCE_CODE_LINK));
        assertTrue(a.messages.stream().anyMatch(m -> m.contains("d=alice ")), "with the Discord @username");
        assertTrue(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_LOG_CODE_LINK
                + "]")));
        assertTrue(h.calls(FakeGateway.Kind.DM).stream().anyMatch(c -> c.target().equals(AuthHarness.OTHER_DISCORD_ID)
                && c.text().startsWith("[" + MessageKeys.DISCORD_LINK_REPLACED + "]")), "old approver told");
        assertEquals("alice", h.storage.peek(t.id).get().pendingNotice(), "the player hears it at the next join");
    }

    @Test
    void aFailedTestDmKeepsTheCodeValid() {
        TestPlayer t = h.player("Target");
        LinkRequests.Request code = h.linkRequests.createAdmin(t.id, "Target", Duration.ofHours(24));
        h.gateway.setDirectMessageResult(DeliveryResult.NO_MUTUAL_GUILD);
        String reply = h.auth.onLinkCommand(LinkRequests.display(code), AuthHarness.DISCORD_ID, "alice").join();
        h.scheduler.runPending();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_TEST_FAILED + "]"), reply);
        assertTrue(h.linkRequests.pendingAdminFor(t.id).isPresent(), "still valid, nothing linked");
        assertFalse(h.storage.peek(t.id).isPresent());
    }

    // ------------------------------------------------------------------ A7.3 self-link

    @Test
    void aSelfLinkIsAnnouncedToOnlineAdminsAndTheLog() {
        logChannel();
        TestPlayer a = admin("Watcher");
        TestPlayer p = h.player("Pat");
        p.join();
        LinkRequests.Request code = h.linkRequests.create(p.id, "Pat");
        h.auth.onLinkCommand(code.code(), AuthHarness.DISCORD_ID, "patdiscord").join();
        h.scheduler.runPending();
        assertTrue(a.got(MessageKeys.ADMIN_ANNOUNCE_SELF_LINK));
        assertTrue(adminCalls().stream().anyMatch(c -> c.text().startsWith("[" + MessageKeys.DISCORD_LOG_SELF_LINK
                + "]")));
        assertNull(h.storage.peek(p.id).get().pendingNotice(), "the player did it: no notice");
        assertFalse(p.got(MessageKeys.LINK_ADMIN_NOTICE));
    }

    @Test
    void aRequiredPlayerIsHeldForAnAdministratorAndAdminsAreTold() {
        TestPlayer a = admin("Watcher");
        TestPlayer mod = h.player("Mod");
        mod.permissions.add(AuthService.PERMISSION_REQUIRED);
        mod.join();
        assertTrue(h.sessions.isHeldAs(mod.id, AuthSession.Kind.LINK_REQUIRED));
        assertTrue(mod.got(MessageKeys.LINK_REQUIRED_ADMIN), "told to ask an administrator, self-service on or not");
        assertFalse(mod.got(MessageKeys.LINK_REQUIRED));
        assertTrue(a.got(MessageKeys.ADMIN_ANNOUNCE_WAITING));
    }

    // ------------------------------------------------------------------ A7.4 DiscordSRV F1 / F2

    volatile ExternalLinkSource.Lookup next = ExternalLinkSource.Lookup.failed();

    void discordSrv() {
        h.spec.discordSrvLinks = true;
        h.apply();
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
            public ExternalLinkSource.Lookup lookup(java.util.UUID playerId, Duration timeout) {
                return next;
            }
        });
    }

    @Test
    void selfLinkIsRefusedWhileTheDiscordSrvLookupFailed() {
        discordSrv();
        TestPlayer p = h.player("Pat");
        next = ExternalLinkSource.Lookup.failed();
        assertTrue(p.join().allowed(), "never seen with a DiscordSRV link: joins (fail-open)");
        assertTrue(h.logged(java.util.logging.Level.WARNING, "joins without a Discord check"), "logged loudly");
        RecordCache.Entry e = h.records.get(p.id).get();
        assertTrue(e.externalUnchecked());
        assertNotNull(h.auth.selfLinkBlock(p.id));
        LinkRequests.Request code = h.linkRequests.create(p.id, "Pat"); // made before (or by another path)
        String reply = h.auth.onLinkCommand(code.code(), AuthHarness.DISCORD_ID, "pat").join();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_UNCHECKED + "]"), reply);
        assertFalse(h.storage.peek(p.id).map(PlayerRecord::isLinked).orElse(false), "no own link in that window");

        p.quit();
        next = ExternalLinkSource.Lookup.notLinked();
        TestPlayer again = h.samePlayerAgain(p);
        again.join();
        assertNull(h.auth.selfLinkBlock(p.id), "a checked login may link");

        again.quit();
        next = ExternalLinkSource.Lookup.linked(AuthHarness.OTHER_DISCORD_ID);
        TestPlayer third = h.samePlayerAgain(p);
        third.join();
        assertNotNull(h.auth.selfLinkBlock(p.id), "never over a DiscordSRV link (A7.6 row 4)");
    }

    @Test
    void theLoginWithOneDoubtfulNotLinkedAnswerCannotSelfLink() {
        discordSrv();
        TestPlayer c = h.player("Carol");
        h.store(new PlayerRecord(c.id, "Carol", null, null, 0L, Java8.listOf(), 0, 0L, AuthHarness.DISCORD_ID));
        next = ExternalLinkSource.Lookup.notLinked();
        assertTrue(c.join().allowed());
        assertNotNull(h.auth.selfLinkBlock(c.id), "the stored DiscordSRV link is not overridden after one answer");
        LinkRequests.Request code = h.linkRequests.create(c.id, "Carol");
        String reply = h.auth.onLinkCommand(code.code(), AuthHarness.OTHER_DISCORD_ID, "x").join();
        assertTrue(reply.startsWith("[" + MessageKeys.DISCORD_LINK_UNCHECKED + "]"), reply);
        c.quit();
        TestPlayer again = h.samePlayerAgain(c);
        assertTrue(again.join().allowed()); // the second answer forgets the DiscordSRV link
        assertNull(h.auth.selfLinkBlock(c.id), "after two answers the player may enable 2FA");
    }

    @Test
    void oneNotLinkedAnswerKeepsCodesTwoInARowClearAndALinkedAnswerResets() {
        discordSrv();
        TestPlayer c = h.player("Carol");
        h.store(new PlayerRecord(c.id, "Carol", null, h.ipHash(AuthHarness.IP), h.clock.millis() + 3_600_000L,
                Java8.listOf("code1"), 0, 0L, AuthHarness.DISCORD_ID));
        next = ExternalLinkSource.Lookup.notLinked();
        assertTrue(c.preLogin().allowed());
        PlayerRecord once = h.storage.peek(c.id).get();
        assertEquals(AuthHarness.DISCORD_ID, once.discordSrvId());
        assertEquals(1, once.backupHashes().size(), "codes kept after one answer");
        assertNull(once.ipHash(), "only the trusted IP goes");
        h.records.remove(c.id);

        next = ExternalLinkSource.Lookup.linked(AuthHarness.DISCORD_ID); // back: the count resets
        assertTrue(c.preLogin().allowed());
        assertEquals(0, h.storage.peek(c.id).get().discordSrvMisses());
        h.records.remove(c.id);

        next = ExternalLinkSource.Lookup.notLinked();
        assertTrue(c.preLogin().allowed());
        h.records.remove(c.id);
        assertEquals(1, h.storage.peek(c.id).get().backupHashes().size());
        assertTrue(c.preLogin().allowed());
        PlayerRecord gone = h.storage.peek(c.id).orElse(null);
        assertTrue(gone == null || (gone.discordSrvId() == null && gone.backupHashes().isEmpty()),
                "two answers in a row: forgotten: " + gone);
    }
}
