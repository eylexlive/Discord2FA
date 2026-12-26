package io.github.eylexlive.discord2fa.buildcheck;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Static check that classes only use the Java SE 8 API (package P, A1.2). Every reference to a JDK class or
 * member ({@code java/}, {@code javax/}, {@code jdk/}, {@code sun/}, {@code com/sun/}, {@code org/w3c/},
 * {@code org/xml/}, {@code org/ietf/}) is resolved against the Java 8 signatures that ship in the build JDK's
 * {@code ct.sym} (the data behind {@code javac --release 8}), with the full descriptor including the return type
 * and a walk over supertypes. Member references whose owner is one of the scanned classes but which are declared
 * by a JDK ancestor (a library class extending {@code CompletableFuture} calling {@code orTimeout}) are resolved
 * too, see {@link #missingInheritedJdkMember}. A hit means "this bytecode names a JDK element that Java 8 does not
 * have"; whether it can execute on Java 8 depends on the guard around it, which a static scan cannot see.
 */
public final class JdkApiScan {

    /** One unresolvable JDK reference. */
    public static final class Finding implements Comparable<Finding> {
        public final String fromClass;
        public final String element;
        public final ClassPool.Resolution resolution;

        Finding(String fromClass, String element, ClassPool.Resolution resolution) {
            this.fromClass = fromClass;
            this.element = element;
            this.resolution = resolution;
        }

        @Override
        public int compareTo(Finding o) {
            int c = fromClass.compareTo(o.fromClass);
            return c != 0 ? c : element.compareTo(o.element);
        }

        @Override
        public String toString() {
            return fromClass + " -> " + element + " (" + resolution + ")";
        }
    }

    private JdkApiScan() {
    }

    /** @return true if the internal name belongs to the JDK namespace checked here */
    public static boolean isJdk(String internalName) {
        return internalName.startsWith("java/") || internalName.startsWith("javax/")
                || internalName.startsWith("jdk/") || internalName.startsWith("sun/")
                || (internalName.startsWith("com/sun/") && !internalName.startsWith("com/sun/jna/")) || internalName.startsWith("org/w3c/")
                || internalName.startsWith("org/xml/") || internalName.startsWith("org/ietf/");
    }

    /**
     * @param classes classes to scan
     * @param jdk8    Java 8 API pool ({@link ClassPool#jdkRelease})
     * @return every JDK class or member referenced by {@code classes} that Java 8 lacks
     */
    public static List<Finding> scan(Map<String, ClassFile> classes, ClassPool jdk8) {
        List<Finding> out = new ArrayList<>();
        Map<String, List<String>> inheritedCache = new HashMap<>();
        for (ClassFile cf : classes.values()) {
            TreeSet<String> missingClasses = new TreeSet<>();
            for (String c : cf.classRefs) {
                if (isJdk(c) && !jdk8.has(c)) {
                    missingClasses.add(c);
                }
            }
            for (String c : cf.descriptorClassRefs) {
                if (isJdk(c) && !jdk8.has(c)) {
                    missingClasses.add(c);
                }
            }
            if (cf.superName != null && isJdk(cf.superName) && !jdk8.has(cf.superName)) {
                missingClasses.add(cf.superName);
            }
            for (String i : cf.interfaces) {
                if (isJdk(i) && !jdk8.has(i)) {
                    missingClasses.add(i);
                }
            }
            for (String c : missingClasses) {
                out.add(new Finding(cf.name, c, ClassPool.Resolution.CLASS_MISSING));
            }
            for (ClassFile.MemberRef ref : cf.memberRefs) {
                String owner = ref.owner.startsWith("[") ? "java/lang/Object" : ref.owner;
                if (missingClasses.contains(owner)) {
                    continue;
                }
                if (isJdk(owner)) {
                    ClassPool.Resolution r = jdk8.resolve(ref);
                    if (r != ClassPool.Resolution.FOUND) {
                        out.add(new Finding(cf.name, ref.toString(), r));
                    }
                    continue;
                }
                String key = ref.kind + " " + ref;
                List<String> ancestors;
                if (inheritedCache.containsKey(key)) {
                    ancestors = inheritedCache.get(key);
                } else {
                    ancestors = missingInheritedJdkMember(ref, classes, jdk8);
                    inheritedCache.put(key, ancestors);
                }
                if (ancestors != null) {
                    out.add(new Finding(cf.name, ref + " (inherited; Java 8 lacks it in every JDK ancestor "
                            + ancestors + ")", ClassPool.Resolution.MEMBER_MISSING));
                }
            }
        }
        Collections.sort(out);
        return out;
    }

    /**
     * A reference whose owner is one of the scanned classes (javac records the receiver's static type, so
     * {@code sub.readAllBytes()} on a subclass of {@code ByteArrayInputStream} has an in-jar owner) is checked by
     * walking the in-jar superclass and interface graph: if some scanned class declares name + descriptor, it is
     * fine; otherwise every JDK ancestor reached is resolved against the Java 8 API (with its own supertypes), and
     * the reference is a finding only if <b>all</b> of them lack it. Constructors and class initialisers are not
     * inherited and are skipped. If the walk leaves the scanned classes into a non-JDK class that is not present
     * (server API, optional library), the reference cannot be decided and is skipped.
     *
     * @return the JDK ancestors (all lacking the member) for a finding, or null when there is nothing to report
     */
    static List<String> missingInheritedJdkMember(ClassFile.MemberRef ref, Map<String, ClassFile> classes,
                                                  ClassPool jdk8) {
        if ("<init>".equals(ref.name) || "<clinit>".equals(ref.name) || !classes.containsKey(ref.owner)) {
            return null;
        }
        boolean field = ref.kind == ClassFile.RefKind.FIELD;
        Deque<String> queue = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        TreeSet<String> jdkAncestors = new TreeSet<>();
        queue.add(ref.owner);
        while (!queue.isEmpty()) {
            String n = queue.poll();
            if (!seen.add(n)) {
                continue;
            }
            if (isJdk(n)) {
                jdkAncestors.add(n);
                continue;
            }
            ClassFile c = classes.get(n);
            if (c == null) {
                return null;
            }
            if (ClassPool.declared(c, field, ref.name, ref.descriptor) != null) {
                return null;
            }
            if (c.superName != null) {
                queue.add(c.superName);
            }
            queue.addAll(c.interfaces);
        }
        if (jdkAncestors.isEmpty()) {
            return null;
        }
        for (String a : jdkAncestors) {
            ClassFile jc = jdk8.get(a);
            if (jc == null) {
                // a JDK supertype missing from Java 8 is reported as a class finding of the class that names it
                return null;
            }
            if (jdk8.findMember(jc, field, ref.name, ref.descriptor) != null) {
                return null;
            }
        }
        return new ArrayList<>(jdkAncestors);
    }

    /**
     * Command line: {@code JdkApiScan <jar-or-dir>...}; prints the findings grouped by top-level package and
     * exits 1 if there are any.
     *
     * @param args jars or class directories
     */
    public static void main(String[] args) {
        ClassPool jdk8 = ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8);
        int total = 0;
        for (String a : args) {
            List<File> one = Collections.singletonList(new File(a));
            List<Finding> findings = scan(ClassPool.of(one).own(), jdk8);
            Map<String, Integer> perElement = new TreeMap<>();
            for (Finding f : findings) {
                perElement.merge(f.element, 1, Integer::sum);
            }
            System.out.println("== " + a + ": " + findings.size() + " findings, " + perElement.size()
                    + " distinct elements");
            for (Finding f : findings) {
                System.out.println("  " + f);
            }
            total += findings.size();
        }
        System.exit(total == 0 ? 0 : 1);
    }
}
