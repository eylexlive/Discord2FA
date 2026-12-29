package io.github.eylexlive.discord2fa;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.discord.GatewayConfig;
import io.github.eylexlive.discord2fa.util.UpdateCheck;
import org.bukkit.configuration.InvalidConfigurationException;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Package I: the pure parts of the plugin main's wiring and the update check (no server). */
class IntegrationWiringTest {

    private static Messages bundled(String lang) throws Exception {
        try (InputStream in = IntegrationWiringTest.class.getClassLoader()
                .getResourceAsStream("config.yml")) { // spec A4: the texts live in config.yml
            org.bukkit.configuration.file.YamlConfiguration y = YamlFiles.load(in);
            Map<String, String> map = new LinkedHashMap<>();
            for (String key : MessageKeys.ALL) {
                map.put(key, y.getString(key));
            }
            return new Messages(lang, map);
        }
    }

    private static Settings withBot(Settings d, Settings.Bot bot) {
        return new Settings(d.language(), d.serverName(), bot, d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), d.linking(), d.authMeHook(), d.discordSrvLinks(),
                d.notifications(), d.storage(), d.allowedCommands(), d.holdStyle(), d.checkForUpdates(), d.metrics());
    }

    @Test
    void gatewayConfigNeverCarriesThePlaceholderTokenAndUsesTheDiscordTexts() throws Exception {
        Settings d = Settings.defaults();
        Messages m = bundled("tr");
        GatewayConfig placeholder = Discord2FA.gatewayConfig(d, m);
        assertEquals("", placeholder.botToken(), "the shipped placeholder is never sent to Discord");
        assertEquals(m.plain(MessageKeys.DISCORD_COMMAND_DESCRIPTION), placeholder.linkCommandDescription());
        assertEquals(m.plain(MessageKeys.DISCORD_REQUEST_INVALID), placeholder.requestInvalidText());
        assertEquals(m.plain(MessageKeys.DISCORD_BUTTON_ERROR), placeholder.buttonErrorText());
        assertEquals(m.plain(MessageKeys.DISCORD_LINK_ERROR), placeholder.linkErrorText());
        assertEquals(Discord2FA.GATEWAY_STOP_TIMEOUT, placeholder.shutdownTimeout());
        assertFalse(placeholder.toString().contains(Settings.TOKEN_PLACEHOLDER));

        assertEquals(250L, placeholder.dmIntervalMillis());
        assertEquals(3, placeholder.dmMaxInFlight());
        Settings real = withBot(d, new Settings.Bot("abc.def.ghi", true, "WATCHING", "you", 600, 2));
        GatewayConfig c = Discord2FA.gatewayConfig(real, m);
        assertEquals(600L, c.dmIntervalMillis(), "bot.dm-pacing reaches the gateway (B.md request 2)");
        assertEquals(2, c.dmMaxInFlight());
        assertEquals("abc.def.ghi", c.botToken());
        assertTrue(c.activityEnabled());
        assertEquals("WATCHING", c.activityType());
        assertFalse(c.toString().contains("abc.def.ghi"), "token never in toString");
    }

    @Test
    void reloadListsExactlyTheKeysThatNeedARestart() {
        Settings d = Settings.defaults();
        assertEquals(Java8.listOf(), Discord2FA.restartNeeded(d, d));
        Settings token = withBot(d, new Settings.Bot("new-token", false, "PLAYING", "Minecraft"));
        List<String> out = Discord2FA.restartNeeded(d, token);
        assertEquals(1, out.size(), out.toString());
        assertEquals("bot-token", out.get(0));
        assertFalse(String.join(",", out).contains("new-token"), "never the value");

        Settings mysql = new Settings(d.language(), d.serverName(), d.bot(), d.verification(), d.codeLength(),
                d.trustedIp(), d.onBotUnavailable(), d.onStorageFailure(), new Settings.Linking(true, 10), true,
                true, d.notifications(),
                new Settings.StorageSettings(Settings.StorageType.MYSQL, 9, d.storage().mysql()),
                d.allowedCommands(), Settings.HoldStyle.FREEZE, false, false);
        List<String> many = Discord2FA.restartNeeded(d, mysql);
        assertTrue(many.contains("mysql"), many.toString());
        assertTrue(many.contains("link-code-expiry-minutes"), many.toString());
        assertTrue(many.contains("discordsrv-links (switching it on)"), many.toString());
        assertTrue(many.contains("metrics"), many.toString());
        assertFalse(String.join(",", many).contains("hold"), "hold-style applies live: " + many);
        assertFalse(String.join(",", many).contains("load-timeout"), "read at every pre-login: " + many);
    }

    @Test
    void versionsCompareNumericallyWithSnapshotsBeforeReleases() {
        assertTrue(UpdateCheck.compare("3.5", "4.0.0-SNAPSHOT") < 0, "v3's string check called this outdated");
        assertTrue(UpdateCheck.compare("4.0.0", "4.0.0-SNAPSHOT") > 0);
        assertEquals(0, UpdateCheck.compare("4.0", "4.0.0"));
        assertTrue(UpdateCheck.compare("4.0.10", "4.0.9") > 0, "numeric, not lexicographic");
        assertTrue(UpdateCheck.compare("v4.1", "4.0.3") > 0);
        assertTrue(UpdateCheck.compare("garbage", "4.0.0") < 0);
        assertFalse(UpdateCheck.compare("4.0.0-SNAPSHOT", "3.5") < 0);
    }

    @Test
    void releaseCandidatesFollowSnapshotsAndPrecedeStableBuilds() {
        assertTrue(UpdateCheck.compare("4.0.0-rc.1", "4.0.0-SNAPSHOT") > 0);
        assertTrue(UpdateCheck.compare("4.0.0-SNAPSHOT", "4.0.0-rc.1") < 0);
        assertTrue(UpdateCheck.compare("v4.0.0-rc.10", "4.0.0-RC.2") > 0);
        assertTrue(UpdateCheck.compare("4.0.0", "4.0.0-rc.1") > 0);
        assertEquals(0, UpdateCheck.compare("v4.0.0-rc.1", "4.0.0-RC.1"));
    }

    @Test
    void parserPositionIsReportedWithoutTheParserMessage() {
        try {
            YamlFiles.parse("bot:\n  token: 'SECRET-TOKEN-VALUE\nmetrics: [\n");
        } catch (InvalidConfigurationException e) {
            String where = YamlFiles.errorPosition(e);
            assertTrue(where.matches(" \\(line \\d+, column \\d+\\)"), where);
            assertFalse(where.contains("SECRET"), where);
            return;
        }
        throw new AssertionError("invalid YAML parsed");
    }

    /** spec A3.8: the proxy reaches the gateway config, and changing it needs a restart. */
    @Test
    void botProxyIsPassedToTheGatewayAndNeedsARestart() throws Exception {
        Settings d = Settings.defaults();
        assertEquals(io.github.eylexlive.discord2fa.discord.ProxyConfig.NONE, Discord2FA.proxyConfig(d.bot().proxy()));
        Settings.BotProxy socks = new Settings.BotProxy(Settings.ProxyType.SOCKS5, "203.0.113.9", 1080, "bob", "pw");
        io.github.eylexlive.discord2fa.discord.ProxyConfig mapped = Discord2FA.proxyConfig(socks);
        assertEquals(io.github.eylexlive.discord2fa.discord.ProxyConfig.Type.SOCKS5, mapped.type());
        assertEquals("203.0.113.9", mapped.host());
        assertEquals(1080, mapped.port());
        assertEquals("pw", mapped.password());
        Settings.Bot bot = new Settings.Bot(d.bot().token(), d.bot().activityEnabled(), d.bot().activityType(),
                d.bot().activityText(), d.bot().dmIntervalMillis(), d.bot().dmMaxInFlight(), socks);
        Settings next = new Settings(d.language(), d.serverName(), bot, d.verification(), d.codeLength(), d.trustedIp(),
                d.onBotUnavailable(), d.onStorageFailure(), d.linking(), d.authMeHook(), d.discordSrvLinks(),
                d.notifications(), d.storage(), d.allowedCommands(), d.holdStyle(), d.checkForUpdates(), d.metrics());
        assertTrue(Discord2FA.restartNeeded(d, next).contains("bot-proxy"));
        assertEquals(mapped, Discord2FA.gatewayConfig(next, bundled("en")).proxy());
    }

    /** A5.1.1 (P8): discordsrv-links needs DiscordSRV 1.27+; an unreadable version is accepted. */
    @Test
    void discordSrvVersionGate() {
        assertTrue(Discord2FA.discordSrvVersionSupported("1.30.5"));
        assertTrue(Discord2FA.discordSrvVersionSupported("1.27.0"));
        assertTrue(Discord2FA.discordSrvVersionSupported("2.0.0-SNAPSHOT"));
        assertFalse(Discord2FA.discordSrvVersionSupported("1.26.2"));
        assertFalse(Discord2FA.discordSrvVersionSupported("1.24.0-SNAPSHOT"));
        assertTrue(Discord2FA.discordSrvVersionSupported("custom"));
        assertTrue(Discord2FA.discordSrvVersionSupported(null));
    }

    /** A5.1.6: texts the bot got at start-up are listed when a reload changed them. */
    @Test
    void reloadListsChangedBotTexts() {
        java.util.Map<String, String> a = new java.util.LinkedHashMap<>();
        a.put(io.github.eylexlive.discord2fa.config.MessageKeys.DISCORD_COMMAND_DESCRIPTION, "one");
        java.util.Map<String, String> b = new java.util.LinkedHashMap<>(a);
        io.github.eylexlive.discord2fa.config.Messages ma = new io.github.eylexlive.discord2fa.config.Messages("en", a);
        assertEquals(Java8.listOf(), Discord2FA.restartNeededTexts(ma,
                new io.github.eylexlive.discord2fa.config.Messages("en", b)));
        b.put(io.github.eylexlive.discord2fa.config.MessageKeys.DISCORD_COMMAND_DESCRIPTION, "two");
        assertEquals(Java8.listOf(io.github.eylexlive.discord2fa.config.MessageKeys.DISCORD_COMMAND_DESCRIPTION),
                Discord2FA.restartNeededTexts(ma, new io.github.eylexlive.discord2fa.config.Messages("en", b)));
    }
}
