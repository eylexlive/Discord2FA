package io.github.eylexlive.discord2fa.hook;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Bedrock detection for {@code bedrock-policy} (spec A3.5, hardening). References no Floodgate type, so it can be
 * constructed on every server; only {@link FloodgateApiAccess} does, created lazily inside
 * {@code catch (LinkageError)} and only while the floodgate plugin is enabled (a plugin-manager presence check, no
 * reflection).
 *
 * <p>{@link #isBedrock(UUID)}:
 * <ol>
 *   <li>Floodgate enabled and its API usable → {@code FloodgateApi.isFloodgatePlayer(uuid)} (knows linked Bedrock
 *       players that carry a Java UUID too);</li>
 *   <li>otherwise (Floodgate absent, e.g. installed only on the proxy, not enabled yet, API class missing or
 *       throwing) → the UUID-prefix fallback: Floodgate gives unlinked Bedrock players a UUID whose most
 *       significant 64 bits are zero ({@code SimpleFloodgateApi.isFloodgateId}: {@code uuid.getMostSignificantBits()
 *       == 0}, read in Floodgate's source on GitHub, 22 Nov 2026). Java UUIDs (Mojang v4, offline-mode v3) always
 *       have version bits there, so they never match. Linked Bedrock players are then seen as Java players
 *       (challenged by the Java rules: the safe side).</li>
 * </ol>
 * Never throws; any failure falls back to the prefix rule. Thread-safe (called from the join on the server thread).
 */
public final class FloodgateHook {

    /** Floodgate's plugin names to check (the documented {@code floodgate} and a capitalised spelling). */
    static final String[] PLUGIN_NAMES = {"floodgate", "Floodgate"};

    private final BooleanSupplier floodgateEnabled;
    private final Supplier<Predicate<UUID>> accessFactory;
    private final Logger logger;
    private volatile Predicate<UUID> access;
    private volatile boolean apiBroken;

    /**
     * @param floodgateEnabled true while the floodgate plugin is enabled (Integration:
     *                         {@code pluginManager.isPluginEnabled(name)} for {@link #PLUGIN_NAMES})
     * @param logger           plugin logger
     */
    public FloodgateHook(BooleanSupplier floodgateEnabled, Logger logger) {
        this(floodgateEnabled, () -> FloodgateApiAccess.create(), logger); // lambda: nothing resolved here
    }

    /** Test seam: the factory returns {@code isFloodgatePlayer} as a predicate, or null while the API is not created. */
    FloodgateHook(BooleanSupplier floodgateEnabled, Supplier<Predicate<UUID>> accessFactory, Logger logger) {
        this.floodgateEnabled = floodgateEnabled;
        this.accessFactory = accessFactory;
        this.logger = logger;
    }

    /** @return the Floodgate plugin names Integration checks */
    public static String[] pluginNames() {
        return PLUGIN_NAMES.clone();
    }

    /**
     * @param uuid player UUID
     * @return true if the player joined from Bedrock (see class doc)
     */
    public boolean isBedrock(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        Predicate<UUID> api = api();
        if (api != null) {
            try {
                return api.test(uuid);
            } catch (RuntimeException | LinkageError e) {
                if (!apiBroken) {
                    apiBroken = true;
                    logger.log(Level.WARNING, "The Floodgate API failed; Bedrock players are recognised by their"
                            + " UUID from now on", e);
                }
            }
        }
        return isFloodgateUuid(uuid);
    }

    /** @return whether the Floodgate API is in use (for the setup report) */
    public boolean apiAvailable() {
        return api() != null;
    }

    /** UUID-prefix fallback: Floodgate's own {@code isFloodgateId} rule. */
    static boolean isFloodgateUuid(UUID uuid) {
        return uuid.getMostSignificantBits() == 0L;
    }

    private Predicate<UUID> api() {
        if (apiBroken) {
            return null;
        }
        boolean enabled;
        try {
            enabled = floodgateEnabled.getAsBoolean();
        } catch (RuntimeException e) {
            enabled = false;
        }
        if (!enabled) {
            return null;
        }
        Predicate<UUID> a = access;
        if (a != null) {
            return a;
        }
        try {
            a = accessFactory.get();
        } catch (RuntimeException | LinkageError e) {
            apiBroken = true;
            logger.log(Level.WARNING, "Floodgate is installed but its API could not be used; Bedrock players are"
                    + " recognised by their UUID instead", e);
            return null;
        }
        access = a;
        return a;
    }
}
