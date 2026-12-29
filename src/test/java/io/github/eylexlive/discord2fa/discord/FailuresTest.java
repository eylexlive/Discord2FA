package io.github.eylexlive.discord2fa.discord;

import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FailuresTest {

    static ErrorResponseException discordError(int code) {
        ErrorResponseException e = mock(ErrorResponseException.class);
        when(e.getErrorCode()).thenReturn(code);
        when(e.getMeaning()).thenReturn("meaning " + code);
        return e;
    }

    @Test
    void deliveryMapsDiscordCodes() {
        assertEquals(DeliveryResult.NO_MUTUAL_GUILD, Failures.delivery(discordError(50278)));
        assertEquals(DeliveryResult.DMS_CLOSED, Failures.delivery(discordError(50007)));
        assertEquals(DeliveryResult.UNKNOWN_USER, Failures.delivery(discordError(10013)));
        // hardening (spec A3.3): distinct results instead of ERROR
        assertEquals(DeliveryResult.MISSING_ACCESS, Failures.delivery(discordError(50001)));
        assertEquals(DeliveryResult.RATE_LIMITED, Failures.delivery(discordError(40003)));
        assertEquals(DeliveryResult.ERROR, Failures.delivery(discordError(50013)));
    }

    @Test
    void deliveryUnwrapsAndMapsNonDiscordFailures() {
        assertEquals(DeliveryResult.NO_MUTUAL_GUILD,
                Failures.delivery(new CompletionException(new ExecutionException(discordError(50278)))));
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, Failures.delivery(new RejectedExecutionException()));
        assertEquals(DeliveryResult.BOT_UNAVAILABLE, Failures.delivery(new CancellationException()));
        assertEquals(DeliveryResult.UNKNOWN_USER, Failures.delivery(new NumberFormatException("x")));
        assertEquals(DeliveryResult.ERROR, Failures.delivery(new TimeoutException()));
        assertEquals(DeliveryResult.ERROR, Failures.delivery(new IllegalArgumentException("x")));
    }

    @Test
    void lookupMapping() {
        assertEquals(UserLookup.Status.UNKNOWN_USER, Failures.lookup(discordError(10013)));
        assertEquals(UserLookup.Status.ERROR, Failures.lookup(discordError(50001)));
        assertEquals(UserLookup.Status.BOT_UNAVAILABLE, Failures.lookup(new RejectedExecutionException()));
        assertEquals(UserLookup.Status.INVALID_ID, Failures.lookup(new NumberFormatException()));
        assertEquals(UserLookup.Status.ERROR, Failures.lookup(new RuntimeException()));
    }

    @Test
    void specialCodes() {
        assertTrue(Failures.isDmTooFast(new CompletionException(discordError(40003))));
        assertFalse(Failures.isDmTooFast(discordError(50007)));
        assertTrue(Failures.isInteractionGone(discordError(10015)));
        assertTrue(Failures.isInteractionGone(discordError(10062)));
        assertTrue(Failures.isInteractionGone(discordError(50027)));
        assertFalse(Failures.isInteractionGone(discordError(10008)));
        assertEquals(-1, Failures.discordCode(new RuntimeException()));
    }

    @Test
    void describeNeverQuotesArgumentValues() {
        String secret = "Content may not be longer than 2000 characters! Provided: \"code 123456\"";
        assertEquals("IllegalArgumentException", Failures.describe(new IllegalArgumentException(secret)));
        assertEquals("IllegalStateException", Failures.describe(new IllegalStateException(secret)));
        assertEquals("RuntimeException", Failures.describe(new RuntimeException(secret)));
        ErrorResponseException discord = discordError(50278);
        when(discord.getMeaning()).thenReturn(secret);
        String reason = Failures.describe(discord);
        assertTrue(reason.startsWith("Discord error 50278"));
        assertFalse(reason.contains(secret));
        assertEquals("timed out", Failures.describe(new CompletionException(new TimeoutException())));
        assertEquals("bot is shutting down", Failures.describe(new RejectedExecutionException()));
    }

    /** Privacy pass: network errors carry the proxy's / server's address in their text; only the class is shown. */
    @Test
    void describeNeverQuotesNetworkErrorTexts() {
        String where = "Failed to connect to /198.51.100.4:1080";
        assertEquals("ConnectException", Failures.describe(new java.net.ConnectException(where)));
        assertEquals("UnknownHostException", Failures.describe(new java.util.concurrent.CompletionException(
                new java.net.UnknownHostException("vps.example.net"))));
        ErrorResponseException io = discordError(-1);
        when(io.getMeaning()).thenReturn("java.net.ConnectException: " + where);
        when(io.getCause()).thenReturn(new java.net.ConnectException(where));
        String d = Failures.describe(io);
        assertTrue(d.startsWith("network error") && d.contains("ConnectException"), d);
        assertFalse(d.contains("198.51"), d);
    }
}
