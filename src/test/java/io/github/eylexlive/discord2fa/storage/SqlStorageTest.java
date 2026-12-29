package io.github.eylexlive.discord2fa.storage;

import com.zaxxer.hikari.HikariConfig;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.Hashing;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SqlStorage} against {@link FakeMySql} (no MySQL, no H2 on the classpath: the SQL text itself is never run
 * by a real database engine here; the fake checks which statements are used, with which bound values, in which
 * transaction, and models their effect).
 */
class SqlStorageTest {

    private static final String D1 = "123456789012345678";
    private static final String D2 = "1234567890123456789";
    private static final String PASSWORD = "s3cr3t-Pw!";
    private static final long WINDOW = 30 * 60_000L;

    private final List<SqlStorage> open = new ArrayList<>();
    private final List<LogRecord> logs = Collections.synchronizedList(new ArrayList<LogRecord>());
    private final FakeMySql db = new FakeMySql();

    private static Settings.MySql settings() {
        return new Settings.MySql("db.example", 3307, "mc", "d2fa", PASSWORD, false, 4);
    }

    private Logger logger() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        l.setLevel(Level.ALL);
        l.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return l;
    }

    private SqlStorage storage(DataSource ds) {
        SqlStorage s = new SqlStorage(settings(), logger(), config -> ds);
        open.add(s);
        return s;
    }

    private SqlStorage ready() throws Exception {
        SqlStorage s = storage(db);
        s.init().get(5, TimeUnit.SECONDS);
        return s;
    }

    @AfterEach
    void closeAll() {
        for (SqlStorage s : open) {
            s.close();
        }
    }

    private static <T> T get(CompletableFuture<T> f) throws Exception {
        return f.get(5, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletableFuture<?> f) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        return e.getCause();
    }

    private static PlayerRecord full(UUID id, String name) {
        return new PlayerRecord(id, name, D1, Hashing.sha256Hex("ip"), 123_456L,
                Arrays.asList("h1", "h2", "h1"), 2, 99L);
    }

    private String allLogText() {
        StringBuilder sb = new StringBuilder();
        synchronized (logs) {
            for (LogRecord r : logs) {
                sb.append(r.getMessage()).append('\n');
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ connection settings and driver

    @Test
    void hikariConfigFollowsTheConnectionRule() {
        HikariConfig c = SqlStorage.buildConfig(settings());
        assertEquals("jdbc:mysql://db.example:3307/mc", c.getJdbcUrl());
        assertEquals("d2fa", c.getUsername());
        assertEquals(PASSWORD, c.getPassword());
        assertEquals(4, c.getMaximumPoolSize());
        assertNull(c.getDriverClassName(), "no hard-coded driver class by default");
        assertEquals("false", c.getDataSourceProperties().getProperty("useSSL"));
        assertEquals("UTF-8", c.getDataSourceProperties().getProperty("characterEncoding"));
        assertEquals(String.valueOf(SqlStorage.CONNECT_TIMEOUT_MILLIS),
                c.getDataSourceProperties().getProperty("connectTimeout"));
        assertEquals(String.valueOf(SqlStorage.SOCKET_TIMEOUT_MILLIS),
                c.getDataSourceProperties().getProperty("socketTimeout"));
        assertTrue(c.getConnectionTimeout() <= 10_000L, "bounded connection wait");
        assertFalse(c.getJdbcUrl().contains(PASSWORD));

        HikariConfig ssl = SqlStorage.buildConfig(new Settings.MySql("h", 3306, "d", "u", "p", true, 0));
        assertEquals("true", ssl.getDataSourceProperties().getProperty("useSSL"));
        assertEquals(1, ssl.getMaximumPoolSize(), "pool size clamped to at least 1");
    }

    @Test
    void registeredDriverMeansNoDriverClass() {
        HikariConfig c = SqlStorage.buildConfig(settings());
        assertNull(SqlStorage.selectDriver(c, url -> true, SqlStorage.DRIVER_CANDIDATES, logger()));
        assertNull(c.getDriverClassName());
    }

    @Test
    void fallbackPicksTheFirstLoadableCandidate() {
        HikariConfig c = SqlStorage.buildConfig(settings());
        String chosen = SqlStorage.selectDriver(c, url -> false,
                Arrays.asList("com.example.absent.Driver", AcceptingDriver.class.getName()), logger());
        assertEquals(AcceptingDriver.class.getName(), chosen);
        assertEquals(AcceptingDriver.class.getName(), c.getDriverClassName());
    }

    @Test
    void noDriverAtAllFailsWithAClearMessage() {
        HikariConfig c = SqlStorage.buildConfig(settings());
        StorageException e = assertThrows(StorageException.class, () -> SqlStorage.selectDriver(c, url -> false,
                SqlStorage.DRIVER_CANDIDATES, logger()));
        assertTrue(e.getMessage().contains("com.mysql.cj.jdbc.Driver"), e.getMessage());
        assertTrue(e.getMessage().contains("com.mysql.jdbc.Driver"), e.getMessage());
        assertFalse(e.getMessage().contains(PASSWORD));
    }

    @Test
    void initFailureNamesTheServerButNeverThePassword() throws Exception {
        SqlStorage s = new SqlStorage(settings(), logger(), config -> {
            throw new RuntimeException("pool init", new SQLException("Access denied for user 'd2fa'@'x' (using"
                    + " password: YES) " + PASSWORD));
        });
        open.add(s);
        Throwable t = failure(s.init());
        assertTrue(t instanceof StorageException);
        assertTrue(t.getMessage().contains("db.example:3307/mc"), t.getMessage());
        assertTrue(t.getMessage().contains("Access denied"), t.getMessage());
        assertFalse(t.getMessage().contains(PASSWORD));
        assertFalse(allLogText().contains(PASSWORD));

        // a failed init never answers "empty" (the importer would run, nobody would be challenged)
        assertTrue(failure(s.isEmpty()) instanceof StorageException);
        assertTrue(failure(s.load(UUID.randomUUID())) instanceof StorageException);
        assertThrows(IllegalStateException.class, s::serverSalt);
    }

    /** Privacy pass: an IP literal as host, or in the driver's message, is masked in the failure text. */
    @Test
    void initFailureMasksAddressLiterals() throws Exception {
        SqlStorage s = new SqlStorage(new Settings.MySql("198.51.100.4", 3306, "mc", "d2fa", PASSWORD, false, 4),
                logger(), config -> {
                    throw new RuntimeException("pool init", new SQLException("Access denied for user"
                            + " 'd2fa'@'203.0.113.7' (using password: YES)"));
                });
        open.add(s);
        Throwable t = failure(s.init());
        assertTrue(t.getMessage().contains("198.51.x.x:3306/mc"), t.getMessage());
        assertFalse(t.getMessage().contains("198.51.100.4") || t.getMessage().contains("203.0.113.7"), t.getMessage());
        assertFalse(allLogText().contains("198.51.100.4") || allLogText().contains("203.0.113.7"), allLogText());
    }

    @Test
    void publicConstructorWithoutAnyMySqlDriverFailsBeforeConnecting() throws Exception {
        // the production path: DriverManager probe, then the Hikari fallback; no MySQL driver is on the test
        // classpath, so it fails at driver selection, before any connection (no network involved)
        SqlStorage s = new SqlStorage(settings(), logger());
        open.add(s);
        Throwable t = failure(s.init());
        assertTrue(t instanceof StorageException);
        assertTrue(t.getMessage().contains("com.mysql.cj.jdbc.Driver"), t.getMessage());
        assertFalse(t.getMessage().contains(PASSWORD));
        assertFalse(allLogText().contains(PASSWORD));
        assertTrue(failure(s.isEmpty()) instanceof StorageException);
        assertThrows(SQLException.class, () -> s.dataSource().getConnection());
    }

    @Test
    void noSuitableDriverIsReportedAsAMissingDriver() throws Exception {
        SqlStorage s = new SqlStorage(settings(), logger(), config -> {
            throw new RuntimeException(new SQLException("No suitable driver", "08001"));
        });
        open.add(s);
        Throwable t = failure(s.init());
        assertTrue(t.getMessage().contains("No MySQL JDBC driver"), t.getMessage());
    }

    @Test
    void unreachableDatabaseFailsInit() throws Exception {
        db.failConnections(true);
        SqlStorage s = storage(db);
        Throwable t = failure(s.init());
        assertTrue(t instanceof StorageException);
        assertTrue(t.getMessage().contains("Communications link failure"), t.getMessage());
        assertTrue(db.closed.get(), "the pool of a failed init is closed");
    }

    // ------------------------------------------------------------------ init, schema, salt

    @Test
    void initCreatesSchemaVersionAndSalt() throws Exception {
        SqlStorage s = ready();
        // A5.1.1 adds d2fa_discordsrv, A7 d2fa_player_extra and d2fa_link_codes (new tables, the existing ones keep
        // their shape)
        assertEquals(new java.util.LinkedHashSet<>(Arrays.asList(SqlStorage.META, SqlStorage.PLAYERS,
                SqlStorage.BACKUP, SqlStorage.DISCORDSRV, SqlStorage.EXTRA, SqlStorage.LINK_CODES)), db.tables);
        assertEquals("1", db.meta.get(SqlStorage.META_SCHEMA_VERSION));
        String salt = s.serverSalt();
        assertNotNull(salt);
        assertEquals(salt, db.meta.get(SqlStorage.META_SALT));
        assertTrue(get(s.isEmpty()));

        // a second server on the same database uses the same salt
        SqlStorage other = ready();
        assertEquals(salt, other.serverSalt());
        for (String sql : db.executedSql()) {
            assertTrue(sql.startsWith("CREATE TABLE IF NOT EXISTS") || !sql.startsWith("CREATE"), sql);
        }
    }

    @Test
    void tableNamesUseThePrefix() {
        for (String sql : Arrays.asList(SqlStorage.CREATE_PLAYERS, SqlStorage.CREATE_BACKUP, SqlStorage.CREATE_META,
                SqlStorage.CREATE_DISCORDSRV)) {
            assertTrue(sql.contains(" " + SqlStorage.TABLE_PREFIX), sql);
            assertTrue(sql.contains("ENGINE=InnoDB"), sql);
        }
        assertEquals("d2fa_players", SqlStorage.PLAYERS);
        assertEquals("d2fa_backup_codes", SqlStorage.BACKUP);
        assertEquals("d2fa_meta", SqlStorage.META);
    }

    @Test
    void refusesANewerSchema() throws Exception {
        db.meta.put(SqlStorage.META_SCHEMA_VERSION, "2");
        SqlStorage s = storage(db);
        Throwable t = failure(s.init());
        assertTrue(t.getMessage().contains("newer"), t.getMessage());
        assertTrue(failure(s.isEmpty()) instanceof StorageException);
    }

    @Test
    void refusesAGarbledSchemaVersion() throws Exception {
        db.meta.put(SqlStorage.META_SCHEMA_VERSION, "one");
        Throwable t = failure(storage(db).init());
        assertTrue(t.getMessage().contains("not a number"), t.getMessage());
    }

    @Test
    void serverSaltBeforeInitThrows() {
        SqlStorage s = storage(db);
        assertThrows(IllegalStateException.class, s::serverSalt);
        assertTrue(failure(s.load(UUID.randomUUID())) instanceof StorageException, "call before init() fails fast");
    }

    // ------------------------------------------------------------------ data

    @Test
    void roundTripKeepsEveryFieldAndBackupOrder() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        PlayerRecord r = full(id, "Steve");
        get(s.save(r));
        assertEquals(Optional.of(r), get(s.load(id)));
        assertFalse(get(s.isEmpty()));

        // a second instance reads the same rows (nothing lives only in memory)
        SqlStorage other = ready();
        assertEquals(Optional.of(r), get(other.load(id)));

        PlayerRecord changed = r.withTrustedIp(Hashing.sha256Hex("other"), 5L).withBackupHashes(Arrays.asList("x"));
        get(s.save(changed));
        assertEquals(Optional.of(changed), get(s.load(id)));
        assertEquals(1, db.backup.get(id.toString()).size());
    }

    @Test
    void saveOfANoDataRecordDeletesAndDeleteReports() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(full(id, "A")));
        get(s.save(PlayerRecord.empty(id, "A")));
        assertEquals(Optional.empty(), get(s.load(id)));
        assertFalse(db.backup.containsKey(id.toString()));

        get(s.save(full(id, "A")));
        assertTrue(get(s.delete(id)));
        assertFalse(get(s.delete(id)));
        assertTrue(get(s.isEmpty()));
    }

    @Test
    void updateFollowsTheContract() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();

        Optional<PlayerRecord> created = get(s.update(id, "Alex", cur -> {
            assertEquals("Alex", cur.lastName());
            return cur.withDiscordId(D1);
        }));
        assertEquals(D1, created.get().discordId());
        assertEquals(created, get(s.load(id)));

        int before = db.executedSql().size();
        Optional<PlayerRecord> same = get(s.update(id, null, cur -> cur));
        assertEquals(created, same);
        for (String sql : db.executedSql().subList(before, db.executedSql().size())) {
            assertFalse(sql.startsWith("INSERT") || sql.startsWith("DELETE"), "same instance must not write: " + sql);
        }

        assertEquals(Optional.empty(), get(s.update(id, null, cur -> null)));
        assertEquals(Optional.empty(), get(s.load(id)));
        assertEquals(Optional.empty(), get(s.update(id, null, cur -> null)), "deleting an absent record");

        // update stores a no-data result too (as YamlStorage and InMemoryStorage)
        Optional<PlayerRecord> empty = get(s.update(id, "Bob", cur -> cur.withLastName("Bob2")));
        assertEquals("Bob2", empty.get().lastName());
        assertEquals(empty, get(s.load(id)));

        Throwable t = failure(s.update(id, null, cur -> PlayerRecord.linked(UUID.randomUUID(), "x", D1)));
        assertTrue(t instanceof StorageException);
        assertEquals(empty, get(s.load(id)), "rolled back");

        Throwable thrown = failure(s.update(id, null, cur -> {
            throw new IllegalArgumentException("mutator says no");
        }));
        assertTrue(thrown instanceof IllegalArgumentException);
        assertTrue(db.rollbacks.get() >= 2);
    }

    @Test
    void updateReadsTheRowForUpdate() throws Exception {
        SqlStorage s = ready();
        get(s.update(UUID.randomUUID(), "x", cur -> cur.withDiscordId(D1)));
        assertTrue(db.executedSql().contains(SqlStorage.SELECT_PLAYER_FOR_UPDATE));
    }

    @Test
    void defaultConvenienceMethodsWork() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(full(id, "A")));
        assertTrue(get(s.consumeBackupHash(id, "h1")));
        assertEquals(Arrays.asList("h2", "h1"), get(s.load(id)).get().backupHashes());
        assertFalse(get(s.consumeBackupHash(id, "nope")));
        assertNull(get(s.invalidateTrustedIp(id)).get().ipHash());
    }

    /** A5.1.1: the DiscordSRV fact lives in d2fa_discordsrv and is replaced / removed with the record. */
    @Test
    void discordSrvFactIsStoredInItsOwnTable() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(PlayerRecord.empty(id, "Carol").withDiscordSrvId(D2)));
        assertEquals(D2, db.discordSrv.get(id.toString()));
        assertEquals(D2, get(s.load(id)).get().discordSrvId());
        get(s.update(id, null, cur -> cur.withDiscordSrvId(D1)));
        assertEquals(D1, db.discordSrv.get(id.toString()));
        get(s.update(id, null, cur -> cur.withDiscordSrvId(null)));
        assertFalse(db.discordSrv.containsKey(id.toString()));
        // a player row written before A5 (no row in the new table) loads with no fact
        UUID old = UUID.randomUUID();
        get(s.save(PlayerRecord.linked(old, "Old", D1)));
        assertEquals(null, get(s.load(old)).get().discordSrvId());
    }

    @Test
    void concurrentBackupConsumeYieldsExactlyOneTrue() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(PlayerRecord.linked(id, "A", D1).withBackupHashes(Arrays.asList("only"))));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<CompletableFuture<CompletableFuture<Boolean>>> fs = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                fs.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return s.consumeBackupHash(id, "only");
                }, pool));
            }
            start.countDown();
            int trues = 0;
            for (CompletableFuture<CompletableFuture<Boolean>> f : fs) {
                if (get(get(f))) {
                    trues++;
                }
            }
            assertEquals(1, trues);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentWritersLoseNoUpdate() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(PlayerRecord.linked(id, "A", D1)));
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<CompletableFuture<?>> fs = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                fs.add(CompletableFuture.supplyAsync(() -> s.update(id, null,
                        cur -> cur.withFailedAttempt(1_000L, WINDOW)), pool).thenCompose(f -> f));
            }
            for (CompletableFuture<?> f : fs) {
                get(f);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(30, get(s.load(id)).get().failedAttempts());
    }

    @Test
    void findByNameIsCaseInsensitiveUnderTurkishLocaleAndPrefersLatestSave() throws Exception {
        Locale before = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            SqlStorage s = ready();
            UUID a = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            get(s.save(PlayerRecord.linked(a, "TITAN", D1)));
            get(s.save(PlayerRecord.linked(b, "titan", D2)));
            assertEquals(b, get(s.findByName("Titan")).get().uuid());
            get(s.save(PlayerRecord.linked(a, "Titan", D1)));
            assertEquals(a, get(s.findByName("tItAn")).get().uuid());
            assertEquals(Optional.empty(), get(s.findByName("nobody")));
            assertEquals("titan", SqlStorage.nameKey("TITAN"), "Locale.ROOT, not the Turkish dotless i");
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void listingAndCounting() throws Exception {
        SqlStorage s = ready();
        List<String> names = Arrays.asList("delta", "Alpha", "charlie", "Bravo", "echo");
        for (String n : names) {
            get(s.save(PlayerRecord.linked(UUID.randomUUID(), n, n.equals("echo") ? D2 : D1)));
        }
        get(s.save(PlayerRecord.empty(UUID.randomUUID(), "unlinked").withFailedAttempt(1L, WINDOW)));
        assertEquals(5, (int) get(s.countLinked()));

        List<String> page1 = new ArrayList<>();
        for (PlayerRecord r : get(s.listLinked(0, 3))) {
            page1.add(r.lastName());
        }
        assertEquals(Arrays.asList("Alpha", "Bravo", "charlie"), page1);
        assertEquals(2, get(s.listLinked(3, 3)).size());
        assertEquals(0, get(s.listLinked(10, 3)).size());
        assertEquals(4, get(s.findByDiscordId(D1)).size());
        assertEquals("echo", get(s.findByDiscordId(D2)).get(0).lastName());
        assertTrue(get(s.findByDiscordId("99999999999999999")).isEmpty());

        assertTrue(failure(s.listLinked(-1, 3)) instanceof IllegalArgumentException);
        assertTrue(failure(s.listLinked(0, 0)) instanceof IllegalArgumentException);
    }

    @Test
    void importLinksNeverOverwritesALink() throws Exception {
        SqlStorage s = ready();
        UUID fresh = UUID.randomUUID();
        UUID unlinked = UUID.randomUUID();
        UUID linked = UUID.randomUUID();
        get(s.save(PlayerRecord.empty(unlinked, "U").withBackupHashes(Arrays.asList("keep"))));
        get(s.save(PlayerRecord.linked(linked, "L", D2)));

        int written = get(s.importLinks(Arrays.asList(
                PlayerRecord.linked(fresh, "F", D1),
                PlayerRecord.linked(unlinked, "U", D1),
                PlayerRecord.linked(linked, "L", D1),
                PlayerRecord.linked(fresh, "F", D2),
                null,
                PlayerRecord.empty(UUID.randomUUID(), "nolink"))));
        assertEquals(2, written);
        assertEquals(D1, get(s.load(fresh)).get().discordId());
        PlayerRecord u = get(s.load(unlinked)).get();
        assertEquals(D1, u.discordId());
        assertEquals(Arrays.asList("keep"), u.backupHashes());
        assertEquals(D2, get(s.load(linked)).get().discordId());
        assertEquals(3, (int) get(s.countLinked()));
    }

    @Test
    void sharedStoreDoesNotRepeatTheFullImportAfterDeletionButStillRetriesPending(@TempDir Path folder)
            throws Exception {
        SqlStorage first = ready();
        UUID steve = UUID.randomUUID();
        UUID alex = UUID.randomUUID();
        Path source = folder.resolve(LegacyImporter.V3_FILE);
        String yaml = "verify:\n  Steve:\n    discord: '" + D1 + "'\n  Alex:\n    discord: '" + D2 + "'\n";
        Files.write(source, yaml.getBytes(StandardCharsets.UTF_8));
        LegacyImporter importer = new LegacyImporter(first, folder.toFile(), null,
                name -> "Steve".equals(name) ? steve : null, logger());
        assertEquals(1, get(importer.runIfNeeded()).imported());
        assertTrue(get(first.delete(steve)));
        assertTrue(get(first.isEmpty()), "deletion must keep isEmpty truthful");
        Files.write(source, yaml.getBytes(StandardCharsets.UTF_8));
        SqlStorage second = ready();
        LegacyImporter retry = new LegacyImporter(second, folder.toFile(), null,
                name -> "Steve".equals(name) ? steve : alex, logger());
        assertEquals(new LegacyImporter.Result(true, "pending", 1, 0), get(retry.runIfNeeded()));
        assertFalse(get(second.load(steve)).isPresent(), "the deleted link must stay gone");
        assertEquals(D2, get(second.load(alex)).get().discordId());
        assertTrue(Files.exists(source));
        assertFalse(Files.exists(folder.resolve(LegacyImporter.V3_FILE_PENDING)));
    }

    @Test
    void legacyCheckOnExistingV4DataPreventsFutureReimport(@TempDir Path folder) throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(PlayerRecord.linked(id, "Steve", D2)));
        assertFalse(get(new LegacyImporter(s, folder.toFile(), null, name -> id, logger()).runIfNeeded()).ran());
        assertTrue(get(s.delete(id)));
        Files.write(folder.resolve(LegacyImporter.V3_FILE),
                ("verify:\n  Steve:\n    discord: '" + D1 + "'\n").getBytes(StandardCharsets.UTF_8));
        assertFalse(get(new LegacyImporter(ready(), folder.toFile(), null, name -> id, logger()).runIfNeeded()).ran());
        assertTrue(get(s.isEmpty()));
    }

    @Test
    void twoServersThatBothSawAnEmptyDatabaseCannotReplayTheSameImport() throws Exception {
        SqlStorage first = ready();
        SqlStorage second = ready();
        assertTrue(get(first.canImportLegacy()));
        assertTrue(get(second.canImportLegacy()));
        UUID id = UUID.randomUUID();
        PlayerRecord link = PlayerRecord.linked(id, "Alex", D1);
        assertEquals(1, (int) get(first.importInitialLinks(Collections.singletonList(link))));
        assertTrue(get(first.delete(id)));
        assertEquals(0, (int) get(second.importInitialLinks(Collections.singletonList(link))));
        assertFalse(get(second.load(id)).isPresent());
    }

    @Test
    void pendingOnlyImportAlsoRetiresTheOldTables() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        assertEquals(1, (int) get(s.importLinks(Collections.singletonList(PlayerRecord.linked(id, "Alex", D1)))));
        assertTrue(get(s.delete(id)));
        assertFalse(get(ready().canImportLegacy()));
    }

    @Test
    void importLinksIsOneTransactionRolledBackOnFailure() throws Exception {
        SqlStorage s = ready();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        db.failOn(SqlStorage.INSERT_PLAYER, 1); // the second insert fails
        Throwable t = failure(s.importInitialLinks(Arrays.asList(PlayerRecord.linked(a, "A", D1),
                PlayerRecord.linked(b, "B", D1))));
        assertTrue(t instanceof StorageException);
        assertTrue(get(s.isEmpty()), "the first insert was rolled back too");
        assertTrue(get(ready().canImportLegacy()), "the marker must roll back with the player rows");
    }

    // ------------------------------------------------------------------ SQL hygiene

    @Test
    void onlyPreparedStatementsWithTimeoutsAndNoValuesInSql() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        String hostile = "Rob'); DROP TABLE d2fa_players;--";
        String hash = Hashing.sha256Hex("1.2.3.4");
        get(s.save(new PlayerRecord(id, hostile, D1, hash, 10L, Arrays.asList("code-hash-x"), 1, 2L)));
        get(s.load(id));
        get(s.findByName(hostile));
        get(s.findByDiscordId(D1));
        get(s.listLinked(0, 10));
        get(s.countLinked());
        get(s.update(id, null, cur -> cur.withoutTrustedIp()));
        get(s.importLinks(Arrays.asList(PlayerRecord.linked(UUID.randomUUID(), "x'y", D2))));
        get(s.delete(id));

        assertEquals(Optional.empty(), get(s.load(id)));
        assertTrue(db.tables.contains(SqlStorage.PLAYERS));
        for (String sql : db.executedSql()) {
            for (String value : Arrays.asList(id.toString(), hostile, "Rob'", hash, "code-hash-x", D1, D2, "x'y",
                    s.serverSalt())) {
                assertFalse(sql.contains(value), "value concatenated into SQL: " + sql);
            }
        }
        assertEquals(Collections.emptyList(), db.withoutTimeout, "every statement has a query timeout");
        assertEquals(0, db.openConnections.get(), "no leaked connection");
    }

    @Test
    void theFakeRejectsPlainStatements() throws Exception {
        try (Connection c = db.getConnection()) {
            assertThrows(SQLException.class, c::createStatement);
            assertThrows(SQLException.class, () -> c.prepareStatement("SELECT * FROM d2fa_players WHERE uuid = 'x'")
                    .executeQuery());
        }
    }

    @Test
    void allJdbcRunsOnTheStorageThread() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        get(s.save(full(id, "A")));
        get(s.load(id));
        get(s.update(id, null, cur -> cur.withAttemptsReset()));
        get(s.flush());
        assertEquals(Collections.singleton("Discord2FA-sql"), new java.util.HashSet<>(db.connectionThreads));
    }

    // ------------------------------------------------------------------ failures and lifecycle

    @Test
    void failedWriteRollsBackAndFailsTheFuture() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        PlayerRecord original = full(id, "A");
        get(s.save(original));
        db.failOn(SqlStorage.INSERT_BACKUP, 0);
        Throwable t = failure(s.save(original.withDiscordId(D2).withBackupHashes(Arrays.asList("n1", "n2"))));
        assertTrue(t instanceof StorageException);
        assertFalse(t.getMessage().contains(PASSWORD));
        assertEquals(Optional.of(original), get(s.load(id)), "the transaction was rolled back");
        assertEquals(0, db.openConnections.get());
    }

    @Test
    void failedReadFailsTheFutureNeverAnswersEmpty() throws Exception {
        SqlStorage s = ready();
        db.failOn(SqlStorage.SELECT_ANY, 0);
        assertTrue(failure(s.isEmpty()) instanceof StorageException);
        db.failConnections(true);
        assertTrue(failure(s.load(UUID.randomUUID())) instanceof StorageException);
        assertTrue(failure(s.countLinked()) instanceof StorageException);
        db.failConnections(false);
        assertTrue(get(s.isEmpty()), "recovers once the database is back");
    }

    @Test
    void callsIssuedBeforeInitCompletedAreQueued() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        db.gateConnections(gate);
        SqlStorage s = storage(db);
        CompletableFuture<Void> init = s.init();
        UUID id = UUID.randomUUID();
        CompletableFuture<Void> save = s.save(PlayerRecord.linked(id, "Q", D1));
        CompletableFuture<Optional<PlayerRecord>> load = s.load(id);
        Thread.sleep(50);
        assertFalse(init.isDone());
        assertFalse(load.isDone());
        assertThrows(IllegalStateException.class, s::serverSalt);
        gate.countDown();
        get(init);
        get(save);
        assertEquals(D1, get(load).get().discordId());
        assertNotNull(s.serverSalt());
    }

    @Test
    void dataSourceViewIsStableAndOnlyWorksWhileThePoolIsOpen() throws Exception {
        SqlStorage s = storage(db);
        DataSource view = s.dataSource();
        assertNotNull(view, "the importer may be built before init()");
        assertThrows(SQLException.class, view::getConnection);
        get(s.init());
        assertTrue(view == s.dataSource());
        try (Connection c = view.getConnection()) {
            assertFalse(c.isClosed());
        }
        s.close();
        assertThrows(SQLException.class, view::getConnection);
    }

    @Test
    void closeClosesThePoolIsIdempotentAndLaterCallsFail() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        CompletableFuture<Void> pending = s.save(PlayerRecord.linked(id, "C", D1));
        s.close();
        get(pending); // issued before close: completed
        assertTrue(db.closed.get());
        s.close();
        assertTrue(failure(s.load(id)) instanceof StorageException);
        assertTrue(failure(s.flush()) instanceof StorageException);
        assertEquals(D1, db.players.get(id.toString()).get("discord_id"));
    }

    @Test
    void initIsCalledOnceAndReturnsTheSameFuture() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        SqlStorage s = new SqlStorage(settings(), logger(), config -> {
            opened.incrementAndGet();
            return db;
        });
        open.add(s);
        CompletableFuture<Void> a = s.init();
        CompletableFuture<Void> b = s.init();
        assertTrue(a == b);
        get(a);
        assertEquals(1, opened.get());
    }

    @Test
    void longNamesAreCutToTheColumnSize() throws Exception {
        SqlStorage s = ready();
        UUID id = UUID.randomUUID();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            sb.append('n');
        }
        String longName = sb.toString();
        get(s.save(PlayerRecord.linked(id, longName, D1)));
        assertEquals(SqlStorage.NAME_MAX, get(s.load(id)).get().lastName().length());
    }

    /** A driver Hikari can load by name (public, no-arg) for the fallback test. */
    public static final class AcceptingDriver implements Driver {
        public AcceptingDriver() {
        }

        @Override
        public Connection connect(String url, Properties info) {
            return null;
        }

        @Override
        public boolean acceptsURL(String url) {
            return url != null && url.startsWith("jdbc:mysql:");
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }

        @Override
        public int getMajorVersion() {
            return 1;
        }

        @Override
        public int getMinorVersion() {
            return 0;
        }

        @Override
        public boolean jdbcCompliant() {
            return false;
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            throw new SQLFeatureNotSupportedException();
        }
    }
}
