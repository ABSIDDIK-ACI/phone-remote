package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.bluetooth.*;
import android.content.Context;
import java.io.*; import java.net.*; import java.util.*; import java.util.concurrent.*;
import org.json.JSONObject; import org.junit.Test; import org.junit.runner.RunWith;
import org.robolectric.*; import org.robolectric.annotation.Config; import org.robolectric.annotation.*; import org.robolectric.shadow.api.Shadow; import org.robolectric.shadows.*;

/** Wi-Fi never reaches the PC here. Bluetooth is a simulated socket wired to the running PC program. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 33, shadows = {BluetoothOnlyTest.Sock.class, BluetoothOnlyTest.Dev.class})
public class BluetoothOnlyTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  static final String MAC = "AA:BB:CC:DD:EE:01";
  static final List<String> asked = Collections.synchronizedList(new ArrayList<>());
  @Implements(BluetoothSocket.class) public static class Sock extends ShadowBluetoothSocket {
    final Socket t = new Socket();
    @Implementation protected void connect() throws IOException { t.connect(new InetSocketAddress("127.0.0.1", 47900)); }
    @Implementation protected InputStream getInputStream() { try { return t.getInputStream(); } catch (IOException e) { throw new RuntimeException(e); } }
    @Implementation protected OutputStream getOutputStream() { try { return t.getOutputStream(); } catch (IOException e) { throw new RuntimeException(e); } }
    @Implementation protected void close() throws IOException { t.close(); }
  }
  @Implements(BluetoothDevice.class) public static class Dev extends ShadowBluetoothDevice {
    @Implementation protected BluetoothSocket createInsecureRfcommSocketToServiceRecord(UUID u) throws IOException { asked.add("no prompt"); return Shadow.newInstanceOf(BluetoothSocket.class); }
    @Implementation protected BluetoothSocket createRfcommSocketToServiceRecord(UUID u) throws IOException { asked.add("paired"); return Shadow.newInstanceOf(BluetoothSocket.class); }
  }
  @Test public void pairsAndConnectsWithoutWifi() throws Exception {
    String code = System.getenv("PR_CODE"); org.junit.Assume.assumeNotNull(code);
    android.app.Application c = RuntimeEnvironment.getApplication();
    Vault v = new WidgetTest.V(c);
    BlockingQueue<String> ev = new LinkedBlockingQueue<>();
    Link l = new Link(c, v, new Link.Listener() { public void onLink(String s, String a, String w) { ev.add(s + "|" + a + "|" + w); } public void onMessage(JSONObject m) { ev.add("msg|" + m.optString("t")); } });
    List<String> dead = Arrays.asList("127.0.0.1");
    assertEquals("btperm", l.pair(dead, 1, MAC, code));
    shadowOf(c).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN");
    BluetoothAdapter a = c.getSystemService(BluetoothManager.class).getAdapter();
    shadowOf(a).setEnabled(false); assertEquals("btoff", l.pair(dead, 1, MAC, code));
    shadowOf(a).setEnabled(true); assertEquals("btunknown", l.pair(new ArrayList<>(), 1, "", code));
    BluetoothDevice d = a.getRemoteDevice(MAC);
    assertNull(l.pair(dead, 1, MAC, code)); assertEquals("Bluetooth", v.p.getString("last", "")); assertEquals(MAC, v.p.getString("bt", ""));
    l.start(); String e; long end = System.currentTimeMillis() + 8000; List<String> all = new ArrayList<>();
    while (System.currentTimeMillis() < end && (e = ev.poll(1, TimeUnit.SECONDS)) != null) { all.add(e); if (e.equals("msg|st")) break; }
    assertTrue(all.toString(), all.contains("connected|Bluetooth|") && all.contains("msg|st")); assertTrue(l.send("{\"t\":\"tx\",\"s\":\"over bluetooth\"}")); Thread.sleep(400); l.stop(); assertEquals("[no prompt, no prompt]", asked.toString());
  }
}
