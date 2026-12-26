package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/**
 * A6.2: the visual language of clickable chat: command style, buttons, the plain fallback (no fake buttons), the
 * {@code /auth <code>} hint of the untouched v3 text made clickable by pattern.
 */
class ChatStyleTest {

    private Messages m;
    private ClickableTest.CapturingSpigot spigot;
    private final List<String> plain = new ArrayList<>();
    private Player player;

    static Messages bundled() {
        try (InputStream in = ChatStyleTest.class.getClassLoader().getResourceAsStream("config.yml")) {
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

    @BeforeEach
    void setUp() {
        m = bundled();
        CommandMentions.install(() -> m); // A6 follow-up: the one linkifier on the send path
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

    private static String stripped(String legacy) {
        return org.bukkit.ChatColor.stripColor(legacy);
    }

    private static List<ClickEvent> clicks(BaseComponent[] line) {
        List<ClickEvent> out = new ArrayList<>();
        for (BaseComponent c : line) {
            if (c.getClickEvent() != null) {
                out.add(c.getClickEvent());
            }
        }
        return out;
    }

    @Test
    void theStyleKeysGiveTheSpecDefaults() {
        assertEquals("§8[§a§lCopy§8]", ChatStyle.buttonText(m, MessageKeys.BUTTON_COPY));
        assertEquals("§8[§a§lNext page§8]", ChatStyle.buttonText(m, MessageKeys.BUTTON_NEXT_PAGE));
        // A6 follow-up (22 Nov, evening): v3 palette: white underlined inside a sentence, white in a list
        assertEquals("§f§n/discord2fa status", ChatStyle.command(m, "/discord2fa status"));
        assertEquals("§f/discord2fa status", ChatStyle.command(m, MessageKeys.STYLE_COMMAND_LIST, "/discord2fa status"));
        assertEquals("§f§lACDEF-HJKMN", ChatStyle.secret(m, "ACDEF-HJKMN"));
    }

    @Test
    void theAuthHintOfTheUntouchedV3HoldTextIsClickableAndKeepsItsWords() {
        List<String> lines = m.lines(MessageKeys.CHALLENGE_START_CODE, "seconds", "60");
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.CHALLENGE_START_CODE, "seconds", "60");
        assertEquals(1, spigot.lines.size(), "only the /auth line is a component line");
        BaseComponent[] line = spigot.lines.get(0);
        List<ClickEvent> c = clicks(line);
        assertEquals(1, c.size());
        assertEquals(ClickEvent.Action.SUGGEST_COMMAND, c.get(0).getAction());
        assertEquals("/auth ", c.get(0).getValue());
        String authLine = null;
        for (String l : lines) {
            if (l.contains("/auth <code>")) {
                authLine = l;
            }
        }
        assertNotNull(authLine);
        assertEquals(stripped(authLine), BaseComponent.toPlainText(line), "same words as the v3 line");
        BaseComponent styled = null;
        BaseComponent after = null;
        for (int i = 0; i < line.length; i++) {
            if (line[i].getClickEvent() != null) {
                styled = line[i];
                after = i + 1 < line.length ? line[i + 1] : null;
            }
        }
        assertEquals(ChatColor.WHITE, styled.getColor());
        assertTrue(styled.isUnderlined());
        assertNotNull(styled.getHoverEvent(), "hover on every clickable");
        assertEquals("/auth <code>", BaseComponent.toPlainText(styled), "exactly the mention is clickable");
        assertNotNull(after);
        assertFalse(after.isUnderlined(), "the underline stops after the command");
        assertEquals(ChatColor.GOLD, after.getColor(), "the rest keeps the v3 colour");
        assertEquals(lines.size() - 1, plain.size(), "the other lines unchanged as plain text");
    }

    @Test
    void withoutClicksTheV3TextIsSentExactlyAsRendered() {
        Clickable.setEnvForTests(new ClickableTest.FakeEnv(), Boolean.FALSE);
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.CHALLENGE_START_CODE, "seconds", "60");
        assertEquals(m.lines(MessageKeys.CHALLENGE_START_CODE, "seconds", "60"), plain);
        assertTrue(spigot.lines.isEmpty());
    }

    @Test
    void bedrockPlayersGetThePlainText() {
        Clickable.setNoClickCheck(id -> true);
        assertFalse(Clickable.canClick(player));
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.DELIVERY_BACKUP_HINT);
        assertEquals(m.lines(MessageKeys.DELIVERY_BACKUP_HINT), plain);
        assertTrue(spigot.lines.isEmpty());
        assertFalse(Clickable.canCopy(player));
    }

