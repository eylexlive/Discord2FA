package io.github.eylexlive.discord2fa.hook;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.objects.managers.AccountLinkManager;
import github.scarsz.discordsrv.objects.managers.link.file.AbstractFileAccountLinkManager;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/**
 * {@link DiscordSrvAccess} backed by DiscordSRV's API. Only members present (same descriptor) in DiscordSRV 1.29.0
 * and 1.30.5 are used (javap, docs/v4-notes/E.md B.1); the API matrix resolves them against the pinned 1.29.0 jar.
 * Created only through {@link #create()}, inside a {@code catch (LinkageError)} in {@link DiscordSrvHook}, so the
 * hook itself loads without DiscordSRV.
 */
final class DiscordSrvApiAccess implements DiscordSrvAccess {

    private DiscordSrvApiAccess() {
    }

    /** @return a new access object; throws {@link LinkageError} if DiscordSRV's classes cannot be linked */
    static DiscordSrvAccess create() {
        return new DiscordSrvApiAccess();
    }

    @Override
    public Snapshot snapshot() {
        // JavaPlugin.getPlugin(DiscordSRV.class): the instance of the class this hook is linked to. After a
        // plugin-manager reload of DiscordSRV that is the old, disabled instance (a new class loader cannot be
        // reached without reflection), so the hook fails closed until Discord2FA is restarted too.
        final DiscordSRV plugin = DiscordSRV.getPlugin();
        if (plugin == null || !plugin.isEnabled()) {
            return Snapshot.of(replacedBy(plugin) ? State.REPLACED : State.DISABLED);
        }
        if (!DiscordSRV.isReady) {
            return Snapshot.of(State.NOT_READY);
        }
        final AccountLinkManager manager = plugin.getAccountLinkManager();
        if (manager == null) {
            return Snapshot.of(State.NO_MANAGER);
        }
        boolean fileBackend = manager instanceof AbstractFileAccountLinkManager;
        return Snapshot.ready(plugin.getLogger(), fileBackend, new Query() {
            @Override
            public String discordId(UUID playerId) {
                try {
                    return manager.getDiscordIdBypassCache(playerId);
                } catch (AbstractMethodError | NoSuchMethodError e) {
                    return manager.getDiscordId(playerId);
                }
            }

            @Override
            public boolean stillReady() {
                return plugin.isEnabled() && DiscordSRV.isReady;
            }
        });
    }

    /** Failure path only: is another, different plugin instance registered under DiscordSRV's name? */
    private static boolean replacedBy(DiscordSRV old) {
        if (old == null) {
            return false;
        }
        try {
            Plugin current = Bukkit.getPluginManager().getPlugin(old.getName());
            return current != null && current != old;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
