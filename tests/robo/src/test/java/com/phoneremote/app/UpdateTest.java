package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.app.NotificationManager;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.webkit.WebView;
import android.widget.FrameLayout;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.net.InetSocketAddress;
import java.security.*;
import java.util.*;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {28, 33, 35})
public class UpdateTest {
  static byte[] page, file; static HttpServer h; static KeyPair k, other; static String b0, k0;
  @BeforeClass public static void serve() throws Exception {
    KeyPairGenerator g = KeyPairGenerator.getInstance("EC"); g.initialize(256); k = g.generateKeyPair(); other = g.generateKeyPair();
    h = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    h.createContext("/", x -> { String p = x.getRequestURI().getPath(); byte[] b = p.equals("/latest/download/update.json") ? page : p.equals("/download/v9.1.0/PhoneRemote.apk") ? file : null; x.sendResponseHeaders(b == null ? 404 : 200, b == null ? -1 : b.length); if (b != null) x.getResponseBody().write(b); x.close(); });
    h.start(); b0 = Update.base; k0 = Update.key;
  }
  @AfterClass public static void end() { h.stop(0); Update.base = b0; Update.key = k0; }
  @Before public void own() { org.robolectric.shadows.ShadowEnvironment.addExternalDir("card"); Update.base = "http://127.0.0.1:" + h.getAddress().getPort() + "/"; Update.key = Base64.getEncoder().encodeToString(k.getPublic().getEncoded()); file = new byte[200000]; Arrays.fill(file, (byte) 7); page = null; UpdateReceiver.screen = null; }

  static byte[] release(KeyPair k, String v) throws Exception {
    String d = new JSONObject().put("v", v).put("notes", new JSONArray().put("নতুন ও new")).put("apk", new JSONObject().put("size", 200000).put("sha", Update.hex(MessageDigest.getInstance("SHA-256").digest(file)))).toString();
    Signature s = Signature.getInstance("SHA256withECDSA"); s.initSign(k.getPrivate()); s.update(d.getBytes("UTF-8"));
    return new JSONObject().put("d", d).put("s", Base64.getEncoder().encodeToString(s.sign())).toString().getBytes("UTF-8");
  }
  static boolean fails(java.util.concurrent.Callable<?> c) { try { c.call(); return false; } catch (Exception e) { return true; } }

  @Test public void realKeyIsUsable() throws Exception { KeyFactory.getInstance("EC").generatePublic(new java.security.spec.X509EncodedKeySpec(Base64.getDecoder().decode(k0))); assertTrue(b0.startsWith("https://github.com/")); }

  @Test public void takesOnlySignedAndNewer() throws Exception {
    Context c = RuntimeEnvironment.getApplication(); JSONObject none = Update.next(c); assertNull(none);
    assertTrue(Update.newer("1.10.0", "1.9.0")); assertFalse(Update.newer("1.12.0", "1.12.0")); assertFalse(Update.newer("1.11.0", "1.12.0")); assertFalse(Update.newer("2.0", "1.0.0")); assertFalse(Update.newer("../1", "1.0.0"));
    assertTrue(fails(() -> { Update.check(c); return 0; }));
    page = release(other, "9.1.0"); assertTrue(fails(() -> { Update.check(c); return 0; })); assertNull(Update.next(c));
    page = new String(release(k, "9.1.0"), "UTF-8").replace("9.1.0", "9.2.0").getBytes("UTF-8"); assertTrue(fails(() -> { Update.check(c); return 0; }));
    page = release(k, "0.0.1"); Update.check(c); assertNull("never an older one", Update.next(c));
    page = release(k, "9.1.0"); Update.check(c); JSONObject d = Update.next(c); assertEquals("9.1.0", d.getString("v"));
    List<Integer> p = new ArrayList<>(); File f = Update.fetch(c, d, p::add); assertEquals(200000, f.length()); assertEquals(100, (int) p.get(p.size() - 1));
    file[5] = 1; assertTrue(fails(() -> Update.fetch(c, d, x -> { }))); assertFalse("a changed file is not kept", new File(c.getCacheDir(), "update.apk").exists());
    file = new byte[100]; assertTrue(fails(() -> Update.fetch(c, d, x -> { }))); file = new byte[300000]; assertTrue(fails(() -> Update.fetch(c, d, x -> { })));
  }

