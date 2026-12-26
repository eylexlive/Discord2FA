package io.github.eylexlive.discord2fa.hook;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Logs each failure cause once until the hook works again, then one "recovered" line. Thread-safe. Messages never
 * contain player ids, UUIDs or Discord ids (callers pass fixed texts).
 */
final class OnceLog {

    private final Logger logger;
    private final String prefix;
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    OnceLog(Logger logger, String prefix) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.prefix = Objects.requireNonNull(prefix, "prefix");
    }

    /**
     * Logs {@code message} at {@code level} if {@code cause} was not reported since the last {@link #recovered()}.
     *
     * @return true if it was logged now
     */
    boolean once(String cause, Level level, String message) {
        return once(cause, level, message, null);
    }

    /** Same as {@link #once(String, Level, String)} with a throwable attached to the record. */
    boolean once(String cause, Level level, String message, Throwable thrown) {
        if (!reported.add(cause)) {
            return false;
        }
        if (thrown == null) {
            logger.log(level, prefix + message);
        } else {
            logger.log(level, prefix + message, thrown);
        }
        return true;
    }

    /** Forgets every reported cause; logs one INFO line if there was any. */
    void recovered() {
        if (reported.isEmpty()) {
            return;
        }
        reported.clear();
        logger.info(prefix + "working again.");
    }

    /** Forgets the given causes; logs one INFO line if any of them was reported. */
    void recovered(String... causes) {
        boolean any = false;
        for (String cause : causes) {
            any |= reported.remove(cause);
        }
        if (any) {
            logger.info(prefix + "working again.");
        }
    }

    /** @return whether {@code cause} is currently reported (tests) */
    boolean isReported(String cause) {
        return reported.contains(cause);
    }
}
