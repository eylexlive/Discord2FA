package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.core.Java8;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/**
 * A storage that never opens (package I). Used by {@code Discord2FA} when no real storage may be opened: an unknown
 * {@code mysql.enabled} ({@code Settings.StorageType.INVALID}, D.md request R1) or a {@code config.yml} that could not
 * be parsed at start-up (then the storage type is unknown, and guessing YAML would make every MySQL-linked player
 * look unlinked).
 *
 * <p>{@link #init()} and every data call complete exceptionally with a {@link StorageException} carrying the
 * reason, so the startup barrier fails and every pre-login applies {@code on-storage-failure} (fail closed under the
 * default DENY), and commands answer {@code v4-messages.general.storage-error}. {@link #serverSalt()} throws
 * {@link IllegalStateException} as the contract demands before a successful {@code init()}. {@link #isEmpty()} never
 * answers true, so the v3 importer never runs against it.
 */
public final class UnavailableStorage implements Storage {

    private final String reason;

    /** @param reason why no storage is open (shown in logs and exceptions; must not contain secrets) */
    public UnavailableStorage(String reason) {
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    /** @return the reason given at construction */
    public String reason() {
        return reason;
    }

    private <T> CompletableFuture<T> fail() {
        return Java8.failedFuture(new StorageException("No storage is open: " + reason));
    }

    @Override
    public String type() {
        return "none";
    }

    @Override
    public CompletableFuture<Void> init() {
        return fail();
    }

    @Override
    public String serverSalt() {
        throw new IllegalStateException("No storage is open: " + reason);
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> load(UUID uuid) {
        return fail();
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> findByName(String name) {
        return fail();
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> findByDiscordId(String discordId) {
        return fail();
    }

    @Override
    public CompletableFuture<Void> save(PlayerRecord record) {
        return fail();
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> update(UUID uuid, String nameHint,
                                                           UnaryOperator<PlayerRecord> mutator) {
        return fail();
    }

    @Override
    public CompletableFuture<Boolean> delete(UUID uuid) {
        return fail();
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> listLinked(int offset, int limit) {
        return fail();
    }

    @Override
    public CompletableFuture<Integer> countLinked() {
        return fail();
    }

    @Override
    public CompletableFuture<Boolean> isEmpty() {
        return fail();
    }

    @Override
    public CompletableFuture<Integer> importLinks(Collection<PlayerRecord> records) {
        return fail();
    }

    @Override
    public CompletableFuture<Void> flush() {
        return CompletableFuture.completedFuture(null); // nothing to write
    }

    @Override
    public void close() {
        // nothing open
    }
}
