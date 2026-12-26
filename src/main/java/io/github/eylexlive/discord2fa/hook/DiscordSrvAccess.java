package io.github.eylexlive.discord2fa.hook;

import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The part of DiscordSRV that {@link DiscordSrvHook} uses, behind an interface so that the hook logic is testable
 * without DiscordSRV and every DiscordSRV type reference sits in one small class ({@link DiscordSrvApiAccess}).
 * Every method may throw a {@link RuntimeException} or a {@link LinkageError}; the hook catches both.
 */
interface DiscordSrvAccess {

    /** DiscordSRV state as seen by one look-up. */
    enum State {
        /** Plugin enabled, {@code DiscordSRV.isReady}, account link manager set. */
        READY,
        /** Plugin instance not enabled (not yet enabled, disabled, or disabled by its own start-up failure). */
        DISABLED,
        /** The instance this hook is linked to was disabled and another DiscordSRV instance is loaded (reload). */
        REPLACED,
        /** Plugin enabled but {@code DiscordSRV.isReady == false} (start-up still running or bot not connected). */
        NOT_READY,
        /** Plugin ready but {@code getAccountLinkManager()} returned null. */
        NO_MANAGER
    }

    /**
     * One resolved view of DiscordSRV. Cheap (no I/O); may be taken on any thread.
     *
     * @return the snapshot, never null
     */
    Snapshot snapshot();

    /** Result of {@link #snapshot()}. */
    final class Snapshot {
        final State state;
        /** DiscordSRV's plugin logger ({@code JavaPlugin#getLogger}); set when {@link State#READY}. */
        final Logger logger;
        /** True for the in-memory file back-ends, whose look-up cannot fail (never logs, never returns a stale null). */
        final boolean fileBackend;
        final Query query;

        Snapshot(State state, Logger logger, boolean fileBackend, Query query) {
            this.state = Objects.requireNonNull(state, "state");
            this.logger = logger;
            this.fileBackend = fileBackend;
            this.query = query;
            if (state == State.READY && query == null) {
                throw new IllegalArgumentException("READY needs a query");
            }
        }

        static Snapshot of(State state) {
            if (state == State.READY) {
                throw new IllegalArgumentException("READY needs a query");
            }
            return new Snapshot(state, null, false, null);
        }

        static Snapshot ready(Logger logger, boolean fileBackend, Query query) {
            return new Snapshot(State.READY, logger, fileBackend, query);
        }
    }

    /** The look-up bound to one account link manager instance. */
    interface Query {
        /**
         * {@code AccountLinkManager#getDiscordIdBypassCache(uuid)} (falls back to {@code getDiscordId} where the
         * former is missing). May block (JDBC back-end).
         *
         * @return the stored Discord id, or null
         */
        String discordId(UUID playerId);

        /** @return whether the plugin is still enabled and ready (re-checked after the call) */
        boolean stillReady();
    }
}
