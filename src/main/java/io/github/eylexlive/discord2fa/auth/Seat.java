package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.Settings;
import org.bukkit.GameMode;
import org.bukkit.Server;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The "seat" presentation of a hold (spec 5.3.1, owner's decision of 22 Nov 2026: the v3 sitting look stays).
 * Package C owns the bodies; package F fixed this surface. Purely cosmetic: the event-level freeze in
 * {@link Restrictions} always holds the player, with or without a seat.
 *
 * <h2>Contract</h2>
 * <ul>
 *   <li>Every method runs on the <b>server thread</b> only (spawn and remove included; v3 defect 1 was an entity
 *       removed off the main thread).</li>
 *   <li>{@link #sit(Player)}: no-op when {@code Settings#holdStyle()} is {@code FREEZE} or the player is already
 *       seated. "Already seated" means: the stand tracked for this player is valid ({@code isValid()}) AND the
 *       player is its passenger. If the tracked stand is valid but the player no longer rides it (after a
 *       NOTIFY_ONLY dismount on 1.8.8/1.12.2, or the NONE fallback), {@code platform.mount(stand, player)} again;
 *       if the stand is gone (removed, chunk unloaded), forget it and spawn a new one. Otherwise
 *       {@code platform.spawnSeat(player.getLocation())} (an {@code ArmorStand} that is
 *       invisible, marker, without gravity, plus invulnerable / silent / not persistent where the server has those
 *       flags, tagged with the PDC key {@code discord2fa:seat} and the scoreboard tag {@link #SCOREBOARD_TAG}
 *       where those exist, else metadata + UUID ledger; see {@link Platform#spawnSeat}) and
 *       {@code platform.mount(stand, player)}, all in the same tick as the hold starts (no v3 13-tick delay). If
 *       anything fails (null stand: spawn cancelled by region protection or entity limits; mount refused;
 *       exception) the half-made stand is removed with {@code platform.removeSeat}, one {@code logger.fine} line
 *       is written, and the hold continues through the freeze. Never throws. No direct use of post-1.8.8 entity
 *       API here: everything version-dependent is in {@link Platform} (spec A1.3).</li>
 *   <li>{@link #stand(Player)}: forgets the stand, then {@code platform.removeSeat(stand)}, which runs (1) untag
 *       (PDC key, scoreboard tag, metadata), so {@link #isSeat} is already false for it, (2) eject, (3) remove,
 *       (4) ledger drop, in that order. Step (1) first is
 *       mandatory: the session is still registered (the player still held) while AuthService runs the
 *       consequences, and {@link Restrictions} cancels a held player's dismount from a seat, so without it the
 *       plugin would cancel its own eject (the shape of v3 defect 1). Idempotent, safe when there is none.
 *       AuthService calls it as the FIRST statement of every path that ends a hold (release, kick, quit,
 *       shutdown) and before replacing a seated hold by an unseated one.</li>
 *   <li>{@link #isSeat(Entity)}: {@code platform.isSeat(entity)} (false once {@link #stand} has started on it).
 *       Used by {@link Restrictions}' dismount handler, which is registered through
 *       {@code platform.registerDismountHandler} (Bukkit {@code EntityDismountEvent} where it exists, else the
 *       org.spigotmc one, cancellable or notify-only depending on the version; see {@code Platform.DismountSupport}
 *       and docs/v4-notes/P.md for the per-version fallback).</li>
 *   <li>{@link #removeAllTagged(Server)}: {@code platform.removeAllSeats(server)}. Integration calls it first in
 *       {@code onEnable} and right after {@code auth.shutdown()} in {@code onDisable}, so no stand is orphaned
 *       after a crash; on versions without a non-persistent flag the platform's chunk-load sweeper removes stands
 *       in chunks that were not loaded at enable.</li>
 *   <li>Which kinds sit: CHALLENGE and LINK_REQUIRED. AWAITING_LOGIN_PLUGIN does not sit (the login plugin holds
 *       the player at that point and may teleport them; how CraftBukkit treats a teleport of a passenger was not
 *       verified), it sits when replaced by CHALLENGE / LINK_REQUIRED.</li>
 *   <li>Not verified (needs a live server): that a same-tick mount at join is visible to the client; behaviour
 *       when another plugin teleports a seated player.</li>
 * </ul>
 */
public final class Seat {

    /** Key of the {@code PersistentDataContainer} tag ({@code discord2fa:seat}); same as {@link Platform#SEAT_KEY}. */
    public static final String KEY = Platform.SEAT_KEY;

    /** Scoreboard tag on every seat stand; same as {@link Platform#SEAT_TAG}. */
    public static final String SCOREBOARD_TAG = Platform.SEAT_TAG;

    private final Platform platform;
    private final Supplier<Settings> settings;
    private final Logger logger;
    /** Server thread only (every method of this class runs there). */
    private final Map<UUID, Tracked> seats = new HashMap<>();
    /** RUNTIME-FINDINGS 6 (shown in {@code /discord2fa setup}): seats spawned and mounted since enable. */
    private final java.util.concurrent.atomic.AtomicLong spawnedCount = new java.util.concurrent.atomic.AtomicLong();
    /** Seats that could not be spawned or mounted since enable (the freeze held those players alone). */
    private final java.util.concurrent.atomic.AtomicLong failedCount = new java.util.concurrent.atomic.AtomicLong();

    /**
     * @param platform compatibility layer (spawn, tag, mount, remove; spec A1.3)
     * @param settings settings supplier ({@code hold-style}, read on every {@link #sit})
     * @param logger   plugin logger (one {@code fine} line when a seat cannot be spawned)
     */
    public Seat(Platform platform, Supplier<Settings> settings, Logger logger) {
        this.platform = Objects.requireNonNull(platform, "platform");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Seats the held player (see class doc). Server thread.
     *
     * <p>Package C additions (presentation only, the freeze holds without a seat): no seat for a dead, sleeping or
     * spectating player (a spectator cannot ride, a dead player has no body; the hold re-seats after respawn,
     * see {@code Restrictions}); a player inside another vehicle (minecart, boat, horse) leaves it first, so the
     * vehicle cannot carry the held player around.
     *
     * @param player held player
     */
    public void sit(Player player) {
        if (player == null) {
            return;
        }
        ArmorStand spawned = null;
        try {
            Settings current = settings.get();
            if (current == null || current.holdStyle() != Settings.HoldStyle.SIT) {
                return;
            }
            if (!player.isOnline() || player.isDead() || player.isSleeping()
                    || player.getGameMode() == GameMode.SPECTATOR) {
                logger.fine("No seat for " + player.getName() + " (offline, dead, sleeping or spectator); freeze only");
                return;
            }
            UUID id = player.getUniqueId();
            Tracked tracked = seats.get(id);
            if (tracked != null) {
                boolean refused = false;
                if (tracked.rider == player && tracked.stand.isValid()) {
                    if (isRiding(player, tracked.stand)) {
                        return;
                    }
                    leaveCurrentVehicle(player);
                    if (platform.mount(tracked.stand, player)) {
                        return;
                    }
                    refused = true;
                    failedCount.incrementAndGet();
                    logger.fine("Seat re-mount refused for " + player.getName() + "; freeze only");
                }
                // stand gone, belongs to an older connection of this UUID, or re-mount refused
                seats.remove(id);
                platform.removeSeat(tracked.stand);
                if (refused) {
                    return;
                }
            }
            leaveCurrentVehicle(player);
            spawned = platform.spawnSeat(player.getLocation());
            if (spawned == null) {
                failedCount.incrementAndGet();
                logger.fine("Seat stand could not be spawned for " + player.getName()
                        + " (protection or entity limit); freeze only");
                return;
            }
            if (!platform.mount(spawned, player)) {
                platform.removeSeat(spawned);
                spawned = null;
                failedCount.incrementAndGet();
                logger.fine("Seat mount refused for " + player.getName() + "; freeze only");
                return;
            }
            seats.put(id, new Tracked(player, spawned));
            spawned = null;
            spawnedCount.incrementAndGet();
            // RUNTIME-FINDINGS 6: visible in the log at FINE when the seat really exists
            logger.fine("Seat spawned and mounted for " + player.getName());
        } catch (RuntimeException e) {
            if (spawned != null) {
                try {
                    platform.removeSeat(spawned);
                } catch (RuntimeException ignored) {
                    // nothing more to do; the sweep removes it later
                }
            }
            failedCount.incrementAndGet();
            logger.log(Level.FINE, "Seat failed for " + player.getName() + "; freeze only", e);
        }
    }

    /**
     * Ejects the player and removes their stand; idempotent. Server thread.
     *
     * <p>Only the stand of this player object is removed: on a duplicate login the old connection's quit must not
     * stand up the new connection's player.
     *
     * @param player the player (online or quitting)
     */
    public void stand(Player player) {
        if (player == null) {
            return;
        }
        UUID id = player.getUniqueId();
        Tracked tracked = seats.get(id);
        if (tracked == null || tracked.rider != player) {
            return;
        }
        seats.remove(id);
        try {
            platform.removeSeat(tracked.stand);
            logger.fine("Seat removed for " + player.getName());
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat removal failed for " + player.getName(), e);
        }
    }

    /**
     * @param entity any entity
     * @return true if it is one of our seat stands
     */
    public boolean isSeat(Entity entity) {
        return entity != null && platform.isSeat(entity);
    }

    /**
     * Removes every tagged stand in all loaded chunks. Server thread.
     *
     * @param server the server
     * @return number of removed stands
     */
    public int removeAllTagged(Server server) {
        seats.clear();
        return platform.removeAllSeats(server);
    }

    /**
     * @param player a player
     * @return true if a stand is tracked for this player object and the player rides it now (package C helper)
     */
    boolean isSeated(Player player) {
        if (player == null) {
            return false;
        }
        Tracked tracked = seats.get(player.getUniqueId());
        return tracked != null && tracked.rider == player && tracked.stand.isValid() && isRiding(player, tracked.stand);
    }

    /**
     * @param player a player
     * @return true if a stand is tracked for this player object (riding or not; package C helper)
     */
    boolean hasStand(Player player) {
        if (player == null) {
            return false;
        }
        Tracked tracked = seats.get(player.getUniqueId());
        return tracked != null && tracked.rider == player;
    }

    /**
     * FIX threading-untracked-seat-left-behind: a player who rides one of OUR seat stands that is not this player's
     * tracked stand (e.g. restored with the player data after a crash, still tagged) gets it removed (untag, eject,
     * remove) instead of only leaving it, so no invisible stand stays in a loaded chunk. Server thread, never throws.
     *
     * @param player a player at the start of a hold
     * @return true if such a stand was removed
     */
    public boolean removeUntrackedSeat(Player player) {
        try {
            if (player == null || !player.isInsideVehicle()) {
                return false;
            }
            Entity vehicle = player.getVehicle();
            if (vehicle == null || !platform.isSeat(vehicle)) {
                return false;
            }
            Tracked tracked = seats.get(player.getUniqueId());
            if (tracked != null && tracked.rider == player
                    && tracked.stand.getUniqueId().equals(vehicle.getUniqueId())) {
                return false;
            }
            platform.removeSeat(vehicle);
            logger.fine("Removed a leftover seat stand under " + player.getName());
            return true;
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Could not remove a leftover seat stand", e);
            return false;
        }
    }

    /** @return seats spawned and mounted since enable (RUNTIME-FINDINGS 6, {@code /discord2fa setup}) */
    public long spawnedCount() {
        return spawnedCount.get();
    }

    /** @return seats that could not be spawned or mounted since enable */
    public long failedCount() {
        return failedCount.get();
    }

    private void leaveCurrentVehicle(Player player) {
        if (removeUntrackedSeat(player)) {
            return;
        }
        if (player.isInsideVehicle()) {
            player.leaveVehicle();
        }
    }

    /** @return number of tracked stands (tests) */
    int trackedCount() {
        return seats.size();
    }

    private static boolean isRiding(Player player, Entity stand) {
        Entity vehicle = player.getVehicle();
        return vehicle != null && vehicle.getUniqueId().equals(stand.getUniqueId());
    }

    /** One tracked stand: the rider object (per connection) and its stand. */
    private static final class Tracked {
        private final Player rider;
        private final ArmorStand stand;

        private Tracked(Player rider, ArmorStand stand) {
            this.rider = rider;
            this.stand = stand;
        }
    }
}
