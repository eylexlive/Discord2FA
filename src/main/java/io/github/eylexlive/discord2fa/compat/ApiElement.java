package io.github.eylexlive.discord2fa.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One server API element that the plugin uses by reflection because it is missing from at least one supported
 * version (spec A1.3). Every reflective lookup of the plugin goes through an instance of this class, declared in
 * {@link ReflectiveApi}; the build's API-matrix check reads the same instances, so what the code looks up and
 * what the matrix verifies cannot drift apart (a build test fails if any other class calls the reflection API).
 *
 * <p>Names are JVM internal names ({@code org/bukkit/entity/Entity}) and descriptors are JVM descriptors
 * ({@code (Z)V}), exactly what {@code javap -s} prints, so the matrix compares them 1:1 with each version's
 * {@code spigot-api} jar. {@link #whenAbsent()} is the documented degradation; it is shown in
 * {@code docs/v4-notes/version-matrix.md}. An element without one is required: the matrix fails the build if it
 * is missing from any matrix version.
 *
 * <p>Lookup happens once ({@link #resolve(ClassLoader)}, called by {@link BukkitPlatform} at enable); afterwards
 * {@link #isPresent()} and the typed getters are cheap and thread-safe.
 */
public final class ApiElement {

    /** What kind of element this is. */
    public enum Kind {
        /** A class or interface. */
        CLASS,
        /** A public instance method (declared or inherited). */
        METHOD,
        /** A public static method. */
        STATIC_METHOD,
        /** A public static field (enum constants included). */
        STATIC_FIELD,
        /** A public constructor. */
        CONSTRUCTOR,
        /** {@code owner} is a subtype of {@code name} (e.g. an event implements {@code Cancellable}). */
        SUPERTYPE
    }

    private final Kind kind;
    private final String owner;
    private final String name;
    private final String descriptor;
    private final String whenAbsent;

    private volatile boolean resolved;
    private volatile Object target;
    private volatile String failure;

    ApiElement(Kind kind, String owner, String name, String descriptor, String whenAbsent) {
        this.kind = Objects.requireNonNull(kind, "kind");
        this.owner = Objects.requireNonNull(owner, "owner");
        this.name = name;
        this.descriptor = descriptor;
        this.whenAbsent = whenAbsent;
    }

    /** @return the kind */
    public Kind kind() {
        return kind;
    }

    /** @return internal name of the owning class ({@code org/bukkit/entity/Entity}) */
    public String owner() {
        return owner;
    }

    /** @return member name, the supertype's internal name for {@link Kind#SUPERTYPE}, or null for a class */
    public String name() {
        return name;
    }

    /** @return JVM descriptor of the member, or null for a class / supertype */
    public String descriptor() {
        return descriptor;
    }

    /** @return documented behaviour when absent, or null if the element is required on every version */
    public String whenAbsent() {
        return whenAbsent;
    }

    /** @return human-readable form, as in the version matrix */
    public String describe() {
        String o = owner.replace('/', '.');
        switch (kind) {
            case CLASS:
                return "class " + o;
            case SUPERTYPE:
                return o + " is a " + name.replace('/', '.');
            case STATIC_FIELD:
                return o + "." + name + " : " + descriptor;
            case CONSTRUCTOR:
                return "new " + o + descriptor;
            case STATIC_METHOD:
                return o + "#" + name + descriptor + " (static)";
            default:
                return o + "#" + name + descriptor;
        }
    }

    @Override
    public String toString() {
        return describe();
    }

    // ------------------------------------------------------------------ runtime lookup

    /**
     * Looks the element up once (later calls return the first result).
     *
     * @param loader class loader that sees the server API (the plugin's)
     * @return true if present
     */
    public synchronized boolean resolve(ClassLoader loader) {
        if (resolved) {
            return target != null;
        }
        try {
            target = lookup(loader);
            failure = null;
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException | LinkageError
                 | SecurityException | IllegalStateException e) {
            target = null;
            failure = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        resolved = true;
        return target != null;
    }

    /**
     * Looks the element up in {@code loader} without caching (the build's matrix check uses it to confirm, per
     * version, that the runtime lookup agrees with the static class-file analysis).
     *
     * @param loader class loader over one version's API jars
     * @return true if the lookup succeeds there
     */
    public boolean presentIn(ClassLoader loader) {
        try {
            return lookup(loader) != null;
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException | LinkageError
                 | SecurityException | IllegalStateException e) {
            return false;
        }
    }

    /** @return true once {@link #resolve} ran and found the element */
    public boolean isPresent() {
        return resolved && target != null;
    }

    /** @return why the lookup failed (for the debug log), or null */
    public String failure() {
        return failure;
    }

    /** @return the class ({@link Kind#CLASS}, {@link Kind#SUPERTYPE}: the owner), or null when absent */
    public Class<?> type() {
        Object t = target;
        return t instanceof Class ? (Class<?>) t : null;
    }

    /** @return the method ({@link Kind#METHOD}, {@link Kind#STATIC_METHOD}), or null when absent */
    public Method method() {
        Object t = target;
        return t instanceof Method ? (Method) t : null;
    }

    /** @return the field ({@link Kind#STATIC_FIELD}), or null when absent */
    public Field field() {
        Object t = target;
        return t instanceof Field ? (Field) t : null;
    }

    /** @return the constructor ({@link Kind#CONSTRUCTOR}), or null when absent */
    public Constructor<?> constructor() {
        Object t = target;
        return t instanceof Constructor ? (Constructor<?>) t : null;
    }

    /** Forgets the lookup (tests only). */
    synchronized void reset() {
        resolved = false;
        target = null;
        failure = null;
    }

    private Object lookup(ClassLoader loader) throws ClassNotFoundException, NoSuchMethodException,
            NoSuchFieldException {
        Class<?> ownerClass = Class.forName(owner.replace('/', '.'), false, loader);
        switch (kind) {
            case CLASS:
                return ownerClass;
            case SUPERTYPE: {
                Class<?> sup = Class.forName(name.replace('/', '.'), false, loader);
                if (!sup.isAssignableFrom(ownerClass)) {
                    throw new IllegalStateException(owner + " is not a " + name);
                }
                return ownerClass;
            }
            case STATIC_FIELD: {
                Field f = ownerClass.getField(name);
                if (!Modifier.isStatic(f.getModifiers()) || !descriptorOf(f.getType()).equals(descriptor)) {
                    throw new IllegalStateException("field " + name + " has another shape");
                }
                return f;
            }
            case CONSTRUCTOR:
                return ownerClass.getConstructor(parameterTypes(descriptor, loader));
            case METHOD:
            case STATIC_METHOD: {
                Method m = ownerClass.getMethod(name, parameterTypes(descriptor, loader));
                boolean wantStatic = kind == Kind.STATIC_METHOD;
                if (Modifier.isStatic(m.getModifiers()) != wantStatic) {
                    throw new IllegalStateException("method " + name + " static=" + !wantStatic);
                }
                String ret = descriptor.substring(descriptor.indexOf(')') + 1);
                if (!descriptorOf(m.getReturnType()).equals(ret)) {
                    throw new IllegalStateException("method " + name + " returns " + m.getReturnType().getName());
                }
                return m;
            }
            default:
                throw new IllegalStateException(kind.name());
        }
    }

    static Class<?>[] parameterTypes(String methodDescriptor, ClassLoader loader) throws ClassNotFoundException {
        List<Class<?>> out = new ArrayList<>();
        int i = 1;
        while (methodDescriptor.charAt(i) != ')') {
            int start = i;
            while (methodDescriptor.charAt(i) == '[') {
                i++;
            }
            if (methodDescriptor.charAt(i) == 'L') {
                i = methodDescriptor.indexOf(';', i);
            }
            i++;
            out.add(typeOf(methodDescriptor.substring(start, i), loader));
        }
        return out.toArray(new Class<?>[0]);
    }

    private static Class<?> typeOf(String d, ClassLoader loader) throws ClassNotFoundException {
        switch (d.charAt(0)) {
            case 'Z':
                return boolean.class;
            case 'B':
                return byte.class;
            case 'S':
                return short.class;
            case 'C':
                return char.class;
            case 'I':
                return int.class;
            case 'J':
                return long.class;
            case 'F':
                return float.class;
            case 'D':
                return double.class;
            case 'V':
                return void.class;
            case 'L':
                return Class.forName(d.substring(1, d.length() - 1).replace('/', '.'), false, loader);
            case '[':
                return Class.forName(d.replace('/', '.'), false, loader);
            default:
                throw new IllegalArgumentException(d);
        }
    }

    static String descriptorOf(Class<?> c) {
        if (c.isArray()) {
            return c.getName().replace('.', '/');
        }
        if (c.isPrimitive()) {
            if (c == boolean.class) {
                return "Z";
            } else if (c == byte.class) {
                return "B";
            } else if (c == short.class) {
                return "S";
            } else if (c == char.class) {
                return "C";
            } else if (c == int.class) {
                return "I";
            } else if (c == long.class) {
                return "J";
            } else if (c == float.class) {
                return "F";
            } else if (c == double.class) {
                return "D";
            }
            return "V";
        }
        return "L" + c.getName().replace('.', '/') + ";";
    }
}
