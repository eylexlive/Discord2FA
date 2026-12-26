package io.github.eylexlive.discord2fa.core;

/**
 * A7.1: text chosen by other people (Discord usernames, display names, server nicknames, server names) made safe for
 * Minecraft chat, the console and Discord messages, and cut to a pixel width. No Bukkit or JDA imports.
 *
 * <h2>What {@link #clean} removes or changes</h2>
 * <ul>
 *   <li>{@code §} (no colour codes, no formatting; {@code &} is harmless because placeholders are filled in AFTER the
 *       {@code &} translation, {@code config.Messages#get}) and every control or invisible formatting character
 *       (C0/C1 controls incl. line breaks, zero-width characters, bidi overrides, line/paragraph separators,
 *       private-use and unassigned characters);</li>
 *   <li>runs of white space become one space; leading and trailing spaces go;</li>
 *   <li>{@code /} becomes {@code |}: a {@code /discord2fa ...} or {@code /auth} inside a name would otherwise be made
 *       clickable by {@code compat.CommandMentions} (every chat line passes through it), and other plugins may
 *       parse slashes too;</li>
 *   <li>{@code %} becomes {@code ?} (a name never reaches a template, but a plain-text fallback might be).</li>
 * </ul>
 * Brackets stay (a fake {@code [Select]} in a name is plain text: buttons are separate components with their own
 * colour, and the pick list puts the name in a fixed place before the real button).
 */
public final class SafeText {

    /** Appended when a text was cut. */
    public static final String ELLIPSIS = "...";

    private SafeText() {
    }

    /**
     * @param raw untrusted text, may be null
     * @return the cleaned text ({@code ""} for null)
     */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), 256));
        boolean space = false;
        for (int i = 0; i < raw.length() && out.length() < 256; i++) {
            char c = raw.charAt(i);
            if (c == '§') {
                i++; // a colour code: the sign and its letter go
                continue;
            }
            if (invisible(c)) {
                continue;
            }
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                space = out.length() > 0;
                continue;
            }
            if (space) {
                out.append(' ');
                space = false;
            }
            out.append(c == '/' ? '|' : c == '%' ? '?' : c);
        }
        return out.toString();
    }

    /** @return true for controls and invisible formatting characters */
    static boolean invisible(char c) {
        if (Character.isISOControl(c)) {
            return true;
        }
        if ((c >= '​' && c <= '‏') || (c >= '‪' && c <= '‮') || (c >= '⁠' && c <= '⁯')
                || c == ' ' || c == ' ' || c == '﻿' || c == '­' || c == '᠎') {
            return true;
        }
        int type = Character.getType(c);
        // private-use characters too: the plugin uses some as internal markers while building lines
        return type == Character.FORMAT || type == Character.PRIVATE_USE || type == Character.UNASSIGNED;
    }

    /**
     * @param raw   untrusted text
     * @param maxPx maximum width in pixels ({@link ChatWidth}, not bold)
     * @return {@link #clean} cut to {@code maxPx} (with {@link #ELLIPSIS} when cut)
     */
    public static String fit(String raw, int maxPx) {
        return cut(clean(raw), maxPx, false);
    }

    /** As {@link #fit}, measured bold. */
    public static String fitBold(String raw, int maxPx) {
        return cut(clean(raw), maxPx, true);
    }

    static String cut(String text, int maxPx, boolean bold) {
        if (ChatWidth.of(text, bold) <= maxPx) {
            return text;
        }
        int ell = ChatWidth.of(ELLIPSIS, bold);
        StringBuilder b = new StringBuilder();
        int w = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int cw = ChatWidth.advance(c) + (bold ? 1 : 0);
            if (w + cw + ell > maxPx) {
                break;
            }
            // never split a surrogate pair
            if (Character.isHighSurrogate(c) && i + 1 < text.length()) {
                int cw2 = ChatWidth.advance(text.charAt(i + 1)) + (bold ? 1 : 0);
                if (w + cw + cw2 + ell > maxPx) {
                    break;
                }
                b.append(c).append(text.charAt(++i));
                w += cw + cw2;
                continue;
            }
            b.append(c);
            w += cw;
        }
        return b.toString().trim() + ELLIPSIS;
    }

    /**
     * A Discord username as it may appear anywhere (chat, console, Discord): Discord usernames are lower case
     * letters, digits, {@code _} and {@code .} (2..32); anything else is dropped (legacy or odd values), so the
     * result is safe in Discord markdown inside backticks and in chat.
     *
     * @param raw username from Discord
     * @return the safe username, or {@code ""}
     */
    public static String username(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < raw.length() && b.length() < 32; i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '.') {
                b.append(c);
            }
        }
        return b.toString();
    }
}
