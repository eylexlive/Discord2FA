package io.github.eylexlive.discord2fa.compat;

import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The detected {@link Platform} (spec A1.3). The constructor looks up every {@link ReflectiveApi} element once
 * with the plugin's class loader, logs each result at {@code FINE} and a one-line summary at {@code INFO}, and
 * derives the {@link Capability} set. Nothing here parses a version string.
 */
public final class BukkitPlatform implements Platform {

    /** Name of the legacy seat ledger in the plugin's data folder. */
    public static final String LEDGER_FILE = "seats.ledger";

    private final Plugin plugin;
    private final Logger logger;
    private final Set<Capability> capabilities;
    private final Object seatKey;
    private final Object byteType;
    private final SeatLedger ledger;
    /** Stands spawned by this enable and not yet removed (the chunk sweep never touches them). */
    private final Set<UUID> live = ConcurrentHashMap.newKeySet();

    /**
     * Detects the platform. Call once, first thing in {@code onEnable}, on the server thread.
     *
     * @param plugin the plugin (class loader, data folder, event registration, metadata owner)
     * @param logger plugin logger
     */
    public BukkitPlatform(Plugin plugin, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.logger = Objects.requireNonNull(logger, "logger");
        ClassLoader loader = plugin.getClass().getClassLoader();
        for (ApiElement e : ReflectiveApi.all()) {
            boolean present = e.resolve(loader);
            logger.fine("compat lookup " + e.describe() + " -> " + (present ? "present" : "absent ("
                    + e.failure() + "); " + e.whenAbsent()));
        }
        EnumSet<Capability> caps = EnumSet.noneOf(Capability.class);
        for (Capability c : Capability.values()) {
            boolean all = true;
            for (ApiElement e : c.requires()) {
                all &= e.isPresent();
            }
            if (all) {
                caps.add(c);
            }
        }
        this.capabilities = Collections.unmodifiableSet(caps);

        Object key = null;
        Object type = null;
        if (caps.contains(Capability.PDC_TAGS)) {
            try {
                key = ReflectiveApi.NAMESPACED_KEY_NEW.constructor().newInstance(plugin, SEAT_KEY);
                type = ReflectiveApi.PDT_BYTE.field().get(null);
            } catch (ReflectiveOperationException | RuntimeException e) {
                logger.log(Level.FINE, "compat: PDC key could not be created, PDC tags disabled", e);
                key = null;
                type = null;
            }
        }
        this.seatKey = key;
        this.byteType = type;
        boolean persistentTag = seatKey != null || caps.contains(Capability.SCOREBOARD_TAGS);
        this.ledger = persistentTag ? null
                : new SeatLedger(new File(plugin.getDataFolder(), LEDGER_FILE), logger);

        List<String> missing = new ArrayList<>();
        for (Capability c : Capability.values()) {
            if (!caps.contains(c)) {
                missing.add(c.name());
            }
        }
        logger.info("Server " + serverVersion() + "; optional API found: " + caps + "; not available: " + missing
                + (ledger != null ? "; seat stands tracked in " + LEDGER_FILE : ""));
    }

    // ------------------------------------------------------------------ detection

    @Override
    public boolean has(Capability capability) {
        return capabilities.contains(capability);
    }

    @Override
    public Set<Capability> capabilities() {
        return capabilities;
    }

    @Override
    public String serverVersion() {
        Server s = plugin.getServer();
        return s.getName() + " " + s.getVersion() + " (API " + s.getBukkitVersion() + ")";
    }

    // ------------------------------------------------------------------ seat

    @Override
    public ArmorStand spawnSeat(Location location) {
        World world = location == null ? null : location.getWorld();
        if (world == null) {
            return null;
        }
        ArmorStand stand;
        try {
            stand = world.spawn(location, ArmorStand.class);
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat stand could not be spawned", e);
            return null;
        }
        if (stand == null) {
            return null;
        }
        if (!stand.isValid()) {
            stand.remove();
            logger.fine("Seat stand spawn was cancelled");
            return null;
        }
        try {
            stand.setVisible(false);
            stand.setGravity(false);
            stand.setMarker(true);
            invokeIfPresent(ReflectiveApi.ENTITY_SET_INVULNERABLE, stand, Boolean.TRUE);
            invokeIfPresent(ReflectiveApi.ENTITY_SET_SILENT, stand, Boolean.TRUE);
            invokeIfPresent(ReflectiveApi.ENTITY_SET_PERSISTENT, stand, Boolean.FALSE);
            tag(stand);
            live.add(stand.getUniqueId());
            return stand;
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat stand could not be prepared; removed", e);
            removeSeat(stand);
            return null;
        }
    }

