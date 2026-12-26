package io.github.eylexlive.discord2fa.hook;

import org.geysermc.floodgate.api.FloodgateApi;

import java.util.UUID;

/**
 * The only class that references the Floodgate API (spec A3.5, hardening). Loaded only by
 * {@link FloodgateHook} inside {@code catch (LinkageError)}, after the floodgate plugin was found enabled, so a server
 * without Floodgate never resolves {@code org.geysermc} types. Members used: {@code FloodgateApi.getInstance()} and
 * {@code isFloodgatePlayer(UUID)} (javap of {@code org.geysermc.floodgate:api:2.2.4-20250930.181800-5}, major 52;
 * also checked by the version matrix's hook rows).
 */
final class FloodgateApiAccess {

    private final FloodgateApi api;

    FloodgateApiAccess(FloodgateApi api) {
        this.api = api;
    }

    /** @return {@code isFloodgatePlayer} as a predicate, or null while Floodgate has not created its API instance */
    static java.util.function.Predicate<UUID> create() {
        FloodgateApi api = FloodgateApi.getInstance();
        if (api == null) {
            return null;
        }
        FloodgateApiAccess access = new FloodgateApiAccess(api);
        return access::isFloodgatePlayer;
    }

    /** @return true if Floodgate knows the player as a Bedrock player (also linked accounts with a Java UUID) */
    boolean isFloodgatePlayer(UUID uuid) {
        return api.isFloodgatePlayer(uuid);
    }
}
