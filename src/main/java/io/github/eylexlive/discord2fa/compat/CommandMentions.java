package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import org.bukkit.ChatColor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * A6 follow-up (22 Nov, evening): every mention of one of this plugin's own commands in a chat line to a player who
 * can click is clickable, wherever the line comes from (v3 or v4 text, default or customised). One mechanism for all
 * chat: {@link ChatSpacing#sendLine} hands a plain line with a mention to {@link Clickable#sendStyled}, and
 * {@link Clickable} splits the click-less parts of every line it sends ({@link #expand}).
 *
 * <h2>What counts as a mention</h2>
 * {@code /auth}, {@code /dcauth}, {@code /discord2fa}, {@code /dc2fa}, {@code /dca}, {@code /d2fa} (any case), at the
 * start of the line or after white space or an opening bracket / quote (never inside a word, a URL path or
 * {@code /link code:}), followed by the end of the line, white space, a colour code or punctuation. The mention goes on
 * over its arguments, each separated by one space: for the {@code /discord2fa} family first a known subcommand, then
 * {@code <placeholder>} / {@code [optional]} arguments and literal page numbers or {@code confirm}; for {@code /auth}
 * only placeholders (a literal code is never part of a mention). It stops at punctuation, a colour code (the sentence
 * colour coming back), any other word, or the end of the line.
 *
 * <h2>What the click does</h2>
 * Always {@code suggest_command} (never run): the command up to the first placeholder, plus a space when arguments
 * follow or the subcommand needs one ({@code /discord2fa addToVerifyList} suggests
 * {@code "/discord2fa addToVerifyList "}; {@code /auth <code>} suggests {@code "/auth "}). The span is drawn in
 * {@code style.command}; the hover is {@code button.auth-hover} for {@code /auth}, {@code help.hover-suggest}
 * otherwise. The text after the span gets its colours back, so the words stay the owner's words.
 *
 * <h2>What is never touched</h2>
 * Parts that have a click of their own (help lines, buttons, explicit rules), whole lines that carry a copy click (a
 * secret: backup and link codes), recipients who cannot click ({@link Clickable#canClick}), and other plugins'
 * commands. Off until {@link #install} (plugin enable; tests).
 */
public final class CommandMentions {

    /** The plugin's command labels (plugin.yml: auth + dcauth, discord2fa + dc2fa, dca, d2fa). */
    static final Set<String> LABELS = new HashSet<>(Arrays.asList("auth", "dcauth", "discord2fa", "dc2fa", "dca",
            "d2fa"));
    /** Labels of {@code /auth}: no subcommand, arguments are always placeholders. */
    static final Set<String> AUTH_LABELS = new HashSet<>(Arrays.asList("auth", "dcauth"));
    /** Subcommands of {@code /discord2fa}, v3 and v4 spellings, lower case ({@code MainCommand.SUBCOMMANDS}). */
    static final Set<String> SUBCOMMANDS = new HashSet<>(Arrays.asList("addtoverifylist", "removefromverifylist",
            "verifylist", "removefromcheck", "generatebackupcodes", "reloadconfig", "enable", "disable", "add",
            "remove", "list", "release", "backup", "reload", "link", "unlink", "status", "info", "setup", "untrust",
            "help"));
    /** Subcommands that always need an argument (the suggestion ends with a space). */
    static final Set<String> NEEDS_ARGUMENT = new HashSet<>(Arrays.asList("addtoverifylist", "add",
            "removefromverifylist", "remove", "removefromcheck", "release", "info", "untrust"));

    private static volatile Supplier<Messages> texts;

    private CommandMentions() {
    }

    /** One mention: the span {@code [start, end)} of the line and what a click puts in the chat box. */
    public static final class Mention {
        public final int start;
        public final int end;
        public final String suggestion;
        final boolean auth;

        Mention(int start, int end, String suggestion, boolean auth) {
            this.start = start;
            this.end = end;
            this.suggestion = suggestion;
            this.auth = auth;
        }

        @Override
        public String toString() {
            return "Mention[" + start + "," + end + " -> '" + suggestion + "']";
        }
    }

    /**
     * Turns the linkifier on (plugin enable).
     *
     * @param messages the current texts (style and hover keys); null = off
     */
    public static void install(Supplier<Messages> messages) {
        texts = messages;
    }

    /** Turns the linkifier off (plugin disable, tests). */
    public static void reset() {
        texts = null;
    }

    private static Messages messages() {
        Supplier<Messages> s = texts;
        if (s == null) {
            return null;
        }
        try {
            return s.get();
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ parser (pure)

    /**
     * @param line a rendered line ({@code §} codes)
     * @return the mentions of the plugin's commands, left to right (empty when none)
     */
    public static List<Mention> find(String line) {
        if (line == null || line.indexOf('/') < 0) {
            return Collections.emptyList();
        }
        List<Mention> out = new ArrayList<>();
        int i = 0;
        while ((i = line.indexOf('/', i)) >= 0) {
            Mention m = mentionAt(line, i);
            if (m == null) {
                i++;
            } else {
                out.add(m);
                i = m.end;
            }
        }
        return out;
    }

    private static Mention mentionAt(String line, int slash) {
        if (!startsFree(line, slash)) {
            return null;
        }
        int k = slash + 1;
        while (k < line.length() && Character.isLetterOrDigit(line.charAt(k))) {
            k++;
        }
        String label = line.substring(slash + 1, k);
        String lower = label.toLowerCase(Locale.ROOT);
        if (!LABELS.contains(lower) || !endsFree(line, k)) {
            return null;
        }
        boolean auth = AUTH_LABELS.contains(lower);
        StringBuilder suggestion = new StringBuilder(line.substring(slash, k));
        int end = k;
        String sub = null;
        boolean placeholders = false;
        while (end + 1 < line.length() && line.charAt(end) == ' ') {
            int t = end + 1;
            char c = line.charAt(t);
            int tokenEnd;
            if (c == '<' || c == '[') {
                tokenEnd = closing(line, t, c == '<' ? '>' : ']');
                if (tokenEnd < 0) {
                    break;
                }
                placeholders = true;
            } else {
                tokenEnd = t;
                while (tokenEnd < line.length() && isWordChar(line.charAt(tokenEnd))) {
                    tokenEnd++;
                }
                if (tokenEnd == t || !endsFree(line, tokenEnd) || auth || placeholders) {
                    break;
                }
                String word = line.substring(t, tokenEnd);
                String w = word.toLowerCase(Locale.ROOT);
                if (sub == null && SUBCOMMANDS.contains(w)) {
                    sub = w;
                } else if (sub == null || !(isNumber(w) || "confirm".equals(w))) {
                    break;
                }
                suggestion.append(' ').append(word);
            }
            end = tokenEnd;
        }
        if (auth || placeholders || (sub != null && NEEDS_ARGUMENT.contains(sub))) {
            suggestion.append(' ');
        }
        return new Mention(slash, end, suggestion.toString(), auth);
    }

    /** The visible character before {@code i} (colour codes skipped) is absent, white space or an opening mark. */
    private static boolean startsFree(String line, int i) {
        int j = i - 1;
        while (j >= 1 && line.charAt(j - 1) == ChatColor.COLOR_CHAR) {
            j -= 2;
        }
        if (j < 0) {
            return true;
        }
        char c = line.charAt(j);
        return Character.isWhitespace(c) || c == '(' || c == '"' || c == '\'' || c == '`';
    }

    /** What follows a label or a word: end, white space, a colour code or punctuation (not part of a path/word). */
    private static boolean endsFree(String line, int k) {
        if (k >= line.length()) {
            return true;
        }
        char c = line.charAt(k);
        if (Character.isWhitespace(c) || c == ChatColor.COLOR_CHAR) {
            return true;
        }
        if (isWordChar(c) || c == '/' || c == ':' || c == '=' || c == '?' && k + 1 < line.length()
                && Character.isLetterOrDigit(line.charAt(k + 1))) {
            return false;
        }
        if (c == '.' && k + 1 < line.length() && Character.isLetterOrDigit(line.charAt(k + 1))) {
            return false; // "/auth.html"
        }
        return true;
    }

    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-';
    }

    private static boolean isNumber(String w) {
        for (int i = 0; i < w.length(); i++) {
            if (!Character.isDigit(w.charAt(i))) {
                return false;
            }
        }
        return !w.isEmpty();
    }

    /** @return the index after the closing mark of a {@code <..>} / {@code [..]} argument, or -1 */
    private static int closing(String line, int open, char close) {
        char opening = line.charAt(open);
        for (int i = open + 1; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == close) {
                return i == open + 1 ? -1 : i + 1;
            }
            if (c == opening || c == ChatColor.COLOR_CHAR) {
                return -1;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ parts

    /**
     * @param line a rendered line
     * @return true if the linkifier is on and the line mentions one of the plugin's commands
     */
    static boolean wanted(String line) {
        return texts != null && !find(line).isEmpty();
    }

    /**
     * Splits every click-less part of a line at the mentions in it (see the class doc). A line with a copy click
     * (a secret) and a linkifier that is off give the parts back unchanged.
     *
     * @param parts the parts of one line (legacy text, colours carry from part to part)
     * @return the parts with each mention as its own suggest part
     */
    static Clickable.Part[] expand(Clickable.Part[] parts) {
        Messages m = messages();
        if (m == null || parts == null || parts.length == 0) {
            return parts;
        }
        for (Clickable.Part p : parts) {
            if (p != null && p.click == Clickable.Click.COPY) {
                return parts;
            }
        }
        List<Clickable.Part> out = new ArrayList<>();
        StringBuilder before = new StringBuilder(); // the legacy line so far (for the colours to restore)
        boolean changed = false;
        for (Clickable.Part p : parts) {
            if (p == null) {
                continue;
            }
            String text = Clickable.colors(p.text);
            List<Mention> found = p.click == null ? find(text) : Collections.<Mention>emptyList();
            if (found.isEmpty()) {
                out.add(p);
                before.append(text);
                continue;
            }
            changed = true;
            int pos = 0;
            String restore = "";
            for (Mention mention : found) {
                String prefix = text.substring(pos, mention.start);
                if (!prefix.isEmpty()) {
                    out.add(withHover(Clickable.Part.text(restore + prefix), p.hover));
                }
                before.append(prefix);
                String colorsBefore = ChatColor.getLastColors(before.toString());
                String visible = ChatColor.stripColor(text.substring(mention.start, mention.end));
                out.add(Clickable.Part.text(m.get(MessageKeys.STYLE_COMMAND, "text", visible))
                        .hover(m.get(mention.auth ? MessageKeys.BUTTON_AUTH_HOVER : MessageKeys.HELP_HOVER_SUGGEST))
                        .suggest(mention.suggestion));
                before.append(text, mention.start, mention.end);
                restore = ChatColor.RESET + colorsBefore;
                before.append(restore);
                pos = mention.end;
            }
            if (pos < text.length()) {
                out.add(withHover(Clickable.Part.text(restore + text.substring(pos)), p.hover));
                before.append(text.substring(pos));
            }
        }
        return changed ? out.toArray(new Clickable.Part[0]) : parts;
    }

    private static Clickable.Part withHover(Clickable.Part part, String hover) {
        return hover == null ? part : part.hover(hover);
    }
}
