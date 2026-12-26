package io.github.eylexlive.discord2fa.discord;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Loopback HTTP CONNECT endpoint that forwards through a SOCKS5 proxy (spec A3.8, hardening). JDA's REST client
 * (OkHttp) and gateway client (nv-websocket-client) both speak HTTP CONNECT; this bridge lets both use a SOCKS5
 * proxy with authentication and REMOTE DNS (the target name is passed to the SOCKS proxy unresolved, see
 * {@link Socks5}) without touching JVM-wide settings ({@code java.net.Authenticator}, system properties).
 *
 * <p>Safety: binds 127.0.0.1 only; every CONNECT must carry {@code Proxy-Authorization: Basic} with a random
 * per-start secret (so no other local process can use it as an open relay to the owner's proxy); only port 443 of
 * Discord's own domains ({@link #ALLOWED_DOMAINS} and their subdomains) may be reached. {@link #close()} stops the
 * listener and every tunnel. Threads are daemon threads named {@code Discord2FA-Discord-Proxy-N}. Credentials and
 * the secret never appear in log lines or exception messages.
 */
final class ProxyBridge implements Closeable {

    /** Discord's domains (and their subdomains) the bridge forwards to. */
    static final Set<String> ALLOWED_DOMAINS = Collections.unmodifiableSet(new java.util.HashSet<>(java.util.Arrays.asList(
            "discord.com", "discord.gg", "discordapp.com", "discordapp.net", "discord.media")));
    /** Bridge user name (the secret is the password). */
    static final String USER = "discord2fa";
    private static final int MAX_HEADER_BYTES = 8192;
    private static final int CONNECT_TIMEOUT_MILLIS = 15_000;

    private final String socksHost;
    private final int socksPort;
    private final String socksUser;
    private final String socksPassword;
    private final Logger logger;
    private final String secret;
    private final ServerSocket server;
    private final ExecutorService threads;
    private final Set<Socket> open = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private volatile boolean closed;

    private ProxyBridge(String socksHost, int socksPort, String socksUser, String socksPassword, Logger logger)
            throws IOException {
        this.socksHost = socksHost;
        this.socksPort = socksPort;
        this.socksUser = socksUser == null ? "" : socksUser;
        this.socksPassword = socksPassword == null ? "" : socksPassword;
        this.logger = logger;
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        this.secret = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        this.server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        AtomicInteger n = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "Discord2FA-Discord-Proxy-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.threads = Executors.newCachedThreadPool(factory);
    }

    /**
     * Starts a bridge to the given SOCKS5 proxy.
     *
     * @return the running bridge
     * @throws IOException if the loopback listener cannot be opened
     */
    static ProxyBridge start(String socksHost, int socksPort, String socksUser, String socksPassword, Logger logger)
            throws IOException {
        ProxyBridge bridge = new ProxyBridge(socksHost, socksPort, socksUser, socksPassword, logger);
        bridge.threads.execute(bridge::acceptLoop);
        return bridge;
    }

    /** @return the loopback port clients connect to */
    int port() {
        return server.getLocalPort();
    }

    /** @return the listening socket (tests: loopback check) */
    ServerSocket server() {
        return server;
    }

    /** @return the bridge user name for {@code Proxy-Authorization} */
    String user() {
        return USER;
    }

    /** @return the per-start secret (the bridge password); never log it */
    String secret() {
        return secret;
    }

    /** @return true if {@code host:port} may be reached through the bridge */
    static boolean allowed(String host, int port) {
        if (port != 443 || host == null) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        for (String domain : ALLOWED_DOMAINS) {
            if (h.equals(domain) || h.endsWith("." + domain)) {
                return true;
            }
        }
        return false;
    }

    private void acceptLoop() {
        while (!closed) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                if (!closed) {
                    logger.warning("The Discord proxy bridge stopped accepting connections: " + e.getClass().getSimpleName());
                }
                return;
            }
            open.add(client);
            try {
                threads.execute(() -> handle(client));
            } catch (RuntimeException e) {
                closeQuietly(client);
            }
        }
    }

    private void handle(Socket client) {
        Socket upstream = null;
        boolean tunnelled = false;
        try {
            client.setSoTimeout(CONNECT_TIMEOUT_MILLIS);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            String head = readHead(in);
            String[] lines = head.split("\r\n");
            String[] request = lines[0].split(" ");
            if (request.length < 2 || !"CONNECT".equalsIgnoreCase(request[0])) {
                reply(out, "405 Method Not Allowed");
                return;
            }
            if (!authorized(lines)) {
                reply(out, "407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"discord2fa\"");
                return;
            }
            String target = request[1];
            int colon = target.lastIndexOf(':');
            String host = colon > 0 ? target.substring(0, colon) : target;
            int port;
            try {
                port = colon > 0 ? Integer.parseInt(target.substring(colon + 1)) : -1;
            } catch (NumberFormatException e) {
                port = -1;
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            if (!allowed(host, port)) {
                reply(out, "403 Forbidden");
                return;
            }
            upstream = new Socket();
            open.add(upstream);
            upstream.connect(new InetSocketAddress(socksHost, socksPort), CONNECT_TIMEOUT_MILLIS);
            upstream.setSoTimeout(CONNECT_TIMEOUT_MILLIS);
            try {
                Socks5.connect(upstream.getInputStream(), upstream.getOutputStream(), host, port, socksUser,
                        socksPassword);
            } catch (IOException e) {
                logger.warning("Discord proxy (SOCKS5) refused " + host + ": " + e.getMessage());
                reply(out, "502 Bad Gateway");
                return;
            }
            reply(out, "200 Connection established");
            client.setSoTimeout(0);
            upstream.setSoTimeout(0);
            Socket up = upstream;
            tunnelled = true; // from here the pumps own (and close) both sockets
            threads.execute(() -> pump(up, client));
            pump(client, up);
        } catch (IOException e) {
            if (!closed) {
                logger.fine("Discord proxy bridge connection ended: " + e.getClass().getSimpleName());
            }
        } catch (RuntimeException e) {
            logger.fine("Discord proxy bridge connection failed: " + e.getClass().getSimpleName());
        } finally {
            if (!tunnelled) {
                // every refusal (405 / 407 / 403 / 502), a bad request head or a failed connect
                if (upstream != null) {
                    closeQuietly(upstream);
                }
                closeQuietly(client);
            }
        }
    }

    private boolean authorized(String[] lines) {
        String expected = "Basic " + Base64.getEncoder().encodeToString((USER + ":" + secret)
                .getBytes(StandardCharsets.UTF_8));
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && lines[i].substring(0, colon).trim().equalsIgnoreCase("Proxy-Authorization")) {
                String value = lines[i].substring(colon + 1).trim();
                if (java.security.MessageDigest.isEqual(value.getBytes(StandardCharsets.UTF_8),
                        expected.getBytes(StandardCharsets.UTF_8))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Reads the request head up to the blank line (bounded). */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        while (buf.size() < MAX_HEADER_BYTES) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("connection closed before the request was complete");
            }
            buf.write(b);
            state = (b == '\r' && (state == 0 || state == 2)) ? state + 1
                    : (b == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) {
                String s = new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
                return s.substring(0, s.length() - 4);
            }
        }
        throw new IOException("request head too long");
    }

    private static void reply(OutputStream out, String status) throws IOException {
        out.write(("HTTP/1.1 " + status + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
    }

    private void pump(Socket from, Socket to) {
        byte[] buffer = new byte[8192];
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            int n;
            while ((n = in.read(buffer)) >= 0) {
                out.write(buffer, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // one side closed
        } finally {
            closeQuietly(from);
            closeQuietly(to);
        }
    }

    private void closeQuietly(Socket s) {
        open.remove(s);
        try {
            s.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // nothing to do
        }
        for (Socket s : open.toArray(new Socket[0])) {
            closeQuietly(s);
        }
        threads.shutdownNow();
    }

    /** @return sockets currently open (tests: refusals leave none behind) */
    int openSockets() {
        return open.size();
    }

    /** @return true once {@link #close()} ran */
    boolean isClosed() {
        return closed;
    }
}
