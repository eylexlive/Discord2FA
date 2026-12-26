package io.github.eylexlive.discord2fa.buildcheck;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plants for the gates in {@link PluginClassesTest}: class loading by name through any loader type (missed before
 * the independent verification of 22 Nov 2026), server class names as strings, and the YAML methods that use the
 * platform charset on 1.8.8. The plants are compiled at test time against the spigot-api 1.8.8 jar of the test
 * classpath; the real plugin classes are checked by {@link PluginClassesTest} itself.
 */
class PluginGatePlantTest {

    @TempDir
    static Path tmp;

    static ClassPool plants;
    static ClassPool hierarchy;

    @BeforeAll
    static void compile() throws Exception {
        File spigot = new File(org.bukkit.Bukkit.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Map<String, String> src = new LinkedHashMap<>();
        src.put("plant/Loader.java", "package plant;\n"
                + "public class Loader {\n"
                + "  Object a() throws Exception { return getClass().getClassLoader()"
                + ".loadClass(\"org.bukkit.event.player.PlayerCommandSendEvent\"); }\n"
                + "  Object b(java.net.URLClassLoader l) throws Exception { return l.loadClass(\"x.Y\"); }\n"
                + "  Object c(Own l) throws Exception { return l.loadClass(\"x.Y\"); }\n"
                + "  Object d(Own l) throws Exception { return l.peek(\"x.Y\"); }\n"
                + "  String e() { return \"Seat stand could not be spawned\"; }\n"
                + "}\n");
        src.put("plant/Own.java", "package plant;\n"
                + "public class Own extends ClassLoader {\n"
                + "  Object peek(String n) { return findLoadedClass(n); }\n"
                + "}\n");
        src.put("plant/Yaml.java", "package plant;\n"
                + "import org.bukkit.configuration.file.*;\n"
                + "public class Yaml {\n"
                + "  void a(java.io.File f) throws Exception { YamlConfiguration.loadConfiguration(f); }\n"
                + "  void b(java.io.InputStream in) throws Exception { YamlConfiguration.loadConfiguration(in); }\n"
                + "  void c(YamlConfiguration y, java.io.File f) throws Exception { y.load(f); y.save(f); }\n"
                + "  void d(FileConfiguration y, java.io.InputStream in) throws Exception { y.load(in); }\n"
                + "  void e(org.bukkit.plugin.java.JavaPlugin p) { p.getConfig(); p.reloadConfig(); p.saveConfig(); }\n"
                + "  void ok(YamlConfiguration y, java.io.Reader r) throws Exception {\n"
                + "    y.loadFromString(\"a: 1\"); y.saveToString(); y.load(r); YamlConfiguration.loadConfiguration(r); }\n"
                + "}\n");
        Path out = tmp.resolve("classes");
        TestCompiler.compile(src, tmp.resolve("src"), out, Collections.singletonList(spigot), "--release", "8");
        plants = ClassPool.of(Collections.singletonList(out.toFile()));
        hierarchy = ClassPool.chain(plants, ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8));
    }

    private static List<String> refs(String cls, boolean lookup) {
        List<String> out = new ArrayList<>();
        for (ClassFile.MemberRef r : plants.get(cls).memberRefs) {
            if (lookup ? PluginClassesTest.isLookup(r, hierarchy) : PluginClassesTest.isCharsetUnsafeYaml(r)) {
                out.add(r.name + r.descriptor);
            }
        }
        Collections.sort(out);
        return out;
    }

    @Test
    void classLoadingThroughAnyLoaderIsALookup() {
        List<String> lookups = refs("plant/Loader", true);
        assertEquals(3, lookups.size(), "ClassLoader, URLClassLoader and own subclass loadClass: " + lookups);
        for (String l : lookups) {
            assertTrue(l.startsWith("loadClass(Ljava/lang/String;)"), l);
        }
        assertEquals(Collections.singletonList("findLoadedClass(Ljava/lang/String;)Ljava/lang/Class;"),
                refs("plant/Own", true));
    }

    @Test
    void serverClassNameStringsAreDetected() {
        int hits = 0;
        for (String s : plants.get("plant/Loader").strings) {
            if (PluginClassesTest.SERVER_CLASS_NAME.matcher(s).matches()) {
                hits++;
                assertEquals("org.bukkit.event.player.PlayerCommandSendEvent", s);
            }
        }
        assertEquals(1, hits);
        assertTrue(PluginClassesTest.SERVER_CLASS_NAME.matcher("org/spigotmc/event/entity/EntityDismountEvent").matches());
        assertFalse(PluginClassesTest.SERVER_CLASS_NAME.matcher("discord2fa_seat").matches());
        assertFalse(PluginClassesTest.SERVER_CLASS_NAME.matcher("see org.bukkit.Server for details").matches());
    }

    @Test
    void charsetUnsafeYamlIsDetectedAndSafeFormsPass() {
        List<String> unsafe = refs("plant/Yaml", false);
        assertEquals(8, unsafe.size(), unsafe.toString());
        assertTrue(unsafe.contains("loadConfiguration(Ljava/io/File;)Lorg/bukkit/configuration/file/YamlConfiguration;"));
        assertTrue(unsafe.contains("loadConfiguration(Ljava/io/InputStream;)Lorg/bukkit/configuration/file/YamlConfiguration;"));
        assertTrue(unsafe.contains("load(Ljava/io/File;)V") && unsafe.contains("save(Ljava/io/File;)V"));
        assertTrue(unsafe.contains("load(Ljava/io/InputStream;)V"));
        assertTrue(unsafe.contains("getConfig()Lorg/bukkit/configuration/file/FileConfiguration;")
                && unsafe.contains("reloadConfig()V") && unsafe.contains("saveConfig()V"));
        for (String u : unsafe) {
            assertFalse(u.startsWith("loadFromString") || u.startsWith("saveToString") || u.contains("Reader"), u);
        }
    }
}
