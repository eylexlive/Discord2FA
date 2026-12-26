package io.github.eylexlive.discord2fa.core;

import java.util.Locale;

/**
 * IP text helpers. No Bukkit or JDA imports. Pure functions, thread-safe.
 *
 * <p>The plugin must run where the real player IP is visible (no proxy awareness, v3 defect 8 note); the
 * address passed in is whatever the server reports.
 */
public final class IpAddresses {

    private IpAddresses() {
    }

    /**
     * Canonical text form used before hashing: trims, removes {@code [ ]} brackets and an IPv6 zone id
     * ({@code %eth0}), lower-cases, and turns an IPv4-mapped IPv6 address ({@code ::ffff:1.2.3.4}) into
     * {@code 1.2.3.4}.
     *
     * @param ip address text, may be null
     * @return normalised text, empty for null
     */
    public static String normalize(String ip) {
        if (ip == null) {
            return "";
        }
        String s = ip.trim();
        if (s.startsWith("/")) {
            s = s.substring(1);
        }
        if (s.startsWith("[") && s.contains("]")) {
            s = s.substring(1, s.indexOf(']'));
        }
        int zone = s.indexOf('%');
        if (zone >= 0) {
            s = s.substring(0, zone);
        }
        s = s.toLowerCase(Locale.ROOT);
        if (s.startsWith("::ffff:") && s.indexOf('.') > 0) {
            s = s.substring("::ffff:".length());
        }
        return s;
    }

    /**
     * @param ip address text
     * @return true if the normalised text is a plain IPv4 / IPv6 literal (digits, hex letters, dots and colons only,
     *         at most 45 characters, at least one dot or colon): safe to paste into a console command as one argument
     *         ({@code denied-console-commands} {@code %ip%}, spec A3.7)
     */
    public static boolean isCommandSafeLiteral(String ip) {
        String s = normalize(ip);
        if (s.isEmpty() || s.length() > 45 || (s.indexOf('.') < 0 && s.indexOf(':') < 0)) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == '.' || c == ':';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * Masked form shown in the Discord approval message (spec 5.3 "masked ip"): IPv4 keeps the first two octets
     * ({@code 203.0.x.x}); IPv6 keeps the first two groups ({@code 2001:db8:x:x}); anything else becomes
     * {@code unknown}.
     *
     * @param ip clear-text address, may be null
     * @return masked text, never null; never contains the full address
     */
    public static String mask(String ip) {
        String s = normalize(ip);
        if (s.isEmpty()) {
            return "unknown";
        }
        if (s.indexOf(':') < 0) {
            String[] parts = s.split("\\.");
            if (parts.length == 4) {
                return parts[0] + "." + parts[1] + ".x.x";
            }
            return "unknown";
        }
        String[] groups = s.split(":", -1);
        String first = groups.length > 0 && !groups[0].isEmpty() ? groups[0] : "0";
        String second = groups.length > 1 && !groups[1].isEmpty() ? groups[1] : "0";
        return first + ":" + second + ":x:x";
    }

    /** An IPv4 literal inside free text (not part of a longer dotted number). */
    private static final java.util.regex.Pattern IPV4_IN_TEXT =
            java.util.regex.Pattern.compile("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.])");
    /** A candidate IPv6 literal inside free text: hex groups and colons (checked further in {@link #isIpv6Like}). */
    private static final java.util.regex.Pattern IPV6_IN_TEXT =
            java.util.regex.Pattern.compile("(?<![0-9A-Za-z:])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![0-9A-Za-z:])");

    /**
     * Privacy (the owner's goal: neither the server's nor a proxy / VPS address in a shared log): masks every IPv4
     * and IPv6 literal in a free text with {@link #mask}, e.g. a JDBC or socket error message. Host names are left.
     *
     * @param text any text, may be null
     * @return the text with masked addresses, empty for null
     */
    public static String redactAddresses(String text) {
        if (text == null) {
            return "";
        }
        java.util.regex.Matcher m4 = IPV4_IN_TEXT.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m4.find()) {
            m4.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(mask(m4.group())));
        }
        m4.appendTail(out);
        java.util.regex.Matcher m6 = IPV6_IN_TEXT.matcher(out.toString());
        StringBuffer out6 = new StringBuffer();
        while (m6.find()) {
            String g = m6.group();
            m6.appendReplacement(out6, java.util.regex.Matcher.quoteReplacement(isIpv6Like(g) ? mask(g) : g));
        }
        m6.appendTail(out6);
        return out6.toString();
    }

    /** A "::" compression or eight groups, so that times such as {@code 10:30:00} are not taken for addresses. */
    private static boolean isIpv6Like(String s) {
        int colons = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ':') {
                colons++;
            }
        }
        return s.contains("::") || colons == 7;
    }

    /**
     * Host text for a log line: an address literal is masked ({@link #mask}), a host name is kept.
     *
     * @param host configured host, may be null
     * @return the host to show, empty for null
     */
    public static String maskHost(String host) {
        if (host == null) {
            return "";
        }
        String h = host.trim();
        return isCommandSafeLiteral(h) && (h.indexOf(':') >= 0 || IPV4_IN_TEXT.matcher(h).matches()) ? mask(h) : h;
    }
}
