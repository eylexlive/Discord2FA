package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A6 follow-up (22 Nov, evening): every mention of the plugin's commands in chat suggests that command. */
class CommandMentionsTest {

    private Messages m;
    private ClickableTest.CapturingSpigot spigot;
    private final List<String> plain = new ArrayList<>();
    private Player player;

    @BeforeEach
    void setUp() {
        m = ChatStyleTest.bundled();
        CommandMentions.install(() -> m);
        Clickable.setEnvForTests(new ClickableTest.FakeEnv(), null);
        spigot = new ClickableTest.CapturingSpigot();
        player = mock(Player.class);
        when(player.spigot()).thenReturn(spigot);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        doAnswer(i -> plain.add(i.getArgument(0))).when(player).sendMessage(anyString());
    }

    @AfterEach
    void tearDown() {
        Clickable.setEnvForTests(null, null);
        Clickable.setNoClickCheck(null);
        ChatSpacing.reset();
        CommandMentions.reset();
    }

    private static String one(String line) {
        List<CommandMentions.Mention> found = CommandMentions.find(line);
        assertEquals(1, found.size(), line + " -> " + found);
        CommandMentions.Mention x = found.get(0);
        return line.substring(x.start, x.end) + " => '" + x.suggestion + "'";
    }

    // ------------------------------------------------------------------ parser

    @Test
    void aSubcommandWithAndWithoutArguments() {
        assertEquals("/discord2fa enable => '/discord2fa enable'", one("§6Type §f/discord2fa enable §6now"));
        assertEquals("/discord2fa addToVerifyList <player> [id] => '/discord2fa addToVerifyList '",
                one("§f/discord2fa addToVerifyList <player> [id] §8- §6turn on 2FA"));
        assertEquals("/discord2fa info <player> => '/discord2fa info '", one("use /discord2fa info <player> here"));
        assertEquals("/discord2fa generateBackupCodes confirm => '/discord2fa generateBackupCodes confirm'",
                one("Type §f/discord2fa generateBackupCodes confirm §6to replace them."));
        assertEquals("/discord2fa help 2 => '/discord2fa help 2'", one("Next: §f/discord2fa help 2"));
        assertEquals("/discord2fa => '/discord2fa'", one("Type /discord2fa (shown)"));
    }

    @Test
    void shortAndLongNamesAreBothMentions() {
        // A7 (owner): v3 texts keep the long names, v4 texts use the short ones: both are linked
        for (String[] c : new String[][] {{"addToVerifyList", "add"}, {"removeFromVerifyList", "remove"},
                {"verifyList", "list"}, {"generateBackupCodes", "backup"}, {"removeFromCheck", "release"},
                {"reloadConfig", "reload"}}) {
            for (String name : c) {
                assertEquals(1, CommandMentions.find("Type /discord2fa " + name + " now").size(), name);
            }
        }
    }

    @Test
    void theOwnersExampleEndsBeforeTheFullStop() {
        String line = m.get(MessageKeys.LINK_DISABLED_HINT);
        // A7 (owner): the bundled text uses the short name now; the long v3 name is still recognised below
        assertEquals("/discord2fa add => '/discord2fa add '", one(line),
                "add needs a name: the suggestion ends with a space");
        assertEquals("/discord2fa addToVerifyList => '/discord2fa addToVerifyList '",
                one("Ask an administrator to add you with /discord2fa addToVerifyList."), "without colours too");
    }

    @Test
    void authAndAliases() {
        assertEquals("/auth <code> => '/auth '", one(" §8§l- §6/auth <code> §6to authenticate yourself."));
        assertEquals("/auth <backup code> => '/auth '", one("§6Use §f/auth <backup code>§6: §f40 seconds left!"));
        assertEquals("/dcauth <code> => '/dcauth '", one("or /dcauth <code>"));
        assertEquals("/dc2fa status => '/dc2fa status'", one("try /dc2fa status!"));
        assertEquals("/D2FA setup => '/D2FA setup'", one("(/D2FA setup)"));
        assertEquals("/dca => '/dca'", one("/dca"));
        assertEquals("/auth => '/auth '", one("Type /auth 123456 now"), "a literal code is never part of a mention");
    }

    @Test
    void twoMentionsInOneLineAndColourCodesAround() {
        List<CommandMentions.Mention> found = CommandMentions.find(
                "§6run §f§l/discord2fa setup§r§6 in game, then §b/discord2fa enable§6.");
        assertEquals(2, found.size(), found.toString());
        assertEquals("/discord2fa setup", found.get(0).suggestion);
        assertEquals("/discord2fa enable", found.get(1).suggestion);
    }

    @Test
    void noFalsePositives() {
        assertTrue(CommandMentions.find("Type /link code:ABCD-EFGH in Discord").isEmpty(), "Discord's /link");
        assertTrue(CommandMentions.find("see https://example.org/auth or example.org/discord2fa").isEmpty(), "URL");
        assertTrue(CommandMentions.find("https://example.org/discord2fa/help").isEmpty());
        assertTrue(CommandMentions.find("/authme login").isEmpty(), "another plugin's command");
        assertTrue(CommandMentions.find("/auth.html").isEmpty());
        assertTrue(CommandMentions.find("/login <password>").isEmpty());
        assertTrue(CommandMentions.find("a/auth").isEmpty());
        assertTrue(CommandMentions.find("").isEmpty());
        assertTrue(CommandMentions.find(null).isEmpty());
    }

    @Test
    void multiLineTextsAreFoundPerLine() {
        List<String> lines = m.lines(MessageKeys.CHALLENGE_START_CODE, "seconds", "60");
        int with = 0;
        for (String line : lines) {
            with += CommandMentions.find(line).size();
        }
        assertEquals(1, with, "format-1 mentions /auth once: " + lines);
    }

