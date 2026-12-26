package io.github.eylexlive.discord2fa.discord;

import com.neovisionaries.ws.client.ProxySettings;
import com.neovisionaries.ws.client.WebSocketFactory;
import okhttp3.Credentials;
import okhttp3.OkHttpClient;

import java.net.InetSocketAddress;
import java.net.Proxy;

/**
 * Applies {@code bot-proxy.*} (spec A3.8, hardening) to BOTH of JDA's connections, checked with javap against the
 * JDA 6.7.0 dependency set:
 * <ul>
 *   <li>REST: JDA uses the {@code OkHttpClient} given to {@code JDABuilder.setHttpClient} (OkHttp 5.5.0):
 *       {@code OkHttpClient.Builder.proxy(java.net.Proxy)} and {@code proxyAuthenticator(okhttp3.Authenticator)}
 *       ({@code Credentials.basic}).</li>
 *   <li>Gateway: JDA uses the {@code WebSocketFactory} given to {@code JDABuilder.setWebsocketFactory}
 *       (nv-websocket-client 2.14): {@code getProxySettings().setHost/setPort/setCredentials}; its proxy handshake
 *       ({@code ProxyHandshaker}) is HTTP CONNECT only.</li>
 * </ul>
 * HTTP: both talk to the configured proxy directly; the target host name travels in the CONNECT line, so the proxy
 * resolves it (only the proxy's own host name is resolved locally). SOCKS5: both talk to a {@link ProxyBridge} on
 * 127.0.0.1, which speaks SOCKS5 with remote DNS (see {@link Socks5}) and authenticates them with a per-start
 * secret. Nothing here logs the user name or password.
 */
final class ProxyWiring {

    private ProxyWiring() {
    }

    /** Where both clients connect and with which credentials (the bridge for SOCKS5, the proxy for HTTP). */
    static final class Endpoint {
        final String host;
        final int port;
        final String user;
        final String password;

        Endpoint(String host, int port, String user, String password) {
            this.host = host;
            this.port = port;
            this.user = user == null ? "" : user;
            this.password = password == null ? "" : password;
        }

        @Override
        public String toString() {
            return host + ":" + port + (user.isEmpty() ? "" : " (with credentials)");
        }
    }

    /**
     * @param config the proxy settings
     * @param bridge the running SOCKS5 bridge (required for SOCKS5, ignored otherwise)
     * @return the HTTP CONNECT endpoint, or null for {@link ProxyConfig.Type#NONE}
     */
    static Endpoint endpoint(ProxyConfig config, ProxyBridge bridge) {
        if (config == null || !config.enabled()) {
            return null;
        }
        if (config.type() == ProxyConfig.Type.SOCKS5) {
            if (bridge == null) {
                throw new IllegalStateException("SOCKS5 needs the proxy bridge");
            }
            return new Endpoint("127.0.0.1", bridge.port(), bridge.user(), bridge.secret());
        }
        return new Endpoint(config.host(), config.port(), config.username(), config.password());
    }

    /** Points the REST client at {@code endpoint} (unchanged builder for null). */
    static OkHttpClient.Builder apply(OkHttpClient.Builder builder, Endpoint endpoint) {
        if (endpoint == null) {
            return builder;
        }
        builder.proxy(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(endpoint.host, endpoint.port)));
        if (!endpoint.user.isEmpty()) {
            String header = Credentials.basic(endpoint.user, endpoint.password);
            builder.proxyAuthenticator((route, response) -> {
                if (header.equals(response.request().header("Proxy-Authorization"))) {
                    return null; // already tried: wrong credentials, give up instead of looping
                }
                return response.request().newBuilder().header("Proxy-Authorization", header).build();
            });
        }
        return builder;
    }

    /** @return a gateway websocket factory using {@code endpoint}, or null for no proxy (JDA's default) */
    static WebSocketFactory websocketFactory(Endpoint endpoint) {
        if (endpoint == null) {
            return null;
        }
        WebSocketFactory factory = new WebSocketFactory();
        ProxySettings proxy = factory.getProxySettings();
        proxy.setHost(endpoint.host).setPort(endpoint.port);
        if (!endpoint.user.isEmpty()) {
            proxy.setCredentials(endpoint.user, endpoint.password);
        }
        return factory;
    }
}
