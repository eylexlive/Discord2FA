package io.github.eylexlive.discord2fa.storage;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/**
 * Persistent player data (spec 4, 5.10). Implemented by {@link YamlStorage} and {@link SqlStorage} (package A).
 *
 * <h2>Threading contract (spec 6)</h2>
 * <ul>
 *   <li>Every method except {@link #serverSalt()} and {@link #type()} returns immediately and does its I/O on the
 *       storage's own thread(s). Implementations must never block the caller and must never need the server
 *       thread to complete a future (the pre-login handler blocks on {@link #load} with a timeout; a future that
 *       waits for the server thread would deadlock it).</li>
 *   <li>Futures may complete on any thread, including the caller's (e.g. an in-memory YAML hit). Callers continue
 *       with {@code Scheduler.runSync} before touching Bukkit.</li>
 *   <li>Failures complete the future exceptionally (wrap I/O errors in {@link StorageException}); methods never
 *       throw synchronously except for null arguments.</li>
 *   <li><b>Ordering / read-your-writes:</b> operations are applied in call order; a {@link #load} issued after a
 *       {@link #save}/{@link #update} (from any thread, in happens-before order) observes that write.</li>
 *   <li><b>Atomicity:</b> {@link #update} is an atomic read-modify-write per UUID with respect to every other
 *       mutating call on the same storage instance (single writer or per-key lock). The default methods below
 *       rely on this.</li>
 * </ul>
 *
 * <h2>Lifecycle</h2>
 * {@link #init()} once (creates files/tables, loads or creates the server salt), then any calls, then
 * {@link #flush()} and {@link #close()} on disable. Calls after {@link #close()} complete exceptionally.
 *
 * <p><b>Calls before {@code init()} completed</b> (one rule, also stated in {@code Discord2FA},
 * {@code AuthService#setStartupBarrier} and docs/v4-notes/F.md): Integration does NOT block {@code onEnable} on
 * {@code init()}. Every future-returning call issued after {@code init()} was called but before it completed is
 * queued and runs after it (a single-thread executor gives this for free; otherwise chain on the init future);
 * if {@code init()} failed, those calls complete exceptionally with a {@link StorageException}. Only
 * {@link #serverSalt()} is synchronous and throws {@link IllegalStateException} until {@code init()} completed;
 * {@code AuthService} calls it only for connections whose pre-login passed the startup barrier. Joins are gated by
 * {@code AuthService#setStartupBarrier}, so no player data is read before init and the v3 import finished.
 *
 * <h2>Data rules</h2>
 * Keys are UUIDs. Names are display only; {@link #findByName} is case-insensitive and returns the most recently
 * saved match. The SQL implementation uses prepared statements only and the table prefix {@code d2fa_}.
 */
public interface Storage {

    /** @return short name for logs, e.g. {@code "YAML"} or {@code "MYSQL"} */
    String type();

    /**
     * Creates the file or tables and loads (or generates once and persists) the server salt used for IP hashes
     * (spec 5.2). Called once, first; calls issued before it completed are queued (see class doc).
     *
     * @return completes when ready
     */
    CompletableFuture<Void> init();

    /**
     * @return the per-server salt (hex), valid after {@link #init()} completed
     * @throws IllegalStateException before init completed
     */
    String serverSalt();

    /**
     * @param uuid player UUID
     * @return the stored record, or empty if none
     */
    CompletableFuture<Optional<PlayerRecord>> load(UUID uuid);

    /**
     * Case-insensitive lookup by stored last name (offline admin commands, spec 5.5).
     *
     * @param name player name
     * @return the matching record, or empty
     */
    CompletableFuture<Optional<PlayerRecord>> findByName(String name);

    /**
     * All records linked to a Discord id (one Discord account may protect several Minecraft accounts).
     *
     * @param discordId Discord id
     * @return matching records, possibly empty, never null
     */
    CompletableFuture<List<PlayerRecord>> findByDiscordId(String discordId);

    /**
     * Inserts or replaces the whole record. Records for which {@link PlayerRecord#hasData()} is false may be
     * deleted instead of stored.
     *
     * @param record record to store
     * @return completes when durable (YAML: after the atomic file write; SQL: after commit)
     */
    CompletableFuture<Void> save(PlayerRecord record);

    /**
     * Atomic read-modify-write. {@code mutator} receives the stored record, or
     * {@code PlayerRecord.empty(uuid, nameHint)} if none, and returns the record to store. Returning the same
     * instance means "no change" (no write). Returning {@code null} deletes the record. The mutator runs on a
     * storage thread, must be fast and pure, and must not call back into storage.
     *
     * @param uuid     player UUID
     * @param nameHint name for a newly created record (may be null)
     * @param mutator  pure function
     * @return the record now stored (empty if deleted / absent)
     */
    CompletableFuture<Optional<PlayerRecord>> update(UUID uuid, String nameHint, UnaryOperator<PlayerRecord> mutator);

