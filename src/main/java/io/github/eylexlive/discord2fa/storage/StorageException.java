package io.github.eylexlive.discord2fa.storage;

/**
 * Wraps an I/O or SQL failure inside a storage future. Never contains clear-text IPs or codes in its message.
 */
public class StorageException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message description safe to log
     * @param cause   underlying exception
     */
    public StorageException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * @param message description safe to log
     */
    public StorageException(String message) {
        super(message);
    }
}
