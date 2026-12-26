package io.github.eylexlive.discord2fa.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The registry of every server API element the plugin reaches by reflection (spec A1.3, A1.4). The reflective
 * code in {@link BukkitPlatform} uses these constants and nothing else; the API-matrix build check
 * ({@code ApiMatrixTest}) verifies each of them against the real {@code spigot-api} jar of every matrix version
 * and prints {@link ApiElement#whenAbsent()} as the "absent-handled" text. Version facts in the comments come
 * from {@code docs/v4-notes/version-matrix.md} (generated, static only).
 *
 * <p>Adding an element: declare it here with its degradation text, use it only through {@link ApiElement},
 * re-run {@code tools/check-api-matrix.sh}.
 */
public final class ReflectiveApi {

    private static final String ENTITY = "org/bukkit/entity/Entity";
    private static final String PLAYER = "org/bukkit/entity/Player";
    private static final String PDC = "org/bukkit/persistence/PersistentDataContainer";
    private static final String PDT = "org/bukkit/persistence/PersistentDataType";
    private static final String KEY = "org/bukkit/NamespacedKey";
    private static final String HANDLER_LIST = "()Lorg/bukkit/event/HandlerList;";
    private static final String CANCELLABLE = "org/bukkit/event/Cancellable";
    private static final String BUKKIT_DISMOUNT = "org/bukkit/event/entity/EntityDismountEvent";
    private static final String SPIGOT_DISMOUNT = "org/spigotmc/event/entity/EntityDismountEvent";
    private static final String ENTITY_PICKUP = "org/bukkit/event/entity/EntityPickupItemEvent";
    private static final String PLAYER_PICKUP = "org/bukkit/event/player/PlayerPickupItemEvent";
    private static final String SWAP_HANDS = "org/bukkit/event/player/PlayerSwapHandItemsEvent";
    private static final String COMMAND_SEND = "org/bukkit/event/player/PlayerCommandSendEvent";
    private static final String CHAT_MESSAGE_TYPE = "net/md_5/bungee/api/ChatMessageType";
    private static final String BASE_COMPONENT_ARRAY = "[Lnet/md_5/bungee/api/chat/BaseComponent;";
    private static final String SOUND = "org/bukkit/Sound";

    private ReflectiveApi() {
    }

    // ------------------------------------------------------------------ seat stand flags

    /** {@code Entity#setInvulnerable}. */
    public static final ApiElement ENTITY_SET_INVULNERABLE = method(ENTITY, "setInvulnerable", "(Z)V",
            "seat stand is not flagged invulnerable; it is a marker without hitbox, and Seat/Restrictions cancel "
                    + "EntityDamageEvent for seat stands (1.8 API)");
    /** {@code Entity#setSilent}. */
    public static final ApiElement ENTITY_SET_SILENT = method(ENTITY, "setSilent", "(Z)V",
            "seat stand is not flagged silent (an armor stand only makes sounds when hit or placed)");
    /** {@code Entity#setPersistent}. */
    public static final ApiElement ENTITY_SET_PERSISTENT = method(ENTITY, "setPersistent", "(Z)V",
            "seat stand is saved with the chunk; removeAllSeats on enable/disable plus a ChunkLoadEvent sweep "
                    + "remove tagged or ledgered stands");

    // ------------------------------------------------------------------ seat tagging

    /** {@code PersistentDataHolder#getPersistentDataContainer} reached through {@code Entity}. */
    public static final ApiElement ENTITY_GET_PDC = method(ENTITY, "getPersistentDataContainer",
            "()L" + PDC + ";", "no PDC tag; scoreboard tag (if present) or metadata + UUID ledger mark the seat");
    /** {@code new NamespacedKey(Plugin, String)}. */
    public static final ApiElement NAMESPACED_KEY_NEW = constructor(KEY, "(Lorg/bukkit/plugin/Plugin;Ljava/lang/String;)V",
            "no PDC tag (needs a NamespacedKey)");
    /** {@code PersistentDataContainer#set}. */
    public static final ApiElement PDC_SET = method(PDC, "set", "(L" + KEY + ";L" + PDT + ";Ljava/lang/Object;)V",
            "no PDC tag");
    /** {@code PersistentDataContainer#has(NamespacedKey, PersistentDataType)}. */
    public static final ApiElement PDC_HAS = method(PDC, "has", "(L" + KEY + ";L" + PDT + ";)Z", "no PDC tag");
    /** {@code PersistentDataContainer#remove}. */
    public static final ApiElement PDC_REMOVE = method(PDC, "remove", "(L" + KEY + ";)V", "no PDC tag");
    /** {@code PersistentDataType.BYTE}. */
    public static final ApiElement PDT_BYTE = staticField(PDT, "BYTE", "L" + PDT + ";", "no PDC tag");
    /** {@code Entity#addScoreboardTag}. */
    public static final ApiElement ENTITY_ADD_TAG = method(ENTITY, "addScoreboardTag", "(Ljava/lang/String;)Z",
            "no scoreboard tag; metadata + UUID ledger (plugins/Discord2FA/seats.ledger) mark the seat");
    /** {@code Entity#removeScoreboardTag}. */
    public static final ApiElement ENTITY_REMOVE_TAG = method(ENTITY, "removeScoreboardTag", "(Ljava/lang/String;)Z",
            "no scoreboard tag");
    /** {@code Entity#getScoreboardTags}. */
    public static final ApiElement ENTITY_GET_TAGS = method(ENTITY, "getScoreboardTags", "()Ljava/util/Set;",
            "no scoreboard tag");

    // ------------------------------------------------------------------ passengers

    /** {@code Entity#addPassenger}. */
    public static final ApiElement ENTITY_ADD_PASSENGER = method(ENTITY, "addPassenger", "(L" + ENTITY + ";)Z",
            "Entity#setPassenger (1.8 API, deprecated later, present on every matrix version) mounts the player");

    // ------------------------------------------------------------------ dismount events

    /** Bukkit dismount event. */
    public static final ApiElement BUKKIT_DISMOUNT_EVENT = type(BUKKIT_DISMOUNT,
            "org.spigotmc EntityDismountEvent is used instead (or nothing, see SPIGOT_DISMOUNT_EVENT)");
    /** Its handler list (needed to register it). */
    public static final ApiElement BUKKIT_DISMOUNT_HANDLERS = staticMethod(BUKKIT_DISMOUNT, "getHandlerList",
            HANDLER_LIST, "Bukkit dismount event not registered");
    /** {@code getDismounted()}. */
    public static final ApiElement BUKKIT_DISMOUNT_VEHICLE = method(BUKKIT_DISMOUNT, "getDismounted",
            "()L" + ENTITY + ";", "Bukkit dismount event not registered");
    /** Cancellable. */
    public static final ApiElement BUKKIT_DISMOUNT_CANCELLABLE = supertype(BUKKIT_DISMOUNT, CANCELLABLE,
            "Bukkit dismount event not registered");
    /** Spigot dismount event (version matrix: present 1.20.4, absent 1.21.11). */
    public static final ApiElement SPIGOT_DISMOUNT_EVENT = type(SPIGOT_DISMOUNT,
            "with neither dismount event a seated player can dismount (sneak); the freeze still holds and Seat "
                    + "re-seats on the next blocked move");
    /** Its handler list. */
    public static final ApiElement SPIGOT_DISMOUNT_HANDLERS = staticMethod(SPIGOT_DISMOUNT, "getHandlerList",
            HANDLER_LIST, "Spigot dismount event not registered");
    /** {@code getDismounted()}. */
    public static final ApiElement SPIGOT_DISMOUNT_VEHICLE = method(SPIGOT_DISMOUNT, "getDismounted",
            "()L" + ENTITY + ";", "Spigot dismount event not registered");
    /** Cancellable only on newer versions. */
    public static final ApiElement SPIGOT_DISMOUNT_CANCELLABLE = supertype(SPIGOT_DISMOUNT, CANCELLABLE,
            "event is notify-only: the dismount happens, the handler is told and Seat re-seats one tick later "
                    + "(v3 behaviour)");

    // ------------------------------------------------------------------ pickup / swap / command list

    /** Entity pickup event. */
    public static final ApiElement ENTITY_PICKUP_EVENT = type(ENTITY_PICKUP,
            "PlayerPickupItemEvent is registered instead");
    /** Its handler list. */
    public static final ApiElement ENTITY_PICKUP_HANDLERS = staticMethod(ENTITY_PICKUP, "getHandlerList",
            HANDLER_LIST, "PlayerPickupItemEvent is registered instead");
    /** Cancellable. */
    public static final ApiElement ENTITY_PICKUP_CANCELLABLE = supertype(ENTITY_PICKUP, CANCELLABLE,
            "PlayerPickupItemEvent is registered instead");
    /** Legacy player pickup event (deprecated, still present). */
    public static final ApiElement PLAYER_PICKUP_EVENT = type(PLAYER_PICKUP,
            "only EntityPickupItemEvent is used (registered whenever it exists)");
    /** Its handler list. */
    public static final ApiElement PLAYER_PICKUP_HANDLERS = staticMethod(PLAYER_PICKUP, "getHandlerList",
            HANDLER_LIST, "only EntityPickupItemEvent is used");
    /** Cancellable. */
    public static final ApiElement PLAYER_PICKUP_CANCELLABLE = supertype(PLAYER_PICKUP, CANCELLABLE,
            "only EntityPickupItemEvent is used");
    /** Off-hand swap event. */
    public static final ApiElement SWAP_HANDS_EVENT = type(SWAP_HANDS,
            "no off-hand on this version: nothing to block");
    /** Its handler list. */
    public static final ApiElement SWAP_HANDS_HANDLERS = staticMethod(SWAP_HANDS, "getHandlerList", HANDLER_LIST,
            "no off-hand on this version");
    /** Cancellable. */
    public static final ApiElement SWAP_HANDS_CANCELLABLE = supertype(SWAP_HANDS, CANCELLABLE,
            "no off-hand on this version");
    /** Command list sent to the client. */
    public static final ApiElement COMMAND_SEND_EVENT = type(COMMAND_SEND,
            "held players still see every command name in tab completion (the commands themselves stay blocked)");
    /** Its handler list. */
    public static final ApiElement COMMAND_SEND_HANDLERS = staticMethod(COMMAND_SEND, "getHandlerList",
            HANDLER_LIST, "command list not filtered");
    /** {@code getCommands()} (mutable). */
    public static final ApiElement COMMAND_SEND_COMMANDS = method(COMMAND_SEND, "getCommands",
            "()Ljava/util/Collection;", "command list not filtered");
    /** {@code Player#updateCommands}. */
    public static final ApiElement PLAYER_UPDATE_COMMANDS = method(PLAYER, "updateCommands", "()V",
            "nothing to refresh (the command list is never filtered on this version)");

    // ------------------------------------------------------------------ presentation

    /** {@code Player#sendTitle} with timings. */
    public static final ApiElement PLAYER_SEND_TITLE_TIMED = method(PLAYER, "sendTitle",
            "(Ljava/lang/String;Ljava/lang/String;III)V",
            "Player#sendTitle(String, String) (1.8 API, default timings) is used; timings are ignored");
    // A6.4 sounds: org.bukkit.Sound constants by name (an enum up to 1.21.1, an interface with static fields from
    // 1.21.3: a static-field lookup reaches both; the names changed in 1.9 and 1.13). The first present one is used.
    /** {@code Sound.ENTITY_EXPERIENCE_ORB_PICKUP} (1.9+): the sound of a passed check. */
    public static final ApiElement SOUND_ORB_PICKUP = staticField(SOUND, "ENTITY_EXPERIENCE_ORB_PICKUP", "L" + SOUND + ";",
            "the 1.8 name ORB_PICKUP is used for the success sound");
    /** {@code Sound.ORB_PICKUP} (1.8). */
    public static final ApiElement SOUND_ORB_PICKUP_V18 = staticField(SOUND, "ORB_PICKUP", "L" + SOUND + ";",
            "the 1.9+ name ENTITY_EXPERIENCE_ORB_PICKUP is used for the success sound");
    /** {@code Sound.BLOCK_NOTE_BLOCK_BASS} (1.13+): the sound of a wrong code. */
    public static final ApiElement SOUND_NOTE_BASS = staticField(SOUND, "BLOCK_NOTE_BLOCK_BASS", "L" + SOUND + ";",
            "an older name (BLOCK_NOTE_BASS, NOTE_BASS) is used for the wrong-code sound");
    /** {@code Sound.BLOCK_NOTE_BASS} (1.9 - 1.12). */
    public static final ApiElement SOUND_NOTE_BASS_V19 = staticField(SOUND, "BLOCK_NOTE_BASS", "L" + SOUND + ";",
            "another name (BLOCK_NOTE_BLOCK_BASS, NOTE_BASS) is used for the wrong-code sound");
    /** {@code Sound.NOTE_BASS} (1.8). */
    public static final ApiElement SOUND_NOTE_BASS_V18 = staticField(SOUND, "NOTE_BASS", "L" + SOUND + ";",
            "a newer name (BLOCK_NOTE_BLOCK_BASS, BLOCK_NOTE_BASS) is used for the wrong-code sound");

    /** {@code Player.Spigot#sendMessage(ChatMessageType, BaseComponent...)}. */
    public static final ApiElement SPIGOT_SEND_TYPED = method("org/bukkit/entity/Player$Spigot", "sendMessage",
            "(L" + CHAT_MESSAGE_TYPE + ";" + BASE_COMPONENT_ARRAY + ")V",
            "no action bar: sendActionBar returns false and the caller falls back to chat");
    /** {@code ChatMessageType.ACTION_BAR}. */
    public static final ApiElement CHAT_TYPE_ACTION_BAR = staticField(CHAT_MESSAGE_TYPE, "ACTION_BAR",
            "L" + CHAT_MESSAGE_TYPE + ";", "no action bar");
    /** {@code TextComponent.fromLegacyText}. */
    public static final ApiElement TEXT_FROM_LEGACY = staticMethod("net/md_5/bungee/api/chat/TextComponent",
            "fromLegacyText", "(Ljava/lang/String;)" + BASE_COMPONENT_ARRAY, "no action bar");
    /** {@code net.md_5.bungee.api.ChatColor.of(String)}: the probe for hex colour support. */
    public static final ApiElement BUNGEE_COLOR_OF = staticMethod("net/md_5/bungee/api/ChatColor", "of",
            "(Ljava/lang/String;)Lnet/md_5/bungee/api/ChatColor;",
            "no hex colours: &#RRGGBB codes are removed from messages, & colour codes still work");

    private static final List<ApiElement> ALL = collect();

    /** @return every element, in declaration order */
    public static List<ApiElement> all() {
        return ALL;
    }

    private static List<ApiElement> collect() {
        List<ApiElement> out = new ArrayList<>();
        for (Field f : ReflectiveApi.class.getDeclaredFields()) {
            if (f.getType() == ApiElement.class && Modifier.isStatic(f.getModifiers())) {
                try {
                    out.add((ApiElement) f.get(null));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static ApiElement type(String owner, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.CLASS, owner, null, null, whenAbsent);
    }

    private static ApiElement supertype(String owner, String supertype, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.SUPERTYPE, owner, supertype, null, whenAbsent);
    }

    private static ApiElement method(String owner, String name, String descriptor, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.METHOD, owner, name, descriptor, whenAbsent);
    }

    private static ApiElement staticMethod(String owner, String name, String descriptor, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.STATIC_METHOD, owner, name, descriptor, whenAbsent);
    }

    private static ApiElement staticField(String owner, String name, String descriptor, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.STATIC_FIELD, owner, name, descriptor, whenAbsent);
    }

    private static ApiElement constructor(String owner, String descriptor, String whenAbsent) {
        return new ApiElement(ApiElement.Kind.CONSTRUCTOR, owner, "<init>", descriptor, whenAbsent);
    }
}
