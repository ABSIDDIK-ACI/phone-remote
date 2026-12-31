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
