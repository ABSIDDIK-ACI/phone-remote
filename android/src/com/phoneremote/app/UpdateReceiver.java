package com.phoneremote.app;

import android.content.*;
import android.content.pm.PackageInstaller;

/** What Android says while this app is updated, and after it was. */
public class UpdateReceiver extends BroadcastReceiver {
    static final String DONE = "com.phoneremote.app.UPDATE";
    static volatile java.util.function.BiConsumer<Intent, String> screen; // the open app: a question to show, or what went wrong

    @SuppressWarnings("deprecation")
    @Override public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) { NotesService.update(c); return; }
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) { NotesService.update(c); Update.schedule(c); Update.tell(c, "Phone Remote was updated", "You have version " + Update.version(c) + " now. Tap to open it."); return; }
        if (!DONE.equals(i.getAction()) || !i.hasExtra(PackageInstaller.EXTRA_STATUS)) return;
        int s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        java.util.function.BiConsumer<Intent, String> a = screen;
        if (a == null || s == PackageInstaller.STATUS_SUCCESS) return;
        if (s == PackageInstaller.STATUS_PENDING_USER_ACTION) a.accept(i.getParcelableExtra(Intent.EXTRA_INTENT), null);
        else a.accept(null, s == PackageInstaller.STATUS_FAILURE_ABORTED ? "" : s == PackageInstaller.STATUS_FAILURE_STORAGE ? "There is not enough free space on this phone for the update."
            : s == PackageInstaller.STATUS_FAILURE_BLOCKED ? "This phone does not allow the update. Check its security settings."
            : s == PackageInstaller.STATUS_FAILURE_CONFLICT || s == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ? "Android did not accept the update for this phone." : "The update was not installed. Try again.");
    }
}
