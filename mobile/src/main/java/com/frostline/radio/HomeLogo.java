package com.frostline.radio;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.widget.RemoteViews;

/** A widget that looks like the app's icon, but alive: your colours, and whether the radio is on and who is in range. */
public class HomeLogo extends AppWidgetProvider {
    private static String last;

    static int app(Context c) { return Look.key(Look.id(Look.base(Store.ground(c)), false)); }        // the logo's ground is always dark
    static int dot(Context c) { return Store.COLORS[Math.floorMod(Store.color(c), Store.COLORS.length)]; }
    static Logo logo(Context c, int px) { return new Logo(app(c), dot(c), PhoneRadio.on != null, px); }

    /** Cut to the same shape as this phone's other icons. */
    static Bitmap picture(Context c, int px) {
        Path mask = null;
        try { mask = new AdaptiveIconDrawable(new ColorDrawable(0), new ColorDrawable(0)).getIconMask(); } catch (RuntimeException ignored) { }
        return Logo.bitmap(px, app(c), dot(c), PhoneRadio.on != null, mask == null || mask.isEmpty() ? null : mask);
    }

    static String label() {
        PhoneRadio r = PhoneRadio.on;
        if (r == null) return "Frostline";
        int n = r.inRange();
        return r.isBooster() ? "Booster" : n == 0 ? "Looking" : n + " in range";
    }

    /** Something may have changed. Any thread. */
    static synchronized void refresh(Context c) {
        String now = app(c) + " " + dot(c) + " " + (PhoneRadio.on != null) + " " + label();
        if (now.equals(last)) return;
        last = now;
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        int[] ids = m.getAppWidgetIds(new ComponentName(c, HomeLogo.class));
        if (ids != null && ids.length > 0) m.updateAppWidget(ids, view(c));
    }

    static RemoteViews view(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.home_logo);
        String l = label();
        v.setImageViewBitmap(R.id.home_logo, picture(c, 192));
        v.setTextViewText(R.id.home_label, l);
        v.setContentDescription(R.id.home_logo, PhoneRadio.on == null ? "Frostline, radio off" : "Frostline, radio on, " + l);
        v.setOnClickPendingIntent(R.id.home_all, PendingIntent.getActivity(c, 31, new Intent(c, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        return v;
    }

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) { m.updateAppWidget(ids, view(c)); }

    /** Asks the home screen to take it. false: this one has to be added by hand. */
    static boolean add(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        return m != null && m.isRequestPinAppWidgetSupported() && m.requestPinAppWidget(new ComponentName(c, HomeLogo.class), null, null);
    }
}
