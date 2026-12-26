package io.github.eylexlive.discord2fa.auth;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.net.InetAddress;
import java.util.Objects;

/**
 * Connection events (package C owns the handlers). Contract:
 * <ul>
 *   <li>{@code AsyncPlayerPreLoginEvent} (priority HIGHEST, skip if already disallowed) →
 *       {@link AuthService#preLogin}; disallow with {@code KICK_OTHER} and the returned message when denied.</li>
 *   <li>{@code PlayerJoinEvent} (priority LOWEST, so the hold exists before other plugins react) →
 *       {@link AuthService#onJoin} in BOTH modes (with a login plugin hooked, onJoin holds the players who will
 *       need a challenge as {@code AWAITING_LOGIN_PLUGIN}, closing the window until the login plugin's event).</li>
 *   <li>{@code PlayerQuitEvent} (MONITOR) → {@link AuthService#onQuit}.</li>
 * </ul>
 */
public final class JoinListener implements Listener {

    private final AuthService auth;

    /** @param auth the flow */
    public JoinListener(AuthService auth) {
        this.auth = Objects.requireNonNull(auth, "auth");
    }

    /**
     * Loads the record before the player is in the world (spec 5.3 step 0). Async thread; blocking is allowed and
     * bounded inside {@link AuthService#preLogin}. A login another plugin already refused is left alone.
     *
     * @param event the event
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            return;
        }
        InetAddress address = event.getAddress();
        AuthService.PreLoginResult result = auth.preLogin(event.getUniqueId(), event.getName(),
                address == null ? null : address.getHostAddress());
        if (!result.allowed()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, result.kickMessage());
        }
    }

    /**
     * Holds the player in the same tick, before other plugins react (LOWEST).
     *
     * @param event the event
     */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        auth.onJoin(event.getPlayer());
    }

    /**
     * Ends everything of the connection (seat, session, timer, link code, cache entry).
     *
     * @param event the event
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        auth.onQuit(event.getPlayer());
        io.github.eylexlive.discord2fa.compat.ChatSpacing.forget(event.getPlayer().getUniqueId()); // A6.1
    }
}
