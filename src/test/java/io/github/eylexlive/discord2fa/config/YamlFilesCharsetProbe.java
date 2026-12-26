package io.github.eylexlive.discord2fa.config;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.nio.charset.Charset;

/**
 * Child-JVM probe for {@link YamlFilesTest}: run with {@code -Dfile.encoding=windows-1254} against the spigot-api
 * 1.8.8 of the test classpath. Prints {@code key=value} lines: the default charset, how many string values of the
 * given YAML file {@code YamlConfiguration.loadConfiguration(File)} decodes differently from {@link YamlFiles#load},
 * whether the helper and the unsafe loader keep the Turkish dotless i of {@code challenge.countdown}, and whether
 * {@link YamlFiles#save} + {@link YamlFiles#load} round-trips under this charset.
 */
public final class YamlFilesCharsetProbe {

    private YamlFilesCharsetProbe() {
    }

    public static void main(String[] args) throws Exception {
        File in = new File(args[0]);
        File out = new File(args[1]);
        YamlConfiguration safe = YamlFiles.load(in);
        YamlConfiguration unsafe = YamlConfiguration.loadConfiguration(in);
        int total = 0;
        int differ = 0;
        for (String key : safe.getKeys(true)) {
            if (safe.isString(key)) {
                total++;
                if (!safe.getString(key).equals(unsafe.getString(key))) {
                    differ++;
                }
            }
        }
        String dotless = "ı";
        YamlFiles.save(safe, out);
        YamlConfiguration back = YamlFiles.load(out);
        boolean roundtrip = true;
        for (String key : safe.getKeys(true)) {
            if (safe.isString(key) && !safe.getString(key).equals(back.getString(key))) {
                roundtrip = false;
            }
        }
        System.out.println("default=" + Charset.defaultCharset().name());
        System.out.println("total=" + total);
        System.out.println("differ=" + differ);
        System.out.println("helperDotless=" + safe.getString("challenge.countdown", "").contains(dotless));
        System.out.println("unsafeDotless=" + unsafe.getString("challenge.countdown", "").contains(dotless));
        System.out.println("roundtrip=" + roundtrip);
    }
}
