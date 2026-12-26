package io.github.eylexlive.discord2fa.compat;

import io.github.eylexlive.discord2fa.config.YamlFiles;
import io.github.eylexlive.discord2fa.core.ProxySetup;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Defensive proxy-backend detection (spec A3.2, hardening), read once at enable. Nothing here can fail the
 * enable: every source is optional, every error is logged at FINE (unreadable files are listed in the result).
 *
 * <p>Sources, in this order (the first one that answers wins per setting, all are reported):
 * <ul>
 *   <li>BungeeCord: {@code Server.spigot().getConfig()} {@code settings.bungeecord} (Spigot API, a method of the
 *       class {@code Server$Spigot} on every matrix version, javap; it is the live spigot.yml, also when the file
 *       was moved with {@code --spigot-settings}); fallback: {@code spigot.yml} in the working directory.</li>
 *   <li>Velocity, Paper 1.19+: {@code config/paper-global.yml} {@code proxies.velocity.enabled}.</li>
 *   <li>Velocity, Paper 1.13-1.18: {@code paper.yml} {@code settings.velocity-support.enabled}.</li>
 * </ul>
 * The Paper file names and keys are not in any API jar (Paper API is outside the matrix); they come from Paper's
 * documentation and default files as remembered and are NOT verified here: a server that keeps them elsewhere
 * (custom {@code --paper-settings-directory}) is reported as "no Velocity". Files are read as UTF-8 text through
 * {@link YamlFiles} relative to the server's working directory (where Paper resolves its relative defaults).
 *
 * <p>Public bind: {@code server-ip} empty or a wildcard → public; a literal loopback, site-local or link-local
 * address → not public; anything else (a host name) → public (no DNS lookup is made).
 */
final class ProxyDetector {

    static final String SPIGOT_YML = "spigot.yml";
    static final String PAPER_GLOBAL_YML = "config/paper-global.yml";
    static final String PAPER_YML = "paper.yml";

    private ProxyDetector() {
    }

    static ProxySetup detect(Server server, File root, Logger logger) {
        List<String> sources = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        boolean bungee = false;
        Boolean live = null;
        try {
            Server.Spigot spigot = server.spigot();
            YamlConfiguration config = spigot == null ? null : spigot.getConfig();
            if (config != null) {
                live = config.getBoolean("settings.bungeecord", false);
            }
        } catch (Throwable t) { // UnsupportedOperationException (API default body), linkage errors on odd forks
            logger.log(Level.FINE, "Proxy detection: Server.spigot().getConfig() unavailable", t);
        }
        if (live != null) {
            bungee = live;
            sources.add(SPIGOT_YML);
        } else {
            Boolean file = readBoolean(new File(root, SPIGOT_YML), "settings.bungeecord", unreadable, logger);
            if (file != null) {
                bungee = file;
                sources.add(SPIGOT_YML);
            }
        }
        boolean velocity = false;
        Boolean modern = readBoolean(new File(root, PAPER_GLOBAL_YML), "proxies.velocity.enabled", unreadable, logger);
        if (modern != null) {
            sources.add(PAPER_GLOBAL_YML);
            velocity = modern;
        }
        Boolean legacy = readBoolean(new File(root, PAPER_YML), "settings.velocity-support.enabled", unreadable, logger);
        if (legacy != null) {
            sources.add(PAPER_YML);
            velocity = velocity || legacy;
        }
        boolean online = true;
        boolean publicBind = true;
        try {
            online = server.getOnlineMode();
            publicBind = isPublicBind(server.getIp());
        } catch (RuntimeException e) {
            logger.log(Level.FINE, "Proxy detection: online-mode / server-ip unavailable", e);
        }
        // only the sources that actually enabled something are named in the description
        List<String> named = new ArrayList<>();
        if (bungee) {
            named.add(SPIGOT_YML);
        }
        if (velocity) {
            if (Boolean.TRUE.equals(modern)) {
                named.add(PAPER_GLOBAL_YML);
            }
            if (Boolean.TRUE.equals(legacy)) {
                named.add(PAPER_YML);
            }
        }
        logger.fine("Proxy detection read " + sources + "; bungeecord=" + bungee + ", velocity=" + velocity
                + (unreadable.isEmpty() ? "" : ", unreadable " + unreadable));
        return new ProxySetup(bungee, velocity, online, publicBind, named, unreadable);
    }

    /** @return the boolean at {@code path}, or null if the file is absent, unreadable or has no boolean there */
    static Boolean readBoolean(File file, String path, List<String> unreadable, Logger logger) {
        if (!file.isFile()) {
            return null;
        }
        try {
            YamlConfiguration yaml = YamlFiles.load(file);
            Object value = yaml.get(path);
            if (value instanceof Boolean) {
                return (Boolean) value;
            }
            if (value instanceof String) {
                String s = ((String) value).trim().toLowerCase(Locale.ROOT);
                if (s.equals("true") || s.equals("false")) {
                    return Boolean.valueOf(s);
                }
            }
            return value == null ? null : Boolean.FALSE;
        } catch (Exception e) {
            unreadable.add(file.getName());
            logger.fine("Proxy detection: " + file.getName() + " could not be read (" + YamlFiles.errorPosition(e) + ")");
            return null;
        }
    }

    /** @return true unless {@code ip} is a literal loopback / site-local / link-local address */
    static boolean isPublicBind(String ip) {
        String s = ip == null ? "" : ip.trim();
        if (s.isEmpty() || s.equals("0.0.0.0") || s.equals("::") || s.equals("*")) {
            return true;
        }
        boolean literal = s.matches("[0-9.]+") || s.contains(":"); // IPv4 literal or IPv6 literal (host names have no ':')
        if (!literal) {
            return true; // a host name: no DNS lookup here
        }
        try {
            InetAddress a = InetAddress.getByName(s.replace("[", "").replace("]", ""));
            if (a.isAnyLocalAddress()) {
                return true;
            }
            return !(a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress());
        } catch (Exception e) {
            return true;
        }
    }
}
