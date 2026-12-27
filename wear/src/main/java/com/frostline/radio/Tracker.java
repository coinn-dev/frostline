package com.frostline.radio;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Looper;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Slopes-style day tracking: GPS track + barometer for accurate vertical and run counting.
 * The barometer is a tiny low-power sensor; it is batched so the CPU stays asleep.
 */
@SuppressLint("MissingPermission")
final class Tracker implements LocationListener, SensorEventListener {

    interface Sink { void onFix(Location l); }

    private static final double RUN_DROP_M = 30;   // vertical change that starts a run / a lift ride
    private static final long NEW_DAY_MS = 6 * 3600_000L;

    private final Context ctx;
    private final Sink sink;
    private final LocationManager lm;
    private final SensorManager sm;
    private final Sensor baro;

    volatile boolean on;
    volatile Location fix;
    long startMs, lastFixMs;

    // the track
    int n;
    double[] lat = new double[4096], lon = new double[4096];
    float[] ele = new float[4096];
    long[] time = new long[4096];

    // stats
    double distM, vertM;
    float maxKmh, kmh;
    int runs;
    boolean onLift;

    private double ema = Double.NaN, prevAlt, peak, trough;
    private boolean down;
    private float baroAlt = Float.NaN;
    private double baroOffset = Double.NaN;
    private Location lastPt;

    // GPS is the hungriest part of a day out. It runs at full rate only while riding: on lifts, in queues and at lunch
    // it slows right down, and the barometer (almost free) notices the next descent.
    private static final int SLOW_MS = 12_000, LIFT_MS = 25_000, LUNCH_MS = 60_000;
    private static final long STILL_MS = 60_000, LONG_MS = 300_000;
    private int base = 3000;
    int rateMs;
    private boolean watched;                          // somebody is looking at the map: no batching
    private long movedAt;
    private double slowTop = Double.NaN;

