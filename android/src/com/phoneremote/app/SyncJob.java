package com.phoneremote.app;

import android.app.job.*;
import org.json.JSONObject;

/** Syncs the chosen folders while the app is closed, with each PC that is near. Never over the internet. */
public class SyncJob extends JobService {
    private volatile Link link;
    private volatile Thread work;

    Vault vault(String slot) { return new Vault(this, slot); }

    @Override public boolean onStartJob(JobParameters j) {
        Thread t = new Thread(() -> {
            try { for (String s : vault(null).pcs()) one(vault(s)); } catch (InterruptedException e) { /* Android wants the time back */ }
            jobFinished(j, false);
        }, "sync");
        work = t;
        t.start();
        return true;
    }

    private void one(Vault v) throws InterruptedException {
        if (!v.paired() || !PhoneFiles.wanted(v) || Link.active(v.slot)) return; // the open app does it itself
        Link l = new Link(getApplicationContext(), v, new Link.Listener() {
            public void onLink(String s, String via, String why) { }
            public void onMessage(JSONObject m) { }
        });
        l.nearOnly = true;
        PhoneFiles f = new PhoneFiles(getApplicationContext(), v, l, () -> { });
        link = l;
        try {
            l.start();
            if (!f.files.await(25000)) return;
            Thread.sleep(1500); // files picked on the PC meanwhile start now
            f.syncAll();
            while (f.files.busy() && l.running()) Thread.sleep(500);
        } finally {
            l.stop();
            f.files.close();
        }
    }

    @Override public boolean onStopJob(JobParameters j) {
        Thread t = work;
        Link l = link;
        if (t != null) t.interrupt();
        if (l != null) l.stop();
        return false;
    }
}
