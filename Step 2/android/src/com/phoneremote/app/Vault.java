package com.phoneremote.app;

import android.content.*;
import android.os.Build;
import android.security.keystore.*;
import android.util.Base64;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Keeps secrets in the phone's hardware-backed key store. The unlock key opens only with a fingerprint. */
class Vault {
    private static final String LINK = "link";
    static final String FIRST = "pc";
    private final Context c;
    private final String unlockKey;
    final String slot;
    /** p is about one PC, g about the whole app. */
    final SharedPreferences p, g;

    /** slot null is the PC that the app shows. */
    Vault(Context c, String slot) {
        this.c = c.getApplicationContext() == null ? c : c.getApplicationContext();
        g = c.getSharedPreferences(FIRST, Context.MODE_PRIVATE);
        this.slot = slot == null ? g.getString("cur", FIRST) : slot;
        p = this.slot.equals(FIRST) ? g : c.getSharedPreferences(this.slot, Context.MODE_PRIVATE);
        unlockKey = this.slot.equals(FIRST) ? "unlock" : "unlock-" + this.slot; // setting up one PC must not end the unlock of another
    }

    Vault at(String slot) { return new Vault(c, slot); }

    private static SecretKey key(String alias, boolean finger, boolean fresh) throws GeneralSecurityException, java.io.IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!fresh) {
            SecretKey k = (SecretKey) ks.getKey(alias, null);
            if (k != null) return k;
            if (finger) throw new KeyStoreException("missing");
        }
        KeyGenParameterSpec.Builder b = new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256);
        if (finger) {
            b.setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
            if (Build.VERSION.SDK_INT >= 30) b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        }
        KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        g.init(b.build());
        return g.generateKey();
    }

    static String b64(byte[] b) { return Base64.encodeToString(b, Base64.NO_WRAP); }
    static byte[] unb64(String s) { return Base64.decode(s, Base64.NO_WRAP); }

    void saveLinkKey(byte[] k) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(LINK, false, false));
        p.edit().putString("key", b64(c.doFinal(k))).putString("keyIv", b64(c.getIV())).commit();
    }

    byte[] linkKey() throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(LINK, false, false), new GCMParameterSpec(128, unb64(p.getString("keyIv", ""))));
        return c.doFinal(unb64(p.getString("key", "")));
    }

    /** Needs a fingerprint before it can be used. */
    Cipher sealer() throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(unlockKey, true, true));
        return c;
    }

    void saveUnlock(Cipher c, byte[] secret) throws Exception {
        p.edit().putString("unl", b64(c.doFinal(secret))).putString("unlIv", b64(c.getIV())).commit();
    }

    Cipher opener() throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(unlockKey, true, false), new GCMParameterSpec(128, unb64(p.getString("unlIv", ""))));
        return c;
    }

    byte[] openUnlock(Cipher c) throws Exception { return c.doFinal(unb64(p.getString("unl", ""))); }

    /** The pass for the next unlock without a finger. The PC decides how long it is good for. */
    void savePass(byte[] pass) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(LINK, false, false));
        p.edit().putString("pass", b64(c.doFinal(pass))).putString("passIv", b64(c.getIV())).commit();
    }

    /** Null when there is none, so that the fingerprint is asked for. The PC sends a new one at every unlock. */
    byte[] pass() {
        String v = p.getString("pass", ""), iv = p.getString("passIv", "");
        if (v.isEmpty()) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(LINK, false, false), new GCMParameterSpec(128, unb64(iv)));
            return c.doFinal(unb64(v));
        } catch (Exception e) { return null; }
    }

    void dropPass() { p.edit().remove("pass").remove("passIv").commit(); }

    boolean hasUnlock() { return p.contains("unl"); }
    boolean paired() { return p.contains("key"); }

    // ---- several PCs: each has its own file, the first one shares it with the app's own settings ----
    /** The paired PCs, in the order they were added. */
    List<String> pcs() {
        String v = g.getString("pcs", null);
        if (v == null) return g.contains("key") ? new ArrayList<>(Collections.singletonList(FIRST)) : new ArrayList<>();
        return v.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(v.split(",")));
    }

    String name() { String n = p.getString("label", ""); return n.isEmpty() ? p.getString("pc", "your PC") : n; }

    /** Where to keep a PC that is being added: its old place when it is known already, otherwise a new one. */
    Vault place(String pcId) {
        List<String> l = pcs();
        for (String s : l) { Vault v = at(s); if (v.p.getString("pcId", "").equals(pcId)) return v; }
        return at(l.isEmpty() ? FIRST : "pc-" + Long.toHexString(new SecureRandom().nextLong() >>> 1));
    }

    /** Makes this the PC that the app shows. */
    void select() {
        List<String> l = pcs();
        if (!l.contains(slot)) l.add(slot);
        g.edit().putString("pcs", String.join(",", l)).putString("cur", slot).commit();
    }

    /** Before the same PC is paired again. Its name stays. */
    void clear() {
        SharedPreferences.Editor e = p.edit();
        for (String k : new String[]{"key", "keyIv", "id", "unl", "unlIv", "hosts", "port", "bt", "pcId", "pc", "last", "relay", "pass", "passIv", "syncs", "browse"}) e.remove(k);
        e.commit();
    }

    void forget() {
        List<String> l = pcs();
        l.remove(slot);
        clear();
        p.edit().remove("label").remove("mode").commit();
        SharedPreferences.Editor e = g.edit().putString("pcs", String.join(",", l));
        if (l.isEmpty()) { for (String k : g.getAll().keySet()) if (k.startsWith("w:")) e.remove(k); } // the widgets will serve the next PC
        if (!l.contains(g.getString("cur", FIRST))) e.putString("cur", l.isEmpty() ? FIRST : l.get(0));
        e.commit();
        if (!slot.equals(FIRST)) c.deleteSharedPreferences(slot);
        try { KeyStore ks = KeyStore.getInstance("AndroidKeyStore"); ks.load(null); ks.deleteEntry(unlockKey); } catch (GeneralSecurityException | java.io.IOException x) { /* useless without the PC anyway */ }
    }

    /** The PC of a home screen widget. Null when it was never chosen. */
    String widget(int id) { return g.getString("w:" + id, null); }
    void widget(int id, String s) { g.edit().putString("w:" + id, s).commit(); }
}
