package io.github.eylexlive.discord2fa.discord;

import java.util.Objects;
import java.util.Optional;

/**
 * Component ids of the approval buttons (spec 5.3.2): {@code d2fa:approve:<sessionId>} and
 * {@code d2fa:deny:<sessionId>}, where {@code sessionId} is the random 128-bit hex id from
 * {@code CodeGenerator#sessionId()} (never the UUID). No Bukkit or JDA imports.
 */
public final class ButtonIds {

    /** Prefix shared by every component id of this plugin. */
    public static final String PREFIX = "d2fa:";
    /** Discord's maximum custom id length. */
    public static final int MAX_LENGTH = 100;

    /** Which button was pressed. */
    public enum Action {
        APPROVE("approve"),
        DENY("deny"),
        /**
         * Coordinator addition to A7.1.4: {@code [This isn't me]} on an administrator's link notice,
         * {@code d2fa:notme:<reference>} with the reference {@code <player uuid, 32 hex>.<link reference>}; stateless
         * (no tracked message, no session), so it works after a restart.
         */
        NOT_ME("notme");

        private final String key;

        Action(String key) {
            this.key = key;
        }

        /** @return the id segment ({@code approve} / {@code deny}) */
        public String key() {
            return key;
        }
    }

    /**
     * A parsed component id.
     *
     * @param action    which button
     * @param sessionId session id
     */
    public static final class Parsed {
        private final Action action;
        private final String sessionId;

        public Parsed(Action action, String sessionId) {
            this.action = action;
            this.sessionId = sessionId;
        }

        public Action action() {
            return action;
        }

        public String sessionId() {
            return sessionId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Parsed)) {
                return false;
            }
            Parsed that = (Parsed) o;
            return Objects.equals(action, that.action)
                    && Objects.equals(sessionId, that.sessionId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(action, sessionId);
        }

        @Override
        public String toString() {
            return "Parsed[action=" + action + ", sessionId=" + sessionId + "]";
        }
    }

    private ButtonIds() {
    }

    /**
     * @param action    button
     * @param sessionId session id (hex, no ':')
     * @return the component id
     */
    public static String of(Action action, String sessionId) {
        if (sessionId == null || sessionId.isEmpty() || sessionId.indexOf(':') >= 0) {
            throw new IllegalArgumentException("invalid session id");
        }
        String id = PREFIX + action.key() + ":" + sessionId;
        if (id.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("component id too long");
        }
        return id;
    }

    /** @return {@code d2fa:approve:<sessionId>} */
    public static String approve(String sessionId) {
        return of(Action.APPROVE, sessionId);
    }

    /** @return {@code d2fa:deny:<sessionId>} */
    public static String deny(String sessionId) {
        return of(Action.DENY, sessionId);
    }

    /**
     * @param reference {@code <uuid hex>.<link reference>} (no ':')
     * @return {@code d2fa:notme:<reference>}
     */
    public static String notMe(String reference) {
        return of(Action.NOT_ME, reference);
    }

    /**
     * @param componentId id from {@code ButtonInteractionEvent#getComponentId()}, may be null
     * @return the parsed id, or empty if it is not one of ours (the gateway then ignores the event)
     */
    public static Optional<Parsed> parse(String componentId) {
        if (componentId == null || !componentId.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String rest = componentId.substring(PREFIX.length());
        int colon = rest.indexOf(':');
        if (colon <= 0 || colon == rest.length() - 1) {
            return Optional.empty();
        }
        String key = rest.substring(0, colon);
        String session = rest.substring(colon + 1);
        if (session.indexOf(':') >= 0) {
            return Optional.empty();
        }
        for (Action a : Action.values()) {
            if (a.key().equals(key)) {
                return Optional.of(new Parsed(a, session));
            }
        }
        return Optional.empty();
    }
}