    Tracker(Context c, Sink sink) {
        ctx = c;
        this.sink = sink;
        lm = c.getSystemService(LocationManager.class);
        sm = c.getSystemService(SensorManager.class);
        baro = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_PRESSURE);
    }

    void start(int intervalMs) {
        if (on) return;
        long now = System.currentTimeMillis();
        if (lastFixMs == 0 || now - lastFixMs > NEW_DAY_MS) reset();
        on = true;
        base = intervalMs;
        movedAt = android.os.SystemClock.elapsedRealtime();
        slowTop = Double.NaN;
        if (!ask(intervalMs)) { on = false; return; }
        if (baro != null) sm.registerListener(this, baro, 1_000_000, 10_000_000);
    }

    private boolean ask(int ms) {
        rateMs = ms;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {        // unwatched fixes may arrive in groups, so the watch sleeps in between
                android.location.LocationRequest q = new android.location.LocationRequest.Builder(ms).setMinUpdateIntervalMillis(ms * 2 / 3)
                        .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY).setMaxUpdateDelayMillis(watched ? 0 : Math.max(45_000, ms)).build();
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, q, ctx.getMainExecutor(), this);
            } else lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, ms, 0f, this, Looper.getMainLooper());
            return true;
        } catch (SecurityException | IllegalArgumentException e) { return false; }
    }

    void watch(boolean w) {
        if (watched == w) return;
        watched = w;
        if (on) { int was = rateMs; pace(); if (rateMs == was) ask(rateMs); }
    }

    private void pace() {
        if (!on) return;
        long now = android.os.SystemClock.elapsedRealtime();
        boolean slow = rateMs > base, rest = onLift || now - movedAt > STILL_MS;
        if (slow && !Double.isNaN(ema)) {
            slowTop = Double.isNaN(slowTop) ? ema : Math.max(slowTop, ema);
            if (ema < slowTop - 5) { rest = false; onLift = false; movedAt = now; }        // going down: ride
        }
        // nobody looking: a lift is a straight line, and lunch is a dot
        int want = !rest ? base : Math.max(base, watched || baro == null ? SLOW_MS : now - movedAt > LONG_MS ? LUNCH_MS : onLift ? LIFT_MS : SLOW_MS);
        if (want == rateMs) return;
        slowTop = Double.NaN;
        ask(want);
    }

    void stop() {
        if (!on) return;
        on = false;
        lm.removeUpdates(this);
        if (baro != null) sm.unregisterListener(this);
    }

    void reset() {
        n = 0; distM = 0; vertM = 0; maxKmh = 0; kmh = 0; runs = 0;
        ema = Double.NaN; down = false; onLift = false; lastPt = null;
        startMs = System.currentTimeMillis();
    }

    long elapsedMs() { return startMs == 0 ? 0 : System.currentTimeMillis() - startMs; }

    double altitude() {
        if (!Float.isNaN(baroAlt) && !Double.isNaN(baroOffset)) return baroAlt + baroOffset;
        Location f = fix;
        return f != null && f.hasAltitude() ? f.getAltitude() : Double.NaN;
    }

    @Override public void onLocationChanged(java.util.List<Location> ls) {        // a group of fixes: count all, report the newest
        for (Location l : ls) take(l);
        if (sink != null && !ls.isEmpty()) sink.onFix(ls.get(ls.size() - 1));
    }

    @Override public void onLocationChanged(Location l) {
        take(l);
        if (sink != null) sink.onFix(l);
    }

    private void take(Location l) {
        fix = l;
        lastFixMs = System.currentTimeMillis();
        boolean good = !l.hasAccuracy() || l.getAccuracy() <= 25;
        kmh = l.hasSpeed() ? l.getSpeed() * 3.6f : 0;
        if (good && kmh < 130 && kmh > maxKmh && !onLift) maxKmh = kmh;
        if (good && l.hasAltitude()) {
            if (!Float.isNaN(baroAlt)) {
                double off = l.getAltitude() - baroAlt;
                baroOffset = Double.isNaN(baroOffset) ? off : baroOffset * 0.95 + off * 0.05;
            } else if (baro == null) {
                feedAlt(l.getAltitude());
            }
        }
        if (good) {
            if (lastPt == null) add(l);
            else {
                float d = lastPt.distanceTo(l);
                if (d >= 6) {
                    if (d < 400 && !onLift) distM += d;
                    add(l);
                }
            }
        }
        if (l.hasSpeed() ? l.getSpeed() > (onLift && baro == null ? 7f : 0.8f) : lastPt == l) {
            movedAt = android.os.SystemClock.elapsedRealtime();
            if (onLift && baro == null) onLift = false;
        }
        pace();
    }

    private void add(Location l) {
        if (n == lat.length) {
            if (n >= 40000) {            // ~1 day at 2 s: thin the oldest half
                int k = 0;
                for (int i = 0; i < n; i += 2, k++) { lat[k] = lat[i]; lon[k] = lon[i]; ele[k] = ele[i]; time[k] = time[i]; }
                n = k;
            } else {
                int cap = lat.length * 2;
                lat = Arrays.copyOf(lat, cap); lon = Arrays.copyOf(lon, cap);
                ele = Arrays.copyOf(ele, cap); time = Arrays.copyOf(time, cap);
            }
        }
        double a = altitude();
        lat[n] = l.getLatitude();
        lon[n] = l.getLongitude();
        ele[n] = (float) (Double.isNaN(a) ? 0 : a);
        time[n] = l.getTime();
        n++;
        lastPt = l;
    }

    @Override public void onSensorChanged(SensorEvent e) {
        baroAlt = SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, e.values[0]);
        feedAlt(baroAlt);
        pace();
    }

    @Override public void onAccuracyChanged(Sensor s, int a) { }

    /** Hysteresis run detector: a 30 m drop from a high point starts a run, a 30 m climb ends it. */
    private void feedAlt(double a) {
        if (Double.isNaN(ema)) { ema = prevAlt = peak = trough = a; return; }
        ema = ema * 0.7 + a * 0.3;
        double d = ema - prevAlt;
        prevAlt = ema;
        if (down && d < 0) vertM += -d;
        if (!down) {
            peak = Math.max(peak, ema);
            if (ema < peak - RUN_DROP_M) { down = true; onLift = false; runs++; trough = ema; vertM += peak - ema; }
        } else {
            trough = Math.min(trough, ema);
            if (ema > trough + RUN_DROP_M) { down = false; onLift = true; peak = ema; }
        }
    }

    /** The track as it is now, to write out on another thread. */
    Tracker copy() {
        Tracker t = new Tracker(ctx, null);
        t.n = n;
        t.lat = Arrays.copyOf(lat, n); t.lon = Arrays.copyOf(lon, n); t.ele = Arrays.copyOf(ele, n); t.time = Arrays.copyOf(time, n);
        return t;
    }

    private static void fixed(StringBuilder b, double v, int places) {
        if (v < 0) { b.append('-'); v = -v; }
        long m = 1;
        for (int i = 0; i < places; i++) m *= 10;
        long k = Math.round(v * m), f = k % m;
        b.append(k / m).append('.');
        for (long q = m / 10; q > 1 && f < q; q /= 10) b.append('0');
        b.append(f);
    }

    /** Writes today's track as GPX 1.1 (what Slopes imports). */
    File writeGpx(File dir, String rider, String sport) {
        if (n < 2) return null;
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date(time[0]));
        if (!dir.exists() && !dir.mkdirs()) return null;
        File f = new File(dir, "Frostline_" + stamp + ".gpx");
        prune(dir, 9);                                   // small watches: keep the newest 10 days only
        try (BufferedWriter w = new BufferedWriter(new FileWriter(f))) {
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            w.write("<gpx version=\"1.1\" creator=\"Frostline\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n");
            w.write("<metadata><name>" + xml(rider) + " " + stamp + "</name><time>" + iso.format(new Date(time[0])) + "</time></metadata>\n");
            w.write("<trk><name>Frostline " + xml(sport) + "</name><type>" + (sport.startsWith("Ski") ? "skiing" : "snowboarding") + "</type><trkseg>\n");
            StringBuilder b = new StringBuilder(160);
            for (int i = 0; i < n; i++) {
                b.setLength(0);
                b.append("<trkpt lat=\"");
                fixed(b, lat[i], 7);
                b.append("\" lon=\"");
                fixed(b, lon[i], 7);
                b.append("\"><ele>");
                fixed(b, ele[i], 1);
                b.append("</ele><time>").append(iso.format(new Date(time[i]))).append("</time></trkpt>\n");
                w.append(b);
            }
            w.write("</trkseg></trk>\n</gpx>\n");
        } catch (IOException e) {
            return null;
        }
        return f;
    }

    private static void prune(File dir, int keep) {
        File[] fs = dir.listFiles((d, n) -> n.endsWith(".gpx"));
        if (fs == null || fs.length <= keep) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (int i = keep; i < fs.length; i++) //noinspection ResultOfMethodCallIgnored
            fs[i].delete();
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
