package io.github.eylexlive.discord2fa.config;

import java.io.File;
import java.nio.charset.Charset;
import java.util.logging.Logger;

/**
 * Child-JVM probe for {@link MessagesLoadTest}: run with {@code -Dfile.encoding=windows-1254}. Runs
 * {@link ConfigMigrator} on the {@code config.yml} of the given folder (which appends the missing v4 keys) and loads
 * the texts with {@link MessagesLoader}, then prints whether the owner's edited non-ASCII text and an appended
 * bundled text read back intact.
 */
public final class MessagesCharsetProbe {

    private MessagesCharsetProbe() {
    }

    public static void main(String[] args) {
        Logger logger = Logger.getAnonymousLogger();
        File folder = new File(args[0]);
        new ConfigMigrator(folder, logger).run(() -> MessagesLoadTest.RESOURCES.apply("config.yml"));
        Messages m = MessagesLoader.load(folder, MessagesLoadTest.RESOURCES, logger, false);
        System.out.println("default=" + Charset.defaultCharset().name());
        System.out.println("edited=" + m.raw(MessageKeys.CHALLENGE_TIMEOUT_KICK).contains("ığüşöçİ"));
        System.out.println("inserted=" + m.raw(MessageKeys.LOGIN_SHUTDOWN_KICK).contains("Server closed"));
    }
}
