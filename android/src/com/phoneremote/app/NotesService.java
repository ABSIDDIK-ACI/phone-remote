package com.phoneremote.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.net.*;
import android.os.*;
import java.util.*;
import org.json.JSONObject;

/** Waits near the PC for its notifications while the app is closed. Any other part of the app that needs the PC goes first. */
public class NotesService extends Service {
    private static volatile NotesService now;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Link> links = new HashMap<>();
    private ConnectivityManager.NetworkCallback net;
    private BroadcastReceiver screen;

    /** Starts or stops it, as the user chose. */
    static void update(Context c) {
        boolean on = false;
        Vault v = new Vault(c, null);
        for (String s : v.pcs()) on |= PcNotes.wanted(v.at(s));
        Intent i = new Intent(c, NotesService.class);
        if (!on) { c.stopService(i); return; }
        if (now != null) { poke(); return; }
        try { c.startForegroundService(i); } catch (RuntimeException e) { android.util.Log.w("PhoneRemote", "notifications", e); } // not allowed at this moment
    }

    /** The PC may be free again. */
    static void poke() { NotesService s = now; if (s != null) s.main.postDelayed(s::look, 1500); }

    @Override public int onStartCommand(Intent i, int f, int id) {
        NotificationManager m = getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("near", Say.t(this, "Waiting for the PC"), NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "near").setSmallIcon(R.drawable.unlock).setContentTitle(Say.t(this, "Showing PC notifications")).setContentText(Say.t(this, "You can turn this off in Settings of Phone Remote.")).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
        try { if (Build.VERSION.SDK_INT >= 29) startForeground(3, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE); else startForeground(3, n); }
        catch (RuntimeException e) { android.util.Log.w("PhoneRemote", "notifications", e); stopSelf(); return START_NOT_STICKY; }
        if (now == null) {
            now = this;
            net = new ConnectivityManager.NetworkCallback() { @Override public void onAvailable(Network n) { main.post(NotesService.this::nudge); } };
            getSystemService(ConnectivityManager.class).registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), net);
            screen = new BroadcastReceiver() { @Override public void onReceive(Context c, Intent i) { nudge(); } };
            registerReceiver(screen, new IntentFilter(Intent.ACTION_SCREEN_ON));
            look();
        }
        return START_STICKY;
    }

    Vault vault(String slot) { return new Vault(this, slot); }

    private final Runnable again = this::look;

    private void look() {
        main.removeCallbacks(again);
        if (now != this) return;
        Vault g = vault(null);
        List<String> pcs = g.pcs();
        for (Map.Entry<String, Link> e : new ArrayList<>(links.entrySet()))
            if (!pcs.contains(e.getKey()) || !PcNotes.wanted(g.at(e.getKey()))) { e.getValue().stop(); links.remove(e.getKey()); }
        for (String s : pcs) {
            Vault v = g.at(s);
            if (!PcNotes.wanted(v) || Link.active(s)) continue;
            Link l = links.get(s);
            if (l == null) {
                l = new Link(getApplicationContext(), v, new Link.Listener() {
                    public void onLink(String a, String b, String c) { }
                    public void onMessage(JSONObject m) { }
                });
                l.nearOnly = l.rest = true;
                links.put(s, l);
            }
            l.start();
        }
        main.postDelayed(again, 30000);
    }

    private void nudge() { for (Link l : links.values()) l.nudge(); }

    @Override public void onDestroy() {
        if (now == this) {
            now = null;
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(net);
            unregisterReceiver(screen);
        }
        main.removeCallbacksAndMessages(null);
        for (Link l : links.values()) l.stop();
        links.clear();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
