package com.phoneremote.app;
import java.io.*; import java.net.*; import java.nio.charset.StandardCharsets; import java.nio.file.*; import java.util.*; import org.json.*;
/** The phone's file code against the stand-in PC program, over a real encrypted link. */
class FileCopy {
    static int bad; static void ck(boolean b, String m) { System.out.println((b ? "ok   " : "FAIL ") + m); if (!b) bad++; }
    static String url; static int port; static File phone, got; static boolean open = true, slow; static volatile boolean hold; static final Set<String> once = new HashSet<>();
    static JSONObject api(String p, String id, byte[] body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url.split("/#")[0] + "/api/" + p + (id.isEmpty() ? "" : "?" + (id.contains("=") ? id : "id=" + id))).openConnection(Proxy.NO_PROXY);
        c.setRequestMethod("POST"); c.setRequestProperty("X-Token", url.split("#")[1]); c.setDoOutput(true); c.getOutputStream().write(body);
        return new JSONObject(new String(c.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
    static class Phone implements Files.Host {
        final Files files = new Files(this); volatile Proto pr; volatile Socket s; int synced; final Object lock = new Object(); long peak;
        final java.util.concurrent.ExecutorService w = java.util.concurrent.Executors.newSingleThreadExecutor();
        Phone(byte[] id, byte[] key) throws Exception { connect(id, key); }
        void connect(byte[] id, byte[] key) throws Exception {
            s = new Socket("127.0.0.1", port); pr = new Proto(s.getInputStream(), s.getOutputStream(), Proto.DEVICE, id, key);
            send("{\"t\":\"caps\",\"ok\":" + open + "}");
            Proto pr = this.pr; Thread t = new Thread(() -> { try { while (true) { byte[] b = pr.next(); if (b[0] == 1) { files.data(b); continue; } JSONObject m = new JSONObject(new String(b, StandardCharsets.UTF_8)); if (m.getString("t").equals("f")) files.handle(m); else if (m.getString("t").equals("st") && m.optBoolean("files")) files.up(); } } catch (Exception e) { if (!(e instanceof IOException)) e.printStackTrace(); files.down(); } }); t.setDaemon(true); t.start();
            files.await(5000);
        }
        public void send(String j) { w.execute(() -> { try { pr.send(j); } catch (IOException e) { } }); }
        public boolean now(byte[] b) { try { if (slow) Thread.sleep(20); pr.send(b); return true; } catch (Exception e) { return false; } }
        public String via() { return slow ? "Bluetooth" : "Wi-Fi"; }
        public void changed() { if (hold) try { Thread.sleep(15); } catch (InterruptedException e) { } } public void sync() { synced++; }
        public Files.Sink receive(String n, long s) throws IOException { if (n.startsWith("once") && once.add(n)) throw new Files.Failed("Test says no."); return Files.into(got, n); }
        public boolean open() { return open; }
        public JSONArray places() throws JSONException { return new JSONArray().put(new JSONObject().put("n", "Phone storage").put("d", true).put("s", 0).put("p", phone.getPath())); }
        public boolean inside(File f) throws IOException { return (f.getPath() + "/").startsWith(phone.getCanonicalPath() + "/"); }
    }
    static void write(File f, byte[] b, long ago) throws IOException { f.getParentFile().mkdirs(); java.nio.file.Files.write(f.toPath(), b); f.setLastModified(System.currentTimeMillis() - ago * 1000); }
    static void write(File f, String s, long ago) throws IOException { write(f, s.getBytes(StandardCharsets.UTF_8), ago); }
    static String read(File f) throws IOException { return f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "(missing)"; }
    static List<String> names(File d) throws IOException { List<String> l = new ArrayList<>(); try (java.util.stream.Stream<Path> s = java.nio.file.Files.walk(d.toPath())) { s.filter(java.nio.file.Files::isRegularFile).forEach(p -> l.add(d.toPath().relativize(p).toString())); } Collections.sort(l); return l; }
    static String why(java.util.concurrent.Callable<?> c) { try { c.call(); return ""; } catch (Exception e) { return String.valueOf(e.getMessage()); } }
    static Files.Move wait(Files.Move m) throws Exception { if (!m.finished.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new Exception("stuck: " + m.name + " " + m.state + " " + m.done); return m; }

    static JSONObject row(String name) throws Exception { JSONArray l = api("state", "", new byte[0]).getJSONArray("moves"); for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("name").equals(name)) return l.getJSONObject(i); return new JSONObject(); }
    static int rows(JSONArray l, String name) { int n = 0; for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("name").equals(name)) n++; return n; }
    interface C { boolean ok() throws Exception; } static boolean soon(C c) throws Exception { for (int i = 0; i < 160; i++) { if (c.ok()) return true; Thread.sleep(50); } return false; }
    static boolean same(File f, byte[] b) throws Exception { return f.exists() && f.length() == b.length && Arrays.equals(b, java.nio.file.Files.readAllBytes(f.toPath())); }
    static void cut(Phone h) throws Exception { h.s.close(); soon(() -> !h.files.ready()); Thread.sleep(300); }

    /** Looking at a file without copying it. */
    static void looks(byte[] id, byte[] key, File pc, byte[] big) throws Exception {
        Phone h = new Phone(id, key); File d = new File(pc, "Look"); write(new File(d, "big.bin"), big, 60); write(new File(d, "empty.txt"), "", 60); write(new File(d, "a.txt"), "hello", 60);
        int before = h.files.list().length(), rows = api("state", "", new byte[0]).getJSONArray("moves").length(); String[] had = got.list();
        PcFile f = new PcFile(h.files, d.getPath(), "big.bin", false); Random r = new Random(3); byte[] b = new byte[300000]; boolean ok = true;
        for (int i = 0; i < 60; i++) { int at = r.nextInt(big.length), n = f.read(at, b, 5, 1 + r.nextInt(290000), i % 5); for (int k = 0; k < n; k++) if (b[5 + k] != big[at + k]) ok = false; }
        ck(ok, "pieces from anywhere in a file are right"); ck(f.read(big.length, b, 0, 10, 0) == -1, "the end of the file is known"); ck(Arrays.equals(f.all(1 << 30), big), "the whole file"); f.close();
        PcFile s = new PcFile(h.files, d.getPath(), "big.bin", true); ck(Arrays.equals(s.all(100000), Arrays.copyOf(big, 100000)), "small pieces for Bluetooth");
        // the link goes and comes back in the middle
        cut(h); new Thread(() -> { try { Thread.sleep(700); h.connect(id, key); } catch (Exception e) { } }).start(); ck(s.read(big.length - 1000, b, 0, 1000, 0) == 1000 && b[999] == big[big.length - 1], "waits for the connection to come back");
        write(new File(d, "big.bin"), Arrays.copyOf(big, big.length - 7), 10); ck(why(() -> { s.read(big.length / 2, b, 0, 1000, 0); return 1; }).contains("changed on the PC"), "a changed file is noticed"); s.close(); ck(why(() -> { s.read(0, b, 0, 10, 0); return 1; }).equals("Closed."), "nothing after closing");
        PcFile e = new PcFile(h.files, d.getPath(), "empty.txt", false); ck(e.all(100).length == 0, "an empty file"); e.close();
        for (String n : new String[]{"none.txt", "../a.txt", "..", "", "a.txt/.."}) { PcFile x = new PcFile(h.files, d.getPath(), n, false); ck(!why(() -> { x.all(100); return 1; }).isEmpty(), "refused: '" + n + "'"); x.close(); }
        ck(h.files.list().length() == before && api("state", "", new byte[0]).getJSONArray("moves").length() == rows && Arrays.equals(had, got.list()), "looking copies nothing"); h.s.close(); soon(() -> !h.files.ready()); Thread.sleep(300);
    }

    /** Every way a file can start, cut off in the middle and tried again from either side. */
    static void retries(byte[] id, byte[] key, String dev, File pc, File save, File offer, byte[] big) throws Exception {
        Phone h = new Phone(id, key); Files f = h.files; for (String n : new String[]{"r1.bin", "r2.bin", "r3.bin", "r4.bin"}) write(new File(pc, "Retry/" + n), big, 60);
        for (boolean pcAsks : new boolean[]{false, true}) {
            String t = pcAsks ? "B" : "A";
            slow = true; Files.Move m = f.put(() -> new ByteArrayInputStream(big), "up" + t + ".bin", big.length, 0, null, false); soon(() -> m.done > 0); cut(h); slow = false; ck(m.again(), t + " phone to PC: can be tried again"); h.connect(id, key);
            if (pcAsks) { JSONObject o = row("upB.bin"); ck(o.getBoolean("again") && !api("retry", o.getInt("id") + "", new byte[0]).has("error"), "asked on the PC"); } else f.retry(m.uid);
            ck(soon(() -> same(new File(save, "up" + t + ".bin"), big) && row("up" + t + ".bin").optString("state").equals("done")) && rows(f.list(), "up" + t + ".bin") == 1 && rows(api("state", "", new byte[0]).getJSONArray("moves"), "up" + t + ".bin") == 1, t + " arrives whole, one line on each side");
            hold = true; Files.Move g = f.get(pc + "/Retry", pcAsks ? "r2.bin" : "r1.bin", false, null, false); soon(() -> g.done > 0); cut(h); hold = false; h.connect(id, key); if (pcAsks) { soon(() -> row("r2.bin").optBoolean("again")); api("retry", row("r2.bin").getInt("id") + "", new byte[0]); } else f.retry(g.uid);
            ck(soon(() -> same(new File(got, g.name), big)) && rows(f.list(), g.name) == 1, t + " copy from the PC tried again " + f.list() + g.state + g.err + g.done + row(g.name));
            String n = pcAsks ? "r3.bin" : "r4.bin"; hold = true; write(offer, pc + "/Retry/" + n, 0); soon(() -> rows(f.list(), n) == 1); cut(h); hold = false; h.connect(id, key); ck(soon(() -> row(n).optBoolean("again")), t + " right-click file: can be tried again on the PC");
            if (pcAsks) api("retry", row(n).getInt("id") + "", new byte[0]); else { JSONArray l = f.list(); for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("name").equals(n)) { ck(l.getJSONObject(i).getBoolean("again"), "and on the phone"); f.retry(l.getJSONObject(i).getInt("id")); } }
            ck(soon(() -> same(new File(got, n), big) && row(n).optString("state").equals("done")) && rows(f.list(), n) == 1, t + " right-click file arrives");
            String q = "pull" + t + ".bin"; write(new File(phone, "Pull/" + q), big, 60); slow = true; api("phone-copy", dev, new JSONObject().put("Path", phone + "/Pull").put("Names", new JSONArray().put(q)).toString().getBytes()); soon(() -> rows(f.list(), q) == 1); cut(h); slow = false; h.connect(id, key); soon(() -> row(q).optBoolean("again"));
            if (pcAsks) api("retry", row(q).getInt("id") + "", new byte[0]); else { JSONArray l = f.list(); for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("name").equals(q)) f.retry(l.getJSONObject(i).getInt("id")); }
            ck(soon(() -> same(new File(save, q), big)), t + " PC copy from the phone arrives");
        }
        // retry all: several at once, also after switching to another PC and back
        slow = true; List<Files.Move> l = new ArrayList<>(); for (int i = 0; i < 5; i++) { int k = i; l.add(f.put(() -> new ByteArrayInputStream(big), "all" + k + ".bin", big.length, 0, null, false)); } soon(() -> l.get(0).done > 0); h.s.close(); soon(() -> !f.ready()); f.close(); slow = false; ck(f.failed().size() == 5, "all five are remembered"); Phone h2 = new Phone(id, key); h2.files.adopt(f.failed()); for (Files.Move m : h2.files.failed()) h2.files.retry(m.uid);
        ck(soon(() -> { for (int i = 0; i < 5; i++) if (!same(new File(save, "all" + i + ".bin"), big)) return false; return true; }), "retry all brings all five"); ck(h2.files.failed().isEmpty() && names(save).stream().noneMatch(s -> s.contains("part") || s.startsWith("all") && s.contains("(")), "nothing left over, nothing twice");
        ck(why(() -> { h2.files.wait(9001, Files.msg(9001, "again").put("k", "nosuchkey"), 5); return 0; }).contains("no longer knows"), "an unknown file is refused");
        write(new File(pc, "Retry/gone.bin"), big, 60); once.remove("once.txt"); write(new File(pc, "Retry/once.txt"), "o", 60); write(offer, pc + "/Retry/once.txt", 0); ck(soon(() -> row("once.txt").optBoolean("again")), "refused file can be tried again"); new File(pc, "Retry/once.txt").delete(); api("retry", row("once.txt").getInt("id") + "", new byte[0]); ck(soon(() -> row("once.txt").optString("err").contains("cannot be read") && row("once.txt").optBoolean("again")), "a file that is gone says so and keeps its button");
        h2.s.close();
    }

    public static void main(String[] a) throws Exception { Thread.setDefaultUncaughtExceptionHandler((t, e) -> { if (t.getName().equals("main")) { e.printStackTrace(); System.exit(1); } });
        port = Integer.parseInt(a[0]); url = a[2]; File pc = new File(a[3]), save = new File(a[4]); phone = new File(a[5]).getCanonicalFile(); got = new File(phone, "Download/Phone Remote"); phone.mkdirs();
        byte[] id, key; String dev;
        try (Socket s = new Socket("127.0.0.1", port)) { Proto p = new Proto(s.getInputStream(), s.getOutputStream(), Proto.PAIR, new byte[16], Proto.pairKey(a[1].replace("-", ""))); p.send("{\"t\":\"pair\",\"s\":\"Test\"}"); JSONObject r = new JSONObject(p.recv()); dev = r.getString("id"); id = Proto.unhex(dev); key = Base64.getDecoder().decode(r.getString("key")); }
        Phone h = new Phone(id, key); Files f = h.files;
        ck(f.ready(), "the PC accepts files");
        if (a.length > 7) { write(new File(phone, "DCIM/p1.jpg"), "photo", 50); write(new File(phone, "DCIM/p2.jpg"), "photo2", 50); f.call("pair", pc.getPath(), ""); Thread.sleep(40000); return; } // a phone for the page test
        byte[] big = new byte[30_000_000]; new Random(5).nextBytes(big);
        long t = System.nanoTime(); Files.Move m = wait(f.put(() -> new ByteArrayInputStream(big), "ছবি big.bin", big.length, 1700000000, null, false));
        ck(m.ok() && Arrays.equals(big, java.nio.file.Files.readAllBytes(new File(save, "ছবি big.bin").toPath())) && new File(save, "ছবি big.bin").lastModified() == 1700000000000L, "30 MB to the PC in " + (System.nanoTime() - t) / 1000000 + " ms " + m.err);
        m = wait(f.put(() -> new ByteArrayInputStream("two".getBytes()), "ছবি big.bin", 3, 0, null, false));
        ck(m.name.equals("ছবি big (2).bin") && new File(save, "ছবি big.bin").length() == big.length, "an existing file on the PC is not replaced: " + m.name);
        m = wait(f.put(() -> new ByteArrayInputStream("x".getBytes()), "../../evil.txt", 1, 0, null, false)); ck(m.ok() && !new File(save, "../../evil.txt").exists() && names(save).size() == 3, "a path in a name stays in the folder: " + m.name);
        m = wait(f.put(() -> new ByteArrayInputStream(new byte[0]), "empty.txt", 0, 0, null, false)); ck(m.ok(), "empty file");
        m = wait(f.put(() -> new ByteArrayInputStream("abc".getBytes()), "unknown.txt", -1, 0, null, false)); ck(m.ok() && read(new File(save, "unknown.txt")).equals("abc"), "file of unknown size");
        m = wait(f.put(() -> new ByteArrayInputStream("abc".getBytes()), "short.txt", 10, 0, null, false)); Thread.sleep(200); ck(!m.ok() && !new File(save, "short.txt").exists() && names(save).stream().noneMatch(n -> n.contains("part")), "a file that shrinks leaves nothing behind: " + m.err);
        // browsing the PC
        write(new File(pc, "Docs/a.txt"), "hello", 100); write(new File(pc, "Docs/sub/b.txt"), "b", 100); write(new File(pc, "Docs/.hidden"), "b", 100); write(new File(pc, "Docs/big.bin"), big, 100);
        for (int i = 0; i < 1500; i++) write(new File(pc, "Many/a file with a fairly long name number " + i + ".txt"), "", 100);
        JSONObject l = f.call("ls", pc.getPath(), "Docs"); ck(l.getJSONArray("e").length() == 3 && l.getJSONArray("e").getJSONObject(0).getString("n").equals("sub") && l.getString("p").equals(new File(pc, "Docs").getPath()), "PC folder list");
        ck(f.call("ls", pc.getPath(), "Many").getJSONArray("e").length() == 1500, "long PC folder list"); ck(f.call("ls", "", "").getJSONArray("e").length() > 0, "PC places");
        m = wait(f.get(pc + "/Docs", "big.bin", false, null, false)); ck(m.ok() && Arrays.equals(big, java.nio.file.Files.readAllBytes(new File(got, "big.bin").toPath())), "30 MB from the PC " + m.err);
        m = wait(f.get(pc + "/Docs", "a.txt", false, null, false)); m = wait(f.get(pc + "/Docs", "a.txt", false, null, false)); ck(read(new File(got, "a (2).txt")).equals("hello"), "a second copy gets its own name on the phone");
        m = wait(f.get(pc + "/Docs", "none.txt", false, null, false)); ck(!m.ok(), "missing file: " + m.err); ck(!why(() -> f.call("ls", pc + "/Docs", "..")).isEmpty(), "no .. in names");
        for (String op : new String[]{"rm", "del", "mv", "delete", "move", "rename"}) h.send(Files.msg(901, op).put("p", pc + "/Docs").put("n", "a.txt").toString());
        Thread.sleep(200); ck(read(new File(pc, "Docs/a.txt")).equals("hello"), "delete and move do nothing");
        // stop
        slow = true; Files.Move sl = f.put(() -> new ByteArrayInputStream(big), "stopped.bin", big.length, 0, null, false); Files.Move after = f.put(() -> new ByteArrayInputStream("q".getBytes()), "after.txt", 1, 0, null, false); Thread.sleep(500); long d = sl.done; f.stop(sl.uid); wait(sl); wait(after); slow = false;
        ck(d > 0 && d < 5_000_000 && sl.state.equals("stop") && after.ok() && !new File(save, "stopped.bin").exists(), "stop ends one file and the next goes on (" + d + ")");
        // PC to phone, and the PC browsing the phone
        write(new File(phone, "DCIM/p1.jpg"), "photo", 50); write(new File(phone, "DCIM/p2.jpg"), big, 50);
        JSONObject r = api("send", "id=" + dev + "&name=from%20pc.txt", "pc".getBytes()); ck(!r.has("error") && read(new File(got, "from pc.txt")).equals("pc"), "PC sends a file " + r);
        r = api("phone-folder", dev, "{}".getBytes()); ck(r.getJSONArray("list").length() == 1, "PC sees the phone's places"); r = api("phone-folder", dev, new JSONObject().put("Path", phone.getPath()).put("Name", "DCIM").toString().getBytes()); ck(r.getJSONArray("list").length() == 2 && r.getString("up").equals(phone.getPath()), "PC lists a phone folder");
        ck(api("phone-folder", dev, "{\"Path\":\"/etc\"}".getBytes()).has("error"), "PC cannot leave the shared storage");
        ck(api("phone-folder", dev, new JSONObject().put("Path", phone.getPath()).put("Name", "..").toString().getBytes()).has("error"), "nor with ..");
        api("phone-copy", dev, new JSONObject().put("Path", phone + "/DCIM").put("Names", new JSONArray().put("p1.jpg").put("p2.jpg")).toString().getBytes()); for (int i = 0; i < 100 && !(new File(save, "p2.jpg").length() == big.length); i++) Thread.sleep(50);
        ck(read(new File(save, "p1.jpg")).equals("photo") && new File(save, "p2.jpg").length() == big.length, "PC copies files from the phone");
        open = false; ck(api("phone-folder", dev, "{}".getBytes()).optString("error").contains("Browsing is off"), "the phone can refuse browsing"); open = true;
        // sync
        File mem = new File(phone.getParentFile(), "sync.json"), L = new File(phone, "Sync"), R = new File(pc, "Sync"); L.mkdirs(); R.mkdirs(); List<File> added = new ArrayList<>();
        java.util.concurrent.Callable<Integer> run = () -> Sync.run(f, L, R.getPath(), "both", mem, added::add);
        ck(why(run).contains("not set up"), "a folder must be added first"); f.call("pair", R.getPath(), "");
        write(new File(L, "one.txt"), "one", 100); write(new File(L, "deep/er/two.txt"), "two", 100); write(new File(R, "three.txt"), "three", 100); write(new File(R, "x/four.txt"), "four", 100); write(new File(L, "same.txt"), "same", 90); write(new File(R, "same.txt"), "same", 30); write(new File(L, "busy.txt"), "busy", 0); write(new File(L, ".secret"), "s", 100);
        ck(run.call() == 4 && names(L).toString().equals("[.secret, busy.txt, deep/er/two.txt, one.txt, same.txt, three.txt, x/four.txt]") && names(R).toString().equals("[deep/er/two.txt, one.txt, same.txt, three.txt, x/four.txt]"), "first sync copies both ways " + names(L) + names(R));
        ck(Math.abs(new File(L, "one.txt").lastModified() - new File(R, "one.txt").lastModified()) < 2000 && added.size() == 2, "times are kept"); write(new File(L, "busy.txt"), "busy", 60); ck(run.call() == 1 && run.call() == 0, "a second run copies only what is new");
        new File(L, "three.txt").delete(); new File(R, "one.txt").delete(); ck(run.call() == 0 && !new File(L, "three.txt").exists() && new File(R, "three.txt").exists() && new File(L, "one.txt").exists() && !new File(R, "one.txt").exists(), "a deleted file stays deleted there and stays on the other side");
        write(new File(L, "busy.txt"), "busy changed", 30); int n = run.call(); String dated = names(R).stream().filter(s -> s.startsWith("busy (changed")).findFirst().orElse(""); ck(n == 1 && read(new File(R, "busy.txt")).equals("busy") && read(new File(R, dated)).equals("busy changed") && run.call() == 0, "a changed file arrives beside the old one: " + dated);
        write(new File(L, "same.txt"), "from phone", 20); write(new File(R, "same.txt"), "from the pc", 25); ck(run.call() == 2 && read(new File(L, "same.txt")).equals("from phone") && read(new File(R, "same.txt")).equals("from the pc") && run.call() == 0, "changed on both sides: both are kept on both " + names(L));
        write(new File(L, "Case.TXT"), "c", 60); write(new File(R, "case.txt"), "c", 60); ck(run.call() == 0, "names that differ only in case are one file");
        File L2 = new File(phone, "Up"), R2 = new File(pc, "Up"), mem2 = new File(mem.getPath() + "2"); R2.mkdirs(); write(new File(L2, "u.txt"), "u", 60); write(new File(R2, "r.txt"), "r", 60); f.call("pair", R2.getPath(), ""); ck(Sync.run(f, L2, R2.getPath(), "up", mem2, x -> { }) == 1 && !new File(L2, "r.txt").exists() && Sync.run(f, L2, R2.getPath(), "up", mem2, x -> { }) == 0, "phone to PC only"); ck(Sync.run(f, L2, R2.getPath(), "down", mem2, x -> { }) == 1 && new File(L2, "r.txt").exists(), "PC to phone only");
        // right-click menu on the PC
        write(new File(pc, "Docs/ü 1.txt"), "m1", 60); write(new File(pc, "Docs/m2.txt"), "m2", 60); write(new File(a[6]), pc + "/Docs/ü 1.txt\n" + pc + "/Docs/m2.txt", 0); for (int i = 0; i < 60 && !new File(got, "m2.txt").exists() | !new File(got, "ü 1.txt").exists(); i++) Thread.sleep(50); ck(read(new File(got, "ü 1.txt")).equals("m1") && read(new File(got, "m2.txt")).equals("m2") && new File(got, "m2.txt").lastModified() < System.currentTimeMillis() - 50000, "right-click files arrive on the phone");
        // locked PC
        h.send("{\"t\":\"lock\"}"); Thread.sleep(700); ck(why(() -> f.call("ls", pc.getPath(), "Docs")).contains("Unlock"), "a locked PC shows no folders"); m = wait(f.get(pc + "/Docs", "a.txt", false, null, false)); ck(!m.ok(), "a locked PC gives no files: " + m.err); ck(why(() -> f.call("pair", pc + "/Docs", "")).contains("Unlock"), "nor a new sync folder");
        write(new File(R, "late.txt"), "late", 60); ck(run.call() == 1, "sync goes on while locked"); m = wait(f.put(() -> new ByteArrayInputStream("l".getBytes()), "locked.txt", 1, 0, null, false)); ck(m.ok(), "a locked PC still receives files");
        java.nio.file.Files.createSymbolicLink(new File(R, "out").toPath(), new File(pc, "Docs").toPath()); m = wait(f.get(R.getPath(), "out/a.txt", true, null, false)); ck(!m.ok(), "a link inside a synced folder does not lead out: " + m.err); ck(!why(() -> f.call("ls", R.getPath(), "out")).isEmpty(), "nor in a list");
        f.call("unpair", R.getPath(), ""); ck(why(run).contains("not set up"), "removed sync is refused");
        // link drops in the middle
        slow = true; Files.Move z = f.put(() -> new ByteArrayInputStream(big), "cut.bin", big.length, 0, null, false); Thread.sleep(400); h.s.close(); wait(z); slow = false; Thread.sleep(300); ck(z.err.equals(Files.DROPPED) && names(save).stream().noneMatch(s -> s.contains("cut") || s.contains("part")), "a dropped link leaves nothing behind"); ck(!f.ready() && why(run).contains("Not connected"), "and says so");
        write(new File(a[6]), pc + "/Docs/a.txt", 0); Thread.sleep(1200); int had = names(got).size(); h = new Phone(id, key); for (int i = 0; i < 60 && names(got).size() == had; i++) Thread.sleep(50); ck(names(got).size() == had + 1, "right-click files wait for the phone");
        h.s.close(); Thread.sleep(200); write(new File(save.getParentFile(), "open"), "", 0); looks(id, key, pc, big); retries(id, key, dev, pc, save, new File(a[6]), Arrays.copyOf(big, 6_000_000));
        System.out.println(bad == 0 ? "ALL OK" : bad + " FAILED"); System.exit(bad);
    }
}
