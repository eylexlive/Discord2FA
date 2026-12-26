package io.github.eylexlive.discord2fa.core;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;

/**
 * Command whitelist matching for held players (spec 7: "command whitelist matches the first token
 * case-insensitively, including {@code plugin:command} namespaced forms"). No Bukkit or JDA imports.
 * Pure functions, thread-safe.
 */
public final class CommandWhitelist {

    private CommandWhitelist() {
    }

    /** Labels of {@code /auth} (plugin.yml name and aliases), lower case. */
    public static final Set<String> AUTH_LABELS = Java8.setOf("auth", "dcauth");

    /**
     * Labels of {@code /discord2fa} (plugin.yml name and aliases: v3 {@code dc2fa}, {@code dca}; v4 {@code d2fa}), lower case. Both {@code Restrictions} and
     * {@code MainCommand} use this set for the held-sender rule.
     */
    public static final Set<String> MAIN_LABELS = Java8.setOf("discord2fa", "dc2fa", "dca", "d2fa");

    /**
     * Namespace of a command line's first token ({@code "/AuthMe:login x"} → {@code "authme"}), lower case;
     * everything before the last {@code ':'}. Used by {@code Restrictions} to accept a namespaced form only for
     * the plugin that owns the whitelisted command (see its contract).
     *
     * @param commandLine raw command line, may be null
     * @return the namespace, empty if the token has none
     */
    public static String namespace(String commandLine) {
        if (commandLine == null) {
            return "";
        }
        String s = stripOneSlash(commandLine);
        int space = indexOfWhitespace(s);
        String first = space < 0 ? s : s.substring(0, space);
        if (first.startsWith("/")) {
            return ""; // '//x': the command named '/x', no plugin namespace (FIX security-whitelist-double-slash)
        }
        int colon = first.lastIndexOf(':');
        return colon < 0 ? "" : first.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    /**
     * Root command label of a command line: strips the leading {@code /}, takes the first whitespace-separated
     * token, removes a {@code namespace:} prefix (everything up to the last {@code ':'}) and lower-cases it.
     * {@code "/Discord2FA:D2FA link"} → {@code "d2fa"}.
     *
     * @param commandLine raw message from {@code PlayerCommandPreprocessEvent#getMessage()}, may be null
     * @return the label, empty if none
     */
    public static String rootLabel(String commandLine) {
        if (commandLine == null) {
            return "";
        }
        String s = stripOneSlash(commandLine);
        int space = indexOfWhitespace(s);
        String first = space < 0 ? s : s.substring(0, space);
        if (first.startsWith("/")) {
            // FIX security-whitelist-double-slash: Bukkit strips exactly one '/', so '//l' runs the command named
            // '/l' (WorldEdit style), not 'l'; the label keeps its slash and matches no whitelist entry
            return first.toLowerCase(Locale.ROOT);
        }
        int colon = first.lastIndexOf(':');
        if (colon >= 0) {
            first = first.substring(colon + 1);
        }
        return first.toLowerCase(Locale.ROOT);
    }

    /**
     * Arguments after the root label, split on whitespace.
     *
     * @param commandLine raw command line
     * @return arguments (possibly empty array)
     */
    public static String[] arguments(String commandLine) {
        if (commandLine == null) {
            return new String[0];
        }
        String s = stripOneSlash(commandLine);
        int space = indexOfWhitespace(s);
        if (space < 0) {
            return new String[0];
        }
        String rest = Java8.strip(s.substring(space));
        return rest.isEmpty() ? new String[0] : rest.split("\\s+");
    }

    /**
     * @param commandLine raw command line
     * @param allowed     allowed root labels ({@code canceled-events.command-use.whitelisted-commands}); compared case-insensitively,
     *                    entries may themselves carry a leading {@code /} or a namespace
     * @return true if the root label of {@code commandLine} is allowed
     */
    public static boolean isAllowed(String commandLine, Collection<String> allowed) {
        String label = rootLabel(commandLine);
        if (label.isEmpty() || allowed == null) {
            return false;
        }
        for (String a : allowed) {
            if (a != null && label.equals(rootLabel(a))) {
                return true;
            }
        }
        return false;
    }

    private static int indexOfWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    /** Trims and removes exactly one leading {@code /}, as CraftBukkit does before dispatching. */
    private static String stripOneSlash(String commandLine) {
        String s = Java8.strip(commandLine);
        return s.startsWith("/") ? s.substring(1) : s;
    }
}
