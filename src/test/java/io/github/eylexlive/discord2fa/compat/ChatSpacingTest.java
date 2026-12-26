package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.Messages;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A6.1: the spacing tracker, every adjacency case. "_" in the expected lists stands for the blank line. */
class ChatSpacingTest {

    private final AtomicBoolean on = new AtomicBoolean(true);
    private final List<String> got = new ArrayList<>();
    private Player player;

    @BeforeEach
    void setUp() {
        ChatSpacing.reset();
        ChatSpacing.install(on::get);
        player = player(UUID.randomUUID(), got);
    }

    @AfterEach
    void tearDown() {
        ChatSpacing.reset();
        Clickable.setEnvForTests(null, null);
    }

    static Player player(UUID id, List<String> box) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(id);
        doAnswer(i -> box.add(i.getArgument(0))).when(p).sendMessage(anyString());
        return p;
    }

    private List<String> shown() {
        List<String> out = new ArrayList<>();
        for (String s : got) {
            out.add(ChatSpacing.BLANK.equals(s) ? "_" : s);
        }
        return out;
    }

    private void line(String text) {
        ChatSpacing.sendLine(player, text);
    }

    @Test
    void aNewBlockStartsWithOneBlankLineAlsoAfterUnrelatedChat() {
        line("a1");
        line("a2");
        assertEquals(Arrays.asList("_", "a1", "a2"), shown(), "first block: one blank line before, none inside");
    }

    @Test
    void differentKindsInTheSameTickAreSeparateBlocks() {
        ChatSpacing.begin(player, "success");
        line("Successfully authenticated");
        ChatSpacing.begin(player, "notice");
        line("You have no backup codes");
        assertEquals(Arrays.asList("_", "Successfully authenticated", "_", "You have no backup codes"), shown());
    }

    @Test
    void theSameKindTwiceInOneTickIsOneBlock() {
        ChatSpacing.begin(player, "hold");
        line("h1");
        ChatSpacing.begin(player, "hold");
        line("h2");
        assertEquals(Arrays.asList("_", "h1", "h2"), shown());
    }

    @Test
    void linesWithoutBeginJoinTheOpenBlockOfTheSameTick() {
        ChatSpacing.begin(player, "success");
        line("s1");
        line("s2");
        line("s3");
        assertEquals(Arrays.asList("_", "s1", "s2", "s3"), shown());
    }

    @Test
    void remindersOfTheSameKindInARowAreSeparateBlocks() {
        ChatSpacing.begin(player, "reminder");
        line("40 seconds left");
        ChatSpacing.tick();
        ChatSpacing.begin(player, "reminder");
        line("20 seconds left");
        assertEquals(Arrays.asList("_", "40 seconds left", "_", "20 seconds left"), shown());
    }

    @Test
    void aLineInALaterTickWithoutBeginOpensAnAnonymousBlock() {
        line("x");
        ChatSpacing.tick();
        line("y");
        assertEquals(Arrays.asList("_", "x", "_", "y"), shown(), "e.g. a thread hop back to the server");
    }

    @Test
    void aBlockThatStartsBlankGetsNoSecondBlankLine() {
        line("before");
        ChatSpacing.tick();
        line(" ");                 // the v3 hold text opens with ' %nl%'
        line("§8§l- §f§lHEY!");
        assertEquals(Arrays.asList("_", "before", "_", "§8§l- §f§lHEY!"), shown(),
                "the text's own leading blank line is the separator");
    }

    @Test
    void colourOnlyLinesCountAsBlank() {
        assertTrue(ChatSpacing.isBlank("§8 §6  "));
        assertTrue(ChatSpacing.isBlank(""));
        assertTrue(ChatSpacing.isBlank(null));
        assertFalse(ChatSpacing.isBlank("§6x"));
    }

    @Test
    void neverTwoBlankLinesWhenTheBlockBeforeEndedBlankInTheSameTick() {
        ChatSpacing.begin(player, "a");
        line("a1");
        line(" ");                 // a text that ends with an empty line
        ChatSpacing.begin(player, "b");
        line("b1");
        assertEquals(Arrays.asList("_", "a1", "_", "b1"), shown());
    }

    @Test
    void blankLinesInsideABlockArePassedOn() {
        line("HEY");
        line(" ");
        line("We sent a code");
        assertEquals(Arrays.asList("_", "HEY", "_", "We sent a code"), shown(), "one blank inside, from the text");
    }

    @Test
    void aSwitchedOffMessageAddsNoBlankLine() {
        ChatSpacing.begin(player, "notice"); // nothing follows: the owner emptied the text
        ChatSpacing.tick();
        ChatSpacing.begin(player, "reminder");
        line("r");
        assertEquals(Arrays.asList("_", "r"), shown());
    }

    @Test
    void beginWithoutKindAlwaysStartsANewBlock() {
        ChatSpacing.begin(player);
        line("reply 1");
        ChatSpacing.begin(player);
        line("reply 2");
        assertEquals(Arrays.asList("_", "reply 1", "_", "reply 2"), shown());
    }

    @Test
    void offOrNotInstalledOrConsoleChangesNothing() {
        on.set(false);
        line("a");
        ChatSpacing.tick();
        line("b");
        assertEquals(Arrays.asList("a", "b"), shown());
        on.set(true);
        ChatSpacing.reset(); // not installed
        line("c");
        assertEquals(Arrays.asList("a", "b", "c"), shown());
        ChatSpacing.install(on::get);
        List<String> console = new ArrayList<>();
        ConsoleCommandSender c = mock(ConsoleCommandSender.class);
        doAnswer(i -> console.add(i.getArgument(0))).when(c).sendMessage(anyString());
        ChatSpacing.begin(c, "x");
        ChatSpacing.sendLine(c, "help");
        assertEquals(Arrays.asList("help"), console);
    }

    @Test
    void quitForgetsThePlayer() {
        line("a");
        UUID id = player.getUniqueId();
        ChatSpacing.forget(id);
        assertNull(ChatSpacing.stateOf(id));
    }

    @Test
    void eachPlayerHasOwnState() {
        List<String> other = new ArrayList<>();
        Player p2 = player(UUID.randomUUID(), other);
        ChatSpacing.begin(player, "a");
        line("a1");
        ChatSpacing.begin(p2, "a");
        ChatSpacing.sendLine(p2, "b1");
        line("a2");
        assertEquals(Arrays.asList("_", "a1", "a2"), shown());
        assertEquals(Arrays.asList(" ", "b1"), other);
    }

    @Test
    void messagesAndClickableLinesGoThroughTheTracker() {
        Map<String, String> texts = new LinkedHashMap<>();
        texts.put("k.multi", "line1%nl%line2");
        texts.put("k.one", "&6one");
        Messages m = new Messages("en", texts);
        ChatSpacing.begin(player, "a");
        m.send(player, "k.multi");
        ChatSpacing.begin(player, "b");
        Clickable.send(player, Clickable.Part.text("&fclick").run("/x")); // mock: falls back to the plain line
        ChatSpacing.begin(player, "c");
        Clickable.sendStyled(player, "&fplain form", Clickable.Part.text("&b[button]").run("/y"));
        assertEquals(Arrays.asList("_", "line1", "line2", "_", "§fclick", "_", "§fplain form"), shown());
    }

    @Test
    void withoutComponentsTheStyledLineIsNeverSentOnlyThePlainOne() {
        Clickable.setEnvForTests(null, Boolean.FALSE);
        Clickable.sendStyled(player, "&6Type /x", Clickable.Part.text("&8[&a&lButton&8]").run("/x"));
        assertEquals(Arrays.asList("_", "§6Type /x"), shown());
    }
}
