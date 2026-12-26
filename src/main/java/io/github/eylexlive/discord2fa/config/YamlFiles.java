package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/**
 * Charset-safe YAML I/O for every package (package P after the independent verification of 22 Nov 2026). Every
 * YAML file the plugin reads or writes (config.yml, data.yml, the v3 database.yml) goes through
 * this class; {@code buildcheck/PluginClassesTest} fails the build on the unsafe Bukkit methods.
 *
 * <h2>Why</h2>
 * On 1.8.8, {@code FileConfiguration.load(File)} (and so {@code YamlConfiguration.loadConfiguration(File)},
 * {@code JavaPlugin#getConfig}/{@code reloadConfig}) decodes with {@code Charset.defaultCharset()} unless the
 * platform charset is UTF-8 or US-ASCII (javap of spigot-api 1.8.8: {@code UTF8_OVERRIDE} static flag); 1.12.2 and
 * later decode UTF-8 unconditionally. On a Windows server with {@code windows-1254} the bundled Turkish texts
 * (UTF-8) are garbled ({@code ı} → {@code Ä±}). {@code loadConfiguration(InputStream)} and {@code load(InputStream)}
 * exist only on 1.8.8 (absent from 1.12.2 to 26.3, so the API matrix would fail the build anyway).
 *
 * <h2>Rules</h2>
 * <ul>
 *   <li>Read: {@link #load(File)} / {@link #load(InputStream)} (UTF-8 bytes → {@code loadFromString}; a leading
 *       BOM is dropped). Text-level work (comment-preserving merges): {@link #readText}.</li>
 *   <li>Write: {@link #save(FileConfiguration, File)} ({@code saveToString} → UTF-8 bytes, temp file + atomic move)
 *       or {@link #writeText}. Never {@code save(File)} / {@code JavaPlugin#saveConfig}.
 *       Note: on 1.8.8 with a non-UTF platform charset {@code saveToString} escapes non-ASCII characters as backslash-u escapes
 *       (valid YAML, read back correctly, but no longer human-readable); copying the bundled file as bytes
 *       ({@code plugin.saveResource}) keeps it readable.</li>
 *   <li>Comments: {@code saveToString} keeps only the header on 1.8.8–1.16.5 ({@code parseComments} and
 *       {@code getComments} are absent there, present from 1.20.4 in the matrix; javap). See
 *       {@code ConfigMigrator} for the merge rule.</li>
 * </ul>
 * Only 1.8 API is used ({@code loadFromString}, {@code saveToString}: present on every matrix version). Thread-safe
 * (no state); callers keep Bukkit's own threading rules for the configuration objects.
 */
public final class YamlFiles {

    private YamlFiles() {
    }

    /**
     * @param file YAML file (UTF-8)
     * @return parsed configuration
     * @throws IOException                   on read failure
     * @throws InvalidConfigurationException on invalid YAML
     */
    public static YamlConfiguration load(File file) throws IOException, InvalidConfigurationException {
        return parse(readText(file));
    }

    /**
     * Reads the stream fully (does not close it), e.g. {@code plugin.getResource("config.yml")}.
     *
     * @param in UTF-8 YAML
     * @return parsed configuration
     * @throws IOException                   on read failure
     * @throws InvalidConfigurationException on invalid YAML
     */
    public static YamlConfiguration load(InputStream in) throws IOException, InvalidConfigurationException {
        return parse(readText(in));
    }

