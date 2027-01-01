package com.phoneremote.app;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/**
 * Copies files over the link, in both directions. Mirrors files.go on the PC, which describes the messages.
 * There is no way to delete, move or replace anything. Plain Java, so it is tested off the phone.
 */
final class Files {
    /** The phone around it. */
    interface Host {
        /** Queues a message and returns at once. */
        void send(String json);
        /** Sends now, on this thread. False when the link is gone. */
        boolean now(byte[] b);
        String via();
        void changed();
        /** A new file among the received ones. */
        Sink receive(String name, long size) throws IOException;
        /** May the PC look at this phone's folders? */
        boolean open();
        JSONArray places() throws JSONException;
        /** Is this file or folder inside the shared storage? */
        boolean inside(File f) throws IOException;
        /** Compares the synced folders now. */
        void sync();
    }

    /** A new file being written. Nobody sees it until finish. */
    interface Sink {
        OutputStream out();
        /** Returns the name it got. time is in seconds, 0 when unknown. */
        String finish(long time) throws IOException;
        void abort();
        /** Seconds, after finish. */
        long time();
        String link();
    }

    interface Source { InputStream open() throws IOException; }

    static final class Move {
        int uid, num;
        boolean in, quiet;
        String name, state = "wait", err = "", link = "", key = ""; // the key stays the same when a file is tried again
        final long made = System.nanoTime();
        long size = -1, done, acked, unacked, time;
        Source from;
        InputStream src;
        Sink sink, to;
        JSONObject ask;
        final CountDownLatch finished = new CountDownLatch(1);
        boolean ok() { return state.equals("done"); }
        boolean ended() { return state.equals("fail") || state.equals("stop"); }
        boolean again() { return ended() && (quiet || !key.isEmpty()); }
    }

    static final class Failed extends IOException { Failed(String s) { super(s); } }

    static final String PART = ".phoneremote-part-";
    static final String DROPPED = "The connection dropped.";
    private final Host host;
    private final Map<Integer, Move> live = new HashMap<>();
    private final Map<Integer, BlockingQueue<JSONObject>> calls = new HashMap<>();
    private final LinkedList<Move> all = new LinkedList<>();
    private final ExecutorService queue = Executors.newSingleThreadExecutor(), pool = Executors.newCachedThreadPool();
    private static final java.util.concurrent.atomic.AtomicInteger uids = new java.util.concurrent.atomic.AtomicInteger();
    private final Map<Integer, Piece> pieces = new HashMap<>();
    private int next = -1;
    private boolean up;
    private long lost = System.nanoTime();

    Files(Host h) { host = h; }

    // ---- link state ----
    synchronized void up() { up = true; notifyAll(); }

    void down() {
        List<Move> end;
        synchronized (this) {
            if (up) lost = System.nanoTime();
            up = false;
            end = new ArrayList<>(live.values());
            for (BlockingQueue<JSONObject> c : calls.values()) c.add(new JSONObject());
            calls.clear();
            for (Piece p : pieces.values()) p.end(DROPPED);
            pieces.clear();
        }
        for (Move m : end) finish(m, "fail", DROPPED);
    }

    synchronized boolean ready() { return up; }

    /** After picking a file the link may need a moment to come back. */
    synchronized boolean await(long ms) throws InterruptedException {
        long end = System.nanoTime() + ms * 1_000_000;
        while (!up) { long left = (end - System.nanoTime()) / 1_000_000; if (left <= 0) return false; wait(left); }
        return true;
    }

    /** Nothing goes on after this. */
    void close() {
        down();
        List<Move> l;
        synchronized (this) { l = new ArrayList<>(all); }
        for (Move m : l) if (!m.state.equals("done")) finish(m, "fail", DROPPED);
        queue.shutdownNow();
        pool.shutdownNow();
    }

    /** What did not arrive, to go on with after switching to another PC and back. */
    synchronized List<Move> failed() { List<Move> l = new ArrayList<>(); for (Move m : all) if (m.again() && !m.quiet) l.add(m); return l; }
    synchronized void adopt(List<Move> l) { all.addAll(l); }

