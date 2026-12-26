package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.ProxySetup;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * spec A3.2 (hardening): defensive detection against the 1.8.8 API on the test class path. {@code Server.Spigot} is
 * a class there (and on every matrix version), so it can be mocked.
 */
class ProxyDetectorTest {

    @TempDir
    File root;

    private final Logger logger = Logger.getAnonymousLogger();

    private Server server(Boolean bungee, boolean online, String ip) {
        Server server = mock(Server.class);
        Server.Spigot spigot = mock(Server.Spigot.class);
        if (bungee == null) {
            when(spigot.getConfig()).thenThrow(new UnsupportedOperationException("Not supported yet."));
        } else {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("settings.bungeecord", bungee);
            when(spigot.getConfig()).thenReturn(yaml);
        }
        when(server.spigot()).thenReturn(spigot);
        when(server.getOnlineMode()).thenReturn(online);
        when(server.getIp()).thenReturn(ip);
        return server;
    }

    private void write(String path, String text) throws Exception {
        File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void plainServerIsNotAProxyBackend() {
        ProxySetup r = ProxyDetector.detect(server(false, true, ""), root, logger);
        assertFalse(r.detected());
        assertTrue(r.consoleLines(false).isEmpty());
    }

    @Test
    void bungeeCordFromTheLiveSpigotConfig() {
        ProxySetup r = ProxyDetector.detect(server(true, false, ""), root, logger);
        assertTrue(r.bungeeCord());
        assertEquals(Java8.listOf("spigot.yml"), r.sources());
        assertTrue(r.directAccessRisk(), "offline mode on all interfaces");
    }

    @Test
    void spigotYmlFileIsTheFallbackWhenTheApiCannotAnswer() throws Exception {
        write("spigot.yml", "settings:\n  bungeecord: true\n");
        ProxySetup r = ProxyDetector.detect(server(null, false, "127.0.0.1"), root, logger);
        assertTrue(r.bungeeCord());
        assertFalse(r.publicBind(), "loopback bind");
        assertFalse(r.directAccessRisk());
    }

    @Test
    void velocityInModernAndLegacyPaperFiles() throws Exception {
        write("config/paper-global.yml", "proxies:\n  velocity:\n    enabled: true\n    online-mode: true\n");
        ProxySetup modern = ProxyDetector.detect(server(false, false, "10.0.0.5"), root, logger);
        assertTrue(modern.velocity());
        assertEquals(Java8.listOf("config/paper-global.yml"), modern.sources());
        assertFalse(modern.publicBind(), "private address");

        File other = new File(root, "legacy");
        other.mkdirs();
        Files.write(new File(other, "paper.yml").toPath(),
                "settings:\n  velocity-support:\n    enabled: true\n".getBytes(StandardCharsets.UTF_8));
        ProxySetup legacy = ProxyDetector.detect(server(false, false, "203.0.113.4"), other, logger);
        assertTrue(legacy.velocity());
        assertEquals(Java8.listOf("paper.yml"), legacy.sources());
        assertTrue(legacy.publicBind());
    }

    @Test
    void brokenFilesNeverFailTheDetection() throws Exception {
        write("config/paper-global.yml", "proxies: [unclosed\n  velocity: {\n");
        write("paper.yml", "settings:\n  velocity-support:\n    enabled: yes-please\n");
        ProxySetup r = ProxyDetector.detect(server(false, true, "0.0.0.0"), root, logger);
        assertFalse(r.velocity());
        assertTrue(r.unreadable().contains("paper-global.yml"));
        Server throwing = mock(Server.class);
        when(throwing.spigot()).thenThrow(new NoSuchMethodError("spigot"));
        when(throwing.getOnlineMode()).thenThrow(new IllegalStateException("boom"));
        ProxySetup none = ProxyDetector.detect(throwing, new File(root, "missing"), logger);
        assertFalse(none.detected());
    }

    @Test
    void bindAddressClassification() {
        assertTrue(ProxyDetector.isPublicBind(""));
        assertTrue(ProxyDetector.isPublicBind("0.0.0.0"));
        assertTrue(ProxyDetector.isPublicBind("::"));
        assertTrue(ProxyDetector.isPublicBind("198.51.100.7"));
        assertTrue(ProxyDetector.isPublicBind("mc.example.org"), "host names are never looked up");
        assertFalse(ProxyDetector.isPublicBind("127.0.0.1"));
        assertFalse(ProxyDetector.isPublicBind("192.168.1.20"));
        assertFalse(ProxyDetector.isPublicBind("::1"));
        assertFalse(ProxyDetector.isPublicBind("fe80::1"));
    }
}
