package io.github.eylexlive.discord2fa.auth;

import io.github.eylexlive.discord2fa.auth.AuthHarness.TestPlayer;
import io.github.eylexlive.discord2fa.compat.Capability;
import io.github.eylexlive.discord2fa.compat.Platform;
import io.github.eylexlive.discord2fa.config.MessageKeys;
import io.github.eylexlive.discord2fa.core.AuthSession;
import org.bukkit.Location;
import org.bukkit.World;
import io.github.eylexlive.discord2fa.config.Settings;
import io.github.eylexlive.discord2fa.core.Java8;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Package C: the freeze ({@link Restrictions}) with real Bukkit event objects where 1.8.8 allows it. */
class RestrictionsTest {

    private final AuthHarness h = new AuthHarness();
    private Restrictions restrictions;
    private TestPlayer held;
    private TestPlayer free;
    private final World world = mock(World.class);

    @BeforeEach
    void setUp() {
        restrictions = new Restrictions(h.server, h.sessions, () -> h.settings, () -> h.messages, h.seat, h.platform,
                h.scheduler);
        restrictions.registerPlatformEvents();
        owned("login", "AuthMe");
        owned("register", "AuthMe");
        owned("email", "AuthMe");
        owned("auth", "Discord2FA");
        owned("discord2fa", "Discord2FA");
        owned("d2fa", "Discord2FA");
        held = h.player("Held");
        free = h.player("Free");
        when(h.server.getOnlinePlayers()).thenReturn((java.util.Collection) java.util.Collections.emptyList());
        when(held.player.getServer()).thenReturn(h.server);
        when(free.player.getServer()).thenReturn(h.server);
    }

    private void owned(String label, String plugin) {
        PluginCommand command = mock(PluginCommand.class);
        Plugin owner = mock(Plugin.class);
        when(owner.getName()).thenReturn(plugin);
        when(command.getPlugin()).thenReturn(owner);
        when(h.server.getPluginCommand(label)).thenReturn(command);
    }

    private AuthSession hold(TestPlayer p, AuthSession.Kind kind) {
        AuthSession.Builder b = AuthSession.builder(h.codes.sessionId(), kind, p.id, p.name).attempts(1);
        if (kind == AuthSession.Kind.CHALLENGE) {
            b.discordId(AuthHarness.DISCORD_ID);
        }
        AuthSession s = b.build();
        h.sessions.register(s);
        return s;
    }

    // ------------------------------------------------------------------ commands

    /** A5.1.2: AuthMe installed but authme-support false: AuthMe's login-step commands pass, nothing else does. */
    @Test
    void unhookedAuthMeLoginCommandsPassForHeldPlayers() {
        h.spec.allowedCommands = Java8.listOf("auth");
        h.apply();
        owned("spawn", "Essentials");
        for (AuthSession.Kind k : new AuthSession.Kind[] {AuthSession.Kind.CHALLENGE, AuthSession.Kind.LINK_REQUIRED}) {
            assertFalse(restrictions.commandAllowed(k, "/login secret"), "off by default: " + k);
        }
        restrictions.setUnhookedLoginPlugin("AuthMe");
        for (AuthSession.Kind k : new AuthSession.Kind[] {AuthSession.Kind.CHALLENGE, AuthSession.Kind.LINK_REQUIRED}) {
            assertTrue(restrictions.commandAllowed(k, "/login secret"), k.name());
            assertTrue(restrictions.commandAllowed(k, "/register a a"), k.name());
            assertTrue(restrictions.commandAllowed(k, "/authme:login secret"), k.name());
            assertFalse(restrictions.commandAllowed(k, "/spawn"), k.name());
            assertFalse(restrictions.commandAllowed(k, "/discord2fa release Held"), k.name());
        }
        owned("login", "Evil");
        assertFalse(restrictions.commandAllowed(AuthSession.Kind.CHALLENGE, "/login x"), "another plugin's /login");
    }