    @Test
    void anOwnersTextWithoutTheHintIsNotTouched() {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            texts.put(k, m.raw(k));
        }
        texts.put(MessageKeys.CHALLENGE_START_CODE, "&6Type the code with /verify");
        Messages custom = new Messages("en", texts);
        ChatStyle.sendWithAuthHint(player, custom, MessageKeys.CHALLENGE_START_CODE);
        assertEquals(1, plain.size());
        assertTrue(spigot.lines.isEmpty());
    }

    @Test
    void theBackupCodeHintToo() {
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.DELIVERY_BACKUP_HINT);
        List<ClickEvent> c = clicks(spigot.lines.get(0));
        assertEquals("/auth ", c.get(0).getValue());
        assertEquals(stripped(m.get(MessageKeys.DELIVERY_BACKUP_HINT)), BaseComponent.toPlainText(spigot.lines.get(0)));
    }

    @Test
    void aPromptHasButtonsForClickersAndThePlainTextForEveryoneElse() {
        Clickable.Part replace = ChatStyle.button(m, MessageKeys.BUTTON_REPLACE_CODES, "hover")
                .run("/discord2fa generateBackupCodes confirm");
        ChatStyle.sendPrompt(player, m, MessageKeys.BACKUP_CONFIRM_REPLACE, MessageKeys.BACKUP_CONFIRM_REPLACE_CLICK,
                new Clickable.Part[] {replace}, "count", "3");
        BaseComponent[] line = spigot.lines.get(0);
        assertEquals("- You still have 3 unused backup codes. [Replace codes]", BaseComponent.toPlainText(line));
        List<ClickEvent> c = clicks(line);
        assertFalse(c.isEmpty());
        for (ClickEvent e : c) { // the button's pieces ("[", label, "]") share one click
            assertEquals(ClickEvent.Action.RUN_COMMAND, e.getAction());
            assertEquals("/discord2fa generateBackupCodes confirm", e.getValue());
        }
        for (BaseComponent piece : line) {
            if (piece.getClickEvent() == null) {
                assertFalse(BaseComponent.toPlainText(piece).contains("Replace"), "only the button is clickable");
            }
        }

        Clickable.setEnvForTests(new ClickableTest.FakeEnv(), Boolean.FALSE);
        ChatStyle.sendPrompt(player, m, MessageKeys.BACKUP_CONFIRM_REPLACE, MessageKeys.BACKUP_CONFIRM_REPLACE_CLICK,
                new Clickable.Part[] {replace}, "count", "3");
        assertEquals(m.lines(MessageKeys.BACKUP_CONFIRM_REPLACE, "count", "3"), plain,
                "says what to type, no button");
    }

    @Test
    void componentsFailingAtSendTimeGiveThePlainTextNeverADeadButton() {
        Player broken = mock(Player.class);
        when(broken.getUniqueId()).thenReturn(UUID.randomUUID());
        when(broken.spigot()).thenThrow(new IllegalStateException("no components"));
        List<String> got = new ArrayList<>();
        doAnswer(i -> got.add(i.getArgument(0))).when(broken).sendMessage(anyString());
        ChatStyle.sendPrompt(broken, m, MessageKeys.BACKUP_NO_CODES_NOTICE, MessageKeys.BACKUP_NO_CODES_NOTICE_CLICK,
                new Clickable.Part[] {ChatStyle.button(m, MessageKeys.BUTTON_GET_BACKUP_CODES, "h")
                        .run("/discord2fa generateBackupCodes")});
        assertEquals(m.lines(MessageKeys.BACKUP_NO_CODES_NOTICE), got);
    }

    @Test
    void aSwitchedOffPromptSendsNothing() {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String k : MessageKeys.ALL) {
            texts.put(k, m.raw(k));
        }
        texts.put(MessageKeys.BACKUP_NO_CODES_NOTICE, "");
        Messages custom = new Messages("en", texts);
        ChatStyle.sendPrompt(player, custom, MessageKeys.BACKUP_NO_CODES_NOTICE,
                MessageKeys.BACKUP_NO_CODES_NOTICE_CLICK, new Clickable.Part[] {Clickable.Part.text("[x]").run("/x")});
        assertTrue(plain.isEmpty());
        assertTrue(spigot.lines.isEmpty());
    }

    @Test
    void commandPartsKeepTheLineAndMarkOnlyTheCommand() {
        String line = m.get(MessageKeys.SETUP_NEXT, "step", "run /discord2fa setup in game, then /discord2fa enable");
        Clickable.Part[] parts = ChatStyle.commandParts(m, line, java.util.Collections.singletonList(
                new ChatStyle.Rule(java.util.regex.Pattern.compile("/discord2fa (?:setup|enable)\\b"), null, true,
                        "run")));
        int clicks = 0;
        StringBuilder text = new StringBuilder();
        for (Clickable.Part p : parts) {
            text.append(p.text());
            if (p.clickKind() != null) {
                clicks++;
                assertEquals("run", p.clickKind());
                assertTrue(p.clickValue().equals("/discord2fa setup") || p.clickValue().equals("/discord2fa enable"));
            }
        }
        assertEquals(2, clicks);
        assertEquals(stripped(line), stripped(text.toString()), "same visible text");
        assertNull(ChatStyle.commandParts(m, "no command", java.util.Collections.singletonList(
                new ChatStyle.Rule(java.util.regex.Pattern.compile("/discord2fa setup"), null, true, "run")))[0]
                .clickKind());
    }

    @Test
    void spacingAppliesToComponentLinesToo() {
        ChatSpacing.install(() -> true);
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.DELIVERY_BACKUP_HINT);
        assertEquals(1, plain.size());
        assertEquals(ChatSpacing.BLANK, plain.get(0), "the blank line before the component line");
        assertEquals(1, spigot.lines.size());
    }

    @Test
    void oneLineThatCannotBeBuiltDoesNotSwitchOffClicksForGood() {
        Clickable.Part bad = Clickable.Part.text("&fbad").url("https://example.org/");
        Player broken = mock(Player.class);
        when(broken.getUniqueId()).thenReturn(UUID.randomUUID());
        when(broken.spigot()).thenThrow(new IllegalStateException("one bad line"));
        List<String> got = new ArrayList<>();
        doAnswer(i -> got.add(i.getArgument(0))).when(broken).sendMessage(anyString());
        Clickable.sendStyled(broken, "&fplain", bad);
        assertEquals(1, got.size());
        assertTrue(Clickable.canClick(player), "a runtime failure of one line keeps clickable chat on");
        ChatStyle.sendWithAuthHint(player, m, MessageKeys.DELIVERY_BACKUP_HINT);
        assertEquals(1, spigot.lines.size(), "the next line is clickable again");
    }
}
