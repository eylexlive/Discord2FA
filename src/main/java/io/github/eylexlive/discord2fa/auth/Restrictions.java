package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.config.Messages;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.AuthSession;
import io.github.eylexlive.discord2fa.core.CommandWhitelist;
import io.github.eylexlive.discord2fa.core.SessionRegistry;
import io.github.eylexlive.discord2fa.util.Scheduler;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerUnleashEntityEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.projectiles.ProjectileSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * One listener that freezes held players (spec 5.3.1, section 7). Package C owns the handlers.
 *
 * <h2>Freeze (always on)</h2>
 * Every handler is {@code @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)} and asks only
 * {@link SessionRegistry#isHeld(java.util.UUID)} / {@code byPlayer} (thread-safe, so the async chat event is fine;
 * no state is created for unheld players, v3 defect 10). Cancelled for a held player: movement that changes the
 * block x/y/z (head rotation allowed), chat, commands (rules below), block break/place, inventory click/open, item
 * drop/pickup, interact (incl. entities), damage dealt and received. This event-level freeze is what guarantees
 * the hold (v3 defect 12), independent of the hold style.
 *
 * <h2>Version rules (spec A1.3, package P; details in docs/v4-notes/P.md)</h2>
 * {@code @EventHandler} methods only for events present on EVERY matrix version (the build's API matrix checks
 * the handler parameter types; a missing event class makes Bukkit skip every handler of this class). Events that
 * some versions lack are registered in {@link #registerPlatformEvents()} through {@link Platform}:
 * <ul>
 *   <li>pickup: {@code platform.registerPickupBlocker(this, p -> sessions.isHeld(p.getUniqueId()))}
 *       (EntityPickupItemEvent or PlayerPickupItemEvent, whichever the server has);</li>
 *   <li>off-hand swap: {@code platform.registerSwapHandsBlocker} (no-op on 1.8);</li>
 *   <li>dismount: {@code platform.registerDismountHandler(this, (rider, vehicle) -> held(rider) &&
 *       seat.isSeat(vehicle))}; the returned {@code DismountSupport} says whether the dismount is cancelled
 *       (CANCELLABLE), only reported (NOTIFY_ONLY, 1.8.8 and 1.12.2 in the matrix: the org.spigotmc event is not
 *       {@code Cancellable} there) or not observable (NONE). Re-seating applies only to the seated kinds
 *       (CHALLENGE, LINK_REQUIRED; never AWAITING_LOGIN_PLUGIN, which does not sit). NOTIFY_ONLY: in the handler,
 *       schedule {@code scheduler.runLater(() -> { if (player.isOnline() && seated(id)) seat.sit(player); }, 1)}
 *       with {@code seated(id)} = {@code sessions.isHeldAs(id, CHALLENGE) || sessions.isHeldAs(id, LINK_REQUIRED)}
 *       (the v3 behaviour). NONE: the move handler calls {@code seat.sit(player)} when it cancels a move of a
 *       player for whom {@code seated(id)} is true (no-op while still seated, see {@link Seat#sit});</li>
 *   <li>command list: {@code platform.registerCommandListFilter} removes every label a held player may not run
 *       from the client's tab list (where {@code PlayerCommandSendEvent} exists: matrix absent 1.12.2, present 1.16.5).
 *       The filter runs only when the client receives the list, so AuthService calls
 *       {@code platform.refreshCommands(player)} (server thread; no-op on 1.8.8/1.12.2) after EVERY change of an
 *       online player's holding kind: right after registering a CHALLENGE, LINK_REQUIRED or AWAITING_LOGIN_PLUGIN
 *       session, after AWAITING_LOGIN_PLUGIN is replaced, and after {@code sessions.remove} ends the hold. Whether
 *       CraftBukkit sends the list before or after {@code PlayerJoinEvent} was not verified (runtime).</li>
 * </ul>
 * On versions without {@code Capability.INVULNERABLE_FLAG} cancel {@code EntityDamageEvent} whose entity is a
 * seat ({@code seat.isSeat}), so an explosion cannot destroy it.
 *
 * <h2>Seat (optional presentation, {@code hold-style: SIT})</h2>
 * On top of the freeze a CHALLENGE / LINK_REQUIRED player may be seated by {@link Seat} (AuthService calls
 * {@code sit}/{@code stand}). This listener cancels the dismount (through
 * {@code platform.registerDismountHandler}, LOWEST: the Bukkit {@code EntityDismountEvent} where it exists, else
 * the org.spigotmc one) when the rider is a held player and {@code seat.isSeat(vehicle)}. When the hold ends, AuthService calls {@link Seat#stand}, which untags the
 * stand BEFORE ejecting, so {@code isSeat} is false for that dismount and this handler lets the plugin's own eject
 * through even though the session is still registered.
 *
 * <h2>Commands of held players</h2>
 * Root label and arguments via {@code core.CommandWhitelist}. A namespaced form ({@code plugin:label}) passes only
 * if its namespace is empty or equals the lower-cased name of the plugin that owns the bare label
 * ({@code server.getPluginCommand(label).getPlugin().getName()}); labels without an owning plugin pass only bare.
 * Per kind (security rule, shared with {@code MainCommand}):
 * <ul>
 *   <li>CHALLENGE: {@code CommandWhitelist.AUTH_LABELS} always pass (the player needs {@code /auth}), plus
 *       the v3 {@code canceled-events.command-use.whitelisted-commands} EXCEPT {@code CommandWhitelist.MAIN_LABELS}: a
 *       CHALLENGE-held player
 *       may run no {@code /discord2fa} subcommand at all (otherwise a held op with a stolen password could
 *       {@code release}/{@code remove}/{@code add} themselves). Texts: the v3
 *       {@code messages.event-messages.*} (command, chat, drop, break, place); other blocked actions are silent, as
 *       in v3. The other v3 whitelists ({@code canceled-events.*.whitelisted-*}) let a CHALLENGE player do exactly the
 *       listed thing; the v3 {@code cancel: false} switches are not honoured (A4 item 5).</li>
 *   <li>LINK_REQUIRED: only a {@code MAIN_LABELS} label with first argument {@code link}; nothing else, not even
 *       the allowed commands. Texts: {@code v4-messages.link.blocked-action}, {@code v4-messages.link.blocked-command}.</li>
 *   <li>AWAITING_LOGIN_PLUGIN (hardening, spec A3.10; before it: the allowed commands plus EVERY login-plugin
 *       command): only the login plugin's own LOGIN-STEP commands, i.e. commands owned by the login plugin
 *       ({@link #setLoginPlugin}; {@code server.getPluginCommand(label).getPlugin()} name equal, case-insensitive)
 *       whose command name ({@code PluginCommand#getName()}, so aliases such as {@code /l} or {@code /2fa} count as
 *       their command) is one of {@link #LOGIN_STEP_COMMANDS} ({@code login, register, email, captcha, totp,
 *       verification}). Not the command whitelist (an admin-added entry would be usable before the
 *       password), not AuthMe's admin root {@code /authme} (op-gated: permission use before the challenge), not
 *       {@code logout / unregister / changepassword}. Detection is by presence (owner + name), so AuthMe 5.6 and 6.x
 *       are handled alike; a login-step label that NO plugin owns (commands registered outside plugin.yml) passes
 *       bare as a fallback. No texts are sent: the login plugin is talking to the player at this point.</li>
 * </ul>
 * Blocked-action texts are rate limited per player (suggested: at most one per second) so movement spam does not
 * flood the chat. Texts go to players only on the server thread (spec 6, {@code Messages#send}): a handler of an
 * asynchronous event ({@code AsyncPlayerChatEvent}) cancels on its own thread and sends the text through
 * {@code scheduler.runSync(...)}, re-checking {@code player.isOnline()} there; it never touches
 * {@code BukkitScheduler} directly (spec 4: {@code util/Scheduler} is the only place that does).
 */
public final class Restrictions implements Listener {

    private final Server server;
    private final SessionRegistry sessions;
    private final Supplier<Settings> settings;
    private final Supplier<Messages> messages;
    private final Seat seat;
    private final Platform platform;
    private final Scheduler scheduler;
    private volatile String loginPlugin;
    /** A5.1.2: a login plugin that is installed but NOT hooked ({@code authme-support: false}), or null. */
    private volatile String unhookedLoginPlugin;

    /**
     * Command names of the login step an AWAITING_LOGIN_PLUGIN player may use (spec A3.10). AuthMe 5.6 plugin.yml
     * (checked by package E): {@code authme, email, login, logout, register, unregister, changepassword, totp,
     * captcha, verification}; these six are the ones a not-yet-logged-in player needs.
     */
    static final java.util.Set<String> LOGIN_STEP_COMMANDS = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<>(java.util.Arrays.asList("login", "register", "email", "captcha", "totp",
                    "verification")));
    private volatile Platform.DismountSupport dismountSupport = Platform.DismountSupport.NONE;
    /** Last blocked-action text per held player (nanoTime); entries only for held players, dropped on quit. */
    private final ConcurrentMap<UUID, Long> lastText = new ConcurrentHashMap<>();

    /** Minimum gap between two blocked-action texts to the same player. */
    static final long TEXT_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(1);

    /**
     * Teleport causes started by the held player themself (cancelled while held). Compared by name, so constants
     * that 1.8.8 lacks ({@code CHORUS_FRUIT}, {@code END_GATEWAY}, {@code EXIT_BED}, ...) never become a linkage
     * dependency (spec A1.3). Teleports by plugins and commands ({@code PLUGIN}, {@code COMMAND},
     * {@code UNKNOWN}) pass: a login plugin moves unauthenticated players, and an admin may move a held player.
     */
    static final Set<String> PLAYER_TELEPORT_CAUSES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "ENDER_PEARL", "CHORUS_FRUIT", "SPECTATE", "NETHER_PORTAL", "END_PORTAL", "END_GATEWAY",
            "CONSUMABLE_EFFECT")));

    /**
     * @param server    server (owning plugin of a command label, for the namespace rule)
     * @param sessions  held set
     * @param settings  settings supplier (allowed commands)
     * @param messages  messages supplier (blocked-action texts)
     * @param seat      seat presentation ({@link Seat#isSeat} for the dismount handler)
     * @param platform  compatibility layer (events that not every version has; spec A1.3)
     * @param scheduler the plugin's scheduler (Integration passes the same {@code BukkitTaskScheduler} as to
     *                  AuthService): NOTIFY_ONLY re-seat one tick later, texts from the async chat handler
     */
    public Restrictions(Server server, SessionRegistry sessions, Supplier<Settings> settings,
                        Supplier<Messages> messages, Seat seat, Platform platform, Scheduler scheduler) {
        this.server = Objects.requireNonNull(server, "server");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.seat = Objects.requireNonNull(seat, "seat");
        this.platform = Objects.requireNonNull(platform, "platform");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * Registers the handlers for events that not every supported version has (pickup, off-hand swap, dismount,
     * command list) through {@link Platform}, with this object as the owning listener. Integration calls it once,
     * right after {@code registerEvents(restrictions, plugin)}. Package C implements it.
     */
    public void registerPlatformEvents() {
        platform.registerPickupBlocker(this, p -> p != null && sessions.isHeld(p.getUniqueId()));
        platform.registerSwapHandsBlocker(this, p -> p != null && sessions.isHeld(p.getUniqueId()));
        dismountSupport = platform.registerDismountHandler(this, this::onDismount);
        platform.registerCommandListFilter(this, this::filterCommandList);
    }

    /**
     * Name of the hooked login plugin (Integration passes {@code "AuthMe"} when the AuthMe hook is active), whose
     * commands AWAITING_LOGIN_PLUGIN players may use; null = none.
     *
     * @param pluginName plugin name as in its plugin.yml, or null
     */
    public void setLoginPlugin(String pluginName) {
        this.loginPlugin = pluginName == null ? null : pluginName.toLowerCase(Locale.ROOT);
    }

    /**
     * A5.1.2: AuthMe is installed but {@code authme-support} is false, so the Discord check starts at join while AuthMe
     * still holds the player for its password. Without this, each plugin blocks the other's command and the player
     * can never pass. With it, the login-step commands of that plugin ({@link #LOGIN_STEP_COMMANDS}, owned by it or
     * by nobody) pass for CHALLENGE and LINK_REQUIRED holds too. Integration sets it at enable; null = off.
     *
     * @param pluginName plugin name as in its plugin.yml, or null
     */
    public void setUnhookedLoginPlugin(String pluginName) {
        this.unhookedLoginPlugin = pluginName == null ? null : pluginName.toLowerCase(Locale.ROOT);
    }

    /** @return number of players with rate-limit state (only held players ever get one; tests, v3 defect 10) */
    int textStateSize() {
        return lastText.size();
    }

    /** Tests: forget the rate-limit state of a player, so the next blocked text is sent at once. */
    void lastTextResetForTests(UUID id) {
        lastText.remove(id);
    }

    /** @return what the dismount handler can achieve on this server (after {@link #registerPlatformEvents()}) */
    Platform.DismountSupport dismountSupport() {
        return dismountSupport;
    }

    // ------------------------------------------------------------------ platform handlers

    /** Dismount handler (registered through the platform, LOWEST). Package-private for tests. */
    boolean onDismount(Entity rider, Entity vehicle) {
        if (!(rider instanceof Player)) {
            return false;
        }
        Player player = (Player) rider;
        if (!sessions.isHeld(player.getUniqueId()) || !seat.isSeat(vehicle)) {
            return false;
        }
        if (dismountSupport != Platform.DismountSupport.CANCELLABLE) {
            resitLater(player);
        }
        return true;
    }

    /** Command list filter (PlayerCommandSendEvent through the platform). Package-private for tests. */
    void filterCommandList(Player player, Collection<String> labels) {
        if (player == null || labels == null) {
            return;
        }
        AuthSession.Kind kind = heldKind(player.getUniqueId());
        if (kind == null) {
            return;
        }
        String probeArgument = kind == AuthSession.Kind.LINK_REQUIRED ? " link" : "";
        for (Iterator<String> it = labels.iterator(); it.hasNext(); ) {
            String label = it.next();
            if (label == null || !commandAllowed(kind, "/" + label + probeArgument)) {
                it.remove();
            }
        }
    }

    // ------------------------------------------------------------------ movement and position

    /**
     * Movement that changes the block (x, y, z or world) is turned back to the old position; head rotation passes
     * unchanged. For a blocked move, keep the new yaw and pitch in the corrected destination.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        AuthSession.Kind kind = heldKind(player.getUniqueId());
        if (kind == null) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || sameBlock(from, to)) {
            return;
        }
        Location back = from.clone();
        back.setYaw(to.getYaw());
        back.setPitch(to.getPitch());
        event.setTo(back);
        // Legacy CraftBukkit handles a changed destination by teleporting the player, ejecting them
        // and forcing a new seat. A cancelled move corrects the passenger without that teleport.
        // Keep the corrected destination too, in case another listener uncancels the move.
        if (!platform.has(Capability.ADD_PASSENGER) && seat.isSeated(player)) {
            event.setCancelled(true);
        } else if (dismountSupport == Platform.DismountSupport.NONE && isSeatedKind(kind)) {
            seat.sit(player);
        }
        blocked(player, kind, false, true, null); // a CHALLENGE player is not told (v3 had no movement text)
    }

    /** Teleports the held player starts (ender pearl, portal, spectating, ...) are cancelled; see the cause list. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getCause() != null && PLAYER_TELEPORT_CAUSES.contains(event.getCause().name())
                && sessions.isHeld(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** Portals: never for a held player. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPortal(PlayerPortalEvent event) {
        if (sessions.isHeld(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /**
     * A teleport that really happens (a plugin or command moved the held player): stand up first, so the
     * teleport neither fails on a passenger nor leaves the stand behind, and sit down again at the destination
     * one tick later.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleportDone(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (seat.hasStand(player) && sessions.isHeld(player.getUniqueId())) {
            seat.stand(player);
            resitLater(player);
        }
    }

    /** World change (backstop for teleports that bypassed the event): new stand in the new world. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (seat.hasStand(player)) {
            seat.stand(player);
            resitLater(player);
        }
    }

    /** Death (only possible through a plugin that sets the health directly): no stand for a dead player. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onDeath(PlayerDeathEvent event) {
        seat.stand(event.getEntity());
    }

    /** Respawn of a still held player (also a player who joined dead): seat again after the respawn. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (isSeatedKind(heldKind(player.getUniqueId()))) {
            resitLater(player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVelocity(PlayerVelocityEvent event) {
        if (sessions.isHeld(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (isHeld(event.getEntered())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBedEnter(PlayerBedEnterEvent event) {
        cancelFor(event.getPlayer(), event, false);
    }

    // ------------------------------------------------------------------ chat and commands

    /** Async chat: cancelled on its own thread; the text goes to the server thread through the scheduler. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        AuthSession.Kind kind = heldKind(player.getUniqueId());
        if (kind == null) {
            return;
        }
        if (challengeWhitelisted(kind, settingsWhitelists().chatWords(), event.getMessage())) {
            return; // v3 canceled-events.chat-use.whitelisted-words: exact message
        }
        event.setCancelled(true);
        blocked(player, kind, false, true, MessageKeys.CHALLENGE_BLOCKED_CHAT);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        AuthSession.Kind kind = heldKind(player.getUniqueId());
        if (kind == null || commandAllowed(kind, event.getMessage())) {
            return;
        }
        event.setCancelled(true);
        blocked(player, kind, true, true, MessageKeys.CHALLENGE_BLOCKED_COMMAND);
    }

    // ------------------------------------------------------------------ world interaction

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockBreak(BlockBreakEvent event) {
        if (!whitelisted(event.getPlayer(), settingsWhitelists().breakBlocks(),
                name(event.getBlock() == null ? null : event.getBlock().getType()))) {
            cancelFor(event.getPlayer(), event, true, MessageKeys.CHALLENGE_BLOCKED_BREAK);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (!whitelisted(event.getPlayer(), settingsWhitelists().placeBlocks(),
                name(event.getBlockPlaced() == null ? null : event.getBlockPlaced().getType()))) {
            cancelFor(event.getPlayer(), event, true, MessageKeys.CHALLENGE_BLOCKED_PLACE);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBlockDamage(BlockDamageEvent event) {
        cancelFor(event.getPlayer(), event, false);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onSignChange(SignChangeEvent event) {
        cancelFor(event.getPlayer(), event, false);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onBucketFill(PlayerBucketFillEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (whitelisted(event.getPlayer(), settingsWhitelists().interactActions(), name(event.getAction()))) {
            return; // v3 canceled-events.player-interact.whitelisted-actions (default PHYSICAL)
        }
        // stepping on a pressure plate is cancelled without a text (it would repeat every tick)
        cancelFor(event.getPlayer(), event, event.getAction() != Action.PHYSICAL);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteractAtEntity(PlayerInteractAtEntityEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    /** Held players may not touch armor stands, and nobody may manipulate a seat stand. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        if (seat.isSeat(event.getRightClicked())) {
            event.setCancelled(true);
        }
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHangingPlace(HangingPlaceEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        Player player = playerOf(event.getRemover());
        if (player != null) {
            cancelFor(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleDamage(VehicleDamageEvent event) {
        Player player = playerOf(event.getAttacker());
        if (player != null) {
            cancelFor(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleDestroy(VehicleDestroyEvent event) {
        Player player = playerOf(event.getAttacker());
        if (player != null) {
            cancelFor(player, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onShear(PlayerShearEntityEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onFish(PlayerFishEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onLeash(PlayerLeashEntityEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onUnleash(PlayerUnleashEntityEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onEditBook(PlayerEditBookEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onConsume(PlayerItemConsumeEvent event) {
        cancelFor(event.getPlayer(), event, true);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        Player shooter = playerOf(event.getEntity());
        if (shooter != null) {
            cancelFor(shooter, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onShootBow(EntityShootBowEvent event) {
        if (isHeld(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ inventory

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent event) {
        HumanEntity who = event.getWhoClicked();
        if (who instanceof Player) {
            org.bukkit.inventory.ItemStack item = event.getCurrentItem();
            if (item != null && whitelisted((Player) who, settingsWhitelists().clickMaterials(), name(item.getType()))) {
                return; // v3 canceled-events.inventory-click.whitelisted-materials
            }
            cancelFor((Player) who, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent event) {
        HumanEntity who = event.getWhoClicked();
        if (who instanceof Player) {
            cancelFor((Player) who, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInventoryOpen(InventoryOpenEvent event) {
        HumanEntity who = event.getPlayer();
        if (who instanceof Player) {
            if (event.getInventory() != null && whitelisted((Player) who, settingsWhitelists().inventoryTypes(),
                    name(event.getInventory().getType()))) {
                return; // v3 canceled-events.inventory-open.whitelisted-inventory-types
            }
            cancelFor((Player) who, event, true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDrop(PlayerDropItemEvent event) {
        if (!whitelisted(event.getPlayer(), settingsWhitelists().dropMaterials(),
                name(event.getItemDrop() == null || event.getItemDrop().getItemStack() == null ? null
                : event.getItemDrop().getItemStack().getType()))) {
            cancelFor(event.getPlayer(), event, true, MessageKeys.CHALLENGE_BLOCKED_DROP);
        }
    }

    // ------------------------------------------------------------------ damage, hunger, mobs

    /**
     * Damage received by a held player (void, lava, fall, drowning, mobs, players, projectiles, /kill), damage
     * dealt by a held player directly or through a projectile, and any damage to a seat stand (always, so a stand
     * without the invulnerable flag on 1.8.8 cannot be destroyed either).
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onDamage(EntityDamageEvent event) {
        Entity victim = event.getEntity();
        if (isHeld(victim) || seat.isSeat(victim)) {
            event.setCancelled(true);
        }
        if (event instanceof EntityDamageByEntityEvent) {
            Player attacker = playerOf(((EntityDamageByEntityEvent) event).getDamager());
            if (attacker != null) {
                cancelFor(attacker, event, true);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onCombust(EntityCombustEvent event) {
        if (isHeld(event.getEntity()) || seat.isSeat(event.getEntity())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onFoodChange(FoodLevelChangeEvent event) {
        HumanEntity who = event.getEntity();
        if (who instanceof Player && sessions.isHeld(who.getUniqueId())
                && event.getFoodLevel() < ((Player) who).getFoodLevel()) {
            event.setCancelled(true);
        }
    }

    /** Mobs do not target a held player (no crowding, no creeper explosions next to them). */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onTarget(EntityTargetEvent event) {
        if (isHeld(event.getTarget())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onQuit(PlayerQuitEvent event) {
        lastText.remove(event.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------------------ rules

    /**
     * The command rule of the class doc. Package-private for tests.
     *
     * @param kind holding kind
     * @param line raw command line
     * @return true if a player held as {@code kind} may run it
     */
    boolean commandAllowed(AuthSession.Kind kind, String line) {
        String label = CommandWhitelist.rootLabel(line);
        if (label.isEmpty()) {
            return false;
        }
        boolean main = CommandWhitelist.MAIN_LABELS.contains(label);
        boolean labelAllowed;
        switch (kind) {
            case LINK_REQUIRED: {
                String[] args = CommandWhitelist.arguments(line);
                // "enable" is the Discord2FA 3 name of "link" (A4 item 4)
                labelAllowed = (main && args.length > 0 && ("link".equalsIgnoreCase(args[0])
                        || "enable".equalsIgnoreCase(args[0]))) || unhookedLoginStep(main, label, line);
                break;
            }
            case CHALLENGE:
                labelAllowed = CommandWhitelist.AUTH_LABELS.contains(label) || (!main && whitelisted(line))
                        || unhookedLoginStep(main, label, line);
                break;
            case AWAITING_LOGIN_PLUGIN:
                labelAllowed = !main && loginPlugin != null && loginStep(label, line)
                        && (ownedByLoginPlugin(label) || unownedBare(label, line));
                break;
            default:
                labelAllowed = false;
        }
        return labelAllowed && namespaceAllowed(label, CommandWhitelist.namespace(line));
    }

    /** AuthMe uses the same roots for login and account management. Limit both hold paths to login steps. */
    private boolean loginStep(String label, String line) {
        String command = commandName(label);
        if (!LOGIN_STEP_COMMANDS.contains(command)) {
            return false;
        }
        if ("email".equals(command)) {
            String[] args = CommandWhitelist.arguments(line);
            return args.length > 0 && ("recover".equalsIgnoreCase(args[0]) || "code".equalsIgnoreCase(args[0])
                    || "setpassword".equalsIgnoreCase(args[0]));
        }
        if ("totp".equals(command)) {
            String[] args = CommandWhitelist.arguments(line);
            return args.length > 0 && ("code".equalsIgnoreCase(args[0])
                    || (args.length == 1 && args[0].matches("[0-9]{6}")));
        }
        return true;
    }

    /** A5.1.2: a login-step command of the installed but unhooked login plugin (see {@link #setUnhookedLoginPlugin}). */
    private boolean unhookedLoginStep(boolean main, String label, String line) {
        String plugin = unhookedLoginPlugin;
        if (main || plugin == null || !loginStep(label, line)) {
            return false;
        }
        String owner = ownerOf(label);
        return (owner != null && owner.equals(plugin)) || unownedBare(label, line);
    }

    private boolean whitelisted(String line) {
        Settings current = settings.get();
        return current != null && CommandWhitelist.isAllowed(line, current.allowedCommands());
    }

    private boolean ownedByLoginPlugin(String label) {
        String plugin = loginPlugin;
        if (plugin == null) {
            return false;
        }
        String owner = ownerOf(label);
        return owner != null && owner.equals(plugin);
    }

    /**
     * Fallback for a login plugin that registers its commands outside plugin.yml (AuthMe 6.x platform jars were not
     * inspected; a Paper plugin can register Brigadier commands that {@code getPluginCommand} does not see): a
     * login-step label that no plugin owns passes bare, never namespaced. A label owned by ANOTHER plugin never
     * passes.
     */
    private boolean unownedBare(String label, String line) {
        if (!CommandWhitelist.namespace(line).isEmpty()) {
            return false;
        }
        try {
            return server.getPluginCommand(label) == null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** @return the lower-cased name of the command behind {@code label} (alias → command), or the label itself */
    private String commandName(String label) {
        try {
            PluginCommand command = server.getPluginCommand(label);
            String name = command == null ? null : command.getName();
            return name == null ? label : name.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return label;
        }
    }

    private boolean namespaceAllowed(String label, String namespace) {
        if (namespace.isEmpty()) {
            return true;
        }
        String owner = ownerOf(label);
        return owner != null && owner.equals(namespace);
    }

    /** @return lower-cased name of the plugin owning {@code label}, or null (vanilla, unknown, lookup failed) */
    private String ownerOf(String label) {
        try {
            PluginCommand command = server.getPluginCommand(label);
            if (command == null || command.getPlugin() == null) {
                return null;
            }
            return command.getPlugin().getName().toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ helpers

    private AuthSession.Kind heldKind(UUID id) {
        AuthSession s = sessions.byPlayer(id).orElse(null);
        return s != null && s.kind().holdsPlayer() ? s.kind() : null;
    }

    private static boolean isSeatedKind(AuthSession.Kind kind) {
        return kind == AuthSession.Kind.CHALLENGE || kind == AuthSession.Kind.LINK_REQUIRED;
    }

    private boolean isHeld(Entity entity) {
        return entity instanceof Player && sessions.isHeld(entity.getUniqueId());
    }

    /** @return the player behind an entity: the player itself or the player who shot a projectile */
    private static Player playerOf(Entity entity) {
        if (entity instanceof Player) {
            return (Player) entity;
        }
        if (entity instanceof Projectile) {
            ProjectileSource shooter = ((Projectile) entity).getShooter();
            if (shooter instanceof Player) {
                return (Player) shooter;
            }
        }
        return null;
    }

    private static boolean sameBlock(Location a, Location b) {
        return a.getBlockX() == b.getBlockX() && a.getBlockY() == b.getBlockY() && a.getBlockZ() == b.getBlockZ()
                && Objects.equals(a.getWorld(), b.getWorld());
    }

    private void cancelFor(Player player, org.bukkit.event.Cancellable event, boolean text) {
        cancelFor(player, event, text, null);
    }

    /**
     * @param text         a LINK_REQUIRED player gets {@code v4-messages.link.blocked-action}
     * @param challengeKey the v3 text for a CHALLENGE player ({@code messages.event-messages.*}); null = silent, as
     *                     v3 was for every event without such a text
     */
    private void cancelFor(Player player, org.bukkit.event.Cancellable event, boolean text, String challengeKey) {
        if (player == null) {
            return;
        }
        AuthSession.Kind kind = heldKind(player.getUniqueId());
        if (kind == null) {
            return;
        }
        event.setCancelled(true);
        blocked(player, kind, false, text, challengeKey);
    }

    /** @return the current v3 whitelists (never null) */
    private Settings.Whitelists settingsWhitelists() {
        Settings current = settings.get();
        return current == null ? Settings.Whitelists.NONE : current.whitelists();
    }

    /**
     * A v3 {@code canceled-events.*} whitelist applies to players waiting for verification (CHALLENGE) only, never
     * to LINK_REQUIRED or AWAITING_LOGIN_PLUGIN holds (A4 item 5; security rule 7).
     */
    private boolean whitelisted(Player player, java.util.List<String> list, String name) {
        return player != null && challengeWhitelisted(heldKind(player.getUniqueId()), list, name);
    }

    /** @return the enum constant's name, or null (mocked or unusual events carry no type) */
    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static boolean challengeWhitelisted(AuthSession.Kind kind, java.util.List<String> list, String value) {
        return kind == AuthSession.Kind.CHALLENGE && value != null && list.contains(value);
    }

    private void resitLater(Player player) {
        UUID id = player.getUniqueId();
        scheduler.runLater(() -> {
            if (player.isOnline() && isSeatedKind(heldKind(id))) {
                seat.sit(player);
            }
        }, 1);
    }

    /**
     * Rate-limited blocked text (no text for AWAITING_LOGIN_PLUGIN); server thread only for the send. CHALLENGE: the
     * v3 per-event text {@code challengeKey} (none = silent); LINK_REQUIRED: {@code v4-messages.link.blocked-*} when {@code text}.
     */
    private void blocked(Player player, AuthSession.Kind kind, boolean command, boolean text, String challengeKey) {
        String key;
        if (kind == AuthSession.Kind.CHALLENGE) {
            key = challengeKey;
        } else if (kind == AuthSession.Kind.LINK_REQUIRED && (command || text)) {
            // A5.1.6: never "type /discord2fa enable" while self-service is off (an administrator links the player)
            Settings current = settings.get();
            // A7.3 (LinkPolicy decision point a)
            boolean selfService = io.github.eylexlive.discord2fa.core.LinkPolicy.requiredMaySelfLink(
                    current == null || current.linking().selfService());
            key = command ? (selfService ? MessageKeys.LINK_BLOCKED_COMMAND : MessageKeys.LINK_BLOCKED_COMMAND_ADMIN)
                    : (selfService ? MessageKeys.LINK_BLOCKED_ACTION : MessageKeys.LINK_BLOCKED_ACTION_ADMIN);
        } else {
            return;
        }
        if (key == null) {
            return;
        }
        UUID id = player.getUniqueId();
        long now = System.nanoTime();
        Long last = lastText.get(id);
        if (!command && last != null && now - last < TEXT_INTERVAL_NANOS) {
            return;
        }
        lastText.put(id, now);
        Runnable send = () -> {
            if (player.isOnline() && sessions.isHeld(id)) {
                Messages m = messages.get();
                if (m != null) {
                    m.send(player, key);
                }
            }
        };
        if (scheduler.isServerThread()) {
            send.run();
        } else {
            scheduler.runSync(send);
        }
    }
}
