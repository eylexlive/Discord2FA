package io.github.eylexlive.discord2fa.hook;

import fr.xephi.authme.events.LoginEvent;
import io.github.eylexlive.discord2fa.auth.AuthService;
import io.github.eylexlive.discord2fa.hook.HookTestSupport.CapturingLogger;
import io.github.eylexlive.discord2fa.hook.HookTestSupport.ManualExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthMeHookTest {

    /** Hand-written AuthMe API fake; any method can be told to throw. */
    static final class FakeAuthMe implements AuthMeAccess {
        boolean usable = true;
        boolean authenticated;
        boolean unrestricted;
        boolean npc;
        boolean registered = true;
        boolean registrationOptional;
        Exception throwOnConfig;
        int configReads;
        Throwable throwOnPlayerCalls;
        RuntimeException throwOnRegistered;
        int registeredCalls;
        String loginRedirect = "";
        Exception throwOnRedirect;

        private void maybeThrow() {
            if (throwOnPlayerCalls instanceof RuntimeException) {
                throw (RuntimeException) throwOnPlayerCalls;
            }
            if (throwOnPlayerCalls instanceof Error) {
                throw (Error) throwOnPlayerCalls;
            }
        }

        @Override
        public boolean usable() {
            maybeThrow();
            return usable;
        }

        @Override
        public boolean isAuthenticated(Player player) {
            maybeThrow();
            return authenticated;
        }

        @Override
        public boolean isUnrestricted(Player player) {
            maybeThrow();
            return unrestricted;
        }

        @Override
        public boolean isNpc(Player player) {
            maybeThrow();
            return npc;
        }

        @Override
        public boolean isRegistered(String playerName) {
            registeredCalls++;
            if (throwOnRegistered != null) {
                throw throwOnRegistered;
            }
            return registered;
        }

        @Override
        public boolean registrationOptional() throws Exception {
            configReads++;
            if (throwOnConfig != null) {
                throw throwOnConfig;
            }
            return registrationOptional;
        }

        @Override
        public String loginRedirect() throws Exception {
            if (throwOnRedirect != null) {
                throw throwOnRedirect;
            }
            return loginRedirect;
        }
    }

    private AuthService auth;
    private CapturingLogger log;
    private FakeAuthMe authMe;
    private ManualExecutor executor;
    private AuthMeHook hook;
    private Player player;

    @BeforeEach
    void setUp() {
        auth = mock(AuthService.class);
        log = new CapturingLogger();
        authMe = new FakeAuthMe();
        executor = new ManualExecutor();
        hook = new AuthMeHook(auth, log.logger, authMe, executor);
        player = player("Alice");
    }

    private static Player player(String name) {
        Player p = mock(Player.class);
        when(p.getUniqueId()).thenReturn(UUID.nameUUIDFromBytes(name.getBytes()));
        when(p.getName()).thenReturn(name);
        return p;
    }

    // ------------------------------------------------------------------ AuthMe login redirect

    /** FIX regressions-issue2-authme-redirect: AuthMe's own redirect after login is named once, off-thread. */
    @Test
    void warnsWhenAuthMeRedirectsBeforeDiscordApproval() {
        authMe.loginRedirect = "lobby";
        hook.checkLoginRedirect();
        assertEquals("", hook.loginRedirect(), "the file is read on the hook thread, not the caller's");
        assertEquals(0, log.count(Level.WARNING));
        executor.runAll();
        assertEquals("lobby", hook.loginRedirect());
        assertEquals(1, log.count(Level.WARNING));
        assertTrue(log.anyContains("lobby") && log.anyContains("Hooks.sendPlayerTo"), "names the server and the key");
    }

    @Test
    void noRedirectNoWarningAndAnUnreadableConfigIsOnlyFine() {
        hook.checkLoginRedirect();
        executor.runAll();
        assertEquals("", hook.loginRedirect());
        assertEquals(0, log.count(Level.WARNING));
        authMe.throwOnRedirect = new java.io.IOException("x");
        hook.checkLoginRedirect();
        executor.runAll();
        assertEquals("", hook.loginRedirect());
        assertEquals(0, log.count(Level.WARNING));
    }

    // ------------------------------------------------------------------ LoginEvent

    @Test
    void loginEventIsForwardedToAuthService() {
        hook.onAuthMeLogin(new LoginEvent(player));
        verify(auth).onLoginPluginLogin(player);
    }

    @Test
    void asynchronousLoginEventIsIgnoredWithOneWarning() {
        LoginEvent event = mock(LoginEvent.class);
        when(event.isAsynchronous()).thenReturn(true);
        when(event.getPlayer()).thenReturn(player);

        hook.onAuthMeLogin(event);
        hook.onAuthMeLogin(event);

        verify(auth, never()).onLoginPluginLogin(player);
        assertEquals(1, log.count(Level.WARNING), log.all());
    }

    @Test
    void handlersAreMonitorPriorityBukkitHandlers() throws Exception {
        Method login = AuthMeHook.class.getMethod("onAuthMeLogin", LoginEvent.class);
        Method quit = AuthMeHook.class.getMethod("onQuit", PlayerQuitEvent.class);
        for (Method m : new Method[]{login, quit}) {
            EventHandler h = m.getAnnotation(EventHandler.class);
            assertNotNull(h, m.getName());
            assertEquals(EventPriority.MONITOR, h.priority());
        }
    }

    // ------------------------------------------------------------------ isAuthenticated

    @Test
    void isAuthenticatedWrapsTheApi() {
        assertFalse(hook.isAuthenticated(player));
        authMe.authenticated = true;
        assertTrue(hook.isAuthenticated(player));
        authMe.usable = false;
        assertFalse(hook.isAuthenticated(player), "a disabled/reloaded AuthMe never counts as logged in");
        assertFalse(hook.isAuthenticated(null));
    }

    @Test
    void isAuthenticatedNeverThrows() {
        authMe.authenticated = true;
        authMe.throwOnPlayerCalls = new IllegalStateException("boom");
        assertFalse(hook.isAuthenticated(player));
        authMe.throwOnPlayerCalls = new NoSuchMethodError("changed API");
        assertFalse(hook.isAuthenticated(player));
        assertEquals(1, log.count(Level.WARNING), "logged once: " + log.all());
    }

    // ------------------------------------------------------------------ isLoginStepDone

    @Test
    void unusableAuthMeDegradesToNoLoginPlugin() {
        authMe.usable = false;
        assertTrue(hook.isLoginStepDone(player));
        assertTrue(hook.isLoginStepDone(player));
        assertEquals(1, log.count(Level.WARNING), log.all());
        assertEquals(0, hook.trackedConnections());
    }

    @Test
    void unrestrictedAndNpcPlayersAreDoneAtOnce() {
        authMe.unrestricted = true;
        assertTrue(hook.isLoginStepDone(player));
        authMe.unrestricted = false;
        authMe.npc = true;
        assertTrue(hook.isLoginStepDone(player));
        assertEquals(0, authMe.registeredCalls);
    }

    @Test
    void authenticatedNeedsTwoConsecutivePolls() {
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player), "first poll leaves room for AuthMe's LoginEvent");
        assertTrue(hook.isLoginStepDone(player));
        assertEquals(0, hook.trackedConnections());
    }

    @Test
    void authenticatedFlickerResetsTheDebounce() {
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player));
        authMe.authenticated = false;
        assertFalse(hook.isLoginStepDone(player));
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player));
        assertTrue(hook.isLoginStepDone(player));
    }

    @Test
    void unregisteredPlayerUnderOptionalRegistrationIsDoneAfterTheOffThreadLookup() {
        authMe.registered = false;
        authMe.registrationOptional = true;
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(0, authMe.registeredCalls, "the blocking lookup never runs on the polling thread");
        assertFalse(hook.isLoginStepDone(player), "lookup still pending");
        assertEquals(1, executor.runAll(), "exactly one lookup per connection");
        assertEquals(1, authMe.registeredCalls);
        assertEquals(1, authMe.configReads);
        assertTrue(hook.isLoginStepDone(player));
    }

    @Test
    void unregisteredPlayerUnderForcedRegistrationKeepsWaitingForAuthMe() {
        // AuthMe default (settings.registration.force: true): AuthMe registers, then logs the player in. Starting
        // the Discord step earlier would block /register (LINK_REQUIRED) while AuthMe blocks /discord2fa link.
        authMe.registered = false;
        authMe.registrationOptional = false;
        assertFalse(hook.isLoginStepDone(player));
        executor.runAll();
        for (int i = 0; i < 20; i++) {
            assertFalse(hook.isLoginStepDone(player));
        }
        assertEquals(0, executor.queued.size(), "no further lookups");
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player));
        assertTrue(hook.isLoginStepDone(player), "after AuthMe's register + login");
    }

    @Test
    void unreadableAuthMeConfigCountsAsForcedRegistration() {
        authMe.registered = false;
        authMe.throwOnConfig = new java.io.FileNotFoundException("config.yml");
        assertFalse(hook.isLoginStepDone(player));
        executor.runAll();
        assertFalse(hook.isLoginStepDone(player));
        assertTrue(log.anyContains("assuming forced registration"), log.all());
    }

    @Test
    void registeredPlayerWaitsForTheLogin() {
        assertFalse(hook.isLoginStepDone(player));
        executor.runAll();
        for (int i = 0; i < 5; i++) {
            assertFalse(hook.isLoginStepDone(player));
        }
        assertEquals(0, executor.queued.size(), "no second lookup");
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player));
        assertTrue(hook.isLoginStepDone(player));
    }

    @Test
    void failedRegistrationLookupKeepsWaitingAndIsRetried() {
        authMe.throwOnRegistered = new IllegalStateException("database down");
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(1, executor.runAll());
        for (int i = 0; i < AuthMeHook.LOOKUP_RETRY_POLLS - 1; i++) {
            assertFalse(hook.isLoginStepDone(player));
        }
        assertEquals(0, executor.queued.size(), "no retry before the back-off");
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(1, executor.queued.size(), "retried after the back-off");
        authMe.throwOnRegistered = null;
        authMe.registered = false;
        authMe.registrationOptional = true;
        executor.runAll();
        assertTrue(hook.isLoginStepDone(player));
        assertEquals(1, log.count(Level.WARNING), "logged once: " + log.all());
    }

    @Test
    void rejectedLookupIsRetriedOnTheNextPoll() {
        authMe.registered = false;
        authMe.registrationOptional = true;
        executor.reject = true;
        assertFalse(hook.isLoginStepDone(player));
        executor.reject = false;
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(1, executor.runAll());
        assertTrue(hook.isLoginStepDone(player));
    }

    @Test
    void apiErrorsDegradeToDoneAndAreLoggedOnce() {
        authMe.throwOnPlayerCalls = new NoClassDefFoundError("fr/xephi/authme/Something");
        assertTrue(hook.isLoginStepDone(player));
        assertTrue(hook.isLoginStepDone(player));
        assertEquals(1, log.count(Level.WARNING), log.all());

        authMe.throwOnPlayerCalls = null;
        assertFalse(hook.isLoginStepDone(player));
        assertTrue(log.anyContains("working again"), log.all());
    }

    @Test
    void quitAndNewConnectionResetState() {
        authMe.authenticated = true;
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(1, hook.trackedConnections());

        PlayerQuitEvent quit = mock(PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(player);
        hook.onQuit(quit);
        assertEquals(0, hook.trackedConnections());
        assertFalse(hook.isLoginStepDone(player), "debounce starts again after quit");

        Player rejoined = player("Alice");
        assertFalse(hook.isLoginStepDone(rejoined), "a new connection (new Player object) starts again");
        assertTrue(hook.isLoginStepDone(rejoined));
    }

    @Test
    void loginEventDropsPollState() {
        assertFalse(hook.isLoginStepDone(player));
        assertEquals(1, hook.trackedConnections());
        hook.onAuthMeLogin(new LoginEvent(player));
        assertEquals(0, hook.trackedConnections());
    }

    @Test
    void closeStopsLookupsAndForgetsState() {
        assertFalse(hook.isLoginStepDone(player));
        hook.close();
        assertTrue(executor.isShutdown());
        assertEquals(0, hook.trackedConnections());
        hook.close();
        authMe.registered = false;
        assertFalse(hook.isLoginStepDone(player), "rejected lookup after close does not throw");
    }

    @Test
    void nullPlayerIsNeverDone() {
        assertFalse(hook.isLoginStepDone(null));
    }

    // ------------------------------------------------------------------ real AuthMe classes, AuthMe not running

    @Test
    void realApiWithoutRunningAuthMeIsUnusable() {
        // AuthMe 5.6 is on the test class path, but no AuthMe plugin ever built its API: getInstance() is null.
        AuthMeHook real = new AuthMeHook(auth, log.logger);
        try {
            assertFalse(real.isAuthenticated(player));
            assertTrue(real.isLoginStepDone(player), "degrades to 'no login plugin'");
        } finally {
            real.close();
        }
    }
}
