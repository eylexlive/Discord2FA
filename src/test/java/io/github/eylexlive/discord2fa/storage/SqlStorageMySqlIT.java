package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt in with tools/check-mysql.py. Each test gets its own database on the disposable instance. */
class SqlStorageMySqlIT {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String DISCORD = "123456789012345678";
    private final Logger logger = Logger.getAnonymousLogger();
    private final List<SqlStorage> instances = new ArrayList<>();

    private Settings.MySql settings(String database) {
        if (System.getenv("D2FA_IT_PORT") == null || System.getenv("D2FA_IT_PASSWORD") == null) {
            throw new IllegalStateException("Use tools/check-mysql.py to start an isolated test database");
        }
        int port = Integer.parseInt(System.getenv("D2FA_IT_PORT"));
        return new Settings.MySql("127.0.0.1", port, database, "d2fa_it",
                System.getenv("D2FA_IT_PASSWORD"), true, 2);
    }

    private SqlStorage start(String database) throws Exception {
        SqlStorage storage = new SqlStorage(settings(database), logger);
        instances.add(storage);
        await(storage.init());
        return storage;
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    @AfterEach
    void closePools() {
        instances.forEach(SqlStorage::close);
    }

    @Test
    void importsV3LinksAndBackupCodesOnceWithoutCarryingOverIpTrust(@TempDir Path dir) throws Exception {
        SqlStorage first = start("d2fav3");
        try (Connection c = first.dataSource().getConnection(); Statement sql = c.createStatement()) {
            sql.execute("CREATE TABLE `2fa` (player TEXT, discord VARCHAR(60), ip TEXT)");
            sql.execute("CREATE TABLE `2fa_backup` (player TEXT, codes VARCHAR(70))");
            sql.execute("INSERT INTO `2fa` VALUES ('Alex', '123456789012345678', '203.0.113.5')");
            sql.execute("INSERT INTO `2fa_backup` VALUES ('Alex', 'ABC123-XYZ456-')");
        }
        LegacyImporter importer = new LegacyImporter(first, dir.toFile(), first.dataSource(),
                name -> "Alex".equals(name) ? PLAYER : null, logger);
        assertEquals(new LegacyImporter.Result(true, "mysql", 1, 0), await(importer.runIfNeeded()));
        PlayerRecord imported = await(first.findByName("aLeX")).get();
        assertEquals(DISCORD, imported.discordId());
        assertNull(imported.ipHash());
        String hash = Hashing.hashBackupCode(first.serverSalt(), "ABC123");
        String remaining = Hashing.hashBackupCode(first.serverSalt(), "XYZ456");
        assertEquals(Arrays.asList(hash, remaining), imported.backupHashes());
        assertTrue(await(first.consumeBackupHash(PLAYER, hash)));
        first.close();

        SqlStorage restarted = start("d2fav3");
        try (Connection c = restarted.dataSource().getConnection(); Statement sql = c.createStatement();
             ResultSet rows = sql.executeQuery("SELECT ip, codes FROM `2fa` JOIN `2fa_backup` USING (player)")) {
            assertTrue(rows.next(), "Migration must retain the v3 tables");
            assertEquals("203.0.113.5", rows.getString("ip"));
            assertEquals("ABC123-XYZ456-", rows.getString("codes"));
        }
        assertFalse(await(new LegacyImporter(restarted, dir.toFile(), restarted.dataSource(),
                name -> PLAYER, logger).runIfNeeded()).ran());
        assertEquals(Collections.singletonList(remaining), await(restarted.load(PLAYER)).get().backupHashes());

        // A second server sees the retained v3 tables, but must never revive a deleted link or its spent codes.
        assertTrue(await(restarted.delete(PLAYER)));
        assertTrue(await(restarted.isEmpty()));
        SqlStorage other = start("d2fav3");
        LegacyImporter next = new LegacyImporter(other, dir.toFile(), other.dataSource(), name -> PLAYER, logger);
        assertFalse(await(next.runIfNeeded()).ran());
        assertFalse(await(other.load(PLAYER)).isPresent());
    }

    @Test
    void addsNewTablesToAnEarlyV4DatabaseAndRestoresInvitationsAfterRestart() throws Exception {
        Settings.MySql mysql = settings("d2fav4");
        try (Connection c = DriverManager.getConnection(SqlStorage.jdbcUrl(mysql) + "?useSSL=true",
                mysql.username(), mysql.password()); Statement sql = c.createStatement()) {
            sql.execute(SqlStorage.CREATE_META);
            sql.execute(SqlStorage.CREATE_PLAYERS);
            sql.execute(SqlStorage.CREATE_BACKUP);
            sql.execute("INSERT INTO d2fa_meta VALUES ('schema_version','1'),('salt','00112233445566778899aabbccddeeff')");
            sql.execute("INSERT INTO d2fa_players (uuid,name,name_key,discord_id) VALUES "
                    + "('00000000-0000-4000-8000-000000000001','Alex','alex','123456789012345678')");
        }
        SqlStorage first = start("d2fav4");
        assertEquals("00112233445566778899aabbccddeeff", first.serverSalt());
        PlayerRecord old = PlayerRecord.linked(PLAYER, "Alex", DISCORD);
        assertEquals(old, await(first.load(PLAYER)).get());
        MutableClock clock = new MutableClock();
        PlayerRecord upgraded = old.withDiscordSrvId("223456789012345678")
                .withLinkFacts(clock.millis(), "abcdef0123456789", "alex", "Alex's 🌍");
        await(first.save(upgraded));

        UUID target = UUID.randomUUID();
        LinkRequests before = requests(first, clock);
        LinkRequests.Request invite = before.createAdmin(target, "Ghost", Duration.ofHours(24));
        await(first.flush());
        first.close();

        SqlStorage restarted = start("d2fav4");
        assertEquals(Collections.singletonList(upgraded), await(restarted.findByDiscordId(DISCORD)));
        assertEquals(Collections.singletonList(upgraded), await(restarted.listLinked(0, 10)));
        List<StoredLinkCode> codes = await(restarted.loadLinkCodes());
        assertEquals(Collections.singletonList(new StoredLinkCode(target, "Ghost",
                LinkRequests.hashAdminCode(invite.code()), invite.expiresAtMillis())), codes);
        LinkRequests after = requests(restarted, clock);
        assertEquals(1, after.restoreAdmin(codes));
        LinkRequests.Result accepted = after.consume(LinkRequests.display(invite), DISCORD);
        assertEquals(LinkRequests.Status.OK, accepted.status());
        assertEquals(target, accepted.request().playerId());
        assertEquals(LinkRequests.Status.INVALID, after.consume(invite.code(), DISCORD).status());
        await(restarted.flush());
        assertTrue(await(restarted.loadLinkCodes()).isEmpty());
    }

    private static LinkRequests requests(SqlStorage storage, MutableClock clock) {
        LinkRequests requests = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
        requests.setStore(A7StorageTest.store(storage));
        return requests;
    }

    @Test
    void twoIndependentPoolsCanUseTheSameBackupCodeOnlyOnce() throws Exception {
        SqlStorage first = start("d2fafresh");
        SqlStorage second = start("d2fafresh");
        assertEquals(first.serverSalt(), second.serverSalt());
        String hash = Hashing.hashBackupCode(first.serverSalt(), "ABCDXEFGHJ");
        await(first.save(PlayerRecord.linked(PLAYER, "Alex", DISCORD)
                .withBackupHashes(Collections.singletonList(hash))));
        CompletableFuture<Boolean> a;
        CompletableFuture<Boolean> b;
        // Hold the row until both independent writer executors have received their requests.
        try (Connection c = first.dataSource().getConnection(); Statement sql = c.createStatement()) {
            c.setAutoCommit(false);
            try (ResultSet rows = sql.executeQuery("SELECT uuid FROM d2fa_players FOR UPDATE")) {
                assertTrue(rows.next());
                a = first.consumeBackupHash(PLAYER, hash);
                b = second.consumeBackupHash(PLAYER, hash);
            } finally {
                c.rollback();
            }
        }
        assertNotEquals(await(a), await(b), "Exactly one server must consume the code");
        assertTrue(await(first.load(PLAYER)).get().backupHashes().isEmpty());
        assertFalse(await(second.consumeBackupHash(PLAYER, hash)));
    }

    @Test
    void aFailedInsertRollsBackTheWholePlayerUpdate() throws Exception {
        SqlStorage storage = start("d2farollback");
        PlayerRecord original = PlayerRecord.linked(PLAYER, "Alex", DISCORD)
                .withLinkFacts(1000L, "abcdef0123456789", "alex", "alex")
                .withBackupHashes(Collections.singletonList(Hashing.hashBackupCode(storage.serverSalt(), "ABC123")));
        await(storage.save(original));
        try (Connection c = storage.dataSource().getConnection(); Statement sql = c.createStatement()) {
            sql.execute("CREATE TRIGGER reject_backup BEFORE INSERT ON d2fa_backup_codes FOR EACH ROW "
                    + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'test rollback'");
        }
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> await(storage.update(PLAYER, null, r -> r.withLastName("Renamed"))));
        assertTrue(failure.getCause() instanceof StorageException);
        assertEquals(original, await(storage.load(PLAYER)).get());
    }
}
