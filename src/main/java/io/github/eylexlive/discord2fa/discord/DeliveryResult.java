package io.github.eylexlive.discord2fa.discord;

/**
 * Outcome of sending a Discord message (spec 5.3.8). Every failure is reported to the player in game with the
 * matching message ({@code config.MessageKeys#forDelivery}); nothing fails silently (v3 defect 5).
 * No Bukkit or JDA imports.
 */
public enum DeliveryResult {
    /** Discord accepted the message. */
    SENT,
    /** The user shares no server with the bot (Discord error 50278, measured). */
    NO_MUTUAL_GUILD,
    /** The user does not accept DMs from the bot (Discord error 50007 {@code CANNOT_SEND_TO_USER}). */
    DMS_CLOSED,
    /** No Discord user with that id (Discord error 10013), or the id is not a number. */
    UNKNOWN_USER,
    /** No JDA instance, or JDA status is not CONNECTED (spec 5.4). */
    BOT_UNAVAILABLE,
    /**
     * Discord answered 40003 ("opening direct messages too fast"), also after the gateway's one retry (spec A3.3,
     * hardening; before it this was {@link #ERROR}).
     */
    RATE_LIMITED,
    /**
     * Discord answered 50001 ("missing access"): for a DM a stale or inaccessible DM channel, for a channel post a
     * channel the bot cannot see (spec A3.3, hardening; before it this was {@link #ERROR}).
     */
    MISSING_ACCESS,
    /** Any other failure (network, rate limit exhaustion, missing permission in a channel, ...). */
    ERROR;

    /** Discord error code for "no mutual guilds" ({@code ErrorResponse.NO_MUTUAL_GUILDS}). */
    public static final int CODE_NO_MUTUAL_GUILDS = 50278;
    /** Discord error code for "cannot send messages to this user" ({@code ErrorResponse.CANNOT_SEND_TO_USER}). */
    public static final int CODE_CANNOT_SEND_TO_USER = 50007;
    /** Discord error code for "unknown user" ({@code ErrorResponse.UNKNOWN_USER}). */
    public static final int CODE_UNKNOWN_USER = 10013;
    /** Discord error code for "opening DMs too fast" ({@code ErrorResponse.OPEN_DM_TOO_FAST}). */
    public static final int CODE_OPEN_DM_TOO_FAST = 40003;
    /** Discord error code for "missing access" ({@code ErrorResponse.MISSING_ACCESS}). */
    public static final int CODE_MISSING_ACCESS = 50001;

    /** @return true only for {@link #SENT} */
    public boolean isSuccess() {
        return this == SENT;
    }

    /**
     * Maps a Discord JSON error code (JDA {@code ErrorResponseException#getErrorCode()}) to a result.
     * Codes verified against JDA 6.7.0 {@code ErrorResponse}: 50278 NO_MUTUAL_GUILDS, 50007 CANNOT_SEND_TO_USER,
     * 10013 UNKNOWN_USER, 40003 OPEN_DM_TOO_FAST, 50001 MISSING_ACCESS.
     *
     * @param discordErrorCode the error code
     * @return the matching result, {@link #ERROR} for anything else
     */
    public static DeliveryResult fromDiscordErrorCode(int discordErrorCode) {
        switch (discordErrorCode) {
            case CODE_NO_MUTUAL_GUILDS:
                return NO_MUTUAL_GUILD;
            case CODE_CANNOT_SEND_TO_USER:
                return DMS_CLOSED;
            case CODE_UNKNOWN_USER:
                return UNKNOWN_USER;
            case CODE_OPEN_DM_TOO_FAST:
                return RATE_LIMITED;
            case CODE_MISSING_ACCESS:
                return MISSING_ACCESS;
            default:
                return ERROR;
        }
    }
}
