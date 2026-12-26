package io.github.eylexlive.discord2fa.core;

import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.discord.ButtonIds;
import io.github.eylexlive.discord2fa.discord.ButtonResponse;
import io.github.eylexlive.discord2fa.discord.GatewayConfig;
import io.github.eylexlive.discord2fa.discord.UserLookup;
import io.github.eylexlive.discord2fa.storage.LegacyImporter;
import io.github.eylexlive.discord2fa.storage.PlayerRecord;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The 20 former records of the main code are hand-written final classes since the Java 8 port (package P). Their
 * {@code equals}/{@code hashCode} must still be field-wise like a record's: two instances from equal arguments are
 * equal with equal hash codes, changing ANY single constructor argument makes them unequal, {@code toString} starts
 * with the simple name, and list accessors are unmodifiable. (The two test fixtures {@code FakeGateway.Call} and
 * {@code PendingSend} are the remaining 2 of the 22 converted classes.)
 *
 * <p>Arguments are generated per parameter type with two distinct values ({@code base} and {@code alt}); the few
 * constructors that normalise an argument away get explicit base arguments that keep every field significant.
 */
class ValueClassesTest {

    static final List<Class<?>> CLASSES = Java8.listOf(
            AuthService.PreLoginResult.class, Settings.class, Settings.Bot.class, Settings.Verification.class,
            Settings.TrustedIp.class, Settings.Linking.class, Settings.Notifications.class,
            Settings.StorageSettings.class, Settings.MySql.class, AuthSession.CodeResult.class,
            ExternalLinkSource.Lookup.class, LinkRequests.Request.class, LinkRequests.Result.class,
            RecordCache.Entry.class, ButtonIds.Parsed.class, ButtonResponse.class, GatewayConfig.class,
            UserLookup.class, LegacyImporter.Result.class, PlayerRecord.class,
            // hardening phase (spec A3): new value classes with the same rules
            Settings.BotProxy.class, Settings.Whitelists.class, io.github.eylexlive.discord2fa.discord.ProxyConfig.class,
            io.github.eylexlive.discord2fa.discord.GatewayStatus.class);

    private static final String SNOWFLAKE_A = "123456789012345678";
    private static final String SNOWFLAKE_B = "223456789012345678";
    private static final UUID UUID_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID UUID_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    /** Explicit base arguments where a generated one would be normalised away. */
    private static Map<Class<?>, Object[]> overrides() {
        Map<Class<?>, Object[]> m = new HashMap<>();
        // LINKED keeps the id (other statuses null it)
        m.put(ExternalLinkSource.Lookup.class, new Object[]{ExternalLinkSource.Lookup.Status.LINKED, SNOWFLAKE_A});
        // accepted=true needs messageText; both texts set so either can change
        m.put(ButtonResponse.class, new Object[]{true, "m", "e"});
        return m;
    }

    private static Object value(Type type, boolean alt, int depth) throws Exception {
        Class<?> raw = type instanceof ParameterizedType ? (Class<?>) ((ParameterizedType) type).getRawType() : (Class<?>) type;
        if (raw == String.class) {
            return alt ? "b" : "a";
        }
        if (raw == boolean.class) {
            return !alt;
        }
        if (raw == int.class) {
            return alt ? 4 : 3;
        }
        if (raw == long.class) {
            return alt ? 6L : 5L;
        }
        if (raw == UUID.class) {
            return alt ? UUID_B : UUID_A;
        }
        if (raw == List.class) {
            return Java8.listOf(alt ? "y" : "x");
        }
        if (raw == java.util.Map.class) {
            return java.util.Collections.singletonMap("linked-at", alt ? "2" : "1"); // A7: PlayerRecord extras
        }
        if (raw == Duration.class) {
            return Duration.ofSeconds(alt ? 2 : 1);
        }
        if (raw.isEnum()) {
            return raw.getEnumConstants()[alt ? 1 : 0];
        }
        if (depth < 3 && CLASSES.contains(raw)) {
            return build(raw, alt ? alternative(raw, depth + 1) : base(raw, depth + 1));
        }
        throw new IllegalStateException("no test value for " + type);
    }

