package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A5.2.2 backup codes: look-alike-free alphabet, entropy, {@link CodeGenerator#formatBackupCode(String)}, and that
 * codes typed back (dashes, spaces, lower case) and old stored codes (old alphabet, both hash forms) still verify
 * through the unchanged normalise-then-hash path that {@code AuthSession.submitCode} uses.
 */
class CodeGeneratorBackupTest {

    private final CodeGenerator gen = new CodeGenerator();

    @Test
    void alphabetHasNoLookAlikesAndEnoughEntropy() {
        String a = CodeGenerator.BACKUP_ALPHABET;
        for (char banned : "0OQ1IL5S6G8B2Z".toCharArray()) {
            assertTrue(a.indexOf(banned) < 0, "look-alike in the alphabet: " + banned);
        }
        Set<Character> unique = new HashSet<>();
        for (char c : a.toCharArray()) {
            assertTrue(unique.add(c), "duplicate " + c);
            assertTrue((c >= 'A' && c <= 'Z') || (c >= '3' && c <= '9'), "unexpected " + c);
        }
        assertEquals(22, a.length());
        double bits = CodeGenerator.BACKUP_CODE_LENGTH * Math.log(a.length()) / Math.log(2);
        assertEquals(44.59, bits, 0.01);
        assertTrue(bits >= 40, "below the ~40-bit floor: lengthen the code");
        assertEquals(10, CodeGenerator.BACKUP_CODE_LENGTH);
        assertEquals(5, CodeGenerator.BACKUP_CODE_COUNT);
    }

    @Test
    void generatedCodesAreGroupedAndUseOnlyTheNewAlphabet() {
        Set<Character> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String code = gen.backupCode();
            assertTrue(code.matches("[ACDEFHJKMNPRTUVWXY3479]{10}"), code);
            assertTrue(code.matches("[A-Z2-9]{10}"), "still inside the old alphabet: " + code);
            String shown = CodeGenerator.formatBackupCode(code);
            assertTrue(shown.matches("[ACDEFHJKMNPRTUVWXY3479]{5}-[ACDEFHJKMNPRTUVWXY3479]{5}"), shown);
            assertEquals(code, CodeGenerator.normalize(shown));
            for (char c : code.toCharArray()) {
                seen.add(c);
            }
        }
        assertEquals(CodeGenerator.BACKUP_ALPHABET.length(), seen.size(), "every character is used");
        List<String> set = gen.backupCodes(CodeGenerator.BACKUP_CODE_COUNT);
        assertEquals(5, new HashSet<>(set).size());
    }

    @Test
    void formatBackupCodeGroupsByFive() {
        assertEquals("ACDEF-HJKMN", CodeGenerator.formatBackupCode("ACDEFHJKMN"));
        assertEquals("ACDEF-HJKMN", CodeGenerator.formatBackupCode("acdef hjkmn"));
        assertEquals("ACDEF-HJKMN", CodeGenerator.formatBackupCode(" ac-def-hjk-mn "));
        assertEquals("ABCDE-FGH23", CodeGenerator.formatBackupCode("AbCdEfGh23"), "old-alphabet code");
        assertEquals("ABCDE-FGHIJ-KL", CodeGenerator.formatBackupCode("ABCDEFGHIJKL"), "longer codes keep grouping");
        assertEquals("ABC", CodeGenerator.formatBackupCode("abc"));
        assertEquals("", CodeGenerator.formatBackupCode(""));
        assertEquals("", CodeGenerator.formatBackupCode(null));
    }

    @Test
    void typedVariantsOfANewCodeHashLikeTheStoredHash() {
        String salt = "00112233445566778899aabbccddeeff";
        String raw = gen.backupCode();
        String stored = Hashing.hashBackupCode(salt, raw); // what regenerateBackupCodes stores
        String shown = CodeGenerator.formatBackupCode(raw); // what the player sees
        assertEquals(10, raw.length());
        String[] typed = {shown, raw, raw.toLowerCase(java.util.Locale.ROOT), raw.substring(0, 5) + " " + raw.substring(5),
                " " + shown.toLowerCase(java.util.Locale.ROOT) + " ", raw.substring(0, 3) + "-" + raw.substring(3)};
        for (String t : typed) {
            assertEquals(stored, Hashing.hashBackupCode(salt, t), t);
        }
        assertFalse(stored.equals(Hashing.hashBackupCode(salt, raw.substring(1))));
    }

    @Test
    void oldStoredCodesStillVerify() {
        // the lab-click seed (docs/v4-notes/COMPAT-CLICK-AND-FLOW.md): old alphabet, both hash forms
        String salt = "00112233445566778899aabbccddeeff";
        String unsalted = Hashing.hashBackupCode("AAAA-BBBB-CC");
        String salted = Hashing.hashBackupCode(salt, "DDDD-EEEE-FF");
        assertEquals(unsalted, Hashing.hashBackupCode("aaaabbbbcc"));
        assertEquals(unsalted, Hashing.hashBackupCode("AAAAB-BBBCC")); // re-grouped by the new display form
        assertEquals(salted, Hashing.hashBackupCode(salt, "dddd eeee ff"));
        assertEquals(salted, Hashing.hashBackupCode(salt, CodeGenerator.formatBackupCode("DDDDEEEEFF")));
        // hash format unchanged: 64 lower-case hex of SHA-256(normalised)
        assertTrue(salted.matches("[0-9a-f]{64}"));
        assertEquals(Hashing.hashBackupCode("ACDEFHJKMN"), Hashing.hashBackupCode("ACDEF-HJKMN"));
    }

    /** Follow-up 22 Nov (changed): link codes now use the look-alike-free alphabet too. */
    @Test
    void linkCodesUseTheLookAlikeFreeAlphabet() {
        for (int i = 0; i < 300; i++) {
            assertTrue(gen.linkCode().matches("[ACDEFHJKMNPRTUVWXY3479]{6}"));
        }
        assertEquals(CodeGenerator.BACKUP_ALPHABET, CodeGenerator.LINK_ALPHABET);
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ23456789", CodeGenerator.CODE_ALPHABET);
        assertEquals("ACDE-FHJK", CodeGenerator.formatAdminLinkCode("acdefhjk"));
        assertEquals("ACDE-FHJK", CodeGenerator.formatAdminLinkCode(" ac-de fhjk "));
        assertEquals("", CodeGenerator.formatAdminLinkCode(null));
        // entropy figures in docs/v4-notes/A5.md
        assertEquals(26.76, 6 * Math.log(22) / Math.log(2), 0.005);
        assertEquals(35.68, 8 * Math.log(22) / Math.log(2), 0.005);
    }

    @Test
    void seededGeneratorIsDeterministicPerSeed() throws Exception {
        SecureRandom a = SecureRandom.getInstance("SHA1PRNG");
        a.setSeed(42L);
        SecureRandom b = SecureRandom.getInstance("SHA1PRNG");
        b.setSeed(42L);
        String x = new CodeGenerator(a).backupCode();
        String y = new CodeGenerator(b).backupCode();
        assertNotNull(x);
        assertEquals(x, y);
    }
}
