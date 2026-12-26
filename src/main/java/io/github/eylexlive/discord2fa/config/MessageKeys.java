package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.event.AuthCompleteEvent;

import java.util.List;

/**
 * Paths of every message text in {@code config.yml} (spec amendment A4: messages live in config.yml; a text that
 * existed in Discord2FA 3 keeps its v3 path under {@code messages:}, {@code logs:} or
 * {@code authentication-for-players:}; texts of new features are under {@code v4-messages:}). Use the constants,
 * never string literals. Several constants may share one v3 text (e.g. {@link #CHALLENGE_START_CODE} and
 * {@link #CHALLENGE_START_BOTH} both show {@code messages.auth-message.format-1}).
 *
 * <h2>Conventions</h2>
 * <ul>
 *   <li>In-game texts use {@code &} colour codes and {@code %nl%} for line breaks (v3); send them with
 *       {@code Messages#send}, which splits lines.</li>
 *   <li>Discord texts ({@code v4-messages.discord.*}, {@code messages.discord-message}, {@code logs.*},
 *       {@code authentication-for-players.*}) are plain Discord markdown; render them with {@code Messages#plain}.</li>
 *   <li>Callers pass the v4 placeholder names; {@code Messages} also fills the v3 names for them
 *       ({@code %attempts%} → {@code %rights%} and {@code %left%}, {@code %discord%} → {@code %id%},
 *       {@code %seconds%} → {@code %countdown%}). Placeholders: {@code %player% %code% %codes% %seconds% %countdown%
 *       %rights% %left% %attempts% %count% %minutes% %discord% %id% %discord_name% %ip% (masked) %server% %page%
 *       %pages% %total% %list% %uuid% %until% %held% %method% %label% %usage%}.</li>
 *   <li>{@code v4-messages.usage.*} keys are plain text with {@code %label%}; MainCommand renders them with
 *       {@code Messages#plain} and passes the result as {@code %usage%} of {@link #GENERAL_USAGE}.</li>
 * </ul>
 */
public final class MessageKeys {

    private MessageKeys() {
    }

    // prefix
    /** Optional text for {@code %prefix%}; not in the bundled file and not in {@link #ALL} (v3 had no prefix). */
    public static final String PREFIX = "messages.prefix";

    // general
    public static final String GENERAL_PLAYER_ONLY = "v4-messages.general.player-only";
    public static final String GENERAL_NO_PERMISSION = "v4-messages.general.no-permission";
    public static final String GENERAL_PLAYER_NOT_FOUND = "v4-messages.general.player-not-found";
    public static final String GENERAL_STORAGE_ERROR = "v4-messages.general.storage-error";
    public static final String GENERAL_UNKNOWN_SUBCOMMAND = "v4-messages.general.unknown-subcommand";
    public static final String GENERAL_USAGE = "v4-messages.general.usage";
    public static final String GENERAL_RELOADED = "messages.discord2fa-command.reload-success";
    public static final String GENERAL_RELOAD_FAILED = "v4-messages.general.reload-failed";
    /** A Discord confirmation (unlink / new backup codes) is already waiting (FIX). */
    public static final String GENERAL_CONFIRMATION_PENDING = "v4-messages.general.confirmation-pending";
    /** The v3 "Bot status" line of {@code /discord2fa} for admins (was hard-coded in v3). */
    public static final String GENERAL_BOT_STATUS_CONNECTED = "v4-messages.general.bot-status-connected";
    public static final String GENERAL_BOT_STATUS_FAILED = "v4-messages.general.bot-status-failed";

    // login
    public static final String LOGIN_STORAGE_UNAVAILABLE = "v4-messages.login.storage-unavailable";
    public static final String LOGIN_TRUSTED_IP = "messages.auto-verify-success-message";
    public static final String LOGIN_SHUTDOWN_KICK = "v4-messages.login.shutdown-kick";

    // challenge
    public static final String CHALLENGE_START_BUTTON = "v4-messages.login.button-message";
    public static final String CHALLENGE_START_CODE = "messages.auth-message.format-1";
    public static final String CHALLENGE_START_BOTH = "messages.auth-message.format-1";
    /** Start of a challenge whose attempt window is used up: Discord approval or a backup code only (FIX). */
    public static final String CHALLENGE_START_LOCKED = "v4-messages.login.locked-message";
    public static final String CHALLENGE_COUNTDOWN = "messages.auth-message.format-2";
    /** Action-bar countdown of a CHALLENGE hold, every second ({@code %seconds%}; no prefix; empty = off). */
    public static final String CHALLENGE_COUNTDOWN_BAR = "v4-messages.login.countdown-bar";
    public static final String CHALLENGE_TIMEOUT_KICK = "messages.kick-message";
    public static final String CHALLENGE_WRONG_CODE = "messages.auth-command.invalid-code-message";
    public static final String CHALLENGE_ATTEMPTS_EXHAUSTED_KICK = "v4-messages.login.attempts-exhausted-kick";
    public static final String CHALLENGE_DENIED_KICK = "v4-messages.login.denied-kick";
    /** Kick after a matched backup code could not be consumed in storage (fail closed, see AuthService). */
    public static final String CHALLENGE_BACKUP_FAILED_KICK = "v4-messages.login.backup-failed-kick";
    public static final String CHALLENGE_APPROVED = "messages.auth-command.auth-success-message";
    public static final String CHALLENGE_CODE_ACCEPTED = "messages.auth-command.auth-success-message";
    public static final String CHALLENGE_BACKUP_ACCEPTED = "messages.auth-command.backup-code-used";
    public static final String CHALLENGE_RELEASED_BY_ADMIN = "v4-messages.login.released-by-admin";
    /** v3 per-event texts of a player waiting for verification (other blocked actions are silent, as in v3). */
    public static final String CHALLENGE_BLOCKED_CHAT = "messages.event-messages.chat-use-message";
    public static final String CHALLENGE_BLOCKED_DROP = "messages.event-messages.item-drop-message";
    public static final String CHALLENGE_BLOCKED_BREAK = "messages.event-messages.block-break-message";
    public static final String CHALLENGE_BLOCKED_PLACE = "messages.event-messages.block-place-message";
    public static final String CHALLENGE_BLOCKED_COMMAND = "messages.event-messages.command-use-message";
    public static final String CHALLENGE_BOT_UNAVAILABLE = "v4-messages.login.bot-unavailable";
    public static final String CHALLENGE_NO_PENDING = "messages.auth-command.already-verified-message";
    public static final String CHALLENGE_AUTH_USAGE = "messages.auth-command.help-message";
    /** {@code /auth} submitted again within a second (AuthCommand rate limit; D.md request R3). */
    public static final String CHALLENGE_TOO_FAST = "v4-messages.login.too-fast";

    // delivery
    public static final String DELIVERY_NO_MUTUAL_GUILD = "v4-messages.delivery.no-mutual-guild";
    public static final String DELIVERY_DMS_CLOSED = "v4-messages.delivery.dms-closed";
    public static final String DELIVERY_UNKNOWN_USER = "v4-messages.delivery.unknown-user";
    public static final String DELIVERY_BOT_UNAVAILABLE = "v4-messages.delivery.bot-unavailable";
    public static final String DELIVERY_ERROR = "messages.msg-send-failed";
    public static final String DELIVERY_BACKUP_HINT = "v4-messages.delivery.backup-hint";

    // link
    public static final String LINK_REQUIRED = "v4-messages.link.required";
    public static final String LINK_REQUIRED_KICK = "v4-messages.link.required-kick";
    /** FIX ux-config-docs-link-required-dead-end: LINK_REQUIRED hold while self-service is off ({@code %seconds%}). */
    public static final String LINK_REQUIRED_ADMIN = "v4-messages.link.required-admin";
    /** FIX ux-config-docs-link-required-dead-end: timeout kick of that hold. */
    public static final String LINK_REQUIRED_KICK_ADMIN = "v4-messages.link.required-kick-admin";
    /** FIX ux-config-docs-link-required-dead-end: the bot is not ready, linking may not work yet. */
    public static final String LINK_BOT_OFFLINE = "v4-messages.link.bot-offline";
    public static final String LINK_CODE = "v4-messages.link.code";
    public static final String LINK_DISABLED = "v4-messages.link.disabled";
    public static final String LINK_ALREADY_LINKED = "messages.discord2fa-command.player-auth-already-enabled";
    public static final String LINK_SUCCESS = "messages.discord2fa-command.player-auth-enabled";
    public static final String LINK_NOT_LINKED = "messages.discord2fa-command.player-auth-already-disabled";
    public static final String LINK_UNLINKED = "messages.discord2fa-command.player-auth-disabled";
    public static final String LINK_UNLINK_CONFIRM_SENT = "messages.discord2fa-command.player-auth-confirm-code-sent";
    public static final String LINK_UNLINK_DENIED = "v4-messages.link.unlink-denied";
    /** Blocked action of a player held as LINK_REQUIRED (the CHALLENGE text says "verify", which does not fit). */
    public static final String LINK_BLOCKED_ACTION = "v4-messages.link.blocked-action";
    /** Blocked command of a player held as LINK_REQUIRED: only {@code /discord2fa link} is allowed. */
    public static final String LINK_BLOCKED_COMMAND = "v4-messages.link.blocked-command";
    /** Countdown reminder of a LINK_REQUIRED hold ({@code %seconds%}). */
    public static final String LINK_COUNTDOWN = "v4-messages.link.countdown";
    /** Action-bar countdown of a LINK_REQUIRED hold, every second ({@code %seconds%}; no prefix; empty = off). */
    public static final String LINK_COUNTDOWN_BAR = "v4-messages.link.countdown-bar";
    /** {@code unlink} by a player whose only link comes from DiscordSRV ({@code LinkSource.EXTERNAL}). */
    public static final String LINK_UNLINK_EXTERNAL = "v4-messages.link.unlink-external";

