package io.github.eylexlive.discord2fa.compat;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static io.github.eylexlive.discord2fa.compat.ReflectiveApi.*;

/**
 * Optional server features, each detected once at enable from the presence of ALL its {@link ApiElement}s
 * (feature detection, never version-string parsing; spec A1.3). The version matrix prints one row per
 * capability, so the per-version degradations in {@code docs/v4-notes/P.md} follow from the jars.
 */
public enum Capability {
    /** Seat stand can be made invulnerable. */
    INVULNERABLE_FLAG(ENTITY_SET_INVULNERABLE),
    /** Seat stand can be made silent. */
    SILENT_FLAG(ENTITY_SET_SILENT),
    /** Seat stand can be made non-persistent (not saved with the chunk). */
    PERSISTENT_FLAG(ENTITY_SET_PERSISTENT),
    /** {@code PersistentDataContainer} tag {@code discord2fa:seat}. */
    PDC_TAGS(ENTITY_GET_PDC, NAMESPACED_KEY_NEW, PDC_SET, PDC_HAS, PDC_REMOVE, PDT_BYTE),
    /** Scoreboard tag {@code discord2fa_seat}. */
    SCOREBOARD_TAGS(ENTITY_ADD_TAG, ENTITY_REMOVE_TAG, ENTITY_GET_TAGS),
    /** {@code Entity#addPassenger} (else {@code setPassenger}). */
    ADD_PASSENGER(ENTITY_ADD_PASSENGER),
    /** Cancellable {@code org.bukkit.event.entity.EntityDismountEvent}. */
    BUKKIT_DISMOUNT_EVENT(ReflectiveApi.BUKKIT_DISMOUNT_EVENT, BUKKIT_DISMOUNT_HANDLERS, BUKKIT_DISMOUNT_VEHICLE,
            BUKKIT_DISMOUNT_CANCELLABLE),
    /** {@code org.spigotmc.event.entity.EntityDismountEvent} (notify-only unless {@link #SPIGOT_DISMOUNT_CANCELLABLE}). */
    SPIGOT_DISMOUNT_EVENT(ReflectiveApi.SPIGOT_DISMOUNT_EVENT, SPIGOT_DISMOUNT_HANDLERS, SPIGOT_DISMOUNT_VEHICLE),
    /** The Spigot dismount event is cancellable. */
    SPIGOT_DISMOUNT_CANCELLABLE(ReflectiveApi.SPIGOT_DISMOUNT_EVENT, SPIGOT_DISMOUNT_HANDLERS,
            SPIGOT_DISMOUNT_VEHICLE, ReflectiveApi.SPIGOT_DISMOUNT_CANCELLABLE),
    /** {@code EntityPickupItemEvent}. */
    ENTITY_PICKUP_EVENT(ReflectiveApi.ENTITY_PICKUP_EVENT, ENTITY_PICKUP_HANDLERS, ENTITY_PICKUP_CANCELLABLE),
    /** {@code PlayerPickupItemEvent}. */
    PLAYER_PICKUP_EVENT(ReflectiveApi.PLAYER_PICKUP_EVENT, PLAYER_PICKUP_HANDLERS, PLAYER_PICKUP_CANCELLABLE),
    /** {@code PlayerSwapHandItemsEvent} (off hand). */
    SWAP_HANDS_EVENT(ReflectiveApi.SWAP_HANDS_EVENT, SWAP_HANDS_HANDLERS, SWAP_HANDS_CANCELLABLE),
    /** {@code PlayerCommandSendEvent} (filter the command list a client sees). */
    COMMAND_SEND_EVENT(ReflectiveApi.COMMAND_SEND_EVENT, COMMAND_SEND_HANDLERS, COMMAND_SEND_COMMANDS),
    /** {@code Player#updateCommands} (re-send the command list). */
    UPDATE_COMMANDS(PLAYER_UPDATE_COMMANDS),
    /** {@code Player#sendTitle(String, String, int, int, int)}. */
    TITLE_TIMINGS(PLAYER_SEND_TITLE_TIMED),
    /** Action bar through {@code Player.Spigot#sendMessage(ChatMessageType, BaseComponent...)}. */
    ACTION_BAR(SPIGOT_SEND_TYPED, CHAT_TYPE_ACTION_BAR, TEXT_FROM_LEGACY),
    /** {@code &#RRGGBB} colours ({@code net.md_5.bungee.api.ChatColor.of} exists). */
    HEX_COLORS(BUNGEE_COLOR_OF);

    private final List<ApiElement> requires;

    Capability(ApiElement... requires) {
        this.requires = Collections.unmodifiableList(Arrays.asList(requires));
    }

    /** @return the elements that must all be present */
    public List<ApiElement> requires() {
        return requires;
    }
}
