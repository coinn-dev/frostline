package com.frostline.radio;

import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.SystemClock;

import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Directions on the watch, the last-lift warning, and what the phone sets for both. Main thread. */
final class Trail implements Nav.Host {
    static final String[] HARDEST = {"Green", "Blue", "Black"};
    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "way"));
    private static Guide guide;
    private static int guideOf = -1;

    private final RadioService s;
    private final Handler h;
    final Nav nav;
    private String shown = "";
    private boolean gps;
    private int gpsMs;

    Trail(RadioService s, Handler h) { this.s = s; this.h = h; nav = new Nav(this, worker, h::post); }

    // ---- the map

    /** Built once for each map. Not on the main thread. */
    private static synchronized Guide of() {
        if (PisteData.lines.isEmpty()) return null;
        int v = PisteData.version;
        if (guide != null && guideOf == v) return guide;
        short[] e = PisteData.elev;
        int w = PisteData.gw, k = PisteData.gh;
        double a0 = PisteData.gLat0, o0 = PisteData.gLon0, a1 = PisteData.gLat1, o1 = PisteData.gLon1;
        Guide g = new Guide(PisteData.cLat, PisteData.cLon, (la, lo) -> {
            if (e == null) return 0;
            double r = Math.max(0, Math.min(k - 1.001, (la - a0) / (a1 - a0) * (k - 1))), q = Math.max(0, Math.min(w - 1.001, (lo - o0) / (o1 - o0) * (w - 1)));
            int i = (int) r, j = (int) q;
            double f = r - i, t = q - j;
            return (float) ((e[i * w + j] * (1 - t) + e[i * w + j + 1] * t) * (1 - f) + (e[(i + 1) * w + j] * (1 - t) + e[(i + 1) * w + j + 1] * t) * f);
        });
        for (PisteData.Line l : PisteData.lines) g.add(l.kind, l.diff, l.name, l.ll);
        guide = g.ready();
        guideOf = v;
        return guide;
    }

    @Override public Guide guide() {
        Location l = s.myFix();
        if (l != null && !PisteData.near(l.getLatitude(), l.getLongitude())) PisteData.loadBest(s, l.getLatitude(), l.getLongitude());
        return of();
    }
    @Override public int limit() { return Prefs.get(s, Prefs.HARDEST) + 1; }
    @Override public double[] friend(int id) { RadioService.Friend f = s.friendById(id); return f == null || Double.isNaN(f.lat) ? null : new double[]{f.lat, f.lon}; }

    @Override public void say(String title, String text, int turn) {
        s.feel(turn < 0 ? new long[]{0, 90, 110, 90} : turn > 0 ? new long[]{0, 420} : new long[]{0, 180});       // left: two short. Right: one long
        s.tellWay(title, text);
    }

    @Override public void changed() {
        String t = nav.title() + nav.far();
        if (nav.active() != gps || gps && gpsMs != every()) locate();
        if (t.equals(shown)) return;                          // a new distance to show, not every fix
        shown = t;
        s.changed();
    }

    // ---- positions

    private final LocationListener own = this::mine;
    private void mine(Location l) { s.guided(l); fix(l); }

    /** On a lift there is nothing to say until the top comes near. */
    private int every() {
        Guide.Follow f = nav.follow();
        return f != null && f.now().kind == Guide.LIFT && f.toNext > 250 && !RadioService.mapOpen() ? 12_000 : 3_000;
    }

    /** A day being recorded brings its own positions. Otherwise GPS runs only while directions are on. */
    void locate() {
        LocationManager lm = s.getSystemService(LocationManager.class);
        boolean want = nav.active();
        s.tracker.watch(want || RadioService.mapOpen());
        gps = want;
        gpsMs = every();
        lm.removeUpdates(own);
        if (!want || s.tracker.on) return;
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsMs, 0f, own, h.getLooper()); } catch (SecurityException | IllegalArgumentException ignored) { }
    }

    void fix(Location l) {
        nav.moved(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : 15, l.hasSpeed() ? l.getSpeed() : 0, SystemClock.elapsedRealtime());
        int today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if (Prefs.sp(s).getInt("startDay", -1) != today && (!l.hasAccuracy() || l.getAccuracy() < 40) && PisteData.near(l.getLatitude(), l.getLongitude()))
            Prefs.sp(s).edit().putInt("startDay", today).putFloat("startLat", (float) l.getLatitude()).putFloat("startLon", (float) l.getLongitude()).apply();
    }

    void go(String to, double lat, double lon, int friend) {
        Location l = s.myFix();
        if (l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 120_000_000_000L) nav.moved(l.getLatitude(), l.getLongitude(), 15, 0, SystemClock.elapsedRealtime());
        if (friend != 0) s.askPosition(friend);
        s.startFg();
        nav.go(to, lat, lon, friend);
        locate();
    }
    void stop() { nav.stop(); locate(); s.clearWay(); }

    // ---- the lifts close

    private boolean asked;

    /** Within two and a quarter hours of closing time, and not warned yet. */
    boolean closing() {
        int close = Prefs.get(s, Prefs.CLOSE);
        if (close == 0) return false;
        Calendar c = Calendar.getInstance();
        int left = close - c.get(Calendar.HOUR_OF_DAY) * 60 - c.get(Calendar.MINUTE);
        return left > 0 && left <= 135;
    }

    /** Once a minute or two. */
    void clock() {
        int close = Prefs.get(s, Prefs.CLOSE);
        if (close == 0) return;
        Calendar c = Calendar.getInstance();
        int now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE), today = c.get(Calendar.DAY_OF_YEAR), left = close - now;
        if (left <= 0 || left > 120) { asked = false; return; }
        int kept = Prefs.sp(s).getInt("closeSaid", 0), said = kept >> 2 == today ? kept & 3 : 0;
        if (said >= 2) return;
        if (!asked) { asked = true; s.live(40_000); return; }              // where am I? The answer is there next time
        asked = false;
        Location l = s.myFix();
        boolean here = l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 300_000_000_000L, home = Prefs.sp(s).getInt("startDay", -1) == today;
        float hLat = Prefs.sp(s).getFloat("startLat", 0), hLon = Prefs.sp(s).getFloat("startLon", 0);
        worker.execute(() -> {
            Guide.Route back = null;
            if (here && home) try { Guide g = guide(); back = g == null ? null : g.find(l.getLatitude(), l.getLongitude(), hLat, hLon, "", 3); } catch (RuntimeException | OutOfMemoryError ignored) { }
            Guide.Route b = back;
            int which = LastLift.due(close, now, b == null ? 0 : Math.round(b.seconds / 60), said);
            if (which == 0) return;
            h.post(() -> {
                Prefs.sp(s).edit().putInt("closeSaid", today << 2 | said | (which == 2 ? 3 : 1)).apply();
                s.feel(which == 2 ? new long[]{0, 500, 200, 500} : new long[]{0, 400});
                s.tellWay(LastLift.title(which, close, now), LastLift.text(which, close, now, b));
            });
        });
    }

    // ---- the phone

    static void setClose(Context c, int min) {
        long ts = System.currentTimeMillis();
        Prefs.sp(c).edit().putInt(Prefs.CLOSE, min).putLong("closeTs", ts).remove("closeSaid").apply();
        try {
            PutDataMapRequest r = PutDataMapRequest.create("/close");
            r.getDataMap().putInt("min", min);
            r.getDataMap().putLong("ts", ts);
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }
    }
    static void applyClose(Context c, DataMap m) {
        if (m.getLong("ts") <= Prefs.sp(c).getLong("closeTs", 0)) return;
        Prefs.sp(c).edit().putInt(Prefs.CLOSE, m.getInt("min")).putLong("closeTs", m.getLong("ts")).remove("closeSaid").apply();
    }

    /** A place picked on the phone. If the radio is off, it waits behind a notification. */
    static void fromPhone(Context c, DataMap m) {
        long ts = m.getLong("ts");
        if (ts <= Prefs.sp(c).getLong("goTs", 0) || System.currentTimeMillis() - ts > 30 * 60_000L) return;
        Prefs.sp(c).edit().putLong("goTs", ts).putInt(Prefs.HARDEST, Math.max(0, Math.min(2, m.getInt("hardest", 1)))).apply();
        String to = m.getString("to", "");
        double la = m.getDouble("lat"), lo = m.getDouble("lon");
        new Handler(android.os.Looper.getMainLooper()).post(() -> {
            RadioService s = RadioService.get();
            if (s != null) { s.trail.go(to, la, lo, 0); return; }
            android.app.NotificationManager nm = c.getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(new android.app.NotificationChannel("way", "Directions", android.app.NotificationManager.IMPORTANCE_DEFAULT));
            nm.notify(14, new android.app.Notification.Builder(c, "way").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle("Directions to " + to).setContentText("Tap to start")
                    .setContentIntent(android.app.PendingIntent.getActivity(c, 14, new Intent(c, MapActivity.class).putExtra("to", to).putExtra("lat", la).putExtra("lon", lo),
                            android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT)).setAutoCancel(true).build());
        });
    }
}
