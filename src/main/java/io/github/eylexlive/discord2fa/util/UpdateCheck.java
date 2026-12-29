package io.github.eylexlive.discord2fa.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * {@code check-for-updates} (spec 5.9; port of the v3 {@code UpdateCheck}, package I). One HTTPS GET of SpigotMC's
 * legacy version endpoint for resource 75451 on an async thread, with 5-second connect and read timeouts. Sends no
 * data besides the request itself (no player, server or config data). Logs one line when a newer version exists, a
 * {@code fine} line otherwise or on failure. No Bukkit API: the caller passes the running version and runs
 * {@link #check()} off the server thread.
 *
 * <p>v3 called every version that differed from SpigotMC's text "outdated"; v4 compares numerically
 * ({@link #compare}), so a development build such as {@code 4.0.0-SNAPSHOT} is not reported as outdated by an
 * older published {@code 3.5}.
 */
public final class UpdateCheck {

    /** SpigotMC resource id of Discord2FA (from v3). */
    public static final int RESOURCE_ID = 75451;
    static final String URL_TEMPLATE = "https://api.spigotmc.org/legacy/update.php?resource=";
    static final int TIMEOUT_MILLIS = 5000;

    private final String runningVersion;
    private final Logger logger;

    /**
     * @param runningVersion the plugin's version ({@code plugin.yml})
     * @param logger         plugin logger
     */
    public UpdateCheck(String runningVersion, Logger logger) {
        this.runningVersion = Objects.requireNonNull(runningVersion, "runningVersion");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** Blocking; run it on an async thread. Never throws. */
    public void check() {
        String latest;
        try {
            latest = fetch();
        } catch (IOException | RuntimeException e) {
            logger.fine("Update check failed: " + e.getClass().getSimpleName());
            return;
        }
        if (latest == null || latest.trim().isEmpty()) {
            logger.fine("Update check: no version in the answer");
            return;
        }
        latest = latest.trim();
        if (latest.length() > 32) {
            latest = latest.substring(0, 32);
        }
        int c = compare(latest, runningVersion);
        if (c > 0) {
            logger.info("A newer Discord2FA version is available: " + sanitize(latest) + " (running "
                    + runningVersion + "). Download: https://www.spigotmc.org/resources/" + RESOURCE_ID);
        } else {
            logger.fine("Update check: running " + runningVersion + ", latest published " + sanitize(latest));
        }
    }

    private String fetch() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(URL_TEMPLATE + RESOURCE_ID).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent", "Discord2FA-update-check");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                return in.readLine();
            }
        } finally {
            connection.disconnect();
        }
    }

    /** Keeps a remote text printable: letters, digits, dot, dash, plus and underscore only. */
    static String sanitize(String s) {
        return s.replaceAll("[^A-Za-z0-9.+_-]", "?");
    }

    /**
     * Compares two version texts numerically: dotted numeric parts first (missing parts count as 0, so {@code 4.0}
     * equals {@code 4.0.0}); with equal numbers a version with a qualifier ({@code -SNAPSHOT}, {@code -beta})
     * sorts before the plain release. A part that is not a number sorts before every number.
     *
     * @param a version text
     * @param b version text
     * @return negative, zero or positive like {@link Comparable#compareTo}
     */
    public static int compare(String a, String b) {
        String[] qa = splitQualifier(a);
        String[] qb = splitQualifier(b);
        List<Long> na = numbers(qa[0]);
        List<Long> nb = numbers(qb[0]);
        int n = Math.max(na.size(), nb.size());
        for (int i = 0; i < n; i++) {
            long x = i < na.size() ? na.get(i) : 0L;
            long y = i < nb.size() ? nb.get(i) : 0L;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        boolean aq = !qa[1].isEmpty();
        boolean bq = !qb[1].isEmpty();
        if (aq != bq) {
            return aq ? -1 : 1;
        }
        // A snapshot precedes the first release candidate. Compare numbered RCs numerically
        // so that rc.10 is newer than rc.2, including when the published version has a v prefix.
        if ("SNAPSHOT".equals(qa[1]) != "SNAPSHOT".equals(qb[1])) {
            return "SNAPSHOT".equals(qa[1]) ? -1 : 1;
        }
        if (qa[1].matches("RC[.][0-9]+") && qb[1].matches("RC[.][0-9]+")) {
            return new java.math.BigInteger(qa[1].substring(3)).compareTo(
                    new java.math.BigInteger(qb[1].substring(3)));
        }
        return qa[1].compareTo(qb[1]);
    }

    private static String[] splitQualifier(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int dash = s.indexOf('-');
        return dash < 0 ? new String[] {s, ""}
                : new String[] {s.substring(0, dash), s.substring(dash + 1).toUpperCase(Locale.ROOT)};
    }

    private static List<Long> numbers(String dotted) {
        List<Long> out = new ArrayList<>();
        if (dotted.isEmpty()) {
            return out;
        }
        for (String part : dotted.split("\\.", -1)) {
            try {
                out.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException e) {
                out.add(-1L);
            }
        }
        return out;
    }
}
