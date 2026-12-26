package io.github.eylexlive.discord2fa.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe registry of current sessions: at most one per player, indexed by player UUID and by session id.
 * No Bukkit or JDA imports.
 *
 * <h2>Held set</h2>
 * A player is <b>held</b> ({@link #isHeld(UUID)}) while a session whose {@link AuthSession.Kind#holdsPlayer()} is
 * true is registered for them, whether or not it is still pending. A session therefore keeps the player frozen
 * from the moment it is registered (same tick as the join event) until the server thread has finished the
 * consequences and called {@link #remove(AuthSession)}. This closes the window between "resolved on a JDA
 * thread" and "released on the server thread".
 *
 * <h2>Threading</h2>
 * Reads ({@link #isHeld}, {@link #byPlayer}, {@link #byId}) are lock-free and safe from any thread, including the
 * async chat thread and JDA threads. Mutations are serialised internally.
 */
public final class SessionRegistry {

    private final ConcurrentMap<UUID, AuthSession> byPlayer = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, AuthSession> byId = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    /**
     * Registers a session as the player's current one. A previous session of the same player is removed and, if
     * still pending, resolved as {@link AuthSession.Resolution#CANCELLED}. Replacing one holding session by another
     * (e.g. AWAITING_LOGIN_PLUGIN → CHALLENGE) is atomic, so the player stays held throughout.
     *
     * <p>A registered holding session (pending or resolved-but-not-removed) is never replaced by a non-holding one:
     * that would silently release a held player. Callers check {@link #isHeld(UUID)} first (the held-sender rule
     * already forbids e.g. {@code /discord2fa unlink} while held).
     *
     * @param session the new session
     * @return the replaced session, if any (already cancelled or resolved)
     * @throws IllegalArgumentException if another player's session already uses the same id
     * @throws IllegalStateException    if {@code session} does not hold the player but the registered one does
     */
    public Optional<AuthSession> register(AuthSession session) {
        Objects.requireNonNull(session, "session");
        synchronized (lock) {
            AuthSession sameId = byId.get(session.id());
            if (sameId != null && sameId != session && !sameId.playerId().equals(session.playerId())) {
                throw new IllegalArgumentException("duplicate session id");
            }
            AuthSession current = byPlayer.get(session.playerId());
            if (current != null && current != session && current.kind().holdsPlayer()
                    && !session.kind().holdsPlayer()) {
                throw new IllegalStateException("a non-holding session would release a held player");
            }
            AuthSession previous = byPlayer.put(session.playerId(), session);
            if (previous != null && previous != session) {
                byId.remove(previous.id(), previous);
                previous.resolve(AuthSession.Resolution.CANCELLED);
            }
            byId.put(session.id(), session);
            return previous == session ? Optional.empty() : Optional.ofNullable(previous);
        }
    }

    /**
     * @param playerId player UUID
     * @return the player's current session (pending or resolved-but-not-yet-removed)
     */
    public Optional<AuthSession> byPlayer(UUID playerId) {
        return playerId == null ? Optional.empty() : Optional.ofNullable(byPlayer.get(playerId));
    }

    /**
     * @param sessionId session id from a button component id
     * @return the session, if still registered
     */
    public Optional<AuthSession> byId(String sessionId) {
        return sessionId == null ? Optional.empty() : Optional.ofNullable(byId.get(sessionId));
    }

    /**
     * @param playerId player UUID
     * @return true if a registered session of a holding kind exists for the player (see class doc)
     */
    public boolean isHeld(UUID playerId) {
        AuthSession s = playerId == null ? null : byPlayer.get(playerId);
        return s != null && s.kind().holdsPlayer();
    }

    /**
     * @param playerId player UUID
     * @param kind     kind to test
     * @return true if the player's registered session has this kind
     */
    public boolean isHeldAs(UUID playerId, AuthSession.Kind kind) {
        AuthSession s = playerId == null ? null : byPlayer.get(playerId);
        return s != null && s.kind() == kind;
    }

    /**
     * Removes the session only if it is still the registered instance for its player (a newer session is never
     * removed by a stale continuation). Does not resolve it.
     *
     * @param session session to remove
     * @return true if it was removed
     */
    public boolean remove(AuthSession session) {
        if (session == null) {
            return false;
        }
        synchronized (lock) {
            boolean removed = byPlayer.remove(session.playerId(), session);
            byId.remove(session.id(), session);
            return removed;
        }
    }

    /**
     * Removes whatever session the player has. Does not resolve it; callers that are not sure it is resolved
     * should call {@code resolve(CANCELLED)} on the returned session.
     *
     * @param playerId player UUID
     * @return the removed session, if any
     */
    public Optional<AuthSession> removePlayer(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        synchronized (lock) {
            AuthSession s = byPlayer.remove(playerId);
            if (s != null) {
                byId.remove(s.id(), s);
            }
            return Optional.ofNullable(s);
        }
    }

    /** @return a snapshot of all registered sessions */
    public Collection<AuthSession> all() {
        return Collections.unmodifiableList(new ArrayList<>(byPlayer.values()));
    }

    /** @return number of registered sessions */
    public int size() {
        return byPlayer.size();
    }

    /**
     * Resolves every pending session as CANCELLED and empties the registry (plugin disable).
     *
     * @return the sessions that were registered
     */
    public Collection<AuthSession> clear() {
        synchronized (lock) {
            Collection<AuthSession> snapshot = new ArrayList<>(byPlayer.values());
            byPlayer.clear();
            byId.clear();
            snapshot.forEach(s -> s.resolve(AuthSession.Resolution.CANCELLED));
            return Collections.unmodifiableCollection(snapshot);
        }
    }
}
