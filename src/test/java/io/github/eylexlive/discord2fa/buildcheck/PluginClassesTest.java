package io.github.eylexlive.discord2fa.buildcheck;

import io.github.eylexlive.discord2fa.compat.ApiElement;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.ReflectiveApi;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Build checks on the plugin's own compiled classes (test phase, package P):
 * <ul>
 *   <li>A1.2: every class has class-file major version &lt;= 52 (Java 8);</li>
 *   <li>A1.3: reflection only inside {@code compat}: lookups ({@code Class.forName}, {@code get*Method(s)},
 *       {@code get*Field(s)}, {@code get*Constructor(s)}, {@code MethodHandles.Lookup.find*},
 *       {@code ClassLoader.loadClass/findClass/findLoadedClass/findSystemClass} on any loader type) only in
 *       {@link ApiElement} (and {@link ReflectiveApi} over its own fields), invocations only in {@code compat}, and
 *       server/hook class names as string constants only in {@link ReflectiveApi}, so the API matrix (which reads
 *       {@link ReflectiveApi}) sees every reflective server access;</li>
 *   <li>YAML I/O never through the 1.8.8 platform-charset methods ({@link #isCharsetUnsafeYaml});</li>
 *   <li>the registry is well formed.</li>
 * </ul>
 * The shaded jar (libraries included) is checked after packaging by {@link ShadedJarCheck}. This class also runs in
 * the package-phase {@code build-checks} execution, so {@code -DskipTests} does not skip it.
 */
class PluginClassesTest {

    static final String BASE = "io/github/eylexlive/discord2fa/";
    static final String COMPAT = BASE + "compat/";

    private static Map<String, ClassFile> pluginClasses() {
        File dir = new File("target/classes");
        assertTrue(dir.isDirectory(), "target/classes missing; run through Maven");
        return ClassPool.of(Collections.singletonList(dir)).own();
    }

    @Test
    void everyPluginClassIsJava8Bytecode() {
        Map<String, ClassFile> classes = pluginClasses();
        assertFalse(classes.isEmpty());
        List<String> offenders = new ArrayList<>();
        for (ClassFile cf : classes.values()) {
            if (cf.major > 52) {
                offenders.add(cf.name + " major " + cf.major);
            }
        }
        assertEquals(Collections.emptyList(), offenders, "plugin classes above Java 8 (major 52)");
    }

    @Test
    void reflectionOnlyInsideCompat() {
        List<String> offenders = new ArrayList<>();
        Map<String, ClassFile> classes = pluginClasses();
        ClassPool hierarchy = ClassPool.chain(ClassPool.of(Collections.singletonList(new File("target/classes"))),
                ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8));
        for (ClassFile cf : classes.values()) {
            for (ClassFile.MemberRef r : cf.memberRefs) {
                boolean lookup = isLookup(r, hierarchy);
                boolean invoke = isInvocation(r);
                if (!lookup && !invoke) {
                    continue;
                }
                String outer = cf.name.contains("$") ? cf.name.substring(0, cf.name.indexOf('$')) : cf.name;
                boolean allowed;
                if (lookup) {
                    allowed = outer.equals(COMPAT + "ApiElement")
                            || (outer.equals(COMPAT + "ReflectiveApi") && r.owner.equals("java/lang/Class")
                            && r.name.equals("getDeclaredFields"));
                } else {
                    allowed = outer.startsWith(COMPAT);
                }
                if (!allowed) {
                    offenders.add(cf.name + " -> " + r);
                }
            }
        }
        assertEquals(Collections.emptyList(), offenders,
                "reflection outside compat/ApiElement: declare the element in compat.ReflectiveApi instead");
    }

    /**
     * @param r         member reference
     * @param hierarchy pool that can resolve supertypes (plugin classes chained with the Java 8 API), so that
     *                  {@code URLClassLoader.loadClass} or a plugin-defined loader is recognised, not only
     *                  {@code ClassLoader.loadClass}
     * @return true if {@code r} looks up a class or member by name
     */
    static boolean isLookup(ClassFile.MemberRef r, ClassPool hierarchy) {
        if (r.owner.equals("java/lang/Class")) {
            return r.name.equals("forName") || r.name.startsWith("getMethod") || r.name.startsWith("getDeclaredMethod")
                    || r.name.startsWith("getField") || r.name.startsWith("getDeclaredField")
                    || r.name.startsWith("getConstructor") || r.name.startsWith("getDeclaredConstructor");
        }
        if (CLASS_LOADING.contains(r.name) && !r.owner.startsWith("[")
                && (r.owner.equals("java/lang/ClassLoader") || r.owner.endsWith("ClassLoader")
                || (hierarchy != null && hierarchy.isSubtype(r.owner, "java/lang/ClassLoader")))) {
            return true;
        }
        return r.owner.equals("java/lang/invoke/MethodHandles$Lookup") && r.name.startsWith("find");
    }

    /** ClassLoader methods that resolve a class by name. */
    static final Set<String> CLASS_LOADING = new HashSet<>(java.util.Arrays.asList(
            "loadClass", "findClass", "findLoadedClass", "findSystemClass"));

    /**
     * Server or hook class names as string constants ({@code "org.bukkit.event.player.PlayerCommandSendEvent"},
     * slashed or dotted, nothing else in the string): only {@link ReflectiveApi} may hold them, so the matrix sees
     * every name the plugin could look up at run time.
     */
    static final java.util.regex.Pattern SERVER_CLASS_NAME = java.util.regex.Pattern.compile(
            "^(org[./]bukkit|org[./]spigotmc|net[./]md_5|io[./]papermc|com[./]destroystokyo|net[./]kyori"
                    + "|co[./]aikar|fr[./]xephi|github[./]scarsz|org[./]geysermc)[./][A-Za-z0-9_$./]+$");

    @Test
    void serverClassNamesOnlyInReflectiveApi() {
        List<String> offenders = new ArrayList<>();
        for (ClassFile cf : pluginClasses().values()) {
            String outer = cf.name.contains("$") ? cf.name.substring(0, cf.name.indexOf('$')) : cf.name;
            if (outer.equals(COMPAT + "ReflectiveApi")) {
                continue;
            }
            for (String s : cf.strings) {
                if (SERVER_CLASS_NAME.matcher(s).matches()) {
                    offenders.add(cf.name + " -> \"" + s + "\"");
                }
            }
        }
        assertEquals(Collections.emptyList(), offenders,
                "server/hook class names as strings outside compat/ReflectiveApi (declare an ApiElement instead)");
    }

    /**
     * YAML I/O that uses the platform charset on 1.8.8 (verified with javap: 1.8.8 {@code FileConfiguration.load(File)}
     * reads with {@code Charset.defaultCharset()} unless that is UTF-8 or US-ASCII; 1.12.2+ read UTF-8), or that
     * exists only on 1.8.8 ({@code load(InputStream)}, {@code loadConfiguration(InputStream)}). Use
     * {@code config.YamlFiles} instead. Matched by name and descriptor; {@code getConfig/reloadConfig/saveConfig}
     * on any owner (the plugin class inherits them from {@code JavaPlugin}).
     */
    static boolean isCharsetUnsafeYaml(ClassFile.MemberRef r) {
        if (r.kind == ClassFile.RefKind.FIELD) {
            return false;
        }
        String sig = r.name + r.descriptor;
        if (sig.equals("getConfig()Lorg/bukkit/configuration/file/FileConfiguration;") || sig.equals("reloadConfig()V")
                || sig.equals("saveConfig()V")) {
            return true;
        }
        if (!r.owner.startsWith("org/bukkit/configuration/")) {
            return false;
        }
        return sig.equals("load(Ljava/io/File;)V") || sig.equals("load(Ljava/lang/String;)V")
                || sig.equals("load(Ljava/io/InputStream;)V") || sig.equals("save(Ljava/io/File;)V")
                || sig.equals("save(Ljava/lang/String;)V")
                || (r.name.equals("loadConfiguration") && (r.descriptor.startsWith("(Ljava/io/File;)")
                || r.descriptor.startsWith("(Ljava/io/InputStream;)")));
    }

    @Test
    void yamlIoIsCharsetSafe() {
        List<String> offenders = new ArrayList<>();
        for (ClassFile cf : pluginClasses().values()) {
            for (ClassFile.MemberRef r : cf.memberRefs) {
                if (isCharsetUnsafeYaml(r)) {
                    offenders.add(cf.name + " -> " + r);
                }
            }
        }
        assertEquals(Collections.emptyList(), offenders,
                "YAML read/written with the platform charset on 1.8.8 (or 1.8.8-only API): use config.YamlFiles");
    }

    static boolean isInvocation(ClassFile.MemberRef r) {
        return (r.owner.equals("java/lang/reflect/Method") && r.name.equals("invoke"))
                || (r.owner.equals("java/lang/reflect/Constructor") && r.name.equals("newInstance"))
                || (r.owner.equals("java/lang/reflect/Field") && (r.name.startsWith("get") || r.name.startsWith("set"))
                && !r.name.equals("getName") && !r.name.equals("getType") && !r.name.equals("getModifiers"));
    }

    @Test
    void registryIsWellFormed() {
        List<ApiElement> all = ReflectiveApi.all();
        assertTrue(all.size() >= 30, "registry looks incomplete: " + all.size());
        Set<String> seen = new HashSet<>();
        for (ApiElement e : all) {
            assertTrue(seen.add(e.describe()), "duplicate " + e.describe());
            assertFalse(e.owner().contains("."), "internal name expected: " + e.owner());
            if (e.descriptor() != null) {
                assertTrue(e.kind() == ApiElement.Kind.STATIC_FIELD ? !e.descriptor().startsWith("(")
                        : e.descriptor().startsWith("("), "descriptor shape " + e.describe());
            }
        }
        for (Capability c : Capability.values()) {
            assertFalse(c.requires().isEmpty(), c.name());
            for (ApiElement e : c.requires()) {
                assertTrue(all.contains(e), c + " uses an element outside the registry: " + e);
            }
        }
    }
}
