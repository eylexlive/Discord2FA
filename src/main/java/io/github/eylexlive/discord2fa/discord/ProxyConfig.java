package io.github.eylexlive.discord2fa.discord;

import java.util.Objects;

/**
 * Outbound proxy of the bot ({@code bot-proxy.*}, spec A3.8, hardening). Bukkit-free mirror of
 * {@code Settings.BotProxy}, so the gateway does not depend on config classes. Stored as given (Settings already
 * validated it); {@link #toString()} never shows the user name or password.
 *
 * @param type     NONE / HTTP / SOCKS5
 * @param host     proxy host
 * @param port     proxy port
 * @param username user name, empty = no authentication
 * @param password password (never log it)
 */
public final class ProxyConfig {

    /** Proxy kinds. */
    public enum Type {
        NONE, HTTP, SOCKS5
    }

    /** No proxy. */
    public static final ProxyConfig NONE = new ProxyConfig(Type.NONE, "", 0, "", "");

    private final Type type;
    private final String host;
    private final int port;
    private final String username;
    private final String password;

    public ProxyConfig(Type type, String host, int port, String username, String password) {
        this.type = type == null ? Type.NONE : type;
        this.host = host == null ? "" : host;
        this.port = port;
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
    }

    public Type type() {
        return type;
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String username() {
        return username;
    }

    public String password() {
        return password;
    }

    /** @return true for HTTP or SOCKS5 */
    public boolean enabled() {
        return type != Type.NONE;
    }

    /** @return true if a user name is set (proxy authentication) */
    public boolean hasCredentials() {
        return !username.isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ProxyConfig)) {
            return false;
        }
        ProxyConfig that = (ProxyConfig) o;
        return type == that.type && port == that.port && host.equals(that.host) && username.equals(that.username)
                && password.equals(that.password);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, host, port, username, password);
    }

    @Override
    public String toString() {
        return "ProxyConfig[type=" + type + ", host=" + host + ", port=" + port + ", auth="
                + (username.isEmpty() ? "none" : "<hidden>") + "]";
    }
}
