package com.frostline.radio;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** A small WebSocket client (RFC 6455): text and binary messages, pings, and nothing else. */
final class WebSock {
    interface Sink { void text(String s); void binary(byte[] b); }

    private final Socket sock;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom rnd = new SecureRandom();

    WebSock(String url) throws IOException {
        URI u = URI.create(url);
        boolean tls = "wss".equals(u.getScheme());
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(u.getHost(), port), 15_000);
            s.setTcpNoDelay(true);
            if (tls) {
                SSLSocket t = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, u.getHost(), port, true);
                SSLParameters p = t.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");          // the certificate must really be this host's
                t.setSSLParameters(p);
                t.setSoTimeout(15_000);
                t.startHandshake();
                s = t;
            }
            sock = s;
            sock.setSoTimeout(15_000);
            in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 8192));
            out = s.getOutputStream();
            byte[] k = new byte[16];
            rnd.nextBytes(k);
            String key = Base64.getEncoder().encodeToString(k);
            out.write(("GET " + (u.getRawPath().isEmpty() ? "/" : u.getRawPath()) + " HTTP/1.1\r\nHost: " + u.getHost()
                    + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            String status = line(), accept = "";
            if (!status.contains(" 101")) throw new IOException("server said " + status);
            for (String h; !(h = line()).isEmpty(); )
                if (h.toLowerCase(java.util.Locale.ROOT).startsWith("sec-websocket-accept:")) accept = h.substring(h.indexOf(':') + 1).trim();
            String want;
            try {
                want = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
            if (!want.equals(accept)) throw new IOException("bad handshake");
            sock.setSoTimeout(75_000);
        } catch (IOException | RuntimeException e) {
            try { s.close(); } catch (IOException ignored) { }
            throw e;
        }
    }

    private String line() throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.length() > 4096) throw new IOException("closed");
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    /** Reads until the connection ends (always by exception). */
    void run(Sink sink) throws IOException {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        int kind = 0;
        while (true) {
            int a = in.readUnsignedByte(), b = in.readUnsignedByte(), op = a & 15;
            long len = b & 127;
            if (len == 126) len = in.readUnsignedShort(); else if (len == 127) len = in.readLong();
            if (len < 0 || len + msg.size() > 1 << 20 || (b & 128) != 0) throw new IOException("bad frame");
            byte[] d = new byte[(int) len];
            in.readFully(d);
            if (op == 8) throw new IOException("closed by server");
            if (op == 9) { send(10, d); continue; }
            if (op == 10) continue;
            if (op != 0) { kind = op; msg.reset(); }
            msg.write(d);
            if ((a & 128) == 0) continue;
            if (kind == 1) sink.text(msg.toString("UTF-8")); else if (kind == 2) sink.binary(msg.toByteArray());
            msg.reset();
        }
    }

    void text(String s) throws IOException { send(1, s.getBytes(StandardCharsets.UTF_8)); }

    void binary(byte[] b) throws IOException { send(2, b); }

    void ping() throws IOException { send(9, new byte[0]); }

    private synchronized void send(int op, byte[] d) throws IOException {
        int h = d.length < 126 ? 6 : d.length < 65536 ? 8 : 14;
        byte[] f = new byte[h + d.length], mask = new byte[4];
        rnd.nextBytes(mask);
        f[0] = (byte) (128 | op);
        if (h == 6) f[1] = (byte) (128 | d.length);
        else if (h == 8) { f[1] = (byte) 254; f[2] = (byte) (d.length >> 8); f[3] = (byte) d.length; }
        else { f[1] = (byte) 255; for (int i = 0; i < 8; i++) f[2 + i] = (byte) ((long) d.length >> (56 - 8 * i)); }
        System.arraycopy(mask, 0, f, h - 4, 4);
        for (int i = 0; i < d.length; i++) f[h + i] = (byte) (d[i] ^ mask[i & 3]);
        out.write(f);
        out.flush();
    }

    /** How long silence is fine. The default suits a line that is pinged every 30 s. */
    void patience(int ms) throws IOException { sock.setSoTimeout(ms); }

    void close() { try { sock.close(); } catch (IOException ignored) { } }
}
