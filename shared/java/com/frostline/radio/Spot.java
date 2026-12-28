package com.frostline.radio;

import android.annotation.SuppressLint;
import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;

import java.util.function.Consumer;

/**
 * Where am I at this very moment? Every source the device has is asked at once: GPS is exact but slow indoors, Wi-Fi and
 * mobile towers answer there. The first good position wins. After a while the best one so far does.
 */
@SuppressLint("MissingPermission")
final class Spot implements LocationListener {
    static final long PATIENCE_MS = 20_000, SOON_MS = 6_000;
    private static final float GOOD_M = 25, FAIR_M = 60, WORST_M = 150;
    private static final long FRESH_MS = 5_000;

    private final LocationManager lm;
    private final Handler h;
    private Consumer<Location> done;
    private Location best;
    private boolean fairWillDo;

    /** known: the newest position I have, or null. done gets a position, or null if none can be had. Both on the handler's thread. */
    static Spot find(Context c, Handler h, Location known, Consumer<Location> done) {
        Spot s = new Spot(c, h, done);
        if (known != null && age(known) <= FRESH_MS && accuracy(known) <= GOOD_M) { s.end(known); return s; }
        s.look();
        return s;
    }

    private Spot(Context c, Handler h, Consumer<Location> done) { lm = c.getSystemService(LocationManager.class); this.h = h; this.done = done; }

    private void look() {
        int asked = 0;
        for (String p : new String[]{LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER})
            try { if (lm.getAllProviders().contains(p) && lm.isProviderEnabled(p)) { lm.requestLocationUpdates(p, 1_000, 0f, this, h.getLooper()); asked++; } }
            catch (SecurityException | IllegalArgumentException ignored) { }
        if (asked == 0) { h.post(() -> end(null)); return; }
        h.postDelayed(soon, SOON_MS);
        h.postDelayed(late, PATIENCE_MS);
    }

    private final Runnable soon = () -> { fairWillDo = true; if (best != null && accuracy(best) <= FAIR_M) end(best); }, late = () -> end(best);

    @Override public void onLocationChanged(Location l) {
        if (done == null || age(l) > FRESH_MS || accuracy(l) > WORST_M) return;      // Android likes to start with an old one
        if (best == null || accuracy(l) <= accuracy(best) || age(best) > FRESH_MS) best = l;
        if (accuracy(best) <= (fairWillDo ? FAIR_M : GOOD_M)) end(best);
    }
    @Override public void onStatusChanged(String p, int s, Bundle b) { }
    @Override public void onProviderEnabled(String p) { }
    @Override public void onProviderDisabled(String p) { }

    /** The radio goes off, or somebody changed their mind. */
    void stop() { done = null; h.removeCallbacks(soon); h.removeCallbacks(late); lm.removeUpdates(this); }

    private void end(Location l) {
        Consumer<Location> d = done;
        if (d == null) return;
        stop();
        d.accept(l);
    }

    static float accuracy(Location l) { return l.hasAccuracy() ? l.getAccuracy() : 20; }
    static long age(Location l) { return SystemClock.elapsedRealtime() - l.getElapsedRealtimeNanos() / 1_000_000; }
    /** For a position that isn't exact: ", within about 80 m". */
    static String rough(Location l) { return accuracy(l) <= 40 ? "" : ", within about " + Math.round(accuracy(l) / 10) * 10 + " m"; }
}
