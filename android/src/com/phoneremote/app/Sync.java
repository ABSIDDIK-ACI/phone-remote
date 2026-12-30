package com.phoneremote.app;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import org.json.*;

/**
 * Keeps a phone folder and a PC folder filled with each other's files. It only ever adds files:
 * - a file that is new on one side is copied to the other;
 * - a file that changed is copied next to the older one, with the date in its name;
 * - a file that was deleted on one side stays on the other, and is not copied back.
 * What was copied before is remembered in a small file on the phone. Plain Java, so it is tested off the phone.
 */
final class Sync {
    static final int MAX = 20000;
    static final class Sig { long s, m; Sig(long s, long m) { this.s = s; this.m = m; } }

    /** Returns how many files were copied. dir is both, up (phone to PC) or down. */
    static int run(Files files, File local, String remote, String dir, File memory, java.util.function.Consumer<File> added) throws IOException, InterruptedException, JSONException {
        if (!local.isDirectory()) throw new Files.Failed("The folder on the phone is missing.");
        JSONObject seen = load(memory);
        Map<String, Sig> here = new TreeMap<>(), there = new TreeMap<>();
        Map<String, String> hereName = new HashMap<>(), thereName = new HashMap<>();
        walk(local, "", here, hereName, 0);
        JSONArray l = files.call("tree", remote, "").getJSONArray("e");
        for (int i = 0; i < l.length(); i++) { JSONObject e = l.getJSONObject(i); String n = e.getString("n"); put(there, thereName, n, new Sig(e.optLong("s"), e.optLong("m"))); }
        Set<String> names = new TreeSet<>(here.keySet());
        names.addAll(there.keySet());
        int copied = 0;
        long kept = System.nanoTime();
        String trouble = null;
        try {
        for (String k : names) {
            Sig a = here.get(k), b = there.get(k);
            JSONObject o = seen.optJSONObject(k);
            boolean up = !dir.equals("down"), down = !dir.equals("up");
            boolean send, fetch, dated = false;
            if (a != null && b != null) {
                boolean ca = o == null || changed(o, "a", a), cb = o == null || changed(o, "b", b);
                if (o == null && a.s == b.s) { mark(seen, k, a, b); continue; } // the same file on both sides already
                if (o == null) { ca = a.m >= b.m; cb = !ca; } // two different files with one name: the newer is added beside the older
                if (!ca && !cb) continue;
                send = ca && up; fetch = cb && down; dated = true;
                if (!send && !fetch) continue;
            } else {
                if (o != null) continue; // copied before and then deleted on one side, or a dated copy
                send = a != null && up; fetch = b != null && down;
                if (!send && !fetch) continue;
            }
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                if (send) {
                    String n = hereName.get(k), as = dated ? date(n, a.m) : n;
                    File f = new File(local, n);
                    Files.Move m = done(files.put(() -> new FileInputStream(f), as, a.s, a.m, remote, true));
                    Sig there2 = new Sig(a.s, m.time);
                    if (dated) note(seen, key(parent(as) + m.name), "b", there2); else if (key(parent(n) + m.name).equals(k)) b = there2; else note(seen, key(parent(n) + m.name), "b", there2);
                    copied++;
                }
                if (fetch) {
                    String n = thereName.get(k), as = dated ? date(n, b.m) : n, safe = safe(as);
                    File t = new File(local, safe);
                    Files.Move m = done(files.get(remote, n, true, Files.into(t.getParentFile(), t.getName()), true));
                    added.accept(new File(m.link));
                    Sig here2 = new Sig(b.s, m.time);
                    String got = key(parent(safe) + m.name);
                    if (!dated && got.equals(k)) a = here2; else note(seen, got, "a", here2);
                    copied++;
                }
                mark(seen, k, a, b);
                if (System.nanoTime() - kept > 5_000_000_000L) { save(memory, seen); kept = System.nanoTime(); }
            } catch (Files.Failed e) {
                if (!files.ready() || e.getMessage().equals(Files.DROPPED)) throw e;
                trouble = (send ? hereName : thereName).get(k) + ": " + e.getMessage(); // go on with the others
            }
        }
        } finally { save(memory, seen); }
        if (trouble != null) throw new Files.Failed(trouble);
        return copied;
    }

    private static Files.Move done(Files.Move m) throws IOException, InterruptedException {
        m.finished.await();
        if (!m.ok()) throw new Files.Failed(m.state.equals("stop") ? "Stopped." : m.err);
        return m;
    }

    /** Windows sees upper and lower case as the same name. */
    static String key(String n) { return n.toLowerCase(Locale.ROOT); }
    static String parent(String n) { return n.substring(0, n.lastIndexOf('/') + 1); }
    static String safe(String n) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String p : n.split("/")) { if (p.equals("..") || p.equals(".") || p.isEmpty()) throw new Files.Failed("A name on the PC cannot be used."); b.append(b.length() > 0 ? "/" : "").append(Files.clean(p)); }
        return b.toString();
    }
    static String date(String n, long m) {
        int d = n.lastIndexOf('.');
        if (d <= n.lastIndexOf('/') + 1) d = n.length();
        return n.substring(0, d) + " (changed " + new SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(new Date(m * 1000)) + ")" + n.substring(d);
    }

    private static void put(Map<String, Sig> m, Map<String, String> names, String n, Sig s) throws IOException {
        if (names.putIfAbsent(key(n), n) == null) m.put(key(n), s);
        if (m.size() > MAX) throw new Files.Failed("This folder has more than 20,000 files. Choose a smaller one.");
    }

    private static void walk(File dir, String rel, Map<String, Sig> m, Map<String, String> names, int deep) throws IOException {
        File[] l = dir.listFiles();
        if (l == null) { if (deep == 0) throw new Files.Failed("The folder on the phone cannot be opened."); return; }
        for (File f : l) {
            if (f.getName().startsWith(".") || deep > 30) continue;
            if (f.isDirectory()) { if (f.getCanonicalPath().equals(new File(dir.getCanonicalFile(), f.getName()).getPath())) walk(f, rel + f.getName() + "/", m, names, deep + 1); }
            else if (f.isFile() && System.currentTimeMillis() - f.lastModified() > 5000) put(m, names, rel + f.getName(), new Sig(f.length(), f.lastModified() / 1000)); // one still being written waits for the next time
        }
    }

    private static boolean changed(JSONObject o, String side, Sig s) {
        JSONArray w = o.optJSONArray(side);
        return w == null || w.optLong(0) != s.s || Math.abs(w.optLong(1) - s.m) > 2;
    }

    private static void mark(JSONObject seen, String k, Sig a, Sig b) throws JSONException {
        JSONObject o = new JSONObject();
        if (a != null) o.put("a", new JSONArray().put(a.s).put(a.m));
        if (b != null) o.put("b", new JSONArray().put(b.s).put(b.m));
        seen.put(k, o);
    }

    /** Remembers a file this app made on one side. Both sides can get a dated copy with the same name. */
    private static void note(JSONObject seen, String k, String side, Sig s) throws JSONException {
        JSONObject o = seen.optJSONObject(k);
        if (o == null) seen.put(k, o = new JSONObject());
        o.put(side, new JSONArray().put(s.s).put(s.m));
    }

    private static JSONObject load(File f) throws IOException {
        if (!f.exists()) return new JSONObject();
        try (DataInputStream i = new DataInputStream(new FileInputStream(f))) {
            byte[] b = new byte[(int) f.length()];
            i.readFully(b);
            return new JSONObject(new String(b, java.nio.charset.StandardCharsets.UTF_8));
        } catch (JSONException e) { throw new Files.Failed("The list of synced files is damaged. Remove this sync and add it again."); }
    }

    private static void save(File f, JSONObject o) throws IOException {
        File t = new File(f.getPath() + ".tmp");
        try (FileOutputStream x = new FileOutputStream(t)) { x.write(o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        if (!t.renameTo(f)) throw new IOException("save");
    }
}
