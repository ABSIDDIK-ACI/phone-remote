package com.phoneremote.app;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;

/** Keeps the app alive while files are being copied and the screen shows something else. */
public class TransferService extends Service {
    static volatile boolean on;
    private PowerManager.WakeLock wake;

    static void start(Context c) { if (!on) try { c.startService(new Intent(c, TransferService.class)); on = true; } catch (IllegalStateException e) { /* only allowed while the app is open */ } }
    static void stop(Context c) { if (on) { on = false; c.stopService(new Intent(c, TransferService.class)); } }

    @Override public int onStartCommand(Intent i, int f, int id) {
        NotificationManager m = getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel("files", Say.t(this, "Copying files"), NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "files").setSmallIcon(R.drawable.unlock).setContentTitle(Say.t(this, "Copying files")).setContentText(Say.t(this, "Between this phone and your PC")).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE)).build();
        try { if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); else startForeground(1, n); }
        catch (RuntimeException e) { stopSelf(); return START_NOT_STICKY; }
        if (wake == null) { wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "phoneremote:files"); wake.acquire(3 * 3600000L); }
        return START_NOT_STICKY;
    }

    @Override public void onTimeout(int id, int type) { stopSelf(); } // Android 15 allows six hours a day
    @Override public void onDestroy() { on = false; if (wake != null && wake.isHeld()) wake.release(); }
    @Override public IBinder onBind(Intent i) { return null; }
}