    // backup
    public static final String BACKUP_HEADER = "v4-messages.backup.header";
    public static final String BACKUP_LINE = "v4-messages.backup.line";
    public static final String BACKUP_FOOTER = "v4-messages.backup.footer";
    public static final String BACKUP_GENERATED_FOR = "messages.discord2fa-command.backup-codes-generated";
    public static final String BACKUP_NEEDS_VERIFICATION = "v4-messages.backup.needs-verification";
    public static final String BACKUP_NOT_LINKED = "v4-messages.backup.not-linked";
    public static final String BACKUP_NO_CODES_NOTICE = "v4-messages.backup.no-codes-notice";
    /** {@code /discord2fa backup <player>} from the console: codes are never written to the log (D.md R4). */
    public static final String BACKUP_CONSOLE_REFUSED = "v4-messages.backup.console-refused";
    /** FIX: new codes without a fresh approval in this connection wait for a Discord confirmation. */
    public static final String BACKUP_CONFIRM_SENT = "v4-messages.backup.confirm-sent";
    /** FIX: the Discord confirmation for new codes was denied or expired. */
    public static final String BACKUP_CONFIRM_DENIED = "v4-messages.backup.confirm-denied";

    // status
    public static final String STATUS_HEADER = "v4-messages.status.header";
    public static final String STATUS_LINKED = "v4-messages.status.linked";
    public static final String STATUS_LINKED_DISCORDSRV = "v4-messages.status.linked-discordsrv";
    public static final String STATUS_NOT_LINKED = "v4-messages.status.not-linked";
    public static final String STATUS_TRUSTED_IP = "v4-messages.status.trusted-ip";
    public static final String STATUS_NO_TRUSTED_IP = "v4-messages.status.no-trusted-ip";
    public static final String STATUS_BACKUP_CODES = "v4-messages.status.backup-codes";

    // admin
    public static final String ADMIN_ADD_INVALID_ID = "messages.discord2fa-command.invalid-discord-id";
    public static final String ADMIN_ADD_CHECKING = "v4-messages.admin.add-checking";
    public static final String ADMIN_ADD_UNKNOWN_USER = "messages.discord2fa-command.player-auth-discord-acc-not-found";
    public static final String ADMIN_ADD_BOT_UNAVAILABLE = "v4-messages.admin.add-bot-unavailable";
    /** {@code UserLookup.Status.ERROR} (Discord 5xx, rate limit, network) during {@code /discord2fa add}. */
    public static final String ADMIN_ADD_ERROR = "v4-messages.admin.add-error";
    public static final String ADMIN_ADD_SUCCESS = "messages.discord2fa-command.added-to-verifyList-message";
    public static final String ADMIN_REMOVE_SUCCESS = "messages.discord2fa-command.removed-from-verifyList-message";
    public static final String ADMIN_REMOVE_NOT_LINKED = "v4-messages.admin.remove-not-linked";
    /** {@code verifyList}: one line, {@code %list%} = the page's {@code name/discordId} entries (v3 format). */
    public static final String ADMIN_LIST = "messages.discord2fa-command.verifyList-message";
    /** Page line after {@link #ADMIN_LIST} when there is more than one page. */
    public static final String ADMIN_LIST_PAGE = "v4-messages.admin.list-page";
    public static final String ADMIN_LIST_EMPTY = "v4-messages.admin.list-empty";
    public static final String ADMIN_INFO = "v4-messages.admin.info";
    public static final String ADMIN_RELEASE_SUCCESS = "v4-messages.admin.release-success";
    public static final String ADMIN_RELEASE_NOT_HELD = "v4-messages.admin.release-not-held";
    public static final String ADMIN_VALUE_YES = "v4-messages.admin.value-yes";
    public static final String ADMIN_VALUE_NO = "v4-messages.admin.value-no";
    public static final String ADMIN_VALUE_NONE = "v4-messages.admin.value-none";

    // usage lines (plain text, {@code %label%} = the alias used; rendered into {@link #GENERAL_USAGE}; D.md R5)
    public static final String USAGE_ADD = "v4-messages.usage.add";
    public static final String USAGE_REMOVE = "v4-messages.usage.remove";
    public static final String USAGE_INFO = "v4-messages.usage.info";
    public static final String USAGE_RELEASE = "v4-messages.usage.release";
    public static final String USAGE_LIST = "v4-messages.usage.list";

    // help
    public static final String HELP_PLAYER = "v4-messages.general.player-help-message";
    public static final String HELP_ADMIN = "messages.discord2fa-command.help-message";

    // discord
    public static final String DISCORD_APPROVAL_REQUEST = "v4-messages.discord.approval-request";
    public static final String DISCORD_APPROVAL_REQUEST_WITH_CODE = "messages.discord-message";
    public static final String DISCORD_CODE_MESSAGE = "messages.discord-message";
    /** Second line of every login DM (spec A3.7: server, masked IP, new/known IP, time). */
    public static final String DISCORD_LOGIN_DETAILS = "v4-messages.discord.login-details";
    public static final String DISCORD_BUTTON_APPROVE = "v4-messages.discord.button-approve";
    public static final String DISCORD_BUTTON_DENY = "v4-messages.discord.button-deny";
    public static final String DISCORD_APPROVED = "v4-messages.discord.approved";
    public static final String DISCORD_DENIED = "v4-messages.discord.denied";
    public static final String DISCORD_VERIFIED_IN_GAME = "v4-messages.discord.verified-in-game";
    public static final String DISCORD_EXPIRED = "v4-messages.discord.expired";
    public static final String DISCORD_CANCELLED = "v4-messages.discord.cancelled";
    public static final String DISCORD_REQUEST_INVALID = "v4-messages.discord.request-invalid";
    /** Ephemeral reply when the button listener threw (passed to the gateway as {@code GatewayConfig#buttonErrorText}). */
    public static final String DISCORD_BUTTON_ERROR = "v4-messages.discord.button-error";
    public static final String DISCORD_LINK_SUCCESS = "authentication-for-players.successfully-confirmed";
    public static final String DISCORD_LINK_INVALID = "v4-messages.discord.link-invalid";
    public static final String DISCORD_LINK_RATE_LIMITED = "v4-messages.discord.link-rate-limited";
    public static final String DISCORD_LINK_DISABLED = "v4-messages.discord.link-disabled";
    public static final String DISCORD_LINK_ERROR = "v4-messages.discord.link-error";
    public static final String DISCORD_UNLINK_REQUEST = "v4-messages.discord.unlink-request";
    public static final String DISCORD_UNLINK_APPROVED = "v4-messages.discord.unlink-approved";
    public static final String DISCORD_UNLINK_DENIED = "v4-messages.discord.unlink-denied";
    /** FIX: confirmation DM for new backup codes ({@code %player%}, {@code %server%}). */
    public static final String DISCORD_BACKUP_REQUEST = "v4-messages.discord.backup-request";
    public static final String DISCORD_BACKUP_APPROVED = "v4-messages.discord.backup-approved";
    public static final String DISCORD_BACKUP_DENIED = "v4-messages.discord.backup-denied";
    public static final String DISCORD_COMMAND_DESCRIPTION = "v4-messages.discord.command-description";
    public static final String DISCORD_COMMAND_OPTION_DESCRIPTION = "v4-messages.discord.command-option-description";
    public static final String DISCORD_ADMIN_VERIFIED = "logs.player-authenticated";
    public static final String DISCORD_ADMIN_WRONG_CODE = "logs.player-entered-wrong-code";
    public static final String DISCORD_ADMIN_ATTEMPTS_EXHAUSTED = "logs.player-reached-limit";
    public static final String DISCORD_ADMIN_DENIED = "v4-messages.discord.player-denied";
    public static final String DISCORD_METHOD_BUTTON = "v4-messages.discord.method-button";
    public static final String DISCORD_METHOD_CODE = "v4-messages.discord.method-code";
    public static final String DISCORD_METHOD_BACKUP_CODE = "v4-messages.discord.method-backup-code";
    public static final String DISCORD_METHOD_ADMIN = "v4-messages.discord.method-admin";

