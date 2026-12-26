package io.github.eylexlive.discord2fa.testing;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.util.Scheduler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManualSchedulerTest {

    @Test
    void inlineSyncAndTimers() {
        ManualScheduler s = new ManualScheduler();
        List<String> log = new ArrayList<>();
        s.runSync(() -> log.add("sync"));
        s.runAsync(() -> log.add("async"));
        Scheduler.Task later = s.runLater(() -> log.add("later"), 20);
        Scheduler.Task timer = s.runTimer(() -> log.add("t" + s.currentTick()), 0, 10);
        assertEquals(Java8.listOf("sync", "async"), log);
        s.tick(0);
        assertEquals(Java8.listOf("sync", "async", "t0"), log);
        s.tick(20);
        assertEquals(Java8.listOf("sync", "async", "t0", "t10", "later", "t20"), log);
        assertTrue(later.isCancelled());
        timer.cancel();
        s.tick(100);
        assertEquals(6, log.size());
        assertEquals(0, s.activeTimedTasks());
    }

    @Test
    void deferredQueuesUntilRunPending() {
        ManualScheduler s = ManualScheduler.deferred();
        List<String> log = new ArrayList<>();
        CompletableFuture.runAsync(() -> s.runSync(() -> log.add("from other thread"))).join();
        s.runAsync(() -> s.runSync(() -> log.add("chained")));
        assertTrue(log.isEmpty());
        assertEquals(1, s.pendingSyncCount());
        assertEquals(3, s.runPending());
        assertEquals(2, log.size());
    }
}
