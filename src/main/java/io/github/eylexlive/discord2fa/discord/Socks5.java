package io.github.eylexlive.discord2fa.discord;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Minimal SOCKS5 client handshake (RFC 1928, username/password RFC 1929) over plain streams, for the bot's
 * outbound proxy (spec A3.8, hardening). The CONNECT request always carries the target as a DOMAIN NAME
 * (address type 3), so the proxy resolves it: remote DNS, which is what works on networks whose resolvers answer
 * Discord's names with a block address. Written against streams so it is testable without sockets.
 *
 * <p>Why not the JDK's own SOCKS support: {@code java.net.Socket(Proxy)} takes SOCKS credentials only from the
 * process-wide {@code java.net.Authenticator} (or the {@code java.net.socks.username/password} system properties),
 * which a plugin must not replace for the whole server; and the websocket library JDA uses (nv-websocket-client
 * 2.14) supports only HTTP CONNECT proxies and resolves host names locally ({@code SocketConnector.resolveHostname}
 * calls {@code InetAddress.getAllByName}, javap). {@link ProxyBridge} therefore offers a loopback HTTP CONNECT
 * endpoint to both clients and speaks SOCKS5 with this class.
 */
final class Socks5 {

    static final int VERSION = 5;
    static final int METHOD_NONE = 0x00;
    static final int METHOD_USER_PASSWORD = 0x02;
    static final int METHOD_REJECTED = 0xFF;
    static final int CMD_CONNECT = 1;
    static final int ATYP_IPV4 = 1;
    static final int ATYP_DOMAIN = 3;
    static final int ATYP_IPV6 = 4;

    private Socks5() {
    }

    /**
     * Performs greeting, optional authentication and CONNECT. On return the streams carry the tunnelled bytes.
     *
     * @param in       stream from the proxy
     * @param out      stream to the proxy
     * @param host     target host name (sent as a domain name, never resolved here)
     * @param port     target port
     * @param username user name, empty = no authentication offered
     * @param password password (never part of an exception message)
     * @throws IOException on any protocol error or refusal (message names the step and the reply code only)
     */
    static void connect(InputStream in, OutputStream out, String host, int port, String username, String password)
            throws IOException {
        byte[] hostBytes = host.getBytes(StandardCharsets.US_ASCII);
        if (hostBytes.length == 0 || hostBytes.length > 255 || port < 1 || port > 65535) {
            throw new IOException("SOCKS5: invalid target");
        }
        boolean auth = username != null && !username.isEmpty();
        DataInputStream data = new DataInputStream(in);
        if (auth) {
            out.write(new byte[]{VERSION, 2, METHOD_NONE, METHOD_USER_PASSWORD});
        } else {
            out.write(new byte[]{VERSION, 1, METHOD_NONE});
        }
        out.flush();
        int version = data.readUnsignedByte();
        int method = data.readUnsignedByte();
        if (version != VERSION) {
            throw new IOException("SOCKS5: the proxy is not a SOCKS5 server (version " + version + ")");
        }
        if (method == METHOD_USER_PASSWORD) {
            if (!auth) {
                throw new IOException("SOCKS5: the proxy requires a user name and password (bot-proxy.username)");
            }
            byte[] user = username.getBytes(StandardCharsets.UTF_8);
            byte[] pass = (password == null ? "" : password).getBytes(StandardCharsets.UTF_8);
            if (user.length > 255 || pass.length > 255) {
                throw new IOException("SOCKS5: user name or password longer than 255 bytes");
            }
            byte[] packet = new byte[3 + user.length + pass.length];
            packet[0] = 1;
            packet[1] = (byte) user.length;
            System.arraycopy(user, 0, packet, 2, user.length);
            packet[2 + user.length] = (byte) pass.length;
            System.arraycopy(pass, 0, packet, 3 + user.length, pass.length);
            out.write(packet);
            out.flush();
            data.readUnsignedByte(); // sub-negotiation version
            int status = data.readUnsignedByte();
            if (status != 0) {
                throw new IOException("SOCKS5: the proxy rejected the user name or password");
            }
        } else if (method != METHOD_NONE) {
            throw new IOException("SOCKS5: the proxy accepts none of the offered authentication methods (" + method + ")");
        }
        byte[] request = new byte[7 + hostBytes.length];
        request[0] = VERSION;
        request[1] = CMD_CONNECT;
        request[2] = 0;
        request[3] = ATYP_DOMAIN;
        request[4] = (byte) hostBytes.length;
        System.arraycopy(hostBytes, 0, request, 5, hostBytes.length);
        request[5 + hostBytes.length] = (byte) (port >>> 8);
        request[6 + hostBytes.length] = (byte) port;
        out.write(request);
        out.flush();
        int replyVersion = data.readUnsignedByte();
        int reply = data.readUnsignedByte();
        data.readUnsignedByte(); // reserved
        int atyp = data.readUnsignedByte();
        if (replyVersion != VERSION) {
            throw new IOException("SOCKS5: malformed CONNECT reply");
        }
        int skip;
        switch (atyp) {
            case ATYP_IPV4:
                skip = 4;
                break;
            case ATYP_IPV6:
                skip = 16;
                break;
            case ATYP_DOMAIN:
                skip = data.readUnsignedByte();
                break;
            default:
                throw new IOException("SOCKS5: malformed CONNECT reply (address type " + atyp + ")");
        }
        data.readFully(new byte[skip + 2]); // bound address and port
        if (reply != 0) {
            throw new IOException("SOCKS5: the proxy refused the connection (reply " + reply + ": " + replyText(reply) + ")");
        }
    }

    /** @return RFC 1928 reply meaning */
    static String replyText(int reply) {
        switch (reply) {
            case 1:
                return "general failure";
            case 2:
                return "not allowed by the proxy's rules";
            case 3:
                return "network unreachable";
            case 4:
                return "host unreachable (the proxy could not resolve or reach it)";
            case 5:
                return "connection refused";
            case 6:
                return "TTL expired";
            case 7:
                return "command not supported";
            case 8:
                return "address type not supported (the proxy cannot resolve host names)";
            default:
                return "unknown";
        }
    }
}
