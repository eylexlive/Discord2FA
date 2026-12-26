package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ConfigMigrator} (spec A4 item 6): first run, the real Discord2FA 3.5 default config.yml (byte for byte the
 * same afterwards, plus appended keys), customised files, the {@code code-lenght} alias, no write when nothing is
 * missing, BOM/CRLF, invalid YAML. Runs on the spigot-api 1.8.8 of the test classpath (the oldest supported API).
 */
class ConfigMigratorTest {

    private static final String TOKEN = "MTIzNDU2Nzg5MDEyMzQ1Njc4.GhIjKl.very-secret-token-value_123";

    private static Supplier<InputStream> bundled() {
        return () -> MessagesLoadTest.RESOURCES.apply("config.yml");
    }

    private static byte[] v3Bytes() throws Exception {
        return MessagesLoadTest.bundled("fixtures/v3-config.yml");
    }

    private static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    private static Settings settingsOf(Path dir, LogCapture log) throws Exception {
        return Settings.load(YamlFiles.load(dir.resolve("config.yml").toFile()), log.logger);
    }

    private static ConfigMigrator.Result run(Path dir, LogCapture log) {
        return new ConfigMigrator(dir.toFile(), log.logger).run(bundled());
    }

    private static void startsWith(byte[] prefix, byte[] all) {
        assertTrue(all.length >= prefix.length, "file got shorter");
        for (int i = 0; i < prefix.length; i++) {
            if (prefix[i] != all[i]) {
                throw new AssertionError("byte " + i + " of the original file changed");
            }
        }
    }

