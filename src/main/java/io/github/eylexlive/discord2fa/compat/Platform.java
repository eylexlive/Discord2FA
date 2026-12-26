package io.github.eylexlive.discord2fa.compat;

import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;

import java.util.Collection;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * The server-version compatibility layer (spec A1.3, package P). Every use of server API that is not in the
 * 1.8.8 API, or that is in it but missing or changed in a later supported version, goes through this interface;
 * everything else (present on every matrix version, checked by the build's API matrix) may be called directly.
 * Supported range: Minecraft 1.8.8 to 26.x, Spigot and Paper. The only implementation is {@link BukkitPlatform}
 * (one instance per enable, created first in {@code onEnable}); tests may fake this interface.
 *
 * <h2>Rules for the module packages</h2>
 * <ul>
 *   <li>Compile baseline is spigot-api 1.8.8: code that compiles uses only 1.8.8 API. The build's API matrix
 *       then fails on any directly referenced class, method, field or event (incl. the parameter types of
 *       {@code @EventHandler} methods) that is missing from a later matrix version.</li>
 *   <li>Never write an {@code @EventHandler} for an event that is missing from any matrix version: on such a
 *       server {@code JavaPluginLoader.createRegisteredListeners} catches the {@code NoClassDefFoundError} and
 *       skips EVERY handler of that listener class (checked with javap in spigot-api 1.8.8 and 26.3), which for
 *       {@code Restrictions} would mean no freeze at all. Use the {@code register*} methods here instead.</li>
 *   <li>No reflection outside {@code compat}: a build test rejects reflective calls elsewhere.</li>
 *   <li>All methods: server thread only, unless stated otherwise. None throws for a missing capability; each
 *       says how it degrades.</li>
 * </ul>
 */
public interface Platform {

    /** Key of the seat's {@code PersistentDataContainer} tag ({@code discord2fa:seat}). */
    String SEAT_KEY = "seat";

    /** Scoreboard tag and metadata key of a seat stand. */
    String SEAT_TAG = "discord2fa_seat";

    /** How a dismount from the seat can be prevented on this server. */
    enum DismountSupport {
        /** A cancellable dismount event is registered: returning true from the handler cancels the dismount. */
        CANCELLABLE,
        /**
         * Only a notify-only event exists (org.spigotmc event before it became cancellable; 1.8.8 and 1.12.2 in the
         * matrix): the dismount happens, the handler is told; {@code Restrictions} re-seats the player one tick
         * later with {@code scheduler.runLater(.., 1)} (v3 behaviour) if still held as CHALLENGE or LINK_REQUIRED.
         */
        NOTIFY_ONLY,
        /**
         * No dismount event: {@code Restrictions} calls {@code seat.sit} from the next cancelled move of a player held
         * as CHALLENGE or LINK_REQUIRED (re-mounts on the existing stand); the freeze holds either way.
         */
        NONE
    }

    /** Called for every dismount while registered. */
    interface DismountHandler {
        /**
         * @param rider   entity that dismounts (a {@link Player} for seats)
         * @param vehicle entity it leaves
         * @return true to cancel (ignored, and the dismount happens, when the support is NOTIFY_ONLY)
         */
        boolean onDismount(Entity rider, Entity vehicle);
    }

    // ------------------------------------------------------------------ detection

    /**
     * @param capability optional feature
     * @return true if detected at enable
     */
    boolean has(Capability capability);

    /** @return every detected capability (immutable) */
    Set<Capability> capabilities();

    /** @return {@code Bukkit.getVersion()} / {@code getBukkitVersion()} text, for logs only (never parsed) */
    String serverVersion();

    // ------------------------------------------------------------------ seat (package C: auth/Seat)

    /**
     * Spawns the seat stand at {@code location}: invisible, marker, no gravity (1.8 API on every version; normal
     * size as in v3, because a small stand changes the seat height, which is a runtime check) plus invulnerable /
     * silent / not persistent where those flags exist, and tags it (PDC key
     * {@code discord2fa:seat} and scoreboard tag {@link #SEAT_TAG} where they exist, otherwise metadata
     * {@link #SEAT_TAG} plus the UUID ledger {@code plugins/Discord2FA/seats.ledger}). Never throws.
     *
     * @param location where the held player stands
     * @return the stand, or null if the spawn failed or was cancelled (protection plugin, entity limit); then
     * nothing is left in the world
     */
    ArmorStand spawnSeat(Location location);

    /**
     * Mounts {@code passenger} on {@code vehicle}: {@code addPassenger} where it exists, else
     * {@code setPassenger}.
     *
     * @return true if the server accepted it
     */
    boolean mount(Entity vehicle, Entity passenger);

    /**
     * @param entity any entity (null safe)
     * @return true if it is a seat stand that is still tagged (false once {@link #untagSeat} ran on it)
     */
    boolean isSeat(Entity entity);

    /**
     * Removes the PDC key, scoreboard tag and metadata, so {@link #isSeat} is false from now on (the ledger entry
     * stays until {@link #removeSeat}). Idempotent.
     *
     * @param stand the stand
     */
    void untagSeat(Entity stand);

    /**
     * Ends a seat in the order spec 5.3.1 requires: (1) {@link #untagSeat}, (2) eject the passengers, (3) remove
     * the stand, (4) drop it from the ledger. Idempotent; safe for an already removed stand.
     *
     * @param stand the stand
     */
    void removeSeat(Entity stand);

    /**
     * Removes every seat stand in the loaded chunks of every world (tagged, or listed in the ledger). Integration
     * calls it first in {@code onEnable} and after {@code auth.shutdown()} in {@code onDisable}. Where stands are
     * persistent ({@link Capability#PERSISTENT_FLAG} absent), {@link BukkitPlatform} also sweeps each chunk as it
     * loads (registered by {@link #registerSeatSweeper(Listener)}).
     *
     * @param server the server
     * @return number of removed stands
     */
    int removeAllSeats(Server server);

    /**
     * Registers the chunk-load sweep for persistent stands (no-op where {@link Capability#PERSISTENT_FLAG}
     * exists). Integration calls it once in {@code onEnable}.
     *
     * @param owner listener object the registration belongs to (any of the plugin's listeners)
     * @return true if a sweeper was registered
     */
    boolean registerSeatSweeper(Listener owner);

    // ------------------------------------------------------------------ events (package C: auth/Restrictions)

    /**
     * Registers {@code handler} at LOWEST, {@code ignoreCancelled = false}, for the best dismount event of this
     * server: {@code org.bukkit.event.entity.EntityDismountEvent}, else {@code org.spigotmc...EntityDismountEvent}.
     *
     * @param owner   listener the registration belongs to ({@code Restrictions})
     * @param handler decides per dismount
     * @return what the handler can achieve on this server
     */
    DismountSupport registerDismountHandler(Listener owner, DismountHandler handler);

    /**
     * Cancels item pickup (LOWEST, {@code ignoreCancelled = false}) by players for whom {@code cancelFor} is true:
     * {@code EntityPickupItemEvent} where it exists, else {@code PlayerPickupItemEvent}. Never both.
     *
     * @return false only if neither event exists (not the case on any matrix version)
     */
    boolean registerPickupBlocker(Listener owner, Predicate<Player> cancelFor);

    /**
     * Cancels {@code PlayerSwapHandItemsEvent} (LOWEST) for players for whom {@code cancelFor} is true.
     *
     * @return false where the event does not exist (no off hand, nothing to block)
     */
    boolean registerSwapHandsBlocker(Listener owner, Predicate<Player> cancelFor);

    /**
     * Lets {@code filter} remove entries from the command list sent to a client ({@code PlayerCommandSendEvent},
     * LOWEST; the collection is the event's mutable list of labels without {@code /}).
     *
     * @return false where the event does not exist (held players see every command name in tab completion;
     * running them stays blocked by the command handler)
     */
    boolean registerCommandListFilter(Listener owner, BiConsumer<Player, Collection<String>> filter);

    /**
     * Re-sends the command list ({@code Player#updateCommands}) so the {@link #registerCommandListFilter} filter
     * runs again. AuthService calls it after every change of an online player's holding kind (new hold, replaced
     * AWAITING_LOGIN_PLUGIN hold, end of the hold). No-op where it does not exist (the list was never filtered
     * there: 1.8.8, 1.12.2).
     *
     * @param player online player
     */
    void refreshCommands(Player player);

    // ------------------------------------------------------------------ presentation (package C; colorize: anyone)

    /**
     * Shows a title: with timings where {@link Capability#TITLE_TIMINGS} exists, else through the 1.8 API
     * {@code sendTitle(String, String)} with the client's default timings (fade in 10, stay 70, fade out 20
     * ticks). Null texts are sent as empty. A6.4: the hold and success titles (AuthService).
     *
     * @return true (every matrix version has a title API; kept boolean for symmetry and fakes)
     */
    boolean sendTitle(Player player, String title, String subtitle, int fadeInTicks, int stayTicks, int fadeOutTicks);

    /**
     * Shows {@code text} (legacy {@code §} colours allowed) in the action bar. AuthService sends the countdown bar
     * with it every second while a player is held as CHALLENGE / LINK_REQUIRED.
     *
     * @return false where there is no action bar API ({@link Capability#ACTION_BAR}, absent on 1.8.8); the
     * countdown caller ignores it (its chat reminders run on every version)
     */
    boolean sendActionBar(Player player, String text);

    /** A6.4: the sounds Discord2FA plays. */
    enum Cue {
        /** A passed Discord check (experience orb pickup). */
        SUCCESS,
        /** A wrong code (bass note). */
        WRONG_CODE
    }

    /**
     * A6.4: plays a short sound to the player only, at the player's location. The {@code org.bukkit.Sound} constant
     * is resolved by name with fallbacks for the 1.8 / 1.9 / 1.13 names ({@link ReflectiveApi}); never fails.
     *
     * @return false where no constant of the cue exists or playing failed (the default: no sounds, e.g. fakes)
     */
    default boolean playSound(Player player, Cue cue) {
        return false;
    }

    /**
     * @param text template (may be null)
     * @return {@code &} colour codes translated with {@code ChatColor.translateAlternateColorCodes}, and
     * {@code &#RRGGBB} translated where {@link Capability#HEX_COLORS} exists or removed where not
     * ({@link Colors#translateHex}). Thread-safe.
     */
    String colorize(String text);

    // ------------------------------------------------------------------ lifecycle

    /**
     * Proxy-backend detection (spec A3.2, hardening): spigot.yml {@code settings.bungeecord} through
     * {@code Server.spigot().getConfig()}, Paper's velocity forwarding from its config files, online mode and the
     * bind address. Read once at enable; never throws. The default (fakes) reports nothing.
     *
     * @return what was found
     */
    default io.github.eylexlive.discord2fa.core.ProxySetup detectProxy() {
        return io.github.eylexlive.discord2fa.core.ProxySetup.NONE;
    }

    /**
     * Flushes the seat ledger (bounded wait). Integration calls it last in {@code onDisable}, after
     * {@link #removeAllSeats}.
     */
    void close();
}
