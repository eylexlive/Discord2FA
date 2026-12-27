package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.DiscordIds;
import org.bukkit.configuration.ConfigurationSection;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The parsing half of {@link Settings#load} (package D; key layout of spec amendment A4). Every value is type-checked by hand: Bukkit's
 * {@code getBoolean}/{@code getInt} return {@code false}/{@code 0} for a value of the wrong type, which would turn a
 * typo into a silently disabled feature. Every invalid value is replaced by its documented default with one warning
 * that names the key, what was wrong and what is used instead. Secrets ({@code bot-token},
 * {@code mysql.password}, {@code bot-proxy.password}) are never echoed.
 *
 * <p>Fallbacks for an invalid (present but unreadable) value are the safer choice where one exists:
 * {@code on-bot-unavailable} / {@code on-storage-failure} → {@code DENY}; {@code auto-verification} → {@code false}
 * (an absent key still means the documented {@code true}); {@code hold-style} → {@code SIT} (F contract);
 * {@code mysql.enabled} that is not a boolean is reported as SEVERE (see {@link #storageType}).
 */
final class SettingsLoader {

    /** JDA 6 activity types (F.md decision 16). */
    static final List<String> ACTIVITY_TYPES = Collections.unmodifiableList(Arrays.asList(
            "PLAYING", "STREAMING", "LISTENING", "WATCHING", "CUSTOM_STATUS", "COMPETING"));

    private static final String HIDDEN = "<hidden>";

    private final ConfigurationSection c;
    private final Logger log;
    private final Settings d = Settings.defaults();
    private final List<String> missing = new ArrayList<>();

    private SettingsLoader(ConfigurationSection c, Logger log) {
        this.c = c;
        this.log = log;
    }

    static Settings load(ConfigurationSection config, Logger logger) {
        Objects.requireNonNull(logger, "logger");
        if (config == null) {
            logger.warning("config.yml could not be read; every setting uses its default.");
            return Settings.defaults();
        }
        try {
            return new SettingsLoader(config, logger).build();
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "config.yml could not be interpreted (" + e.getClass().getSimpleName()
                    + "); every setting uses its default.", e);
            return Settings.defaults();
        }
    }

    private Settings build() {
        String serverName = nonBlank(ConfigKeys.SERVER_NAME, d.serverName());

        Settings.Bot db = d.bot();
        String token = string(ConfigKeys.BOT_TOKEN, db.token(), true);
        Settings.Bot bot = new Settings.Bot(token,
                bool(ConfigKeys.BOT_ACTIVITY_ENABLED, db.activityEnabled()),
                activityType(),
                string(ConfigKeys.BOT_ACTIVITY_TEXT, db.activityText(), false),
                integer(ConfigKeys.BOT_DM_PACING_INTERVAL_MILLIS, db.dmIntervalMillis(), 100, 5000),
                integer(ConfigKeys.BOT_DM_PACING_MAX_IN_FLIGHT, db.dmMaxInFlight(), 1, 10),
                botProxy());

        Settings.Verification dv = d.verification();
        Settings.Verification verification = new Settings.Verification(
                enumValue(ConfigKeys.VERIFICATION_MODE, Settings.Mode.class, dv.mode()),
                integer(ConfigKeys.VERIFICATION_TIMEOUT_SECONDS, dv.timeoutSeconds(), 10, 600),
                integer(ConfigKeys.VERIFICATION_MAX_ATTEMPTS, dv.maxAttempts(), 1, 20),
                integer(ConfigKeys.VERIFICATION_ATTEMPT_WINDOW_MINUTES, dv.attemptWindowMinutes(), 1, 1440),
                onFailCommands(),
                consoleCommands(ConfigKeys.VERIFICATION_ON_DENY_COMMANDS, dv.onDenyCommands()));

        int codeLength = codeLength();
        Settings.CodeType codeType = enumValue(ConfigKeys.CODE_TYPE, Settings.CodeType.class, d.codeType());
        boolean newCodeAlways = bool(ConfigKeys.GENERATE_NEW_CODE_ALWAYS, d.generateNewCodeAlways());
        if (!newCodeAlways) {
            // A4 item 5: a security bound on a v3 setting is said once in the console (and in the config comment)
            log.info("config.yml: generate-new-code-always is false: a code is used again on the next login for at"
                    + " most attempt-window-minutes (Discord2FA 3 kept it until the player passed).");
        }
        Settings.TrustedIp trustedIp = new Settings.TrustedIp(
                // an unreadable value turns trusted IPs OFF (one extra challenge) rather than on (skipped challenges)
                bool(ConfigKeys.TRUSTED_IP_ENABLED, d.trustedIp().enabled(), false),
                integer(ConfigKeys.TRUSTED_IP_HOURS, d.trustedIp().hours(), 1, 8760));
        Settings.FailurePolicy onBot = enumValue(ConfigKeys.ON_BOT_UNAVAILABLE, Settings.FailurePolicy.class,
                Settings.FailurePolicy.DENY);
        Settings.FailurePolicy onStorage = enumValue(ConfigKeys.ON_STORAGE_FAILURE, Settings.FailurePolicy.class,
                Settings.FailurePolicy.DENY);
        Settings.Linking linking = new Settings.Linking(
                bool(ConfigKeys.LINKING_SELF_SERVICE, d.linking().selfService()),
                integer(ConfigKeys.LINKING_CODE_EXPIRY_MINUTES, d.linking().codeExpiryMinutes(), 1, 60),
                integer(ConfigKeys.LINKING_ADMIN_CODE_EXPIRY_HOURS, d.linking().adminCodeExpiryHours(), 1, 168));
        boolean authMe = bool(ConfigKeys.HOOKS_AUTHME, d.authMeHook());
        boolean discordSrv = bool(ConfigKeys.DISCORDSRV_USE_LINKS, d.discordSrvLinks());

        Settings.Notifications dn = d.notifications();
        boolean logs = bool(ConfigKeys.LOGS_ENABLED, true);
        List<String> adminIds = adminIds();
        String channel = channelId();
        Settings.Notifications notifications = new Settings.Notifications(
                logs ? adminIds : java.util.Collections.<String>emptyList(),
                logs ? channel : "",
                bool(ConfigKeys.NOTIFICATIONS_EVENTS_VERIFIED, dn.verified()),
                bool(ConfigKeys.NOTIFICATIONS_EVENTS_WRONG_CODE, dn.wrongCode()),
                bool(ConfigKeys.NOTIFICATIONS_EVENTS_ATTEMPTS_EXHAUSTED, dn.attemptsExhausted()),
                bool(ConfigKeys.NOTIFICATIONS_EVENTS_DENIED, dn.denied()));

        Settings.StorageSettings ds = d.storage();
        Settings.MySql dm = ds.mysql();
        Settings.MySql mysql = new Settings.MySql(
                nonBlank(ConfigKeys.MYSQL_HOST, dm.host()),
                integer(ConfigKeys.MYSQL_PORT, dm.port(), 1, 65535),
                string(ConfigKeys.MYSQL_DATABASE, dm.database(), false),
                string(ConfigKeys.MYSQL_USERNAME, dm.username(), false),
                // A4 fix pass M3: an absent or empty "password:" means an empty password, never the 1234 example
                string(ConfigKeys.MYSQL_PASSWORD, "", true),
                bool(ConfigKeys.MYSQL_USE_SSL, dm.useSsl()),
                integer(ConfigKeys.MYSQL_POOL_SIZE, dm.poolSize(), 1, 20));
        Settings.StorageSettings storage = new Settings.StorageSettings(storageType(),
                integer(ConfigKeys.STORAGE_LOAD_TIMEOUT_SECONDS, ds.loadTimeoutSeconds(), 1, 30), mysql);

        List<String> allowed = allowedCommands();
        Settings.Whitelists dw = d.whitelists();
        Settings.Whitelists whitelists = new Settings.Whitelists(
                stringList(ConfigKeys.WHITELIST_CHAT_USE, dw.chatWords()),
                stringList(ConfigKeys.WHITELIST_ITEM_DROP, dw.dropMaterials()),
                stringList(ConfigKeys.WHITELIST_BLOCK_BREAK, dw.breakBlocks()),
                stringList(ConfigKeys.WHITELIST_BLOCK_PLACE, dw.placeBlocks()),
                stringList(ConfigKeys.WHITELIST_INVENTORY_CLICK, dw.clickMaterials()),
                stringList(ConfigKeys.WHITELIST_PLAYER_INTERACT, dw.interactActions()),
                stringList(ConfigKeys.WHITELIST_INVENTORY_OPEN, dw.inventoryTypes()));
        cancelSwitches();
        loginSecurity();
        Settings.HoldStyle holdStyle = enumValue(ConfigKeys.RESTRICTIONS_HOLD_STYLE, Settings.HoldStyle.class,
                Settings.HoldStyle.SIT);
        boolean updates = bool(ConfigKeys.CHECK_FOR_UPDATES, d.checkForUpdates());
        boolean metrics = bool(ConfigKeys.METRICS, d.metrics());
        String fallbackChannel = snowflakeOrEmpty(ConfigKeys.DISCORD_FALLBACK_CHANNEL_ID, d.fallbackChannelId(),
                "a Discord channel id");
        // FIX ux-config-docs-unsafe-fallbacks: a missing key keeps the default STAFF_ONLY, but an UNREADABLE value
        // falls back to REQUIRE (more checks, never fewer); "REQUIRED" is accepted as REQUIRE
        Settings.BedrockPolicy bedrock = Settings.BedrockPolicy.STAFF_ONLY;
        Object bedrockRaw = raw(ConfigKeys.BEDROCK_POLICY);
        if (bedrockRaw != null && "REQUIRED".equals(String.valueOf(bedrockRaw).trim().toUpperCase(Locale.ROOT))) {
            bedrock = Settings.BedrockPolicy.REQUIRE;
        } else if (bedrockRaw != null) {
            bedrock = enumValue(ConfigKeys.BEDROCK_POLICY, Settings.BedrockPolicy.class, Settings.BedrockPolicy.REQUIRE);
        }
        // an unreadable value keeps the warning (false): the warning is the safe side
        boolean acknowledged = bool(ConfigKeys.PROXY_ACKNOWLEDGED, d.proxyAcknowledged(), false);

        // A6: presentation (new keys; a v3 file gets them appended by ConfigMigrator)
        Settings.Presentation dp = d.presentation();
        Settings.Presentation presentation = new Settings.Presentation(
                bool(ConfigKeys.CHAT_SPACING, dp.chatSpacing()),
                enumValue(ConfigKeys.REMINDER_STYLE, Settings.ReminderStyle.class, dp.reminderStyle()),
                integer(ConfigKeys.REMINDER_INTERVAL_SECONDS, dp.reminderIntervalSeconds(), 5, 120),
                bool(ConfigKeys.TITLES, dp.titles()),
                bool(ConfigKeys.SOUNDS, dp.sounds()));

        if (!missing.isEmpty()) {
            log.warning("config.yml has no value for " + missing.size() + " key(s); their defaults are used: "
                    + String.join(", ", missing));
        }
        return new Settings(Settings.LANGUAGE, serverName, bot, verification, codeLength, trustedIp, onBot, onStorage,
                linking, authMe, discordSrv, notifications, storage, allowed, holdStyle, updates, metrics,
                fallbackChannel, bedrock, acknowledged, codeType, newCodeAlways, whitelists)
                .withPresentation(presentation);
    }

    // ------------------------------------------------------------------ typed readers

    /** @return the raw value, or null (and the key is recorded as missing) when absent */
    private Object raw(String path) {
        if (!c.contains(path) || c.get(path) == null) {
            missing.add(path);
            return null;
        }
        return c.get(path);
    }

    private void invalid(String path, Object value, boolean secret, String why, Object fallback) {
        String shown = secret ? HIDDEN : shorten(value);
        log.warning("config.yml: " + path + " = " + shown + " is not valid (" + why + "); using " + fallback
                + " instead.");
    }

    private static String shorten(Object value) {
        if (value instanceof ConfigurationSection) {
            return "<section>";
        }
        String s = String.valueOf(value).replace('\n', ' ').replace('\r', ' ');
        return "'" + (s.length() > 60 ? s.substring(0, 57) + "..." : s) + "'";
    }

    private String string(String path, String def, boolean secret) {
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (v instanceof String) {
            return (String) v;
        }
        if (v instanceof Number || v instanceof Boolean) {
            return String.valueOf(v); // e.g. password: 1234
        }
        invalid(path, v, secret, "expected text", secret ? "the default" : "'" + def + "'");
        return def;
    }

    private String nonBlank(String path, String def) {
        String s = string(path, def, false).trim();
        if (s.isEmpty()) {
            invalid(path, s, false, "empty", "'" + def + "'");
            return def;
        }
        return s;
    }

    private boolean bool(String path, boolean def) {
        return bool(path, def, def);
    }

    /**
     * @param def       value when the key is absent (the documented default)
     * @param onInvalid value when the key is present but not a boolean (the safer choice)
     */
    private boolean bool(String path, boolean def, boolean onInvalid) {
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        if (v instanceof Boolean) {
            return (Boolean) v;
        }
        if (v instanceof String) {
            String s = ((String) v).trim().toLowerCase(Locale.ROOT);
            if (s.equals("true") || s.equals("yes") || s.equals("on")) {
                return true;
            }
            if (s.equals("false") || s.equals("no") || s.equals("off")) {
                return false;
            }
        }
        invalid(path, v, false, "expected true or false", onInvalid);
        return onInvalid;
    }

    private int integer(String path, int def, int min, int max) {
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        Long n = null;
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
            n = ((Number) v).longValue();
        } else if (v instanceof java.math.BigInteger) {
            n = ((java.math.BigInteger) v).signum() > 0 ? Long.MAX_VALUE : Long.MIN_VALUE;
        } else if (v instanceof Double || v instanceof Float) {
            double x = ((Number) v).doubleValue();
            if (!Double.isNaN(x) && !Double.isInfinite(x) && x == Math.rint(x)) {
                n = (long) x;
            }
        } else if (v instanceof String) {
            try {
                BigDecimal b = new BigDecimal(((String) v).trim());
                if (b.stripTrailingZeros().scale() <= 0) {
                    n = b.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0 ? Long.MAX_VALUE
                            : b.compareTo(BigDecimal.valueOf(Long.MIN_VALUE)) < 0 ? Long.MIN_VALUE : b.longValue();
                }
            } catch (NumberFormatException ignored) {
                // reported below
            }
        }
        if (n == null) {
            invalid(path, v, false, "expected a whole number from " + min + " to " + max, def);
            return def;
        }
        if (n < min || n > max) {
            int clamped = n < min ? min : max;
            log.warning("config.yml: " + path + " = " + n + " is outside " + min + ".." + max + "; using "
                    + clamped + " instead.");
            return clamped;
        }
        return (int) (long) n;
    }

    private <E extends Enum<E>> E enumValue(String path, Class<E> type, E fallback) {
        Object v = raw(path);
        if (v == null) {
            return fallback;
        }
        if (v instanceof String || v instanceof Boolean || v instanceof Number) {
            String s = String.valueOf(v).trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            for (E e : type.getEnumConstants()) {
                if (e.name().equals(s)) {
                    return e;
                }
            }
        }
        invalid(path, v, false, "expected one of " + Arrays.toString(type.getEnumConstants()), fallback);
        return fallback;
    }

    private List<String> stringList(String path, List<String> def) {
        Object v = raw(path);
        if (v == null) {
            return def;
        }
        List<String> out = new ArrayList<>();
        if (v instanceof List<?>) {
            for (Object o : (List<?>) v) {
                if (o == null || o instanceof java.util.Map || o instanceof List) {
                    invalid(path, o, false, "list entries must be single values", "nothing for that entry");
                    continue;
                }
                out.add(String.valueOf(o));
            }
            return out;
        }
        if (v instanceof String || v instanceof Number || v instanceof Boolean) {
            String s = String.valueOf(v);
            if (!s.trim().isEmpty()) {
                out.add(s);
            }
            return out;
        }
        invalid(path, v, false, "expected a list", def);
        return def;
    }

    // ------------------------------------------------------------------ individual keys

    /**
     * {@code code-length}, or the v3 spelling {@code code-lenght} when the new key is absent (A4.1: the new key wins
     * when both are present; the old key is never removed from the file).
     */
    private int codeLength() {
        if (!c.contains(ConfigKeys.CODE_LENGTH) && c.contains(ConfigKeys.CODE_LENGTH_V3)
                && c.get(ConfigKeys.CODE_LENGTH_V3) != null) {
            return integer(ConfigKeys.CODE_LENGTH_V3, d.codeLength(), 4, 10);
        }
        return integer(ConfigKeys.CODE_LENGTH, d.codeLength(), 4, 10);
    }

    /**
     * The v3 {@code canceled-events.*.cancel} switches: {@code false} is not honoured (A4 item 5, security rule 7:
     * a held player must not be able to act). One warning per switch that is off.
     */
    private void cancelSwitches() {
        List<String> off = new ArrayList<>();
        for (String path : Arrays.asList(ConfigKeys.CANCEL_COMMAND_USE, ConfigKeys.CANCEL_ITEM_DROP,
                ConfigKeys.CANCEL_BLOCK_BREAK, ConfigKeys.CANCEL_BLOCK_PLACE, ConfigKeys.CANCEL_CHAT_USE,
                ConfigKeys.CANCEL_INVENTORY_CLICK, ConfigKeys.CANCEL_PLAYER_INTERACT, ConfigKeys.CANCEL_INVENTORY_OPEN)) {
            if (!bool(path, true)) {
                off.add(path);
            }
        }
        if (!off.isEmpty()) {
            log.warning("config.yml: " + String.join(", ", off) + " = false is not honoured: a player waiting for"
                    + " verification is always restricted (security). The whitelisted-* lists still apply.");
        }
    }

    /** {@code loginsecurity-support} (v3): the hook was removed; say so once when it is on (A4 item 1). */
    private void loginSecurity() {
        Object v = c.get(ConfigKeys.LOGINSECURITY_SUPPORT);
        if (Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v).trim())) {
            log.warning("config.yml: loginsecurity-support is ignored (Discord2FA 4 has no LoginSecurity hook): the"
                    + " Discord check starts when the player joins, before the LoginSecurity password. Use AuthMe"
                    + " (authme-support) if the check must follow a password.");
        }
    }

    private String activityType() {
        String def = d.bot().activityType();
        Object v = raw(ConfigKeys.BOT_ACTIVITY_TYPE);
        if (v == null) {
            return def;
        }
        String s = String.valueOf(v).trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (s.equals("DEFAULT")) {
            return "PLAYING"; // the Discord2FA 3 (JDA 4) name of PLAYING; the bundled file keeps it (A4 item 1)
        }
        if (!ACTIVITY_TYPES.contains(s) || v instanceof ConfigurationSection || v instanceof List) {
            invalid(ConfigKeys.BOT_ACTIVITY_TYPE, v, false, "expected one of " + ACTIVITY_TYPES, def);
            return def;
        }
        return s;
    }

    private List<String> onFailCommands() {
        List<String> out = consoleCommands(ConfigKeys.VERIFICATION_ON_FAIL_COMMANDS, d.verification().onFailCommands());
        for (String command : out) {
            if (command.contains("%player%")) {
                // A4 fix pass H2: the v3 default 'tempban %player% ...' survives an upgrade; say once what it means
                log.warning("config.yml: rights-reached-console-command uses %player%. Anyone who knows a player's"
                        + " name can use up the rights under that name (without online mode or AuthMe), so this"
                        + " punishes the account OWNER. Prefer %ip% (the IP that typed the wrong codes), e.g."
                        + " 'tempbanip %ip% 20m 2FA Failed'.");
                break;
            }
        }
        return out;
    }

    /** A list of console commands: trimmed, leading '/' removed, blanks dropped (a single string becomes one entry). */
    private List<String> consoleCommands(String path, List<String> def) {
        List<String> out = new ArrayList<>();
        for (String s : stringList(path, def)) {
            String t = s.trim();
            while (t.startsWith("/")) {
                t = t.substring(1).trim(); // console commands are dispatched without the slash
            }
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private List<String> adminIds() {
        Set<String> out = new LinkedHashSet<>();
        addAdminIds(out, ConfigKeys.NOTIFICATIONS_ADMIN_IDS);
        addAdminIds(out, ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS);
        return new ArrayList<>(out);
    }

    private void addAdminIds(Set<String> out, String path) {
        for (String s : stringList(path, Collections.emptyList())) {
            String id = DiscordIds.normalize(s);
            if (ConfigKeys.NOTIFICATIONS_ADMIN_IDS.equals(path) && ConfigKeys.V3_DEFAULT_ADMIN_ID.equals(id)) {
                // Never infer consent from the account shipped in every v3 config.
                log.info("config.yml: ignoring the Discord2FA 3 example ID " + id + " in " + path
                        + ". If this is your account, enter your ID under " + ConfigKeys.NOTIFICATIONS_DM_RECIPIENTS
                        + " to receive reports.");
            } else if (id != null && DiscordIds.isValidSnowflake(id)) {
                out.add(id);
            } else {
                invalid(path, s, false,
                        "a Discord user id has " + DiscordIds.MIN_LENGTH + " to " + DiscordIds.MAX_LENGTH
                                + " digits; write it in quotes", "nothing for that entry");
            }
        }
    }

    /**
     * {@code bot-proxy.*} (spec A3.8). An unreadable type → NONE with a warning (a half-configured proxy must not
     * be guessed); HTTP/SOCKS5 without a host → NONE with a warning; the password is never echoed.
     */
    private Settings.BotProxy botProxy() {
        Settings.BotProxy def = d.bot().proxy();
        Settings.ProxyType type = enumValue(ConfigKeys.BOT_PROXY_TYPE, Settings.ProxyType.class, Settings.ProxyType.NONE);
        String host = string(ConfigKeys.BOT_PROXY_HOST, def.host(), false).trim();
        int port = integer(ConfigKeys.BOT_PROXY_PORT, def.port(), 1, 65535);
        String user = string(ConfigKeys.BOT_PROXY_USERNAME, def.username(), false);
        String password = string(ConfigKeys.BOT_PROXY_PASSWORD, def.password(), true);
        if (type == Settings.ProxyType.NONE) {
            return new Settings.BotProxy(Settings.ProxyType.NONE, host, port, user, password);
        }
        if (host.isEmpty() || indexOfWhitespace(host) >= 0) {
            invalid(ConfigKeys.BOT_PROXY_HOST, host, false, "bot-proxy.type is " + type
                    + " but no valid proxy host is set", "no proxy (direct connection)");
            return new Settings.BotProxy(Settings.ProxyType.NONE, host, port, user, password);
        }
        if (user.isEmpty() && !password.isEmpty()) {
            log.warning("config.yml: bot-proxy.password is set but bot-proxy.username is empty; the proxy is used"
                    + " without authentication.");
        }
        return new Settings.BotProxy(type, host, port, user, password);
    }

    /** A Discord snowflake (a {@code <#id>} mention is unwrapped) or empty; an invalid value → empty with a warning. */
    private String snowflakeOrEmpty(String path, String def, String what) {
        String s = string(path, def, false).trim();
        if (s.startsWith("<#") && s.endsWith(">")) {
            s = s.substring(2, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return "";
        }
        if (!DiscordIds.isValidSnowflake(s)) {
            invalid(path, s, false, what + " has " + DiscordIds.MIN_LENGTH + " to " + DiscordIds.MAX_LENGTH
                    + " digits; write it in quotes", "none");
            return "";
        }
        return s;
    }

    private String channelId() {
        String def = d.notifications().channelId();
        String s = string(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, def, false).trim();
        if (s.startsWith("<#") && s.endsWith(">")) {
            s = s.substring(2, s.length() - 1).trim();
        }
        if (s.isEmpty()) {
            return "";
        }
        if (!DiscordIds.isValidSnowflake(s)) {
            invalid(ConfigKeys.NOTIFICATIONS_CHANNEL_ID, s, false, "a Discord channel id has "
                    + DiscordIds.MIN_LENGTH + " to " + DiscordIds.MAX_LENGTH + " digits", "no channel");
            return "";
        }
        return s;
    }

    /**
     * {@code mysql.enabled} (v3): true → MYSQL, false or absent → YAML. A wrong fallback here is the one setting that
     * can silently weaken the plugin (if the owner meant MySQL and the plugin opens an empty data.yml, every linked
     * player looks unlinked), so a value that is not a boolean becomes {@link Settings.StorageType#INVALID} with a
     * SEVERE line; Integration then opens no storage and applies {@code on-storage-failure} to every login.
     */
    private Settings.StorageType storageType() {
        Object v = raw(ConfigKeys.MYSQL_ENABLED);
        if (v == null) {
            return d.storage().type();
        }
        if (v instanceof Boolean) {
            return (Boolean) v ? Settings.StorageType.MYSQL : Settings.StorageType.YAML;
        }
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (!(v instanceof ConfigurationSection)) {
            if (s.equals("true") || s.equals("yes") || s.equals("on")) {
                return Settings.StorageType.MYSQL;
            }
            if (s.equals("false") || s.equals("no") || s.equals("off")) {
                return Settings.StorageType.YAML;
            }
        }
        log.severe("config.yml: " + ConfigKeys.MYSQL_ENABLED + " = " + shorten(v)
                + " is not valid (expected true or false); no storage is opened and every login is handled by"
                + " on-storage-failure until this is fixed.");
        return Settings.StorageType.INVALID;
    }

    private List<String> allowedCommands() {
        Set<String> out = new LinkedHashSet<>();
        for (String s : stringList(ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS, d.allowedCommands())) {
            String t = s.trim();
            while (t.startsWith("/")) {
                t = t.substring(1);
            }
            t = t.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            int space = indexOfWhitespace(t);
            if (space >= 0) {
                String first = t.substring(0, space);
                log.warning("config.yml: " + ConfigKeys.RESTRICTIONS_ALLOWED_COMMANDS + " entry '" + t
                        + "' has more than one word; only the command name '" + first + "' is used.");
                t = first;
            }
            out.add(t);
        }
        return new ArrayList<>(out);
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
