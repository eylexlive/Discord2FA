package io.github.eylexlive.discord2fa.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

/**
 * {@link Storage} in MySQL through HikariCP (package A owns the body).
 *
 * <p>Contract for package A, in addition to {@link Storage}:
 * <ul>
 *   <li>Tables use the fixed prefix {@code d2fa_}: {@code d2fa_players} (uuid CHAR(36) PRIMARY KEY, name, discord_id,
 *       ip_hash, ip_trusted_until BIGINT, failed_attempts INT, failed_since BIGINT), {@code d2fa_backup_codes}
 *       (uuid, code_hash) and {@code d2fa_meta} (k PRIMARY KEY, v) holding {@code salt} (spec 5.2).</li>
 *   <li>Prepared statements with bound parameters only; never concatenate values (v3 defect 9).</li>
 *   <li>All JDBC work on a dedicated executor (never the server thread). {@link #update} must be atomic per UUID
 *       (e.g. a single-thread writer executor, or {@code SELECT ... FOR UPDATE} in a transaction).</li>
 *   <li>Never log the password ({@link Settings.MySql#toString()} hides it).</li>
 *   <li>Connection (as v3's {@code MySQLProvider} did): {@code HikariConfig.setJdbcUrl("jdbc:mysql://" + host + ":" +
 *       port + "/" + database)}, {@code setUsername}, {@code setPassword}, {@code setMaximumPoolSize(poolSize)},
 *       {@code addDataSourceProperty("useSSL", String.valueOf(useSsl))} and
 *       {@code addDataSourceProperty("characterEncoding", "UTF-8")} (v3 set both). Do not hard-code a driver class by
 *       default: the driver comes from the server (JDBC 4 auto-registration through {@code DriverManager}), and
 *       which MySQL Connector/J (and so which driver class name) each server generation bundles is not in any API
 *       jar (P.md section 9: runtime question). {@code Class.forName} in plugin classes is rejected by the build
 *       outside {@code compat}; if a driver fallback turns out to be needed, use
 *       {@code HikariConfig.setDriverClassName} with a documented list of names. If no driver accepts
 *       {@code jdbc:mysql}, {@link #init()} completes exceptionally with a {@link StorageException} that says so
 *       (no URL with the password, no stack trace spam).</li>
 *   <li>The salt and the pre-init queue follow the {@link Storage} class doc.</li>
 * </ul>
 *
 * <h2>Implementation (package A)</h2>
 * <ul>
 *   <li><b>One thread.</b> Every call, including {@link #init()} (pool creation, schema, salt), runs on one daemon
 *       thread {@code Discord2FA-sql} in call order. That gives call order, read-your-writes, the pre-init queue and
 *       per-instance atomicity of {@link #update} at once. Mutations additionally run in one transaction each, and
 *       {@link #update} / {@link #importLinks} read the row with {@code SELECT ... FOR UPDATE}, intended to keep
 *       two servers sharing the database from both consuming the same backup code. {@code SqlStorageMySqlIT}
 *       checks this with two pools. Concurrent inserts of new rows may deadlock under InnoDB gap
 *       locks; the losing call then fails with a {@link StorageException} (fail closed, no retry).</li>
 *   <li><b>Bounded waits</b> (a hung call would block every later {@link #load}): Hikari {@code connectionTimeout}
 *       {@value #CONNECTION_TIMEOUT_MILLIS} ms, {@code setQueryTimeout(}{@value #QUERY_TIMEOUT_SECONDS}{@code )} on
 *       every statement, and the Connector/J properties {@code connectTimeout} / {@code socketTimeout}
 *       ({@value #CONNECT_TIMEOUT_MILLIS} / {@value #SOCKET_TIMEOUT_MILLIS} ms). {@link #close()} waits at most
 *       {@value #CLOSE_TIMEOUT_MILLIS} ms for queued work.</li>
 *   <li><b>Schema</b> (additive to the list above): {@code d2fa_players} also has {@code name_key} (the name
 *       lower-cased in Java with {@code Locale.ROOT}, indexed, used for {@link #findByName} and the order of
 *       {@link #listLinked}, so no collation decides case-insensitivity) and {@code updated} (a monotonic stamp per
 *       write, for "most recently saved" in {@link #findByName}); {@code d2fa_backup_codes} has {@code pos} (keeps
 *       the order and duplicates of the list; primary key (uuid, pos)). Tables are InnoDB, utf8mb4, binary
 *       collation. {@code d2fa_meta} holds {@code schema_version} ({@value #SCHEMA_VERSION}) and {@code salt}; both
 *       are written with {@code INSERT IGNORE} and read back, so servers sharing one database converge on one salt.
 *       A {@code schema_version} newer than this plugin's, or one that is not a number, makes {@link #init()} fail.</li>
 *   <li><b>Writes</b> replace a player's rows (delete backup codes and player row, insert again) inside the
 *       transaction; a failure rolls back and completes the future with a {@link StorageException}.</li>
 *   <li><b>Driver.</b> If {@code DriverManager} already has a driver for the URL (JDBC 4 auto-registration of the
 *       server's bundled Connector/J), no class name is set. Otherwise {@link #DRIVER_CANDIDATES} are tried with
 *       {@code HikariConfig.setDriverClassName} (Hikari loads and registers the class; for each absent name it logs
 *       one ERROR line); if none loads, {@link #init()} fails with a message naming them.</li>
 *   <li>{@link #dataSource()} is a stable view that may be taken before {@link #init()} (the importer is built
 *       during {@code onEnable}); its {@code getConnection()} throws {@link SQLException} until the pool exists and
 *       after {@link #close()}.</li>
 *   <li>Calls made before {@link #init()} was called at all, and after {@link #close()}, complete exceptionally.</li>
 * </ul>
 */
