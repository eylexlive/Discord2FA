package io.github.eylexlive.discord2fa.testing;

import java.util.Collections;
import java.util.stream.Collectors;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.storage.Storage;
import io.github.eylexlive.discord2fa.storage.StorageException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Synchronous in-memory {@link Storage} for tests (futures are already complete). Follows the {@link Storage}
 * contract, including atomic {@link #update}. Shared fixture for all packages' tests.
 * {@link #setFailing(boolean)} makes every call complete exceptionally with a {@link StorageException}.
 * {@link #setHanging(boolean)} makes every future-returning call return a future that does not complete until
 * {@link #releaseHanging()} (simulates a slow or hung storage for the pre-login bounded wait, spec 5.3.0).
 */
public final class InMemoryStorage implements Storage {

    private final ConcurrentMap<UUID, PlayerRecord> records = new ConcurrentHashMap<>();
    private volatile boolean failing;
    private volatile boolean hanging;
    private final java.util.Queue<Runnable> hung = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile boolean initialised;
    private volatile int writes;

    /** @param failing true to fail every call from now on */
    public void setFailing(boolean failing) {
        this.failing = failing;
    }

    /**
     * @param hanging true: calls from now on return futures that stay incomplete until {@link #releaseHanging()}
     */
    public void setHanging(boolean hanging) {
        this.hanging = hanging;
    }

    /**
     * Runs every call held back by {@link #setHanging(boolean)} in call order (against the state at release time,
     * honouring {@link #setFailing(boolean)}) and completes their futures. Does not switch hanging off.
     *
     * @return number of calls completed
     */
    public int releaseHanging() {
        int n = 0;
        Runnable r;
        while ((r = hung.poll()) != null) {
            r.run();
            n++;
        }
        return n;
    }

    /** @return number of calls currently held back */
    public int hangingCount() {
        return hung.size();
    }

    /** @return number of successful writes (save/update with change/delete/importLinks) */
    public int writes() {
        return writes;
    }

    /** @return direct view for assertions */
    public Optional<PlayerRecord> peek(UUID uuid) {
        return Optional.ofNullable(records.get(uuid));
    }

    private <T> CompletableFuture<T> run(Supplier<T> body) {
        if (hanging) {
            CompletableFuture<T> pending = new CompletableFuture<>();
            hung.add(() -> runNow(body).whenComplete((v, e) -> {
                if (e != null) {
                    pending.completeExceptionally(e);
                } else {
                    pending.complete(v);
                }
            }));
            return pending;
        }
        return runNow(body);
    }

    private <T> CompletableFuture<T> runNow(Supplier<T> body) {
        if (failing) {
            return Java8.failedFuture(new StorageException("simulated failure"));
        }
        try {
            return CompletableFuture.completedFuture(body.get());
        } catch (RuntimeException e) {
            return Java8.failedFuture(e);
        }
    }

    @Override
    public String type() {
        return "MEMORY";
    }

    @Override
    public CompletableFuture<Void> init() {
        return run(() -> {
            initialised = true;
            return null;
        });
    }

    @Override
    public String serverSalt() {
        if (!initialised) {
            throw new IllegalStateException("init() not completed");
        }
        return "00112233445566778899aabbccddeeff";
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> load(UUID uuid) {
        return run(() -> Optional.ofNullable(records.get(uuid)));
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> findByName(String name) {
        return run(() -> records.values().stream()
                .filter(r -> r.lastName().toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT)))
                .findFirst());
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> findByDiscordId(String discordId) {
        return run(() -> records.values().stream().filter(r -> discordId.equals(r.discordId())).collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList)));
    }

    @Override
    public CompletableFuture<Void> save(PlayerRecord record) {
        return run(() -> {
            synchronized (this) {
                if (record.hasData()) {
                    records.put(record.uuid(), record);
                } else {
                    records.remove(record.uuid());
                }
                writes++;
            }
            return null;
        });
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> update(UUID uuid, String nameHint,
                                                            UnaryOperator<PlayerRecord> mutator) {
        return run(() -> {
            synchronized (this) {
                PlayerRecord current = records.get(uuid);
                PlayerRecord base = current != null ? current : PlayerRecord.empty(uuid, nameHint);
                PlayerRecord next = mutator.apply(base);
                if (next == base) {
                    return Optional.ofNullable(current);
                }
                writes++;
                if (next == null) {
                    records.remove(uuid);
                    return Optional.empty();
                }
                records.put(uuid, next);
                return Optional.of(next);
            }
        });
    }

    @Override
    public CompletableFuture<Boolean> delete(UUID uuid) {
        return run(() -> {
            synchronized (this) {
                boolean existed = records.remove(uuid) != null;
                if (existed) {
                    writes++;
                }
                return existed;
            }
        });
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> listLinked(int offset, int limit) {
        return run(() -> records.values().stream().filter(PlayerRecord::isLinked)
                .sorted(Comparator.comparing(r -> r.lastName().toLowerCase(Locale.ROOT)))
                .skip(offset).limit(limit).collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList)));
    }

    @Override
    public CompletableFuture<Integer> countLinked() {
        return run(() -> (int) records.values().stream().filter(PlayerRecord::isLinked).count());
    }

    @Override
    public CompletableFuture<Boolean> isEmpty() {
        return run(records::isEmpty);
    }

    @Override
    public CompletableFuture<Integer> importLinks(Collection<PlayerRecord> all) {
        return run(() -> {
            synchronized (this) {
                int written = 0;
                for (PlayerRecord r : new ArrayList<>(all)) {
                    PlayerRecord cur = records.get(r.uuid());
                    if (cur == null) {
                        records.put(r.uuid(), r);
                        written++;
                    } else if (!cur.isLinked() && r.discordId() != null) {
                        records.put(r.uuid(), cur.withDiscordId(r.discordId()));
                        written++;
                    }
                }
                writes++;
                return written;
            }
        });
    }

    /** A7.2: stored link codes by player. */
    private final ConcurrentMap<UUID, io.github.eylexlive.discord2fa.storage.StoredLinkCode> linkCodes =
            new ConcurrentHashMap<>();

    @Override
    public CompletableFuture<Void> saveLinkCode(io.github.eylexlive.discord2fa.storage.StoredLinkCode code) {
        return run(() -> {
            linkCodes.put(code.playerId(), code);
            return null;
        });
    }

    @Override
    public CompletableFuture<Void> deleteLinkCode(UUID playerId) {
        return run(() -> {
            linkCodes.remove(playerId);
            return null;
        });
    }

    @Override
    public CompletableFuture<List<io.github.eylexlive.discord2fa.storage.StoredLinkCode>> loadLinkCodes() {
        return run(() -> Collections.unmodifiableList(new ArrayList<>(linkCodes.values())));
    }

    @Override
    public CompletableFuture<Void> flush() {
        return run(() -> null);
    }

    @Override
    public void close() {
    }
}
