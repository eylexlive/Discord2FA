package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.Java8;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YamlStorageTest {

    private static final String D1 = "123456789012345678";
    private static final String D2 = "1234567890123456789";
    private static final long WINDOW = 30 * 60_000L;

    @TempDir
    Path dir;

    private final List<YamlStorage> open = new ArrayList<>();
    private final List<LogRecord> logs = new ArrayList<>();

    private Logger logger() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        l.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                synchronized (logs) {
                    logs.add(record);
                }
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

    private File dataFile() {
        return dir.resolve(YamlStorage.FILE_NAME).toFile();
    }

    private YamlStorage storage() {
        YamlStorage s = new YamlStorage(dataFile(), logger());
        open.add(s);
        return s;
    }

    private YamlStorage storage(YamlStorage.TextWriter writer) {
        YamlStorage s = new YamlStorage(dataFile(), logger(), writer);
        open.add(s);
        return s;
    }

    @AfterEach
    void closeAll() {
        for (YamlStorage s : open) {
            s.close();
        }
    }

    private static <T> T get(CompletableFuture<T> f) throws Exception {
        return f.get(10, TimeUnit.SECONDS);
    }

    private static Throwable failure(CompletableFuture<?> f) {
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        return e.getCause();
    }

    private static PlayerRecord full(UUID id, String name) {
        return new PlayerRecord(id, name, D1, Hashing.sha256Hex("ip"), 1_700_000_000_000L,
                Arrays.asList(Hashing.hashBackupCode("AAAAAAAAAA"), Hashing.hashBackupCode("BBBBBBBBBB")), 2,
                1_600_000_000_000L);
    }

    // ------------------------------------------------------------------ round trip

    @Test
    void freshStartCreatesFileWithSaltAndRoundTripsEveryField() throws Exception {
        YamlStorage s = storage();
        assertThrows(IllegalStateException.class, s::serverSalt);
        get(s.init());
        assertTrue(dataFile().isFile(), "salt written immediately");
        String salt = s.serverSalt();
        assertEquals(32, salt.length());
        assertTrue(get(s.isEmpty()));

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        PlayerRecord ra = full(a, "Alice");
        PlayerRecord rb = PlayerRecord.linked(b, "Bob", D2);
        get(s.save(ra));
        get(s.save(rb));
        s.close();

        YamlStorage again = storage();
        get(again.init());
        assertEquals(salt, again.serverSalt());
        assertEquals(Optional.of(ra), get(again.load(a)));
        assertEquals(Optional.of(rb), get(again.load(b)));
        assertEquals(2, get(again.countLinked()).intValue());
        assertFalse(get(again.isEmpty()));
    }

    /** A5.1.1: the DiscordSRV fact survives a restart; a record with only that fact is kept. */
    @Test
    void discordSrvFactRoundTripsAndAnOldRecordLoadsWithout() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        PlayerRecord onlyFact = PlayerRecord.empty(a, "Carol").withDiscordSrvId(D2);
        assertTrue(onlyFact.hasData());
        get(s.save(onlyFact));
        get(s.save(full(b, "Alice")));
        s.close();
        String text = new String(java.nio.file.Files.readAllBytes(dataFile().toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(text.contains("discordsrv: '" + D2 + "'") || text.contains("discordsrv: \"" + D2 + "\""), text);

        YamlStorage again = storage();
        get(again.init());
        assertEquals(D2, get(again.load(a)).get().discordSrvId());
        assertEquals(null, get(again.load(b)).get().discordSrvId()); // written without the key: loads as before
        assertEquals(Optional.of(full(b, "Alice")), get(again.load(b)));
    }

    @Test
    void fileIsUtf8AndHoldsNoClearTextSecrets() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();
        PlayerRecord r = full(id, "Çağrıİı");
        get(s.save(r));
        byte[] bytes = Files.readAllBytes(dataFile().toPath());
        String text = new String(bytes, StandardCharsets.UTF_8);
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), bytes, "valid UTF-8");
        assertFalse(text.contains("AAAAAAAAAA"), "no clear backup code");
        assertTrue(text.contains(id.toString()));
        assertTrue(text.contains("meta:"));
        s.close();
        YamlStorage again = storage();
        get(again.init());
        assertEquals("Çağrıİı", get(again.load(id)).get().lastName());
    }

    // ------------------------------------------------------------------ Storage contract semantics

    @Test
    void updateFollowsTheContract() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();

        // absent + same instance -> no write, empty
        assertEquals(Optional.empty(), get(s.update(id, "Hint", r -> r)));
        assertTrue(get(s.isEmpty()));

        // absent -> created from empty(uuid, nameHint)
        Optional<PlayerRecord> created = get(s.update(id, "Hint", r -> r.withDiscordId(D1)));
        assertEquals("Hint", created.get().lastName());
        assertEquals(D1, created.get().discordId());

        // same instance -> returns the stored one
        PlayerRecord stored = get(s.load(id)).get();
        assertSame(stored, get(s.update(id, null, r -> r)).get());

        // a no-data result of update is stored (as InMemoryStorage does)
        Optional<PlayerRecord> unlinked = get(s.update(id, null, PlayerRecord::unlinked));
        assertTrue(unlinked.isPresent());
        assertFalse(get(s.isEmpty()));

        // null deletes
        assertEquals(Optional.empty(), get(s.update(id, null, r -> null)));
        assertTrue(get(s.isEmpty()));

        // mutator exception -> StorageException, nothing changed
        Throwable t = failure(s.update(id, null, r -> {
            throw new IllegalStateException("boom");
        }));
        assertTrue(t instanceof StorageException, String.valueOf(t));
        assertTrue(get(s.isEmpty()));
    }

    @Test
    void saveOfANoDataRecordDeletes() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();
        get(s.save(PlayerRecord.linked(id, "x", D1)));
        get(s.save(PlayerRecord.empty(id, "x")));
        assertEquals(Optional.empty(), get(s.load(id)));
        assertFalse(get(s.delete(id)));
        get(s.save(PlayerRecord.linked(id, "x", D1)));
        assertTrue(get(s.delete(id)));
    }

    @Test
    void defaultConvenienceMethodsWork() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();
        String h = Hashing.hashBackupCode("CCCCCCCCCC");
        get(s.save(PlayerRecord.linked(id, "x", D1).withBackupHashes(Java8.listOf(h))
                .withTrustedIp("abc", 99L)));
        assertTrue(get(s.consumeBackupHash(id, h)));
        assertFalse(get(s.consumeBackupHash(id, h)));
        assertEquals(null, get(s.invalidateTrustedIp(id)).get().ipHash());
    }

    @Test
    void concurrentBackupConsumeYieldsExactlyOneTrue() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();
        String h = Hashing.hashBackupCode("DDDDDDDDDD");
        get(s.save(PlayerRecord.linked(id, "x", D1).withBackupHashes(Java8.listOf(h))));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<CompletableFuture<Boolean>> results = new ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            List<java.util.concurrent.Future<CompletableFuture<Boolean>>> calls = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                calls.add(pool.submit(() -> {
                    start.await();
                    return s.consumeBackupHash(id, h);
                }));
            }
            start.countDown();
            int trues = 0;
            for (java.util.concurrent.Future<CompletableFuture<Boolean>> c : calls) {
                if (get(c.get(10, TimeUnit.SECONDS))) {
                    trues++;
                }
            }
            assertEquals(1, trues);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void findByNameIsCaseInsensitiveUnderTurkishLocaleAndPrefersLatestSave() throws Exception {
        Locale before = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            YamlStorage s = storage();
            get(s.init());
            UUID old = UUID.randomUUID();
            UUID newer = UUID.randomUUID();
            get(s.save(PlayerRecord.linked(old, "ILKAY", D1)));
            get(s.save(PlayerRecord.linked(newer, "ilkay", D2)));
            assertEquals(newer, get(s.findByName("Ilkay")).get().uuid());
            get(s.save(get(s.load(old)).get().withTrustedIp("h", 5L)));
            assertEquals(old, get(s.findByName("iLKAY")).get().uuid());
            assertEquals(Optional.empty(), get(s.findByName("nobody")));
        } finally {
            Locale.setDefault(before);
        }
    }

    @Test
    void listingAndCounting() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        String[] names = {"delta", "Alpha", "charlie", "Bravo", "echo"};
        for (String n : names) {
            get(s.save(PlayerRecord.linked(UUID.randomUUID(), n, D1)));
        }
        get(s.save(PlayerRecord.empty(UUID.randomUUID(), "aaa-unlinked").withTrustedIp("h", 9L)));
        assertEquals(5, get(s.countLinked()).intValue());
        List<String> page1 = names(get(s.listLinked(0, 2)));
        List<String> page2 = names(get(s.listLinked(2, 2)));
        List<String> page3 = names(get(s.listLinked(4, 2)));
        assertEquals(Arrays.asList("Alpha", "Bravo"), page1);
        assertEquals(Arrays.asList("charlie", "delta"), page2);
        assertEquals(Arrays.asList("echo"), page3);
        assertTrue(get(s.listLinked(10, 5)).isEmpty());
        assertEquals(5, get(s.findByDiscordId(D1)).size());
        assertTrue(get(s.findByDiscordId(D2)).isEmpty());
        assertTrue(failure(s.listLinked(-1, 5)) instanceof IllegalArgumentException);
    }

    private static List<String> names(List<PlayerRecord> rs) {
        List<String> out = new ArrayList<>();
        for (PlayerRecord r : rs) {
            out.add(r.lastName());
        }
        return out;
    }

    @Test
    void importLinksNeverOverwritesALink() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID absent = UUID.randomUUID();
        UUID unlinked = UUID.randomUUID();
        UUID linked = UUID.randomUUID();
        get(s.save(PlayerRecord.empty(unlinked, "U").withTrustedIp("hash", 77L)));
        get(s.save(PlayerRecord.linked(linked, "L", D2)));
        int n = get(s.importLinks(Arrays.asList(PlayerRecord.linked(absent, "A", D1),
                PlayerRecord.linked(unlinked, "U", D1), PlayerRecord.linked(linked, "L", D1))));
        assertEquals(2, n);
        assertEquals(D1, get(s.load(absent)).get().discordId());
        assertEquals(D1, get(s.load(unlinked)).get().discordId());
        assertEquals(D2, get(s.load(linked)).get().discordId(), "live link wins");
        assertEquals(0, get(s.importLinks(Arrays.asList(PlayerRecord.linked(absent, "A", D2)))).intValue());
        s.close();
        YamlStorage again = storage();
        get(again.init());
        assertEquals(D1, get(again.load(absent)).get().discordId(), "durable");
    }

    // ------------------------------------------------------------------ ordering and concurrency

    @Test
    void callsIssuedBeforeInitCompletedAreQueued() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        YamlStorage s = storage((f, text) -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            YamlStorage.atomicWrite(f, text);
        });
        assertTrue(failure(s.load(UUID.randomUUID())) instanceof StorageException, "before init() was called");
        CompletableFuture<Void> init = s.init();
        UUID id = UUID.randomUUID();
        CompletableFuture<Void> save = s.save(PlayerRecord.linked(id, "q", D1));
        CompletableFuture<Optional<PlayerRecord>> load = s.load(id);
        assertFalse(init.isDone());
        assertFalse(load.isDone());
        release.countDown();
        get(init);
        get(save);
        assertEquals(D1, get(load).get().discordId());
    }

    @Test
    void readYourWritesAcrossThreads() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID id = UUID.randomUUID();
        Thread writer = new Thread(() -> s.save(PlayerRecord.linked(id, "w", D1)));
        writer.start();
        writer.join();
        // issued after the save in happens-before order, before the save's future completed
        assertEquals(D1, get(s.load(id)).get().discordId());
    }

    @Test
    void concurrentWritersLoseNoUpdateAndTheFileMatchesMemory() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        UUID shared = UUID.randomUUID();
        int threads = 8;
        int perThread = 100;
        List<UUID> own = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            own.add(UUID.randomUUID());
        }
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<?>> all = java.util.Collections.synchronizedList(new ArrayList<CompletableFuture<?>>());
        try {
            for (int t = 0; t < threads; t++) {
                UUID mine = own.get(t);
                pool.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    for (int i = 0; i < perThread; i++) {
                        all.add(s.update(shared, "shared", r -> r.withFailedAttempt(1000L, Long.MAX_VALUE / 4)));
                        all.add(s.update(mine, "own", r -> r.withFailedAttempt(1000L, Long.MAX_VALUE / 4)));
                    }
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        for (CompletableFuture<?> f : new ArrayList<>(all)) {
            get(f);
        }
        get(s.flush());
        assertEquals(threads * perThread, get(s.load(shared)).get().failedAttempts());
        for (UUID u : own) {
            assertEquals(perThread, get(s.load(u)).get().failedAttempts());
        }
        s.close();
        YamlStorage again = storage();
        get(again.init());
        assertEquals(threads * perThread, get(again.load(shared)).get().failedAttempts());
        for (UUID u : own) {
            assertEquals(perThread, get(again.load(u)).get().failedAttempts());
        }
    }

    @Test
    void burstsCoalesceIntoFewerWrites() throws Exception {
        AtomicInteger writes = new AtomicInteger();
        CountDownLatch gate = new CountDownLatch(1);
        YamlStorage s = storage((f, text) -> {
            writes.incrementAndGet();
            try {
                gate.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            YamlStorage.atomicWrite(f, text);
        });
        CompletableFuture<Void> init = s.init();
        List<CompletableFuture<Void>> saves = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            saves.add(s.save(PlayerRecord.linked(UUID.randomUUID(), "p" + i, D1)));
        }
        gate.countDown();
        get(init);
        for (CompletableFuture<Void> f : saves) {
            get(f);
        }
        assertTrue(writes.get() < 50, "coalesced: " + writes.get());
        assertEquals(50, get(s.countLinked()).intValue());
    }

    // ------------------------------------------------------------------ crash safety and write failures

    @Test
    void killBetweenTempWriteAndMoveKeepsTheOldFile() throws Exception {
        YamlStorage first = storage();
        get(first.init());
        UUID keep = UUID.randomUUID();
        get(first.save(PlayerRecord.linked(keep, "keep", D1)));
        first.close();
        byte[] before = Files.readAllBytes(dataFile().toPath());

        // the "process" dies after the temp file is complete but before the move
        YamlStorage dying = storage((f, text) -> {
            YamlStorage.writeTemp(f, text);
            throw new IOException("simulated kill before the atomic move");
        });
        get(dying.init());
        UUID lost = UUID.randomUUID();
        Throwable t = failure(dying.save(PlayerRecord.linked(lost, "lost", D2)));
        assertTrue(t instanceof StorageException, String.valueOf(t));
        assertArrayEquals(before, Files.readAllBytes(dataFile().toPath()), "data.yml untouched");
        File tmp = new File(dataFile().getPath() + YamlStorage.TMP_SUFFIX);
        assertTrue(tmp.isFile(), "temp file left behind as after a kill");
        // no close(): a killed process does not flush. Simulate a truncated temp file too.
        Files.write(tmp.toPath(), "meta:\n  version: 4\nplayers:\n  ".getBytes(StandardCharsets.UTF_8));
        open.remove(dying);

        YamlStorage restarted = storage();
        get(restarted.init());
        assertEquals(D1, get(restarted.load(keep)).get().discordId());
        assertEquals(Optional.empty(), get(restarted.load(lost)));
        assertFalse(tmp.exists(), "stale temp file removed at init");
        dying.close();
    }

    @Test
    void failedWriteFailsTheFutureKeepsMemoryAndIsRetriedByFlush() throws Exception {
        AtomicInteger failuresLeft = new AtomicInteger(0);
        YamlStorage s = storage((f, text) -> {
            if (failuresLeft.getAndDecrement() > 0) {
                throw new IOException("disk full");
            }
            YamlStorage.atomicWrite(f, text);
        });
        get(s.init());
        failuresLeft.set(1);
        UUID id = UUID.randomUUID();
        assertTrue(failure(s.save(PlayerRecord.linked(id, "x", D1))) instanceof StorageException);
        assertEquals(D1, get(s.load(id)).get().discordId(), "kept in memory");
        assertFalse(Java8.isBlank(YamlStorageTest.read(dataFile())));
        assertFalse(read(dataFile()).contains(id.toString()));
        get(s.flush());
        assertTrue(read(dataFile()).contains(id.toString()), "flush retried the failed write");
    }

    @Test
    void closeFlushesPendingWritesAndIsIdempotent() throws Exception {
        CountDownLatch slow = new CountDownLatch(1);
        YamlStorage s = storage((f, text) -> {
            try {
                slow.await(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            YamlStorage.atomicWrite(f, text);
        });
        get(s.init());
        UUID id = UUID.randomUUID();
        s.save(PlayerRecord.linked(id, "x", D1));
        s.close();
        s.close();
        assertTrue(read(dataFile()).contains(id.toString()));
        assertTrue(failure(s.load(id)) instanceof StorageException, "closed");
    }

    @Test
    void closeDuringInitDoesNotStallOnTheLifecycleLock() throws Exception {
        CountDownLatch inInit = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        YamlStorage s = storage((f, text) -> {
            inInit.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            YamlStorage.atomicWrite(f, text);
        });
        CompletableFuture<Void> init = s.init(); // fresh start: init writes the new file through the writer
        assertTrue(inInit.await(5, TimeUnit.SECONDS));
        Thread closer = new Thread(s::close);
        long t0 = System.nanoTime();
        closer.start();
        Thread.sleep(100);
        release.countDown();
        closer.join(10_000L);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertFalse(closer.isAlive());
        assertTrue(ms < YamlStorage.CLOSE_TIMEOUT_MILLIS - 1000L, "close() waited " + ms + " ms");
        get(init);
        synchronized (logs) {
            for (LogRecord r : logs) {
                assertFalse(r.getMessage().contains("Timed out"), r.getMessage());
            }
        }
        assertTrue(dataFile().isFile());
    }

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ damaged files: refuse to start

    private void assertRefuses(String content) throws Exception {
        Files.write(dataFile().toPath(), content.getBytes(StandardCharsets.UTF_8));
        byte[] before = Files.readAllBytes(dataFile().toPath());
        YamlStorage s = storage();
        Throwable t = failure(s.init());
        assertTrue(t instanceof StorageException, String.valueOf(t));
        assertTrue(t.getMessage().contains("Refusing"), t.getMessage());
        assertThrows(IllegalStateException.class, s::serverSalt);
        Throwable later = failure(s.load(UUID.randomUUID()));
        assertTrue(later instanceof StorageException, String.valueOf(later));
        assertTrue(failure(s.save(PlayerRecord.linked(UUID.randomUUID(), "x", D1))) instanceof StorageException);
        assertTrue(failure(s.isEmpty()) instanceof StorageException, "never 'empty' when damaged");
        assertTrue(failure(s.flush()) instanceof StorageException);
        s.close();
        assertArrayEquals(before, Files.readAllBytes(dataFile().toPath()), "damaged file left byte-identical");
        boolean severe = false;
        synchronized (logs) {
            for (LogRecord r : logs) {
                severe |= r.getLevel().intValue() >= java.util.logging.Level.SEVERE.intValue();
            }
        }
        assertTrue(severe, "refusal logged");
    }

    @Test
    void refusesAnEmptyFile() throws Exception {
        assertRefuses("");
    }

    @Test
    void refusesAWhitespaceOnlyFile() throws Exception {
        assertRefuses("   \n\n");
    }

    @Test
    void refusesInvalidYaml() throws Exception {
        assertRefuses("meta:\n  salt: [unclosed\nplayers: {");
    }

    @Test
    void refusesAFileWithoutMeta() throws Exception {
        assertRefuses("verify:\n  Steve:\n    discord: '" + D1 + "'\n");
    }

    @Test
    void refusesANewerFormat() throws Exception {
        assertRefuses("meta:\n  version: 5\n  salt: aa\n  records: 0\nplayers: {}\n");
    }

    @Test
    void refusesPlayersThatAreNotASection() throws Exception {
        assertRefuses("meta:\n  version: 4\n  salt: aa\nplayers: nope\n");
    }

    @Test
    void refusesABadUuidKey() throws Exception {
        assertRefuses("meta:\n  version: 4\n  salt: aa\n  records: 1\nplayers:\n  not-a-uuid:\n    name: x\n");
    }

    @Test
    void refusesAPlayerEntryThatIsNotASection() throws Exception {
        assertRefuses("meta:\n  version: 4\n  salt: aa\n  records: 1\nplayers:\n  " + UUID.randomUUID() + ": x\n");
    }

    @Test
    void refusesATruncatedFileThatStillParses() throws Exception {
        YamlStorage s = storage();
        get(s.init());
        for (int i = 0; i < 5; i++) {
            get(s.save(PlayerRecord.linked(UUID.randomUUID(), "p" + i, D1)));
        }
        s.close();
        open.remove(s);
        String text = read(dataFile());
        // cut after the third player entry: still valid YAML, but two linked players would be gone
        String[] lines = text.split("\n");
        StringBuilder truncated = new StringBuilder();
        int playerEntries = 0;
        for (String line : lines) {
            if (line.matches("  [0-9a-f-]{36}:.*")) {
                playerEntries++;
                if (playerEntries > 3) {
                    break;
                }
            }
            truncated.append(line).append('\n');
        }
        assertRefuses(truncated.toString());
    }

    @Test
    void keepsAnInvalidDiscordIdInsteadOfDroppingTheLink() throws Exception {
        UUID id = UUID.randomUUID();
        Files.write(dataFile().toPath(), ("meta:\n  version: 4\n  salt: aabb\n  records: 1\nplayers:\n  " + id
                + ":\n    name: x\n    discord: '123'\n").getBytes(StandardCharsets.UTF_8));
        YamlStorage s = storage();
        get(s.init());
        assertEquals("123", get(s.load(id)).get().discordId());
        assertEquals("aabb", s.serverSalt());
    }

    @Test
    void missingSaltIsGeneratedAndPersisted() throws Exception {
        UUID id = UUID.randomUUID();
        Files.write(dataFile().toPath(), ("meta:\n  version: 4\nplayers:\n  " + id
                + ":\n    name: x\n    discord: '" + D1 + "'\n").getBytes(StandardCharsets.UTF_8));
        YamlStorage s = storage();
        get(s.init());
        String salt = s.serverSalt();
        assertNotNull(salt);
        assertTrue(read(dataFile()).contains(salt));
        assertEquals(D1, get(s.load(id)).get().discordId());
    }
}
