package com.phoneremote.app;

import android.app.*;
import android.content.*;
import org.json.*;

/** Shows notifications of a PC on the phone, when the user switched that on for the PC. */
final class PcNotes {
    private PcNotes() { }

    static boolean wanted(Vault v) { return v.paired() && v.p.getBoolean("notes", false); }

    /** Asks the PC for what is new. It also sends what came in the last hour while the phone was away. */
    static String ask(Vault v) { return "{\"t\":\"notes\",\"ok\":true,\"s\":\"" + (v.p.contains("noteLast") ? "" + v.p.getLong("noteLast", 0) : "") + "\"}"; }

    /** The PC's answer. Its numbers start again when Windows makes a new list. */
    static void answer(Vault v, JSONObject m) {
        if (!m.optBoolean("ok")) return;
        long id = m.optLong("id");
        if (!v.p.contains("noteLast") || id < v.p.getLong("noteLast", 0)) v.p.edit().putLong("noteLast", id).commit();
    }

    static synchronized void show(Context c, Vault v, JSONObject m) {
        long id = m.optLong("id");
        if (!wanted(v) || id <= v.p.getLong("noteLast", 0)) return;
        v.p.edit().putLong("noteLast", id).commit();
        NotificationManager n = c.getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel("pc", Say.t(c, "PC notifications"), NotificationManager.IMPORTANCE_DEFAULT));
        String text = m.optString("x");
        n.notify("pc-" + v.slot, (int) (id % 1000000000), new Notification.Builder(c, "pc").setSmallIcon(R.drawable.unlock).setContentTitle(m.optString("n")).setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text)).setSubText(m.optString("a") + ", " + v.name()).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build());
    }

    static void clear(Context c, String slot) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        for (android.service.notification.StatusBarNotification s : n.getActiveNotifications()) if (("pc-" + slot).equals(s.getTag())) n.cancel(s.getTag(), s.getId());
    }
}
