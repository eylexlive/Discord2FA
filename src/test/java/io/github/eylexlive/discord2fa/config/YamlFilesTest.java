package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link YamlFiles}: UTF-8 regardless of the platform charset. The second test runs a child JVM with
 * {@code -Dfile.encoding=windows-1254} against the spigot-api 1.8.8 of the test classpath and shows both the hazard
 * (1.8.8 {@code loadConfiguration(File)} garbles messages_tr.yml) and that the helper is immune.
 */
class YamlFilesTest {

    private static final String DOTLESS_I = "ı";

    private static byte[] bundled(String name) throws Exception {
        try (InputStream in = YamlFilesTest.class.getClassLoader().getResourceAsStream(name)) {
            return Java8.readAllBytes(in);
        }
    }

    @Test
    void readsUtf8AndDropsBom(@TempDir Path dir) throws Exception {
        byte[] tr = bundled("fixtures/messages_tr.yml");
        File f = dir.resolve("messages_tr.yml").toFile();
        byte[] withBom = new byte[tr.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(tr, 0, withBom, 3, tr.length);
        Files.write(f.toPath(), withBom);
        YamlConfiguration y = YamlFiles.load(f);
        assertTrue(y.getString("challenge.countdown").contains(DOTLESS_I), y.getString("challenge.countdown"));
        assertEquals(y.getString("challenge.countdown"),
                YamlFiles.load(new ByteArrayInputStream(tr)).getString("challenge.countdown"));
    }

    @Test
    void saveIsUtf8AndAtomic(@TempDir Path dir) throws Exception {
        YamlConfiguration y = YamlFiles.load(new ByteArrayInputStream(bundled("fixtures/messages_tr.yml")));
        File out = dir.resolve("sub/out.yml").toFile();
        YamlFiles.save(y, out);
        YamlConfiguration back = YamlFiles.load(out);
        for (String key : y.getKeys(true)) {
            if (y.isString(key)) {
                assertEquals(y.getString(key), back.getString(key), key);
            }
        }
        File[] left = out.getParentFile().listFiles((d, n) -> n.endsWith(".tmp"));
        assertEquals(0, left == null ? 0 : left.length, "temp file left behind");
        if (Files.getFileStore(out.toPath()).supportsFileAttributeView("posix")) {
            // same permissions as any file the process creates (umask), not the 0600 of Files.createTempFile
            Path plain = dir.resolve("sub/plain.yml");
            Files.write(plain, new byte[0]);
            assertEquals(Files.getPosixFilePermissions(plain), Files.getPosixFilePermissions(out.toPath()));
        }
    }

    @Test
    void platformCharsetDoesNotAffectTheHelper(@TempDir Path dir) throws Exception {
        File tr = dir.resolve("messages_tr.yml").toFile();
        Files.write(tr.toPath(), bundled("fixtures/messages_tr.yml"));
        String java = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath();
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.add("-Dfile.encoding=windows-1254");
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add(YamlFilesCharsetProbe.class.getName());
        cmd.add(tr.getPath());
        cmd.add(dir.resolve("saved.yml").toString());
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        Map<String, String> r = new HashMap<>();
        StringBuilder all = new StringBuilder();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                all.append(line).append('\n');
                int eq = line.indexOf('=');
                if (eq > 0) {
                    r.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        }
        assertTrue(p.waitFor(60, TimeUnit.SECONDS), "probe timed out");
        assertEquals(0, p.exitValue(), all.toString());
        assumeTrue("windows-1254".equals(r.get("default")),
                "this JVM ignores -Dfile.encoding=windows-1254; cannot reproduce: " + all);
        assertTrue(Integer.parseInt(r.get("differ")) > 0,
                "1.8.8 loadConfiguration(File) should garble non-ASCII under windows-1254 (hazard reproduced): " + all);
        assertEquals("false", r.get("unsafeDotless"), all.toString());
        assertEquals("true", r.get("helperDotless"), all.toString());
        assertEquals("true", r.get("roundtrip"), all.toString());
        System.out.println("[YamlFilesTest] child JVM windows-1254: " + all.toString().replace('\n', ' '));
    }
}
