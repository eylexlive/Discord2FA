package io.github.eylexlive.discord2fa.discord;

import com.neovisionaries.ws.client.ProxySettings;
import com.neovisionaries.ws.client.WebSocketFactory;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Outbound proxy of the bot (spec A3.8, hardening). Offline: the "SOCKS5 proxy" is a fake on 127.0.0.1 that records
 * the handshake; no Discord host is contacted (the fake answers instead of connecting anywhere).
 */
class ProxyTest {

    private static final String SECRET_PASSWORD = "pa55-w0rd-never-logged";

    // ------------------------------------------------------------------ SOCKS5 codec

    @Test
    void socks5SendsTheHostNameForRemoteDnsAndAuthenticates() throws Exception {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        byte[] replies = {
                5, 2,                       // method: user/password
                1, 0,                       // auth ok
                5, 0, 0, 1, 10, 0, 0, 1, 0x01, (byte) 0xBB // CONNECT ok, bound 10.0.0.1:443
        };
        Socks5.connect(new ByteArrayInputStream(replies), sent, "gateway.discord.gg", 443, "bob", "pw");
        byte[] host = "gateway.discord.gg".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.write(new byte[]{5, 2, 0, 2});
        expected.write(new byte[]{1, 3});
        expected.write("bob".getBytes(StandardCharsets.UTF_8));
        expected.write(2);
        expected.write("pw".getBytes(StandardCharsets.UTF_8));
        expected.write(new byte[]{5, 1, 0, Socks5.ATYP_DOMAIN, (byte) host.length});
        expected.write(host);
        expected.write(new byte[]{0x01, (byte) 0xBB});
        assertArrayEquals(expected.toByteArray(), sent.toByteArray(), "address type 3: the proxy resolves the name");
    }

    @Test
    void socks5WithoutCredentialsOffersOnlyNoAuth() throws Exception {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        byte[] replies = {5, 0, 5, 0, 0, 3, 3, 'a', 'b', 'c', 0, 80};
        Socks5.connect(new ByteArrayInputStream(replies), sent, "discord.com", 443, "", "");
        byte[] out = sent.toByteArray();
        assertArrayEquals(new byte[]{5, 1, 0}, java.util.Arrays.copyOf(out, 3));
        assertEquals(Socks5.ATYP_DOMAIN, out[6]);
    }

    @Test
    void socks5FailuresNameTheStepButNeverThePassword() {
        IOException wrongAuth = assertThrows(IOException.class, () -> Socks5.connect(
                new ByteArrayInputStream(new byte[]{5, 2, 1, 1}), new ByteArrayOutputStream(), "discord.com", 443,
                "bob", SECRET_PASSWORD));
        assertFalse(wrongAuth.getMessage().contains(SECRET_PASSWORD));
        IOException refused = assertThrows(IOException.class, () -> Socks5.connect(
                new ByteArrayInputStream(new byte[]{5, 0, 5, 4, 0, 1, 0, 0, 0, 0, 0, 0}), new ByteArrayOutputStream(),
                "discord.com", 443, "", ""));
        assertTrue(refused.getMessage().contains("reply 4"), refused.getMessage());
        assertThrows(IOException.class, () -> Socks5.connect(new ByteArrayInputStream(new byte[]{5, 2}),
                new ByteArrayOutputStream(), "discord.com", 443, "", ""), "proxy wants a password we do not have");
        assertThrows(IOException.class, () -> Socks5.connect(new ByteArrayInputStream(new byte[]{4, 0}),
                new ByteArrayOutputStream(), "discord.com", 443, "", ""), "not a SOCKS5 server");
    }

    // ------------------------------------------------------------------ bridge (loopback only)

    /** A fake SOCKS5 server on 127.0.0.1: checks the handshake, records the target, then echoes the tunnel. */
    private static final class FakeSocks implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        final CompletableFuture<String> target = new CompletableFuture<>();
        final CompletableFuture<String> credentials = new CompletableFuture<>();
        volatile int addressType = -1;

        FakeSocks() throws IOException {
            Thread t = new Thread(this::serve, "fake-socks");
            t.setDaemon(true);
            t.start();
        }

