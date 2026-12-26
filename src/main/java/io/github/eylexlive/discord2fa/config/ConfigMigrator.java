package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Prepares {@code config.yml} before {@link Settings#load} and {@link Messages#load} read it (spec amendment A4
 * item 6). It is the only code that writes {@code config.yml}, and it only ever ADDS keys.
 *
 * <p>Contract:
 * <ul>
 *   <li>No {@code config.yml}: the bundled default is written byte for byte; result {@link Result#CREATED}.</li>
 *   <li>Otherwise (a Discord2FA 3.5 file, a v4 file, untouched or customised): every key of the bundled default that
 *       the file lacks is added, as text, with the comment lines directly above it in the bundled file. A key whose
 *       old spelling is present ({@link ConfigKeys#ALIASES}, e.g. {@code code-lenght} for {@code code-length})
 *       counts as present, and so does a key that is in the file without a value ({@code kick-message:},
 *       {@code password:}): it stays as the owner wrote it; in memory an empty text falls back to the default text,
 *       an empty {@code mysql.password} is an empty password (A4 fix pass M3). Result {@link Result#KEYS_ADDED}. If
 *       nothing is missing the file is not written at all: {@link Result#UNCHANGED}.</li>
 *   <li>Never: a backup copy, a conversion, a renamed / reordered / removed key, a changed value, a lost comment.
 *       Every byte of the existing file stays where it was (a byte order mark, CRLF or mixed line ends and a missing
 *       final newline included); new keys of the Discord2FA 3 layout's top level are appended at the end of the
 *       file, a key missing inside an existing section is inserted at the end of that section. The write keeps the
 *       file's POSIX permissions (and owner/group where allowed), goes through a symlink to its target, and a file
 *       (or folder) that is not writable is left alone with one warning (A4 fix pass M1).</li>
 *   <li>An unparsable file is left alone (warning with line and column only, the parser message may quote the
 *       token); every setting then uses its default.</li>
 * </ul>
 * The one-time Discord2FA 3 data import ({@code database.yml} / v3 MySQL tables → v4 storage) is
 * {@code storage.LegacyImporter}, started by Integration after storage is open.
 * Runs on the server thread during {@code onEnable} and reload (small local file I/O is acceptable there).
 *
 * <h2>Comments per server version (why the file is edited as text)</h2>
 * Bukkit's {@code YamlConfiguration.saveToString()} keeps only the header comment block on 1.8.8, 1.12.2 and 1.16.5:
 * {@code parseComments} / {@code getComments} are absent there (javap of the matrix jars, {@code YamlFiles} class
 * doc and P.md; the independent verification measured the old v4 config.yml going from 56 comment lines to 9). They
 * are present from 1.20.4 in the matrix, where a re-save keeps most comments but still re-formats the file
 * (quoting, indentation, the folded multi-line v3 texts). v3's own {@code Config.copyDefaults} re-saved through the
 * YAML API, so on old servers it lost every comment and re-wrapped the texts. This class never re-saves through the
 * YAML API: it splices text into the original string and re-parses the result only to verify it (every value that
 * was there must read back unchanged, every added key must read back with its default), so the outcome is the same
 * on every version. Verified on the 1.8.8 API (the unit-test classpath) by {@code ConfigMigratorTest}; the other
 * matrix versions use the same SnakeYAML-based parse for the check only (not run in tests).
 */
public final class ConfigMigrator {

    /** What {@link #run} did. */
    public enum Result {
        CREATED, KEYS_ADDED, UNCHANGED
    }

    private static final String BOM = "﻿";

    private final File dataFolder;
    private final Logger logger;

    /**
     * @param dataFolder plugin data folder (contains {@code config.yml})
     * @param logger     plugin logger
     */
    public ConfigMigrator(File dataFolder, Logger logger) {
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * @param bundledDefault opens the bundled {@code config.yml} ({@code plugin.getResource("config.yml")})
     * @return what was done
     * @throws UncheckedIOException if the file cannot be read or written
     */
    public Result run(Supplier<InputStream> bundledDefault) {
        Objects.requireNonNull(bundledDefault, "bundledDefault");
        File file = new File(dataFolder, "config.yml");
        byte[] bundledBytes = readBundled(bundledDefault);
        String bundledText = decode(bundledBytes);
        YamlConfiguration bundled;
        try {
            bundled = YamlFiles.parse(bundledText);
        } catch (InvalidConfigurationException e) {
            throw new IllegalStateException("the bundled config.yml is not valid YAML" + MessagesLoader.where(e));
        }
        if (!file.exists()) {
            try {
                MessagesLoader.writeNew(file, bundledBytes);
            } catch (IOException e) {
                throw new UncheckedIOException("config.yml could not be created in " + dataFolder, e);
            }
            logger.info("config.yml created. Put your bot token into bot-token.");
            return Result.CREATED;
        }
        byte[] rawBytes;
        try {
            rawBytes = Files.readAllBytes(file.toPath());
        } catch (IOException e) {
            throw new UncheckedIOException("config.yml could not be read", e);
        }
        String raw = new String(rawBytes, StandardCharsets.UTF_8);
        if (!java.util.Arrays.equals(raw.getBytes(StandardCharsets.UTF_8), rawBytes)) {
            // not UTF-8 (e.g. saved in windows-1254 by an editor): writing it back would replace the owner's
            // characters, so nothing is written; the texts that cannot be decoded show as replacement characters
            logger.warning("config.yml is not saved as UTF-8; it was not changed and missing keys were not added"
                    + " (their defaults are used). Save it as UTF-8 to let Discord2FA add the new keys.");
            return Result.UNCHANGED;
        }
        boolean bom = raw.startsWith(BOM);
        String userText = bom ? raw.substring(1) : raw;
        YamlConfiguration user;
        try {
            user = YamlFiles.parse(userText);
        } catch (InvalidConfigurationException e) {
            logger.warning("config.yml is not valid YAML" + MessagesLoader.where(e) + "; it was not changed. Fix it"
                    + " (or delete it to get a fresh one); until then the defaults are used.");
            return Result.UNCHANGED;
        }
        YamlText.Merge merge = YamlText.insertMissing(userText, user, bundledText, bundled, ConfigKeys.ALIASES);
        for (String skipped : merge.skipped) {
            logger.warning("config.yml: " + skipped + " cannot be added because a value stands where a section is"
                    + " expected; its default is used.");
        }
        if (merge.inserted.isEmpty()) {
            return Result.UNCHANGED;
        }
        Map<String, Object> expected = new LinkedHashMap<>();
        Map<String, Object> bundledLeaves = YamlText.leaves(bundled);
        for (String top : merge.inserted) {
            for (Map.Entry<String, Object> e : bundledLeaves.entrySet()) {
                if (e.getKey().equals(top) || e.getKey().startsWith(top + ".")) {
                    expected.put(e.getKey(), e.getValue());
                }
            }
        }
        String problem;
        try {
            problem = YamlText.verify(YamlText.leaves(user), YamlFiles.parse(merge.text), expected);
        } catch (InvalidConfigurationException e) {
            problem = "the result does not parse" + MessagesLoader.where(e);
        }
        if (problem != null) {
            logger.warning("config.yml: missing keys could not be added automatically (" + problem + "); the file was"
                    + " not changed and the defaults are used for: " + String.join(", ", expected.keySet()));
            return Result.UNCHANGED;
        }
        // A4 fix pass M1: write through a symlink (the link stays, its target is updated), keep the permissions and
        // owner of the existing file, and leave a file the owner made read-only alone
        java.nio.file.Path real;
        try {
            real = file.toPath().toRealPath();
        } catch (IOException e) {
            real = file.toPath().toAbsolutePath();
        }
        java.nio.file.Path parent = real.getParent();
        if (!Files.isWritable(real) || (parent != null && !Files.isWritable(parent))) {
            logger.warning("config.yml is not writable, so the " + expected.size() + " new key(s) were not added to it"
                    + " (their defaults are used): " + String.join(", ", merge.inserted));
            return Result.UNCHANGED;
        }
        try {
            YamlFiles.replaceTextKeepingAttributes(real.toFile(), bom ? BOM + merge.text : merge.text);
        } catch (IOException e) {
            throw new UncheckedIOException("config.yml could not be updated", e);
        }
        logger.info("config.yml: added " + expected.size() + " missing key(s) with their defaults (nothing else in"
                + " the file was changed): " + String.join(", ", merge.inserted));
        return Result.KEYS_ADDED;
    }

    private static String decode(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        return s.startsWith(BOM) ? s.substring(1) : s;
    }

    private static byte[] readBundled(Supplier<InputStream> bundledDefault) {
        try (InputStream in = bundledDefault.get()) {
            if (in == null) {
                throw new UncheckedIOException(new IOException("the bundled config.yml is missing from the jar"));
            }
            return Java8.readAllBytes(in);
        } catch (IOException e) {
            throw new UncheckedIOException("the bundled config.yml could not be read", e);
        }
    }
}