public final class SqlStorage implements Storage {

    /** Table prefix (spec 4). */
    public static final String TABLE_PREFIX = "d2fa_";

    static final String PLAYERS = TABLE_PREFIX + "players";
    static final String BACKUP = TABLE_PREFIX + "backup_codes";
    static final String META = TABLE_PREFIX + "meta";
    /** A5.1.1: the DiscordSRV link last seen per player (its own table, so existing tables keep their shape). */
    static final String DISCORDSRV = TABLE_PREFIX + "discordsrv";
    /** A7: optional per-player facts ({@code PlayerRecord.EXTRA_*}), one row per fact; own table (old tables untouched). */
    static final String EXTRA = TABLE_PREFIX + "player_extra";
    /** A7.2: administrators' pending link codes, hashes only; own table. */
    static final String LINK_CODES = TABLE_PREFIX + "link_codes";

    /** {@code schema_version} written by this implementation. */
    static final int SCHEMA_VERSION = 1;
    static final int QUERY_TIMEOUT_SECONDS = 10;
    static final long CONNECTION_TIMEOUT_MILLIS = 5000L;
    static final long VALIDATION_TIMEOUT_MILLIS = 3000L;
    static final int CONNECT_TIMEOUT_MILLIS = 5000;
    static final int SOCKET_TIMEOUT_MILLIS = 30000;
    static final long CLOSE_TIMEOUT_MILLIS = 5000L;
    static final int MAX_POOL_SIZE = 50;
    /** Longest stored name ({@code VARCHAR(64)}); longer names are cut (display only). */
    static final int NAME_MAX = 64;

    /**
     * Driver classes tried only when no registered driver accepts the URL: Connector/J 8.x and later, then 5.1.x
     * (in 8.x the old name still exists as a deprecated subclass, so it comes second).
     */
    static final List<String> DRIVER_CANDIDATES = Java8.listOf("com.mysql.cj.jdbc.Driver", "com.mysql.jdbc.Driver");

    static final String META_SCHEMA_VERSION = "schema_version";
    static final String META_SALT = "salt";
    static final String META_V3_IMPORTED = "v3_imported";

    private static final String TABLE_OPTIONS = " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin";

    static final String CREATE_PLAYERS = "CREATE TABLE IF NOT EXISTS " + PLAYERS + " ("
            + "uuid CHAR(36) NOT NULL, "
            + "name VARCHAR(64) NOT NULL, "
            + "name_key VARCHAR(64) NOT NULL, "
            + "discord_id VARCHAR(32) NULL, "
            + "ip_hash VARCHAR(128) NULL, "
            + "ip_trusted_until BIGINT NOT NULL DEFAULT 0, "
            + "failed_attempts INT NOT NULL DEFAULT 0, "
            + "failed_since BIGINT NOT NULL DEFAULT 0, "
            + "updated BIGINT NOT NULL DEFAULT 0, "
            + "PRIMARY KEY (uuid), "
            + "KEY " + PLAYERS + "_name (name_key), "
            + "KEY " + PLAYERS + "_discord (discord_id))" + TABLE_OPTIONS;
    static final String CREATE_BACKUP = "CREATE TABLE IF NOT EXISTS " + BACKUP + " ("
            + "uuid CHAR(36) NOT NULL, "
            + "pos INT NOT NULL, "
            + "code_hash VARCHAR(128) NOT NULL, "
            + "PRIMARY KEY (uuid, pos))" + TABLE_OPTIONS;
    static final String CREATE_META = "CREATE TABLE IF NOT EXISTS " + META + " ("
            + "k VARCHAR(64) NOT NULL, "
            + "v VARCHAR(255) NOT NULL, "
            + "PRIMARY KEY (k))" + TABLE_OPTIONS;

    static final String CREATE_DISCORDSRV = "CREATE TABLE IF NOT EXISTS " + DISCORDSRV + " ("
            + "uuid CHAR(36) NOT NULL, "
            + "discord_id VARCHAR(32) NOT NULL, "
            + "PRIMARY KEY (uuid))" + TABLE_OPTIONS;
    static final String SELECT_DISCORDSRV = "SELECT discord_id FROM " + DISCORDSRV + " WHERE uuid = ?";
    static final String INSERT_DISCORDSRV = "INSERT INTO " + DISCORDSRV + " (uuid, discord_id) VALUES (?, ?)";
    static final String DELETE_DISCORDSRV = "DELETE FROM " + DISCORDSRV + " WHERE uuid = ?";