    // ---- hardening phase (spec A3) ----
    /** Pre-login refusal: a CHALLENGE / LINK_REQUIRED hold of the same name is still registered (A3.1). */
    public static final String LOGIN_CONCURRENT_PENDING = "v4-messages.login.concurrent-pending";
    /** Pre-login refusal after a Deny for this name from this address (FIX); placeholder {@code %minutes%}. */
    public static final String LOGIN_RECENTLY_DENIED = "v4-messages.login.recently-denied";
    /** Pre-login refusal after too many unconfirmed requests from this address (FIX); {@code %minutes%}. */
    public static final String LOGIN_TOO_MANY_REQUESTS = "v4-messages.login.too-many-requests";
    /** Discord 40003: the bot opens DMs too fast (A3.3). */
    public static final String DELIVERY_RATE_LIMITED = "v4-messages.delivery.rate-limited";
    /** Discord 50001 on a DM: missing access (A3.3). */
    public static final String DELIVERY_MISSING_ACCESS = "v4-messages.delivery.missing-access";
    /** The approval request was posted in {@code fallback-channel-id} instead (A3.3). */
    public static final String DELIVERY_FALLBACK_CHANNEL = "v4-messages.delivery.fallback-channel";
    /** Self-link refused because the test DM failed ({@code %reason%}, A3.3). */
    public static final String LINK_TEST_DM_FAILED = "v4-messages.link.test-dm-failed";
    /** Admin add refused because the test DM failed ({@code %player% %discord_name% %reason%}, A3.3). */
    public static final String ADMIN_ADD_DM_FAILED = "v4-messages.admin.add-dm-failed";
    /** Admin add of a player who never joined (RUNTIME-FINDINGS 2): Mojang UUID / offline UUID used, or refused. */
    public static final String ADMIN_ADD_NEVER_JOINED_ONLINE = "v4-messages.admin.add-never-joined-online";
    public static final String ADMIN_ADD_NEVER_JOINED_OFFLINE = "v4-messages.admin.add-never-joined-offline";
    public static final String ADMIN_ADD_UNRESOLVED = "v4-messages.admin.add-unresolved";
    /** {@code /discord2fa untrust <player>} done (A3.4). */
    public static final String ADMIN_UNTRUST_SUCCESS = "v4-messages.admin.untrust-success";
    public static final String USAGE_UNTRUST = "v4-messages.usage.untrust";
    /** Approval message flags (A3.7). */
    public static final String DISCORD_IP_NEW = "v4-messages.discord.ip-new";
    public static final String DISCORD_IP_KNOWN = "v4-messages.discord.ip-known";
    /** Test DM sent while linking (A3.3) and by {@code /discord2fa setup} (A3.6). */
    public static final String DISCORD_LINK_TEST_DM = "v4-messages.discord.link-test-dm";
    public static final String DISCORD_LINK_TEST_FAILED = "v4-messages.discord.link-test-failed";
    public static final String DISCORD_SETUP_TEST_DM = "v4-messages.discord.setup-test-dm";
    /** Plain-text reasons of a failed DM ({@code %reason%}), shared by the in-game and Discord texts (A3.3). */
    public static final String REASON_NO_MUTUAL_GUILD = "v4-messages.reason.no-mutual-guild";
    public static final String REASON_DMS_CLOSED = "v4-messages.reason.dms-closed";
    public static final String REASON_RATE_LIMITED = "v4-messages.reason.rate-limited";
    public static final String REASON_MISSING_ACCESS = "v4-messages.reason.missing-access";
    public static final String REASON_UNKNOWN_USER = "v4-messages.reason.unknown-user";
    public static final String REASON_BOT_UNAVAILABLE = "v4-messages.reason.bot-unavailable";
    public static final String REASON_ERROR = "v4-messages.reason.error";
    /** {@code /discord2fa setup} lines (A3.6). */
    public static final String SETUP_HEADER = "v4-messages.setup.header";
    public static final String SETUP_BOT_NO_TOKEN = "v4-messages.setup.bot-no-token";
    public static final String SETUP_BOT_OFFLINE = "v4-messages.setup.bot-offline";
    public static final String SETUP_BOT_ONLINE = "v4-messages.setup.bot-online";
    public static final String SETUP_INVITE = "v4-messages.setup.invite";
    public static final String SETUP_INVITE_UNKNOWN = "v4-messages.setup.invite-unknown";
    public static final String SETUP_COMMAND_REGISTERED = "v4-messages.setup.command-registered";
    public static final String SETUP_COMMAND_PENDING = "v4-messages.setup.command-pending";
    public static final String SETUP_COMMAND_FAILED = "v4-messages.setup.command-failed";
    public static final String SETUP_DM_SENT = "v4-messages.setup.dm-sent";
    public static final String SETUP_DM_FAILED = "v4-messages.setup.dm-failed";
    public static final String SETUP_DM_NOT_LINKED = "v4-messages.setup.dm-not-linked";
    public static final String SETUP_DM_CONSOLE = "v4-messages.setup.dm-console";
    public static final String SETUP_STORAGE = "v4-messages.setup.storage";
    public static final String SETUP_STATE_READY = "v4-messages.setup.state-ready";
    public static final String SETUP_STATE_STARTING = "v4-messages.setup.state-starting";
    public static final String SETUP_STATE_FAILED = "v4-messages.setup.state-failed";
    public static final String SETUP_HOOKS = "v4-messages.setup.hooks";
    public static final String SETUP_PROXY_NONE = "v4-messages.setup.proxy-none";
    public static final String SETUP_PROXY_DETECTED = "v4-messages.setup.proxy-detected";
    public static final String SETUP_PROXY_ACKNOWLEDGED = "v4-messages.setup.proxy-acknowledged";
    public static final String SETUP_NEXT = "v4-messages.setup.next";
    public static final String SETUP_STEP_TOKEN = "v4-messages.setup.step-token";
    public static final String SETUP_STEP_BOT_OFFLINE = "v4-messages.setup.step-bot-offline";
    public static final String SETUP_STEP_COMMAND = "v4-messages.setup.step-command";
    public static final String SETUP_STEP_INVITE = "v4-messages.setup.step-invite";
    public static final String SETUP_STEP_LINK = "v4-messages.setup.step-link";
    public static final String SETUP_STEP_DM = "v4-messages.setup.step-dm";
    public static final String SETUP_STEP_STORAGE = "v4-messages.setup.step-storage";
    public static final String SETUP_STEP_PROXY = "v4-messages.setup.step-proxy";
    public static final String SETUP_STEP_DONE = "v4-messages.setup.step-done";
    /** FIX ux-config-docs-setup-false-ready: console run, no DM was tested, so "everything ready" is not claimed. */
    public static final String SETUP_STEP_TEST_IN_GAME = "v4-messages.setup.step-test-in-game";
    /** RUNTIME-FINDINGS 6: seats spawned / failed since enable ({@code %spawned%}, {@code %failed%}). */
    public static final String SETUP_SEATS = "v4-messages.setup.seats";
    /** RUNTIME-FINDINGS 6: hold-style FREEZE, no seats. */
    public static final String SETUP_SEATS_OFF = "v4-messages.setup.seats-off";
    /** FIX regressions-issue2-authme-redirect: AuthMe sends logged-in players to {@code %server%}. */
    public static final String SETUP_LOGIN_REDIRECT = "v4-messages.setup.login-redirect";
    /** FIX regressions-issue2-authme-redirect: the step for it ({@code %server%}). */
    public static final String SETUP_STEP_LOGIN_REDIRECT = "v4-messages.setup.step-login-redirect";


