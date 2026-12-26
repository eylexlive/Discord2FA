package io.github.eylexlive.discord2fa.discord;

import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.exceptions.RateLimitedException;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Maps JDA failures to the gateway's result types and to short log reasons (package B, package-private).
 * Never includes message texts, codes or the token: JDA's exception texts carry only the Discord error code and
 * its meaning.
 */
final class Failures {

    /** Discord error "You are opening direct messages too fast" ({@code ErrorResponse.OPEN_DM_TOO_FAST}). */
    static final int CODE_OPEN_DM_TOO_FAST = 40003;
    /** {@code ErrorResponse.UNKNOWN_WEBHOOK}: the interaction webhook is gone (token expired after 15 min). */
    static final int CODE_UNKNOWN_WEBHOOK = 10015;
    /** {@code ErrorResponse.UNKNOWN_INTERACTION}: the interaction was not acknowledged in time. */
    static final int CODE_UNKNOWN_INTERACTION = 10062;
    /** {@code ErrorResponse.INVALID_WEBHOOK_TOKEN}. */
    static final int CODE_INVALID_WEBHOOK_TOKEN = 50027;

    private Failures() {
    }

    /** @return the innermost meaningful cause (unwraps CompletionException / ExecutionException) */
    static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while ((cur instanceof CompletionException || cur instanceof ExecutionException) && cur.getCause() != null) {
            cur = cur.getCause();
        }
        return cur;
    }

    /** @return the Discord JSON error code, or -1 if {@code t} is not an {@link ErrorResponseException} */
    static int discordCode(Throwable t) {
        Throwable cur = unwrap(t);
        return cur instanceof ErrorResponseException ? ((ErrorResponseException) cur).getErrorCode() : -1;
    }

    /**
     * @param t failure of a send (retrieveUserById, openPrivateChannel, sendMessage or a channel post)
     * @return the delivery result: 50278 / 50007 / 10013 / 40003 / 50001 per
     * {@link DeliveryResult#fromDiscordErrorCode(int)};
     * a requester that was stopped or a cancelled request (JDA shutting down) = {@link DeliveryResult#BOT_UNAVAILABLE};
     * a non-numeric id = {@link DeliveryResult#UNKNOWN_USER}; other rate limits, timeouts and everything else =
     * {@link DeliveryResult#ERROR}
     */
    static DeliveryResult delivery(Throwable t) {
        Throwable cur = unwrap(t);
        if (cur instanceof ErrorResponseException) {
            return DeliveryResult.fromDiscordErrorCode(((ErrorResponseException) cur).getErrorCode());
        }
        if (cur instanceof RejectedExecutionException || cur instanceof CancellationException) {
            return DeliveryResult.BOT_UNAVAILABLE;
        }
        if (cur instanceof NumberFormatException) {
            return DeliveryResult.UNKNOWN_USER;
        }
        return DeliveryResult.ERROR;
    }

    /**
     * @param t failure of {@code retrieveUserById}
     * @return the lookup status (10013 = UNKNOWN_USER, JDA stopped = BOT_UNAVAILABLE, non-numeric = INVALID_ID)
     */
    static UserLookup.Status lookup(Throwable t) {
        Throwable cur = unwrap(t);
        if (cur instanceof ErrorResponseException) {
            return ((ErrorResponseException) cur).getErrorCode() == DeliveryResult.CODE_UNKNOWN_USER
                    ? UserLookup.Status.UNKNOWN_USER : UserLookup.Status.ERROR;
        }
        if (cur instanceof RejectedExecutionException || cur instanceof CancellationException) {
            return UserLookup.Status.BOT_UNAVAILABLE;
        }
        if (cur instanceof NumberFormatException) {
            return UserLookup.Status.INVALID_ID;
        }
        return UserLookup.Status.ERROR;
    }

    /** @return true for Discord's DM anti-spam answer 40003 */
    static boolean isDmTooFast(Throwable t) {
        return discordCode(t) == CODE_OPEN_DM_TOO_FAST;
    }

    /** @return true if an interaction hook can no longer be used (expired token, unknown webhook/interaction) */
    static boolean isInteractionGone(Throwable t) {
        int code = discordCode(t);
        return code == CODE_UNKNOWN_WEBHOOK || code == CODE_UNKNOWN_INTERACTION || code == CODE_INVALID_WEBHOOK_TOKEN;
    }

    /**
     * @param t a failure
     * @return a short reason for the log, e.g. {@code Discord error 50278 (Cannot send messages ...)},
     * {@code timed out}, {@code rate limited}
     */
    static String describe(Throwable t) {
        Throwable cur = unwrap(t);
        if (cur instanceof ErrorResponseException) {
            ErrorResponseException e = (ErrorResponseException) cur;
            if (e.getErrorCode() == -1) {
                // JDA wraps I/O failures (DNS, refused connection, TLS) as code -1 (FIX discord-login-failure-double-severe);
                // privacy: the I/O text names the proxy's or the server's address, so only the cause's class is shown
                Throwable cause = e.getCause();
                return "network error (" + (cause == null ? "I/O" : cause.getClass().getSimpleName()) + ")";
            }
            return "Discord error " + e.getErrorCode() + " (" + e.getMeaning() + ")";
        }
        if (cur instanceof RateLimitedException) {
            return "rate limited by Discord";
        }
        if (cur instanceof TimeoutException) {
            return "timed out";
        }
        if (cur instanceof RejectedExecutionException || cur instanceof CancellationException) {
            return "bot is shutting down";
        }
        if (cur instanceof IllegalArgumentException || cur instanceof IllegalStateException) {
            // JDA's argument checks quote the offending value (message content may contain a code): class only
            return cur.getClass().getSimpleName();
        }
        if (cur instanceof java.io.IOException) {
            // privacy: socket / DNS / TLS texts carry host names and addresses (bot-proxy, the server's own address)
            return cur.getClass().getSimpleName();
        }
        String msg = cur.getMessage();
        return cur.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }
}
