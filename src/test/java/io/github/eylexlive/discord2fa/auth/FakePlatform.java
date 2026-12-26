package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.Platform;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Recording {@link Platform} for package C tests. Stands are Mockito mocks whose validity and passenger are kept
 * here; a player's vehicle must be wired by the test (see {@link #vehicleOf}).
 */
final class FakePlatform implements Platform {

    final List<String> log = new CopyOnWriteArrayList<>();
    final Set<Entity> tagged = Collections.synchronizedSet(new HashSet<>());
    final Set<Entity> valid = Collections.synchronizedSet(new HashSet<>());
    final Map<Entity, Entity> passengerOf = Collections.synchronizedMap(new HashMap<>());
    final List<Player> refreshed = new CopyOnWriteArrayList<>();
    final List<String> actionBars = new CopyOnWriteArrayList<>();
    final List<ArmorStand> spawned = new CopyOnWriteArrayList<>();
    volatile boolean spawnFails;
    volatile boolean mountFails;
    volatile DismountSupport dismountSupport = DismountSupport.CANCELLABLE;
    volatile DismountHandler dismountHandler;
    volatile Predicate<Player> pickupBlocker;
    volatile Predicate<Player> swapBlocker;
    volatile BiConsumer<Player, Collection<String>> commandFilter;
    /** Capabilities this fake reports as absent (A5.1.4: a server without an action bar). */
    final Set<Capability> missing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** @return the stand the player rides according to this fake, or null */
    Entity vehicleOf(Entity passenger) {
        synchronized (passengerOf) {
            for (Map.Entry<Entity, Entity> e : passengerOf.entrySet()) {
                if (e.getValue() == passenger && valid.contains(e.getKey())) {
                    return e.getKey();
                }
            }
        }
        return null;
    }

    /** Simulates a dismount the server performed (NOTIFY_ONLY / NONE). */
    void dropPassenger(Entity stand) {
        passengerOf.remove(stand);
    }

    @Override
    public boolean has(Capability capability) {
        return !missing.contains(capability);
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.allOf(Capability.class);
    }

    @Override
    public String serverVersion() {
        return "fake";
    }

    @Override
    public ArmorStand spawnSeat(Location location) {
        log.add("spawn");
        if (spawnFails) {
            return null;
        }
        ArmorStand stand = mock(ArmorStand.class);
        UUID id = UUID.randomUUID();
        when(stand.getUniqueId()).thenReturn(id);
        when(stand.isValid()).thenAnswer(i -> valid.contains(stand));
        valid.add(stand);
        tagged.add(stand);
        spawned.add(stand);
        return stand;
    }

    @Override
    public boolean mount(Entity vehicle, Entity passenger) {
        log.add("mount");
        if (mountFails) {
            return false;
        }
        passengerOf.put(vehicle, passenger);
        return true;
    }

    @Override
    public boolean isSeat(Entity entity) {
        return entity != null && tagged.contains(entity);
    }

    @Override
    public void untagSeat(Entity stand) {
        log.add("untag");
        tagged.remove(stand);
    }

    @Override
    public void removeSeat(Entity stand) {
        untagSeat(stand);
        log.add("eject");
        passengerOf.remove(stand);
        log.add("remove");
        valid.remove(stand);
    }

    @Override
    public int removeAllSeats(Server server) {
        int n = 0;
        for (Entity e : new ArrayList<>(tagged)) {
            removeSeat(e);
            n++;
        }
        return n;
    }

    @Override
    public boolean registerSeatSweeper(Listener owner) {
        return false;
    }

    @Override
    public DismountSupport registerDismountHandler(Listener owner, DismountHandler handler) {
        this.dismountHandler = handler;
        return dismountSupport;
    }

    @Override
    public boolean registerPickupBlocker(Listener owner, Predicate<Player> cancelFor) {
        this.pickupBlocker = cancelFor;
        return true;
    }

    @Override
    public boolean registerSwapHandsBlocker(Listener owner, Predicate<Player> cancelFor) {
        this.swapBlocker = cancelFor;
        return true;
    }

    @Override
    public boolean registerCommandListFilter(Listener owner, BiConsumer<Player, Collection<String>> filter) {
        this.commandFilter = filter;
        return true;
    }

    @Override
    public void refreshCommands(Player player) {
        refreshed.add(player);
    }

    @Override
    public boolean sendTitle(Player player, String title, String subtitle, int fadeInTicks, int stayTicks, int fadeOutTicks) {
        titles.add(title + "|" + subtitle);
        return true;
    }

    /** A6.4: titles sent ("title|subtitle"). */
    final List<String> titles = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** A6.4: sounds played. */
    final List<Cue> sounds = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public boolean playSound(Player player, Cue cue) {
        sounds.add(cue);
        return true;
    }

    @Override
    public boolean sendActionBar(Player player, String text) {
        actionBars.add(text);
        return true;
    }

    @Override
    public String colorize(String text) {
        return text;
    }

    @Override
    public void close() {
    }
}
