package com.phoneremote.app;
import java.io.*; import java.net.*; import java.util.*; import org.json.*;
/** Files against the real Windows program under Wine: Windows paths, forbidden names, hidden files, sync. args: port code url driveC */
class WinFiles extends FileCopy {
    public static void main(String[] a) throws Exception {
        port = Integer.parseInt(a[0]); url = a[2]; File c = new File(a[3]), root = new File(c, "prtest"); phone = new File("/tmp/wf").getCanonicalFile(); got = new File(phone, "got"); phone.mkdirs();
        byte[] id, key;
        try (Socket s = new Socket("127.0.0.1", port)) { Proto p = new Proto(s.getInputStream(), s.getOutputStream(), Proto.PAIR, new byte[16], Proto.pairKey(a[1].replace("-", ""))); p.send("{\"t\":\"pair\",\"s\":\"Wine\"}"); JSONObject r = new JSONObject(p.recv()); id = Proto.unhex(r.getString("id")); key = Base64.getDecoder().decode(r.getString("key")); }
        Phone h = new Phone(id, key); Files f = h.files; ck(f.ready(), "Windows program accepts files");
        JSONArray l = f.call("ls", "", "").getJSONArray("e"); String save = null; for (int i = 0; i < l.length(); i++) if (l.getJSONObject(i).getString("n").equals("Downloads")) save = l.getJSONObject(i).getString("p") + "\\Phone Remote"; ck(save != null && l.toString().contains("Drive C:"), "Windows places " + l.length());
        write(new File(root, "in/ok.txt"), "ok", 60); JSONObject o = f.call("ls", "C:\\", "prtest"); ck(o.getString("p").equals("C:\\prtest") && o.getString("up").equals("C:\\"), "drive and folder"); ck(f.call("ls", "C:\\", "").optString("up").isEmpty(), "top of a drive");
        for (String[] n : new String[][]{{"a:b?.txt", "a_b_.txt"}, {"con.txt", "file con.txt"}, {"dot. ", "dot"}, {"..\\..\\x.txt", ".._.._x.txt"}, {"ছবি.jpg", "ছবি.jpg"}}) { Files.Move m = wait(f.put(() -> new ByteArrayInputStream("z".getBytes()), n[0], 1, 1700000000, null, false)); ck(m.ok() && m.name.replaceAll(" \\(\\d+\\)", "").equals(n[1]), n[0] + " becomes " + m.name + m.err); }
        ck(f.call("ls", save, "").getJSONArray("e").toString().contains("ছবি"), "received files are listed");
        for (String bad : new String[]{"\\\\server\\share", "..\\..", "relative", "\\\\?\\C:\\", "\\\\.\\pipe"}) ck(!why(() -> f.call("ls", bad, "")).isEmpty(), "refuses " + bad); ck(!why(() -> f.call("ls", "C:\\prtest", "..\\windows")).isEmpty() && !why(() -> f.call("ls", "C:\\prtest", "in:stream")).isEmpty(), "refuses tricks in names");
        ck(why(() -> f.call("pair", "C:\\", "")).contains("whole drive") && !why(() -> f.call("pair", "C:\\windows", "")).isEmpty(), "no sync of a drive or Windows"); f.call("pair", "C:\\prtest\\in", ""); File L = new File(phone, "s"), mem = new File("/tmp/wf.json"); mem.delete(); write(new File(L, "d/up.txt"), "up", 60); ck(Sync.run(f, L, "C:\\prtest\\in", "both", mem, x -> { }) == 2 && read(new File(root, "in/d/up.txt")).equals("up") && read(new File(L, "ok.txt")).equals("ok") && Sync.run(f, L, "C:\\prtest\\in", "both", mem, x -> { }) == 0, "sync with a Windows folder");
        // the right-click menu's command
        write(new File(root, "right click.txt"), "rc", 60); new ProcessBuilder("wine", a[4], "--send", "C:\\prtest\\right click.txt").start(); new ProcessBuilder("wine", a[4], "--send", "C:\\prtest\\in\\ok.txt").start(); for (int i = 0; i < 100 && !(new File(got, "right click.txt").exists() && new File(got, "ok.txt").exists()); i++) Thread.sleep(100); ck(read(new File(got, "right click.txt")).equals("rc") && read(new File(got, "ok.txt")).equals("ok"), "right-click command sends to the phone");
        System.out.println(bad == 0 ? "FILES ALL OK" : bad + " FILES FAILED"); System.exit(0);
    }
}
