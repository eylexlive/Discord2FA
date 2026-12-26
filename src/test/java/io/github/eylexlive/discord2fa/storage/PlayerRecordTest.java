package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.Hashing;
import io.github.eylexlive.discord2fa.testing.InMemoryStorage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerRecordTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String DISCORD = "123456789012345678";
    private static final long WINDOW = 30 * 60_000L;

    @Test
    void compactConstructorNormalises() {
        PlayerRecord r = new PlayerRecord(ID, null, " ", "", 99L, null, -3, 5L);
        assertEquals("", r.lastName());
        assertNull(r.discordId());
        assertNull(r.ipHash());
        assertEquals(0L, r.ipTrustedUntil());
        assertTrue(r.backupHashes().isEmpty());
        assertEquals(0, r.failedAttempts());
        assertEquals(0L, r.failedWindowStart());
        assertFalse(r.hasData());
        assertThrows(NullPointerException.class, () -> PlayerRecord.empty(null, "x"));
    }

    @Test
    void backupListIsImmutableCopy() {
        List<String> src = new ArrayList<>(Java8.listOf("a"));
        PlayerRecord r = PlayerRecord.linked(ID, "Steve", DISCORD).withBackupHashes(src);
        src.add("b");
        assertEquals(Java8.listOf("a"), r.backupHashes());
        assertThrows(UnsupportedOperationException.class, () -> r.backupHashes().add("c"));
        assertEquals(Java8.listOf(), r.withoutBackupHash("a").backupHashes());
    }

    @Test
    void trustedIpExpiresAndIsConstantTimeCompared() {
        String h = Hashing.hashIp("salt", "203.0.113.7");
        PlayerRecord r = PlayerRecord.linked(ID, "Steve", DISCORD).withTrustedIp(h, 1000L);
        assertTrue(r.isIpTrusted(h, 999L));
        assertFalse(r.isIpTrusted(h, 1000L));
        assertFalse(r.isIpTrusted(Hashing.hashIp("salt", "203.0.113.8"), 1L));
        assertFalse(r.withoutTrustedIp().isIpTrusted(h, 1L));
    }

    @Test
    void changingDiscordIdDropsTrustedIp() {
        PlayerRecord r = PlayerRecord.linked(ID, "Steve", DISCORD).withTrustedIp("h", 1000L)
                .withBackupHashes(Java8.listOf("b"));
        assertEquals("h", r.withDiscordId(DISCORD).ipHash());
        assertEquals(Java8.listOf("b"), r.withDiscordId(DISCORD).backupHashes());
        PlayerRecord changed = r.withDiscordId("876543210987654321");
        assertNull(changed.ipHash());
        assertTrue(changed.backupHashes().isEmpty(), "codes of the previous Discord account must not survive");
        PlayerRecord firstLink = PlayerRecord.empty(ID, "Steve").withBackupHashes(Java8.listOf("b")).withDiscordId(DISCORD);
        assertEquals(Java8.listOf("b"), firstLink.backupHashes(), "a first link keeps existing codes");
        PlayerRecord unlinked = r.unlinked();
        assertFalse(unlinked.isLinked());
        assertNull(unlinked.ipHash());
        assertTrue(unlinked.backupHashes().isEmpty());
    }

    @Test
    void attemptWindow() {
        PlayerRecord r = PlayerRecord.linked(ID, "Steve", DISCORD);
        r = r.withFailedAttempt(1000L, WINDOW).withFailedAttempt(2000L, WINDOW);
        assertEquals(2, r.attemptsInWindow(3000L, WINDOW));
        assertEquals(1000L, r.failedWindowStart());
        assertEquals(0, r.attemptsInWindow(1000L + WINDOW, WINDOW));
        PlayerRecord later = r.withFailedAttempt(1000L + WINDOW, WINDOW);
        assertEquals(1, later.failedAttempts());
        assertEquals(1000L + WINDOW, later.failedWindowStart());
        assertEquals(0, r.withAttemptsReset().failedAttempts());
        assertTrue(PlayerRecord.empty(ID, "x").withFailedAttempt(1L, WINDOW).hasData());
    }

    @Test
    void toStringHasNoSecrets() {
        PlayerRecord r = PlayerRecord.linked(ID, "Steve", DISCORD).withTrustedIp("iphash", 5L)
                .withBackupHashes(Java8.listOf("bh"));
        String s = r.toString();
        assertFalse(s.contains("iphash"));
        assertFalse(s.contains("bh,"));
    }

    @Test
    void consumeBackupHashDefaultMethodIsSingleUse() throws Exception {
        InMemoryStorage storage = new InMemoryStorage();
        storage.init().join();
        String h = Hashing.hashBackupCode("ABCDE23456");
        storage.save(PlayerRecord.linked(ID, "Steve", DISCORD).withBackupHashes(Java8.listOf(h, "other"))).join();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<CompletableFuture<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            results.add(CompletableFuture.supplyAsync(() -> storage.consumeBackupHash(ID, h).join(), pool));
        }
        long trues = results.stream().filter(CompletableFuture::join).count();
        pool.shutdownNow();
        assertEquals(1, trues);
        assertEquals(Java8.listOf("other"), storage.peek(ID).get().backupHashes());
        assertFalse(storage.consumeBackupHash(UUID.randomUUID(), h).join());
        assertTrue(storage.peek(ID).isPresent());
    }

    @Test
    void invalidateTrustedIpDefaultMethod() {
        InMemoryStorage storage = new InMemoryStorage();
        storage.save(PlayerRecord.linked(ID, "Steve", DISCORD).withTrustedIp("h", Long.MAX_VALUE)).join();
        int before = storage.writes();
        assertNull(storage.invalidateTrustedIp(ID).join().get().ipHash());
        storage.invalidateTrustedIp(ID).join();
        assertEquals(before + 1, storage.writes(), "second call is a no-op");
    }

    // ------------------------------------------------------------------ A5.1.1: account behind the login

    private static final String OTHER = "223456789012345678";

    @Test
    void firstDiscordSrvSightingKeepsTrustAndCodes() {
        PlayerRecord r = PlayerRecord.empty(ID, "Carol").withTrustedIp("h", Long.MAX_VALUE)
                .withBackupHashes(Java8.listOf("a")).withDiscordSrvId(DISCORD);
        assertEquals(DISCORD, r.discordSrvId());
        assertEquals("h", r.ipHash());
        assertEquals(Java8.listOf("a"), r.backupHashes());
        assertTrue(r.withDiscordSrvId(DISCORD) == r, "same id: no change");
    }

    @Test
    void changedOrRemovedDiscordSrvLinkClearsTrustAndCodes() {
        PlayerRecord seen = PlayerRecord.empty(ID, "Carol").withDiscordSrvId(DISCORD)
                .withTrustedIp("h", Long.MAX_VALUE).withBackupHashes(Java8.listOf("a"));
        PlayerRecord moved = seen.withDiscordSrvId(OTHER);
        assertEquals(OTHER, moved.discordSrvId());
        assertNull(moved.ipHash());
        assertTrue(moved.backupHashes().isEmpty());
        PlayerRecord removed = seen.withDiscordSrvId(null);
        assertNull(removed.discordSrvId());
        assertNull(removed.ipHash());
        assertTrue(removed.backupHashes().isEmpty());
        assertFalse(removed.hasData());
    }

    @Test
    void ownLinkReplacingADifferentDiscordSrvAccountClearsCodes() {
        PlayerRecord seen = PlayerRecord.empty(ID, "Carol").withDiscordSrvId(DISCORD)
                .withBackupHashes(Java8.listOf("a"));
        assertTrue(seen.withDiscordId(OTHER).backupHashes().isEmpty(), "another account: codes go");
        assertEquals(Java8.listOf("a"), seen.withDiscordId(DISCORD).backupHashes(), "same account: codes stay");
        assertEquals(DISCORD, seen.withDiscordId(OTHER).unlinked().discordSrvId(), "the DiscordSRV fact stays");
        // every copy keeps the fact
        assertEquals(DISCORD, seen.withFailedAttempt(1L, WINDOW).withAttemptsReset().withLastName("C")
                .withoutTrustedIp().withTrustedIp("x", 5L).discordSrvId());
    }
}
