package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CodeGeneratorTest {

    private final CodeGenerator gen = new CodeGenerator();

    @Test
    void numericCodeHasRequestedDigits() {
        for (int len = CodeGenerator.MIN_CODE_LENGTH; len <= CodeGenerator.MAX_CODE_LENGTH; len++) {
            String code = gen.numericCode(len);
            assertEquals(len, code.length());
            assertTrue(code.chars().allMatch(c -> c >= '0' && c <= '9'), code);
        }
    }

    @Test
    void numericCodeRejectsBadLength() {
        assertThrows(IllegalArgumentException.class, () -> gen.numericCode(3));
        assertThrows(IllegalArgumentException.class, () -> gen.numericCode(11));
    }

    @Test
    void numericCodeUsesEveryDigit() {
        Set<Character> seen = new HashSet<>();
        for (int i = 0; i < 500; i++) {
            for (char c : gen.numericCode(6).toCharArray()) {
                seen.add(c);
            }
        }
        assertEquals(10, seen.size());
    }

    @Test
    void linkAndBackupCodesUseAlphabet() {
        for (int i = 0; i < 200; i++) {
            String link = gen.linkCode();
            String backup = gen.backupCode();
            assertEquals(6, link.length());
            assertEquals(10, backup.length());
            assertTrue(link.matches("[A-Z2-9]{6}"), link);
            assertTrue(backup.matches("[A-Z2-9]{10}"), backup);
        }
    }

    @Test
    void backupCodesAreDistinct() {
        List<String> codes = gen.backupCodes(CodeGenerator.BACKUP_CODE_COUNT);
        assertEquals(5, codes.size());
        assertEquals(5, new HashSet<>(codes).size());
        assertThrows(UnsupportedOperationException.class, () -> codes.add("X"));
    }

    @Test
    void sessionIdIs128BitHexAndUnique() {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String id = gen.sessionId();
            assertTrue(id.matches("[0-9a-f]{32}"), id);
            ids.add(id);
        }
        assertEquals(2000, ids.size());
    }

    @Test
    void usesSecureRandom() throws Exception {
        // v3 defect 7: codes came from a non-cryptographic RNG.
        Field f = CodeGenerator.class.getDeclaredField("random");
        assertEquals(SecureRandom.class, f.getType());
    }

    @Test
    void normalizeStripsSpacesDashesAndUppercases() {
        assertEquals("ABCDE23456", CodeGenerator.normalize(" abcde-23456 "));
        assertEquals("AB CD".replace(" ", ""), CodeGenerator.normalize("a b\tc d"));
        assertEquals("", CodeGenerator.normalize(null));
        assertEquals("123456", CodeGenerator.normalize("123 456"));
    }

    @Test
    void constantTimeEquals() {
        assertTrue(CodeGenerator.constantTimeEquals("123456", "123456"));
        assertFalse(CodeGenerator.constantTimeEquals("123456", "123457"));
        assertFalse(CodeGenerator.constantTimeEquals("123456", "12345"));
        assertFalse(CodeGenerator.constantTimeEquals(null, "1"));
        assertFalse(CodeGenerator.constantTimeEquals("1", null));
        assertFalse(CodeGenerator.constantTimeEquals(null, null));
    }

    @Test
    void randomHexLength() {
        assertTrue(gen.randomHex(16).matches("[0-9a-f]{32}"));
        assertThrows(IllegalArgumentException.class, () -> gen.randomHex(0));
    }
}
