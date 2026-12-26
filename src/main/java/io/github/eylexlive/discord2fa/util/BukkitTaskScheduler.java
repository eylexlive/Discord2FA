package io.github.eylexlive.discord2fa.util;

import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

/**
 * {@link Scheduler} on top of {@code BukkitScheduler}. The only class that touches the Bukkit scheduler
 * (spec 4). Thread-safe.
 */
public final class BukkitTaskScheduler implements Scheduler {

    private final Plugin plugin;

    /** @param plugin owning plugin */
    public BukkitTaskScheduler(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public void runSync(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (Bukkit.isPrimaryThread()) {
            safe(task).run();
            return;
        }
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, safe(task));
        } catch (IllegalPluginAccessException ignored) {
            // plugin disabled between the check and the call: drop, as documented
        }
    }

    @Override
    public void runAsync(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, safe(task));
        } catch (IllegalPluginAccessException ignored) {
            // dropped
        }
    }

    @Override
    public Task runLater(Runnable task, long delayTicks) {
        Objects.requireNonNull(task, "task");
        if (!plugin.isEnabled()) {
            return CANCELLED;
        }
        try {
            return wrap(Bukkit.getScheduler().runTaskLater(plugin, safe(task), Math.max(0L, delayTicks)));
        } catch (IllegalPluginAccessException e) {
            return CANCELLED;
        }
    }

    @Override
    public Task runTimer(Runnable task, long delayTicks, long periodTicks) {
        Objects.requireNonNull(task, "task");
        if (!plugin.isEnabled()) {
            return CANCELLED;
        }
        try {
            return wrap(Bukkit.getScheduler().runTaskTimer(plugin, safe(task), Math.max(0L, delayTicks),
                    Math.max(1L, periodTicks)));
        } catch (IllegalPluginAccessException e) {
            return CANCELLED;
        }
    }

    @Override
    public boolean isServerThread() {
        return Bukkit.isPrimaryThread();
    }

    private Runnable safe(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable t) {
                plugin.getLogger().log(Level.SEVERE, "Unhandled exception in a scheduled task", t);
            }
        };
    }

    /**
     * The handle keeps its own flag: {@code BukkitTask#isCancelled()} does not exist in the 1.8.8 API (checked in
     * spigot-api 1.8.8; present from 1.12.2 in the version matrix), and the {@link Task} contract only promises
     * "true once {@code cancel()} was called".
     */
    private static Task wrap(BukkitTask bukkitTask) {
        return new Task() {
            private final AtomicBoolean cancelled = new AtomicBoolean();

            @Override
            public void cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    bukkitTask.cancel();
                }
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };
    }

    private static final Task CANCELLED = new Task() {
        @Override
        public void cancel() {
        }

        @Override
        public boolean isCancelled() {
            return true;
        }
    };
}