    @Override
    public boolean mount(Entity vehicle, Entity passenger) {
        if (vehicle == null || passenger == null) {
            return false;
        }
        if (has(Capability.ADD_PASSENGER)) {
            Object r = invoke(ReflectiveApi.ENTITY_ADD_PASSENGER, vehicle, passenger);
            return Boolean.TRUE.equals(r);
        }
        return vehicle.setPassenger(passenger);
    }

    private void tag(Entity stand) {
        stand.setMetadata(SEAT_TAG, new FixedMetadataValue(plugin, Boolean.TRUE));
        if (seatKey != null) {
            Object pdc = invoke(ReflectiveApi.ENTITY_GET_PDC, stand);
            invoke(ReflectiveApi.PDC_SET, pdc, seatKey, byteType, (byte) 1);
        }
        if (has(Capability.SCOREBOARD_TAGS)) {
            invoke(ReflectiveApi.ENTITY_ADD_TAG, stand, SEAT_TAG);
        }
        if (ledger != null) {
            ledger.add(stand.getUniqueId());
        }
    }

    @Override
    public boolean isSeat(Entity entity) {
        if (!(entity instanceof ArmorStand)) {
            return false;
        }
        for (MetadataValue v : entity.getMetadata(SEAT_TAG)) {
            if (v.getOwningPlugin() == plugin) {
                return true;
            }
        }
        try {
            if (seatKey != null) {
                Object pdc = invoke(ReflectiveApi.ENTITY_GET_PDC, entity);
                if (Boolean.TRUE.equals(invoke(ReflectiveApi.PDC_HAS, pdc, seatKey, byteType))) {
                    return true;
                }
            }
            if (has(Capability.SCOREBOARD_TAGS)) {
                Object tags = invoke(ReflectiveApi.ENTITY_GET_TAGS, entity);
                return tags instanceof Set && ((Set<?>) tags).contains(SEAT_TAG);
            }
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat tag check failed", e);
        }
        return false;
    }

    @Override
    public void untagSeat(Entity stand) {
        if (stand == null) {
            return;
        }
        stand.removeMetadata(SEAT_TAG, plugin);
        try {
            if (seatKey != null) {
                Object pdc = invoke(ReflectiveApi.ENTITY_GET_PDC, stand);
                invoke(ReflectiveApi.PDC_REMOVE, pdc, seatKey);
            }
            if (has(Capability.SCOREBOARD_TAGS)) {
                invoke(ReflectiveApi.ENTITY_REMOVE_TAG, stand, SEAT_TAG);
            }
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat untag failed", e);
        }
    }

    @Override
    public void removeSeat(Entity stand) {
        if (stand == null) {
            return;
        }
        UUID id = stand.getUniqueId();
        untagSeat(stand);
        try {
            stand.eject();
            stand.remove();
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Seat stand removal failed", e);
        }
        live.remove(id);
        if (ledger != null) {
            ledger.remove(id);
        }
    }

    @Override
    public int removeAllSeats(Server server) {
        int removed = 0;
        for (World world : server.getWorlds()) {
            for (ArmorStand stand : world.getEntitiesByClass(ArmorStand.class)) {
                if (isSeat(stand) || (ledger != null && ledger.contains(stand.getUniqueId()))) {
                    removeSeat(stand);
                    removed++;
                }
            }
        }
        if (removed > 0) {
            logger.info("Removed " + removed + " leftover seat stand(s)");
        }
        return removed;
    }

    @Override
    public boolean registerSeatSweeper(Listener owner) {
        if (has(Capability.PERSISTENT_FLAG)) {
            return false;
        }
        register(owner, ChunkLoadEvent.class, EventPriority.MONITOR, e -> {
            for (Entity entity : ((ChunkLoadEvent) e).getChunk().getEntities()) {
                if (entity instanceof ArmorStand && !live.contains(entity.getUniqueId())
                        && (isSeat(entity) || (ledger != null && ledger.contains(entity.getUniqueId())))) {
                    removeSeat(entity);
                    logger.fine("Removed a leftover seat stand from a loaded chunk");
                }
            }
        });
        return true;
    }

