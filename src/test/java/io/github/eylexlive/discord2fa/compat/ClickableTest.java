package io.github.eylexlive.discord2fa.compat;

import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A5 {@link Clickable}: plain-text fallback, colour parity between the two paths, click rules (copy never becomes a
 * suggestion, URLs only http/https) and the copy decision. Runs against the 1.8.8 chat API of the compile baseline,
 * where {@code COPY_TO_CLIPBOARD} does not exist; the copy-as-copy wire form is proven on 1.16.5 / 1.21.11 in the
 * runtime lab (docs/v4-notes/A5-B.md).
 */
class ClickableTest {

    /** Records the components a player receives. */
    static final class CapturingSpigot extends Player.Spigot {
        final List<BaseComponent[]> lines = new ArrayList<>();

        @Override
        public void sendMessage(BaseComponent... components) {
            lines.add(components);
        }

        @Override
        public void sendMessage(BaseComponent component) {
            lines.add(new BaseComponent[]{component});
        }
    }

    /** A configurable environment for {@link Clickable#canCopy}. */
    static final class FakeEnv implements Clickable.Env {
        boolean copy;
        Integer via;
        boolean translator;
        boolean proxy;
        boolean v116 = true;

        @Override
        public boolean serverHasCopy() {
            return copy;
        }

        @Override
        public Integer viaProtocol(UUID player) {
            return via;
        }

        @Override
        public boolean otherTranslator() {
            return translator;
        }

        @Override
        public boolean proxy() {
            return proxy;
        }

        @Override
        public boolean server116() {
            return v116;
        }
    }

    private FakeEnv env;
    private CapturingSpigot spigot;
    private Player player;

    @BeforeEach
    void setUp() {
        env = new FakeEnv();
        Clickable.setEnvForTests(env, null);
        spigot = new CapturingSpigot();
        player = mock(Player.class);
        when(player.spigot()).thenReturn(spigot);
        when(player.getUniqueId()).thenReturn(UUID.fromString("45f88e4c-aaef-3ae9-b40c-85849f3a6c96"));
    }

    @AfterEach
    void tearDown() {
        Clickable.setEnvForTests(null, null);
    }

    private BaseComponent[] onlyLine() {
        assertEquals(1, spigot.lines.size(), "exactly one chat line");
        return spigot.lines.get(0);
    }

    private static String plain(BaseComponent[] line) {
        return BaseComponent.toPlainText(line);
    }

    // ------------------------------------------------------------------ plain path

    @Test
    void consoleGetsThePlainLegacyLine() {
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        Clickable.send(console, Clickable.Part.text("&7Run "), Clickable.Part.text("&e/discord2fa status")
                .run("/discord2fa status").hover("&7click"));
        verify(console).sendMessage("§7Run §e/discord2fa status");
    }

    @Test
    void nonPlayerSenderGetsPlainText() {
        CommandSender sender = mock(CommandSender.class);
        Clickable.send(sender, Clickable.Part.text("§aok").copy("X"));
        verify(sender).sendMessage("§aok");
    }

    @Test
    void serverWithoutComponentsSendsPlainTextToPlayers() {
        Clickable.setEnvForTests(env, Boolean.FALSE);
        Clickable.send(player, Clickable.Part.text("&6a").run("/a"), Clickable.Part.text("b"));
        verify(player).sendMessage("§6ab");
        assertTrue(spigot.lines.isEmpty());
    }

    @Test
    void unsupportedSpigotFallsBackOnceAndStaysPlain() {
        Player.Spigot unsupported = new Player.Spigot(); // the 1.8.8 API body throws UnsupportedOperationException
        Player p = mock(Player.class);
        when(p.spigot()).thenReturn(unsupported);
        Clickable.send(p, Clickable.Part.text("&cone").run("/x"));
        verify(p).sendMessage("§cone");
        Clickable.send(p, Clickable.Part.text("two"));
        verify(p).sendMessage("two");
        verify(p, times(1)).spigot(); // second line went plain without trying components again
    }

