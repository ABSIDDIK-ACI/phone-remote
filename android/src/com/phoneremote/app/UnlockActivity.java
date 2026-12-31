package com.phoneremote.app;

import android.app.Activity;
import android.content.Intent;
import android.os.*;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.TextView;
import java.util.List;
import org.json.JSONObject;

/** Opened by the widget: connects, unlocks a locked PC or locks an unlocked one, and closes itself. */
public class UnlockActivity extends Activity implements Link.Listener {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Vault vault;
    private Link link;
    private TextView text;
    private boolean asked, over, locking;
    private String why = "";

    Vault vault(String slot) { return new Vault(this, slot); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.unlock);
        text = findViewById(R.id.text);
        vault = vault(null);
        List<String> pcs = vault.pcs();
        String s = getIntent().getStringExtra("pc");
        int id = getIntent().getIntExtra("w", 0);
        if (id != 0) s = vault.widget(id);
        if (s == null && pcs.size() > 1) {
            say("Choose a PC");
            findViewById(R.id.busy).setVisibility(View.GONE);
            UnlockWidget.choose(this, "Lock or unlock", vault, x -> { // a widget keeps the answer
                if (id != 0) { vault.widget(id, x); UnlockWidget.draw(this, android.appwidget.AppWidgetManager.getInstance(this), id); }
                findViewById(R.id.busy).setVisibility(View.VISIBLE);
                begin(x);
            });
            return;
        }
        if (s != null && !pcs.contains(s) && !pcs.isEmpty()) { end("This PC was removed from the app.", false); return; }
        begin(s != null ? s : pcs.isEmpty() ? null : pcs.get(0));
    }

    private void begin(String slot) {
        vault = vault(slot);
        link = new Link(getApplicationContext(), vault, this);
        if (!vault.paired() || !link.canBluetooth() && !link.hasRelay() && link.wantsBluetooth()) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); // finish setting up there
            finish();
            return;
        }
        say("Connecting to " + vault.name());
        link.start();
        ui.postDelayed(() -> { if (!asked) end(why.equals("btoff") ? "Turn on Bluetooth on this phone, then tap again." : "The PC did not answer. Is it on, awake and " + (link.hasRelay() ? "online?" : "nearby?"), false); }, 20000);
    }

    @Override protected void onStop() { super.onStop(); if (!isChangingConfigurations()) finish(); }
    @Override protected void onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null); if (link != null) link.stop(); }

    private void say(String s) { text.setText(Say.t(this, s)); }

    private void end(String s, boolean ok) {
        if (over) return;
        over = true;
        say(s);
        findViewById(R.id.busy).setVisibility(View.GONE);
        if (ok) text.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        ui.postDelayed(this::finish, ok ? 900 : 4000);
    }

    @Override public void onLink(String s, String v, String w) {
        ui.post(() -> {
            if (over) return;
            if (s.equals("offline")) {
                why = w;
                if (w.equals("btoff")) end("Turn on Bluetooth on this phone, then tap again.", false);
                else if (w.equals("refused")) end("The PC no longer knows this phone. Add it again in the app.", false);
                else if (asked) end("The connection dropped. Tap again.", false);
            }
        });
    }

    @Override public void onMessage(JSONObject m) {
        String t = m.optString("t");
        if (t.equals("pass")) { // saved before the answer that closes this card
            try { vault.savePass(Vault.unb64(m.getString("s"))); } catch (Exception e) { /* the finger is asked for next time */ }
            return;
        }
        ui.post(() -> {
            if (over || isFinishing()) return;
            if (t.equals("st") && !asked) {
                int locked = m.optInt("locked", -1);
                if (locked != 0 && locked != 1) return; // the PC reports again as soon as it knows
                asked = true;
                if (locked == 0) {
                    locking = true;
                    say("Locking");
                    link.send("{\"t\":\"lock\"}");
                    checkLocked();
                    ui.postDelayed(() -> end("The PC did not lock. Tap again.", false), 6000);
                    return;
                }
                if (!m.optBoolean("unlock") || !vault.hasUnlock()) { end("Locked. To unlock from here, open Phone Remote on the PC and choose Set up unlock.", false); return; }
                byte[] pass = link.far() ? null : vault.pass(); // from far away the finger is always asked for
                if (pass == null) finger();
                else { say("Unlocking"); link.send("{\"t\":\"quick\",\"s\":\"" + Vault.b64(pass) + "\"}"); }
            } else if (locking) {
                if (t.equals("st") && m.optInt("locked") == 1) end("Locked", true);
                else if (t.equals("err")) end(m.optString("s"), false);
            } else if (t.equals("unlockWait")) say("Press any key on the PC to wake its sign-in screen");
            else if (t.equals("unlock")) {
                if (m.optBoolean("ok")) end("Unlocked", true);
                else if (m.optString("need").equals("finger")) { vault.dropPass(); finger(); }
                else end(m.optString("s"), false);
            }
        });
    }

    /** Asks the PC, because it does not announce a lock that follows an unlock within the same second. */
    private void checkLocked() {
        ui.postDelayed(() -> { if (!over) { link.send("{\"t\":\"st\"}"); checkLocked(); } }, 400);
    }

    private void finger() {
        say("Touch the fingerprint sensor");
        try {
            Finger.ask(this, "Unlock " + vault.name(), "Touch the fingerprint sensor", vault.opener(), c -> {
                say("Unlocking");
                if (!link.send(new JSONObject().put("t", "unlock").put("s", Vault.b64(vault.openUnlock(c))).toString())) end("The connection dropped. Tap again.", false);
            }, this::finish);
        } catch (android.security.keystore.KeyPermanentlyInvalidatedException e) {
            end("The fingerprints on this phone changed. Set up unlock again on the PC.", false);
        } catch (Exception e) {
            end("Set up unlock again on the PC.", false);
        }
    }
}
