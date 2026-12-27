package io.github.eylexlive.discord2fa.config;

import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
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
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** {@link Messages#load} (spec A4): texts from config.yml, v3 texts exact, never writes, UTF-8 on every charset. */
class MessagesLoadTest {

    static final Function<String, InputStream> RESOURCES =
            name -> MessagesLoadTest.class.getClassLoader().getResourceAsStream(name);

    static byte[] bundled(String name) throws Exception {
        try (InputStream in = RESOURCES.apply(name)) {
            return Java8.readAllBytes(in);
        }
    }

    static String bundledText(String name) throws Exception {
        return new String(bundled(name), StandardCharsets.UTF_8);
    }

    private static Plugin plugin() {
        Plugin p = mock(Plugin.class);
        when(p.getResource(anyString())).thenAnswer(inv -> RESOURCES.apply(inv.getArgument(0)));
        return p;
    }

    // ------------------------------------------------------------------ v3 texts (spec A4 item 2, A4.1)

    /** The only legacy keys whose stock values are upgraded in memory. */
    private static final List<String> LOGIN_REFRESH = Java8.listOf(
            MessageKeys.CHALLENGE_START_CODE, MessageKeys.CHALLENGE_COUNTDOWN, MessageKeys.CHALLENGE_WRONG_CODE,
            MessageKeys.CHALLENGE_TIMEOUT_KICK, MessageKeys.CHALLENGE_CODE_ACCEPTED, MessageKeys.CHALLENGE_BACKUP_ACCEPTED,
            MessageKeys.DISCORD_ADMIN_WRONG_CODE, MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED);

    /** The v3 default config.yml, copied unchanged from legacy-v3 (test resource). */
    static String v3Text() throws Exception {
        return bundledText("fixtures/v3-config.yml");
    }

    /**
     * The A4.1 corrections of v3 default texts: key, v3 fragment, v4 fragment (docs/v4-notes/A4.md, table (b)). Every
     * other v3 text outside LOGIN_REFRESH is kept character for character.
     */
    static final String[][] CORRECTIONS = {
            {"messages.auth-command.already-verified-message", "Your connect already verified!",
                    "Your connection is already verified!"},
            {"messages.discord2fa-command.help-message", "&f/discord2fa reloadConfig %nl% %nl%",
                    "&f/discord2fa reloadConfig %nl% &f/discord2fa status %nl% &f/discord2fa info <player> %nl%"
                            + " &f/discord2fa untrust <player> %nl% &f/discord2fa setup %nl% %nl%"},
            {"messages.discord2fa-command.player-auth-enter-discord", "Discrimintator", "Discriminator"},
            {"messages.discord2fa-command.backup-codes-generated", "codes was generated", "codes were generated"},
            {"messages.event-messages.command-use-message", "firstly for use a command", "first to use a command"},
            {"messages.event-messages.item-drop-message", "firstly for drop a item", "first to drop an item"},
            {"messages.event-messages.block-break-message", "firstly for break a block", "first to break a block"},
            {"messages.event-messages.block-place-message", "firstly for place a block", "first to place a block"},
            {"messages.event-messages.chat-use-message", "firstly for use the chat", "first to use the chat"},
    };

    @Test
    void noFileGivesTheBundledTextsAndCreatesNothing(@TempDir Path dir) throws Exception {
        LogCapture log = new LogCapture("m");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        assertEquals("&8&l- &6Automatic verification successful!", m.raw(MessageKeys.LOGIN_TRUSTED_IP));
        assertEquals("Your auth code: %code%", m.raw(MessageKeys.DISCORD_CODE_MESSAGE));
        assertEquals(0, dir.toFile().list().length, "Messages.load never writes");
        assertEquals(Java8.listOf(), log.warnings());
    }

    /** A4 item 6: only known stock login texts change. The file stays byte-identical. */
    @Test
    void v3DefaultsKeepAllOtherLegacyTexts(@TempDir Path dir) throws Exception {
        byte[] v3 = v3Text().getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("config.yml"), v3);
        YamlConfiguration legacy = YamlFiles.parse(v3Text());
        YamlConfiguration bundled = YamlFiles.parse(bundledText("config.yml"));
        LogCapture log = new LogCapture("m");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        for (String key : MessageKeys.V3_TEXTS) {
            assertNotNull(legacy.getString(key), key);
            if (!MessageKeys.V3_UNUSED.contains(key)) { // the old Name#1234 chat flow: kept in the file, never shown
                assertEquals((LOGIN_REFRESH.contains(key) ? bundled : legacy).getString(key), m.raw(key), key);
            }
        }
        // the new texts are not in that file yet: they come from the bundled file, in memory
        assertEquals("&cServer closed or Discord2FA reloaded!", m.raw(MessageKeys.LOGIN_SHUTDOWN_KICK));
        assertArrayEquals(v3, Files.readAllBytes(dir.resolve("config.yml")), "Messages.load never writes");
        assertEquals(Java8.listOf(), log.warnings());
        // Legacy placeholders continue to work in the shorter prompts.
        List<String> lines = m.lines(MessageKeys.CHALLENGE_START_BOTH, "seconds", "60");
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).contains("§6§lDiscord 2FA"), lines.toString());
        assertTrue(lines.get(2).contains("60 seconds left"), lines.toString());
        assertEquals("§cInvalid code. §7Attempts remaining: §f4",
                m.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "4"));
        assertEquals("> `Steve` entered an invalid code. Attempts remaining: 2",
                m.plain(MessageKeys.DISCORD_ADMIN_WRONG_CODE, "player", "Steve", "attempts", "2"));
    }

    @Test
    void loginRefreshKeepsCustomAndDisabledMessages(@TempDir Path dir) throws Exception {
        String text = "messages:\n  auth-command:\n    invalid-code-message: 'Try again (%rights%)'\n"
                + "    backup-code-used: ''\nv4-messages:\n  title:\n    hold: '&b&lDiscord &f&l2FA'\n"
                + "    success: '&aCustom title'\n    success-subtitle: ''\n";
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        Messages m = Messages.load(dir.toFile(), plugin(), new LogCapture("hud").logger, false);
        assertEquals("Try again (3)", m.get(MessageKeys.CHALLENGE_WRONG_CODE, "attempts", "3"));
        assertEquals("", m.raw(MessageKeys.CHALLENGE_BACKUP_ACCEPTED));
        assertEquals("&6&lDiscord 2FA", m.raw(MessageKeys.TITLE_HOLD));
        assertEquals("&aCustom title", m.raw(MessageKeys.TITLE_SUCCESS));
        assertEquals("", m.raw(MessageKeys.TITLE_SUCCESS_SUBTITLE));
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(dir.resolve("config.yml")));
    }

    @Test
    void stockAquaAccentsBecomeGoldWithoutRecolouringCustomText(@TempDir Path dir) throws Exception {
        String text = "v4-messages:\n  login:\n    countdown-bar: '&b&l2FA &8| &f%seconds%s &7left'\n"
                + "  title:\n    hold-subtitle: '&fCheck your &bDiscord DMs'\n"
                + "    success: '&bMy custom title'\n  help:\n    group-you: '&bYour commands'\n";
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        Messages m = Messages.load(dir.toFile(), plugin(), new LogCapture("palette").logger, false);
        assertEquals("&6&lDiscord 2FA", m.raw(MessageKeys.TITLE_HOLD));
        assertEquals("&fCheck your &6Discord DMs", m.raw(MessageKeys.TITLE_HOLD_SUBTITLE));
        assertEquals("&bMy custom title", m.raw(MessageKeys.TITLE_SUCCESS));
        assertEquals("&6Your commands", m.raw(MessageKeys.HELP_GROUP_YOU));
        assertEquals("§6§l2FA §8| §f30s §7left", m.get(MessageKeys.CHALLENGE_COUNTDOWN_BAR, "seconds", "30"));
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(dir.resolve("config.yml")));
    }

    /** A4.1: the bundled default keeps every v3 text, except the listed corrections. */
    @Test
    void bundledDefaultIsTheV3TextOrAListedCorrection() throws Exception {
        YamlConfiguration legacy = YamlFiles.parse(v3Text());
        YamlConfiguration bundled = YamlFiles.parse(bundledText("config.yml"));
        Map<String, String> expected = new HashMap<>();
        for (String key : MessageKeys.V3_TEXTS) {
            expected.put(key, legacy.getString(key));
        }
        for (String[] c : CORRECTIONS) {
            String before = expected.get(c[0]);
            assertTrue(before.contains(c[1]), c[0] + " does not contain " + c[1]);
            expected.put(c[0], before.replace(c[1], c[2]));
        }
        for (String key : MessageKeys.V3_TEXTS) {
            if (LOGIN_REFRESH.contains(key)) {
                assertTrue(MessagesLoader.isSupersededDefault(key, expected.get(key)), key);
                assertFalse(expected.get(key).equals(bundled.getString(key)), key);
            } else {
                assertEquals(expected.get(key), bundled.getString(key), key);
            }
        }
    }

    /** A4.1 / A4 item 6: a v3 file with customised texts keeps them, also after the missing keys were appended. */
    @Test
    void customisedV3MessagesAreKept(@TempDir Path dir) throws Exception {
        String text = v3Text()
                .replace("'&8&l- &6Automatic verification successful!'", "'&aWelcome back, %player%!'")
                .replace("&8&l- &6You have %countdown% seconds!", "&8&l- &cHurry: %countdown% s")
                .replace("'> `%player%` reached the right limit!'", "'> @here %player% is locked out'");
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        LogCapture log = new LogCapture("m");
        assertEquals(ConfigMigrator.Result.KEYS_ADDED,
                new ConfigMigrator(dir.toFile(), log.logger).run(() -> RESOURCES.apply("config.yml")));
        String after = new String(Files.readAllBytes(dir.resolve("config.yml")), StandardCharsets.UTF_8);
        assertTrue(after.startsWith(text), "the owner's file is still there byte for byte");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        assertEquals("&aWelcome back, %player%!", m.raw(MessageKeys.LOGIN_TRUSTED_IP));
        assertTrue(m.raw(MessageKeys.CHALLENGE_START_CODE).contains("&8&l- &cHurry: %countdown% s"));
        assertEquals("> @here %player% is locked out", m.raw(MessageKeys.DISCORD_ADMIN_ATTEMPTS_EXHAUSTED));
        assertEquals("&8&l- &6Your connect already verified!", m.raw(MessageKeys.CHALLENGE_NO_PENDING),
                "an upgraded file keeps the v3 wording (customised and untouched cannot be told apart)");
    }

    @Test
    void sectionWhereATextIsExpectedFallsBackToTheBundledText(@TempDir Path dir) throws Exception {
        String text = v3Text().replace("  kick-message: '&cYou are kicked", "  kick-message:\n    oops: x\n  old-kick: '&cYou are kicked");
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        LogCapture log = new LogCapture("m");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        String bundled = YamlFiles.parse(bundledText("config.yml")).getString(MessageKeys.CHALLENGE_TIMEOUT_KICK);
        assertEquals(bundled, m.raw(MessageKeys.CHALLENGE_TIMEOUT_KICK));
        assertEquals(1, log.warnings().size(), log.text());
        assertTrue(log.warnings().get(0).contains(MessageKeys.CHALLENGE_TIMEOUT_KICK), log.text());
    }

    @Test
    void listValueIsJoinedAndEmptyTextDisables(@TempDir Path dir) throws Exception {
        String text = v3Text().replace("  msg-send-failed: '&8&l- &6Error while sending message to your Discord!'",
                "  msg-send-failed:\n    - '&cline one'\n    - '&cline two'")
                .replace("'&8&l- &6Automatic verification successful!'", "''");
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        Messages m = Messages.load(dir.toFile(), plugin(), new LogCapture("m").logger, false);
        assertEquals(Java8.listOf("§cline one", "§cline two"), m.lines(MessageKeys.DELIVERY_ERROR));
        assertEquals(Java8.listOf(), m.lines(MessageKeys.LOGIN_TRUSTED_IP));
    }

    /** A scalar that YAML reads as a number or boolean is used as its text. */
    @Test
    void nonStringScalarsAreUsedAsText(@TempDir Path dir) throws Exception {
        String text = v3Text().replace("'&8&l- &6Automatic verification successful!'", "12345")
                .replace("reload-success: '&aReload success!'", "reload-success: yes");
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        Messages m = Messages.load(dir.toFile(), plugin(), new LogCapture("m").logger, false);
        assertEquals("12345", m.raw(MessageKeys.LOGIN_TRUSTED_IP));
        assertEquals("true", m.raw(MessageKeys.GENERAL_RELOADED), "YAML 1.1: yes is a boolean");
    }

    @Test
    void invalidYamlUsesTheBundledTextsAndIsNotTouchedOrQuoted(@TempDir Path dir) throws Exception {
        byte[] broken = (v3Text().replace("bot-token: Your token here.", "bot-token: very-secret-token-value")
                + "\n  bad: [unclosed\n  : :\n").getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("config.yml"), broken);
        LogCapture log = new LogCapture("m");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        assertArrayEquals(broken, Files.readAllBytes(dir.resolve("config.yml")));
        assertEquals(YamlFiles.parse(bundledText("config.yml")).getString(MessageKeys.LINK_CODE),
                m.raw(MessageKeys.LINK_CODE));
        assertEquals(1, log.warnings().size(), log.text());
        assertFalse(log.text().contains("very-secret-token-value"), log.text());
    }

    @Test
    void noPluginResourcesStillGivesMessages(@TempDir Path dir) throws Exception {
        LogCapture log = new LogCapture("m");
        Messages m = MessagesLoader.load(dir.toFile(), name -> null, log.logger, false);
        assertEquals("en", m.language());
        assertFalse(log.all().isEmpty(), "the missing bundled file is reported");
    }

    @Test
    void platformCharsetDoesNotGarbleTurkish(@TempDir Path dir) throws Exception {
        String text = v3Text().replace("&cYou are kicked from the server because", "&cSunucudan atıldın, ığüşöçİ, because");
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        String java = new File(new File(System.getProperty("java.home"), "bin"), "java").getPath();
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.add("-Dfile.encoding=windows-1254");
        cmd.add("-cp");
        cmd.add(cp);
        cmd.add(MessagesCharsetProbe.class.getName());
        cmd.add(dir.toString());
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
        assumeTrue("windows-1254".equals(r.get("default")), "JVM ignores -Dfile.encoding: " + all);
        assertEquals("true", r.get("edited"), all.toString());
        assertEquals("true", r.get("inserted"), all.toString());
        String after = new String(Files.readAllBytes(dir.resolve("config.yml")), StandardCharsets.UTF_8);
        assertTrue(after.startsWith(text), "UTF-8 on disk, every old byte in front, after the merge under windows-1254");
        assertTrue(after.contains("v4-messages:"), after);
    }

    private static int countOccurrences(String s, String needle) {
        int n = 0;
        for (int i = s.indexOf(needle); i >= 0; i = s.indexOf(needle, i + 1)) {
            n++;
        }
        return n;
    }

    /**
     * Follow-up 22 Nov: a file written by an earlier v4 build holds the older defaults of v4 texts that changed since
     * (the /link option description, the help lines). They count as untouched: the current default applies in
     * memory, the file is not changed, a customised text is kept, and one INFO line names the keys.
     */
    @Test
    void olderV4DefaultsInTheFileGiveTheCurrentDefault(@TempDir Path dir) throws Exception {
        String bundledFile = bundledText("config.yml");
        String text = bundledFile
                .replace("command-option-description: 'The link code you were given in Minecraft'",
                        "command-option-description: 'The code shown in game by /discord2fa enable'")
                .replace("    header: '&6&lDiscord 2FA &8| &f&lHelp'",
                        "    header: '&8&m--------------------%nl%&6&lDiscord2FA&8&l -&f&l Help'")
                .replace("    add: '&f/discord2fa add <player> [name] &8- &6turn on 2FA'",
                        "    add: '&f/discord2fa addToVerifyList <player> [discord id] &8- &6turn on 2FA for a player (no ID: a link code)'")
                .replace("    remove: '&f/discord2fa remove <player> &8- &6turn off 2FA'",
                        "    remove: '&f/discord2fa removeFromVerifyList <player> &8- &6my own words'")
                // A6 follow-up (22 Nov, evening): the A6 aqua command style of an existing file gives the white one
                .replace("    command: '&f&n%text%'", "    command: '&b&n%text%'");
        assertFalse(text.equals(bundledFile));
        assertTrue(text.contains("    command: '&b&n%text%'"));
        Files.write(dir.resolve("config.yml"), text.getBytes(StandardCharsets.UTF_8));
        LogCapture log = new LogCapture("m");
        Messages m = Messages.load(dir.toFile(), plugin(), log.logger, false);
        org.bukkit.configuration.file.YamlConfiguration bundled = YamlFiles.parse(bundledFile);
        for (String key : new String[] {MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION, MessageKeys.HELP_HEADER,
                MessageKeys.HELP_ADD, MessageKeys.STYLE_COMMAND}) {
            assertEquals(bundled.getString(key), m.raw(key), key);
        }
        assertEquals("The link code you were given in Minecraft", m.plain(MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION));
        assertEquals("&f/discord2fa removeFromVerifyList <player> &8- &6my own words", m.raw(MessageKeys.HELP_REMOVE),
                "a customised text is kept");
        assertEquals(text, new String(Files.readAllBytes(dir.resolve("config.yml")), StandardCharsets.UTF_8),
                "the file is not changed");
        assertEquals("&f&n%text%", m.raw(MessageKeys.STYLE_COMMAND));
        assertTrue(log.text().contains("4 text(s) still had an older default"), log.text());
        assertTrue(log.text().contains(MessageKeys.DISCORD_COMMAND_OPTION_DESCRIPTION), log.text());
        // Only explicitly listed legacy keys, and no current defaults.
        for (java.util.Map.Entry<String, java.util.List<String>> e : MessagesLoader.SUPERSEDED_DEFAULTS.entrySet()) {
            assertTrue(e.getKey().startsWith("v4-messages.") || LOGIN_REFRESH.contains(e.getKey()), e.getKey());
            assertFalse(e.getValue().contains(bundled.getString(e.getKey())), e.getKey());
        }
    }
}
