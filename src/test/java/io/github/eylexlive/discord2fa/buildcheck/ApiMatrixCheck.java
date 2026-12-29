package io.github.eylexlive.discord2fa.buildcheck;

import io.github.eylexlive.discord2fa.compat.ApiElement;
import io.github.eylexlive.discord2fa.compat.ReflectiveApi;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Builds the version matrix (spec A1.4) from the shaded jar and the real API jars of every matrix version and
 * fails the build on any {@code absent-UNHANDLED} cell, on a pin that drifted from a version's own pom, and on a
 * {@code plugin.yml} that a version's real {@code PluginDescriptionFile} rejects. Writes
 * {@code target/build-checks/version-matrix.md}; {@code tools/check-api-matrix.sh} copies it to
 * {@code docs/v4-notes/version-matrix.md}. Static only: no server is started.
 */
class ApiMatrixCheck {

    static final String MAIN = "io.github.eylexlive.discord2fa.Discord2FA";

    @Test
    void versionMatrix() throws Exception {
        File jarFile = ShadedJarCheck.shadedJar();
        File matrixDir = new File(System.getProperty("buildcheck.matrixDir", "target/api-matrix"));
        ClassPool jdk8 = ClassPool.jdkRelease(new File(System.getProperty("java.home")), 8);
        List<ApiMatrix.Version> versions = ApiMatrix.loadVersions(matrixDir, jdk8);
        assertTrue(versions.size() >= 6, "matrix needs 6 versions, found " + versions.size());

        ApiMatrix matrix = new ApiMatrix(versions);
        File hookDir = new File(matrixDir, "hooks");
        List<File> hookJars = new ArrayList<>();
        File[] hj = hookDir.listFiles(f -> f.getName().endsWith(".jar"));
        if (hj != null) {
            Collections.addAll(hookJars, hj);
            for (File f : hj) {
                matrix.hookJars.add(f.getName());
            }
        }
        ClassPool hooks = ClassPool.chain(ClassPool.of(hookJars), versions.get(versions.size() - 1).pool);
        ClassPool jar = ClassPool.of(Collections.singletonList(jarFile));

        matrix.buildCapabilityRows();
        matrix.buildReflectiveRows();
        matrix.buildDirectRows(jar, hooks);
        matrix.buildSupertypeRows(jar);
        List<String> pinDrift = matrix.checkPins();
        List<String> runtimeDisagreements = runtimeLookupAgrees(versions);
        Map<String, Map<String, String>> pluginYml = pluginYmlPerVersion(jarFile, versions);

        String report = render(matrix, pinDrift, pluginYml, jarFile);
        File out = new File(ShadedJarCheck.outputDir(), "version-matrix.md");
        Files.write(out.toPath(), report.getBytes(StandardCharsets.UTF_8));
        System.out.println("[build-checks] version matrix: " + matrix.directRows.size() + " direct, "
                + matrix.reflectiveRows.size() + " reflective, " + matrix.capabilityRows.size()
                + " capability, " + matrix.supertypeRows.size() + " supertype rows, " + versions.size()
                + " versions -> " + out);

        List<String> problems = new ArrayList<>(matrix.unhandled());
        problems.addAll(pinDrift);
        problems.addAll(runtimeDisagreements);
        for (Map.Entry<String, Map<String, String>> e : pluginYml.entrySet()) {
            String parse = e.getValue().get("parsed");
            if (!"yes".equals(parse) || !MAIN.equals(e.getValue().get("main"))
                    || !"Discord2FA".equals(e.getValue().get("name"))
                    || !e.getValue().get("version").equals(System.getProperty("buildcheck.version"))) {
                problems.add("plugin.yml on " + e.getKey() + ": " + e.getValue());
            }
        }
        assertEquals(Collections.emptyList(), problems, "version matrix problems (see " + out + ")");
    }

