package io.github.eylexlive.discord2fa.compat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hex colour codes for messages (spec A1.3), without Bukkit types so it is unit-testable. The {@code &} colour
 * codes themselves are translated by {@code org.bukkit.ChatColor.translateAlternateColorCodes} (1.8 API, present
 * on every matrix version); this class only handles {@code &#RRGGBB}, which needs
 * {@code net.md_5.bungee.api.ChatColor.of} on the server (version matrix: absent 1.12.2, present 1.16.5).
 */
public final class Colors {

    /** {@code &#RRGGBB} (case-insensitive hex digits). */
    public static final Pattern HEX = Pattern.compile("&#([0-9a-fA-F]{6})");

    private static final char SECTION = '§';

    private Colors() {
    }

    /**
     * @param text      message template (may be null)
     * @param supported whether the server renders hex colours ({@link Capability#HEX_COLORS})
     * @return {@code text} with every {@code &#RRGGBB} turned into the {@code §x§R§R§G§G§B§B} form the server
     * understands when {@code supported}, or removed when not (so 1.8-1.15 players never see raw codes)
     */
    public static String translateHex(String text, boolean supported) {
        if (text == null || text.indexOf("&#") < 0) {
            return text;
        }
        Matcher m = HEX.matcher(text);
        StringBuffer out = new StringBuffer(text.length() + 16);
        while (m.find()) {
            String replacement = "";
            if (supported) {
                StringBuilder b = new StringBuilder(14).append(SECTION).append('x');
                for (char c : m.group(1).toLowerCase(java.util.Locale.ROOT).toCharArray()) {
                    b.append(SECTION).append(c);
                }
                replacement = b.toString();
            }
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }
}
