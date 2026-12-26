package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.compat.ChatStyle;
import io.github.eylexlive.discord2fa.compat.Clickable;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A6.6: every default line that carries a button (A6.2) still fits the default chat (320 px, no wrap), measured
 * with {@link HelpWidthTest#width} on the CLICKABLE rendering (the parts a player who can click receives), with the
 * widest realistic values: a 16-character name of W, codes of W, three-digit numbers. The new A6 texts without a
 * button (the COMPACT reminder lines) are measured too.
 */
class ButtonWidthTest {

    private static final String NAME = "WWWWWWWWWWWWWWWW";

    private final CommandHarness h = new CommandHarness();
    private final Messages m = h.messages.get();

    /** @return the line a clicking player sees: every part's text, colours carried as in Clickable */
    static String rendered(Clickable.Part[] parts) {
        StringBuilder sb = new StringBuilder();
        for (Clickable.Part p : parts) {
            sb.append(ChatColor.translateAlternateColorCodes('&', p.text()));
        }
        return sb.toString();
    }

    private static boolean hasButton(Clickable.Part[] parts) {
        for (Clickable.Part p : parts) {
            if (ChatColor.stripColor(ChatColor.translateAlternateColorCodes('&', p.text())).matches("\\[.+]")) {
                return true;
            }
        }
        return false;
    }

    private final List<String> measured = new ArrayList<>();

    private void fits(String what, Clickable.Part[] parts) {
        String line = rendered(parts);
        int w = HelpWidthTest.width(line);
        measured.add(w + " " + what);
        assertTrue(w <= HelpWidthTest.CHAT_WIDTH, what + " is " + w + " px wide (> 320): " + ChatColor.stripColor(line));
    }

    private Clickable.Part[] prompt(String clickKey, Clickable.Part[] buttons, String... placeholders) {
        List<String> lines = m.lines(clickKey, placeholders);
        Clickable.Part head = Clickable.Part.text(lines.get(lines.size() - 1));
        return ChatStyle.withButtons(new Clickable.Part[] {head}, buttons);
    }

    @Test
    void everyDefaultLineWithAButtonFits() {
        // help page footers
        fits("help footer 8/9", MainCommand.helpNavParts(m, 8, 9)[1]);
        fits("help footer 1/2", MainCommand.helpNavParts(m, 1, 2)[1]);
        fits("help footer 2/2", MainCommand.helpNavParts(m, 2, 2)[1]);
        fits("help footer 98/99", MainCommand.helpNavParts(m, 98, 99)[1]);
        // prompts
        Clickable.Part replace = ChatStyle.button(m, MessageKeys.BUTTON_REPLACE_CODES, "").run("/x");
        Clickable.Part get = AuthService.getBackupCodesButton(m);
        fits("confirm-replace", prompt(MessageKeys.BACKUP_CONFIRM_REPLACE_CLICK, new Clickable.Part[] {replace},
                "count", "999"));
        fits("no-codes notice", prompt(MessageKeys.BACKUP_NO_CODES_NOTICE_CLICK, new Clickable.Part[] {get}));
        fits("offer after a link", prompt(MessageKeys.BACKUP_OFFER_CLICK, new Clickable.Part[] {get}));
        fits("status backup codes 0", prompt(MessageKeys.STATUS_BACKUP_CODES, new Clickable.Part[] {get},
                "count", "0"));
        fits("verifyList page 98/99", prompt(MessageKeys.ADMIN_LIST_PAGE,
                MainCommand.pageButtons(m, 98, 99, "/discord2fa verifyList "), "page", "98", "pages", "99", "total",
                "999"));
        Clickable.Part untrust = ChatStyle.button(m, MessageKeys.BUTTON_UNTRUST, "").suggest("/x");
        Clickable.Part release = ChatStyle.button(m, MessageKeys.BUTTON_RELEASE, "").suggest("/y");
        fits("info actions", prompt(MessageKeys.ADMIN_INFO_ACTIONS, new Clickable.Part[] {untrust, release}));
        // secrets with [Copy]
        int copies = 0;
        for (Clickable.Part[] parts : MainCommand.secretParts(m, MessageKeys.BACKUP_LINE, "WWWWW-WWWWW", true, true)) {
            fits("backup code line", parts);
            copies += hasButton(parts) ? 1 : 0;
        }
        for (Clickable.Part[] parts : MainCommand.secretParts(m, MessageKeys.ADMIN_CODE_CLICK, "WWWW-WWWW", true, true,
                "player", NAME, "hours", "168")) {
            fits("admin code", parts);
            copies += hasButton(parts) ? 1 : 0;
        }
        for (Clickable.Part[] parts : MainCommand.secretParts(m, MessageKeys.ADMIN_CODE_PASS_ON_CLICK, "WWWW-WWWW", true,
                true, "player", NAME, "hours", "168")) {
            fits("tell them", parts);
            copies += hasButton(parts) ? 1 : 0;
            if (hasButton(parts)) {
                Clickable.Part last = parts[parts.length - 1];
                assertEquals("[Copy]", ChatColor.stripColor(last.text()), "the button closes the line");
                assertEquals("/link code:WWWW-WWWW", last.clickValue(), "it copies the ready sentence");
            }
        }
        List<Clickable.Part[]> self = MainCommand.secretParts(m, MessageKeys.LINK_CODE, "WWWWWW", true, true,
                "minutes", "60");
        fits("self-service code line", self.get(0));
        copies += hasButton(self.get(0)) ? 1 : 0;
        assertEquals(4, copies, "one [Copy] per secret message: " + measured);
    }

    @Test
    void helpLinesInTheirClickableFormStillFit() {
        for (List<MainCommand.HelpEntry> group : h.main.helpGroups(true, new MainCommand.OwnState(null, "1"))) {
            for (MainCommand.HelpEntry e : group) {
                if (e.kind == MainCommand.HelpEntry.TEXT) {
                    continue;
                }
                for (String line : m.lines(e.key)) {
                    Clickable.Part[] parts = MainCommand.helpLineParts(m, line, e.kind == MainCommand.HelpEntry.RUN,
                            e.command);
                    fits(e.key, parts);
                    int styled = 0;
                    for (Clickable.Part p : parts) {
                        styled += p.clickKind() != null ? 1 : 0;
                    }
                    assertEquals(1, styled, e.key + ": exactly the command is clickable");
                    assertEquals(ChatColor.stripColor(line), ChatColor.stripColor(rendered(parts)), "same words");
                }
            }
        }
    }

    @Test
    void theNewReminderLinesFitWithThreeDigitSeconds() {
        for (String key : new String[] {MessageKeys.LOGIN_REMINDER, MessageKeys.LOGIN_REMINDER_CODE,
                MessageKeys.LOGIN_REMINDER_BOTH, MessageKeys.LOGIN_REMINDER_BACKUP, MessageKeys.LOGIN_REMINDER_CHANNEL,
                MessageKeys.LOGIN_REMINDER_LOCKED, MessageKeys.CHALLENGE_COUNTDOWN_SHORT}) {
            for (String line : m.lines(key, "seconds", "580 seconds")) {
                int w = HelpWidthTest.width(line);
                assertTrue(w <= HelpWidthTest.CHAT_WIDTH, key + " is " + w + " px: " + ChatColor.stripColor(line));
            }
        }
    }
}