    // ---- trying again ----
    /** Starts a failed file once more, in the same line of the list. */
    void retry(int uid) {
        Move x = null, y;
        synchronized (this) {
            for (Move m : all) if (m.uid == uid) x = m;
            if (x == null || !x.again()) return;
            if (x.quiet) all.remove(x);
            y = new Move();
            y.uid = x.uid; y.name = x.name; y.in = x.in; y.key = x.key; y.from = x.from; y.ask = x.ask; y.time = x.from != null ? x.time : 0; y.size = x.from != null ? x.size : -1;
            if (!x.quiet) all.set(all.indexOf(x), y);
        }
        host.changed();
        if (x.quiet) { host.sync(); return; }
        if (y.ask != null) queue.execute(() -> run(y)); else pool.execute(() -> askAgain(y));
    }

    /** The PC started this file, so it is asked to do that again. */
    private void askAgain(Move y) {
        try {
            if (!await(60000)) throw new Failed("The PC was not found nearby.");
            synchronized (this) { if (!y.state.equals("wait")) return; }
            int i = number();
            wait(i, msg(i, "again").put("k", y.key), 20);
            synchronized (this) { all.remove(y); } // the PC's new try makes its own line
            host.changed();
        } catch (IOException e) { finish(y, "fail", e instanceof Failed ? e.getMessage() : DROPPED);
        } catch (InterruptedException | JSONException e) { finish(y, "fail", DROPPED); }
    }

    private void serveAgain(int i, String key) {
        Move x = null;
        synchronized (this) { for (Move m : all) if (!key.isEmpty() && m.key.equals(key) && m.ask != null) x = m; }
        if (x == null || x.ok()) { refuse(i, new Failed(x == null ? "The phone no longer knows this file. Choose it again there." : "This file has already arrived."), ""); return; }
        retry(x.uid);
        host.send(msg(i, "ok").toString());
    }

    synchronized boolean busy() { for (Move m : all) if (m.state.equals("run") || m.state.equals("wait")) return true; return false; }

    synchronized JSONArray list() throws JSONException {
        JSONArray a = new JSONArray();
        for (Move m : all) if (!m.quiet || m.state.equals("run") || m.state.equals("fail"))
            a.put(new JSONObject().put("id", m.uid).put("name", m.name).put("in", m.in).put("size", m.size).put("done", m.done).put("state", m.state).put("err", m.err).put("link", m.link).put("again", m.again()));
        return a;
    }

    // ---- messages from the PC, on the thread that reads the link ----
    void handle(JSONObject m) throws JSONException {
        int i = m.optInt("i");
        Move x;
        BlockingQueue<JSONObject> call;
        synchronized (this) { x = live.get(i); call = calls.get(i); }
        String op = m.optString("op");
        Piece p;
        synchronized (this) { p = pieces.get(i); }
        if (p != null) {
            if (op.equals("part")) { p.size = m.optLong("s"); p.time = m.optLong("m"); } else if (op.equals("end")) p.end(""); else if (op.equals("err")) p.end(m.optString("x"));
            return;
        }
        if (call != null && (op.equals("ls") || op.equals("ok") || op.equals("err"))) { call.add(m); return; }
        switch (op) {
            case "ls": pool.execute(() -> serveList(i, m.optString("p"), m.optString("n"))); break;
            case "get": pool.execute(() -> serveGet(i, m.optString("p"), m.optString("n"), m.optString("k"))); break;
            case "again": pool.execute(() -> serveAgain(i, m.optString("k"))); break;
            case "put":
                x = new Move();
                x.key = m.optString("k");
                add(x, i, m.optString("n"), true);
                x.size = m.optLong("s", -1);
                x.time = m.optLong("m");
                if (begin(x)) host.send(msg(i, "go").toString());
                break;
            case "meta":
                if (x != null && x.in && x.sink == null) { synchronized (this) { x.size = m.optLong("s", -1); x.time = m.optLong("m"); } begin(x); }
                break;
            case "go": if (x != null && !x.in) { Move y = x; pool.execute(() -> body(y)); } break;
            case "ack": if (x != null) synchronized (this) { x.acked = Math.max(x.acked, Math.min(m.optLong("s"), x.done)); notifyAll(); } break;
            case "end": if (x != null && x.in) saved(x); break;
            case "ok": if (x != null && !x.in) { synchronized (this) { x.name = m.optString("n", x.name); x.time = m.optLong("m", x.time); } finish(x, "done", ""); } break;
            case "stop": if (x != null) finish(x, "stop", ""); break;
            case "err": if (x != null) finish(x, "fail", m.optString("x")); break;
            default:
        }
    }

