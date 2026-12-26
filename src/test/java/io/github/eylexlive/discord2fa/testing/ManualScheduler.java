package io.github.eylexlive.discord2fa.testing;

import io.github.eylexlive.discord2fa.util.Scheduler;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Deterministic {@link Scheduler} for tests. Shared fixture for all packages' tests.
 *
 * <ul>
 *   <li>{@link #ManualScheduler()}: {@code runSync} and {@code runAsync} run inline; timed tasks wait for
 *       {@link #tick(long)}.</li>
 *   <li>{@link #deferred()}: {@code runSync} / {@code runAsync} are queued (from any thread) and run by
 *       {@link #runPending()} on the test thread, which simulates the hop to the server thread.</li>
 * </ul>
 * {@link #isServerThread()} returns {@link #setServerThread(boolean)}'s value (default true).
 *
 * <p><b>Caveat:</b> the default constructor runs {@code runAsync} inline, although the {@code Scheduler} contract
 * says "never inline" in production. Tests of flows whose correctness depends on ordering between the server
 * thread and async work (pre-login vs join, storage continuations, button clicks) must use {@link #deferred()}
 * and drive {@link #runPending()} explicitly; the inline mode is only for simple unit tests.
 */
public final class ManualScheduler implements Scheduler {

    private final boolean deferred;
    private final Queue<Runnable> pendingSync = new ConcurrentLinkedQueue<>();
    private final Queue<Runnable> pendingAsync = new ConcurrentLinkedQueue<>();
    private final List<Timed> timed = new ArrayList<>();
    private long tick;
    private volatile boolean serverThread = true;

    /** Inline sync/async, manual timers. */
    public ManualScheduler() {
        this(false);
    }

    private ManualScheduler(boolean deferred) {
        this.deferred = deferred;
    }

    /** @return a scheduler that queues sync and async work until {@link #runPending()} */
    public static ManualScheduler deferred() {
        return new ManualScheduler(true);
    }

    /** @param value what {@link #isServerThread()} returns */
    public void setServerThread(boolean value) {
        this.serverThread = value;
    }

    @Override
    public void runSync(Runnable task) {
        if (deferred) {
            pendingSync.add(task);
        } else {
            task.run();
        }
    }

    @Override
    public void runAsync(Runnable task) {
        if (deferred) {
            pendingAsync.add(task);
        } else {
            task.run();
        }
    }

    /**
     * Runs queued async then sync work until both queues are empty (work may enqueue more work).
     *
     * @return number of tasks run
     */
    public int runPending() {
        int n = 0;
        while (true) {
            Runnable r = pendingAsync.poll();
            if (r == null) {
                r = pendingSync.poll();
            }
            if (r == null) {
                return n;
            }
            r.run();
            n++;
        }
    }

    /** @return queued sync tasks */
    public int pendingSyncCount() {
        return pendingSync.size();
    }

    @Override
    public synchronized Task runLater(Runnable task, long delayTicks) {
        Timed t = new Timed(task, tick + Math.max(0, delayTicks), 0);
        timed.add(t);
        return t;
    }

    @Override
    public synchronized Task runTimer(Runnable task, long delayTicks, long periodTicks) {
        Timed t = new Timed(task, tick + Math.max(0, delayTicks), Math.max(1, periodTicks));
        timed.add(t);
        return t;
    }

    @Override
    public boolean isServerThread() {
        return serverThread;
    }

    /** @return ticks elapsed */
    public synchronized long currentTick() {
        return tick;
    }

    /** @return timed tasks not cancelled and not finished */
    public synchronized int activeTimedTasks() {
        int n = 0;
        for (Timed t : timed) {
            if (!t.cancelled) {
                n++;
            }
        }
        return n;
    }

    /**
     * Advances time, running due timed tasks in order (a task due at tick T runs when the clock reaches T).
     * Tasks scheduled with delay 0 run on the next call of {@code tick(1)} or {@code tick(0)}.
     *
     * @param ticks ticks to advance, &gt;= 0
     */
    public void tick(long ticks) {
        runDue();
        for (long i = 0; i < ticks; i++) {
            synchronized (this) {
                tick++;
            }
            runDue();
        }
    }

    private void runDue() {
        while (true) {
            Timed next = null;
            synchronized (this) {
                for (Timed t : timed) {
                    if (!t.cancelled && t.due <= tick && (next == null || t.due < next.due)) {
                        next = t;
                    }
                }
                if (next == null) {
                    timed.removeIf(t -> t.cancelled);
                    return;
                }
                if (next.period > 0) {
                    next.due = tick + next.period;
                } else {
                    next.cancelled = true;
                }
            }
            next.task.run();
        }
    }

    private static final class Timed implements Task {
        private final Runnable task;
        private final long period;
        private long due;
        private volatile boolean cancelled;

        Timed(Runnable task, long due, long period) {
            this.task = task;
            this.due = due;
            this.period = period;
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }
}
