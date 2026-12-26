package io.github.eylexlive.discord2fa.discord;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Burst-safe queue for direct messages (package B, package-private, no JDA types).
 *
 * <p>After a restart many players join at once. Opening many DM channels in a short time is a known trigger of
 * Discord's anti-spam answer 40003 ("You are opening direct messages too fast"), so DMs are started one by one:
 * at most one start every {@code intervalMillis}, at most {@code maxInFlight} sends running, FIFO per priority,
 * {@link Priority#HIGH} (player approval / code / link DMs) before {@link Priority#LOW} (admin notifications).
 * {@link #slowDown()} (called on 40003) multiplies the interval for a while.
 *
 * <p>One daemon thread ({@code Discord2FA-Discord-DM}) starts the jobs; a job only queues JDA requests and must
 * call the {@code done} callback exactly once when its send finished, which frees the slot. {@link #shutdown}
 * drops every job that was not started ({@link Job#drop()}); jobs already started are not touched here.
 */
final class DmPacer {

    /** A queued send. */
    interface Job {
        /**
         * Starts the send (non-blocking). Called on the pacer thread.
         *
         * @param done call exactly once when the send finished (success or failure)
         */
        void run(Runnable done);

        /** The job will never run (shutdown): complete its future. Must not throw. */
        void drop();
    }

    /** Queue priority. */
    enum Priority { HIGH, LOW }

    /** How long a {@link #slowDown()} lasts. */
    static final long PENALTY_MILLIS = 60_000L;
    /** Interval used during a penalty, at least. */
    static final long PENALTY_MIN_INTERVAL_MILLIS = 2_000L;
    /** Interval used during a penalty, at most. */
    static final long PENALTY_MAX_INTERVAL_MILLIS = 10_000L;

    private final long baseInterval;
    private final int maxInFlight;
    private final LongSupplier clock;
    private final ScheduledExecutorService executor;

    private final Object lock = new Object();
    private final ArrayDeque<Job> high = new ArrayDeque<>();
    private final ArrayDeque<Job> low = new ArrayDeque<>();
    private int inFlight;
    private long nextAllowed = Long.MIN_VALUE;
    private long penaltyUntil = Long.MIN_VALUE;
    private long penaltyInterval;
    private boolean shutdown;
    private ScheduledFuture<?> scheduledDrain;

    /**
     * @param intervalMillis minimum time between two DM starts (0 = no spacing)
     * @param maxInFlight    maximum concurrent sends (at least 1)
     * @param clock          milliseconds clock (monotonic in production)
     * @param threadFactory  factory for the single pacer thread (daemon)
     */
    DmPacer(long intervalMillis, int maxInFlight, LongSupplier clock, ThreadFactory threadFactory) {
        this.baseInterval = Math.max(0L, intervalMillis);
        this.maxInFlight = Math.max(1, maxInFlight);
        this.clock = clock;
        this.executor = Executors.newSingleThreadScheduledExecutor(threadFactory);
    }

    /**
     * Queues a job at the end of its priority.
     *
     * @return false if the pacer is shut down (the caller must drop the job itself)
     */
    boolean submit(Job job, Priority priority) {
        synchronized (lock) {
            if (shutdown) {
                return false;
            }
            (priority == Priority.HIGH ? high : low).addLast(job);
        }
        kick();
        return true;
    }

    /**
     * Queues a job at the head of the high queue (retry after 40003).
     *
     * @return false if shut down
     */
    boolean submitFirst(Job job) {
        synchronized (lock) {
            if (shutdown) {
                return false;
            }
            high.addFirst(job);
        }
        kick();
        return true;
    }

    /** Discord answered 40003: space DM starts further apart for {@link #PENALTY_MILLIS}. */
    void slowDown() {
        synchronized (lock) {
            long now = clock.getAsLong();
            long current = currentInterval(now);
            penaltyInterval = Math.min(PENALTY_MAX_INTERVAL_MILLIS, Math.max(PENALTY_MIN_INTERVAL_MILLIS, current * 2));
            penaltyUntil = now + PENALTY_MILLIS;
            nextAllowed = Math.max(nextAllowed, now + penaltyInterval);
        }
    }

    /** @return jobs waiting to start */
    int queued() {
        synchronized (lock) {
            return high.size() + low.size();
        }
    }

    /** @return sends started and not yet done */
    int inFlight() {
        synchronized (lock) {
            return inFlight;
        }
    }

    /** @return the interval in effect now (tests, diagnostics) */
    long currentInterval() {
        synchronized (lock) {
            return currentInterval(clock.getAsLong());
        }
    }

    private long currentInterval(long now) {
        return now < penaltyUntil ? Math.max(baseInterval, penaltyInterval) : baseInterval;
    }

    /**
     * Stops the pacer thread and drops every job that has not started. Idempotent.
     *
     * @param waitMillis how long to wait for the pacer thread to end
     * @return true if the thread ended in time
     */
    boolean shutdown(long waitMillis) {
        List<Job> dropped = new ArrayList<>();
        synchronized (lock) {
            if (!shutdown) {
                shutdown = true;
                dropped.addAll(high);
                dropped.addAll(low);
                high.clear();
                low.clear();
            }
        }
        executor.shutdownNow();
        for (Job job : dropped) {
            try {
                job.drop();
            } catch (RuntimeException ignored) {
                // drop() must not throw; never let one job stop the others from completing
            }
        }
        try {
            return executor.awaitTermination(Math.max(0L, waitMillis), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void kick() {
        try {
            executor.execute(this::drain);
        } catch (RejectedExecutionException e) {
            // shut down concurrently: shutdown() dropped (or will drop) everything still queued
        }
    }

    private void drain() {
        while (true) {
            Job job;
            synchronized (lock) {
                if (shutdown || inFlight >= maxInFlight) {
                    return;
                }
                ArrayDeque<Job> queue = !high.isEmpty() ? high : low;
                if (queue.isEmpty()) {
                    return;
                }
                long now = clock.getAsLong();
                if (now < nextAllowed) {
                    if (scheduledDrain == null || scheduledDrain.isDone()) {
                        try {
                            scheduledDrain = executor.schedule(this::scheduledDrain, nextAllowed - now,
                                    TimeUnit.MILLISECONDS);
                        } catch (RejectedExecutionException e) {
                            return;
                        }
                    }
                    return;
                }
                job = queue.pollFirst();
                inFlight++;
                nextAllowed = now + currentInterval(now);
            }
            Runnable done = doneCallback();
            try {
                job.run(done);
            } catch (RuntimeException e) {
                done.run();
            }
        }
    }

    /**
     * Body of the delayed drain. Clears {@link #scheduledDrain} first: while this task runs its own future is not
     * done yet, so without the reset a drain that finds the interval extended again ({@link #slowDown()}) would
     * not reschedule and the queue would stall until the next submit.
     */
    private void scheduledDrain() {
        synchronized (lock) {
            scheduledDrain = null;
        }
        drain();
    }

    private Runnable doneCallback() {
        AtomicBoolean once = new AtomicBoolean();
        return () -> {
            if (once.compareAndSet(false, true)) {
                synchronized (lock) {
                    inFlight--;
                }
                kick();
            }
        };
    }
}