    // ---- A5 (compatibility fixes and first UX package) ----
    /** A5.1.6: after a reload, what was reloaded. */
    public static final String GENERAL_RELOAD_SCOPE = "v4-messages.general.reload-scope";
    /** A5.1.6: keys that need a restart ({@code %keys%}). */
    public static final String GENERAL_RELOAD_RESTART = "v4-messages.general.reload-restart";
    /** A5.1.1: pre-login refusal of a player seen with a DiscordSRV link while DiscordSRV is not usable. */
    public static final String LOGIN_DISCORDSRV_UNAVAILABLE = "v4-messages.login.discordsrv-unavailable";
    /** A5.1.5: first line of the Discord step after the AuthMe login. */
    public static final String LOGIN_AFTER_LOGIN_PLUGIN = "v4-messages.login.after-login-plugin";
    /** A5.1.6: BOTH mode, after format-1: the Approve button works too. */
    public static final String LOGIN_APPROVE_HINT = "v4-messages.login.approve-hint";
    /** A5.1.4: one-line countdown ({@code %seconds%} = "N seconds"). */
    public static final String CHALLENGE_COUNTDOWN_SHORT = "v4-messages.login.countdown-short";
    /** A5.1.6: {@code /auth} by a player without Discord 2FA. */
    public static final String LOGIN_NOTHING_TO_VERIFY = "v4-messages.login.nothing-to-verify";
    /** A5.2.2: after a backup code was used ({@code %count%}). */
    public static final String LOGIN_BACKUP_CODES_LEFT = "v4-messages.login.backup-codes-left";
    /** A5.1.6: second line after link.disabled. */
    public static final String LINK_DISABLED_HINT = "v4-messages.link.disabled-hint";
    /** A5.1.6: blocked action of a LINK_REQUIRED hold while self-service is off. */
    public static final String LINK_BLOCKED_ACTION_ADMIN = "v4-messages.link.blocked-action-admin";
    /** A5.1.6: blocked command of a LINK_REQUIRED hold while self-service is off. */
    public static final String LINK_BLOCKED_COMMAND_ADMIN = "v4-messages.link.blocked-command-admin";
    /** A5.2.2: unused codes would be replaced ({@code %count%}). */
    public static final String BACKUP_CONFIRM_REPLACE = "v4-messages.backup.confirm-replace";
    /** A5.2.2: hover text of a click-to-copy line. */
    public static final String BACKUP_COPY_HOVER = "v4-messages.backup.copy-hover";
    /** A5.2.2: a copy of the new codes reached the player's Discord DMs. */
    public static final String BACKUP_SENT_TO_DISCORD = "v4-messages.backup.sent-to-discord";
    /** A5.2.2: right after linking. */
    public static final String BACKUP_OFFER = "v4-messages.backup.offer";
    /** A5.2.2: an administrator made new codes for the player. */
    public static final String BACKUP_ADMIN_GENERATED = "v4-messages.backup.admin-generated";
    /** A5.1.6: status of an unlinked player while self-service is off. */
    public static final String STATUS_NOT_LINKED_ADMIN = "v4-messages.status.not-linked-admin";
    /** A5.2.1: after invalid-discord-id. */
    public static final String ADMIN_INVALID_ID_HINT = "v4-messages.admin.invalid-id-hint";
    /** A5.2.1: the administrator's link code ({@code %player% %code% %hours%}). */
    public static final String ADMIN_CODE = "v4-messages.admin.code";
    /** A5.2.1: the sentence to pass on ({@code %code%}). */
    public static final String ADMIN_CODE_PASS_ON = "v4-messages.admin.code-pass-on";
    /** A5.2.1: the player is linked already. */
    public static final String ADMIN_CODE_REPLACES_LINK = "v4-messages.admin.code-replaces-link";
    /** A5.2.1: removeFromVerifyList cancelled a pending code. */
    public static final String ADMIN_CODE_CANCELLED = "v4-messages.admin.code-cancelled";
    /** A5.2.1: link codes are never printed to the console (server log). */
    public static final String ADMIN_CODE_CONSOLE_REFUSED = "v4-messages.admin.code-console-refused";
    /** A5.2.1: pending link codes in verifyList ({@code %list%}). */
    public static final String ADMIN_LIST_PENDING = "v4-messages.admin.list-pending";
    /** A5.2.2: the copy reached the player's Discord DMs. */
    public static final String ADMIN_BACKUP_SENT_TO_DISCORD = "v4-messages.admin.backup-sent-to-discord";
    /** A5.1.1 / A5.1.2: one setup warning ({@code %warning%}). */
    public static final String SETUP_WARNING = "v4-messages.setup.warning";
    /** A5.1.6: step-link while self-service is off. */
    public static final String SETUP_STEP_LINK_ADMIN = "v4-messages.setup.step-link-admin";
    /** 24 Nov: next step from the console when the member search shows the bot is already in a Discord server. */
    public static final String SETUP_STEP_TEST_IN_GAME_JOINED = "v4-messages.setup.step-test-in-game-joined";
    /** 24 Nov: next step in game (not linked, admin enrols) when the bot is already in a Discord server. */
    public static final String SETUP_STEP_ADD_YOURSELF = "v4-messages.setup.step-add-yourself";
    /** A5.2.1: wrong code while self-service is off. */
    public static final String DISCORD_LINK_INVALID_ADMIN = "v4-messages.discord.link-invalid-admin";
    /** A5.2.2: DM copy of new backup codes ({@code %player% %server% %codes%}). */
    public static final String DISCORD_BACKUP_CODES = "v4-messages.discord.backup-codes";
    /** A5.2.3: grouped help. */
    public static final String HELP_HEADER = "v4-messages.help.header";
    /** A5.2.3: grouped help. */
    public static final String HELP_FOOTER = "v4-messages.help.footer";
    /** A5.2.3: grouped help. */
    public static final String HELP_GROUP_PLAYERS = "v4-messages.help.group-players";
    /** A5.2.3: grouped help. */
    public static final String HELP_GROUP_LOGINS = "v4-messages.help.group-logins";
    /** A5.2.3: grouped help. */
    public static final String HELP_GROUP_SERVER = "v4-messages.help.group-server";
    /** A5.2.3: grouped help. */
    public static final String HELP_GROUP_YOU = "v4-messages.help.group-you";
    /** A5.2.3: grouped help. */
    public static final String HELP_ADD = "v4-messages.help.add";
    /** A5.2.3: grouped help. */
    public static final String HELP_REMOVE = "v4-messages.help.remove";
    /** A5.2.3: grouped help. */
    public static final String HELP_LIST = "v4-messages.help.list";
    /** A5.2.3: grouped help. */
    public static final String HELP_INFO = "v4-messages.help.info";
    /** A5.2.3: grouped help. */
    public static final String HELP_RELEASE = "v4-messages.help.release";
    /** A5.2.3: grouped help. */
    public static final String HELP_UNTRUST = "v4-messages.help.untrust";
    /** A5.2.3: grouped help. */
    public static final String HELP_BACKUP_OTHER = "v4-messages.help.backup-other";
    /** A5.2.3: grouped help. */
    public static final String HELP_SETUP = "v4-messages.help.setup";
    /** A5.2.3: grouped help. */
    public static final String HELP_RELOAD = "v4-messages.help.reload";
    /** A5.2.3: grouped help. */
    public static final String HELP_ENABLE = "v4-messages.help.enable";
    /** A5.2.3: grouped help. */
    public static final String HELP_ENABLE_ADMIN = "v4-messages.help.enable-admin";
    /** A5.2.3: grouped help. */
    public static final String HELP_STATUS = "v4-messages.help.status";
    /** A5.2.3: grouped help. */
    public static final String HELP_BACKUP = "v4-messages.help.backup";
    /** A5.2.3: grouped help. */
    public static final String HELP_DISABLE = "v4-messages.help.disable";
    /** A5.2.3: grouped help. */
    public static final String HELP_AUTH = "v4-messages.help.auth";
    /** A5.2.3: grouped help. */
    public static final String HELP_HOVER_RUN = "v4-messages.help.hover-run";
    /** A5.2.3: grouped help. */
    public static final String HELP_HOVER_SUGGEST = "v4-messages.help.hover-suggest";
    /** A5.2.3: grouped help. */
    public static final String HELP_EXTRA_ADMIN = "v4-messages.help.extra-admin";
    /** A5.2.3: grouped help. */
    public static final String HELP_EXTRA_PLAYER = "v4-messages.help.extra-player";
    /** Follow-up 22 Nov: help page footer, "Page %page%/%pages%". */
    public static final String HELP_PAGE = "v4-messages.help.page";
    /** Follow-up 22 Nov: help page footer, clickable next page ({@code %page%} = the next page). */
    public static final String HELP_NEXT = "v4-messages.help.next";
    /** Follow-up 22 Nov: help page footer, clickable previous page ({@code %page%} = the previous page). */
    public static final String HELP_PREVIOUS = "v4-messages.help.previous";

