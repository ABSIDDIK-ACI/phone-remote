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
  static Object get(Object o, String n) throws Exception { java.lang.reflect.Field f = MainActivity.class.getDeclaredField(n); f.setAccessible(true); return f.get(o); }
}