    /**
     * Runs the real runtime lookup ({@link ApiElement#presentIn}: {@code Class.forName}, {@code getMethod},
     * {@code getField}, ... exactly as {@code BukkitPlatform} does at enable) against each version's API jars in an
     * isolated class loader, and compares it with the static class-file result of the matrix. A disagreement means
     * one of the two methods is wrong for that version.
     */
    static List<String> runtimeLookupAgrees(List<ApiMatrix.Version> versions) throws IOException {
        List<String> out = new ArrayList<>();
        for (ApiMatrix.Version v : versions) {
            URL[] urls = new URL[v.allJars.size()];
            for (int i = 0; i < urls.length; i++) {
                urls[i] = v.allJars.get(i).toURI().toURL();
            }
            try (URLClassLoader cl = new URLClassLoader(urls, ClassLoader.getSystemClassLoader().getParent())) {
                for (ApiElement e : ReflectiveApi.all()) {
                    boolean runtime = e.presentIn(cl);
                    boolean statik = ApiMatrix.reflectivePresent(e, v.pool);
                    if (runtime != statik) {
                        out.add(v.label + ": " + e.describe() + " runtime=" + runtime + " static=" + statik);
                    }
                }
            }
        }
        System.out.println("[build-checks] runtime reflective lookup vs static analysis: "
                + (out.isEmpty() ? "agree on every element and version" : out.size() + " disagreements"));
        return out;
    }

    /**
     * Parses the shaded jar's plugin.yml with each version's own {@code PluginDescriptionFile} (in an isolated
     * class loader with that version's spigot-api, snakeyaml and guava).
     */
    static Map<String, Map<String, String>> pluginYmlPerVersion(File jarFile, List<ApiMatrix.Version> versions)
            throws IOException {
        byte[] yml;
        try (ZipFile zip = new ZipFile(jarFile)) {
            ZipEntry e = zip.getEntry("plugin.yml");
            assertTrue(e != null, "plugin.yml missing from the jar");
            yml = ClassPool.read(zip, e);
        }
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (ApiMatrix.Version v : versions) {
            Map<String, String> r = new LinkedHashMap<>();
            URL[] urls = {v.spigotJar.toURI().toURL(), v.snakeyamlJar.toURI().toURL(), v.guavaJar.toURI().toURL()};
            try (URLClassLoader cl = new URLClassLoader(urls, ClassLoader.getSystemClassLoader().getParent())) {
                Class<?> pdf = Class.forName("org.bukkit.plugin.PluginDescriptionFile", true, cl);
                Object d;
                try (InputStream in = new java.io.ByteArrayInputStream(yml)) {
                    d = pdf.getConstructor(InputStream.class).newInstance(in);
                }
                r.put("parsed", "yes");
                r.put("name", String.valueOf(pdf.getMethod("getName").invoke(d)));
                r.put("main", String.valueOf(pdf.getMethod("getMain").invoke(d)));
                r.put("version", String.valueOf(pdf.getMethod("getVersion").invoke(d)));
                r.put("softdepend", String.valueOf(pdf.getMethod("getSoftDepend").invoke(d)));
                Map<?, ?> commands = (Map<?, ?>) pdf.getMethod("getCommands").invoke(d);
                StringBuilder c = new StringBuilder();
                for (Map.Entry<?, ?> ce : commands.entrySet()) {
                    Object aliases = ((Map<?, ?>) ce.getValue()).get("aliases");
                    c.append(c.length() == 0 ? "" : ", ").append(ce.getKey()).append(' ').append(aliases);
                }
                r.put("commands", c.toString());
                // getPermissions() is not called: on 1.8.8-1.16.5 it builds Permission objects that log through
                // Bukkit.getServer(), which does not exist here.
                Method api = null;
                for (Method m : pdf.getMethods()) {
                    if (m.getName().equals("getAPIVersion") && m.getParameterTypes().length == 0) {
                        api = m;
                    }
                }
                r.put("api-version", api == null ? "key not read by this version (no getAPIVersion)"
                        : String.valueOf(api.invoke(d)));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Throwable t = e.getCause() != null ? e.getCause() : e;
                r.put("parsed", "NO: " + t);
            }
            out.put(v.label, r);
        }
        return out;
    }

    static String render(ApiMatrix m, List<String> pinDrift, Map<String, Map<String, String>> yml, File jar) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat utc = new SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'");
        utc.setTimeZone(TimeZone.getTimeZone("UTC"));
        sb.append("# Discord2FA v4: per-version API matrix (static only)\n\n");
        sb.append("Generated by `ApiMatrixCheck` (`mvn -B -ntp clean package`, copied here by `tools/check-api-matrix.sh`) on ")
                .append(utc.format(new Date())).append(" from `").append(jar.getName()).append("`.\n");
        sb.append("Do not edit by hand. **Every row is static only**: verified against the API jars with a class-file reader, "
                + "no server was started (spec A1.4 c). Runtime checks on real servers are a later step that needs the owner's go-ahead.\n\n");
        sb.append("Cell values: `present`; `absent-handled` (the plugin detects the absence at enable and degrades as the "
                + "*If absent* column says); `absent-UNHANDLED` (the build fails).\n\n");
        sb.append("## Jars per version\n\n| Version | Jars |\n|---|---|\n");
        for (ApiMatrix.Version v : m.versions) {
            sb.append("| ").append(v.label).append(" | ").append(v.describe()).append(" |\n");
        }
        sb.append("\nPins checked against each spigot-api pom: ")
                .append(pinDrift.isEmpty() ? "no drift." : "DRIFT: " + pinDrift).append("\n\n");

