package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A6.2: one visual language for clickable chat, built from the style keys {@code v4-messages.style.*} and the
 * button labels {@code v4-messages.button.*}:
 * <ul>
 *   <li>a command the player can click: {@code style.command} inside a sentence (default underlined white),
 *       {@code style.command-list} for the command of a help line (default white), hover says what the click does
 *       ({@link #commandParts});</li>
 *   <li>an action: a button {@code style.button} around {@code style.button-label} (default {@code &8[&a&lCopy&8]})
 *       ({@link #button});</li>
 *   <li>a secret (backup code, link code): {@code style.secret} (bold white) and a {@code [Copy]} button, only where
 *       copy works ({@link Clickable#canCopy}); never {@code suggest_command} on a secret.</li>
 * </ul>
 * Nothing looks clickable where the click is unavailable: for a recipient without {@link Clickable#canClick} (the
 * console, a server without chat components, a Bedrock player) the caller's plain line is sent unchanged, and that
 * line always says what to type. A v3 text keeps its text: a command inside it is made clickable by pattern (for
 * instance {@code /auth <code>} inside {@code messages.auth-message.format-1}), only where the owner's text still
 * contains it; mentions of the plugin's own commands are made clickable on the send path by
 * {@link CommandMentions}. Main thread (like {@link Clickable}).
 */
public final class ChatStyle {

    private ChatStyle() {
    }

    /** A command found in a line by pattern, and what a click on it does. */
    public static final class Rule {
        final Pattern pattern;
        final String command;
        final boolean run;
        final String hover;

        /**
         * @param pattern the visible text of the command (group 0; trailing white space is never styled)
         * @param command what the click runs or suggests; null = the matched text itself
         * @param run     run_command (argument-less, harmless commands only) instead of suggest_command
         * @param hover   rendered hover text
         */
        public Rule(Pattern pattern, String command, boolean run, String hover) {
            this.pattern = pattern;
            this.command = command;
            this.run = run;
            this.hover = hover;
        }
    }

    // ------------------------------------------------------------------ rendering (pure, tested)

    /** @return {@code style.command} around {@code text} */
    public static String command(Messages m, String text) {
        return m.get(MessageKeys.STYLE_COMMAND, "text", text);
    }

    /**
     * @param styleKey {@code style.command} (a command inside a sentence) or {@code style.command-list} (the command
     *                 of a help line)
     * @return that style around {@code text}
     */
    public static String command(Messages m, String styleKey, String text) {
        return m.get(styleKey, "text", text);
    }

    /** @return {@code style.secret} around {@code text} */
    public static String secret(Messages m, String text) {
        return m.get(MessageKeys.STYLE_SECRET, "text", text);
    }

    /**
     * @param labelKey key of the label ({@code v4-messages.button.*})
     * @return the button text: {@code style.button} around {@code style.button-label} around the label
     */
    public static String buttonText(Messages m, String labelKey) {
        // placeholder values lose their colour codes (Messages sanitises them), so the parts are joined afterwards
        String label = m.get(MessageKeys.STYLE_BUTTON_LABEL, "text", "").replace("", m.get(labelKey));
        return m.get(MessageKeys.STYLE_BUTTON, "text", "").replace("", label);
    }

    /**
     * A7: as {@link #buttonText} for a label that is already rendered (it has a placeholder of its own).
     *
     * @param label the rendered label
     * @return the button text
     */
    public static String buttonTextOf(Messages m, String label) {
        String styled = m.get(MessageKeys.STYLE_BUTTON_LABEL, "text", "\uE010").replace("\uE010", label);
        return m.get(MessageKeys.STYLE_BUTTON, "text", "\uE011").replace("\uE011", styled);
    }

    /** @return a button part without click (the caller adds run / suggest / copy) */
    public static Clickable.Part button(Messages m, String labelKey, String hover) {
        return Clickable.Part.text(buttonText(m, labelKey)).hover(hover);
    }

    /** @return a reset-and-space part that separates a button from what is before it */
    public static Clickable.Part gap() {
        return Clickable.Part.text(ChatColor.RESET + " ");
    }

    /**
     * Splits a rendered line so that every match of a rule becomes a clickable part in the command style; the text
     * around keeps its own colours (the part after a command starts with a reset and the colours that were active
     * before, so the underline never runs on).
     *
     * @param line  a rendered line ({@code §} codes)
     * @param rules what to find; the earliest match wins, matches do not overlap
     * @return the parts (one plain part when nothing matches)
     */
    public static Clickable.Part[] commandParts(Messages m, String line, List<Rule> rules) {
        return commandParts(m, line, rules, MessageKeys.STYLE_COMMAND);
    }

    /**
     * {@link #commandParts(Messages, String, List)} with the command in {@code styleKey} (A6 follow-up: the help
     * lines use {@code style.command-list}).
     */
    public static Clickable.Part[] commandParts(Messages m, String line, List<Rule> rules, String styleKey) {
        String text = line == null ? "" : line;
        List<Clickable.Part> out = new ArrayList<>();
        int pos = 0;
        StringBuilder before = new StringBuilder();
        while (pos < text.length()) {
            int bestStart = -1;
            int bestEnd = -1;
            Rule best = null;
            for (Rule r : rules) {
                Matcher mt = r.pattern.matcher(text);
                if (mt.find(pos)) {
                    int end = mt.end();
                    while (end > mt.start() && Character.isWhitespace(text.charAt(end - 1))) {
                        end--;
                    }
                    if (end > mt.start() && (bestStart < 0 || mt.start() < bestStart)) {
                        bestStart = mt.start();
                        bestEnd = end;
                        best = r;
                    }
                }
            }
            if (best == null) {
                break;
            }
            String prefix = text.substring(pos, bestStart);
            if (!ChatColor.stripColor(prefix).isEmpty()) { // colour codes alone: the styled command sets its own
                out.add(Clickable.Part.text(restore(before.toString()) + prefix));
            }
            String visible = text.substring(bestStart, bestEnd);
            before.append(prefix);
            String colorsBefore = ChatColor.getLastColors(before.toString());
            before.append(visible);
            String cmd = best.command == null ? ChatColor.stripColor(visible) : best.command;
            Clickable.Part part = Clickable.Part.text(command(m, styleKey, ChatColor.stripColor(visible)))
                    .hover(best.hover);
            out.add(best.run ? part.run(cmd) : part.suggest(cmd));
            // after the command: back to the colours that were active before it
            before.setLength(0);
            before.append(ChatColor.RESET).append(colorsBefore);
            pos = bestEnd;
        }
        if (pos < text.length()) {
            out.add(Clickable.Part.text(restore(before.toString()) + text.substring(pos)));
        }
        if (out.isEmpty()) {
            out.add(Clickable.Part.text(text));
        }
        return out.toArray(new Clickable.Part[0]);
    }

    /** The colour prefix for the text after a styled command ({@code before} is "§r" + colours, or plain text). */
    private static String restore(String before) {
        return before.startsWith(String.valueOf(ChatColor.RESET)) ? before : "";
    }

    /** @return whether any rule matches the line */
    static boolean matches(String line, List<Rule> rules) {
        for (Rule r : rules) {
            if (line != null && r.pattern.matcher(line).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param parts the clickable parts
     * @param tail  further parts (buttons) appended after a {@link #gap()}
     * @return the joined array
     */
    public static Clickable.Part[] withButtons(Clickable.Part[] parts, Clickable.Part... tail) {
        List<Clickable.Part> out = new ArrayList<>(Arrays.asList(parts));
        for (Clickable.Part p : tail) {
            if (p != null) {
                out.add(gap());
                out.add(p);
            }
        }
        return out.toArray(new Clickable.Part[0]);
    }

    // ------------------------------------------------------------------ sending

    /**
     * Sends the lines of a message; every line with a rule match gets clickable commands where {@code to} can click.
     * Lines without a match, and every line for a recipient who cannot click, are sent as they are.
     *
     * @param to    recipient
     * @param lines rendered lines
     * @param rules what to make clickable
     */
    public static void sendLines(CommandSender to, Messages m, List<String> lines, List<Rule> rules) {
        boolean click = Clickable.canClick(to);
        for (String line : lines) {
            if (click && matches(line, rules)) {
                Clickable.sendStyled(to, line, commandParts(m, line, rules));
            } else {
                ChatSpacing.sendLine(to, line);
            }
        }
    }

    /**
     * Sends a message whose {@code /auth} hint is clickable (A6.2: the hold instruction, reminders, backup hints).
     * Since the A6 follow-up this is {@link Messages#send}: {@link CommandMentions} makes every mention of the
     * plugin's commands clickable on the one send path, {@code /auth <code>} included.
     *
     * @param to           recipient
     * @param key          message key
     * @param placeholders alternating names and values
     */
    public static void sendWithAuthHint(CommandSender to, Messages m, String key, String... placeholders) {
        m.send(to, key, placeholders);
    }

    /**
     * A7: a message whose clickable and plain forms are the SAME text: every line but the last as it is, the last
     * line with the buttons for recipients who can click (plain otherwise, and plain if the components fail).
     *
     * @param to           recipient
     * @param key          the text
     * @param buttons      the buttons (with their clicks)
     * @param placeholders placeholders
     */
    public static void sendWithButtons(CommandSender to, Messages m, String key, Clickable.Part[] buttons,
                                       String... placeholders) {
        List<String> lines = m.lines(key, placeholders);
        if (lines.isEmpty()) {
            return; // switched off ('')
        }
        for (int i = 0; i < lines.size() - 1; i++) {
            ChatSpacing.sendLine(to, lines.get(i));
        }
        String last = lines.get(lines.size() - 1);
        if (!Clickable.canClick(to)) {
            ChatSpacing.sendLine(to, last);
            return;
        }
        Clickable.sendStyled(to, last, withButtons(new Clickable.Part[] {Clickable.Part.text(last)}, buttons));
    }

    /**
     * A prompt that has a clickable form with buttons and a plain form that says what to type (A6.2): recipients
     * who can click get the lines of {@code clickKey} with the buttons after its last line; everyone else gets
     * {@code plainKey} unchanged.
     *
     * @param to           recipient
     * @param plainKey     the text for recipients who cannot click
     * @param clickKey     the text before the buttons (empty = the buttons alone on one line)
     * @param buttons      the buttons (with their clicks)
     * @param placeholders placeholders of both texts
     */
    public static void sendPrompt(CommandSender to, Messages m, String plainKey, String clickKey,
                                  Clickable.Part[] buttons, String... placeholders) {
        if (!Clickable.canClick(to)) {
            m.send(to, plainKey, placeholders);
            return;
        }
        if (m.get(plainKey, placeholders).isEmpty()) {
            return; // the owner switched the message off ('')
        }
        List<String> lines = m.lines(clickKey, placeholders);
        if (lines.isEmpty()) {
            lines = java.util.Collections.singletonList("");
        }
        for (int i = 0; i < lines.size() - 1; i++) {
            ChatSpacing.sendLine(to, lines.get(i));
        }
        String last = lines.get(lines.size() - 1);
        Clickable.Part[] head = last.isEmpty() ? new Clickable.Part[0] : new Clickable.Part[] {Clickable.Part.text(last)};
        Clickable.Part[] all = withButtons(head, buttons);
        if (head.length == 0 && all.length > 0) {
            all = Arrays.copyOfRange(all, 1, all.length); // no gap before a button that starts the line
        }
        // if the components fail at send time, the plain text (what to type) replaces the line: never a dead button
        Clickable.sendStyled(to, m.get(plainKey, placeholders), all);
    }
}
