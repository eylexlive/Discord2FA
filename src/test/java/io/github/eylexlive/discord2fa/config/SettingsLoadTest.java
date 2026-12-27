package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link Settings#load}: typed, validated, one warning per invalid value, never throws, secrets never logged. */
class SettingsLoadTest {

    static String bundledConfig() throws Exception {
        try (InputStream in = SettingsLoadTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlFiles.readText(in);
        }
    }

    private static YamlConfiguration bundled() throws Exception {
        return YamlFiles.parse(bundledConfig());
    }

    @Test
    void bundledConfigLoadsToDefaultsWithoutWarnings() throws Exception {
        LogCapture log = new LogCapture("s");
        assertEquals(Settings.defaults(), Settings.load(bundled(), log.logger));
        assertEquals(Java8.listOf(), log.warnings());
    }

    @Test
    void nullOrEmptyConfigGivesDefaults() throws Exception {
        LogCapture log = new LogCapture("s");
        assertEquals(Settings.defaults(), Settings.load(null, log.logger));
        Settings empty = Settings.load(new YamlConfiguration(), log.logger);
        assertEquals("", empty.storage().mysql().password(), "M3: no password key = empty password, never 1234");
        assertEquals(Settings.defaults().toString(), empty.toString(), "everything else at its default");
        assertEquals(2, log.warnings().size(), "one line for null, one summary line for the missing keys");
    }

