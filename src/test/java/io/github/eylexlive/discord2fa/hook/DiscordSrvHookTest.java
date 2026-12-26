package io.github.eylexlive.discord2fa.hook;

import io.github.eylexlive.discord2fa.core.ExternalLinkSource.Lookup;
import io.github.eylexlive.discord2fa.hook.DiscordSrvAccess.Snapshot;
import io.github.eylexlive.discord2fa.hook.DiscordSrvAccess.State;
import io.github.eylexlive.discord2fa.hook.HookTestSupport.CapturingLogger;
import io.github.eylexlive.discord2fa.hook.HookTestSupport.ManualExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordSrvHookTest {

    private static final String ID = "123456789012345678";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    /** Fake DiscordSRV: a snapshot per state, a query function, a logger standing in for DiscordSRV's own. */
    final class FakeDiscordSrv implements DiscordSrvAccess {
        State state = State.READY;
        boolean fileBackend;
        volatile boolean stillReady = true;
        Function<UUID, String> answer = id -> null;
        Logger pluginLogger = discordSrvLogger.logger;
        RuntimeException snapshotFailure;
        Error snapshotError;
        final AtomicInteger queries = new AtomicInteger();

        @Override
        public Snapshot snapshot() {
            if (snapshotFailure != null) {
                throw snapshotFailure;
            }
            if (snapshotError != null) {
                throw snapshotError;
            }
            if (state != State.READY) {
                return Snapshot.of(state);
            }
            return Snapshot.ready(pluginLogger, fileBackend, new Query() {
                @Override
                public String discordId(UUID playerId) {
                    queries.incrementAndGet();
                    return answer.apply(playerId);
                }

                @Override
                public boolean stillReady() {
                    return stillReady;
                }
            });
        }
    }

    private CapturingLogger log;
    private CapturingLogger discordSrvLogger;
    private FakeDiscordSrv discordSrv;
    private ExecutorService executor;
    private DiscordSrvHook hook;
    private final List<DiscordSrvHook> toClose = new ArrayList<>();

    @BeforeEach
    void setUp() {
        log = new CapturingLogger();
        discordSrvLogger = new CapturingLogger();
        discordSrv = new FakeDiscordSrv();
        executor = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "test-lookup");
            t.setDaemon(true);
            return t;
        });
        hook = track(new DiscordSrvHook(log.logger, () -> discordSrv, executor));
    }

    @AfterEach
    void tearDown() {
        for (DiscordSrvHook h : toClose) {
            h.close();
        }
        executor.shutdownNow();
    }

    private DiscordSrvHook track(DiscordSrvHook h) {
        toClose.add(h);
        return h;
    }

    private Lookup lookup() {
        return hook.lookup(PLAYER, TIMEOUT);
    }

    // ------------------------------------------------------------------ answers

    @Test
    void validSnowflakeIsLinked() {
        discordSrv.answer = id -> " " + ID + " ";
        assertEquals(Lookup.linked(ID), lookup());
    }

    @Test
    void nullIsNotLinkedOnEveryBackendWhenErrorsAreVisible() {
        discordSrv.fileBackend = true;
        assertEquals(Lookup.notLinked(), lookup());
        discordSrv.fileBackend = false;
        assertEquals(Lookup.notLinked(), lookup());
    }

    @Test
    void invalidValueIsFailedAndLoggedOnceWithoutTheValue() {
        // A7.4 (F2, changed on purpose): a value that is not an id is a broken answer, never "not linked"
        discordSrv.answer = id -> "12345";
        assertEquals(Lookup.failed(), lookup());
        assertEquals(Lookup.failed(), lookup());
        assertEquals(1, log.count(Level.WARNING), log.all());
        assertFalse(log.all().contains("12345"), "value never logged");
    }

    // ------------------------------------------------------------------ the JDBC fail-open hazard

    @Test
    void errorLoggedByDiscordSrvDuringTheCallIsFailedNotNotLinked() {
        // JdbcAccountLinkManager#getDiscordIdBypassCache: catch SQLException → DiscordSRV.error(e) → return null
        discordSrv.answer = id -> {
            discordSrvLogger.logger.log(Level.SEVERE, "java.sql.SQLException: connection closed");
            return null;
        };
        assertEquals(Lookup.failed(), lookup());
        assertTrue(log.anyContains("logged an error"), log.all());

        discordSrv.answer = id -> {
            discordSrvLogger.logger.log(Level.WARNING, "boom", new IllegalStateException());
            return null;
        };
        assertEquals(Lookup.failed(), lookup(), "a record with a throwable counts too");
    }

    @Test
    void errorsFromOtherThreadsDoNotFailTheLookup() throws Exception {
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch logged = new CountDownLatch(1);
        discordSrv.answer = id -> {
            inCall.countDown();
            await(logged);
            return null;
        };
        Thread other = new Thread(() -> {
            await(inCall);
            discordSrvLogger.logger.severe("unrelated DiscordSRV error on another thread");
            logged.countDown();
        });
        other.start();
        assertEquals(Lookup.notLinked(), lookup());
        other.join(5000);
    }

    @Test
    void errorsOutsideALookupAreIgnored() {
        assertEquals(Lookup.notLinked(), lookup());
        discordSrvLogger.logger.severe("later error on the test thread, no lookup running");
        assertEquals(Lookup.notLinked(), lookup());
    }

    @Test
    void blindLoggerMakesNullFromDatabaseBackendFailed() {
        discordSrvLogger.logger.setLevel(Level.OFF);
        discordSrv.fileBackend = false;
        assertEquals(Lookup.failed(), lookup());
        assertTrue(log.anyContains("hides SEVERE"), log.all());

        discordSrv.fileBackend = true;
        assertEquals(Lookup.notLinked(), lookup(), "file backends cannot fail");

        discordSrv.fileBackend = false;
        discordSrv.answer = id -> ID;
        assertEquals(Lookup.linked(ID), lookup(), "a real id is still an answer");
    }

    // ------------------------------------------------------------------ DiscordSRV state

    @Test
    void everyNotReadyStateIsFailedAndLoggedOncePerCause() {
        for (State s : new State[]{State.DISABLED, State.REPLACED, State.NOT_READY, State.NO_MANAGER}) {
            discordSrv.state = s;
            assertEquals(Lookup.failed(), lookup(), s.name());
            assertEquals(Lookup.failed(), lookup(), s.name());
        }
        assertEquals(4, log.count(Level.WARNING), log.all());
        assertEquals(0, discordSrv.queries.get(), "no query while not ready");
    }

    @Test
    void goingNotReadyDuringTheCallIsFailed() {
        discordSrv.answer = id -> {
            discordSrv.stillReady = false;
            return null;
        };
        assertEquals(Lookup.failed(), lookup());
    }

    @Test
    void exceptionsAndLinkageErrorsAreFailed() {
        discordSrv.answer = id -> {
            throw new IllegalStateException("boom");
        };
        assertEquals(Lookup.failed(), lookup());
        discordSrv.answer = id -> {
            throw new AbstractMethodError("old DiscordSRV");
        };
        assertEquals(Lookup.failed(), lookup());
        discordSrv.answer = id -> {
            throw new OutOfMemoryError("not swallowed by the task, still failed for the caller");
        };
        assertEquals(Lookup.failed(), lookup());
        discordSrv.answer = id -> null;
        discordSrv.snapshotFailure = new IllegalArgumentException("plugin not initialised");
        assertEquals(Lookup.failed(), lookup());
    }

    @Test
    void missingDiscordSrvClassesAreFailed() {
        discordSrv.snapshotError = new NoClassDefFoundError("github/scarsz/discordsrv/DiscordSRV");
        assertEquals(Lookup.failed(), lookup());
        assertFalse(hook.isAvailable());
        assertTrue(log.anyContains("missing or incompatible"), log.all());

        DiscordSrvHook noFactory = track(new DiscordSrvHook(log.logger, () -> {
            throw new NoClassDefFoundError("github/scarsz/discordsrv/DiscordSRV");
        }, executor));
        assertEquals(Lookup.failed(), noFactory.lookup(PLAYER, TIMEOUT));
        assertFalse(noFactory.isAvailable());
    }

    /** A5.1.1 (P2): a disabled DiscordSRV is asked through Bukkit first and reported as disabled. */
    @Test
    void disabledDiscordSrvIsReportedAsDisabledNotAsMissingClasses() {
        java.util.concurrent.atomic.AtomicInteger touched = new java.util.concurrent.atomic.AtomicInteger();
        Boolean[] state = {Boolean.FALSE};
        DiscordSrvHook disabled = track(new DiscordSrvHook(log.logger, () -> {
            touched.incrementAndGet();
            throw new NoClassDefFoundError("github/scarsz/discordsrv/DiscordSRV");
        }, () -> state[0], executor));
        assertEquals(Lookup.failed(), disabled.lookup(PLAYER, TIMEOUT));
        assertFalse(disabled.isAvailable());
        assertEquals(DiscordSrvHook.STATE_DISABLED, disabled.state());
        assertEquals(0, touched.get(), "no DiscordSRV class is touched while it is disabled");
        assertTrue(log.anyContains("installed but disabled"), log.all());
        assertFalse(log.anyContains("missing or incompatible"), log.all());
        state[0] = null;
        assertEquals(DiscordSrvHook.STATE_NOT_INSTALLED, disabled.state());
        assertEquals(Lookup.failed(), disabled.lookup(PLAYER, TIMEOUT));
        state[0] = Boolean.TRUE;
        assertEquals(DiscordSrvHook.STATE_INCOMPATIBLE, disabled.state());

        DiscordSrvHook ready = track(new DiscordSrvHook(log.logger, () -> discordSrv, () -> Boolean.TRUE, executor));
        assertEquals(DiscordSrvHook.STATE_READY, ready.state());
    }

    @Test
    void realHookWithoutRunningDiscordSrvFailsClosed() {
        // DiscordSRV 1.29.0 is on the test class path, but its class cannot even be initialised here (its log4j
        // dependencies are excluded from the pom): the "missing or incompatible DiscordSRV" path with the real
        // adapter. The look-up must be FAILED, never NOT_LINKED, and nothing may throw.
        DiscordSrvHook real = track(new DiscordSrvHook(log.logger));
        assertEquals("DiscordSRV", real.name());
        assertFalse(real.isAvailable());
        assertEquals(Lookup.failed(), real.lookup(PLAYER, TIMEOUT));
    }

    // ------------------------------------------------------------------ bounds

    @Test
    void timeoutIsFailedAndTheLateCallIsNotInterrupted() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(1);
        discordSrv.answer = id -> {
            try {
                while (!release.await(10, TimeUnit.MILLISECONDS)) {
                    if (Thread.currentThread().isInterrupted()) {
                        interrupted.set(true);
                    }
                }
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            finished.countDown();
            return ID;
        };
        long start = System.nanoTime();
        assertEquals(Lookup.failed(), hook.lookup(PLAYER, Duration.ofMillis(100)));
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(tookMs < 2000, "bounded: " + tookMs + " ms");
        release.countDown();
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        assertFalse(interrupted.get(), "a running DiscordSRV call is never interrupted");
        assertTrue(log.anyContains("did not answer"), log.all());
    }

    @Test
    void noTimeLeftIsFailedWithoutCallingDiscordSrv() {
        discordSrv.answer = id -> ID;
        assertEquals(Lookup.failed(), hook.lookup(PLAYER, Duration.ZERO));
        assertEquals(Lookup.failed(), hook.lookup(PLAYER, Duration.ofMillis(-5)));
        assertEquals(Lookup.failed(), hook.lookup(PLAYER, null));
        assertEquals(0, discordSrv.queries.get());
        assertEquals(Lookup.linked(ID), hook.lookup(PLAYER, Duration.ofSeconds(Long.MAX_VALUE)), "huge timeout ok");
    }

    @Test
    void fullQueueIsFailed() {
        ManualExecutor rejecting = new ManualExecutor();
        rejecting.reject = true;
        DiscordSrvHook busy = track(new DiscordSrvHook(log.logger, () -> discordSrv, rejecting));
        assertEquals(Lookup.failed(), busy.lookup(PLAYER, TIMEOUT));
        assertTrue(log.anyContains("too many"), log.all());
    }

    @Test
    void realExecutorIsBoundedAndDaemon() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean daemon = new AtomicBoolean();
        discordSrv.answer = id -> {
            daemon.set(Thread.currentThread().isDaemon());
            await(release);
            return null;
        };
        DiscordSrvHook real = track(new DiscordSrvHook(log.logger, () -> discordSrv, DiscordSrvHook.newExecutor()));
        // two threads + 32 queued are accepted, the next ones are rejected → FAILED immediately
        List<Thread> callers = new ArrayList<>();
        for (int i = 0; i < 34; i++) {
            Thread t = new Thread(() -> real.lookup(PLAYER, Duration.ofSeconds(10)));
            t.setDaemon(true);
            t.start();
            callers.add(t);
        }
        Thread.sleep(300);
        long start = System.nanoTime();
        assertEquals(Lookup.failed(), real.lookup(PLAYER, Duration.ofSeconds(10)));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000, "rejected at once");
        release.countDown();
        for (Thread t : callers) {
            t.join(5000);
        }
        assertTrue(daemon.get());
    }

    // ------------------------------------------------------------------ recovery, logger handling, close

    @Test
    void recoveryIsLoggedOnceAfterFailures() {
        discordSrv.state = State.NOT_READY;
        assertEquals(Lookup.failed(), lookup());
        discordSrv.state = State.READY;
        discordSrv.answer = id -> ID;
        assertEquals(Lookup.linked(ID), lookup());
        assertEquals(Lookup.linked(ID), lookup());
        assertEquals(1, log.count(Level.INFO), log.all());
        discordSrv.state = State.NOT_READY;
        assertEquals(Lookup.failed(), lookup());
        assertEquals(2, log.count(Level.WARNING), "cause reported again after recovery: " + log.all());
    }

    @Test
    void detectorFollowsDiscordSrvsLoggerAndIsDetachedOnClose() {
        assertEquals(Lookup.notLinked(), lookup());
        assertTrue(hook.isAttachedTo(discordSrvLogger.logger));

        CapturingLogger replacement = new CapturingLogger();
        discordSrv.pluginLogger = replacement.logger;
        int before = replacement.logger.getHandlers().length;
        assertEquals(Lookup.notLinked(), lookup());
        assertTrue(hook.isAttachedTo(replacement.logger));
        assertEquals(before + 1, replacement.logger.getHandlers().length);
        assertEquals(1, discordSrvLogger.logger.getHandlers().length, "old logger: only its own handler left");

        hook.close();
        assertEquals(before, replacement.logger.getHandlers().length, "detached on close");
        assertEquals(Lookup.failed(), lookup(), "closed hook fails closed");
        assertFalse(hook.isAvailable());
        hook.close();
    }

    @Test
    void isAvailableFollowsState() {
        assertTrue(hook.isAvailable());
        discordSrv.state = State.NOT_READY;
        assertFalse(hook.isAvailable());
        discordSrv.state = State.READY;
        discordSrv.snapshotFailure = new IllegalStateException();
        assertFalse(hook.isAvailable());
    }

    @Test
    void logsNeverContainIdsOrUuids() {
        discordSrv.answer = id -> {
            discordSrvLogger.logger.severe("db error");
            return null;
        };
        lookup();
        discordSrv.answer = id -> "not-an-id";
        lookup();
        discordSrv.answer = id -> ID;
        lookup();
        String all = log.all();
        assertFalse(all.contains(ID), all);
        assertFalse(all.contains(PLAYER.toString()), all);
        assertFalse(all.contains("not-an-id"), all);
    }

    // ------------------------------------------------------------------ helpers

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
