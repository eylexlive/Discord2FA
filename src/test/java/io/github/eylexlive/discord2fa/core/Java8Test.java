package io.github.eylexlive.discord2fa.core;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Java 9+ replacements keep the semantics of the originals (package P retarget). */
class Java8Test {

    @Test
    void listOfIsImmutableAndRejectsNulls() {
        List<String> l = Java8.listOf("a", "b");
        assertEquals(Arrays.asList("a", "b"), l);
        assertThrows(UnsupportedOperationException.class, () -> l.add("c"));
        assertThrows(NullPointerException.class, () -> Java8.listOf("a", null));
        assertTrue(Java8.listOf().isEmpty());
    }

    @Test
    void listCopyOfCopiesAndRejectsNulls() {
        List<String> src = new ArrayList<>(Arrays.asList("x", "y"));
        List<String> copy = Java8.listCopyOf(src);
        src.add("z");
        assertEquals(Arrays.asList("x", "y"), copy);
        assertThrows(UnsupportedOperationException.class, () -> copy.remove(0));
        assertThrows(NullPointerException.class, () -> Java8.listCopyOf(Arrays.asList("a", null)));
        assertThrows(NullPointerException.class, () -> Java8.listCopyOf(null));
    }

    @Test
    void setOfAndMapOfRejectDuplicatesAndNulls() {
        assertEquals(2, Java8.setOf("a", "b").size());
        assertThrows(IllegalArgumentException.class, () -> Java8.setOf("a", "a"));
        assertThrows(NullPointerException.class, () -> Java8.setOf("a", null));
        Map<String, Integer> m = Java8.mapOf("a", 1, "b", 2);
        assertEquals(Integer.valueOf(2), m.get("b"));
        assertThrows(IllegalArgumentException.class, () -> Java8.mapOf("a", 1, "a", 2));
        assertThrows(NullPointerException.class, () -> Java8.mapOf("a", null));
        assertThrows(UnsupportedOperationException.class, () -> m.put("c", 3));
    }

    @Test
    void blankAndStripFollowJava11() {
        assertTrue(Java8.isBlank(""));
        assertTrue(Java8.isBlank(" \t\n "));
        assertFalse(Java8.isBlank(" x "));
        // U+2003 EM SPACE is whitespace for strip()/isBlank() but not for trim()
        assertEquals("x", Java8.strip("  x  "));
        assertEquals("", Java8.strip("   "));
        assertEquals("a b", Java8.strip("a b"));
    }

    @Test
    void readAllBytesAndFailedFuture() throws IOException {
        byte[] data = new byte[20000];
        data[19999] = 7;
        assertArrayEquals(data, Java8.readAllBytes(new ByteArrayInputStream(data)));
        IllegalStateException boom = new IllegalStateException("boom");
        ExecutionException e = assertThrows(ExecutionException.class, () -> Java8.failedFuture(boom).get());
        assertEquals(boom, e.getCause());
    }
}
