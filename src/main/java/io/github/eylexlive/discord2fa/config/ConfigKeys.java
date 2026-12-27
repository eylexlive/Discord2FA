package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Paths of every setting in {@code config.yml} (spec amendment A4: the Discord2FA 3 layout, with the new v4 settings
 * appended after it). {@link Settings#load} and {@link ConfigMigrator} use these constants; {@code ResourceFilesTest}
 * checks that the bundled {@code config.yml} contains each of them. Message texts live in the same file; their paths
 * are in {@link MessageKeys}.
 */
public final class ConfigKeys {

    private ConfigKeys() {
    }

    // ------------------------------------------------------------------ Discord2FA 3 keys (A4 item 1)

    /** {@code mysql.enabled: true} selects MySQL storage (v3). */
    public static final String MYSQL_ENABLED = "mysql.enabled";
    public static final String MYSQL_HOST = "mysql.host";
    public static final String MYSQL_PORT = "mysql.port";
    public static final String MYSQL_DATABASE = "mysql.database";
    public static final String MYSQL_USERNAME = "mysql.username";
    public static final String MYSQL_PASSWORD = "mysql.password";
    public static final String MYSQL_USE_SSL = "mysql.use-ssl";

    public static final String BOT_TOKEN = "bot-token";
    public static final String BOT_ACTIVITY_ENABLED = "bot-activity.enabled";
    public static final String BOT_ACTIVITY_TYPE = "bot-activity.type";
    public static final String BOT_ACTIVITY_TEXT = "bot-activity.value";

    /** Seconds a player has to verify (v3 {@code auth-countdown}). */
    public static final String VERIFICATION_TIMEOUT_SECONDS = "auth-countdown";
    /** Wrong codes allowed (v3 {@code number-of-rights}). */
    public static final String VERIFICATION_MAX_ATTEMPTS = "number-of-rights";
    /** Console command(s) run when the rights are used up (v3; a text or a list). */
    public static final String VERIFICATION_ON_FAIL_COMMANDS = "rights-reached-console-command";
    public static final String CHECK_FOR_UPDATES = "check-for-updates";
    /** v3: a new code on every login (true) or the same code until the player passes (false). */
    public static final String GENERATE_NEW_CODE_ALWAYS = "generate-new-code-always";
    /** Trusted IP on/off (v3 {@code auto-verification}). */
    public static final String TRUSTED_IP_ENABLED = "auto-verification";
    /** Code length; A4.1 correction of the v3 spelling {@link #CODE_LENGTH_V3}. */
    public static final String CODE_LENGTH = "code-length";
    /** The v3 spelling of {@link #CODE_LENGTH}, still read (the new key wins when both are present). */
    public static final String CODE_LENGTH_V3 = "code-lenght";
    /** NUMERIC, ALPHANUMERIC or ALPHABETIC (v3). */
    public static final String CODE_TYPE = "code-type";
    public static final String HOOKS_AUTHME = "authme-support";
    /** Kept in the file (v3 layout) but ignored; read only to say once that it is ignored when true (A4 item 1). */
    public static final String LOGINSECURITY_SUPPORT = "loginsecurity-support";
    /** Self-service linking on/off (v3 {@code authentication-for-players.enabled}). */
    public static final String LINKING_SELF_SERVICE = "authentication-for-players.enabled";
    /** Admin notifications on/off (v3). */
    public static final String LOGS_ENABLED = "logs.enabled";
    public static final String NOTIFICATIONS_ADMIN_IDS = "logs.admin-ids";

    public static final String CANCEL_COMMAND_USE = "canceled-events.command-use.cancel";
    /** Commands a player waiting for verification may use (v3). */
    public static final String RESTRICTIONS_ALLOWED_COMMANDS = "canceled-events.command-use.whitelisted-commands";
    public static final String CANCEL_ITEM_DROP = "canceled-events.item-drop.cancel";
    public static final String WHITELIST_ITEM_DROP = "canceled-events.item-drop.whitelisted-materials";
    public static final String CANCEL_BLOCK_BREAK = "canceled-events.block-break.cancel";
    public static final String WHITELIST_BLOCK_BREAK = "canceled-events.block-break.whitelisted-blocks";
    public static final String CANCEL_BLOCK_PLACE = "canceled-events.block-place.cancel";
    public static final String WHITELIST_BLOCK_PLACE = "canceled-events.block-place.whitelisted-blocks";
    public static final String CANCEL_CHAT_USE = "canceled-events.chat-use.cancel";
    public static final String WHITELIST_CHAT_USE = "canceled-events.chat-use.whitelisted-words";
    public static final String CANCEL_INVENTORY_CLICK = "canceled-events.inventory-click.cancel";
    public static final String WHITELIST_INVENTORY_CLICK = "canceled-events.inventory-click.whitelisted-materials";
    public static final String CANCEL_PLAYER_INTERACT = "canceled-events.player-interact.cancel";
    public static final String WHITELIST_PLAYER_INTERACT = "canceled-events.player-interact.whitelisted-actions";
    public static final String CANCEL_INVENTORY_OPEN = "canceled-events.inventory-open.cancel";
    public static final String WHITELIST_INVENTORY_OPEN = "canceled-events.inventory-open.whitelisted-inventory-types";

    // ------------------------------------------------------------------ new in v4 (appended, A4 item 3)

    public static final String SERVER_NAME = "server-name";
    public static final String VERIFICATION_MODE = "verification-mode";
    public static final String VERIFICATION_ATTEMPT_WINDOW_MINUTES = "attempt-window-minutes";
    /** Console commands run when the linked user presses Deny (spec A3.7). */
    public static final String VERIFICATION_ON_DENY_COMMANDS = "denied-console-commands";
    public static final String TRUSTED_IP_HOURS = "auto-verification-hours";
    public static final String ON_BOT_UNAVAILABLE = "on-bot-unavailable";
    public static final String ON_STORAGE_FAILURE = "on-storage-failure";
    public static final String LINKING_CODE_EXPIRY_MINUTES = "link-code-expiry-minutes";
    public static final String DISCORDSRV_USE_LINKS = "discordsrv-links";
    /** Text channel for the approval request when the DM cannot be delivered (spec A3.3). */
    public static final String DISCORD_FALLBACK_CHANNEL_ID = "fallback-channel-id";
    /** Explicit DM recipients, independent of the example in the v3 admin list. */
    public static final String NOTIFICATIONS_DM_RECIPIENTS = "logs-dm-recipients";
    public static final String NOTIFICATIONS_CHANNEL_ID = "logs-channel-id";
    public static final String NOTIFICATIONS_EVENTS_VERIFIED = "log-events.verified";
    public static final String NOTIFICATIONS_EVENTS_WRONG_CODE = "log-events.wrong-code";
    public static final String NOTIFICATIONS_EVENTS_ATTEMPTS_EXHAUSTED = "log-events.attempts-exhausted";
    public static final String NOTIFICATIONS_EVENTS_DENIED = "log-events.denied";
    /** EXEMPT, REQUIRE or STAFF_ONLY (spec A3.5). */
    public static final String BEDROCK_POLICY = "bedrock-policy";
    /** Silences the proxy warning block after the owner has read it (spec A3.2). */
    public static final String PROXY_ACKNOWLEDGED = "proxy-acknowledged";
    public static final String BOT_DM_PACING_INTERVAL_MILLIS = "bot-dm-pacing.interval-millis";
    public static final String BOT_DM_PACING_MAX_IN_FLIGHT = "bot-dm-pacing.max-in-flight";
    /** Outbound proxy of the bot: NONE, HTTP or SOCKS5 (spec A3.8). */
    public static final String BOT_PROXY_TYPE = "bot-proxy.type";
    public static final String BOT_PROXY_HOST = "bot-proxy.host";
    public static final String BOT_PROXY_PORT = "bot-proxy.port";
    public static final String BOT_PROXY_USERNAME = "bot-proxy.username";
    public static final String BOT_PROXY_PASSWORD = "bot-proxy.password";
    public static final String STORAGE_LOAD_TIMEOUT_SECONDS = "storage-load-timeout-seconds";
    public static final String MYSQL_POOL_SIZE = "mysql-pool-size";
    public static final String RESTRICTIONS_HOLD_STYLE = "hold-style";
    public static final String METRICS = "metrics";
    /** A5.2.1: hours an administrator's link code ({@code addToVerifyList <player>} without an id) stays valid. */
    public static final String LINKING_ADMIN_CODE_EXPIRY_HOURS = "admin-link-code-expiry-hours";
    /** A6.1: one blank line between two blocks of chat sent to a player. */
    public static final String CHAT_SPACING = "chat-spacing";
    /** A6.3: COMPACT (default) or V3 (the full text at every reminder, as Discord2FA 3). */
    public static final String REMINDER_STYLE = "reminder-style";
    /** A6.7: seconds between two chat reminders while a player waits (5 - 120, default 20). */
    public static final String REMINDER_INTERVAL_SECONDS = "reminder-interval-seconds";
    /** A6.4: a title when the Discord check starts and when it is passed. */
    public static final String TITLES = "titles";
    /** A6.4: a sound on a passed check and on a wrong code. */
    public static final String SOUNDS = "sounds";

    /** The example ID in the v3 logs.admin-ids list must never opt anyone in. */
    public static final String V3_DEFAULT_ADMIN_ID = "324289979188510730";

    /**
     * Old spellings that are still read (A4.1): new key → old key. A key counts as present for the "add missing
     * keys" step when its old spelling is present, so an owner's {@code code-lenght: 8} is never shadowed by an
     * appended {@code code-length: 6}.
     */
    public static final Map<String, String> ALIASES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(CODE_LENGTH, CODE_LENGTH_V3);
        ALIASES = Collections.unmodifiableMap(m);
    }

    /** Every setting key of the bundled file (not the messages), in file order (for tests). */
    public static final List<String> ALL = Java8.listOf(
            MYSQL_ENABLED, MYSQL_HOST, MYSQL_PORT, MYSQL_DATABASE, MYSQL_USERNAME, MYSQL_PASSWORD, MYSQL_USE_SSL,
            BOT_TOKEN, BOT_ACTIVITY_ENABLED, BOT_ACTIVITY_TYPE, BOT_ACTIVITY_TEXT,
            VERIFICATION_TIMEOUT_SECONDS, VERIFICATION_MAX_ATTEMPTS, VERIFICATION_ON_FAIL_COMMANDS, CHECK_FOR_UPDATES,
            GENERATE_NEW_CODE_ALWAYS, TRUSTED_IP_ENABLED, CODE_LENGTH, CODE_TYPE, HOOKS_AUTHME, LOGINSECURITY_SUPPORT,
            LINKING_SELF_SERVICE, LOGS_ENABLED, NOTIFICATIONS_ADMIN_IDS,
            CANCEL_COMMAND_USE, RESTRICTIONS_ALLOWED_COMMANDS, CANCEL_ITEM_DROP, WHITELIST_ITEM_DROP,
            CANCEL_BLOCK_BREAK, WHITELIST_BLOCK_BREAK, CANCEL_BLOCK_PLACE, WHITELIST_BLOCK_PLACE,
            CANCEL_CHAT_USE, WHITELIST_CHAT_USE, CANCEL_INVENTORY_CLICK, WHITELIST_INVENTORY_CLICK,
            CANCEL_PLAYER_INTERACT, WHITELIST_PLAYER_INTERACT, CANCEL_INVENTORY_OPEN, WHITELIST_INVENTORY_OPEN,
            SERVER_NAME, VERIFICATION_MODE, VERIFICATION_ATTEMPT_WINDOW_MINUTES, VERIFICATION_ON_DENY_COMMANDS,
            TRUSTED_IP_HOURS, ON_BOT_UNAVAILABLE, ON_STORAGE_FAILURE, LINKING_CODE_EXPIRY_MINUTES,
            DISCORDSRV_USE_LINKS, DISCORD_FALLBACK_CHANNEL_ID, NOTIFICATIONS_DM_RECIPIENTS, NOTIFICATIONS_CHANNEL_ID,
            NOTIFICATIONS_EVENTS_VERIFIED, NOTIFICATIONS_EVENTS_WRONG_CODE, NOTIFICATIONS_EVENTS_ATTEMPTS_EXHAUSTED,
            NOTIFICATIONS_EVENTS_DENIED, BEDROCK_POLICY, PROXY_ACKNOWLEDGED,
            BOT_DM_PACING_INTERVAL_MILLIS, BOT_DM_PACING_MAX_IN_FLIGHT,
            BOT_PROXY_TYPE, BOT_PROXY_HOST, BOT_PROXY_PORT, BOT_PROXY_USERNAME, BOT_PROXY_PASSWORD,
            STORAGE_LOAD_TIMEOUT_SECONDS, MYSQL_POOL_SIZE, RESTRICTIONS_HOLD_STYLE, METRICS,
            LINKING_ADMIN_CODE_EXPIRY_HOURS, CHAT_SPACING, REMINDER_STYLE, REMINDER_INTERVAL_SECONDS, TITLES, SOUNDS);
}
