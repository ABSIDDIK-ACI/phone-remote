package com.phoneremote.app;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.Intent;
import android.os.Bundle;
import java.util.List;

/** Asks which PC a new widget is for. With one PC there is nothing to ask. */
public class WidgetSetup extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        int id = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0);
        Intent back = new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id);
        setResult(RESULT_CANCELED, back);
        if (id == 0) { finish(); return; }
        Vault v = new Vault(this, null);
        List<String> l = v.pcs();
        if (l.size() < 2) { done(v, id, l.isEmpty() ? null : l.get(0), back); return; }
        UnlockWidget.choose(this, "Which PC is this widget for?", v, s -> done(v, id, s, back));
    }

    private void done(Vault v, int id, String slot, Intent back) {
        if (slot != null) v.widget(id, slot);
        UnlockWidget.draw(this, AppWidgetManager.getInstance(this), id);
        setResult(RESULT_OK, back);
        finish();
    }
}
