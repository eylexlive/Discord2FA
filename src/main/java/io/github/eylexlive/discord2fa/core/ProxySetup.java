package io.github.eylexlive.discord2fa.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Result of the proxy detection (spec A3.2, hardening) and the console text built from it. Bukkit-free: the
 * server-facing reading lives in {@code compat.ProxyDetector}; this class only holds what was found and decides
 * what to print, so both are unit-testable.
 *
 * <p>Why it matters: Discord2FA holds a player on ONE server. Behind BungeeCord or Velocity the proxy considers the
 * player logged in as soon as the backend lets them in, so {@code /server} (or a proxy-side login plugin sending
 * them on) reaches a backend without Discord2FA, and a backend that accepts connections directly (not only from
 * the proxy) can be joined with any name and forwarded data.
 */
public final class ProxySetup {

    /** Nothing detected. */
    public static final ProxySetup NONE = new ProxySetup(false, false, true, false, Collections.<String>emptyList(),
            Collections.<String>emptyList());

    private final boolean bungeeCord;
    private final boolean velocity;
    private final boolean serverOnlineMode;
    private final boolean publicBind;
    private final List<String> sources;
    private final List<String> unreadable;

    /**
     * @param bungeeCord       spigot.yml {@code settings.bungeecord: true}
     * @param velocity         Paper velocity forwarding enabled (paper.yml or config/paper-global.yml)
     * @param serverOnlineMode {@code server.properties online-mode} as the server reports it
     * @param publicBind       the server binds to every interface ({@code server-ip} empty / wildcard) or to a
     *                         non-loopback, non-private address
     * @param sources          files whose proxy setting was read (for the log), e.g. {@code spigot.yml}
     * @param unreadable       candidate files that exist but could not be read (logged; detection is defensive)
     */
    public ProxySetup(boolean bungeeCord, boolean velocity, boolean serverOnlineMode, boolean publicBind,
                      List<String> sources, List<String> unreadable) {
        this.bungeeCord = bungeeCord;
        this.velocity = velocity;
        this.serverOnlineMode = serverOnlineMode;
        this.publicBind = publicBind;
        this.sources = Java8.unmodifiableCopy(sources == null ? Collections.<String>emptyList() : sources);
        this.unreadable = Java8.unmodifiableCopy(unreadable == null ? Collections.<String>emptyList() : unreadable);
    }

    public boolean bungeeCord() {
        return bungeeCord;
    }

    public boolean velocity() {
        return velocity;
    }

    public boolean serverOnlineMode() {
        return serverOnlineMode;
    }

    public boolean publicBind() {
        return publicBind;
    }

    public List<String> sources() {
        return sources;
    }

    public List<String> unreadable() {
        return unreadable;
    }

    /** @return true if the server is set up as a proxy backend */
    public boolean detected() {
        return bungeeCord || velocity;
    }

    /** @return e.g. {@code "BungeeCord (spigot.yml)"}, {@code "Velocity (config/paper-global.yml)"}, or {@code "none"} */
    public String describe() {
        List<String> kinds = new ArrayList<>();
        if (bungeeCord) {
            kinds.add("BungeeCord");
        }
        if (velocity) {
            kinds.add("Velocity");
        }
        if (kinds.isEmpty()) {
            return "none";
        }
        return String.join(" + ", kinds) + (sources.isEmpty() ? "" : " (" + String.join(", ", sources) + ")");
    }

    /**
     * @return true for the extra warning of A3.2: offline mode, proxy forwarding on, and a public bind (the backend
     * is probably reachable without the proxy; only a firewall can say otherwise)
     */
    public boolean directAccessRisk() {
        return detected() && !serverOnlineMode && publicBind;
    }

    /**
     * Console lines for the enable log. Not detected → empty. Detected and not acknowledged → the loud block
     * (printed on EVERY start while {@code proxy-acknowledged} is false; protection is never switched off).
     * Acknowledged → one short line, plus the direct-access warning if it applies.
     *
     * @param acknowledged {@code proxy-acknowledged}
     * @return the lines, never null
     */
    public List<String> consoleLines(boolean acknowledged) {
        List<String> out = new ArrayList<>();
        if (!detected()) {
            return out;
        }
        if (acknowledged) {
            out.add("Proxy backend detected (" + describe() + "); proxy-acknowledged is true.");
            if (directAccessRisk()) {
                out.add("This backend runs in offline mode and listens on a public address: make sure only the proxy"
                        + " can connect to it (firewall), otherwise anyone can join with any name.");
            }
            return out;
        }
        String bar = "##########################################################################";
        out.add(bar);
        out.add("#  DISCORD2FA: THIS SERVER IS A PROXY BACKEND (" + describe() + ")");
        out.add("#");
        out.add("#  Discord2FA protects only the server it is installed on. Behind BungeeCord or");
        out.add("#  Velocity a held player can switch to another backend with /server (or be sent");
        out.add("#  there by a proxy-side login plugin) and skip the Discord check there.");
        out.add("#");
        out.add("#  Required:");
        out.add("#   1. Install Discord2FA on EVERY backend server of the network, all using the");
        out.add("#      same MySQL database (mysql.enabled: true) so links are shared.");
        out.add("#   2. Make sure no backend can be reached directly, only through the proxy");
        out.add("#      (bind it to 127.0.0.1 / a private address, or firewall its port).");
        if (directAccessRisk()) {
            out.add("#");
            out.add("#  WARNING: this backend runs in offline mode and listens on a public address.");
            out.add("#  If its port is reachable from the internet, anyone can join it directly with");
            out.add("#  any name (including a staff member's).");
        }
        out.add("#");
        out.add("#  Protection stays ON. When every backend is secured, set");
        out.add("#  proxy-acknowledged: true in config.yml to shorten this message.");
        out.add(bar);
        return out;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ProxySetup)) {
            return false;
        }
        ProxySetup that = (ProxySetup) o;
        return bungeeCord == that.bungeeCord && velocity == that.velocity && serverOnlineMode == that.serverOnlineMode
                && publicBind == that.publicBind && sources.equals(that.sources) && unreadable.equals(that.unreadable);
    }

    @Override
    public int hashCode() {
        return Objects.hash(bungeeCord, velocity, serverOnlineMode, publicBind, sources, unreadable);
    }

    @Override
    public String toString() {
        return "ProxySetup[" + describe() + ", onlineMode=" + serverOnlineMode + ", publicBind=" + publicBind + "]";
    }
}
