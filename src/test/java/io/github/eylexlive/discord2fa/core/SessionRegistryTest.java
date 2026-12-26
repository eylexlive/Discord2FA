package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.core.AuthSession.Kind;
import io.github.eylexlive.discord2fa.core.AuthSession.Resolution;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionRegistryTest {

    private final SessionRegistry registry = new SessionRegistry();
    private final UUID player = UUID.randomUUID();

    private AuthSession session(String id, Kind kind, UUID who) {
        AuthSession.Builder b = AuthSession.builder(id, kind, who, "Steve").window(0, 60_000);
        if (kind == Kind.CHALLENGE || kind == Kind.UNLINK_CONFIRM) {
            b.discordId("123456789012345678");
        }
        return b.build();
    }

    @Test
    void registerAndLookUpBothWays() {
        AuthSession s = session("a", Kind.CHALLENGE, player);
        assertFalse(registry.register(s).isPresent());
        assertSame(s, registry.byPlayer(player).get());
        assertSame(s, registry.byId("a").get());
        assertTrue(registry.isHeld(player));
        assertTrue(registry.isHeldAs(player, Kind.CHALLENGE));
        assertEquals(1, registry.size());
    }

    @Test
    void replacingCancelsPrevious() {
        AuthSession old = session("a", Kind.CHALLENGE, player);
        AuthSession fresh = session("b", Kind.CHALLENGE, player);
        registry.register(old);
        assertSame(old, registry.register(fresh).get());
        assertEquals(Resolution.CANCELLED, old.resolution().get());
        assertFalse(registry.byId("a").isPresent());
        assertSame(fresh, registry.byPlayer(player).get());
    }

    @Test
    void staleRemoveDoesNotRemoveNewerSession() {
        AuthSession old = session("a", Kind.CHALLENGE, player);
        AuthSession fresh = session("b", Kind.CHALLENGE, player);
        registry.register(old);
        registry.register(fresh);
        assertFalse(registry.remove(old));
        assertTrue(registry.isHeld(player));
        assertTrue(registry.remove(fresh));
        assertFalse(registry.isHeld(player));
        assertFalse(registry.byId("b").isPresent());
    }

    @Test
    void resolvedButNotRemovedStillHolds() {
        AuthSession s = session("a", Kind.CHALLENGE, player);
        registry.register(s);
        s.resolve(Resolution.APPROVED);
        assertTrue(registry.isHeld(player), "held until the server thread removes it");
    }

    @Test
    void unlinkConfirmDoesNotHold() {
        registry.register(session("u", Kind.UNLINK_CONFIRM, player));
        assertFalse(registry.isHeld(player));
        assertTrue(registry.isHeldAs(player, Kind.UNLINK_CONFIRM));
    }

    @Test
    void duplicateIdForOtherPlayerRejected() {
        registry.register(session("same", Kind.CHALLENGE, player));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(session("same", Kind.CHALLENGE, UUID.randomUUID())));
    }

    @Test
    void removePlayerAndClear() {
        AuthSession s = session("a", Kind.LINK_REQUIRED, player);
        registry.register(s);
        assertSame(s, registry.removePlayer(player).get());
        assertTrue(s.isPending());
        AuthSession t = session("b", Kind.CHALLENGE, player);
        registry.register(t);
        assertEquals(1, registry.clear().size());
        assertEquals(Resolution.CANCELLED, t.resolution().get());
        assertEquals(0, registry.size());
        assertFalse(registry.isHeld(null));
    }

    @Test
    void nonHoldingSessionNeverReplacesAHoldingOne() {
        AuthSession held = session("h", Kind.CHALLENGE, player);
        registry.register(held);
        assertThrows(IllegalStateException.class, () -> registry.register(session("u", Kind.UNLINK_CONFIRM, player)));
        assertSame(held, registry.byPlayer(player).get());
        assertTrue(held.isPending());
        held.resolve(Resolution.APPROVED);
        assertThrows(IllegalStateException.class, () -> registry.register(session("u2", Kind.UNLINK_CONFIRM, player)),
                "resolved but not removed still holds");
        registry.remove(held);
        registry.register(session("u3", Kind.UNLINK_CONFIRM, player));
        assertFalse(registry.isHeld(player));
    }

    @Test
    void awaitingLoginPluginHoldsAndIsReplacedAtomically() {
        AuthSession awaiting = session("w", Kind.AWAITING_LOGIN_PLUGIN, player);
        registry.register(awaiting);
        assertTrue(registry.isHeld(player));
        AuthSession challenge = session("c", Kind.CHALLENGE, player);
        registry.register(challenge);
        assertTrue(registry.isHeldAs(player, Kind.CHALLENGE));
        assertEquals(Resolution.CANCELLED, awaiting.resolution().get());
        assertFalse(registry.byId("w").isPresent());
    }
}
