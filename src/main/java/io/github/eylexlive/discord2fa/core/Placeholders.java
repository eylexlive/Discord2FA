package io.github.eylexlive.discord2fa.core;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code %name%} placeholder substitution used by {@code config.Messages}. No Bukkit or JDA imports.
 * Pure functions, thread-safe.
 *
 * <p>Placeholders are given as alternating name/value pairs without the percent signs:
 * {@code apply("Hi %player%", "player", "Steve")}. Substitution is single-pass: values are inserted literally and
 * are never scanned for further placeholders (a player name like {@code %code%} cannot leak anything).
 * Unknown placeholders are left as they are.
 */
public final class Placeholders {

    private static final Pattern TOKEN = Pattern.compile("%([a-z0-9_]+)%");

    private Placeholders() {
    }

    /**
     * @param template text with {@code %name%} tokens, may be null (returns "")
     * @param pairs    alternating names and values; values may be null (inserted as "")
     * @return the substituted text
     * @throws IllegalArgumentException if {@code pairs} has odd length
     */
    public static String apply(String template, String... pairs) {
        if (template == null) {
            return "";
        }
        if (pairs == null || pairs.length == 0) {
            return template;
        }
        if (pairs.length % 2 != 0) {
            throw new IllegalArgumentException("placeholders must be name/value pairs");
        }
        Matcher m = TOKEN.matcher(template);
        StringBuffer out = new StringBuffer(template.length() + 16);
        while (m.find()) {
            String name = m.group(1);
            String value = null;
            boolean found = false;
            for (int i = 0; i < pairs.length; i += 2) {
                if (name.equals(pairs[i])) {
                    value = pairs[i + 1];
                    found = true;
                    break;
                }
            }
            m.appendReplacement(out, Matcher.quoteReplacement(found ? (value == null ? "" : value) : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * @param template text
     * @return the set of placeholder names used in it (without percent signs)
     */
    public static Set<String> namesIn(String template) {
        Set<String> names = new HashSet<>();
        if (template == null) {
            return names;
        }
        Matcher m = TOKEN.matcher(template);
        while (m.find()) {
            names.add(m.group(1));
        }
        return names;
    }
}