    // ------------------------------------------------------------------ events

    @Override
    public DismountSupport registerDismountHandler(Listener owner, DismountHandler handler) {
        Objects.requireNonNull(handler, "handler");
        final ApiElement vehicleGetter;
        final Class<?> eventType;
        final boolean cancellable;
        if (has(Capability.BUKKIT_DISMOUNT_EVENT)) {
            eventType = ReflectiveApi.BUKKIT_DISMOUNT_EVENT.type();
            vehicleGetter = ReflectiveApi.BUKKIT_DISMOUNT_VEHICLE;
            cancellable = true;
        } else if (has(Capability.SPIGOT_DISMOUNT_EVENT)) {
            eventType = ReflectiveApi.SPIGOT_DISMOUNT_EVENT.type();
            vehicleGetter = ReflectiveApi.SPIGOT_DISMOUNT_VEHICLE;
            cancellable = has(Capability.SPIGOT_DISMOUNT_CANCELLABLE);
        } else {
            logger.fine("compat: no dismount event on this server");
            return DismountSupport.NONE;
        }
        register(owner, eventType.asSubclass(Event.class), EventPriority.LOWEST, e -> {
            Entity rider = ((EntityEvent) e).getEntity();
            Entity vehicle = (Entity) invoke(vehicleGetter, e);
            if (handler.onDismount(rider, vehicle) && cancellable) {
                ((Cancellable) e).setCancelled(true);
            }
        });
        logger.fine("compat: dismount handler on " + eventType.getName() + (cancellable ? "" : " (notify-only)"));
        return cancellable ? DismountSupport.CANCELLABLE : DismountSupport.NOTIFY_ONLY;
    }

    @Override
    public boolean registerPickupBlocker(Listener owner, Predicate<Player> cancelFor) {
        Objects.requireNonNull(cancelFor, "cancelFor");
        if (has(Capability.ENTITY_PICKUP_EVENT)) {
            register(owner, ReflectiveApi.ENTITY_PICKUP_EVENT.type().asSubclass(Event.class), EventPriority.LOWEST,
                    e -> {
                        Entity who = ((EntityEvent) e).getEntity();
                        if (who instanceof Player && cancelFor.test((Player) who)) {
                            ((Cancellable) e).setCancelled(true);
                        }
                    });
            return true;
        }
        if (has(Capability.PLAYER_PICKUP_EVENT)) {
            register(owner, ReflectiveApi.PLAYER_PICKUP_EVENT.type().asSubclass(Event.class), EventPriority.LOWEST,
                    e -> {
                        if (cancelFor.test(((PlayerEvent) e).getPlayer())) {
                            ((Cancellable) e).setCancelled(true);
                        }
                    });
            return true;
        }
        return false;
    }

    @Override
    public boolean registerSwapHandsBlocker(Listener owner, Predicate<Player> cancelFor) {
        Objects.requireNonNull(cancelFor, "cancelFor");
        if (!has(Capability.SWAP_HANDS_EVENT)) {
            return false;
        }
        register(owner, ReflectiveApi.SWAP_HANDS_EVENT.type().asSubclass(Event.class), EventPriority.LOWEST, e -> {
            if (cancelFor.test(((PlayerEvent) e).getPlayer())) {
                ((Cancellable) e).setCancelled(true);
            }
        });
        return true;
    }

    @Override
    public boolean registerCommandListFilter(Listener owner, BiConsumer<Player, Collection<String>> filter) {
        Objects.requireNonNull(filter, "filter");
        if (!has(Capability.COMMAND_SEND_EVENT)) {
            return false;
        }
        register(owner, ReflectiveApi.COMMAND_SEND_EVENT.type().asSubclass(Event.class), EventPriority.LOWEST, e -> {
            @SuppressWarnings("unchecked")
            Collection<String> commands = (Collection<String>) invoke(ReflectiveApi.COMMAND_SEND_COMMANDS, e);
            filter.accept(((PlayerEvent) e).getPlayer(), commands);
        });
        return true;
    }

