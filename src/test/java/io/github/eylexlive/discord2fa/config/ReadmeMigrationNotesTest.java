package io.github.eylexlive.discord2fa.config;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** FIX ux-config-docs-upgrade-notes, spec A4: the README's v3 upgrade section names what a v3 owner needs to know. */
class ReadmeMigrationNotesTest {

    private static String migrationSection() throws Exception {
        String readme = new String(Files.readAllBytes(Paths.get("README.md")), StandardCharsets.UTF_8);
        int start = readme.indexOf("## Migrating from v3");
        assertTrue(start >= 0, "section exists");
        int end = readme.indexOf("\n## ", start + 5);
        return end < 0 ? readme.substring(start) : readme.substring(start, end);
    }

    @Test
    void migrationSectionNamesV3CommandsKeysAndBehaviourChanges() throws Exception {
        String s = migrationSection();
        for (String needle : new String[] {"addToVerifyList", "removeFromVerifyList", "verifyList", "removeFromCheck",
                "generateBackupCodes", "reloadConfig", "/dca", "on-bot-unavailable", "authentication-for-players.enabled",
                "auto-verification-hours", "rights-reached-console-command", "database-v3-pending.yml", "LoginSecurity",
                "code-lenght", "canceled-events.*.cancel: false", "No backup copy"}) {
            assertTrue(s.contains(needle), "README migration section must mention " + needle);
        }
    }

    @Test
    void proxySectionNamesTheAuthMeLoginRedirect() throws Exception {
        String readme = new String(Files.readAllBytes(Paths.get("README.md")), StandardCharsets.UTF_8);
        int start = readme.indexOf("### Behind BungeeCord or Velocity");
        int end = readme.indexOf("\n### ", start + 5);
        String s = readme.substring(start, end);
        assertTrue(s.contains("Hooks.sendPlayerTo"), "FIX regressions-issue2-authme-redirect: README names it");
    }
}