    @Test
    void authMeLoginStepsDoNotEnableAccountManagementWhileHeld() {
        restrictions.setLoginPlugin("AuthMe");
        restrictions.setUnhookedLoginPlugin("AuthMe");
        owned("totp", "AuthMe");
        PluginCommand alias = h.server.getPluginCommand("totp");
        when(alias.getName()).thenReturn("totp");
        when(h.server.getPluginCommand("2fa")).thenReturn(alias);
        for (AuthSession.Kind kind : new AuthSession.Kind[] {AuthSession.Kind.AWAITING_LOGIN_PLUGIN,
                AuthSession.Kind.CHALLENGE, AuthSession.Kind.LINK_REQUIRED}) {
            assertTrue(restrictions.commandAllowed(kind, "/authme:email recover"));
            assertTrue(restrictions.commandAllowed(kind, "/email code 123456"));
            assertTrue(restrictions.commandAllowed(kind, "/2fa code 123456"));
            assertTrue(restrictions.commandAllowed(kind, "/totp 123456"));
            assertFalse(restrictions.commandAllowed(kind, "/authme:email change a b"));
            assertFalse(restrictions.commandAllowed(kind, "/email add a a"));
            assertFalse(restrictions.commandAllowed(kind, "/2fa remove 123456"));
            assertFalse(restrictions.commandAllowed(kind, "/totp ADD"));
        }
    }

    /** A5.1.6: a LINK_REQUIRED hold while self-service is off never says "type /discord2fa enable". */
    @Test
    void linkRequiredBlockedTextFollowsSelfService() {
        h.spec.selfService = false;
        h.apply();
        hold(held, AuthSession.Kind.LINK_REQUIRED);
        org.bukkit.event.player.PlayerCommandPreprocessEvent e = new org.bukkit.event.player.PlayerCommandPreprocessEvent(
                held.player, "/spawn");
        restrictions.onCommand(e);
        assertTrue(e.isCancelled());
        assertTrue(held.got(MessageKeys.LINK_BLOCKED_COMMAND_ADMIN), held.messages.toString());
        assertFalse(held.got(MessageKeys.LINK_BLOCKED_COMMAND));
    }

    @Test
    void challengeAllowsAuthAndWhitelistButNoMainCommand() {
        AuthSession.Kind k = AuthSession.Kind.CHALLENGE;
        assertTrue(restrictions.commandAllowed(k, "/auth 123456"));
        assertTrue(restrictions.commandAllowed(k, "/DCAUTH 123456"));
        assertTrue(restrictions.commandAllowed(k, "/discord2fa:auth 1"));
        assertTrue(restrictions.commandAllowed(k, "/login secret"));
        assertTrue(restrictions.commandAllowed(k, "/AuthMe:login secret"), "namespace of the owning plugin");
        assertFalse(restrictions.commandAllowed(k, "/evil:login secret"), "foreign namespace");
        assertFalse(restrictions.commandAllowed(k, "/minecraft:login"), "no owner for that namespace");
        assertFalse(restrictions.commandAllowed(k, "/discord2fa release Held"));
        assertFalse(restrictions.commandAllowed(k, "/d2fa link"));
        assertFalse(restrictions.commandAllowed(k, "/discord2fa:dc2fa add x y"));
        assertFalse(restrictions.commandAllowed(k, "/spawn"));
        assertFalse(restrictions.commandAllowed(k, "/"));
        assertTrue(restrictions.commandAllowed(k, "/l secret"), "whitelisted label without an owner passes bare");
        assertFalse(restrictions.commandAllowed(k, "/x:l secret"), "...but never namespaced");
    }

    @Test
    void linkRequiredAllowsOnlyTheLinkSubcommand() {
        AuthSession.Kind k = AuthSession.Kind.LINK_REQUIRED;
        assertTrue(restrictions.commandAllowed(k, "/discord2fa link"));
        assertTrue(restrictions.commandAllowed(k, "/d2fa LINK"));
        assertTrue(restrictions.commandAllowed(k, "/Discord2FA:d2fa link"));
        assertFalse(restrictions.commandAllowed(k, "/discord2fa"));
        assertFalse(restrictions.commandAllowed(k, "/discord2fa unlink"));
        assertFalse(restrictions.commandAllowed(k, "/auth 1"));
        assertFalse(restrictions.commandAllowed(k, "/login x"));
    }

