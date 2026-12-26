package io.github.eylexlive.discord2fa.hook;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.auth.Restrictions;
import org.bukkit.plugin.Plugin;

import java.util.logging.Logger;

/**
 * Installs the AuthMe hook (package I wiring; spec 5.1). The only class besides {@link AuthMeHook} that names
 * {@code AuthMeHook}; {@code Discord2FA} calls {@link #install} only when AuthMe is enabled and {@code authme-support}
 * is on, so AuthMe classes are never loaded otherwise.
 *
 * <p>Order: the hook object is created first (this is where a missing or incompatible AuthMe API would throw), and
 * only then is any state changed, so a failure leaves the plugin in plain join mode (the Discord challenge starts at
 * join instead of after the AuthMe login, which is still safe).
 */
public final class AuthMeInstaller {

    /** Plugin name of AuthMe in all supported lines (5.x, 6.x, the ReReloaded fork; E.md A.1). */
    public static final String PLUGIN_NAME = "AuthMe";

    private AuthMeInstaller() {
    }

    /**
     * Server thread.
     *
     * @param plugin       Discord2FA (event registration owner)
     * @param auth         the flow
     * @param restrictions the freeze (its command rule then lets AuthMe's own commands through for players waiting for
     *                     the AuthMe login)
     * @param logger       plugin logger
     * @return the handle to keep (for the already-online step and for {@code close()} on disable)
     */
    public static LoginPluginHandle install(Plugin plugin, AuthService auth, Restrictions restrictions, Logger logger) {
        final AuthMeHook hook = new AuthMeHook(auth, logger);
        plugin.getServer().getPluginManager().registerEvents(hook, plugin);
        restrictions.setLoginPlugin(PLUGIN_NAME);
        // C.md R1 / E.md request 1: isLoginStepDone also ends the wait where AuthMe never logs a player in
        auth.setLoginPluginAuthCheck(hook::isLoginStepDone);
        auth.setLoginPluginActive(true);
        // FIX regressions-issue2-authme-redirect: AuthMe's own post-login proxy redirect (read on the hook thread)
        hook.checkLoginRedirect();
        return new LoginPluginHandle(PLUGIN_NAME, hook::isAuthenticated, hook::close, hook::loginRedirect);
    }
}
