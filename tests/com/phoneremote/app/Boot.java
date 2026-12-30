package com.phoneremote.app;
import java.net.*; import java.util.*; import java.io.*; import org.json.*;
/** Sign-in after a restart: the PC program on one port, the sign-in service on another. args: agentPort code uiUrl servicePort */
public class Boot {
  static int bad; static void ck(boolean b, String s) { System.out.println((b ? "ok   " : "FAIL ") + s); if (!b) bad++; }
  static JSONObject answer(Proto p) throws Exception { return E2E.until(p, "unlock"); }
  static void api(String ui, String path) throws Exception { HttpURLConnection h = (HttpURLConnection) new URL(ui.replace("/#", "/api/" + path + "#")).openConnection(); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", ui.substring(ui.indexOf('#') + 1)); h.getInputStream().readAllBytes(); }
  public static void main(String[] a) throws Exception {
    int agent = Integer.parseInt(a[0]), svc = Integer.parseInt(a[3]); byte[] zero = new byte[16]; String code = a[1].replace("-", "");
    E2E.port = agent; Proto n = E2E.open(Proto.PAIR, zero, Proto.pairKey(code)); n.send("{\"t\":\"pair\",\"s\":\"Test\"}"); JSONObject j = E2E.until(n, "paired"); String id = j.getString("id");
    byte[] bid = Proto.unhex(id), key = Base64.getDecoder().decode(j.getString("key"));
    Thread.sleep(1500); E2E.port = svc; ck(E2E.refused(Proto.DEVICE, bid, key), "a phone without unlock cannot reach the sign-in service"); ck(E2E.refused(Proto.PAIR, zero, Proto.pairKey(code)), "no pairing at the sign-in screen");
    E2E.port = agent; Proto c = E2E.open(Proto.DEVICE, bid, key); E2E.until(c, "st"); Thread t = new Thread(() -> { try { api(a[2], "unlock?id=" + id); } catch (Exception e) { } }); t.start();
    String sec = E2E.until(c, "enroll").getString("s"); c.send("{\"t\":\"enrolled\",\"ok\":true}"); t.join(); Thread.sleep(1500);
    E2E.port = svc; ck(E2E.refused(Proto.DEVICE, bid, new byte[32]), "wrong phone key refused"); Proto s = E2E.open(Proto.DEVICE, bid, key); JSONObject st = E2E.until(s, "st"); ck(st.getInt("locked") == 1 && st.getBoolean("unlock"), "the phone sees a locked PC after a restart"); ck(!st.isNull("relay"), "internet setting is kept");
    s.send("{\"t\":\"quick\",\"s\":\"" + Base64.getEncoder().encodeToString(new byte[32]) + "\"}"); ck(answer(s).optString("need").equals("finger"), "a tap alone does not sign in");
    byte[] w = Base64.getDecoder().decode(sec); w[0] ^= 1; s.send("{\"t\":\"unlock\",\"s\":\"" + Base64.getEncoder().encodeToString(w) + "\"}"); ck(!answer(s).getBoolean("ok"), "wrong unlock key refused");
    s.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); String pass = E2E.until(s, "pass").getString("s"); ck(answer(s).getBoolean("ok"), "the finger signs in");
    Thread.sleep(1500); E2E.port = agent; c = E2E.open(Proto.DEVICE, bid, key); c.send("{\"t\":\"lock\"}"); E2E.locked(c); c.send("{\"t\":\"quick\",\"s\":\"" + pass + "\"}"); ck(answer(c).getBoolean("ok"), "after that a tap is enough in the PC program");
    api(a[2], "unlock-off?id=" + id); Thread.sleep(1500); E2E.port = svc; ck(E2E.refused(Proto.DEVICE, bid, key), "turning unlock off ends sign-in too");
    System.out.println(bad == 0 ? "ALL OK" : bad + " FAILED"); System.exit(bad);
  }
}
