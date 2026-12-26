package io.github.eylexlive.discord2fa.core;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/**
 * A source of Discord links outside Discord2FA's own storage (spec 5.5 "DiscordSRV"). Implemented by
 * {@code hook.DiscordSrvHook} (package E); consumed by {@code AuthService} (package C), which never references
 * hook classes directly. No Bukkit or JDA imports.
 *
 * <h2>Fail closed</h2>
 * A lookup that could not be answered ({@link Lookup.Status#FAILED}: exception, timeout, source not ready, e.g.
 * {@code DiscordSRV.isReady == false} at start-up) is NOT "no link": {@code AuthService.preLogin} treats it like a
 * storage failure and applies {@code on-storage-failure} (DENY: refuse the login; ALLOW: the player joins with
 * only the own-storage link known). Otherwise a player linked only through DiscordSRV would enter unchallenged
 * whenever DiscordSRV hiccups.
 *
 * <h2>Threading</h2>
 * {@link #lookup} may block (DiscordSRV can use JDBC), but never longer than the given timeout: the
 * implementation enforces it (e.g. by running the call on its own executor and waiting with a bound) and reports
 * {@link Lookup.Status#FAILED} when it expires. It is called only from the pre-login thread
 * ({@code AsyncPlayerPreLoginEvent}) or other async threads, never from the server thread.
 */
public interface ExternalLinkSource {

    /**
     * Result of {@link #lookup}.
     *
     * @param status    outcome
     * @param discordId the linked Discord id (valid snowflake) when {@link Status#LINKED}, else null
     */
    static final class Lookup {
        private final Status status;
        private final String discordId;

        public Lookup(Status status, String discordId) {
            Objects.requireNonNull(status, "status");
            if (status == Status.LINKED) {
                if (!DiscordIds.isValidSnowflake(discordId)) {
                    throw new IllegalArgumentException("LINKED needs a valid snowflake");
                }
            } else {
                discordId = null;
            }

            this.status = status;
            this.discordId = discordId;
        }

        public Status status() {
            return status;
        }

        public String discordId() {
            return discordId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Lookup)) {
                return false;
            }
            Lookup that = (Lookup) o;
            return Objects.equals(status, that.status)
                    && Objects.equals(discordId, that.discordId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(status, discordId);
        }

        @Override
        public String toString() {
            return "Lookup[status=" + status + ", discordId=" + discordId + "]";
        }

        /** Outcome of a lookup. */
        public enum Status {
            /** The source answered with a valid Discord id. */
            LINKED,
            /** The source answered: no link (or a value that is not a valid snowflake, logged without the id). */
            NOT_LINKED,
            /** No answer: exception, timeout, or source not ready. Callers apply {@code on-storage-failure}. */
            FAILED
        }


        /** @return a LINKED result */
        public static Lookup linked(String discordId) {
            return new Lookup(Status.LINKED, discordId);
        }

        /** @return a NOT_LINKED result */
        public static Lookup notLinked() {
            return new Lookup(Status.NOT_LINKED, null);
        }

        /** @return a FAILED result */
        public static Lookup failed() {
            return new Lookup(Status.FAILED, null);
        }

    }

    /** @return short name for logs, e.g. {@code "DiscordSRV"} */
    String name();

    /**
     * @return true if the source is usable right now (plugin enabled and ready). Informational only: callers
     * always call {@link #lookup}, which reports FAILED when the source is not usable.
     */
    boolean isAvailable();

    /**
     * Looks up the player's external link within {@code timeout}. Never throws; failures are logged once per
     * cause by the implementation (never with ids) and reported as {@link Lookup.Status#FAILED}.
     *
     * @param playerId player UUID
     * @param timeout  maximum time to block; {@code AuthService} passes what is left of
     *                 {@code storage-load-timeout-seconds} after the storage load
     * @return the result, never null
     */
    Lookup lookup(UUID playerId, Duration timeout);
}
