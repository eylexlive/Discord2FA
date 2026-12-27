package io.github.eylexlive.discord2fa.config;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The loading half of {@link Messages#load} (package D, spec amendment A4). Reads the texts from {@code config.yml};
 * never writes (adding missing keys to the file is {@link ConfigMigrator}'s job) and never throws on user input or
 * I/O problems: whatever cannot be read is taken, in memory, from the bundled {@code config.yml}, with a warning.
 *
 * <ul>
 *   <li>Keys: every path of {@link MessageKeys#ALL} plus the optional {@link MessageKeys#PREFIX}.</li>
 *   <li>Values: a string is used as is (an empty string disables the message); another scalar is used as text; a
 *       list is joined with line breaks; a section where a text is expected falls back to the bundled text with a
 *       warning; a bare {@code key:} parses to nothing and gets the bundled text.</li>
 *   <li>An unparsable {@code config.yml} is never touched: the bundled texts are used and the location of the error
 *       (line, column) is logged, never the parser message (it may quote the bot token).</li>
 *   <li>All reads are UTF-8 through {@link YamlFiles}.</li>
 * </ul>
 */
final class MessagesLoader {

    private static final Pattern YAML_MARK = Pattern.compile("line (\\d+), column (\\d+)");

    /** Name of the file that holds settings and texts. */
    static final String FILE = "config.yml";

    private MessagesLoader() {
    }

    /**
     * @param dataFolder plugin data folder (may be null: bundled texts only)
     * @param resources  bundled resource by name ({@code plugin::getResource}); may return null
     * @param logger     warnings
     * @param hexColors  passed to the snapshot
     * @return the messages, never null
     */
    static Messages load(File dataFolder, Function<String, InputStream> resources, Logger logger, boolean hexColors) {
        Objects.requireNonNull(logger, "logger");
        try {
            return new Messages(Settings.LANGUAGE, loadMap(dataFolder, resources, logger), hexColors);
        } catch (RuntimeException e) {
            logger.log(java.util.logging.Level.SEVERE, "Messages could not be loaded (" + e.getClass().getSimpleName()
                    + "); the bundled texts are used.", e);
            return new Messages(Settings.LANGUAGE, bundledMap(resources, logger), hexColors);
        }
    }

    private static Map<String, String> loadMap(File dataFolder, Function<String, InputStream> resources,
                                               Logger logger) {
        YamlConfiguration bundled = parseOrEmpty(bundledText(resources, logger), "bundled " + FILE, logger);
        ConfigurationSection user = null;
        File file = dataFolder == null ? null : new File(dataFolder, FILE);
        if (file != null && file.isFile()) {
            try {
                user = YamlFiles.parse(YamlFiles.readText(file));
            } catch (IOException e) {
                logger.warning(FILE + " could not be read (" + e.getClass().getSimpleName()
                        + "); the bundled messages are used.");
            } catch (InvalidConfigurationException e) {
                logger.warning(FILE + " is not valid YAML" + where(e) + "; the bundled messages are used until it is"
                        + " fixed.");
            }
        }
        return map(bundled, user, logger);
    }

    /**
     * @param bundled the bundled file (its texts are the fallback)
     * @param user    the server's file, or null
     * @return path → template for every message key
     */
    static Map<String, String> map(ConfigurationSection bundled, ConfigurationSection user, Logger logger) {
        Set<String> keys = new LinkedHashSet<>(MessageKeys.ALL);
        keys.add(MessageKeys.PREFIX);
        Map<String, String> out = new LinkedHashMap<>();
        List<String> sections = new ArrayList<>();
        List<String> superseded = new ArrayList<>();
        for (String key : keys) {
            Object v = user == null ? null : user.get(key);
            if (v instanceof ConfigurationSection) {
                sections.add(key);
                v = null;
            }
            if (v != null && bundled.isString(key) && isSupersededDefault(key, text(v))) {
                superseded.add(key);
                v = null; // still an older shipped default: the current default applies (file untouched)
            }
            if (v == null) {
                v = bundled.get(key);
                if (v instanceof ConfigurationSection) {
                    v = null;
                }
            }
            if (v != null) {
                out.put(key, text(v));
            } else if (!MessageKeys.PREFIX.equals(key)) {
                out.put(key, "");
            }
        }
        if (!sections.isEmpty()) {
            logger.warning(FILE + ": " + String.join(", ", sections) + " must be a text, not a section; the default"
                    + " text is used.");
        }
        if (!superseded.isEmpty()) {
            logger.info(FILE + ": " + superseded.size() + " text(s) still had an older default of Discord2FA and"
                    + " use the current default (the file is not changed): " + String.join(", ", superseded));
        }
        return out;
    }

    /**
     * Shipped messages whose default changed after an earlier
     * build had already written the old default into a server's {@code config.yml} ({@link ConfigMigrator} adds
     * missing texts). A value equal to such an older default is treated as untouched, so the current default
     * applies (e.g. the {@code /link} option description pushed to Discord, the shortened help lines); a text the
     * owner changed is kept. The file itself is never rewritten.
     */
    static final Map<String, List<String>> SUPERSEDED_DEFAULTS;

    static {
        Map<String, List<String>> m = new LinkedHashMap<>();
        m.put(MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION, Collections.singletonList(
                "The code shown in game by /discord2fa enable"));
        // A7: the bare form no longer issues a link code (it is "... code" now); the name form is new
        m.put(MessageKeys.USAGE_ADD, java.util.Arrays.asList("/%label% addToVerifyList <player> <discord id>",
                "/%label% addToVerifyList <player> [discord id]"));
        m.put(MessageKeys.ADMIN_INVALID_ID_HINT, Collections.singletonList("&8&l- &6Copy the ID in Discord: turn on"
                + " Developer Mode (Settings, Advanced), right-click the user, &fCopy User ID&6. Or leave the ID out to"
                + " get a link code."));
        m.put(MessageKeys.SETUP_STEP_LINK_ADMIN, Collections.singletonList("invite the bot to your Discord server with"
                + " the invite link above, then add yourself with /discord2fa addToVerifyList <your name> (it gives you"
                + " a code for /link in Discord)"));
        m.put(MessageKeys.HELP_HEADER, Collections.singletonList(
                "&8&m--------------------%nl%&6&lDiscord2FA&8&l -&f&l Help"));
        m.put(MessageKeys.HELP_ADD, java.util.Arrays.asList(
                "&f/discord2fa addToVerifyList <player> [discord id] &8- &6turn on 2FA for a player (no ID: a link code)",
                "&f/discord2fa addToVerifyList <player> [id] &8- &6turn on 2FA"));
        m.put(MessageKeys.HELP_REMOVE, Collections.singletonList(
                "&f/discord2fa removeFromVerifyList <player> &8- &6turn off 2FA for a player"));
        m.put(MessageKeys.HELP_LIST, Collections.singletonList(
                "&f/discord2fa verifyList [page] &8- &6players with 2FA and waiting link codes"));
        m.put(MessageKeys.HELP_RELEASE, Collections.singletonList(
                "&f/discord2fa removeFromCheck <player> &8- &6let a waiting player in, this time only"));
        m.put(MessageKeys.HELP_UNTRUST, Collections.singletonList(
                "&f/discord2fa untrust <player> &8- &6forget the trusted IP and lift login blocks"));
        m.put(MessageKeys.HELP_BACKUP_OTHER, Collections.singletonList(
                "&f/discord2fa generateBackupCodes <player> &8- &6new backup codes for a player"));
        m.put(MessageKeys.HELP_BACKUP, Collections.singletonList(
                "&f/discord2fa generateBackupCodes &8- &6new backup codes (older ones stop working)"));
        m.put(MessageKeys.HELP_AUTH, Collections.singletonList(
                "&f/auth <code> &8- &6answer a login check with a code or a backup code"));
        m.put(MessageKeys.HELP_EXTRA_ADMIN, java.util.Arrays.asList(
                "&8&l- &6More: &f/discord2fa status, info, untrust, setup&6. Leave the Discord ID out of"
                        + " addToVerifyList to get a link code.",
                "&8&l- &6More: &finfo, untrust, setup&6. Add without an ID: a link code."));
        // A7 owner decision (c): the Discord copy of backup codes says to keep them outside Discord too
        m.put(MessageKeys.DISCORD_BACKUP_CODES, Collections.singletonList("> New backup codes for `%player%` on"
                + " **%server%**. Every code works once; older codes no longer work:%nl%> %codes%"));
        // A6 follow-up (22 Nov, evening): commands are white (v3 palette) instead of aqua
        m.put(MessageKeys.STYLE_COMMAND, Collections.singletonList("&b&n%text%"));
        // A7 (owner, last item): the short subcommand names are the displayed ones (the long v3 names still work)
        merge(m, MessageKeys.LINK_DISABLED_HINT, "&8&l- &6Ask an administrator to add you with &f/discord2fa addToVerifyList&6.");
        merge(m, MessageKeys.BACKUP_NO_CODES_NOTICE, "&8&l- &6You have no backup codes. Type &f/discord2fa generateBackupCodes &6to get some, so you can still log in when Discord is not available.");
        merge(m, MessageKeys.BACKUP_CONFIRM_REPLACE, "&8&l- &6You still have &f%count% &6unused backup codes. Type &f/discord2fa generateBackupCodes confirm &6to replace them.");
        merge(m, MessageKeys.BACKUP_OFFER, "&8&l- &6Type &f/discord2fa generateBackupCodes &6now to get backup codes, so you can still log in when Discord is not available.");
        merge(m, MessageKeys.USAGE_ADD, "/%label% addToVerifyList <player> [Discord name|id|code]");
        merge(m, MessageKeys.USAGE_REMOVE, "/%label% removeFromVerifyList <player>");
        merge(m, MessageKeys.USAGE_RELEASE, "/%label% removeFromCheck <player>");
        merge(m, MessageKeys.USAGE_LIST, "/%label% verifyList [page]");
        merge(m, MessageKeys.SETUP_STEP_LINK, "invite the bot to your Discord server with the invite link above, then add yourself with /discord2fa addToVerifyList <your name> <your Discord ID> (or /discord2fa enable)");
        merge(m, MessageKeys.SETUP_STEP_LINK_ADMIN, "invite the bot to your Discord server with the invite link above, then add yourself with /discord2fa addToVerifyList <your name> <your Discord name>");
        merge(m, MessageKeys.HELP_ADD, "&f/discord2fa addToVerifyList <player> [name] &8- &6turn on 2FA");
        merge(m, MessageKeys.HELP_REMOVE, "&f/discord2fa removeFromVerifyList <player> &8- &6turn off 2FA");
        merge(m, MessageKeys.HELP_LIST, "&f/discord2fa verifyList [page] &8- &6players with 2FA, link codes");
        merge(m, MessageKeys.HELP_RELEASE, "&f/discord2fa removeFromCheck <player> &8- &6let in this time");
        merge(m, MessageKeys.HELP_BACKUP_OTHER, "&f/discord2fa generateBackupCodes <player> &8- &6new codes");
        merge(m, MessageKeys.HELP_RELOAD, "&f/discord2fa reloadConfig &8- &6reload config.yml");
        merge(m, MessageKeys.HELP_BACKUP, "&f/discord2fa generateBackupCodes &8- &6new backup codes");
        // 24 Nov: a username may end with a dot ("name...." read badly)
        merge(m, MessageKeys.ADMIN_SEARCHING, "&8&l- &6Searching Discord for &f%query%&6...");
        // Player HUD refresh. Only exact shipped values qualify, including the original v3 login prompts.
        String previousPrompt = " %nl% &8&l- &f&lHEY! &6You must be authenticated to connect! %nl% %nl%"
                + " &8&l- &6We sent a code, please check your discord direct messages! %nl%"
                + " &8&l- &6If the code has not been sent, check your direct message settings and try again. %nl%"
                + " &8&l- &6/auth <code> &6to authenticate yourself. %nl% &8&l- ";
        String v3Prompt = previousPrompt.replace("We sent", "We are sent").replace("messages!", "messages!.")
                .replace("sent, check", "sent,check");
        for (String prompt : new String[] {previousPrompt, v3Prompt}) {
            merge(m, MessageKeys.CHALLENGE_START_CODE, prompt + "&6You have %countdown% seconds! %nl%");
            merge(m, MessageKeys.CHALLENGE_COUNTDOWN, prompt + "&f%seconds% left! %nl%");
        }
        merge(m, MessageKeys.CHALLENGE_WRONG_CODE, "&8&l- &6Invalid code, Left rights:&f %rights%");
        merge(m, MessageKeys.CHALLENGE_WRONG_CODE, "&8&l- &6Invalid code,Left rights:&f %rights%");
        merge(m, MessageKeys.CHALLENGE_CODE_ACCEPTED,
                "&8&l- &6Successfully authenticated with your Discord account. Thanks for keeping your"
                        + " account secure.");
        merge(m, MessageKeys.CHALLENGE_BACKUP_ACCEPTED, "&8&l- &6You have used a backup code!");
        merge(m, MessageKeys.CHALLENGE_TIMEOUT_KICK,
                "&cYou are kicked from the server because &fauth countdown time &cis reached! &cLeft"
                        + " rights&8:&f %rights%");
        merge(m, MessageKeys.DISCORD_ADMIN_WRONG_CODE, "> `%player%` entered wrong code! Left rights: %left%");
        merge(m, MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED, "> `%player%` reached the right limit!");
        merge(m, MessageKeys.CHALLENGE_START_BUTTON,
                "%nl% &8&l- &f&lHEY! &6You must be authenticated to connect! %nl% %nl% &8&l- &6We sent a"
                        + " login request, please check your discord direct messages! %nl% &8&l- &6Press &aApprove"
                        + " &6there to authenticate yourself. %nl% &8&l- &6You have %countdown% seconds! %nl%");
        merge(m, MessageKeys.CHALLENGE_START_LOCKED,
                "%nl% &8&l- &f&lHEY! &6You must be authenticated to connect! %nl% %nl% &8&l- &6Too many"
                        + " wrong codes were entered for this account, codes are locked for a while. %nl% &8&l-"
                        + " &6Press &aApprove &6in your discord direct messages or use &f/auth <backup code>&6. %nl%"
                        + " &8&l- &6You have %countdown% seconds! %nl%");
        merge(m, MessageKeys.CHALLENGE_COUNTDOWN_BAR, "&6Verify your login: &f%seconds%s");
        merge(m, MessageKeys.CHALLENGE_ATTEMPTS_EXHAUSTED_KICK,
                "&cYou are kicked from the server because you &freached the right limit&c!");
        merge(m, MessageKeys.CHALLENGE_BOT_UNAVAILABLE,
                "&8&l- &cThe bot connection failed, so no code can be sent!%nl%&8&l- &6Use &f/auth <backup"
                        + " code> &6to authenticate yourself, or join again later.");
        merge(m, MessageKeys.LOGIN_APPROVE_HINT, "&8&l- &6Or press &aApprove &6in that Discord message.");
        merge(m, MessageKeys.LOGIN_AFTER_LOGIN_PLUGIN,
                "&8&l- &6Password accepted. Now confirm this login with Discord, step 2 of 2.");
        merge(m, MessageKeys.BACKUP_NO_CODES_NOTICE,
                "&8&l- &6You have no backup codes. Type &f/discord2fa backup &6to get some, so you can"
                        + " still log in when Discord is not available.");
        merge(m, MessageKeys.BACKUP_NO_CODES_NOTICE_CLICK, "&8&l- &6You have no backup codes yet.");
        merge(m, MessageKeys.STATUS_HEADER, "&6&lDiscord2FA&8&l -&f&l Status");
        merge(m, MessageKeys.STATUS_LINKED, "&8&l- &6Discord: &aenabled &f(%discord%)");
        merge(m, MessageKeys.STATUS_LINKED_DISCORDSRV,
                "&8&l- &6Discord: &aenabled through DiscordSRV &f(%discord%)");
        merge(m, MessageKeys.STATUS_NOT_LINKED, "&8&l- &6Discord: &cnot enabled &f- type /discord2fa enable");
        merge(m, MessageKeys.STATUS_NOT_LINKED_ADMIN,
                "&8&l- &6Discord: &cnot enabled &f- ask an administrator to add you");
        merge(m, MessageKeys.STATUS_TRUSTED_IP, "&8&l- &6Trusted IP until: &f%until%");
        merge(m, MessageKeys.STATUS_NO_TRUSTED_IP, "&8&l- &6Trusted IP: &fnone");
        merge(m, MessageKeys.STATUS_BACKUP_CODES, "&8&l- &6Backup codes left: &f%count%");
        merge(m, MessageKeys.HELP_HEADER, "&8&m-----&r &6&lDiscord2FA&8&l -&f&l Help &8&m-----");
        merge(m, MessageKeys.HELP_GROUP_YOU, "&6Your commands:");
        merge(m, MessageKeys.HELP_ENABLE, "&f/discord2fa enable &8- &6turn on Discord 2FA for your account");
        merge(m, MessageKeys.HELP_STATUS, "&f/discord2fa status &8- &6your 2FA, trusted IP and backup codes");
        merge(m, MessageKeys.HELP_BACKUP, "&f/discord2fa backup &8- &6new backup codes");
        merge(m, MessageKeys.HELP_DISABLE, "&f/discord2fa disable &8- &6turn off Discord 2FA");
        merge(m, MessageKeys.HELP_AUTH, "&f/auth <code> &8- &6answer a login check (code or backup code)");
        merge(m, MessageKeys.HELP_CLICK_HINT, "&8Click a command to use it.");
        merge(m, MessageKeys.TITLE_HOLD_SUBTITLE, "&fCheck your Discord messages");
        merge(m, MessageKeys.TITLE_HOLD_SUBTITLE_BACKUP, "&fUse /auth <backup code>");
        merge(m, MessageKeys.TITLE_SUCCESS, "&6&lDiscord 2FA");
        merge(m, MessageKeys.TITLE_SUCCESS_SUBTITLE, "&aLogin confirmed");
        merge(m, MessageKeys.LOGIN_REMINDER, "&8&l- &6Confirm the login in Discord: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_REMINDER_CODE, "&8&l- &6Type &f/auth <code> &6from Discord: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_REMINDER_BOTH,
                "&8&l- &6Approve in Discord or type &f/auth <code>&6: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_REMINDER_BACKUP, "&8&l- &6Use &f/auth <backup code>&6: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_REMINDER_CHANNEL,
                "&8&l- &6Approve in the verification channel: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_REMINDER_LOCKED,
                "&8&l- &6Approve or use &f/auth <backup code>&6: &f%seconds% left!");
        merge(m, MessageKeys.LOGIN_BACKUP_CODES_LEFT, "&8&l- &6Backup codes left: &f%count%");
        merge(m, MessageKeys.CHALLENGE_COUNTDOWN_SHORT, "&8&l- &f%seconds% left!");
        // Restore the original gold accent on servers that loaded the aqua snapshot.
        merge(m, MessageKeys.CHALLENGE_START_BOTH,
                " &b&lDiscord 2FA &8| &fVerify your login%nl% &7We sent a code to your Discord DMs.%nl% &f/auth <code>&8 | &7%countdown% seconds left");
        merge(m, MessageKeys.CHALLENGE_START_BUTTON,
                "&b&lDiscord 2FA &8| &fVerify your login%nl% &7Press &aApprove &7in your Discord DMs within &f%countdown%s&7.");
        merge(m, MessageKeys.CHALLENGE_COUNTDOWN_BAR, "&b&l2FA &8| &f%seconds%s &7left");
        merge(m, MessageKeys.CHALLENGE_COUNTDOWN_SHORT, "&b%seconds% &7left");
        merge(m, MessageKeys.LOGIN_REMINDER, "&b%seconds% left &8| &7Confirm your login in Discord.");
        merge(m, MessageKeys.LOGIN_REMINDER_CODE, "&b%seconds% left &8| &7Enter &f/auth <code> &7from Discord.");
        merge(m, MessageKeys.LOGIN_REMINDER_BOTH, "&b%seconds% left &8| &7Approve in Discord or use &f/auth <code>");
        merge(m, MessageKeys.LOGIN_REMINDER_BACKUP, "&b%seconds% left &8| &7Use &f/auth <backup code>");
        merge(m, MessageKeys.LOGIN_REMINDER_CHANNEL, "&b%seconds% left &8| &7Approve in the verification channel.");
        merge(m, MessageKeys.LOGIN_REMINDER_LOCKED, "&b%seconds% left &8| &7Approve or use &f/auth <backup code>");
        merge(m, MessageKeys.STATUS_HEADER, "&b&lDiscord 2FA &8| &f&lStatus");
        merge(m, MessageKeys.HELP_HEADER, "&b&lDiscord 2FA &8| &f&lHelp");
        merge(m, MessageKeys.HELP_GROUP_YOU, "&bYour commands");
        merge(m, MessageKeys.TITLE_HOLD, "&b&lDiscord &f&l2FA");
        merge(m, MessageKeys.TITLE_HOLD_SUBTITLE, "&fCheck your &bDiscord DMs");
        merge(m, MessageKeys.TITLE_HOLD_SUBTITLE_BACKUP, "&fUse &b/auth <backup code>");
        SUPERSEDED_DEFAULTS = Collections.unmodifiableMap(m);
    }

    /** Adds older defaults of {@code key} to the superseded list (keeps those already there). */
    private static void merge(Map<String, List<String>> m, String key, String... values) {
        List<String> list = new java.util.ArrayList<>(m.getOrDefault(key, Collections.<String>emptyList()));
        for (String v : values) {
            if (!list.contains(v)) {
                list.add(v);
            }
        }
        m.put(key, Collections.unmodifiableList(list));
    }

    /** @return true if {@code value} is an older shipped default of {@code key} (see {@link #SUPERSEDED_DEFAULTS}) */
    static boolean isSupersededDefault(String key, String value) {
        List<String> old = SUPERSEDED_DEFAULTS.get(key);
        return old != null && value != null && old.contains(key.startsWith("v4-messages.") ? value.trim() : value);
    }

    private static String text(Object v) {
        if (v instanceof List<?>) {
            StringBuilder sb = new StringBuilder();
            for (Object o : (List<?>) v) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(o == null ? "" : String.valueOf(o));
            }
            return sb.toString();
        }
        return v == null ? "" : String.valueOf(v);
    }

    /** @return the bundled texts only (fallback when everything else failed) */
    static Map<String, String> bundledMap(Function<String, InputStream> resources, Logger logger) {
        try {
            return map(parseOrEmpty(bundledText(resources, logger), "bundled " + FILE, logger), null, logger);
        } catch (RuntimeException e) {
            return new LinkedHashMap<>();
        }
    }

    private static String bundledText(Function<String, InputStream> resources, Logger logger) {
        try (InputStream in = resources == null ? null : resources.apply(FILE)) {
            if (in == null) {
                logger.severe("The bundled " + FILE + " is missing from the plugin jar.");
                return null;
            }
            return YamlFiles.readText(in);
        } catch (IOException e) {
            logger.severe("The bundled " + FILE + " could not be read (" + e.getClass().getSimpleName() + ").");
            return null;
        }
    }

    private static YamlConfiguration parseOrEmpty(String text, String what, Logger logger) {
        if (text == null) {
            return new YamlConfiguration();
        }
        try {
            return YamlFiles.parse(text);
        } catch (InvalidConfigurationException e) {
            logger.severe(what + " is not valid YAML" + where(e) + ".");
            return new YamlConfiguration();
        }
    }

    /** @return {@code " (line L, column C)"} from a parser error, or "" (the message itself may quote content) */
    static String where(Exception e) {
        String m = e.getMessage();
        if (m == null) {
            return "";
        }
        Matcher matcher = YAML_MARK.matcher(m);
        String last = null;
        while (matcher.find()) {
            last = "line " + matcher.group(1) + ", column " + matcher.group(2);
        }
        return last == null ? "" : " (" + last + ")";
    }

    /** Writes bytes to a temp file next to {@code target} and moves it in place, refusing to replace a file. */
    static void writeNew(File target, byte[] bytes) throws IOException {
        Path t = target.toPath().toAbsolutePath();
        Path dir = t.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Path tmp = (dir == null ? t.getFileSystem().getPath(".") : dir)
                .resolve(target.getName() + "." + Long.toHexString(System.nanoTime()) + ".tmp");
        try {
            Files.write(tmp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            if (Files.exists(t)) {
                throw new FileAlreadyExistsException(t.toString());
            }
            try {
                Files.move(tmp, t, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, t);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
