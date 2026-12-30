package com.phoneremote.app;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;
import javax.net.ssl.*;

/** A small WebSocket client that looks like a plain socket. Plain Java, so it is tested off the phone. */
final class Ws implements Closeable {
    /** The relay answered, but not with a connection. 404 means that the PC is not there. */
    static final class Status extends IOException { final int code; Status(int c) { super("status " + c); code = c; } }

    private final Socket s;
    private final DataInputStream in;
    private final OutputStream raw;
    private final SecureRandom rnd = new SecureRandom();

    final OutputStream out = new OutputStream() {
        @Override public void write(int b) throws IOException { write(new byte[]{(byte) b}, 0, 1); }
        @Override public void write(byte[] b, int o, int n) throws IOException { frame(2, b, o, n); }
    };

    final InputStream input = new InputStream() {
        private long left;
        @Override public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 255; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (n == 0) return 0;
            while (left == 0) {
                int h = in.read();
                if (h < 0) return -1;
                long len = in.readUnsignedByte() & 127;
                if (len == 126) len = in.readUnsignedShort(); else if (len == 127) len = in.readLong();
                int op = h & 15;
                if (len < 0 || len > 1 << 20) throw new IOException("frame too large");
                if (op == 0 || op == 2) { left = len; continue; }
                byte[] c = new byte[(int) len];
                in.readFully(c);
                if (op == 8) return -1;
                if (op == 9) frame(10, c, 0, c.length);
            }
            int k = in.read(b, o, (int) Math.min(n, left));
            if (k > 0) left -= k;
            return k;
        }
    };

    Ws(String url, String bearer, int timeout) throws IOException {
        URI u = URI.create(url);
        boolean tls = "wss".equals(u.getScheme());
        if (!tls && !"127.0.0.1".equals(u.getHost())) throw new IOException("only secure addresses");
        Socket t = new Socket();
        try {
            t.setTcpNoDelay(true);
            t.connect(new InetSocketAddress(u.getHost(), u.getPort() > 0 ? u.getPort() : 443), timeout);
            t.setSoTimeout(timeout);
            if (tls) {
                SSLSocket x = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(t, u.getHost(), 443, true);
                t = x;
                SSLParameters p = x.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS"); // checks that the certificate belongs to this name
                x.setSSLParameters(p);
                x.startHandshake();
            }
            byte[] k = new byte[16];
            rnd.nextBytes(k);
            String key = Base64.getEncoder().encodeToString(k);
            raw = t.getOutputStream();
            in = new DataInputStream(new BufferedInputStream(t.getInputStream(), 8192));
            raw.write(("GET " + u.getRawPath() + " HTTP/1.1\r\nHost: " + u.getRawAuthority() + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + key
                + "\r\nAuthorization: Bearer " + bearer + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            raw.flush();
            String[] first = line().split(" ");
            int code = first.length > 1 && first[1].matches("\\d{3}") ? Integer.parseInt(first[1]) : 0;
            if (code != 101) throw new Status(code);
            String want = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII))), got = "";
            for (String l; !(l = line()).isEmpty(); ) if (l.regionMatches(true, 0, "sec-websocket-accept:", 0, 21)) got = l.substring(21).trim();
            if (!got.equals(want)) throw new IOException("bad reply");
            t.setSoTimeout(0);
        } catch (IOException | RuntimeException e) { t.close(); throw e;
        } catch (GeneralSecurityException e) { t.close(); throw new IOException(e); }
        s = t;
    }

    private String line() throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.readUnsignedByte()) != '\n'; ) { if (c != '\r') b.append((char) c); if (b.length() > 8192) throw new IOException("bad reply"); }
        return b.toString();
    }

    private void frame(int op, byte[] b, int o, int n) throws IOException {
        byte[] m = new byte[4];
        rnd.nextBytes(m);
        ByteBuffer f = ByteBuffer.allocate(n + 14).put((byte) (128 | op));
        if (n < 126) f.put((byte) (128 | n)); else if (n < 65536) f.put((byte) 254).putShort((short) n); else f.put((byte) 255).putLong(n);
        f.put(m);
        for (int i = 0; i < n; i++) f.put((byte) (b[o + i] ^ m[i & 3]));
        synchronized (raw) { raw.write(f.array(), 0, f.position()); raw.flush(); }
    }

    @Override public void close() throws IOException { s.close(); }
}
