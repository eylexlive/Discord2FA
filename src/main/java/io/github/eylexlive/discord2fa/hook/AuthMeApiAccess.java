package io.github.eylexlive.discord2fa.hook;

import fr.xephi.authme.api.v3.AuthMeApi;
import io.github.eylexlive.discord2fa.config.YamlFiles;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * {@link AuthMeAccess} backed by {@code fr.xephi.authme.api.v3.AuthMeApi}. Only members present (same descriptor)
 * in AuthMe 5.6.0-SNAPSHOT, 5.7.0 and authme-core 6.0.1 are used (javap, docs/v4-notes/E.md A.2); the API matrix
 * resolves them against the pinned 5.6.0-SNAPSHOT jar. Loaded only through {@link #create()} from
 * {@link AuthMeHook}, which Integration loads only when AuthMe is enabled.
 */
final class AuthMeApiAccess implements AuthMeAccess {

    private AuthMeApiAccess() {
    }

    /** @return a new access object; throws {@link LinkageError} if AuthMe's API classes cannot be linked */
    static AuthMeAccess create() {
        return new AuthMeApiAccess();
    }

    @Override
    public boolean usable() {
        AuthMeApi api = AuthMeApi.getInstance();
        if (api == null) {
            return false;
        }
        // AuthMe extends JavaPlugin in 5.6, 5.7 and 6.x; compare as Plugin so no AuthMe main-class type is needed
        // beyond the descriptor of getPlugin().
        Plugin plugin = api.getPlugin();
        return plugin != null && plugin.isEnabled();
    }

    @Override
    public boolean isAuthenticated(Player player) {
        AuthMeApi api = AuthMeApi.getInstance();
        return api != null && api.isAuthenticated(player);
    }

    @Override
    public boolean isUnrestricted(Player player) {
        AuthMeApi api = AuthMeApi.getInstance();
        return api != null && api.isUnrestricted(player);
    }

    @Override
    public boolean isNpc(Player player) {
        AuthMeApi api = AuthMeApi.getInstance();
        return api != null && api.isNpc(player);
    }

    @Override
    public boolean isRegistered(String playerName) {
        AuthMeApi api = AuthMeApi.getInstance();
        if (api == null) {
            throw new IllegalStateException("AuthMe API not available");
        }
        return api.isRegistered(playerName);
    }

    /** AuthMe's config key (5.6 and 6.x: {@code RegistrationSettings.FORCE}, default true). */
    static final String REGISTRATION_FORCE_KEY = "settings.registration.force";

    @Override
    public boolean registrationOptional() throws Exception {
        AuthMeApi api = AuthMeApi.getInstance();
        if (api == null) {
            throw new IllegalStateException("AuthMe API not available");
        }
        Plugin plugin = api.getPlugin();
        if (plugin == null) {
            throw new IllegalStateException("AuthMe plugin not available");
        }
        return readRegistrationOptional(plugin.getDataFolder());
    }

    /** AuthMe's BungeeCord hook switch and login destination (5.6, 5.7, 6.0.1: {@code HooksSettings}). */
    static final String BUNGEECORD_KEY = "Hooks.bungeecord";
    static final String SEND_PLAYER_TO_KEY = "Hooks.sendPlayerTo";

    @Override
    public String loginRedirect() throws Exception {
        AuthMeApi api = AuthMeApi.getInstance();
        if (api == null) {
            throw new IllegalStateException("AuthMe API not available");
        }
        Plugin plugin = api.getPlugin();
        if (plugin == null) {
            throw new IllegalStateException("AuthMe plugin not available");
        }
        return readLoginRedirect(plugin.getDataFolder());
    }

    /**
     * @param authMeDataFolder AuthMe's data folder
     * @return the login destination when the BungeeCord hook is on, else empty
     * @throws Exception if the file is missing, unreadable or invalid YAML
     */
    static String readLoginRedirect(File authMeDataFolder) throws Exception {
        File file = new File(authMeDataFolder, "config.yml");
        if (!file.isFile()) {
            throw new FileNotFoundException("AuthMe config.yml");
        }
        YamlConfiguration config = YamlFiles.load(file);
        if (!config.getBoolean(BUNGEECORD_KEY, false)) {
            return "";
        }
        String destination = config.getString(SEND_PLAYER_TO_KEY, "");
        return destination == null ? "" : destination.trim();
    }

    /**
     * @param authMeDataFolder AuthMe's data folder
     * @return true only if its {@code config.yml} sets {@code settings.registration.force: false}
     * @throws Exception if the file is missing, unreadable or invalid YAML
     */
    static boolean readRegistrationOptional(File authMeDataFolder) throws Exception {
        File file = new File(authMeDataFolder, "config.yml");
        if (!file.isFile()) {
            throw new FileNotFoundException("AuthMe config.yml");
        }
        YamlConfiguration config = YamlFiles.load(file);
        return !config.getBoolean(REGISTRATION_FORCE_KEY, true);
    }
}
