package io.github.eylexlive.discord2fa.testing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

/** Test clock that only moves when told to. Thread-safe. Shared fixture for all packages' tests. */
public final class MutableClock extends Clock {

    private final AtomicLong millis;

    /** Starts at 2026-01-01T00:00:00Z. */
    public MutableClock() {
        this(Instant.parse("2026-01-01T00:00:00Z").toEpochMilli());
    }

    /** @param startMillis start time, epoch millis */
    public MutableClock(long startMillis) {
        this.millis = new AtomicLong(startMillis);
    }

    /** @param d amount to move forward */
    public void advance(Duration d) {
        millis.addAndGet(d.toMillis());
    }

    /** @param ms milliseconds to move forward */
    public void advanceMillis(long ms) {
        millis.addAndGet(ms);
    }

    @Override
    public long millis() {
        return millis.get();
    }

    @Override
    public Instant instant() {
        return Instant.ofEpochMilli(millis.get());
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }
}