    void data(byte[] b) {
        if (b.length < 5) return;
        int num = ByteBuffer.wrap(b, 1, 4).getInt(), n = b.length - 5;
        Move x;
        Piece p;
        synchronized (this) { x = live.get(num); p = pieces.get(num); }
        if (p != null) { p.got.write(b, 5, n); return; }
        if (x == null || !x.in || x.sink == null) return; // stopped a moment ago
        try { x.sink.out().write(b, 5, n); } catch (IOException e) { fail(x, "The file could not be saved. The phone may be full."); return; }
        boolean ack;
        long at;
        synchronized (this) { x.done += n; x.unacked += n; ack = x.unacked >= window() / 4; if (ack) x.unacked = 0; at = x.done; }
        if (ack) try { host.send(msg(num, "ack").put("s", at).toString()); } catch (JSONException e) { throw new IllegalStateException(e); }
        host.changed();
    }

    static JSONObject msg(int i, String op) {
        try { return new JSONObject().put("t", "f").put("i", i).put("op", op).put("s", 0); } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private boolean slow() { return host.via().equals("Bluetooth"); }
    private long window() { return slow() ? 64 << 10 : 2 << 20; }

    private Move add(Move x, int num, String name, boolean in) {
        synchronized (this) {
            x.num = num;
            x.name = name;
            x.in = in;
            x.state = "run";
            if (!all.contains(x)) {
                int at = 0;
                for (int k = 0; k < all.size() && x.uid == 0; k++) { Move o = all.get(k); if (!x.key.isEmpty() && o.key.equals(x.key) && o.ended()) { x.uid = o.uid; all.remove(k); at = k; } }
                if (x.uid == 0) x.uid = uids.incrementAndGet();
                all.add(at, x);
            }
            live.put(num, x);
            trim();
        }
        host.changed();
        return x;
    }

    private void trim() {
        for (Iterator<Move> i = all.descendingIterator(); all.size() > 60 && i.hasNext(); ) { Move m = i.next(); if (m.ok() || m.ended() && (m.quiet || all.size() > 2000)) i.remove(); }
    }

    private boolean begin(Move x) {
        try {
            Sink k = x.to != null ? x.to : host.receive(clean(x.name), x.size);
            synchronized (this) { if (x.state.equals("run")) { x.sink = k; return true; } }
            k.abort();
        } catch (IOException e) { fail(x, e instanceof Failed ? e.getMessage() : "The file could not be saved on the phone."); }
        return false;
    }

    /** Sends the file, never having more than the window on the way. */
    private void body(Move x) {
        try {
            byte[] b = new byte[5 + (slow() ? 8 << 10 : 48 << 10)];
            b[0] = 1;
            ByteBuffer.wrap(b).putInt(1, x.num);
            long window = window();
            while (true) {
                int n = 0, k;
                while (n < b.length - 5 && (k = x.src.read(b, 5 + n, b.length - 5 - n)) > 0) n += k;
                if (n == 0) break;
                synchronized (this) {
                    while (x.state.equals("run") && x.done - x.acked + n > window) wait();
                    if (!x.state.equals("run")) return;
                    x.done += n;
                }
                if (!host.now(n == b.length - 5 ? b : Arrays.copyOf(b, 5 + n))) return; // the end of the link ends the move
                host.changed();
            }
            synchronized (this) { if (x.size >= 0 && x.done != x.size) throw new Failed("The file changed while it was being copied."); }
            host.now(msg(x.num, "end").toString().getBytes(StandardCharsets.UTF_8));
        } catch (InterruptedException e) { fail(x, DROPPED);
        } catch (Failed e) { fail(x, e.getMessage());
        } catch (IOException | RuntimeException e) { fail(x, "The file could not be read."); }
    }

    private void saved(Move x) {
        Sink k = x.sink;
        if (k == null || x.size >= 0 && x.done != x.size) { fail(x, "The file did not arrive complete."); return; }
        try {
            k.out().close();
            String n = k.finish(x.time);
            synchronized (this) { x.name = n; x.time = k.time(); x.link = k.link(); x.sink = null; }
        } catch (IOException e) { fail(x, "The file could not be saved. The phone may be full."); return; }
        try { host.send(msg(x.num, "ok").put("n", x.name).put("m", x.time).toString()); } catch (JSONException e) { throw new IllegalStateException(e); }
        finish(x, "done", "");
    }

    private void fail(Move x, String why) {
        finish(x, "fail", why);
        try { host.send(msg(x.num, "err").put("x", why).toString()); } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    /** Ends a move once. An incomplete copy that this app just made is taken away again. */
    private void finish(Move x, String state, String why) {
        Sink k;
        synchronized (this) {
            if (!x.state.equals("run") && !x.state.equals("wait")) return;
            x.state = state;
            x.err = why;
            live.remove(x.num);
            k = x.sink;
            x.sink = null;
            notifyAll();
        }
        if (k != null) k.abort();
        if (x.src != null) try { x.src.close(); } catch (IOException ignored) { }
        x.finished.countDown();
        host.changed();
    }

    void stop(int uid) {
        Move x = null;
        synchronized (this) { for (Move m : all) if (m.uid == uid) x = m; }
        if (x == null) return;
        int num = x.num;
        finish(x, "stop", "");
        if (num != 0) host.send(msg(num, "stop").toString());
    }

    // ---- what the phone asks of the PC ----
    private synchronized int number() { return next += 2; }

    /** op is ls, tree, pair or unpair. Waits for the whole answer. */
    JSONObject call(String op, String path, String name) throws IOException, InterruptedException, JSONException {
        int i = number();
        return wait(i, msg(i, op).put("p", path).put("n", name), op.equals("tree") ? 60 : 20);
    }

    JSONObject wait(int i, JSONObject ask, int seconds) throws IOException, InterruptedException, JSONException {
        BlockingQueue<JSONObject> q = new LinkedBlockingQueue<>();
        synchronized (this) { if (!up) throw new Failed("Not connected to the PC."); calls.put(i, q); }
        try {
            host.send(ask.toString());
            JSONArray l = new JSONArray();
            while (true) {
                JSONObject r = q.poll(seconds, TimeUnit.SECONDS);
                if (r == null) throw new Failed("The PC did not answer.");
                if (r.length() == 0) throw new Failed(DROPPED);
                if (r.optString("op").equals("err")) throw new Failed(r.optString("x"));
                JSONArray e = r.optJSONArray("e");
                for (int k = 0; e != null && k < e.length(); k++) l.put(e.get(k));
                if (!r.optBoolean("more")) return r.put("e", l);
            }
        } finally { synchronized (this) { calls.remove(i); } }
    }

    /** A piece of a file on the PC, only to be looked at. */
    static final class Piece {
        private final ByteArrayOutputStream got = new ByteArrayOutputStream();
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile String err = "";
        volatile long size, time;
        private void end(String why) { err = why; done.countDown(); }
        byte[] bytes() { return got.toByteArray(); }
    }

    Piece read(String path, String name, long at, int n) throws IOException, InterruptedException {
        int i = number();
        Piece p = new Piece();
        synchronized (this) { if (!up) throw new Failed(DROPPED); pieces.put(i, p); }
        try {
            host.send(msg(i, "read").put("p", path).put("n", name).put("o", at).put("c", n).toString());
            if (!p.done.await(30, TimeUnit.SECONDS)) throw new Failed("The PC did not answer.");
            if (!p.err.isEmpty()) throw new Failed(p.err);
            return p;
        } catch (JSONException e) { throw new IllegalStateException(e);
        } finally { synchronized (this) { pieces.remove(i); } }
    }

    private Move waiting(String name, boolean in, boolean quiet) {
        Move x = new Move();
        x.name = name; x.in = in; x.quiet = quiet; x.key = Long.toHexString(new java.security.SecureRandom().nextLong());
        synchronized (this) { x.uid = uids.incrementAndGet(); all.addFirst(x); trim(); }
        host.changed();
        return x;
    }

    /** One file from the PC. to is null for the folder of received files. */
    Move get(String path, String name, boolean rel, Sink to, boolean quiet) {
        Move x = waiting(name, true, quiet);
        x.to = to;
        try { x.ask = msg(0, "get").put("p", path).put("n", name).put("r", rel); } catch (JSONException e) { throw new IllegalStateException(e); }
        queue.execute(() -> run(x));
        return x;
    }

    /** One file to the PC. path is null for the PC's folder of received files. */
    Move put(Source s, String name, long size, long time, String path, boolean quiet) {
        Move x = waiting(name, false, quiet);
        x.from = s; x.size = size; x.time = time;
        try { x.ask = msg(0, "put").put("n", name).put("s", size).put("m", time); if (path != null) x.ask.put("p", path).put("r", true); } catch (JSONException e) { throw new IllegalStateException(e); }
        queue.execute(() -> run(x));
        return x;
    }

    private void run(Move x) {
        try {
            long since;
            synchronized (this) { since = (System.nanoTime() - Math.max(lost, x.made)) / 1_000_000; } // all waiting files share one minute
            if (!await(x.quiet ? 1000 : Math.max(0, 60000 - since))) { finish(x, "fail", "The PC was not found nearby."); return; }
            synchronized (this) { if (!x.state.equals("wait")) return; }
            if (x.from != null) x.src = x.from.open();
            int i = number();
            synchronized (this) {
                if (!x.state.equals("wait")) { if (x.src != null) x.src.close(); return; }
                if (!up) throw new Failed(DROPPED);
                add(x, i, x.name, x.in);
            }
            host.send(x.ask.put("i", i).put("k", x.key).toString());
            x.finished.await();
        } catch (Failed e) { finish(x, "fail", e.getMessage());
        } catch (InterruptedException | JSONException e) { finish(x, "fail", DROPPED);
        } catch (IOException | RuntimeException e) { finish(x, "fail", "The file could not be read."); }
    }

    // ---- what the PC asks of the phone ----
    private File at(String path, String name) throws IOException {
        if (!host.open()) throw new Failed("Browsing is off on the phone. Turn it on in the app, under Files.");
        if (name.contains("/") || name.equals("..")) throw new Failed("This folder cannot be opened.");
        File f = (name.isEmpty() ? new File(path) : new File(path, name)).getCanonicalFile();
        if (!host.inside(f)) throw new Failed("This folder cannot be opened.");
        return f;
    }

    /** Folders first, then files, by name. Hidden ones are left out. */
    static JSONArray folder(File f) throws IOException, JSONException {
        File[] l = f.listFiles();
        if (l == null) throw new Failed("This folder cannot be opened.");
        Arrays.sort(l, (a, b) -> a.isDirectory() != b.isDirectory() ? (a.isDirectory() ? -1 : 1) : a.getName().compareToIgnoreCase(b.getName()));
        JSONArray a = new JSONArray();
        for (File x : l) {
            if (x.getName().startsWith(".") || !x.isDirectory() && !x.isFile() || a.length() >= 5000) continue;
            a.put(new JSONObject().put("n", x.getName()).put("d", x.isDirectory()).put("s", x.isFile() ? x.length() : 0).put("m", x.lastModified() / 1000));
        }
        return a;
    }

    private void serveList(int i, String path, String name) {
        try {
            JSONArray a;
            String p = "", up = "";
            if (path.isEmpty()) { if (!host.open()) at("", ""); a = host.places(); }
            else {
                File f = at(path, name);
                a = folder(f);
                p = f.getPath();
                if (f.getParentFile() != null && host.inside(f.getParentFile())) up = f.getParent();
            }
            int k = 0;
            do {
                JSONArray part = new JSONArray();
                for (int size = 0; k < a.length() && size < 40000; k++) { JSONObject e = a.getJSONObject(k); part.put(e); size += 60 + 3 * (e.getString("n").length() + e.optString("p").length()); }
                host.send(msg(i, "ls").put("p", p).put("up", up).put("e", part).put("more", k < a.length()).toString());
            } while (k < a.length());
        } catch (IOException | JSONException e) { refuse(i, e, "This folder cannot be opened."); }
    }

    private void refuse(int i, Exception e, String other) {
        try { host.send(msg(i, "err").put("x", e instanceof Failed ? e.getMessage() : other).toString()); } catch (JSONException x) { throw new IllegalStateException(x); }
    }

    private void serveGet(int i, String path, String name, String key) {
        try {
            File f = at(path, name);
            if (!f.isFile()) throw new Failed("This file cannot be read.");
            Move x = new Move();
            x.key = key;
            x.src = new FileInputStream(f);
            x.size = f.length();
            add(x, i, f.getName(), false);
            // Not queued: the file's own pieces must not overtake it.
            if (host.now(msg(i, "meta").put("n", f.getName()).put("s", x.size).put("m", f.lastModified() / 1000).toString().getBytes(StandardCharsets.UTF_8))) body(x);
        } catch (IOException | JSONException e) { refuse(i, e, "This file cannot be read."); }
    }

    // ---- names and new files ----
    static String clean(String n) {
        StringBuilder b = new StringBuilder();
        for (char c : n.toCharArray()) b.append(c < 32 || c == 127 || "<>:\"/\\|?*".indexOf(c) >= 0 || c >= 0x202A && c <= 0x202E || c >= 0x2066 && c <= 0x2069 ? '_' : c);
        String s = b.toString().trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 120) { int d = s.lastIndexOf('.'); String e = d > 0 && s.length() - d <= 20 ? s.substring(d) : ""; s = s.substring(0, 120 - e.length()) + e; }
        return s.isEmpty() ? "file" : s;
    }

    /** A file in a folder. It is written under a temporary name, and gets a free name at the end. */
    static Sink into(File dir, String name) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new Failed("The folder on the phone cannot be written.");
        File part = File.createTempFile(PART, "", dir);
        OutputStream o = new BufferedOutputStream(new FileOutputStream(part), 64 << 10);
        return new Sink() {
            File at = part;
            @Override public OutputStream out() { return o; }
            @Override public String finish(long time) throws IOException {
                int d = name.lastIndexOf('.');
                String base = d > 0 ? name.substring(0, d) : name, ext = d > 0 ? name.substring(d) : "";
                File f = new File(dir, name);
                for (int i = 2; !f.createNewFile(); i++) { if (i > 9999) throw new IOException("no free name"); f = new File(dir, base + " (" + i + ")" + ext); }
                if (!part.renameTo(f)) { f.delete(); throw new IOException("rename"); } // takes the place of the empty file made a line above
                if (time > 0) f.setLastModified(time * 1000);
                at = f;
                return f.getName();
            }
            @Override public void abort() { try { o.close(); } catch (IOException ignored) { } part.delete(); }
            @Override public long time() { return at.lastModified() / 1000; }
            @Override public String link() { return at.getPath(); }
        };
    }
}
