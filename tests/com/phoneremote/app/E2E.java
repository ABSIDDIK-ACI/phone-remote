package com.phoneremote.app;
import java.net.*; import java.util.*; import java.io.*; import org.json.*;
/** Runs the phone's own link code against the PC program. args: port code */
public class E2E {
  static int port; static int bad = 0;
  static void ck(boolean b, String s) { System.out.println((b ? "ok   " : "FAIL ") + s); if (!b) bad++; }
  static Proto open(int mode, byte[] id, byte[] k) throws Exception { Socket s = new Socket("127.0.0.1", port); s.setSoTimeout(15000); return new Proto(s.getInputStream(), s.getOutputStream(), mode, id, k); }
  static boolean near(int c, int r, int g, int b) { return Math.abs((c >> 16 & 255) - r) < 12 && Math.abs((c >> 8 & 255) - g) < 12 && Math.abs((c & 255) - b) < 12; }
  /** Puts one picture together, and says how many tiles it had. */
  static int[] frame(Proto p, java.awt.image.BufferedImage[] im) throws Exception { int n = 0; while (true) { byte[] b = p.next(); if (b[0] != 2) continue; java.util.function.IntUnaryOperator u = i -> (b[i] & 255) << 8 | b[i + 1] & 255;
    if (im[0] == null) im[0] = new java.awt.image.BufferedImage(u.applyAsInt(4), u.applyAsInt(6), 1); im[0].createGraphics().drawImage(javax.imageio.ImageIO.read(new ByteArrayInputStream(b, 14, b.length - 14)), u.applyAsInt(8), u.applyAsInt(10), null); n++; if ((b[1] & 1) == 1) return new int[]{n}; } }
  static JSONObject until(Proto p, String t) throws Exception { while (true) { byte[] raw = p.next(); if (raw[0] == 2) continue; JSONObject o = new JSONObject(new String(raw, "UTF-8")); if (o.getString("t").equals(t)) return o; } }
  static void locked(Proto p) throws Exception { do p.send("{\"t\":\"st\"}"); while (until(p, "st").getInt("locked") != 1); }
  static boolean refused(int m, byte[] id, byte[] k) { try { open(m, id, k); return false; } catch (Proto.Refused e) { return true; } catch (Exception e) { return false; } }
  public static void main(String[] a) throws Exception {
    port = Integer.parseInt(a[0]); String code = a[1].replace("-", ""); byte[] zero = new byte[16];
    // pointer directions
    Pointer q = new Pointer(); long t = 1;
    java.util.function.Function<float[], int[]> turn = w -> { q.reset(); int x = 0, y = 0; for (int i = 1; i < 30; i++) { int[] d = q.turn(w[0], w[1], w[2], i * 10_000_000L); x += d[0]; y += d[1]; } return new int[]{x, y}; };
    q.gravity(0, 0, 9.8f); int[] r = turn.apply(new float[]{0, 0, -1}); ck(r[0] > 200 && r[1] == 0, "flat: turn right moves right " + Arrays.toString(r));
    r = turn.apply(new float[]{1, 0, 0}); ck(r[1] < -200 && r[0] == 0, "flat: tilt up moves up " + Arrays.toString(r));
    q.gravity(-9.8f, 0, 0); r = turn.apply(new float[]{1, 0, 0}); ck(r[0] > 200 && r[1] == 0, "on its side: turn right still moves right " + Arrays.toString(r));
    r = turn.apply(new float[]{0, 0, 1}); ck(r[1] < -200 && r[0] == 0, "on its side: tilt up still moves up " + Arrays.toString(r));
    q.gravity(0, 0, 9.8f); r = turn.apply(new float[]{.005f, .005f, .005f}); ck(r[0] == 0 && r[1] == 0, "still hand does not drift");
    // held sideways like a game pad, both ways round; the screen faces the player
    for (int rot : new int[]{90, 270}) {
      int k = rot == 90 ? 1 : -1; q.rotation = rot; q.gravity(k * 9.8f, 0, 0);
      r = turn.apply(new float[]{-k, 0, 0}); ck(r[0] > 200 && r[1] == 0, rot + ": turn right aims right " + Arrays.toString(r));
      r = turn.apply(new float[]{0, -k, 0}); ck(r[1] < -200 && r[0] == 0, rot + ": tip back aims up " + Arrays.toString(r));
      q.gravity(k * 7, 0, 7); r = turn.apply(new float[]{0, -k, 0}); ck(r[1] < -200 && r[0] == 0, rot + ": leaning back, tip still aims up " + Arrays.toString(r));
    }
    // the game pad
    List<String> sent = new ArrayList<>(); int[] mouse = new int[2];
    Pad pad = new Pad(new Pad.Out() { public void send(String o) { sent.add(o); } public void move(int x, int y) { mouse[0] += x; mouse[1] += y; } });
    java.util.function.Supplier<int[]> v = () -> { JSONArray o = new JSONObject(sent.get(sent.size() - 1)).getJSONArray("v"); int[] n = new int[7]; for (int i = 0; i < 7; i++) n[i] = o.getInt(i); return n; };
    pad.tick(1, 16); ck(sent.isEmpty(), "pad: closed sends nothing"); pad.open("drive", false, false, 35); pad.tick(1000, 16); pad.tick(1016, 16); ck(sent.size() == 1, "pad: no change, no message");
    pad.tick(1501, 16); ck(sent.size() == 2, "pad: repeats while held"); pad.fingers("4096,0,255,0,0,0,0"); pad.tick(1510, 16); ck(v.get()[0] == 4096 && v.get()[2] == 255, "pad: gas and hand brake");
    pad.fingers("nonsense"); pad.fingers("1,2,3,x,5,6,7"); pad.tick(1520, 16); ck(v.get()[0] == 4096, "pad: nonsense changes nothing");
    pad.tilt(true); for (int i = 0; i < 20; i++) pad.up(-9.8f * .5f, 9.8f * .866f, 0); pad.tick(1530, 16); int st = v.get()[3]; ck(st > 26000 && st < 29500, "wheel: 30 of 35 degrees right " + st);
    for (int i = 0; i < 20; i++) pad.up(9.8f, 0, 0); pad.tick(1540, 16); ck(v.get()[3] == -32767, "wheel: full left");
    for (int i = 0; i < 20; i++) pad.up(-9.8f * .17f, 7, 7); pad.center(); pad.tick(1550, 16); ck(v.get()[3] == 0, "wheel: set straight");
    pad.tilt(false); pad.fingers("0,0,0,-900,0,0,0"); pad.tick(1560, 16); ck(v.get()[3] == -900, "wheel: by finger when tilt is off");
    pad.close(); ck(sent.get(sent.size() - 1).contains("\"s\":\"\""), "pad: closing is told"); pad.aim(5, 5); ck(mouse[0] == 0, "pad: closed does not aim");
    pad.open("shoot", false, false, 35); pad.aim(5, -7); ck(mouse[0] == 5 && mouse[1] == -7, "aim moves the mouse"); pad.tilt(true); pad.up(0, 7, 7); pad.tick(2000, 16); ck(v.get()[3] == 0 && v.get()[4] == 0, "walk: still as held");
    for (int i = 0; i < 20; i++) pad.up(0, 2, 9.5f); pad.tick(2010, 16); ck(v.get()[4] > 30000 && v.get()[3] == 0, "walk: lean away goes forward"); for (int i = 0; i < 20; i++) pad.up(-5, 6, 6); pad.tick(2020, 16); ck(v.get()[3] > 30000, "walk: lean right");
    pad.fingers("0,0,0,-32767,0,0,0"); pad.tick(2030, 16); ck(v.get()[3] == -32767, "walk: the thumb goes first"); pad.close();
    pad.open("shoot", true, false, 35); pad.aim(20, -20); pad.tick(3000, 16); ck(v.get()[5] > 9000 && v.get()[6] > 9000 && mouse[0] == 5, "controller: aim is the right stick " + Arrays.toString(v.get())); pad.tick(3016, 16); ck(v.get()[5] == 0, "controller: stick returns"); pad.close();
    // pairing
    ck(refused(Proto.PAIR, zero, Proto.pairKey("AAAAABBBBBCCCCCDDDDD")), "wrong code refused");
    ck(refused(Proto.DEVICE, zero, new byte[32]), "unknown phone refused");
    Proto p = open(Proto.PAIR, zero, Proto.pairKey(code)); p.send("{\"t\":\"pair\",\"s\":\"Test phone\"}"); JSONObject j = until(p, "paired");
    byte[] id = Proto.unhex(j.getString("id")), key = Base64.getDecoder().decode(j.getString("key")); ck(key.length == 32, "paired with " + j.getString("pc"));
    ck(refused(Proto.PAIR, zero, Proto.pairKey(code)), "code works only once"); ck(refused(Proto.DEVICE, id, new byte[32]), "right phone id with wrong key refused");
    // discovery
    if (a.length > 2) { DatagramSocket u = new DatagramSocket(); u.setSoTimeout(3000); byte[] d = ("PRMQ1" + j.getString("pcId")).getBytes(); u.send(new DatagramPacket(d, d.length, InetAddress.getByName("127.0.0.1"), port)); DatagramPacket g = new DatagramPacket(new byte[128], 128); u.receive(g); ck(new String(g.getData(), 0, g.getLength()).equals("PRMR1" + j.getString("pcId")), "found by discovery"); } // Wine lacks a UDP call Go needs
    Proto c = open(Proto.DEVICE, id, key); JSONObject s = until(c, "st"); System.out.println("state " + s); ck(s.getString("pad").equals("k"), "PC says how games see the pad");
    c.send("{\"t\":\"ping\"}"); until(c, "pong"); ck(true, "ping");
    for (String m : new String[]{"{\"t\":\"mv\",\"x\":120,\"y\":-40}", "{\"t\":\"cl\",\"b\":\"l\"}", "{\"t\":\"sc\",\"x\":0,\"y\":-120}", "{\"t\":\"laser\",\"ok\":true}", "{\"t\":\"laser\",\"ok\":false}", "{\"t\":\"tx\",\"s\":\"Hi বাংলা 😀\"}", "{\"t\":\"ky\",\"k\":\"pgdn\",\"m\":[]}"}) c.send(m);
    c.send("{\"t\":\"gp\",\"s\":\"shoot\",\"k\":\"k\",\"b\":\"wasd\",\"v\":[4096,0,255,0,32767,0,0]}"); c.send("{\"t\":\"gp\",\"s\":\"\"}");
    c.send("{\"t\":\"ky\",\"k\":\"bogus\"}"); ck(until(c, "err").getString("s").contains("bogus"), "unknown key reported");
    if (a.length == 2) { c.send("{\"t\":\"go\",\"s\":\"C:/none here.txt\"}"); ck(until(c, "err").getString("s").startsWith("Not found on the PC"), "a missing file is explained"); c.send("{\"t\":\"go\",\"s\":\"C:/windows/win.ini\"}"); c.send("{\"t\":\"ping\"}"); JSONObject back = new JSONObject(c.recv()); while (back.getString("t").equals("st")) back = new JSONObject(c.recv()); ck(back.getString("t").equals("pong"), "a file opens without an error"); c.send("{\"t\":\"laser\",\"ok\":true}"); Thread.sleep(3000); c.send("{\"t\":\"laser\",\"ok\":false}"); }
    // the desktop
    ck(s.getBoolean("desk") && s.getJSONArray("macs").toString().matches("\\[(\"[0-9a-f:]{17}\",?)*\\]"), "PC tells how to wake it " + s.getJSONArray("macs"));
    c.send("{\"t\":\"clip\",\"s\":\"one\\nদুই 😀\"}"); ck(until(c, "note").getString("s").contains("Copied"), "text goes to the PC's clipboard");
    c.send("{\"t\":\"clipget\"}"); ck(until(c, "clip").getString("s").equals("one\nদুই 😀"), "and comes back the same");
    String big = "ব\u0001<".repeat(7000); c.send(new JSONObject().put("t", "clip").put("s", big.substring(0, 12000)).toString()); until(c, "note"); c.send("{\"t\":\"clipget\"}"); ck(until(c, "clip").getString("s").length() == 12000, "long text");
    c.send("{\"t\":\"clip\",\"s\":\"" + "\u2028".repeat(15000) + "\"}"); until(c, "note"); c.send("{\"t\":\"clipget\"}"); ck(until(c, "err").getString("s").contains("too long"), "text that does not fit is refused, and the link stays");
    c.send("{\"t\":\"info\"}"); JSONObject in = until(c, "info"); System.out.println("info " + in); JSONArray wl = in.getJSONArray("wins"); int note = 0; for (int i = 0; i < wl.length(); i++) if (wl.getJSONObject(i).getString("a").equalsIgnoreCase("notepad")) note = wl.getJSONObject(i).getInt("id"); ck(note != 0, "open windows are listed");
    c.send("{\"t\":\"win\",\"x\":" + note + ",\"k\":\"show\"}"); c.send("{\"t\":\"win\",\"x\":3,\"k\":\"show\"}"); ck(until(c, "err").getString("s").contains("already closed"), "a window that is gone is explained");
    if (a.length > 2) {
      ck(in.getInt("bat") == 64 && in.getJSONObject("play").getString("a").equals("Artist"), "battery and music"); c.send("{\"t\":\"vol\",\"x\":900}"); c.send("{\"t\":\"mute\",\"ok\":true}"); c.send("{\"t\":\"win\",\"x\":9,\"k\":\"close\"}"); Thread.sleep(300);
      c.send("{\"t\":\"info\"}"); in = until(c, "info"); ck(in.getInt("vol") == 100 && in.getBoolean("mute") && in.getJSONArray("wins").length() == 1, "volume, mute and closing a window");
    }
    if (a.length == 2) { c.send("{\"t\":\"view\",\"ok\":true}"); java.awt.image.BufferedImage[] im = {null}; frame(c, im); c.send("{\"t\":\"viewed\"}"); c.send("{\"t\":\"at\",\"k\":\"move\",\"x\":" + (65535 * 900 / 1200) + ",\"y\":" + (65535 * 100 / 800) + "}"); for (int i = 0; i < 6; i++) { frame(c, im); c.send("{\"t\":\"viewed\"}"); } javax.imageio.ImageIO.write(im[0], "png", new File("/tmp/shots/view.png")); ck(im[0].getWidth() == 1200, "the real screen arrives"); Process x = new ProcessBuilder("xdotool", "getmouselocation").start(); String at = new String(x.getInputStream().readAllBytes()); ck(at.matches("(?s)x:(899|900) y:(99|100) .*"), "the pointer goes where the finger is " + at); c.send("{\"t\":\"view\",\"ok\":false}"); }
    if (a.length > 2) { ck(s.getBoolean("notes"), "PC says it can send notifications"); c.send("{\"t\":\"notes\",\"ok\":true}"); ck(until(c, "notes").getString("s").contains("does not let"), "no list of notifications is explained"); }
    if (a.length > 2) { // stand-in PC: full unlock round trip
      c.send("{\"t\":\"unlock\",\"s\":\"\"}"); ck(until(c, "unlock").getBoolean("ok"), "unlock when already open is harmless");
      ck(s.getBoolean("go"), "PC says it opens websites and files"); c.send("{\"t\":\"go\",\"s\":\"//server/share/x.exe\"}"); ck(until(c, "err").getString("s").contains("full path"), "a network path is refused"); c.send("{\"t\":\"go\",\"s\":\"https://example.com/a\"}"); c.send("{\"t\":\"ping\"}"); until(c, "pong");
      // the PC's screen
      ck(s.getBoolean("screen"), "PC says it can show its screen"); c.send("{\"t\":\"at\",\"k\":\"tap\",\"x\":1,\"y\":1}"); c.send("{\"t\":\"view\",\"ok\":true,\"x\":0}"); java.awt.image.BufferedImage[] im = {null}; int[] n = frame(c, im); ck(n[0] > 40 && im[0].getWidth() == 1600 && near(im[0].getRGB(803, 402), 100, 100, 0), "the whole screen arrives, tiles " + n[0]);
      Thread.sleep(300); c.send("{\"t\":\"viewed\"}"); c.send("{\"t\":\"at\",\"k\":\"tap\",\"x\":32768,\"y\":32768}"); int tiles = 0, most = 0; for (int i = 0; i < 8 && !near(im[0].getRGB(800, 450), 255, 255, 255); i++) { n = frame(c, im); c.send("{\"t\":\"viewed\"}"); most = Math.max(most, n[0]); } ck(near(im[0].getRGB(800, 450), 255, 255, 255) && most <= 12, "after a tap only the changed part arrives, " + most);
      c.send("{\"t\":\"view\",\"ok\":true,\"x\":1}"); im[0] = null; for (int i = 0; i < 5; i++) { n = frame(c, im); c.send("{\"t\":\"viewed\"}"); if (n[0] > 40) break; } ck(near(im[0].getRGB(803, 202), 100, 50, 90), "the second screen"); c.send("{\"t\":\"view\",\"ok\":false}"); c.send("{\"t\":\"ping\"}"); until(c, "pong");
      c.send("{\"t\":\"view\",\"ok\":true,\"x\":0}"); frame(c, im); c.send("{\"t\":\"viewed\"}"); c.send("{\"t\":\"lock\"}"); JSONObject vw; do vw = until(c, "view"); while (!vw.has("s")); ck(vw.getString("s").equals("The PC is locked."), "locking ends the picture"); locked(c); ck(true, "lock is reported to the phone");
      c.send("{\"t\":\"view\",\"ok\":true}"); ck(until(c, "view").getString("s").equals("Unlock the PC first."), "a locked PC shows nothing");
      c.send("{\"t\":\"info\"}"); in = until(c, "info"); ck(in.getBoolean("locked") && !in.has("wins") && !in.has("play"), "a locked PC tells nothing"); c.send("{\"t\":\"clipget\"}"); ck(until(c, "err").getString("s").equals("Unlock the PC first."), "nor its clipboard");
      c.send("{\"t\":\"unlock\",\"s\":\"\"}"); ck(!until(c, "unlock").getBoolean("ok"), "unlock before setup refused");
      HttpURLConnection h = (HttpURLConnection) new URL(a[2].replace("/#", "/api/unlock?id=" + j.getString("id") + "#")).openConnection(); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", a[2].substring(a[2].indexOf('#') + 1));
      Thread th = new Thread(() -> { try { h.getInputStream().readAllBytes(); } catch (IOException e) { } }); th.start();
      String sec = until(c, "enroll").getString("s"); c.send("{\"t\":\"enrolled\",\"ok\":true}"); th.join(); ck(until(c, "st").getBoolean("unlock"), "unlock set up");
      byte[] w = Base64.getDecoder().decode(sec); w[0] ^= 1; c.send("{\"t\":\"unlock\",\"s\":\"" + Base64.getEncoder().encodeToString(w) + "\"}"); ck(!until(c, "unlock").getBoolean("ok"), "wrong unlock key refused");
      c.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); ck(until(c, "unlock").getBoolean("ok"), "unlock with the right key"); do c.send("{\"t\":\"st\"}"); while (until(c, "st").getInt("locked") != 0); ck(true, "unlock reported");
      // tap-only unlock. PR_LIMIT is 3 seconds here instead of an hour.
      c.send("{\"t\":\"lock\"}"); locked(c); c.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); String p1 = until(c, "pass").getString("s"); until(c, "unlock");
      c.send("{\"t\":\"lock\"}"); locked(c); c.send("{\"t\":\"quick\",\"s\":\"" + p1 + "\"}"); String p2 = until(c, "pass").getString("s"); ck(until(c, "unlock").getBoolean("ok") && !p1.equals(p2), "tap unlocks without a finger and gives a new pass");
      Thread.sleep(4000); c.send("{\"t\":\"lock\"}"); locked(c); c.send("{\"t\":\"quick\",\"s\":\"" + p1 + "\"}"); ck(until(c, "unlock").optString("need").equals("finger"), "a used pass is refused");
      c.send("{\"t\":\"quick\",\"s\":\"" + p2 + "\"}"); String p3 = until(c, "pass").getString("s"); ck(until(c, "unlock").getBoolean("ok"), "long use between locks does not count against the limit");
      c.send("{\"t\":\"lock\"}"); locked(c); Thread.sleep(5200); c.send("{\"t\":\"quick\",\"s\":\"" + p3 + "\"}"); JSONObject late = until(c, "unlock"); ck(late.optString("need").equals("finger"), "locked past the limit asks for the finger " + late);
      c.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); ck(until(c, "unlock").getBoolean("ok"), "the finger still works then");
    }
    Socket junk = new Socket("127.0.0.1", port); junk.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes()); junk.setSoTimeout(3000); int e; try { e = junk.getInputStream().read(); } catch (SocketException x) { e = -1; } ck(e == -1, "junk connection dropped");
    long t0 = System.nanoTime(); for (int i = 0; i < 2000; i++) c.send("{\"t\":\"mv\",\"x\":1,\"y\":0}"); c.send("{\"t\":\"ping\"}"); until(c, "pong"); System.out.println("2000 moves in " + (System.nanoTime() - t0) / 1000000 + " ms");
    System.out.println(bad == 0 ? "ALL OK" : bad + " FAILED"); System.exit(bad);
  }
}
