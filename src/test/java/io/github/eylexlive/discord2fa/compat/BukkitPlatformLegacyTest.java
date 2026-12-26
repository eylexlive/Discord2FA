package io.github.eylexlive.discord2fa.compat;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerPickupItemEvent;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link BukkitPlatform} on the compile baseline: the test classpath holds spigot-api 1.8.8 (and the matching
 * bungeecord-chat), so the real reflective lookups run against the oldest supported API and every fallback path
 * of 1.8.8 executes for real (metadata + ledger seats, setPassenger, notify-only org.spigotmc dismount event,
 * PlayerPickupItemEvent, two-argument titles, no action bar, no hex). Newer paths are covered statically by the
 * version matrix only.
 */
class BukkitPlatformLegacyTest {

    @TempDir
    File dataFolder;

    private Plugin plugin;
    private Server server;
    private PluginManager pluginManager;
    private World world;
    private final List<ArmorStand> worldStands = new ArrayList<>();

    @BeforeEach
    void setUp() {
        plugin = mock(Plugin.class);
        server = mock(Server.class);
        pluginManager = mock(PluginManager.class);
        world = mock(World.class);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(server.getName()).thenReturn("TestServer");
        when(server.getVersion()).thenReturn("test");
        when(server.getBukkitVersion()).thenReturn("1.8.8-R0.1-SNAPSHOT");
        when(server.getPluginManager()).thenReturn(pluginManager);
        when(server.getWorlds()).thenReturn(Collections.singletonList(world));
        when(world.getEntitiesByClass(ArmorStand.class)).thenReturn(worldStands);
    }

    private BukkitPlatform platform() {
        return new BukkitPlatform(plugin, Logger.getLogger("test"));
    }

    private ArmorStand stand(UUID id) {
        ArmorStand stand = mock(ArmorStand.class);
        when(stand.getUniqueId()).thenReturn(id);
        when(stand.isValid()).thenReturn(true);
        return stand;
    }

    @Test
    void detectsExactlyThe188Capabilities() {
        BukkitPlatform p = platform();
        // same as the 1.8.8 column of docs/v4-notes/version-matrix.md
        assertEquals(EnumSet.of(Capability.SPIGOT_DISMOUNT_EVENT, Capability.PLAYER_PICKUP_EVENT), p.capabilities());
        assertTrue(p.serverVersion().contains("1.8.8"));
    }

    @Test
    void seatLifecycleUsesMetadataAndLedger() throws Exception {
        BukkitPlatform p = platform();
        UUID id = UUID.randomUUID();
        ArmorStand stand = stand(id);
        Location loc = new Location(world, 1, 64, 1);
        when(world.spawn(loc, ArmorStand.class)).thenReturn(stand);

        assertSame(stand, p.spawnSeat(loc));
        verify(stand).setVisible(false);
        verify(stand).setGravity(false);
        verify(stand).setMarker(true);
        ArgumentCaptor<MetadataValue> meta = ArgumentCaptor.forClass(MetadataValue.class);
        verify(stand).setMetadata(eq(Platform.SEAT_TAG), meta.capture());
        assertSame(plugin, meta.getValue().getOwningPlugin());

        when(stand.getMetadata(Platform.SEAT_TAG)).thenReturn(Collections.singletonList(meta.getValue()));
        assertTrue(p.isSeat(stand));
        Player player = mock(Player.class);
        when(stand.setPassenger(player)).thenReturn(true);
        assertTrue(p.mount(stand, player), "1.8.8 has no addPassenger: setPassenger mounts");
        verify(stand).setPassenger(player);

        p.close();
        File ledger = new File(dataFolder, BukkitPlatform.LEDGER_FILE);
        assertEquals(id.toString(), new String(Files.readAllBytes(ledger.toPath()), StandardCharsets.UTF_8).trim());

        // a crash: metadata is gone after the restart, only the ledger knows the stand
        ArmorStand orphan = stand(id);
        worldStands.add(orphan);
        BukkitPlatform afterRestart = platform();
        assertEquals(1, afterRestart.removeAllSeats(server));
        InOrder order = inOrder(orphan);
        order.verify(orphan).removeMetadata(Platform.SEAT_TAG, plugin);
        order.verify(orphan).eject();
        order.verify(orphan).remove();
        afterRestart.close();
        assertFalse(ledger.exists(), "ledger emptied after the stand was removed");
    }

    @Test
    void cancelledSpawnLeavesNothing() {
        BukkitPlatform p = platform();
        ArmorStand stand = stand(UUID.randomUUID());
        when(stand.isValid()).thenReturn(false);
        Location loc = new Location(world, 0, 0, 0);
        when(world.spawn(loc, ArmorStand.class)).thenReturn(stand);
        assertNull(p.spawnSeat(loc));
        verify(stand).remove();
        verify(stand, never()).setMetadata(any(), any());
        assertNull(p.spawnSeat(new Location(null, 0, 0, 0)));
    }