    @Test
    void awaitingLoginPluginAllowsTheLoginPluginsCommands() {
        AuthSession.Kind k = AuthSession.Kind.AWAITING_LOGIN_PLUGIN;
        // hardening (spec A3.10): nothing passes until the login plugin is known (was: the allowed-commands list)
        assertFalse(restrictions.commandAllowed(k, "/login x"), "not yet: login plugin unknown");
        assertFalse(restrictions.commandAllowed(k, "/email recover"), "not yet: login plugin unknown");
        restrictions.setLoginPlugin("AuthMe");
        assertTrue(restrictions.commandAllowed(k, "/login x"));
        assertTrue(restrictions.commandAllowed(k, "/email recover"));
        assertTrue(restrictions.commandAllowed(k, "/authme:email recover"));
        assertFalse(restrictions.commandAllowed(k, "/discord2fa link"));
        assertFalse(restrictions.commandAllowed(k, "/spawn"));
    }

    /** spec A3.10: before the challenge only the login step runs; no op/permission-gated command, no admin root. */
    @Test
    void awaitingLoginPluginPassesOnlyTheLoginStepNeverOpCommands() {
        AuthSession.Kind k = AuthSession.Kind.AWAITING_LOGIN_PLUGIN;
        restrictions.setLoginPlugin("AuthMe");
        owned("authme", "AuthMe");
        owned("logout", "AuthMe");
        owned("changepassword", "AuthMe");
        owned("op", "Bukkit");
        owned("lp", "LuckPerms");
        PluginCommand totp = mock(PluginCommand.class);
        Plugin authMe = mock(Plugin.class);
        when(authMe.getName()).thenReturn("AuthMe");
        when(totp.getPlugin()).thenReturn(authMe);
        when(totp.getName()).thenReturn("totp");
        when(h.server.getPluginCommand("2fa")).thenReturn(totp); // AuthMe's alias of /totp
        assertTrue(restrictions.commandAllowed(k, "/register pw pw"));
        assertTrue(restrictions.commandAllowed(k, "/2fa 123456"), "an alias counts as its command");
        assertFalse(restrictions.commandAllowed(k, "/authme forcelogin Held"), "AuthMe's op-gated admin root");
        assertFalse(restrictions.commandAllowed(k, "/authme:authme reload"));
        assertFalse(restrictions.commandAllowed(k, "/logout"));
        assertFalse(restrictions.commandAllowed(k, "/changepassword a b"));
        assertFalse(restrictions.commandAllowed(k, "/op Held"));
        assertFalse(restrictions.commandAllowed(k, "/minecraft:op Held"));
        assertFalse(restrictions.commandAllowed(k, "/lp user Held permission set *"));
        assertFalse(restrictions.commandAllowed(k, "/discord2fa release Held"));
        assertFalse(restrictions.commandAllowed(k, "/auth 1"), "nothing to verify yet");
        assertFalse(restrictions.commandAllowed(k, "/l x"), "a whitelisted label that AuthMe does not own");
        // fallback: a login-step command that no plugin owns (registered outside plugin.yml) passes, bare only
        assertTrue(restrictions.commandAllowed(k, "/captcha abc"), "unowned login-step label");
        assertFalse(restrictions.commandAllowed(k, "/x:captcha abc"), "never namespaced");
        assertFalse(restrictions.commandAllowed(k, "/spawn"), "unowned but not a login step");
        owned("login", "EvilLogin");
        assertFalse(restrictions.commandAllowed(k, "/login x"), "a /login of another plugin never passes");
    }

