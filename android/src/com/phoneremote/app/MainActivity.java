package com.phoneremote.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.hardware.*;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.*;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.speech.*;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import java.util.*;
import javax.crypto.Cipher;
import org.json.*;

public class MainActivity extends Activity implements SensorEventListener {
    private static final int SCAN = 1, GUARD = 2, BT_ON = 3, PICK = 4, P_CAM = 11, P_MIC = 12, P_BT = 13, P_FILES = 14, P_NOTE = 15;
    private WebView web;
    private FrameLayout root;
    // These three belong together and change when the user switches to another PC.
    private volatile Vault vault;
    private volatile Link link;
    private volatile PhoneFiles phone;
    private final java.util.concurrent.ExecutorService work = java.util.concurrent.Executors.newCachedThreadPool();
    private final List<java.util.function.Consumer<PhoneFiles>> shared = new ArrayList<>(); // from other apps, waiting for the app to open
    private final Map<String, List<Files.Move>> unsent = new HashMap<>(); // for each PC that is not shown now
    private volatile long synced;
    private volatile boolean telling;
    private SensorManager sensors;
    private final Pointer pointer = new Pointer();
    private SpeechRecognizer speech;
    private String lang = "en-US";
    private boolean ready, open, guarding, volKeys, visible;
    private long left;
    private String state = "stopped", via = "", why = "";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        attach(vault(null));
        if (b == null) take(getIntent());
        sensors = getSystemService(SensorManager.class);
        root = new FrameLayout(this);
        web = new WebView(this);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setTextZoom(100);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
        });
        web.addJavascriptInterface(new Bridge(), "Phone");
        root.addView(web);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, i) -> {
                Insets x = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                boolean typing = i.isVisible(WindowInsets.Type.ime());
                float d = getResources().getDisplayMetrics().density;
                v.setPadding(x.left, 0, x.right, typing ? x.bottom : 0); // the page draws behind the system bars
                edgeTop = Math.round(x.top / d);
                edgeBottom = typing ? 0 : Math.round(x.bottom / d);
                edges();
                return WindowInsets.CONSUMED;
            });
        }
        boolean dark = vault.g.getBoolean("dark", true);
        theme(dark);
        web.loadUrl("file:///android_asset/index.html" + (dark ? "" : "#light"));
    }

    private int edgeTop, edgeBottom;
    private void edges() { fitScreen(); emit("edge", "t", edgeTop, "b", edgeBottom); }

    /** The parts around the page: system bars and what shows before the page is drawn. */
    @SuppressWarnings("deprecation")
    private void theme(boolean dark) {
        int c = getColor(dark ? R.color.bg : R.color.bg_light);
        web.setBackgroundColor(c);
        getWindow().getDecorView().setBackgroundColor(c);
        boolean edge = Build.VERSION.SDK_INT >= 30;
        getWindow().setStatusBarColor(edge ? 0 : c);
        getWindow().setNavigationBarColor(edge ? 0 : c);
        if (edge) {
            getWindow().setNavigationBarContrastEnforced(false);
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            WindowInsetsController w = getWindow().getInsetsController();
            if (w != null) w.setSystemBarsAppearance(dark ? 0 : light, light);
        } else getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    Vault vault(String slot) { return new Vault(this, slot); }

    // ---- several PCs ----
    /** Works with this PC from now on. The link is started separately. */
    private void attach(Vault v) {
        if (link != null) { closeScreen(); closeViewer(); link.stop(); phone.files.close(); if (pad.on()) { game("", false); emit("back"); } gyro(false); unsent.put(vault.slot, phone.files.failed()); }
        vault = v;
        state = "stopped";
        via = why = "";
        synced = 0;
        Ear e = new Ear(v);
        link = e.link = new Link(getApplicationContext(), v, e);
        phone = new PhoneFiles(getApplicationContext(), v, link, this::filesChanged);
        link.browse = phone::open;
        phone.resync = this::sync;
        List<Files.Move> l = unsent.remove(v.slot);
        if (l != null && v.paired()) phone.files.adopt(l);
        PhoneFiles.schedule(getApplicationContext(), v);
        UnlockWidget.refresh(getApplicationContext());
    }

    private void show(String slot) {
        if (slot.equals(vault.slot) || !vault.pcs().contains(slot)) return;
        Vault v = vault(slot);
        v.select();
        attach(v);
        if (visible && open) link.start();
        push();
        tellFiles();
    }

    private void remove(String slot) {
        if (!vault.pcs().contains(slot)) return;
        boolean mine = slot.equals(vault.slot);
        if (mine) link.stop();
        Vault v = vault(slot);
        PhoneFiles.forget(this, v);
        PcNotes.clear(this, slot);
        v.forget();
        NotesService.update(getApplicationContext());
        unsent.remove(slot);
        if (mine) { attach(vault(null)); if (visible && open) link.start(); }
        else { PhoneFiles.schedule(getApplicationContext(), vault); UnlockWidget.refresh(getApplicationContext()); }
        push();
        tellFiles();
    }

    /** Listens to one link. What a PC says after the user switched away from it no longer counts. */
    private final class Ear implements Link.Listener {
        final Vault v;
        Link link;
        Ear(Vault v) { this.v = v; }
        @Override public void onLink(String s, String a, String w) { runOnUiThread(() -> { if (link == MainActivity.this.link) MainActivity.this.onLink(s, a, w); }); }
        @Override public void onMessage(JSONObject m) {
            if (m.optString("t").equals("pass")) { try { v.savePass(Vault.unb64(m.getString("s"))); } catch (Exception e) { /* the finger is asked for next time */ } }
            else runOnUiThread(() -> { if (link == MainActivity.this.link) MainActivity.this.onMessage(m); });
        }
    }

    // ---- screen in, screen out ----
    @Override protected void onStart() {
        super.onStart();
        visible = true;
        if (guarding) return;
        boolean guard = !vault.pcs().isEmpty() && vault.g.getBoolean("guard", true) && getSystemService(KeyguardManager.class).isDeviceSecure();
        if (!guard || open && SystemClock.elapsedRealtime() - left < 60000) enter(); else guard();
    }

    @Override protected void onStop() {
        super.onStop();
        visible = false;
        closeScreen();
        if (viewer != null) viewer.pause();
        left = SystemClock.elapsedRealtime();
        if (sideways && viewer == null) { game("", false); emit("back"); }
        gyro(false);
        if (speech != null) speech.cancel();
        if (!phone.busy()) link.stop(); // otherwise when the last file is done
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); take(i); if (open && visible) sendShared(); }

    // ---- files ----
    /** Files or text from Android's Share menu. */
    @SuppressWarnings("deprecation")
    private void take(Intent i) {
        String a = i == null ? null : i.getAction();
        if (!Intent.ACTION_SEND.equals(a) && !Intent.ACTION_SEND_MULTIPLE.equals(a) || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        List<Uri> l = new ArrayList<>();
        if (a.equals(Intent.ACTION_SEND)) { android.os.Parcelable u = i.getParcelableExtra(Intent.EXTRA_STREAM); if (u instanceof Uri) l.add((Uri) u); }
        else { ArrayList<android.os.Parcelable> m = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM); if (m != null) for (android.os.Parcelable u : m) if (u instanceof Uri) l.add((Uri) u); }
        for (Uri u : l) if (usable(u)) shared.add(f -> f.sendUri(u));
        CharSequence t = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (l.isEmpty() && t != null) { String s = t.toString(); shared.add(f -> f.sendText(s)); }
        setIntent(new Intent(Intent.ACTION_MAIN));
    }

    /** Only what another app hands over. A path could point at this app's own data. */
    private boolean usable(Uri u) { return "content".equals(u.getScheme()) && u.getAuthority() != null && !u.getAuthority().contains(getPackageName()); }

    private void sendShared() {
        if (shared.isEmpty() || !ready) return;
        if (vault.pcs().size() > 1) { emit("choose", "n", shared.size()); return; } // the answer comes with shareTo
        sendWaiting();
    }

    private void sendWaiting() {
        List<java.util.function.Consumer<PhoneFiles>> l = new ArrayList<>(shared);
        shared.clear();
        if (l.isEmpty()) return;
        if (!vault.paired()) { emit("toast", "s", "Add your PC first, then share again."); return; }
        emit("files");
        sendAll(l);
    }

    private void sendAll(List<java.util.function.Consumer<PhoneFiles>> l) {
        if (link.far() && state.equals("connected")) { emit("toast", "s", "Files are copied only near the PC. Use the same Wi-Fi, a hotspot or Bluetooth."); return; }
        PhoneFiles f = phone;
        work.execute(() -> { for (java.util.function.Consumer<PhoneFiles> r : l) r.accept(f); });
    }

    /** Many small steps become a few updates a second. */
    private void filesChanged() {
        if (telling) return;
        telling = true;
        web.postDelayed(() -> {
            telling = false;
            boolean busy = phone.busy();
            if (busy && visible) TransferService.start(getApplicationContext());
            if (!busy) { TransferService.stop(getApplicationContext()); if (!visible) link.stop(); }
            tellFiles();
        }, 250);
    }

    private void tellFiles() {
        try { emit("moves", new JSONObject().put("list", phone.files.list()).put("syncs", phone.syncs()).put("syncing", phone.syncing()).put("access", PhoneFiles.access(this)).put("browse", vault.p.getBoolean("browse", false))); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private void sync() { synced = SystemClock.elapsedRealtime(); PhoneFiles f = phone; work.execute(() -> { if (!f.syncAll()) synced = 0; }); }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!visible) return;
            if (phone.files.ready() && !phone.syncing() && (synced == 0 || SystemClock.elapsedRealtime() - synced > PhoneFiles.EVERY)) sync();
            web.postDelayed(this, 2000);
        }
    };

    @SuppressLint("InlinedApi")
    private void allowFiles() {
        if (Build.VERSION.SDK_INT < 30) { requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE}, P_FILES); return; }
        try { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))); }
        catch (ActivityNotFoundException e) { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
    }

    // ---- updates of this app ----
    private volatile String updating = "", updateErr = ""; // "", check, get, run
    private volatile int percent;
    private boolean allowInstall; // waiting for the user in Android's settings

    private void tellUpdate() {
        JSONObject d = Update.next(this);
        emit("update", "v", d == null ? "" : d.optString("v"), "notes", d == null ? new JSONArray() : d.optJSONArray("notes") == null ? new JSONArray() : d.optJSONArray("notes"), "state", updating, "percent", percent, "err", updateErr,
            "on", Update.wanted(this), "at", vault.g.getLong("releaseAt", 0));
        if (d != null && visible) vault.g.edit().putString("told", d.optString("v")).apply(); // no notification for what is on the screen
    }

    private void checkUpdate(boolean asked) {
        if (!updating.isEmpty() || !asked && !(Update.wanted(this) && Update.due(this))) return;
        updating = "check";
        updateErr = "";
        if (asked) tellUpdate();
        work.execute(() -> {
            try { Update.check(this); }
            catch (java.security.GeneralSecurityException | JSONException e) { if (asked) updateErr = "The update information could not be trusted, so it was not used."; }
            catch (Exception e) { if (asked) updateErr = "GitHub could not be reached. Check the internet and try again."; }
            updating = "";
            if (asked || Update.next(this) != null) runOnUiThread(this::tellUpdate);
        });
    }

    @SuppressLint("InlinedApi")
    private void update() {
        JSONObject d = Update.next(this);
        if (d == null || !updating.isEmpty()) return;
        if (phone.busy()) { emit("toast", "s", "Files are still being copied. Update when they are done."); return; }
        if (!getPackageManager().canRequestPackageInstalls()) {
            allowInstall = true;
            try { startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()))); }
            catch (ActivityNotFoundException e) { emit("toast", "s", "Allow Phone Remote to install apps in the phone's settings, then try again."); }
            return;
        }
        updating = "get";
        updateErr = "";
        percent = 0;
        tellUpdate();
        UpdateReceiver.screen = (ask, err) -> runOnUiThread(() -> {
            updating = "";
            updateErr = err == null ? "" : err;
            if (ask != null) try { startActivity(ask); } catch (ActivityNotFoundException | SecurityException e) { updateErr = "The update was not installed. Try again."; }
            tellUpdate();
        });
        work.execute(() -> {
            try {
                java.io.File f = Update.fetch(this, d, p -> { percent = p; runOnUiThread(this::tellUpdate); });
                updating = "run";
                runOnUiThread(this::tellUpdate);
                Update.install(this, f);
                return;
            } catch (java.security.GeneralSecurityException e) { updateErr = "The downloaded file is damaged, so it was not installed. Try again."; }
            catch (Exception e) { android.util.Log.w("PhoneRemote", "update", e); updateErr = updating.equals("run") ? "The update was not installed. Try again." : "The download stopped. Check the internet and try again."; }
            updating = "";
            runOnUiThread(this::tellUpdate);
        });
    }

    private interface Job { JSONObject run() throws Exception; }
    /** Answers the page later, with the number it gave. */
    private void answer(int n, Job j) {
        work.execute(() -> {
            JSONObject o;
            try { o = j.run(); } catch (Exception e) { o = new JSONObject(); try { o.put("err", e instanceof Files.Failed ? e.getMessage() : "That did not work."); } catch (JSONException x) { return; } }
            try { emit("answer", o.put("id", n)); } catch (JSONException x) { throw new IllegalStateException(x); }
        });
    }

    @Override protected void onDestroy() { super.onDestroy(); if (speech != null) speech.destroy(); closeViewer(); link.stop(); phone.files.close(); work.shutdownNow(); UpdateReceiver.screen = null; TransferService.stop(getApplicationContext()); ready = false; web.destroy(); }

    private void enter() {
        open = true;
        web.setVisibility(View.VISIBLE);
        if (viewer != null) viewer.setVisibility(View.VISIBLE);
        link.start();
        push();
        web.removeCallbacks(tick);
        web.post(tick);
        link.caps(); // the permission may have changed meanwhile
        tellFiles();
        sendShared();
        // Without this permission Android hides Bluetooth from the app. Ask once; the connection bar asks again on a tap.
        if (vault.paired() && !link.canBluetooth() && !vault.g.getBoolean("btAsked", false) && link.wantsBluetooth()) askBluetooth(null, false);
        else if (Build.VERSION.SDK_INT >= 33 && vault.paired() && Update.wanted(this) && !vault.g.getBoolean("noteAsked", false) && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            vault.g.edit().putBoolean("noteAsked", true).apply(); // to tell about new versions
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, P_NOTE);
        }
        Update.schedule(getApplicationContext());
        NotesService.update(getApplicationContext());
        tellUpdate();
        if (allowInstall) { allowInstall = false; if (getPackageManager().canRequestPackageInstalls()) update(); else emit("toast", "s", "Updates need the permission to install apps. Tap Update to try again."); }
        else checkUpdate(false);
    }

    private Runnable afterBt;
    private boolean anyway; // also when the answer is no
    private void askBluetooth(Runnable then, boolean always) {
        afterBt = then;
        anyway = always;
        vault.g.edit().putBoolean("btAsked", true).apply();
        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, P_BT);
    }

    @SuppressLint("MissingPermission")
    private void useBluetooth() {
        if (!link.canBluetooth()) { askBluetooth(this::useBluetooth, false); return; }
        android.bluetooth.BluetoothManager m = getSystemService(android.bluetooth.BluetoothManager.class);
        if (m == null || m.getAdapter() == null) { emit("toast", "s", "This phone has no Bluetooth."); return; }
        if (!m.getAdapter().isEnabled()) { startActivityForResult(new Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE), BT_ON); return; }
        link.stop();
        link.mayPair = true;
        link.start();
    }

    private void guard() {
        open = false;
        web.setVisibility(View.INVISIBLE);
        if (viewer != null) viewer.setVisibility(View.INVISIBLE);
        if (Build.VERSION.SDK_INT >= 30) {
            new BiometricPrompt.Builder(this).setTitle(Say.t(this, "Open Phone Remote"))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK | BiometricManager.Authenticators.DEVICE_CREDENTIAL).build()
                .authenticate(new CancellationSignal(), getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { if (visible) enter(); else { open = true; left = SystemClock.elapsedRealtime(); } }
                    @Override public void onAuthenticationError(int c, CharSequence m) { if (visible) finish(); }
                });
        } else {
            guarding = true;
            startActivityForResult(getSystemService(KeyguardManager.class).createConfirmDeviceCredentialIntent(Say.t(this, "Open Phone Remote"), null), GUARD);
        }
    }

    // ---- messages to the page ----
    private void emit(String type, JSONObject o) {
        runOnUiThread(() -> { if (ready) web.evaluateJavascript("on(" + JSONObject.quote(type) + "," + o + ")", null); });
    }

    private void emit(String type, Object... kv) {
        JSONObject o = new JSONObject();
        try { for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]); } catch (JSONException e) { throw new IllegalStateException(e); }
        emit(type, o);
    }

    private String version() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (android.content.pm.PackageManager.NameNotFoundException e) { return ""; }
    }

    private void push() {
        SharedPreferences p = vault.p, g = vault.g;
        JSONArray pcs = new JSONArray();
        try { for (String s : vault.pcs()) pcs.put(new JSONObject().put("slot", s).put("name", vault.at(s).name())); } catch (JSONException e) { throw new IllegalStateException(e); }
        emit("app", "paired", vault.paired(), "pc", vault.paired() ? vault.name() : "", "slot", vault.slot, "pcs", pcs, "link", state, "via", via, "why", why, "mode", p.getString("mode", "auto"),
            "guard", g.getBoolean("guard", true), "dark", g.getBoolean("dark", true), "speed", g.getInt("speed", 5), "gspeed", g.getInt("gspeed", 5), "aspeed", g.getInt("aspeed", 5), "tiltdeg", g.getInt("tiltdeg", 35), "gmode", g.getString("gmode", "auto"), "gkeys", g.getString("gkeys", "wasd"), "layout", g.getString("layout", "{}"), "cmds", g.getString("cmds", "[]"), "lang", g.getString("lang", "en-US"),
            "bt", !p.getString("bt", "").isEmpty(), "net", link.hasRelay(), "ui", g.getString("ui", "en"), "wake", link.canWake(), "notes", PcNotes.wanted(vault), "ver", version(), "hasUnlock", vault.hasUnlock(), "gyro", sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null);
    }

    private void onLink(String s, String v, String w) { if (!s.equals("connected")) closeScreen(); state = s; via = v; why = w; web.setKeepScreenOn(s.equals("connected")); push(); }

    private void onMessage(JSONObject m) {
        if (m.optString("t").equals("enroll")) enroll(m.optString("s"));
        else if (m.optString("t").equals("view")) { if (screen != null) screen.message(m); }
        else if (m.optString("t").equals("clip")) copied(m.optString("s"));
        else if (m.optString("need").equals("finger")) runOnUiThread(() -> { vault.dropPass(); emit("unlockEnd"); unlockFinger(); });
        else { if (screen != null && m.optString("t").equals("st") && m.optInt("locked") == 0) screen.again(); emit("pc", m); if (m.has("relay")) runOnUiThread(this::push); }
    }

    // ---- the PC's screen ----
    private ScreenView screen;

    private void fitScreen() {
        float d = getResources().getDisplayMetrics().density;
        if (screen != null) screen.setPadding(0, Math.round(edgeTop * d), 0, Math.round(edgeBottom * d));
        if (viewer != null) viewer.edges(Math.round(edgeTop * d), Math.round(edgeBottom * d));
    }

    private void openScreen() {
        if (screen != null || !state.equals("connected")) return;
        Link l = link;
        screen = new ScreenView(this, new ScreenView.Pc() {
            @Override public void send(String json) { l.send(json); }
            @Override public void close() { closeScreen(); }
        });
        l.screen = screen::data;
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        fitScreen();
        sideways = true;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        bars(false);
    }

    private void closeScreen() {
        if (screen == null) return;
        link.screen = null;
        link.send("{\"t\":\"view\",\"ok\":false}");
        root.removeView(screen);
        screen = null;
        getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(web.getWindowToken(), 0);
        sideways(false);
    }

    // ---- notifications of the PC ----
    private void notesChanged(boolean on) {
        if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, P_NOTE);
        if (on) { vault.p.edit().remove("noteLast").commit(); link.send(PcNotes.ask(vault)); } // not what came before
        else { link.send("{\"t\":\"notes\",\"ok\":false}"); PcNotes.clear(this, vault.slot); }
        NotesService.update(getApplicationContext());
    }

    // ---- clipboard ----
    static final int CLIP_MAX = 60000; // bytes as sent; has to fit in one message

    private void clipSend() {
        ClipData c = getSystemService(ClipboardManager.class).getPrimaryClip();
        CharSequence t = c == null || c.getItemCount() == 0 ? null : c.getItemAt(0).getText();
        if (t == null || t.length() == 0) { emit("toast", "s", "Copy some text on the phone first. Pictures and files can be sent on the Files page."); return; }
        try {
            String m = new JSONObject().put("t", "clip").put("s", t.toString()).toString();
            if (m.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > CLIP_MAX) { emit("toast", "s", "The copied text is too long. Share it as a file."); return; }
            if (!link.send(m)) emit("toast", "s", "Not connected to the PC.");
        } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    private void copied(String t) {
        try { getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("PC", t)); } catch (RuntimeException e) { emit("toast", "s", "The phone did not accept the text."); return; }
        emit("toast", "s", "Copied from the PC. Paste it anywhere on the phone.");
    }

    // ---- fingerprint ----
    private void enroll(String secret) {
        Vault vault = this.vault; // the answer belongs to this PC
        Link link = this.link;
        Runnable no = () -> { link.send("{\"t\":\"enrolled\",\"ok\":false}"); emit("toast", "s", "Fingerprint unlock was not set up."); };
        try {
            Finger.ask(this, "Set up fingerprint unlock", "For " + vault.name(), vault.sealer(), c -> {
                vault.saveUnlock(c, Vault.unb64(secret));
                link.send("{\"t\":\"enrolled\",\"ok\":true}");
                emit("toast", "s", "Fingerprint unlock is ready.");
                push();
            }, no);
        } catch (Exception e) {
            emit("toast", "s", "Add a fingerprint in the phone's Settings first, then set up unlock again.");
            link.send("{\"t\":\"enrolled\",\"ok\":false}");
        }
    }

    /** A tap is enough while the PC still accepts the last pass; otherwise the PC asks for the finger. */
    private void unlock() {
        byte[] pass = vault.hasUnlock() && state.equals("connected") && !link.far() ? vault.pass() : null;
        if (pass == null) { unlockFinger(); return; }
        link.send("{\"t\":\"quick\",\"s\":\"" + Vault.b64(pass) + "\"}");
        emit("unlocking");
    }

    private void unlockFinger() {
        Vault vault = this.vault;
        Link link = this.link;
        if (!vault.hasUnlock()) { emit("toast", "s", "On the PC, open Phone Remote and choose Set up unlock."); return; }
        try {
            Finger.ask(this, "Unlock " + vault.name(), "Touch the fingerprint sensor", vault.opener(), c -> {
                boolean sent = link.send(new JSONObject().put("t", "unlock").put("s", Vault.b64(vault.openUnlock(c))).toString());
                emit(sent ? "unlocking" : "toast", "s", "Not connected to the PC.");
            }, () -> emit("unlockEnd"));
        } catch (KeyPermanentlyInvalidatedException e) {
            emit("toast", "s", "The fingerprints on this phone changed. Set up unlock again on the PC.");
        } catch (Exception e) {
            emit("toast", "s", "Set up unlock again on the PC.");
        }
    }

    // ---- games ----
    private final Pad pad = new Pad(new Pad.Out() {
        @Override public void send(String json) { link.send(json); }
        @Override public void move(int x, int y) { link.move(x, y); }
    });
    private final Runnable beat = new Runnable() {
        private int shown;
        @Override public void run() {
            if (!pad.on()) return;
            int ms = link.far() ? 60 : 16; // the relay has a daily limit
            pad.tick(SystemClock.elapsedRealtime(), ms);
            if (pad.tilting() && ++shown % 3 == 0) emit("steer", "v", Math.round(pad.steer() * 100) / 100.0);
            web.postDelayed(this, ms);
        }
    };

    private void game(String kind, boolean xbox) {
        web.removeCallbacks(beat);
        gyro(false);
        if (kind.isEmpty()) pad.close();
        else { pad.close(); pad.open(kind, xbox, vault.g.getString("gkeys", "wasd").equals("arrows"), vault.g.getInt("tiltdeg", 35)); }
        boolean on = pad.on();
        sideways(on);
        if (on) web.post(beat);
    }

    private boolean sideways;

    // ---- files that stay on the PC ----
    private Viewer viewer;

    private void openViewer(String path, JSONArray list, int first) throws JSONException {
        if (viewer != null || screen != null || first < 0 || first >= list.length()) return;
        List<Viewer.Item> l = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) { JSONObject o = list.getJSONObject(i); l.add(new Viewer.Item(o.getString("n"), o.getString("k"), o.optLong("s"))); }
        PhoneFiles phone = this.phone;
        viewer = new Viewer(this, l, first, new Viewer.Host() {
            @Override public PcFile open(Viewer.Item i) { return new PcFile(phone.files, path, i.name, slow()); }
            @Override public boolean slow() { return via.equals("Bluetooth"); }
            @Override public void close() { closeViewer(); }
            @Override public void copy(Viewer.Item i, java.util.function.Consumer<String> then) {
                if (link.far() && state.equals("connected")) { then.accept("Files are copied only near the PC. Use the same Wi-Fi, a hotspot or Bluetooth."); return; }
                sendAll(Collections.singletonList(f -> {
                    Files.Move m = f.files.get(path, i.name, false, null, false);
                    new Thread(() -> { try { m.finished.await(); then.accept(m.ok() ? "" : m.err.isEmpty() ? "Stopped" : m.err); } catch (InterruptedException e) { /* the app ends */ } }).start();
                }));
            }
        });
        root.addView(viewer, new FrameLayout.LayoutParams(-1, -1));
        fitScreen();
        sideways = true;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        bars(false);
    }

    private void closeViewer() {
        if (viewer == null) return;
        Viewer v = viewer;
        viewer = null;
        v.close();
        root.removeView(v);
        sideways(false);
    }

    /** Held like a game pad: the whole screen, turned. Also used while the buttons are being arranged. */
    private void sideways(boolean on) {
        sideways = on;
        setRequestedOrientation(on ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        bars(!on);
        if (!on) theme(vault.g.getBoolean("dark", true));
    }

    private void bars(boolean on) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                if (on) c.show(WindowInsets.Type.systemBars()); else c.hide(WindowInsets.Type.systemBars());
            }
        } else getWindow().getDecorView().setSystemUiVisibility(!on ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY : 0);
    }

    @SuppressWarnings("deprecation")
    private int turned() {
        int r = getWindowManager().getDefaultDisplay().getRotation();
        return r == Surface.ROTATION_90 ? 90 : r == Surface.ROTATION_270 ? 270 : 0;
    }

    /** In a game the sensors serve one thing at a time: aiming or steering. */
    private void sense(boolean aim, boolean tilt) {
        gyro(false);
        if (!pad.on()) return;
        pad.tilt(tilt);
        if (aim) { gyro(true); pointer.gain = 350 + 210 * vault.g.getInt("aspeed", 5); }
        else if (tilt) gravity(10000); // also with no gyroscope
    }

    @SuppressWarnings("deprecation") // the app only comes with Android 9 and later, where this still works
    @Override public void onBackPressed() { if (screen != null) closeScreen(); else if (viewer != null) closeViewer(); else if (sideways) emit("back"); else super.onBackPressed(); }

    // ---- gyro pointer ----
    private void gyro(boolean on) {
        sensors.unregisterListener(this);
        if (!on) return;
        pointer.reset();
        pointer.gain = 350 + 210 * vault.g.getInt("gspeed", 5);
        sensors.registerListener(this, sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE), 10000);
        gravity(20000);
    }

    private void gravity(int us) {
        Sensor g = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        sensors.registerListener(this, g != null ? g : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), us);
    }

    @Override public void onSensorChanged(SensorEvent e) {
        boolean game = pad.on();
        int r = pointer.rotation = game ? turned() : 0;
        float x = e.values[0], y = e.values[1], z = e.values[2];
        if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) { int[] d = pointer.turn(x, y, z, e.timestamp); if (game) pad.aim(d[0], d[1]); else link.move(d[0], d[1]); return; }
        pointer.gravity(x, y, z);
        if (r == 90) pad.up(-y, x, z); else if (r == 270) pad.up(y, -x, z);
    }
    @Override public void onAccuracyChanged(Sensor s, int a) { }

    // Volume keys turn slides while the Present page is open.
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (volKeys && open && (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) emit("vol", "next", k == KeyEvent.KEYCODE_VOLUME_DOWN);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ---- voice ----
    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, P_MIC); return; }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { emit("voice", "s", "error", "x", "This phone has no speech recognition. Install or enable the Google app."); return; }
        if (speech == null) {
            speech = SpeechRecognizer.createSpeechRecognizer(this);
            speech.setRecognitionListener(new RecognitionListener() {
                private void text(Bundle b, String s) {
                    ArrayList<String> l = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (l != null && !l.isEmpty()) emit("voice", "s", s, "x", l.get(0), "all", new JSONArray(l));
                    else if (s.equals("final")) emit("voice", "s", "error", "x", "Nothing was heard.");
                }
                public void onReadyForSpeech(Bundle b) { emit("voice", "s", "ready"); }
                public void onPartialResults(Bundle b) { text(b, "partial"); }
                public void onResults(Bundle b) { text(b, "final"); }
                public void onError(int c) {
                    String m = c == SpeechRecognizer.ERROR_NETWORK || c == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ? "Speech recognition needs internet, or this language downloaded on the phone."
                        : c == SpeechRecognizer.ERROR_NO_MATCH || c == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "Nothing was heard. Tap and speak again."
                        : c >= 12 ? "This language is not available for speech on this phone." : "Speech recognition stopped. Try again.";
                    emit("voice", "s", "error", "x", m);
                }
                public void onBeginningOfSpeech() { }
                public void onRmsChanged(float v) { }
                public void onBufferReceived(byte[] b) { }
                public void onEndOfSpeech() { }
                public void onEvent(int t, Bundle b) { }
            });
        }
        speech.startListening(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang).putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5));
    }

    // ---- pairing ----
    private void scan() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.CAMERA}, P_CAM);
        else startActivityForResult(new Intent(this, ScanActivity.class), SCAN);
    }

    private void pair(List<String> hosts, int port, String bt, String code) {
        // Ask first: with this permission the code works over Bluetooth, with no shared Wi-Fi.
        if (!link.canBluetooth() && (hosts.isEmpty() || !bt.isEmpty())) { askBluetooth(() -> pairNow(hosts, port, bt, code), true); return; }
        pairNow(hosts, port, bt, code);
    }

    private void pairNow(List<String> hosts, int port, String bt, String code) {
        link.stop();
        emit("pairing", "s", "busy");
        Link l = link;
        new Thread(() -> {
            String r = l.pair(hosts, port, bt, code);
            runOnUiThread(() -> {
                if (r == null) attach(vault(null)); // the new PC
                push();
                emit("pairing", "s", r == null ? "ok" : r);
                tellFiles();
                if (visible) link.start();
            });
        }).start();
    }

    @Override protected void onActivityResult(int q, int r, Intent i) {
        if (q == GUARD) { guarding = false; if (r == RESULT_OK) enter(); else finish(); return; }
        if (q == PICK) {
            if (r != RESULT_OK || i == null) return;
            List<java.util.function.Consumer<PhoneFiles>> l = new ArrayList<>();
            ClipData d = i.getClipData();
            for (int k = 0; d != null && k < d.getItemCount(); k++) { Uri u = d.getItemAt(k).getUri(); if (u != null && usable(u)) l.add(f -> f.sendUri(u)); }
            if (d == null && i.getData() != null && usable(i.getData())) l.add(f -> f.sendUri(i.getData()));
            sendAll(l);
            return;
        }
        if (q == BT_ON) { if (r == RESULT_OK) { link.stop(); link.mayPair = true; if (visible) link.start(); } return; }
        if (q != SCAN || r != RESULT_OK || i == null) return;
        try {
            JSONObject o = new JSONObject(i.getStringExtra("code"));
            JSONArray h = o.getJSONArray("h");
            List<String> l = new ArrayList<>();
            for (int k = 0; k < h.length(); k++) l.add(h.getString(k));
            pair(l, o.getInt("p"), o.optString("b"), o.getString("c"));
        } catch (JSONException e) { emit("pairing", "s", "notours"); }
    }

    @Override public void onRequestPermissionsResult(int q, String[] p, int[] g) {
        boolean ok = g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED;
        if (q == P_CAM) { if (ok) scan(); else emit("toast", "s", "Camera access is off. Type the code instead."); }
        if (q == P_MIC) { if (ok) listen(); else emit("voice", "s", "error", "x", "Allow the microphone to use voice commands."); }
        if (q == P_FILES) { tellFiles(); link.caps(); if (!ok) emit("toast", "s", "Access to files is off."); }
        if (q == P_BT) {
            Runnable r = afterBt;
            afterBt = null;
            if (!ok) emit("toast", "s", "Bluetooth is off for this app. Allow Nearby devices in the phone's settings to use it.");
            if (r != null && (ok || anyway)) r.run(); // a first pairing goes on over Wi-Fi
            else { link.stop(); if (visible) link.start(); }
        }
    }

    /** Called from the bundled page only; no web content is ever loaded. */
    private final class Bridge {
        @JavascriptInterface public void ready() { runOnUiThread(() -> { ready = true; tellFiles(); edges(); tellUpdate(); push(); if (open) sendShared(); }); }
        @JavascriptInterface public boolean send(String json) { return link.send(json); }
        @JavascriptInterface public void move(int x, int y) { link.move(x, y); }
        @JavascriptInterface public void unlock() { runOnUiThread(MainActivity.this::unlock); }
        @JavascriptInterface public void gyro(boolean on) { runOnUiThread(() -> MainActivity.this.gyro(on)); }
        @JavascriptInterface public void game(String kind, boolean xbox) { runOnUiThread(() -> MainActivity.this.game(kind, xbox)); }
        @JavascriptInterface public void sideways(boolean on) { runOnUiThread(() -> { if (!pad.on()) MainActivity.this.sideways(on); }); }
        @JavascriptInterface public void pad(String v) { pad.fingers(v); }
        @JavascriptInterface public void gyroAim(boolean on) { runOnUiThread(() -> sense(on, false)); }
        @JavascriptInterface public void tilt(boolean on) { runOnUiThread(() -> sense(false, on)); }
        @JavascriptInterface public void center() { pad.center(); }
        @JavascriptInterface public void volumeKeys(boolean on) { runOnUiThread(() -> { volKeys = on; }); }
        @JavascriptInterface public void screen() { runOnUiThread(MainActivity.this::openScreen); }
        @JavascriptInterface public void clipSend() { runOnUiThread(MainActivity.this::clipSend); }
        @JavascriptInterface public void wake() { Link l = link; work.execute(() -> { boolean ok = l.canWake() && l.wake(); emit("woke", "ok", ok); }); }
        @JavascriptInterface public void buzz() { runOnUiThread(() -> web.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)); }
        @JavascriptInterface public void listen(String l) { runOnUiThread(() -> { lang = l; MainActivity.this.listen(); }); }
        @JavascriptInterface public void stopListening() { runOnUiThread(() -> { if (speech != null) speech.stopListening(); }); }
        @JavascriptInterface public void scan() { runOnUiThread(MainActivity.this::scan); }
        @JavascriptInterface public void pair(String host, String code) { runOnUiThread(() -> { boolean mac = host.contains(":"); MainActivity.this.pair(mac || host.isEmpty() ? new ArrayList<>() : Collections.singletonList(host), 47815, mac ? host : "", code); }); }
        @JavascriptInterface public void bluetooth() { runOnUiThread(MainActivity.this::useBluetooth); }
        @JavascriptInterface public void addWidget() {
            runOnUiThread(() -> {
                android.appwidget.AppWidgetManager m = getSystemService(android.appwidget.AppWidgetManager.class);
                if (m == null || !m.isRequestPinAppWidgetSupported() || !m.requestPinAppWidget(new ComponentName(MainActivity.this, UnlockWidget.class), null,
                    PendingIntent.getBroadcast(MainActivity.this, vault.slot.hashCode(), new Intent(MainActivity.this, UnlockWidget.class).setAction(UnlockWidget.PINNED).putExtra("pc", vault.slot), PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)))) // Android adds the widget's number
                    emit("toast", "s", "Hold an empty spot on the home screen, choose Widgets, then Phone Remote.");
            });
        }
        @JavascriptInterface public void pickFiles() {
            runOnUiThread(() -> {
                try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK); }
                catch (ActivityNotFoundException e) { emit("toast", "s", "This phone has no file chooser. Use Share in another app."); }
            });
        }
        @JavascriptInterface public void allowFiles() { runOnUiThread(MainActivity.this::allowFiles); }
        @JavascriptInterface public void browse(boolean on) { runOnUiThread(() -> { vault.p.edit().putBoolean("browse", on).commit(); link.caps(); tellFiles(); }); }
        /** pc: a folder there; otherwise one on this phone. */
        @JavascriptInterface public void folder(int n, boolean pc, String path, String name) { PhoneFiles phone = MainActivity.this.phone; answer(n, () -> pc ? phone.files.call("ls", path, name) : phone.folder(path, name)); }
        @JavascriptInterface public void copy(String path, String names) {
            runOnUiThread(() -> { try { JSONArray a = new JSONArray(names); List<java.util.function.Consumer<PhoneFiles>> l = new ArrayList<>(); for (int k = 0; k < a.length(); k++) { String n = a.getString(k); l.add(f -> f.files.get(path, n, false, null, false)); } sendAll(l); } catch (JSONException e) { throw new IllegalArgumentException(e); } });
        }
        /** Shows one of these files without copying it. */
        @JavascriptInterface public void look(String path, String list, int first) {
            runOnUiThread(() -> { try { openViewer(path, new JSONArray(list), first); } catch (JSONException e) { throw new IllegalArgumentException(e); } });
        }
        @JavascriptInterface public void stopMove(int id) { work.execute(() -> phone.files.stop(id)); }
        @JavascriptInterface public void retryMove(int id) { PhoneFiles phone = MainActivity.this.phone; runOnUiThread(() -> { if (link.far() && state.equals("connected")) sendAll(new ArrayList<>()); else work.execute(() -> phone.files.retry(id)); }); }
        @JavascriptInterface public void openMove(String u) {
            runOnUiThread(() -> {
                Uri x = Uri.parse(u);
                if (!"content".equals(x.getScheme())) { emit("toast", "s", "It is in Download, Phone Remote."); return; }
                try { startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(x, getContentResolver().getType(x)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)); }
                catch (ActivityNotFoundException | SecurityException e) { emit("toast", "s", "No app here opens this file. It is in Download, Phone Remote."); }
            });
        }
        @JavascriptInterface public void addSync(int n, String local, String remote, String dir) { PhoneFiles phone = MainActivity.this.phone; answer(n, () -> { if (!Arrays.asList("both", "up", "down").contains(dir)) throw new IllegalArgumentException(dir); phone.add(local, remote, dir); MainActivity.this.sync(); return new JSONObject(); }); }
        @JavascriptInterface public void removeSync(int n, String id) { PhoneFiles phone = MainActivity.this.phone; answer(n, () -> { phone.remove(id); return new JSONObject(); }); }
        @JavascriptInterface public void syncNow() { MainActivity.this.sync(); }
        @JavascriptInterface public void forget(String slot) { runOnUiThread(() -> MainActivity.this.remove(slot)); }
        @JavascriptInterface public void show(String slot) { runOnUiThread(() -> MainActivity.this.show(slot)); }
        @JavascriptInterface public void rename(String slot, String name) {
            runOnUiThread(() -> { if (!vault.pcs().contains(slot)) return; String n = name.trim(); vault.at(slot).p.edit().putString("label", n.substring(0, Math.min(30, n.length()))).commit(); UnlockWidget.refresh(getApplicationContext()); push(); });
        }
        /** The PC for files from another app. Empty: do not send them. */
        @JavascriptInterface public void shareTo(String slot) { runOnUiThread(() -> { if (slot.isEmpty()) { shared.clear(); return; } MainActivity.this.show(slot); if (slot.equals(vault.slot)) sendWaiting(); }); }
        @JavascriptInterface public void checkUpdate() { runOnUiThread(() -> MainActivity.this.checkUpdate(true)); }
        @JavascriptInterface public void update() { runOnUiThread(MainActivity.this::update); }
        @JavascriptInterface public void set(String k, String v) {
            runOnUiThread(() -> {
                SharedPreferences.Editor e = (k.equals("mode") || k.equals("notes") ? vault.p : vault.g).edit();
                switch (k) {
                    case "updates": e.putBoolean(k, v.equals("true")); break;
                    case "notes": e.putBoolean(k, v.equals("true")); break;
                    case "guard": e.putBoolean(k, v.equals("true")); break;
                    case "dark": e.putBoolean(k, v.equals("true")); theme(v.equals("true")); break;
                    case "speed": case "gspeed": case "aspeed": case "tiltdeg": e.putInt(k, Integer.parseInt(v)); break;
                    case "ui": case "lang": case "mode": case "gmode": case "gkeys": case "layout": case "cmds": e.putString(k, v); break;
                    default: return;
                }
                e.commit(); if (k.equals("ui")) UnlockWidget.refresh(MainActivity.this);
                if (k.equals("notes")) notesChanged(v.equals("true"));
                if (k.equals("updates")) { Update.schedule(getApplicationContext()); tellUpdate(); MainActivity.this.checkUpdate(false); }
                if (k.equals("mode")) {
                    if (link.wantsBluetooth() && !link.canBluetooth()) askBluetooth(null, false);
                    else { link.stop(); link.start(); }
                }
                push();
            });
        }
    }
}