    @Test
    void nullRecipientAndNullPartsAreIgnored() {
        Clickable.send(null, Clickable.Part.text("x"));
        Clickable.send(player, (Clickable.Part) null, Clickable.Part.text("a"), null);
        assertEquals("a", plain(onlyLine()));
        Clickable.send(player);
        assertEquals(2, spigot.lines.size());
        assertEquals("", plain(spigot.lines.get(1)));
    }

    // ------------------------------------------------------------------ components

    @Test
    void runSuggestUrlAndHoverArriveAsClickEvents() {
        Clickable.send(player,
                Clickable.Part.text("&7[status]").run("/discord2fa status").hover("&eRuns it"),
                Clickable.Part.text(" "),
                Clickable.Part.text("&7[info]").suggest("/discord2fa info "),
                Clickable.Part.text(" "),
                Clickable.Part.text("&9https://discord.gg/abc").url("https://discord.gg/abc"));
        BaseComponent[] line = onlyLine();
        assertEquals("[status] [info] https://discord.gg/abc", plain(line));
        BaseComponent status = find(line, "[status]");
        assertEquals(ClickEvent.Action.RUN_COMMAND, status.getClickEvent().getAction());
        assertEquals("/discord2fa status", status.getClickEvent().getValue());
        assertEquals(HoverEvent.Action.SHOW_TEXT, status.getHoverEvent().getAction());
        assertEquals("Runs it", BaseComponent.toPlainText(status.getHoverEvent().getValue()));
        assertEquals("YELLOW", status.getHoverEvent().getValue()[0].getColor().name());
        BaseComponent info = find(line, "[info]");
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, info.getClickEvent().getAction());
        assertEquals("/discord2fa info ", info.getClickEvent().getValue());
        assertNull(info.getHoverEvent());
        BaseComponent url = find(line, "https://discord.gg/abc");
        assertEquals(ClickEvent.Action.OPEN_URL, url.getClickEvent().getAction());
        assertEquals("https://discord.gg/abc", url.getClickEvent().getValue());
    }

    @Test
    void lastClickWins() {
        Clickable.send(player, Clickable.Part.text("x").run("/a").suggest("/b"));
        BaseComponent c = onlyLine()[0];
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, c.getClickEvent().getAction());
        assertEquals("/b", c.getClickEvent().getValue());
        Clickable.Part cleared = Clickable.Part.text("y").run("/a").run(null);
        assertNull(cleared.click);
    }

    @Test
    void copyWithoutCapabilityIsPlainTextWithHoverAndNoClick() {
        env.copy = false;
        Clickable.send(player, Clickable.Part.text("&6Code: "),
                Clickable.Part.text("&f&lACDEF-HJKMN").copy("ACDEF-HJKMN").hover("&7Write this down"));
        BaseComponent[] line = onlyLine();
        assertEquals("Code: ACDEF-HJKMN", plain(line));
        for (BaseComponent c : line) {
            assertNull(c.getClickEvent(), "no click event at all: " + c);
        }
        BaseComponent code = find(line, "ACDEF-HJKMN");
        assertNotNull(code.getHoverEvent());
        assertTrue(code.isBold());
    }

    @Test
    void copyIsNeverDegradedToSuggest() {
        for (boolean allowed : new boolean[]{false, true}) {
            Clickable.Part p = Clickable.Part.text("c").copy("ACDEF-HJKMN");
            Clickable.Click k = Clickable.effectiveClick(p, allowed);
            assertNotEquals(Clickable.Click.SUGGEST, k);
            assertEquals(allowed ? Clickable.Click.COPY : null, k);
        }
        // also through every environment combination, on the real component path (1.8 API: no copy action)
        for (int mask = 0; mask < 32; mask++) {
            env.copy = (mask & 1) != 0;
            env.via = (mask & 2) != 0 ? Integer.valueOf(754) : null;
            env.translator = (mask & 4) != 0;
            env.proxy = (mask & 8) != 0;
            env.v116 = (mask & 16) != 0;
            spigot.lines.clear();
            Clickable.send(player, Clickable.Part.text("ACDEF-HJKMN").copy("ACDEF-HJKMN"));
            for (BaseComponent c : onlyLine()) {
                ClickEvent e = c.getClickEvent();
                assertTrue(e == null || !"SUGGEST_COMMAND".equals(e.getAction().name()), "mask " + mask + ": " + e);
            }
        }
    }

    @Test
    void urlOnlyForHttpAndHttps() {
        assertTrue(Clickable.isHttpUrl("https://discord.gg/abc"));
        assertTrue(Clickable.isHttpUrl("HTTP://example.com/x?y=1"));
        assertFalse(Clickable.isHttpUrl("ftp://example.com"));
        assertFalse(Clickable.isHttpUrl("javascript:alert(1)"));
        assertFalse(Clickable.isHttpUrl("file:///etc/passwd"));
        assertFalse(Clickable.isHttpUrl("discord.gg/abc"));
        assertFalse(Clickable.isHttpUrl("https://"));
        assertFalse(Clickable.isHttpUrl(" https://example.com"));
        assertFalse(Clickable.isHttpUrl("https://exa mple.com"));
        assertFalse(Clickable.isHttpUrl(null));
        Clickable.send(player, Clickable.Part.text("see https://example.com now").url("ftp://example.com"));
        for (BaseComponent c : onlyLine()) {
            assertNull(c.getClickEvent(), "a refused URL leaves no click, not even an auto-link: " + c);
        }
    }

    @Test
    void canCopyIsFalseOnTheBaselineApi() {
        Clickable.setEnvForTests(null, null); // the real environment; the 1.8 chat API has no COPY_TO_CLIPBOARD
        assertFalse(Clickable.canCopy(player));
        assertFalse(Clickable.canCopy(null));
    }

    @Test
    void canCopyFollowsTheEnvironment() {
        env.copy = true;
        env.via = 735;
        assertTrue(Clickable.canCopy(player));
        env.via = 734;
        assertFalse(Clickable.canCopy(player));
        env.copy = false;
        env.via = 800;
        assertFalse(Clickable.canCopy(player));
        Clickable.setEnvForTests(env, Boolean.FALSE);
        env.copy = true;
        assertFalse(Clickable.canCopy(player), "no components, no copy");
    }

    @Test
    void copyDecisionTable() {
        // server without the action: never
        assertFalse(Clickable.copyAllowed(false, 800, false, false, true));
        assertFalse(Clickable.copyAllowed(false, null, false, false, true));
        // ViaVersion answers: its protocol decides (1.16 = 735), unknown (-1) = no
        assertTrue(Clickable.copyAllowed(true, 735, false, false, false));
        assertTrue(Clickable.copyAllowed(true, 767, false, true, false));
        assertFalse(Clickable.copyAllowed(true, 734, false, false, true));
        assertFalse(Clickable.copyAllowed(true, 47, false, false, true));
        assertFalse(Clickable.copyAllowed(true, -1, false, false, true));
        // no ViaVersion: client = server version, unless a proxy or ProtocolSupport may translate
        assertTrue(Clickable.copyAllowed(true, null, false, false, true));
        assertFalse(Clickable.copyAllowed(true, null, false, true, true));
        assertFalse(Clickable.copyAllowed(true, null, true, false, true));
        assertFalse(Clickable.copyAllowed(true, null, false, false, false), "1.15 server: client not known 1.16+");
    }

    // ------------------------------------------------------------------ colour parity

    @Test
    void coloursRenderTheSameInBothPaths() {
        List<Clickable.Part[]> lines = Arrays.asList(
                new Clickable.Part[]{Clickable.Part.text("&6Gold &lbold "), Clickable.Part.text("still gold bold"),
                        Clickable.Part.text(" &rreset "), Clickable.Part.text("§aGreen&o italic"),
                        Clickable.Part.text(" and on").run("/x")},
                new Clickable.Part[]{Clickable.Part.text("no colour "), Clickable.Part.text("&k&cred after obf"),
                        Clickable.Part.text("&ncarried underline").copy("v").hover("h")},
                new Clickable.Part[]{Clickable.Part.text("&8&l- "), Clickable.Part.text("&6Backup code: "),
                        Clickable.Part.text("&f&lACDEF-HJKMN").copy("ACDEF-HJKMN"), Clickable.Part.text(" &7(once)")},
                new Clickable.Part[]{Clickable.Part.text("&m&9x"), Clickable.Part.text(""),
                        Clickable.Part.text("y&"), Clickable.Part.text("&zz")});
        for (Clickable.Part[] parts : lines) {
            spigot.lines.clear();
            Clickable.send(player, parts);
            List<String> components = renderComponents(onlyLine());
            List<String> legacy = renderLegacy(Clickable.legacyLine(parts));
            assertEquals(legacy, components, Clickable.legacyLine(parts));
        }
    }

    /** One entry per visible character: "char color b i u s o", as a 1.8 client renders a legacy string. */
    static List<String> renderLegacy(String s) {
        List<String> out = new ArrayList<>();
        String color = "WHITE";
        boolean[] f = new boolean[5];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§' && i + 1 < s.length()) {
                char code = Character.toLowerCase(s.charAt(i + 1));
                org.bukkit.ChatColor cc = org.bukkit.ChatColor.getByChar(code);
                if (cc != null) {
                    i++;
                    if (cc == org.bukkit.ChatColor.RESET) {
                        color = "WHITE";
                        f = new boolean[5];
                    } else if (cc.isColor()) {
                        color = cc.name();
                        f = new boolean[5];
                    } else {
                        f["lonmk".indexOf(code)] = true;
                    }
                    continue;
                }
            }
            out.add(entry(c, color, f));
        }
        return out;
    }

    static List<String> renderComponents(BaseComponent[] line) {
        List<String> out = new ArrayList<>();
        for (BaseComponent bc : line) {
            assertTrue(bc.getExtra() == null || bc.getExtra().isEmpty(), "flat components expected");
            String text = ((TextComponent) bc).getText();
            String color = bc.getColor() == null || bc.getColor().name().equals("RESET") ? "WHITE"
                    : bc.getColor().name();
            boolean[] f = {bc.isBold(), bc.isItalic(), bc.isUnderlined(), bc.isStrikethrough(), bc.isObfuscated()};
            for (char c : text.toCharArray()) {
                out.add(entry(c, color, f));
            }
        }
        return out;
    }

    private static String entry(char c, String color, boolean[] f) {
        // order of f: l (bold), o (italic), n (underline), m (strikethrough), k (obfuscated)
        return c + " " + color + " " + (f[0] ? "b" : "-") + (f[1] ? "i" : "-") + (f[2] ? "u" : "-")
                + (f[3] ? "s" : "-") + (f[4] ? "o" : "-");
    }

    private static BaseComponent find(BaseComponent[] line, String text) {
        for (BaseComponent c : line) {
            if (c instanceof TextComponent && ((TextComponent) c).getText().equals(text)) {
                return c;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (BaseComponent c : line) {
            sb.append('[').append(c instanceof TextComponent ? ((TextComponent) c).getText() : c).append(']');
        }
        throw new AssertionError("no component with text '" + text + "' in " + sb);
    }

    @Test
    void consoleNeverSeesComponentsEvenWithCapabilities() {
        env.copy = true;
        env.via = 800;
        CommandSender console = mock(ConsoleCommandSender.class);
        Clickable.send(console, Clickable.Part.text("&fCODE").copy("CODE"));
        verify(console).sendMessage("§fCODE");
        verify(console, never()).sendMessage(org.mockito.ArgumentMatchers.eq(""));
        verify(player, never()).sendMessage(anyString());
    }
}