    @Test
    void commandEventIsCancelledWithTheKindsText() {
        hold(held, AuthSession.Kind.CHALLENGE);
        PlayerCommandPreprocessEvent blocked = new PlayerCommandPreprocessEvent(held.player, "/op Held");
        restrictions.onCommand(blocked);
        assertTrue(blocked.isCancelled());
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_COMMAND));
        PlayerCommandPreprocessEvent allowed = new PlayerCommandPreprocessEvent(held.player, "/auth 1");
        restrictions.onCommand(allowed);
        assertFalse(allowed.isCancelled());

        PlayerCommandPreprocessEvent unheld = new PlayerCommandPreprocessEvent(free.player, "/op Free");
        restrictions.onCommand(unheld);
        assertFalse(unheld.isCancelled());
    }

    @Test
    void awaitingPlayersGetNoTexts() {
        hold(held, AuthSession.Kind.AWAITING_LOGIN_PLUGIN);
        PlayerCommandPreprocessEvent e = new PlayerCommandPreprocessEvent(held.player, "/spawn");
        restrictions.onCommand(e);
        assertTrue(e.isCancelled());
        assertTrue(held.messages.isEmpty());
    }

    @Test
    void commandListIsFilteredPerKind() {
        hold(held, AuthSession.Kind.CHALLENGE);
        Collection<String> labels = new ArrayList<>(Arrays.asList("auth", "dcauth", "spawn", "discord2fa", "login"));
        h.platform.commandFilter.accept(held.player, labels);
        assertEquals(new HashSet<>(Arrays.asList("auth", "dcauth", "login")), new HashSet<>(labels));

        TestPlayer link = h.player("Link");
        hold(link, AuthSession.Kind.LINK_REQUIRED);
        Collection<String> l2 = new ArrayList<>(Arrays.asList("auth", "discord2fa", "d2fa", "spawn"));
        h.platform.commandFilter.accept(link.player, l2);
        assertEquals(new HashSet<>(Arrays.asList("discord2fa", "d2fa")), new HashSet<>(l2));

        Collection<String> l3 = new ArrayList<>(Arrays.asList("spawn", "op"));
        h.platform.commandFilter.accept(free.player, l3);
        assertEquals(2, l3.size(), "unheld players are untouched");
    }

    // ------------------------------------------------------------------ chat (async)

    @Test
    void asyncChatIsCancelledAndTheTextHopsToTheServerThread() {
        hold(held, AuthSession.Kind.CHALLENGE);
        h.scheduler.setServerThread(false);
        AsyncPlayerChatEvent e = new AsyncPlayerChatEvent(true, held.player, "hi", new HashSet<Player>());
        restrictions.onChat(e);
        assertTrue(e.isCancelled());
        assertTrue(held.messages.isEmpty(), "no Bukkit call from the chat thread");
        h.scheduler.setServerThread(true);
        h.scheduler.runPending();
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_CHAT), "the v3 chat-use-message");

        AsyncPlayerChatEvent other = new AsyncPlayerChatEvent(true, free.player, "hi", new HashSet<Player>());
        restrictions.onChat(other);
        assertFalse(other.isCancelled());
    }

    // ------------------------------------------------------------------ movement

    @Test
    void headRotationPassesBlockChangeIsTurnedBack() {
        hold(held, AuthSession.Kind.CHALLENGE);
        Location from = new Location(world, 10.5, 64, 10.5, 0f, 0f);
        PlayerMoveEvent look = new PlayerMoveEvent(held.player, from, new Location(world, 10.6, 64, 10.4, 90f, 30f));
        restrictions.onMove(look);
        assertFalse(look.isCancelled());
        assertEquals(10.6, look.getTo().getX(), 1e-9, "same block: untouched");

        PlayerMoveEvent walk = new PlayerMoveEvent(held.player, from, new Location(world, 11.5, 64, 10.5, 45f, 10f));
        restrictions.onMove(walk);
        assertEquals(10.5, walk.getTo().getX(), 1e-9);
        assertEquals(45f, walk.getTo().getYaw(), 1e-6, "keeps the new head rotation");
        assertEquals(10f, walk.getTo().getPitch(), 1e-6);

        PlayerMoveEvent fall = new PlayerMoveEvent(held.player, from, new Location(world, 10.5, 63, 10.5, 0f, 0f));
        restrictions.onMove(fall);
        assertEquals(64, fall.getTo().getY(), 1e-9, "no falling (void, flying, pushed)");

        PlayerMoveEvent freeWalk = new PlayerMoveEvent(free.player, from, new Location(world, 20, 64, 20, 0f, 0f));
        restrictions.onMove(freeWalk);
        assertEquals(20, freeWalk.getTo().getX(), 1e-9);
    }

    @Test
    void legacyMountedMoveIsCancelledWithoutTeleportingTheRider() {
        h.platform.missing.add(Capability.ADD_PASSENGER);
        hold(held, AuthSession.Kind.CHALLENGE);
        h.seat.sit(held.player);
        Entity stand = h.platform.vehicleOf(held.player);
        Location from = new Location(world, 10.5, 64, 10.5);
        PlayerMoveEvent look = new PlayerMoveEvent(held.player, from, new Location(world, 10.5, 64, 10.5, 90f, 30f));
        restrictions.onMove(look);
        assertFalse(look.isCancelled(), "rotation alone still passes");

        PlayerMoveEvent walk = new PlayerMoveEvent(held.player, from, new Location(world, 11.5, 64, 10.5, 45f, 10f));
        restrictions.onMove(walk);
        assertTrue(walk.isCancelled(), "setTo alone triggers a teleport on legacy servers");
        assertEquals(10.5, walk.getTo().getX(), 1e-9, "the destination stays blocked even if uncancelled");
        assertSame(stand, h.platform.vehicleOf(held.player));

        h.platform.dropPassenger(stand);
        PlayerMoveEvent fall = new PlayerMoveEvent(held.player, from, new Location(world, 10.5, 63, 10.5, 45f, 10f));
        restrictions.onMove(fall);
        assertFalse(fall.isCancelled(), "a tracked but dismounted player gets the normal correction");
        assertEquals(64, fall.getTo().getY(), 1e-9);
        assertEquals(45f, fall.getTo().getYaw(), 1e-6);
    }

    @Test
    void legacyAdminTeleportStillReplacesTheSeatAtTheDestination() {
        h.platform.missing.add(Capability.ADD_PASSENGER);
        hold(held, AuthSession.Kind.LINK_REQUIRED);
        h.seat.sit(held.player);
        Entity original = h.platform.vehicleOf(held.player);
        Location destination = new Location(world, 100, 70, 0);
        PlayerTeleportEvent teleport = new PlayerTeleportEvent(held.player, new Location(world, 0, 64, 0),
                destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        restrictions.onTeleport(teleport);
        assertFalse(teleport.isCancelled());
        restrictions.onTeleportDone(teleport);
        assertFalse(h.seat.hasStand(held.player));
        assertFalse(h.seat.isSeat(original));
        when(held.player.getLocation()).thenReturn(destination);
        h.scheduler.tick(1);
        assertTrue(h.seat.isSeated(held.player));
        assertEquals(2, h.platform.spawned.size());
    }

    @Test
    void blockedTextsAreRateLimited() {
        hold(held, AuthSession.Kind.CHALLENGE);
        for (int i = 0; i < 10; i++) {
            restrictions.onChat(new AsyncPlayerChatEvent(false, held.player, "hi " + i, new HashSet<Player>()));
        }
        assertEquals(1, held.count(MessageKeys.CHALLENGE_BLOCKED_CHAT));
        Location from = new Location(world, 0, 64, 0);
        restrictions.onMove(new PlayerMoveEvent(held.player, from, new Location(world, 5, 64, 0)));
        assertEquals(1, held.messages.size(), "moving is cancelled without a text, as in v3");
    }

    @Test
    void playerStartedTeleportsAreCancelledPluginTeleportsPass() {
        hold(held, AuthSession.Kind.CHALLENGE);
        Location a = new Location(world, 0, 64, 0);
        Location b = new Location(world, 100, 64, 0);
        PlayerTeleportEvent pearl = new PlayerTeleportEvent(held.player, a, b, PlayerTeleportEvent.TeleportCause.ENDER_PEARL);
        restrictions.onTeleport(pearl);
        assertTrue(pearl.isCancelled());
        PlayerTeleportEvent portal = new PlayerTeleportEvent(held.player, a, b, PlayerTeleportEvent.TeleportCause.NETHER_PORTAL);
        restrictions.onTeleport(portal);
        assertTrue(portal.isCancelled());
        PlayerTeleportEvent plugin = new PlayerTeleportEvent(held.player, a, b, PlayerTeleportEvent.TeleportCause.PLUGIN);
        restrictions.onTeleport(plugin);
        assertFalse(plugin.isCancelled(), "login plugins and admins may move a held player");
    }

    // ------------------------------------------------------------------ world, inventory, damage

    @Test
    void worldAndInventoryActionsAreCancelled() {
        hold(held, AuthSession.Kind.CHALLENGE);
        BlockBreakEvent br = new BlockBreakEvent(mock(Block.class), held.player);
        restrictions.onBlockBreak(br);
        assertTrue(br.isCancelled());

        InventoryClickEvent click = mock(InventoryClickEvent.class);
        when(click.getWhoClicked()).thenReturn(held.player);
        restrictions.onInventoryClick(click);
        verify(click).setCancelled(true);

        InventoryClickEvent freeClick = mock(InventoryClickEvent.class);
        when(freeClick.getWhoClicked()).thenReturn(free.player);
        restrictions.onInventoryClick(freeClick);
        verify(freeClick, never()).setCancelled(true);

        PlayerDropItemEvent drop = new PlayerDropItemEvent(held.player, null);
        restrictions.onDrop(drop);
        assertTrue(drop.isCancelled());
    }

    @Test
    void damageReceivedAndDealtIncludingProjectilesIsCancelled() {
        hold(held, AuthSession.Kind.CHALLENGE);
        EntityDamageEvent voidDamage = new EntityDamageEvent(held.player, EntityDamageEvent.DamageCause.VOID, 4.0);
        restrictions.onDamage(voidDamage);
        assertTrue(voidDamage.isCancelled());

        Zombie zombie = mock(Zombie.class);
        EntityDamageByEntityEvent bite = new EntityDamageByEntityEvent(zombie, held.player,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, 3.0);
        restrictions.onDamage(bite);
        assertTrue(bite.isCancelled());

        EntityDamageByEntityEvent hit = new EntityDamageByEntityEvent(held.player, free.player,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, 3.0);
        restrictions.onDamage(hit);
        assertTrue(hit.isCancelled(), "a held player deals no damage");

        Arrow arrow = mock(Arrow.class);
        when(arrow.getShooter()).thenReturn(held.player);
        EntityDamageByEntityEvent shot = new EntityDamageByEntityEvent(arrow, free.player,
                EntityDamageEvent.DamageCause.PROJECTILE, 3.0);
        restrictions.onDamage(shot);
        assertTrue(shot.isCancelled(), "nor through a projectile");

        EntityDamageByEntityEvent normal = new EntityDamageByEntityEvent(free.player, zombie,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, 3.0);
        restrictions.onDamage(normal);
        assertFalse(normal.isCancelled());

        EntityTargetEvent target = new EntityTargetEvent(zombie, held.player, EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
        restrictions.onTarget(target);
        assertTrue(target.isCancelled(), "mobs do not target a held player");

        when(held.player.getFoodLevel()).thenReturn(20);
        FoodLevelChangeEvent hunger = new FoodLevelChangeEvent(held.player, 19);
        restrictions.onFoodChange(hunger);
        assertTrue(hunger.isCancelled());
    }

    @Test
    void seatStandsAreNeverDamaged() {
        Entity stand = h.platform.spawnSeat(null);
        EntityDamageEvent boom = new EntityDamageEvent(stand, EntityDamageEvent.DamageCause.BLOCK_EXPLOSION, 10.0);
        restrictions.onDamage(boom);
        assertTrue(boom.isCancelled());
    }

    // ------------------------------------------------------------------ platform events

    @Test
    void pickupAndSwapBlockersFollowTheHeldSet() {
        hold(held, AuthSession.Kind.LINK_REQUIRED);
        assertTrue(h.platform.pickupBlocker.test(held.player));
        assertFalse(h.platform.pickupBlocker.test(free.player));
        assertTrue(h.platform.swapBlocker.test(held.player));
        assertFalse(h.platform.swapBlocker.test(free.player));
    }

    @Test
    void dismountFromTheSeatIsCancelledOnlyWhileHeld() {
        hold(held, AuthSession.Kind.CHALLENGE);
        h.seat.sit(held.player);
        Entity stand = h.platform.vehicleOf(held.player);
        assertNotNull(stand);
        assertTrue(h.platform.dismountHandler.onDismount(held.player, stand));
        assertFalse(h.platform.dismountHandler.onDismount(held.player, mock(Entity.class)), "not our seat");
        assertFalse(h.platform.dismountHandler.onDismount(free.player, stand), "not held");
        // the plugin's own eject: stand() untags first, so the handler lets it through
        h.seat.stand(held.player);
        assertFalse(h.platform.dismountHandler.onDismount(held.player, stand));
    }

    @Test
    void notifyOnlyDismountReseatsOneTickLater() {
        h.platform.dismountSupport = Platform.DismountSupport.NOTIFY_ONLY;
        restrictions.registerPlatformEvents();
        assertSame(Platform.DismountSupport.NOTIFY_ONLY, restrictions.dismountSupport());
        hold(held, AuthSession.Kind.CHALLENGE);
        h.seat.sit(held.player);
        Entity stand = h.platform.vehicleOf(held.player);
        h.platform.dropPassenger(stand); // the server performed the dismount
        h.platform.dismountHandler.onDismount(held.player, stand);
        assertFalse(h.seat.isSeated(held.player));
        h.scheduler.tick(1);
        assertTrue(h.seat.isSeated(held.player), "re-seated on the same stand");
        assertEquals(1, h.platform.spawned.size());

        TestPlayer awaiting = h.player("Awaiting");
        hold(awaiting, AuthSession.Kind.AWAITING_LOGIN_PLUGIN);
        h.platform.dismountHandler.onDismount(awaiting.player, stand);
        h.scheduler.tick(1);
        assertFalse(h.seat.hasStand(awaiting.player), "AWAITING_LOGIN_PLUGIN never sits");
    }

    @Test
    void noDismountEventReseatsFromTheMoveHandler() {
        h.platform.dismountSupport = Platform.DismountSupport.NONE;
        restrictions.registerPlatformEvents();
        hold(held, AuthSession.Kind.CHALLENGE);
        h.seat.sit(held.player);
        Entity stand = h.platform.vehicleOf(held.player);
        h.platform.dropPassenger(stand);
        restrictions.onMove(new PlayerMoveEvent(held.player, new Location(world, 0, 64, 0), new Location(world, 2, 64, 0)));
        assertTrue(h.seat.isSeated(held.player));
        assertEquals(1, h.platform.spawned.size());
    }

    @Test
    void handlersCreateNoStateForUnheldPlayers() {
        h.scheduler.setServerThread(false);
        restrictions.onMove(new PlayerMoveEvent(free.player, new Location(world, 0, 64, 0), new Location(world, 5, 64, 0)));
        restrictions.onChat(new AsyncPlayerChatEvent(true, free.player, "x", new HashSet<Player>()));
        restrictions.onCommand(new PlayerCommandPreprocessEvent(free.player, "/spawn"));
        h.scheduler.setServerThread(true);
        h.scheduler.runPending();
        assertTrue(free.messages.isEmpty());
        assertEquals(0, restrictions.textStateSize(), "no per-player state for unheld players (v3 defect 10)");
        assertEquals(0, h.sessions.size());
        assertEquals(0, h.scheduler.pendingSyncCount());
    }

    // ------------------------------------------------------------------ Discord2FA 3 whitelists and texts (A4)

    private static Block block(org.bukkit.Material type) {
        Block b = mock(Block.class);
        when(b.getType()).thenReturn(type);
        return b;
    }

    @Test
    void v3WhitelistsLetAChallengePlayerDoExactlyTheListedThing() {
        h.spec.whitelists = new Settings.Whitelists(Java8.listOf("Hello"), Java8.listOf("STONE"),
                Java8.listOf("STONE"), null, null, Java8.listOf("PHYSICAL"), null);
        h.apply();
        hold(held, AuthSession.Kind.CHALLENGE);
        AsyncPlayerChatEvent hello = new AsyncPlayerChatEvent(false, held.player, "Hello", new HashSet<Player>());
        restrictions.onChat(hello);
        assertFalse(hello.isCancelled(), "exact whitelisted word");
        AsyncPlayerChatEvent hi = new AsyncPlayerChatEvent(false, held.player, "hello", new HashSet<Player>());
        restrictions.onChat(hi);
        assertTrue(hi.isCancelled(), "v3 compared the chat message exactly");

        BlockBreakEvent stone = new BlockBreakEvent(block(org.bukkit.Material.STONE), held.player);
        restrictions.onBlockBreak(stone);
        assertFalse(stone.isCancelled());
        restrictions.lastTextResetForTests(held.id); // the chat text above started the 1 s rate limit
        BlockBreakEvent dirt = new BlockBreakEvent(block(org.bukkit.Material.DIRT), held.player);
        restrictions.onBlockBreak(dirt);
        assertTrue(dirt.isCancelled());
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_BREAK), "the v3 block-break-message");

        TestPlayer link = h.player("Link");
        hold(link, AuthSession.Kind.LINK_REQUIRED);
        BlockBreakEvent linkStone = new BlockBreakEvent(block(org.bukkit.Material.STONE), link.player);
        restrictions.onBlockBreak(linkStone);
        assertTrue(linkStone.isCancelled(), "whitelists apply to players waiting for verification only");
        AsyncPlayerChatEvent linkHello = new AsyncPlayerChatEvent(false, link.player, "Hello", new HashSet<Player>());
        restrictions.onChat(linkHello);
        assertTrue(linkHello.isCancelled());
    }

    @Test
    void v3EventTextsPerActionAndSilentOtherwise() {
        hold(held, AuthSession.Kind.CHALLENGE);
        restrictions.onBlockPlace(new BlockPlaceEvent(block(org.bukkit.Material.DIRT), null, block(org.bukkit.Material.DIRT),
                null, held.player, true));
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_PLACE), held.messages.toString());
        held.messages.clear();
        restrictions.lastTextResetForTests(held.id);
        restrictions.onDrop(new PlayerDropItemEvent(held.player, null));
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_DROP), held.messages.toString());
        held.messages.clear();
        restrictions.lastTextResetForTests(held.id);
        InventoryClickEvent click = mock(InventoryClickEvent.class);
        when(click.getWhoClicked()).thenReturn(held.player);
        restrictions.onInventoryClick(click);
        verify(click).setCancelled(true);
        assertTrue(held.messages.isEmpty(), "v3 had no text for inventory clicks: " + held.messages);
        PlayerCommandPreprocessEvent cmd = new PlayerCommandPreprocessEvent(held.player, "/spawn");
        restrictions.onCommand(cmd);
        assertTrue(cmd.isCancelled());
        assertTrue(held.got(MessageKeys.CHALLENGE_BLOCKED_COMMAND), "the v3 command-use-message");
    }

    @Test
    void enableIsTheV3NameOfLinkAndDcaIsAMainLabel() {
        AuthSession.Kind k = AuthSession.Kind.LINK_REQUIRED;
        assertTrue(restrictions.commandAllowed(k, "/discord2fa enable"));
        assertTrue(restrictions.commandAllowed(k, "/dca ENABLE"));
        assertFalse(restrictions.commandAllowed(k, "/dca disable"));
        assertFalse(restrictions.commandAllowed(AuthSession.Kind.CHALLENGE, "/dca removeFromCheck Held"));
    }
}
