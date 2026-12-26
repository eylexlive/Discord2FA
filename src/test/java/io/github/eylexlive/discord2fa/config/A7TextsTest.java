package io.github.eylexlive.discord2fa.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A7: v4 defaults that became wrong are superseded (old file text gives the new default); owner decision (c). */
class A7TextsTest {

    static YamlConfiguration bundled() throws Exception {
        try (InputStream in = A7TextsTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            return YamlFiles.load(in);
        }
    }

    @Test
    void theOldDefaultsOfChangedV4TextsAreSuperseded() throws Exception {
        YamlConfiguration y = bundled();
        String[][] old = {
                {MessageKeys.USAGE_ADD, "/%label% addToVerifyList <player> [discord id]"},
                {MessageKeys.HELP_ADD, "&f/discord2fa addToVerifyList <player> [id] &8- &6turn on 2FA"},
                {MessageKeys.HELP_EXTRA_ADMIN, "&8&l- &6More: &finfo, untrust, setup&6. Add without an ID: a link code."},
                {MessageKeys.ADMIN_INVALID_ID_HINT, "&8&l- &6Copy the ID in Discord: turn on Developer Mode (Settings,"
                        + " Advanced), right-click the user, &fCopy User ID&6. Or leave the ID out to get a link code."},
                {MessageKeys.SETUP_STEP_LINK_ADMIN, "invite the bot to your Discord server with the invite link above,"
                        + " then add yourself with /discord2fa addToVerifyList <your name> (it gives you a code for /link"
                        + " in Discord)"},
                {MessageKeys.DISCORD_BACKUP_CODES, "> New backup codes for `%player%` on **%server%**. Every code works"
                        + " once; older codes no longer work:%nl%> %codes%"}};
        for (String[] o : old) {
            assertTrue(MessagesLoader.isSupersededDefault(o[0], o[1]), o[0]);
            assertFalse(o[1].equals(y.getString(o[0])), "the bundled default changed: " + o[0]);
            assertFalse(MessageKeys.V3_TEXTS.contains(o[0]), "never a v3 text");
        }
    }

    @Test
    void theDiscordCopyOfBackupCodesSaysToKeepThemOutsideDiscord() throws Exception {
        String text = bundled().getString(MessageKeys.DISCORD_BACKUP_CODES);
        assertTrue(text.contains("%codes%"));
        assertTrue(text.contains("Discord or the bot cannot be reached") && text.contains("outside Discord"), text);
    }

    @Test
    void theBareFormIsGoneFromEveryDefaultThatPromisedACode() throws Exception {
        YamlConfiguration y = bundled();
        for (String key : new String[] {MessageKeys.USAGE_ADD, MessageKeys.HELP_ADD, MessageKeys.HELP_EXTRA_ADMIN,
                MessageKeys.ADMIN_INVALID_ID_HINT, MessageKeys.SETUP_STEP_LINK_ADMIN}) {
            String t = y.getString(key);
            assertFalse(t.contains("leave the ID out") || t.contains("without an ID") || t.contains("Without an ID"),
                    key + ": " + t);
        }
    }
}
