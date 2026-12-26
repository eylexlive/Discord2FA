package io.github.eylexlive.discord2fa.storage;

import java.util.Objects;
import java.util.UUID;

/**
 * A7.2: an administrator's pending link code as it is persisted: never the code itself, only its hash
 * ({@code core.LinkRequests#hashAdminCode}), the target player and the expiry. One per player. Immutable.
 *
 * @param playerId        the player the code links
 * @param playerName      the name the administrator typed (display; resolving it again is not needed)
 * @param codeHash        hex hash of the normalised code
 * @param expiresAtMillis expiry, epoch millis
 */
public final class StoredLinkCode {
    private final UUID playerId;
    private final String playerName;
    private final String codeHash;
    private final long expiresAtMillis;

    public StoredLinkCode(UUID playerId, String playerName, String codeHash, long expiresAtMillis) {
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.playerName = playerName == null ? "" : playerName;
        this.codeHash = Objects.requireNonNull(codeHash, "codeHash");
        this.expiresAtMillis = expiresAtMillis;
    }

    public UUID playerId() {
        return playerId;
    }

    public String playerName() {
        return playerName;
    }

    public String codeHash() {
        return codeHash;
    }

    public long expiresAtMillis() {
        return expiresAtMillis;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof StoredLinkCode)) {
            return false;
        }
        StoredLinkCode that = (StoredLinkCode) o;
        return playerId.equals(that.playerId) && playerName.equals(that.playerName) && codeHash.equals(that.codeHash)
                && expiresAtMillis == that.expiresAtMillis;
    }

    @Override
    public int hashCode() {
        return Objects.hash(playerId, playerName, codeHash, expiresAtMillis);
    }

    @Override
    public String toString() {
        return "StoredLinkCode[playerId=" + playerId + ", playerName=" + playerName + ", expiresAtMillis="
                + expiresAtMillis + "]";
    }
}
