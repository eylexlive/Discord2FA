package io.github.eylexlive.discord2fa.buildcheck;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test for {@link JdkApiScan}: plants compiled at test time with {@code -source 8 -target 8} against
 * the build JDK (major 52, but naming Java 9+ API), as a library bump could ship them. Covers the direct case
 * (owner is a JDK class) and the inherited case (owner is a scanned class whose JDK ancestor declares the member,
 * which the scan missed before; independent verification of 22 Nov 2026).
 */
class JdkApiScanTest {

    @TempDir
    static Path tmp;

    static Map<String, ClassFile> plants;
    static ClassPool jdk8;

    @BeforeAll
    static void compilePlants() throws Exception {
        Map<String, String> src = new LinkedHashMap<>();
        // inherited Java 9+ members: owner = the subclass, declared by the JDK ancestor
        src.put("plant/InhPlant.java", "package plant;\n"
                + "public class InhPlant extends java.io.ByteArrayInputStream {\n"
                + "  public InhPlant() { super(new byte[0]); }\n"
                + "  public byte[] all() { return readAllBytes(); }\n"
                + "  public byte[] some() throws java.io.IOException { return readNBytes(3); }\n"
                + "}\n");
        src.put("plant/Fut.java", "package plant;\n"
                + "public class Fut extends java.util.concurrent.CompletableFuture<String> {\n"
                + "  public void t() { orTimeout(1, java.util.concurrent.TimeUnit.SECONDS); }\n"
                + "}\n");
        // a caller elsewhere whose receiver's static type is the subclass
        src.put("plant/Caller.java", "package plant;\n"
                + "public class Caller {\n"
                + "  public byte[] c(InhPlant p) { return p.readAllBytes(); }\n"
                + "}\n");
        // inherited Java 8 member: fine
        src.put("plant/Ok8.java", "package plant;\n"
                + "public class Ok8 extends java.io.ByteArrayInputStream {\n"
                + "  public Ok8() { super(new byte[0]); }\n"
                + "  public int r() { return read() + available(); }\n"
                + "  public String s() { return toString(); }\n"
                + "}\n");
        // declared by the scanned class itself (same name as a Java 9+ JDK method): fine
        src.put("plant/OwnDecl.java", "package plant;\n"
                + "public class OwnDecl extends java.io.ByteArrayInputStream {\n"
                + "  public OwnDecl() { super(new byte[0]); }\n"
                + "  public byte[] readAllBytes() { return new byte[0]; }\n"
                + "  public byte[] x() { return readAllBytes(); }\n"
                + "}\n");
        // chain through another scanned class
        src.put("plant/Mid.java", "package plant;\n"
                + "public class Mid extends java.io.ByteArrayInputStream {\n"
                + "  public Mid() { super(new byte[0]); }\n"
                + "}\n");
        src.put("plant/Leaf.java", "package plant;\n"
                + "public class Leaf extends Mid {\n"
                + "  public byte[] y() { return readAllBytes(); }\n"
                + "}\n");
        // inherited through an interface: Java 8 default method is fine
        src.put("plant/MyList.java", "package plant;\n"
                + "public abstract class MyList extends java.util.AbstractList<String> {\n"
                + "  public Object z() { return stream(); }\n"
                + "}\n");
        // direct references (the case the scan always covered)
        src.put("plant/Direct.java", "package plant;\n"
                + "public class Direct {\n"
                + "  public Object d() { return java.util.List.of(); }\n"
                + "  public boolean b(String s) { return s.isBlank(); }\n"
                + "}\n");
        Path out = tmp.resolve("classes");
        TestCompiler.compile(src, tmp.resolve("src"), out, Collections.<File>emptyList(), "-source", "8", "-target", "8");
        plants = ClassPool.of(Collections.singletonList(out.toFile())).own();
        jdk8 = ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8);
        for (ClassFile cf : plants.values()) {
            assertEquals(52, cf.major, cf.name + " must be Java 8 bytecode for this test to mean anything");
        }
    }

    private static List<String> findings(Map<String, ClassFile> classes) {
        List<String> out = new ArrayList<>();
        for (JdkApiScan.Finding f : JdkApiScan.scan(classes, jdk8)) {
            out.add(f.fromClass + " -> " + f.element);
        }
        return out;
    }

    private static List<String> findingsFrom(String cls) {
        List<String> out = new ArrayList<>();
        for (String f : findings(plants)) {
            if (f.startsWith(cls + " -> ")) {
                out.add(f);
            }
        }
        return out;
    }

    @Test
    void inheritedJava9MembersAreFound() {
        List<String> inh = findingsFrom("plant/InhPlant");
        assertEquals(2, inh.size(), inh.toString());
        assertTrue(inh.get(0).contains("plant/InhPlant#readAllBytes()[B"), inh.toString());
        assertTrue(inh.get(0).contains("java/io/ByteArrayInputStream"), inh.toString());
        assertTrue(inh.get(1).contains("plant/InhPlant#readNBytes(I)[B"), inh.toString());

        List<String> fut = findingsFrom("plant/Fut");
        assertEquals(1, fut.size(), fut.toString());
        assertTrue(fut.get(0).contains("plant/Fut#orTimeout(JLjava/util/concurrent/TimeUnit;)"), fut.toString());

        List<String> caller = findingsFrom("plant/Caller");
        assertEquals(1, caller.size(), caller.toString());
        assertTrue(caller.get(0).contains("plant/InhPlant#readAllBytes()[B"), caller.toString());

        List<String> leaf = findingsFrom("plant/Leaf");
        assertEquals(1, leaf.size(), "found through an in-jar intermediate class: " + leaf);
    }

    @Test
    void java8AndSelfDeclaredMembersAreClean() {
        assertEquals(Collections.emptyList(), findingsFrom("plant/Ok8"));
        assertEquals(Collections.emptyList(), findingsFrom("plant/OwnDecl"));
        assertEquals(Collections.emptyList(), findingsFrom("plant/Mid"));
        assertEquals(Collections.emptyList(), findingsFrom("plant/MyList"));
    }

    @Test
    void directReferencesStillFound() {
        List<String> direct = findingsFrom("plant/Direct");
        assertEquals(2, direct.size(), direct.toString());
        assertTrue(direct.toString().contains("java/util/List#of()Ljava/util/List;"), direct.toString());
        assertTrue(direct.toString().contains("java/lang/String#isBlank()Z"), direct.toString());
    }

    @Test
    void chainLeavingIntoAnAbsentNonJdkClassIsUndecidedNotReported() {
        // Leaf extends Mid, but Mid is not part of the scanned set: the walk leaves into an unknown non-JDK
        // class (as with server API or an optional library), so nothing can be decided about Leaf's call.
        Map<String, ClassFile> withoutMid = new HashMap<>(plants);
        withoutMid.remove("plant/Mid");
        List<String> leaf = new ArrayList<>();
        for (String f : findings(withoutMid)) {
            if (f.startsWith("plant/Leaf -> ")) {
                leaf.add(f);
            }
        }
        assertEquals(Collections.emptyList(), leaf);
    }
}
