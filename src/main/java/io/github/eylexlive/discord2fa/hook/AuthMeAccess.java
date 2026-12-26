package io.github.eylexlive.discord2fa.hook;

import org.bukkit.entity.Player;

/**
 * The part of AuthMe's API that {@link AuthMeHook} uses, behind an interface so that the hook logic is testable
 * without AuthMe and so that every AuthMe type reference sits in one small class ({@link AuthMeApiAccess}).
 * Every method may throw a {@link RuntimeException} or a {@link LinkageError} (unexpected AuthMe version); the hook
 * catches both.
 */
interface AuthMeAccess {

    /**
     * @return true if AuthMe's API instance exists and belongs to the AuthMe plugin that is enabled right now
     *         (false before AuthMe built its API, after AuthMe was disabled, and after AuthMe was replaced by a
     *         plugin-manager reload: the hook stays linked to the old classes)
     */
    boolean usable();

    /** {@code AuthMeApi#isAuthenticated(Player)}: cache lookup, server thread. */
    boolean isAuthenticated(Player player);

    /** {@code AuthMeApi#isUnrestricted(Player)}: name in {@code settings.unrestrictions.UnrestrictedName}. */
    boolean isUnrestricted(Player player);

    /** {@code AuthMeApi#isNpc(Player)}: Citizens NPC. */
    boolean isNpc(Player player);

    /**
     * {@code AuthMeApi#isRegistered(String)}. <b>Blocking</b> (database load on a cache miss): never call it on the
     * server thread.
     */
    boolean isRegistered(String playerName);

    /**
     * Whether AuthMe lets unregistered players play without registering ({@code settings.registration.force:
     * false} in AuthMe's {@code config.yml}; default {@code true} = forced, in 5.6 and 6.x, javap of
     * {@code RegistrationSettings.FORCE}). AuthMe's API has no accessor for it, so the file is read (UTF-8, through
     * {@code YamlFiles}). <b>Blocking</b> file I/O: never on the server thread.
     *
     * @return true only if the file says {@code force: false}; false when the key is missing or set to true
     * @throws Exception if the file cannot be read or parsed (the caller then treats registration as forced)
     */
    boolean registrationOptional() throws Exception;

    /**
     * FIX regressions-issue2-authme-redirect: the server AuthMe sends a player to through the proxy right after the
     * AuthMe login ({@code Hooks.bungeecord: true} and a non-empty {@code Hooks.sendPlayerTo} in AuthMe's
     * {@code config.yml}; same keys and defaults false / '' in 5.6, 5.7 and 6.0.1, javap of {@code HooksSettings}).
     * <b>Blocking</b> file I/O: never on the server thread.
     *
     * @return the destination server, empty if AuthMe does not redirect
     * @throws Exception if the file cannot be read or parsed
     */
    String loginRedirect() throws Exception;
}
