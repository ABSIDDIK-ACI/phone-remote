package com.phoneremote.app;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import android.app.Activity; import android.content.Context; import android.graphics.*; import android.view.View.MeasureSpec;
import java.util.*; import org.junit.Test; import org.junit.runner.RunWith; import org.robolectric.*; import org.robolectric.annotation.*;

/** What the viewer of PC files looks like. */
@RunWith(RobolectricTestRunner.class) @Config(sdk = 34, qualifiers = "w384dp-h780dp-xhdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LookTest {
  @Test public void fits() throws Exception {
    for (String l : new String[]{"en", "bn"}) for (String k : new String[]{"image", "audio", "text"}) {
      Activity a = Robolectric.buildActivity(Activity.class).setup().get(); a.getSharedPreferences(Vault.FIRST, 0).edit().putString("ui", l).commit();
      Viewer v = new Viewer(a, Arrays.asList(new Viewer.Item("x", k, 1), new Viewer.Item("A rather long name of a holiday picture 2026-12-31.jpg", k, 1), new Viewer.Item("y", k, 1)), 1, new Viewer.Host() { public PcFile open(Viewer.Item i) { return new PcFile(new Files(null), "", i.name, false); } public void close() { } public void copy(Viewer.Item i, java.util.function.Consumer<String> t) { } public boolean slow() { return true; } });
      a.setContentView(v); v.edges(60, 40); shadowOf(android.os.Looper.getMainLooper()).idle(); int w = 768, h = 1560; v.measure(w | 1 << 30, h | 1 << 30); v.layout(0, 0, w, h); Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); v.draw(new Canvas(b)); try (java.io.FileOutputStream o = new java.io.FileOutputStream("/tmp/shots/look_" + k + "_" + l + ".png")) { b.compress(Bitmap.CompressFormat.PNG, 90, o); }
      for (String t : l.equals("en") ? new String[]{"Close", "Copy to phone", "Previous", "Next"} : new String[]{"বন্ধ", "ফোনে কপি", "আগেরটা", "পরেরটা"}) { android.widget.TextView x = (android.widget.TextView) FilesTest.text(v, t); assertNotNull(t, x); assertTrue(t + " fits", x.getLayout().getEllipsisCount(0) == 0 && x.getWidth() >= x.getLayout().getLineWidth(0)); } v.close();
    }
    assertEquals("কখগ", Viewer.decode("\ufeffকখগ".getBytes("UTF-8"), false)); assertEquals("café", Viewer.decode(new byte[]{'c', 'a', 'f', (byte) 0xe9}, false)); assertEquals("hé", Viewer.decode(new byte[]{-1, -2, 'h', 0, (byte) 0xe9, 0}, false)); assertEquals("ab", Viewer.decode(new byte[]{'a', 'b', (byte) 0xe0, (byte) 0xa6}, true)); assertEquals("1:02:03", Viewer.clock(3723000));
  }
}
