package io.github.eylexlive.discord2fa.util;

import io.github.eylexlive.discord2fa.compat.CommandLogMaskLog4j;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.logging.Filter;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A5.1.3: keeps the argument of {@code /auth} and {@code /dcauth} out of the server log. The server itself writes
 * every typed command to the console and {@code logs/latest.log} ({@code "Steve issued server command: /auth
 * ACDEF-HJKMN"}, Spigot {@code commands.log}, on by default), which would put working login and backup codes into
 * every log file and log-sharing paste. After {@link #install} such lines read {@code ... /auth ***}.
 *
 * <p>What is masked: in a line containing {@code "issued server command: /"}, the command label (any letter case,
 * optionally namespaced like {@code /discord2fa:auth}) equal to one of the given names, followed by white space and
 * an argument: everything after the label becomes {@link #MASK}. {@code /auth} without argument and other commands
 * ({@code /authme ...}) are untouched.
 *
 * <p>How: a log4j 2 filter on the root logger configuration (the approach AuthMe uses for {@code /login}), reached
 * by reflection only ({@link CommandLogMaskLog4j}; nothing of log4j is linked, so the plugin loads with 1.8.8's old
 * log4j and with the current one of 26.x). If log4j core is not reachable, a {@code java.util.logging} filter on the
 * root logger's handlers (and the server logger's own handlers) is the fallback. {@link #install} returns false and
 * logs one line when neither hook works; it never throws. {@link #uninstall()} removes the filter; installing
 * again (also after {@code /reload}, with a new class loader) replaces the earlier filter instead of stacking.
 *
 * <p>Threading: {@link #install} and {@link #uninstall} are for the main thread (enable/disable); they are
 * synchronised. The installed filters run on whatever thread logs and are thread-safe.
 *
 * <p>Verified at run time (lab-a5b, docs/v4-notes/A5-B.md): Paper 1.8.8 (log4j 2.17.0), 1.16.5 (2.17.0), 1.21.11
 * (2.25.2) with a real player, and 26.3 (2.26.0) with synthetic lines: the console and {@code logs/latest.log} show
 * {@code /auth ***}. On 1.16.5 the masked line sometimes appeared a few lines after the place of the original
 * (cause not determined; probably asynchronous logging, the masked copy being logged again when the filter runs).
 */
public final class CommandLogMask {

    /** Replaces the argument. */
    public static final String MASK = "***";

    private static final String PHRASE = "issued server command: /";
    private static final Object LOCK = new Object();

    private static CommandLogMaskLog4j.Installed log4j; // guarded by LOCK
    private static JulMask jul; // guarded by LOCK

    private CommandLogMask() {
    }

    /**
     * Installs the mask (replacing an earlier one).
     *
     * @param plugin       for the one-line report (may be null: no report)
     * @param commandNames labels to mask, without {@code /} (e.g. {@code auth}, {@code dcauth}); case-insensitive
     * @return true if a filter is installed
     */
    public static boolean install(Plugin plugin, Collection<String> commandNames) {
        synchronized (LOCK) {
            try {
                uninstallLocked();
                Pattern pattern = pattern(commandNames);
                if (pattern == null) {
                    report(plugin, "no command names given; /auth codes are not masked in the server log");
                    return false;
                }
                UnaryOperator<String> masker = line -> {
                    String m = mask(line, pattern);
                    return m == null || m.equals(line) ? null : m;
                };
                Logger pluginLogger = loggerOf(plugin);
                try {
                    log4j = CommandLogMaskLog4j.install(CommandLogMask.class.getClassLoader(), masker,
                            line -> fine(pluginLogger, line));
                } catch (RuntimeException | LinkageError e) {
                    fine(pluginLogger, "CommandLogMask: log4j hook failed: " + e);
                    log4j = null;
                }
                if (log4j != null) {
                    fine(pluginLogger, "CommandLogMask: installed on the " + log4j.where());
                    return true;
                }
                List<Logger> loggers = new ArrayList<>();
                loggers.add(Logger.getLogger(""));
                try {
                    if (plugin != null && plugin.getServer() != null && plugin.getServer().getLogger() != null) {
                        loggers.add(plugin.getServer().getLogger());
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // no server logger: the root logger alone
                }
                jul = JulMask.install(loggers, masker);
                if (jul != null) {
                    if (pluginLogger != null) {
                        pluginLogger.info("Log masking of /auth: log4j not reachable, using a java.util.logging filter"
                                + " on " + jul.size() + " handler(s) instead");
                    }
                    return true;
                }
                report(plugin, "could not hook the server log; typed /auth codes may appear in logs/latest.log"
                        + " (set commands.log: false in spigot.yml to stop that)");
                return false;
            } catch (RuntimeException | LinkageError e) {
                report(plugin, "could not hook the server log (" + e + "); typed /auth codes may appear in"
                        + " logs/latest.log");
                return false;
            }
        }
    }

    /** Removes the mask installed by this plugin instance (no-op when none). Never throws. */
    public static void uninstall() {
        synchronized (LOCK) {
            uninstallLocked();
        }
    }

    private static void uninstallLocked() {
        CommandLogMaskLog4j.Installed l = log4j;
        log4j = null;
        if (l != null) {
            try {
                l.uninstall();
            } catch (RuntimeException | LinkageError ignored) {
                // documented never to throw; belt and braces
            }
        }
        JulMask j = jul;
        jul = null;
        if (j != null) {
            j.uninstall();
        }
    }

    /**
     * @param logLine      one log line (null returns null)
     * @param commandNames labels to mask (see {@link #install})
     * @return the line with the argument of a matching command replaced by {@link #MASK}; the unchanged line when
     * nothing matches
     */
    public static String mask(String logLine, Collection<String> commandNames) {
        if (logLine == null) {
            return null;
        }
        String m = mask(logLine, pattern(commandNames));
        return m == null ? logLine : m;
    }

    /** @return the masked line, or null when nothing has to change */
    static String mask(String line, Pattern pattern) {
        if (line == null || pattern == null || line.indexOf(PHRASE) < 0) {
            return null;
        }
        Matcher m = pattern.matcher(line);
        if (!m.find()) {
            return null;
        }
        if (MASK.equals(m.group(2))) {
            return null; // already masked (our own re-logged line)
        }
        return line.substring(0, m.start()) + m.group(1) + " " + MASK;
    }

    /** @return the pattern for these labels, or null when there is none */
    static Pattern pattern(Collection<String> commandNames) {
        if (commandNames == null) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (String n : commandNames) {
            if (n == null) {
                continue;
            }
            String s = n.trim();
            while (s.startsWith("/")) {
                s = s.substring(1);
            }
            int colon = s.lastIndexOf(':');
            if (colon >= 0) {
                s = s.substring(colon + 1);
            }
            s = s.toLowerCase(Locale.ROOT);
            if (!s.isEmpty() && !s.matches(".*\\s.*") && !names.contains(s)) {
                names.add(Pattern.quote(s));
            }
        }
        if (names.isEmpty()) {
            return null;
        }
        // group 1: the phrase and label (optionally namespaced); group 2: everything after the white space
        return Pattern.compile("(?iu)(issued server command: /(?:[^\\s/:]+:)?(?:" + String.join("|", names)
                + "))\\s+(\\S.*)$");
    }

    private static Logger loggerOf(Plugin plugin) {
        try {
            return plugin == null ? null : plugin.getLogger();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static void fine(Logger logger, String line) {
        if (logger != null) {
            logger.fine(line);
        }
    }

    private static void report(Plugin plugin, String line) {
        Logger logger = loggerOf(plugin);
        if (logger != null) {
            logger.warning(line);
        }
    }

    // ------------------------------------------------------------------ java.util.logging fallback

    /**
     * Fallback filter on JUL handlers. A handler filter (not {@code Logger#setFilter}) is used because records of
     * child loggers reach the root handlers without passing the root logger's filter. A matching record is dropped
     * and a masked copy is published to the same handler.
     */
    static final class JulMask {
        private final Map<Handler, Filter> previous;

        private JulMask(Map<Handler, Filter> previous) {
            this.previous = previous;
        }

        /** @return the installed mask, or null when no handler was found */
        static JulMask install(List<Logger> loggers, UnaryOperator<String> masker) {
            Map<Handler, Filter> previous = new IdentityHashMap<>();
            for (Logger l : loggers) {
                if (l == null) {
                    continue;
                }
                for (Handler h : l.getHandlers()) {
                    if (previous.containsKey(h)) {
                        continue;
                    }
                    Filter before = unwrapStale(h.getFilter());
                    previous.put(h, before);
                    h.setFilter(new MaskingFilter(h, before, masker));
                }
            }
            return previous.isEmpty() ? null : new JulMask(previous);
        }

        /** A filter of an earlier plugin instance is replaced by the filter it wrapped. */
        @SuppressWarnings("unchecked")
        private static Filter unwrapStale(Filter f) {
            Filter current = f;
            while (current instanceof Supplier && String.valueOf(current).equals(MaskingFilter.MARKER)) {
                Object inner = ((Supplier<Object>) current).get();
                current = inner instanceof Filter ? (Filter) inner : null;
            }
            return current;
        }

        int size() {
            return previous.size();
        }

        void uninstall() {
            for (Map.Entry<Handler, Filter> e : previous.entrySet()) {
                Filter now = e.getKey().getFilter();
                if (now instanceof MaskingFilter && ((MaskingFilter) now).handler == e.getKey()) {
                    e.getKey().setFilter(e.getValue());
                }
            }
            previous.clear();
        }
    }

    /**
     * Implements {@link Supplier} (a JDK type, shared by every plugin class loader) so a later plugin instance can
     * unwrap a filter left by an earlier one.
     */
    static final class MaskingFilter implements Filter, Supplier<Filter> {
        static final String MARKER = "Discord2FA CommandLogMask JUL filter";
        private static final java.util.logging.Formatter FORMAT = new java.util.logging.SimpleFormatter();

        final Handler handler;
        private final Filter before;
        private final UnaryOperator<String> masker;
        private final ThreadLocal<Boolean> inside = new ThreadLocal<>();

        MaskingFilter(Handler handler, Filter before, UnaryOperator<String> masker) {
            this.handler = handler;
            this.before = before;
            this.masker = masker;
        }

        @Override
        public boolean isLoggable(LogRecord record) {
            if (before != null && !before.isLoggable(record)) {
                return false;
            }
            if (record == null || Boolean.TRUE.equals(inside.get())) {
                return true;
            }
            String masked;
            try {
                masked = masker.apply(FORMAT.formatMessage(record));
            } catch (RuntimeException e) {
                return true;
            }
            if (masked == null) {
                return true;
            }
            LogRecord copy = new LogRecord(record.getLevel(), masked);
            copy.setLoggerName(record.getLoggerName());
            copy.setMillis(record.getMillis());
            copy.setThreadID(record.getThreadID());
            copy.setSequenceNumber(record.getSequenceNumber());
            copy.setSourceClassName(record.getSourceClassName());
            copy.setSourceMethodName(record.getSourceMethodName());
            inside.set(Boolean.TRUE);
            try {
                handler.publish(copy);
            } catch (RuntimeException e) {
                // the original stays dropped
            } finally {
                inside.remove();
            }
            return false;
        }

        @Override
        public Filter get() {
            return before;
        }

        @Override
        public String toString() {
            return MARKER;
        }
    }
}
