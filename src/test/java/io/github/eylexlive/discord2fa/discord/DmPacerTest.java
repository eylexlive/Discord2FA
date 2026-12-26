package io.github.eylexlive.discord2fa.discord;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DmPacerTest {

    private final List<DmPacer> pacers = new ArrayList<>();

    private DmPacer pacer(long interval, int inFlight) {
        DmPacer p = new DmPacer(interval, inFlight, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()),
                JdaGateway.daemonThreads("test-pacer"));
        pacers.add(p);
        return p;
    }

    @AfterEach
    void shutdown() {
        for (DmPacer p : pacers) {
            p.shutdown(1000L);
        }
    }

    /** Job that records its start time and finishes at once or when released. */
    private static final class Rec implements DmPacer.Job {
        final String name;
        final List<String> order;
        final List<Long> starts;
        final boolean autoDone;
        volatile Runnable done;
        volatile boolean dropped;
        final CountDownLatch started = new CountDownLatch(1);

        Rec(String name, List<String> order, List<Long> starts, boolean autoDone) {
            this.name = name;
            this.order = order;
            this.starts = starts;
            this.autoDone = autoDone;
        }

        @Override
        public void run(Runnable done) {
            order.add(name);
            starts.add(System.nanoTime());
            this.done = done;
            started.countDown();
            if (autoDone) {
                done.run();
            }
        }

        @Override
        public void drop() {
            dropped = true;
        }
    }

    @Test
    void prefersHighPriorityInFifoOrder() throws Exception {
        DmPacer p = pacer(0L, 1);
        List<String> order = new CopyOnWriteArrayList<>();
        List<Long> starts = new CopyOnWriteArrayList<>();
        Rec blocker = new Rec("first", order, starts, false);
        Rec low = new Rec("low", order, starts, true);
        Rec high1 = new Rec("high1", order, starts, true);
        Rec high2 = new Rec("high2", order, starts, true);
        p.submit(blocker, DmPacer.Priority.HIGH);
        assertTrue(blocker.started.await(2, TimeUnit.SECONDS));
        p.submit(low, DmPacer.Priority.LOW);
        p.submit(high1, DmPacer.Priority.HIGH);
        p.submit(high2, DmPacer.Priority.HIGH);
        assertEquals(3, p.queued());
        blocker.done.run();
        assertTrue(low.started.await(3, TimeUnit.SECONDS));
        assertEquals(java.util.Arrays.asList("first", "high1", "high2", "low"), order);
    }

    @Test
    void spacesStarts() throws Exception {
        DmPacer p = pacer(80L, 5);
        List<String> order = new CopyOnWriteArrayList<>();
        List<Long> starts = new CopyOnWriteArrayList<>();
        Rec last = null;
        for (int i = 0; i < 4; i++) {
            last = new Rec("j" + i, order, starts, true);
            p.submit(last, DmPacer.Priority.HIGH);
        }
        assertTrue(last.started.await(3, TimeUnit.SECONDS));
        for (int i = 1; i < starts.size(); i++) {
            long gapMs = TimeUnit.NANOSECONDS.toMillis(starts.get(i) - starts.get(i - 1));
            assertTrue(gapMs >= 75L, "gap " + gapMs + " ms");
        }
    }

    @Test
    void limitsSendsInFlight() throws Exception {
        DmPacer p = pacer(0L, 2);
        List<String> order = new CopyOnWriteArrayList<>();
        List<Long> starts = new CopyOnWriteArrayList<>();
        Rec a = new Rec("a", order, starts, false);
        Rec b = new Rec("b", order, starts, false);
        Rec c = new Rec("c", order, starts, false);
        p.submit(a, DmPacer.Priority.HIGH);
        p.submit(b, DmPacer.Priority.HIGH);
        p.submit(c, DmPacer.Priority.HIGH);
        assertTrue(b.started.await(2, TimeUnit.SECONDS));
        assertTrue(a.started.await(2, TimeUnit.SECONDS));
        assertTrue(!c.started.await(200, TimeUnit.MILLISECONDS), "third send must wait for a free slot");
        assertEquals(2, p.inFlight());
        a.done.run();
        a.done.run(); // second call is ignored
        assertTrue(c.started.await(2, TimeUnit.SECONDS));
        assertEquals(2, p.inFlight());
    }

    /** Regression: a delayed drain that finds the interval extended again must reschedule, not stall. */
    @Test
    void slowDownDuringDelayedDrainDoesNotStall() throws Exception {
        DmPacer p = pacer(600L, 1);
        List<String> order = new CopyOnWriteArrayList<>();
        List<Long> starts = new CopyOnWriteArrayList<>();
        Rec a = new Rec("a", order, starts, true);
        Rec b = new Rec("b", order, starts, true);
        p.submit(a, DmPacer.Priority.HIGH);
        assertTrue(a.started.await(2, TimeUnit.SECONDS));
        p.submit(b, DmPacer.Priority.HIGH); // delayed drain at about +600 ms
        Thread.sleep(100L);
        p.slowDown(); // pushes the next start to about +2 s
        assertTrue(p.currentInterval() >= DmPacer.PENALTY_MIN_INTERVAL_MILLIS);
        assertTrue(!b.started.await(1200, TimeUnit.MILLISECONDS), "penalty must delay the next start");
        assertTrue(b.started.await(3, TimeUnit.SECONDS), "queue stalled after slowDown");
    }

    @Test
    void shutdownDropsQueuedJobsAndRefusesNewOnes() throws Exception {
        DmPacer p = pacer(10_000L, 1);
        List<String> order = Collections.synchronizedList(new ArrayList<String>());
        List<Long> starts = new CopyOnWriteArrayList<>();
        Rec a = new Rec("a", order, starts, true);
        Rec b = new Rec("b", order, starts, true);
        p.submit(a, DmPacer.Priority.HIGH);
        assertTrue(a.started.await(2, TimeUnit.SECONDS));
        p.submit(b, DmPacer.Priority.LOW);
        assertEquals(1, p.queued());
        assertTrue(p.shutdown(1000L));
        assertTrue(b.dropped);
        assertEquals(0, p.queued());
        Rec c = new Rec("c", order, starts, true);
        assertTrue(!p.submit(c, DmPacer.Priority.HIGH));
        assertTrue(!p.submitFirst(c));
    }

    @Test
    void throwingJobFreesItsSlot() throws Exception {
        DmPacer p = pacer(0L, 1);
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch second = new CountDownLatch(1);
        p.submit(new DmPacer.Job() {
            @Override
            public void run(Runnable done) {
                runs.incrementAndGet();
                throw new IllegalStateException("boom");
            }

            @Override
            public void drop() {
            }
        }, DmPacer.Priority.HIGH);
        p.submit(new DmPacer.Job() {
            @Override
            public void run(Runnable done) {
                second.countDown();
                done.run();
            }

            @Override
            public void drop() {
            }
        }, DmPacer.Priority.HIGH);
        assertTrue(second.await(2, TimeUnit.SECONDS));
        assertEquals(1, runs.get());
    }
}
