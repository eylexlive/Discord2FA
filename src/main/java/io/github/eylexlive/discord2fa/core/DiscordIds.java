package io.github.eylexlive.discord2fa.core;

import java.util.OptionalLong;

/**
 * Validation of Discord user ids (snowflakes). No Bukkit or JDA imports.
 *
 * <p>A Discord id is accepted when it is 17 to 20 ASCII digits, has no leading zero and fits into an unsigned
 * 64-bit integer (v3 defect 2: v3 required exactly 18 digits; ids have been 19 digits since July 2022).
 * The check is purely syntactic; whether the user exists is answered by
 * {@link io.github.eylexlive.discord2fa.discord.DiscordGateway#lookupUser(String)}.
 */
public final class DiscordIds {

    /** Minimum length of a snowflake in decimal digits. */
    public static final int MIN_LENGTH = 17;
    /** Maximum length of a snowflake in decimal digits. */
    public static final int MAX_LENGTH = 20;

    private DiscordIds() {
    }

    /**
     * @param id candidate id, may be null; surrounding whitespace is NOT accepted (call {@link #normalize} first)
     * @return true if {@code id} is a syntactically valid Discord snowflake
     */
    public static boolean isValidSnowflake(String id) {
        if (id == null || id.length() < MIN_LENGTH || id.length() > MAX_LENGTH) {
            return false;
        }
        if (id.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        try {
            Long.parseUnsignedLong(id);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Normalises admin or player input: trims, and unwraps a pasted mention ({@code <@123>} or {@code <@!123>}).
     *
     * @param input raw input, may be null
     * @return the trimmed, unwrapped string (empty for null); not validated
     */
    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        String s = input.trim();
        if (s.startsWith("<@") && s.endsWith(">")) {
            s = s.substring(2, s.length() - 1);
            if (s.startsWith("!")) {
                s = s.substring(1);
            }
        }
        return s;
    }

    /**
     * @param id candidate id
     * @return the id as an (unsigned) long if valid, empty otherwise
     */
    public static OptionalLong parse(String id) {
        return isValidSnowflake(id) ? OptionalLong.of(Long.parseUnsignedLong(id)) : OptionalLong.empty();
    }
}