    @Override
    public void refreshCommands(Player player) {
        if (player != null && has(Capability.UPDATE_COMMANDS)) {
            invoke(ReflectiveApi.PLAYER_UPDATE_COMMANDS, player);
        }
    }

    private void register(Listener owner, Class<? extends Event> type, EventPriority priority, Consumer<Event> body) {
        Objects.requireNonNull(owner, "owner");
        EventExecutor executor = (listener, event) -> {
            if (type.isInstance(event)) {
                body.accept(event);
            }
        };
        plugin.getServer().getPluginManager().registerEvent(type, owner, priority, executor, plugin, false);
    }

    // ------------------------------------------------------------------ presentation

    @Override
    @SuppressWarnings("deprecation")
    public boolean sendTitle(Player player, String title, String subtitle, int fadeInTicks, int stayTicks,
                             int fadeOutTicks) {
        String t = title == null ? "" : title;
        String s = subtitle == null ? "" : subtitle;
        if (has(Capability.TITLE_TIMINGS)) {
            invoke(ReflectiveApi.PLAYER_SEND_TITLE_TIMED, player, t, s, fadeInTicks, stayTicks, fadeOutTicks);
        } else {
            player.sendTitle(t, s);
        }
        return true;
    }

    @Override
    public boolean sendActionBar(Player player, String text) {
        if (!has(Capability.ACTION_BAR)) {
            return false;
        }
        try {
            Object components = invoke(ReflectiveApi.TEXT_FROM_LEGACY, null, text == null ? "" : text);
            Object type = ReflectiveApi.CHAT_TYPE_ACTION_BAR.field().get(null);
            invoke(ReflectiveApi.SPIGOT_SEND_TYPED, player.spigot(), type, components);
            return true;
        } catch (IllegalAccessException | RuntimeException e) {
            logger.log(Level.FINE, "Action bar failed", e);
            return false;
        }
    }

    @Override
    public boolean playSound(Player player, Cue cue) {
        if (player == null || cue == null) {
            return false;
        }
        ApiElement[] chain = cue == Cue.SUCCESS
                ? new ApiElement[] {ReflectiveApi.SOUND_ORB_PICKUP, ReflectiveApi.SOUND_ORB_PICKUP_V18}
                : new ApiElement[] {ReflectiveApi.SOUND_NOTE_BASS, ReflectiveApi.SOUND_NOTE_BASS_V19,
                        ReflectiveApi.SOUND_NOTE_BASS_V18};
        for (ApiElement e : chain) {
            if (!e.isPresent()) {
                continue;
            }
            try {
                Object sound = e.field().get(null);
                if (sound instanceof org.bukkit.Sound) {
                    player.playSound(player.getLocation(), (org.bukkit.Sound) sound, 1.0f,
                            cue == Cue.SUCCESS ? 1.0f : 0.8f);
                    return true;
                }
            } catch (IllegalAccessException | RuntimeException | LinkageError ex) {
                logger.log(Level.FINE, "Sound " + e.name() + " failed", ex);
            }
        }
        return false;
    }

    @Override
    public String colorize(String text) {
        if (text == null) {
            return null;
        }
        return ChatColor.translateAlternateColorCodes('&', Colors.translateHex(text, has(Capability.HEX_COLORS)));
    }

    @Override
    public io.github.eylexlive.discord2fa.core.ProxySetup detectProxy() {
        try {
            return ProxyDetector.detect(plugin.getServer(), new java.io.File("").getAbsoluteFile(), logger);
        } catch (RuntimeException e) {
            logger.log(java.util.logging.Level.FINE, "Proxy detection failed", e);
            return io.github.eylexlive.discord2fa.core.ProxySetup.NONE;
        }
    }

    @Override
    public void close() {
        live.clear();
        if (ledger != null) {
            ledger.close();
        }
    }

    // ------------------------------------------------------------------ reflection helpers

    private void invokeIfPresent(ApiElement element, Object target, Object... args) {
        if (element.isPresent()) {
            invoke(element, target, args);
        }
    }

    private static Object invoke(ApiElement element, Object target, Object... args) {
        try {
            return element.method().invoke(target, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new IllegalStateException(element.describe(), cause);
        } catch (IllegalAccessException | NullPointerException e) {
            throw new IllegalStateException(element.describe() + " not usable", e);
        }
    }
}
