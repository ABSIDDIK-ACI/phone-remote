package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.bluetooth.*; import android.content.*;
import java.util.*; import java.util.concurrent.*; import org.json.JSONObject; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.annotation.*;

/** All three ways of connecting: the running PC program, the real relay, and simulated Bluetooth. Wi-Fi is refused on port 1. */
@RunWith(RobolectricTestRunner.class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 33, shadows = {BluetoothOnlyTest.Dev.class, FarTest.Slow.class})
public class FarTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  static volatile boolean hang;
  /** A Bluetooth search that takes 20 seconds, like a PC that is out of reach. */
  @Implements(BluetoothSocket.class) public static class Slow extends BluetoothOnlyTest.Sock {
    volatile boolean shut;
    @Override @Implementation protected void connect() throws java.io.IOException { for (int i = 0; hang && i < 200; i++) { if (shut) throw new java.io.IOException("closed"); android.os.SystemClock.sleep(0); try { Thread.sleep(100); } catch (InterruptedException e) { throw new java.io.IOException(e); } } if (hang) throw new java.io.IOException("out of reach"); super.connect(); }
    @Override @Implementation protected void close() throws java.io.IOException { shut = true; super.close(); }
  }
  static final BlockingQueue<String> ev = new LinkedBlockingQueue<>();
  static String first(Link l, long ms) throws Exception { ev.clear(); l.start(); long end = System.currentTimeMillis() + ms; String e = "", last = ""; while (System.currentTimeMillis() < end) { e = ev.poll(200, TimeUnit.MILLISECONDS); if (e != null && !e.startsWith("connecting") && !e.startsWith("msg")) { last = e; break; } } Thread.sleep(300); l.stop(); Thread.sleep(300); return last; }

  @Test public void picksTheBestWay() throws Exception {
    String code = System.getenv("PR_CODE3"); org.junit.Assume.assumeNotNull(code);
    Context c = RuntimeEnvironment.getApplication(); shadowOf((android.app.Application) c).grantPermissions("android.permission.BLUETOOTH_CONNECT");
    BluetoothAdapter a = c.getSystemService(BluetoothManager.class).getAdapter(); shadowOf(a).setEnabled(true);
    WidgetTest.V v = new WidgetTest.V(c);
    Link l = new Link(c, v, new Link.Listener() { public void onLink(String s, String x, String w) { ev.add(s + "|" + x + "|" + w); } public void onMessage(JSONObject m) { ev.add("msg|" + m.optString("t")); } });
    assertNull(l.pair(new ArrayList<>(), 1, BluetoothOnlyTest.MAC, code)); assertFalse(l.hasRelay());
    v.p.edit().putString("mode", "net").commit(); assertEquals("offline||norelay", first(l, 4000));
    v.p.edit().putString("mode", "auto").commit(); assertEquals("connected|Bluetooth|", first(l, 6000)); assertTrue("learned the relay nearby", l.hasRelay());
    v.p.edit().putString("hosts", "127.0.0.1").putInt("port", 1).commit();
    shadowOf(a).setEnabled(false); long t = System.currentTimeMillis(); assertEquals("connected|Internet|", first(l, 6000)); assertTrue("no wait when nothing is nearby", System.currentTimeMillis() - t < 4000);
    v.p.edit().putString("mode", "bt").commit(); assertEquals("offline||btoff", first(l, 4000));
    v.p.edit().putString("mode", "wifi").commit(); assertEquals("offline||network", first(l, 6000));
    v.p.edit().putString("mode", "auto").commit(); shadowOf(a).setEnabled(true); assertEquals("nearby is preferred", "connected|Bluetooth|", first(l, 6000));
    v.p.edit().putInt("port", 1).putString("hosts", "127.0.0.1").commit(); hang = true; t = System.currentTimeMillis(); assertEquals("connected|Internet|", first(l, 9000)); long ms = System.currentTimeMillis() - t; assertTrue("took " + ms, ms > 4500 && ms < 8000);
    v.p.edit().putString("mode", "net").commit(); assertEquals("connected|Internet|", first(l, 4000));
    // the widget from far away asks for the finger and keeps the nearby pass
    v.p.edit().putString("unl", "x").commit(); String url = System.getenv("PR_URL"), id = v.p.getString("id", "");
    java.net.Socket s = new java.net.Socket("127.0.0.1", 47900); Proto p = new Proto(s.getInputStream(), s.getOutputStream(), 1, Proto.unhex(id), WidgetTest.key); WidgetTest.until(p, "st");
    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url.replace("/#", "/api/unlock?id=" + id + "#")).openConnection(); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", url.substring(url.indexOf('#') + 1)); new Thread(() -> { try { h.getInputStream().read(); } catch (Exception e) { } }).start();
    WidgetTest.until(p, "enroll"); p.send("{\"t\":\"enrolled\",\"ok\":true}"); WidgetTest.until(p, "st"); s.close(); WidgetTest.lock(v);
    shadowOf(c.getPackageManager()).addActivityIfNotPresent(new ComponentName(c, WidgetTest.A.class)); WidgetTest.pass = new byte[32]; WidgetTest.fingerAsked = false;
    WidgetTest.tap("Set up unlock again"); assertTrue(WidgetTest.fingerAsked); assertNotNull(WidgetTest.pass);
    // the PC goes away
    v.p.edit().putString("relay", v.p.getString("relay", "").replace("0123456789abcdef0123", "ffff456789abcdef0123")).putString("mode", "auto").commit(); shadowOf(a).setEnabled(true);
    v.p.edit().putString("mode", "net").commit(); assertEquals("offline||pcoff", first(l, 5000));
  }
}
