package io.github.eylexlive.discord2fa.hook;

import org.bukkit.entity.Player;

import java.util.Objects;
import java.util.function.Predicate;

/**
 * What {@code Discord2FA} keeps of an installed login-plugin hook (package I). It references no AuthMe type, so the
 * plugin main can hold it in a field without loading AuthMe classes; only {@link AuthMeInstaller} does that, and it
 * is called only after {@code isPluginEnabled("AuthMe")}.
 */
public final class LoginPluginHandle {

    private final String pluginName;
    private final Predicate<Player> isAuthenticated;
    private final Runnable close;
    private final java.util.function.Supplier<String> loginRedirect;

    LoginPluginHandle(String pluginName, Predicate<Player> isAuthenticated, Runnable close) {
        this(pluginName, isAuthenticated, close, () -> "");
    }

    LoginPluginHandle(String pluginName, Predicate<Player> isAuthenticated, Runnable close,
                      java.util.function.Supplier<String> loginRedirect) {
        this.pluginName = Objects.requireNonNull(pluginName, "pluginName");
        this.isAuthenticated = Objects.requireNonNull(isAuthenticated, "isAuthenticated");
        this.close = Objects.requireNonNull(close, "close");
        this.loginRedirect = Objects.requireNonNull(loginRedirect, "loginRedirect");
    }

    /**
     * FIX regressions-issue2-authme-redirect: where the login plugin sends players right after its login.
     *
     * @return the destination server name, empty if none (or not read yet)
     */
    public String loginRedirect() {
        String r = loginRedirect.get();
        return r == null ? "" : r;
    }

    /** @return the login plugin's name ({@code AuthMe}) */
    public String pluginName() {
        return pluginName;
    }

    /**
     * Server thread, never throws.
     *
     * @param player online player
     * @return true if the login plugin considers the player logged in (used for players already online at enable)
     */
    public boolean isAuthenticated(Player player) {
        return isAuthenticated.test(player);
    }

    /** Stops the hook's threads; idempotent. */
    public void close() {
        close.run();
    }
}
