package com.phoneremote.app;
import java.net.*; import java.util.*; import java.io.*; import org.json.*;
/** Internet mode: the phone's own code, the real relay and the PC program. args: port code uiUrl */
public class Far {
  static final String RELAY = "ws://127.0.0.1:47990/v1/0123456789abcdef0123456789abcdef/phone"; static int bad;
  static void ck(boolean b, String s) { System.out.println((b ? "ok   " : "FAIL ") + s); if (!b) bad++; }
  static int status(String u, String k) throws Exception { try { new Ws(u, k, 5000).close(); return 101; } catch (Ws.Status e) { return e.code; } }
  static Proto far(int mode, byte[] id, byte[] k) throws Exception { Ws w = new Ws(RELAY, "testkey", 5000); last = w; return new Proto(w.input, w.out, mode, id, k); }
  static Ws last;
  public static void main(String[] a) throws Exception {
    E2E.port = Integer.parseInt(a[0]); String code = a[1].replace("-", ""); byte[] zero = new byte[16];
    ck(status(RELAY, "wrong") == 403, "stranger without the access key is turned away");
    ck(status(RELAY.replace("/0123", "/9123"), "testkey") == 404, "a PC that is not connected is reported");
    try { far(Proto.PAIR, zero, Proto.pairKey(code)); ck(false, "pairing over the internet refused"); } catch (Proto.Refused e) { ck(true, "pairing over the internet refused, even with the right code"); }
    Proto n = E2E.open(Proto.PAIR, zero, Proto.pairKey(code)); n.send("{\"t\":\"pair\",\"s\":\"Test\"}"); JSONObject j = E2E.until(n, "paired");
    byte[] id = Proto.unhex(j.getString("id")), key = Base64.getDecoder().decode(j.getString("key"));
    n = E2E.open(Proto.DEVICE, id, key); JSONObject r = E2E.until(n, "st").getJSONObject("relay"); ck(r.getString("k").equals("testkey"), "a nearby phone learns the relay");
    try { far(Proto.DEVICE, id, new byte[32]); ck(false, "wrong key refused"); } catch (Proto.Refused e) { ck(true, "wrong phone key refused through the relay"); }
    Proto c = far(Proto.DEVICE, id, key); JSONObject s = E2E.until(c, "st"); ck(s.getString("via").equals("Internet"), "connected over the internet");
    ck(!s.optBoolean("files"), "files are off over the internet"); c.send("{\"t\":\"caps\",\"ok\":true}");
    for (String op : new String[]{"ls", "get", "put", "tree", "pair"}) { c.send(Files.msg(1, op).put("p", "/tmp").put("n", "x").toString()); ck(E2E.until(c, "f").getString("op").equals("err"), "internet: " + op + " is refused"); }
    c.send("{\"t\":\"tx\",\"s\":\"far বাংলা\"}"); long t0 = System.nanoTime(); for (int i = 0; i < 500; i++) c.send("{\"t\":\"mv\",\"x\":1,\"y\":0}"); c.send("{\"t\":\"ping\"}"); E2E.until(c, "pong"); System.out.println("500 moves in " + (System.nanoTime() - t0) / 1000000 + " ms");
    c.send(new JSONObject().put("t", "tx").put("s", "x".repeat(9000)).toString()); c.send("{\"t\":\"ping\"}"); E2E.until(c, "pong"); ck(true, "long text passes");
    HttpURLConnection h = (HttpURLConnection) new URL(a[2].replace("/#", "/api/unlock?id=" + j.getString("id") + "#")).openConnection(); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", a[2].substring(a[2].indexOf('#') + 1));
    last.close(); Thread.sleep(500); n = E2E.open(Proto.DEVICE, id, key); E2E.until(n, "st"); 
    Thread th = new Thread(() -> { try { h.getInputStream().readAllBytes(); } catch (IOException e) { } }); th.start();
    String sec = E2E.until(n, "enroll").getString("s"); n.send("{\"t\":\"enrolled\",\"ok\":true}"); th.join();
    n.send("{\"t\":\"lock\"}"); E2E.locked(n); n.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); String pass = E2E.until(n, "pass").getString("s"); E2E.until(n, "unlock");
    c = far(Proto.DEVICE, id, key); c.send("{\"t\":\"lock\"}"); E2E.locked(c);
    c.send("{\"t\":\"quick\",\"s\":\"" + pass + "\"}"); ck(E2E.until(c, "unlock").optString("need").equals("finger"), "a tap alone never unlocks over the internet, even with a good pass");
    c.send("{\"t\":\"st\"}"); ck(E2E.until(c, "st").getInt("locked") == 1, "still locked");
    c.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); ck(E2E.until(c, "unlock").getBoolean("ok"), "the finger unlocks over the internet");
    Proto c2 = far(Proto.DEVICE, id, key); E2E.until(c2, "st"); c2.send("{\"t\":\"ping\"}"); E2E.until(c2, "pong"); ck(true, "reconnecting over the internet takes over at once"); n = E2E.open(Proto.DEVICE, id, key); E2E.until(n, "st"); 
    if (a.length > 3) { HttpURLConnection o = (HttpURLConnection) new URL(a[2].replace("/#", "/api/relay-off#")).openConnection(); o.setRequestMethod("POST"); o.setRequestProperty("X-Token", a[2].substring(a[2].indexOf('#') + 1)); o.getInputStream().readAllBytes();
      JSONObject q; do q = E2E.until(n, "st"); while (!q.isNull("relay")); ck(true, "turning it off tells nearby phones"); Thread.sleep(2500); ck(status(RELAY, "testkey") == 404, "turning it off ends the link"); }
    System.out.println(bad == 0 ? "ALL OK" : bad + " FAILED"); System.exit(bad);
  }
}
