package io.github.eylexlive.discord2fa.hook;

import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Detects that DiscordSRV reported an error during one account-link look-up.
 *
 * <p>Why: DiscordSRV's JDBC back-end ({@code JdbcAccountLinkManager#getDiscordIdBypassCache}, 1.29.0 and 1.30.5,
 * javap) catches {@code SQLException}, logs it with {@code DiscordSRV.error(Throwable)} and returns null, which is
 * indistinguishable from "not linked". {@code DiscordSRV.error} logs through {@code getPlugin().getLogger()}
 * synchronously on the calling thread. This handler is attached to that logger; a SEVERE record (or any record with
 * a throwable) published on a thread that is currently {@linkplain #arm() armed} marks that look-up as failed.
 * Records from other threads are ignored, so DiscordSRV's unrelated errors never fail a look-up.
 *
 * <p>The handler only observes: it never formats, prints or drops records.
 */
final class SevereDetector extends Handler {

    private final ThreadLocal<boolean[]> armed = new ThreadLocal<>();

    /** Starts watching the current thread. */
    void arm() {
        armed.set(new boolean[1]);
    }

    /**
     * Stops watching the current thread.
     *
     * @return whether an error was published on this thread since {@link #arm()}
     */
    boolean disarm() {
        boolean[] flag = armed.get();
        armed.remove();
        return flag != null && flag[0];
    }

    /** @return whether {@code logger} passes SEVERE records to its handlers (false = the detector is blind) */
    static boolean canSee(Logger logger) {
        return logger != null && logger.isLoggable(Level.SEVERE);
    }

    @Override
    public void publish(LogRecord record) {
        if (record == null) {
            return;
        }
        boolean[] flag = armed.get();
        if (flag == null) {
            return;
        }
        Level level = record.getLevel();
        if (record.getThrown() != null || (level != null && level.intValue() >= Level.SEVERE.intValue())) {
            flag[0] = true;
        }
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }
}
