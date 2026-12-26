package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CommandWhitelist and Placeholders. */
class SmallCoreTest {

    private static final List<String> ALLOWED =
            Java8.listOf("auth", "discord2fa", "dc2fa", "d2fa", "login", "register", "l", "reg");

    @Test
    void whitelistMatchesFirstTokenCaseInsensitivelyWithNamespaces() {
        assertTrue(CommandWhitelist.isAllowed("/auth 123456", ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("/AUTH 123456", ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("/discord2fa:auth 1", ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("/authme:login pw", ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("/l", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("/authx", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("/spawn", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("/essentials:spawn auth", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("/", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed(null, ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("/auth", Java8.listOf("/AUTH")));
    }

    /** FIX security-whitelist-double-slash: Bukkit strips ONE slash, so '//l' runs the command named '/l'. */
    @Test
    void aDoubleSlashIsNotTheWhitelistedCommand() {
        assertFalse(CommandWhitelist.isAllowed("//l pw", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("//login pw", ALLOWED));
        assertFalse(CommandWhitelist.isAllowed("//we:auth 1", ALLOWED));
        assertEquals("/l", CommandWhitelist.rootLabel("//l pw"));
        assertEquals("", CommandWhitelist.namespace("//we:auth 1"), "a '/'-label has no plugin namespace");
        assertTrue(CommandWhitelist.isAllowed("/l pw", ALLOWED));
        assertTrue(CommandWhitelist.isAllowed("l pw", ALLOWED), "no slash (console style) still parses");
    }

    @Test
    void rootLabelAndArguments() {
        assertEquals("d2fa", CommandWhitelist.rootLabel("/Discord2FA:D2FA link"));
        assertArrayEquals(new String[]{"link"}, CommandWhitelist.arguments("/d2fa   link "));
        assertArrayEquals(new String[0], CommandWhitelist.arguments("/d2fa"));
        assertArrayEquals(new String[]{"add", "Steve", "1"}, CommandWhitelist.arguments("/d2fa add Steve 1"));
    }

    @Test
    void placeholdersAreSinglePassAndLiteral() {
        assertEquals("Hi Steve, code 123", Placeholders.apply("Hi %player%, code %code%", "player", "Steve", "code", "123"));
        assertEquals("x %code% $1 \\", Placeholders.apply("x %player%", "player", "%code% $1 \\", "code", "SECRET"));
        assertEquals("keep %unknown%", Placeholders.apply("keep %unknown%", "player", "a"));
        assertEquals("v=", Placeholders.apply("v=%player%", "player", null));
        assertEquals("", Placeholders.apply(null, "a", "b"));
        assertThrows(IllegalArgumentException.class, () -> Placeholders.apply("x", "only-name"));
        assertEquals(Java8.setOf("player", "discord_name"), Placeholders.namesIn("%player% -> %discord_name% 100%"));
    }

    @Test
    void commandLabelSetsAndNamespace() {
        assertEquals(Java8.setOf("auth", "dcauth"), CommandWhitelist.AUTH_LABELS);
        assertEquals(Java8.setOf("discord2fa", "dc2fa", "dca", "d2fa"), CommandWhitelist.MAIN_LABELS);
        assertEquals("authme", CommandWhitelist.namespace("/AuthMe:login pw"));
        assertEquals("", CommandWhitelist.namespace("/login pw"));
        assertEquals("a:b", CommandWhitelist.namespace("/a:b:c"));
        assertEquals("", CommandWhitelist.namespace(null));
        assertEquals("discord2fa", CommandWhitelist.namespace("  /discord2fa:d2fa link"));
        // FIX security-whitelist-double-slash: '//x:y' is the command named '/x:y' (Bukkit strips one slash)
        assertEquals("", CommandWhitelist.namespace("  //discord2fa:d2fa link"));
    }

    @Test
    void externalLookupIsTriState() {
        ExternalLinkSource.Lookup linked = ExternalLinkSource.Lookup.linked("123456789012345678");
        assertEquals(ExternalLinkSource.Lookup.Status.LINKED, linked.status());
        assertEquals("123456789012345678", linked.discordId());
        assertThrows(IllegalArgumentException.class, () -> ExternalLinkSource.Lookup.linked("12"));
        assertEquals(null, new ExternalLinkSource.Lookup(ExternalLinkSource.Lookup.Status.FAILED, "123456789012345678").discordId());
        assertEquals(ExternalLinkSource.Lookup.Status.NOT_LINKED, ExternalLinkSource.Lookup.notLinked().status());
        assertEquals(ExternalLinkSource.Lookup.Status.FAILED, ExternalLinkSource.Lookup.failed().status());
    }
}