        sb.append("## plugin.yml as each version's PluginDescriptionFile reads it\n\n");
        List<String> keys = new ArrayList<>();
        for (Map<String, String> r : yml.values()) {
            for (String k : r.keySet()) {
                if (!keys.contains(k)) {
                    keys.add(k);
                }
            }
        }
        sb.append("| Field |");
        for (String v : yml.keySet()) {
            sb.append(' ').append(v).append(" |");
        }
        sb.append("\n|---|");
        for (int i = 0; i < yml.size(); i++) {
            sb.append("---|");
        }
        sb.append('\n');
        for (String k : keys) {
            sb.append("| ").append(k).append(" |");
            for (Map<String, String> r : yml.values()) {
                sb.append(' ').append(esc(r.getOrDefault(k, ""))).append(" |");
            }
            sb.append('\n');
        }
        sb.append("\nWhat CraftBukkit does with `api-version` (legacy-material mode when absent on 1.13+, refusing unknown values) "
                + "is server code, not in these jars: **needs a runtime test**.\n\n");

        table(sb, "Capabilities (derived: present when every listed element is present)", m.capabilityRows, m, "Requires");
        table(sb, "Reflective elements (`compat.ReflectiveApi`, the same objects the runtime lookup uses)",
                m.reflectiveRows, m, "Used by");
        table(sb, "Direct references (constant pools and descriptors of every class in the shaded jar)", m.directRows,
                m, "Used by");
        table(sb, "Supertype linkage (server superclass is a non-final class, server interfaces are interfaces, "
                + "no override of a final server method)", m.supertypeRows, m, "Class");
        sb.append("## Server-bundled libraries referenced directly\n\n");
        if (m.bundledRows.isEmpty()) {
            sb.append("None (guava, gson, snakeyaml, commons-lang, json-simple, ebean, joml, fastutil, log4j are never referenced).\n\n");
        } else {
            table(sb, "Bundled-library references (UNHANDLED)", m.bundledRows, m, "Used by");
        }
        sb.append("## Hook plugins (AuthMe, DiscordSRV)\n\nJars: ").append(m.hookJars).append(".\n\n");
        if (m.hookRows.isEmpty()) {
            sb.append("No references yet (hooks not written). The extraction runs on every build and lists them here once "
                    + "`hook/*` uses AuthMe or DiscordSRV types.\n");
        } else {
            sb.append("| Element | Used by | hook jar |\n|---|---|---|\n");
            for (ApiMatrix.Row r : m.hookRows) {
                sb.append("| `").append(esc(r.element)).append("` | ").append(esc(r.usedBy)).append(" | ")
                        .append(r.cells.get("hook jar")).append(" |\n");
            }
        }
        return sb.toString();
    }

    private static void table(StringBuilder sb, String title, List<ApiMatrix.Row> rows, ApiMatrix m, String usedBy) {
        sb.append("## ").append(title).append("\n\n| Element | ").append(usedBy).append(" |");
        for (ApiMatrix.Version v : m.versions) {
            sb.append(' ').append(v.label).append(" |");
        }
        sb.append(" If absent |\n|---|---|");
        for (int i = 0; i < m.versions.size(); i++) {
            sb.append("---|");
        }
        sb.append("---|\n");
        for (ApiMatrix.Row r : rows) {
            sb.append("| `").append(esc(r.element)).append("` | ").append(esc(r.usedBy)).append(" |");
            for (ApiMatrix.Version v : m.versions) {
                sb.append(' ').append(r.cells.get(v.label)).append(" |");
            }
            sb.append(' ').append(esc(r.howAbsent)).append(" |\n");
        }
        sb.append('\n');
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("|", "\\|").replace("\n", " ");
    }
}
