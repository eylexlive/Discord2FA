package io.github.eylexlive.discord2fa.storage;

import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.CodeGenerator;
import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.core.LinkRequests;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A7 storage: the optional per-player facts and the administrators' link codes, YAML and MySQL; old data loads; a
 * link code survives a simulated restart (persisted as a hash only) and still links.
 */
class A7StorageTest {

    static final UUID A = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final String ID = "123456789012345678";

    @TempDir
    Path dir;

    static Logger logger() {
        Logger l = Logger.getAnonymousLogger();
        l.setUseParentHandlers(false);
        return l;
    }

    static PlayerRecord withFacts() {
        return PlayerRecord.linked(A, "Alice", ID).withLinkFacts(1_700_000_000_000L, "abcdef0123456789", "alice",
                "alice").withExtra(PlayerRecord.EXTRA_DISCORDSRV_MISSES, "1");
    }

    @Test
    void yamlKeepsTheFactsAndTheCodesAcrossARestartAndStoresOnlyTheHash() throws Exception {
        File file = dir.resolve("data.yml").toFile();
        YamlStorage s = new YamlStorage(file, logger());
        s.init().get(5, TimeUnit.SECONDS);
        s.save(withFacts()).get(5, TimeUnit.SECONDS);

        MutableClock clock = new MutableClock();
        LinkRequests before = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
        before.setStore(store(s));
        UUID target = UUID.randomUUID();
        LinkRequests.Request code = before.createAdmin(target, "Ghost", Duration.ofHours(24));
        s.flush().get(5, TimeUnit.SECONDS);
        s.close();
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        assertFalse(text.contains(code.code()), "never the code itself");
        assertTrue(text.contains(LinkRequests.hashAdminCode(code.code())));

        YamlStorage again = new YamlStorage(file, logger());
        again.init().get(5, TimeUnit.SECONDS);
        assertEquals(withFacts(), again.load(A).get().get(), "facts round-trip");
        LinkRequests after = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
        after.setStore(store(again));
        assertEquals(1, after.restoreAdmin(again.loadLinkCodes().get()));
        assertTrue(after.pendingAdminFor(target).isPresent(), "listed again after the restart");
        LinkRequests.Result r = after.consume(LinkRequests.display(code).toLowerCase(), ID);
        assertEquals(LinkRequests.Status.OK, r.status(), "the code still links after the restart");
        assertEquals(target, r.request().playerId());
        again.flush().get(5, TimeUnit.SECONDS);
        assertTrue(again.loadLinkCodes().get().isEmpty(), "used once: gone from storage too");
        assertTrue(again.isEmpty().get() == false, "a player record exists");
        again.close();
    }

    @Test
    void anExpiredStoredCodeIsDroppedAtStartAndCodesNeverCountAsPlayerData() throws Exception {
        File file = dir.resolve("data.yml").toFile();
        YamlStorage s = new YamlStorage(file, logger());
        s.init().get(5, TimeUnit.SECONDS);
        UUID target = UUID.randomUUID();
        s.saveLinkCode(new StoredLinkCode(target, "Ghost", LinkRequests.hashAdminCode("ACDEFHJK"), 1000L))
                .get(5, TimeUnit.SECONDS);
        assertTrue(s.isEmpty().get(), "the v3 import still sees an empty store");
        MutableClock clock = new MutableClock(5000L);
        LinkRequests links = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
        links.setStore(store(s));
        assertEquals(0, links.restoreAdmin(s.loadLinkCodes().get()));
        s.flush().get(5, TimeUnit.SECONDS);
        assertTrue(s.loadLinkCodes().get().isEmpty(), "removed from storage");
        s.close();
    }

    @Test
    void anOlderYamlFileWithoutTheNewSectionsLoads() throws Exception {
        File file = dir.resolve("data.yml").toFile();
        String old = "meta:\n  version: 4\n  salt: 00112233445566778899aabbccddeeff\n  records: 1\nplayers:\n  "
                + A + ":\n    name: Alice\n    discord: '" + ID + "'\n";
        Files.write(file.toPath(), old.getBytes(StandardCharsets.UTF_8));
        YamlStorage s = new YamlStorage(file, logger());
        s.init().get(5, TimeUnit.SECONDS);
        PlayerRecord r = s.load(A).get().get();
        assertEquals(ID, r.discordId());
        assertTrue(r.extras().isEmpty());
        assertEquals(0L, r.linkedAt());
        assertNull(r.linkRef());
        assertTrue(s.loadLinkCodes().get().isEmpty());
        s.close();
    }

    @Test
    void mysqlKeepsTheFactsAndTheCodesInTheirOwnTables() throws Exception {
        FakeMySql db = new FakeMySql();
        SqlStorage s = new SqlStorage(new Settings.MySql("db", 3306, "mc", "u", "p", false, 4), logger(), c -> db);
        s.init().get(5, TimeUnit.SECONDS);
        s.save(withFacts()).get(5, TimeUnit.SECONDS);
        assertEquals(withFacts(), s.load(A).get().get());
        assertEquals(5, db.extra.get(A.toString()).size()); // linked-at, link-ref, discord-name, notice, misses
        UUID target = UUID.randomUUID();
        StoredLinkCode code = new StoredLinkCode(target, "Ghost", "ab12", 99L);
        s.saveLinkCode(code).get(5, TimeUnit.SECONDS);
        s.saveLinkCode(new StoredLinkCode(target, "Ghost", "cd34", 100L)).get(5, TimeUnit.SECONDS);
        List<StoredLinkCode> all = s.loadLinkCodes().get();
        assertEquals(1, all.size(), "one per player: replaced");
        assertEquals("cd34", all.get(0).codeHash());
        s.deleteLinkCode(target).get(5, TimeUnit.SECONDS);
        assertTrue(s.loadLinkCodes().get().isEmpty());
        // a link change drops the facts of the old link; the row set follows
        s.update(A, null, r -> r.withDiscordId("223456789012345678")).get(5, TimeUnit.SECONDS);
        PlayerRecord after = s.load(A).get().get();
        assertNull(after.linkRef());
        assertNull(after.discordName());
        assertEquals(1, after.discordSrvMisses(), "not a fact of the link");
        assertEquals(1, db.extra.get(A.toString()).size());
        s.delete(A).get(5, TimeUnit.SECONDS);
        assertFalse(db.extra.containsKey(A.toString()), "deleted with the player");
        s.close();
    }

    @Test
    void unlinkingDropsTheLinkFactsAndKeepsTheRest() {
        PlayerRecord r = withFacts().unlinked();
        assertNull(r.linkRef());
        assertNull(r.pendingNotice());
        assertEquals(0L, r.linkedAt());
        assertEquals(1, r.discordSrvMisses());
        PlayerRecord same = withFacts().withDiscordId(ID);
        assertEquals("abcdef0123456789", same.linkRef(), "re-linking the same id keeps them");
        assertEquals(Java8.listOf(), PlayerRecord.empty(A, "x").withExtra("BAD KEY", "v").extras().keySet()
                .stream().collect(java.util.stream.Collectors.toList()), "invalid keys are never stored");
    }

    static LinkRequests.Store store(Storage s) {
        return new LinkRequests.Store() {
            @Override
            public void saved(LinkRequests.Request r) {
                s.saveLinkCode(new StoredLinkCode(r.playerId(), r.playerName(), r.codeHash(), r.expiresAtMillis()));
            }

            @Override
            public void removed(UUID playerId) {
                s.deleteLinkCode(playerId);
            }
        };
    }
}