    /**
     * @param text YAML text
     * @return parsed configuration
     * @throws InvalidConfigurationException on invalid YAML
     */
    public static YamlConfiguration parse(String text) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }

    /**
     * @param file UTF-8 text file
     * @return its text without a leading BOM
     * @throws IOException on read failure
     */
    public static String readText(File file) throws IOException {
        return decode(Files.readAllBytes(file.toPath()));
    }

    /**
     * @param in UTF-8 text (read fully, not closed)
     * @return its text without a leading BOM
     * @throws IOException on read failure
     */
    public static String readText(InputStream in) throws IOException {
        return decode(Java8.readAllBytes(in));
    }

    private static String decode(byte[] bytes) {
        String s = new String(bytes, StandardCharsets.UTF_8);
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    /**
     * Writes {@code config.saveToString()} as UTF-8 (temp file in the same directory, then an atomic replace).
     *
     * @param config configuration
     * @param file   target file
     * @throws IOException on write failure (the target is left as it was)
     */
    public static void save(FileConfiguration config, File file) throws IOException {
        writeText(file, config.saveToString());
    }

    /**
     * Writes UTF-8 text: temp file next to {@code file}, then {@code ATOMIC_MOVE} (plain replace where the file
     * system has no atomic move). The file gets the permissions of any newly created file (umask); permissions of a
     * replaced file are not carried over.
     *
     * @param file target file (parent directories are created)
     * @param text content
     * @throws IOException on write failure (the target is left as it was)
     */
    public static void writeText(File file, String text) throws IOException {
        Path target = file.toPath().toAbsolutePath();
        Path dir = target.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        // not Files.createTempFile: that creates the file owner-only (0600) on POSIX, and the move would carry those
        // permissions over to config.yml / data.yml; a plain create honours the server's umask like any other file
        Path tmp = (dir == null ? target.getFileSystem().getPath(".") : dir)
                .resolve(file.getName() + "." + Long.toHexString(System.nanoTime()) + ".tmp");
        try {
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Replaces an EXISTING file's text and keeps what the owner set on it (A4 fix pass M1): the POSIX permissions,
     * and the owner and group where the file system and the process rights allow. The temp file is created
     * owner-only before anything is written to it, gets the target's permissions, then replaces the target
     * atomically (plain replace where there is no atomic move). The caller resolves symlinks first
     * ({@code toRealPath()}) so the link stays a link and its target is updated.
     *
     * @param target existing regular file
     * @param text   new content (UTF-8)
     * @throws IOException on write failure (the target is left as it was)
     */
    public static void replaceTextKeepingAttributes(File target, String text) throws IOException {
        Path real = target.toPath().toAbsolutePath();
        Path dir = real.getParent();
        Path tmp = (dir == null ? real.getFileSystem().getPath(".") : dir)
                .resolve(target.getName() + "." + Long.toHexString(System.nanoTime()) + ".tmp");
        java.nio.file.attribute.PosixFileAttributeView posix = Files.getFileAttributeView(real,
                java.nio.file.attribute.PosixFileAttributeView.class);
        try {
            if (posix != null) {
                Files.createFile(tmp, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        java.util.EnumSet.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                                java.nio.file.attribute.PosixFilePermission.OWNER_WRITE)));
            } else {
                Files.createFile(tmp);
            }
            Files.write(tmp, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING);
            if (posix != null) {
                java.nio.file.attribute.PosixFileAttributes attrs = posix.readAttributes();
                Files.setPosixFilePermissions(tmp, attrs.permissions());
                java.nio.file.attribute.PosixFileAttributeView tmpView = Files.getFileAttributeView(tmp,
                        java.nio.file.attribute.PosixFileAttributeView.class);
                try {
                    tmpView.setGroup(attrs.group());
                } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
                    // not allowed for this process: the file keeps the process's group
                }
                try {
                    tmpView.setOwner(attrs.owner());
                } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
                    // only root may give a file away: the owner stays the process user (normally the same)
                }
            }
            try {
                Files.move(tmp, real, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, real, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Position of a YAML parser error for log lines (package I). Parser messages can quote file content (for
     * {@code config.yml}: the bot token or the MySQL password), so only the last {@code line L, column C} found in
     * the message is returned, never the message itself.
     *
     * @param error a parser (or I/O) error
     * @return {@code " (line L, column C)"}, or {@code ""} when the message names no position
     */
    public static String errorPosition(Throwable error) {
        String m = error == null ? null : error.getMessage();
        if (m == null) {
            return "";
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("line (\\d+), column (\\d+)").matcher(m);
        String last = null;
        while (matcher.find()) {
            last = "line " + matcher.group(1) + ", column " + matcher.group(2);
        }
        return last == null ? "" : " (" + last + ")";
    }
}
