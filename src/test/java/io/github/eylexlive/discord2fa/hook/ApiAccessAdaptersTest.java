package io.github.eylexlive.discord2fa.hook;

import fr.xephi.authme.api.v3.AuthMeApi;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * The thin AuthMe adapter against the real AuthMe 5.6 {@code AuthMeApi} class (test class path) with its static
 * entry point mocked. Not reachable here (the pom excludes the plugins' transitive dependencies, so Mockito cannot
 * instrument {@code fr.xephi.authme.AuthMe}, and {@code DiscordSRV}'s static initialiser fails on missing log4j):
 * {@code AuthMeApiAccess.usable()} returning true, and every READY path of {@code DiscordSrvApiAccess}. Those need
 * a server with the plugins installed (docs/v4-notes/E.md).
 */
class ApiAccessAdaptersTest {

    @TempDir
    File dataFolder;

    @Test
    void authMeAdapterDelegatesToTheApiInstance() {
        AuthMeApi api = mock(AuthMeApi.class);
        Player player = mock(Player.class);
        when(api.isAuthenticated(player)).thenReturn(true);
        when(api.isUnrestricted(player)).thenReturn(true);
        when(api.isNpc(player)).thenReturn(true);
        when(api.isRegistered("alice")).thenReturn(true);
        when(api.getPlugin()).thenReturn(null);

        try (MockedStatic<AuthMeApi> statics = mockStatic(AuthMeApi.class)) {
            statics.when(AuthMeApi::getInstance).thenReturn(api);
            AuthMeAccess access = AuthMeApiAccess.create();

            assertTrue(access.isAuthenticated(player));
            assertTrue(access.isUnrestricted(player));
            assertTrue(access.isNpc(player));
            assertTrue(access.isRegistered("alice"));
            assertFalse(access.isRegistered("bob"));
            assertFalse(access.usable(), "API without plugin instance is not usable");
            assertThrows(IllegalStateException.class, access::registrationOptional);

            statics.when(AuthMeApi::getInstance).thenReturn(null);
            assertFalse(access.usable(), "API not built yet");
            assertFalse(access.isAuthenticated(player));
            assertFalse(access.isUnrestricted(player));
            assertFalse(access.isNpc(player));
            assertThrows(IllegalStateException.class, () -> access.isRegistered("alice"));
            assertThrows(IllegalStateException.class, access::registrationOptional);
        }
    }

    @Test
    void registrationForceIsReadFromAuthMesConfig() throws Exception {
        assertThrows(FileNotFoundException.class, () -> AuthMeApiAccess.readRegistrationOptional(dataFolder));
        write("settings:\n  registration:\n    force: false\n");
        assertTrue(AuthMeApiAccess.readRegistrationOptional(dataFolder));
        write("settings:\n  registration:\n    force: true\n");
        assertFalse(AuthMeApiAccess.readRegistrationOptional(dataFolder));
        write("settings:\n  sessions:\n    enabled: true\n");
        assertFalse(AuthMeApiAccess.readRegistrationOptional(dataFolder), "missing key = AuthMe default (forced)");
        write("# Türkçe yorum\nsettings:\n  registration:\n    force: false\n");
        assertTrue(AuthMeApiAccess.readRegistrationOptional(dataFolder), "UTF-8 content");
        write("settings: [unclosed\n");
        assertThrows(Exception.class, () -> AuthMeApiAccess.readRegistrationOptional(dataFolder));
    }

    /** FIX regressions-issue2-authme-redirect (keys from javap of AuthMe 5.6, 5.7 and 6.0.1 HooksSettings). */
    @Test
    void loginRedirectIsReadFromAuthMesConfig() throws Exception {
        assertThrows(FileNotFoundException.class, () -> AuthMeApiAccess.readLoginRedirect(dataFolder));
        write("Hooks:\n  bungeecord: true\n  sendPlayerTo: lobby\n");
        assertEquals("lobby", AuthMeApiAccess.readLoginRedirect(dataFolder));
        write("Hooks:\n  bungeecord: false\n  sendPlayerTo: lobby\n");
        assertEquals("", AuthMeApiAccess.readLoginRedirect(dataFolder), "BungeeCord hook off: no redirect");
        write("Hooks:\n  bungeecord: true\n  sendPlayerTo: '  '\n");
        assertEquals("", AuthMeApiAccess.readLoginRedirect(dataFolder), "AuthMe default: empty destination");
        write("settings:\n  sessions:\n    enabled: true\n");
        assertEquals("", AuthMeApiAccess.readLoginRedirect(dataFolder), "missing keys = AuthMe defaults");
    }

    private void write(String yaml) throws Exception {
        Files.write(new File(dataFolder, "config.yml").toPath(), yaml.getBytes(StandardCharsets.UTF_8));
    }
}
