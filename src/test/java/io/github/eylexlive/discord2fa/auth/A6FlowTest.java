package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.ChatSpacing;
import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A6.1 / A6.3 / A6.4 in the flow: spacing, COMPACT reminders, titles and sounds. */
class A6FlowTest {

    private final AuthHarness h = new AuthHarness();

    @AfterEach
    void tearDown() {
        ChatSpacing.reset();
    }

    /** "s=40 seconds" values of a key, in order. */
    private static List<String> secondsOf(TestPlayer p, String key) {
        List<String> out = new ArrayList<>();
        for (String m : p.messages) {
            if (m.startsWith("[" + key + "]")) {
                int s = m.indexOf("s=") + 2;
                out.add(m.substring(s, m.indexOf(" a=", s)));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ A6.3 reminders

    @Test
    void compactWithAnActionBarSendsTheInstructionOnceThenTwoShortLinesAndNothingAtTheEnd() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(1, p.count(MessageKeys.CHALLENGE_START_BOTH));
        assertEquals(1, p.count(MessageKeys.LOGIN_APPROVE_HINT));
        h.seconds(59);
        assertEquals(Arrays.asList("40 seconds", "20 seconds"), secondsOf(p, MessageKeys.LOGIN_REMINDER_BOTH));
        assertEquals(1, p.count(MessageKeys.CHALLENGE_START_BOTH), "the full block only once");
        assertEquals(0, p.count(MessageKeys.CHALLENGE_COUNTDOWN), "no format-2 in COMPACT");
        assertEquals(0, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT), "nothing in chat in the last seconds");
        assertTrue(h.platform.actionBars.size() >= 59, "the action bar counts every second");
    }

    @Test
    void successfulVerificationClearsTheCountdownOnceAndStopsUpdates() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.platform.actionBars.get(0).startsWith("[" + MessageKeys.CHALLENGE_COUNTDOWN_BAR + "]"));
        p.auth(h.sessions.byPlayer(p.id).get().code());
        h.seconds(2);
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(2, h.platform.actionBars.size());
        assertEquals("", h.platform.actionBars.get(1));
    }

    @Test
    void releaseLeavesDisabledOrExpiredActionBarsAlone() {
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.clock.advanceMillis(4000L); // no countdown tick during a stalled server thread
        assertTrue(h.auth.adminRelease(p.player, null));
        assertEquals(1, h.platform.actionBars.size());

        TestPlayer other = h.player("Alex");
        h.messages = new Messages("en", java.util.Collections.singletonMap(MessageKeys.CHALLENGE_COUNTDOWN_BAR, ""));
        h.link(other);
        other.join();
        assertTrue(h.auth.adminRelease(other.player, null));
        assertEquals(1, h.platform.actionBars.size(), "no countdown was sent for Alex, so don't clear their bar");
    }

    @Test
    void compactWithoutAnActionBarCarriesTheSecondsAndAnnouncesTheEnd() {
        h.platform.missing.add(Capability.ACTION_BAR);
        h.gateway.setReady(false); // bot offline: backup codes only
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(Arrays.asList("60 seconds"), secondsOf(p, MessageKeys.CHALLENGE_COUNTDOWN_SHORT),
                "the start block carries the seconds");
        h.seconds(59);
        assertEquals(Arrays.asList("40 seconds", "20 seconds"), secondsOf(p, MessageKeys.LOGIN_REMINDER_BACKUP));
        assertEquals(Arrays.asList("60 seconds", "10 seconds", "5 seconds"),
                secondsOf(p, MessageKeys.CHALLENGE_COUNTDOWN_SHORT));
        assertEquals(1, p.count(MessageKeys.CHALLENGE_BOT_UNAVAILABLE), "the full text only at the start");
    }

    @Test
    void compactAfterAFailedDmRemindsOfTheBackupCode() {
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        h.gateway.setDeliveryResult(DeliveryResult.DMS_CLOSED);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(1, p.count(MessageKeys.DELIVERY_DMS_CLOSED), "the failure is reported once");
        h.seconds(30);
        assertEquals(Arrays.asList("40 seconds"), secondsOf(p, MessageKeys.LOGIN_REMINDER_BACKUP));
        assertEquals(0, p.count(MessageKeys.LOGIN_REMINDER_BOTH), "never 'type the code' after a failed DM");
        assertEquals(1, p.count(MessageKeys.DELIVERY_DMS_CLOSED));
    }

    @Test
    void compactReminderFollowsTheModeAndTheInterval() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.presentation = new Settings.Presentation(true, Settings.ReminderStyle.COMPACT, 15, true, true);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(59);
        assertEquals(Arrays.asList("45 seconds", "30 seconds", "15 seconds"),
                secondsOf(p, MessageKeys.LOGIN_REMINDER_CODE));
        TestPlayer q = h.player("Alex"); // BUTTON mode: no code
        h.spec.mode = Settings.Mode.BUTTON;
        h.apply();
        h.link(q);
        q.join();
        h.seconds(16);
        assertEquals(Arrays.asList("45 seconds"), secondsOf(q, MessageKeys.LOGIN_REMINDER));
    }

    @Test
    void v3StyleWithTheNewIntervalRepeatsTheFullTextEveryTwentySeconds() {
        h.spec.mode = Settings.Mode.BOTH;
        h.spec.presentation = new Settings.Presentation(true, Settings.ReminderStyle.V3, 20, true, true);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(59);
        assertEquals(Arrays.asList("40 seconds", "20 seconds"), secondsOf(p, MessageKeys.CHALLENGE_COUNTDOWN));
        assertEquals(5, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT), "last seconds: one short line each (A5.1.4)");
        assertEquals(0, p.count(MessageKeys.LOGIN_REMINDER_BOTH));
    }

    @Test
    void aHoldShorterThanTheIntervalShowsTheStartAndTheBarOnly() {
        h.spec.timeoutSeconds = 10;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(9);
        assertEquals(1, p.count(MessageKeys.CHALLENGE_START_BUTTON));
        assertEquals(0, p.count(MessageKeys.LOGIN_REMINDER));
        assertEquals(0, p.count(MessageKeys.CHALLENGE_COUNTDOWN_SHORT));
        h.seconds(2);
        assertTrue(p.kickedWith(MessageKeys.CHALLENGE_TIMEOUT_KICK));
    }

    // ------------------------------------------------------------------ A6.4 titles and sounds

    @Test
    void titleAtTheStartTitleAndSoundOnSuccessSoundOnAWrongCode() {
        h.spec.mode = Settings.Mode.CODE;
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertEquals(1, h.platform.titles.size());
        assertTrue(h.platform.titles.get(0).startsWith("[" + MessageKeys.TITLE_HOLD + "]"));
        assertTrue(h.platform.titles.get(0).contains("|[" + MessageKeys.TITLE_HOLD_SUBTITLE + "]"));
        p.auth("000000x");
        assertEquals(Arrays.asList(Platform.Cue.WRONG_CODE), h.platform.sounds);
        p.auth(h.sessions.byPlayer(p.id).get().code());
        assertFalse(h.sessions.isHeld(p.id));
        assertEquals(Arrays.asList(Platform.Cue.WRONG_CODE, Platform.Cue.SUCCESS), h.platform.sounds);
        assertEquals(2, h.platform.titles.size());
        assertTrue(h.platform.titles.get(1).startsWith("[" + MessageKeys.TITLE_SUCCESS + "]"));
    }

    @Test
    void botOfflineHoldTitleNamesTheBackupCode() {
        h.gateway.setReady(false);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.platform.titles.get(0).contains("|[" + MessageKeys.TITLE_HOLD_SUBTITLE_BACKUP + "]"));
    }

    @Test
    void titlesAndSoundsCanBeSwitchedOff() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.presentation = new Settings.Presentation(true, Settings.ReminderStyle.COMPACT, 20, false, false);
        h.apply();
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        p.auth("000000x");
        p.auth(h.sessions.byPlayer(p.id).get().code());
        assertTrue(h.platform.titles.isEmpty());
        assertTrue(h.platform.sounds.isEmpty());
    }

    @Test
    void noTitlesOrSoundsForBedrockPlayers() {
        h.spec.mode = Settings.Mode.CODE;
        h.spec.bedrockPolicy = Settings.BedrockPolicy.REQUIRE; // checked like Java players
        h.apply();
        h.auth.setBedrockCheck(uuid -> true);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        assertTrue(h.sessions.isHeld(p.id));
        p.auth("000000x");
        p.auth(h.sessions.byPlayer(p.id).get().code());
        assertTrue(h.platform.titles.isEmpty());
        assertTrue(h.platform.sounds.isEmpty());
    }

    // ------------------------------------------------------------------ A6.1 spacing in the owner's flow

    static Messages bundled() {
        try (InputStream in = A6FlowTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            YamlConfiguration y = YamlFiles.load(in);
            Map<String, String> map = new LinkedHashMap<>();
            for (String k : y.getKeys(true)) {
                if (y.isString(k)) {
                    map.put(k, y.getString(k));
                }
            }
            return new Messages("en", map);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The owner's screenshot (BOTH mode, code delivered, bundled texts): hold block, a reminder, a wrong code, the
     * success text and the no-backup-codes notice. Every block is set off by exactly one blank line, never two.
     * Writes the plain transcript to {@code target/a6-transcript-unit-both.txt} for the owner's review.
     */
    @Test
    void theOwnersFlowHasOneBlankLineBetweenBlocksAndNeverTwo() throws Exception {
        h.messages = bundled();
        h.spec.mode = Settings.Mode.BOTH;
        h.apply();
        ChatSpacing.install(() -> h.settings.presentation().chatSpacing());
        h.scheduler.runTimer(ChatSpacing::tick, 1L, 1L);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        h.seconds(20);  // the 40 s reminder
        p.auth("000000");
        h.seconds(1);
        p.auth(h.sessions.byPlayer(p.id).get().code());
        h.seconds(1);
        List<String> shown = new ArrayList<>();
        for (String m : p.messages) {
            shown.add(ChatColor.stripColor(m));
        }
        Path out = Paths.get("target", "a6-transcript-unit-both.txt");
        Files.createDirectories(out.getParent());
        Files.write(out, shown, StandardCharsets.UTF_8);

        for (int i = 1; i < shown.size(); i++) {
            assertFalse(shown.get(i).trim().isEmpty() && shown.get(i - 1).trim().isEmpty(),
                    "two blank lines in a row at " + i + ": " + shown);
        }
        assertTrue(shown.get(0).trim().isEmpty(), "the hold block is set off from the join messages");
        int wrong = indexOf(shown, "Invalid code");
        int success = indexOf(shown, "Login verified.");
        int notice = indexOf(shown, "No backup codes left.");
        int reminder = indexOf(shown, "40 seconds left");
        assertTrue(reminder > 0 && wrong > reminder && success > wrong && notice > success, shown.toString());
        for (int at : new int[] {reminder, wrong, success, notice}) {
            assertTrue(shown.get(at - 1).trim().isEmpty(), "one blank line before " + shown.get(at));
        }
        assertFalse(shown.get(indexOf(shown, "Or press Approve") - 1).trim().isEmpty(),
                "no blank line inside the hold block");
        assertTrue(shown.stream().anyMatch(line -> line.contains("40 seconds left | Approve in Discord or use /auth <code>")),
                shown.toString());
    }

    @Test
    void withChatSpacingOffNothingIsAdded() {
        h.messages = bundled();
        h.spec.presentation = new Settings.Presentation(false, Settings.ReminderStyle.COMPACT, 20, true, true);
        h.apply();
        ChatSpacing.install(() -> h.settings.presentation().chatSpacing());
        h.scheduler.runTimer(ChatSpacing::tick, 1L, 1L);
        TestPlayer p = h.player("Steve");
        h.link(p);
        p.join();
        p.auth("000000");
        h.seconds(1);
        int wrong = -1;
        for (int i = 0; i < p.messages.size(); i++) {
            if (p.messages.get(i).contains("Invalid code")) {
                wrong = i;
            }
        }
        assertTrue(wrong > 0);
        assertFalse(ChatSpacing.BLANK.equals(p.messages.get(wrong - 1)), p.messages.toString());
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }
}
