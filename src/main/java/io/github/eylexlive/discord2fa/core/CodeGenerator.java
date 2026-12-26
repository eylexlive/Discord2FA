package io.github.eylexlive.discord2fa.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Generates every secret the plugin hands out and compares user input against them.
 *
 * <p>All randomness comes from a {@link SecureRandom} (v3 defect 7). All comparisons of secrets use
 * {@link MessageDigest#isEqual(byte[], byte[])} so they run in constant time for equal-length input.
 *
 * <p>Thread-safety: instances are thread-safe ({@link SecureRandom} is thread-safe); one shared instance is
 * enough for the whole plugin. No Bukkit or JDA imports.
 *
 * <p>Alphabets:
 * <ul>
 *   <li>verification codes ({@link #numericCode(int)}): digits {@code 0-9};</li>
 *   <li>link codes (self-service {@link #linkCode()} and administrators' codes, follow-up 22 Nov):
 *       {@link #LINK_ALPHABET} (the same look-alike-free characters as backup codes), always upper case; an
 *       administrator's code is shown with {@link #formatAdminLinkCode(String)} as {@code XXXX-XXXX};</li>
 *   <li>backup codes ({@link #backupCode()}, A5.2.2): {@link #BACKUP_ALPHABET}, no look-alike characters, always
 *       upper case; shown with {@link #formatBackupCode(String)} as {@code XXXXX-XXXXX};</li>
 *   <li>session ids ({@link #sessionId()}): 128 random bits as 32 lower-case hex characters.</li>
 * </ul>
 */
public final class CodeGenerator {

    /**
     * Alphabet of self-link codes before the 22 Nov follow-up and of backup codes before A5.2.2: {@code A-Z} plus
     * {@code 2-9}. Kept for reference and for tests; new codes use {@link #BACKUP_ALPHABET} / {@link #LINK_ALPHABET}.
     * Codes issued under it stay valid until they expire (input is only {@link #normalize normalised}).
     */
    public static final String CODE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ23456789";
    /** Length of a self-link code (spec 5.5). */
    public static final int LINK_CODE_LENGTH = 6;
    /**
     * A5.2.2: alphabet of new backup codes, without characters that look alike when written down or read aloud:
     * no {@code 0 O Q}, {@code 1 I L}, {@code 5 S}, {@code 6 G}, {@code 8 B}, {@code 2 Z}. That leaves 18 letters
     * ({@code A C D E F H J K M N P R T U V W X Y}) and 4 digits ({@code 3 4 7 9}): 22 characters. Entropy per code:
     * {@code 10 * log2(22) = 44.59} bits (the old 34-character alphabet gave {@code 10 * log2(34) = 50.88}). That is
     * above the ~40-bit floor, so a code stays {@value #BACKUP_CODE_LENGTH} characters and a set stays
     * {@value #BACKUP_CODE_COUNT} codes. It is a subset of {@link #CODE_ALPHABET}. Older codes (from
     * {@link #CODE_ALPHABET}) stay valid: typed input is only {@link #normalize normalised}, never checked against
     * an alphabet, and the hash format is unchanged.
     */
    public static final String BACKUP_ALPHABET = "ACDEFHJKMNPRTUVWXY3479";
    /**
     * Follow-up 22 Nov: alphabet of link codes (self-service and administrators' codes), the same 22 look-alike-free
     * characters as {@link #BACKUP_ALPHABET} (an in-game {@code IH8QS72S} was misread as {@code IH8Q5725}). Entropy:
     * 6-character self-link code {@code 6 * log2(22) = 26.76} bits (was {@code 6 * log2(34) = 30.53}); 8-character
     * administrator's code {@code 8 * log2(22) = 35.68} bits (was 40.70). Guessing is bounded by the per-Discord-user
     * failure limit of {@link LinkRequests} (see there).
     */
    public static final String LINK_ALPHABET = BACKUP_ALPHABET;
    /** Follow-up 22 Nov: characters per group of a displayed administrator's link code ({@code XXXX-XXXX}). */
    public static final int ADMIN_LINK_GROUP = 4;
    /** A5.2.2: characters per group of a displayed backup code ({@code XXXXX-XXXXX}). */
    public static final int BACKUP_GROUP = 5;
    /** Length of one backup code (spec 5.6). */
    public static final int BACKUP_CODE_LENGTH = 10;
    /** Number of backup codes generated at once (spec 5.6). */
    public static final int BACKUP_CODE_COUNT = 5;
    /** Smallest accepted numeric code length. */
    public static final int MIN_CODE_LENGTH = 4;
    /** Largest accepted numeric code length. */
    public static final int MAX_CODE_LENGTH = 10;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final SecureRandom random;

    /** Creates a generator backed by a new {@link SecureRandom}. */
    public CodeGenerator() {
        this(new SecureRandom());
    }

    /**
     * Creates a generator backed by the given random source (tests may pass a seeded instance).
     *
     * @param random source of randomness, not null
     */
    public CodeGenerator(SecureRandom random) {
        this.random = Objects.requireNonNull(random, "random");
    }

    /**
     * Returns a numeric verification code (spec 5.3 CODE / BOTH mode, config {@code code-length}).
     *
     * @param length number of digits, {@value #MIN_CODE_LENGTH}..{@value #MAX_CODE_LENGTH}
     * @return a string of exactly {@code length} digits; leading zeros are possible
     * @throws IllegalArgumentException if the length is out of range
     */
    public String numericCode(int length) {
        if (length < MIN_CODE_LENGTH || length > MAX_CODE_LENGTH) {
            throw new IllegalArgumentException("code length must be " + MIN_CODE_LENGTH + ".." + MAX_CODE_LENGTH + ": " + length);
        }
        char[] out = new char[length];
        for (int i = 0; i < length; i++) {
            out[i] = (char) ('0' + random.nextInt(10));
        }
        return new String(out);
    }

    /** Characters of an ALPHANUMERIC verification code ({@code code-type}, v3; upper case, see {@link #normalize}). */
    public static final String ALPHANUMERIC_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    /** Characters of an ALPHABETIC verification code ({@code code-type}, v3; upper case, see {@link #normalize}). */
    public static final String ALPHABETIC_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    /**
     * A verification code of the v3 {@code code-type} ALPHANUMERIC / ALPHABETIC (A4 item 5). Upper case only, because
     * {@code /auth} input is upper-cased by {@link #normalize} (v3 mixed the case and compared exactly).
     *
     * @param length   characters, {@value #MIN_CODE_LENGTH}..{@value #MAX_CODE_LENGTH}
     * @param alphabet {@link #ALPHANUMERIC_ALPHABET} or {@link #ALPHABETIC_ALPHABET}
     * @return the code
     * @throws IllegalArgumentException if the length is out of range
     */
    public String code(int length, String alphabet) {
        if (length < MIN_CODE_LENGTH || length > MAX_CODE_LENGTH) {
            throw new IllegalArgumentException("code length must be " + MIN_CODE_LENGTH + ".." + MAX_CODE_LENGTH + ": " + length);
        }
        char[] out = new char[length];
        for (int i = 0; i < length; i++) {
            out[i] = alphabet.charAt(random.nextInt(alphabet.length()));
        }
        return new String(out);
    }

    /** @return a 6-character self-link code from {@link #LINK_ALPHABET} (spec 5.5; alphabet: follow-up 22 Nov) */
    public String linkCode() {
        return fromAlphabet(LINK_CODE_LENGTH);
    }

    /**
     * @return one {@value #BACKUP_CODE_LENGTH}-character backup code from {@link #BACKUP_ALPHABET} (spec 5.6, A5.2.2),
     * without separators; show it with {@link #formatBackupCode(String)}
     */
    public String backupCode() {
        char[] out = new char[BACKUP_CODE_LENGTH];
        for (int i = 0; i < BACKUP_CODE_LENGTH; i++) {
            out[i] = BACKUP_ALPHABET.charAt(random.nextInt(BACKUP_ALPHABET.length()));
        }
        return new String(out);
    }

    /**
     * A5.2.2: the display form of a backup code. The code is {@link #normalize normalised} first (spaces and dashes
     * dropped, upper case), then split into groups of {@value #BACKUP_GROUP} joined by {@code -}, so
     * {@code acdefhjkmn} becomes {@code ACDEF-HJKMN}. This is only for showing a code. The hash is always taken of
     * the normalised form, so the dash never matters when the code is typed back.
     *
     * @param raw a code, with or without separators (null gives {@code ""})
     * @return the grouped code
     */
    public static String formatBackupCode(String raw) {
        return grouped(raw, BACKUP_GROUP);
    }

    /**
     * Follow-up 22 Nov: the display form of an administrator's link code, {@link #normalize normalised} and split into
     * groups of {@value #ADMIN_LINK_GROUP} ({@code acdefhjk} becomes {@code ACDE-FHJK}). Only for showing it: typed
     * input is normalised, so the code works with or without the dash, in any case, with spaces around it.
     *
     * @param raw a code, with or without separators (null gives {@code ""})
     * @return the grouped code
     */
    public static String formatAdminLinkCode(String raw) {
        return grouped(raw, ADMIN_LINK_GROUP);
    }

    private static String grouped(String raw, int group) {
        String n = normalize(raw);
        StringBuilder sb = new StringBuilder(n.length() + n.length() / group);
        for (int i = 0; i < n.length(); i++) {
            if (i > 0 && i % group == 0) {
                sb.append('-');
            }
            sb.append(n.charAt(i));
        }
        return sb.toString();
    }

    /**
     * Returns {@code count} distinct backup codes.
     *
     * @param count how many codes, at least 1
     * @return an unmodifiable list of distinct codes
     */
    public List<String> backupCodes(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("count must be >= 1");
        }
        List<String> codes = new ArrayList<>(count);
        while (codes.size() < count) {
            String code = backupCode();
            if (!codes.contains(code)) {
                codes.add(code);
            }
        }
        return Collections.unmodifiableList(codes);
    }

    /**
     * Returns a new session id: 128 random bits, 32 lower-case hex characters. Used in button component ids
     * ({@code d2fa:approve:<sessionId>}); it is never the player UUID.
     *
     * @return the session id
     */
    public String sessionId() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return toHex(bytes);
    }

    /**
     * Returns {@code count} random bytes as lower-case hex (used for the IP-hash salt).
     *
     * @param byteCount number of random bytes, at least 1
     * @return hex string of length {@code 2 * byteCount}
     */
    public String randomHex(int byteCount) {
        if (byteCount < 1) {
            throw new IllegalArgumentException("byteCount must be >= 1");
        }
        byte[] bytes = new byte[byteCount];
        random.nextBytes(bytes);
        return toHex(bytes);
    }

    private String fromAlphabet(int length) {
        char[] out = new char[length];
        for (int i = 0; i < length; i++) {
            out[i] = LINK_ALPHABET.charAt(random.nextInt(LINK_ALPHABET.length()));
        }
        return new String(out);
    }

    /**
     * Normalises user input of a code before comparison or hashing: trims, removes all whitespace and
     * {@code '-'} characters, and upper-cases (ROOT locale). Numeric codes are unaffected except for
     * stripped whitespace.
     *
     * @param input raw user input, may be null
     * @return the normalised string, never null (empty for null input)
     */
    public static String normalize(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isWhitespace(c) && c != '-') {
                sb.append(c);
            }
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    /**
     * Constant-time string equality (UTF-8 bytes through {@link MessageDigest#isEqual}).
     *
     * @param expected the secret, may be null
     * @param actual   the user input, may be null
     * @return true only if both are non-null and equal
     */
    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }
}
