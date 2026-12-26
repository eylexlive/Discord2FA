package io.github.eylexlive.discord2fa.discord;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordContractTest {

    @Test
    void buttonIdsRoundTrip() {
        String session = new CodeGenerator().sessionId();
        String approve = ButtonIds.approve(session);
        assertEquals("d2fa:approve:" + session, approve);
        assertTrue(approve.length() <= ButtonIds.MAX_LENGTH);
        ButtonIds.Parsed p = ButtonIds.parse(approve).get();
        assertEquals(ButtonIds.Action.APPROVE, p.action());
        assertEquals(session, p.sessionId());
        assertEquals(ButtonIds.Action.DENY, ButtonIds.parse(ButtonIds.deny(session)).get().action());
    }

    @Test
    void foreignIdsAreIgnored() {
        for (String id : new String[]{null, "", "other:approve:x", "d2fa:", "d2fa:approve:", "d2fa:approve",
                "d2fa:maybe:abc", "d2fa:approve:a:b"}) {
            assertFalse(ButtonIds.parse(id).isPresent(), String.valueOf(id));
        }
        assertThrows(IllegalArgumentException.class, () -> ButtonIds.approve("a:b"));
        assertThrows(IllegalArgumentException.class, () -> ButtonIds.approve(""));
    }

    @Test
    void deliveryResultFromErrorCodes() {
        assertEquals(DeliveryResult.NO_MUTUAL_GUILD, DeliveryResult.fromDiscordErrorCode(50278));
        assertEquals(DeliveryResult.DMS_CLOSED, DeliveryResult.fromDiscordErrorCode(50007));
        assertEquals(DeliveryResult.UNKNOWN_USER, DeliveryResult.fromDiscordErrorCode(10013));
        // hardening (spec A3.3): 40003 and 50001 have their own results now (were ERROR)
        assertEquals(DeliveryResult.MISSING_ACCESS, DeliveryResult.fromDiscordErrorCode(50001));
        assertEquals(DeliveryResult.RATE_LIMITED, DeliveryResult.fromDiscordErrorCode(40003));
        assertEquals(DeliveryResult.ERROR, DeliveryResult.fromDiscordErrorCode(50013));
        assertTrue(DeliveryResult.SENT.isSuccess());
        assertFalse(DeliveryResult.BOT_UNAVAILABLE.isSuccess());
    }

    @Test
    void buttonResponseValidation() {
        assertTrue(ButtonResponse.accepted("ok").accepted());
        assertFalse(ButtonResponse.rejected("no").accepted());
        assertThrows(NullPointerException.class, () -> ButtonResponse.accepted(null));
        assertThrows(NullPointerException.class, () -> ButtonResponse.rejected(null));
    }

    @Test
    void gatewayConfigHidesToken() {
        GatewayConfig c = new GatewayConfig("SECRET-VALUE", false, null, null, "d", "o", "be", "le", null);
        assertFalse(c.toString().contains("SECRET-VALUE"));
        assertEquals("PLAYING", c.activityType());
        assertEquals("be", c.buttonErrorText());
        assertEquals("le", c.linkErrorText());
        assertThrows(NullPointerException.class,
                () -> new GatewayConfig("t", false, null, null, "d", "o", null, "le", null));
    }

    /** Spec 4 rule: discord/ imports nothing from Bukkit; core/ nothing from Bukkit or JDA. */
    @Test
    void layerRulesHold() throws IOException {
        Path base = Paths.get("src/main/java/io/github/eylexlive/discord2fa");
        assertNoImport(base.resolve("discord"), Java8.listOf("org.bukkit", "org.spigotmc", "net.md_5"));
        assertNoImport(base.resolve("core"), Java8.listOf("org.bukkit", "org.spigotmc", "net.md_5", "net.dv8tion"));
        assertNoImport(base.resolve("storage/PlayerRecord.java"), Java8.listOf("org.bukkit", "net.dv8tion"));
        assertNoImport(base.resolve("discord/DiscordGateway.java"), Java8.listOf("net.dv8tion"));
        assertNoImport(base.resolve("discord/GatewayListener.java"), Java8.listOf("net.dv8tion"));
        // F.md 7.10: compat is Bukkit-facing and used by auth, command, config, hook and Discord2FA only
        String compat = "io.github.eylexlive.discord2fa.compat";
        assertNoImport(base.resolve("core"), Java8.listOf(compat));
        assertNoImport(base.resolve("discord"), Java8.listOf(compat));
        assertNoImport(base.resolve("storage"), Java8.listOf(compat));
    }

    private static void assertNoImport(Path path, List<String> forbidden) throws IOException {
        try (Stream<Path> files = Files.walk(path)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).collect(java.util.stream.Collectors.toList())) {
                String src = new String(Files.readAllBytes(f), java.nio.charset.StandardCharsets.UTF_8);
                for (String bad : forbidden) {
                    assertFalse(src.contains("import " + bad) || src.contains(" " + bad + "."),
                            f + " references " + bad);
                }
            }
        }
    }
}
