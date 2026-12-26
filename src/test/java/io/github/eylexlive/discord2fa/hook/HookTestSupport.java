package io.github.eylexlive.discord2fa.hook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Small fixtures for the hook tests (no server, no network). */
final class HookTestSupport {

    private HookTestSupport() {
    }

    /** A logger that keeps its records and prints nothing. */
    static final class CapturingLogger {
        final Logger logger;
        final List<LogRecord> records = Collections.synchronizedList(new ArrayList<LogRecord>());

        CapturingLogger() {
            logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.ALL);
            logger.addHandler(new Handler() {
                @Override
                public void publish(LogRecord record) {
                    records.add(record);
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            });
        }

        long count(Level level) {
            synchronized (records) {
                return records.stream().filter(r -> r.getLevel() == level).count();
            }
        }

        boolean anyContains(String text) {
            synchronized (records) {
                return records.stream().anyMatch(r -> r.getMessage() != null && r.getMessage().contains(text));
            }
        }

        String all() {
            StringBuilder sb = new StringBuilder();
            synchronized (records) {
                for (LogRecord r : records) {
                    sb.append(r.getLevel()).append(' ').append(r.getMessage()).append('\n');
                }
            }
            return sb.toString();
        }
    }

    /** Executor that queues tasks until {@link #runAll()}; can be told to reject. */
    static final class ManualExecutor extends AbstractExecutorService {
        final List<Runnable> queued = new ArrayList<>();
        boolean reject;
        boolean shutdown;

        @Override
        public void execute(Runnable command) {
            if (reject || shutdown) {
                throw new RejectedExecutionException("test");
            }
            queued.add(command);
        }

        int runAll() {
            List<Runnable> copy = new ArrayList<>(queued);
            queued.clear();
            for (Runnable r : copy) {
                r.run();
            }
            return copy.size();
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return new ArrayList<>(queued);
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown && queued.isEmpty();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return isTerminated();
        }
    }
}
