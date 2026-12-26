package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** spec A3.2 (hardening): what is printed for which detection result. */
class ProxySetupTest {

    @Test
    void nothingDetectedPrintsNothing() {
        assertTrue(ProxySetup.NONE.consoleLines(false).isEmpty());
        assertEquals("none", ProxySetup.NONE.describe());
        assertFalse(ProxySetup.NONE.directAccessRisk());
    }

    @Test
    void anUnacknowledgedProxyGetsTheLoudBlockEveryTime() {
        ProxySetup bungee = new ProxySetup(true, false, false, false, Java8.listOf("spigot.yml"), Java8.listOf());
        List<String> lines = bungee.consoleLines(false);
        String all = String.join("\n", lines);
        assertTrue(lines.size() > 10, all);
        assertTrue(lines.get(0).startsWith("####"));
        assertTrue(all.contains("BungeeCord (spigot.yml)"));
        assertTrue(all.contains("/server"));
        assertTrue(all.contains("EVERY backend"));
        assertTrue(all.contains("reached directly"));
        assertTrue(all.contains("proxy-acknowledged: true"));
        assertTrue(all.contains("Protection stays ON"));
        assertFalse(all.contains("offline mode and listens on a public address"), "bound privately: no extra warning");
        assertEquals(lines, bungee.consoleLines(false), "the same block on every start");
    }

    @Test
    void offlineModeOnAPublicBindAddsTheDirectAccessWarningEvenWhenAcknowledged() {
        ProxySetup velocity = new ProxySetup(false, true, false, true, Java8.listOf("config/paper-global.yml"),
                Java8.listOf());
        assertTrue(velocity.directAccessRisk());
        assertTrue(String.join("\n", velocity.consoleLines(false)).contains("any name"));
        List<String> acknowledged = velocity.consoleLines(true);
        assertEquals(2, acknowledged.size());
        assertTrue(acknowledged.get(0).contains("Velocity (config/paper-global.yml)"));
        assertTrue(acknowledged.get(1).contains("firewall"));
        ProxySetup online = new ProxySetup(true, false, true, true, Java8.listOf("spigot.yml"), Java8.listOf());
        assertFalse(online.directAccessRisk());
        assertEquals(1, online.consoleLines(true).size());
    }
}
