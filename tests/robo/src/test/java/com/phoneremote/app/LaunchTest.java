package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.content.*;
import android.webkit.WebView;
import android.widget.FrameLayout;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 33, 35})
public class LaunchTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  @org.junit.Before public void storage() { org.robolectric.shadows.ShadowEnvironment.addExternalDir("card"); }
  @Test public void opensAsksPermissionsAndSettings() throws Exception {
    org.robolectric.android.controller.ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
    MainActivity a = c.get();
    WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0);
    assertEquals("file:///android_asset/index.html", shadowOf(w).getLastLoadedUrl());
    Object b = shadowOf(w).getJavascriptInterface("Phone");
    call(b, "ready"); assertTrue(shadowOf(w).getLastEvaluatedJavascript(), shadowOf(w).getLastEvaluatedJavascript().startsWith("on(\"app\",{"));
    assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"paired\":false"));
    call(b, "scan"); assertEquals("android.permission.CAMERA", shadowOf(a).getLastRequestedPermission().requestedPermissions[0]);
    call(b, "listen", "bn-BD"); assertEquals("android.permission.RECORD_AUDIO", shadowOf(a).getLastRequestedPermission().requestedPermissions[0]);
    call(b, "set", "speed", "8"); assertEquals(8, a.getSharedPreferences("pc", 0).getInt("speed", 0));
    call(b, "set", "key", "x"); assertFalse(a.getSharedPreferences("pc", 0).contains("key"));
    call(b, "unlock"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("choose Set up unlock"));
    call(b, "volumeKeys", true);
    assertTrue(a.dispatchKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)));
    assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"next\":true"));
    shadowOf(android.os.Looper.getMainLooper()).idle();
    c.pause().stop().start().resume().pause().stop().destroy();
  }
  @Test public void gamesTurnTheScreen() throws Exception {
    org.robolectric.android.controller.ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup(); MainActivity a = c.get();
    WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0); Object b = shadowOf(w).getJavascriptInterface("Phone"); call(b, "ready");
    call(b, "set", "tiltdeg", "20"); call(b, "set", "gkeys", "arrows"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"tiltdeg\":20")); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"gkeys\":\"arrows\""));
    hit(b, "game", "drive", false); assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.getRequestedOrientation());
    hit(b, "pad", "0,0,255,0,0,0,0"); hit(b, "tilt", true); hit(b, "center"); hit(b, "gyroAim", false);
    a.onBackPressed(); assertFalse(a.isFinishing()); assertTrue(shadowOf(w).getLastEvaluatedJavascript(), shadowOf(w).getLastEvaluatedJavascript().startsWith("on(\"back\""));
    hit(b, "game", "", false); assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.getRequestedOrientation());
    hit(b, "sideways", true); assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.getRequestedOrientation()); a.onBackPressed(); assertFalse(a.isFinishing()); hit(b, "sideways", false); assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.getRequestedOrientation());
    call(b, "set", "cmds", "[{\"n\":\"Mute it\"}]"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("Mute it")); call(b, "set", "layout", "{\"shoot\":{}}"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("shoot"));
    hit(b, "game", "shoot", true); c.pause().stop(); assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, a.getRequestedOrientation()); c.destroy();
  }
  @Test public void showsTheScreen() throws Exception {
    MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get(); java.util.List<String> sent = new java.util.ArrayList<>(); boolean[] closed = {false};
    ScreenView v = new ScreenView(a, new ScreenView.Pc() { public void send(String j) { sent.add(j); } public void close() { closed[0] = true; } });
    a.addContentView(v, new FrameLayout.LayoutParams(-1, -1)); v.measure(android.view.View.MeasureSpec.makeMeasureSpec(800, 1 << 30), android.view.View.MeasureSpec.makeMeasureSpec(498, 1 << 30)); v.layout(0, 0, 800, 498); assertTrue(sent.get(0).contains("\"view\""));
    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); o.write(new byte[]{2, 1, 0, 1, 6, 64, 3, (byte) 132, 0, 0, 0, 0, 0, 0}); android.graphics.Bitmap.createBitmap(256, 128, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, o); v.data(o.toByteArray()); shadowOf(android.os.Looper.getMainLooper()).idle();
    assertEquals("{\"t\":\"viewed\"}", sent.get(1)); v.message(new org.json.JSONObject("{\"n\":0,\"of\":2}")); android.view.View s = find(v, "PC screen"); int w = s.getWidth(), h = s.getHeight(); sent.clear();
    float k = Math.min(w / 1600f, h / 900f), left = (w - 1600 * k) / 2; // the picture is in the middle
    touch(s, 0, 0, left + 400 * k, h / 2f); touch(s, 20, 1, left + 400 * k, h / 2f); assertEquals(1, sent.size()); at(sent.get(0), "tap", .25, .5); sent.clear();
    touch(s, 0, 0, w / 2f, h / 2f); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); touch(s, 1000, 1, w / 2f, h / 2f); assertEquals(1, sent.size()); at(sent.get(0), "right", .5, .5); sent.clear();
    touch(s, 0, 0, w / 2f, h / 2f); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1)); touch(s, 1000, 2, w / 2f + 160 * k, h / 2f); touch(s, 1100, 1, w / 2f + 160 * k, h / 2f); assertEquals(3, sent.size()); at(sent.get(0), "down", .5, .5); at(sent.get(1), "move", .6, .5); at(sent.get(2), "up", .6, .5); sent.clear();
    touch(s, 0, 0, w / 2f, h / 2f); touch(s, 50, 2, w / 2f, h / 2f - 100); touch(s, 60, 1, w / 2f, h / 2f - 100); assertEquals(1, sent.size()); at(sent.get(0), "wheel", .5, .5); assertTrue(sent.get(0), sent.get(0).matches(".*\"v\":\\[0,-\\d+\\]}")); sent.clear();
    // two fingers apart: zoom about the middle between them, then a tap lands where the picture is now
    float x = left + 400 * k, y = h / 2f; pinch(s, 0, 0, x, y, 50); pinch(s, 10, 5 | 1 << 8, x, y, 50); pinch(s, 20, 2, x, y, 100); pinch(s, 30, 6 | 1 << 8, x, y, 100); touch(s, 40, 1, x, y); assertTrue(sent.toString(), sent.isEmpty()); assertEquals(2, v.zoom, .05);
    touch(s, 0, 0, x, y); touch(s, 20, 1, x, y); at(sent.get(0), "tap", .25, .5); sent.clear(); touch(s, 0, 0, x, y); touch(s, 20, 2, x - 200 * k, y); touch(s, 30, 1, x - 200 * k, y); assertTrue(sent.isEmpty()); touch(s, 0, 0, x, y); touch(s, 20, 1, x, y); at(sent.get(0), "tap", .3125, .5); sent.clear();
    // typing
    android.widget.EditText t = (android.widget.EditText) typeField(v); t.setText("hi"); t.setText("ha 😀"); assertEquals("[{\"t\":\"tx\",\"s\":\"hi\"}, {\"t\":\"ky\",\"k\":\"backspace\",\"m\":[]}, {\"t\":\"tx\",\"s\":\"a 😀\"}]", sent.toString()); sent.clear(); t.setText("ha"); assertEquals(2, sent.size()); sent.clear();
    v.message(new org.json.JSONObject("{\"s\":\"The PC is locked.\"}")); touch(s, 0, 0, x, y); touch(s, 20, 1, x, y); assertTrue(sent.isEmpty()); v.again(); assertEquals(1, sent.size()); v.again(); assertEquals(1, sent.size());
  }
  static android.view.View typeField(android.view.ViewGroup g) { for (int i = 0; i < g.getChildCount(); i++) { android.view.View c = g.getChildAt(i); if (c instanceof android.widget.EditText) return c; if (c instanceof android.view.ViewGroup) { c = typeField((android.view.ViewGroup) c); if (c != null) return c; } } return null; }
  static android.view.View find(android.view.ViewGroup g, String d) { for (int i = 0; i < g.getChildCount(); i++) { android.view.View c = g.getChildAt(i); if (d.contentEquals(String.valueOf(c.getContentDescription()))) return c; if (c instanceof android.view.ViewGroup) { c = find((android.view.ViewGroup) c, d); if (c != null) return c; } } return null; }
  static void touch(android.view.View v, long t, int a, float x, float y) { v.onTouchEvent(android.view.MotionEvent.obtain(0, t, a, x, y, 0)); }
  static void pinch(android.view.View v, long t, int a, float x, float y, float r) {
    android.view.MotionEvent.PointerProperties[] p = {new android.view.MotionEvent.PointerProperties(), new android.view.MotionEvent.PointerProperties()}; android.view.MotionEvent.PointerCoords[] c = {new android.view.MotionEvent.PointerCoords(), new android.view.MotionEvent.PointerCoords()};
    p[1].id = 1; c[0].x = x - r; c[0].y = y; c[1].x = x + r; c[1].y = y; v.onTouchEvent(android.view.MotionEvent.obtain(0, t, a, a == 0 ? 1 : 2, p, c, 0, 0, 1, 1, 0, 0, 0, 0));
  }
  static void at(String j, String k, double x, double y) throws Exception { org.json.JSONObject o = new org.json.JSONObject(j); assertEquals(j, k, o.getString("k")); assertEquals(j, x, o.getInt("x") / 65535., .012); assertEquals(j, y, o.getInt("y") / 65535., .012); }
  @Test public void wakesAndCopies() throws Exception {
    MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get(); WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0);
    Object b = shadowOf(w).getJavascriptInterface("Phone"); call(b, "ready"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"wake\":false"));
    call(b, "clipSend"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("Copy some text on the phone first"));
    ClipboardManager m = a.getSystemService(ClipboardManager.class); m.setPrimaryClip(ClipData.newPlainText("", "x".repeat(70000))); call(b, "clipSend"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("too long"));
    m.setPrimaryClip(ClipData.newPlainText("", "hello")); call(b, "clipSend"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("Not connected"));
    java.lang.reflect.Method on = MainActivity.class.getDeclaredMethod("onMessage", org.json.JSONObject.class); on.setAccessible(true); on.invoke(a, new org.json.JSONObject().put("t", "clip").put("s", "নতুন\nline"));
    assertEquals("নতুন\nline", m.getPrimaryClip().getItemAt(0).getText().toString());
    Vault v = new Vault(a, null); v.p.edit().putString("macs", "0a:1b:2c:3d:4e:ff").putString("hosts", "127.0.0.1").commit(); Link l = new Link(a, v, null); assertTrue(l.canWake());
    try (java.net.DatagramSocket u = new java.net.DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1"))) {
      u.setSoTimeout(5000); int old = Link.WAKE_PORTS[0]; Link.WAKE_PORTS[0] = u.getLocalPort(); assertTrue(l.wake()); Link.WAKE_PORTS[0] = old;
      java.net.DatagramPacket g = new java.net.DatagramPacket(new byte[200], 200); u.receive(g); assertEquals(102, g.getLength()); byte[] d = g.getData();
      for (int i = 0; i < 6; i++) assertEquals(-1, d[i]); for (int i = 0; i < 16; i++) { assertEquals(0x0a, d[6 + i * 6]); assertEquals((byte) 0xff, d[11 + i * 6]); }
    }
  }
  @Test public void closingStaysOffTheMainThread() throws Exception {
    java.util.concurrent.SynchronousQueue<Thread> q = new java.util.concurrent.SynchronousQueue<>();
    Link.close(() -> { try { q.put(Thread.currentThread()); } catch (InterruptedException e) { } });
    Thread t = q.poll(5, java.util.concurrent.TimeUnit.SECONDS); assertNotNull(t); assertNotSame(Thread.currentThread(), t);
  }
  @Test public void lightThemeIsKept() throws Exception {
    MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get(); WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0);
    Object b = shadowOf(w).getJavascriptInterface("Phone"); call(b, "ready"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"dark\":true")); call(b, "set", "dark", "false"); assertTrue(shadowOf(w).getLastEvaluatedJavascript().contains("\"dark\":false"));
    MainActivity n = Robolectric.buildActivity(MainActivity.class).setup().get(); w = (WebView) ((FrameLayout) ((FrameLayout) n.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0); assertEquals("file:///android_asset/index.html#light", shadowOf(w).getLastLoadedUrl());
  }
  /** Like call, but time stands still: the pad repeats itself for as long as it is open. */
  static void hit(Object o, String n, Object... v) throws Exception {
    for (java.lang.reflect.Method m : o.getClass().getDeclaredMethods()) if (m.getName().equals(n) && m.getParameterCount() == v.length && m.isAnnotationPresent(android.webkit.JavascriptInterface.class)) { m.setAccessible(true); m.invoke(o, v); shadowOf(android.os.Looper.getMainLooper()).idle(); return; }
    fail(n);
  }
  @Test public void scannerWithoutCameraClosesCleanly() { Robolectric.buildActivity(ScanActivity.class).setup().pause().stop().destroy(); }
  static void call(Object o, String n, Object... v) throws Exception {
    for (java.lang.reflect.Method m : o.getClass().getDeclaredMethods()) if (m.getName().equals(n) && m.getParameterCount() == v.length && m.isAnnotationPresent(android.webkit.JavascriptInterface.class)) { m.setAccessible(true); m.invoke(o, v); shadowOf(android.os.Looper.getMainLooper()).idle(); return; }
    fail(n);
  }
}
