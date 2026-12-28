package com.frostline.radio;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.Map;
import java.util.Set;

/**
 * Remembers the settings for a month after Frostline was removed. A tidy copy without passwords goes into a file of its own,
 * the only one that Android's backup may take. When Frostline is installed again, Android puts that file back before the
 * first start, and this fills the settings from it. If the owner ticked "keep app data" instead, everything is still there.
 * Either way, what is older than a month is thrown away.
 */
public final class Keep extends Application {
    static final long MONTH_MS = 30L * 86_400_000;
    private static final String[] FILES = {"frost", "frost_phone", "radio"};
    private static final long HOUR_MS = 3_600_000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable save = () -> save(this, System.currentTimeMillis());
    private final SharedPreferences.OnSharedPreferenceChangeListener changed = (p, k) -> { if (k == null || kept(k)) { h.removeCallbacks(save); h.postDelayed(save, 3_000); } };

    @Override public void onCreate() {
        super.onCreate();
        try {
            open(this, System.currentTimeMillis(), installed(this), Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID));
            for (String f : FILES) prefs(this, f).registerOnSharedPreferenceChangeListener(changed);
            h.postDelayed(save, 3_000);
        } catch (RuntimeException ignored) { }               // never a reason not to start
    }

    private static SharedPreferences prefs(Context c, String f) { return c.getSharedPreferences(f, MODE_PRIVATE); }
    private static long installed(Context c) { try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).firstInstallTime; } catch (PackageManager.NameNotFoundException e) { return 0; } }

    /** Passwords, and what only makes sense on the day itself, are not remembered. */
    static boolean kept(String k) {
        return !(k.length() > 1 && k.charAt(0) == 'z' && Character.isUpperCase(k.charAt(1))) && !k.startsWith("fresh") && !k.startsWith("mail") && !k.startsWith("new") && !k.startsWith("update")
                && !k.startsWith("watchV") && !k.equals("watchWaiting") && !k.equals("on") && !k.equals("radioOn") && !k.equals("closeSaid") && !k.equals("goTs")
                && !k.toLowerCase(java.util.Locale.ROOT).contains("packs");      // the maps themselves are too big to keep
    }

    /** @return true if settings came back */
    static boolean open(Context c, long now, long install, String device) {
        SharedPreferences k = prefs(c, "keep");
        if (k.getLong("install", 0) == install) return false;             // the same Frostline as last time
        boolean back = false;
        long at = k.getLong("at", 0);
        if (at != 0 && now - at > MONTH_MS) {
            for (String f : FILES) prefs(c, f).edit().clear().commit();
            k.edit().clear().commit();
        } else if (at != 0) {
            for (String f : FILES) if (prefs(c, f).getAll().isEmpty()) back |= fill(k, f, prefs(c, f));
            // two radios with one number wouldn't hear each other: on another device I am somebody new
            if (!String.valueOf(device).equals(k.getString("device", ""))) for (String f : FILES) if (prefs(c, f).contains("id")) prefs(c, f).edit().remove("id").commit();
        }
        k.edit().putLong("install", install).putString("device", String.valueOf(device)).putLong("at", now).commit();
        return back;
    }

    private static boolean fill(SharedPreferences k, String f, SharedPreferences to) {
        SharedPreferences.Editor e = to.edit();
        boolean any = false;
        for (Map.Entry<String, ?> v : k.getAll().entrySet()) if (v.getKey().startsWith(f + "/")) { put(e, v.getKey().substring(f.length() + 1), v.getValue()); any = true; }
        if (any) e.commit();
        return any;
    }

    /** Writes only what is different, so that nothing is backed up for no reason. */
    static void save(Context c, long now) {
        SharedPreferences k = prefs(c, "keep");
        Map<String, ?> had = k.getAll();
        SharedPreferences.Editor e = k.edit();
        java.util.Set<String> gone = new java.util.HashSet<>();
        for (String x : had.keySet()) if (x.indexOf('/') > 0) gone.add(x);
        boolean other = now - k.getLong("at", 0) > HOUR_MS;
        for (String f : FILES) for (Map.Entry<String, ?> v : prefs(c, f).getAll().entrySet()) {
            if (!kept(v.getKey()) || v.getValue() == null) continue;
            String x = f + "/" + v.getKey();
            gone.remove(x);
            if (!v.getValue().equals(had.get(x))) { put(e, x, v.getValue()); other = true; }
        }
        for (String x : gone) { e.remove(x); other = true; }
        if (other) e.putLong("at", now).apply();
    }

    @SuppressWarnings("unchecked")
    private static void put(SharedPreferences.Editor e, String k, Object v) {
        if (v instanceof String) e.putString(k, (String) v);
        else if (v instanceof Integer) e.putInt(k, (Integer) v);
        else if (v instanceof Long) e.putLong(k, (Long) v);
        else if (v instanceof Boolean) e.putBoolean(k, (Boolean) v);
        else if (v instanceof Float) e.putFloat(k, (Float) v);
        else if (v instanceof Set) e.putStringSet(k, (Set<String>) v);
    }
}
