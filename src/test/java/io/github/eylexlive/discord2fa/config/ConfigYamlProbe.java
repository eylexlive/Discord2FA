package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Child-JVM probe for {@code buildcheck/ConfigYamlMatrixCheck} (spec A4 item 3: "document the per-version limits").
 * Runs on the classpath of ONE matrix version (its spigot-api, SnakeYAML, Guava) plus the plugin's classes, and
 * prints {@code OUT} lines: every leaf of the bundled config.yml as parsed by that version, the migration of the real
 * v3 default config (result, whether the old bytes are still in front, second run), every leaf of the migrated file,
 * the resulting Settings and every message text. The check compares them with the 1.8.8 run.
 */
public final class ConfigYamlProbe {

    private ConfigYamlProbe() {
    }

    private static byte[] resource(String name) throws Exception {
        try (InputStream in = ConfigYamlProbe.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException(name + " not on the classpath");
            }
            return Java8.readAllBytes(in);
        }
    }

    private static void dump(String prefix, YamlConfiguration c) {
        Map<String, Object> sorted = new TreeMap<>(YamlText.leaves(c));
        for (Map.Entry<String, Object> e : sorted.entrySet()) {
            Object v = e.getValue();
            String type = v == null ? "null" : v.getClass().getSimpleName().replace("ArrayList", "List");
            System.out.println("OUT " + prefix + " " + e.getKey() + "=" + type + ":" + v);
        }
    }

    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        Files.createDirectories(dir.toPath());
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        final int[] warnings = {0};
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord r) {
                if (r.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings[0]++;
                    System.out.println("LOG " + r.getLevel() + " " + r.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        String bundled = new String(resource("config.yml"), StandardCharsets.UTF_8);
        dump("bundled", YamlFiles.parse(bundled));

        byte[] v3 = resource("fixtures/v3-config.yml");
        File file = new File(dir, "config.yml");
        Files.write(file.toPath(), v3);
        ConfigMigrator migrator = new ConfigMigrator(dir, logger);
        ConfigMigrator.Result first = migrator.run(() -> ConfigYamlProbe.class.getClassLoader()
                .getResourceAsStream("config.yml"));
        byte[] after = Files.readAllBytes(file.toPath());
        boolean prefix = after.length >= v3.length;
        for (int i = 0; prefix && i < v3.length; i++) {
            prefix = after[i] == v3[i];
        }
        System.out.println("OUT result=" + first);
        System.out.println("OUT prefix=" + prefix);
        dump("migrated", YamlFiles.parse(new String(after, StandardCharsets.UTF_8)));
        ConfigMigrator.Result second = migrator.run(() -> ConfigYamlProbe.class.getClassLoader()
                .getResourceAsStream("config.yml"));
        System.out.println("OUT second=" + second);
        System.out.println("OUT unchanged=" + java.util.Arrays.equals(after, Files.readAllBytes(file.toPath())));
        System.out.println("OUT settings=" + Settings.load(YamlFiles.load(file), logger));
        Messages m = MessagesLoader.load(dir, name -> ConfigYamlProbe.class.getClassLoader().getResourceAsStream(name),
                logger, false);
        for (String key : new TreeMap<String, String>(toMap(m)).keySet()) {
            System.out.println("OUT msg " + key + "=" + m.raw(key));
        }
        System.out.println("OUT warnings=" + warnings[0]);
    }

    private static Map<String, String> toMap(Messages m) {
        Map<String, String> out = new TreeMap<>();
        for (String key : MessageKeys.ALL) {
            out.put(key, m.raw(key));
        }
        return out;
    }
}
