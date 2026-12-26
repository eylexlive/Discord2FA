package io.github.eylexlive.discord2fa.discord;

import java.util.Objects;

/**
 * Result of {@link DiscordGateway#lookupUser(String)} ({@code /discord2fa add}: "confirmed with
 * {@code retrieveUserById}, report unknown user", spec 5.5). No Bukkit or JDA imports.
 *
 * @param status   outcome
 * @param userName the user's current name when {@link Status#FOUND}, else null
 */
public final class UserLookup {
    private final Status status;
    private final String userName;

    public UserLookup(Status status, String userName) {
        Objects.requireNonNull(status, "status");

        this.status = status;
        this.userName = userName;
    }

    public Status status() {
        return status;
    }

    public String userName() {
        return userName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof UserLookup)) {
            return false;
        }
        UserLookup that = (UserLookup) o;
        return Objects.equals(status, that.status)
                && Objects.equals(userName, that.userName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, userName);
    }

    @Override
    public String toString() {
        return "UserLookup[status=" + status + ", userName=" + userName + "]";
    }

    /** Outcome of a lookup. */
    public enum Status {
        /** User exists. */
        FOUND,
        /** Not a syntactically valid snowflake (never sent to Discord). */
        INVALID_ID,
        /** Discord answered 10013. */
        UNKNOWN_USER,
        /** Bot not connected. */
        BOT_UNAVAILABLE,
        /** Anything else. */
        ERROR
    }


    /** @return a FOUND result */
    public static UserLookup found(String userName) {
        return new UserLookup(Status.FOUND, userName);
    }

    /** @return a non-FOUND result */
    public static UserLookup of(Status status) {
        return new UserLookup(status, null);
    }
}
