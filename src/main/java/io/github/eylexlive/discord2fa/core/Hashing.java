package io.github.eylexlive.discord2fa.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;

/**
 * SHA-256 helpers for backup codes and IP addresses. No Bukkit or JDA imports. Stateless and thread-safe.
 *
 * <p>Formats (stable, persisted by storage, so never change them):
 * <ul>
 *   <li>backup code hash: {@code hex(SHA-256(UTF-8(CodeGenerator.normalize(code))))}, 64 lower-case hex chars;</li>
 *   <li>IP hash: {@code hex(SHA-256(UTF-8(salt + IpAddresses.normalize(ip))))}, 64 lower-case hex chars, where
 *       {@code salt} is the per-server salt from {@link io.github.eylexlive.discord2fa.storage.Storage#serverSalt()}.</li>
 * </ul>
 * Clear-text IPs and codes are never stored or logged (spec 5.2, section 7).
 *
 * <p><b>Limitation (document it in the README):</b> these hashes keep values out of logs and casual view, but do
 * not protect a leaked data file. Backup-code hashes are unsalted (about 2^51 candidates, one offline pass
 * attacks every player's codes at once), and the IP salt is stored next to the IP hashes (an IPv4 address space of
 * 2^32 is searched in seconds). Salting the backup hashes would change the persisted format and
 * {@code AuthSession.submitCode}; that is an open decision for the orchestrator (docs/v4-notes/F.md decision 34).
 */
public final class Hashing {

    /** Number of random bytes in a new server salt ({@link #newSalt(CodeGenerator)}). */
    public static final int SALT_BYTES = 16;

    private Hashing() {
    }

    /**
     * @param input text to hash, not null
     * @return lower-case hex SHA-256 of the UTF-8 bytes
     */
    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return CodeGenerator.toHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }

    /**
     * @param code backup code as typed or generated; normalised with {@link CodeGenerator#normalize(String)} first
     * @return the stored hash of the code
     */
    public static String hashBackupCode(String code) {
        return sha256Hex(CodeGenerator.normalize(code));
    }

    /**
     * Salted backup-code hash (spec A3.9, hardening): {@code sha256(salt + ":" + normalize(code))}. Same length and
     * alphabet (64 hex) as the unsalted form, so storage formats are unchanged; codes written before 4.0 hardening
     * keep their unsalted hash and are still accepted (callers match both forms, see
     * {@code AuthSession#submitCode(String, java.util.Collection, String, long)}). New codes are stored salted.
     * The salt is the same server salt as for IPs and lives next to the hashes (data.yml {@code meta.salt} /
     * {@code d2fa_meta}): it stops precomputed tables and makes one server's hashes useless on another, it does
     * NOT stop a targeted brute force of a leaked data file (10 characters of 32 symbols = 2^50). If the salt is
     * lost (YamlStorage regenerates a missing {@code meta.salt}), every salted code stops working; unsalted ones
     * keep working.
     *
     * @param salt server salt; null or empty gives the unsalted {@link #hashBackupCode(String)}
     * @param code backup code as typed or generated
     * @return the stored hash
     */
    public static String hashBackupCode(String salt, String code) {
        if (salt == null || salt.isEmpty()) {
            return hashBackupCode(code);
        }
        return sha256Hex(salt + ":" + CodeGenerator.normalize(code));
    }

    /**
     * @param salt server salt (non-empty)
     * @param ip   clear-text IP as reported by the server (normalised with {@link IpAddresses#normalize(String)})
     * @return the stored hash of the IP
     */
    public static String hashIp(String salt, String ip) {
        if (salt == null || salt.isEmpty()) {
            throw new IllegalArgumentException("salt must not be empty");
        }
        return sha256Hex(salt + IpAddresses.normalize(ip));
    }

    /**
     * @param generator random source
     * @return a new server salt: {@value #SALT_BYTES} random bytes as hex
     */
    public static String newSalt(CodeGenerator generator) {
        return generator.randomHex(SALT_BYTES);
    }

    /**
     * Constant-time comparison of two hashes.
     *
     * @return true only if both are non-null and equal
     */
    public static boolean hashEquals(String a, String b) {
        return CodeGenerator.constantTimeEquals(a, b);
    }

    /**
     * Finds {@code hash} in {@code hashes} comparing every element in constant time (no early exit).
     *
     * @param hashes candidate hashes, may be null or empty
     * @param hash   hash to find, may be null
     * @return the matching element, or null if none matched
     */
    public static String findMatch(Collection<String> hashes, String hash) {
        if (hashes == null || hash == null) {
            return null;
        }
        String found = null;
        for (String candidate : hashes) {
            if (hashEquals(candidate, hash) && found == null) {
                found = candidate;
            }
        }
        return found;
    }
}