    // A6 chat presentation (new keys; defaults in the bundled config.yml)
    /** A6.3: COMPACT reminder, button mode (the login request was delivered). */
    public static final String LOGIN_REMINDER = "v4-messages.login.reminder";
    /** A6.3: COMPACT reminder, CODE mode (a code was sent). */
    public static final String LOGIN_REMINDER_CODE = "v4-messages.login.reminder-code";
    /** A6.3: COMPACT reminder, BOTH mode. */
    public static final String LOGIN_REMINDER_BOTH = "v4-messages.login.reminder-both";
    /** A6.3: COMPACT reminder when Discord cannot be reached (bot offline, DM failed): backup code. */
    public static final String LOGIN_REMINDER_BACKUP = "v4-messages.login.reminder-backup";
    /** A6.3: COMPACT reminder after the request was posted in the fallback channel. */
    public static final String LOGIN_REMINDER_CHANNEL = "v4-messages.login.reminder-channel";
    /** A6.3: COMPACT reminder of a locked challenge (Approve or a backup code). */
    public static final String LOGIN_REMINDER_LOCKED = "v4-messages.login.reminder-locked";
    /** A6.2: the confirm-replace prompt for players who can click ({@code [Replace codes]} follows). */
    public static final String BACKUP_CONFIRM_REPLACE_CLICK = "v4-messages.backup.confirm-replace-click";
    /** A6.2: the no-backup-codes notice for players who can click ({@code [Get backup codes]} follows). */
    public static final String BACKUP_NO_CODES_NOTICE_CLICK = "v4-messages.backup.no-codes-notice-click";
    /** A6.2: the offer after a link for players who can click ({@code [Get backup codes]} follows). */
    public static final String BACKUP_OFFER_CLICK = "v4-messages.backup.offer-click";
    /** A6.2: the admin link code for admins who can copy ({@code [Copy]} after the code). */
    public static final String ADMIN_CODE_CLICK = "v4-messages.admin.code-click";
    /** A6.2: the "Tell them" line for admins who can copy ({@code [Copy]} copies the /link sentence). */
    public static final String ADMIN_CODE_PASS_ON_CLICK = "v4-messages.admin.code-pass-on-click";
    /** A6.2: start of the button line after {@code info} (follow-up commands). */
    public static final String ADMIN_INFO_ACTIONS = "v4-messages.admin.info-actions";
    /** A6.2: button labels. */
    public static final String BUTTON_COPY = "v4-messages.button.copy";
    public static final String BUTTON_NEXT_PAGE = "v4-messages.button.next-page";
    public static final String BUTTON_PREVIOUS_PAGE = "v4-messages.button.previous-page";
    public static final String BUTTON_REPLACE_CODES = "v4-messages.button.replace-codes";
    public static final String BUTTON_GET_BACKUP_CODES = "v4-messages.button.get-backup-codes";
    public static final String BUTTON_UNTRUST = "v4-messages.button.untrust";
    public static final String BUTTON_RELEASE = "v4-messages.button.release";
    /** A6.2: hover texts of buttons ({@code %page%} for the page buttons). */
    public static final String BUTTON_PAGE_HOVER = "v4-messages.button.page-hover";
    public static final String BUTTON_REPLACE_CODES_HOVER = "v4-messages.button.replace-codes-hover";
    public static final String BUTTON_GET_BACKUP_CODES_HOVER = "v4-messages.button.get-backup-codes-hover";
    public static final String BUTTON_AUTH_HOVER = "v4-messages.button.auth-hover";
    /** A6.2: the look of a clickable command ({@code %text%} = the command as shown). */
    public static final String STYLE_COMMAND = "v4-messages.style.command";
    /** A6.2: the frame of a button ({@code %text%} = the styled label). */
    public static final String STYLE_BUTTON = "v4-messages.style.button";
    /** A6.2: the label of a button ({@code %text%} = the label). */
    public static final String STYLE_BUTTON_LABEL = "v4-messages.style.button-label";
    /** A6.2: a secret (backup code, link code) ({@code %text%} = the code). */
    public static final String STYLE_SECRET = "v4-messages.style.secret";
    /** A6.4: title and subtitle when the Discord check starts and when it is passed (empty = none). */
    public static final String TITLE_HOLD = "v4-messages.title.hold";
    public static final String TITLE_HOLD_SUBTITLE = "v4-messages.title.hold-subtitle";
    public static final String TITLE_HOLD_SUBTITLE_BACKUP = "v4-messages.title.hold-subtitle-backup";
    public static final String TITLE_SUCCESS = "v4-messages.title.success";
    public static final String TITLE_SUCCESS_SUBTITLE = "v4-messages.title.success-subtitle";
    /**
     * A6 follow-up (22 Nov, evening): the look of a command that is a whole entry of a list (the help lines),
     * {@code %text%} = the command as shown; {@link #STYLE_COMMAND} stays the look of a command inside a sentence.
     */
    public static final String STYLE_COMMAND_LIST = "v4-messages.style.command-list";
    /** A6 follow-up (22 Nov, evening): last line of a help page for players who can click (empty = none). */
    public static final String HELP_CLICK_HINT = "v4-messages.help.click-hint";

    /** A7.1.4: told once to a player an administrator linked ({@code %discord_name%}). */
    public static final String LINK_ADMIN_NOTICE = "v4-messages.link.admin-notice";
    /** A7.6 row 7: an administrator removed the player's link (online player). */
    public static final String LINK_ADMIN_REMOVED = "v4-messages.link.admin-removed";
    /** Coordinator addition: the linked Discord account pressed [This isn't me]. */
    public static final String LINK_NOT_ME_REMOVED = "v4-messages.link.not-me-removed";
    /** 24 Nov: kick text of a login that was waiting for the account that pressed [This isn't me]. */
    public static final String LINK_NOT_ME_KICK = "v4-messages.link.not-me-kick";
    /** A7.3: a required player cannot enable 2FA themselves. */
    public static final String LINK_REQUIRED_STAFF = "v4-messages.link.required-staff";
    /** A7.4 (F1): self-link refused, the DiscordSRV link of this connection could not be checked. */
    public static final String LINK_DISCORDSRV_UNCHECKED = "v4-messages.link.discordsrv-unchecked";
    /** A7.6 row 4: self-link refused, the link comes from DiscordSRV. */
    public static final String LINK_EXTERNAL_ACTIVE = "v4-messages.link.external-active";
    /** A7.1.3: {@code addToVerifyList <player>} alone (plain form). */
    public static final String ADMIN_ADD_PROMPT = "v4-messages.admin.add-prompt";
    /** A7.1.3: the same for admins who can click (line suggests the command, [Link code instead]). */
    public static final String ADMIN_ADD_PROMPT_CLICK = "v4-messages.admin.add-prompt-click";
    /** A7.1.2: search started ({@code %query%}). */
    public static final String ADMIN_SEARCHING = "v4-messages.admin.searching";
    /** A7.1.2: query shorter than 2 characters. */
    public static final String ADMIN_SEARCH_TOO_SHORT = "v4-messages.admin.search-too-short";
    /** A7.1.2: per-admin throttle. */
    public static final String ADMIN_SEARCH_THROTTLED = "v4-messages.admin.search-throttled";
    /** A7.1.2: bot offline. */
    public static final String ADMIN_SEARCH_BOT_OFFLINE = "v4-messages.admin.search-bot-offline";
    /** A7.1.2: the bot is in no server. */
    public static final String ADMIN_SEARCH_NO_SERVERS = "v4-messages.admin.search-no-servers";
    /** A7.1.2: Discord slow / rate limited. */
    public static final String ADMIN_SEARCH_SLOW = "v4-messages.admin.search-slow";
    /** A7.1.2: other failure. */
    public static final String ADMIN_SEARCH_ERROR = "v4-messages.admin.search-error";
    /** A7.1.2: nothing found (+ [Link code instead]). */
    public static final String ADMIN_SEARCH_NONE = "v4-messages.admin.search-none";
    /** A7.1.2: first line of the pick list. */
    public static final String ADMIN_PICK_HEADER = "v4-messages.admin.pick-header";
    /** A7.1.2: one member ({@code %username% %display% %server_name% %tags%} filled by code). */
    public static final String ADMIN_PICK_LINE = "v4-messages.admin.pick-line";
    /** A7.1.2: the display name part of a pick line. */
    public static final String ADMIN_PICK_DISPLAY = "v4-messages.admin.pick-display";
    /** A7.1.2: the server part of a pick line (bot in more than one server). */
    public static final String ADMIN_PICK_SERVER = "v4-messages.admin.pick-server";
    /** A7.1.2: matched only by nickname / display name. */
    public static final String ADMIN_PICK_TAG_NAME_ONLY = "v4-messages.admin.pick-tag-name-only";
    /** A7.1.2: joined the Discord server less than 7 days ago. */
    public static final String ADMIN_PICK_TAG_NEW = "v4-messages.admin.pick-tag-new";
    /** A7.1.2: console / no clicks: the id after a pick line. */
    public static final String ADMIN_PICK_ID = "v4-messages.admin.pick-id";
    /** A7.1.2: last line (+ [Link code instead]). */
    public static final String ADMIN_PICK_FOOTER = "v4-messages.admin.pick-footer";
    /** A7.1.2: last line for the console and old servers. */
    public static final String ADMIN_PICK_FOOTER_PLAIN = "v4-messages.admin.pick-footer-plain";
    /** A7.1.2: [Select] of a list older than 60 s. */
    public static final String ADMIN_PICK_EXPIRED = "v4-messages.admin.pick-expired";
    /** A7.1.4: the Discord account after the v3 success text (+ [Undo]). */
    public static final String ADMIN_LINKED = "v4-messages.admin.linked";
    /** A7.1.4: the link replaced another account. */
    public static final String ADMIN_LINKED_REPLACED = "v4-messages.admin.linked-replaced";
    /** A7.1.4: the account approves other players too. */
    public static final String ADMIN_LINKED_OTHERS = "v4-messages.admin.linked-others";
    /** A7.2: a link code is a bearer token. */
    public static final String ADMIN_CODE_BEARER = "v4-messages.admin.code-bearer";
    /** A7: a late [Undo]: linked to another account now, nothing removed. */
    public static final String ADMIN_UNLINK_OTHER = "v4-messages.admin.unlink-other";
    /** A7.5: never joined in this spelling, a known player has another letter case. */
    public static final String ADMIN_NAME_CASE = "v4-messages.admin.name-case";
    /** A7.1.4: other online admins: an admin linked a player. */
    public static final String ADMIN_ANNOUNCE_LINK = "v4-messages.admin.announce-link";
    /** A7.2: online admins: a link code was redeemed. */
    public static final String ADMIN_ANNOUNCE_CODE_LINK = "v4-messages.admin.announce-code-link";
    /** A7.3: online admins: a player linked themselves. */
    public static final String ADMIN_ANNOUNCE_SELF_LINK = "v4-messages.admin.announce-self-link";
    /** A7.6 row 7: online admins: an admin removed a link. */
    public static final String ADMIN_ANNOUNCE_UNLINK = "v4-messages.admin.announce-unlink";
    /** Coordinator addition: online admins: [This isn't me] removed a link. */
    public static final String ADMIN_ANNOUNCE_NOT_ME = "v4-messages.admin.announce-not-me";
    /** A7.3: online admins: a required player waits to be added (+ [Add]). */
    public static final String ADMIN_ANNOUNCE_WAITING = "v4-messages.admin.announce-waiting";
    /** A7.1.2: label of [Select]. */
    public static final String BUTTON_SELECT = "v4-messages.button.select";
    /** A7.1.2: hover of [Select]. */
    public static final String BUTTON_SELECT_HOVER = "v4-messages.button.select-hover";
    /** A7.1.2: label of [Link code instead]. */
    public static final String BUTTON_LINK_CODE = "v4-messages.button.link-code";
    /** A7.1.2: hover of [Link code instead]. */
    public static final String BUTTON_LINK_CODE_HOVER = "v4-messages.button.link-code-hover";
    /** A7.1.4: label of [Undo]. */
    public static final String BUTTON_UNDO = "v4-messages.button.undo";
    /** A7.1.4: hover of [Undo]. */
    public static final String BUTTON_UNDO_HOVER = "v4-messages.button.undo-hover";
    /** A7.5: label of the button that uses the known spelling. */
    public static final String BUTTON_USE_NAME = "v4-messages.button.use-name";
    /** A7.3: label of [Add] after the waiting notice. */
    public static final String BUTTON_ADD = "v4-messages.button.add";
    /** A7.1.3: hover of the prompt line. */
    public static final String BUTTON_SEARCH_HOVER = "v4-messages.button.search-hover";
    /** A7.1: setup self-test of the member search. */
    public static final String SETUP_SEARCH_OK = "v4-messages.setup.search-ok";
    /** A7.1: setup self-test failed. */
    public static final String SETUP_SEARCH_FAILED = "v4-messages.setup.search-failed";
    /** A7.1: setup self-test: in no server. */
    public static final String SETUP_SEARCH_NO_SERVERS = "v4-messages.setup.search-no-servers";
    /** A7.1: setup self-test skipped (bot offline). */
    public static final String SETUP_SEARCH_SKIPPED = "v4-messages.setup.search-skipped";
    /** Coordinator addition: the DM of an admin link (no button). */
    public static final String DISCORD_ADMIN_LINK_NOTICE = "v4-messages.discord.admin-link-notice";
    /** Coordinator addition: the DM of an admin link with [This isn't me]. */
    public static final String DISCORD_ADMIN_LINK_NOTICE_BUTTON = "v4-messages.discord.admin-link-notice-button";
    /** Coordinator addition: label of [This isn't me]. */
    public static final String DISCORD_BUTTON_NOT_ME = "v4-messages.discord.button-not-me";
    /** Coordinator addition: the link was removed. */
    public static final String DISCORD_NOT_ME_DONE = "v4-messages.discord.not-me-done";
    /** Coordinator addition: the button is older than 7 days. */
    public static final String DISCORD_NOT_ME_EXPIRED = "v4-messages.discord.not-me-expired";
    /** Coordinator addition: the link is gone or replaced. */
    public static final String DISCORD_NOT_ME_INVALID = "v4-messages.discord.not-me-invalid";
    /** A7.2 / A7.6: the old approver no longer approves the player. */
    public static final String DISCORD_LINK_REPLACED = "v4-messages.discord.link-replaced";
    /** A7.4 (F1): /link refused for a self-link (DiscordSRV not checked). */
    public static final String DISCORD_LINK_UNCHECKED = "v4-messages.discord.link-unchecked";
    /** A7.1.4: log channel line. */
    public static final String DISCORD_LOG_ADMIN_LINK = "v4-messages.discord.log-admin-link";
    /** A7.2: log channel line. */
    public static final String DISCORD_LOG_CODE_LINK = "v4-messages.discord.log-code-link";
    /** A7.3: log channel line. */
    public static final String DISCORD_LOG_SELF_LINK = "v4-messages.discord.log-self-link";
    /** A7.6 row 7: log channel line. */
    public static final String DISCORD_LOG_UNLINK = "v4-messages.discord.log-unlink";
    /** Coordinator addition: log channel line. */
    public static final String DISCORD_LOG_NOT_ME = "v4-messages.discord.log-not-me";

