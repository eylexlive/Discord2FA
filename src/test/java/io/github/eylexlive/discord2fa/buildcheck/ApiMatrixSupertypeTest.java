package io.github.eylexlive.discord2fa.buildcheck;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test for the supertype linkage rows of {@link ApiMatrix} and for the superinterface rule of
 * {@link ClassPool#findMember}. Fake "server API versions" under {@code org/bukkit/fake} are compiled at test
 * time; plugin classes compiled against version 1 are checked against versions where the supertypes changed kind
 * or became final (presence-only rows did not see this; independent verification of 22 Nov 2026).
 */
class ApiMatrixSupertypeTest {

    @TempDir
    static Path tmp;

    static ClassPool v1;
    static ClassPool finalV;
    static ClassPool kindV;
    static ClassPool absentV;
    static ClassPool jar;

    private static ClassPool api(String name, Map<String, String> src, ClassPool jdk) throws Exception {
        Path out = tmp.resolve(name + "-classes");
        TestCompiler.compile(src, tmp.resolve(name + "-src"), out, Collections.<File>emptyList(), "--release", "8");
        return ClassPool.chain(ClassPool.of(Collections.singletonList(out.toFile())), jdk);
    }

    @BeforeAll
    static void compile() throws Exception {
        ClassPool jdk = ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8);
        Map<String, String> s1 = new LinkedHashMap<>();
        s1.put("org/bukkit/fake/Base.java", "package org.bukkit.fake;\n"
                + "public class Base { public void m() {} public void n() {} }\n");
        s1.put("org/bukkit/fake/Iface.java", "package org.bukkit.fake;\npublic interface Iface {}\n");
        s1.put("org/bukkit/fake/Parent.java", "package org.bukkit.fake;\n"
                + "public interface Parent { static void util() {} default void def() {} }\n");
        s1.put("org/bukkit/fake/Child.java", "package org.bukkit.fake;\npublic interface Child extends Parent {}\n");
        Path v1Out = tmp.resolve("v1-classes");
        TestCompiler.compile(s1, tmp.resolve("v1-src"), v1Out, Collections.<File>emptyList(), "--release", "8");
        v1 = ClassPool.chain(ClassPool.of(Collections.singletonList(v1Out.toFile())), jdk);

        Map<String, String> sFinal = new LinkedHashMap<>();
        sFinal.put("org/bukkit/fake/Base.java", "package org.bukkit.fake;\n"
                + "public final class Base { public final void m() {} public final void n() {} }\n");
        sFinal.put("org/bukkit/fake/Iface.java", "package org.bukkit.fake;\npublic class Iface {}\n");
        finalV = api("final", sFinal, jdk);

        Map<String, String> sKind = new LinkedHashMap<>();
        sKind.put("org/bukkit/fake/Base.java", "package org.bukkit.fake;\n"
                + "public interface Base { void m(); void n(); }\n");
        sKind.put("org/bukkit/fake/Iface.java", "package org.bukkit.fake;\npublic interface Iface {}\n");
        kindV = api("kind", sKind, jdk);

        Map<String, String> sAbsent = new LinkedHashMap<>();
        sAbsent.put("org/bukkit/fake/Other.java", "package org.bukkit.fake;\npublic class Other {}\n");
        absentV = api("absent", sAbsent, jdk);

        Map<String, String> plugin = new LinkedHashMap<>();
        plugin.put("plant/P.java", "package plant;\n"
                + "public class P extends org.bukkit.fake.Base implements org.bukkit.fake.Iface {\n"
                + "  public void m() {}\n"
                + "}\n");
        plugin.put("plant/Q.java", "package plant;\n"
                + "public class Q extends P { public void n() {} }\n");
        plugin.put("plant/Clean.java", "package plant;\n"
                + "public class Clean extends org.bukkit.fake.Base { public void other() {} }\n");
        Path pOut = tmp.resolve("plugin-classes");
        TestCompiler.compile(plugin, tmp.resolve("plugin-src"), pOut, Collections.singletonList(v1Out.toFile()),
                "--release", "8");
        jar = ClassPool.of(Collections.singletonList(pOut.toFile()));
    }

    private static String cell(ClassPool version, String cls) {
        return ApiMatrix.supertypeCell(version, jar, jar.get(cls));
    }

    @Test
    void compiledAgainstVersionIsPresent() {
        assertEquals(ApiMatrix.PRESENT, cell(v1, "plant/P"));
        assertEquals(ApiMatrix.PRESENT, cell(v1, "plant/Q"));
        assertEquals(ApiMatrix.PRESENT, cell(v1, "plant/Clean"));
    }

    @Test
    void finalSuperclassFinalMethodAndInterfaceTurnedClassAreUnhandled() {
        String p = cell(finalV, "plant/P");
        assertTrue(p.startsWith(ApiMatrix.UNHANDLED), p);
        assertTrue(p.contains("superclass is final"), p);
        assertTrue(p.contains("Iface is a class, not an interface"), p);
        assertTrue(p.contains("overrides final Base#m()V"), p);
        String q = cell(finalV, "plant/Q");
        assertTrue(q.contains("overrides final Base#n()V"), "through the in-jar superclass P: " + q);
        String clean = cell(finalV, "plant/Clean");
        assertTrue(clean.contains("superclass is final") && !clean.contains("overrides"), clean);
    }

    @Test
    void superclassTurnedInterfaceAndMissingSuperclassAreUnhandled() {
        assertTrue(cell(kindV, "plant/P").contains("superclass is an interface"), cell(kindV, "plant/P"));
        String absent = cell(absentV, "plant/P");
        assertTrue(absent.contains("superclass missing") && absent.contains("Iface missing"), absent);
    }

    @Test
    void rowsAreBuiltForEveryClassReachingServerApi() {
        ApiMatrix m = new ApiMatrix(Collections.<ApiMatrix.Version>emptyList());
        m.buildSupertypeRows(jar);
        assertEquals(3, m.supertypeRows.size(), "P, Q (via P) and Clean");
    }

    @Test
    void staticInterfaceMethodsAreNotInheritedButDefaultsAre() {
        ClassFile child = v1.get("org/bukkit/fake/Child");
        assertEquals(null, v1.findMember(child, false, "util", "()V"), "static interface method is not inherited");
        assertTrue(v1.findMember(child, false, "def", "()V") != null, "default method is inherited");
        ClassFile parent = v1.get("org/bukkit/fake/Parent");
        assertTrue(v1.findMember(parent, false, "util", "()V") != null, "declared on the owner itself");
    }
}
