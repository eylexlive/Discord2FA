package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.DiscordIds;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * {@link Storage} in {@code data.yml} (package A owns the body).
 *
 * <p>Contract for package A, in addition to {@link Storage}:
 * <ul>
 *   <li>File layout: {@code meta.salt: <hex>}, {@code meta.version: 4}, {@code players.<uuid>.name},
 *       {@code .discord}, {@code .ip-hash}, {@code .ip-trusted-until}, {@code .backup} (list of hashes),
 *       {@code .failed-attempts}, {@code .failed-since}, and since A5 the optional {@code .discordsrv} (the
 *       DiscordSRV link last seen; absent in older files, which load unchanged); since A7 the optional
 *       {@code .extra.<key>} facts ({@code PlayerRecord.EXTRA_*}) and the top-level section
 *       {@code link-codes.<uuid>.name|hash|expires} (administrators' link codes, hashes only).</li>
 *   <li>All data is held in memory (a {@code ConcurrentHashMap<UUID, PlayerRecord>}), so reads complete
 *       immediately. Every change is written asynchronously on one single-thread executor: serialise to
 *       {@code data.yml.tmp}, then {@code Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)} (v3 defect 6). Coalesce
 *       bursts if you like, but {@link #flush()} must wait for the latest state to be on disk.</li>
 *   <li>May use Bukkit's {@code YamlConfiguration} for (de)serialisation (thread-safe on a private instance), but
 *       read and write only through {@code config.YamlFiles} ({@code load(File)}; {@code saveToString} + your own
 *       atomic move, or {@code YamlFiles.writeText}): on 1.8.8 {@code load(File)}/{@code save(File)} use the
 *       platform charset (the build rejects them, {@code buildcheck/PluginClassesTest}).</li>
 *   <li>The salt is generated with {@code Hashing.newSalt(new CodeGenerator())} on first {@link #init()} and
 *       written immediately.</li>
 * </ul>
 *
 * <h2>Implementation (package A)</h2>
 * <ul>
 *   <li><b>Threads.</b> One "ops" thread applies every call in call order to the in-memory map (reads included, so
 *       a read issued after a write sees it, and calls issued before {@link #init()} completed run after it). It
 *       never touches the disk after init, so a {@link #load} is never queued behind a file write. A second
 *       "writer" thread serialises a snapshot and writes it; bursts coalesce into one write. A mutating future
 *       completes when a write that contains the change is on disk (durable), or exceptionally with a
 *       {@link StorageException} if that write failed (the in-memory state keeps the change and the next write,
 *       {@link #flush()} or {@link #close()} retries).</li>
 *   <li><b>Atomic write.</b> Text is read with {@code YamlFiles.readText} and written as UTF-8 bytes (never the
 *       platform charset) to {@code data.yml.tmp}, forced to the device ({@code FileChannel.force}), then moved over
 *       {@code data.yml} with {@code ATOMIC_MOVE} (plain replace where the file system has none). A crash at any
 *       point leaves either the old or the new complete {@code data.yml}; a stale {@code data.yml.tmp} is deleted
 *       at the next {@link #init()}.</li>
 *   <li><b>Refuse to start on damage</b> (a silently empty store would mean nobody is challenged): {@link #init()}
 *       completes exceptionally, and nothing is ever written to {@code data.yml} by this instance, when the file is
 *       empty, is not valid YAML, has no {@code meta} section, has a {@code meta.version} newer than
 *       {@value #FORMAT_VERSION}, has a {@code players} value that is not a section, has a player entry that is
 *       not a section or whose key is not a UUID, or has fewer or more player entries than {@code meta.records}
 *       (written before the players, so a truncated file that still parses is detected). The message says how to
 *       recover (restore a backup, or delete the file to start empty). A missing file means a fresh start.</li>
 *   <li>An entry whose Discord id is not a valid snowflake is kept as it is and logged (fail closed: the player
 *       stays challenged, delivery then fails visibly) rather than dropped.</li>
 *   <li>Names are compared with {@code toLowerCase(Locale.ROOT)}.</li>
 *   <li>Calls made before {@link #init()} was called at all, and after {@link #close()}, complete exceptionally.</li>
 * </ul>
 */
public final class YamlStorage implements Storage {

    /** Default file name in the plugin data folder. */
    public static final String FILE_NAME = "data.yml";

    /** {@code meta.version} written by this implementation. */
    static final int FORMAT_VERSION = 4;
    /** Bounded wait of {@link #close()} for the last write. */
    static final long CLOSE_TIMEOUT_MILLIS = 5000L;
    static final String TMP_SUFFIX = ".tmp";

    private static final String HEADER = "# Discord2FA v4 player data. Keys are player UUIDs; IPs and backup codes are"
            + " stored as SHA-256 hashes.\n# Do not edit while the server is running.\n";

    /** Writes the serialised text durably and atomically; replaced in tests to simulate a crash. */
    interface TextWriter {
        void write(File target, String text) throws IOException;
    }

    private enum State { NEW, INITIALISING, READY, FAILED, CLOSED }

    private final File file;
    private final Logger logger;
    private final TextWriter writer;

    private final ConcurrentHashMap<UUID, PlayerRecord> records = new ConcurrentHashMap<>();
    /** A7.2: administrators' pending link codes (hash, target, expiry), section {@code link-codes}. */
    private final ConcurrentHashMap<UUID, StoredLinkCode> linkCodes = new ConcurrentHashMap<>();
    /** Save sequence per UUID, for "most recently saved" in {@link #findByName}. Ops thread only. */
    private final Map<UUID, Long> savedAt = new HashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    private final ExecutorService ops;
    private final ExecutorService io;

    private final Object lifecycle = new Object();
    private volatile State state = State.NEW;
    private volatile StorageException initFailure;
    private CompletableFuture<Void> initFuture;
    private volatile String salt;

    /** Guards the generation counters, the waiters and {@code writeScheduled}. */
    private final Object writeLock = new Object();
    private long appliedGen;
    private long writtenGen;
    private boolean writeScheduled;
    private boolean lastWriteFailed;
    private final TreeMap<Long, List<CompletableFuture<Void>>> waiters = new TreeMap<>();

    /**
     * @param file   the data file ({@code new File(dataFolder, FILE_NAME)})
     * @param logger plugin logger
     */
    public YamlStorage(File file, Logger logger) {
        this(file, logger, YamlStorage::atomicWrite);
    }

    /** Test seam: {@code writer} replaces the durable atomic write. */
    YamlStorage(File file, Logger logger, TextWriter writer) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.ops = Executors.newSingleThreadExecutor(daemon("Discord2FA-storage"));
        this.io = Executors.newSingleThreadExecutor(daemon("Discord2FA-storage-writer"));
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    @Override
    public String type() {
        return "YAML";
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public CompletableFuture<Void> init() {
        synchronized (lifecycle) {
            if (initFuture != null) {
                return initFuture;
            }
            initFuture = new CompletableFuture<>();
            if (state == State.CLOSED) {
                initFuture.completeExceptionally(new StorageException("storage is closed"));
                return initFuture;
            }
            state = State.INITIALISING;
        }
        CompletableFuture<Void> result = initFuture;
        try {
            ops.execute(() -> {
                try {
                    doInit();
                    synchronized (lifecycle) {
                        if (state == State.INITIALISING) {
                            state = State.READY;
                        }
                    }
                    result.complete(null);
                } catch (Throwable t) {
                    StorageException failure = t instanceof StorageException ? (StorageException) t
                            : new StorageException("could not load " + file.getName() + ": " + t, t);
                    initFailure = failure;
                    synchronized (lifecycle) {
                        if (state == State.INITIALISING) {
                            state = State.FAILED;
                        }
                    }
                    records.clear();
                    logger.severe(failure.getMessage());
                    result.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(new StorageException("storage is closed", e));
        }
        return result;
    }

    @Override
    public String serverSalt() {
        String s = salt;
        if (state != State.READY || s == null) {
            if (state == State.CLOSED && s != null) {
                return s;
            }
            throw new IllegalStateException("storage init() has not completed");
        }
        return s;
    }

    private void doInit() throws IOException {
        deleteStaleTemp();
        if (!file.exists()) {
            String newSalt = Hashing.newSalt(new CodeGenerator());
            salt = newSalt;
            try {
                writer.write(file, serialise(Collections.<UUID, PlayerRecord>emptyMap(), newSalt));
            } catch (IOException e) {
                throw new StorageException("could not create " + file.getPath() + " (" + e + ")", e);
            }
            logger.info("Created " + file.getName() + " (no player data yet).");
            return;
        }
        if (!file.isFile()) {
            throw refuse("it is not a regular file");
        }
        String text;
        try {
            text = YamlFiles.readText(file);
        } catch (IOException e) {
            throw new StorageException("could not read " + file.getPath() + " (" + e + "); refusing to start"
                    + " without player data", e);
        }
        if (Java8.isBlank(text)) {
            throw refuse("the file is empty");
        }
        YamlConfiguration yaml;
        try {
            yaml = YamlFiles.parse(text);
        } catch (InvalidConfigurationException e) {
            throw refuse("it is not valid YAML" + YamlFiles.errorPosition(e)); // position only, never content (I)
        } catch (RuntimeException e) {
            throw refuse("it could not be parsed (" + e + ")");
        }
        ConfigurationSection meta = yaml.getConfigurationSection("meta");
        if (meta == null) {
            throw refuse("it has no 'meta' section (not a Discord2FA v4 data file, or damaged)");
        }
        int version = meta.getInt("version", 0);
        if (version > FORMAT_VERSION) {
            throw refuse("meta.version is " + version + ", newer than this plugin supports (" + FORMAT_VERSION
                    + "); update the plugin");
        }
        Map<UUID, PlayerRecord> loaded = new HashMap<>();
        int entries = 0;
        if (yaml.contains("players")) {
            ConfigurationSection players = yaml.getConfigurationSection("players");
            if (players == null) {
                throw refuse("'players' is not a section");
            }
            Set<String> keys = players.getKeys(false);
            entries = keys.size();
            for (String key : keys) {
                UUID uuid;
                try {
                    uuid = UUID.fromString(key);
                } catch (IllegalArgumentException e) {
                    throw refuse("player key '" + key + "' is not a UUID");
                }
                ConfigurationSection p = players.getConfigurationSection(key);
                if (p == null) {
                    throw refuse("player entry '" + key + "' is not a section");
                }
                PlayerRecord record = readRecord(uuid, p);
                if (record.discordId() != null && !DiscordIds.isValidSnowflake(record.discordId())) {
                    logger.warning(file.getName() + ": player " + key + " has an invalid Discord id; kept as it is"
                            + " (the player stays challenged and delivery will fail until it is fixed)");
                }
                loaded.put(uuid, record);
            }
        }
        if (meta.contains("records")) {
            int expected = meta.getInt("records", -1);
            if (expected != entries) {
                throw refuse("meta.records says " + expected + " players but the file holds " + entries
                        + " (truncated or damaged)");
            }
        }
        // A7.2: optional, absent in older files; a damaged entry is skipped (a lost code is re-issued), never fatal
        ConfigurationSection codes = yaml.getConfigurationSection("link-codes");
        if (codes != null) {
            for (String key : codes.getKeys(false)) {
                ConfigurationSection c = codes.getConfigurationSection(key);
                try {
                    UUID id = UUID.fromString(key);
                    String hash = c == null ? null : c.getString("hash");
                    if (hash != null && !Java8.isBlank(hash)) {
                        linkCodes.put(id, new StoredLinkCode(id, c.getString("name", ""), hash.trim(),
                                c.getLong("expires", 0L)));
                    }
                } catch (IllegalArgumentException e) {
                    logger.warning(file.getName() + ": link code entry '" + key + "' is not a UUID; skipped");
                }
            }
        }
        String storedSalt = meta.getString("salt");
        boolean saltCreated = false;
        if (storedSalt == null || Java8.isBlank(storedSalt)) {
            storedSalt = Hashing.newSalt(new CodeGenerator());
            saltCreated = true;
        }
        salt = storedSalt.trim();
        records.putAll(loaded);
        long seq = 0;
        for (UUID id : loaded.keySet()) {
            savedAt.put(id, seq++);
        }
        sequence.set(seq);
        if (saltCreated) {
            logger.warning(file.getName() + " had no meta.salt; a new one was generated (trusted IPs must be"
                    + " verified again).");
            try {
                writer.write(file, serialise(new HashMap<>(records), salt, new HashMap<>(linkCodes)));
            } catch (IOException e) {
                throw new StorageException("could not write " + file.getPath() + " (" + e + ")", e);
            }
        }
        logger.info("Loaded " + loaded.size() + " player record(s) from " + file.getName() + ".");
    }

    private StorageException refuse(String why) {
        return new StorageException("Refusing to start the YAML storage: " + file.getPath() + " is unusable because "
                + why + ". Starting with an empty store would let linked players in unchallenged. Restore the file"
                + " from a backup, or move it away to start with no player data.");
    }


    private void deleteStaleTemp() {
        File dir = file.getAbsoluteFile().getParentFile();
        if (dir == null || !dir.isDirectory()) {
            return;
        }
        // our own temp file, and the pattern of config.YamlFiles.writeText (name.<hex>.tmp)
        String glob = file.getName() + "{" + TMP_SUFFIX + ",.*" + TMP_SUFFIX + "}";
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir.toPath(), glob)) {
            for (Path p : stream) {
                try {
                    Files.deleteIfExists(p);
                    logger.fine("Deleted stale temporary file " + p.getFileName() + " (an earlier write was"
                            + " interrupted; " + file.getName() + " was not replaced by it).");
                } catch (IOException e) {
                    logger.warning("Could not delete stale temporary file " + p.getFileName() + ": " + e);
                }
            }
        } catch (IOException e) {
            logger.fine("Could not list " + dir + " for stale temporary files: " + e);
        }
    }

    @Override
    public CompletableFuture<Void> flush() {
        return call("flush", this::requestDurable).thenCompose(f -> f);
    }

    @Override
    public void close() {
        CompletableFuture<CompletableFuture<Void>> f = null;
        synchronized (lifecycle) {
            if (state == State.CLOSED) {
                return;
            }
            State before = state;
            state = State.CLOSED;
            if (before == State.READY || before == State.INITIALISING) {
                // ops is still accepting work: the flush runs after every call issued before close()
                CompletableFuture<CompletableFuture<Void>> pending = new CompletableFuture<>();
                try {
                    ops.execute(() -> {
                        if (initFailure != null || salt == null) {
                            pending.complete(CompletableFuture.<Void>completedFuture(null));
                        } else {
                            pending.complete(requestDurable());
                        }
                    });
                    f = pending;
                } catch (RejectedExecutionException e) {
                    logger.fine("storage executor already shut down at close()");
                }
            }
        }
        if (f != null) {
            // wait outside the lifecycle lock: a still running init() needs it to finish
            try {
                f.thenCompose(x -> x).get(CLOSE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                logger.severe("Timed out after " + CLOSE_TIMEOUT_MILLIS + " ms writing " + file.getName()
                        + "; the latest changes may be missing from it.");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                logger.severe("Could not write " + file.getName() + " on shutdown: " + rootMessage(e));
            }
        }
        ops.shutdown();
        io.shutdown();
        try {
            if (!ops.awaitTermination(1, TimeUnit.SECONDS)) {
                ops.shutdownNow();
            }
            if (!io.awaitTermination(1, TimeUnit.SECONDS)) {
                io.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        failAllWaiters(new StorageException("storage closed before the write completed"));
    }

    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) {
            c = c.getCause();
        }
        return c.toString();
    }

    // ------------------------------------------------------------------ call plumbing

    /**
     * Runs {@code body} on the ops thread in call order. Never throws; failures complete the future.
     */
    private <T> CompletableFuture<T> call(String what, Callable<T> body) {
        CompletableFuture<T> f = new CompletableFuture<>();
        State s = state;
        if (s == State.NEW) {
            f.completeExceptionally(new StorageException("storage " + what + " called before init()"));
            return f;
        }
        if (s == State.CLOSED) {
            f.completeExceptionally(new StorageException("storage is closed"));
            return f;
        }
        try {
            ops.execute(() -> {
                if (initFailure != null) {
                    f.completeExceptionally(new StorageException("storage is not available: "
                            + initFailure.getMessage(), initFailure));
                    return;
                }
                try {
                    f.complete(body.call());
                } catch (StorageException e) {
                    f.completeExceptionally(e);
                } catch (IllegalArgumentException e) {
                    f.completeExceptionally(e);
                } catch (Throwable t) {
                    f.completeExceptionally(new StorageException("storage " + what + " failed: " + t, t));
                }
            });
        } catch (RejectedExecutionException e) {
            f.completeExceptionally(new StorageException("storage is closed", e));
        }
        return f;
    }

    /** Ops thread: a change was applied to {@link #records}; returns a future completing when it is on disk. */
    private CompletableFuture<Void> markDirty() {
        CompletableFuture<Void> durable = new CompletableFuture<>();
        boolean schedule;
        synchronized (writeLock) {
            long gen = ++appliedGen;
            waiters.computeIfAbsent(gen, g -> new ArrayList<>(1)).add(durable);
            schedule = !writeScheduled;
            writeScheduled = true;
        }
        if (schedule) {
            scheduleWrite();
        }
        return durable;
    }

    /** Ops thread: future completing when everything applied so far is on disk. */
    private CompletableFuture<Void> requestDurable() {
        CompletableFuture<Void> durable = new CompletableFuture<>();
        boolean schedule;
        synchronized (writeLock) {
            if (appliedGen <= writtenGen && !lastWriteFailed) {
                return CompletableFuture.completedFuture(null);
            }
            if (appliedGen <= writtenGen) {
                appliedGen++; // force a retry of the failed write even without a new change
            }
            waiters.computeIfAbsent(appliedGen, g -> new ArrayList<>(1)).add(durable);
            schedule = !writeScheduled;
            writeScheduled = true;
        }
        if (schedule) {
            scheduleWrite();
        }
        return durable;
    }

    private void scheduleWrite() {
        try {
            io.execute(this::writeNow);
        } catch (RejectedExecutionException e) {
            synchronized (writeLock) {
                writeScheduled = false;
            }
            failAllWaiters(new StorageException("storage writer is shut down", e));
        }
    }

    /** Writer thread. */
    private void writeNow() {
        long gen;
        synchronized (writeLock) {
            writeScheduled = false;
            gen = appliedGen;
        }
        Map<UUID, PlayerRecord> snapshot = new HashMap<>(records);
        Map<UUID, StoredLinkCode> codeSnapshot = new HashMap<>(linkCodes);
        String currentSalt = salt;
        List<CompletableFuture<Void>> done = new ArrayList<>();
        try {
            writer.write(file, serialise(snapshot, currentSalt, codeSnapshot));
            boolean recovered;
            synchronized (writeLock) {
                writtenGen = Math.max(writtenGen, gen);
                recovered = lastWriteFailed;
                lastWriteFailed = false;
                drain(gen, done);
            }
            if (recovered) {
                logger.info(file.getName() + " written again after an earlier failure.");
            }
            for (CompletableFuture<Void> f : done) {
                f.complete(null);
            }
        } catch (Throwable t) {
            boolean first;
            synchronized (writeLock) {
                first = !lastWriteFailed;
                lastWriteFailed = true;
                drain(gen, done);
            }
            String msg = "could not write " + file.getName() + " (" + t + "); the change is kept in memory and"
                    + " the write is retried with the next change, flush or shutdown";
            if (first) {
                logger.log(Level.SEVERE, msg);
            }
            StorageException failure = new StorageException(msg, t);
            for (CompletableFuture<Void> f : done) {
                f.completeExceptionally(failure);
            }
        }
    }

    private void drain(long upTo, List<CompletableFuture<Void>> out) {
        Map<Long, List<CompletableFuture<Void>>> head = waiters.headMap(upTo, true);
        for (List<CompletableFuture<Void>> l : head.values()) {
            out.addAll(l);
        }
        head.clear();
    }

    private void failAllWaiters(StorageException e) {
        List<CompletableFuture<Void>> all = new ArrayList<>();
        synchronized (writeLock) {
            for (List<CompletableFuture<Void>> l : waiters.values()) {
                all.addAll(l);
            }
            waiters.clear();
        }
        for (CompletableFuture<Void> f : all) {
            f.completeExceptionally(e);
        }
    }

    private void touch(UUID uuid) {
        savedAt.put(uuid, sequence.incrementAndGet());
    }

    // ------------------------------------------------------------------ reads

    @Override
    public CompletableFuture<Optional<PlayerRecord>> load(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        return call("load", () -> Optional.ofNullable(records.get(uuid)));
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> findByName(String name) {
        Objects.requireNonNull(name, "name");
        String wanted = name.toLowerCase(Locale.ROOT);
        return call("findByName", () -> {
            PlayerRecord best = null;
            long bestSeq = Long.MIN_VALUE;
            for (PlayerRecord r : records.values()) {
                if (r.lastName().toLowerCase(Locale.ROOT).equals(wanted)) {
                    Long seq = savedAt.get(r.uuid());
                    long s = seq == null ? -1L : seq;
                    if (best == null || s > bestSeq) {
                        best = r;
                        bestSeq = s;
                    }
                }
            }
            return Optional.ofNullable(best);
        });
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> findByDiscordId(String discordId) {
        Objects.requireNonNull(discordId, "discordId");
        return call("findByDiscordId", () -> {
            List<PlayerRecord> out = new ArrayList<>();
            for (PlayerRecord r : records.values()) {
                if (discordId.equals(r.discordId())) {
                    out.add(r);
                }
            }
            out.sort(BY_NAME);
            return Collections.unmodifiableList(out);
        });
    }

    static final Comparator<PlayerRecord> BY_NAME = Comparator
            .comparing((PlayerRecord r) -> r.lastName().toLowerCase(Locale.ROOT))
            .thenComparing(r -> r.uuid().toString());

    @Override
    public CompletableFuture<List<PlayerRecord>> listLinked(int offset, int limit) {
        if (offset < 0 || limit < 1) {
            return Java8.failedFuture(new IllegalArgumentException("offset must be >= 0 and limit >= 1"));
        }
        return call("listLinked", () -> {
            List<PlayerRecord> linked = new ArrayList<>();
            for (PlayerRecord r : records.values()) {
                if (r.isLinked()) {
                    linked.add(r);
                }
            }
            linked.sort(BY_NAME);
            if (offset >= linked.size()) {
                return Collections.<PlayerRecord>emptyList();
            }
            int end = (int) Math.min((long) offset + limit, linked.size());
            return Collections.unmodifiableList(new ArrayList<>(linked.subList(offset, end)));
        });
    }

    @Override
    public CompletableFuture<Integer> countLinked() {
        return call("countLinked", () -> {
            int n = 0;
            for (PlayerRecord r : records.values()) {
                if (r.isLinked()) {
                    n++;
                }
            }
            return n;
        });
    }

    @Override
    public CompletableFuture<Boolean> isEmpty() {
        return call("isEmpty", records::isEmpty);
    }

    // ------------------------------------------------------------------ writes

    @Override
    public CompletableFuture<Void> save(PlayerRecord record) {
        Objects.requireNonNull(record, "record");
        return call("save", () -> {
            if (record.hasData()) {
                records.put(record.uuid(), record);
                touch(record.uuid());
            } else {
                if (records.remove(record.uuid()) == null) {
                    return CompletableFuture.<Void>completedFuture(null);
                }
                savedAt.remove(record.uuid());
            }
            return markDirty();
        }).thenCompose(f -> f);
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> update(UUID uuid, String nameHint,
                                                            UnaryOperator<PlayerRecord> mutator) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(mutator, "mutator");
        return call("update", () -> {
            PlayerRecord current = records.get(uuid);
            PlayerRecord base = current != null ? current : PlayerRecord.empty(uuid, nameHint);
            PlayerRecord next = mutator.apply(base);
            if (next == base) {
                return CompletableFuture.completedFuture(Optional.ofNullable(current));
            }
            if (next == null) {
                if (current == null) {
                    return CompletableFuture.completedFuture(Optional.<PlayerRecord>empty());
                }
                records.remove(uuid);
                savedAt.remove(uuid);
                return markDirty().thenApply(v -> Optional.<PlayerRecord>empty());
            }
            if (!uuid.equals(next.uuid())) {
                throw new StorageException("update mutator returned a record for another UUID");
            }
            records.put(uuid, next);
            touch(uuid);
            return markDirty().thenApply(v -> Optional.of(next));
        }).thenCompose(f -> f);
    }

    @Override
    public CompletableFuture<Boolean> delete(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        return call("delete", () -> {
            if (records.remove(uuid) == null) {
                return CompletableFuture.completedFuture(false);
            }
            savedAt.remove(uuid);
            return markDirty().thenApply(v -> true);
        }).thenCompose(f -> f);
    }

    @Override
    public CompletableFuture<Integer> importLinks(Collection<PlayerRecord> toImport) {
        Objects.requireNonNull(toImport, "records");
        List<PlayerRecord> copy = new ArrayList<>(toImport);
        return call("importLinks", () -> {
            int written = 0;
            for (PlayerRecord r : copy) {
                if (r == null || r.discordId() == null) {
                    continue;
                }
                PlayerRecord cur = records.get(r.uuid());
                if (cur == null) {
                    records.put(r.uuid(), r);
                } else if (!cur.isLinked()) {
                    records.put(r.uuid(), cur.withDiscordId(r.discordId()));
                } else {
                    continue;
                }
                touch(r.uuid());
                written++;
            }
            if (written == 0) {
                return CompletableFuture.completedFuture(0);
            }
            int count = written;
            return markDirty().thenApply(v -> count);
        }).thenCompose(f -> f);
    }

    // ------------------------------------------------------------------ A7.2 link codes

    @Override
    public CompletableFuture<Void> saveLinkCode(StoredLinkCode code) {
        Objects.requireNonNull(code, "code");
        return call("saveLinkCode", () -> {
            linkCodes.put(code.playerId(), code);
            return markDirty();
        }).thenCompose(f -> f);
    }

    @Override
    public CompletableFuture<Void> deleteLinkCode(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return call("deleteLinkCode", () -> linkCodes.remove(playerId) == null
                ? CompletableFuture.<Void>completedFuture(null) : markDirty()).thenCompose(f -> f);
    }

    @Override
    public CompletableFuture<List<StoredLinkCode>> loadLinkCodes() {
        return call("loadLinkCodes", () -> Collections.unmodifiableList(new ArrayList<>(linkCodes.values())));
    }

    // ------------------------------------------------------------------ (de)serialisation

    private static PlayerRecord readRecord(UUID uuid, ConfigurationSection p) {
        String discord = p.getString("discord");
        if (discord != null) {
            discord = discord.trim();
        }
        List<String> backup = new ArrayList<>();
        for (String h : p.getStringList("backup")) {
            if (h != null && !Java8.isBlank(h)) {
                backup.add(h.trim());
            }
        }
        // A5.1.1: optional, absent in files written before A5 (they load unchanged)
        String discordSrv = p.getString("discordsrv");
        if (discordSrv != null && !DiscordIds.isValidSnowflake(discordSrv.trim())) {
            discordSrv = null;
        }
        // A7: optional facts, absent in older files
        Map<String, String> extras = new java.util.TreeMap<>();
        ConfigurationSection extra = p.getConfigurationSection("extra");
        if (extra != null) {
            for (String k : extra.getKeys(false)) {
                Object v = extra.get(k);
                if (v != null && !(v instanceof ConfigurationSection)) {
                    extras.put(k, String.valueOf(v));
                }
            }
        }
        return new PlayerRecord(uuid, p.getString("name", ""), discord, p.getString("ip-hash"),
                p.getLong("ip-trusted-until", 0L), backup, p.getInt("failed-attempts", 0),
                p.getLong("failed-since", 0L), discordSrv, extras);
    }

    /** Builds the file text (UTF-8 safe: the bytes are written by {@link #atomicWrite}). */
    static String serialise(Map<UUID, PlayerRecord> snapshot, String salt) {
        return serialise(snapshot, salt, Collections.<UUID, StoredLinkCode>emptyMap());
    }

    /** A7.2: with the administrators' link codes (section {@code link-codes}, only when there are any). */
    static String serialise(Map<UUID, PlayerRecord> snapshot, String salt, Map<UUID, StoredLinkCode> codes) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("meta.version", FORMAT_VERSION);
        yaml.set("meta.salt", salt);
        yaml.set("meta.records", snapshot.size());
        ConfigurationSection players = yaml.createSection("players");
        List<UUID> ids = new ArrayList<>(snapshot.keySet());
        Collections.sort(ids, Comparator.comparing(UUID::toString));
        for (UUID id : ids) {
            PlayerRecord r = snapshot.get(id);
            ConfigurationSection p = players.createSection(id.toString());
            p.set("name", r.lastName());
            if (r.discordId() != null) {
                p.set("discord", r.discordId());
            }
            if (r.ipHash() != null) {
                p.set("ip-hash", r.ipHash());
                p.set("ip-trusted-until", r.ipTrustedUntil());
            }
            if (!r.backupHashes().isEmpty()) {
                p.set("backup", new ArrayList<>(r.backupHashes()));
            }
            if (r.failedAttempts() > 0) {
                p.set("failed-attempts", r.failedAttempts());
                p.set("failed-since", r.failedWindowStart());
            }
            if (r.discordSrvId() != null) {
                p.set("discordsrv", r.discordSrvId());
            }
            if (!r.extras().isEmpty()) {
                ConfigurationSection e = p.createSection("extra");
                for (Map.Entry<String, String> x : r.extras().entrySet()) {
                    e.set(x.getKey(), x.getValue());
                }
            }
        }
        if (codes != null && !codes.isEmpty()) {
            ConfigurationSection cs = yaml.createSection("link-codes");
            List<UUID> cids = new ArrayList<>(codes.keySet());
            Collections.sort(cids, Comparator.comparing(UUID::toString));
            for (UUID id : cids) {
                StoredLinkCode c = codes.get(id);
                ConfigurationSection e = cs.createSection(id.toString());
                e.set("name", c.playerName());
                e.set("hash", c.codeHash());
                e.set("expires", c.expiresAtMillis());
            }
        }
        return HEADER + yaml.saveToString();
    }

    // ------------------------------------------------------------------ atomic file write

    /**
     * Durable atomic replace: {@link #writeTemp} then {@link #moveIntoPlace}.
     *
     * @param target data file
     * @param text   content (written as UTF-8)
     * @throws IOException on failure; the target is left as it was
     */
    static void atomicWrite(File target, String text) throws IOException {
        Path tmp = writeTemp(target, text);
        try {
            moveIntoPlace(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Writes and forces {@code <target>.tmp}; returns its path. */
    static Path writeTemp(File target, String text) throws IOException {
        Path t = target.toPath().toAbsolutePath();
        Path dir = t.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Path tmp = t.resolveSibling(target.getName() + TMP_SUFFIX);
        ByteBuffer bytes = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            while (bytes.hasRemaining()) {
                ch.write(bytes);
            }
            ch.force(true);
        }
        return tmp;
    }

    /** Atomically replaces {@code target} by {@code tmp} (plain replace where no atomic move exists). */
    static void moveIntoPlace(Path tmp, File target) throws IOException {
        Path t = target.toPath().toAbsolutePath();
        try {
            Files.move(tmp, t, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, t, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
