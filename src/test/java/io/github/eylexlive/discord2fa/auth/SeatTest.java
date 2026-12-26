package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.config.Settings;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Package C: {@link Seat} against a fake {@code Platform}. */
class SeatTest {

    private final AuthHarness h = new AuthHarness();
    private final Seat seat = h.seat;
    private final TestPlayer p = h.player("Steve");

    @Test
    void sitSpawnsAndMountsOnceThenIsIdempotent() {
        seat.sit(p.player);
        assertEquals(1, h.platform.spawned.size());
        assertTrue(seat.isSeated(p.player));
        seat.sit(p.player);
        seat.sit(p.player);
        assertEquals(1, h.platform.spawned.size(), "never duplicated");
        assertEquals(1, seat.trackedCount());
    }

    @Test
    void freezeStyleSpawnsNothing() {
        h.spec.holdStyle = Settings.HoldStyle.FREEZE;
        h.apply();
        seat.sit(p.player);
        assertTrue(h.platform.spawned.isEmpty());
        assertFalse(seat.hasStand(p.player));
    }

    @Test
    void dismountedPlayerIsRemountedOnTheSameStandAndAGoneStandIsReplaced() {
        seat.sit(p.player);
        ArmorStand first = h.platform.spawned.get(0);
        h.platform.dropPassenger(first);
        assertFalse(seat.isSeated(p.player));
        seat.sit(p.player);
        assertTrue(seat.isSeated(p.player));
        assertEquals(1, h.platform.spawned.size(), "re-mounted");

        h.platform.valid.remove(first); // chunk unloaded / removed by another plugin
        seat.sit(p.player);
        assertEquals(2, h.platform.spawned.size(), "replaced");
        assertNotSame(first, h.platform.vehicleOf(p.player));
        assertEquals(1, seat.trackedCount());
    }

    @Test
    void standUntagsBeforeEjectAndIsIdempotent() {
        seat.sit(p.player);
        Entity stand = h.platform.vehicleOf(p.player);
        h.platform.log.clear();
        seat.stand(p.player);
        assertEquals(Arrays.asList("untag", "eject", "remove"), h.platform.log);
        assertFalse(seat.isSeat(stand));
        assertNull(h.platform.vehicleOf(p.player));
        seat.stand(p.player);
        assertEquals(3, h.platform.log.size(), "second stand does nothing");
    }

    @Test
    void anOlderConnectionCannotStandUpTheNewOne() {
        TestPlayer newer = h.samePlayerAgain(p);
        seat.sit(newer.player);
        seat.stand(p.player); // old connection's quit
        assertTrue(seat.isSeated(newer.player));
    }

    @Test
    void newConnectionReplacesTheOldConnectionsStand() {
        seat.sit(p.player);
        Entity old = h.platform.vehicleOf(p.player);
        TestPlayer newer = h.samePlayerAgain(p);
        seat.sit(newer.player);
        assertFalse(h.platform.valid.contains(old), "old stand removed");
        assertTrue(seat.isSeated(newer.player));
    }

    @Test
    void failedSpawnOrMountLeavesNothingAndLogsFine() {
        h.platform.spawnFails = true;
        seat.sit(p.player);
        assertFalse(seat.hasStand(p.player));
        assertTrue(h.logged(Level.FINE, "freeze only"));

        h.platform.spawnFails = false;
        h.platform.mountFails = true;
        seat.sit(p.player);
        assertFalse(seat.hasStand(p.player));
        assertTrue(h.platform.valid.isEmpty(), "half-made stand removed");
    }

    @Test
    void noSeatForDeadSleepingOrSpectatingPlayers() {
        when(p.player.isDead()).thenReturn(true);
        seat.sit(p.player);
        when(p.player.isDead()).thenReturn(false);
        when(p.player.isSleeping()).thenReturn(true);
        seat.sit(p.player);
        when(p.player.isSleeping()).thenReturn(false);
        when(p.player.getGameMode()).thenReturn(GameMode.SPECTATOR);
        seat.sit(p.player);
        assertTrue(h.platform.spawned.isEmpty());
    }

    @Test
    void foreignVehicleIsLeftBeforeSitting() {
        Entity boat = mock(Entity.class);
        p.foreignVehicle.set(boat);
        seat.sit(p.player);
        assertNull(p.foreignVehicle.get());
        assertTrue(seat.isSeated(p.player));
    }

    @Test
    void exceptionsNeverEscape() {
        when(p.player.getLocation()).thenThrow(new IllegalStateException("boom"));
        seat.sit(p.player);
        assertFalse(seat.hasStand(p.player));
    }

    @Test
    void removeAllTaggedForgetsAndRemovesEverything() {
        seat.sit(p.player);
        TestPlayer other = h.player("Alex");
        seat.sit(other.player);
        assertEquals(2, seat.removeAllTagged(mock(Server.class)));
        assertEquals(0, seat.trackedCount());
        assertTrue(h.platform.valid.isEmpty());
        assertSame(null, h.platform.vehicleOf(p.player));
    }

    /** FIX threading-untracked-seat-left-behind: a leftover tagged stand under the player is removed, not left. */
    @Test
    void aLeftoverSeatUnderThePlayerIsRemovedNotLeftInTheWorld() {
        ArmorStand leftover = h.platform.spawnSeat(null); // restored with the player data after a crash
        h.platform.mount(leftover, p.player);
        h.platform.spawned.clear();
        seat.sit(p.player);
        assertFalse(leftover.isValid(), "the leftover stand was removed");
        assertFalse(seat.isSeat(leftover));
        assertEquals(1, h.platform.spawned.size(), "a new, tracked stand");
        assertTrue(seat.isSeated(p.player));
        assertEquals(1, seat.spawnedCount());
        assertEquals(0, seat.failedCount());
    }

    /** RUNTIME-FINDINGS 6: failures are counted for {@code /discord2fa setup}. */
    @Test
    void spawnFailuresAreCounted() {
        h.platform.spawnFails = true;
        seat.sit(p.player);
        assertEquals(0, seat.spawnedCount());
        assertEquals(1, seat.failedCount());
    }
}
