package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.testing.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkRequestsTest {

    private final MutableClock clock = new MutableClock();
    private final LinkRequests links = new LinkRequests(new CodeGenerator(), clock, Duration.ofMinutes(5));
    private final UUID player = UUID.randomUUID();

    @Test
    void createAndConsumeOnce() {
        LinkRequests.Request r = links.create(player, "Steve");
        assertTrue(r.code().matches("[A-Z2-9]{6}"));
        assertEquals(player, links.pendingFor(player).get().playerId());
        LinkRequests.Result ok = links.consume(r.code().toLowerCase(), "111111111111111111");
        assertEquals(LinkRequests.Status.OK, ok.status());
        assertEquals(player, ok.request().playerId());
        assertEquals(LinkRequests.Status.INVALID, links.consume(r.code(), "111111111111111111").status());
        assertFalse(links.pendingFor(player).isPresent());
    }

    @Test
    void expiresAfterTtl() {
        LinkRequests.Request r = links.create(player, "Steve");
        clock.advance(Duration.ofMinutes(5));
        assertFalse(links.pendingFor(player).isPresent());
        assertEquals(LinkRequests.Status.INVALID, links.consume(r.code(), "1").status());
        assertEquals(0, links.size());
    }

    @Test
    void newCodeReplacesOld() {
        LinkRequests.Request first = links.create(player, "Steve");
        LinkRequests.Request second = links.create(player, "Steve");
        assertEquals(LinkRequests.Status.INVALID, links.consume(first.code(), null).status());
        assertEquals(LinkRequests.Status.OK, links.consume(second.code(), null).status());
    }

    @Test
    void cancel() {
        LinkRequests.Request r = links.create(player, "Steve");
        links.cancel(player);
        assertEquals(LinkRequests.Status.INVALID, links.consume(r.code(), null).status());
    }

    @Test
    void rateLimitsWrongCodesPerDiscordUser() {
        LinkRequests.Request r = links.create(player, "Steve");
        String attacker = "222222222222222222";
        for (int i = 0; i < LinkRequests.MAX_FAILURES_PER_WINDOW; i++) {
            assertEquals(LinkRequests.Status.INVALID, links.consume("ZZZZZZ", attacker).status());
        }
        assertEquals(LinkRequests.Status.RATE_LIMITED, links.consume(r.code(), attacker).status());
        // another user is not affected, and the code is still valid
        assertEquals(LinkRequests.Status.OK, links.consume(r.code(), "333333333333333333").status());
        // window passes
        clock.advance(Duration.ofMinutes(5));
        assertEquals(LinkRequests.Status.INVALID, links.consume("ZZZZZZ", attacker).status());
    }

    @Test
    void purgeExpired() {
        links.create(player, "a");
        links.create(UUID.randomUUID(), "b");
        clock.advance(Duration.ofMinutes(6));
        assertEquals(2, links.purgeExpired());
        assertEquals(0, links.size());
    }

    @Test
    void rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class,
                () -> new LinkRequests(new CodeGenerator(), clock, Duration.ZERO));
    }

    @Test
    void successDoesNotResetTheFailureCounter() {
        String attacker = "222222222222222222";
        for (int i = 0; i < LinkRequests.MAX_FAILURES_PER_WINDOW - 1; i++) {
            assertEquals(LinkRequests.Status.INVALID, links.consume("ZZZZZZ", attacker).status());
        }
        LinkRequests.Request own = links.create(UUID.randomUUID(), "Alt");
        assertEquals(LinkRequests.Status.OK, links.consume(own.code(), attacker).status());
        assertEquals(LinkRequests.Status.INVALID, links.consume("ZZZZZZ", attacker).status());
        assertEquals(LinkRequests.Status.RATE_LIMITED, links.consume("ZZZZZZ", attacker).status());
    }

    @Test
    void nullUserIsRateLimitedUnderASharedKey() {
        for (int i = 0; i < LinkRequests.MAX_FAILURES_PER_WINDOW; i++) {
            assertEquals(LinkRequests.Status.INVALID, links.consume("ZZZZZZ", null).status());
        }
        assertEquals(LinkRequests.Status.RATE_LIMITED, links.consume("ZZZZZZ", null).status());
    }

    // ------------------------------------------------------------------ follow-up 22 Nov: look-alike-free codes

    /** No 0 O Q, 1 I L, 5 S, 6 G, 8 B, 2 Z (the in-game IH8QS72S was misread as IH8Q5725). */
    private static void assertLookAlikeFree(String code) {
        assertTrue(code.matches("[ACDEFHJKMNPRTUVWXY3479]+"), code);
        assertFalse(code.matches(".*[0OQ1IL5S6G8B2Z].*"), code);
    }

    @Test
    void selfAndAdminCodesUseTheLookAlikeFreeAlphabet() {
        for (int i = 0; i < 300; i++) {
            LinkRequests.Request self = links.create(UUID.randomUUID(), "P" + i);
            assertEquals(CodeGenerator.LINK_CODE_LENGTH, self.code().length());
            assertLookAlikeFree(self.code());
            assertEquals(self.code(), LinkRequests.display(self), "a self-link code is shown as it is");
            LinkRequests.Request admin = links.createAdmin(UUID.randomUUID(), "A" + i, Duration.ofHours(24));
            assertEquals(LinkRequests.ADMIN_CODE_LENGTH, admin.code().length());
            assertLookAlikeFree(admin.code());
            String shown = LinkRequests.display(admin);
            assertTrue(shown.matches("[ACDEFHJKMNPRTUVWXY3479]{4}-[ACDEFHJKMNPRTUVWXY3479]{4}"), shown);
            assertEquals(admin.code(), shown.replace("-", ""));
        }
        assertEquals(CodeGenerator.BACKUP_ALPHABET, CodeGenerator.LINK_ALPHABET);
    }

    @Test
    void adminCodesAreAcceptedWithOrWithoutDashInAnyCaseWithSpaces() {
        String[] forms = {"%s", "%s", "  %s  ", "%s"};
        for (int i = 0; i < forms.length; i++) {
            UUID p = UUID.randomUUID();
            LinkRequests.Request r = links.createAdmin(p, "Staff" + i, Duration.ofHours(24));
            String shown = LinkRequests.display(r);
            String typed;
            switch (i) {
                case 0: typed = shown; break;                                   // ACDE-FHJK
                case 1: typed = r.code().toLowerCase(java.util.Locale.ROOT); break; // acdefhjk
                case 2: typed = String.format(forms[i], shown.toLowerCase(java.util.Locale.ROOT)); break;
                default: typed = "\t" + shown.substring(0, 4) + " " + shown.substring(5) + "\n"; break;
            }
            LinkRequests.Result res = links.consume(typed, "44444444444444444" + i);
            assertEquals(LinkRequests.Status.OK, res.status(), typed);
            assertEquals(p, res.request().playerId());
        }
        LinkRequests.Request self = links.create(player, "Steve");
        assertEquals(LinkRequests.Status.OK,
                links.consume(" " + self.code().toLowerCase(java.util.Locale.ROOT) + " ", "555555555555555555").status());
    }

    /** Codes issued before the follow-up (old alphabet) stay valid until they expire. */
    @Test
    void anOldAlphabetCodeStaysValidUntilItExpires() {
        UUID p = UUID.randomUUID();
        LinkRequests.Request old = new LinkRequests.Request("IH8QS72S", p, "Old", clock.millis() + 60_000L, true);
        assertTrue(links.restore(old));
        assertEquals(LinkRequests.Status.OK, links.consume("ih8q-s72s", "666666666666666666").status());
        LinkRequests.Request old2 = new LinkRequests.Request("Q0S1Z2", p, "Old", clock.millis() + 60_000L);
        assertTrue(links.restore(old2));
        clock.advance(Duration.ofMinutes(2));
        assertEquals(LinkRequests.Status.INVALID, links.consume("Q0S1Z2", "666666666666666666").status());
    }

    /** The per-Discord-user limit also guards administrators' codes (5 wrong per window, then refused unseen). */
    @Test
    void theFailureLimitAlsoGuardsAdminCodes() {
        LinkRequests.Request r = links.createAdmin(player, "Staff", Duration.ofHours(24));
        String attacker = "777777777777777777";
        for (int i = 0; i < LinkRequests.MAX_FAILURES_PER_WINDOW; i++) {
            assertEquals(LinkRequests.Status.INVALID, links.consume("AAAA-AAAA", attacker).status());
        }
        assertEquals(LinkRequests.Status.RATE_LIMITED, links.consume(LinkRequests.display(r), attacker).status(),
                "even the right code is not looked up once the limit is reached");
        clock.advance(Duration.ofMinutes(4));
        assertEquals(LinkRequests.Status.RATE_LIMITED, links.consume("AAAA-AAAA", attacker).status());
        clock.advance(Duration.ofMinutes(1));
        assertEquals(LinkRequests.Status.OK, links.consume(LinkRequests.display(r), attacker).status(),
                "after the window the attempts age out");
        assertEquals(5, LinkRequests.MAX_FAILURES_PER_WINDOW, "the limit stated in docs/v4-notes/A5.md");
    }
}
