package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.app.*; import android.content.*; import android.service.notification.StatusBarNotification;
import java.nio.file.*; import java.util.*; import org.json.JSONObject; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.annotation.*;

/** Notifications of the PC reach the phone, with the app open and closed. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 34, shadows = {BluetoothOnlyTest.Sock.class, BluetoothOnlyTest.Dev.class})
public class NotesTest {
  public static class N extends NotesService { @Override Vault vault(String s) { return new WidgetTest.V(this, s); } }
  static List<String> shown(Context c) { List<String> l = new ArrayList<>(); for (StatusBarNotification s : c.getSystemService(NotificationManager.class).getActiveNotifications()) if (s.getTag() != null) l.add(s.getNotification().extras.getString("android.title") + "/" + s.getNotification().extras.getCharSequence("android.text") + "/" + s.getNotification().extras.getCharSequence("android.subText")); Collections.sort(l); return l; }
  static void wait(String what, java.util.function.BooleanSupplier b) throws Exception { for (int i = 0; i < 200; i++) { if (b.getAsBoolean()) return; Thread.sleep(50); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); } fail(what); }
  static void add(String s) throws Exception { java.nio.file.Files.write(Paths.get("/tmp/drf/notes"), (s + "\n").getBytes("UTF-8"), StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
  @Test public void bangla() {
    Context c = RuntimeEnvironment.getApplication(); String en = "Showing PC notifications"; assertEquals(en, Say.t(c, en));
    c.getSharedPreferences(Vault.FIRST, 0).edit().putString("ui", "bn").commit();
    assertEquals("পিসির নোটিফিকেশন দেখানো হচ্ছে", Say.t(c, en)); assertEquals("My PC আনলক", Say.t(c, "Unlock My PC")); assertEquals("Phone Remote 1.16.0 তৈরি", Say.t(c, "Phone Remote 1.16.0 is ready")); assertEquals("Zzz", Say.t(c, "Zzz"));
    c.getSharedPreferences(Vault.FIRST, 0).edit().remove("ui").commit();
  }
  @Test public void arrive() throws Exception {
    String code = System.getenv("PR_CODE5"); org.junit.Assume.assumeNotNull(code); java.nio.file.Files.deleteIfExists(Paths.get("/tmp/drf/notes")); add("4|Teams|Old|before");
    Context c = RuntimeEnvironment.getApplication(); shadowOf((Application) c).grantPermissions("android.permission.BLUETOOTH_CONNECT", "android.permission.POST_NOTIFICATIONS"); shadowOf(c.getSystemService(android.bluetooth.BluetoothManager.class).getAdapter()).setEnabled(true);
    WidgetTest.V v = new WidgetTest.V(c); Link.Listener no = new Link.Listener() { public void onLink(String a, String b, String d) { } public void onMessage(JSONObject m) { } };
    assertNull(new Link(c, v, no).pair(new ArrayList<>(), 1, BluetoothOnlyTest.MAC, code)); v = new WidgetTest.V(c); v.p.edit().putBoolean("notes", true).commit(); assertTrue(PcNotes.wanted(v)); WidgetTest.V w = v;
    org.robolectric.android.controller.ServiceController<N> s = Robolectric.buildService(N.class).create().startCommand(0, 1); wait("asked", () -> w.p.contains("noteLast")); assertEquals(4, v.p.getLong("noteLast", 0)); assertFalse("does not count as in use", Link.active(v.slot));
    add("5|Teams|Rahim|আসছি"); wait("first", () -> shown(c).size() == 1); assertEquals("[Rahim/আসছি/Teams, " + v.name() + "]", shown(c).toString());
    Link ui = new Link(c, v, no); ui.start(); Thread.sleep(700); assertTrue(Link.active(v.slot)); add("6|Mail|Two|x"); wait("with the app open", () -> shown(c).size() == 2);
    java.nio.file.Files.write(Paths.get("/tmp/drf/notes"), "".getBytes()); ui.stop(); assertFalse(Link.active(v.slot)); add("5|a|b|c\n6|a|b|c\n7|Mail|Three|x"); wait("after the app closed", () -> shown(c).size() == 3); assertTrue(shown(c).toString(), shown(c).toString().contains("Three/x"));
    PcNotes.clear(c, v.slot); assertEquals(0, shown(c).size()); v.p.edit().putBoolean("notes", false).commit(); NotesService.update(c); add("8|Mail|Four|x"); wait("time", () -> true); Thread.sleep(2500); assertEquals(0, shown(c).size()); s.destroy();
  }
}
