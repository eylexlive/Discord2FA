package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HashingTest {

    @Test
    void sha256KnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256Hex("abc"));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Hashing.sha256Hex(""));
    }

    @Test
    void backupHashIgnoresCaseSpacesAndDashes() {
        String h = Hashing.hashBackupCode("ABCDE23456");
        assertEquals(h, Hashing.hashBackupCode("abcde-23456"));
        assertEquals(h, Hashing.hashBackupCode(" abcde 23456 "));
        assertEquals(Hashing.sha256Hex("ABCDE23456"), h);
        assertTrue(h.matches("[0-9a-f]{64}"));
    }

    @Test
    void ipHashDependsOnSaltAndNormalisesIp() {
        String a = Hashing.hashIp("salt1", "203.0.113.7");
        assertEquals(a, Hashing.hashIp("salt1", " /203.0.113.7"));
        assertEquals(a, Hashing.hashIp("salt1", "::ffff:203.0.113.7"));
        assertNotEquals(a, Hashing.hashIp("salt2", "203.0.113.7"));
        assertNotEquals(a, Hashing.hashIp("salt1", "203.0.113.8"));
        assertFalse(a.contains("203"));
        assertThrows(IllegalArgumentException.class, () -> Hashing.hashIp("", "1.2.3.4"));
        assertThrows(IllegalArgumentException.class, () -> Hashing.hashIp(null, "1.2.3.4"));
    }

    @Test
    void newSaltIsRandomHex() {
        CodeGenerator g = new CodeGenerator();
        String s1 = Hashing.newSalt(g);
        assertTrue(s1.matches("[0-9a-f]{32}"));
        assertNotEquals(s1, Hashing.newSalt(g));
    }

    @Test
    void findMatch() {
        String h1 = Hashing.hashBackupCode("AAAAAAAAAA");
        String h2 = Hashing.hashBackupCode("BBBBBBBBBB");
        assertEquals(h2, Hashing.findMatch(Java8.listOf(h1, h2), Hashing.hashBackupCode("bbbbbbbbbb")));
        assertNull(Hashing.findMatch(Java8.listOf(h1), h2));
        assertNull(Hashing.findMatch(null, h2));
        assertNull(Hashing.findMatch(Java8.listOf(h1), null));
    }
}