        private void serve() {
            try (Socket s = server.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                in.readUnsignedByte();
                int n = in.readUnsignedByte();
                in.readFully(new byte[n]);
                out.write(new byte[]{5, 2});
                in.readUnsignedByte();
                byte[] user = new byte[in.readUnsignedByte()];
                in.readFully(user);
                byte[] pass = new byte[in.readUnsignedByte()];
                in.readFully(pass);
                credentials.complete(new String(user, StandardCharsets.UTF_8) + ":" + new String(pass, StandardCharsets.UTF_8));
                out.write(new byte[]{1, 0});
                in.readUnsignedByte();
                in.readUnsignedByte();
                in.readUnsignedByte();
                addressType = in.readUnsignedByte();
                byte[] host = new byte[in.readUnsignedByte()];
                in.readFully(host);
                int port = in.readUnsignedShort();
                target.complete(new String(host, StandardCharsets.US_ASCII) + ":" + port);
                out.write(new byte[]{5, 0, 0, 1, 127, 0, 0, 1, 0, 0});
                out.flush();
                byte[] buf = new byte[64];
                int r;
                while ((r = in.read(buf)) > 0) {
                    out.write(buf, 0, r);
                    out.flush();
                }
            } catch (IOException ignored) {
                // test ends
            }
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    private static String connect(Socket s, String target, String authHeader) throws IOException {
        OutputStream out = s.getOutputStream();
        String head = "CONNECT " + target + " HTTP/1.1\r\nHost: " + target + "\r\n"
                + (authHeader == null ? "" : "Proxy-Authorization: " + authHeader + "\r\n") + "\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        InputStream in = s.getInputStream();
        StringBuilder line = new StringBuilder();
        int b;
        while ((b = in.read()) >= 0 && b != '\n') {
            line.append((char) b);
        }
        // skip the rest of the response head
        int state = 0;
        while (state < 2 && (b = in.read()) >= 0) {
            state = b == '\n' ? state + 1 : (b == '\r' ? state : 0);
        }
        return line.toString().trim();
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theBridgeTunnelsThroughSocks5WithRemoteDnsAndTheOwnersCredentials() throws Exception {
        List<LogRecord> logs = new ArrayList<>();
        Logger logger = capture(logs);
        try (FakeSocks socks = new FakeSocks();
             ProxyBridge bridge = ProxyBridge.start("127.0.0.1", socks.port(), "owner", SECRET_PASSWORD, logger);
             Socket client = new Socket()) {
            client.connect(new InetSocketAddress("127.0.0.1", bridge.port()), 5000);
            client.setSoTimeout(5000);
            assertEquals("HTTP/1.1 200 Connection established",
                    connect(client, "gateway.discord.gg:443", basic(bridge.user(), bridge.secret())));
            assertEquals("gateway.discord.gg:443", socks.target.get(5, TimeUnit.SECONDS));
            assertEquals(Socks5.ATYP_DOMAIN, socks.addressType, "remote DNS: the name reaches the proxy unresolved");
            assertEquals("owner:" + SECRET_PASSWORD, socks.credentials.get(5, TimeUnit.SECONDS));
            client.getOutputStream().write("ping".getBytes(StandardCharsets.US_ASCII));
            byte[] echo = new byte[4];
            new DataInputStream(client.getInputStream()).readFully(echo);
            assertEquals("ping", new String(echo, StandardCharsets.US_ASCII), "bytes flow through the tunnel");
        }
        for (LogRecord r : logs) {
            assertFalse(String.valueOf(r.getMessage()).contains(SECRET_PASSWORD), "password never logged");
        }
    }

    @Test
    void theBridgeRefusesStrangersOtherHostsAndOtherPorts() throws Exception {
        try (ProxyBridge bridge = ProxyBridge.start("127.0.0.1", 9, "", "", Logger.getAnonymousLogger())) {
            assertTrue(bridge.server().getInetAddress().isLoopbackAddress(), "loopback only");
            try (Socket s = open(bridge)) {
                assertTrue(connect(s, "discord.com:443", null).startsWith("HTTP/1.1 407"), "no secret, no tunnel");
            }
            try (Socket s = open(bridge)) {
                assertTrue(connect(s, "discord.com:443", basic(bridge.user(), "guess")).startsWith("HTTP/1.1 407"));
            }
            try (Socket s = open(bridge)) {
                assertTrue(connect(s, "example.com:443", basic(bridge.user(), bridge.secret())).startsWith("HTTP/1.1 403"),
                        "not an open relay");
            }
            try (Socket s = open(bridge)) {
                assertTrue(connect(s, "discord.com:22", basic(bridge.user(), bridge.secret())).startsWith("HTTP/1.1 403"));
            }
            long until = System.currentTimeMillis() + 3000;
            while (bridge.openSockets() > 0 && System.currentTimeMillis() < until) {
                Thread.sleep(10);
            }
            assertEquals(0, bridge.openSockets(), "refused connections leave no socket open");
        }
        assertTrue(ProxyBridge.allowed("gateway-us-east1-b.discord.gg", 443));
        assertTrue(ProxyBridge.allowed("cdn.discordapp.com.", 443));
        assertFalse(ProxyBridge.allowed("discord.com.evil.net", 443));
        assertFalse(ProxyBridge.allowed("evildiscord.com", 443));
    }

    @Test
    void closingTheBridgeStopsItsThreads() throws Exception {
        ProxyBridge bridge = ProxyBridge.start("127.0.0.1", 9, "", "", Logger.getAnonymousLogger());
        int port = bridge.port();
        bridge.close();
        assertTrue(bridge.isClosed());
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline && proxyThreadsAlive()) {
            Thread.sleep(20);
        }
        assertFalse(proxyThreadsAlive(), "no Discord2FA-Discord-Proxy thread survives close()");
        assertThrows(IOException.class, () -> {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", port), 500);
            }
        });
    }

