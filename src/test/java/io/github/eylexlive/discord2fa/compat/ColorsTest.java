package io.github.eylexlive.discord2fa.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ColorsTest {

    @Test
    void hexIsTranslatedWhenSupported() {
        assertEquals("a§x§f§f§0§0§a§bb",
                Colors.translateHex("a&#FF00aBb", true));
    }

    @Test
    void hexIsRemovedWhenUnsupported() {
        assertEquals("red &cstays", Colors.translateHex("red &#ff0000&cstays", false));
    }

    @Test
    void textWithoutHexIsUnchanged() {
        assertEquals("&aplain &#12 short", Colors.translateHex("&aplain &#12 short", true));
        assertNull(Colors.translateHex(null, true));
    }
}