    static final String CREATE_EXTRA = "CREATE TABLE IF NOT EXISTS " + EXTRA + " ("
            + "uuid CHAR(36) NOT NULL, "
            + "k VARCHAR(32) NOT NULL, "
            + "v VARCHAR(255) NOT NULL, "
            + "PRIMARY KEY (uuid, k))" + TABLE_OPTIONS;
    static final String SELECT_EXTRA = "SELECT k, v FROM " + EXTRA + " WHERE uuid = ?";
    static final String INSERT_EXTRA = "INSERT INTO " + EXTRA + " (uuid, k, v) VALUES (?, ?, ?)";
    static final String DELETE_EXTRA = "DELETE FROM " + EXTRA + " WHERE uuid = ?";

    static final String CREATE_LINK_CODES = "CREATE TABLE IF NOT EXISTS " + LINK_CODES + " ("
            + "uuid CHAR(36) NOT NULL, "
            + "name VARCHAR(64) NOT NULL, "
            + "code_hash VARCHAR(128) NOT NULL, "
            + "expires BIGINT NOT NULL, "
            + "PRIMARY KEY (uuid))" + TABLE_OPTIONS;
    static final String SELECT_LINK_CODES = "SELECT uuid, name, code_hash, expires FROM " + LINK_CODES;
    static final String INSERT_LINK_CODE = "INSERT INTO " + LINK_CODES + " (uuid, name, code_hash, expires)"
            + " VALUES (?, ?, ?, ?)";
    static final String DELETE_LINK_CODE = "DELETE FROM " + LINK_CODES + " WHERE uuid = ?";

    static final String SELECT_META = "SELECT v FROM " + META + " WHERE k = ?";
    static final String INSERT_META_IF_ABSENT = "INSERT IGNORE INTO " + META + " (k, v) VALUES (?, ?)";

    private static final String COLUMNS = "uuid, name, discord_id, ip_hash, ip_trusted_until, failed_attempts,"
            + " failed_since";
    static final String SELECT_PLAYER = "SELECT " + COLUMNS + " FROM " + PLAYERS + " WHERE uuid = ?";
    static final String SELECT_PLAYER_FOR_UPDATE = SELECT_PLAYER + " FOR UPDATE";
    static final String SELECT_BY_NAME = "SELECT " + COLUMNS + " FROM " + PLAYERS
            + " WHERE name_key = ? ORDER BY updated DESC, uuid LIMIT 1";
    static final String SELECT_BY_DISCORD = "SELECT " + COLUMNS + " FROM " + PLAYERS
            + " WHERE discord_id = ? ORDER BY name_key, uuid";
    static final String SELECT_LINKED_PAGE = "SELECT " + COLUMNS + " FROM " + PLAYERS
            + " WHERE discord_id IS NOT NULL ORDER BY name_key, uuid LIMIT ? OFFSET ?";
    static final String COUNT_LINKED = "SELECT COUNT(*) AS n FROM " + PLAYERS + " WHERE discord_id IS NOT NULL";
    static final String SELECT_ANY = "SELECT uuid FROM " + PLAYERS + " LIMIT 1";
    static final String INSERT_PLAYER = "INSERT INTO " + PLAYERS + " (uuid, name, name_key, discord_id, ip_hash,"
            + " ip_trusted_until, failed_attempts, failed_since, updated) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
    static final String DELETE_PLAYER = "DELETE FROM " + PLAYERS + " WHERE uuid = ?";
    static final String SELECT_BACKUP = "SELECT code_hash FROM " + BACKUP + " WHERE uuid = ? ORDER BY pos";
    static final String INSERT_BACKUP = "INSERT INTO " + BACKUP + " (uuid, pos, code_hash) VALUES (?, ?, ?)";
    static final String DELETE_BACKUP = "DELETE FROM " + BACKUP + " WHERE uuid = ?";

    /** Opens the pool; replaced in tests by a fake JDBC data source. */
    interface PoolFactory {
        DataSource open(HikariConfig config) throws Exception;
    }

    /** Is a driver for the URL registered with {@code DriverManager}? Replaced in tests. */
    interface DriverProbe {
        boolean registered(String jdbcUrl);
    }

    private enum State { NEW, INITIALISING, READY, FAILED, CLOSED }

    private final Settings.MySql mysql;
    private final Logger logger;
    private final PoolFactory factory;
    private final ExecutorService ops;
    private final PoolView view = new PoolView();

    private final Object lifecycle = new Object();
    private volatile State state = State.NEW;
    private volatile StorageException initFailure;
    private CompletableFuture<Void> initFuture;
    private volatile String salt;
    /** Guarded by {@link #lifecycle} for writes. */
    private volatile DataSource pool;
    /** Ops thread only. */
    private long lastStamp;

    /**
     * Does not connect; {@link #init()} creates the pool and the tables.
     *
     * @param mysql  connection settings
     * @param logger plugin logger
     */
    public SqlStorage(Settings.MySql mysql, Logger logger) {
        this(mysql, logger, null);
    }

