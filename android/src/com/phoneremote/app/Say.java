package com.phoneremote.app;

import android.content.Context;
import java.io.*;
import java.util.Scanner;
import java.util.regex.*;
import org.json.*;

/** What Android itself shows, in the language of the app. The words are in assets/bn.js, which the page uses too. */
final class Say {
    private Say() { }
    private static JSONObject bn;

    static synchronized String t(Context c, String s) {
        if (!"bn".equals(c.getSharedPreferences(Vault.FIRST, Context.MODE_PRIVATE).getString("ui", "en"))) return s;
        try {
            if (bn == null) try (InputStream in = c.getAssets().open("bn.js"); Scanner r = new Scanner(in, "UTF-8").useDelimiter("\\A")) {
                String f = r.next();
                bn = new JSONObject(f.substring(f.indexOf('{')));
            }
            String w = bn.getJSONObject("words").optString(s);
            if (!w.isEmpty()) return w;
            JSONArray l = bn.getJSONArray("forms");
            for (int i = 0; i < l.length(); i++) {
                Matcher m = Pattern.compile(l.getJSONArray(i).getString(0)).matcher(s);
                if (m.matches()) return m.replaceFirst(l.getJSONArray(i).getString(1));
            }
        } catch (IOException | JSONException | RuntimeException e) { android.util.Log.w("PhoneRemote", "language", e); }
        return s;
    }
}