    private static boolean proxyThreadsAlive() {
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith("Discord2FA-Discord-Proxy-")) {
                return true;
            }
        }
        return false;
    }

    private static Socket open(ProxyBridge bridge) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", bridge.port()), 5000);
        s.setSoTimeout(5000);
        return s;
    }

    // ------------------------------------------------------------------ wiring of both JDA clients

    @Test
    void httpProxyIsAppliedToRestAndGatewayWithCredentials() throws Exception {
        ProxyConfig config = new ProxyConfig(ProxyConfig.Type.HTTP, "proxy.example", 3128, "bob", SECRET_PASSWORD);
        ProxyWiring.Endpoint endpoint = ProxyWiring.endpoint(config, null);
        OkHttpClient http = ProxyWiring.apply(new OkHttpClient.Builder(), endpoint).build();
        assertEquals(Proxy.Type.HTTP, http.proxy().type());
        InetSocketAddress address = (InetSocketAddress) http.proxy().address();
        assertEquals("proxy.example", address.getHostString());
        assertEquals(3128, address.getPort());
        Request original = new Request.Builder().url("https://discord.com/api/v10/gateway").build();
        Response challenge = new Response.Builder().request(original).protocol(Protocol.HTTP_1_1).code(407)
                .message("Proxy Authentication Required").build();
        Request authed = http.proxyAuthenticator().authenticate(null, challenge);
        assertNotNull(authed);
        assertEquals(basic("bob", SECRET_PASSWORD), authed.header("Proxy-Authorization"));
        Response again = new Response.Builder().request(authed).protocol(Protocol.HTTP_1_1).code(407)
                .message("Proxy Authentication Required").build();
        assertNull(http.proxyAuthenticator().authenticate(null, again), "wrong credentials: no endless retry");

        WebSocketFactory ws = ProxyWiring.websocketFactory(endpoint);
        ProxySettings settings = ws.getProxySettings();
        assertEquals("proxy.example", settings.getHost());
        assertEquals(3128, settings.getPort());
        assertEquals("bob", settings.getId());
        assertEquals(SECRET_PASSWORD, settings.getPassword());
        assertFalse(endpoint.toString().contains(SECRET_PASSWORD));
        assertFalse(config.toString().contains(SECRET_PASSWORD));
        assertFalse(config.toString().contains("bob"));
    }

    @Test
    void socks5PointsBothClientsAtTheLoopbackBridge() throws Exception {
        try (ProxyBridge bridge = ProxyBridge.start("127.0.0.1", 9, "bob", SECRET_PASSWORD, Logger.getAnonymousLogger())) {
            ProxyConfig config = new ProxyConfig(ProxyConfig.Type.SOCKS5, "socks.example", 1080, "bob", SECRET_PASSWORD);
            ProxyWiring.Endpoint endpoint = ProxyWiring.endpoint(config, bridge);
            assertEquals("127.0.0.1", endpoint.host);
            assertEquals(bridge.port(), endpoint.port);
            assertEquals(bridge.secret(), endpoint.password, "clients use the per-start secret, not the owner's password");
            OkHttpClient http = ProxyWiring.apply(new OkHttpClient.Builder(), endpoint).build();
            assertEquals(Proxy.Type.HTTP, http.proxy().type());
            assertEquals(bridge.port(), ((InetSocketAddress) http.proxy().address()).getPort());
            assertEquals(bridge.port(), ProxyWiring.websocketFactory(endpoint).getProxySettings().getPort());
        }
        assertThrows(IllegalStateException.class, () -> ProxyWiring.endpoint(
                new ProxyConfig(ProxyConfig.Type.SOCKS5, "h", 1, "", ""), null));
    }

    @Test
    void noProxyLeavesJdaDefaults() {
        assertNull(ProxyWiring.endpoint(ProxyConfig.NONE, null));
        OkHttpClient.Builder builder = new OkHttpClient.Builder();
        assertNull(ProxyWiring.apply(builder, null).build().proxy());
        assertNull(ProxyWiring.websocketFactory(null));
    }

    private static Logger capture(List<LogRecord> into) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                into.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    /**
     * The real clients JDA uses (OkHttp for REST, nv-websocket-client for the gateway), configured by
     * {@link ProxyWiring}, really go through the bridge and reach the SOCKS5 proxy with the Discord host name
     * unresolved. The TLS handshake then fails against the echoing fake: expected, nothing leaves the machine.
     */
    @Test
    void bothRealJdaClientsTunnelThroughTheBridgeWithRemoteDns() throws Exception {
        try (FakeSocks rest = new FakeSocks();
             ProxyBridge bridge = ProxyBridge.start("127.0.0.1", rest.port(), "owner", SECRET_PASSWORD,
                     Logger.getAnonymousLogger())) {
            ProxyWiring.Endpoint endpoint = ProxyWiring.endpoint(
                    new ProxyConfig(ProxyConfig.Type.SOCKS5, "127.0.0.1", rest.port(), "owner", SECRET_PASSWORD), bridge);
            OkHttpClient http = ProxyWiring.apply(new OkHttpClient.Builder(), endpoint)
                    .connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false).build();
            assertThrows(IOException.class, () -> http.newCall(new Request.Builder()
                    .url("https://discord.com/api/v10/gateway").build()).execute().close());
            assertEquals("discord.com:443", rest.target.get(5, TimeUnit.SECONDS), "REST went through the proxy");
            assertEquals(Socks5.ATYP_DOMAIN, rest.addressType, "host name resolved by the proxy");
            http.dispatcher().executorService().shutdown();
            http.connectionPool().evictAll();
        }
        try (FakeSocks gateway = new FakeSocks();
             ProxyBridge bridge = ProxyBridge.start("127.0.0.1", gateway.port(), "owner", SECRET_PASSWORD,
                     Logger.getAnonymousLogger())) {
            ProxyWiring.Endpoint endpoint = ProxyWiring.endpoint(
                    new ProxyConfig(ProxyConfig.Type.SOCKS5, "127.0.0.1", gateway.port(), "owner", SECRET_PASSWORD),
                    bridge);
            WebSocketFactory factory = ProxyWiring.websocketFactory(endpoint);
            factory.setConnectionTimeout(3000);
            factory.setSocketTimeout(3000);
            com.neovisionaries.ws.client.WebSocket ws = factory.createSocket("wss://gateway.discord.gg/?v=10");
            assertThrows(com.neovisionaries.ws.client.WebSocketException.class, ws::connect);
            assertEquals("gateway.discord.gg:443", gateway.target.get(5, TimeUnit.SECONDS),
                    "the gateway websocket went through the proxy");
            assertEquals(Socks5.ATYP_DOMAIN, gateway.addressType);
        }
    }
}
