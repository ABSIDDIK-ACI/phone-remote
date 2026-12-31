package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.appwidget.*; import android.bluetooth.*; import android.content.*; import android.graphics.*; import android.view.*; import android.widget.*;
import java.util.*; import org.json.JSONObject; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.annotation.*;

/** Taps the widget against the running PC program over simulated Bluetooth. Fingerprint hardware cannot be simulated here. */
@RunWith(RobolectricTestRunner.class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 33, shadows = {BluetoothOnlyTest.Sock.class, BluetoothOnlyTest.Dev.class})
public class WidgetTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  static byte[] key, pass; static boolean fingerAsked;
  static Map<String, byte[]> keys = new HashMap<>(); static class V extends Vault { final Context x; V(Context c) { this(c, null); } V(Context c, String s) { super(c, s); x = c; } @Override Vault at(String s) { return new V(x, s); }
    @Override void saveLinkKey(byte[] b) { key = b; keys.put(slot, b); p.edit().putString("key", "x").commit(); } @Override byte[] linkKey() { return keys.get(slot); }
    @Override void savePass(byte[] b) { pass = b; } @Override byte[] pass() { return pass; } @Override void dropPass() { pass = null; } @Override javax.crypto.Cipher opener() throws Exception { fingerAsked = true; throw new Exception("no sensor in the test"); } }
  public static class A extends UnlockActivity { @Override Vault vault(String s) { return new V(this, s); } }
  static void png(View v, String f) throws Exception { Bitmap b = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888); v.draw(new Canvas(b)); try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) { b.compress(Bitmap.CompressFormat.PNG, 100, o); } }
  static String tap(String waitFor) throws Exception { org.robolectric.android.controller.ActivityController<A> c = Robolectric.buildActivity(A.class).setup(); String s = ""; for (int i = 0; i < 60; i++) { Thread.sleep(50); shadowOf(android.os.Looper.getMainLooper()).idleFor(50, java.util.concurrent.TimeUnit.MILLISECONDS); s = ((TextView) c.get().findViewById(R.id.text)).getText().toString(); if (s.startsWith(waitFor)) break; }
    if (waitFor.equals("Unlocked")) { View v = c.get().getWindow().getDecorView(); v.measure(View.MeasureSpec.makeMeasureSpec(300, 1 << 30), 0); v.layout(0, 0, 300, v.getMeasuredHeight()); if (v.getHeight() > 0) png(v, "/tmp/shots/card.png"); }
    c.pause().stop().destroy(); Thread.sleep(150); return s; }
  static JSONObject until(Proto p, String t) throws Exception { while (true) { JSONObject o = new JSONObject(p.recv()); if (o.getString("t").equals(t)) return o; } }

  @Test public void tapUnlocks() throws Exception {
    String code = System.getenv("PR_CODE2"), url = System.getenv("PR_URL"); org.junit.Assume.assumeNotNull(code, url);
    Context c = RuntimeEnvironment.getApplication(); shadowOf((android.app.Application) c).grantPermissions("android.permission.BLUETOOTH_CONNECT");
    shadowOf(c.getPackageManager()).addActivityIfNotPresent(new ComponentName(c, A.class));
    shadowOf(c.getSystemService(BluetoothManager.class).getAdapter()).setEnabled(true); V v = new V(c);
    assertNull(new Link(c, v, new Link.Listener() { public void onLink(String a, String b, String d) { } public void onMessage(JSONObject m) { } }).pair(new ArrayList<>(), 1, BluetoothOnlyTest.MAC, code));
    v.p.edit().putString("unl", "x").putString("pc", "Office PC").commit();
    // set up unlock and do the first, fingerprint, unlock directly
    java.net.Socket s = new java.net.Socket("127.0.0.1", 47900); Proto p = new Proto(s.getInputStream(), s.getOutputStream(), 1, Proto.unhex(v.p.getString("id", "")), key); until(p, "st");
    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(url.replace("/#", "/api/unlock?id=" + v.p.getString("id", "") + "#")).openConnection(); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", url.substring(url.indexOf('#') + 1)); new Thread(() -> { try { h.getInputStream().read(); } catch (Exception e) { } }).start();
    String sec = until(p, "enroll").getString("s"); p.send("{\"t\":\"enrolled\",\"ok\":true}"); until(p, "st"); p.send("{\"t\":\"lock\"}"); do p.send("{\"t\":\"st\"}"); while (until(p, "st").getInt("locked") != 1); p.send("{\"t\":\"unlock\",\"s\":\"" + sec + "\"}"); pass = Base64.getDecoder().decode(until(p, "pass").getString("s")); until(p, "unlock");
    // the PC is open: each tap switches between locked and unlocked
    for (int i = 0; i < 2; i++) { assertEquals("Locked", tap("Locked")); assertEquals("Unlocked", tap("Unlocked")); assertFalse(fingerAsked); }
    v.p.edit().remove("unl").commit(); assertEquals("locks without unlock set up", "Locked", tap("Locked")); assertTrue(tap("Locked. To").startsWith("Locked. To unlock")); v.p.edit().putString("unl", "x").commit(); assertEquals("Unlocked", tap("Unlocked"));
    lock(v); Thread.sleep(6000); tap("Set up unlock again"); assertTrue("asks for the finger after the limit", fingerAsked); assertNull(pass);
  }
  static void lock(V v) throws Exception { java.net.Socket s = new java.net.Socket("127.0.0.1", 47900); Proto p = new Proto(s.getInputStream(), s.getOutputStream(), 1, Proto.unhex(v.p.getString("id", "")), key); until(p, "st"); p.send("{\"t\":\"lock\"}"); do p.send("{\"t\":\"st\"}"); while (until(p, "st").getInt("locked") != 1); s.close(); Thread.sleep(100); }

  @Test public void widgetOpensTheUnlockCard() throws Exception {
    Context c = RuntimeEnvironment.getApplication(); AppWidgetManager m = AppWidgetManager.getInstance(c); int id = shadowOf(m).createWidget(UnlockWidget.class, R.layout.unlock_widget); View w = shadowOf(m).getViewFor(id);
    w.measure(View.MeasureSpec.makeMeasureSpec(76, 1 << 30), View.MeasureSpec.makeMeasureSpec(76, 1 << 30)); w.layout(0, 0, 76, 76); png(w, "/tmp/shots/widget.png");
    View r = w.findViewById(R.id.root); assertTrue((r == null ? w : r).performClick()); assertEquals(UnlockActivity.class.getName(), shadowOf((android.app.Application) c).getNextStartedActivity().getComponent().getClassName());
  }
  @Test public void systemListsWidgetAndShortcut() throws Exception {
    Context c = RuntimeEnvironment.getApplication(); android.content.pm.PackageManager p = c.getPackageManager(); android.content.pm.ActivityInfo a = p.getReceiverInfo(new ComponentName(c, UnlockWidget.class), android.content.pm.PackageManager.GET_META_DATA);
    assertTrue(a.exported && a.enabled); assertEquals(R.xml.unlock_widget, a.metaData.getInt("android.appwidget.provider")); assertEquals(1, p.queryBroadcastReceivers(new Intent("android.appwidget.action.APPWIDGET_UPDATE").setPackage(c.getPackageName()), 0).size());
    assertEquals(R.xml.shortcuts, p.getActivityInfo(new ComponentName(c, MainActivity.class), android.content.pm.PackageManager.GET_META_DATA).metaData.getInt("android.app.shortcuts"));
  }
  @Test public void sendsToTheAppWhenNotSetUp() { UnlockActivity a = Robolectric.buildActivity(UnlockActivity.class).create().get(); assertTrue(a.isFinishing()); assertEquals(MainActivity.class.getName(), shadowOf(a).getNextStartedActivity().getComponent().getClassName()); }
}
