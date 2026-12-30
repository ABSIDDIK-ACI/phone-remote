package com.phoneremote.app;

import android.Manifest;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.webkit.MimeTypeMap;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import org.json.*;

/** The phone around the file copying: its storage, received files, and the folders that are kept in sync. */
final class PhoneFiles implements Files.Host {
    static final String INBOX = "Phone Remote";
    private static final int JOB = 7;
    static final long EVERY = 15 * 60000;
    private static final ReentrantLock one = new ReentrantLock(); // one sync at a time in the whole app
    final Files files = new Files(this);
    private final Context c;
    private final Link link;
    private final SharedPreferences p;
    private final Vault vault;
    private final Runnable changed;
    private volatile boolean syncing;

    PhoneFiles(Context c, Vault v, Link l, Runnable changed) { this.c = c; vault = v; p = v.p; link = l; this.changed = changed; l.files = files; }

    @Override public void send(String json) { link.send(json); }
    @Override public boolean now(byte[] b) { return link.now(b); }
    @Override public String via() { return link.via(); }
    @Override public void changed() { changed.run(); }
    volatile Runnable resync = () -> { };
    @Override public void sync() { resync.run(); }
    boolean syncing() { return syncing; }
    boolean busy() { return syncing || files.busy(); }

    // ---- storage ----
    static boolean access(Context c) {
        return Build.VERSION.SDK_INT >= 30 ? Environment.isExternalStorageManager() : c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public boolean open() { return p.getBoolean("browse", false) && access(c); }

    /** The shared storage and memory cards. The app's own data is not in here. */
    private List<File> roots() {
        List<File> l = new ArrayList<>();
        l.add(Environment.getExternalStorageDirectory());
        for (File f : c.getExternalFilesDirs(null)) {
            int i = f == null ? -1 : f.getPath().indexOf("/Android/");
            if (i > 0) { File r = new File(f.getPath().substring(0, i)); if (!l.contains(r)) l.add(r); }
        }
        return l;
    }

    @Override public JSONArray places() throws JSONException {
        JSONArray a = new JSONArray();
        List<File> r = roots();
        for (int i = 0; i < r.size(); i++) a.put(place(i == 0 ? "Phone storage" : "Memory card " + r.get(i).getName(), r.get(i)));
        for (String[] s : new String[][]{{"Camera", "DCIM/Camera"}, {"Pictures", "Pictures"}, {"Download", "Download"}, {"Documents", "Documents"}, {"Movies", "Movies"}, {"Music", "Music"}}) {
            File f = new File(r.get(0), s[1]);
            if (f.isDirectory()) a.put(place(s[0], f));
        }
        return a;
    }

    private static JSONObject place(String n, File f) throws JSONException { return new JSONObject().put("n", n).put("d", true).put("s", 0).put("p", f.getPath()); }

    @Override public boolean inside(File f) throws IOException {
        for (File r : roots()) { String a = r.getCanonicalPath(), b = f.getCanonicalPath(); if (b.equals(a) || b.startsWith(a + "/")) return true; }
        return false;
    }

    /** For the folder chooser on the phone itself. */
    JSONObject folder(String path, String name) throws IOException, JSONException {
        if (!access(c)) throw new Files.Failed("Allow access to files first.");
        if (path.isEmpty()) return new JSONObject().put("e", places());
        File f = (name.isEmpty() ? new File(path) : new File(path, name)).getCanonicalFile();
        if (!inside(f)) throw new Files.Failed("This folder cannot be opened.");
        File u = f.getParentFile();
        return new JSONObject().put("e", Files.folder(f)).put("p", f.getPath()).put("up", u != null && inside(u) ? u.getPath() : "");
    }

    // ---- received files ----
    @Override public Files.Sink receive(String name, long size) throws IOException {
        if (Build.VERSION.SDK_INT < 29) {
            if (!access(c)) throw new Files.Failed("Allow access to files on the phone first, in the app under Files.");
            File d = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), INBOX);
            return Files.into(d, name);
        }
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, type(name));
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + INBOX);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        OutputStream o = u == null ? null : r.openOutputStream(u);
        if (o == null) throw new IOException("no file");
        OutputStream b = new BufferedOutputStream(o, 64 << 10);
        return new Files.Sink() {
            String got = name;
            @Override public OutputStream out() { return b; }
            @Override public String finish(long time) {
                ContentValues w = new ContentValues();
                w.put(MediaStore.MediaColumns.IS_PENDING, 0);
                r.update(u, w, null, null); // Android picks a free name when this one is taken
                try (Cursor q = r.query(u, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) { if (q != null && q.moveToFirst() && q.getString(0) != null) got = q.getString(0); }
                return got;
            }
            @Override public void abort() { try { b.close(); } catch (IOException ignored) { } r.delete(u, null, null); }
            @Override public long time() { return System.currentTimeMillis() / 1000; }
            @Override public String link() { return u.toString(); }
        };
    }

    static String type(String name) {
        int d = name.lastIndexOf('.');
        String t = d < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(d + 1).toLowerCase(Locale.ROOT));
        return t == null ? "application/octet-stream" : t;
    }

    // ---- files picked on the phone or shared by another app ----
    void sendUri(Uri u) {
        ContentResolver r = c.getContentResolver();
        String name = null;
        long size = -1;
        try (Cursor q = r.query(u, null, null, null, null)) {
            int n = q != null && q.moveToFirst() ? q.getColumnIndex(OpenableColumns.DISPLAY_NAME) : -1;
            if (n >= 0) name = q.getString(n);
        } catch (RuntimeException e) { /* the name stays unknown */ }
        // The size that apps put in the listing is sometimes wrong; this one is the file's own, or -1.
        try (android.content.res.AssetFileDescriptor d = r.openAssetFileDescriptor(u, "r")) { if (d != null) size = d.getLength(); } catch (IOException | RuntimeException e) { /* unknown */ }
        if (name == null || name.isEmpty()) {
            String t = r.getType(u), x = t == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(t);
            name = "Shared file" + (x == null ? "" : "." + x);
        }
        files.put(() -> { InputStream i = r.openInputStream(u); if (i == null) throw new Files.Failed("The file could not be read."); return i; }, name, size, 0, null, false);
    }

    void sendText(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        files.put(() -> new ByteArrayInputStream(b), "Shared text.txt", b.length, 0, null, false);
    }

    // ---- folders in sync ----
    synchronized JSONArray syncs() { try { return new JSONArray(p.getString("syncs", "[]")); } catch (JSONException e) { return new JSONArray(); } }
    private void keep(JSONArray a) { p.edit().putString("syncs", a.toString()).commit(); schedule(c, vault); }
    private static File memory(Context c, String id) { return new File(c.getFilesDir(), "sync-" + id + ".json"); }

    void add(String local, String remote, String dir) throws IOException, InterruptedException, JSONException {
        File f = new File(local).getCanonicalFile();
        if (!access(c) || !f.isDirectory() || !inside(f)) throw new Files.Failed("Choose a folder on the phone.");
        for (File r : roots()) if (f.equals(r.getCanonicalFile())) throw new Files.Failed("Choose a folder, not the whole phone storage.");
        files.call("pair", remote, "");
        synchronized (this) {
            JSONArray a = syncs();
            for (int i = 0; i < a.length(); i++) if (a.getJSONObject(i).getString("local").equals(f.getPath()) && a.getJSONObject(i).getString("remote").equals(remote)) throw new Files.Failed("These folders are already in sync.");
            keep(a.put(new JSONObject().put("id", Long.toHexString(System.currentTimeMillis())).put("local", f.getPath()).put("remote", remote).put("dir", dir)));
        }
        changed.run();
    }

    /** Ends the sync. The files stay where they are, on both sides. */
    void remove(String id) throws JSONException {
        String remote = null;
        synchronized (this) {
            JSONArray a = syncs(), b = new JSONArray();
            for (int i = 0; i < a.length(); i++) { JSONObject o = a.getJSONObject(i); if (o.getString("id").equals(id)) remote = o.getString("remote"); else b.put(o); }
            for (int i = 0; i < b.length(); i++) if (b.getJSONObject(i).getString("remote").equals(remote)) remote = null;
            keep(b);
        }
        memory(c, id).delete();
        if (remote != null) try { files.call("unpair", remote, ""); } catch (IOException | InterruptedException e) { /* not connected: the PC page can remove it too */ }
        changed.run();
    }

    /** Before a PC is removed from the app. */
    static void forget(Context c, Vault v) {
        try { JSONArray a = new JSONArray(v.p.getString("syncs", "[]")); for (int i = 0; i < a.length(); i++) memory(c, a.getJSONObject(i).getString("id")).delete(); } catch (JSONException e) { /* nothing to tidy */ }
    }

    static boolean wanted(Vault v) { return !v.p.getString("syncs", "[]").equals("[]"); }

    private synchronized void note(String id, String err, int n) throws JSONException {
        JSONArray a = syncs();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.getJSONObject(i);
            if (!o.getString("id").equals(id)) continue;
            o.put("err", err);
            if (err.isEmpty()) o.put("last", System.currentTimeMillis()).put("n", n);
            p.edit().putString("syncs", a.toString()).commit();
        }
    }

    /** Brings all chosen folders up to date. Runs on the caller's thread. False when another sync is still going on. */
    boolean syncAll() {
        if (!one.tryLock()) return false;
        try {
            JSONArray a = syncs();
            if (a.length() == 0 || !files.ready()) return true;
            syncing = true;
            changed.run();
            for (int i = 0; i < a.length() && files.ready(); i++) {
                JSONObject o = a.getJSONObject(i);
                String id = o.getString("id");
                try {
                    if (!access(c)) throw new Files.Failed("Allow access to files again, in the phone's settings.");
                    int n = Sync.run(files, new File(o.getString("local")), o.getString("remote"), o.getString("dir"), memory(c, id), f -> MediaScannerConnection.scanFile(c, new String[]{f.getPath()}, null, null));
                    note(id, "", n);
                } catch (InterruptedException e) { return true;
                } catch (IOException | JSONException e) { if (files.ready()) note(id, e instanceof Files.Failed ? e.getMessage() : "The files could not be compared.", 0); }
                changed.run();
            }
        } catch (JSONException e) { /* a damaged list syncs nothing */
        } finally { syncing = false; one.unlock(); changed.run(); }
        return true;
    }

    /** Looks for the PCs now and then while the app is closed. Android decides the exact moment. */
    static void schedule(Context c, Vault v) {
        boolean on = false;
        for (String s : v.pcs()) on |= wanted(v.at(s));
        JobScheduler s = c.getSystemService(JobScheduler.class);
        if (s == null) return;
        if (!on) { s.cancel(JOB); return; }
        if (s.getPendingJob(JOB) == null) s.schedule(new JobInfo.Builder(JOB, new ComponentName(c, SyncJob.class)).setPeriodic(EVERY).setPersisted(true).setRequiresBatteryNotLow(true).build());
    }
}
