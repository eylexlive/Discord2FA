package io.github.eylexlive.discord2fa.command;

import io.github.eylexlive.discord2fa.core.ProxySetup;

import java.util.List;

/**
 * What {@code /discord2fa setup} (spec A3.6, hardening) needs from the plugin besides the gateway and the
 * caller's own link: storage state, hooks and the proxy detection. Implemented by {@code Discord2FA}; tests pass a
 * lambda-free stub.
 */
public interface SetupDiagnostics {

    /** State of the storage and the startup barrier (init + v3 import). */
    enum StorageState {
        READY, STARTING, FAILED
    }

    /** @return the storage type shown to the admin, e.g. {@code YAML}, {@code MYSQL} */
    String storageType();

    /** @return the storage state */
    StorageState storageState();

    /** @return names of the active hooks (AuthMe, DiscordSRV, Floodgate), empty if none */
    List<String> hooks();

    /** @return the proxy detection made at enable */
    ProxySetup proxy();

    /** @return seats spawned and mounted since enable (RUNTIME-FINDINGS 6) */
    default long seatsSpawned() {
        return 0L;
    }

    /** @return seats that could not be spawned or mounted since enable (the freeze held those players alone) */
    default long seatsFailed() {
        return 0L;
    }

    /**
     * FIX regressions-issue2-authme-redirect: the server AuthMe sends logged-in players to through the proxy
     * ({@code Hooks.bungeecord} + {@code Hooks.sendPlayerTo} in AuthMe's config.yml), before the Discord approval.
     *
     * @return the destination server name, empty if AuthMe does not redirect (or is not hooked / not read yet)
     */
    default String loginRedirect() {
        return "";
    }

    /**
     * A5.1.1 / A5.1.2: configuration problems found at enable or now (AuthMe installed but not hooked, DiscordSRV
     * links on while DiscordSRV is not usable, DiscordSRV links on an offline-mode server). Plain English, one line
     * each; shown by {@code /discord2fa setup} with {@code v4-messages.setup.warning}.
     *
     * @return the warnings, empty when none (the default)
     */
    default List<String> warnings() {
        return java.util.Collections.emptyList();
    }
}
