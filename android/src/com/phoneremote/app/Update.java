package com.phoneremote.app;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import org.json.*;

/** Finds, checks and installs new versions from the project's public releases. update.json is signed with a key that is not on GitHub. */
final class Update {
    static String base = "https://github.com/ABSIDDIK-ACI/phone-remote/releases/", key = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE2tk0iqGSngGeozogSf5NpGL3R6MT7Xo8ds8WkuPGTwtROVp3mYu+kVSUFNMO5iNBUPQzyu+lSfqmtw10FKZr0w=="; // tests use their own
    static final long EVERY = 6 * 3600000L;
    private static final int JOB = 2;

    static boolean newer(String a, String b) {
        int[] x = numbers(a), y = numbers(b);
        if (x == null || y == null) return false;
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] > y[i];
        return false;
    }

    private static int[] numbers(String v) {
        if (v == null || !v.matches("(0|[1-9]\\d{0,3})(\\.(0|[1-9]\\d{0,3})){2}")) return null;
        String[] p = v.split("\\.");
        return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])};
    }

    /** The signed facts about a release, or an exception. */
    static JSONObject read(String text) throws Exception {
        JSONObject o = new JSONObject(text);
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Vault.unb64(key))));
        s.update(o.getString("d").getBytes(StandardCharsets.UTF_8));
        if (!s.verify(Vault.unb64(o.getString("s")))) throw new GeneralSecurityException("signature");
        JSONObject d = new JSONObject(o.getString("d")), a = d.getJSONObject("apk");
        if (numbers(d.getString("v")) == null || a.getLong("size") <= 0 || a.getLong("size") > 200 << 20 || a.getString("sha").length() != 64) throw new JSONException("release");
        return d;
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format("%02x", x)); return s.toString(); }

    private static InputStream get(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("User-Agent", "PhoneRemote");
        if (c.getResponseCode() != 200) { c.disconnect(); throw new IOException("answer " + c.getResponseCode()); }
        return c.getInputStream();
    }

    /** Asks GitHub and remembers the answer. */
    static void check(Context c) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (InputStream in = get("latest/download/update.json")) { byte[] x = new byte[8192]; for (int n; b.size() < 65536 && (n = in.read(x)) > 0; ) b.write(x, 0, n); }
        String t = new String(b.toByteArray(), StandardCharsets.UTF_8);
        read(t);
        prefs(c).edit().putString("release", t).putLong("releaseAt", System.currentTimeMillis()).commit();
    }

    /** The release that is newer than this app, or null. */
    static JSONObject next(Context c) {
        String t = prefs(c).getString("release", "");
        if (t.isEmpty()) return null;
        try { JSONObject d = read(t); return newer(d.getString("v"), version(c)) ? d : null; } catch (Exception e) { return null; }
    }

    static SharedPreferences prefs(Context c) { return new Vault(c, null).g; }
    static boolean wanted(Context c) { return prefs(c).getBoolean("updates", true); }
    static boolean due(Context c) { long t = System.currentTimeMillis() - prefs(c).getLong("releaseAt", 0); return t < 0 || t > EVERY; }
    static String version(Context c) { try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; } }

    static File fetch(Context c, JSONObject d, java.util.function.IntConsumer percent) throws Exception {
        long size = d.getJSONObject("apk").getLong("size"), n = 0;
        File f = new File(c.getCacheDir(), "update.apk"); // only this app can reach it
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        int last = -1;
        try (InputStream in = get("download/v" + d.getString("v") + "/PhoneRemote.apk"); OutputStream o = new FileOutputStream(f)) {
            byte[] x = new byte[65536];
            for (int k; n <= size && (k = in.read(x)) > 0; ) {
                o.write(x, 0, k);
                h.update(x, 0, k);
                n += k;
                int p = (int) Math.min(100, n * 100 / size);
                if (p != last) percent.accept(last = p);
            }
        }
        if (n != size || !hex(h.digest()).equalsIgnoreCase(d.getJSONObject("apk").getString("sha"))) { f.delete(); throw new GeneralSecurityException("file"); }
        return f;
    }

    /** Android shows its own question, and takes only a file signed with this app's key. */
    static void install(Context c, File f) throws IOException {
        PackageInstaller i = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        p.setSize(f.length());
        int id = i.createSession(p);
        try (PackageInstaller.Session s = i.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream o = s.openWrite("app", 0, f.length())) { byte[] x = new byte[65536]; for (int n; (n = in.read(x)) > 0; ) o.write(x, 0, n); s.fsync(o); }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, UpdateReceiver.class).setAction(UpdateReceiver.DONE), PendingIntent.FLAG_UPDATE_CURRENT | (android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        } catch (IOException | RuntimeException e) { try { i.abandonSession(id); } catch (RuntimeException x) { /* already gone */ } throw e; }
        finally { f.delete(); }
    }

    static void tell(Context c, String title, String text) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("updates", Say.t(c, "New versions"), NotificationManager.IMPORTANCE_DEFAULT));
        m.notify(2, new Notification.Builder(c, "updates").setSmallIcon(R.drawable.unlock).setContentTitle(Say.t(c, title)).setContentText(Say.t(c, text)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build());
    }

    static void schedule(Context c) {
        JobScheduler s = c.getSystemService(JobScheduler.class);
        if (s == null) return;
        if (!wanted(c)) s.cancel(JOB);
        else if (s.getPendingJob(JOB) == null) s.schedule(new JobInfo.Builder(JOB, new ComponentName(c, UpdateJob.class)).setPeriodic(12 * 3600000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build());
    }
}
