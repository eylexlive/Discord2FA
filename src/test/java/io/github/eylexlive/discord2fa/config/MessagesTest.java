package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessagesTest {

    private final Messages messages = new Messages("en", Java8.mapOf(
            MessageKeys.PREFIX, "&8[&6D2FA&8] ",
            MessageKeys.CHALLENGE_WRONG_CODE, "%prefix%&cWrong. Left: &f%attempts%",
            MessageKeys.HELP_PLAYER, "&fline1\n&7line2",
            MessageKeys.DISCORD_APPROVED, "Approved `%player%` & co",
            MessageKeys.ADMIN_VALUE_NONE, ""));

    @Test
    void getAppliesPrefixColoursAndPlaceholders() {
        assertEquals("§8[§6D2FA§8] §cWrong. Left: §f3", messages.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "3"));
    }

    @Test
    void placeholderValuesAreNotColourTranslated() {
        assertEquals("§8[§6D2FA§8] §cWrong. Left: §f&4x", messages.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "&4x"));
    }

    @Test
    void plainKeepsAmpersandsAndSkipsPrefix() {
        assertEquals("Approved `Steve` & co", messages.plain(MessageKeys.DISCORD_APPROVED, "player", "Steve"));
    }

    @Test
    void linesAndMissingKeys() {
        assertEquals(Java8.listOf("§fline1", "§7line2"), messages.lines(MessageKeys.HELP_PLAYER));
        assertEquals(Java8.listOf(), messages.lines(MessageKeys.ADMIN_VALUE_NONE));
        assertTrue(messages.get("no.such.key").contains("no.such.key"));
        assertEquals("en", messages.language());
    }

    @Test
    void placeholderValuesCannotInjectSectionSignsOrLines() {
        assertEquals("§8[§6D2FA§8] §cWrong. Left: §f4kx y z",
                messages.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "§4kx\ny\r\nz"));
        assertEquals(1, messages.lines(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "a\nb").size());
    }

    /** A4: %nl% is the v3 line break; a value can never add a line (converted in the template first). */
    @Test
    void nlIsALineBreakInTemplatesOnly() {
        Messages m = new Messages("en", Java8.mapOf(MessageKeys.HELP_ADMIN, " %nl% &6a %player% %nl%&fb%nl%"));
        assertEquals(Java8.listOf(" ", " §6a x%nl%y ", "§fb"), m.lines(MessageKeys.HELP_ADMIN, "player", "x%nl%y"),
                "trailing empty line dropped like v3's split(\"%nl%\")");
        Messages d = new Messages("en", Java8.mapOf(MessageKeys.DISCORD_UNLINK_REQUEST, "> a%nl%> b"));
        assertEquals("> a\n> b", d.plain(MessageKeys.DISCORD_UNLINK_REQUEST));
    }

    /** A4 item 2: callers pass v4 names, the v3 texts use %rights% %left% %id% %countdown%. */
    @Test
    void v3PlaceholderNamesAreFilledFromV4Names() {
        Messages m = new Messages("en", Java8.mapOf(MessageKeys.CHALLENGE_WRONG_CODE, "%rights%|%left%|%id%|%countdown%"));
        assertEquals("3|3|42|60", m.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "3", "discord", "42",
                "seconds", "60"));
        assertEquals("9|3|42|60", m.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "3", "rights", "9",
                "discord", "42", "seconds", "60"), "a name the caller passes is never overwritten");
        assertEquals("3|3|42|60", m.plain(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "3", "discord", "42",
                "seconds", "60"));
    }
}
