package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.Placeholders;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks the bundled config.yml (settings and texts, spec A4) and plugin.yml against the Java constants. */
class ResourceFilesTest {

    private static Map<String, Object> load(String name) throws IOException {
        try (InputStream in = ResourceFilesTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name + " missing from resources");
            Object root = new Yaml().load(new String(Java8.readAllBytes(in), StandardCharsets.UTF_8));
            assertInstanceOf(Map.class, root, name);
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) root;
            return map;
        }
    }

    private static String raw(String name) throws IOException {
        try (InputStream in = ResourceFilesTest.class.getClassLoader().getResourceAsStream(name)) {
            assertNotNull(in, name);
            return new String(Java8.readAllBytes(in), StandardCharsets.UTF_8);
        }
    }

    /** Flattens nested maps to dotted leaf keys. Lists and scalars are leaves. Keys must be strings. */
    private static Map<String, Object> flatten(Map<?, ?> map, String prefix) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            assertInstanceOf(String.class, e.getKey(), "non-string key (YAML 1.1 boolean?) under " + prefix);
            String key = prefix.isEmpty() ? (String) e.getKey() : prefix + "." + e.getKey();
            if (e.getValue() instanceof Map<?, ?>) {
                out.putAll(flatten((Map<?, ?>) e.getValue(), key));
            } else {
                out.put(key, e.getValue());
            }
        }
        return out;
    }

    /** @return a readable difference of two key sets (only the keys that differ) */
    private static String diff(Set<String> expected, Set<String> actual) {
        Set<String> missing = new java.util.TreeSet<>(expected);
        missing.removeAll(actual);
        Set<String> extra = new java.util.TreeSet<>(actual);
        extra.removeAll(expected);
        return "missing " + missing + ", unexpected " + extra;
    }

    private static List<String> constants(Class<?> type) throws IllegalAccessException {
        List<String> out = new ArrayList<>();
        for (Field f : type.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class && !f.getName().startsWith("V3_")) {
                out.add((String) f.get(null));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ messages (spec A4: inside config.yml)

    /** Paths of the Discord-side texts (plain Discord markdown, no colour codes). */
    private static boolean discordText(String key) {
        return key.startsWith("v4-messages.discord.") || key.equals(MessageKeys.DISCORD_CODE_MESSAGE)
                || key.startsWith("logs.") || key.startsWith("authentication-for-players.");
    }

    /** Every placeholder name a text may use (MessageKeys class doc plus the setup/reason ones). */
    private static final Set<String> KNOWN_PLACEHOLDERS = new HashSet<>(Java8.listOf("player", "code", "codes",
            "seconds", "countdown", "rights", "left", "attempts", "count", "minutes", "discord", "id", "discord_name",
            "ip", "ip_status", "time", "server", "page", "pages", "total", "list", "uuid", "until", "held", "method",
            "label", "usage", "reason", "url", "bot", "type", "state", "hooks", "detail", "step", "spawned", "failed",
            "nl", "prefix", "keys", "warning", "hours", "text",
            // A7
            "query", "admin", "days", "username", "display", "tags"));

    @Test
    void messageConstantsAreTextsOfTheBundledConfig() throws Exception {
        Map<String, Object> cfg = flatten(load("config.yml"), "");
        Set<String> constants = new HashSet<>(constants(MessageKeys.class));
        constants.remove(MessageKeys.PREFIX); // optional, not shipped
        assertEquals(constants, new HashSet<>(MessageKeys.ALL), diff(constants, new HashSet<>(MessageKeys.ALL)));
        for (String key : MessageKeys.ALL) {
            assertInstanceOf(String.class, cfg.get(key), "config.yml text " + key);
            assertFalse(Java8.isBlank((String) cfg.get(key)), key + " is blank");
        }
        for (String key : MessageKeys.V3_TEXTS) {
            assertInstanceOf(String.class, cfg.get(key), "v3 text " + key);
        }
        assertFalse(cfg.containsKey(MessageKeys.PREFIX));
    }

    @Test
    void messageValuesUseKnownPlaceholdersAndDiscordTextsHaveNoColours() throws Exception {
        Map<String, Object> cfg = flatten(load("config.yml"), "");
        for (Map.Entry<String, Object> e : cfg.entrySet()) {
            String key = e.getKey();
            if (!(key.startsWith("messages.") || key.startsWith("v4-messages.") || MessageKeys.V3_TEXTS.contains(key))) {
                continue;
            }
            String text = (String) e.getValue();
            for (String name : Placeholders.namesIn(text)) {
                assertTrue(KNOWN_PLACEHOLDERS.contains(name), "unknown placeholder %" + name + "% in " + key);
            }
            if (discordText(key)) {
                assertFalse(Pattern.compile("&[0-9a-fk-or]").matcher(text).find(), "colour code in " + key);
                assertFalse(text.contains("%prefix%"), key);
            }
        }
    }

    @Test
    void discordLimitsRespected() throws Exception {
        Map<String, Object> m = flatten(load("config.yml"), "");
        for (String k : Java8.listOf(MessageKeys.DISCORD_COMMAND_DESCRIPTION, MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION)) {
            int len = ((String) m.get(k)).length();
            assertTrue(len >= 1 && len <= 100, k + " length " + len);
        }
        for (String k : Java8.listOf(MessageKeys.DISCORD_BUTTON_APPROVE, MessageKeys.DISCORD_BUTTON_DENY)) {
            assertTrue(((String) m.get(k)).length() <= 80, k);
        }
    }

    @Test
    void noDiscriminatorsAndNoHardCodedIds() throws Exception {
        for (String file : Java8.listOf("config.yml", "plugin.yml")) {
            String text = raw(file);
            // v3 defect 4 (name#1234) and 11 (hard-coded Discord id).
            assertFalse(Pattern.compile("#\\d{4}\\b").matcher(text).find(), file + " mentions a #1234 tag");
            assertFalse(Pattern.compile("\\d{17,20}").matcher(text).find(), file + " contains a Discord id");
            assertFalse(text.contains(ConfigKeys.V3_DEFAULT_ADMIN_ID), file);
        }
    }

    @Test
    void messageFilesAndLanguageAreGone() {
        assertTrue(ResourceFilesTest.class.getClassLoader().getResource("messages_en.yml") == null, "A4 item 2");
        assertTrue(ResourceFilesTest.class.getClassLoader().getResource("messages_tr.yml") == null, "A4 item 2");
    }

    // ------------------------------------------------------------------ config

    @Test
    void configContainsExactlyTheDeclaredKeys() throws Exception {
        Map<String, Object> cfg = flatten(load("config.yml"), "");
        Set<String> expected = new HashSet<>(ConfigKeys.ALL);
        expected.addAll(MessageKeys.ALL);
        expected.addAll(MessageKeys.V3_TEXTS);
        assertEquals(expected, cfg.keySet(), diff(expected, cfg.keySet()));
        Set<String> declared = new HashSet<>(constants(ConfigKeys.class));
        declared.remove(ConfigKeys.CODE_LENGTH_V3); // the v3 spelling: read, not shipped (A4.1)
        declared.remove(ConfigKeys.V3_DEFAULT_ADMIN_ID);
        assertEquals(new HashSet<>(ConfigKeys.ALL), declared, "ConfigKeys constants vs ALL");
        assertFalse(cfg.containsKey("language"), "A4 item 2: no language key");
    }

    /** A4 item 1: everything that existed in v3 keeps its v3 key name, nesting and order. */
    @Test
    void v3KeysKeepTheirOrderAndNesting() throws Exception {
        Map<String, Object> v3 = flatten((Map<?, ?>) new Yaml().load(raw("fixtures/v3-config.yml")), "");
        List<String> v4Keys = new ArrayList<>(flatten(load("config.yml"), "").keySet());
        List<String> expectedOrder = new ArrayList<>();
        for (String k : v3.keySet()) {
            expectedOrder.add(k.equals(ConfigKeys.CODE_LENGTH_V3) ? ConfigKeys.CODE_LENGTH : k);
        }
        List<String> v3Part = v4Keys.subList(0, expectedOrder.size());
        assertEquals(expectedOrder, v3Part, "the v3 part of the bundled file, in v3 order");
    }

    @Test
    void configDefaultsMatchSettingsDefaults() throws Exception {
        Map<String, Object> c = flatten(load("config.yml"), "");
        Settings d = Settings.defaults();
        assertEquals(d.serverName(), c.get(ConfigKeys.SERVER_NAME));
        assertEquals(d.bot().token(), c.get(ConfigKeys.BOT_TOKEN));
        assertEquals("Your token here.", c.get(ConfigKeys.BOT_TOKEN), "the v3 placeholder");
        assertEquals(d.bot().activityEnabled(), c.get(ConfigKeys.BOT_ACTIVITY_ENABLED));
        assertEquals("DEFAULT", c.get(ConfigKeys.BOT_ACTIVITY_TYPE), "v3 value, read as PLAYING");
        assertEquals("PLAYING", d.bot().activityType());
        assertEquals(d.bot().activityText(), c.get(ConfigKeys.BOT_ACTIVITY_TEXT));
        assertEquals(d.bot().dmIntervalMillis(), c.get(ConfigKeys.BOT_DM_PACING_INTERVAL_MILLIS));
        assertEquals(d.bot().dmMaxInFlight(), c.get(ConfigKeys.BOT_DM_PACING_MAX_IN_FLIGHT));
        assertEquals(d.verification().mode().name(), c.get(ConfigKeys.VERIFICATION_MODE));
        assertEquals("BOTH", c.get(ConfigKeys.VERIFICATION_MODE), "A4 item 5: default BOTH");
        assertEquals(d.verification().timeoutSeconds(), c.get(ConfigKeys.VERIFICATION_TIMEOUT_SECONDS));
        assertEquals(d.verification().maxAttempts(), c.get(ConfigKeys.VERIFICATION_MAX_ATTEMPTS));
        assertEquals(d.verification().attemptWindowMinutes(), c.get(ConfigKeys.VERIFICATION_ATTEMPT_WINDOW_MINUTES));
        assertEquals("", c.get(ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS), "A4.1: no default punishment");
        assertEquals(Java8.listOf(), d.verification().onFailCommands());
        assertEquals(d.codeLength(), c.get(ConfigKeys.CODE_LENGTH));
        assertEquals(d.codeType().name(), c.get(ConfigKeys.CODE_TYPE));
        assertEquals(d.generateNewCodeAlways(), c.get(ConfigKeys.GENERATE_NEW_CODE_ALWAYS));
        assertEquals(d.trustedIp().enabled(), c.get(ConfigKeys.TRUSTED_IP_ENABLED));
        assertEquals(d.trustedIp().hours(), c.get(ConfigKeys.TRUSTED_IP_HOURS));
        assertEquals(d.onBotUnavailable().name(), c.get(ConfigKeys.ON_BOT_UNAVAILABLE));
        assertEquals(d.onStorageFailure().name(), c.get(ConfigKeys.ON_STORAGE_FAILURE));
        assertEquals(d.linking().selfService(), c.get(ConfigKeys.LINKING_SELF_SERVICE));
        assertEquals(false, c.get(ConfigKeys.LINKING_SELF_SERVICE), "v3 default");
        assertEquals(d.linking().codeExpiryMinutes(), c.get(ConfigKeys.LINKING_CODE_EXPIRY_MINUTES));
        assertEquals(d.authMeHook(), c.get(ConfigKeys.HOOKS_AUTHME));
        assertEquals(d.discordSrvLinks(), c.get(ConfigKeys.DISCORDSRV_USE_LINKS));
        assertEquals(true, c.get(ConfigKeys.LOGS_ENABLED));
        assertEquals(d.notifications().adminIds(), c.get(ConfigKeys.NOTIFICATIONS_ADMIN_IDS));
        assertEquals(Java8.listOf(), c.get(ConfigKeys.NOTIFICATIONS_ADMIN_IDS), "A4 item 1: default empty");
        assertEquals(d.notifications().channelId(), c.get(ConfigKeys.NOTIFICATIONS_CHANNEL_ID));
        assertEquals(d.notifications().verified(), c.get(ConfigKeys.NOTIFICATIONS_EVENTS_VERIFIED));
        assertEquals(d.notifications().wrongCode(), c.get(ConfigKeys.NOTIFICATIONS_EVENTS_WRONG_CODE));
        assertEquals(d.notifications().attemptsExhausted(), c.get(ConfigKeys.NOTIFICATIONS_EVENTS_ATTEMPTS_EXHAUSTED));
        assertEquals(d.notifications().denied(), c.get(ConfigKeys.NOTIFICATIONS_EVENTS_DENIED));
        assertEquals(false, c.get(ConfigKeys.MYSQL_ENABLED));
        assertEquals(Settings.StorageType.YAML, d.storage().type());
        assertEquals(d.storage().loadTimeoutSeconds(), c.get(ConfigKeys.STORAGE_LOAD_TIMEOUT_SECONDS));
        assertEquals(d.storage().mysql().host(), c.get(ConfigKeys.MYSQL_HOST));
        assertEquals(d.storage().mysql().port(), c.get(ConfigKeys.MYSQL_PORT));
        assertEquals(d.storage().mysql().database(), c.get(ConfigKeys.MYSQL_DATABASE));
        assertEquals(d.storage().mysql().username(), c.get(ConfigKeys.MYSQL_USERNAME));
        assertEquals(d.storage().mysql().password(), String.valueOf(c.get(ConfigKeys.MYSQL_PASSWORD)));
        assertEquals(d.storage().mysql().useSsl(), c.get(ConfigKeys.MYSQL_USE_SSL));
        assertEquals(d.storage().mysql().poolSize(), c.get(ConfigKeys.MYSQL_POOL_SIZE));
        assertEquals(d.allowedCommands(), c.get(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS));
        assertEquals(Java8.listOf("auth"), c.get(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS), "v3 default");
        for (String cancel : Java8.listOf(ConfigKeys.CANCEL_COMMAND_USE, ConfigKeys.CANCEL_ITEM_DROP,
                ConfigKeys.CANCEL_BLOCK_BREAK, ConfigKeys.CANCEL_BLOCK_PLACE, ConfigKeys.CANCEL_CHAT_USE,
                ConfigKeys.CANCEL_INVENTORY_CLICK, ConfigKeys.CANCEL_PLAYER_INTERACT, ConfigKeys.CANCEL_INVENTORY_OPEN)) {
            assertEquals(true, c.get(cancel), cancel);
        }
        assertEquals(d.whitelists().chatWords(), c.get(ConfigKeys.WHITELIST_CHAT_USE));
        assertEquals(d.whitelists().dropMaterials(), c.get(ConfigKeys.WHITELIST_ITEM_DROP));
        assertEquals(d.whitelists().breakBlocks(), c.get(ConfigKeys.WHITELIST_BLOCK_BREAK));
        assertEquals(d.whitelists().placeBlocks(), c.get(ConfigKeys.WHITELIST_BLOCK_PLACE));
        assertEquals(d.whitelists().clickMaterials(), c.get(ConfigKeys.WHITELIST_INVENTORY_CLICK));
        assertEquals(d.whitelists().interactActions(), c.get(ConfigKeys.WHITELIST_PLAYER_INTERACT));
        assertEquals(d.whitelists().inventoryTypes(), c.get(ConfigKeys.WHITELIST_INVENTORY_OPEN));
        assertEquals(d.holdStyle().name(), c.get(ConfigKeys.RESTRICTIONS_HOLD_STYLE));
        assertEquals("SIT", c.get(ConfigKeys.RESTRICTIONS_HOLD_STYLE), "spec 5.3.1 default");
        assertEquals(d.checkForUpdates(), c.get(ConfigKeys.CHECK_FOR_UPDATES));
        assertEquals(d.metrics(), c.get(ConfigKeys.METRICS));
        assertFalse(d.bot().tokenConfigured());
        // hardening keys (spec A3)
        assertEquals(d.bot().proxy().type().name(), c.get(ConfigKeys.BOT_PROXY_TYPE));
        assertEquals("NONE", c.get(ConfigKeys.BOT_PROXY_TYPE), "A3.8: no proxy by default");
        assertEquals(d.bot().proxy().host(), c.get(ConfigKeys.BOT_PROXY_HOST));
        assertEquals(d.bot().proxy().port(), c.get(ConfigKeys.BOT_PROXY_PORT));
        assertEquals(d.bot().proxy().username(), c.get(ConfigKeys.BOT_PROXY_USERNAME));
        assertEquals(d.bot().proxy().password(), c.get(ConfigKeys.BOT_PROXY_PASSWORD));
        assertEquals(d.verification().onDenyCommands(), c.get(ConfigKeys.VERIFICATION_ON_DENY_COMMANDS));
        assertEquals(d.fallbackChannelId(), c.get(ConfigKeys.DISCORD_FALLBACK_CHANNEL_ID));
        assertEquals(d.bedrockPolicy().name(), c.get(ConfigKeys.BEDROCK_POLICY));
        assertEquals("STAFF_ONLY", c.get(ConfigKeys.BEDROCK_POLICY), "A3.5 default");
        assertEquals(d.proxyAcknowledged(), c.get(ConfigKeys.PROXY_ACKNOWLEDGED));
        assertFalse(d.proxyAcknowledged(), "A3.2 default");
    }

    // ------------------------------------------------------------------ plugin.yml

    @Test
    @SuppressWarnings("unchecked")
    void pluginYmlMatchesSpec() throws Exception {
        Map<String, Object> p = load("plugin.yml");
        assertEquals("Discord2FA", p.get("name"));
        assertEquals("io.github.eylexlive.discord2fa.Discord2FA", p.get("main"));
        // A1.2: lowest api-version value; ignored by 1.8-1.12 (verified by ApiMatrixCheck with their own
        // PluginDescriptionFile), avoids legacy-material mode on 1.13+ (CraftBukkit, runtime test pending).
        assertEquals("1.13", p.get("api-version"));
        assertFalse(p.containsKey("folia-supported"), "Folia is out of scope (A1.2)");
        // A3.5 (hardening): floodgate loads first when present, so the Bedrock hook can see its API
        // A5.2.2: ViaVersion loads first when present, so the client version can be asked for click-to-copy
        assertEquals(Java8.listOf("AuthMe", "DiscordSRV", "floodgate", "ViaVersion"), p.get("softdepend"));
        Map<String, Object> commands = (Map<String, Object>) p.get("commands");
        assertEquals(Java8.listOf("dcauth"), ((Map<String, Object>) commands.get("auth")).get("aliases"));
        // A4 item 4: the v3 aliases dc2fa and dca, plus the v4 alias d2fa
        assertEquals(Java8.listOf("dc2fa", "dca", "d2fa"),
                ((Map<String, Object>) commands.get("discord2fa")).get("aliases"));
        Map<String, Object> perms = (Map<String, Object>) p.get("permissions");
        assertEquals("op", ((Map<String, Object>) perms.get("discord2fa.admin")).get("default"));
        assertEquals(false, ((Map<String, Object>) perms.get("discord2fa.required")).get("default"));
        assertEquals(false, ((Map<String, Object>) perms.get("discord2fa.bypass")).get("default"));
        // A3.4 (hardening): staff groups get it explicitly
        assertEquals(false, ((Map<String, Object>) perms.get("discord2fa.alwaysask")).get("default"));
    }
}
