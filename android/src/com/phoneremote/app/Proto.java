package com.phoneremote.app;

import java.io.*;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Phone side of the encrypted link. Mirrors proto.go on the PC. Plain Java, so it is tested off the phone. */
final class Proto {
    static final int PAIR = 0, DEVICE = 1;
    private final DataInputStream in;
    private final OutputStream out;
    private SecretKeySpec tx, rx;
    private long txN, rxN;

    static final class Refused extends IOException { Refused() { super("refused"); } }

    Proto(InputStream i, OutputStream o, int mode, byte[] id, byte[] psk) throws IOException, GeneralSecurityException {
        in = new DataInputStream(new BufferedInputStream(i, 8192));
        out = o;
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        ECPublicKey pub = (ECPublicKey) kp.getPublic();
        byte[] rnd = new byte[32];
        new SecureRandom().nextBytes(rnd);
        byte[] hello = cat("PRM1".getBytes(StandardCharsets.US_ASCII), new byte[]{(byte) mode}, id, rnd, new byte[]{4}, fix(pub.getW().getAffineX()), fix(pub.getW().getAffineY()));
        write(hello);
        byte[] r = read(200);
        if (r.length == 5 && r[4] == 1) throw new Refused();
        if (r.length != 134) throw new IOException("bad reply");
        if (!new String(r, 0, 4, StandardCharsets.US_ASCII).equals("PRM1") || r[4] != 0 || r[37] != 4) throw new IOException("bad reply");
        ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(r, 38, 70)), new BigInteger(1, Arrays.copyOfRange(r, 70, 102)));
        PublicKey peer = KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, pub.getParams()));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(kp.getPrivate());
        ka.doPhase(peer, true);
        byte[] th = MessageDigest.getInstance("SHA-256").digest(cat(hello, Arrays.copyOf(r, 102)));
        byte[] okm = hkdf(cat(ka.generateSecret(), psk), th, "phone-remote v1", 128);
        byte[] want = mac(Arrays.copyOfRange(okm, 64, 96), "server".getBytes(StandardCharsets.US_ASCII));
        if (!MessageDigest.isEqual(want, Arrays.copyOfRange(r, 102, 134))) throw new Refused();
        write(mac(Arrays.copyOfRange(okm, 96, 128), "client".getBytes(StandardCharsets.US_ASCII)));
        tx = new SecretKeySpec(okm, 0, 32, "AES");
        rx = new SecretKeySpec(okm, 32, 32, "AES");
    }

    static byte[] pairKey(String code) throws GeneralSecurityException {
        return hkdf(code.getBytes(StandardCharsets.US_ASCII), "phone-remote pair".getBytes(StandardCharsets.US_ASCII), "psk", 32);
    }

    void send(String s) throws IOException { send(s.getBytes(StandardCharsets.UTF_8)); }

    synchronized void send(byte[] b) throws IOException {
        try { write(crypt(Cipher.ENCRYPT_MODE, tx, txN++, b)); }
        catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    String recv() throws IOException { return new String(next(), StandardCharsets.UTF_8); }

    /** A message, or a piece of a file when it starts with 1. */
    byte[] next() throws IOException {
        byte[] f = read(64 << 10);
        try { return crypt(Cipher.DECRYPT_MODE, rx, rxN++, f); }
        catch (GeneralSecurityException e) { throw new IOException(e); }
    }

    private static byte[] crypt(int mode, SecretKeySpec k, long n, byte[] b) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, k, new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(n).array()));
        return c.doFinal(b);
    }

    private void write(byte[] b) throws IOException {
        out.write(ByteBuffer.allocate(4 + b.length).putInt(b.length).put(b).array());
        out.flush();
    }

    private byte[] read(int max) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > max) throw new IOException("bad frame");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    static byte[] mac(byte[] k, byte[] d) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(k, "HmacSHA256"));
        return m.doFinal(d);
    }

    static byte[] hkdf(byte[] ikm, byte[] salt, String info, int len) throws GeneralSecurityException {
        byte[] prk = mac(salt, ikm), t = new byte[0], o = new byte[0];
        for (int i = 1; o.length < len; i++) {
            t = mac(prk, cat(t, info.getBytes(StandardCharsets.US_ASCII), new byte[]{(byte) i}));
            o = cat(o, t);
        }
        return Arrays.copyOf(o, len);
    }

    private static byte[] fix(BigInteger v) {
        byte[] b = v.toByteArray(), r = new byte[32];
        int n = Math.min(32, b.length);
        System.arraycopy(b, b.length - n, r, 32 - n, n);
        return r;
    }

    static byte[] cat(byte[]... a) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] b : a) o.write(b, 0, b.length);
        return o.toByteArray();
    }

    static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
