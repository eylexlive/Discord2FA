package io.github.eylexlive.discord2fa.buildcheck;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A set of parsed classes (from jars, class directories, or the JDK's {@code ct.sym} for one release) with
 * JVM-style member resolution across the hierarchy. Pools can be chained so that a Bukkit class whose
 * superclass is {@code java.lang.Enum} resolves inherited members in the JDK pool.
 */
public final class ClassPool {

    /** Result of resolving one symbolic reference. */
    public enum Resolution {
        /** The member exists (declared or inherited) with exactly this descriptor. */
        FOUND,
        /** The owner class does not exist. */
        CLASS_MISSING,
        /** The owner exists, the member (name + full descriptor, incl. return type) does not. */
        MEMBER_MISSING,
        /** Methodref on an interface or InterfaceMethodref on a class: IncompatibleClassChangeError at link time. */
        KIND_MISMATCH
    }

    private final Map<String, ClassFile> classes;
    private final List<ClassPool> parents;

    private ClassPool(Map<String, ClassFile> classes, List<ClassPool> parents) {
        this.classes = classes;
        this.parents = parents;
    }

    /** @return a pool that looks in {@code pools} in order */
    public static ClassPool chain(ClassPool... pools) {
        return new ClassPool(Collections.<String, ClassFile>emptyMap(), Arrays.asList(pools));
    }

    /**
     * @param files jars or class directories
     * @return pool of every class in them (META-INF/versions entries skipped)
     */
    public static ClassPool of(List<File> files) {
        Map<String, ClassFile> map = new HashMap<>();
        for (File f : files) {
            if (f.isDirectory()) {
                try (Stream<Path> walk = Files.walk(f.toPath())) {
                    walk.filter(p -> p.toString().endsWith(".class")).forEach(p -> {
                        try {
                            ClassFile cf = ClassFile.parse(Files.readAllBytes(p));
                            map.putIfAbsent(cf.name, cf);
                        } catch (IOException e) {
                            throw new UncheckedIOException(p.toString(), e);
                        }
                    });
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            } else {
                try (ZipFile zip = new ZipFile(f)) {
                    for (ZipEntry e : Collections.list(zip.entries())) {
                        String n = e.getName();
                        if (n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class")) {
                            ClassFile cf = ClassFile.parse(read(zip, e));
                            map.putIfAbsent(cf.name, cf);
                        }
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(f.toString(), e);
                }
            }
        }
        return new ClassPool(map, Collections.<ClassPool>emptyList());
    }

    /**
     * The Java SE API of one release as javac's {@code --release N} sees it: the {@code lib/ct.sym} of the
     * running JDK, entries whose version directory contains the release digit ({@code 8} for Java 8).
     *
     * @param javaHome JDK home (the build JDK)
     * @param release  release number 7..9
     * @return pool of that release's public API classes
     */
    public static ClassPool jdkRelease(File javaHome, int release) {
        File ctSym = new File(javaHome, "lib/ct.sym");
        if (!ctSym.isFile()) {
            throw new IllegalStateException("no ct.sym in " + javaHome + " (run with a JDK, not a JRE)");
        }
        String digit = Integer.toString(release, 36).toUpperCase();
        Map<String, ClassFile> map = new HashMap<>();
        try (ZipFile zip = new ZipFile(ctSym)) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                String n = e.getName();
                int slash = n.indexOf('/');
                if (slash < 0 || !n.endsWith(".sig") || !n.substring(0, slash).contains(digit)) {
                    continue;
                }
                ClassFile cf = ClassFile.parse(read(zip, e));
                map.putIfAbsent(cf.name, cf);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (!map.containsKey("java/lang/Object")) {
            throw new IllegalStateException("ct.sym has no java/lang/Object for release " + release);
        }
        return new ClassPool(map, Collections.<ClassPool>emptyList());
    }

    static byte[] read(ZipFile zip, ZipEntry e) throws IOException {
        try (InputStream in = zip.getInputStream(e)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        }
    }

    /** @return the class or null */
    public ClassFile get(String internalName) {
        ClassFile cf = classes.get(internalName);
        if (cf != null) {
            return cf;
        }
        for (ClassPool p : parents) {
            cf = p.get(internalName);
            if (cf != null) {
                return cf;
            }
        }
        return null;
    }

    /** @return true if the class exists in this pool chain */
    public boolean has(String internalName) {
        return get(internalName) != null;
    }

    /** @return the classes defined directly in this pool (not the parents) */
    public Map<String, ClassFile> own() {
        return Collections.unmodifiableMap(classes);
    }

    /**
     * Resolves a member reference the way the JVM links it: the owner, then its superclasses, then all
     * superinterfaces; name and full descriptor must match. Arrays resolve against {@code java/lang/Object};
     * {@code MethodHandle.invoke/invokeExact} are signature polymorphic.
     *
     * @param ref reference
     * @return resolution
     */
    public Resolution resolve(ClassFile.MemberRef ref) {
        String owner = ref.owner.startsWith("[") ? "java/lang/Object" : ref.owner;
        ClassFile cf = get(owner);
        if (cf == null) {
            return Resolution.CLASS_MISSING;
        }
        if (!ref.owner.startsWith("[")) {
            if (ref.kind == ClassFile.RefKind.METHOD && cf.isInterface()) {
                return Resolution.KIND_MISMATCH;
            }
            if (ref.kind == ClassFile.RefKind.INTERFACE_METHOD && !cf.isInterface()) {
                return Resolution.KIND_MISMATCH;
            }
        }
        if ("java/lang/invoke/MethodHandle".equals(owner)
                && ("invoke".equals(ref.name) || "invokeExact".equals(ref.name))) {
            return Resolution.FOUND;
        }
        if ("<init>".equals(ref.name)) {
            // constructors are not inherited
            return declared(cf, false, ref.name, ref.descriptor) != null ? Resolution.FOUND : Resolution.MEMBER_MISSING;
        }
        return findMember(cf, ref.kind == ClassFile.RefKind.FIELD, ref.name, ref.descriptor) != null
                ? Resolution.FOUND : Resolution.MEMBER_MISSING;
    }

    /**
     * JVM resolution order (JVMS 5.4.3.2-5.4.3.4): the class itself and its superclass chain (static methods of
     * superclasses are inherited), then superinterfaces. Methods of superinterfaces count only when they are
     * neither {@code static} nor {@code private} (an interface's static or private method is not inherited);
     * interface fields (constants) are inherited.
     *
     * @return the class that declares the member (searching supertypes), or null
     */
    public ClassFile findMember(ClassFile start, boolean field, String name, String descriptor) {
        Deque<ClassFile> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        // superclass chain first (JVM order), then interfaces breadth-first
        for (ClassFile c = start; c != null; c = c.superName == null ? null : get(c.superName)) {
            if (declares(c, field, name, descriptor)) {
                return c;
            }
            queue.add(c);
            seen.add(c.name);
        }
        while (!queue.isEmpty()) {
            ClassFile c = queue.poll();
            for (String i : c.interfaces) {
                if (seen.add(i)) {
                    ClassFile ic = get(i);
                    if (ic != null) {
                        ClassFile.Member m = declared(ic, field, name, descriptor);
                        if (m != null && (field || (!m.isStatic() && !m.isPrivate()))) {
                            return ic;
                        }
                        queue.add(ic);
                    }
                }
            }
        }
        return null;
    }

    private static boolean declares(ClassFile c, boolean field, String name, String descriptor) {
        return declared(c, field, name, descriptor) != null;
    }

    /** @return the member declared directly in {@code c}, or null */
    public static ClassFile.Member declared(ClassFile c, boolean field, String name, String descriptor) {
        for (ClassFile.Member m : field ? c.fields : c.methods) {
            if (m.name.equals(name) && m.descriptor.equals(descriptor)) {
                return m;
            }
        }
        return null;
    }

    /**
     * @return the member as found by {@link #findMember} (declared or inherited), or null
     */
    public ClassFile.Member findMemberInfo(ClassFile start, boolean field, String name, String descriptor) {
        ClassFile owner = findMember(start, field, name, descriptor);
        return owner == null ? null : declared(owner, field, name, descriptor);
    }

    /**
     * @param name class
     * @return true if {@code name} is {@code ancestor} or a subtype of it in this pool chain
     */
    public boolean isSubtype(String name, String ancestor) {
        Deque<String> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        queue.add(name);
        while (!queue.isEmpty()) {
            String n = queue.poll();
            if (n.equals(ancestor)) {
                return true;
            }
            if (!seen.add(n)) {
                continue;
            }
            ClassFile c = get(n);
            if (c != null) {
                if (c.superName != null) {
                    queue.add(c.superName);
                }
                queue.addAll(c.interfaces);
            }
        }
        return false;
    }
}
