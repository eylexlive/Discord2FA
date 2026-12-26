package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.discord.GatewayStatus;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.map.MapFont;
import org.bukkit.map.MinecraftFont;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Follow-up 22 Nov: the help must fit the chat window. The default chat is 320 px wide (chat width 1.0, scale 1.0:
 * {@code floor(1.0 * 280 + 40)}); a line wider than that wraps. Widths are measured with Minecraft's default font:
 * the glyph advances of {@link MinecraftFont} (Bukkit's copy of the default ASCII font, glyph width + 1 px spacing),
 * with the chat renderer's space of 4 px and the grave accent (absent there) as 3 px. Legacy colour codes have no
 * width; bold adds 1 px to every character. Only printable ASCII is measured; anything else fails the test (keep help
 * lines ASCII).
 */
class HelpWidthTest {

    /** Width of the default chat in pixels. */
    static final int CHAT_WIDTH = 320;

    /** @return the advance of {@code c} in the default chat font, in pixels */
    static int advance(char c) {
        if (c == ' ') {
            return 4; // the chat renderer's space (the map font's space is 3)
        }
        if (c == '`') {
            return 3;
        }
        if (c < 33 || c > 126) {
            fail("not printable ASCII, width unknown: U+" + Integer.toHexString(c));
        }
        MapFont.CharacterSprite sprite = MinecraftFont.Font.getChar(c);
        if (sprite == null) {
            fail("no glyph width for '" + c + "'");
        }
        return sprite.getWidth() + 1;
    }

    /** @return the width of a rendered chat line ({@code §} codes; bold adds 1 px per character) */
    static int width(String line) {
        int w = 0;
        boolean bold = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ChatColor.COLOR_CHAR && i + 1 < line.length()) {
                char code = Character.toLowerCase(line.charAt(++i));
                if (code == 'l') {
                    bold = true;
                } else if ("0123456789abcdefr".indexOf(code) >= 0) {
                    bold = false; // a colour or reset ends bold; k m n o keep it
                }
                continue;
            }
            w += advance(c) + (bold ? 1 : 0);
        }
        return w;
    }

    private static void assertFits(String what, String line) {
        int w = width(line);
        assertTrue(w <= CHAT_WIDTH, what + " is " + w + " px wide (> " + CHAT_WIDTH + "): "
                + ChatColor.stripColor(line));
    }

    @Test
    void measuringFollowsTheFont() {
        assertEquals(6 * 3, width("abc"));
        assertEquals(2 + 3 + 4, width("il" + "t"));
        assertEquals(4, width(" "));
        assertEquals(7 + 5, width("§l- "), "bold: one more pixel per character, also for the space");
        assertEquals(6, width("§l§6a"), "a colour code ends bold");
        assertEquals(7, width("§l§ma"), "strikethrough keeps bold");
        assertEquals(0, width("§8§m"));
    }

    /** Every default text of {@code v4-messages.help.*} (chat lines; not the hover texts) and the bot status lines. */
    @Test
    void everyDefaultHelpLineFitsTheChat() {
        CommandHarness h = new CommandHarness();
        Messages m = h.messages.get();
        int checked = 0;
        for (String key : MessageKeys.ALL) {
            if (!key.startsWith("v4-messages.help.") || key.startsWith("v4-messages.help.hover-")) {
                continue;
            }
            for (String line : m.lines(key, "page", "9", "pages", "9")) {
                assertFits(key, line);
                checked++;
            }
        }
        assertEquals(27, checked, "help chat texts measured (header, footer, 4 headings, 15 commands, 2 extra, page, next,"
                + " previous, click hint)");
        for (String key : new String[] {MessageKeys.GENERAL_BOT_STATUS_CONNECTED, MessageKeys.GENERAL_BOT_STATUS_FAILED}) {
            for (String line : m.lines(key)) {
                assertFits(key, line);
            }
        }
        // the widest footer: a middle page with both back and next
        assertFits("help footer 8/9", MainCommandTest.nav(h, 8, 9));
        assertFits("help footer 1/2", MainCommandTest.nav(h, 1, 2));
        assertFits("help footer 2/2", MainCommandTest.nav(h, 2, 2));
    }

    /** What a page really sends: at most 9 content lines between header and footer, every line fits. */
    @Test
    void everyHelpPageFitsTheChatWindow() {
        for (boolean selfService : new boolean[] {true, false}) {
            for (boolean linked : new boolean[] {true, false}) {
                for (boolean admin : new boolean[] {true, false}) {
                    CommandHarness h = new CommandHarness();
                    if (!selfService) {
                        h.settings.set(MainCommandA5Test.selfService(false));
                    }
                    Player p = h.player(admin ? "Admin" : "Steve", admin);
                    if (linked) {
                        h.storage.save(PlayerRecord.linked(p.getUniqueId(), p.getName(), "123456789012345678")).join();
                    }
                    String what = (admin ? "admin" : "player") + (linked ? " linked" : " not linked")
                            + (selfService ? "" : " self-service off");
                    int pages = 0;
                    for (int page = 1; page <= 5; page++) {
                        List<String> out = h.run(p, "help", String.valueOf(page));
                        List<String> lines = new ArrayList<>(out);
                        if (admin && page == 1) {
                            String status = h.text(h.gateway.status().state() == GatewayStatus.State.ONLINE
                                    ? MessageKeys.GENERAL_BOT_STATUS_CONNECTED
                                    : MessageKeys.GENERAL_BOT_STATUS_FAILED).get(0);
                            assertEquals(status, lines.remove(0), what + ": bot status first on page 1");
                        }
                        assertEquals(h.text(MessageKeys.HELP_HEADER), lines.subList(0, 1), what + ": one header line");
                        // A6 follow-up: these players can click: the click hint closes the page, 8 content lines
                        assertEquals(h.text(MessageKeys.HELP_CLICK_HINT), lines.subList(lines.size() - 1, lines.size()),
                                what + ": click hint last");
                        lines.remove(lines.size() - 1);
                        int content = lines.size() - 2;
                        assertTrue(content >= 1 && content <= MainCommand.HELP_PAGE_LINES - 1,
                                what + " page " + page + ": " + content + " content lines");
                        assertTrue(lines.size() + 1 <= MainCommand.HELP_PAGE_LINES + 2,
                                what + " page " + page + ": the page keeps its height with the hint");
                        for (String line : out) {
                            assertFits(what + " page " + page, line);
                        }
                        String footer = lines.get(lines.size() - 1);
                        boolean last = !footer.contains("help " + (page + 1));
                        pages = page;
                        if (last) {
                            break;
                        }
                    }
                    assertEquals(admin ? 3 : 1, pages, what + ": pages");
                }
            }
        }
    }

    /**
     * A6 follow-up (22 Nov, evening): a player who cannot click (no chat components) gets no click hint and keeps 9
     * content lines a page (admin help in 2 pages); the hint takes one content line where it is shown.
     */
    @Test
    void withoutClicksNoHintAndNinePerPage() {
        io.github.eylexlive.discord2fa.compat.ClickableTestHooks.components(Boolean.FALSE);
        try {
            CommandHarness h = new CommandHarness();
            Player a = h.player("Admin", true);
            List<String> page1 = h.run(a);
            assertFalse(page1.containsAll(h.text(MessageKeys.HELP_CLICK_HINT)), "no hint: " + page1);
            assertEquals(MainCommandTest.nav(h, 1, 2), page1.get(page1.size() - 1));
            assertEquals(MainCommand.HELP_PAGE_LINES, page1.size() - 3, "status, header, 9, footer");
            assertEquals(MainCommandTest.nav(h, 2, 2), h.run(a, "help", "2").get(h.run(a, "help", "2").size() - 1));
        } finally {
            io.github.eylexlive.discord2fa.compat.ClickableTestHooks.components(null);
        }
        Messages m = new CommandHarness().messages.get();
        assertEquals(MainCommand.HELP_PAGE_LINES, MainCommand.helpPageLines(m, false));
        assertEquals(MainCommand.HELP_PAGE_LINES - 1, MainCommand.helpPageLines(m, true));
    }

    /** A6 follow-up: the command of a help line is white and not underlined (style.command-list), still clickable. */
    @Test
    void helpLineCommandsUseTheListStyle() {
        Messages m = new CommandHarness().messages.get();
        String line = m.get(MessageKeys.HELP_STATUS);
        io.github.eylexlive.discord2fa.compat.Clickable.Part[] parts =
                MainCommand.helpLineParts(m, line, true, "/discord2fa status");
        io.github.eylexlive.discord2fa.compat.Clickable.Part cmd = parts[0];
        assertEquals("§f/discord2fa status", cmd.text());
        assertEquals("run", cmd.clickKind());
        assertEquals("/discord2fa status", cmd.clickValue());
        for (io.github.eylexlive.discord2fa.compat.Clickable.Part p : parts) {
            assertFalse(p.text().contains("§n"), "nothing underlined in a help line: " + p);
            assertFalse(p.text().contains("§b"), "no aqua: " + p);
        }
    }

    /** The console gets the whole help at once (no page footer). */
    @Test
    void theConsoleGetsEverythingUnpaginated() {
        CommandHarness h = new CommandHarness();
        List<String> out = h.run(h.console());
        List<String> expected = new ArrayList<>(h.text(h.gateway.status().state() == GatewayStatus.State.ONLINE
                ? MessageKeys.GENERAL_BOT_STATUS_CONNECTED : MessageKeys.GENERAL_BOT_STATUS_FAILED));
        expected.addAll(MainCommandTest.groupedHelp(h, true, null));
        assertEquals(expected, out);
        assertEquals(h.text(MessageKeys.HELP_FOOTER), out.subList(out.size() - 1, out.size()));
    }

    /** A group longer than a page is split; a heading never ends a page; multi-line texts count per line. */
    @Test
    void paginationKeepsHeadingsWithTheirLines() {
        CommandHarness h = new CommandHarness();
        java.util.Map<String, String> custom = new java.util.LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            custom.put(k, h.messages.get().raw(k));
        }
        custom.put(MessageKeys.HELP_ADD, "a1%nl%a2%nl%a3%nl%a4%nl%a5%nl%a6%nl%a7%nl%a8");
        custom.put(MessageKeys.HELP_INFO, ""); // disabled: no line
        Messages m = new Messages("en", custom);
        List<List<MainCommand.HelpEntry>> pages = MainCommand.paginate(h.main.helpGroups(true, null), m,
                MainCommand.HELP_PAGE_LINES);
        List<String> sizes = new ArrayList<>();
        for (List<MainCommand.HelpEntry> page : pages) {
            int n = 0;
            for (MainCommand.HelpEntry e : page) {
                n += m.lines(e.key).size();
            }
            assertTrue(n <= MainCommand.HELP_PAGE_LINES, "page lines " + n);
            MainCommand.HelpEntry lastEntry = page.get(page.size() - 1);
            assertTrue(!lastEntry.key.contains(".group-"), "a page ends with a heading: " + page);
            sizes.add(page.toString());
        }
        // players split: heading + the 8-line text, then remove/list (info disabled) + logins (4) + server (3)
        assertEquals(2, pages.size(), sizes.toString());
        assertEquals(2, pages.get(0).size(), sizes.toString());
        assertEquals(MessageKeys.HELP_GROUP_PLAYERS, pages.get(0).get(0).key);
        assertEquals(MessageKeys.HELP_REMOVE, pages.get(1).get(0).key);
        assertEquals(MessageKeys.HELP_RELOAD, pages.get(1).get(pages.get(1).size() - 1).key);
    }
}