    @Test
    void typosNeverDisableSecurityOrThrow() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.ON_BOT_UNAVAILABLE, "ALLOWW");
        c.set(ConfigKeys.ON_STORAGE_FAILURE, "allow ");
        c.set(ConfigKeys.VERIFICATION_MODE, "buttons");
        c.set(ConfigKeys.RESTRICTIONS_HOLD_STYLE, "lie-down");
        c.set(ConfigKeys.TRUSTED_IP_ENABLED, "flase");
        c.set(ConfigKeys.VERIFICATION_MAX_ATTEMPTS, "five");
        c.set(ConfigKeys.VERIFICATION_TIMEOUT_SECONDS, 0);
        c.set(ConfigKeys.TRUSTED_IP_HOURS, 100000);
        c.set(ConfigKeys.CODE_LENGTH, 6.5);
        c.set(ConfigKeys.LINKING_CODE_EXPIRY_MINUTES, "15");
        c.set(ConfigKeys.MYSQL_PORT, "3307");
        c.set(ConfigKeys.METRICS, "off");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Settings.FailurePolicy.DENY, s.onBotUnavailable());
        assertEquals(Settings.FailurePolicy.ALLOW, s.onStorageFailure(), "case and spaces are tolerated");
        assertEquals(Settings.Mode.BOTH, s.verification().mode(), "the default (A4: BOTH)");
        assertEquals(Settings.HoldStyle.SIT, s.holdStyle());
        assertFalse(s.trustedIp().enabled(), "invalid trusted-ip.enabled -> the safer false (absent key -> true)");
        assertEquals(5, s.verification().maxAttempts());
        assertEquals(10, s.verification().timeoutSeconds(), "clamped to the minimum");
        assertEquals(8760, s.trustedIp().hours(), "clamped to the maximum");
        assertEquals(6, s.codeLength(), "6.5 is not a whole number");
        assertEquals(15, s.linking().codeExpiryMinutes(), "numeric text accepted");
        assertEquals(3307, s.storage().mysql().port());
        assertFalse(s.metrics());
        assertEquals(8, log.warnings().size(), log.text());
        for (String w : log.warnings()) {
            assertTrue(w.startsWith("config.yml: "), w);
        }
    }

    /** A5.2.1: admin-link-code-expiry-hours, default 24, clamped to 1 - 168; a v3 file without it gets 24. */
    @Test
    void adminLinkCodeExpiryHours() throws Exception {
        YamlConfiguration c = bundled();
        assertEquals(24, Settings.load(c, new LogCapture("s").logger).linking().adminCodeExpiryHours());
        c.set(ConfigKeys.LINKING_ADMIN_CODE_EXPIRY_HOURS, 6);
        assertEquals(6, Settings.load(c, new LogCapture("s").logger).linking().adminCodeExpiryHours());
        c.set(ConfigKeys.LINKING_ADMIN_CODE_EXPIRY_HOURS, 100000);
        assertEquals(168, Settings.load(c, new LogCapture("s").logger).linking().adminCodeExpiryHours());
        c.set(ConfigKeys.LINKING_ADMIN_CODE_EXPIRY_HOURS, null);
        assertEquals(24, Settings.load(c, new LogCapture("s").logger).linking().adminCodeExpiryHours());
    }

    /** A6: the bundled defaults, the README's "back to v3" recipe from YAML, clamping and junk. */
    @Test
    void presentationKeys() throws Exception {
        YamlConfiguration c = bundled();
        assertEquals(Settings.Presentation.DEFAULTS, Settings.load(c, new LogCapture("s").logger).presentation());
        YamlConfiguration v3 = YamlFiles.parse("chat-spacing: false\nreminder-style: V3\n"
                + "reminder-interval-seconds: 10\ntitles: false\nsounds: false\n");
        for (String k : new String[] {ConfigKeys.CHAT_SPACING, ConfigKeys.REMINDER_STYLE,
                ConfigKeys.REMINDER_INTERVAL_SECONDS, ConfigKeys.TITLES, ConfigKeys.SOUNDS}) {
            c.set(k, v3.get(k));
        }
        assertEquals(Settings.Presentation.V3_LOOK, Settings.load(c, new LogCapture("s").logger).presentation());
        c.set(ConfigKeys.REMINDER_INTERVAL_SECONDS, 3);
        assertEquals(5, Settings.load(c, new LogCapture("s").logger).presentation().reminderIntervalSeconds());
        c.set(ConfigKeys.REMINDER_INTERVAL_SECONDS, 500);
        assertEquals(120, Settings.load(c, new LogCapture("s").logger).presentation().reminderIntervalSeconds());
        c.set(ConfigKeys.REMINDER_STYLE, "FANCY");
        LogCapture log = new LogCapture("s");
        assertEquals(Settings.ReminderStyle.COMPACT, Settings.load(c, log.logger).presentation().reminderStyle());
        // a Discord2FA 3 file without the keys (before ConfigMigrator appends them): the defaults
        for (String k : new String[] {ConfigKeys.CHAT_SPACING, ConfigKeys.REMINDER_STYLE,
                ConfigKeys.REMINDER_INTERVAL_SECONDS, ConfigKeys.TITLES, ConfigKeys.SOUNDS}) {
            c.set(k, null);
        }
        assertEquals(Settings.Presentation.DEFAULTS, Settings.load(c, new LogCapture("s").logger).presentation());
    }

    @Test
    void mysqlEnabledSelectsTheStorageAndJunkIsSevere() throws Exception {
        YamlConfiguration c = bundled();
        assertEquals(Settings.StorageType.YAML, Settings.load(c, new LogCapture("s").logger).storage().type());
        c.set(ConfigKeys.MYSQL_ENABLED, true);
        assertEquals(Settings.StorageType.MYSQL, Settings.load(c, new LogCapture("s").logger).storage().type());
        c.set(ConfigKeys.MYSQL_ENABLED, "yes");
        assertEquals(Settings.StorageType.MYSQL, Settings.load(c, new LogCapture("s").logger).storage().type());
        c.set(ConfigKeys.MYSQL_ENABLED, "maybe");
        LogCapture log = new LogCapture("s");
        // I (D.md R1): an unreadable value never falls back to YAML (which would make MySQL-linked players look
        // unlinked); it is INVALID and Discord2FA applies on-storage-failure to every login
        assertEquals(Settings.StorageType.INVALID, Settings.load(c, log.logger).storage().type());
        assertTrue(log.all().get(0).startsWith("SEVERE"), log.text());
        assertTrue(log.text().contains("on-storage-failure"), log.text());
    }

    /** B.md request 2 (I): bot.dm-pacing.* are read and clamped like every other number. */
    @Test
    void dmPacingIsReadAndClamped() throws Exception {
        YamlConfiguration c = bundled();
        Settings s = Settings.load(c, new LogCapture("s").logger);
        assertEquals(250, s.bot().dmIntervalMillis());
        assertEquals(3, s.bot().dmMaxInFlight());
        c.set(ConfigKeys.BOT_DM_PACING_INTERVAL_MILLIS, 10);
        c.set(ConfigKeys.BOT_DM_PACING_MAX_IN_FLIGHT, 99);
        LogCapture log = new LogCapture("s");
        s = Settings.load(c, log.logger);
        assertEquals(100, s.bot().dmIntervalMillis());
        assertEquals(10, s.bot().dmMaxInFlight());
        assertEquals(2, log.warnings().size(), log.text());
    }

    @Test
    void secretsAreNeverLogged() throws Exception {
        YamlConfiguration c = bundled();
        c.createSection(ConfigKeys.BOT_TOKEN).set("x", "MTIzNDU2Nzg5.secret-token-value");
        c.createSection(ConfigKeys.MYSQL_PASSWORD).set("y", "hunter2-password");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Settings.TOKEN_PLACEHOLDER, s.bot().token());
        assertEquals("", s.storage().mysql().password(), "an unreadable password is empty, never the example");
        assertEquals(2, log.warnings().size(), log.text());
        assertFalse(log.text().contains("secret-token-value"), log.text());
        assertFalse(log.text().contains("hunter2"), log.text());
        assertTrue(log.text().contains("<hidden>"), log.text());
    }

    @Test
    void numericPasswordAndTokenAreKeptAsText() throws Exception {
        YamlConfiguration c = YamlFiles.parse(bundledConfig().replaceFirst("password: 1234", "password: 4321")
                .replace("bot-token: Your token here.", "bot-token: 12345"));
        Settings s = Settings.load(c, new LogCapture("s").logger);
        assertEquals("4321", s.storage().mysql().password());
        assertEquals("12345", s.bot().token());
    }

    @Test
    void adminIdsAreValidatedAndDeduplicated() throws Exception {
        String text = bundledConfig().replace("admin-ids: []",
                "admin-ids:\n    - 123456789012345678\n    - '<@!123456789012345678>'\n    - '98765432109876543'\n"
                        + "    - 12345\n    - 'abc'\n    - 18446744073709551615");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(YamlFiles.parse(text), log.logger);
        assertEquals(Java8.listOf("123456789012345678", "98765432109876543", "18446744073709551615"),
                s.notifications().adminIds(), "numbers parsed by YAML as Long/BigInteger are accepted as text");
        assertEquals(2, log.warnings().size(), log.text());
    }

    @Test
    void channelIdAcceptsMentionAndRejectsJunk() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, "<#123456789012345678>");
        assertEquals("123456789012345678", Settings.load(c, new LogCapture("s").logger).notifications().channelId());
        c.set(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, 123456789012345678L);
        assertEquals("123456789012345678", Settings.load(c, new LogCapture("s").logger).notifications().channelId());
        c.set(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, "general");
        LogCapture log = new LogCapture("s");
        assertEquals("", Settings.load(c, log.logger).notifications().channelId());
        assertEquals(1, log.warnings().size());
    }

    @Test
    void commandListsAreNormalised() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS, Java8.listOf("/Auth", "LOGIN", "  ", "auth", "/l now", "reg"));
        c.set(ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS, "/tempban %player% 20m 2FA");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Java8.listOf("auth", "login", "l", "reg"), s.allowedCommands());
        assertEquals(Java8.listOf("tempban %player% 20m 2FA"), s.verification().onFailCommands(),
                "a single string (v3 style) becomes a one-element list, without the slash");
        assertEquals(2, log.warnings().size(), "'/l now' plus the %player% warning (H2): " + log.text());
        assertTrue(log.text().contains("punishes the account OWNER"), log.text());
    }

    @Test
    void activityTypeV3DefaultIsPlayingWithoutAWarning() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.BOT_ACTIVITY_TYPE, "default");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Settings.LANGUAGE, s.language());
        assertEquals("PLAYING", s.bot().activityType());
        assertEquals(0, log.all().size(), log.text());
        c.set(ConfigKeys.BOT_ACTIVITY_TYPE, "dancing");
        log = new LogCapture("s");
        s = Settings.load(c, log.logger);
        assertEquals("PLAYING", s.bot().activityType());
        assertEquals(1, log.warnings().size());
        c.set(ConfigKeys.BOT_ACTIVITY_TYPE, "custom-status");
        assertEquals("CUSTOM_STATUS", Settings.load(c, new LogCapture("s").logger).bot().activityType());
    }

    @Test
    void missingKeysAreReportedOnceAndDefaulted() throws Exception {
        YamlConfiguration c = bundled();
        c.set("log-events", null);
        c.set(ConfigKeys.SERVER_NAME, null);
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Settings.defaults().notifications(), s.notifications());
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.warnings().get(0).contains(ConfigKeys.NOTIFICATIONS_EVENTS_VERIFIED), log.text());
        assertTrue(log.warnings().get(0).contains(ConfigKeys.SERVER_NAME), log.text());
    }

    @Test
    void turkishDefaultLocaleDoesNotBreakEnumsOrCommands() throws Exception {
        java.util.Locale before = java.util.Locale.getDefault();
        java.util.Locale.setDefault(new java.util.Locale("tr", "TR"));
        try {
            YamlConfiguration c = bundled();
            c.set(ConfigKeys.RESTRICTIONS_HOLD_STYLE, "sit");
            c.set(ConfigKeys.VERIFICATION_MODE, "code");
            c.set(ConfigKeys.ON_STORAGE_FAILURE, "allow");
            c.set(ConfigKeys.TRUSTED_IP_ENABLED, "TRUE");
            c.set(ConfigKeys.MYSQL_ENABLED, "TRUE");
            c.set(ConfigKeys.BOT_ACTIVITY_TYPE, "listening");
            c.set(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS, Java8.listOf("LINK", "IRC"));
            LogCapture log = new LogCapture("s");
            Settings s = Settings.load(c, log.logger);
            assertEquals(Settings.HoldStyle.SIT, s.holdStyle());
            assertEquals(Settings.Mode.CODE, s.verification().mode());
            assertEquals(Settings.FailurePolicy.ALLOW, s.onStorageFailure());
            assertTrue(s.trustedIp().enabled());
            assertEquals(Settings.StorageType.MYSQL, s.storage().type());
            assertEquals("LISTENING", s.bot().activityType());
            assertEquals(Java8.listOf("link", "irc"), s.allowedCommands(), "no dotless i under tr-TR");
            assertEquals(Java8.listOf(), log.warnings(), log.text());
        } finally {
            java.util.Locale.setDefault(before);
        }
    }

    // ------------------------------------------------------------------ hardening keys (spec A3)

    @Test
    void hardeningKeysHaveSafeDefaultsAndAreValidated() throws Exception {
        Settings d = Settings.load(bundled(), new LogCapture("s").logger);
        assertEquals(Settings.ProxyType.NONE, d.bot().proxy().type());
        assertEquals(Settings.BedrockPolicy.STAFF_ONLY, d.bedrockPolicy());
        assertEquals("", d.fallbackChannelId());
        assertFalse(d.proxyAcknowledged());
        assertTrue(d.verification().onDenyCommands().isEmpty());

        YamlConfiguration c = bundled();
        c.set(ConfigKeys.BOT_PROXY_TYPE, "socks5");
        c.set(ConfigKeys.BOT_PROXY_HOST, "203.0.113.9");
        c.set(ConfigKeys.BOT_PROXY_PORT, 1080);
        c.set(ConfigKeys.BOT_PROXY_USERNAME, "bob");
        c.set(ConfigKeys.BOT_PROXY_PASSWORD, "proxy-secret-pw");
        c.set(ConfigKeys.BEDROCK_POLICY, "exempt");
        c.set(ConfigKeys.DISCORD_FALLBACK_CHANNEL_ID, "<#923456789012345678>");
        c.set(ConfigKeys.PROXY_ACKNOWLEDGED, true);
        c.set(ConfigKeys.VERIFICATION_ON_DENY_COMMANDS, Java8.listOf("/ban-ip %ip%", " "));
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Settings.ProxyType.SOCKS5, s.bot().proxy().type());
        assertEquals("203.0.113.9", s.bot().proxy().host());
        assertEquals("proxy-secret-pw", s.bot().proxy().password());
        assertFalse(s.bot().toString().contains("proxy-secret-pw"));
        assertFalse(s.toString().contains("proxy-secret-pw"));
        assertEquals(Settings.BedrockPolicy.EXEMPT, s.bedrockPolicy());
        assertEquals("923456789012345678", s.fallbackChannelId());
        assertTrue(s.proxyAcknowledged());
        assertEquals(Java8.listOf("ban-ip %ip%"), s.verification().onDenyCommands());
        assertTrue(log.warnings().isEmpty(), log.text());

        YamlConfiguration bad = bundled();
        bad.set(ConfigKeys.BOT_PROXY_TYPE, "HTTP");
        bad.set(ConfigKeys.BOT_PROXY_HOST, "");
        bad.set(ConfigKeys.BOT_PROXY_PASSWORD, "proxy-secret-pw");
        bad.set(ConfigKeys.BEDROCK_POLICY, "sometimes");
        bad.set(ConfigKeys.DISCORD_FALLBACK_CHANNEL_ID, "general");
        bad.set(ConfigKeys.PROXY_ACKNOWLEDGED, "maybe");
        LogCapture badLog = new LogCapture("s");
        Settings b = Settings.load(bad, badLog.logger);
        assertEquals(Settings.ProxyType.NONE, b.bot().proxy().type(), "HTTP without a host: direct connection");
        // FIX ux-config-docs-unsafe-fallbacks: an unreadable policy falls back to the strictest one, not to fewer checks
        assertEquals(Settings.BedrockPolicy.REQUIRE, b.bedrockPolicy());
        assertEquals("", b.fallbackChannelId());
        assertFalse(b.proxyAcknowledged(), "an unreadable value keeps the warning");
        assertFalse(badLog.text().contains("proxy-secret-pw"), badLog.text());
        assertEquals(4, badLog.warnings().size(), badLog.text());
    }

    /** FIX ux-config-docs-unsafe-fallbacks: the obvious typo "REQUIRED" means REQUIRE, without a warning. */
    @Test
    void bedrockPolicyRequiredIsAnAliasOfRequire() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.BEDROCK_POLICY, "required");
        LogCapture log = new LogCapture("s");
        assertEquals(Settings.BedrockPolicy.REQUIRE, Settings.load(c, log.logger).bedrockPolicy());
        assertTrue(log.warnings().isEmpty(), log.text());
    }

    // ------------------------------------------------------------------ Discord2FA 3 keys (spec A4, A4.1)

    @Test
    void codeLengthReadsTheV3SpellingAndTheNewKeyWins() throws Exception {
        String text = bundledConfig();
        YamlConfiguration v3Only = YamlFiles.parse(text.replace("code-length: 6", "code-lenght: 8"));
        LogCapture log = new LogCapture("s");
        assertEquals(8, Settings.load(v3Only, log.logger).codeLength());
        assertTrue(log.warnings().isEmpty(), "the v3 spelling alone is not reported missing: " + log.text());
        YamlConfiguration both = YamlFiles.parse(text.replace("code-length: 6", "code-lenght: 8\ncode-length: 5"));
        assertEquals(5, Settings.load(both, new LogCapture("s").logger).codeLength(), "code-length wins");
        YamlConfiguration tooLong = YamlFiles.parse(text.replace("code-length: 6", "code-lenght: 40"));
        assertEquals(10, Settings.load(tooLong, new LogCapture("s").logger).codeLength(), "clamped to 4..10");
    }

    @Test
    void codeTypeAndGenerateNewCodeAlways() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.CODE_TYPE, "alphanumeric");
        c.set(ConfigKeys.GENERATE_NEW_CODE_ALWAYS, false);
        Settings s = Settings.load(c, new LogCapture("s").logger);
        assertEquals(Settings.CodeType.ALPHANUMERIC, s.codeType());
        assertFalse(s.generateNewCodeAlways());
        c.set(ConfigKeys.CODE_TYPE, "EMOJI");
        LogCapture log = new LogCapture("s");
        assertEquals(Settings.CodeType.NUMERIC, Settings.load(c, log.logger).codeType());
        assertEquals(1, log.warnings().size(), log.text());
    }

    @Test
    void v3DefaultAdminIdIsIgnoredOthersAreKept() throws Exception {
        String text = bundledConfig().replace("admin-ids: []",
                "admin-ids:\n    - 324289979188510730\n    - '123456789012345678'");
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(YamlFiles.parse(text), log.logger);
        assertEquals(Java8.listOf("123456789012345678"), s.notifications().adminIds());
        assertTrue(log.text().contains("324289979188510730"), log.text());
        assertTrue(log.warnings().isEmpty(), "an info line, not a warning: " + log.text());
    }

    @Test
    void explicitDmRecipientsAreMergedOnceAndCanBeRevokedOnReload() throws Exception {
        YamlConfiguration c = bundled();
        String legacy = ConfigKeys.V3_DEFAULT_ADMIN_ID;
        String other = "123456789012345678";
        c.set(ConfigKeys.NOTIFICATIONS_ADMIN_IDS, Java8.listOf("<@!" + legacy + ">", other));
        c.set(ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS, Java8.listOf(legacy, "<@" + other + ">", legacy));
        LogCapture log = new LogCapture("s");
        assertEquals(Java8.listOf(other, legacy), Settings.load(c, log.logger).notifications().adminIds());
        assertTrue(log.warnings().isEmpty(), log.text());
        c.set(ConfigKeys.LOGS_ENABLED, false);
        assertFalse(Settings.load(c, log.logger).notifications().hasRecipients());
        c.set(ConfigKeys.LOGS_ENABLED, true);
        c.set(ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS, Java8.listOf());
        assertEquals(Java8.listOf(other), Settings.load(c, log.logger).notifications().adminIds());
    }

    @Test
    void explicitRecipientsValidateIdsAndReportTheCorrectKey() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS, Java8.listOf("invalid", "123456789012345678"));
        LogCapture log = new LogCapture("s");
        assertEquals(Java8.listOf("123456789012345678"), Settings.load(c, log.logger).notifications().adminIds());
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.warnings().get(0).contains(ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS), log.text());
    }

    @Test
    void logsDisabledMeansNoRecipients() throws Exception {
        YamlConfiguration c = YamlFiles.parse(bundledConfig().replace("admin-ids: []", "admin-ids: ['123456789012345678']"));
        c.set(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, "223456789012345678");
        assertTrue(Settings.load(c, new LogCapture("s").logger).notifications().hasRecipients());
        c.set(ConfigKeys.LOGS_ENABLED, false);
        assertFalse(Settings.load(c, new LogCapture("s").logger).notifications().hasRecipients());
    }

    @Test
    void v3WhitelistsAreReadAndCancelFalseIsNotHonoured() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.WHITELIST_CHAT_USE, Java8.listOf("Hello"));
        c.set(ConfigKeys.WHITELIST_BLOCK_BREAK, Java8.listOf("stone"));
        c.set(ConfigKeys.WHITELIST_INVENTORY_OPEN, Java8.listOf("ANVIL"));
        c.set(ConfigKeys.CANCEL_CHAT_USE, false);
        c.set(ConfigKeys.CANCEL_COMMAND_USE, false);
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertEquals(Java8.listOf("Hello"), s.whitelists().chatWords(), "chat words stay exact (v3)");
        assertEquals(Java8.listOf("STONE"), s.whitelists().breakBlocks());
        assertEquals(Java8.listOf("ANVIL"), s.whitelists().inventoryTypes());
        assertEquals(Java8.listOf("PHYSICAL"), s.whitelists().interactActions());
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.text().contains(ConfigKeys.CANCEL_CHAT_USE) && log.text().contains("not honoured"), log.text());
    }

    @Test
    void loginSecuritySupportOnIsReportedOnce() throws Exception {
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.LOGINSECURITY_SUPPORT, false);
        LogCapture quiet = new LogCapture("s");
        Settings.load(c, quiet.logger);
        assertTrue(quiet.warnings().isEmpty(), quiet.text());
        c.set(ConfigKeys.LOGINSECURITY_SUPPORT, true);
        LogCapture log = new LogCapture("s");
        Settings.load(c, log.logger);
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.text().contains("loginsecurity-support is ignored"), log.text());
    }

    @Test
    void v3TokenPlaceholderMeansNoToken() throws Exception {
        assertFalse(Settings.load(bundled(), new LogCapture("s").logger).bot().tokenConfigured());
        YamlConfiguration c = bundled();
        c.set(ConfigKeys.BOT_TOKEN, "PUT-YOUR-BOT-TOKEN-HERE");
        assertFalse(Settings.load(c, new LogCapture("s").logger).bot().tokenConfigured());
        c.set(ConfigKeys.BOT_TOKEN, "MTIz.abc.def");
        assertTrue(Settings.load(c, new LogCapture("s").logger).bot().tokenConfigured());
    }

    /** A bare "bot-token:" parses to nothing: no token, reported as missing, never a crash. */
    @Test
    void bareTokenKeyMeansNoToken() throws Exception {
        YamlConfiguration c = YamlFiles.parse(bundledConfig().replace("bot-token: Your token here.", "bot-token:"));
        LogCapture log = new LogCapture("s");
        Settings s = Settings.load(c, log.logger);
        assertFalse(s.bot().tokenConfigured());
        assertTrue(log.text().contains(ConfigKeys.BOT_TOKEN), log.text());
    }

    /** A4 fix pass M3: "password:" with nothing after it is an empty password. */
    @Test
    void emptyMysqlPasswordIsEmpty() throws Exception {
        YamlConfiguration c = YamlFiles.parse(bundledConfig().replaceFirst("password: 1234", "password:"));
        assertEquals("", Settings.load(c, new LogCapture("s").logger).storage().mysql().password());
    }
}
