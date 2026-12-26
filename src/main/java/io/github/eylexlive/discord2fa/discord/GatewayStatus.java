package io.github.eylexlive.discord2fa.discord;

import java.util.Objects;

/**
 * Snapshot of the bot for {@code /discord2fa setup} (spec A3.6, hardening). No Bukkit or JDA types.
 *
 * @param state         login state
 * @param botName       bot user name, empty while unknown
 * @param applicationId application (client) id, empty while unknown
 * @param linkCommand   state of the {@code /link} registration
 */
public final class GatewayStatus {

    /** Login state of the bot. */
    public enum State {
        /** {@code bot-token} is empty or the placeholder: the bot is never started. */
        NO_TOKEN,
        /** Logging in, or reconnecting after a disconnect. */
        CONNECTING,
        /** Logged in and CONNECTED. */
        ONLINE,
        /** Login failed or the gateway was stopped. */
        OFFLINE
    }

    /** State of the global {@code /link} command registration ({@code upsertCommand}). */
    public enum CommandState {
        /** Not attempted yet (bot not ready). */
        NOT_STARTED,
        /** Sent, no answer yet. */
        PENDING,
        /** Discord accepted the command. */
        REGISTERED,
        /** Discord refused it or the request failed (logged with the reason). */
        FAILED
    }

    private final State state;
    private final String botName;
    private final String applicationId;
    private final CommandState linkCommand;

    public GatewayStatus(State state, String botName, String applicationId, CommandState linkCommand) {
        this.state = Objects.requireNonNull(state, "state");
        this.botName = botName == null ? "" : botName;
        this.applicationId = applicationId == null ? "" : applicationId;
        this.linkCommand = Objects.requireNonNull(linkCommand, "linkCommand");
    }

    public State state() {
        return state;
    }

    public String botName() {
        return botName;
    }

    public String applicationId() {
        return applicationId;
    }

    public CommandState linkCommand() {
        return linkCommand;
    }

    /**
     * The OAuth2 invite URL for a bot application with the scopes {@code bot} and {@code applications.commands}
     * and no permissions (spec A3.6): the bot only needs to share a server with the players (for DMs) and to
     * register {@code /link}; it never reads or writes server channels except an optional notification /
     * fallback channel, which the owner grants separately.
     *
     * @param applicationId the application id (a Discord snowflake)
     * @return the URL, or an empty string for an invalid id
     */
    public static String inviteUrl(String applicationId) {
        if (applicationId == null || !io.github.eylexlive.discord2fa.core.DiscordIds.isValidSnowflake(applicationId)) {
            return "";
        }
        return "https://discord.com/oauth2/authorize?client_id=" + applicationId
                + "&scope=bot%20applications.commands&permissions=0";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GatewayStatus)) {
            return false;
        }
        GatewayStatus that = (GatewayStatus) o;
        return state == that.state && botName.equals(that.botName) && applicationId.equals(that.applicationId)
                && linkCommand == that.linkCommand;
    }

    @Override
    public int hashCode() {
        return Objects.hash(state, botName, applicationId, linkCommand);
    }

    @Override
    public String toString() {
        return "GatewayStatus[state=" + state + ", botName=" + botName + ", applicationId=" + applicationId
                + ", linkCommand=" + linkCommand + "]";
    }
}