    private static Constructor<?> ctor(Class<?> c) {
        Constructor<?> best = null;
        for (Constructor<?> k : c.getConstructors()) {
            if (best == null || k.getParameterCount() > best.getParameterCount()) {
                best = k;
            }
        }
        assertTrue(best != null, c + " has no public constructor");
        return best;
    }

    private static Object[] base(Class<?> c, int depth) throws Exception {
        Object[] o = overrides().get(c);
        if (o != null) {
            return o.clone();
        }
        Type[] types = ctor(c).getGenericParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            args[i] = value(types[i], false, depth);
        }
        if (c == RecordCache.Entry.class) {
            // failedOpen = true drops record and externalDiscordId by contract; false keeps every field significant
            args[5] = false;
        }
        return args;
    }

    private static Object[] alternative(Class<?> c, int depth) throws Exception {
        Type[] types = ctor(c).getGenericParameterTypes();
        Object[] base = base(c, depth);
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            args[i] = alternativeFor(c, i, types[i], base[i], depth);
        }
        return args;
    }

    private static Object alternativeFor(Class<?> c, int i, Type type, Object base, int depth) throws Exception {
        if (c == ExternalLinkSource.Lookup.class && i == 1) {
            return SNOWFLAKE_B;
        }
        if (type == boolean.class) {
            return !(Boolean) base;
        }
        Object alt = value(type, true, depth);
        if (alt.equals(base)) {
            alt = value(type, false, depth);
        }
        return alt;
    }

    private static Object build(Class<?> c, Object[] args) throws Exception {
        return ctor(c).newInstance(args);
    }

    @Test
    void exactlyTheConvertedMainClasses() {
        assertEquals(24, CLASSES.size()); // 20 converted records + 3 hardening value classes + A4 Whitelists
        for (Class<?> c : CLASSES) {
            assertTrue(Modifier.isFinal(c.getModifiers()), c + " must be final");
        }
    }

    @Test
    void equalArgumentsGiveEqualInstances() throws Exception {
        for (Class<?> c : CLASSES) {
            Object a = build(c, base(c, 0));
            Object b = build(c, base(c, 0));
            assertEquals(a, b, c.getName());
            assertEquals(a.hashCode(), b.hashCode(), c.getName());
            assertEquals(a, a, c.getName());
            assertNotEquals(null, a, c.getName());
            assertNotEquals(a, new Object(), c.getName());
        }
    }

    @Test
    void everySingleArgumentTakesPartInEquals() throws Exception {
        List<String> notSignificant = new ArrayList<>();
        for (Class<?> c : CLASSES) {
            Object[] base = base(c, 0);
            Object reference = build(c, base);
            Type[] types = ctor(c).getGenericParameterTypes();
            for (int i = 0; i < base.length; i++) {
                Object[] changed = base.clone();
                changed[i] = alternativeFor(c, i, types[i], base[i], 0);
                Object other;
                try {
                    other = build(c, changed);
                } catch (java.lang.reflect.InvocationTargetException e) {
                    fail(c.getName() + " rejected test argument " + i + ": " + e.getCause());
                    return;
                }
                if (reference.equals(other) || other.equals(reference)) {
                    notSignificant.add(c.getSimpleName() + " argument " + i + " (" + types[i].getTypeName() + ")");
                }
            }
        }
        assertEquals(Collections.emptyList(), notSignificant, "arguments ignored by equals");
    }

    @Test
    void toStringStartsWithTheSimpleName() throws Exception {
        for (Class<?> c : CLASSES) {
            String s = build(c, base(c, 0)).toString();
            assertTrue(s.startsWith(c.getSimpleName() + "[") || s.startsWith(c.getSimpleName() + "{"),
                    c.getName() + ": " + s);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void listAccessorsAreUnmodifiable() throws Exception {
        int lists = 0;
        for (Class<?> c : CLASSES) {
            Object o = build(c, base(c, 0));
            for (Method m : c.getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == List.class && !Modifier.isStatic(m.getModifiers())) {
                    List<Object> l = (List<Object>) m.invoke(o);
                    assertThrows(UnsupportedOperationException.class, () -> l.add("z"), c.getName() + "#" + m.getName());
                    lists++;
                }
            }
        }
        assertTrue(lists >= 4, "allowedCommands, onFailCommands, adminIds, backupHashes: " + lists);
    }
}
