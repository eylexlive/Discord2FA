package io.github.eylexlive.discord2fa.util;

import io.github.eylexlive.discord2fa.compat.CommandLogMaskLog4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.logging.Filter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A5.1.3 {@link CommandLogMask}: the masking rule, the log4j filter's behaviour (through a fake filter interface; the
 * real log4j jars are optional, see {@link #realLog4jMasksAndUnmasks()}), and the java.util.logging fallback through
 * a child logger. The runtime proof on Paper 1.8.8 / 1.21.11 / 26.3 is in docs/v4-notes/A5-B.md.
 */
class CommandLogMaskTest {

    private static final Collection<String> NAMES = Arrays.asList("auth", "dcauth");

    @AfterEach
    void tearDown() {
        CommandLogMask.uninstall();
    }

    // ------------------------------------------------------------------ the rule

    @Test
    void masksTheArgumentOfAuthAndDcauth() {
        assertEquals("[12:00:00 INFO]: Steve issued server command: /auth ***",
                CommandLogMask.mask("[12:00:00 INFO]: Steve issued server command: /auth ACDEF-HJKMN", NAMES));
        assertEquals("Steve issued server command: /dcauth ***",
                CommandLogMask.mask("Steve issued server command: /dcauth 123456", NAMES));
        assertEquals("Steve issued server command: /AUTH ***",
                CommandLogMask.mask("Steve issued server command: /AUTH acdef hjkmn", NAMES));
        assertEquals("Steve issued server command: /discord2fa:auth ***",
                CommandLogMask.mask("Steve issued server command: /discord2fa:auth SECRET", NAMES));
        assertEquals("Steve issued server command: /Discord2FA:DcAuth ***",
                CommandLogMask.mask("Steve issued server command: /Discord2FA:DcAuth SECRET-CODE-123", NAMES));
        assertEquals("Steve issued server command: /auth ***",
                CommandLogMask.mask("Steve issued server command: /auth \t  SECRET more words", NAMES));
    }

    @Test
    void leavesEverythingElseAlone() {
        String[] untouched = {
                "Steve issued server command: /authme register a b",
                "Steve issued server command: /auth",
                "Steve issued server command: /auth   ",
                "Steve issued server command: /help auth SECRET",
                "Steve issued server command: /dcauthx SECRET",
                "Steve issued server command: /auth ***",
                "Steve lost connection: /auth SECRET",
                "auth SECRET",
                ""};
        for (String line : untouched) {
            assertEquals(line, CommandLogMask.mask(line, NAMES), line);
        }
        assertNull(CommandLogMask.mask(null, NAMES));
        assertEquals("Steve issued server command: /auth X",
                CommandLogMask.mask("Steve issued server command: /auth X", Collections.emptyList()));
        assertEquals("Steve issued server command: /auth X",
                CommandLogMask.mask("Steve issued server command: /auth X", (Collection<String>) null));
    }

    @Test
    void commandNamesAreNormalised() {
        Collection<String> odd = Arrays.asList(" /AUTH ", "discord2fa:DCAUTH", null, "", "two words", "a.b");
        assertEquals("x issued server command: /auth ***",
                CommandLogMask.mask("x issued server command: /auth s", odd));
        assertEquals("x issued server command: /dcauth ***",
                CommandLogMask.mask("x issued server command: /dcauth s", odd));
        assertEquals("x issued server command: /a.b ***",
                CommandLogMask.mask("x issued server command: /a.b s", odd), "names are quoted, not regex");
        assertEquals("x issued server command: /axb s", CommandLogMask.mask("x issued server command: /axb s", odd));
    }

    @Test
    void installWithoutNamesReturnsFalseAndNeverThrows() {
        assertFalse(CommandLogMask.install(null, null));
        assertFalse(CommandLogMask.install(null, Collections.singletonList(" ")));
        CommandLogMask.uninstall();
        CommandLogMask.uninstall();
    }

    // ------------------------------------------------------------------ log4j filter behaviour (fake interface)

    /** The shape of log4j's Filter that matters here. */
    public interface FakeFilter {
        Object filter(Object event);

        Object filter(Object logger, Object level, Object marker, String msg, Object... params);

        Object getOnMatch();

        Object getState();

        boolean isStarted();

        boolean isStopped();

        void start();

        boolean stop(long timeout, TimeUnit unit);
    }

    private static final Object DENY = "DENY";
    private static final Object NEUTRAL = "NEUTRAL";
    private static final Object STARTED = "STARTED";

    private final List<String> relogged = new ArrayList<>();

    private CommandLogMaskLog4j.Handler handler(UnaryOperator<String> masker) {
        return new CommandLogMaskLog4j.Handler(DENY, NEUTRAL, STARTED,
                e -> e instanceof String ? (String) e : null,
                (e, masked) -> relogged.add(masked), masker);
    }

    private static UnaryOperator<String> masker() {
        java.util.regex.Pattern p = CommandLogMask.pattern(NAMES);
        return line -> CommandLogMask.mask(line, p);
    }

    private static FakeFilter proxy(CommandLogMaskLog4j.Handler h) {
        return (FakeFilter) Proxy.newProxyInstance(FakeFilter.class.getClassLoader(), new Class<?>[]{FakeFilter.class},
                h);
    }

    @Test
    void filterDropsAndRelogsMatchingLines() {
        FakeFilter f = proxy(handler(masker()));
        assertSame(DENY, f.filter("Steve issued server command: /auth SECRET-CODE-123"));
        assertEquals(Collections.singletonList("Steve issued server command: /auth ***"), relogged);
        assertSame(NEUTRAL, f.filter("Steve issued server command: /help"));
        assertSame(NEUTRAL, f.filter(Integer.valueOf(3)), "not a LogEvent");
        assertSame(NEUTRAL, f.filter(null));
        assertSame(NEUTRAL, f.filter("L", "INFO", null, "{} issued server command: {}", "Steve", "/auth X"),
                "context-wide overloads are not used for a LoggerConfig filter");
        assertEquals(1, relogged.size());
    }

    @Test
    void filterAnswersLifeCycleAndIdentity() {
        FakeFilter f = proxy(handler(masker()));
        assertSame(NEUTRAL, f.getOnMatch());
        assertSame(STARTED, f.getState());
        assertTrue(f.isStarted());
        assertFalse(f.isStopped());
        f.start();
        assertTrue(f.stop(1, TimeUnit.SECONDS));
        assertEquals(CommandLogMaskLog4j.MARKER, f.toString());
        assertTrue(f.equals(f));
        assertFalse(f.equals(proxy(handler(masker()))));
        assertEquals(System.identityHashCode(f), f.hashCode());
    }

    @Test
    void relogIsNotFilteredAgainAndFailuresStayQuiet() {
        final FakeFilter[] self = new FakeFilter[1];
        List<Object> inner = new ArrayList<>();
        CommandLogMaskLog4j.Handler h = new CommandLogMaskLog4j.Handler(DENY, NEUTRAL, null,
                e -> (String) e,
                (e, masked) -> inner.add(self[0].filter("Steve issued server command: /auth AGAIN")), masker());
        self[0] = proxy(h);
        assertSame(DENY, self[0].filter("Steve issued server command: /auth SECRET"));
        assertEquals(Collections.singletonList(NEUTRAL), inner, "re-entrant call while re-logging is NEUTRAL");

        CommandLogMaskLog4j.Handler throwingRelog = new CommandLogMaskLog4j.Handler(DENY, NEUTRAL, null,
                e -> (String) e, (e, masked) -> {
            throw new IllegalStateException("appender down");
        }, masker());
        assertSame(DENY, proxy(throwingRelog).filter("Steve issued server command: /auth SECRET"),
                "the secret line is dropped even if the masked one cannot be logged");

        CommandLogMaskLog4j.Handler throwingText = new CommandLogMaskLog4j.Handler(DENY, NEUTRAL, null,
                e -> {
                    throw new IllegalStateException("odd event");
                }, (e, masked) -> { }, masker());
        assertSame(NEUTRAL, proxy(throwingText).filter("x"));
    }

    @Test
    void deactivatedFilterIsInert() {
        CommandLogMaskLog4j.Handler h = handler(masker());
        FakeFilter f = proxy(h);
        h.deactivate();
        assertFalse(h.isActive());
        assertSame(NEUTRAL, f.filter("Steve issued server command: /auth SECRET"));
        assertTrue(relogged.isEmpty());
    }

    @Test
    void log4jAbsentInstallsNothing() {
        List<String> debug = new ArrayList<>();
        assertNull(CommandLogMaskLog4j.install(new URLClassLoader(new URL[0], null), l -> null, debug::add));
        assertEquals(1, debug.size(), debug.toString());
        assertTrue(debug.get(0).contains("log4j core not usable"), debug.get(0));
    }

    // ------------------------------------------------------------------ java.util.logging fallback

    static final class Capture extends Handler {
        final List<String> lines = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            if (isLoggable(record)) {
                lines.add(new java.util.logging.SimpleFormatter().formatMessage(record));
            }
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }
    }

    @Test
    void julFallbackMasksRecordsOfChildLoggers() {
        Logger parent = Logger.getLogger("d2fa.test.parent");
        parent.setUseParentHandlers(false);
        Capture capture = new Capture();
        Filter original = r -> !r.getMessage().contains("DROPME");
        capture.setFilter(original);
        parent.addHandler(capture);
        Logger child = Logger.getLogger("d2fa.test.parent.child");
        try {
            CommandLogMask.JulMask mask = CommandLogMask.JulMask.install(Collections.singletonList(parent), masker());
            assertNotNull(mask);
            assertEquals(1, mask.size());
            child.log(Level.INFO, "{0} issued server command: {1}", new Object[]{"Steve", "/auth SECRET-CODE-123"});
            child.info("Steve issued server command: /discord2fa:dcauth SECRET-2");
            child.info("Steve issued server command: /list");
            child.info("DROPME issued server command: /auth SECRET-3");
            assertEquals(Arrays.asList("Steve issued server command: /auth ***",
                    "Steve issued server command: /discord2fa:dcauth ***", "Steve issued server command: /list"),
                    capture.lines, "earlier filter still applies");

            // a second install (a new plugin instance) unwraps the earlier filter instead of stacking
            CommandLogMask.JulMask again = CommandLogMask.JulMask.install(Collections.singletonList(parent), masker());
            Filter now = capture.getFilter();
            assertTrue(now instanceof CommandLogMask.MaskingFilter);
            assertSame(original, ((CommandLogMask.MaskingFilter) now).get());
            capture.lines.clear();
            child.info("Steve issued server command: /auth SECRET-4");
            assertEquals(Collections.singletonList("Steve issued server command: /auth ***"), capture.lines);

            again.uninstall();
            assertSame(original, capture.getFilter(), "uninstall restores the earlier filter");
            capture.lines.clear();
            child.info("Steve issued server command: /auth VISIBLE");
            assertEquals(Collections.singletonList("Steve issued server command: /auth VISIBLE"), capture.lines,
                    "control: without the mask the argument is logged");
            mask.uninstall(); // the first instance's handle no longer owns the filter: leaves it alone
            assertSame(original, capture.getFilter());
        } finally {
            parent.removeHandler(capture);
            parent.setUseParentHandlers(true);
        }
    }

    @Test
    void publicInstallUsesTheFallbackWithoutLog4jAndUninstalls() {
        Logger root = Logger.getLogger("");
        Capture capture = new Capture();
        root.addHandler(capture);
        try {
            assertTrue(CommandLogMask.install(null, NAMES));
            assertTrue(CommandLogMask.install(null, NAMES), "installing twice replaces, never stacks");
            Filter installed = capture.getFilter();
            assertTrue(installed instanceof CommandLogMask.MaskingFilter);
            assertNull(((CommandLogMask.MaskingFilter) installed).get());
            Logger.getLogger("d2fa.test.other").info("Steve issued server command: /dcauth SECRET");
            assertTrue(capture.lines.contains("Steve issued server command: /dcauth ***"), capture.lines.toString());
            assertFalse(capture.lines.toString().contains("SECRET"));
            CommandLogMask.uninstall();
            assertNull(capture.getFilter());
        } finally {
            root.removeHandler(capture);
        }
    }

    // ------------------------------------------------------------------ real log4j (optional)

    /**
     * Runs against real log4j jars when {@code -Dd2fa.log4j.jars=<api.jar>:<core.jar>} is given (the lab used the
     * 2.25.2 jars of Paper 1.21.11 and the 2.26.0 jars of 26.3); skipped otherwise. Default log4j configuration:
     * ERROR and above to System.out.
     */
    @Test
    void realLog4jMasksAndUnmasks() throws Exception {
        String jars = System.getProperty("d2fa.log4j.jars", "");
        Assumptions.assumeTrue(!jars.isEmpty(), "set -Dd2fa.log4j.jars to run against real log4j");
        List<URL> urls = new ArrayList<>();
        for (String j : jars.split(File.pathSeparator)) {
            urls.add(new File(j).toURI().toURL());
        }
        PrintStream oldOut = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, "UTF-8"));
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), null)) {
            Class<?> lm = loader.loadClass("org.apache.logging.log4j.LogManager");
            Object logger = lm.getMethod("getLogger", String.class).invoke(null, "net.minecraft.server.Test");
            Method error = logger.getClass().getMethod("error", String.class);
            Method error2 = logger.getClass().getMethod("error", String.class, Object.class, Object.class);
            List<String> debug = new ArrayList<>();
            CommandLogMaskLog4j.Installed first = CommandLogMaskLog4j.install(loader, masker(), debug::add);
            assertNotNull(first, debug.toString());
            CommandLogMaskLog4j.Installed second = CommandLogMaskLog4j.install(loader, masker(), debug::add);
            assertNotNull(second, debug.toString());
            assertTrue(second.where().contains("removed 1 stale"), second.where());
            assertEquals(1, ourFilters(lm), "no stacking");

            error.invoke(logger, "Steve issued server command: /auth SECRET-CODE-123");
            error2.invoke(logger, "{} issued server command: {}", "Steve", "/Discord2FA:DCAUTH SECRET-2");
            error.invoke(logger, "Steve issued server command: /list");
            String masked = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            assertTrue(masked.contains("Steve issued server command: /auth ***"), masked);
            assertTrue(masked.contains("Steve issued server command: /Discord2FA:DCAUTH ***"), masked);
            assertTrue(masked.contains("Steve issued server command: /list"), masked);
            assertFalse(masked.contains("SECRET"), masked);

            second.uninstall();
            first.uninstall();
            assertEquals(0, ourFilters(lm), "uninstall removes the filter");
            buffer.reset();
            error.invoke(logger, "Steve issued server command: /auth VISIBLE-CONTROL");
            String plain = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            assertTrue(plain.contains("/auth VISIBLE-CONTROL"), "control: " + plain);
        } finally {
            System.setOut(oldOut);
        }
    }

    private static int ourFilters(Class<?> logManager) throws Exception {
        Object root = logManager.getMethod("getRootLogger").invoke(null);
        Object config = root.getClass().getMethod("get").invoke(root);
        Object filter = config.getClass().getMethod("getFilter").invoke(config);
        int n = 0;
        List<Object> all = new ArrayList<>();
        if (filter instanceof Iterable) {
            for (Object f : (Iterable<?>) filter) {
                all.add(f);
            }
        } else if (filter != null) {
            all.add(filter);
        }
        for (Object f : all) {
            if (CommandLogMaskLog4j.MARKER.equals(String.valueOf(f))) {
                n++;
            }
        }
        return n;
    }
}
