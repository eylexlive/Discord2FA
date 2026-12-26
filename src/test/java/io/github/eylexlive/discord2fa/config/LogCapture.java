package io.github.eylexlive.discord2fa.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** A logger that records what it is given (package D tests). */
final class LogCapture extends Handler {

    final Logger logger;
    private final List<LogRecord> records = Collections.synchronizedList(new ArrayList<LogRecord>());

    LogCapture(String name) {
        logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(this);
        setLevel(Level.ALL);
    }

    @Override
    public void publish(LogRecord record) {
        records.add(record);
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }

    /** @return messages at WARNING or above */
    List<String> warnings() {
        List<String> out = new ArrayList<>();
        synchronized (records) {
            for (LogRecord r : records) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    out.add(r.getMessage());
                }
            }
        }
        return out;
    }

    /** @return every message, any level */
    List<String> all() {
        List<String> out = new ArrayList<>();
        synchronized (records) {
            for (LogRecord r : records) {
                out.add(r.getLevel() + " " + r.getMessage());
            }
        }
        return out;
    }

    /** @return every message joined, for "never contains" checks */
    String text() {
        return String.join("\n", all());
    }
}
