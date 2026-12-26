package io.github.eylexlive.discord2fa.hook;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Bedrock detection (spec A3.5, hardening): Floodgate API when present, UUID prefix otherwise, never throws. */
class FloodgateHookTest {

    private static final UUID BEDROCK = new UUID(0L, 0x0009_0000_1234_5678L);
    private static final UUID JAVA_ONLINE = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
    private static final UUID JAVA_OFFLINE = UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes());
    private final Logger logger = Logger.getAnonymousLogger();

    @Test
    void withoutFloodgateTheUuidPrefixDecides() {
        AtomicInteger created = new AtomicInteger();
        FloodgateHook hook = new FloodgateHook(() -> false, () -> {
            created.incrementAndGet();
            throw new AssertionError("never loaded without the plugin");
        }, logger);
        assertTrue(hook.isBedrock(BEDROCK));
        assertFalse(hook.isBedrock(JAVA_ONLINE));
        assertFalse(hook.isBedrock(JAVA_OFFLINE), "offline-mode v3 UUIDs have version bits in the high half");
        assertFalse(hook.isBedrock(null));
        assertFalse(hook.apiAvailable());
        assertEquals(0, created.get(), "Floodgate classes are never touched without the plugin");
    }

    @Test
    void theApiIsUsedWhenFloodgateIsEnabled() {
        // FloodgateApi itself cannot be mocked on the test class path (its signatures need Floodgate's excluded
        // transitive jars), so the seam takes isFloodgatePlayer as a predicate
        UUID linkedBedrock = UUID.fromString("11111111-2222-3333-4444-555555555555");
        FloodgateHook hook = new FloodgateHook(() -> true, () -> linkedBedrock::equals, logger);
        assertTrue(hook.isBedrock(linkedBedrock), "a linked Bedrock player with a Java UUID is recognised");
        assertFalse(hook.isBedrock(BEDROCK), "the API answer wins over the prefix");
        assertTrue(hook.apiAvailable());
    }

    @Test
    void aBrokenApiFallsBackToThePrefixAndNeverThrows() {
        AtomicBoolean enabled = new AtomicBoolean(true);
        FloodgateHook missingClass = new FloodgateHook(enabled::get, () -> {
            throw new NoClassDefFoundError("org/geysermc/floodgate/api/FloodgateApi");
        }, logger);
        assertTrue(missingClass.isBedrock(BEDROCK));
        assertFalse(missingClass.isBedrock(JAVA_ONLINE));

        FloodgateHook throwing = new FloodgateHook(enabled::get, () -> uuid -> {
            throw new IllegalStateException("not ready");
        }, logger);
        assertFalse(throwing.isBedrock(JAVA_ONLINE));
        assertTrue(throwing.isBedrock(BEDROCK));

        FloodgateHook notCreatedYet = new FloodgateHook(enabled::get, () -> null, logger);
        assertTrue(notCreatedYet.isBedrock(BEDROCK));
        assertFalse(notCreatedYet.apiAvailable());
    }

    @Test
    void pluginNamesCoverTheDocumentedName() {
        assertEquals("floodgate", FloodgateHook.pluginNames()[0]);
    }
}