    /** A7: the keys above. */
    public static final List<String> A7 = Java8.listOf(LINK_ADMIN_NOTICE, LINK_ADMIN_REMOVED, LINK_NOT_ME_REMOVED, LINK_REQUIRED_STAFF, LINK_DISCORDSRV_UNCHECKED, LINK_EXTERNAL_ACTIVE, ADMIN_ADD_PROMPT, ADMIN_ADD_PROMPT_CLICK, ADMIN_SEARCHING, ADMIN_SEARCH_TOO_SHORT, ADMIN_SEARCH_THROTTLED, ADMIN_SEARCH_BOT_OFFLINE, ADMIN_SEARCH_NO_SERVERS, ADMIN_SEARCH_SLOW, ADMIN_SEARCH_ERROR, ADMIN_SEARCH_NONE, ADMIN_PICK_HEADER, ADMIN_PICK_LINE, ADMIN_PICK_DISPLAY, ADMIN_PICK_SERVER, ADMIN_PICK_TAG_NAME_ONLY, ADMIN_PICK_TAG_NEW, ADMIN_PICK_ID, ADMIN_PICK_FOOTER, ADMIN_PICK_FOOTER_PLAIN, ADMIN_PICK_EXPIRED, ADMIN_LINKED, ADMIN_LINKED_REPLACED, ADMIN_LINKED_OTHERS, ADMIN_CODE_BEARER, ADMIN_UNLINK_OTHER, ADMIN_NAME_CASE, ADMIN_ANNOUNCE_LINK, ADMIN_ANNOUNCE_CODE_LINK, ADMIN_ANNOUNCE_SELF_LINK, ADMIN_ANNOUNCE_UNLINK, ADMIN_ANNOUNCE_NOT_ME, ADMIN_ANNOUNCE_WAITING, BUTTON_SELECT, BUTTON_SELECT_HOVER, BUTTON_LINK_CODE, BUTTON_LINK_CODE_HOVER, BUTTON_UNDO, BUTTON_UNDO_HOVER, BUTTON_USE_NAME, BUTTON_ADD, BUTTON_SEARCH_HOVER, SETUP_SEARCH_OK, SETUP_SEARCH_FAILED, SETUP_SEARCH_NO_SERVERS, SETUP_SEARCH_SKIPPED, DISCORD_ADMIN_LINK_NOTICE, DISCORD_ADMIN_LINK_NOTICE_BUTTON, DISCORD_BUTTON_NOT_ME, DISCORD_NOT_ME_DONE, DISCORD_NOT_ME_EXPIRED, DISCORD_NOT_ME_INVALID, DISCORD_LINK_REPLACED, DISCORD_LINK_UNCHECKED, DISCORD_LOG_ADMIN_LINK, DISCORD_LOG_CODE_LINK, DISCORD_LOG_SELF_LINK, DISCORD_LOG_UNLINK, DISCORD_LOG_NOT_ME);

    /** A6: the keys above, in file order. */
    public static final List<String> A6 = Java8.listOf(LOGIN_REMINDER, LOGIN_REMINDER_CODE, LOGIN_REMINDER_BOTH,
            LOGIN_REMINDER_BACKUP, LOGIN_REMINDER_CHANNEL, LOGIN_REMINDER_LOCKED, BACKUP_CONFIRM_REPLACE_CLICK,
            BACKUP_NO_CODES_NOTICE_CLICK, BACKUP_OFFER_CLICK, ADMIN_CODE_CLICK, ADMIN_CODE_PASS_ON_CLICK,
            ADMIN_INFO_ACTIONS, BUTTON_COPY, BUTTON_NEXT_PAGE, BUTTON_PREVIOUS_PAGE, BUTTON_REPLACE_CODES,
            BUTTON_GET_BACKUP_CODES, BUTTON_UNTRUST, BUTTON_RELEASE, BUTTON_PAGE_HOVER, BUTTON_REPLACE_CODES_HOVER,
            BUTTON_GET_BACKUP_CODES_HOVER, BUTTON_AUTH_HOVER, STYLE_COMMAND, STYLE_BUTTON, STYLE_BUTTON_LABEL,
            STYLE_SECRET, TITLE_HOLD, TITLE_HOLD_SUBTITLE, TITLE_HOLD_SUBTITLE_BACKUP, TITLE_SUCCESS,
            TITLE_SUCCESS_SUBTITLE, STYLE_COMMAND_LIST, HELP_CLICK_HINT);

