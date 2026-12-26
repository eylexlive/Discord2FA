package io.github.eylexlive.discord2fa.compat;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * The log4j 2 half of {@code util.CommandLogMask} (A5.1.3). It lives in {@code compat} because the build allows
 * reflection only here (spec A1.3). log4j is a library the server bundles in a different version on every release
 * (2.0-beta9 on early 1.8.8 builds, 2.17.0 on Paper 1.8.8-445 and 1.16.5-794, 2.25.2 on 1.21.11, 2.26.0 on 26.3),
 * so nothing of it is linked: every class and member is an {@link ApiElement} resolved in the given class loader,
 * and the filter is a {@link Proxy} of {@code org.apache.logging.log4j.core.Filter}.
 *
 * <p>How it works: the filter is added to the root {@code LoggerConfig} (the one every server logger without its
 * own configuration uses; Paper's {@code log4j2.xml} declares none), so it sees each {@code LogEvent} before any
 * appender (console, {@code latest.log}). A log4j filter cannot change a line, only drop it; a line the masker
 * changes is dropped and the masked text is logged again through the same logger name and level, on the same
 * thread, right away (a thread-local guard stops the re-logged line from being filtered again). Where the
 * {@code LoggerConfig} cannot be reached (old log4j), {@code core.Logger#addFilter} is used, as AuthMe does.
 *
 * <p>Removal and reloads: {@link Installed#uninstall()} removes the filter from the {@code LoggerConfig} and makes
 * it inert in any case (log4j may keep a reference). Before adding, a filter left by an earlier plugin instance
 * (another class loader, same {@link #MARKER}) is removed, so installing twice or across {@code /reload} never
 * stacks filters.
 *
 * <p>Every proxy call is guarded: an exception never reaches log4j; the answer is then NEUTRAL (the line is logged
 * as the server wrote it), except that a line the masker already changed is always dropped.
 */
public final class CommandLogMaskLog4j {

    /** {@code toString()} of the filter; identifies filters of earlier plugin instances. */
    public static final String MARKER = "Discord2FA CommandLogMask filter";

    private static final String API = "org/apache/logging/log4j/";
    private static final String CORE = API + "core/";

    private CommandLogMaskLog4j() {
    }

    /** An installed filter. */
    public interface Installed {
        /** Removes the filter (or, where log4j cannot remove it, makes it inert). Never throws. */
        void uninstall();

        /** @return where the filter sits, for the debug log */
        String where();
    }

    /**
     * Installs the filter.
     *
     * @param loader class loader that sees the server's log4j (the plugin's)
     * @param masker returns the masked line, or null when the line needs no change; must not throw
     * @param debug  receives one line per problem (FINE level); may be null
     * @return the installed filter, or null when log4j core is not reachable (nothing was installed)
     */
    public static Installed install(ClassLoader loader, UnaryOperator<String> masker, Consumer<String> debug) {
        Objects.requireNonNull(masker, "masker");
        Consumer<String> out = debug == null ? s -> { } : debug;
        Api api = new Api(loader);
        String missing = api.missing();
        if (missing != null) {
            out.accept("CommandLogMask: log4j core not usable: " + missing);
            return null;
        }
        try {
            Object root = api.rootLogger.method().invoke(null);
            if (!api.coreLogger.type().isInstance(root)) {
                out.accept("CommandLogMask: the root logger is not a log4j core logger: "
                        + (root == null ? "null" : root.getClass().getName()));
                return null;
            }
            Object context = api.loggerContext.method().invoke(root);
            Object deny = api.deny.field().get(null);
            Object neutral = api.neutral.field().get(null);
            Object started = api.started.isPresent() ? api.started.field().get(null) : null;
            Handler handler = new Handler(deny, neutral, started,
                    event -> textOf(api, event),
                    (event, masked) -> relog(api, context, event, masked),
                    masker);
            Class<?> filterType = api.filter.type();
            Object proxy = Proxy.newProxyInstance(filterType.getClassLoader(), new Class<?>[]{filterType}, handler);
            Object config = api.loggerConfig.isPresent() ? api.loggerConfig.method().invoke(root) : null;
            if (config != null && api.configAdd.isPresent()) {
                int stale = removeStale(api, config, out);
                api.configAdd.method().invoke(config, proxy);
                String where = "root LoggerConfig" + (stale > 0 ? " (removed " + stale + " stale filter(s))" : "");
                return new Installed() {
                    @Override
                    public void uninstall() {
                        handler.deactivate();
                        if (api.configRemove.isPresent()) {
                            try {
                                api.configRemove.method().invoke(config, proxy);
                            } catch (IllegalAccessException | InvocationTargetException | RuntimeException
                                     | LinkageError e) {
                                out.accept("CommandLogMask: filter left inert in log4j: " + e);
                            }
                        }
                    }

                    @Override
                    public String where() {
                        return where;
                    }
                };
            }
            api.loggerAdd.method().invoke(root, proxy);
            return new Installed() {
                @Override
                public void uninstall() {
                    handler.deactivate(); // core.Logger has no removeFilter: it stays, answering NEUTRAL
                }

                @Override
                public String where() {
                    return "root core.Logger (cannot be removed; made inert on uninstall)";
                }
            };
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException | LinkageError e) {
            out.accept("CommandLogMask: log4j filter could not be installed: " + e);
            return null;
        }
    }

    /** @return how many filters of an earlier plugin instance were removed */
    private static int removeStale(Api api, Object config, Consumer<String> out) {
        if (!api.configGetFilter.isPresent() || !api.configRemove.isPresent()) {
            return 0;
        }
        int removed = 0;
        try {
            Object current = api.configGetFilter.method().invoke(config);
            List<Object> candidates = new ArrayList<>();
            if (current instanceof Iterable) { // CompositeFilter
                for (Object f : (Iterable<?>) current) {
                    candidates.add(f);
                }
            } else if (current != null) {
                candidates.add(current);
            }
            for (Object f : candidates) {
                if (f != null && Proxy.isProxyClass(f.getClass()) && MARKER.equals(safeToString(f))) {
                    api.configRemove.method().invoke(config, f);
                    removed++;
                }
            }
        } catch (IllegalAccessException | InvocationTargetException | RuntimeException | LinkageError e) {
            out.accept("CommandLogMask: could not look for an earlier filter: " + e);
        }
        return removed;
    }

    private static String safeToString(Object o) {
        try {
            return String.valueOf(o);
        } catch (RuntimeException | LinkageError e) {
            return "";
        }
    }

    private static String textOf(Api api, Object event) {
        try {
            if (event == null || !api.event.type().isInstance(event)) {
                return null;
            }
            Object message = api.eventMessage.method().invoke(event);
            if (message == null) {
                return null;
            }
            Object text = api.messageText.method().invoke(message);
            return text == null ? null : text.toString();
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void relog(Api api, Object context, Object event, String masked) {
        try {
            Object name = api.eventLoggerName.method().invoke(event);
            Object level = api.eventLevel.method().invoke(event);
            Object logger = api.contextGetLogger.method().invoke(context, name == null ? "" : name.toString());
            api.loggerLog.method().invoke(logger, level, masked);
        } catch (IllegalAccessException | InvocationTargetException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The log4j elements, resolved in one class loader. */
    static final class Api {
        private static final String ABSENT = "no console mask: a typed /auth code may reach the server log";

        final ApiElement rootLogger = element(ApiElement.Kind.STATIC_METHOD, API + "LogManager", "getRootLogger",
                "()L" + API + "Logger;");
        final ApiElement coreLogger = element(ApiElement.Kind.CLASS, CORE + "Logger", null, null);
        final ApiElement loggerContext = element(ApiElement.Kind.METHOD, CORE + "Logger", "getContext",
                "()L" + CORE + "LoggerContext;");
        final ApiElement contextGetLogger = element(ApiElement.Kind.METHOD, CORE + "LoggerContext", "getLogger",
                "(Ljava/lang/String;)L" + CORE + "Logger;");
        final ApiElement loggerLog = element(ApiElement.Kind.METHOD, API + "Logger", "log",
                "(L" + API + "Level;Ljava/lang/String;)V");
        final ApiElement filter = element(ApiElement.Kind.CLASS, CORE + "Filter", null, null);
        final ApiElement deny = element(ApiElement.Kind.STATIC_FIELD, CORE + "Filter$Result", "DENY",
                "L" + CORE + "Filter$Result;");
        final ApiElement neutral = element(ApiElement.Kind.STATIC_FIELD, CORE + "Filter$Result", "NEUTRAL",
                "L" + CORE + "Filter$Result;");
        final ApiElement event = element(ApiElement.Kind.CLASS, CORE + "LogEvent", null, null);
        final ApiElement eventMessage = element(ApiElement.Kind.METHOD, CORE + "LogEvent", "getMessage",
                "()L" + API + "message/Message;");
        final ApiElement eventLevel = element(ApiElement.Kind.METHOD, CORE + "LogEvent", "getLevel",
                "()L" + API + "Level;");
        final ApiElement eventLoggerName = element(ApiElement.Kind.METHOD, CORE + "LogEvent", "getLoggerName",
                "()Ljava/lang/String;");
        final ApiElement messageText = element(ApiElement.Kind.METHOD, API + "message/Message",
                "getFormattedMessage", "()Ljava/lang/String;");
        // optional
        final ApiElement started = element(ApiElement.Kind.STATIC_FIELD, CORE + "LifeCycle$State", "STARTED",
                "L" + CORE + "LifeCycle$State;");
        final ApiElement loggerConfig = element(ApiElement.Kind.METHOD, CORE + "Logger", "get",
                "()L" + CORE + "config/LoggerConfig;");
        final ApiElement configAdd = element(ApiElement.Kind.METHOD, CORE + "config/LoggerConfig", "addFilter",
                "(L" + CORE + "Filter;)V");
        final ApiElement configRemove = element(ApiElement.Kind.METHOD, CORE + "config/LoggerConfig",
                "removeFilter", "(L" + CORE + "Filter;)V");
        final ApiElement configGetFilter = element(ApiElement.Kind.METHOD, CORE + "config/LoggerConfig",
                "getFilter", "()L" + CORE + "Filter;");
        final ApiElement loggerAdd = element(ApiElement.Kind.METHOD, CORE + "Logger", "addFilter",
                "(L" + CORE + "Filter;)V");

        private final ClassLoader loader;

        Api(ClassLoader loader) {
            this.loader = loader;
        }

        private static ApiElement element(ApiElement.Kind kind, String owner, String name, String descriptor) {
            return new ApiElement(kind, owner, name, descriptor, ABSENT);
        }

        /** @return null when everything required resolved, else what is missing */
        String missing() {
            ApiElement[] required = {rootLogger, coreLogger, loggerContext, contextGetLogger, loggerLog, filter,
                    deny, neutral, event, eventMessage, eventLevel, eventLoggerName, messageText};
            StringBuilder sb = new StringBuilder();
            for (ApiElement e : required) {
                if (!e.resolve(loader)) {
                    sb.append(sb.length() == 0 ? "" : "; ").append(e.describe()).append(" (").append(e.failure())
                            .append(')');
                }
            }
            for (ApiElement e : new ApiElement[]{started, loggerConfig, configAdd, configRemove, configGetFilter,
                    loggerAdd}) {
                e.resolve(loader);
            }
            if (sb.length() == 0 && !(loggerConfig.isPresent() && configAdd.isPresent()) && !loggerAdd.isPresent()) {
                sb.append("no way to add a filter (LoggerConfig#addFilter, Logger#addFilter)");
            }
            return sb.length() == 0 ? null : sb.toString();
        }
    }

    /**
     * The proxy's behaviour, independent of log4j (tests drive it through their own interface). Answers
     * {@code filter(LogEvent)} (one argument) by masking; every other {@code filter} overload (context-wide filters,
     * not used for a {@code LoggerConfig} filter) is NEUTRAL; life-cycle calls are answered as "started".
     */
    public static final class Handler implements InvocationHandler {
        private final Object deny;
        private final Object neutral;
        private final Object started;
        private final java.util.function.Function<Object, String> textOf;
        private final java.util.function.BiConsumer<Object, String> relog;
        private final UnaryOperator<String> masker;
        private final ThreadLocal<Boolean> inside = new ThreadLocal<>();
        private volatile boolean active = true;

        /**
         * @param deny    {@code Filter.Result.DENY}
         * @param neutral {@code Filter.Result.NEUTRAL}
         * @param started {@code LifeCycle.State.STARTED}, or null where it does not exist
         * @param textOf  formatted text of a {@code LogEvent}; null when the argument is not one
         * @param relog   logs the masked text like the given event (same thread)
         * @param masker  masked line, or null for "no change"
         */
        public Handler(Object deny, Object neutral, Object started, java.util.function.Function<Object, String> textOf,
                       java.util.function.BiConsumer<Object, String> relog, UnaryOperator<String> masker) {
            this.deny = Objects.requireNonNull(deny, "deny");
            this.neutral = Objects.requireNonNull(neutral, "neutral");
            this.started = started;
            this.textOf = Objects.requireNonNull(textOf, "textOf");
            this.relog = Objects.requireNonNull(relog, "relog");
            this.masker = Objects.requireNonNull(masker, "masker");
        }

        /** Makes the filter inert; log4j may keep calling it, it answers NEUTRAL. */
        public void deactivate() {
            active = false;
        }

        /** @return false after {@link #deactivate()} */
        public boolean isActive() {
            return active;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            Class<?> ret = method.getReturnType();
            try {
                switch (name) {
                    case "filter":
                        return args != null && args.length == 1 ? filter(args[0]) : neutral;
                    case "getOnMatch":
                    case "getOnMismatch":
                        return neutral;
                    case "getState":
                        return started;
                    case "isStarted":
                    case "isStarting":
                        return name.equals("isStarted");
                    case "isStopped":
                    case "isStopping":
                    case "isInitialized":
                        return name.equals("isInitialized");
                    case "toString":
                        return MARKER;
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return args != null && args.length == 1 && proxy == args[0];
                    default:
                        return defaultValue(ret);
                }
            } catch (RuntimeException | LinkageError e) {
                return ret.isInstance(neutral) ? neutral : defaultValue(ret);
            }
        }

        private Object defaultValue(Class<?> ret) {
            if (ret == boolean.class || ret == Boolean.class) {
                return Boolean.TRUE; // stop(long, TimeUnit): "done"
            }
            if (ret.isInstance(neutral)) {
                return neutral;
            }
            return null; // void start/stop/initialize
        }

        private Object filter(Object event) {
            if (!active || Boolean.TRUE.equals(inside.get())) {
                return neutral;
            }
            String text = textOf.apply(event);
            String masked = text == null ? null : masker.apply(text);
            if (masked == null) {
                return neutral;
            }
            inside.set(Boolean.TRUE);
            try {
                relog.accept(event, masked);
            } catch (RuntimeException | LinkageError e) {
                // the original line is dropped either way: the code never reaches the log
            } finally {
                inside.remove();
            }
            return deny;
        }
    }
}
