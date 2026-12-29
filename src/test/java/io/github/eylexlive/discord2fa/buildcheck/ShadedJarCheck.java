package io.github.eylexlive.discord2fa.buildcheck;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks on the final shaded jar (package phase, after maven-shade-plugin; package P, spec A1.2 and section 10):
 * <ol>
 *   <li>every {@code .class} outside {@code META-INF/versions/} has class-file major &lt;= 52 (Java 8);</li>
 *   <li>relocation: no class of a bundled library is left in its original package;</li>
 *   <li>Java 8 API: no class references a JDK class or member that Java SE 8 lacks (the JDK 8 signatures from the
 *       build JDK's {@code ct.sym}, see {@link JdkApiScan}); static evidence, not a run on a Java 8 VM;</li>
 *   <li>report only: classes referenced by the jar that are neither in it, nor JDK, nor server API (optional
 *       library dependencies such as Android, Conscrypt, JNA), written to
 *       {@code target/build-checks/dangling-references.txt}.</li>
 * </ol>
 */
class ShadedJarCheck {

    /** Original packages that must not appear unrelocated (spec 10 and A1 list). */
    static final String[] MUST_BE_RELOCATED = {
            "net/dv8tion/", "okhttp3/", "okio/", "kotlin/", "com/zaxxer/", "org/bstats/", "com/fasterxml/",
            "org/slf4j/", "com/neovisionaries/", "org/apache/commons/collections4/", "gnu/trove/",
            "org/jetbrains/annotations/", "org/intellij/lang/annotations/"
    };

    static File shadedJar() {
        String p = System.getProperty("buildcheck.shadedJar");
        assertTrue(p != null, "run through Maven (buildcheck.shadedJar not set)");
        File f = new File(p);
        assertTrue(f.isFile(), "shaded jar missing: " + f);
        return f;
    }

    static File outputDir() {
        File dir = new File(System.getProperty("buildcheck.outputDir", "target/build-checks"));
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IllegalStateException("cannot create " + dir);
        }
        return dir;
    }

    @Test
    void distributionIncludesDefaultsAndLicense() throws IOException {
        try (ZipFile zip = new ZipFile(shadedJar())) {
            assertResource(zip, "config.yml", "src/main/resources/config.yml");
            assertResource(zip, "META-INF/discord2fa/LICENSE", "LICENSE");
        }
    }

    private static void assertResource(ZipFile zip, String path, String source) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        assertTrue(entry != null, "missing packaged file " + path);
        assertArrayEquals(Files.readAllBytes(new File(source).toPath()), ClassPool.read(zip, entry), path);
    }

    @Test
    void everyClassIsJava8Bytecode() throws IOException {
        File jar = shadedJar();
        Map<Integer, Integer> histogram = new TreeMap<>();
        List<String> offenders = BytecodeLevel.offenders(jar, BytecodeLevel.JAVA_8, histogram);
        int classes = 0;
        for (int n : histogram.values()) {
            classes += n;
        }
        System.out.println("[build-checks] " + jar.getName() + ": " + jar.length() + " bytes, " + classes
                + " classes, majors " + histogram);
        assertTrue(classes > 1000, "suspiciously few classes: " + classes);
        assertEquals(Collections.emptyList(), offenders, "classes above Java 8 in the shaded jar");
    }

    @Test
    void librariesAreRelocated() throws IOException {
        List<String> offenders = new ArrayList<>();
        TreeSet<String> topLevel = new TreeSet<>();
        try (ZipFile zip = new ZipFile(shadedJar())) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                String n = e.getName();
                int slash = n.indexOf('/');
                topLevel.add(slash < 0 ? n : n.substring(0, slash + 1));
                for (String p : MUST_BE_RELOCATED) {
                    if (n.startsWith(p)) {
                        offenders.add(n);
                    }
                }
                if (n.endsWith(".class") && !n.startsWith("io/github/eylexlive/discord2fa/")) {
                    offenders.add("class outside the plugin namespace: " + n);
                }
            }
        }
        System.out.println("[build-checks] top-level entries: " + topLevel);
        assertEquals(Collections.emptyList(), offenders, "unrelocated library entries");
    }

    @Test
    void noJava9PlusApi() throws IOException {
        ClassPool jar = ClassPool.of(Collections.singletonList(shadedJar()));
        ClassPool jdk8 = ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8);
        List<JdkApiScan.Finding> findings = JdkApiScan.scan(jar.own(), jdk8);
        List<String> lines = new ArrayList<>();
        for (JdkApiScan.Finding f : findings) {
            lines.add(f.toString());
        }
        System.out.println("[build-checks] Java 8 API scan: " + jar.own().size() + " classes, " + findings.size()
                + " references to JDK API that Java 8 lacks");
        assertEquals(Collections.emptyList(), lines, "JDK references missing from Java SE 8 (ct.sym release 8)");
    }

    @Test
    void danglingReferencesReport() throws IOException {
        ClassPool jar = ClassPool.of(Collections.singletonList(shadedJar()));
        Map<String, TreeSet<String>> byPackage = new TreeMap<>();
        for (ClassFile cf : jar.own().values()) {
            TreeSet<String> refs = new TreeSet<>(cf.classRefs);
            refs.addAll(cf.descriptorClassRefs);
            for (String c : refs) {
                if (jar.has(c) || JdkApiScan.isJdk(c) || ApiMatrix.isServerNamespace(c)
                        || ApiMatrix.isHookNamespace(c)) {
                    continue;
                }
                String pkg = c.contains("/") ? c.substring(0, c.lastIndexOf('/')) : c;
                byPackage.computeIfAbsent(pkg, k -> new TreeSet<>()).add(abbreviate(cf.name));
            }
        }
        StringBuilder sb = new StringBuilder("# Classes referenced by the shaded jar that it does not contain\n"
                + "# (and that are not JDK or server API). Optional library integrations that are only reached\n"
                + "# when the class exists at runtime. Package -> referencing classes.\n");
        for (Map.Entry<String, TreeSet<String>> e : byPackage.entrySet()) {
            sb.append(e.getKey()).append(" <- ").append(e.getValue()).append('\n');
        }
        File out = new File(outputDir(), "dangling-references.txt");
        Files.write(out.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("[build-checks] dangling references: " + byPackage.size() + " packages -> " + out);
    }

    static String abbreviate(String internalName) {
        String n = internalName.startsWith("io/github/eylexlive/discord2fa/")
                ? internalName.substring("io/github/eylexlive/discord2fa/".length()) : internalName;
        int dollar = n.indexOf('$');
        return dollar < 0 ? n : n.substring(0, dollar);
    }
}
