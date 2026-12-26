package io.github.eylexlive.discord2fa.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Java 9+ library methods re-implemented for the Java 8 target (spec A1.2, package P), with the semantics of the
 * originals so the foundation's behaviour did not change when it was retargeted. No Bukkit or JDA imports;
 * usable from every package.
 *
 * <ul>
 *   <li>{@link #listOf} / {@link #listCopyOf}: like {@code List.of} / {@code List.copyOf}: unmodifiable,
 *       {@code NullPointerException} for a null array, collection or element.</li>
 *   <li>{@link #setOf}: like {@code Set.of}: unmodifiable, null elements rejected, a duplicate element is an
 *       {@code IllegalArgumentException}. Unlike {@code Set.of} the iteration order is the argument order
 *       (stricter, never relied upon).</li>
 *   <li>{@link #mapOf}: like {@code Map.of(k, v, ...)}: unmodifiable, null keys/values rejected, duplicate keys
 *       an {@code IllegalArgumentException}; iteration order is the argument order.</li>
 *   <li>{@link #isBlank} / {@link #strip}: {@code String.isBlank()} / {@code String.strip()} (whitespace as
 *       defined by {@link Character#isWhitespace(int)}, which differs from {@code trim()}).</li>
 *   <li>{@link #readAllBytes}: {@code InputStream.readAllBytes()} (does not close the stream).</li>
 *   <li>{@link #failedFuture}: {@code CompletableFuture.failedFuture}.</li>
 * </ul>
 */
public final class Java8 {

    private Java8() {
    }

    /**
     * @param items elements, none null
     * @param <T>   element type
     * @return unmodifiable list ({@code List.of} semantics)
     */
    @SafeVarargs
    public static <T> List<T> listOf(T... items) {
        Objects.requireNonNull(items, "items");
        List<T> copy = new ArrayList<>(items.length);
        for (T t : items) {
            copy.add(Objects.requireNonNull(t, "element"));
        }
        return Collections.unmodifiableList(copy);
    }

    /**
     * @param items collection, no null elements
     * @param <T>   element type
     * @return unmodifiable copy ({@code List.copyOf} semantics)
     */
    public static <T> List<T> listCopyOf(Collection<? extends T> items) {
        Objects.requireNonNull(items, "items");
        List<T> copy = new ArrayList<>(items.size());
        for (T t : items) {
            copy.add(Objects.requireNonNull(t, "element"));
        }
        return Collections.unmodifiableList(copy);
    }

    /**
     * @param items elements, none null, no duplicates
     * @param <T>   element type
     * @return unmodifiable set ({@code Set.of} semantics, argument order)
     */
    @SafeVarargs
    public static <T> Set<T> setOf(T... items) {
        Objects.requireNonNull(items, "items");
        Set<T> copy = new LinkedHashSet<>();
        for (T t : items) {
            if (!copy.add(Objects.requireNonNull(t, "element"))) {
                throw new IllegalArgumentException("duplicate element: " + t);
            }
        }
        return Collections.unmodifiableSet(copy);
    }

    /**
     * @param keysAndValues k1, v1, k2, v2, ... (even length, none null, distinct keys)
     * @param <K>           key type
     * @param <V>           value type
     * @return unmodifiable map ({@code Map.of} semantics, argument order)
     */
    @SuppressWarnings("unchecked")
    public static <K, V> Map<K, V> mapOf(Object... keysAndValues) {
        Objects.requireNonNull(keysAndValues, "keysAndValues");
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("odd number of arguments");
        }
        Map<K, V> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            K k = (K) Objects.requireNonNull(keysAndValues[i], "key");
            V v = (V) Objects.requireNonNull(keysAndValues[i + 1], "value");
            if (map.put(k, v) != null) {
                throw new IllegalArgumentException("duplicate key: " + k);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * @param s string, not null
     * @return {@code s.isBlank()} (Java 11): empty or only {@link Character#isWhitespace(int)} code points
     */
    public static boolean isBlank(String s) {
        return firstNonWhitespace(s) == s.length();
    }

    /**
     * @param s string, not null
     * @return {@code s.strip()} (Java 11)
     */
    public static String strip(String s) {
        int start = firstNonWhitespace(s);
        if (start == s.length()) {
            return "";
        }
        int end = s.length();
        while (end > start) {
            int cp = s.codePointBefore(end);
            if (!Character.isWhitespace(cp)) {
                break;
            }
            end -= Character.charCount(cp);
        }
        return s.substring(start, end);
    }

    private static int firstNonWhitespace(String s) {
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            if (!Character.isWhitespace(cp)) {
                return i;
            }
            i += Character.charCount(cp);
        }
        return s.length();
    }

    /**
     * @param in stream (not closed)
     * @return every remaining byte ({@code InputStream.readAllBytes()})
     * @throws IOException on read failure
     */
    public static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    /**
     * @param error cause, not null
     * @param <T>   value type
     * @return a future already completed exceptionally ({@code CompletableFuture.failedFuture})
     */
    public static <T> CompletableFuture<T> failedFuture(Throwable error) {
        Objects.requireNonNull(error, "error");
        CompletableFuture<T> f = new CompletableFuture<>();
        f.completeExceptionally(error);
        return f;
    }

    /**
     * @param items elements (nulls allowed)
     * @param <T>   element type
     * @return unmodifiable list that allows nulls (what {@code Stream.toList()} returns)
     */
    public static <T> List<T> unmodifiableCopy(Collection<? extends T> items) {
        return Collections.unmodifiableList(new ArrayList<>(items));
    }
}
