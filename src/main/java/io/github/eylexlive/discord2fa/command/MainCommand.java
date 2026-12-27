package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.compat.ChatSpacing;
import io.github.eylexlive.discord2fa.compat.ChatStyle;
import io.github.eylexlive.discord2fa.compat.Clickable;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.DiscordIds;
import io.github.eylexlive.discord2fa.core.LinkPolicy;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.core.MemberPick;
import io.github.eylexlive.discord2fa.core.SafeText;
import io.github.eylexlive.discord2fa.core.ChatWidth;
import io.github.eylexlive.discord2fa.discord.MemberSearch;
import io.github.eylexlive.discord2fa.core.RecordCache;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.DiscordGateway;
import io.github.eylexlive.discord2fa.discord.GatewayStatus;
import io.github.eylexlive.discord2fa.discord.UserLookup;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.storage.Storage;
import io.github.eylexlive.discord2fa.util.Scheduler;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * {@code /discord2fa} (aliases {@code dc2fa}, {@code dca} from v3, {@code d2fa}), spec 5.5, 5.6, 5.8 and amendment A4
 * item 4: the Discord2FA 3 subcommand names are the primary ones (case-insensitive, as in v3), the v4 names are
 * aliases. Package D owns the bodies.
 *
 * <p>Subcommands (v3 name / v4 alias): player {@code enable}/{@code link}, {@code disable}/{@code unlink},
 * {@code generateBackupCodes}/{@code backup}, {@code status}; admin ({@code discord2fa.admin})
 * {@code addToVerifyList}/{@code add <player> <discordId>}, {@code removeFromVerifyList}/{@code remove <player>
 * [discordId]}, {@code verifyList}/{@code list [page]}, {@code info <player>}, {@code generateBackupCodes}/{@code
 * backup <player>}, {@code removeFromCheck}/{@code release <player>}, {@code untrust <player>}, {@code setup},
 * {@code reloadConfig}/{@code reload}. No argument → help: admins get the v3 "Bot status" line and the v3
 * {@code messages.discord2fa-command.help-message}; other players get {@code v4-messages.general.player-help-message}.
 *
 * <p>Contract:
 * <ul>
 *   <li><b>Held senders (security rule, enforced here AND in {@code Restrictions}; the labels are
 *       {@code CommandWhitelist.MAIN_LABELS}):</b> a player for whom {@code AuthService#isHeld(uuid)} is true may
 *       run only {@code link}, and only while held as {@code AuthSession.Kind.LINK_REQUIRED}
 *       ({@link AuthService#isAwaitingLink}); every other subcommand, including admin ones and help, does nothing
 *       and answers {@code v4-messages.link.blocked-command} for a LINK_REQUIRED player, {@code messages.event-messages.command-use-message} for a
 *       CHALLENGE player, and nothing for an AWAITING_LOGIN_PLUGIN player. Otherwise a held op with a stolen
 *       password could {@code release}/{@code remove}/{@code add} themselves.</li>
 *   <li>Every player-only subcommand checks {@code sender instanceof Player} first.</li>
 *   <li>{@code link}: {@code authentication-for-players.enabled} false → {@code v4-messages.link.disabled}; already linked (own storage) →
 *       {@code messages.discord2fa-command.player-auth-already-enabled}; else {@link LinkRequests#create} and {@code v4-messages.link.code}. Allowed for
 *       LINK_REQUIRED players (the only command they may run).</li>
 *   <li>{@code unlink}: effective link from DiscordSRV only ({@code RecordCache.LinkSource.EXTERNAL}) →
 *       {@code v4-messages.link.unlink-external}; not linked → {@code messages.discord2fa-command.player-auth-already-disabled}; else
 *       {@link AuthService#requestUnlink}. {@code backup} needs a link and
 *       {@link AuthService#hasFreshChallenge} (else {@link AuthService#requestBackupConfirmation} asks Discord
 *       first; FIX security-backup-codes-mint-after-trust), then {@link AuthService#regenerateBackupCodes}.</li>
 *   <li>{@code add}: {@code DiscordIds.normalize} + {@code isValidSnowflake} ({@code messages.discord2fa-command.invalid-discord-id}) →
 *       {@link DiscordGateway#lookupUser}: {@code FOUND} → {@link AuthService#link}; {@code UNKNOWN_USER} →
 *       {@code messages.discord2fa-command.player-auth-discord-acc-not-found}; {@code BOT_UNAVAILABLE} → {@code v4-messages.admin.add-bot-unavailable};
 *       {@code ERROR} → {@code v4-messages.admin.add-error}; {@code INVALID_ID} → {@code messages.discord2fa-command.invalid-discord-id}.</li>
 *   <li>Offline targets (spec 5.5): online player first; else {@link Storage#findByName}; on a miss resolve the
 *       name with {@code scheduler.runAsync(() -> server.getOfflinePlayer(name))} (it may block on a Mojang
 *       lookup, so never on the server thread; this is the one Bukkit call allowed off the server thread, the
 *       same exception {@code LegacyImporter} makes), then {@code scheduler.runSync} and accept it only if
 *       {@code hasPlayedBefore()}. Continue on the server thread with {@link Scheduler#runSync} after every
 *       future; check the sender is still there.</li>
 *   <li>{@code remove} → {@link AuthService#unlink}; {@code list}/{@code info} read {@link Storage};
 *       {@code status} reads {@link RecordCache}; {@code release} → {@link AuthService#adminRelease};
 *       {@code reload} → {@code reloader.getAsBoolean()} ({@code messages.discord2fa-command.reload-success} / {@code v4-messages.general.reload-failed}).</li>
 *   <li>Tab completion: subcommands the sender may use; online player names for player arguments.</li>
 * </ul>
 *
 * <h2>Package D decisions</h2>
 * <ul>
 *   <li>The held check runs before everything else (permissions, help, argument parsing); the kind comes from
 *       {@link AuthService#heldKind} (added by I for D.md request R2): CHALLENGE → {@code messages.event-messages.command-use-message},
 *       LINK_REQUIRED → {@code v4-messages.link.blocked-command}, AWAITING_LOGIN_PLUGIN → no text. Nothing is executed.</li>
 *   <li>Player names are matched exactly ({@code getPlayerExact}); {@code getPlayer} would prefix-match and could
 *       pick the wrong player for {@code remove}/{@code release}.</li>
 *   <li>{@code backup <player>} is refused for the console with {@code v4-messages.backup.console-refused}: console output
 *       goes to the server log and backup codes must never be logged (spec 7).</li>
 *   <li>Usage lines come from {@code usage.*} (translated argument names, D.md request R5).</li>
 *   <li>{@code release} works for online players only (only they can be held).</li>
 *   <li>The link-code lifetime shown ({@code %minutes%}) is {@link LinkRequests#ttl()}, which is fixed at start-up
 *       (a reload does not change it).</li>
 *   <li>Messages and settings are read from their suppliers at the moment a text is sent (after every thread hop,
 *       and after {@code reload} so the answer is in the new language).</li>
 *   <li>Tab completion never returns null (Bukkit would then offer every online player name); non-admins and held
 *       players never get player names; names are filtered with {@code canSee} for player senders.</li>
 * </ul>
 */
public final class MainCommand implements TabExecutor, Listener {

    /** Permission for admin subcommands. */
    public static final String PERMISSION_ADMIN = "discord2fa.admin";
    /** Permission: must have a link (spec 5.1); A7.3: such a player is enrolled by an administrator. */
    static final String PERMISSION_REQUIRED = "discord2fa.required";

    /** Entries per page of {@code list}. */
    static final int PAGE_SIZE = 10;
    /** A5.2.2: second argument of {@code generateBackupCodes} that confirms replacing unused codes. */
    static final String CONFIRM = "confirm";
    /**
     * Follow-up 22 Nov: {@code generateBackupCodes confirm} counts only within this time after the same player was
     * shown the "you still have N unused codes" prompt.
     */
    static final long CONFIRM_WINDOW_MILLIS = 60_000L;
    /** Follow-up 22 Nov: content lines per help page (the header and the footer line come on top). */
    static final int HELP_PAGE_LINES = 9;
    /** Placeholder value standing for a link code while a line is split into copy parts (never shown). */
    private static final String CODE_MARK = "\uE000";
    /** Placeholder for the ready sentence {@code /link code:<code>} inside a line (never shown). */
    private static final String SENTENCE_MARK = "\uE001";

    /** A7.1.3: {@code addToVerifyList <player> code} issues a link code (type {@code @code} to search that name). */
    static final String CODE = "code";
    /** A7.1.2: marker the {@code [Select]} button appends to the id form (the list must still be live). */
    static final String PICK = "pick";
    /** A7.1.2: a pick list works this long. */
    static final long PICK_LIST_MILLIS = 60_000L;
    /** A7.1.2: per-admin pause between two searches. */
    static final long SEARCH_THROTTLE_MILLIS = 3_000L;

    /** Player subcommands offered by tab completion (v3 names first, A4 item 4). */
    static final List<String> PLAYER_SUBCOMMANDS = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList("enable", "disable", "backup", "status"));
    /** Admin subcommands offered by tab completion (v3 names first, then the v4 additions). */
    static final List<String> ADMIN_SUBCOMMANDS = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList("add", "remove", "list", "backup", "release", "reload", "info", "untrust",
                    "setup"));
    /**
     * A7 (owner): the long v3 names still complete once the sender starts typing them (offered after the short ones,
     * never for an empty argument).
     */
    static final List<String> LONG_SUBCOMMANDS = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList("addToVerifyList", "removeFromVerifyList", "verifyList", "generateBackupCodes",
                    "removeFromCheck", "reloadConfig"));
    /** Long names a player without {@code discord2fa.admin} may complete. */
    static final List<String> LONG_PLAYER_SUBCOMMANDS = java.util.Collections.singletonList("generateBackupCodes");
    /** Canonical (internal) subcommands whose first argument is a player name. */
    static final List<String> PLAYER_ARGUMENT = java.util.Collections.unmodifiableList(
            java.util.Arrays.asList("add", "remove", "info", "backup", "release", "untrust"));

    /**
     * Lower-cased Discord2FA 3 subcommands (legacy-v3 Discord2FACommand, the primary names since A4) and the v4
     * names, mapped to the internal name the dispatcher uses.
     */
    static final java.util.Map<String, String> SUBCOMMANDS;

    static {
        java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("addtoverifylist", "add");
        m.put("removefromverifylist", "remove");
        m.put("verifylist", "list");
        m.put("removefromcheck", "release");
        m.put("generatebackupcodes", "backup");
        m.put("reloadconfig", "reload");
        m.put("enable", "link");
        m.put("disable", "unlink");
        for (String v4 : java.util.Arrays.asList("add", "remove", "list", "release", "backup", "reload", "link",
                "unlink", "status", "info", "setup", "untrust", "help")) {
            m.put(v4, v4);
        }
        SUBCOMMANDS = java.util.Collections.unmodifiableMap(m);
    }

    /** @return the internal name of a typed subcommand (v3 or v4 spelling, any case), or the input lower-cased */
    static String canonical(String typed) {
        String lower = typed == null ? "" : typed.toLowerCase(Locale.ROOT);
        String c = SUBCOMMANDS.get(lower);
        return c == null ? lower : c;
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    private final Server server;
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final AuthService auth;
    private final Storage storage;
    private final DiscordGateway gateway;
    private final LinkRequests linkRequests;
    private final RecordCache records;
    private final Scheduler scheduler;
    private final BooleanSupplier reloader;
    private volatile SetupDiagnostics diagnostics;
    /** A5.1.6: what the last reload could not apply (Integration sets it); null = nothing known. */
    private volatile Supplier<List<String>> reloadReport;
    /** Follow-up 22 Nov: time source of the confirm window (tests pass a mutable clock). */
    private volatile Clock clock = Clock.systemUTC();
    /** Follow-up 22 Nov: when each player was last shown the replace-unused-codes prompt (memory only; quit clears). */
    private final java.util.Map<UUID, Long> confirmPrompts = new java.util.concurrent.ConcurrentHashMap<>();
    /** A7.1.2: the last pick list per admin (player UUID, or the console's name): target name, ids, time. */
    private final java.util.Map<Object, PickList> pickLists = new java.util.concurrent.ConcurrentHashMap<>();
    /** A7.1.2: when each admin last started a search. */
    private final java.util.Map<Object, Long> lastSearch = new java.util.concurrent.ConcurrentHashMap<>();
    /** 24 Nov: when a sender was last told "has never joined" about a name (sender key + name → millis). */
    private final java.util.Map<String, Long> neverJoinedTold = new java.util.concurrent.ConcurrentHashMap<>();
    /** The "has never joined" notice is not repeated to the same sender for the same name within this time. */
    static final long NEVER_JOINED_REPEAT_MILLIS = 5 * 60_000L;

    /** A7.1.2: a shown pick list. */
    static final class PickList {
        final String playerName;
        final java.util.Set<String> ids;
        final long shownAt;

        PickList(String playerName, java.util.Set<String> ids, long shownAt) {
            this.playerName = playerName;
            this.ids = ids;
            this.shownAt = shownAt;
        }
    }

    /**
     * @param server       server (player lookup)
     * @param settings     settings supplier
     * @param messages     messages supplier
     * @param auth         the flow
     * @param storage      storage (reads for list/info/offline lookup)
     * @param gateway      gateway (user lookup for add)
     * @param linkRequests pending link codes
     * @param records      cache (status)
     * @param scheduler    scheduler
     * @param reloader     reloads config and messages; returns false on failure (old snapshots stay)
     */
    public MainCommand(Server server, Supplier<Settings> settings, Supplier<Messages> messages, AuthService auth,
                       Storage storage, DiscordGateway gateway, LinkRequests linkRequests, RecordCache records,
                       Scheduler scheduler, BooleanSupplier reloader) {
        this.server = Objects.requireNonNull(server, "server");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.auth = Objects.requireNonNull(auth, "auth");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.linkRequests = Objects.requireNonNull(linkRequests, "linkRequests");
        this.records = Objects.requireNonNull(records, "records");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.reloader = Objects.requireNonNull(reloader, "reloader");
    }

    /**
     * Storage / hooks / proxy facts for {@code /discord2fa setup} (spec A3.6). Integration sets it after wiring;
     * without it the command shows the storage type from the settings and no hooks or proxy facts.
     *
     * @param diagnostics the provider, may be null
     */
    public void setDiagnostics(SetupDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
    }

    /**
     * Follow-up 22 Nov: the time source of the {@code generateBackupCodes confirm} window.
     *
     * @param clock the clock (null keeps the current one)
     */
    public void setClock(Clock clock) {
        if (clock != null) {
            this.clock = clock;
        }
    }

    /**
     * Follow-up 22 Nov: a pending replace-codes prompt ends with the connection. Registered as a Bukkit listener.
     *
     * @param event the quit
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        forgetPrompt(event.getPlayer().getUniqueId());
    }

    /** Drops the player's pending replace-codes prompt. */
    void forgetPrompt(UUID playerId) {
        if (playerId != null) {
            confirmPrompts.remove(playerId);
            pickLists.remove(playerId);
            lastSearch.remove(playerId);
            String prefix = playerId + "\n";
            neverJoinedTold.keySet().removeIf(k -> k.startsWith(prefix));
        }
    }

    /**
     * A5.1.6: the keys the last {@code reloadConfig} could not apply (they need a restart), for the in-game answer.
     *
     * @param report supplier of the list (read right after the reload), may be null
     */
    public void setReloadReport(Supplier<List<String>> report) {
        this.reloadReport = report;
    }

    // ------------------------------------------------------------------ command

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String[] a = args == null ? new String[0] : args;
        String sub = a.length == 0 ? "" : canonical(a[0]);
        ChatSpacing.begin(sender, "command"); // A6.1: the answer is one block
        if (blockedWhileHeld(sender, sub)) {
            return true;
        }
        String l = label == null || label.isEmpty() ? "discord2fa" : label;
        switch (sub) {
            case "":
            case "help":
                help(sender, a.length >= 2 ? a[1] : null); // follow-up 22 Nov: /discord2fa help [page]
                return true;
            case "link":
                link(sender);
                return true;
            case "unlink":
                unlink(sender);
                return true;
            case "status":
                status(sender);
                return true;
            case "backup":
                if (a.length >= 2 && !CONFIRM.equalsIgnoreCase(a[1])) {
                    if (admin(sender)) {
                        adminBackup(sender, a[1]);
                    }
                } else {
                    // A5.2.2: "generateBackupCodes confirm" replaces codes that are still unused
                    backup(sender, a.length >= 2);
                }
                return true;
            case "add":
                if (admin(sender)) {
                    if (a.length < 2) {
                        usage(sender, MessageKeys.USAGE_ADD, l);
                    } else if (a.length < 3) {
                        addPrompt(sender, a[1]); // A7.1.3: the bare form asks for the Discord name
                    } else if (a.length == 3 && CODE.equalsIgnoreCase(a[2])) {
                        addWithCode(sender, a[1]); // A5.2.1 / A7.1.3: an administrator's link code
                    } else if (idLike(a[2])) {
                        if (a.length >= 4 && PICK.equalsIgnoreCase(a[3])) {
                            addPicked(sender, a[1], DiscordIds.normalize(a[2])); // A7.1.2: [Select]
                        } else {
                            add(sender, a[1], a[2]); // v3 form, unchanged
                        }
                    } else {
                        // A7.1.2: a Discord name (display names may have spaces: the rest of the line)
                        addByName(sender, a[1], String.join(" ", java.util.Arrays.copyOfRange(a, 2, a.length)));
                    }
                }
                return true;
            case "remove":
                if (admin(sender)) {
                    if (a.length < 2) {
                        usage(sender, MessageKeys.USAGE_REMOVE, l);
                    } else {
                        // A7: the optional v3 <discord id> makes the removal conditional ([Undo])
                        remove(sender, a[1], a.length >= 3 ? DiscordIds.normalize(a[2]) : null);
                    }
                }
                return true;
            case "list":
                if (admin(sender)) {
                    list(sender, a.length >= 2 ? a[1] : null, l);
                }
                return true;
            case "info":
                if (admin(sender)) {
                    if (a.length < 2) {
                        usage(sender, MessageKeys.USAGE_INFO, l);
                    } else {
                        info(sender, a[1]);
                    }
                }
                return true;
            case "release":
                if (admin(sender)) {
                    if (a.length < 2) {
                        usage(sender, MessageKeys.USAGE_RELEASE, l);
                    } else {
                        release(sender, a[1]);
                    }
                }
                return true;
            case "untrust":
                if (admin(sender)) {
                    if (a.length < 2) {
                        usage(sender, MessageKeys.USAGE_UNTRUST, l);
                    } else {
                        untrust(sender, a[1]);
                    }
                }
                return true;
            case "setup":
                if (admin(sender)) {
                    setup(sender);
                }
                return true;
            case "reload":
                if (admin(sender)) {
                    reload(sender);
                }
                return true;
            default:
                messages.get().send(sender, MessageKeys.GENERAL_UNKNOWN_SUBCOMMAND, "label", l);
                return true;
        }
    }

    /**
     * The held-sender rule (see class doc). Returns true if the command must stop here.
     */
    private boolean blockedWhileHeld(CommandSender sender, String sub) {
        if (!(sender instanceof Player)) {
            return false;
        }
        UUID id = ((Player) sender).getUniqueId();
        if (!auth.isHeld(id)) {
            return false;
        }
        boolean awaitingLink = auth.isAwaitingLink(id);
        if (awaitingLink && sub.equals("link")) { // "link" or the v3 name "enable" (canonical)
            return false;
        }
        Messages m = messages.get();
        AuthSession.Kind kind = auth.heldKind(id).orElse(null);
        if (awaitingLink || kind == AuthSession.Kind.LINK_REQUIRED) {
            // A7.3 (LinkPolicy decision point a): required players are enrolled by an administrator
            m.send(sender, LinkPolicy.requiredMaySelfLink(settings.get().linking().selfService())
                    ? MessageKeys.LINK_BLOCKED_COMMAND : MessageKeys.LINK_BLOCKED_COMMAND_ADMIN);
        } else if (kind == AuthSession.Kind.CHALLENGE) {
            m.send(sender, MessageKeys.CHALLENGE_BLOCKED_COMMAND);
        } // AWAITING_LOGIN_PLUGIN (or a hold that just ended): no text, nothing runs
        return true;
    }

    private boolean admin(CommandSender sender) {
        if (sender.hasPermission(PERMISSION_ADMIN)) {
            return true;
        }
        messages.get().send(sender, MessageKeys.GENERAL_NO_PERMISSION);
        return false;
    }

    /** {@code v4-messages.general.usage} with the plain {@code usage.*} line for the alias the sender typed (D.md R5). */
    private void usage(CommandSender sender, String usageKey, String label) {
        Messages m = messages.get();
        m.send(sender, MessageKeys.GENERAL_USAGE, "usage", m.plain(usageKey, "label", label));
    }

    /**
     * A5.2.3: admins get the v3 "Bot status" line first. When the help text in config.yml is still a default (the
     * Discord2FA 3 text, or the Discord2FA 4 text before A5), the new grouped help with one line per command is shown
     * (clickable where the server can: run_command only for argument-less harmless commands, suggest_command for the
     * rest; always readable as text). A customised help text is shown as the owner wrote it, followed by one add-on
     * line that points to the new commands.
     *
     * <p>Follow-up 22 Nov: in game the grouped help comes in pages of at most {@value #HELP_PAGE_LINES} content lines
     * between a one-line header and a footer line; with more than one page the footer is a clickable "next/back" line
     * ({@code /discord2fa help <page>}). The bot status line comes with page 1 only. The console gets everything on
     * one page.
     *
     * @param pageArg the typed page number, or null
     */
    private void help(CommandSender sender, String pageArg) {
        Messages m = messages.get();
        boolean admin = sender.hasPermission(PERMISSION_ADMIN);
        int page = helpPage(pageArg);
        if (admin) {
            if (page == 1 || !(sender instanceof Player)) {
                m.send(sender, gateway.status().state() == GatewayStatus.State.ONLINE
                        ? MessageKeys.GENERAL_BOT_STATUS_CONNECTED : MessageKeys.GENERAL_BOT_STATUS_FAILED);
            }
            if (!isDefaultHelp(m.raw(MessageKeys.HELP_ADMIN), ADMIN_HELP_DEFAULTS)) {
                m.send(sender, MessageKeys.HELP_ADMIN);
                m.send(sender, MessageKeys.HELP_EXTRA_ADMIN);
                return;
            }
        } else if (sender instanceof Player) {
            if (!isDefaultHelp(m.raw(MessageKeys.HELP_PLAYER), PLAYER_HELP_DEFAULTS)) {
                m.send(sender, MessageKeys.HELP_PLAYER);
                m.send(sender, MessageKeys.HELP_EXTRA_PLAYER);
                return;
            }
        } else {
            return;
        }
        if (sender instanceof Player) {
            withOwnState((Player) sender, state -> groupedHelp(sender, admin, state, page));
        } else {
            groupedHelp(sender, true, null, 0);
        }
    }

    /** @return the page asked for (1 when absent or not a positive number; clamped later to the last page) */
    static int helpPage(String arg) {
        if (arg == null) {
            return 1;
        }
        try {
            return Math.max(1, Integer.parseInt(arg.trim()));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** One line of the grouped help: a message key and how it is clickable. */
    static final class HelpEntry {
        /** Plain text (headings, notes). */
        static final int TEXT = 0;
        /** run_command (argument-less, harmless). */
        static final int RUN = 1;
        /** suggest_command. */
        static final int SUGGEST = 2;

        final String key;
        final int kind;
        final String command;

        HelpEntry(String key, int kind, String command) {
            this.key = key;
            this.kind = kind;
            this.command = command;
        }

        static HelpEntry text(String key) {
            return new HelpEntry(key, TEXT, null);
        }

        static HelpEntry run(String key, String command) {
            return new HelpEntry(key, RUN, command);
        }

        static HelpEntry suggest(String key, String command) {
            return new HelpEntry(key, SUGGEST, command);
        }

        @Override
        public String toString() {
            return key;
        }
    }

    /**
     * The groups of the grouped help, each starting with its heading, ordered by how often they are needed (follow-up
     * 22 Nov: add/remove/list/info first). {@code own} is the player's own state, null for the console.
     */
    List<List<HelpEntry>> helpGroups(boolean admin, OwnState own) {
        boolean selfService = settings.get().linking().selfService();
        List<List<HelpEntry>> groups = new ArrayList<>();
        if (admin) {
            groups.add(java.util.Arrays.asList(HelpEntry.text(MessageKeys.HELP_GROUP_PLAYERS),
                    HelpEntry.suggest(MessageKeys.HELP_ADD, "/discord2fa add "),
                    HelpEntry.suggest(MessageKeys.HELP_REMOVE, "/discord2fa remove "),
                    HelpEntry.run(MessageKeys.HELP_LIST, "/discord2fa list"),
                    HelpEntry.suggest(MessageKeys.HELP_INFO, "/discord2fa info ")));
            groups.add(java.util.Arrays.asList(HelpEntry.text(MessageKeys.HELP_GROUP_LOGINS),
                    HelpEntry.suggest(MessageKeys.HELP_RELEASE, "/discord2fa release "),
                    HelpEntry.suggest(MessageKeys.HELP_UNTRUST, "/discord2fa untrust "),
                    HelpEntry.suggest(MessageKeys.HELP_BACKUP_OTHER, "/discord2fa backup ")));
            groups.add(java.util.Arrays.asList(HelpEntry.text(MessageKeys.HELP_GROUP_SERVER),
                    HelpEntry.run(MessageKeys.HELP_SETUP, "/discord2fa setup"),
                    HelpEntry.suggest(MessageKeys.HELP_RELOAD, "/discord2fa reload")));
        }
        if (own != null) {
            List<HelpEntry> you = new ArrayList<>();
            you.add(HelpEntry.text(MessageKeys.HELP_GROUP_YOU));
            if (!own.linked()) {
                if (selfService) {
                    you.add(HelpEntry.run(MessageKeys.HELP_ENABLE, "/discord2fa enable"));
                } else {
                    you.add(HelpEntry.text(MessageKeys.HELP_ENABLE_ADMIN)); // A5.1.6: never "enable" while it is off
                }
            } else {
                you.add(HelpEntry.run(MessageKeys.HELP_STATUS, "/discord2fa status"));
                you.add(HelpEntry.suggest(MessageKeys.HELP_BACKUP, "/discord2fa backup"));
                if (selfService && own.ownLinked()) {
                    you.add(HelpEntry.suggest(MessageKeys.HELP_DISABLE, "/discord2fa disable"));
                }
            }
            you.add(HelpEntry.suggest(MessageKeys.HELP_AUTH, "/auth "));
            groups.add(you);
        }
        return groups;
    }

    /**
     * Follow-up 22 Nov: packs the groups into pages of at most {@code max} chat lines (a message may have several
     * lines, an empty one none). A group that fits on the current page stays whole; otherwise it starts a new page;
     * a group longer than a page is split, and a page never ends with a heading.
     *
     * @return the pages (at least one, possibly empty)
     */
    static List<List<HelpEntry>> paginate(List<List<HelpEntry>> groups, Messages m, int max) {
        List<List<HelpEntry>> pages = new ArrayList<>();
        List<HelpEntry> page = new ArrayList<>();
        int used = 0;
        for (List<HelpEntry> group : groups) {
            int size = 0;
            for (HelpEntry e : group) {
                size += m.lines(e.key).size();
            }
            if (used > 0 && used + size > max) {
                pages.add(page);
                page = new ArrayList<>();
                used = 0;
            }
            for (int i = 0; i < group.size(); i++) {
                HelpEntry e = group.get(i);
                int n = m.lines(e.key).size();
                boolean heading = i == 0 && group.size() > 1;
                // split an oversized group; a heading never stays alone at the end of a page
                int need = heading ? n + m.lines(group.get(1).key).size() : n;
                if (used > 0 && used + need > max) {
                    pages.add(page);
                    page = new ArrayList<>();
                    used = 0;
                }
                page.add(e);
                used += n;
            }
        }
        pages.add(page);
        return pages;
    }

    /**
     * The grouped help (A5.2.3). {@code own} is the player's own state, null for the console; {@code page} 0 = all
     * on one page without a page footer (console).
     */
    private void groupedHelp(CommandSender sender, boolean admin, OwnState own, int page) {
        Messages m = messages.get();
        // A6 follow-up (22 Nov, evening): players who get clickable lines get a hint line under the page
        boolean hint = page > 0 && Clickable.canClick(sender);
        List<List<HelpEntry>> groups = helpGroups(admin, own);
        List<HelpEntry> shown = new ArrayList<>();
        int pages = 1;
        int current = 1;
        if (page <= 0) {
            for (List<HelpEntry> g : groups) {
                shown.addAll(g);
            }
        } else {
            List<List<HelpEntry>> all = paginate(groups, m, helpPageLines(m, hint));
            pages = all.size();
            current = Math.min(page, pages);
            shown = all.get(current - 1);
        }
        m.send(sender, MessageKeys.HELP_HEADER);
        for (HelpEntry e : shown) {
            if (e.kind == HelpEntry.TEXT) {
                m.send(sender, e.key);
            } else {
                helpLine(sender, e.key, e.kind == HelpEntry.RUN, e.command);
            }
        }
        if (pages > 1) {
            helpNav(sender, current, pages);
        } else {
            m.send(sender, MessageKeys.HELP_FOOTER);
        }
        if (hint) {
            m.send(sender, MessageKeys.HELP_CLICK_HINT);
        }
    }

    /**
     * A6 follow-up (22 Nov, evening): content lines of a help page: {@value #HELP_PAGE_LINES}, less the lines of the
     * click hint when it is shown (the page as a whole keeps its height).
     */
    static int helpPageLines(Messages m, boolean hint) {
        return hint ? Math.max(1, HELP_PAGE_LINES - m.lines(MessageKeys.HELP_CLICK_HINT).size()) : HELP_PAGE_LINES;
    }

    /**
     * Follow-up 22 Nov: the footer of a help page when there are several: "Page 1/2" plus a clickable
     * back/next part ({@code run_command /discord2fa help <n>}); the text shows the command, so it is also the hint
     * where clicks are unavailable.
     */
    private void helpNav(CommandSender sender, int page, int pages) {
        Messages m = messages.get();
        Clickable.Part[][] forms = helpNavParts(m, page, pages);
        // A6.2: players who can click get "Page 1/2 [Next page]"; everyone else the line that names the command
        Clickable.sendStyled(sender, legacy(forms[0]), forms[1]);
    }

    /** @return the plain text of parts (colour codes as given) */
    private static String legacy(Clickable.Part[] parts) {
        StringBuilder sb = new StringBuilder();
        for (Clickable.Part p : parts) {
            sb.append(p.text());
        }
        return sb.toString();
    }

    /**
     * A6.2: the two forms of a page footer: [0] the plain line ("Page 1/2 Next: /discord2fa help 2", the A5 text,
     * also what a player without clicks reads), [1] the clickable line ("Page 1/2 [Previous page] [Next page]",
     * buttons running {@code /discord2fa help <n>}).
     */
    static Clickable.Part[][] helpNavParts(Messages m, int page, int pages) {
        String pageText = m.get(MessageKeys.HELP_PAGE, "page", String.valueOf(page), "pages", String.valueOf(pages));
        List<Clickable.Part> plain = new ArrayList<>();
        plain.add(Clickable.Part.text(pageText));
        if (page > 1) {
            plain.add(Clickable.Part.text(" "));
            plain.add(Clickable.Part.text(m.get(MessageKeys.HELP_PREVIOUS, "page", String.valueOf(page - 1))));
        }
        if (page < pages) {
            plain.add(Clickable.Part.text(" "));
            plain.add(Clickable.Part.text(m.get(MessageKeys.HELP_NEXT, "page", String.valueOf(page + 1))));
        }
        Clickable.Part[] buttons = pageButtons(m, page, pages, "/discord2fa help ");
        Clickable.Part[] click = ChatStyle.withButtons(new Clickable.Part[] {Clickable.Part.text(pageText)}, buttons);
        return new Clickable.Part[][] {plain.toArray(new Clickable.Part[0]), click};
    }

    /** A6.2: [Previous page] / [Next page] buttons running {@code commandPrefix + n} (harmless, read-only). */
    static Clickable.Part[] pageButtons(Messages m, int page, int pages, String commandPrefix) {
        List<Clickable.Part> out = new ArrayList<>();
        if (page > 1) {
            out.add(ChatStyle.button(m, MessageKeys.BUTTON_PREVIOUS_PAGE,
                    m.get(MessageKeys.BUTTON_PAGE_HOVER, "page", String.valueOf(page - 1))).run(commandPrefix + (page - 1)));
        }
        if (page < pages) {
            out.add(ChatStyle.button(m, MessageKeys.BUTTON_NEXT_PAGE,
                    m.get(MessageKeys.BUTTON_PAGE_HOVER, "page", String.valueOf(page + 1))).run(commandPrefix + (page + 1)));
        }
        return out.toArray(new Clickable.Part[0]);
    }

    /**
     * One help line: the command part in the command style and clickable (run = harmless, argument-less; else
     * suggest), with the plain line as the fallback (A6.2).
     */
    private void helpLine(CommandSender sender, String key, boolean run, String command) {
        Messages m = messages.get();
        for (String line : m.lines(key)) {
            Clickable.sendStyled(sender, line, helpLineParts(m, line, run, command));
        }
    }

    /**
     * A6.2: the clickable form of a help line: the command as shown (from the command's start up to the " - "
     * before the description) in {@code style.command}, the description as it is. A customised line without the
     * command is clickable as a whole, as in A5.
     */
    static Clickable.Part[] helpLineParts(Messages m, String line, boolean run, String command) {
        String hover = m.get(run ? MessageKeys.HELP_HOVER_RUN : MessageKeys.HELP_HOVER_SUGGEST);
        java.util.regex.Pattern visible = java.util.regex.Pattern.compile(
                java.util.regex.Pattern.quote(command.trim()) + "(?:(?!\\s-\\s)[^\u00A7])*");
        ChatStyle.Rule rule = new ChatStyle.Rule(visible, command, run, hover);
        if (!visible.matcher(line).find()) {
            Clickable.Part part = Clickable.Part.text(line).hover(hover);
            return new Clickable.Part[] {run ? part.run(command) : part.suggest(command)};
        }
        // A6 follow-up (22 Nov, evening): a help line is a list entry: style.command-list (white, no underline)
        return ChatStyle.commandParts(m, line, java.util.Collections.singletonList(rule), MessageKeys.STYLE_COMMAND_LIST);
    }

    /** Whitespace-insensitive form of a help text, for the "still the default" test. */
    static String normalizeHelp(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").trim();
    }

    /** @return true if {@code raw} is one of the default help texts (whitespace and line wrapping ignored) */
    static boolean isDefaultHelp(String raw, List<String> defaults) {
        String n = normalizeHelp(raw);
        for (String d : defaults) {
            if (normalizeHelp(d).equals(n)) {
                return true;
            }
        }
        return false;
    }

    private static final String HELP_TOP = "&8&m-------------------- %nl% &6&lDiscord2FA&8&l -&f&l Help %nl% %nl%"
            + " &6Commands: %nl% ";
    private static final String HELP_BOTTOM = " %nl% %nl% &8&m--------------------";
    private static final String V3_ADMIN_LINES = "&f/discord2fa enable %nl% &f/discord2fa disable %nl%"
            + " &f/discord2fa addToVerifyList <player> <discord id> %nl%"
            + " &f/discord2fa removeFromVerifyList <player> <discord id> %nl% &f/discord2fa verifyList %nl%"
            + " &f/discord2fa removeFromCheck <player> %nl% &f/discord2fa generateBackupCodes <player> %nl%"
            + " &f/discord2fa reloadConfig";

    /** {@code messages.discord2fa-command.help-message} as Discord2FA 3.5 and Discord2FA 4 (before A5) shipped it. */
    static final List<String> ADMIN_HELP_DEFAULTS = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
            HELP_TOP + V3_ADMIN_LINES + HELP_BOTTOM,
            HELP_TOP + V3_ADMIN_LINES + " %nl% &f/discord2fa status %nl% &f/discord2fa info <player> %nl%"
                    + " &f/discord2fa untrust <player> %nl% &f/discord2fa setup" + HELP_BOTTOM));
    /** {@code v4-messages.general.player-help-message} as Discord2FA 4 (before A5) shipped it. */
    static final List<String> PLAYER_HELP_DEFAULTS = java.util.Collections.singletonList(
            HELP_TOP + "&f/discord2fa enable %nl% &f/discord2fa disable %nl% &f/discord2fa generateBackupCodes %nl%"
                    + " &f/discord2fa status %nl% &f/auth <code>" + HELP_BOTTOM);

    /** @return the player, or null after telling a non-player sender that the command is for players */
    private Player playerOnly(CommandSender sender) {
        if (sender instanceof Player) {
            return (Player) sender;
        }
        messages.get().send(sender, MessageKeys.GENERAL_PLAYER_ONLY);
        return null;
    }

    // ------------------------------------------------------------------ player subcommands

    private void link(CommandSender sender) {
        Player p = playerOnly(sender);
        if (p == null) {
            return;
        }
        if (!settings.get().linking().selfService()) {
            messages.get().send(p, MessageKeys.LINK_DISABLED);
            messages.get().send(p, MessageKeys.LINK_DISABLED_HINT); // A5.1.6: who can do it instead
            return;
        }
        withOwnState(p, state -> {
            if (state.ownLinked()) {
                messages.get().send(p, MessageKeys.LINK_ALREADY_LINKED);
                return;
            }
            if (p.hasPermission(PERMISSION_REQUIRED) && LinkPolicy.requiredPlayersEnrolledByAdmin()) {
                // A7.3 (decision point a): no trust on first use for staff; an administrator adds them
                messages.get().send(p, MessageKeys.LINK_REQUIRED_STAFF);
                return;
            }
            String blocked = auth.selfLinkBlock(p.getUniqueId());
            if (blocked != null) {
                // A7.4 (F1) / A7.6 row 4: never in a window in which DiscordSRV could not be checked, never over a
                // DiscordSRV link
                messages.get().send(p, state.externalId != null ? MessageKeys.LINK_EXTERNAL_ACTIVE
                        : MessageKeys.LINK_DISCORDSRV_UNCHECKED);
                return;
            }
            LinkRequests.Request req = linkRequests.create(p.getUniqueId(), p.getName());
            long minutes = Math.max(1, (linkRequests.ttl().toMillis() + 59_999L) / 60_000L);
            // follow-up 22 Nov: the code (and the /link sentence) click-to-copy where the client can copy
            sendCodeMessage(p, MessageKeys.LINK_CODE, null, LinkRequests.display(req), "minutes",
                    String.valueOf(minutes));
            // FIX ux-config-docs-link-required-dead-end: the code stays valid and works once the bot is back
            if (gateway.status().state() != GatewayStatus.State.ONLINE) {
                messages.get().send(p, MessageKeys.LINK_BOT_OFFLINE);
            }
        });
    }

    private void unlink(CommandSender sender) {
        Player p = playerOnly(sender);
        if (p == null) {
            return;
        }
        // v3: "disable" needs authentication-for-players.enabled like "enable" (admins manage links otherwise)
        if (!settings.get().linking().selfService()) {
            messages.get().send(p, MessageKeys.LINK_DISABLED);
            messages.get().send(p, MessageKeys.LINK_DISABLED_HINT);
            return;
        }
        withOwnState(p, state -> {
            if (state.ownLinked()) {
                auth.requestUnlink(p);
            } else if (state.externalId != null) {
                messages.get().send(p, MessageKeys.LINK_UNLINK_EXTERNAL);
            } else {
                messages.get().send(p, MessageKeys.LINK_NOT_LINKED);
            }
        });
    }

    private void backup(CommandSender sender, boolean confirmed) {
        Player p = playerOnly(sender);
        if (p == null) {
            return;
        }
        withOwnState(p, state -> {
            if (!state.linked()) {
                messages.get().send(p, MessageKeys.BACKUP_NOT_LINKED);
                return;
            }
            int unused = state.record == null ? 0 : state.record.backupHashes().size();
            // follow-up 22 Nov: "confirm" counts only right after this player was shown the prompt (60 s, one use)
            boolean prompted = takePrompt(p.getUniqueId());
            if (unused > 0 && !(confirmed && prompted)) {
                // A5.2.2: unused codes are never replaced by accident
                confirmPrompts.put(p.getUniqueId(), clock.millis());
                // A6.2: [Replace codes] runs the confirm command (still only valid within 60 s of this prompt)
                Messages m = messages.get();
                ChatStyle.sendPrompt(p, m, MessageKeys.BACKUP_CONFIRM_REPLACE, MessageKeys.BACKUP_CONFIRM_REPLACE_CLICK,
                        new Clickable.Part[] {ChatStyle.button(m, MessageKeys.BUTTON_REPLACE_CODES,
                                m.get(MessageKeys.BUTTON_REPLACE_CODES_HOVER))
                                .run("/discord2fa backup " + CONFIRM)},
                        "count", String.valueOf(unused));
                return;
            }
            // FIX security-backup-codes-mint-after-trust: only a fresh approval in this connection (button, code,
            // backup code, self-link) creates codes at once; otherwise (trusted IP, admin release, bypass) the linked
            // Discord account confirms first. Overrides spec 5.6 "verified this session" / F.md decision 8.
            String discordId = state.ownLinked() ? state.record.discordId() : state.externalId;
            if (!auth.hasFreshChallenge(p.getUniqueId())) {
                auth.requestBackupConfirmation(p, () -> showNewBackupCodes(p, discordId));
                return;
            }
            showNewBackupCodes(p, discordId);
        });
    }

    /** @return true if the player was shown the replace prompt within {@link #CONFIRM_WINDOW_MILLIS}; consumes it */
    private boolean takePrompt(UUID playerId) {
        Long shown = confirmPrompts.remove(playerId);
        if (shown == null) {
            return false;
        }
        long age = clock.millis() - shown;
        return age >= 0 && age <= CONFIRM_WINDOW_MILLIS;
    }

    private void showNewBackupCodes(Player p, String discordId) {
        then(auth.regenerateBackupCodes(p.getUniqueId(), p.getName()), p, MessageKeys.GENERAL_STORAGE_ERROR,
                (codes, m) -> {
                    m.send(p, MessageKeys.BACKUP_HEADER);
                    sendCodeLines(p, codes, m);
                    m.send(p, MessageKeys.BACKUP_FOOTER);
                    sendCopyToDiscord(p, discordId, p.getName(), codes, p, MessageKeys.BACKUP_SENT_TO_DISCORD);
                });
    }

    /**
     * A5.2.2: one line per code; click-to-copy only where the server has it and the client is known to be 1.16+
     * (otherwise bold text, never suggest_command: a suggested code is one Enter away from public chat).
     */
    private void sendCodeLines(Player p, List<String> codes, Messages m) {
        boolean copy = Clickable.canCopy(p);
        for (String code : codes) {
            for (Clickable.Part[] parts : secretParts(m, MessageKeys.BACKUP_LINE, code, copy, true)) {
                sendParts(p, parts);
            }
        }
    }

    /** A line of parts: plain when nothing in it is clickable, else through {@link Clickable} (spacing either way). */
    private static void sendParts(CommandSender to, Clickable.Part[] parts) {
        if (parts.length == 1 && parts[0].clickKind() == null) {
            ChatSpacing.sendLine(to, parts[0].text());
        } else {
            Clickable.send(to, parts);
        }
    }

    /**
     * A6.2: the lines of a message that shows a secret ({@code %code%}). Where copy works ({@code copy}): the code in
     * {@code style.secret}, click-to-copy, and a {@code [Copy]} button at the end of the first line that shows a code
     * or the sentence (once per message) when {@code button}; a {@code /link code:<code>} sentence in the text copies that sentence. Otherwise the
     * plain lines exactly as rendered. Never suggest_command.
     *
     * @return one array of parts per chat line
     */
    static List<Clickable.Part[]> secretParts(Messages m, String key, String code, boolean copy, boolean button,
                                              String... more) {
        List<Clickable.Part[]> lines = codeMessageParts(m, key, code, copy, more);
        if (!copy) {
            return lines;
        }
        String hover = m.get(MessageKeys.BACKUP_COPY_HOVER);
        String sentence = "/link code:" + code;
        boolean buttonDone = !button;
        List<Clickable.Part[]> out = new ArrayList<>();
        for (Clickable.Part[] line : lines) {
            List<Clickable.Part> parts = new ArrayList<>();
            String copyOfLine = null;
            for (Clickable.Part part : line) {
                if ("copy".equals(part.clickKind()) && code.equals(part.clickValue())) {
                    parts.add(Clickable.Part.text(ChatStyle.secret(m, code)).copy(code).hover(hover));
                    parts.add(Clickable.Part.text(org.bukkit.ChatColor.RESET.toString()));
                    copyOfLine = copyOfLine == null ? code : copyOfLine;
                } else if ("copy".equals(part.clickKind()) && sentence.equals(part.clickValue())) {
                    parts.add(part);
                    copyOfLine = copyOfLine == null ? sentence : copyOfLine;
                } else {
                    parts.add(part);
                }
            }
            if (!buttonDone && copyOfLine != null) {
                // the [Copy] button closes the line that shows the secret (never in the middle of a sentence)
                parts.add(ChatStyle.gap());
                parts.add(ChatStyle.button(m, MessageKeys.BUTTON_COPY, hover).copy(copyOfLine));
                buttonDone = true;
            }
            out.add(parts.toArray(new Clickable.Part[0]));
        }
        return out;
    }

    /**
     * Follow-up 22 Nov: sends a message that shows a link code. Where {@link Clickable#canCopy} is true the code is a
     * click-to-copy part (and a {@code /link code:<code>} sentence in the text copies that whole sentence); otherwise
     * the plain line (the bold code from the text). Never suggest_command.
     */
    private void sendCodeMessage(Player p, String key, String clickKey, String code, String... more) {
        boolean copy = Clickable.canCopy(p);
        for (Clickable.Part[] parts : secretParts(messages.get(), copy && clickKey != null ? clickKey : key, code, copy,
                true, more)) {
            sendParts(p, parts);
        }
    }

    /**
     * @param copy whether copy parts may be made (the recipient's {@link Clickable#canCopy})
     * @param more further placeholders (name, value, ...)
     * @return one array of parts per chat line of {@code key} with {@code %code%} = {@code code}
     */
    static List<Clickable.Part[]> codeMessageParts(Messages m, String key, String code, boolean copy,
                                                   String... more) {
        String[] placeholders = new String[more.length + 2];
        placeholders[0] = "code";
        placeholders[1] = CODE_MARK;
        System.arraycopy(more, 0, placeholders, 2, more.length);
        String sentence = "/link code:" + code;
        java.util.Map<String, String> marks = new java.util.LinkedHashMap<>();
        marks.put(SENTENCE_MARK, sentence);
        marks.put(CODE_MARK, code);
        List<Clickable.Part[]> out = new ArrayList<>();
        for (String raw : m.lines(key, placeholders)) {
            String line = raw.replace("/link code:" + CODE_MARK, SENTENCE_MARK);
            if (!copy || (!line.contains(CODE_MARK) && !line.contains(SENTENCE_MARK))) {
                out.add(new Clickable.Part[] {Clickable.Part.text(Clickable.replaceMarked(line, marks))});
            } else {
                out.add(Clickable.copyMarked(line, marks, m.get(MessageKeys.BACKUP_COPY_HOVER)));
            }
        }
        return out;
    }

    /**
     * A5.2.2: a copy of the new codes to the player's own Discord DMs; {@code tellKey} goes to {@code tell} when it
     * was delivered. Nothing is said when it was not (the codes were shown in game).
     */
    private void sendCopyToDiscord(Player owner, String discordId, String name, List<String> codes,
                                   CommandSender tell, String tellKey) {
        CompletableFuture<DeliveryResult> sent;
        try {
            sent = auth.sendBackupCodesToDiscord(discordId, name, codes);
        } catch (RuntimeException e) {
            sent = null;
        }
        if (sent == null) {
            return;
        }
        sent.whenComplete((r, error) -> scheduler.runSync(() -> {
            if (error == null && r != null && r.isSuccess() && tell != null && alive(tell)) {
                ChatSpacing.begin(tell);
                messages.get().send(tell, tellKey, "player", name);
            }
        }));
    }

    private void status(CommandSender sender) {
        Player p = playerOnly(sender);
        if (p == null) {
            return;
        }
        withOwnState(p, state -> {
            Messages m = messages.get();
            m.send(p, MessageKeys.STATUS_HEADER);
            if (state.ownLinked()) {
                m.send(p, MessageKeys.STATUS_LINKED, "discord", shownDiscord(state.record)); // A7.1.5
            } else if (state.externalId != null) {
                m.send(p, MessageKeys.STATUS_LINKED_DISCORDSRV, "discord", state.externalId);
            } else {
                // A5.1.6: "type /discord2fa enable" only while self-service is on
                // A6.2: "/discord2fa enable" clickable where the player can click
                ChatStyle.sendLines(p, m, m.lines(settings.get().linking().selfService() ? MessageKeys.STATUS_NOT_LINKED
                        : MessageKeys.STATUS_NOT_LINKED_ADMIN), java.util.Collections.singletonList(
                        new ChatStyle.Rule(java.util.regex.Pattern.compile("/discord2fa enable"), "/discord2fa enable",
                                true, m.get(MessageKeys.HELP_HOVER_RUN))));
                return;
            }
            String until = trustedUntil(state.record);
            if (until != null) {
                m.send(p, MessageKeys.STATUS_TRUSTED_IP, "until", until);
            } else {
                m.send(p, MessageKeys.STATUS_NO_TRUSTED_IP);
            }
            int left = state.record == null ? 0 : state.record.backupHashes().size();
            if (left == 0) {
                // A6.2: the follow-up command as a button where the player can click
                ChatStyle.sendPrompt(p, m, MessageKeys.STATUS_BACKUP_CODES, MessageKeys.STATUS_BACKUP_CODES,
                        new Clickable.Part[] {AuthService.getBackupCodesButton(m)}, "count", "0");
            } else {
                m.send(p, MessageKeys.STATUS_BACKUP_CODES, "count", String.valueOf(left));
            }
        });
    }

    /** A player's own link state (record from the cache, or from storage when the cache has none). */
    static final class OwnState {
        final PlayerRecord record;
        final String externalId;

        OwnState(PlayerRecord record, String externalId) {
            this.record = record;
            this.externalId = externalId;
        }

        boolean ownLinked() {
            return record != null && record.isLinked();
        }

        boolean linked() {
            return ownLinked() || externalId != null;
        }
    }

    /**
     * Runs {@code then} on the server thread with the player's own state: the pre-login cache entry when present
     * (AuthService mirrors every write into it), else {@link Storage#load}. The player must still be online.
     */
    private void withOwnState(Player p, Consumer<OwnState> then) {
        Optional<RecordCache.Entry> entry = records.get(p.getUniqueId());
        if (entry.isPresent() && !entry.get().failedOpen()) {
            RecordCache.Entry e = entry.get();
            then.accept(new OwnState(e.storedRecord().orElse(null), e.externalDiscordId()));
            return;
        }
        then(storage.load(p.getUniqueId()), p, MessageKeys.GENERAL_STORAGE_ERROR,
                (rec, m) -> then.accept(new OwnState(rec.orElse(null), null)));
    }

    // ------------------------------------------------------------------ admin subcommands

    /** A resolved admin target. {@code record} may be null (known player without data). */
    static final class Target {
        final UUID uuid;
        final String name;
        final PlayerRecord record;

        Target(UUID uuid, String name, PlayerRecord record) {
            this.uuid = uuid;
            this.name = name;
            this.record = record;
        }
    }

    private void add(CommandSender sender, String name, String rawId) {
        String id = DiscordIds.normalize(rawId);
        if (id == null || !DiscordIds.isValidSnowflake(id)) {
            messages.get().send(sender, MessageKeys.ADMIN_ADD_INVALID_ID, "id", rawId);
            messages.get().send(sender, MessageKeys.ADMIN_INVALID_ID_HINT); // A5.2.1: how to copy an ID
            return;
        }
        resolveTarget(sender, name, false, true, target -> linkById(sender, target, id),
                n -> "/discord2fa add " + n + " " + id);
    }

    /**
     * A7.1.2: whether the third argument is a Discord id (or a pasted mention) rather than a name: digits only after
     * unwrapping a mention, and either a mention or at least 15 digits (Discord ids have 17-20; a shorter number is
     * searched as a name, a name of 15+ digits only cannot be searched, the id form is used).
     */
    static boolean idLike(String raw) {
        if (raw == null) {
            return false;
        }
        String n = DiscordIds.normalize(raw);
        if (n.isEmpty()) {
            return false;
        }
        for (int i = 0; i < n.length(); i++) {
            if (n.charAt(i) < '0' || n.charAt(i) > '9') {
                return false;
            }
        }
        return raw.trim().startsWith("<@") || n.length() >= 15;
    }

    /**
     * The id form after the target is resolved (v3 {@code <player> <id>}, an exact name match, {@code [Select]}):
     * the user must exist, then {@link AuthService#adminLink} sends the informative DM (with {@code [This isn't me]})
     * and links only when it was delivered. The admin sees the v3 success text, then the Discord account with
     * {@code [Undo]}, what it replaced and whom else it approves (A7.1.4).
     */
    private void linkById(CommandSender sender, Target target, String id) {
        messages.get().send(sender, MessageKeys.ADMIN_ADD_CHECKING);
        String[] lookupError = {MessageKeys.ADMIN_ADD_ERROR, "id", id};
        then(gateway.lookupUser(id), sender, lookupError, (lookup, m) -> {
            UserLookup.Status status = lookup == null ? UserLookup.Status.ERROR : lookup.status();
            switch (status) {
                case FOUND:
                    String username = SafeText.username(lookup.userName());
                    String discordName = username.isEmpty() ? id : username;
                    auth.rememberDiscordName(id, username);
                    then(auth.adminLink(target.uuid, target.name, id, username, sender), sender,
                            MessageKeys.GENERAL_STORAGE_ERROR, (result, m1) -> {
                                if (result == null || result.failure != null) {
                                    DeliveryResult r = result == null ? DeliveryResult.ERROR : result.failure;
                                    m1.send(sender, MessageKeys.ADMIN_ADD_DM_FAILED, "player", target.name,
                                            "discord_name", discordName, "reason", m1.plain(MessageKeys.reasonFor(r)));
                                    return;
                                }
                                linkedAnswer(sender, m1, target.name, id, discordName, result.outcome);
                            });
                    break;
                case UNKNOWN_USER:
                    m.send(sender, MessageKeys.ADMIN_ADD_UNKNOWN_USER, "id", id);
                    break;
                case BOT_UNAVAILABLE:
                    m.send(sender, MessageKeys.ADMIN_ADD_BOT_UNAVAILABLE, "id", id);
                    break;
                case INVALID_ID:
                    m.send(sender, MessageKeys.ADMIN_ADD_INVALID_ID, "id", id);
                    break;
                default:
                    m.send(sender, MessageKeys.ADMIN_ADD_ERROR, "id", id);
            }
        });
    }

    /** A7.1.4: the acting admin's answer after a link. */
    private void linkedAnswer(CommandSender sender, Messages m, String player, String id, String discordName,
                              AuthService.LinkOutcome outcome) {
        m.send(sender, MessageKeys.ADMIN_ADD_SUCCESS, "player", player, "discord_name", discordName, "discord", id);
        Clickable.Part undo = Clickable.canClick(sender) ? AuthService.undoButton(m, player, id) : null;
        List<String> lines = linkedLines(m, discordName, id, undo);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (undo != null && i == lines.size() - 1) {
                Clickable.sendStyled(sender, line, Clickable.Part.text(line), ChatStyle.gap(), undo);
            } else {
                ChatSpacing.sendLine(sender, line);
            }
        }
        if (outcome != null && outcome.previousId != null) {
            m.send(sender, MessageKeys.ADMIN_LINKED_REPLACED, "discord_name",
                    outcome.previousName != null ? outcome.previousName : auth.discordNameOf(outcome.previousId));
        }
        if (outcome != null && !outcome.others.isEmpty()) {
            m.send(sender, MessageKeys.ADMIN_LINKED_OTHERS, "list", String.join(", ", outcome.others));
        }
    }

    /** Keep a trailing account ID with [Undo] when a long username uses the available chat width. */
    static List<String> linkedLines(Messages m, String discordName, String id, Clickable.Part undo) {
        String detail = discordName.equals(id) ? "" : " (" + id + ")";
        List<String> lines = m.lines(MessageKeys.ADMIN_LINKED, "discord_name", discordName, "text", detail);
        // Respect custom line breaks and layouts that put the ID elsewhere or omit it.
        if (undo == null || detail.isEmpty() || lines.size() != 1
                || !m.raw(MessageKeys.ADMIN_LINKED).endsWith("%discord_name%%text%")) {
            return lines;
        }
        String line = lines.get(0);
        if (ChatWidth.of(line) + ChatWidth.of(" " + undo.text()) <= ChatWidth.CHAT) {
            return lines;
        }
        String name = line.substring(0, line.length() - detail.length());
        return java.util.Arrays.asList(name, org.bukkit.ChatColor.getLastColors(name) + detail.trim());
    }

    /** A7.1.3: {@code addToVerifyList <player>} alone: what to type (clickable: the command pre-filled). */
    private void addPrompt(CommandSender sender, String name) {
        Messages m = messages.get();
        if (!plausibleName(name)) {
            m.send(sender, MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", name);
            return;
        }
        if (!Clickable.canClick(sender)) {
            m.send(sender, MessageKeys.ADMIN_ADD_PROMPT, "player", name);
            return;
        }
        String line = m.get(MessageKeys.ADMIN_ADD_PROMPT_CLICK, "player", name);
        if (line.isEmpty()) {
            m.send(sender, MessageKeys.ADMIN_ADD_PROMPT, "player", name);
            return;
        }
        Clickable.Part head = Clickable.Part.text(line).suggest("/discord2fa add " + name + " ")
                .hover(m.get(MessageKeys.BUTTON_SEARCH_HOVER));
        Clickable.sendStyled(sender, m.get(MessageKeys.ADMIN_ADD_PROMPT, "player", name),
                ChatStyle.withButtons(new Clickable.Part[] {head}, linkCodeButton(m, name)));
    }

    /** A7.1: {@code [Link code instead]}: runs {@code addToVerifyList <player> code}. */
    static Clickable.Part linkCodeButton(Messages m, String name) {
        return ChatStyle.button(m, MessageKeys.BUTTON_LINK_CODE, m.get(MessageKeys.BUTTON_LINK_CODE_HOVER, "player",
                name)).run("/discord2fa add " + name + " " + CODE);
    }

    /** @return the key under which an admin's pick list and throttle are kept */
    /**
     * 24 Nov: the "has never joined" notice once per sender and name, not before every search and again on
     * {@code [Select]} (a search, a second search and the pick are one enrolment).
     */
    private void neverJoined(CommandSender sender, String key, String name) {
        String id = senderKey(sender) + "\n" + name; // exact spelling: in offline mode another case is another account
        long now = clock.millis();
        Long told = neverJoinedTold.get(id);
        if (told != null && now - told >= 0 && now - told < NEVER_JOINED_REPEAT_MILLIS) {
            return;
        }
        if (neverJoinedTold.size() > 1_000) {
            neverJoinedTold.clear();
        }
        neverJoinedTold.put(id, now);
        messages.get().send(sender, key, "player", name);
    }

    private static Object senderKey(CommandSender sender) {
        return sender instanceof Player ? ((Player) sender).getUniqueId() : "console:" + sender.getName();
    }

    /**
     * A7.1.2: {@code addToVerifyList <player> <discord name>}: searches every server the bot is in (async), links
     * at once when exactly one member's username is the text, else shows a pick list (60 s).
     */
    private void addByName(CommandSender sender, String name, String typed) {
        Messages m = messages.get();
        String query = MemberPick.query(typed);
        if (query == null) {
            m.send(sender, MessageKeys.ADMIN_SEARCH_TOO_SHORT);
            return;
        }
        Object key = senderKey(sender);
        long now = clock.millis();
        Long last = lastSearch.get(key);
        if (last != null && now - last >= 0 && now - last < SEARCH_THROTTLE_MILLIS) {
            m.send(sender, MessageKeys.ADMIN_SEARCH_THROTTLED);
            return;
        }
        resolveTarget(sender, name, false, true, target -> {
            Messages m0 = messages.get();
            if (gateway.status().state() != GatewayStatus.State.ONLINE) {
                m0.send(sender, MessageKeys.ADMIN_SEARCH_BOT_OFFLINE, "player", target.name);
                return;
            }
            lastSearch.put(key, clock.millis());
            m0.send(sender, MessageKeys.ADMIN_SEARCHING, "query", SafeText.clean(query));
            then(gateway.searchMembers(query, MemberPick.SEARCH_LIMIT), sender, MessageKeys.ADMIN_SEARCH_ERROR,
                    (found, m1) -> searched(sender, target, query, found, m1));
        }, n -> "/discord2fa add " + n + " " + query);
    }

    /** Server thread: the answer of a search. */
    private void searched(CommandSender sender, Target target, String query, MemberSearch found, Messages m) {
        MemberSearch.Status status = found == null ? MemberSearch.Status.ERROR : found.status();
        switch (status) {
            case OK:
                break;
            case BOT_UNAVAILABLE:
                m.send(sender, MessageKeys.ADMIN_SEARCH_BOT_OFFLINE, "player", target.name);
                return;
            case NO_SERVERS:
                m.send(sender, MessageKeys.ADMIN_SEARCH_NO_SERVERS);
                return;
            case SLOW:
                m.send(sender, MessageKeys.ADMIN_SEARCH_SLOW);
                return;
            default:
                m.send(sender, MessageKeys.ADMIN_SEARCH_ERROR);
                return;
        }
        MemberPick.Result r = MemberPick.rank(found.members(), query, clock.millis());
        if (r.exact() != null) {
            auth.rememberDiscordName(r.exact().userId(), r.exact().username());
            linkById(sender, target, r.exact().userId()); // the unique username: as with an id
            return;
        }
        if (r.shown().isEmpty()) {
            ChatStyle.sendWithButtons(sender, m, MessageKeys.ADMIN_SEARCH_NONE,
                    new Clickable.Part[] {linkCodeButton(m, target.name)}, "query", SafeText.clean(query),
                    "player", target.name);
            return;
        }
        boolean click = Clickable.canClick(sender);
        boolean manyServers = found.servers() > 1;
        m.send(sender, MessageKeys.ADMIN_PICK_HEADER, "player", target.name, "count", String.valueOf(r.total()));
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (MemberPick.Candidate c : r.shown()) {
            ids.add(c.userId());
            auth.rememberDiscordName(c.userId(), c.username());
            if (click) {
                Clickable.Part select = selectButton(m, target.name, c);
                String line = pickLine(m, c, manyServers, ChatWidth.CHAT - ChatWidth.of(" "
                        + ChatStyle.buttonText(m, MessageKeys.BUTTON_SELECT)), false);
                Clickable.sendStyled(sender, pickLine(m, c, manyServers, Integer.MAX_VALUE, true),
                        Clickable.Part.text(line), ChatStyle.gap(), select);
            } else {
                ChatSpacing.sendLine(sender, pickLine(m, c, manyServers, Integer.MAX_VALUE, true));
            }
        }
        pickLists.put(senderKey(sender), new PickList(target.name, ids, clock.millis()));
        if (click) {
            ChatStyle.sendPrompt(sender, m, MessageKeys.ADMIN_PICK_FOOTER_PLAIN, MessageKeys.ADMIN_PICK_FOOTER,
                    new Clickable.Part[] {linkCodeButton(m, target.name)}, "player", target.name);
        } else {
            m.send(sender, MessageKeys.ADMIN_PICK_FOOTER_PLAIN, "player", target.name);
        }
    }

    /** A7.1.2: {@code [Select]} of one pick-list line: runs the id form for exactly that member (+ the live-list marker). */
    static Clickable.Part selectButton(Messages m, String player, MemberPick.Candidate c) {
        return ChatStyle.button(m, MessageKeys.BUTTON_SELECT, m.get(MessageKeys.BUTTON_SELECT_HOVER, "player", player,
                "text", c.username())).run("/discord2fa add " + player + " " + c.userId() + " " + PICK);
    }

    /** Internal markers of the parts of a pick line (never shown; {@link SafeText} strips them from names). */
    private static final String MARK_DISPLAY = "\uE010";
    private static final String MARK_SERVER = "\uE011";
    private static final String MARK_TAGS = "\uE012";

    /**
     * A7.1.2: one line of the pick list: {@code @username} first (bold white), then the nickname or display name,
     * the server when the bot is in more than one, and the tags. Untrusted names are cleaned and cut by pixel width so
     * that the line ({@code budget} px, the {@code [Select]} button comes on top) never wraps: the username to at most
     * 110 px, the display name to what is left up to 90 px, the server name to what is left up to 70 px (shown only
     * with at least 24 px). With {@code withId} (console, no clicks): no width limit beyond fixed caps, and the id.
     */
    static String pickLine(Messages m, MemberPick.Candidate c, boolean manyServers, int budget, boolean withId) {
        String user = withId ? c.username() : SafeText.fitBold(c.username(), 110);
        String tags = (c.match() == MemberPick.Match.NAME_ONLY ? m.get(MessageKeys.ADMIN_PICK_TAG_NAME_ONLY) : "")
                + (c.newMember() ? m.get(MessageKeys.ADMIN_PICK_TAG_NEW) : "");
        String bare = m.get(MessageKeys.ADMIN_PICK_LINE, "username", user, "display", MARK_DISPLAY, "server",
                MARK_SERVER, "tags", MARK_TAGS);
        String idPart = withId ? m.get(MessageKeys.ADMIN_PICK_ID, "id", c.userId()) : "";
        int fixed = ChatWidth.of(bare.replace(MARK_DISPLAY, "").replace(MARK_SERVER, "").replace(MARK_TAGS, tags)
                + idPart);
        int left = withId ? Integer.MAX_VALUE : budget - fixed;
        String display = "";
        String raw = c.displayName();
        if (raw != null && !SafeText.clean(raw).equalsIgnoreCase(c.username())) {
            int frame = ChatWidth.of(m.get(MessageKeys.ADMIN_PICK_DISPLAY, "text", ""));
            int room = withId ? 150 : Math.min(90, left - frame);
            if (room >= 18) {
                display = m.get(MessageKeys.ADMIN_PICK_DISPLAY, "text", SafeText.fit(raw, room));
                left -= ChatWidth.of(display);
            }
        }
        String server = "";
        if (manyServers && !c.servers().isEmpty()) {
            int frame = ChatWidth.of(m.get(MessageKeys.ADMIN_PICK_SERVER, "text", ""));
            int room = withId ? 150 : Math.min(70, left - frame);
            if (room >= 24) {
                server = m.get(MessageKeys.ADMIN_PICK_SERVER, "text", SafeText.fit(c.servers().get(0), room));
            }
        }
        return bare.replace(MARK_DISPLAY, display).replace(MARK_SERVER, server).replace(MARK_TAGS, tags) + idPart;
    }

    /**
     * A7.1.2: {@code [Select]}: the id form for exactly the member shown, only while this admin's list for this
     * player is live (60 s) and contains that member.
     */
    private void addPicked(CommandSender sender, String name, String id) {
        PickList list = pickLists.get(senderKey(sender));
        long now = clock.millis();
        if (list == null || now - list.shownAt > PICK_LIST_MILLIS || now < list.shownAt
                || !list.playerName.equalsIgnoreCase(name) || !list.ids.contains(id)) {
            messages.get().send(sender, MessageKeys.ADMIN_PICK_EXPIRED);
            return;
        }
        pickLists.remove(senderKey(sender));
        add(sender, name, id);
    }

    /**
     * A5.2.1: {@code addToVerifyList <player>} without a Discord ID: an administrator's link code for that player
     * (who may never have joined; works while self-service is off), single use, valid for
     * {@code admin-link-code-expiry-hours}. The admin gets the code and a ready sentence to pass on; the Discord user
     * runs {@code /link code:<code>} and is linked after the usual test DM. Not from the console: the console is the
     * server log, and a link code in a log would let a log reader become the player's approver.
     */
    private void addWithCode(CommandSender sender, String name) {
        if (!(sender instanceof Player)) {
            messages.get().send(sender, MessageKeys.ADMIN_CODE_CONSOLE_REFUSED);
            return;
        }
        resolveTarget(sender, name, true, true, target -> {
            Messages m = messages.get();
            if (target.record != null && target.record.isLinked()) {
                m.send(sender, MessageKeys.ADMIN_CODE_REPLACES_LINK, "player", target.name);
            }
            Settings.Linking linking = settings.get().linking();
            LinkRequests.Request r = linkRequests.createAdmin(target.uuid, target.name, linking.adminCodeExpiry());
            String hours = String.valueOf(linking.adminCodeExpiryHours());
            String code = LinkRequests.display(r); // follow-up 22 Nov: XXXX-XXXX
            // follow-up 22 Nov: the code itself is click-to-copy where the client can copy (plain bold otherwise)
            // A6.2: where copy works, the shorter *-click texts with a [Copy] button (code / ready sentence)
            sendCodeMessage((Player) sender, MessageKeys.ADMIN_CODE, MessageKeys.ADMIN_CODE_CLICK, code,
                    "player", target.name, "hours", hours);
            if (Clickable.canCopy((Player) sender)) {
                for (Clickable.Part[] parts : secretParts(m, MessageKeys.ADMIN_CODE_PASS_ON_CLICK, code, true, true,
                        "player", target.name, "hours", hours)) {
                    sendParts(sender, parts);
                }
            } else {
                for (String line : m.lines(MessageKeys.ADMIN_CODE_PASS_ON, "player", target.name, "code", code,
                        "hours", hours)) {
                    ChatSpacing.sendLine(sender, line);
                }
            }
            m.send(sender, MessageKeys.ADMIN_CODE_BEARER, "player", target.name); // A7.2: it is a bearer token
        }, n -> "/discord2fa add " + n + " " + CODE);
    }

    /** {@code /discord2fa untrust <player>} (spec A3.4): the next login of the player is checked on Discord. */
    private void untrust(CommandSender sender, String name) {
        resolveTarget(sender, name, false, target ->
                then(auth.untrust(target.uuid), sender, MessageKeys.GENERAL_STORAGE_ERROR, (had, m) ->
                        m.send(sender, MessageKeys.ADMIN_UNTRUST_SUCCESS, "player", target.name)));
    }

    /**
     * {@code /discord2fa setup} (spec A3.6): bot status, invite URL (application id, scopes {@code bot
     * applications.commands}, permissions 0), {@code /link} registration, a test DM to the admin when the admin is
     * a linked player, storage, hooks, proxy detection, and the first missing step. Console-safe (the DM test is
     * skipped for the console). Never blocks: the DM result arrives through the scheduler.
     */
    private void setup(CommandSender sender) {
        // A7.1: a live self-test of the REST member search (the bot looks itself up by its own username), so one run
        // of /discord2fa setup (console or game) shows whether the name search of addToVerifyList works
        GatewayStatus st = gateway.status();
        String query = st.state() == GatewayStatus.State.ONLINE ? MemberPick.query(st.botName()) : null;
        if (st.state() != GatewayStatus.State.ONLINE) {
            setupReport(sender, new String[] {MessageKeys.SETUP_SEARCH_SKIPPED});
            return;
        }
        if (query == null) {
            setupReport(sender, new String[] {MessageKeys.SETUP_SEARCH_FAILED, "reason", "bot name unknown"});
            return;
        }
        then(gateway.searchMembers(query, 5), sender, new String[] {MessageKeys.SETUP_SEARCH_FAILED, "reason", "error"},
                (found, m) -> {
                    MemberSearch.Status status = found == null ? MemberSearch.Status.ERROR : found.status();
                    String[] line;
                    if (status == MemberSearch.Status.OK) {
                        line = new String[] {MessageKeys.SETUP_SEARCH_OK, "count", String.valueOf(found.servers()),
                                "total", String.valueOf(found.members().size())};
                    } else if (status == MemberSearch.Status.NO_SERVERS) {
                        line = new String[] {MessageKeys.SETUP_SEARCH_NO_SERVERS};
                    } else {
                        line = new String[] {MessageKeys.SETUP_SEARCH_FAILED, "reason",
                                status.name().toLowerCase(Locale.ROOT) + (found == null || found.detail().isEmpty()
                                        ? "" : ": " + SafeText.fit(found.detail(), 200))};
                    }
                    setupReport(sender, line);
                });
    }

    /** The setup report proper (pre-A7 {@code setup}), with the member-search line. */
    private void setupReport(CommandSender sender, String[] searchLine) {
        if (sender instanceof Player) {
            Player p = (Player) sender;
            withOwnState(p, own -> {
                String id = own.ownLinked() ? own.record.discordId() : own.externalId;
                if (id == null) {
                    finishSetup(sender, MessageKeys.SETUP_DM_NOT_LINKED, null, searchLine);
                    return;
                }
                if (gateway.status().state() != GatewayStatus.State.ONLINE) {
                    finishSetup(sender, MessageKeys.SETUP_DM_FAILED, DeliveryResult.BOT_UNAVAILABLE, searchLine);
                    return;
                }
                String text = messages.get().plain(MessageKeys.DISCORD_SETUP_TEST_DM, "server",
                        settings.get().serverName());
                then(auth.testDirectMessage(id, text), sender, MessageKeys.GENERAL_STORAGE_ERROR, (r, m) ->
                        finishSetup(sender, r != null && r.isSuccess() ? MessageKeys.SETUP_DM_SENT : MessageKeys.SETUP_DM_FAILED,
                                r == null ? DeliveryResult.ERROR : r, searchLine));
            });
            return;
        }
        finishSetup(sender, MessageKeys.SETUP_DM_CONSOLE, null, searchLine);
    }

    /** Server thread: prints the report. {@code dm} is the DM line key, {@code dmResult} its result or null. */
    private void finishSetup(CommandSender sender, String dmKey, DeliveryResult dmResult, String[] search) {
        Messages m = messages.get();
        GatewayStatus status = gateway.status();
        SetupDiagnostics d = diagnostics;
        String step = null;
        m.send(sender, MessageKeys.SETUP_HEADER);
        switch (status.state()) {
            case NO_TOKEN:
                m.send(sender, MessageKeys.SETUP_BOT_NO_TOKEN);
                step = MessageKeys.SETUP_STEP_TOKEN;
                break;
            case ONLINE:
                m.send(sender, MessageKeys.SETUP_BOT_ONLINE, "bot", status.botName().isEmpty() ? "?" : status.botName());
                break;
            default:
                m.send(sender, MessageKeys.SETUP_BOT_OFFLINE);
                step = MessageKeys.SETUP_STEP_BOT_OFFLINE;
        }
        String url = GatewayStatus.inviteUrl(status.applicationId());
        if (url.isEmpty()) {
            m.send(sender, MessageKeys.SETUP_INVITE_UNKNOWN);
        } else {
            m.send(sender, MessageKeys.SETUP_INVITE, "url", url);
        }
        if (search != null) {
            m.send(sender, search[0], java.util.Arrays.copyOfRange(search, 1, search.length)); // A7.1
        }
        switch (status.linkCommand()) {
            case REGISTERED:
                m.send(sender, MessageKeys.SETUP_COMMAND_REGISTERED);
                break;
            case FAILED:
                m.send(sender, MessageKeys.SETUP_COMMAND_FAILED);
                step = step != null ? step : MessageKeys.SETUP_STEP_COMMAND;
                break;
            default:
                m.send(sender, MessageKeys.SETUP_COMMAND_PENDING);
                step = step != null ? step : MessageKeys.SETUP_STEP_COMMAND;
        }
        if (dmResult != null && !dmResult.isSuccess()) {
            m.send(sender, MessageKeys.SETUP_DM_FAILED, "reason", m.plain(MessageKeys.reasonFor(dmResult)));
            if (step == null) {
                step = dmResult == DeliveryResult.NO_MUTUAL_GUILD ? MessageKeys.SETUP_STEP_INVITE
                        : MessageKeys.SETUP_STEP_DM;
            }
        } else {
            m.send(sender, dmKey);
            if (step == null && MessageKeys.SETUP_DM_NOT_LINKED.equals(dmKey)) {
                // A5.1.6: "(or /discord2fa enable)" only while self-service is on
                step = settings.get().linking().selfService() ? MessageKeys.SETUP_STEP_LINK
                        : botInAServer(search) ? MessageKeys.SETUP_STEP_ADD_YOURSELF
                        : MessageKeys.SETUP_STEP_LINK_ADMIN;
            }
        }
        String type = d == null ? settings.get().storage().type().name() : d.storageType();
        SetupDiagnostics.StorageState state = d == null ? SetupDiagnostics.StorageState.READY : d.storageState();
        m.send(sender, MessageKeys.SETUP_STORAGE, "type", type, "state", m.plain(state == SetupDiagnostics.StorageState.READY
                ? MessageKeys.SETUP_STATE_READY : state == SetupDiagnostics.StorageState.STARTING
                ? MessageKeys.SETUP_STATE_STARTING : MessageKeys.SETUP_STATE_FAILED));
        if (state == SetupDiagnostics.StorageState.FAILED && step == null) {
            step = MessageKeys.SETUP_STEP_STORAGE;
        }
        List<String> hooks = d == null ? java.util.Collections.<String>emptyList() : d.hooks();
        m.send(sender, MessageKeys.SETUP_HOOKS, "hooks", hooks.isEmpty() ? m.raw(MessageKeys.ADMIN_VALUE_NONE)
                : String.join(", ", hooks));
        io.github.eylexlive.discord2fa.core.ProxySetup proxy = d == null
                ? io.github.eylexlive.discord2fa.core.ProxySetup.NONE : d.proxy();
        if (!proxy.detected()) {
            m.send(sender, MessageKeys.SETUP_PROXY_NONE);
        } else if (settings.get().proxyAcknowledged()) {
            m.send(sender, MessageKeys.SETUP_PROXY_ACKNOWLEDGED, "detail", proxy.describe());
        } else {
            m.send(sender, MessageKeys.SETUP_PROXY_DETECTED, "detail", proxy.describe());
            step = step != null ? step : MessageKeys.SETUP_STEP_PROXY;
        }
        // FIX regressions-issue2-authme-redirect: AuthMe's own post-login redirect moves the player to another
        // backend before the Discord approval; a missing step until the owner confirms (proxy-acknowledged)
        String redirect = d == null ? "" : d.loginRedirect();
        String[] stepArgs = new String[0];
        if (redirect != null && !redirect.isEmpty()) {
            m.send(sender, MessageKeys.SETUP_LOGIN_REDIRECT, "server", redirect);
            if (step == null && !settings.get().proxyAcknowledged()) {
                step = MessageKeys.SETUP_STEP_LOGIN_REDIRECT;
                stepArgs = new String[] {"server", redirect};
            }
        }
        // RUNTIME-FINDINGS 6: whether hold-style SIT really seats players on this server
        if (settings.get().holdStyle() == io.github.eylexlive.discord2fa.config.Settings.HoldStyle.SIT) {
            m.send(sender, MessageKeys.SETUP_SEATS, "spawned", String.valueOf(d == null ? 0L : d.seatsSpawned()),
                    "failed", String.valueOf(d == null ? 0L : d.seatsFailed()));
        } else {
            m.send(sender, MessageKeys.SETUP_SEATS_OFF);
        }
        // A5.1.1 / A5.1.2: AuthMe installed but not hooked, DiscordSRV not usable, DiscordSRV links in offline mode
        for (String warning : d == null ? java.util.Collections.<String>emptyList() : d.warnings()) {
            m.send(sender, MessageKeys.SETUP_WARNING, "warning", warning);
        }
        if (step == null && MessageKeys.SETUP_DM_CONSOLE.equals(dmKey)) {
            // FIX ux-config-docs-setup-false-ready: without a sent test DM nothing proves the bot shares a Discord
            // server with anyone, so "everything looks ready" is never claimed from the console. Applied last, so
            // a real missing step found above (storage, proxy, AuthMe redirect) still wins.
            // 24 Nov: no "invite the bot" when the member search just showed it is in a Discord server
            step = botInAServer(search) ? MessageKeys.SETUP_STEP_TEST_IN_GAME_JOINED
                    : MessageKeys.SETUP_STEP_TEST_IN_GAME;
        }
        // A6.2: the commands in the next step are clickable where the sender can click
        ChatStyle.sendLines(sender, m, m.lines(MessageKeys.SETUP_NEXT, "step", step == null
                ? m.plain(MessageKeys.SETUP_STEP_DONE) : m.plain(step, stepArgs)), setupRules(m));
    }

    /** @return true when the setup's member search line says the search worked (so the bot is in a server) */
    private static boolean botInAServer(String[] search) {
        return search != null && search.length > 0 && MessageKeys.SETUP_SEARCH_OK.equals(search[0]);
    }

    /** A6.2: commands named in setup steps: run for the argument-less ones, suggest for the rest. */
    static List<ChatStyle.Rule> setupRules(Messages m) {
        String run = m.get(MessageKeys.HELP_HOVER_RUN);
        String suggest = m.get(MessageKeys.HELP_HOVER_SUGGEST);
        return java.util.Arrays.asList(
                new ChatStyle.Rule(java.util.regex.Pattern.compile("/discord2fa (?:setup|enable)\\b"), null, true, run),
                new ChatStyle.Rule(java.util.regex.Pattern.compile("/discord2fa (?:addToVerifyList|add)(?: <[^>]+>)*"),
                        "/discord2fa add ", false, suggest));
    }

    private void remove(CommandSender sender, String name, String expectedId) {
        String expected = expectedId != null && DiscordIds.isValidSnowflake(expectedId) ? expectedId : null;
        // A5.2.1: a player with a pending administrator's code may never have joined (offline mode: not resolvable
        // by name), so the code's own player is the target then
        for (LinkRequests.Request r : linkRequests.pendingAdmin()) {
            if (r.playerName() != null && r.playerName().equalsIgnoreCase(name) && server.getPlayerExact(name) == null) {
                then(storage.load(r.playerId()), sender, MessageKeys.GENERAL_STORAGE_ERROR, (rec, m) ->
                        removeTarget(sender, new Target(r.playerId(), r.playerName(), rec.orElse(null)), expected));
                return;
            }
        }
        resolveTarget(sender, name, true, target -> removeTarget(sender, target, expected));
    }

    /**
     * A7: removes the link and announces it ({@link AuthService#adminUnlink}: player, old approver, admins, log).
     * With {@code expected} (the v3 third argument, which {@code [Undo]} passes) only while that account is the link.
     */
    private void removeTarget(CommandSender sender, Target target, String expected) {
        // A5.2.1: removeFromVerifyList also cancels a pending administrator's link code of the player
        boolean cancelled = expected == null && linkRequests.cancelAdmin(target.uuid);
        then(auth.adminUnlink(target.uuid, target.name, expected, sender), sender, MessageKeys.GENERAL_STORAGE_ERROR,
                (out, m) -> {
                    AuthService.UnlinkResult result = out == null ? AuthService.UnlinkResult.NOT_LINKED
                            : (AuthService.UnlinkResult) out[0];
                    // the v3 text names the removed Discord id (%id%); v3 took it as a third argument, v4 reads it
                    String id = out != null && out[1] != null ? (String) out[1] : m.raw(MessageKeys.ADMIN_VALUE_NONE);
                    if (result == AuthService.UnlinkResult.OTHER_ACCOUNT) {
                        m.send(sender, MessageKeys.ADMIN_UNLINK_OTHER, "player", target.name);
                    } else if (result == AuthService.UnlinkResult.REMOVED || !cancelled) {
                        m.send(sender, result == AuthService.UnlinkResult.REMOVED ? MessageKeys.ADMIN_REMOVE_SUCCESS
                                : MessageKeys.ADMIN_REMOVE_NOT_LINKED, "player", target.name, "discord", id);
                    }
                    if (cancelled) {
                        m.send(sender, MessageKeys.ADMIN_CODE_CANCELLED, "player", target.name);
                    }
                });
    }

    private void list(CommandSender sender, String pageArg, String label) {
        int requested = 1;
        if (pageArg != null) {
            try {
                requested = Integer.parseInt(pageArg.trim());
            } catch (NumberFormatException e) {
                requested = -1;
            }
            if (requested < 1) {
                usage(sender, MessageKeys.USAGE_LIST, label);
                return;
            }
        }
        final int wanted = requested;
        then(storage.countLinked(), sender, MessageKeys.GENERAL_STORAGE_ERROR, (total, m) -> {
            int count = total == null ? 0 : total;
            if (count <= 0) {
                m.send(sender, MessageKeys.ADMIN_LIST, "list", m.plain(MessageKeys.ADMIN_LIST_EMPTY));
                listPending(sender, m);
                return;
            }
            int pages = (count + PAGE_SIZE - 1) / PAGE_SIZE;
            int page = Math.min(wanted, pages);
            then(storage.listLinked((page - 1) * PAGE_SIZE, PAGE_SIZE), sender, MessageKeys.GENERAL_STORAGE_ERROR,
                    (entries, m2) -> {
                        // v3 format: one line, entries "name/discordId"
                        List<String> names = new ArrayList<>();
                        for (PlayerRecord r : entries) {
                            // A7.1.5: @username where known (stored at link time or looked up lazily), else the id
                            names.add(displayName(r) + "/" + (r.discordId() == null
                                    ? m2.raw(MessageKeys.ADMIN_VALUE_NONE) : shownDiscord(r)));
                        }
                        m2.send(sender, MessageKeys.ADMIN_LIST, "list", String.join(", ", names));
                        if (pages > 1) {
                            // A6.2: [Previous page] / [Next page] where the sender can click
                            ChatStyle.sendPrompt(sender, m2, MessageKeys.ADMIN_LIST_PAGE, MessageKeys.ADMIN_LIST_PAGE,
                                    pageButtons(m2, page, pages, "/discord2fa list "), "page",
                                    String.valueOf(page), "pages", String.valueOf(pages), "total",
                                    String.valueOf(count));
                        }
                        listPending(sender, m2);
                    });
        });
    }

    /** A5.2.1: pending administrators' link codes (names and hours left; never the codes) after the verify list. */
    private void listPending(CommandSender sender, Messages m) {
        List<LinkRequests.Request> pending = linkRequests.pendingAdmin();
        if (pending.isEmpty()) {
            return;
        }
        List<String> entries = new ArrayList<>();
        for (LinkRequests.Request r : pending) {
            long hours = Math.max(1L, (linkRequests.remainingMillis(r) + 3_599_999L) / 3_600_000L);
            entries.add((r.playerName() == null || r.playerName().isEmpty() ? r.playerId().toString() : r.playerName())
                    + " (" + hours + "h)");
        }
        m.send(sender, MessageKeys.ADMIN_LIST_PENDING, "list", String.join(", ", entries));
    }

    /**
     * A7.1.5: {@code @username} of a record's link when known (the name stored at link time, else the lazily filled
     * memory of {@link AuthService#discordNameOf}), else the id. Never blocks.
     */
    private String shownDiscord(PlayerRecord r) {
        String id = r.discordId();
        String stored = SafeText.username(r.discordName());
        String name = !stored.isEmpty() ? stored : auth.discordNameOf(id);
        return name == null || name.isEmpty() || name.equals(id) ? id : "@" + name;
    }

    private void info(CommandSender sender, String name) {
        resolveTarget(sender, name, true, target -> {
            Messages m = messages.get();
            String none = m.raw(MessageKeys.ADMIN_VALUE_NONE);
            PlayerRecord r = target.record;
            String discord = null;
            if (r != null && r.isLinked()) {
                String shown = shownDiscord(r);
                discord = shown.equals(r.discordId()) ? shown : shown + " (" + r.discordId() + ")";
            }
            if (discord == null) {
                Player online = server.getPlayer(target.uuid);
                if (online != null) {
                    Optional<RecordCache.Entry> e = records.get(target.uuid);
                    if (e.isPresent() && e.get().externalDiscordId() != null) {
                        discord = e.get().externalDiscordId() + " (DiscordSRV)";
                    }
                }
            }
            String until = trustedUntil(r);
            boolean held = server.getPlayer(target.uuid) != null && auth.isHeld(target.uuid);
            m.send(sender, MessageKeys.ADMIN_INFO, "player", target.name, "uuid", target.uuid.toString(),
                    "discord", discord == null ? none : discord, "until", until == null ? none : until,
                    "count", String.valueOf(r == null ? 0 : r.backupHashes().size()),
                    "held", m.raw(held ? MessageKeys.ADMIN_VALUE_YES : MessageKeys.ADMIN_VALUE_NO));
            infoActions(sender, m, target.name, until != null, held);
        });
    }

    /**
     * A6.2: the follow-up commands of {@code info} as buttons (players who can click only; the help names them for
     * everyone else): {@code [Untrust]} with a trusted IP, {@code [Let in]} while the player is held. Both put the
     * command with the name in the chat box (they take an argument, so they are never run directly).
     */
    private static void infoActions(CommandSender sender, Messages m, String name, boolean trusted, boolean held) {
        if (!Clickable.canClick(sender) || (!trusted && !held)) {
            return;
        }
        String hover = m.get(MessageKeys.HELP_HOVER_SUGGEST);
        List<Clickable.Part> buttons = new ArrayList<>();
        if (trusted) {
            buttons.add(ChatStyle.button(m, MessageKeys.BUTTON_UNTRUST, hover).suggest("/discord2fa untrust " + name));
        }
        if (held) {
            buttons.add(ChatStyle.button(m, MessageKeys.BUTTON_RELEASE, hover)
                    .suggest("/discord2fa release " + name));
        }
        String head = m.get(MessageKeys.ADMIN_INFO_ACTIONS);
        Clickable.Part[] parts = ChatStyle.withButtons(new Clickable.Part[] {Clickable.Part.text(head)},
                buttons.toArray(new Clickable.Part[0]));
        Clickable.sendStyled(sender, head, parts); // components failing: the head alone, never a dead button
    }

    private void adminBackup(CommandSender sender, String name) {
        if (!(sender instanceof Player)) {
            // console output is written to the server log; backup codes must never be logged (spec 7)
            messages.get().send(sender, MessageKeys.BACKUP_CONSOLE_REFUSED);
            return;
        }
        resolveTarget(sender, name, true, target -> {
            boolean linked = target.record != null && target.record.isLinked();
            if (!linked) {
                Optional<RecordCache.Entry> e = server.getPlayer(target.uuid) == null ? Optional.<RecordCache.Entry>empty()
                        : records.get(target.uuid);
                linked = e.isPresent() && e.get().isLinked();
            }
            if (!linked) {
                messages.get().send(sender, MessageKeys.ADMIN_REMOVE_NOT_LINKED, "player", target.name);
                return;
            }
            String discordId = target.record != null && target.record.isLinked() ? target.record.discordId() : null;
            if (discordId == null && server.getPlayer(target.uuid) != null) {
                discordId = records.get(target.uuid).map(RecordCache.Entry::externalDiscordId).orElse(null);
            }
            final String dmTarget = discordId;
            then(auth.regenerateBackupCodes(target.uuid, target.name), sender, MessageKeys.GENERAL_STORAGE_ERROR,
                    (codes, m) -> {
                        // v3 text: one line with the codes as a list ("[A, B, C]")
                        m.send(sender, MessageKeys.BACKUP_GENERATED_FOR, "player", target.name, "codes",
                                String.valueOf(codes));
                        m.send(sender, MessageKeys.BACKUP_FOOTER);
                        // A5.2.2: the player hears about it, and gets a copy in their own Discord DMs
                        Player online = server.getPlayer(target.uuid);
                        if (online != null && online != sender) {
                            m.send(online, MessageKeys.BACKUP_ADMIN_GENERATED);
                        }
                        sendCopyToDiscord(online, dmTarget, target.name, codes, sender,
                                MessageKeys.ADMIN_BACKUP_SENT_TO_DISCORD);
                    });
        });
    }

    private void release(CommandSender sender, String name) {
        Player target = server.getPlayerExact(name);
        Messages m = messages.get();
        if (target == null) {
            m.send(sender, MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", name);
            return;
        }
        boolean released = auth.adminRelease(target, sender);
        messages.get().send(sender, released ? MessageKeys.ADMIN_RELEASE_SUCCESS : MessageKeys.ADMIN_RELEASE_NOT_HELD,
                "player", target.getName());
    }

    private void reload(CommandSender sender) {
        boolean ok;
        try {
            ok = reloader.getAsBoolean();
        } catch (RuntimeException e) {
            ok = false;
        }
        // read the supplier again: after a successful reload the answer is in the new language
        Messages m = messages.get();
        m.send(sender, ok ? MessageKeys.GENERAL_RELOADED : MessageKeys.GENERAL_RELOAD_FAILED);
        if (!ok) {
            return;
        }
        // A5.1.6: what was reloaded, and what needs a restart (the console said it before, now the sender hears it)
        m.send(sender, MessageKeys.GENERAL_RELOAD_SCOPE);
        Supplier<List<String>> report = reloadReport;
        List<String> restart = report == null ? null : report.get();
        if (restart != null && !restart.isEmpty()) {
            m.send(sender, MessageKeys.GENERAL_RELOAD_RESTART, "keys", String.join(", ", restart));
        }
    }

    // ------------------------------------------------------------------ target resolution (spec 5.5)

    /**
     * Online player (exact name) → stored record by name → {@code getOfflinePlayer} off the server thread, accepted
     * only if {@code hasPlayedBefore()} on the server thread. {@code then} runs on the server thread while the
     * sender is still there; a miss answers {@code v4-messages.general.player-not-found}.
     *
     * @param withRecord also load the record of an online player / an offline player found by UUID
     */
    private void resolveTarget(CommandSender sender, String name, boolean withRecord, Consumer<Target> then) {
        resolveTarget(sender, name, withRecord, false, then);
    }

    /**
     * @param allowNeverJoined admin {@code add} only (spec 5.5 "works for offline players"; RUNTIME-FINDINGS 2: staff
     *                         are often enrolled before their first join): a player who never joined is accepted
     *                         when {@code getOfflinePlayer} returned a Mojang UUID (version 4: online mode, or the
     *                         server's user cache), or, on an offline-mode server that is not a proxy backend, under
     *                         the name-derived offline UUID (exact spelling) with an explanatory note; otherwise the
     *                         admin is told why it cannot be resolved
     */
    private void resolveTarget(CommandSender sender, String name, boolean withRecord, boolean allowNeverJoined,
                               Consumer<Target> then) {
        resolveTarget(sender, name, withRecord, allowNeverJoined, then, null);
    }

    /**
     * @param rerun A7.5: builds the same command for another spelling of the name (the button that "confirms" the
     *              known spelling puts it in the chat box); null = no known-spelling check
     */
    private void resolveTarget(CommandSender sender, String name, boolean withRecord, boolean allowNeverJoined,
                               Consumer<Target> then, java.util.function.Function<String, String> rerun) {
        if (!plausibleName(name)) {
            messages.get().send(sender, MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", name);
            return;
        }
        Player online = server.getPlayerExact(name);
        if (online != null) {
            UUID uuid = online.getUniqueId();
            String shown = online.getName();
            if (!withRecord) {
                then.accept(new Target(uuid, shown, null));
                return;
            }
            Optional<RecordCache.Entry> e = records.get(uuid);
            if (e.isPresent() && !e.get().failedOpen()) {
                then.accept(new Target(uuid, shown, e.get().storedRecord().orElse(null)));
                return;
            }
            then(storage.load(uuid), sender, MessageKeys.GENERAL_STORAGE_ERROR,
                    (rec, m) -> then.accept(new Target(uuid, shown, rec.orElse(null))));
            return;
        }
        then(storage.findByName(name), sender, MessageKeys.GENERAL_STORAGE_ERROR, (found, m) -> {
            if (found.isPresent()) {
                PlayerRecord r = found.get();
                then.accept(new Target(r.uuid(), displayName(r), r));
                return;
            }
            // may block on a Mojang lookup: never on the server thread (F.md decision 32)
            scheduler.runAsync(() -> {
                OfflinePlayer op;
                try {
                    op = server.getOfflinePlayer(name);
                } catch (RuntimeException ex) {
                    op = null;
                }
                OfflinePlayer resolved = op;
                // A7.5 (F5): the same name in another letter case that HAS played (offline mode: another UUID)
                String other = allowNeverJoined && resolved != null && !resolved.hasPlayedBefore()
                        ? knownSpelling(name) : null;
                scheduler.runSync(() -> {
                    if (!alive(sender)) {
                        return;
                    }
                    if (other != null && rerun != null) {
                        nameCase(sender, name, other, rerun);
                        return;
                    }
                    if (resolved != null && !resolved.hasPlayedBefore() && resolved.getUniqueId() != null
                            && allowNeverJoined) {
                        UUID candidate = resolved.getUniqueId();
                        SetupDiagnostics d = diagnostics;
                        boolean proxied = d != null && d.proxy().detected();
                        if (candidate.version() == 4) {
                            neverJoined(sender, MessageKeys.ADMIN_ADD_NEVER_JOINED_ONLINE, name);
                        } else if (!server.getOnlineMode() && !proxied) {
                            neverJoined(sender, MessageKeys.ADMIN_ADD_NEVER_JOINED_OFFLINE, name);
                        } else {
                            messages.get().send(sender, MessageKeys.ADMIN_ADD_UNRESOLVED, "player", name);
                            return;
                        }
                        then.accept(new Target(candidate, name, null));
                        return;
                    }
                    if (resolved == null || !resolved.hasPlayedBefore() || resolved.getUniqueId() == null) {
                        messages.get().send(sender, MessageKeys.GENERAL_PLAYER_NOT_FOUND, "player", name);
                        return;
                    }
                    UUID uuid = resolved.getUniqueId();
                    String shown = resolved.getName() == null ? name : resolved.getName();
                    if (!withRecord) {
                        then.accept(new Target(uuid, shown, null));
                        return;
                    }
                    then(storage.load(uuid), sender, MessageKeys.GENERAL_STORAGE_ERROR,
                            (rec, m2) -> then.accept(new Target(uuid, shown, rec.orElse(null))));
                });
            });
        });
    }

    /**
     * A7.5: off the server thread (next to {@code getOfflinePlayer}): the spelling of a player who has played before
     * whose name equals {@code name} ignoring case but not exactly, or null.
     */
    private String knownSpelling(String name) {
        try {
            for (OfflinePlayer p : server.getOfflinePlayers()) {
                String n = p == null ? null : p.getName();
                if (n != null && !n.equals(name) && n.equalsIgnoreCase(name) && p.hasPlayedBefore()) {
                    return n;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    /**
     * A7.5: "X has never joined, but x has. Use that name?" with a button that puts the command with the known
     * spelling in the chat box; nothing is done with the typed spelling (offline mode: it would be another account).
     */
    private void nameCase(CommandSender sender, String typed, String known,
                          java.util.function.Function<String, String> rerun) {
        Messages m = messages.get();
        String label = m.get(MessageKeys.BUTTON_USE_NAME, "text", known);
        Clickable.Part button = Clickable.Part.text(ChatStyle.buttonTextOf(m, label))
                .hover(m.get(MessageKeys.HELP_HOVER_SUGGEST)).suggest(rerun.apply(known));
        ChatStyle.sendWithButtons(sender, m, MessageKeys.ADMIN_NAME_CASE,
                new Clickable.Part[] {button}, "player", typed, "text", known);
    }

    /**
     * Java and Bedrock (Floodgate prefix) names: 1..32 characters without whitespace or section signs. Anything else
     * is never sent to {@code getOfflinePlayer} (which could otherwise start a pointless Mojang lookup).
     */
    static boolean plausibleName(String name) {
        if (name == null || name.isEmpty() || name.length() > 32) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '§') {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ helpers

    private static String displayName(PlayerRecord r) {
        return r.lastName() == null || r.lastName().isEmpty() ? r.uuid().toString() : r.lastName();
    }

    /** @return the formatted expiry of a still valid trusted IP, or null */
    static String trustedUntil(PlayerRecord r) {
        if (r == null || r.ipHash() == null || r.ipTrustedUntil() <= System.currentTimeMillis()) {
            return null;
        }
        return DATE.withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(r.ipTrustedUntil()));
    }

    private static boolean alive(CommandSender sender) {
        return !(sender instanceof Player) || ((Player) sender).isOnline();
    }

    /**
     * Continues on the server thread when {@code future} completes, if the sender is still there. A failed future
     * (or a null one) answers {@code errorKey}; the messages snapshot is read at that moment.
     */
    private <T> void then(CompletableFuture<T> future, CommandSender sender, String errorKey,
                          BiConsumer<T, Messages> ok) {
        then(future, sender, new String[] {errorKey}, ok);
    }

    /** @param error message key followed by its placeholders (name, value, ...) */
    private <T> void then(CompletableFuture<T> future, CommandSender sender, String[] error,
                          BiConsumer<T, Messages> ok) {
        String key = error[0];
        String[] placeholders = java.util.Arrays.copyOfRange(error, 1, error.length);
        if (future == null) {
            messages.get().send(sender, key, placeholders);
            return;
        }
        future.whenComplete((value, failure) -> scheduler.runSync(() -> {
            if (!alive(sender)) {
                return;
            }
            ChatSpacing.begin(sender); // A6.1: an asynchronous answer is its own block
            Messages m = messages.get();
            if (failure != null) {
                m.send(sender, key, placeholders);
                return;
            }
            ok.accept(value, m);
        }));
    }

    // ------------------------------------------------------------------ tab completion

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        List<String> out = new ArrayList<>();
        String[] a = args == null ? new String[0] : args;
        if (a.length == 0) {
            return out;
        }
        boolean isPlayer = sender instanceof Player;
        if (isPlayer) {
            UUID id = ((Player) sender).getUniqueId();
            if (auth.isHeld(id)) {
                if (a.length == 1 && auth.isAwaitingLink(id)) {
                    addMatching(out, java.util.Collections.singletonList("enable"), a[0]);
                }
                return out;
            }
        }
        boolean isAdmin = sender.hasPermission(PERMISSION_ADMIN);
        if (a.length == 1) {
            List<String> subs = new ArrayList<>();
            if (isPlayer) {
                subs.addAll(PLAYER_SUBCOMMANDS);
            }
            if (isAdmin) {
                for (String s : ADMIN_SUBCOMMANDS) {
                    if (!subs.contains(s)) {
                        subs.add(s);
                    }
                }
            }
            addMatching(out, subs, a[0]);
            if (!a[0].isEmpty()) {
                for (String s : isAdmin ? LONG_SUBCOMMANDS : isPlayer ? LONG_PLAYER_SUBCOMMANDS
                        : java.util.Collections.<String>emptyList()) {
                    if (!out.contains(s)) {
                        addMatching(out, java.util.Collections.singletonList(s), a[0]);
                    }
                }
            }
            return out;
        }
        if (a.length == 2 && isAdmin && PLAYER_ARGUMENT.contains(canonical(a[0]))) {
            List<String> names = new ArrayList<>();
            Player viewer = isPlayer ? (Player) sender : null;
            for (Player p : server.getOnlinePlayers()) {
                if (viewer == null || viewer.canSee(p)) {
                    names.add(p.getName());
                }
            }
            addMatching(out, names, a[1]);
        }
        if (a.length == 3 && isAdmin && "add".equals(canonical(a[0]))) {
            addMatching(out, java.util.Collections.singletonList(CODE), a[2]); // A7.1.3
        }
        return out;
    }

    private static void addMatching(List<String> out, List<String> candidates, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        for (String c : candidates) {
            if (c != null && c.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(c);
            }
        }
    }
}