    /** Every key above, in file order. */
    public static final List<String> ALL = Java8.listOf(
            GENERAL_PLAYER_ONLY, GENERAL_NO_PERMISSION, GENERAL_PLAYER_NOT_FOUND,
            GENERAL_STORAGE_ERROR, GENERAL_UNKNOWN_SUBCOMMAND, GENERAL_USAGE, GENERAL_RELOADED,
            GENERAL_RELOAD_FAILED, GENERAL_CONFIRMATION_PENDING, GENERAL_BOT_STATUS_CONNECTED, GENERAL_BOT_STATUS_FAILED, LOGIN_STORAGE_UNAVAILABLE, LOGIN_TRUSTED_IP, LOGIN_SHUTDOWN_KICK,
            CHALLENGE_START_BUTTON, CHALLENGE_START_CODE, CHALLENGE_START_BOTH, CHALLENGE_START_LOCKED, CHALLENGE_COUNTDOWN,
            CHALLENGE_COUNTDOWN_BAR, CHALLENGE_TIMEOUT_KICK, CHALLENGE_WRONG_CODE, CHALLENGE_ATTEMPTS_EXHAUSTED_KICK, CHALLENGE_DENIED_KICK, CHALLENGE_BACKUP_FAILED_KICK,
            CHALLENGE_APPROVED, CHALLENGE_CODE_ACCEPTED, CHALLENGE_BACKUP_ACCEPTED, CHALLENGE_RELEASED_BY_ADMIN,
            CHALLENGE_BLOCKED_CHAT, CHALLENGE_BLOCKED_DROP, CHALLENGE_BLOCKED_BREAK, CHALLENGE_BLOCKED_PLACE, CHALLENGE_BLOCKED_COMMAND, CHALLENGE_BOT_UNAVAILABLE, CHALLENGE_NO_PENDING,
            CHALLENGE_AUTH_USAGE, CHALLENGE_TOO_FAST, DELIVERY_NO_MUTUAL_GUILD, DELIVERY_DMS_CLOSED, DELIVERY_UNKNOWN_USER,
            DELIVERY_BOT_UNAVAILABLE, DELIVERY_ERROR, DELIVERY_BACKUP_HINT, LINK_REQUIRED,
            LINK_REQUIRED_KICK, LINK_CODE, LINK_DISABLED, LINK_ALREADY_LINKED,
            LINK_SUCCESS, LINK_NOT_LINKED, LINK_UNLINKED, LINK_UNLINK_CONFIRM_SENT,
            LINK_UNLINK_DENIED, LINK_BLOCKED_ACTION, LINK_BLOCKED_COMMAND, LINK_COUNTDOWN,
            LINK_COUNTDOWN_BAR, LINK_UNLINK_EXTERNAL, BACKUP_HEADER, BACKUP_LINE, BACKUP_FOOTER,
            BACKUP_GENERATED_FOR, BACKUP_NEEDS_VERIFICATION, BACKUP_NOT_LINKED, BACKUP_NO_CODES_NOTICE,
            BACKUP_CONSOLE_REFUSED, BACKUP_CONFIRM_SENT, BACKUP_CONFIRM_DENIED,
            STATUS_HEADER, STATUS_LINKED, STATUS_LINKED_DISCORDSRV, STATUS_NOT_LINKED,
            STATUS_TRUSTED_IP, STATUS_NO_TRUSTED_IP, STATUS_BACKUP_CODES, ADMIN_ADD_INVALID_ID,
            ADMIN_ADD_CHECKING, ADMIN_ADD_UNKNOWN_USER, ADMIN_ADD_BOT_UNAVAILABLE, ADMIN_ADD_ERROR, ADMIN_ADD_SUCCESS,
            ADMIN_REMOVE_SUCCESS, ADMIN_REMOVE_NOT_LINKED, ADMIN_LIST, ADMIN_LIST_PAGE,
            ADMIN_LIST_EMPTY, ADMIN_INFO, ADMIN_RELEASE_SUCCESS, ADMIN_RELEASE_NOT_HELD,
            ADMIN_VALUE_YES, ADMIN_VALUE_NO, ADMIN_VALUE_NONE,
            USAGE_ADD, USAGE_REMOVE, USAGE_INFO, USAGE_RELEASE, USAGE_LIST, HELP_PLAYER,
            HELP_ADMIN, DISCORD_APPROVAL_REQUEST, DISCORD_APPROVAL_REQUEST_WITH_CODE, DISCORD_CODE_MESSAGE, DISCORD_LOGIN_DETAILS,
            DISCORD_BUTTON_APPROVE, DISCORD_BUTTON_DENY, DISCORD_APPROVED, DISCORD_DENIED,
            DISCORD_VERIFIED_IN_GAME, DISCORD_EXPIRED, DISCORD_CANCELLED, DISCORD_REQUEST_INVALID, DISCORD_BUTTON_ERROR,
            DISCORD_LINK_SUCCESS, DISCORD_LINK_INVALID, DISCORD_LINK_RATE_LIMITED, DISCORD_LINK_DISABLED,
            DISCORD_LINK_ERROR, DISCORD_UNLINK_REQUEST, DISCORD_UNLINK_APPROVED, DISCORD_UNLINK_DENIED,
            DISCORD_BACKUP_REQUEST, DISCORD_BACKUP_APPROVED, DISCORD_BACKUP_DENIED,
            DISCORD_COMMAND_DESCRIPTION, DISCORD_COMMAND_OPTION_DESCRIPTION, DISCORD_ADMIN_VERIFIED, DISCORD_ADMIN_WRONG_CODE,
            DISCORD_ADMIN_ATTEMPTS_EXHAUSTED, DISCORD_ADMIN_DENIED, DISCORD_METHOD_BUTTON, DISCORD_METHOD_CODE,
            DISCORD_METHOD_BACKUP_CODE, DISCORD_METHOD_ADMIN,
            LOGIN_CONCURRENT_PENDING, LOGIN_RECENTLY_DENIED, LOGIN_TOO_MANY_REQUESTS, DELIVERY_RATE_LIMITED, DELIVERY_MISSING_ACCESS, DELIVERY_FALLBACK_CHANNEL, LINK_TEST_DM_FAILED, ADMIN_ADD_DM_FAILED, ADMIN_ADD_NEVER_JOINED_ONLINE, ADMIN_ADD_NEVER_JOINED_OFFLINE, ADMIN_ADD_UNRESOLVED, ADMIN_UNTRUST_SUCCESS, USAGE_UNTRUST, DISCORD_IP_NEW, DISCORD_IP_KNOWN, DISCORD_LINK_TEST_DM, DISCORD_LINK_TEST_FAILED, DISCORD_SETUP_TEST_DM, REASON_NO_MUTUAL_GUILD, REASON_DMS_CLOSED, REASON_RATE_LIMITED, REASON_MISSING_ACCESS, REASON_UNKNOWN_USER, REASON_BOT_UNAVAILABLE, REASON_ERROR, SETUP_HEADER, SETUP_BOT_NO_TOKEN, SETUP_BOT_OFFLINE, SETUP_BOT_ONLINE, SETUP_INVITE, SETUP_INVITE_UNKNOWN, SETUP_COMMAND_REGISTERED, SETUP_COMMAND_PENDING, SETUP_COMMAND_FAILED, SETUP_DM_SENT, SETUP_DM_FAILED, SETUP_DM_NOT_LINKED, SETUP_DM_CONSOLE, SETUP_STORAGE, SETUP_STATE_READY, SETUP_STATE_STARTING, SETUP_STATE_FAILED, SETUP_HOOKS, SETUP_PROXY_NONE, SETUP_PROXY_DETECTED, SETUP_PROXY_ACKNOWLEDGED, SETUP_NEXT, SETUP_STEP_TOKEN, SETUP_STEP_BOT_OFFLINE, SETUP_STEP_COMMAND, SETUP_STEP_INVITE, SETUP_STEP_LINK, SETUP_STEP_DM, SETUP_STEP_STORAGE, SETUP_STEP_PROXY, SETUP_STEP_DONE,
            SETUP_STEP_TEST_IN_GAME, SETUP_SEATS, SETUP_SEATS_OFF, SETUP_LOGIN_REDIRECT, SETUP_STEP_LOGIN_REDIRECT,
            LINK_REQUIRED_ADMIN, LINK_REQUIRED_KICK_ADMIN, LINK_BOT_OFFLINE,
            GENERAL_RELOAD_SCOPE, GENERAL_RELOAD_RESTART, LOGIN_DISCORDSRV_UNAVAILABLE, LOGIN_AFTER_LOGIN_PLUGIN, LOGIN_APPROVE_HINT, CHALLENGE_COUNTDOWN_SHORT, LOGIN_NOTHING_TO_VERIFY, LOGIN_BACKUP_CODES_LEFT, LINK_DISABLED_HINT, LINK_BLOCKED_ACTION_ADMIN, LINK_BLOCKED_COMMAND_ADMIN, BACKUP_CONFIRM_REPLACE, BACKUP_COPY_HOVER, BACKUP_SENT_TO_DISCORD, BACKUP_OFFER, BACKUP_ADMIN_GENERATED, STATUS_NOT_LINKED_ADMIN, ADMIN_INVALID_ID_HINT, ADMIN_CODE, ADMIN_CODE_PASS_ON, ADMIN_CODE_REPLACES_LINK, ADMIN_CODE_CANCELLED, ADMIN_CODE_CONSOLE_REFUSED, ADMIN_LIST_PENDING, ADMIN_BACKUP_SENT_TO_DISCORD, SETUP_WARNING, SETUP_STEP_LINK_ADMIN, DISCORD_LINK_INVALID_ADMIN, DISCORD_BACKUP_CODES, HELP_HEADER, HELP_FOOTER, HELP_GROUP_PLAYERS, HELP_GROUP_LOGINS, HELP_GROUP_SERVER, HELP_GROUP_YOU, HELP_ADD, HELP_REMOVE, HELP_LIST, HELP_INFO, HELP_RELEASE, HELP_UNTRUST, HELP_BACKUP_OTHER, HELP_SETUP, HELP_RELOAD, HELP_ENABLE, HELP_ENABLE_ADMIN, HELP_STATUS, HELP_BACKUP, HELP_DISABLE, HELP_AUTH, HELP_HOVER_RUN, HELP_HOVER_SUGGEST, HELP_EXTRA_ADMIN, HELP_EXTRA_PLAYER, HELP_PAGE, HELP_NEXT, HELP_PREVIOUS,
            LOGIN_REMINDER, LOGIN_REMINDER_CODE, LOGIN_REMINDER_BOTH, LOGIN_REMINDER_BACKUP, LOGIN_REMINDER_CHANNEL,
            LOGIN_REMINDER_LOCKED, BACKUP_CONFIRM_REPLACE_CLICK, BACKUP_NO_CODES_NOTICE_CLICK, BACKUP_OFFER_CLICK,
            ADMIN_CODE_CLICK, ADMIN_CODE_PASS_ON_CLICK, ADMIN_INFO_ACTIONS, BUTTON_COPY, BUTTON_NEXT_PAGE,
            BUTTON_PREVIOUS_PAGE, BUTTON_REPLACE_CODES, BUTTON_GET_BACKUP_CODES, BUTTON_UNTRUST, BUTTON_RELEASE,
            BUTTON_PAGE_HOVER, BUTTON_REPLACE_CODES_HOVER, BUTTON_GET_BACKUP_CODES_HOVER, BUTTON_AUTH_HOVER,
            STYLE_COMMAND, STYLE_BUTTON, STYLE_BUTTON_LABEL, STYLE_SECRET, TITLE_HOLD, TITLE_HOLD_SUBTITLE,
            TITLE_HOLD_SUBTITLE_BACKUP, TITLE_SUCCESS, TITLE_SUCCESS_SUBTITLE, STYLE_COMMAND_LIST, HELP_CLICK_HINT,
            LINK_ADMIN_NOTICE, LINK_ADMIN_REMOVED, LINK_NOT_ME_REMOVED, LINK_REQUIRED_STAFF, LINK_DISCORDSRV_UNCHECKED, LINK_EXTERNAL_ACTIVE, ADMIN_ADD_PROMPT, ADMIN_ADD_PROMPT_CLICK, ADMIN_SEARCHING, ADMIN_SEARCH_TOO_SHORT, ADMIN_SEARCH_THROTTLED, ADMIN_SEARCH_BOT_OFFLINE, ADMIN_SEARCH_NO_SERVERS, ADMIN_SEARCH_SLOW, ADMIN_SEARCH_ERROR, ADMIN_SEARCH_NONE, ADMIN_PICK_HEADER, ADMIN_PICK_LINE, ADMIN_PICK_DISPLAY, ADMIN_PICK_SERVER, ADMIN_PICK_TAG_NAME_ONLY, ADMIN_PICK_TAG_NEW, ADMIN_PICK_ID, ADMIN_PICK_FOOTER, ADMIN_PICK_FOOTER_PLAIN, ADMIN_PICK_EXPIRED, ADMIN_LINKED, ADMIN_LINKED_REPLACED, ADMIN_LINKED_OTHERS, ADMIN_CODE_BEARER, ADMIN_UNLINK_OTHER, ADMIN_NAME_CASE, ADMIN_ANNOUNCE_LINK, ADMIN_ANNOUNCE_CODE_LINK, ADMIN_ANNOUNCE_SELF_LINK, ADMIN_ANNOUNCE_UNLINK, ADMIN_ANNOUNCE_NOT_ME, ADMIN_ANNOUNCE_WAITING, BUTTON_SELECT, BUTTON_SELECT_HOVER, BUTTON_LINK_CODE, BUTTON_LINK_CODE_HOVER, BUTTON_UNDO, BUTTON_UNDO_HOVER, BUTTON_USE_NAME, BUTTON_ADD, BUTTON_SEARCH_HOVER, SETUP_SEARCH_OK, SETUP_SEARCH_FAILED, SETUP_SEARCH_NO_SERVERS, SETUP_SEARCH_SKIPPED, DISCORD_ADMIN_LINK_NOTICE, DISCORD_ADMIN_LINK_NOTICE_BUTTON, DISCORD_BUTTON_NOT_ME, DISCORD_NOT_ME_DONE, DISCORD_NOT_ME_EXPIRED, DISCORD_NOT_ME_INVALID, DISCORD_LINK_REPLACED, DISCORD_LINK_UNCHECKED, DISCORD_LOG_ADMIN_LINK, DISCORD_LOG_CODE_LINK, DISCORD_LOG_SELF_LINK, DISCORD_LOG_UNLINK, DISCORD_LOG_NOT_ME,
            LINK_NOT_ME_KICK, SETUP_STEP_TEST_IN_GAME_JOINED, SETUP_STEP_ADD_YOURSELF);

