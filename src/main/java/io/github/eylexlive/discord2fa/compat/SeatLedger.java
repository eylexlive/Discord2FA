package io.github.eylexlive.discord2fa.compat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * UUIDs of seat stands, persisted to a small file, for servers that have neither a {@code PersistentDataContainer}
 * nor scoreboard tags (1.8.8 in the matrix; spec A1.3 "metadata + UUID list fallback"). There, metadata is lost
 * on a restart while the stand itself is saved with its chunk, so after a crash only this list identifies it.
 * Writes are atomic (temp file + move) on one background thread, never on the server thread; {@link #close()}
 * flushes with a bounded wait. Bukkit-free and thread-safe.
 */
final class SeatLedger {

    private final File file;
    private final Logger logger;
    private final Set<UUID> ids = ConcurrentHashMap.newKeySet();
    private final ExecutorService writer;

    SeatLedger(File file, Logger logger) {
        this.file = file;
        this.logger = logger;
        this.writer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Discord2FA-seat-ledger");
            t.setDaemon(true);
            return t;
        });
        load();
    }

    private void load() {
        if (!file.isFile()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (!s.isEmpty()) {
                    try {
                        ids.add(UUID.fromString(s));
                    } catch (IllegalArgumentException ignored) {
                        // a damaged line only loses that entry
                    }
                }
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not read " + file.getName() + "; orphaned seat stands may stay", e);
        }
    }

    boolean contains(UUID id) {
        return ids.contains(id);
    }

    void add(UUID id) {
        if (ids.add(id)) {
            scheduleWrite();
        }
    }

    void remove(UUID id) {
        if (ids.remove(id)) {
            scheduleWrite();
        }
    }

    List<UUID> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(ids));
    }

    private void scheduleWrite() {
        try {
            writer.execute(this::write);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            write();
        }
    }

    private synchronized void write() {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create " + dir);
            }
            if (ids.isEmpty()) {
                Files.deleteIfExists(file.toPath());
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (UUID id : ids) {
                sb.append(id).append('\n');
            }
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not write " + file.getName(), e);
        }
    }

    /** Flushes pending writes (bounded) and stops the writer thread. */
    void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(2, TimeUnit.SECONDS)) {
                writer.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        write();
    }
}
