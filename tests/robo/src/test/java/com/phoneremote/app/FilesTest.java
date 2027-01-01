package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.app.job.*; import android.content.*; import android.net.Uri; import android.os.*; import android.webkit.WebView; import android.widget.FrameLayout;
import java.io.*; import java.util.*; import java.util.concurrent.*; import org.json.*; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.android.controller.*; import org.robolectric.annotation.Config;

/** The real app screen, share menu and background job against the running PC program over a local network link. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 33)
public class FilesTest {
  @org.junit.Before public void noUpdates() { Update.base = "http://127.0.0.1:1/"; }
  public static class M extends MainActivity { @Override Vault vault(String s) { return new WidgetTest.V(this, s); } }
  public static class J extends SyncJob { @Override Vault vault(String s) { return new WidgetTest.V(this, s); } }
  static final File PC = new File("/tmp/drf/pc"), SAVE = new File("/tmp/drf/save");
  interface C { boolean ok() throws Exception; }
  static void until(String what, C c) throws Exception { for (int i = 0; i < 200; i++) { shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); if (c.ok()) return; Thread.sleep(40); } fail(what); }
  static String read(File f) throws IOException { return f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), "UTF-8") : ""; }
  static File write(File f, String s) throws IOException { f.getParentFile().mkdirs(); java.nio.file.Files.write(f.toPath(), s.getBytes("UTF-8")); f.setLastModified(System.currentTimeMillis() - 60000); return f; }

  static android.view.View text(android.view.View v, String t) { if (v.getVisibility() != android.view.View.VISIBLE) return null; if (v instanceof android.widget.TextView && ((android.widget.TextView) v).getText().toString().contains(t)) return v; if (v instanceof android.view.ViewGroup) for (int i = 0; i < ((android.view.ViewGroup) v).getChildCount(); i++) { android.view.View r = text(((android.view.ViewGroup) v).getChildAt(i), t); if (r != null) return r; } return null; }
  static boolean has(android.view.View v, String t) { return text(v, t) != null; }
  static void click(android.view.View v, String t) { android.view.View x = text(v, t); assertNotNull(t, x); x.performClick(); }
  @Test public void sharesBrowsesAndSyncs() throws Exception {
    String code = System.getenv("PR_CODE4"); org.junit.Assume.assumeNotNull(code);
    Context c = RuntimeEnvironment.getApplication(); WidgetTest.V v = new WidgetTest.V(c);
    assertNull(new Link(c, v, new Link.Listener() { public void onLink(String a, String b, String d) { } public void onMessage(JSONObject m) { } }).pair(new ArrayList<>(Collections.singletonList("127.0.0.1")), 47900, "", code));
    v.p.edit().putString("mode", "wifi").commit();
    org.robolectric.shadows.ShadowEnvironment.addExternalDir("card");     shadowOf(c.getSystemService(android.app.AppOpsManager.class)).setMode("android:manage_external_storage", android.os.Process.myUid(), c.getPackageName(), android.app.AppOpsManager.MODE_ALLOWED); assertTrue("access", PhoneFiles.access(c));
    // Android offers the app for every kind of file
    for (String a : new String[]{Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE}) for (String t : new String[]{"image/jpeg", "application/pdf", "application/octet-stream"}) assertEquals(1, c.getPackageManager().queryIntentActivities(new Intent(a).setType(t).setPackage(c.getPackageName()), 0).size());
    Uri one = Uri.parse("content://media/external/images/7"), own = Uri.parse("content://com.phoneremote.app.x/secret"); shadowOf(c.getContentResolver()).registerInputStreamSupplier(one, () -> new ByteArrayInputStream("photo".getBytes()));
    Intent share = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(Arrays.asList(one, own, Uri.parse("file:///data/data/com.phoneremote.app/shared_prefs/pc.xml"))));
    ActivityController<M> a = Robolectric.buildActivity(M.class, share).setup(); WebView w = (WebView) ((FrameLayout) ((FrameLayout) a.get().findViewById(android.R.id.content)).getChildAt(0)).getChildAt(0); Object b = shadowOf(w).getJavascriptInterface("Phone"); LaunchTest.call(b, "ready");
    until("shared file arrives", () -> SAVE.list() != null && SAVE.list().length == 1); until("complete", () -> read(SAVE.listFiles()[0]).equals("photo")); Thread.sleep(300); assertEquals("nothing private was sent", 1, SAVE.list().length);
    a.newIntent(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com")); until("shared text", () -> read(new File(SAVE, "Shared text.txt")).equals("https://example.com"));
    // browsing and copying through the page's own calls
    write(new File(PC, "Docs/a.txt"), "hello"); until("PC folder", () -> { LaunchTest.call(b, "folder", 5, true, PC + "/Docs", ""); Thread.sleep(60); shadowOf(Looper.getMainLooper()).idle(); return shadowOf(w).getLastEvaluatedJavascript().contains("a.txt"); });
    PhoneFiles f = (PhoneFiles) get(a.get(), "phone"); LaunchTest.call(b, "copy", PC + "/Docs", "[\"a.txt\"]"); until("copied to phone", () -> f.files.list().toString().contains("\"a.txt\"") && f.files.list().getJSONObject(0).getString("state").equals("done"));
    // looking at files that stay on the PC
    java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(300, 200, 1); im.setRGB(3, 3, 0xff0000); javax.imageio.ImageIO.write(im, "png", write(new File(PC, "Look/1.png"), "")); write(new File(PC, "Look/t.txt"), "হ্যালো there"); write(new File(PC, "Look/s.mp3"), "abc");
    int rows = f.files.list().length(); String L2 = PC + "/Look"; LaunchTest.call(b, "look", L2, "[{\"n\":\"1.png\",\"k\":\"image\",\"s\":9},{\"n\":\"gone.png\",\"k\":\"image\",\"s\":9}]", 0); until("viewer", () -> get(a.get(), "viewer") != null); Viewer[] v1 = {(Viewer) get(a.get(), "viewer")};
    v1[0].measure(1080 | 1 << 30, 2000 | 1 << 30); v1[0].layout(0, 0, 1080, 2000); try { until("photo", () -> get(v1[0], "photo") != null); } catch (AssertionError e) { System.out.println("NOTE " + ((android.widget.TextView) get(v1[0], "note")).getText() + org.robolectric.shadows.ShadowLog.getLogsForTag("PhoneRemote")); for (org.robolectric.shadows.ShadowLog.LogItem i : org.robolectric.shadows.ShadowLog.getLogsForTag("PhoneRemote")) if (i.throwable != null) i.throwable.printStackTrace(System.out); throw e; } Viewer.Photo ph = (Viewer.Photo) get(v1[0], "photo"); ph.draw(new android.graphics.Canvas(android.graphics.Bitmap.createBitmap(1080, 2000, android.graphics.Bitmap.Config.ARGB_8888)));
    click(v1[0], "Next"); until("a broken picture says so", () -> has(v1[0], "cannot be read")); click(v1[0], "Previous"); until("back again", () -> get(v1[0], "photo") != null);
    click(v1[0], "Copy to phone"); until("copied after all", () -> has(v1[0], "Copied")); assertEquals(rows + 1, f.files.list().length()); a.get().onBackPressed(); assertNull(get(a.get(), "viewer"));
    LaunchTest.call(b, "look", L2, "[{\"n\":\"t.txt\",\"k\":\"text\",\"s\":9}]", 0); until("text", () -> { v1[0] = (Viewer) get(a.get(), "viewer"); return v1[0] != null && has(v1[0], "হ্যালো there"); }); click(v1[0], "Close"); assertNull(get(a.get(), "viewer"));
    LaunchTest.call(b, "look", L2, "[{\"n\":\"gone.txt\",\"k\":\"text\",\"s\":9}]", 0); until("a missing file", () -> { v1[0] = (Viewer) get(a.get(), "viewer"); return v1[0] != null && has(v1[0], "cannot be read"); }); click(v1[0], "Close");
    org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider(x -> new org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(65000, 5)); android.media.MediaDataSource[] src = {null};
    LaunchTest.call(b, "look", L2, "[{\"n\":\"s.mp3\",\"k\":\"audio\",\"s\":3}]", 0); until("plays", () -> { v1[0] = (Viewer) get(a.get(), "viewer"); return v1[0] != null && has(v1[0], "/ 1:05") && has(v1[0], "Pause"); }); click(v1[0], "Pause"); assertTrue(has(v1[0], "Play")); click(v1[0], "Play"); assertTrue(has(v1[0], "Pause")); click(v1[0], "Close"); assertNull(get(a.get(), "viewer"));
    // sync
    File store = Environment.getExternalStorageDirectory(), L = new File(store, "DCIM/Camera"), R = new File(PC, "Photos"); R.mkdirs(); write(new File(L, "p1.jpg"), "p1"); write(new File(R, "r1.jpg"), "r1");
    LaunchTest.call(b, "addSync", 6, L.getPath(), R.getPath(), "both"); until("first sync", () -> read(new File(R, "p1.jpg")).equals("p1") && read(new File(L, "r1.jpg")).equals("r1") && !f.busy());
    JobInfo ji = c.getSystemService(JobScheduler.class).getAllPendingJobs().stream().filter(x -> x.getId() != 2).findFirst().get(); assertTrue(ji.isPeriodic() && ji.isPersisted() && ji.getIntervalMillis() == 15 * 60000); assertEquals(SyncJob.class.getName(), ji.getService().getClassName());
    // leaving the app in the middle of a copy keeps the link until it is done
    PipedOutputStream po = new PipedOutputStream(); PipedInputStream pi = new PipedInputStream(po); f.files.put(() -> pi, "slow.txt", -1, 0, null, false); po.write("ab".getBytes()); until("copying", () -> f.busy()); until("service", () -> TransferService.on); a.pause().stop(); Thread.sleep(300); shadowOf(Looper.getMainLooper()).idle(); assertTrue(((Link) get(a.get(), "link")).running());
    po.write("cd".getBytes()); po.close(); until("finished in the background", () -> read(new File(SAVE, "slow.txt")).equals("abcd")); until("then the link ends", () -> !((Link) get(a.get(), "link")).running() && !TransferService.on);
    // the background job, with the app closed
    write(new File(R, "r2.jpg"), "r2"); J j = Robolectric.buildService(J.class).create().get(); assertTrue(j.onStartJob(null)); until("job syncs", () -> read(new File(L, "r2.jpg")).equals("r2")); until("job ends the link", () -> !Link.active("pc"));
    // the list and removal
    a.start().resume(); until("connected again", () -> f.files.ready()); assertEquals(1, f.syncs().length()); assertTrue(f.syncs().getJSONObject(0).toString(), f.syncs().getJSONObject(0).has("last")); LaunchTest.call(b, "removeSync", 7, f.syncs().getJSONObject(0).getString("id")); until("removed", () -> f.syncs().length() == 0); assertTrue(new File(L, "p1.jpg").exists() && new File(R, "p1.jpg").exists()); assertEquals(0, c.getSystemService(JobScheduler.class).getAllPendingJobs().stream().filter(x -> x.getId() != 2).count());
    a.pause().stop().destroy();
  }
  static Object get(Object o, String n) throws Exception { for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) try { java.lang.reflect.Field f = k.getDeclaredField(n); f.setAccessible(true); return f.get(o); } catch (NoSuchFieldException e) { } throw new NoSuchFieldException(n); }
}