    @Test
    void firstRunWritesTheBundledFile(@TempDir Path dir) throws Exception {
        LogCapture log = new LogCapture("c");
        assertEquals(ConfigMigrator.Result.CREATED, run(dir, log));
        assertArrayEquals(MessagesLoadTest.bundled("config.yml"), Files.readAllBytes(dir.resolve("config.yml")));
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, log));
        assertEquals(Java8.listOf(), log.warnings());
    }

    /** A4 item 6: the real v3 default config loads unchanged; only the new keys are appended at the end. */
    @Test
    void realV3DefaultConfigIsKeptByteForByteAndOnlyGetsTheNewKeys(@TempDir Path dir) throws Exception {
        byte[] v3 = v3Bytes();
        Files.write(dir.resolve("config.yml"), v3);
        LogCapture log = new LogCapture("c");
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, log));
        byte[] after = Files.readAllBytes(dir.resolve("config.yml"));
        startsWith(v3, after);
        assertEquals(1, dir.toFile().list().length, "no backup, no other file: " + String.join(",", dir.toFile().list()));
        assertEquals(Java8.listOf(), log.warnings(), log.text());

        // what was appended is exactly the set of new top-level keys (the alias code-lenght → code-length is not)
        YamlConfiguration legacy = YamlFiles.parse(new String(v3, StandardCharsets.UTF_8));
        YamlConfiguration now = YamlFiles.parse(new String(after, StandardCharsets.UTF_8));
        YamlConfiguration def = YamlFiles.parse(MessagesLoadTest.bundledText("config.yml"));
        Set<String> appended = new LinkedHashSet<>(now.getKeys(false));
        appended.removeAll(legacy.getKeys(false));
        Set<String> expected = new LinkedHashSet<>(def.getKeys(false));
        expected.removeAll(legacy.getKeys(false));
        expected.remove(ConfigKeys.CODE_LENGTH);
        assertEquals(expected, appended);
        assertFalse(now.contains(ConfigKeys.CODE_LENGTH), "code-length is not added next to code-lenght");
        assertTrue(now.contains(ConfigKeys.LOGINSECURITY_SUPPORT), "the owner's keys are never removed");
        for (String key : YamlText.leaves(legacy).keySet()) {
            assertEquals(legacy.get(key), now.get(key), key);
        }
        String text = read(dir.resolve("config.yml"));
        assertTrue(text.substring(v3.length).startsWith("\n\n# ----"), "appended after a blank line, with the banner");
        assertTrue(text.endsWith("\n"));

        // second start: nothing missing, nothing written
        FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L);
        Files.setLastModifiedTime(dir.resolve("config.yml"), old);
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, new LogCapture("c")));
        assertArrayEquals(after, Files.readAllBytes(dir.resolve("config.yml")));
        assertEquals(old, Files.getLastModifiedTime(dir.resolve("config.yml")), "not even rewritten");
    }

    /** A4 item 5: an untouched v3 file behaves as its owner configured it (with the documented security rules). */
    @Test
    void untouchedV3FileBehavesAsConfigured(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("config.yml"), v3Bytes());
        run(dir, new LogCapture("c"));
        LogCapture log = new LogCapture("s");
        Settings s = settingsOf(dir, log);
        assertFalse(s.bot().tokenConfigured(), "'Your token here.' is no token");
        assertEquals(60, s.verification().timeoutSeconds());
        assertEquals(5, s.verification().maxAttempts());
        assertEquals(Java8.listOf("tempban %player% 20m 2FA Failed"), s.verification().onFailCommands(),
                "the owner's rights-reached-console-command is honoured");
        assertEquals(6, s.codeLength(), "read from code-lenght");
        assertEquals(Settings.CodeType.NUMERIC, s.codeType());
        assertTrue(s.generateNewCodeAlways());
        assertTrue(s.trustedIp().enabled());
        assertTrue(s.authMeHook());
        assertFalse(s.linking().selfService());
        assertEquals(Settings.StorageType.YAML, s.storage().type());
        assertEquals("1234", s.storage().mysql().password());
        assertEquals(Java8.listOf(), s.notifications().adminIds(), "the v3 example id is ignored");
        assertEquals(Java8.listOf("auth"), s.allowedCommands());
        assertEquals(Java8.listOf("STONE"), s.whitelists().breakBlocks(), "the owner's whitelists are honoured");
        assertEquals(Java8.listOf("Hello"), s.whitelists().chatWords());
        assertEquals(Java8.listOf("ANVIL"), s.whitelists().inventoryTypes());
        assertEquals(Settings.Mode.BOTH, s.verification().mode(), "appended default");
        assertEquals("PLAYING", s.bot().activityType(), "v3 DEFAULT");
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.warnings().get(0).contains("rights-reached-console-command uses %player%"),
                "H2: the v3 default command is honoured but the owner is warned once: " + log.text());
        assertTrue(log.text().contains(ConfigKeys.V3_DEFAULT_ADMIN_ID), "one info line about the example id");
    }

    /** A4.1: the v3 spelling is read; the appended keys never shadow it; the new key wins when both are present. */
    @Test
    void codeLenghtAliasIsNeverShadowedAndTheNewKeyWins(@TempDir Path dir) throws Exception {
        String v3 = new String(v3Bytes(), StandardCharsets.UTF_8).replace("code-lenght: 6", "code-lenght: 8");
        Files.write(dir.resolve("config.yml"), v3.getBytes(StandardCharsets.UTF_8));
        run(dir, new LogCapture("c"));
        assertFalse(YamlFiles.load(dir.resolve("config.yml").toFile()).contains(ConfigKeys.CODE_LENGTH));
        assertEquals(8, settingsOf(dir, new LogCapture("s")).codeLength());

        String both = read(dir.resolve("config.yml")).replace("code-lenght: 8", "code-lenght: 8\ncode-length: 5");
        Files.write(dir.resolve("config.yml"), both.getBytes(StandardCharsets.UTF_8));
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, new LogCapture("c")));
        assertEquals(5, settingsOf(dir, new LogCapture("s")).codeLength(), "code-length wins");
        assertTrue(read(dir.resolve("config.yml")).contains("code-lenght: 8"), "the old key is never deleted");
    }

    @Test
    void customisedV3FileKeepsEveryValueAndComment(@TempDir Path dir) throws Exception {
        String v3 = new String(v3Bytes(), StandardCharsets.UTF_8)
                .replace("bot-token: Your token here.", "# my bot\nbot-token: '" + TOKEN + "' # secret")
                .replace("  password: 1234", "  password: 'hunter2-password'")
                .replace("auth-countdown: 60", "auth-countdown: 90")
                .replace("    - 324289979188510730", "    - 324289979188510730\n    - '123456789012345678'")
                .replace("code-type: NUMERIC", "code-type: ALPHABETIC");
        Files.write(dir.resolve("config.yml"), v3.getBytes(StandardCharsets.UTF_8));
        LogCapture log = new LogCapture("c");
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, log));
        String after = read(dir.resolve("config.yml"));
        assertTrue(after.startsWith(v3));
        LogCapture slog = new LogCapture("s");
        Settings s = settingsOf(dir, slog);
        assertEquals(TOKEN, s.bot().token());
        assertEquals("hunter2-password", s.storage().mysql().password());
        assertEquals(90, s.verification().timeoutSeconds());
        assertEquals(Java8.listOf("123456789012345678"), s.notifications().adminIds());
        assertEquals(Settings.CodeType.ALPHABETIC, s.codeType());
        for (String text : new String[] {log.text(), slog.text()}) {
            assertFalse(text.contains("very-secret-token-value"), text);
            assertFalse(text.contains("hunter2"), text);
        }
    }

    @Test
    void nothingMissingMeansNothingWritten(@TempDir Path dir) throws Exception {
        String custom = MessagesLoadTest.bundledText("config.yml").replace("server-name: 'My Minecraft Server'",
                "server-name: 'Mine'   # my own comment").replace("auth-countdown: 60", "auth-countdown: 120");
        Files.write(dir.resolve("config.yml"), custom.getBytes(StandardCharsets.UTF_8));
        FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L);
        Files.setLastModifiedTime(dir.resolve("config.yml"), old);
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, new LogCapture("c")));
        assertEquals(custom, read(dir.resolve("config.yml")));
        assertEquals(old, Files.getLastModifiedTime(dir.resolve("config.yml")));
    }

    @Test
    void keyMissingInsideASectionIsInsertedThereAndNothingElseMoves(@TempDir Path dir) throws Exception {
        String bundledText = MessagesLoadTest.bundledText("config.yml");
        String kick = "  kick-message: '&cYou are kicked from the server because &fauth countdown time &cis reached!"
                + " &cLeft rights&8:&f %rights%'\n";
        assertTrue(bundledText.contains(kick), "fixture");
        String user = bundledText.replace(kick, "").replace("  denied: true\n", "");
        Files.write(dir.resolve("config.yml"), user.getBytes(StandardCharsets.UTF_8));
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, new LogCapture("c")));
        String after = read(dir.resolve("config.yml"));
        YamlConfiguration y = YamlFiles.parse(after);
        assertEquals(YamlText.leaves(YamlFiles.parse(bundledText)).keySet(), YamlText.leaves(y).keySet());
        assertTrue(after.indexOf("kick-message:") > after.indexOf("event-messages:")
                && after.indexOf("kick-message:") < after.indexOf("# ----"), "at the end of messages:");
        // every original line is still there, in order
        int from = 0;
        for (String line : user.split("\n")) {
            int at = after.indexOf(line + "\n", from);
            assertTrue(at >= 0, "line moved or lost: " + line);
            from = at + line.length();
        }
    }

    @Test
    void invalidYamlIsNotTouchedAndNotQuoted(@TempDir Path dir) throws Exception {
        byte[] broken = ("bot-token: '" + TOKEN + "'\nmessages: [unclosed\n").getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("config.yml"), broken);
        LogCapture log = new LogCapture("c");
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, log));
        assertArrayEquals(broken, Files.readAllBytes(dir.resolve("config.yml")));
        assertEquals(1, log.warnings().size(), log.text());
        assertFalse(log.text().contains("very-secret"), log.text());
    }

    @Test
    void missingBundledResourceFailsLoudly(@TempDir Path dir) {
        try {
            new ConfigMigrator(dir.toFile(), new LogCapture("c").logger).run(() -> null);
            throw new AssertionError("expected a failure");
        } catch (java.io.UncheckedIOException expected) {
            assertFalse(new File(dir.toFile(), "config.yml").exists());
        }
    }

    /** Windows editors: a byte order mark and CRLF line ends stay as they are; appended lines use CRLF too. */
    @Test
    void bomAndCrlfAreKept(@TempDir Path dir) throws Exception {
        String crlf = new String(v3Bytes(), StandardCharsets.UTF_8).replace("\n", "\r\n");
        byte[] original = ("﻿" + crlf).getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("config.yml"), original);
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, new LogCapture("c")));
        byte[] after = Files.readAllBytes(dir.resolve("config.yml"));
        startsWith(original, after);
        String text = new String(after, StandardCharsets.UTF_8);
        assertFalse(text.replace("\r\n", "").contains("\n"), "only CRLF line ends");
        assertTrue(text.contains("\r\nserver-name: 'My Minecraft Server'\r\n"));
        assertEquals(6, settingsOf(dir, new LogCapture("s")).codeLength());
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, new LogCapture("c")));
    }

    /** The appended block keeps every comment of the bundled default (the owner gets the explanations). */
    @Test
    void appendedBlockCarriesTheBundledComments(@TempDir Path dir) throws Exception {
        Files.write(dir.resolve("config.yml"), v3Bytes());
        run(dir, new LogCapture("c"));
        String after = read(dir.resolve("config.yml"));
        Set<String> bundledComments = new HashSet<>();
        String bundled = MessagesLoadTest.bundledText("config.yml");
        // the comments of the appended block (comments inside the v3 part exist only in a fresh default file)
        for (String l : bundled.substring(bundled.indexOf("\n# ----")).split("\n")) {
            if (l.trim().startsWith("#")) {
                bundledComments.add(l);
            }
        }
        Set<String> afterComments = new HashSet<>();
        for (String l : after.split("\n")) {
            if (l.trim().startsWith("#")) {
                afterComments.add(l);
            }
        }
        assertEquals(bundledComments, afterComments);
        assertTrue(after.contains("canceled-events.*.cancel: false is NOT honoured"), "security note");
    }

    /** A file in a legacy charset is never rewritten (its non-UTF-8 bytes would be lost). */
    @Test
    void nonUtf8FileIsNotRewritten(@TempDir Path dir) throws Exception {
        byte[] v3 = v3Bytes();
        String marker = "Automatic verification successful!";
        int at = new String(v3, StandardCharsets.ISO_8859_1).indexOf(marker);
        byte[] legacy = v3.clone();
        legacy[at] = (byte) 0xFD; // windows-1254 dotless i: not valid UTF-8 on its own
        Files.write(dir.resolve("config.yml"), legacy);
        LogCapture log = new LogCapture("c");
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, log));
        assertArrayEquals(legacy, Files.readAllBytes(dir.resolve("config.yml")));
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.text().contains("UTF-8"), log.text());
    }

    /** A4 fix pass M3: a key the owner left empty stays empty in the file; never replaced by the default. */
    @Test
    void emptyKeysAreNeverReplaced(@TempDir Path dir) throws Exception {
        String v3 = new String(v3Bytes(), StandardCharsets.UTF_8)
                .replace("  password: 1234", "  password:")
                .replace("  kick-message: '&cYou are kicked from the server because &fauth countdown time &cis reached!"
                        + " &cLeft rights&8:&f %rights%'", "  kick-message:");
        assertTrue(v3.contains("  password:\n") && v3.contains("  kick-message:\n"), "fixture");
        Files.write(dir.resolve("config.yml"), v3.getBytes(StandardCharsets.UTF_8));
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, new LogCapture("c")));
        String after = read(dir.resolve("config.yml"));
        assertTrue(after.startsWith(v3), "the owner's empty keys are kept as they are");
        assertEquals(1, after.split("\n  password:\n", -1).length - 1, "no second (empty) mysql password line");
        assertEquals(1, after.split("\n  password: ", -1).length - 1, "only bot-proxy.password has a value");
        assertEquals(1, after.split("\n  kick-message:", -1).length - 1, "no second kick-message line");
        assertEquals("", settingsOf(dir, new LogCapture("s")).storage().mysql().password(),
                "an empty password is empty, never 1234");
        Messages withDefaults = MessagesLoader.load(dir.toFile(), MessagesLoadTest.RESOURCES,
                new LogCapture("m").logger, false);
        assertTrue(withDefaults.raw(MessageKeys.CHALLENGE_TIMEOUT_KICK).contains("auth countdown time"),
                "in memory the empty text falls back to the default text");
        assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, new LogCapture("c")));
    }

    private static boolean posix(Path dir) {
        return Files.getFileAttributeView(dir, java.nio.file.attribute.PosixFileAttributeView.class) != null;
    }

    /** A4 fix pass M1: an owner-only config.yml (it holds the bot token) stays owner-only after the keys are added. */
    @Test
    void permissionsOfTheFileAreKept(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(posix(dir), "no POSIX permissions on this file system");
        Path file = dir.resolve("config.yml");
        Files.write(file, v3Bytes());
        java.util.Set<java.nio.file.attribute.PosixFilePermission> ownerOnly =
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
        Files.setPosixFilePermissions(file, ownerOnly);
        java.nio.file.attribute.UserPrincipal owner = Files.getOwner(file);
        assertEquals(ConfigMigrator.Result.KEYS_ADDED, run(dir, new LogCapture("c")));
        startsWith(v3Bytes(), Files.readAllBytes(file));
        assertEquals(ownerOnly, Files.getPosixFilePermissions(file));
        assertEquals(owner, Files.getOwner(file));
        assertEquals(1, dir.toFile().list().length, "no temp file left");
    }

    /** A4 fix pass M1: a symlinked config.yml stays a link; its target gets the keys. */
    @Test
    void symlinkIsWrittenThrough(@TempDir Path dir) throws Exception {
        Path realDir = Files.createDirectories(dir.resolve("shared"));
        Path real = realDir.resolve("discord2fa-config.yml");
        Files.write(real, v3Bytes());
        Path link = dir.resolve("plugin").resolve("config.yml");
        Files.createDirectories(link.getParent());
        try {
            Files.createSymbolicLink(link, real);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "no symlinks here: " + e);
        }
        assertEquals(ConfigMigrator.Result.KEYS_ADDED,
                new ConfigMigrator(link.getParent().toFile(), new LogCapture("c").logger).run(bundled()));
        assertTrue(Files.isSymbolicLink(link), "the link is still a link");
        byte[] after = Files.readAllBytes(real);
        startsWith(v3Bytes(), after);
        assertTrue(new String(after, StandardCharsets.UTF_8).contains("server-name:"), "the target got the keys");
    }

    /** A4 fix pass M1: a read-only config.yml is left alone, with one line in the console. */
    @Test
    void readOnlyFileIsLeftAlone(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(posix(dir), "no POSIX permissions on this file system");
        Path file = dir.resolve("config.yml");
        Files.write(file, v3Bytes());
        Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("r--r-----"));
        org.junit.jupiter.api.Assumptions.assumeTrue(!Files.isWritable(file), "running as root: always writable");
        LogCapture log = new LogCapture("c");
        try {
            assertEquals(ConfigMigrator.Result.UNCHANGED, run(dir, log));
            assertArrayEquals(v3Bytes(), Files.readAllBytes(file));
            assertEquals(1, log.warnings().size(), log.text());
            assertTrue(log.warnings().get(0).contains("not writable"), log.text());
            assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("r--r-----"),
                    Files.getPosixFilePermissions(file));
        } finally {
            Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
    }
}
