package io.github.eylexlive.discord2fa.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Fired when a verification failed (spec 5.3.4 attempts exhausted, 5.3.5 deny button).
 *
 * <p>API compatible with v3: same package, class name, {@code (Player)} constructor, {@link #getPlayer()} and
 * {@link #getHandlerList()}. New in v4: {@link #getReason()}.
 *
 * <p>Fired synchronously on the server thread by {@code AuthService}, before the player is kicked, exactly once
 * per failed session. Not fired on timeout (spec 5.3.3 only kicks) or on quit.
 */
public class AuthFailEvent extends Event {

    /** Why the verification failed. */
    public enum Reason {
        /** Wrong codes reached {@code number-of-rights}. */
        ATTEMPTS_EXHAUSTED,
        /** The account owner pressed Deny in Discord. */
        DENIED
    }

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final Reason reason;

    /**
     * v3 constructor; {@link #getReason()} returns {@link Reason#ATTEMPTS_EXHAUSTED}.
     *
     * @param player failed player
     */
    public AuthFailEvent(Player player) {
        this(player, Reason.ATTEMPTS_EXHAUSTED);
    }

    /**
     * @param player failed player
     * @param reason why
     */
    public AuthFailEvent(Player player, Reason reason) {
        this.player = player;
        this.reason = reason == null ? Reason.ATTEMPTS_EXHAUSTED : reason;
    }

    /** @return the player */
    public Player getPlayer() {
        return player;
    }

    /** @return why it failed */
    public Reason getReason() {
        return reason;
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
