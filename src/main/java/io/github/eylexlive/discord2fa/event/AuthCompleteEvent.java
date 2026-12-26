package io.github.eylexlive.discord2fa.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Fired after a player passed Discord verification and was released (spec 5.3.6).
 *
 * <p>API compatible with v3: same package, class name, {@code (Player)} constructor, {@link #getPlayer()} and
 * {@link #getHandlerList()}. New in v4: {@link #getMethod()}.
 *
 * <p>Fired synchronously on the server thread by {@code AuthService}, exactly once per successful session
 * (button approve, code, backup code, admin release). Not fired when a trusted IP skips the challenge (v3 did
 * not fire it for auto-verification either) and not for players without a link, except one case: an admin
 * {@code /discord2fa remove} of a player who is held in a challenge releases that player with
 * {@link Method#ADMIN}, although the link is already gone when the event fires (C.md request R2).
 */
public class AuthCompleteEvent extends Event {

    /** How the player passed. */
    public enum Method {
        /** Approve button in Discord. */
        BUTTON,
        /** Code typed with {@code /auth}. */
        CODE,
        /** Backup code typed with {@code /auth}. */
        BACKUP_CODE,
        /** Released by an administrator. */
        ADMIN
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final Method method;

    /**
     * v3 constructor; {@link #getMethod()} returns {@link Method#CODE}.
     *
     * @param player verified player
     */
    public AuthCompleteEvent(Player player) {
        this(player, Method.CODE);
    }

    /**
     * @param player verified player
     * @param method how they passed
     */
    public AuthCompleteEvent(Player player, Method method) {
        this.player = player;
        this.method = method == null ? Method.CODE : method;
    }

    /** @return the verified player */
    public Player getPlayer() {
        return player;
    }

    /** @return how the player passed */
    public Method getMethod() {
        return method;
    }

    /** @return handler list (Bukkit contract) */
    public static HandlerList getHandlerList() {
        return HANDLERS;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }
}
