package io.github.eylexlive.discord2fa.util;

import java.util.concurrent.Executor;

/**
 * Thread hopping and timers (spec 4, 6). This interface has no Bukkit types so services can be tested with a
 * manual implementation ({@code src/test/.../testing/ManualScheduler}); {@link BukkitTaskScheduler} is the only
 * class that touches {@code BukkitScheduler}.
 *
 * <p>Time is expressed in server ticks (20 per second).
 *
 * <h2>Semantics</h2>
 * <ul>
 *   <li>{@link #runSync}: runs {@code task} on the server thread. If the caller already is on the server
 *       thread, the task runs <b>inline, before {@code runSync} returns</b>; otherwise it runs on the next tick.</li>
 *   <li>{@link #runAsync}: runs {@code task} on a background thread, never inline.</li>
 *   <li>{@link #runLater} / {@link #runTimer}: run on the server thread after the delay; return a handle.</li>
 *   <li>After the plugin is disabled, new tasks are silently dropped (Bukkit refuses to schedule them);
 *       continuations must therefore not rely on running during shutdown.</li>
 *   <li>Exceptions thrown by a task are logged by the implementation and do not cancel a timer.</li>
 * </ul>
 */
public interface Scheduler {

    /** Handle to a delayed or repeating task. */
    interface Task {
        /** Cancels the task; idempotent; safe from any thread. */
        void cancel();

        /** @return true once {@link #cancel()} was called (whether a finished one-shot task reports true is unspecified) */
        boolean isCancelled();
    }

    /** @param task work that touches Bukkit; runs on the server thread (inline if already there) */
    void runSync(Runnable task);

    /** @param task blocking or slow work; runs on a background thread */
    void runAsync(Runnable task);

    /**
     * @param task       work for the server thread
     * @param delayTicks delay in ticks, &gt;= 0
     * @return handle to cancel it
     */
    Task runLater(Runnable task, long delayTicks);

    /**
     * @param task        work for the server thread
     * @param delayTicks  initial delay in ticks, &gt;= 0
     * @param periodTicks period in ticks, &gt;= 1
     * @return handle to cancel it (the countdown of a session is one such task)
     */
    Task runTimer(Runnable task, long delayTicks, long periodTicks);

    /** @return true if the current thread is the server thread */
    boolean isServerThread();

    /** @return an {@link Executor} view of {@link #runSync} (for {@code CompletableFuture.thenAcceptAsync}) */
    default Executor syncExecutor() {
        return this::runSync;
    }

    /** @return an {@link Executor} view of {@link #runAsync} */
    default Executor asyncExecutor() {
        return this::runAsync;
    }
}