  @Test public void tellsOnceAboutEachVersion() throws Exception {
    UpdateJob j = Robolectric.setupService(UpdateJob.class); NotificationManager m = j.getSystemService(NotificationManager.class);
    page = release(k, "0.0.1"); j.look(); assertEquals(0, shadowOf(m).size());
    page = release(k, "9.1.0"); j.look(); assertEquals(1, shadowOf(m).size()); m.cancelAll(); j.look(); assertEquals("once", 0, shadowOf(m).size());
    page = release(k, "9.1.1"); j.look(); assertEquals(1, shadowOf(m).size()); m.cancelAll();
    Update.prefs(j).edit().putBoolean("updates", false).commit(); page = release(k, "9.1.2"); j.look(); assertEquals("switched off", 0, shadowOf(m).size());
    new UpdateReceiver().onReceive(j, new Intent(Intent.ACTION_MY_PACKAGE_REPLACED)); assertEquals("says that it was updated", 1, shadowOf(m).size());
  }

  static String wait(WebView w, String what) throws Exception { for (int i = 0; i < 200; i++) { shadowOf(android.os.Looper.getMainLooper()).idle(); String s = String.valueOf(shadowOf(w).getLastEvaluatedJavascript()); if (s.contains(what)) return s; Thread.sleep(20); } throw new AssertionError(what + " not in " + shadowOf(w).getLastEvaluatedJavascript()); }
  static void call(Object b, String n) throws Exception { java.lang.reflect.Method m = b.getClass().getMethod(n); m.setAccessible(true); m.invoke(b); shadowOf(android.os.Looper.getMainLooper()).idle(); }

  @Test public void updatesFromTheScreen() throws Exception {
    MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
    WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0); Object b = shadowOf(w).getJavascriptInterface("Phone"); call(b, "ready");
    call(b, "checkUpdate"); wait(w, "GitHub could not be reached");
    page = release(other, "9.1.0"); call(b, "checkUpdate"); wait(w, "could not be trusted");
    page = release(k, "9.1.0"); call(b, "checkUpdate"); wait(w, "\"v\":\"9.1.0\"");
    shadowOf(a.getPackageManager()).setCanRequestPackageInstalls(false); while (shadowOf(a).getNextStartedActivity() != null); call(b, "update");
    Intent i = shadowOf(a).getNextStartedActivity(); assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, i.getAction()); assertEquals("package:" + a.getPackageName(), i.getDataString());
    shadowOf(a.getPackageManager()).setCanRequestPackageInstalls(true); byte[] good = file.clone(); file[9] = 1; call(b, "update"); wait(w, "damaged");
    file = good; call(b, "update"); wait(w, "\"state\":\"run\"");
    for (int n = 0; n < 100 && a.getPackageManager().getPackageInstaller().getMySessions().isEmpty(); n++) Thread.sleep(20);
    PackageInstaller.SessionInfo s = a.getPackageManager().getPackageInstaller().getMySessions().get(0); assertEquals(a.getPackageName(), s.getAppPackageName());
    new UpdateReceiver().onReceive(a, new Intent(UpdateReceiver.DONE).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, new Intent("android.question"))); shadowOf(android.os.Looper.getMainLooper()).idle();
    assertEquals("android.question", shadowOf(a).getNextStartedActivity().getAction());
    new UpdateReceiver().onReceive(a, new Intent(UpdateReceiver.DONE).putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_STORAGE)); wait(w, "not enough free space");
    a.finish();
  }
}
