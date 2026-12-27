package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.ChatSpacing;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.FakeGateway;
import org.bukkit.ChatColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A6 follow-up (22 Nov, evening): (1) the v4 lines of a block take the indent of the v3 text they join; (2) a start
 * text begun inside {@code PlayerJoinEvent} comes after the server's join line (one tick later), while the hold, the
 * seat, the timer and the Discord message are in place at once.
 */
class A6FollowUpTest {

    private static final String JOIN_LINE = "§eSteve joined the game";

    private final AuthHarness h = new AuthHarness();

    @AfterEach
    void tearDown() {
        ChatSpacing.reset();
    }

    // ------------------------------------------------------------------ helpers

    /** The bundled texts with some keys replaced. */
    private static Messages texts(String... pairs) {
        Messages bundled = A6FlowTest.bundled();
        Map<String, String> map = new LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            map.put(k, bundled.raw(k));
        }
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return new Messages("en", map);
    }

    private static int indent(String line) {
        String visible = ChatColor.stripColor(line);
        int n = 0;
        while (n < visible.length() && visible.charAt(n) == ' ') {
            n++;
        }
        return n;
    }

    private static String lineWith(TestPlayer p, String part) {
        for (String m : p.messages) {
            if (ChatColor.stripColor(m).contains(part)) {
                return m;
            }
        }
        return null;
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (ChatColor.stripColor(lines.get(i)).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    /** Join without the next tick: the state right after the join event, before the server's join line. */
    private void joinEventOnly(TestPlayer p) {
        assertTrue(p.preLogin().allowed());
        h.auth.onJoin(p.player);
    }

    private void spacing() {
        ChatSpacing.install(() -> h.settings.presentation().chatSpacing());
        h.scheduler.runTimer(ChatSpacing::tick, 1L, 1L);
    }

    // ------------------------------------------------------------------ (1) alignment: pure rule

    @Test
    void theIndentIsTheLeadingSpaceTheNonBlankLinesShare() {
        Messages m = texts();
        List<String> format1 = m.lines(MessageKeys.CHALLENGE_START_CODE, "seconds", "60");
        assertEquals(" ", ChatSpacing.indentOf(format1), "the v3 format-1 renders with one leading space");
        assertEquals("", ChatSpacing.indentOf(m.lines(MessageKeys.CHALLENGE_BOT_UNAVAILABLE)));
        assertEquals("", ChatSpacing.indentOf(java.util.Arrays.asList("§8§l- a", " §8§l- b")), "not shared");
        assertEquals("  ", ChatSpacing.indentOf(java.util.Arrays.asList(" ", "§8  - a", "  §6b")), "colours ignored");
        assertEquals(" §8§l- §6x", ChatSpacing.align("§8§l- §6x", " "));
        assertEquals(" §8x", ChatSpacing.align(" §8x", " "), "indented already: unchanged");
        assertEquals("§8", ChatSpacing.align("§8", "  "), "blank line: unchanged");
        assertEquals("§8x", ChatSpacing.align("§8x", ""), "no indent: unchanged");
    }

    // ------------------------------------------------------------------ (1) alignment in the flow

    @Test
    void theApproveHintAlignsWithTheV3StartText() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        String hint = lineWith(p, "Or press Approve");
        String sent = lineWith(p, "We sent a code");
        assertNotNull(hint);
        assertNotNull(sent);
        assertEquals(1, indent(sent), "the v3 text as rendered");
        assertEquals(indent(sent), indent(hint), "aligned: " + p.messages);
        assertEquals(" " + h.messages.get(MessageKeys.LOGIN_APPROVE_HINT), hint);
    }

    @Test
    void anOwnersStartTextWithoutTheLeadingSpaceKeepsTheHintAtTheMargin() {
        h.messages = texts(MessageKeys.CHALLENGE_START_BOTH, "&8&l- &6Type &f/auth <code>&6.%nl%&8&l- &6You have"
                + " %countdown% seconds!");
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(h.messages.get(MessageKeys.LOGIN_APPROVE_HINT), lineWith(p, "Or press Approve"));
        assertEquals(0, indent(lineWith(p, "Type /auth")));
    }

    @Test
    void codeAndButtonStartsSendOnlyTheirTextAndV3RemindersAlignTheCountdown() {
        h.platform.missing.add(Capability.ACTION_BAR);
        h.messages = texts();
        h.spec.mode = Settings.Mode.BUTTON;
        h.spec.presentation = new Settings.Presentation(true, Settings.ReminderStyle.V3, 10, true, true);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(h.messages.lines(MessageKeys.CHALLENGE_START_BUTTON, "seconds", "60"), p.messages,
                "button start: the text alone");
        p.messages.clear();
        h.seconds(10); // V3 reminder at 50 s: button-message + the countdown line (no action bar)
        String countdown = lineWith(p, "50 seconds left");
        assertNotNull(countdown, p.messages.toString());
        assertEquals(1, indent(countdown), "aligned with button-message");
        assertEquals(indent(lineWith(p, "Press Approve")), indent(countdown));

        TestPlayer q = h.player("Alex");
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        h.link(q);
        q.join();
        assertEquals(h.messages.lines(MessageKeys.CHALLENGE_START_CODE, "seconds", "60"), q.messages,
                "code start: format-1 alone, untouched");
    }

    @Test
    void lockedStartAndItsV3ReminderAlign() {
        h.platform.missing.add(Capability.ACTION_BAR);
        h.messages = texts();
        h.spec.presentation = new Settings.Presentation(true, Settings.ReminderStyle.V3, 10, true, true);
        h.apply();
        TestPlayer p = h.player("Steve");
        PlayerRecord r = PlayerRecord.linked(p.id, p.name, AuthHarness.DISCORD_ID);
        for (int i = 0; i < h.spec.maxAttempts; i++) {
            r = r.withFailedAttempt(h.clock.millis(), Duration.ofMinutes(h.spec.windowMinutes).toMillis());
        }
        h.store(r);
        p.join();
        assertTrue(p.got(MessageKeys.CHALLENGE_START_LOCKED) || lineWith(p, "codes are locked") != null,
                p.messages.toString());
        assertEquals(h.messages.lines(MessageKeys.CHALLENGE_START_LOCKED, "seconds", "60"), p.messages,
                "locked start: the text alone (no approve hint)");
        p.messages.clear();
        h.seconds(10);
        assertEquals(1, indent(lineWith(p, "50 seconds left")), p.messages.toString());
    }

    @Test
    void botOfflineStartAlignsTheCountdownWithTheOwnersText() {
        h.platform.missing.add(Capability.ACTION_BAR);
        h.gateway.setReady(false);
        h.messages = texts();
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(0, indent(lineWith(p, "60 seconds left")), "bundled bot-unavailable: no indent, none added");

        h.messages = texts(MessageKeys.CHALLENGE_BOT_UNAVAILABLE, " &8&l- &cNo bot!%nl% &8&l- &6Use &f/auth"
                + " <backup code>&6.");
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        assertEquals(1, indent(lineWith(q, "60 seconds left")), "an owner's indented text: aligned " + q.messages);
    }

    @Test
    void afterTheLoginPluginTheStepTwoLineAlignsWithTheStartText() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        h.auth.setLoginPluginActive(true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.auth.onLoginPluginLogin(p.player);
        h.scheduler.tick(AuthService.LOGIN_PLUGIN_DELAY_TICKS);
        h.scheduler.runPending();
        String step2 = lineWith(p, "Password accepted");
        assertNotNull(step2, p.messages.toString());
        assertEquals(1, indent(step2));
        assertEquals(indent(lineWith(p, "We sent a code")), indent(step2));
        assertTrue(indexOf(p.messages, "Password accepted") < indexOf(p.messages, "We sent a code"));
    }

    @Test
    void linkRequiredStartAlignsTheBotOfflineLine() {
        // A7.3: the pre-A7 self-enrolment of required players, reachable through LinkPolicy decision point (a)
        io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(false, true);
        try {
            h.gateway.setReady(false);
            h.messages = texts(MessageKeys.LINK_REQUIRED, " &8&l- &6Link your account!%nl% &8&l- &6Type"
                    + " &f/discord2fa enable&6.");
            h.apply();
            TestPlayer p = h.player("Steve");
            p.permissions.add("discord2fa.required");
            p.join();
            assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.LINK_REQUIRED));
            assertEquals(1, indent(lineWith(p, "bot is offline right now")), p.messages.toString());
    
            h.messages = texts();
            TestPlayer q = h.player("Alex");
            q.permissions.add("discord2fa.required");
            q.join();
            assertEquals(0, indent(lineWith(q, "bot is offline right now")), "bundled link text: unchanged");
        } finally {
            io.github.eylexlive.discord2fa.core.LinkPolicy.setForTests(true, true);
        }
    }

    @Test
    void theDeliveryReportFollowsTheOwnersV3Indent() {
        h.messages = texts(MessageKeys.DELIVERY_ERROR, " &8&l- &6Error while sending message to your Discord!");
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(1, indent(lineWith(p, "direct messages are closed")), p.messages.toString());
        assertEquals(1, indent(lineWith(p, "You can still use")));
        h.messages = texts();
        TestPlayer q = h.player("Alex");
        h.link(q);
        q.join();
        assertEquals(0, indent(lineWith(q, "direct messages are closed")), "bundled: unchanged");
    }

    @Test
    void standAloneLinesKeepTheirAlignment() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(20);
        p.auth("000000");
        assertEquals(h.messages.get(MessageKeys.LOGIN_REMINDER_BOTH, "seconds", "40 seconds"),
                lineWith(p, "40 seconds left"));
        assertEquals(0, indent(lineWith(p, "Invalid code")));
    }

    // ------------------------------------------------------------------ (2) the start block after the join line

    @Test
    void theHoldIsCompleteInTheJoinEventAndTheTextComesAfterTheJoinLine() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        spacing();
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        // in the join event: held, seated, timer running, Discord message sent; no chat line, no title yet
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.CHALLENGE), "restrictions active at once");
        assertNotNull(h.platform.vehicleOf(p.player), "seated at once");
        assertTrue(h.scheduler.activeTimedTasks() >= 2, "countdown timer and the deferred text scheduled");
        assertEquals(1, h.calls(FakeGateway.Kind.APPROVAL).size(), "the Discord message is not delayed");
        assertTrue(p.messages.isEmpty(), "nothing in chat inside the join event: " + p.messages);
        assertTrue(h.platform.titles.isEmpty(), "the title waits too");
        // the server broadcasts the join line after the join handlers, then the next tick comes
        p.player.sendMessage(JOIN_LINE);
        h.scheduler.runPending();
        p.afterJoinBroadcast();
        List<String> shown = p.messages;
        assertEquals(JOIN_LINE, shown.get(0));
        assertTrue(ChatSpacing.isBlank(shown.get(1)), "one blank line after the join line: " + shown);
        assertFalse(ChatSpacing.isBlank(shown.get(2)), "exactly one: " + shown);
        assertTrue(ChatColor.stripColor(shown.get(2)).contains("Discord 2FA |"), shown.toString());
        assertEquals(1, h.platform.titles.size(), "title with the text");
        assertTrue(indexOf(shown, "Or press Approve") > 2);
    }

    @Test
    void aDeliveryFailureInsideTheJoinEventComesAfterTheStartBlock() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        spacing();
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        h.scheduler.runPending(); // the report's hop back to the server thread runs before the deferred text
        p.player.sendMessage(JOIN_LINE);
        p.afterJoinBroadcast();
        int prompt = indexOf(p.messages, "Discord 2FA |");
        int closed = indexOf(p.messages, "direct messages are closed");
        assertTrue(prompt > 0 && closed > prompt, "start block first, then the report: " + p.messages);
        assertTrue(ChatSpacing.isBlank(p.messages.get(closed - 2)), "the report is its own block: " + p.messages);
        assertEquals(1, countText(p, "direct messages are closed"), "reported once");
    }

    @Test
    void aSynchronousDeliveryFailureIsQueuedBehindTheStartBlock() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        h.gateway.setReady(true);
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        h.gateway.setDeferredSends(true); // nothing completes yet ...
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        h.gateway.completePendingSends(); // ... then the result arrives before the next tick
        h.scheduler.runPending();
        p.afterJoinBroadcast();
        int prompt = indexOf(p.messages, "Discord 2FA |");
        int closed = indexOf(p.messages, "direct messages are closed");
        assertTrue(prompt >= 0 && closed > prompt, p.messages.toString());
    }

    @Test
    void aFastApproveBeforeTheTextShowsOnlyTheSuccess() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        h.gateway.click(ButtonIds.Action.APPROVE, h.sessionIdOf(p), AuthHarness.DISCORD_ID);
        h.scheduler.runPending();
        p.afterJoinBroadcast();
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(-1, indexOf(p.messages, "Discord 2FA |"), "the start text is dropped: " + p.messages);
        assertTrue(p.messages.contains(h.messages.get(MessageKeys.CHALLENGE_APPROVED)), "the success text: " + p.messages);
        assertEquals(1, h.platform.titles.size(), "only the success title, not the hold title: " + h.platform.titles);
    }

    @Test
    void theStartTextIsDroppedWhenThePlayerLeftFirst() {
        h.messages = texts();
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        p.quit();
        p.afterJoinBroadcast();
        assertTrue(p.messages.isEmpty(), p.messages.toString());
        assertTrue(h.platform.titles.isEmpty());
    }

    @Test
    void anAuthBeforeTheNextTickSendsTheStartTextFirst() {
        h.messages = texts();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        spacing();
        TestPlayer p = h.player("Steve");
        h.link(p);
        joinEventOnly(p);
        p.player.sendMessage(JOIN_LINE);
        h.auth.submitCode(p.player, "000000");
        int prompt = indexOf(p.messages, "Discord 2FA |");
        int wrong = indexOf(p.messages, "Invalid code");
        assertTrue(prompt > 0 && wrong > prompt, p.messages.toString());
        p.afterJoinBroadcast();
        assertEquals(1, countText(p, "Discord 2FA |"), "sent once");
    }

    @Test
    void linkRequiredTextWaitsForTheJoinLineToo() {
        h.messages = texts();
        h.apply();
        TestPlayer p = h.player("Steve");
        p.permissions.add("discord2fa.required");
        joinEventOnly(p);
        assertTrue(h.sessions.isHeldAs(p.id, AuthSession.Kind.LINK_REQUIRED));
        assertTrue(p.messages.isEmpty());
        p.player.sendMessage(JOIN_LINE);
        p.afterJoinBroadcast();
        assertEquals(JOIN_LINE, p.messages.get(0));
        assertTrue(indexOf(p.messages, "must be protected") > 0);
    }

    @Test
    void outsideTheJoinEventTheTextIsSentAtOnce() {
        h.messages = texts();
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.auth.onQuit(p.player);
        TestPlayer again = h.samePlayerAgain(p);
        again.preLogin();
        h.auth.begin(again.player); // an administrator / API start: no join line to wait for
        assertTrue(indexOf(again.messages, "Discord 2FA |") >= 0, "sent in the same call: " + again.messages);
    }

    private static int countText(TestPlayer p, String part) {
        int n = 0;
        for (String m : new ArrayList<>(p.messages)) {
            if (ChatColor.stripColor(m).contains(part)) {
                n++;
            }
        }
        return n;
    }
}
