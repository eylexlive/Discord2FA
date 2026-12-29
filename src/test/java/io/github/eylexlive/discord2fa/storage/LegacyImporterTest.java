package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.testing.InMemoryStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LegacyImporterTest {

    private static final String STEVE_ID = "123456789012345678";
    private static final String ALEX_ID = "1234567890123456789";
    private static final String IP = "203.0.113.77";
    private static final String BACKUP_A = "QWERTY1234";
    private static final String BACKUP_B = "ZXCVBN5678";

    /** A v3 database.yml as v3's YamlProvider wrote it (verify.<name>.discord / .ip / .backup-codes). */
    private static final String V3_YAML = "verify:\n"
            + "  Steve:\n"
            + "    discord: '" + STEVE_ID + "'\n"
            + "    ip: " + IP + "\n"
            + "    backup-codes: " + BACKUP_A + "-" + BACKUP_B + "-\n"
            + "  Alex:\n"
            + "    discord: " + ALEX_ID + "\n"          // unquoted: YAML reads a number
            + "  BadId:\n"
            + "    discord: '12345'\n"                   // not a snowflake
            + "  NoId:\n"
            + "    ip: 198.51.100.1\n"
            + "  Ghost:\n"
            + "    discord: ' 1234567890123456780 '\n"   // valid after trim, but the name is unresolvable
            + "  steve:\n"
            + "    discord: '" + STEVE_ID + "'\n";       // same player as Steve (case), duplicate

    @TempDir
    Path dir;

    private final List<YamlStorage> open = new ArrayList<>();

    @AfterEach
    void closeAll() {
        for (YamlStorage s : open) {
            s.close();
        }
    }

    private static Logger quiet() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        return l;
    }

    private static final Map<String, UUID> KNOWN = new HashMap<>();

    static {
        KNOWN.put("steve", UUID.fromString("00000000-0000-4000-8000-000000000001"));
        KNOWN.put("alex", UUID.fromString("00000000-0000-4000-8000-000000000002"));
        KNOWN.put("badid", UUID.fromString("00000000-0000-4000-8000-000000000003"));
        KNOWN.put("noid", UUID.fromString("00000000-0000-4000-8000-000000000004"));
    }

    /** Case-insensitive like Bukkit's usercache; unknown names → null. */
    private static final Function<String, UUID> RESOLVER = name -> KNOWN.get(name.toLowerCase(java.util.Locale.ROOT));

    private void writeV3(String text) throws Exception {
        Files.write(dir.resolve(LegacyImporter.V3_FILE), text.getBytes(StandardCharsets.UTF_8));
    }

    private static <T> T get(CompletableFuture<T> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    @Test
    void importsDiscordIdsOnlyAndRenamesTheFile() throws Exception {
        writeV3(V3_YAML);
        YamlStorage storage = new YamlStorage(dir.resolve("data.yml").toFile(), quiet());
        open.add(storage);
        get(storage.init());
        LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet());

        LegacyImporter.Result r = get(storage.init().thenCompose(v -> importer.runIfNeeded()));

        assertEquals(new LegacyImporter.Result(true, "database.yml", 2, 4), r);
        PlayerRecord steve = get(storage.load(KNOWN.get("steve"))).get();
        assertEquals(STEVE_ID, steve.discordId());
        assertEquals("Steve", steve.lastName());
        assertNull(steve.ipHash(), "IPs are not imported");
        // A4 fix pass L4: v3 backup codes are imported, stored as v4 stores its own (salted SHA-256), never in clear
        assertEquals(java.util.Arrays.asList(
                io.github.eylexlive.discord2fa.core.Hashing.hashBackupCode(storage.serverSalt(), BACKUP_A),
                io.github.eylexlive.discord2fa.core.Hashing.hashBackupCode(storage.serverSalt(), BACKUP_B)),
                steve.backupHashes(), "v3 backup codes imported hashed");
        assertEquals(ALEX_ID, get(storage.load(KNOWN.get("alex"))).get().discordId());
        assertEquals(Optional.empty(), get(storage.load(KNOWN.get("badid"))));
        assertEquals(Optional.empty(), get(storage.load(KNOWN.get("noid"))));
        assertEquals(2, get(storage.countLinked()).intValue());

        assertFalse(dir.resolve(LegacyImporter.V3_FILE).toFile().exists());
        assertTrue(dir.resolve(LegacyImporter.V3_FILE_IMPORTED).toFile().isFile());

        get(storage.flush());
        String stored = new String(Files.readAllBytes(dir.resolve("data.yml")), StandardCharsets.UTF_8);
        assertFalse(stored.contains(IP), "no clear-text IP in v4 data");
        assertFalse(stored.contains("198.51.100.1"));
        assertFalse(stored.contains(BACKUP_A), "no plain backup code in v4 data");
        assertFalse(stored.contains(BACKUP_B));
    }

    /** FIX regressions-mig-invalid-ids-unnamed: entries without a valid Discord id are named (never the id text). */
    @Test
    void entriesWithoutAValidDiscordIdAreNamed() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        Logger log = quiet();
        log.addHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                if (record.getLevel() == java.util.logging.Level.WARNING) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, log).runIfNeeded());
        String line = warnings.stream().filter(w -> w.contains("BadId")).findFirst().orElse("");
        assertTrue(line.contains("NoId"), warnings.toString());
        assertFalse(line.contains("12345"), "never the id text: " + line);
        assertFalse(line.contains("Steve") || line.contains("Alex"), "valid entries are not named: " + line);
    }

    @Test
    void secondRunIsANoOp() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet());
        assertTrue(get(importer.runIfNeeded()).ran());
        int writes = storage.writes();
        // even if the file were restored, a non-empty storage is never imported into again
        writeV3(V3_YAML);
        LegacyImporter.Result again = get(importer.runIfNeeded());
        // FIX regressions-mig-unresolved-renamed: only the still-unresolved Ghost of the first run is retried
        // (database-v3-pending.yml); the restored database.yml itself is not imported again
        assertEquals(new LegacyImporter.Result(false, "pending", 0, 1), again);
        assertEquals(writes, storage.writes());
        assertTrue(dir.resolve(LegacyImporter.V3_FILE).toFile().isFile(), "left alone when not imported");
    }

    @Test
    void nothingToImport() throws Exception {
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet())
                .runIfNeeded());
        assertEquals(new LegacyImporter.Result(false, "none", 0, 0), r);
    }

    @Test
    void emptyV3FileIsRenamedWithoutImporting() throws Exception {
        writeV3("");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet())
                .runIfNeeded());
        assertEquals(new LegacyImporter.Result(false, "none", 0, 0), r);
        assertTrue(get(storage.isEmpty()));
        assertTrue(dir.resolve(LegacyImporter.V3_FILE_IMPORTED).toFile().isFile());
    }

    @Test
    void anEarlierImportedFileIsNeverOverwritten() throws Exception {
        Files.write(dir.resolve(LegacyImporter.V3_FILE_IMPORTED), "old".getBytes(StandardCharsets.UTF_8));
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet()).runIfNeeded());
        assertEquals("old", new String(Files.readAllBytes(dir.resolve(LegacyImporter.V3_FILE_IMPORTED)),
                StandardCharsets.UTF_8));
        assertTrue(dir.resolve("database-v3-imported-2.yml").toFile().isFile());
    }

    @Test
    void unreadableV3FileFailsAndStaysInPlace() throws Exception {
        writeV3("verify:\n  Steve: [unclosed\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        CompletableFuture<LegacyImporter.Result> f = new LegacyImporter(storage, dir.toFile(), null, RESOLVER,
                quiet()).runIfNeeded();
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertTrue(e.getCause() instanceof StorageException, String.valueOf(e.getCause()));
        assertTrue(dir.resolve(LegacyImporter.V3_FILE).toFile().isFile());
        assertTrue(get(storage.isEmpty()));
    }

    @Test
    void verifyThatIsNotASectionFails() throws Exception {
        writeV3("verify: oops\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        CompletableFuture<LegacyImporter.Result> f = new LegacyImporter(storage, dir.toFile(), null, RESOLVER,
                quiet()).runIfNeeded();
        assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertTrue(dir.resolve(LegacyImporter.V3_FILE).toFile().isFile());
    }

    @Test
    void storageFailureFailsTheImport() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        storage.setFailing(true);
        CompletableFuture<LegacyImporter.Result> f = new LegacyImporter(storage, dir.toFile(), null, RESOLVER,
                quiet()).runIfNeeded();
        assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertTrue(dir.resolve(LegacyImporter.V3_FILE).toFile().isFile());
    }

    @Test
    void aLinkMadeWhileTheImportRunsIsNotOverwritten() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        String adminId = "9876543210987654321";
        Function<String, UUID> resolverWithConcurrentAdd = name -> {
            UUID id = RESOLVER.apply(name);
            if ("Steve".equals(name)) {
                // e.g. /discord2fa add Steve from the console while the import is running
                storage.save(PlayerRecord.linked(id, "Steve", adminId));
            }
            return id;
        };
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), null, resolverWithConcurrentAdd,
                quiet()).runIfNeeded());
        assertEquals(1, r.imported());
        assertEquals(adminId, storage.peek(KNOWN.get("steve")).get().discordId());
        assertEquals(ALEX_ID, storage.peek(KNOWN.get("alex")).get().discordId());
    }

    @Test
    void resolutionRunsOnTheImporterThreadAndTheFutureWaitsForDurability() throws Exception {
        writeV3(V3_YAML);
        CountDownLatch diskGate = new CountDownLatch(1);
        CountDownLatch initDone = new CountDownLatch(1);
        YamlStorage storage = new YamlStorage(dir.resolve("data.yml").toFile(), quiet(), (f, text) -> {
            if (initDone.getCount() == 0) {
                try {
                    diskGate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            YamlStorage.atomicWrite(f, text);
        });
        open.add(storage);
        get(storage.init());
        initDone.countDown();
        AtomicReference<String> thread = new AtomicReference<>();
        Function<String, UUID> resolver = name -> {
            thread.set(Thread.currentThread().getName());
            return RESOLVER.apply(name);
        };
        CompletableFuture<LegacyImporter.Result> f = new LegacyImporter(storage, dir.toFile(), null, resolver,
                quiet()).runIfNeeded();
        Thread.sleep(200);
        assertFalse(f.isDone(), "the barrier stays closed until the links are on disk");
        assertTrue(dir.resolve(LegacyImporter.V3_FILE).toFile().isFile(), "not renamed before the links are durable");
        diskGate.countDown();
        assertEquals(2, get(f).imported());
        assertEquals("Discord2FA-v3-import", thread.get());
    }

    @Test
    void throwingResolverSkipsTheEntry() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        Function<String, UUID> resolver = name -> {
            if ("Alex".equals(name)) {
                throw new IllegalStateException("lookup failed");
            }
            return RESOLVER.apply(name);
        };
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), null, resolver, quiet())
                .runIfNeeded());
        assertEquals(1, r.imported());
        assertEquals(5, r.skipped());
    }

    @Test
    void onlineModeGuardRejectsNameDerivedUuids() {
        UUID real = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
        Function<String, UUID> bukkitLike = name -> "Known".equals(name) ? real : LegacyImporter.offlineUuid(name);
        Function<String, UUID> online = LegacyImporter.rejectingOfflineUuids(bukkitLike, true);
        Function<String, UUID> offline = LegacyImporter.rejectingOfflineUuids(bukkitLike, false);
        assertEquals(real, online.apply("Known"));
        assertNull(online.apply("NeverSeen"), "failed Mojang lookup → skipped, not stored under a wrong UUID");
        assertEquals(LegacyImporter.offlineUuid("NeverSeen"), offline.apply("NeverSeen"));
        // the offline UUID is what CraftBukkit derives: version 3 of "OfflinePlayer:<name>"
        assertEquals(3, LegacyImporter.offlineUuid("x").version());
    }

    // ------------------------------------------------------------------ v3 MySQL table (JDBC mocked)

    private static DataSource legacyDb(boolean tableExists, String[][] rows, SQLException failure) throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection c = mock(Connection.class);
        DatabaseMetaData md = mock(DatabaseMetaData.class);
        ResultSet tables = mock(ResultSet.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(c);
        when(c.getMetaData()).thenReturn(md);
        when(c.getCatalog()).thenReturn("mc");
        when(md.getTables(eq("mc"), isNull(), eq("2fa"), any())).thenReturn(tables);
        when(tables.next()).thenReturn(tableExists, false);
        when(tables.getString("TABLE_NAME")).thenReturn("2fa");
        when(c.prepareStatement(anyString())).thenReturn(ps);
        if (failure != null) {
            when(ps.executeQuery()).thenThrow(failure);
        } else {
            when(ps.executeQuery()).thenReturn(rs);
        }
        final int[] i = {-1};
        when(rs.next()).thenAnswer(inv -> ++i[0] < rows.length);
        when(rs.getString(1)).thenAnswer(inv -> rows[i[0]][0]);
        when(rs.getString(2)).thenAnswer(inv -> rows[i[0]][1]);
        return ds;
    }

    @Test
    void importsTheV3MysqlTableWithAPreparedStatementReadingNoIp() throws Exception {
        DataSource ds = legacyDb(true, new String[][]{{"Steve", STEVE_ID}, {"Alex", " " + ALEX_ID + " "},
                {"BadId", "x"}}, null);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), ds, RESOLVER, quiet())
                .runIfNeeded());
        assertEquals(new LegacyImporter.Result(true, "mysql", 2, 1), r);
        assertEquals(ALEX_ID, storage.peek(KNOWN.get("alex")).get().discordId());
        Connection c = ds.getConnection();
        verify(c).prepareStatement("SELECT player, discord FROM `2fa`");
        verify(c, never()).createStatement();
        PreparedStatement ps = c.prepareStatement("ignored");
        verify(ps).setQueryTimeout(LegacyImporter.SQL_TIMEOUT_SECONDS);
        assertFalse(LegacyImporter.SELECT_V3_LINKS.contains("ip"));
        assertFalse(LegacyImporter.SELECT_V3_LINKS.contains("2fa_backup"));
    }

    @Test
    void absentV3TableIsNothingToImport() throws Exception {
        DataSource ds = legacyDb(false, new String[0][], null);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        assertEquals(new LegacyImporter.Result(false, "none", 0, 0),
                get(new LegacyImporter(storage, dir.toFile(), ds, RESOLVER, quiet()).runIfNeeded()));
        verify(ds.getConnection(), never()).prepareStatement(anyString());
    }

    @Test
    void failingV3TableReadFailsTheImport() throws Exception {
        DataSource ds = legacyDb(true, new String[0][], new SQLException("gone away", "08S01"));
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        CompletableFuture<LegacyImporter.Result> f = new LegacyImporter(storage, dir.toFile(), ds, RESOLVER,
                quiet()).runIfNeeded();
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertTrue(e.getCause() instanceof StorageException);
    }

    @Test
    void bothSourcesAreMerged() throws Exception {
        writeV3("verify:\n  Steve:\n    discord: '" + STEVE_ID + "'\n");
        DataSource ds = legacyDb(true, new String[][]{{"Alex", ALEX_ID}, {"Steve", ALEX_ID}}, null);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter.Result r = get(new LegacyImporter(storage, dir.toFile(), ds, RESOLVER, quiet())
                .runIfNeeded());
        assertEquals("database.yml+mysql", r.source());
        assertEquals(2, r.imported());
        assertEquals(STEVE_ID, storage.peek(KNOWN.get("steve")).get().discordId(), "first entry wins");
    }

    // ------------------------------------------------------------------ FIX regressions-mig-unresolved-renamed

    private static final UUID GHOST = UUID.fromString("00000000-0000-4000-8000-000000000009");

    /** A name that could not be resolved at the first start (Mojang down) is linked at a later start. */
    @Test
    void unresolvedNamesAreRetriedOnTheNextStart() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        java.util.concurrent.atomic.AtomicBoolean ghostKnown = new java.util.concurrent.atomic.AtomicBoolean();
        Function<String, UUID> resolver = name -> "ghost".equalsIgnoreCase(name)
                ? (ghostKnown.get() ? GHOST : null) : RESOLVER.apply(name);
        LegacyImporter.Result first = get(new LegacyImporter(storage, dir.toFile(), null, resolver, quiet()).runIfNeeded());
        assertTrue(first.ran());
        assertFalse(get(storage.load(GHOST)).isPresent());
        Path pending = dir.resolve(LegacyImporter.V3_FILE_PENDING);
        assertTrue(Files.exists(pending), "the unresolved entries are kept for a retry");
        String text = new String(Files.readAllBytes(pending), StandardCharsets.UTF_8);
        assertTrue(text.contains("Ghost") && text.contains("1234567890123456780"), text);
        assertFalse(text.contains(IP) || text.contains(BACKUP_A) || text.contains("Steve") || text.contains("Alex"),
                "only the unresolved names and their Discord ids: " + text);

        ghostKnown.set(true);
        LegacyImporter.Result second = get(new LegacyImporter(storage, dir.toFile(), null, resolver, quiet())
                .runIfNeeded());
        assertEquals(1, second.imported());
        assertEquals("1234567890123456780", get(storage.load(GHOST)).get().discordId());
        assertEquals(STEVE_ID, get(storage.load(KNOWN.get("steve"))).get().discordId(), "Steve unchanged");
        assertFalse(Files.exists(pending), "nothing left to retry");
    }

    /** Every name unresolved at the first start: nothing is lost. */
    @Test
    void allUnresolvedIsRetried() throws Exception {
        writeV3("verify:\n  Ghost:\n    discord: '1234567890123456780'\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter.Result first = get(new LegacyImporter(storage, dir.toFile(), null, n -> null, quiet())
                .runIfNeeded());
        assertEquals(0, first.imported());
        assertTrue(Files.exists(dir.resolve(LegacyImporter.V3_FILE_PENDING)));
        LegacyImporter.Result second = get(new LegacyImporter(storage, dir.toFile(), null,
                n -> "Ghost".equals(n) ? GHOST : null, quiet()).runIfNeeded());
        assertEquals(1, second.imported());
        assertTrue(get(storage.load(GHOST)).isPresent());
    }

    @Test
    void unreadableOrMalformedPendingFileCannotBeSilentlyDropped() throws Exception {
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        get(storage.save(PlayerRecord.linked(KNOWN.get("steve"), "Steve", STEVE_ID)));
        Path pending = dir.resolve(LegacyImporter.V3_FILE_PENDING);
        for (String text : new String[]{"entries: ['" + ALEX_ID + "'", "entries: broken",
                "entries:\n- Alex=" + ALEX_ID + "\n- bad-line\n", "entries:\n- Alex=invalid\n",
                "entries:\n- Alex=" + ALEX_ID + "\n- {}\n"}) {
            Files.write(pending, text.getBytes(StandardCharsets.UTF_8));
            LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet());
            ExecutionException failure = assertThrows(ExecutionException.class, () -> get(importer.runIfNeeded()));
            assertTrue(failure.getCause() instanceof StorageException);
            assertFalse(failure.getCause().getMessage().contains(ALEX_ID), "never expose the pending entry");
            assertEquals(text, new String(Files.readAllBytes(pending), StandardCharsets.UTF_8));
            assertFalse(storage.peek(KNOWN.get("alex")).isPresent(), "validate the whole file first");
        }
    }

    @Test
    void failedPendingWriteLeavesTheSourceAndEmptyTargetReadyForRetry() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        Path pending = dir.resolve(LegacyImporter.V3_FILE_PENDING);
        Function<String, UUID> resolver = name -> {
            if ("Ghost".equals(name)) {
                assertTrue(pending.toFile().mkdir(), "simulate an unwritable pending path after the initial read");
            }
            return RESOLVER.apply(name);
        };
        LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, resolver, quiet());
        assertThrows(ExecutionException.class, () -> get(importer.runIfNeeded()));
        assertTrue(get(storage.isEmpty()), "a non-empty target would prevent the full retry");
        assertEquals(V3_YAML, new String(Files.readAllBytes(dir.resolve(LegacyImporter.V3_FILE)), StandardCharsets.UTF_8));
        assertFalse(Files.exists(dir.resolve(LegacyImporter.V3_FILE_IMPORTED)));
        Files.delete(pending);
        assertEquals(2, get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet()).runIfNeeded()).imported());
        assertTrue(Files.isRegularFile(pending));
    }

    @Test
    void failedBulkWriteKeepsOldPendingNamesAndFreshUnresolvedNamesForRetry() throws Exception {
        Path pending = dir.resolve(LegacyImporter.V3_FILE_PENDING);
        Files.write(pending, ("entries:\n- Alex=" + ALEX_ID + "\n").getBytes(StandardCharsets.UTF_8));
        writeV3("verify:\n  Ghost:\n    discord: '" + STEVE_ID + "'\n    backup-codes: " + BACKUP_A + "-\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, name -> {
            storage.setFailing(true); // after isEmpty(), before importLinks()
            return RESOLVER.apply(name);
        }, quiet());
        assertThrows(ExecutionException.class, () -> get(importer.runIfNeeded()));
        assertTrue(Files.exists(dir.resolve(LegacyImporter.V3_FILE)));
        String checkpoint = new String(Files.readAllBytes(pending), StandardCharsets.UTF_8);
        assertTrue(checkpoint.contains("Alex=" + ALEX_ID));
        assertTrue(checkpoint.contains("Ghost=" + STEVE_ID));
        assertFalse(checkpoint.contains(BACKUP_A));

        storage.setFailing(false);
        LegacyImporter retry = new LegacyImporter(storage, dir.toFile(), null,
                name -> "Ghost".equals(name) ? GHOST : RESOLVER.apply(name), quiet());
        assertEquals(2, get(retry.runIfNeeded()).imported());
        assertEquals(1, storage.peek(GHOST).get().backupHashes().size(), "original source retains priority");
        assertEquals(ALEX_ID, storage.peek(KNOWN.get("alex")).get().discordId());
        assertFalse(Files.exists(pending));
    }

    @Test
    void emptyTargetMergesEarlierPendingNamesWithRemainingSqlRows() throws Exception {
        writeV3("verify:\n  Steve:\n    discord: '" + STEVE_ID + "'\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        String[][] rows = {{"Alex", ALEX_ID}};
        get(new LegacyImporter(storage, dir.toFile(), legacyDb(true, rows, null), name -> null, quiet()).runIfNeeded());
        assertTrue(get(storage.isEmpty()));
        assertFalse(Files.exists(dir.resolve(LegacyImporter.V3_FILE)));
        LegacyImporter.Result next = get(new LegacyImporter(storage, dir.toFile(),
                legacyDb(true, rows, null), RESOLVER, quiet()).runIfNeeded());
        assertEquals(2, next.imported(), "the SQL table is still present, but the YAML source was archived");
        assertEquals(0, next.skipped(), "the pending SQL row must not be counted twice");
        assertEquals(STEVE_ID, storage.peek(KNOWN.get("steve")).get().discordId());
        assertEquals(ALEX_ID, storage.peek(KNOWN.get("alex")).get().discordId());
        assertFalse(Files.exists(dir.resolve(LegacyImporter.V3_FILE_PENDING)));
    }

    /** A link an admin made meanwhile wins over the pending entry (importLinks never overwrites). */
    @Test
    void aPendingEntryNeverOverwritesALinkMadeMeanwhile() throws Exception {
        writeV3("verify:\n  Ghost:\n    discord: '1234567890123456780'\n  Steve:\n    discord: '" + STEVE_ID + "'\n");
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        get(new LegacyImporter(storage, dir.toFile(), null, RESOLVER, quiet()).runIfNeeded());
        get(storage.save(PlayerRecord.linked(GHOST, "Ghost", ALEX_ID)));
        get(new LegacyImporter(storage, dir.toFile(), null, n -> "Ghost".equals(n) ? GHOST : RESOLVER.apply(n),
                quiet()).runIfNeeded());
        assertEquals(ALEX_ID, get(storage.load(GHOST)).get().discordId());
        assertFalse(Files.exists(dir.resolve(LegacyImporter.V3_FILE_PENDING)));
    }

    /** FIX threading-v3-import-outlives-disable: cancel() stops the name lookups and changes nothing. */
    @Test
    void cancelStopsTheImportAndLeavesTheFileInPlace() throws Exception {
        writeV3(V3_YAML);
        InMemoryStorage storage = new InMemoryStorage();
        get(storage.init());
        CountDownLatch inLookup = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger lookups = new java.util.concurrent.atomic.AtomicInteger();
        LegacyImporter importer = new LegacyImporter(storage, dir.toFile(), null, name -> {
            lookups.incrementAndGet();
            inLookup.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return RESOLVER.apply(name);
        }, quiet());
        CompletableFuture<LegacyImporter.Result> f = importer.runIfNeeded();
        assertTrue(inLookup.await(5, TimeUnit.SECONDS));
        importer.cancel();
        release.countDown();
        assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        assertEquals(1, lookups.get(), "no lookup after cancel()");
        assertTrue(Files.exists(dir.resolve(LegacyImporter.V3_FILE)), "database.yml left in place");
        assertTrue(get(storage.isEmpty()), "nothing written");
    }

    /** A4 fix pass L4: an imported v3 backup code passes /auth like a v4 one (any case), and is never logged. */
    @Test
    void importedV3BackupCodeMatchesAndIsNeverLogged() throws Exception {
        writeV3(V3_YAML);
        YamlStorage storage = new YamlStorage(dir.resolve("data.yml").toFile(), quiet());
        open.add(storage);
        java.util.List<String> logged = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Logger log = java.util.logging.Logger.getAnonymousLogger();
        log.setUseParentHandlers(false);
        log.addHandler(new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord r) {
                logged.add(String.valueOf(r.getMessage()));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        get(storage.init().thenCompose(v -> new LegacyImporter(storage, dir.toFile(), null, RESOLVER, log)
                .runIfNeeded()));
        PlayerRecord steve = get(storage.load(KNOWN.get("steve"))).get();
        io.github.eylexlive.discord2fa.core.AuthSession s = io.github.eylexlive.discord2fa.core.AuthSession
                .builder("sid", io.github.eylexlive.discord2fa.core.AuthSession.Kind.CHALLENGE, steve.uuid(), "Steve")
                .window(0L, Long.MAX_VALUE).attempts(3).build();
        assertEquals(io.github.eylexlive.discord2fa.core.AuthSession.CodeOutcome.CORRECT_BACKUP,
                s.submitCode(BACKUP_A.toLowerCase(java.util.Locale.ROOT), steve.backupHashes(), storage.serverSalt(), 1L)
                        .outcome());
        String all = String.join("\n", logged);
        assertFalse(all.contains(BACKUP_A) || all.contains(BACKUP_B), all);
        assertTrue(all.contains("backup codes of 1 player(s) were imported"), all);
    }
}