    @Test
    void dismountIsNotifyOnlyOn188() throws Exception {
        BukkitPlatform p = platform();
        Listener owner = new Listener() {
        };
        AtomicReference<Entity[]> seen = new AtomicReference<>();
        assertEquals(Platform.DismountSupport.NOTIFY_ONLY, p.registerDismountHandler(owner, (rider, vehicle) -> {
            seen.set(new Entity[]{rider, vehicle});
            return true;
        }));
        ArgumentCaptor<EventExecutor> exec = ArgumentCaptor.forClass(EventExecutor.class);
        verify(pluginManager).registerEvent(eq(org.spigotmc.event.entity.EntityDismountEvent.class), eq(owner),
                eq(EventPriority.LOWEST), exec.capture(), eq(plugin), eq(false));
        Player rider = mock(Player.class);
        ArmorStand vehicle = stand(UUID.randomUUID());
        exec.getValue().execute(owner, new org.spigotmc.event.entity.EntityDismountEvent(rider, vehicle));
        assertSame(rider, seen.get()[0]);
        assertSame(vehicle, seen.get()[1]);
    }

    @Test
    void pickupUsesPlayerPickupItemEventOn188() throws Exception {
        BukkitPlatform p = platform();
        Listener owner = new Listener() {
        };
        Player held = mock(Player.class);
        Player free = mock(Player.class);
        assertTrue(p.registerPickupBlocker(owner, pl -> pl == held));
        ArgumentCaptor<EventExecutor> exec = ArgumentCaptor.forClass(EventExecutor.class);
        verify(pluginManager).registerEvent(eq(PlayerPickupItemEvent.class), eq(owner), eq(EventPriority.LOWEST),
                exec.capture(), eq(plugin), eq(false));
        PlayerPickupItemEvent a = new PlayerPickupItemEvent(held, mock(Item.class), 0);
        PlayerPickupItemEvent b = new PlayerPickupItemEvent(free, mock(Item.class), 0);
        exec.getValue().execute(owner, a);
        exec.getValue().execute(owner, b);
        assertTrue(a.isCancelled());
        assertFalse(b.isCancelled());
        // an unrelated event reaching the executor is ignored
        exec.getValue().execute(owner, mock(Event.class));
    }

    @Test
    void missingFeaturesDegradeQuietly() {
        BukkitPlatform p = platform();
        Listener owner = new Listener() {
        };
        assertFalse(p.registerSwapHandsBlocker(owner, pl -> true));
        assertFalse(p.registerCommandListFilter(owner, (pl, c) -> c.clear()));
        assertTrue(p.registerSeatSweeper(owner), "1.8.8 has no setPersistent: chunk sweep needed");
        verify(pluginManager).registerEvent(eq(org.bukkit.event.world.ChunkLoadEvent.class), eq(owner),
                eq(EventPriority.MONITOR), any(EventExecutor.class), eq(plugin), anyBoolean());
        Player player = mock(Player.class);
        p.refreshCommands(player);
        assertFalse(p.sendActionBar(player, "x"));
        assertTrue(p.sendTitle(player, "t", null, 1, 2, 3));
        verify(player).sendTitle("t", "");
        assertEquals("§ared §lbold", p.colorize("&a&#ff0000red &lbold"));
        assertNull(p.colorize(null));
    }

    /** A6.4: the 1.8 sound names are found by fallback (ENTITY_EXPERIENCE_ORB_PICKUP / BLOCK_NOTE_* are absent). */
    @Test
    void soundsResolveTheir18NamesByFallback() {
        BukkitPlatform p = platform();
        Player player = mock(Player.class);
        Location at = new Location(world, 1, 2, 3);
        when(player.getLocation()).thenReturn(at);
        assertFalse(ReflectiveApi.SOUND_ORB_PICKUP.isPresent(), "1.9+ name absent on 1.8.8");
        assertTrue(ReflectiveApi.SOUND_ORB_PICKUP_V18.isPresent());
        assertTrue(p.playSound(player, Platform.Cue.SUCCESS));
        verify(player).playSound(at, org.bukkit.Sound.ORB_PICKUP, 1.0f, 1.0f);
        assertTrue(p.playSound(player, Platform.Cue.WRONG_CODE));
        verify(player).playSound(at, org.bukkit.Sound.NOTE_BASS, 1.0f, 0.8f);
    }

    /** A6.4: a sound never fails the caller. */
    @Test
    void aFailingSoundIsSwallowed() {
        BukkitPlatform p = platform();
        Player player = mock(Player.class);
        when(player.getLocation()).thenThrow(new IllegalStateException("offline"));
        assertFalse(p.playSound(player, Platform.Cue.SUCCESS));
        assertFalse(p.playSound(null, Platform.Cue.SUCCESS));
        assertFalse(p.playSound(player, null));
    }

    /** A6.4: titles on 1.8.8 go through sendTitle(String, String) (no timed overload there). */
    @Test
    void titlesUseThe18ApiWithoutTimings() {
        BukkitPlatform p = platform();
        assertFalse(p.has(Capability.TITLE_TIMINGS));
        Player player = mock(Player.class);
        assertTrue(p.sendTitle(player, "Discord 2FA", "Check your Discord messages", 10, 50, 15));
        verify(player).sendTitle("Discord 2FA", "Check your Discord messages");
    }
}
