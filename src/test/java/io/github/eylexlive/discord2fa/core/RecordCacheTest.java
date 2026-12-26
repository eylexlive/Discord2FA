package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecordCacheTest {

    private final MutableClock clock = new MutableClock();
    private final RecordCache cache = new RecordCache(clock);
    private final UUID id = UUID.randomUUID();

    @Test
    void ownLinkWinsOverExternal() {
        cache.put(id, PlayerRecord.linked(id, "Steve", "111111111111111111"), "222222222222222222");
        RecordCache.Entry e = cache.get(id).get();
        assertEquals("111111111111111111", e.effectiveDiscordId());
        assertEquals(RecordCache.LinkSource.STORAGE, e.linkSource());
    }

    @Test
    void externalLinkUsedWhenNoOwnLink() {
        cache.put(id, null, "222222222222222222");
        RecordCache.Entry e = cache.get(id).get();
        assertTrue(e.isLinked());
        assertEquals(RecordCache.LinkSource.EXTERNAL, e.linkSource());
        assertFalse(cache.record(id).isPresent());
    }

    @Test
    void notLinked() {
        cache.put(id, PlayerRecord.empty(id, "Steve"), null);
        assertFalse(cache.get(id).get().isLinked());
        assertEquals(RecordCache.LinkSource.NONE, cache.get(id).get().linkSource());
        assertNull(cache.get(id).get().effectiveDiscordId());
    }

    @Test
    void updateRecordOnlyForPresentEntries() {
        assertFalse(cache.updateRecord(id, PlayerRecord.empty(id, "x")).isPresent());
        assertFalse(cache.isLoaded(id));
        cache.put(id, null, "222222222222222222");
        cache.updateRecord(id, PlayerRecord.linked(id, "Steve", "111111111111111111"));
        RecordCache.Entry e = cache.get(id).get();
        assertEquals("222222222222222222", e.externalDiscordId());
        assertEquals("111111111111111111", e.effectiveDiscordId());
    }

    @Test
    void purgeKeepsOnlinePlayers() {
        UUID online = UUID.randomUUID();
        cache.put(id, null, null);
        cache.put(online, null, null);
        clock.advance(Duration.ofMinutes(3));
        UUID recent = UUID.randomUUID();
        cache.put(recent, null, null);
        assertEquals(1, cache.purgeOlderThan(Duration.ofMinutes(2), u -> u.equals(online)));
        assertFalse(cache.isLoaded(id));
        assertTrue(cache.isLoaded(online));
        assertTrue(cache.isLoaded(recent));
        assertTrue(cache.remove(online).isPresent());
        cache.clear();
        assertEquals(0, cache.size());
    }

    @Test
    void quitOfOldConnectionKeepsTheNewConnectionsEntry() {
        RecordCache.Entry old = cache.put(id, PlayerRecord.linked(id, "Steve", "111111111111111111"), null);
        RecordCache.Entry fresh = cache.put(id, PlayerRecord.linked(id, "Steve", "111111111111111111"), null);
        assertTrue(fresh.token() != old.token());
        assertFalse(cache.remove(id, old.token()), "old connection's quit must not delete the new entry");
        assertTrue(cache.isLoaded(id));
        assertTrue(cache.remove(id, fresh.token()));
        assertFalse(cache.isLoaded(id));
        assertFalse(cache.remove(null, 1L));
    }

    @Test
    void tokenSurvivesUpdateRecord() {
        RecordCache.Entry e = cache.put(id, PlayerRecord.empty(id, "Steve"), null);
        cache.updateRecord(id, PlayerRecord.linked(id, "Steve", "111111111111111111"));
        assertEquals(e.token(), cache.get(id).get().token());
        assertTrue(cache.remove(id, e.token()), "quit after a mirrored write still removes the entry");
    }

    @Test
    void failedOpenIsExplicitAndNotLinked() {
        RecordCache.Entry e = cache.putFailedOpen(id);
        assertTrue(e.failedOpen());
        assertFalse(e.isLinked());
        assertNull(e.record());
        assertFalse(cache.put(id, null, null).failedOpen());
        cache.putFailedOpen(id);
        cache.updateRecord(id, PlayerRecord.linked(id, "Steve", "111111111111111111"));
        RecordCache.Entry known = cache.get(id).get();
        assertFalse(known.failedOpen(), "a mirrored storage result makes the record known");
        assertTrue(known.isLinked());
        RecordCache.Entry forced = new RecordCache.Entry(id, PlayerRecord.empty(id, "x"), "222222222222222222", 0L, 9L, true);
        assertNull(forced.record());
        assertNull(forced.externalDiscordId());
    }
}