    /** Every message path of the Discord2FA 3 default config.yml (A4 item 2). */
    public static final List<String> V3_TEXTS = Java8.listOf(
            "authentication-for-players.confirm-your-account", "authentication-for-players.successfully-confirmed",
            "logs.player-authenticated", "logs.player-entered-wrong-code", "logs.player-reached-limit",
            "messages.auto-verify-success-message", "messages.discord-message", "messages.kick-message",
            "messages.msg-send-failed", "messages.auth-message.format-1", "messages.auth-message.format-2",
            "messages.auth-command.help-message", "messages.auth-command.already-verified-message",
            "messages.auth-command.invalid-code-message", "messages.auth-command.auth-success-message",
            "messages.auth-command.backup-code-used", "messages.discord2fa-command.help-message",
            "messages.discord2fa-command.verifyList-message", "messages.discord2fa-command.player-auth-enter-discord",
            "messages.discord2fa-command.player-auth-confirm-code-sent", "messages.discord2fa-command.player-auth-timeout",
            "messages.discord2fa-command.player-auth-discord-acc-not-found",
            "messages.discord2fa-command.player-auth-enabled", "messages.discord2fa-command.player-auth-already-enabled",
            "messages.discord2fa-command.player-auth-disabled", "messages.discord2fa-command.player-auth-already-disabled",
            "messages.discord2fa-command.invalid-discord-id", "messages.discord2fa-command.backup-codes-generated",
            "messages.discord2fa-command.added-to-verifyList-message",
            "messages.discord2fa-command.removed-from-verifyList-message", "messages.discord2fa-command.reload-success",
            "messages.event-messages.command-use-message", "messages.event-messages.item-drop-message",
            "messages.event-messages.block-break-message", "messages.event-messages.block-place-message",
            "messages.event-messages.chat-use-message");

    /**
     * v3 texts of the Discord2FA 3 chat flow for self-enrolment ({@code Name#1234}, then a code pasted into the chat,
     * v3 defect 4) that v4 no longer has: read and kept in the file, never shown. v4 links with
     * {@code /discord2fa enable} + {@code /link} in Discord ({@code v4-messages.link.code}).
     */
    public static final List<String> V3_UNUSED = Java8.listOf(
            "authentication-for-players.confirm-your-account", "messages.discord2fa-command.player-auth-enter-discord",
            "messages.discord2fa-command.player-auth-timeout");

    /**
     * @param result a failed delivery
     * @return the in-game message key explaining it (spec 5.3.8); {@code null} for {@link DeliveryResult#SENT}
     */
    public static String forDelivery(DeliveryResult result) {
        switch (result) {
            case NO_MUTUAL_GUILD:
                return DELIVERY_NO_MUTUAL_GUILD;
            case DMS_CLOSED:
                return DELIVERY_DMS_CLOSED;
            case UNKNOWN_USER:
                return DELIVERY_UNKNOWN_USER;
            case BOT_UNAVAILABLE:
                return DELIVERY_BOT_UNAVAILABLE;
            case RATE_LIMITED:
                return DELIVERY_RATE_LIMITED;
            case MISSING_ACCESS:
                return DELIVERY_MISSING_ACCESS;
            case ERROR:
                return DELIVERY_ERROR;
            default:
                return null;
        }
    }

    /**
     * @param result a failed delivery
     * @return the plain {@code reason.*} key explaining it (for {@code %reason%}); {@code null} for
     * {@link DeliveryResult#SENT}
     */
    public static String reasonFor(DeliveryResult result) {
        switch (result) {
            case NO_MUTUAL_GUILD:
                return REASON_NO_MUTUAL_GUILD;
            case DMS_CLOSED:
                return REASON_DMS_CLOSED;
            case RATE_LIMITED:
                return REASON_RATE_LIMITED;
            case MISSING_ACCESS:
                return REASON_MISSING_ACCESS;
            case UNKNOWN_USER:
                return REASON_UNKNOWN_USER;
            case BOT_UNAVAILABLE:
                return REASON_BOT_UNAVAILABLE;
            case ERROR:
                return REASON_ERROR;
            default:
                return null;
        }
    }

    /**
     * @param method how a player passed
     * @return the {@code v4-messages.discord.method-*} key naming it (for {@link #DISCORD_ADMIN_VERIFIED})
     */
    public static String forMethod(AuthCompleteEvent.Method method) {
        switch (method) {
            case BUTTON:
                return DISCORD_METHOD_BUTTON;
            case BACKUP_CODE:
                return DISCORD_METHOD_BACKUP_CODE;
            case ADMIN:
                return DISCORD_METHOD_ADMIN;
            case CODE:
            default:
                return DISCORD_METHOD_CODE;
        }
    }
}