    /**
     * @param uuid player UUID
     * @return true if a record existed and was deleted
     */
    CompletableFuture<Boolean> delete(UUID uuid);

    /**
     * Linked records ordered by last name (case-insensitive), for {@code /discord2fa list [page]}.
     *
     * @param offset first index, &gt;= 0
     * @param limit  maximum count, &gt;= 1
     * @return the page, possibly empty
     */
    CompletableFuture<List<PlayerRecord>> listLinked(int offset, int limit);

    /** @return number of linked records */
    CompletableFuture<Integer> countLinked();

    /** @return true if the storage holds no player record at all */
    CompletableFuture<Boolean> isEmpty();

    /** Whether the original v3 sources can be imported. Pending names are retried independently. */
    default CompletableFuture<Boolean> canImportLegacy() {
        return isEmpty();
    }

    /**
     * First import of the original v3 sources. Shared stores can claim this operation once per database
     * in the same transaction as the writes. Later pending-name retries use {@link #importLinks} directly.
     */
    default CompletableFuture<Integer> importInitialLinks(Collection<PlayerRecord> records) {
        return importLinks(records);
    }

    /**
     * Bulk import for {@link LegacyImporter} that never overwrites live data. For each record (which carries a
     * Discord id), atomically per UUID with respect to {@link #update}: if no record is stored, store it; if an
     * unlinked record is stored, store {@code stored.withDiscordId(record.discordId())} (its other data kept); if
     * a LINKED record is stored, keep it unchanged (a link made while the import ran wins). May use one
     * transaction / one file write.
     *
     * @param records records to import (linked)
     * @return number of records whose link was written; completes when durable
     */
    CompletableFuture<Integer> importLinks(Collection<PlayerRecord> records);

    /**
     * Waits for all pending writes issued before this call.
     *
     * @return completes when everything issued before is durable
     */
    CompletableFuture<Void> flush();

    /**
     * Releases resources (thread pools, Hikari pool). Call {@link #flush()} first. May block briefly
     * (bounded); safe to call on the server thread during disable. Idempotent.
     */
    void close();

    // ------------------------------------------------------------------ A7.2: administrators' link codes

    /**
     * A7.2: stores (inserts or replaces) the pending administrator's link code of {@code code.playerId()}: only its
     * hash, the target and the expiry. Does not count as player data ({@link #isEmpty()} is unaffected).
     * Implementations without support complete exceptionally (the code then lives in memory only).
     *
     * @param code the code to store
     * @return completes when durable
     */
    default CompletableFuture<Void> saveLinkCode(StoredLinkCode code) {
        CompletableFuture<Void> f = new CompletableFuture<>();
        f.completeExceptionally(new UnsupportedOperationException("link codes are not persisted by " + type()));
        return f;
    }

    /**
     * @param playerId the player whose pending administrator's link code is removed (no-op when none)
     * @return completes when durable
     */
    default CompletableFuture<Void> deleteLinkCode(UUID playerId) {
        return CompletableFuture.completedFuture(null);
    }

    /** @return every stored administrator's link code (expired ones included; the caller drops them) */
    default CompletableFuture<List<StoredLinkCode>> loadLinkCodes() {
        return CompletableFuture.completedFuture(java.util.Collections.<StoredLinkCode>emptyList());
    }

    // ------------------------------------------------------------------ convenience, built on update()

    /**
     * Atomically removes one backup hash (spec 5.6: a backup code is consumed). Two concurrent uses of the same
     * code: exactly one future yields true.
     *
     * @param uuid player UUID
     * @param hash the hash returned by {@code AuthSession.CodeResult#matchedBackupHash()}
     * @return true if the hash was present and is now removed
     */
    default CompletableFuture<Boolean> consumeBackupHash(UUID uuid, String hash) {
        AtomicBoolean removed = new AtomicBoolean(false);
        return update(uuid, null, current -> {
            if (!current.backupHashes().contains(hash)) {
                removed.set(false);
                return current;
            }
            removed.set(true);
            return current.withoutBackupHash(hash);
        }).thenApply(ignored -> removed.get());
    }

    /**
     * Drops the trusted IP (spec 5.3.5: deny invalidates it).
     *
     * @param uuid player UUID
     * @return the record now stored
     */
    default CompletableFuture<Optional<PlayerRecord>> invalidateTrustedIp(UUID uuid) {
        return update(uuid, null, current -> current.ipHash() == null ? current : current.withoutTrustedIp());
    }
}
