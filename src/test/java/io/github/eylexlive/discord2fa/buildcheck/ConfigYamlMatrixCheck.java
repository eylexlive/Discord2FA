package io.github.eylexlive.discord2fa.buildcheck;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Build check (spec A4 item 3, "document the per-version limits"): the bundled config.yml and the migration of the
 * real Discord2FA 3.5 default config.yml, run with the YAML implementation of EVERY matrix version (its own
 * spigot-api, SnakeYAML and Guava from {@code target/api-matrix}, in a child JVM through
 * {@code config.ConfigYamlProbe}). For each version: the bundled file parses, the v3 file keeps every byte and only
 * gets keys appended, a second start writes nothing, and every parsed value, the Settings and every message text are
 * identical to the 1.8.8 run. Writes {@code target/build-checks/config-yaml-matrix.txt}.
 */
class ConfigYamlMatrixCheck {

    @Test
    void configYmlBehavesTheSameOnEveryMatrixVersion() throws Exception {
        File matrixDir = new File(System.getProperty("buildcheck.matrixDir", "target/api-matrix"));
        File out = new File(ShadedJarCheck.outputDir(), "config-yaml-matrix.txt");
        String[] versions = {"1.8.8", "1.12.2", "1.16.5", "1.20.4", "1.21.11", "26.3"};
        String commonsLang = null;
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (new File(entry).getName().startsWith("commons-lang-")) {
                commonsLang = entry; // spigot-api up to 1.16.5 uses commons-lang's Validate; not in the matrix dirs
            }
        }
        assertTrue(commonsLang != null, "commons-lang on the test classpath");
        Map<String, List<String>> results = new LinkedHashMap<>();
        StringBuilder report = new StringBuilder("config.yml / ConfigMigrator per matrix version (ConfigYamlMatrixCheck)\n");
        for (String v : versions) {
            File vdir = new File(matrixDir, v);
            File[] jars = vdir.listFiles((d, n) -> n.endsWith(".jar"));
            assertTrue(jars != null && jars.length > 0, "matrix jars of " + v + " in " + vdir);
            Arrays.sort(jars);
            List<String> cp = new ArrayList<>();
            cp.add(new File("target/classes").getAbsolutePath());
            cp.add(new File("target/test-classes").getAbsolutePath());
            for (File j : jars) {
                cp.add(j.getAbsolutePath());
            }
            cp.add(commonsLang);
            File work = Files.createTempDirectory(ShadedJarCheck.outputDir().toPath(), "config-yaml-" + v + "-").toFile();
            List<String> cmd = new ArrayList<>();
            cmd.add(new File(new File(System.getProperty("java.home"), "bin"), "java").getPath());
            cmd.add("-cp");
            cmd.add(String.join(File.pathSeparator, cp));
            cmd.add("io.github.eylexlive.discord2fa.config.ConfigYamlProbe");
            cmd.add(work.getPath());
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            List<String> lines = new ArrayList<>();
            StringBuilder all = new StringBuilder();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    all.append(line).append('\n');
                    if (line.startsWith("OUT ")) {
                        lines.add(line.substring(4));
                    }
                }
            }
            assertTrue(p.waitFor(120, TimeUnit.SECONDS), v + ": probe timed out");
            assertEquals(0, p.exitValue(), v + ":\n" + all);
            assertTrue(lines.contains("result=KEYS_ADDED"), v + ":\n" + all);
            assertTrue(lines.contains("prefix=true"), v + ": the v3 bytes must stay in front\n" + all);
            assertTrue(lines.contains("second=UNCHANGED") && lines.contains("unchanged=true"), v + ":\n" + all);
            // one warning: the v3 default rights-reached-console-command uses %player% (A4 fix pass H2)
            assertTrue(lines.contains("warnings=1") && all.toString().contains("uses %player%"),
                    v + ": exactly the %player% warning expected\n" + all);
            results.put(v, lines);
            report.append(v).append(": ").append(lines.size()).append(" values, result=KEYS_ADDED, v3 bytes kept,"
                    + " second start unchanged\n");
        }
        List<String> base = results.get("1.8.8");
        for (Map.Entry<String, List<String>> e : results.entrySet()) {
            List<String> missing = new ArrayList<>(base);
            missing.removeAll(e.getValue());
            List<String> extra = new ArrayList<>(e.getValue());
            extra.removeAll(base);
            assertTrue(missing.isEmpty() && extra.isEmpty(), e.getKey() + " differs from 1.8.8: missing "
                    + missing + ", extra " + extra);
        }
        report.append("every version: identical parsed values, Settings and message texts to 1.8.8\n");
        Files.write(out.toPath(), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("[build-checks] " + report.toString().trim().replace('\n', ' '));
    }
}
