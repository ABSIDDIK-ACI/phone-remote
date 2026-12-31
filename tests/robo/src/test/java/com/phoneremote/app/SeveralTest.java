package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.appwidget.*; import android.content.*; import android.content.pm.*; import android.os.*; import android.view.*; import android.webkit.WebView; import android.widget.*;
import java.io.*; import java.util.*; import java.util.concurrent.*; import org.json.*; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.android.controller.*; import org.robolectric.annotation.*;

/** Two running PC programs and one phone. The first pairing is stored the way version 1.6 did it. */
@RunWith(RobolectricTestRunner.class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = 33)
public class SeveralTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  static final String[] URL = {System.getenv("PR_A"), System.getenv("PR_B")}; static final int[] PORT = {47931, 47932};
  static JSONObject api(int i, String p) throws Exception { java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(URL[i].split("/#")[0] + "/api/" + p).openConnection(java.net.Proxy.NO_PROXY); h.setRequestMethod("POST"); h.setRequestProperty("X-Token", URL[i].split("#")[1]); return new JSONObject(new String(h.getInputStream().readAllBytes(), "UTF-8")); }
  static String pair(Context c, int i) throws Exception { return new Link(c, new WidgetTest.V(c), new Link.Listener() { public void onLink(String a, String b, String d) { } public void onMessage(JSONObject m) { } }).pair(new ArrayList<>(Collections.singletonList("127.0.0.1")), PORT[i], "", api(i, "pair").getString("code").replace("-", "")); }
  static int locked(int i) throws Exception { WidgetTest.V v = new WidgetTest.V(RuntimeEnvironment.getApplication(), SLOT[i]); try (java.net.Socket s = new java.net.Socket("127.0.0.1", PORT[i])) { Proto p = new Proto(s.getInputStream(), s.getOutputStream(), 1, Proto.unhex(v.p.getString("id", "")), v.linkKey()); return WidgetTest.until(p, "st").getInt("locked"); } }
  static final String[] SLOT = new String[2];
  static File dir(String s) { return new File("/tmp/sev/" + s); }

  @Test public void twoPCs() throws Exception {
    org.junit.Assume.assumeNotNull(URL[0]); Context c = RuntimeEnvironment.getApplication(); org.robolectric.shadows.ShadowEnvironment.addExternalDir("card");
    shadowOf(c.getSystemService(android.app.AppOpsManager.class)).setMode("android:manage_external_storage", android.os.Process.myUid(), c.getPackageName(), android.app.AppOpsManager.MODE_ALLOWED);
    AppWidgetManager m = AppWidgetManager.getInstance(c); int old = shadowOf(m).createWidget(UnlockWidget.class, R.layout.unlock_widget);
    assertNull(pair(c, 0)); WidgetTest.V v = new WidgetTest.V(c); assertEquals("pc", v.slot); v.p.edit().remove("pcs").remove("cur").putString("mode", "wifi").putInt("speed", 8).commit(); // what an update from 1.6 finds
    SLOT[0] = "pc"; assertEquals(Collections.singletonList("pc"), new WidgetTest.V(c).pcs());
    ActivityController<FilesTest.M> a = Robolectric.buildActivity(FilesTest.M.class).setup(); WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.get().findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0); Object b = shadowOf(w).getJavascriptInterface("Phone"); LaunchTest.call(b, "ready");
    FilesTest.until("old pairing works", () -> phone(a).files.ready()); assertEquals("pc", v.widget(old));
    // the second PC, while the first stays
    assertNull(pair(c, 1)); v = new WidgetTest.V(c); SLOT[1] = v.slot; assertEquals(2, v.pcs().size()); assertNotEquals("pc", SLOT[1]); assertTrue(v.at("pc").paired()); v.p.edit().putString("mode", "wifi").commit();
    assertNull("pairing the same PC again makes no second entry", pair(c, 1)); v = new WidgetTest.V(c); assertEquals(2, v.pcs().size()); assertEquals(SLOT[1], v.slot);
    LaunchTest.call(b, "rename", "pc", " Work "); LaunchTest.call(b, "rename", SLOT[1], "Home 1"); assertEquals("Work", v.at("pc").name()); assertEquals(8, v.g.getInt("speed", 0));
    v.at("pc").select(); PhoneFiles firstPc = phone(a); Files.Move bad = firstPc.files.put(() -> { throw new Files.Failed("Not now."); }, "retry-me.txt", 2, 0, null, false); FilesTest.until("failed", () -> bad.again()); LaunchTest.call(b, "show", SLOT[1]); FilesTest.until("switched", () -> phone(a).files.ready()); PhoneFiles two = phone(a); assertTrue(two.files.call("ls", "", "").toString().replace("\\", "").contains("/tmp/sev/b")); 
    LaunchTest.call(b, "show", "pc"); assertFalse(two.files.list().toString().contains("retry-me")); FilesTest.until("switched back", () -> phone(a) != two && phone(a).files.ready()); assertTrue("failed file kept over a switch", phone(a).files.list().toString().contains("retry-me")); LaunchTest.call(b, "retryMove", bad.uid); FilesTest.until("tried again on the phone", () -> phone(a).files.failed().size() == 1 && phone(a).files.failed().get(0) != bad); assertTrue(phone(a).files.call("ls", "", "").toString().replace("\\", "").contains("/tmp/sev/a")); assertFalse(Link.active(SLOT[1]));
    // sharing waits for the choice
    a.newIntent(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "for home")); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(400); assertEquals(0, dir("sa").list().length + dir("sb").list().length);
    LaunchTest.call(b, "shareTo", SLOT[1]); FilesTest.until("reaches the chosen PC", () -> FilesTest.read(new File(dir("sb"), "Shared text.txt")).equals("for home")); assertEquals(0, dir("sa").list().length);
    a.newIntent(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "no")); LaunchTest.call(b, "shareTo", ""); LaunchTest.call(b, "shareTo", "pc"); Thread.sleep(300); assertEquals(0, dir("sa").list().length);
    // each PC has its own synced folder, and the background job visits both
    File store = Environment.getExternalStorageDirectory(); for (int i = 0; i < 2; i++) { String s = SLOT[i]; LaunchTest.call(b, "show", s); FilesTest.until("ready", () -> phone(a).files.ready() && s.equals(((Vault) FilesTest.get(a.get(), "vault")).slot)); File L = new File(store, "S" + i); L.mkdirs(); phone(a).add(L.getPath(), "/tmp/sev/" + "ab".charAt(i), "both"); }
    a.pause().stop(); FilesTest.until("closed", () -> !Link.active("pc") && !Link.active(SLOT[1])); FilesTest.write(new File(store, "S0/w.txt"), "w"); FilesTest.write(new File(store, "S1/h.txt"), "h");
    FilesTest.J j = Robolectric.buildService(FilesTest.J.class).create().get(); j.onStartJob(null); FilesTest.until("job syncs both", () -> FilesTest.read(new File(dir("a"), "w.txt")).equals("w") && FilesTest.read(new File(dir("b"), "h.txt")).equals("h")); assertFalse(new File(dir("a"), "h.txt").exists() || new File(dir("b"), "w.txt").exists()); FilesTest.until("job ends", () -> !Link.active("pc") && !Link.active(SLOT[1]));
    // widgets: the old one stays with the first PC, a new one asks, a pinned one knows
    int asks = shadowOf(m).createWidget(UnlockWidget.class, R.layout.unlock_widget), pinned = shadowOf(m).createWidget(UnlockWidget.class, R.layout.unlock_widget); new UnlockWidget().onReceive(c, new Intent(UnlockWidget.PINNED).putExtra("pc", SLOT[1]).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pinned)); UnlockWidget.refresh(c);
    assertEquals("Work", label(m, old)); assertEquals("Choose PC", label(m, asks)); assertEquals("Home 1", label(m, pinned));
    ActivityController<WidgetSetup> ws = Robolectric.buildActivity(WidgetSetup.class, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, asks)).setup(); android.app.AlertDialog d = (android.app.AlertDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog(); assertEquals("Work", d.getListView().getAdapter().getItem(0)); shadowOf(d).clickOnItem(1); shadowOf(Looper.getMainLooper()).idle(); assertEquals(android.app.Activity.RESULT_OK, shadowOf(ws.get()).getResultCode()); assertEquals("Home 1", label(m, asks));
    shadowOf(c.getPackageManager()).addActivityIfNotPresent(new ComponentName(c, WidgetTest.A.class));
    assertEquals("Locked", tap(new Intent().putExtra("w", pinned), "Locked")); assertEquals("only the chosen PC locks", 0, locked(0)); assertEquals(1, locked(1)); assertEquals("Locked", tap(new Intent().putExtra("w", old), "Locked")); assertEquals(1, locked(0));
    assertEquals("without a PC it asks", "Choose a PC", tap(new Intent(), "Choose"));
    List<ShortcutInfo> sc = new ArrayList<>(c.getSystemService(ShortcutManager.class).getDynamicShortcuts()); sc.sort(Comparator.comparingInt(ShortcutInfo::getRank)); assertEquals(2, sc.size()); assertEquals("Work", sc.get(0).getShortLabel()); assertEquals(SLOT[1], sc.get(1).getIntent().getStringExtra("pc"));
    // an address that belongs to the other PC now is not mistaken for this one
    WidgetTest.V one = new WidgetTest.V(c, "pc"); one.p.edit().putInt("port", PORT[1]).commit(); BlockingQueue<String> ev = new LinkedBlockingQueue<>(); Link l = new Link(c, one, new Link.Listener() { public void onLink(String s, String x, String y) { ev.add(s + "|" + y); } public void onMessage(JSONObject q) { } }); l.start(); String e; do e = ev.poll(8, TimeUnit.SECONDS); while (e != null && e.startsWith("connecting")); l.stop(); assertEquals("offline|network", e); one.p.edit().putInt("port", PORT[0]).commit();
    // removing one leaves the other
    a.start().resume(); LaunchTest.call(b, "forget", SLOT[1]); v = new WidgetTest.V(c); assertEquals(Collections.singletonList("pc"), v.pcs()); assertEquals("pc", v.slot); assertFalse(v.at(SLOT[1]).paired()); FilesTest.until("the other goes on", () -> phone(a).files.ready()); assertEquals("PC lock", label(m, old)); assertEquals("This PC was removed from the app.", tap(new Intent().putExtra("w", pinned), "This PC")); assertEquals(1, new JSONArray(v.p.getString("syncs", "[]")).length()); assertEquals(0, c.getSystemService(ShortcutManager.class).getDynamicShortcuts().size());
    LaunchTest.call(b, "forget", "pc"); v = new WidgetTest.V(c); assertTrue(v.pcs().isEmpty() && !v.paired()); assertNull(v.widget(old)); assertEquals(8, v.g.getInt("speed", 0)); assertNull(pair(c, 1)); assertEquals("pc", new WidgetTest.V(c).slot); a.pause().stop().destroy();
  }
  static PhoneFiles phone(ActivityController<FilesTest.M> a) throws Exception { return (PhoneFiles) FilesTest.get(a.get(), "phone"); }
  static String label(AppWidgetManager m, int id) { return ((TextView) shadowOf(m).getViewFor(id).findViewById(R.id.label)).getText().toString(); }
  static String tap(Intent i, String want) throws Exception { ActivityController<WidgetTest.A> c = Robolectric.buildActivity(WidgetTest.A.class, i).setup(); String s = ""; for (int k = 0; k < 80 && !s.startsWith(want); k++) { Thread.sleep(40); shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); s = ((TextView) c.get().findViewById(R.id.text)).getText().toString(); } c.pause().stop().destroy(); Thread.sleep(150); return s; }
}