    @Test
    void theSubcommandListMatchesTheDispatcher() throws Exception {
        Class<?> main = Class.forName("io.github.eylexlive.discord2fa.command.MainCommand");
        java.lang.reflect.Field f = main.getDeclaredField("SUBCOMMANDS");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<String, String> subs = (java.util.Map<String, String>) f.get(null);
        assertEquals(subs.keySet(), CommandMentions.SUBCOMMANDS);
    }

    // ------------------------------------------------------------------ on the wire

    private static BaseComponent clicked(BaseComponent[] line) {
        BaseComponent found = null;
        for (BaseComponent c : line) {
            if (c.getClickEvent() != null) {
                assertNull(found, "one clickable span");
                found = c;
            }
        }
        return found;
    }

    @Test
    void theOwnersExampleLineSuggestsTheCommandOnTheSpanOnly() {
        m.send(player, MessageKeys.LINK_DISABLED_HINT);
        assertEquals(1, spigot.lines.size());
        BaseComponent[] line = spigot.lines.get(0);
        assertEquals(org.bukkit.ChatColor.stripColor(m.get(MessageKeys.LINK_DISABLED_HINT)),
                BaseComponent.toPlainText(line), "same words");
        BaseComponent span = clicked(line);
        assertNotNull(span);
        assertEquals("/discord2fa add", BaseComponent.toPlainText(span)); // A7: the short name
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, span.getClickEvent().getAction());
        assertEquals("/discord2fa add ", span.getClickEvent().getValue());
        assertEquals(ChatColor.WHITE, span.getColor());
        assertTrue(span.isUnderlined());
        assertNotNull(span.getHoverEvent());
        BaseComponent last = line[line.length - 1];
        assertEquals(".", BaseComponent.toPlainText(last));
        assertFalse(last.isUnderlined());
        assertEquals(ChatColor.GOLD, last.getColor(), "the full stop keeps the sentence colour");
    }

    @Test
    void customisedV3TextsToo() {
        java.util.Map<String, String> map = new java.util.LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            map.put(k, m.raw(k));
        }
        map.put(MessageKeys.CHALLENGE_START_CODE, "&7Schreib &e/auth <code>&7 in den Chat.%nl%&7Hilfe: /d2fa help");
        Messages custom = new Messages("de", map);
        m = custom;
        custom.send(player, MessageKeys.CHALLENGE_START_CODE);
        assertEquals(2, spigot.lines.size());
        assertEquals("/auth ", clicked(spigot.lines.get(0)).getClickEvent().getValue());
        assertEquals("/d2fa help", clicked(spigot.lines.get(1)).getClickEvent().getValue());
    }

    @Test
    void linesWithoutAMentionStayPlainAndNonClickersGetThePlainLine() {
        m.send(player, MessageKeys.CHALLENGE_APPROVED);
        assertTrue(spigot.lines.isEmpty());
        assertEquals(1, plain.size());
        plain.clear();
        Clickable.setNoClickCheck(id -> true); // a Bedrock player
        m.send(player, MessageKeys.LINK_DISABLED_HINT);
        assertTrue(spigot.lines.isEmpty());
        assertEquals(m.lines(MessageKeys.LINK_DISABLED_HINT), plain);
    }

    @Test
    void neverARunClickAndNeverASecondClickOnAnExplicitPart() {
        Clickable.sendStyled(player, null, Clickable.Part.text("§f/discord2fa status").run("/discord2fa status"),
                Clickable.Part.text(" §8- §6see /discord2fa info <player>"));
        BaseComponent[] line = spigot.lines.get(0);
        List<ClickEvent> clicks = new ArrayList<>();
        for (BaseComponent c : line) {
            if (c.getClickEvent() != null) {
                clicks.add(c.getClickEvent());
            }
        }
        assertEquals(ClickEvent.Action.RUN_COMMAND, clicks.get(0).getAction(), "the explicit click is kept");
        assertEquals("/discord2fa status", clicks.get(0).getValue());
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, clicks.get(clicks.size() - 1).getAction());
        assertEquals("/discord2fa info ", clicks.get(clicks.size() - 1).getValue());
        for (ClickEvent e : clicks.subList(1, clicks.size())) {
            assertEquals(ClickEvent.Action.SUGGEST_COMMAND, e.getAction(), "the linkifier only suggests");
        }
    }

    @Test
    void aLineWithASecretIsLeftAlone() {
        Clickable.sendStyled(player, null, Clickable.Part.text("§6Code: "),
                Clickable.Part.text("§fABCD").copy("ABCD"), Clickable.Part.text(" §6then /auth <code>"));
        for (BaseComponent c : spigot.lines.get(0)) {
            ClickEvent e = c.getClickEvent();
            assertTrue(e == null || e.getAction() != ClickEvent.Action.SUGGEST_COMMAND, "no suggest next to a secret");
        }
    }

    @Test
    void offUntilInstalled() {
        CommandMentions.reset();
        m.send(player, MessageKeys.LINK_DISABLED_HINT);
        assertTrue(spigot.lines.isEmpty());
        assertEquals(1, plain.size());
    }

    @Test
    void aLineThatCannotBeBuiltFallsBackToPlainWithoutLooping() {
        Player broken = mock(Player.class);
        when(broken.getUniqueId()).thenReturn(UUID.randomUUID());
        when(broken.spigot()).thenThrow(new IllegalStateException("no components"));
        List<String> got = new ArrayList<>();
        doAnswer(i -> got.add(i.getArgument(0))).when(broken).sendMessage(anyString());
        m.send(broken, MessageKeys.LINK_DISABLED_HINT);
        assertEquals(m.lines(MessageKeys.LINK_DISABLED_HINT), got);
    }
}
