package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.core.AuthSession.CodeOutcome;
import io.github.eylexlive.discord2fa.core.AuthSession.Kind;
import io.github.eylexlive.discord2fa.core.AuthSession.PressResult;
import io.github.eylexlive.discord2fa.core.AuthSession.Resolution;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthSessionTest {

    private static final String OWNER = "123456789012345678";
    private static final String OTHER = "876543210987654321";
    private static final long T0 = 1_000_000L;
    private static final long TIMEOUT = 60_000L;

    private static AuthSession challenge(String code, int attempts) {
        return AuthSession.builder("s1", Kind.CHALLENGE, UUID.randomUUID(), "Steve")
                .discordId(OWNER).code(code).ipHash("h").window(T0, T0 + TIMEOUT).attempts(attempts).build();
    }

    @Test
    void approveByOwnerResolvesOnce() {
        AuthSession s = challenge(null, 5);
        assertTrue(s.isPending());
        assertEquals(PressResult.APPROVED, s.approve(OWNER, T0 + 1));
        assertFalse(s.isPending());
        assertEquals(Resolution.APPROVED, s.resolution().get());
        assertTrue(s.resolution().get().isSuccess());
        assertEquals(PressResult.NOT_PENDING, s.approve(OWNER, T0 + 2));
        assertEquals(PressResult.NOT_PENDING, s.deny(OWNER, T0 + 2));
    }

    @Test
    void wrongClickerChangesNothing() {
        AuthSession s = challenge(null, 5);
        assertEquals(PressResult.WRONG_USER, s.approve(OTHER, T0 + 1));
        assertEquals(PressResult.WRONG_USER, s.deny(null, T0 + 1));
        assertTrue(s.isPending());
        assertEquals(PressResult.DENIED, s.deny(OWNER, T0 + 1));
        assertFalse(s.resolution().get().isSuccess());
    }

    @Test
    void clickAfterDeadlineTimesOut() {
        AuthSession s = challenge(null, 5);
        assertEquals(PressResult.EXPIRED, s.approve(OWNER, T0 + TIMEOUT));
        assertEquals(Resolution.TIMED_OUT, s.resolution().get());
    }

    @Test
    void correctCode() {
        AuthSession s = challenge("123456", 5);
        AuthSession.CodeResult r = s.submitCode(" 123 456 ", Java8.listOf(), T0 + 1);
        assertEquals(CodeOutcome.CORRECT_CODE, r.outcome());
        assertEquals(Resolution.CODE, s.resolution().get());
        assertEquals(CodeOutcome.NOT_PENDING, s.submitCode("123456", Java8.listOf(), T0 + 2).outcome());
    }

    @Test
    void wrongCodesExhaustAttempts() {
        AuthSession s = challenge("123456", 3);
        AuthSession.CodeResult r1 = s.submitCode("000000", Java8.listOf(), T0 + 1);
        assertEquals(CodeOutcome.WRONG, r1.outcome());
        assertEquals(2, r1.attemptsLeft());
        assertEquals(CodeOutcome.WRONG, s.submitCode("000001", Java8.listOf(), T0 + 1).outcome());
        AuthSession.CodeResult r3 = s.submitCode("000002", Java8.listOf(), T0 + 1);
        assertEquals(CodeOutcome.EXHAUSTED, r3.outcome());
        assertEquals(0, r3.attemptsLeft());
        assertEquals(Resolution.ATTEMPTS_EXHAUSTED, s.resolution().get());
        assertEquals(CodeOutcome.NOT_PENDING, s.submitCode("123456", Java8.listOf(), T0 + 1).outcome());
    }

    @Test
    void backupCodeWorksInButtonModeAndReportsHash() {
        AuthSession s = challenge(null, 5); // BUTTON mode or bot unavailable: no session code
        String hash = Hashing.hashBackupCode("ABCDE23456");
        AuthSession.CodeResult r = s.submitCode("abcde-23456", Java8.listOf("other", hash), T0 + 1);
        assertEquals(CodeOutcome.CORRECT_BACKUP, r.outcome());
        assertEquals(hash, r.matchedBackupHash());
        assertEquals(Resolution.BACKUP_CODE, s.resolution().get());
    }

    @Test
    void codeAfterDeadlineTimesOut() {
        AuthSession s = challenge("123456", 5);
        assertEquals(CodeOutcome.EXPIRED, s.submitCode("123456", Java8.listOf(), T0 + TIMEOUT + 1).outcome());
        assertEquals(Resolution.TIMED_OUT, s.resolution().get());
    }

    @Test
    void blankCodeCountsAsWrong() {
        AuthSession s = challenge("123456", 2);
        AuthSession.CodeResult r = s.submitCode("  ", null, T0 + 1);
        assertEquals(CodeOutcome.WRONG, r.outcome());
        assertNull(r.matchedBackupHash());
    }

    @Test
    void nonChallengeKindsRejectCodes() {
        AuthSession link = AuthSession.builder("s2", Kind.LINK_REQUIRED, UUID.randomUUID(), "Alex")
                .window(T0, T0 + TIMEOUT).build();
        assertEquals(CodeOutcome.NOT_APPLICABLE, link.submitCode("123456", Java8.listOf(), T0).outcome());
        assertEquals(PressResult.NOT_PENDING, link.approve(OWNER, T0));
        assertTrue(link.kind().holdsPlayer());
        assertTrue(link.resolve(Resolution.LINKED));

        AuthSession unlink = AuthSession.builder("s3", Kind.UNLINK_CONFIRM, UUID.randomUUID(), "Alex")
                .discordId(OWNER).window(T0, T0 + TIMEOUT).build();
        assertFalse(unlink.kind().holdsPlayer());
        assertEquals(PressResult.APPROVED, unlink.approve(OWNER, T0));
    }

    @Test
    void builderValidates() {
        assertThrows(IllegalArgumentException.class, () -> challenge("1", 0));
        assertThrows(IllegalArgumentException.class, () -> AuthSession.builder("x", Kind.CHALLENGE,
                UUID.randomUUID(), "n").window(10, 5).build());
        assertThrows(IllegalArgumentException.class, () -> AuthSession.builder("x", Kind.UNLINK_CONFIRM,
                UUID.randomUUID(), "n").build());
        assertThrows(NullPointerException.class, () -> AuthSession.builder(null, Kind.CHALLENGE,
                UUID.randomUUID(), "n").build());
    }

    @Test
    void expireIfDue() {
        AuthSession s = challenge(null, 5);
        assertFalse(s.expireIfDue(T0 + TIMEOUT - 1));
        assertTrue(s.expireIfDue(T0 + TIMEOUT));
        assertFalse(s.expireIfDue(T0 + TIMEOUT + 5));
    }

    @Test
    void secondsLeftRoundsUp() {
        AuthSession s = challenge(null, 5);
        assertEquals(60, s.secondsLeft(T0));
        assertEquals(60, s.secondsLeft(T0 + 1));
        assertEquals(59, s.secondsLeft(T0 + 1000));
        assertEquals(0, s.secondsLeft(T0 + TIMEOUT + 10));
    }

    @Test
    void reminderScheduleMatchesV3() {
        List<Long> reminded = new ArrayList<>();
        for (long s = 60; s >= 0; s--) {
            if (AuthSession.shouldRemind(s, 60)) {
                reminded.add(s);
            }
        }
        assertEquals(Java8.listOf(50L, 40L, 30L, 20L, 10L, 5L, 4L, 3L, 2L, 1L), reminded);
    }

    @Test
    void toStringHidesCode() {
        assertFalse(challenge("987654", 5).toString().contains("987654"));
    }

    /**
     * Spec 6: approve, code, deny and timeout race each other; exactly one wins and only the winner reports a
     * resolving outcome.
     */
    @RepeatedTest(200)
    void raceHasExactlyOneWinner() throws Exception {
        AuthSession s = challenge("123456", 1);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger winners = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                boolean won;
                switch (n % 6) {
                    case 0:
                        won = s.approve(OWNER, T0 + 1) == PressResult.APPROVED;
                        break;
                    case 1:
                        won = s.deny(OWNER, T0 + 1) == PressResult.DENIED;
                        break;
                    case 2:
                        won = s.submitCode("123456", Java8.listOf(), T0 + 1).outcome() == CodeOutcome.CORRECT_CODE;
                        break;
                    case 3:
                        won = s.submitCode("000000", Java8.listOf(), T0 + 1).outcome() == CodeOutcome.EXHAUSTED;
                        break;
                    case 4:
                        won = s.expireIfDue(T0 + TIMEOUT);
                        break;
                    default:
                        won = s.resolve(Resolution.CANCELLED);
                }
                if (won) {
                    winners.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertEquals(1, winners.get());
        assertFalse(s.isPending());
    }

    @Test
    void awaitingLoginPluginAcceptsNoButtonsAndNoCodes() {
        AuthSession s = AuthSession.builder("w1", Kind.AWAITING_LOGIN_PLUGIN, UUID.randomUUID(), "Steve")
                .discordId(OWNER).window(T0, Long.MAX_VALUE).build();
        assertTrue(Kind.AWAITING_LOGIN_PLUGIN.holdsPlayer());
        assertEquals(PressResult.NOT_PENDING, s.approve(OWNER, T0));
        assertEquals(PressResult.NOT_PENDING, s.deny(OWNER, T0));
        assertEquals(CodeOutcome.NOT_APPLICABLE, s.submitCode("123456", Java8.listOf(), T0).outcome());
        assertTrue(s.isPending());
        assertTrue(s.resolve(Resolution.CANCELLED));
    }
}
