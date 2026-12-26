package io.github.eylexlive.discord2fa.testing;

import io.github.eylexlive.discord2fa.core.Java8;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.DeliveryResult;
import io.github.eylexlive.discord2fa.discord.GatewayListener;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import io.github.eylexlive.discord2fa.storage.StorageException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shared fixtures behave as their contracts say (other packages rely on them). */
class FixturesTest {

    private static final String DISCORD = "123456789012345678";

    @Test
    void hangingStorageHoldsFuturesUntilReleased() throws Exception {
        InMemoryStorage storage = new InMemoryStorage();
        storage.init().join();
        UUID id = UUID.randomUUID();
        storage.setHanging(true);
        CompletableFuture<Optional<PlayerRecord>> load = storage.load(id);
        assertThrows(TimeoutException.class, () -> load.get(50, TimeUnit.MILLISECONDS));
        assertEquals(1, storage.hangingCount());
        storage.setHanging(false);
        storage.save(PlayerRecord.linked(id, "Steve", DISCORD)).join();
        assertEquals(1, storage.releaseHanging());
        assertTrue(load.isDone());
        assertTrue(load.get().isPresent(), "evaluated at release time");

        storage.setHanging(true);
        CompletableFuture<Optional<PlayerRecord>> failing = storage.load(id);
        storage.setFailing(true);
        storage.releaseHanging();
        ExecutionException e = assertThrows(ExecutionException.class, failing::get);
        assertInstanceOf(StorageException.class, e.getCause());
    }

    @Test
    void importLinksNeverOverwritesALink() {
        InMemoryStorage storage = new InMemoryStorage();
        UUID linked = UUID.randomUUID();
        UUID unlinked = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        storage.save(PlayerRecord.linked(linked, "A", "876543210987654321")).join();
        storage.save(PlayerRecord.empty(unlinked, "B").withBackupHashes(Java8.listOf("h"))).join();
        int written = storage.importLinks(Java8.listOf(PlayerRecord.linked(linked, "A", DISCORD),
                PlayerRecord.linked(unlinked, "B", DISCORD), PlayerRecord.linked(fresh, "C", DISCORD))).join();
        assertEquals(2, written);
        assertEquals("876543210987654321", storage.peek(linked).get().discordId());
        assertEquals(DISCORD, storage.peek(unlinked).get().discordId());
        assertEquals(Java8.listOf("h"), storage.peek(unlinked).get().backupHashes());
        assertEquals(DISCORD, storage.peek(fresh).get().discordId());
    }

    @Test
    void resolveDuringInFlightSendLeavesNoLiveButtons() {
        FakeGateway gateway = new FakeGateway();
        gateway.setDeferredSends(true);
        CompletableFuture<DeliveryResult> send = gateway.sendApprovalRequest(DISCORD, "s1", "t", "a", "d");
        assertFalse(send.isDone());
        gateway.resolveRequest("s1", "cancelled");
        assertTrue(gateway.hasTombstone("s1"));
        assertEquals(1, gateway.completePendingSends());
        assertEquals(DeliveryResult.SENT, send.join());
        assertFalse(gateway.isTracked("s1"));
        assertEquals("cancelled", gateway.calls(FakeGateway.Kind.RESOLVE).get(0).text());

        CompletableFuture<DeliveryResult> other = gateway.sendCode(DISCORD, "s2", "t");
        gateway.completePendingSends();
        assertEquals(DeliveryResult.SENT, other.join());
        assertTrue(gateway.isTracked("s2"));
    }

    @Test
    void rejectedClickKeepsTrackingAcceptedForgets() {
        FakeGateway gateway = new FakeGateway();
        gateway.setListener(new GatewayListener() {
            @Override
            public ButtonResponse onButton(ButtonIds.Action action, String sessionId, String clicker) {
                if ("boom".equals(clicker)) {
                    throw new IllegalStateException("x");
                }
                return DISCORD.equals(clicker) ? ButtonResponse.accepted("ok") : ButtonResponse.rejected("no");
            }

            @Override
            public CompletableFuture<String> onLinkCommand(String code, String id, String name) {
                return CompletableFuture.completedFuture("x");
            }
        });
        gateway.sendApprovalRequest(DISCORD, "s1", "t", "a", "d");
        assertFalse(gateway.click(ButtonIds.Action.APPROVE, "s1", "999999999999999999").accepted());
        assertTrue(gateway.isTracked("s1"));
        assertFalse(gateway.click(ButtonIds.Action.APPROVE, "s1", "boom").accepted());
        assertTrue(gateway.isTracked("s1"));
        assertTrue(gateway.click(ButtonIds.Action.APPROVE, "s1", DISCORD).accepted());
        assertFalse(gateway.isTracked("s1"));
    }
}
