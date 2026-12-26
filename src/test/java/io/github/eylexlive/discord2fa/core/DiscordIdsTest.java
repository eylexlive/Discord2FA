package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** v3 defect 2: v3 accepted only exactly 18 digits. */
class DiscordIdsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "12345678901234567",      // 17
            "123456789012345678",     // 18
            "1234567890123456789",    // 19 (since July 2022)
            "12345678901234567890",   // 20
            "18446744073709551615"    // max unsigned 64-bit
    })
    void acceptsSeventeenToTwentyDigits(String id) {
        assertTrue(DiscordIds.isValidSnowflake(id), id);
        assertTrue(DiscordIds.parse(id).isPresent());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "1234567890123456",       // 16
            "123456789012345678901",  // 21
            "01234567890123456",      // leading zero
            "12345678901234567a",
            " 123456789012345678",
            "123456789012345678 ",
            "-12345678901234567",
            "+12345678901234567",
            "18446744073709551616",   // overflows unsigned 64-bit
            "１２３４５６７８９０１２３４５６７８" // full-width digits
    })
    void rejectsEverythingElse(String id) {
        assertFalse(DiscordIds.isValidSnowflake(id), String.valueOf(id));
        assertFalse(DiscordIds.parse(id).isPresent());
    }

    @Test
    void normalizeUnwrapsMentions() {
        assertEquals("123456789012345678", DiscordIds.normalize(" <@123456789012345678> "));
        assertEquals("123456789012345678", DiscordIds.normalize("<@!123456789012345678>"));
        assertEquals("123456789012345678", DiscordIds.normalize("123456789012345678"));
        assertEquals("", DiscordIds.normalize(null));
    }

    @Test
    void neverAsksForDiscriminator() {
        // v3 defect 4: name#1234 tags are gone; a tag is not an id.
        assertFalse(DiscordIds.isValidSnowflake("someone#1234"));
    }
}
