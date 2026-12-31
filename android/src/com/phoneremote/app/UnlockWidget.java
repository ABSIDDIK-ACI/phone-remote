package com.phoneremote.app;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Icon;
import android.widget.RemoteViews;
import java.util.*;

/** The home screen button, one for each PC. A tap opens UnlockActivity, a small card that does the work. */
public class UnlockWidget extends AppWidgetProvider {
    static final String PINNED = "com.phoneremote.app.PINNED";

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { draw(c, m, ids); }

    @Override public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        int id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
        String slot = i.getStringExtra("pc");
        if (!PINNED.equals(i.getAction()) || id == 0 || slot == null) return;
        new Vault(c, null).widget(id, slot);
        draw(c, AppWidgetManager.getInstance(c), id);
    }

    static void draw(Context c, AppWidgetManager m, int... ids) {
        Vault v = new Vault(c, null);
        List<String> l = v.pcs();
        for (int id : ids) {
            if (l.size() == 1 && v.widget(id) == null) v.widget(id, l.get(0)); // so it stays with this PC when more are added
            String s = v.widget(id);
            RemoteViews r = new RemoteViews(c.getPackageName(), R.layout.unlock_widget);
            r.setTextViewText(R.id.label, l.size() < 2 ? Say.t(c, "PC lock") : s == null ? Say.t(c, "Choose PC") : l.contains(s) ? v.at(s).name() : Say.t(c, "Removed"));
            Intent i = new Intent(c, UnlockActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("w", id);
            r.setOnClickPendingIntent(R.id.root, PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            m.updateAppWidget(id, r);
        }
    }

    /** After a PC was added, renamed or removed: widgets and the menu of the app's icon. */
    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m != null) draw(c, m, m.getAppWidgetIds(new ComponentName(c, UnlockWidget.class)));
        ShortcutManager s = c.getSystemService(ShortcutManager.class);
        if (s == null) return;
        Vault v = new Vault(c, null);
        List<String> pcs = v.pcs(), gone = new ArrayList<>(), back = new ArrayList<>();
        List<ShortcutInfo> l = new ArrayList<>();
        for (String x : pcs) {
            back.add("pc:" + x);
            if (pcs.size() < 2 || l.size() >= s.getMaxShortcutCountPerActivity() - 1) continue; // one place is taken by the general one
            String n = v.at(x).name();
            l.add(new ShortcutInfo.Builder(c, "pc:" + x).setShortLabel(n).setLongLabel("Lock or unlock " + n).setRank(l.size()).setIcon(Icon.createWithResource(c, R.drawable.shortcut))
                .setIntent(new Intent(Intent.ACTION_VIEW, null, c, UnlockActivity.class).putExtra("pc", x)).build());
        }
        for (ShortcutInfo i : s.getPinnedShortcuts()) if (i.getId().startsWith("pc:") && !back.contains(i.getId())) gone.add(i.getId());
        try { s.setDynamicShortcuts(l); if (!gone.isEmpty()) s.disableShortcuts(gone, "This PC was removed from Phone Remote."); } catch (IllegalStateException e) { /* Android limits how often; the next change repeats it */ }
    }

    /** Lets the user pick one of the PCs. */
    static void choose(android.app.Activity a, String title, Vault v, java.util.function.Consumer<String> then) {
        List<String> l = v.pcs();
        CharSequence[] n = new CharSequence[l.size()];
        for (int i = 0; i < n.length; i++) n[i] = v.at(l.get(i)).name();
        new android.app.AlertDialog.Builder(a).setTitle(Say.t(a, title)).setItems(n, (d, i) -> then.accept(l.get(i))).setOnCancelListener(d -> a.finish()).show();
    }
}