    /** Test seam: {@code factory} replaces driver selection plus {@code new HikariDataSource(config)}. */
    SqlStorage(Settings.MySql mysql, Logger logger, PoolFactory factory) {
        this.mysql = Objects.requireNonNull(mysql, "mysql");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.factory = factory != null ? factory : this::openHikari;
        this.ops = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Discord2FA-sql");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * The pool, for {@link LegacyImporter} to read the v3 tables {@code 2fa} / {@code 2fa_backup} in the same
     * database. Valid after {@link #init()} completed.
     *
     * @return the Hikari data source
     */
    public DataSource dataSource() {
        return view;
    }

    @Override
    public String type() {
        return "MYSQL";
    }

    // ------------------------------------------------------------------ connection settings

    /** @return {@code jdbc:mysql://host:port/database} (no credentials) */
    static String jdbcUrl(Settings.MySql mysql) {
        return "jdbc:mysql://" + mysql.host() + ":" + mysql.port() + "/" + mysql.database();
    }

    /** Builds the pool configuration (no driver class; see {@link #selectDriver}). */
    static HikariConfig buildConfig(Settings.MySql mysql) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("Discord2FA-MySQL");
        config.setJdbcUrl(jdbcUrl(mysql));
        config.setUsername(mysql.username());
        config.setPassword(mysql.password());
        config.setMaximumPoolSize(Math.max(1, Math.min(MAX_POOL_SIZE, mysql.poolSize())));
        config.setConnectionTimeout(CONNECTION_TIMEOUT_MILLIS);
        config.setValidationTimeout(VALIDATION_TIMEOUT_MILLIS);
        config.setInitializationFailTimeout(1L); // try once in the constructor, fail init if that fails
        config.addDataSourceProperty("useSSL", String.valueOf(mysql.useSsl()));
        config.addDataSourceProperty("characterEncoding", "UTF-8");
        config.addDataSourceProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_MILLIS));
        config.addDataSourceProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_MILLIS));
        return config;
    }

    /**
     * Leaves the driver class unset when a registered driver accepts the URL; otherwise sets the first candidate
     * Hikari can load.
     *
     * @return the class name set, or null when the registered driver is used
     * @throws StorageException when no driver is available
     */
    static String selectDriver(HikariConfig config, DriverProbe probe, List<String> candidates, Logger logger) {
        if (probe.registered(config.getJdbcUrl())) {
            return null;
        }
        for (String name : candidates) {
            try {
                config.setDriverClassName(name);
                logger.info("MySQL: no JDBC driver was registered for jdbc:mysql; using " + name + ".");
                return name;
            } catch (RuntimeException e) {
                logger.fine("MySQL driver " + name + " is not available: " + e.getMessage());
            }
        }
        throw new StorageException("No MySQL JDBC driver is available: no registered driver accepts jdbc:mysql"
                + " and none of " + candidates + " could be loaded. The server normally provides MySQL Connector/J;"
                + " set mysql.enabled: false or a server that bundles the driver.");
    }

    private static boolean registeredWithDriverManager(String url) {
        try {
            return DriverManager.getDriver(url) != null;
        } catch (SQLException e) {
            return false;
        }
    }

    private DataSource openHikari(HikariConfig config) {
        selectDriver(config, SqlStorage::registeredWithDriverManager, DRIVER_CANDIDATES, logger);
        return new HikariDataSource(config);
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
                    StorageException failure = describeInitFailure(t);
                    initFailure = failure;
                    DataSource d;
                    synchronized (lifecycle) {
                        if (state == State.INITIALISING) {
                            state = State.FAILED;
                        }
                        d = pool;
                        pool = null;
                    }
                    closeQuietly(d);
                    logger.severe(failure.getMessage());
                    result.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(new StorageException("storage is closed", e));
        }
        return result;
    }

    private void doInit() throws Exception {
        DataSource ds = factory.open(buildConfig(mysql));
        if (ds == null) {
            throw new StorageException("the connection pool could not be created");
        }
        synchronized (lifecycle) {
            if (state == State.CLOSED) {
                closeQuietly(ds);
                throw new StorageException("storage was closed during init()");
            }
            pool = ds;
        }
        try (Connection c = ds.getConnection()) {
            execute(c, CREATE_META);
            execute(c, CREATE_PLAYERS);
            execute(c, CREATE_BACKUP);
            execute(c, CREATE_DISCORDSRV);
            execute(c, CREATE_EXTRA);
            execute(c, CREATE_LINK_CODES);

            insertMetaIfAbsent(c, META_SCHEMA_VERSION, String.valueOf(SCHEMA_VERSION));
            String version = selectMeta(c, META_SCHEMA_VERSION);
            int v;
            try {
                v = Integer.parseInt(version == null ? "" : version.trim());
            } catch (NumberFormatException e) {
                throw refuse(META + "." + META_SCHEMA_VERSION + " is '" + version + "', not a number");
            }
            if (v > SCHEMA_VERSION) {
                throw refuse(META + "." + META_SCHEMA_VERSION + " is " + v + ", newer than this plugin supports ("
                        + SCHEMA_VERSION + "); update the plugin");
            }
            // v < SCHEMA_VERSION: no older layout exists yet (version 1 is the first).

            boolean created = insertMetaIfAbsent(c, META_SALT, Hashing.newSalt(new CodeGenerator()));
            String s = selectMeta(c, META_SALT);
            if (s == null || Java8.isBlank(s)) {
                throw refuse(META + "." + META_SALT + " is empty");
            }
            salt = s.trim();
            if (created) {
                logger.info("MySQL: created the server salt in " + META + ".");
            }
        }
        logger.info("MySQL storage ready (" + io.github.eylexlive.discord2fa.core.IpAddresses.maskHost(mysql.host()) + ":"
                + mysql.port() + "/" + mysql.database() + ").");
    }

    private StorageException refuse(String why) {
        return new StorageException("Refusing to start the MySQL storage: " + why + ".");
    }

    private StorageException describeInitFailure(Throwable t) {
        if (t instanceof StorageException) {
            return new StorageException(redact(t.getMessage()));
        }
        Throwable root = t;
        SQLException sql = null;
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof SQLException && sql == null) {
                sql = (SQLException) c;
            }
            root = c;
        }
        String detail = sql != null ? sql.getMessage() : root.getMessage();
        if (detail == null) {
            detail = root.getClass().getSimpleName();
        }
        // privacy: an address literal (host or inside the driver's text) is masked
        String where = io.github.eylexlive.discord2fa.core.IpAddresses.maskHost(mysql.host()) + ":" + mysql.port() + "/"
                + mysql.database() + " as user '" + mysql.username() + "'";
        detail = io.github.eylexlive.discord2fa.core.IpAddresses.redactAddresses(detail);
        if (detail.contains("No suitable driver")) {
            return new StorageException("No MySQL JDBC driver accepted jdbc:mysql for " + where + ". The server"
                    + " normally provides MySQL Connector/J; set mysql.enabled: false or a server that bundles it.");
        }
        return new StorageException(redact("Could not start the MySQL storage (" + where + "): " + firstLine(detail)
                + ". Check mysql in config.yml and that the database server is reachable."));
    }

    /** Defensive: never let the password reach a log line. */
    private String redact(String message) {
        String m = message == null ? "" : message;
        String pw = mysql.password();
        if (pw != null && !pw.isEmpty()) {
            m = m.replace(pw, "******");
        }
        return m;
    }

    private static String firstLine(String s) {
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    @Override
    public String serverSalt() {
        String s = salt;
        if (s != null && (state == State.READY || state == State.CLOSED) && initFailure == null) {
            return s;
        }
        throw new IllegalStateException("storage init() has not completed");
    }

    @Override
    public CompletableFuture<Void> flush() {
        // every write completes its future after commit, on the one ops thread: running after them is enough
        return call("flush", () -> null);
    }

    @Override
    public void close() {
        synchronized (lifecycle) {
            if (state == State.CLOSED) {
                return;
            }
            state = State.CLOSED;
        }
        ops.shutdown(); // queued calls still run
        try {
            if (!ops.awaitTermination(CLOSE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) {
                logger.severe("MySQL storage: queued work did not finish within " + CLOSE_TIMEOUT_MILLIS
                        + " ms; closing anyway (unfinished calls fail).");
                ops.shutdownNow();
            }
        } catch (InterruptedException e) {
            ops.shutdownNow();
            Thread.currentThread().interrupt();
        }
        DataSource d;
        synchronized (lifecycle) {
            d = pool;
            pool = null;
        }
        closeQuietly(d);
    }

    private void closeQuietly(DataSource d) {
        if (d instanceof AutoCloseable) {
            try {
                ((AutoCloseable) d).close();
            } catch (Exception e) {
                logger.fine("Closing the MySQL pool failed: " + e);
            }
        }
    }

    // ------------------------------------------------------------------ call plumbing

    /** Runs {@code body} on the ops thread in call order. Never throws; failures complete the future. */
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
                } catch (StorageException | IllegalArgumentException e) {
                    f.completeExceptionally(e);
                } catch (SQLException e) {
                    f.completeExceptionally(new StorageException("MySQL " + what + " failed: "
                            + redact(firstLine(String.valueOf(e.getMessage()))), e));
                } catch (Throwable t) {
                    f.completeExceptionally(new StorageException("storage " + what + " failed: " + t, t));
                }
            });
        } catch (RejectedExecutionException e) {
            f.completeExceptionally(new StorageException("storage is closed", e));
        }
        return f;
    }

    private interface SqlWork<T> {
        T run(Connection c) throws SQLException;
    }

    private Connection connection() throws SQLException {
        DataSource d = pool;
        if (d == null) {
            throw new SQLException("the MySQL pool is closed");
        }
        return d.getConnection();
    }

    /** Ops thread: autocommit read. */
    private <T> T read(SqlWork<T> work) throws SQLException {
        try (Connection c = connection()) {
            return work.run(c);
        }
    }

    /** Ops thread: one transaction, rolled back on any failure. */
    private <T> T transaction(SqlWork<T> work) throws SQLException {
        try (Connection c = connection()) {
            boolean auto = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException | Error e) {
                try {
                    c.rollback();
                } catch (SQLException r) {
                    e.addSuppressed(r);
                }
                throw e;
            } finally {
                try {
                    c.setAutoCommit(auto);
                } catch (SQLException ignored) {
                    // the pool resets it anyway
                }
            }
        }
    }

    private static PreparedStatement prepare(Connection c, String sql) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        return ps;
    }

    private static void execute(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = prepare(c, sql)) {
            ps.executeUpdate();
        }
    }

    private static String selectMeta(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = prepare(c, SELECT_META)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString("v") : null;
            }
        }
    }

    private static boolean insertMetaIfAbsent(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = prepare(c, INSERT_META_IF_ABSENT)) {
            ps.setString(1, key);
            ps.setString(2, value);
            return ps.executeUpdate() > 0;
        }
    }

    // ------------------------------------------------------------------ row mapping

    /** A player row without backup codes (read first, codes fetched after the result set is closed). */
    private static final class Row {
        final UUID uuid;
        final String name;
        final String discordId;
        final String ipHash;
        final long ipTrustedUntil;
        final int failedAttempts;
        final long failedSince;

        Row(ResultSet rs) throws SQLException {
            String id = rs.getString("uuid");
            try {
                this.uuid = UUID.fromString(id == null ? "" : id.trim());
            } catch (IllegalArgumentException e) {
                throw new SQLException(PLAYERS + " holds a row whose uuid is not a UUID");
            }
            this.name = rs.getString("name");
            this.discordId = rs.getString("discord_id");
            this.ipHash = rs.getString("ip_hash");
            this.ipTrustedUntil = rs.getLong("ip_trusted_until");
            this.failedAttempts = rs.getInt("failed_attempts");
            this.failedSince = rs.getLong("failed_since");
        }

        PlayerRecord toRecord(List<String> backup, String discordSrv, java.util.Map<String, String> extras) {
            String discord = discordId == null ? null : discordId.trim();
            return new PlayerRecord(uuid, name, discord, ipHash, ipTrustedUntil, backup, failedAttempts, failedSince,
                    discordSrv, extras);
        }
    }

    private static List<Row> rows(PreparedStatement ps) throws SQLException {
        List<Row> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new Row(rs));
            }
        }
        return out;
    }

    private static List<String> backupCodes(Connection c, UUID uuid) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = prepare(c, SELECT_BACKUP)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String h = rs.getString("code_hash");
                    if (h != null && !Java8.isBlank(h)) {
                        out.add(h.trim());
                    }
                }
            }
        }
        return out;
    }

    /** A5.1.1: the DiscordSRV link last seen for {@code uuid}, or null (also for a value that is not an id). */
    private static String discordSrvId(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = prepare(c, SELECT_DISCORDSRV)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    String id = rs.getString("discord_id");
                    id = id == null ? null : id.trim();
                    return id != null && io.github.eylexlive.discord2fa.core.DiscordIds.isValidSnowflake(id) ? id : null;
                }
            }
        }
        return null;
    }

    /** A7: the optional facts of {@code uuid} (empty map when none). */
    private static java.util.Map<String, String> extras(Connection c, UUID uuid) throws SQLException {
        java.util.Map<String, String> out = new java.util.TreeMap<>();
        try (PreparedStatement ps = prepare(c, SELECT_EXTRA)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String k = rs.getString("k");
                    String v = rs.getString("v");
                    if (k != null && v != null) {
                        out.put(k.trim(), v);
                    }
                }
            }
        }
        return out;
    }

    private static List<PlayerRecord> complete(Connection c, List<Row> rows) throws SQLException {
        List<PlayerRecord> out = new ArrayList<>(rows.size());
        for (Row r : rows) {
            out.add(r.toRecord(backupCodes(c, r.uuid), discordSrvId(c, r.uuid), extras(c, r.uuid)));
        }
        return out;
    }

    private static PlayerRecord selectOne(Connection c, UUID uuid, boolean forUpdate) throws SQLException {
        List<Row> found;
        try (PreparedStatement ps = prepare(c, forUpdate ? SELECT_PLAYER_FOR_UPDATE : SELECT_PLAYER)) {
            ps.setString(1, uuid.toString());
            found = rows(ps);
        }
        return found.isEmpty() ? null : found.get(0).toRecord(backupCodes(c, uuid), discordSrvId(c, uuid),
                extras(c, uuid));
    }

    static String nameKey(String name) {
        return cut(name).toLowerCase(Locale.ROOT);
    }

    private static String cut(String name) {
        String n = name == null ? "" : name;
        return n.length() > NAME_MAX ? n.substring(0, NAME_MAX) : n;
    }

    private long nextStamp() {
        long now = System.currentTimeMillis();
        lastStamp = Math.max(now, lastStamp + 1);
        return lastStamp;
    }

    /** Ops thread, inside a transaction: removes every row of {@code uuid}; true if a player row existed. */
    private static boolean deleteRows(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = prepare(c, DELETE_BACKUP)) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = prepare(c, DELETE_DISCORDSRV)) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = prepare(c, DELETE_EXTRA)) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = prepare(c, DELETE_PLAYER)) {
            ps.setString(1, uuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    /** Ops thread, inside a transaction: replaces the rows of {@code r.uuid()} by {@code r}. */
    private void writeRecord(Connection c, PlayerRecord r) throws SQLException {
        deleteRows(c, r.uuid());
        try (PreparedStatement ps = prepare(c, INSERT_PLAYER)) {
            ps.setString(1, r.uuid().toString());
            ps.setString(2, cut(r.lastName()));
            ps.setString(3, nameKey(r.lastName()));
            setNullable(ps, 4, r.discordId());
            setNullable(ps, 5, r.ipHash());
            ps.setLong(6, r.ipTrustedUntil());
            ps.setInt(7, r.failedAttempts());
            ps.setLong(8, r.failedWindowStart());
            ps.setLong(9, nextStamp());
            ps.executeUpdate();
        }
        List<String> codes = r.backupHashes();
        for (int i = 0; i < codes.size(); i++) {
            try (PreparedStatement ps = prepare(c, INSERT_BACKUP)) {
                ps.setString(1, r.uuid().toString());
                ps.setInt(2, i);
                ps.setString(3, codes.get(i));
                ps.executeUpdate();
            }
        }
        if (r.discordSrvId() != null) {
            try (PreparedStatement ps = prepare(c, INSERT_DISCORDSRV)) {
                ps.setString(1, r.uuid().toString());
                ps.setString(2, r.discordSrvId());
                ps.executeUpdate();
            }
        }
        for (java.util.Map.Entry<String, String> e : r.extras().entrySet()) {
            try (PreparedStatement ps = prepare(c, INSERT_EXTRA)) {
                ps.setString(1, r.uuid().toString());
                ps.setString(2, e.getKey());
                ps.setString(3, e.getValue());
                ps.executeUpdate();
            }
        }
    }

    // ------------------------------------------------------------------ A7.2 link codes

    @Override
    public CompletableFuture<Void> saveLinkCode(StoredLinkCode code) {
        Objects.requireNonNull(code, "code");
        return call("saveLinkCode", () -> transaction(c -> {
            try (PreparedStatement ps = prepare(c, DELETE_LINK_CODE)) {
                ps.setString(1, code.playerId().toString());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = prepare(c, INSERT_LINK_CODE)) {
                ps.setString(1, code.playerId().toString());
                ps.setString(2, cut(code.playerName()));
                ps.setString(3, code.codeHash());
                ps.setLong(4, code.expiresAtMillis());
                ps.executeUpdate();
            }
            return (Void) null;
        }));
    }

    @Override
    public CompletableFuture<Void> deleteLinkCode(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return call("deleteLinkCode", () -> transaction(c -> {
            try (PreparedStatement ps = prepare(c, DELETE_LINK_CODE)) {
                ps.setString(1, playerId.toString());
                ps.executeUpdate();
            }
            return (Void) null;
        }));
    }

    @Override
    public CompletableFuture<List<StoredLinkCode>> loadLinkCodes() {
        return call("loadLinkCodes", () -> read(c -> {
            List<StoredLinkCode> out = new ArrayList<>();
            try (PreparedStatement ps = prepare(c, SELECT_LINK_CODES); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        String id = rs.getString("uuid");
                        String hash = rs.getString("code_hash");
                        if (id != null && hash != null) {
                            out.add(new StoredLinkCode(UUID.fromString(id.trim()), rs.getString("name"), hash.trim(),
                                    rs.getLong("expires")));
                        }
                    } catch (IllegalArgumentException e) {
                        // a damaged row is skipped: that code is lost, the administrator re-issues it
                    }
                }
            }
            return out;
        }));
    }

    private static void setNullable(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    // ------------------------------------------------------------------ reads

    @Override
    public CompletableFuture<Optional<PlayerRecord>> load(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        return call("load", () -> read(c -> Optional.ofNullable(selectOne(c, uuid, false))));
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> findByName(String name) {
        Objects.requireNonNull(name, "name");
        String key = nameKey(name);
        return call("findByName", () -> read(c -> {
            List<Row> found;
            try (PreparedStatement ps = prepare(c, SELECT_BY_NAME)) {
                ps.setString(1, key);
                found = rows(ps);
            }
            List<PlayerRecord> records = complete(c, found);
            return records.isEmpty() ? Optional.<PlayerRecord>empty() : Optional.of(records.get(0));
        }));
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> findByDiscordId(String discordId) {
        Objects.requireNonNull(discordId, "discordId");
        return call("findByDiscordId", () -> read(c -> {
            List<Row> found;
            try (PreparedStatement ps = prepare(c, SELECT_BY_DISCORD)) {
                ps.setString(1, discordId);
                found = rows(ps);
            }
            return Collections.unmodifiableList(complete(c, found));
        }));
    }

    @Override
    public CompletableFuture<List<PlayerRecord>> listLinked(int offset, int limit) {
        if (offset < 0 || limit < 1) {
            return Java8.failedFuture(new IllegalArgumentException("offset must be >= 0 and limit >= 1"));
        }
        return call("listLinked", () -> read(c -> {
            List<Row> found;
            try (PreparedStatement ps = prepare(c, SELECT_LINKED_PAGE)) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                found = rows(ps);
            }
            return Collections.unmodifiableList(complete(c, found));
        }));
    }

    @Override
    public CompletableFuture<Integer> countLinked() {
        return call("countLinked", () -> read(c -> {
            try (PreparedStatement ps = prepare(c, COUNT_LINKED); ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt("n") : 0;
            }
        }));
    }

    @Override
    public CompletableFuture<Boolean> isEmpty() {
        return call("isEmpty", () -> read(SqlStorage::noPlayers));
    }

    private static boolean noPlayers(Connection c) throws SQLException {
        try (PreparedStatement ps = prepare(c, SELECT_ANY); ResultSet rs = ps.executeQuery()) {
            return !rs.next();
        }
    }

    @Override
    public CompletableFuture<Boolean> canImportLegacy() {
        return call("canImportLegacy", () -> transaction(c -> {
            if (selectMeta(c, META_V3_IMPORTED) != null) {
                return false;
            }
            if (noPlayers(c)) {
                return true;
            }
            // Earlier v4 builds already populated this database, without a marker. Keep the old
            // tables for rollback, but never revive their links or used codes after a deletion.
            insertMetaIfAbsent(c, META_V3_IMPORTED, "1");
            return false;
        }));
    }

    // ------------------------------------------------------------------ writes

    @Override
    public CompletableFuture<Void> save(PlayerRecord record) {
        Objects.requireNonNull(record, "record");
        return call("save", () -> transaction(c -> {
            if (record.hasData()) {
                writeRecord(c, record);
            } else {
                deleteRows(c, record.uuid());
            }
            return (Void) null;
        }));
    }

    @Override
    public CompletableFuture<Optional<PlayerRecord>> update(UUID uuid, String nameHint,
                                                            UnaryOperator<PlayerRecord> mutator) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(mutator, "mutator");
        return call("update", () -> transaction(c -> {
            PlayerRecord current = selectOne(c, uuid, true);
            PlayerRecord base = current != null ? current : PlayerRecord.empty(uuid, nameHint);
            PlayerRecord next = mutator.apply(base);
            if (next == base) {
                return Optional.ofNullable(current);
            }
            if (next == null) {
                if (current != null) {
                    deleteRows(c, uuid);
                }
                return Optional.<PlayerRecord>empty();
            }
            if (!uuid.equals(next.uuid())) {
                throw new StorageException("update mutator returned a record for another UUID");
            }
            writeRecord(c, next);
            return Optional.of(next);
        }));
    }

    @Override
    public CompletableFuture<Boolean> delete(UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        return call("delete", () -> transaction(c -> deleteRows(c, uuid)));
    }

    @Override
    public CompletableFuture<Integer> importLinks(Collection<PlayerRecord> records) {
        return importLinks(records, false);
    }

    @Override
    public CompletableFuture<Integer> importInitialLinks(Collection<PlayerRecord> records) {
        return importLinks(records, true);
    }

    private CompletableFuture<Integer> importLinks(Collection<PlayerRecord> records, boolean initial) {
        Objects.requireNonNull(records, "records");
        List<PlayerRecord> copy = new ArrayList<>(records);
        return call("importLinks", () -> transaction(c -> {
            // Two servers can both observe an empty database before either finishes resolving names.
            // Only the transaction that claims the marker may replay the original tables.
            if (initial && (copy.isEmpty() || !insertMetaIfAbsent(c, META_V3_IMPORTED, "1"))) {
                return 0;
            }
            int written = 0;
            for (PlayerRecord r : copy) {
                if (r == null || r.discordId() == null) {
                    continue;
                }
                PlayerRecord cur = selectOne(c, r.uuid(), true);
                if (cur == null) {
                    writeRecord(c, r);
                } else if (!cur.isLinked()) {
                    writeRecord(c, cur.withDiscordId(r.discordId()));
                } else {
                    continue;
                }
                written++;
            }
            if (!initial && written > 0) {
                insertMetaIfAbsent(c, META_V3_IMPORTED, "1");
            }
            return written;
        }));
    }

    // ------------------------------------------------------------------ data source view

    /** Stable {@link DataSource} that delegates to the pool once it exists. */
    private final class PoolView implements DataSource {
        private DataSource target() throws SQLException {
            DataSource d = pool;
            if (d == null) {
                throw new SQLException("Discord2FA MySQL storage is not ready (init() not completed, failed, or"
                        + " the storage is closed)");
            }
            return d;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return target().getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return target().getConnection(username, password);
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return target().getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            target().setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            target().setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return target().getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            if (iface.isInstance(this)) {
                return iface.cast(this);
            }
            return target().unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return iface.isInstance(this) || target().isWrapperFor(iface);
        }
    }
}
