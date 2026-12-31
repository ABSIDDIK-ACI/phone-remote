package com.phoneremote.app;

import android.app.job.*;
import org.json.JSONObject;

/** Looks for a new version twice a day and tells once about each. */
public class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters j) {
        new Thread(() -> { try { look(); } catch (Exception e) { /* the next time is soon enough */ } jobFinished(j, false); }, "update").start();
        return true;
    }

    void look() throws Exception {
        if (!Update.wanted(this)) return;
        Update.check(this);
        JSONObject d = Update.next(this);
        if (d == null || d.getString("v").equals(Update.prefs(this).getString("told", ""))) return;
        Update.prefs(this).edit().putString("told", d.getString("v")).commit();
        Update.tell(this, "Phone Remote " + d.getString("v") + " is ready", "Tap to see what is new and update.");
    }

    @Override public boolean onStopJob(JobParameters j) { return false; }
}
