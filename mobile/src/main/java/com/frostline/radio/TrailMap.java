package com.frostline.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The mountain on the phone: runs, lifts, forest and shaded slopes, with you, your friends and the meeting point on it.
 * Works without signal, from the same map files the watch uses. Everything that stands still is painted on another thread
 * into one picture; dragging and pinching only move that picture until the next one is ready.
 */
@SuppressLint("ViewConstructor")
final class TrailMap extends View {
    private static final int RUN = 0, LIFT = 1, WOOD = 2, WATER = 3, STREAM = 4, ROAD = 5, AREA = 6, PEAK = 7, HOUSE = 8;
    private static final double KY = 110_540;

    static final class Pack { String file, name; double lat, lon; Atlas.Resort atlas; }
    private static final class Thing { int kind, diff; String name; float[] m; float x0, y0, x1, y1, len; }
    private static final class World {
        Pack pack; boolean light; double lat, lon, kx; List<Thing> things = new ArrayList<>(), named = new ArrayList<>();
        Bitmap shade; float gx0, gy0, gx1, gy1; float[] fine, bold;            // contour lines, metres
        float[] e; int gw, gh; Guide guide;                                     // heights, north first
        float x(double lo) { return (float) ((lo - lon) * kx); }
        float y(double la) { return (float) ((lat - la) * KY); }               // down is south, like the screen
    }
    private static final class Shot { Bitmap b; float x, y, mpp; World w; }

    private static volatile World world;                    // stays loaded between visits to the tab
    private static final ExecutorService painter = Executors.newSingleThreadExecutor(r -> new Thread(r, "map"));

    private final PhoneActivity a;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Path path = new Path();
    private final Matrix mx = new Matrix();
    private final float dp;
    private float x, y, mpp = 8;                            // middle of the view in metres, metres per pixel
    private boolean placed, follow;
    private volatile Shot shot;
    private volatile int wanted;
    private Location here;
    private float heading = Float.NaN;
    Runnable changed;

    TrailMap(PhoneActivity a) {
        super(a);
        this.a = a;
        dp = getResources().getDisplayMetrics().density;
        setContentDescription("Trail map");
    }

    // ------------------------------------------------------------ map files

    static List<Pack> packs(Context c) {
        List<Pack> l = new ArrayList<>();
        HashSet<String> have = new HashSet<>();
        File[] mine = new File(c.getFilesDir(), "packs").listFiles((d, n) -> n.endsWith(".flp"));
        if (mine != null) for (File f : mine) try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 512))) {
            if (in.readInt() != MapPackBuilder.MAGIC) continue;
            Pack k = new Pack();
            k.file = f.getName(); k.name = in.readUTF(); k.lat = in.readDouble(); k.lon = in.readDouble();
            if (have.add(k.file)) l.add(k);
        } catch (IOException ignored) { }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("packs/index.txt"), StandardCharsets.UTF_8))) {
            for (String s; (s = r.readLine()) != null; ) {
                String[] q = s.split("\\|");
                if (q.length < 4 || !have.add(q[0])) continue;
                Pack k = new Pack();
                k.file = q[0]; k.name = q[1]; k.lat = Double.parseDouble(q[2]); k.lon = Double.parseDouble(q[3]);
                l.add(k);
            }
        } catch (IOException ignored) { }
        l.sort((m, n) -> m.name.compareToIgnoreCase(n.name));
        return l;
    }

    /** Opens the resort you are at, else the one you last looked at. */
    void open() {
        Location l = here = last();
        World w = world;
        String saved = Store.sp(a).getString("mapOpen", "hakuba-happo-one.flp");
        painter.execute(() -> {
            Pack pick = null;
            double best = 4_500;
            for (Pack k : packs(a)) {
                if (l != null) { double d = Geo.metres(l.getLatitude(), l.getLongitude(), k.lat, k.lon); if (d < best) { best = d; pick = k; } }
                if (pick == null && k.file.equals(saved)) pick = k;
            }
            if (l != null && best == 4_500) { Atlas.Resort r = Atlas.at(a, l.getLatitude(), l.getLongitude()); if (r != null) pick = pack(r); }
            if (pick == null) for (Atlas.Resort r : Atlas.all(a)) if (r.file().equals(saved)) pick = pack(r);
            if (pick == null || w != null && w.light == a.light() && w.pack.file.equals(pick.file)) { post(this::arrived); return; }
            load(pick);
        });
    }

    static Pack pack(Atlas.Resort r) { Pack k = new Pack(); k.file = r.file(); k.name = r.name; k.lat = r.lat; k.lon = r.lon; k.atlas = r; return k; }

    void open(Pack k) {
        Store.sp(a).edit().putString("mapOpen", k.file).apply();
        follow = false;
        painter.execute(() -> load(k));
    }

    private void load(Pack k) {
        World w = read(a, k, a.light());
        post(() -> { if (w != null) { world = w; placed = false; shot = null; } arrived(); });
    }

    private void arrived() { if (changed != null) changed.run(); fit(); invalidate(); }

    Location here() { return here != null ? here : last(); }

    /** The app changed between light and dark. */
    boolean stale() { World w = world; return w != null && w.light != a.light(); }

    static Pack current() { World w = world; return w == null ? null : w.pack; }
    static String name() { World w = world; return w == null ? "" : w.pack.name; }

    private static World read(Context c, Pack k, boolean light) {
        File mine = new File(new File(c.getFilesDir(), "packs"), k.file);
        try (InputStream raw = mine.exists() ? new FileInputStream(mine) : k.atlas != null ? Atlas.open(c, k.atlas) : c.getAssets().open("packs/" + k.file);
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 65_536))) {
            if (in.readInt() != MapPackBuilder.MAGIC) return null;
            World w = new World();
            w.pack = k;
            w.light = light;
            in.readUTF();
            w.lat = in.readDouble();
            w.lon = in.readDouble();
            w.kx = 111_320 * Math.cos(Math.toRadians(w.lat));
            in.readLong();
            for (int n = in.readInt(); n > 0; n--) {
                Thing t = new Thing();
                t.kind = in.readByte();
                t.diff = in.readByte();
                t.name = in.readUTF();
                t.m = new float[in.readInt()];
                t.x0 = t.y0 = 1e9f;
                t.x1 = t.y1 = -1e9f;
                for (int i = 0; i + 1 < t.m.length; i += 2) {
                    t.m[i + 1] = w.y(in.readFloat());
                    t.m[i] = w.x(in.readFloat());
                    t.x0 = Math.min(t.x0, t.m[i]); t.x1 = Math.max(t.x1, t.m[i]);
                    t.y0 = Math.min(t.y0, t.m[i + 1]); t.y1 = Math.max(t.y1, t.m[i + 1]);
                    if (i > 0) t.len += Math.hypot(t.m[i] - t.m[i - 2], t.m[i + 1] - t.m[i - 1]);
                }
                w.things.add(t);
                if (t.kind <= LIFT && !t.name.isEmpty()) w.named.add(t);
            }
            w.named.sort((q, r) -> Float.compare(r.len, q.len));
            int gw = in.readInt(), gh = in.readInt();
            double a0 = in.readDouble(), o0 = in.readDouble(), a1 = in.readDouble(), o1 = in.readDouble();
            w.gx0 = w.x(o0); w.gx1 = w.x(o1); w.gy0 = w.y(a1); w.gy1 = w.y(a0);
            float[] e = new float[gw * gh];                              // north first
            for (int r = gh - 1; r >= 0; r--) for (int q = 0; q < gw; q++) e[r * gw + q] = in.readShort();
            int n = in.readInt();
            float[] fine = new float[n * 4], bold = new float[n * 4];
            int f = 0, b = 0;
            for (int i = 0; i < n; i++) {
                boolean hundred = in.readShort() % 100 == 0;
                float la0 = in.readFloat(), lo0 = in.readFloat(), la1 = in.readFloat(), lo1 = in.readFloat();
                float[] d = hundred ? bold : fine;
                int o = hundred ? b : f;
                d[o] = w.x(lo0); d[o + 1] = w.y(la0); d[o + 2] = w.x(lo1); d[o + 3] = w.y(la1);
                if (hundred) b += 4; else f += 4;
            }
            if (n == 0) {
                short[] g = new short[gw * gh];
                for (int i = 0; i < g.length; i++) g[i] = (short) e[(gh - 1 - i / gw) * gw + i % gw];
                Atlas.Contours t = Atlas.contours(g, gw, gh, a0, o0, a1, o1);
                fine = new float[t.at.length]; bold = new float[t.at.length];
                for (int i = 0; i < t.level.length; i++) {
                    boolean hundred = t.level[i] % 100 == 0;
                    float[] d = hundred ? bold : fine;
                    int o = hundred ? b : f;
                    for (int j = 0; j < 4; j += 2) { d[o + j] = w.x(t.at[4 * i + j + 1]); d[o + j + 1] = w.y(t.at[4 * i + j]); }
                    if (hundred) b += 4; else f += 4;
                }
            }
            w.fine = java.util.Arrays.copyOf(fine, f);
            w.bold = java.util.Arrays.copyOf(bold, b);
            w.e = e; w.gw = gw; w.gh = gh;
            w.shade = shade(e, gw, gh, (w.gx1 - w.gx0) / (gw - 1), light);
            return w;
        } catch (IOException | RuntimeException | OutOfMemoryError x) { return null; }
    }

    /** Snow in low sun: slopes facing north-west bright, the others blue-grey, valleys a little darker. */
    private static Bitmap shade(float[] e, int gw, int gh, float cell, boolean light) {
        int up = 6, W = (gw - 1) * up, H = (gh - 1) * up;
        float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
        for (float v : e) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        float[] s = new float[e.length];
        for (int r = 0; r < gh; r++) for (int q = 0; q < gw; q++) {
            int l = Math.max(0, q - 1), i = Math.min(gw - 1, q + 1), t = Math.max(0, r - 1), b = Math.min(gh - 1, r + 1);
            double dx = (e[r * gw + i] - e[r * gw + l]) / ((i - l) * cell), dy = (e[b * gw + q] - e[t * gw + q]) / ((b - t) * cell);
            double z = 1 / Math.sqrt(dx * dx + dy * dy + 1);
            s[r * gw + q] = (float) ((0.5 * dx + 0.5 * dy + 0.707) * z);            // sun in the north-west, half way up
        }
        int dark = light ? 0xFF9FB0C4 : 0xFF0B1016, mid = light ? 0xFFE4EAF0 : 0xFF27313C, bright = light ? 0xFFFFFFFF : 0xFF5D6C7C;
        int[] px = new int[W * H];
        for (int Y = 0; Y < H; Y++) for (int X = 0; X < W; X++) {
            float fy = Y / (float) up, fx = X / (float) up;
            int r = (int) fy, q = (int) fx, k = r * gw + q;
            fy -= r; fx -= q;
            float v = (s[k] * (1 - fx) + s[k + 1] * fx) * (1 - fy) + (s[k + gw] * (1 - fx) + s[k + gw + 1] * fx) * fy;
            float h = ((e[k] * (1 - fx) + e[k + 1] * fx) * (1 - fy) + (e[k + gw] * (1 - fx) + e[k + gw + 1] * fx) * fy - lo) / Math.max(1, hi - lo);
            v = (v - 0.707f) * 1.5f + (h - 0.5f) * 0.35f;
            px[Y * W + X] = v < 0 ? Look.mix(mid, dark, Math.min(1, -v * 1.6f)) : Look.mix(mid, bright, Math.min(1, v * 1.8f));
        }
        return Bitmap.createBitmap(px, W, H, Bitmap.Config.RGB_565);
    }

    // ------------------------------------------------------------ the way there

    /** The open map, ready to search. Made the first time somebody asks. Not on the main thread. */
    static Guide guide() {
        World w = world;
        if (w == null) return null;
        synchronized (w) {
            if (w.guide != null) return w.guide;
            Guide g = new Guide(w.lat, w.lon, (la, lo) -> high(w, w.x(lo), w.y(la)));
            for (Thing t : w.things) {
                if (t.kind != RUN && t.kind != LIFT && t.kind != AREA) continue;
                double[] ll = new double[t.m.length];
                for (int i = 0; i + 1 < ll.length; i += 2) { ll[i] = w.lat - t.m[i + 1] / KY; ll[i + 1] = w.lon + t.m[i] / w.kx; }
                g.add(t.kind, t.diff, t.name, ll);
            }
            return w.guide = g.ready();
        }
    }
    private static float high(World w, float x, float y) {
        float q = Math.max(0, Math.min(w.gw - 1.001f, (x - w.gx0) / (w.gx1 - w.gx0) * (w.gw - 1))), r = Math.max(0, Math.min(w.gh - 1.001f, (y - w.gy0) / (w.gy1 - w.gy0) * (w.gh - 1)));
        int i = (int) r * w.gw + (int) q;
        q -= (int) q; r -= (int) r;
        return (w.e[i] * (1 - q) + w.e[i + 1] * q) * (1 - r) + (w.e[i + w.gw] * (1 - q) + w.e[i + w.gw + 1] * q) * r;
    }
    static boolean covers(double la, double lo) { World w = world; if (w == null) return false; float x = w.x(lo), y = w.y(la); return x > w.gx0 && x < w.gx1 && y > w.gy0 && y < w.gy1; }

    static final class Place { String name; double lat, lon; int friend; boolean lift; }
    interface Tapped { void on(Place p); }
    Tapped tapped;

    /** Lifts by their lower end, or runs by their top, by name. */
    static List<Place> places(boolean lifts) {
        World w = world;
        List<Place> l = new ArrayList<>();
        HashSet<String> said = new HashSet<>();
        if (w != null) for (Thing t : w.named) if ((t.kind == LIFT) == lifts && said.add(t.name)) l.add(place(w, t));
        l.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return l;
    }
    private static Place place(World w, Thing t) {
        int z = t.m.length - 2;
        boolean first = high(w, t.m[0], t.m[1]) < high(w, t.m[z], t.m[z + 1]) == (t.kind == LIFT);
        Place p = new Place();
        p.name = t.name; p.lift = t.kind == LIFT;
        p.lat = w.lat - t.m[first ? 1 : z + 1] / KY; p.lon = w.lon + t.m[first ? 0 : z] / w.kx;
        return p;
    }

    /** What is under the finger: a friend, the meeting point, a lift or a run. */
    private void tap(float px, float py) {
        World w = world;
        if (w == null || tapped == null) return;
        float wx = x + (px - getWidth() / 2f) * mpp, wy = y + (py - getHeight() / 2f) * mpp, best = 26 * dp * mpp;
        Place p = null;
        PhoneRadio s = PhoneRadio.on;
        if (s != null) {
            for (PhoneRadio.Friend f : s.friends()) {
                float d = Double.isNaN(f.lat) ? 1e9f : (float) Math.hypot(w.x(f.lon) - wx, w.y(f.lat) - wy);
                if (d < best) { best = d; p = new Place(); p.name = f.name; p.lat = f.lat; p.lon = f.lon; p.friend = f.id; }
            }
            Note m = s.meetPoint();
            if (m != null && Math.hypot(w.x(m.lon) - wx, w.y(m.lat) - wy) < best) { p = new Place(); p.name = m.name.isEmpty() ? "Meeting point" : m.name; p.lat = m.lat; p.lon = m.lon; }
        }
        if (p == null) {
            best = 20 * dp * mpp;
            Thing at = null;
            for (Thing t : w.named) {
                if (wx < t.x0 - best || wx > t.x1 + best || wy < t.y0 - best || wy > t.y1 + best) continue;
                float d = away(t.m, wx, wy);
                if (d < best) { best = d; at = t; }
            }
            if (at != null) p = place(w, at);
        }
        if (p != null) tapped.on(p);
    }

    /** The way ahead: a wide light line with your colour inside, unlike any run. Dashed where it is only a direction. */
    private void way(Canvas c, World w, int W, int H) {
        Nav n = PhoneNav.of(a).nav;
        if (!n.active()) return;
        Guide.Follow f = n.follow();
        float tx = W / 2f + (w.x(n.lon()) - x) / mpp, ty = H / 2f + (w.y(n.lat()) - y) / mpp;
        path.reset();
        if (f == null) {
            if (n.searching() || here == null) return;
            path.moveTo(W / 2f + (w.x(here.getLongitude()) - x) / mpp, H / 2f + (w.y(here.getLatitude()) - y) / mpp);
            path.lineTo(tx, ty);
        } else for (int i = f.step; i < f.r.steps.size(); i++) {
            float[] m = f.r.steps.get(i).m;
            for (int k = 0; k + 1 < m.length; k += 2) {
                float qx = W / 2f + (w.x(f.g.lon(m[k])) - x) / mpp, qy = H / 2f + (w.y(f.g.lat(m[k + 1])) - y) / mpp;
                if (k == 0 && i == f.step) path.moveTo(qx, qy); else path.lineTo(qx, qy);
            }
        }
        p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeCap(Paint.Cap.ROUND);
        if (f == null) p.setPathEffect(new android.graphics.DashPathEffect(new float[]{10 * dp, 12 * dp}, 0));
        int[] col = {0xFF05080B, 0xFFFFFFFF, a.ACCENT};
        float[] wide = {12, 9, 5};
        for (int i = f == null ? 1 : 0; i < 3; i++) { p.setColor(col[i]); p.setStrokeWidth(wide[i] * dp); c.drawPath(path, p); }
        p.setPathEffect(null);
        p.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 3; i++) { p.setColor(col[i]); c.drawCircle(tx, ty, (10 - 2.4f * i) * dp, p); }
    }

    // ------------------------------------------------------------ where is that?

    /** "On Skyline", "At Gondola Adam", or "" away from anything with a name. Uses the map that is open. */
    static String where(double la, double lo) {
        World w = world;
        if (w == null || Double.isNaN(la)) return "";
        float x = w.x(lo), y = w.y(la), best = 45;
        Thing at = null;
        for (Thing t : w.named) {
            if (x < t.x0 - best || x > t.x1 + best || y < t.y0 - best || y > t.y1 + best) continue;
            float d = away(t.m, x, y) + (t.kind == LIFT ? 12 : 0);              // beside both: more likely on the run
            if (d < best) { best = d; at = t; }
        }
        return at == null ? "" : (at.kind == LIFT ? "At " : "On ") + at.name;
    }

    private static float away(float[] m, float x, float y) {
        float best = 1e9f;
        for (int i = 0; i + 3 < m.length; i += 2) {
            float ax = m[i], ay = m[i + 1], dx = m[i + 2] - ax, dy = m[i + 3] - ay, l = dx * dx + dy * dy;
            float u = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / l));
            best = Math.min(best, (float) Math.hypot(ax + u * dx - x, ay + u * dy - y));
        }
        return best;
    }

    // ------------------------------------------------------------ moving about

    private void fit() {
        World w = world;
        if (w == null || getWidth() == 0 || placed) return;
        placed = true;
        if (here != null && onMap(w, here)) { me(); return; }
        resort();
    }

    private static boolean onMap(World w, Location l) { float x = w.x(l.getLongitude()), y = w.y(l.getLatitude()); return x > w.gx0 && x < w.gx1 && y > w.gy0 && y < w.gy1; }

    /** All the runs near the middle of the map. */
    void resort() {
        World w = world;
        if (w == null) return;
        follow = false;
        List<float[]> pts = new ArrayList<>();
        for (Thing t : w.things) if (t.kind <= LIFT) for (int i = 0; i + 1 < t.m.length; i += 2) if (Math.hypot(t.m[i], t.m[i + 1]) < 2_300) pts.add(new float[]{t.m[i], t.m[i + 1]});
        if (pts.size() < 10) { x = y = 0; mpp = 5_000f / Math.max(1, getWidth()); invalidate(); return; }
        float[] xs = new float[pts.size()], ys = new float[pts.size()];
        for (int i = 0; i < xs.length; i++) { xs[i] = pts.get(i)[0]; ys[i] = pts.get(i)[1]; }
        java.util.Arrays.sort(xs);
        java.util.Arrays.sort(ys);
        int n = xs.length, c = n * 4 / 100;
        x = (xs[c] + xs[n - 1 - c]) / 2;
        y = (ys[c] + ys[n - 1 - c]) / 2;
        mpp = Math.max(1.5f, 1.12f * Math.max((xs[n - 1 - c] - xs[c]) / getWidth(), (ys[n - 1 - c] - ys[c]) / getHeight()));
        invalidate();
    }

    /** @return false: no position, or not on this map */
    boolean me() {
        World w = world;
        if (w == null || here == null || !onMap(w, here)) return false;
        follow = true;
        x = w.x(here.getLongitude());
        y = w.y(here.getLatitude());
        mpp = Math.min(mpp, 1_400f / Math.max(1, getWidth()));
        invalidate();
        return true;
    }

    private final ScaleGestureDetector pinch = new ScaleGestureDetector(getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
        @Override public boolean onScale(ScaleGestureDetector d) { zoom(d.getScaleFactor(), d.getFocusX(), d.getFocusY()); return true; }
    });
    private final GestureDetector drag = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
        @Override public boolean onDown(MotionEvent e) { return true; }
        @Override public boolean onScroll(MotionEvent s, MotionEvent e, float dx, float dy) { follow = false; x += dx * mpp; y += dy * mpp; hold(); return true; }
        @Override public boolean onSingleTapConfirmed(MotionEvent e) { tap(e.getX(), e.getY()); return true; }
        @Override public boolean onDoubleTap(MotionEvent e) { zoom(2, e.getX(), e.getY()); return true; }
    });

    private void zoom(float k, float fx, float fy) {
        float old = mpp;
        mpp = Math.max(0.35f, Math.min(12_000f / Math.max(1, getWidth()), mpp / k));
        x += (fx - getWidth() / 2f) * (old - mpp);
        y += (fy - getHeight() / 2f) * (old - mpp);
        hold();
    }

    private void hold() {
        World w = world;
        if (w != null) { x = Math.max(w.gx0, Math.min(w.gx1, x)); y = Math.max(w.gy0, Math.min(w.gy1, y)); }
        invalidate();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        getParent().requestDisallowInterceptTouchEvent(true);
        pinch.onTouchEvent(e);
        drag.onTouchEvent(e);
        return true;
    }

    // ------------------------------------------------------------ position

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) { here = l; PhoneNav.of(a).fix(l); if (follow) me(); invalidate(); }
        @Override public void onStatusChanged(String q, int s, Bundle b) { }
        @Override public void onProviderEnabled(String q) { }
        @Override public void onProviderDisabled(String q) { }
    };
    private final SensorEventListener turn = new SensorEventListener() {
        private final float[] r = new float[9], v = new float[3];
        @Override public void onSensorChanged(SensorEvent e) {
            SensorManager.getRotationMatrixFromVector(r, e.values);
            float h = (float) Math.toDegrees(SensorManager.getOrientation(r, v)[0]);
            if (Float.isNaN(heading) || Math.abs(((h - heading) % 360 + 540) % 360 - 180) > 3) { heading = h; invalidate(); }
        }
        @Override public void onAccuracyChanged(Sensor s, int q) { }
    };
    private final Runnable every = new Runnable() { @Override public void run() { invalidate(); PhoneRadio r = PhoneRadio.on; if (r != null) r.looking(); postDelayed(this, 1_000); } };     // friends move

    private boolean allowed() { return a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }

    @SuppressLint("MissingPermission")
    private Location last() {
        if (!allowed()) return null;
        LocationManager lm = a.getSystemService(LocationManager.class);
        Location best = null;
        for (String q : lm.getProviders(true)) { Location l = lm.getLastKnownLocation(q); if (l != null && (best == null || l.getTime() > best.getTime())) best = l; }
        return best != null && System.currentTimeMillis() - best.getTime() < 30 * 60_000L ? best : null;
    }

    @SuppressLint("MissingPermission")
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (allowed()) try { a.getSystemService(LocationManager.class).requestLocationUpdates(LocationManager.GPS_PROVIDER, 2_000, 0, gps); } catch (RuntimeException ignored) { }
        SensorManager sm = a.getSystemService(SensorManager.class);
        Sensor s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (s != null) sm.registerListener(turn, s, 200_000);
        postDelayed(every, 1_000);
    }
    @Override protected void onDetachedFromWindow() { rest(); super.onDetachedFromWindow(); }

    /** The app left the screen, or another tab opened. */
    void rest() {
        removeCallbacks(every);
        a.getSystemService(LocationManager.class).removeUpdates(gps);
        a.getSystemService(SensorManager.class).unregisterListener(turn);
    }

    // ------------------------------------------------------------ drawing

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { fit(); }

    @Override protected void onDraw(Canvas c) {
        int W = getWidth(), H = getHeight();
        c.drawColor(a.light() ? 0xFFE4EAF0 : 0xFF1A222B);
        World w = world;
        if (w == null) { p.setStyle(Paint.Style.FILL); p.setColor(a.T2); p.setTextAlign(Paint.Align.CENTER); p.setTypeface(PhoneActivity.REG); p.setTextSize(15 * dp); c.drawText("Opening the map", W / 2f, H / 2f, p); return; }
        Shot s = shot;
        if (s != null && s.w == w) {
            float k = s.mpp / mpp;
            mx.setScale(k, k);
            mx.postTranslate(W / 2f + (s.x - x) / mpp - s.b.getWidth() / 2f * k, H / 2f + (s.y - y) / mpp - s.b.getHeight() / 2f * k);
            c.drawBitmap(s.b, mx, smooth);
        }
        boolean edge = s != null && (Math.abs(s.x - x) / mpp > W * 0.2f || Math.abs(s.y - y) / mpp > H * 0.2f);
        if (s == null || s.w != w || edge || Math.abs(s.mpp / mpp - 1) > 0.02f) paint(w, W, H);
        live(c, w, W, H);
        scale(c, H);
    }

    /** Another picture, a little larger than the view. A newer wish makes an older one stop early. */
    private void paint(World w, int W, int H) {
        int mine = ++wanted;
        float px = x, py = y, m = mpp;
        painter.execute(() -> {
            if (mine != wanted) return;
            try {
                Shot s = new Shot();
                s.b = Bitmap.createBitmap(Math.round(W * 1.5f), Math.round(H * 1.5f), Bitmap.Config.RGB_565);
                s.x = px; s.y = py; s.mpp = m; s.w = w;
                new Painter(new Canvas(s.b), w, s, dp, a.light(), mine).run();
                if (mine != wanted && shot != null && shot.w == w) return;
                post(() -> { shot = s; invalidate(); });
            } catch (OutOfMemoryError ignored) { }
        });
    }

    static int grade(int d) { return d == 1 ? 0xFF35B558 : d == 2 ? 0xFF2F80FF : d == 3 || d == 4 ? 0xFF000000 : d == 5 ? 0xFFFF9800 : 0xFF8C949C; }

    private final class Painter {
        final Canvas c; final World w; final Shot s; final float dp, W, H, l, t, r, b; final boolean light; final int mine;
        final Paint q = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path at = new Path();
        final List<RectF> taken = new ArrayList<>();

        Painter(Canvas c, World w, Shot s, float dp, boolean light, int mine) {
            this.c = c; this.w = w; this.s = s; this.dp = dp; this.light = light; this.mine = mine;
            W = s.b.getWidth(); H = s.b.getHeight();
            l = s.x - W / 2 * s.mpp; r = s.x + W / 2 * s.mpp; t = s.y - H / 2 * s.mpp; b = s.y + H / 2 * s.mpp;
        }
        float X(float v) { return (v - l) / s.mpp; }
        float Y(float v) { return (v - t) / s.mpp; }
        boolean in(Thing o) { return o.x1 > l && o.x0 < r && o.y1 > t && o.y0 < b; }

        void line(float[] m) { at.reset(); for (int i = 0; i + 1 < m.length; i += 2) if (i == 0) at.moveTo(X(m[0]), Y(m[1])); else at.lineTo(X(m[i]), Y(m[i + 1])); }
        void stroke(int col, float px) { q.setStyle(Paint.Style.STROKE); q.setColor(col); q.setStrokeWidth(px); c.drawPath(at, q); }
        void fill(int col) { q.setStyle(Paint.Style.FILL); q.setColor(col); c.drawPath(at, q); }

        void run() {
            q.setStrokeJoin(Paint.Join.ROUND);
            q.setStrokeCap(Paint.Cap.ROUND);
            c.drawColor(light ? 0xFFE4EAF0 : 0xFF1A222B);
            c.drawBitmap(w.shade, null, new RectF(X(w.gx0), Y(w.gy0), X(w.gx1), Y(w.gy1)), smooth);
            for (Thing o : w.things) if (o.kind == WOOD && in(o)) { line(o.m); at.close(); fill(light ? 0x5A4F8A5B : 0x6012301B); }
            for (Thing o : w.things) if (o.kind == WATER && in(o)) { line(o.m); at.close(); fill(light ? 0xFF8FC4EA : 0xFF1D4F74); }
            if (mine != wanted) return;
            if (s.mpp < 6) contours(w.fine, light ? 0x284A5A6A : 0x24C8D8E8, 0.7f * dp);
            contours(w.bold, light ? 0x554A5A6A : 0x3CC8D8E8, 1.1f * dp);
            for (Thing o : w.things) if (in(o)) {
                if (o.kind == STREAM && s.mpp < 7) { line(o.m); stroke(light ? 0xFF6FAEDB : 0xFF2E6C97, 1.2f * dp); }
                else if (o.kind == ROAD && s.mpp < (o.diff == 1 ? 20 : 5)) { line(o.m); float v = Math.max(o.diff == 1 ? 1.6f * dp : dp, (o.diff == 1 ? 8 : 5) / s.mpp); stroke(light ? 0xFFA9B1BA : 0xFF0A0D10, v + 1.6f * dp); stroke(light ? 0xFFFFFFFF : 0xFF6E6A62, v); }
                else if (o.kind == HOUSE && s.mpp < 3) { line(o.m); at.close(); fill(light ? 0xFF8A929B : 0xFF8B857B); }
                else if (o.kind == AREA) { line(o.m); at.close(); fill((grade(o.diff) & 0xFFFFFF) | 0x46000000); }
            }
            if (mine != wanted) return;
            float v = Math.max(2.6f * dp, Math.min(11 * dp, 18 / s.mpp));                  // a run is about 20 m wide
            for (int pass = 0; pass < 2; pass++) for (Thing o : w.things) if (o.kind == RUN && in(o)) {
                line(o.m);
                boolean black = o.diff == 3 || o.diff == 4;
                if (pass == 0) stroke(black && !light ? 0xFFDDE3E9 : light ? 0xFFFFFFFF : 0xFF05080B, v + (black && !light ? 1.6f : 2.4f) * dp);
                else { stroke(grade(o.diff), v); if (o.diff == 4) stroke(0xFFE5342B, v * 0.34f); }
            }
            if (s.mpp < 5) for (Thing o : w.things) if (o.kind == RUN && in(o)) arrows(o, v);
            for (Thing o : w.things) if (o.kind == LIFT && in(o)) lift(o);
            if (mine != wanted) return;
            for (Thing o : w.things) if (o.kind == PEAK && in(o) && s.mpp < 12) peak(o);
            HashSet<String> said = new HashSet<>();
            int most = s.mpp > 7 ? 8 : s.mpp > 4 ? 18 : 40;
            for (int kind = LIFT; kind >= RUN; kind--) for (Thing o : w.named) {
                if (taken.size() > most) break;
                if (o.kind == kind && in(o) && !said.contains(o.name) && along(o)) said.add(o.name);
            }
        }

        void contours(float[] m, int col, float px) {
            q.setStyle(Paint.Style.STROKE); q.setColor(col); q.setStrokeWidth(px);
            float[] o = new float[m.length];
            int n = 0;
            for (int i = 0; i + 3 < m.length; i += 4) {
                if (Math.max(m[i], m[i + 2]) < l || Math.min(m[i], m[i + 2]) > r || Math.max(m[i + 1], m[i + 3]) < t || Math.min(m[i + 1], m[i + 3]) > b) continue;
                o[n++] = X(m[i]); o[n++] = Y(m[i + 1]); o[n++] = X(m[i + 2]); o[n++] = Y(m[i + 3]);
            }
            if (n > 0) c.drawLines(o, 0, n, q);
        }

        void lift(Thing o) {
            line(o.m);
            float v = (o.diff == 2 ? 2.4f : 1.7f) * dp;
            stroke(light ? 0xFFFFFFFF : 0xFF05080B, v + 2.4f * dp);
            stroke(light ? 0xFF1B2127 : 0xFFF3F6F8, v);
            for (int i = 0; i < 2; i++) {
                float x = X(o.m[i == 0 ? 0 : o.m.length - 2]), y = Y(o.m[i == 0 ? 1 : o.m.length - 1]), z = (o.diff == 2 ? 4.2f : 3.2f) * dp * (s.mpp > 7 ? 0.7f : 1);
                q.setStyle(Paint.Style.FILL);
                q.setColor(light ? 0xFFFFFFFF : 0xFF05080B);
                c.drawCircle(x, y, z + 1.4f * dp, q);
                q.setColor(light ? 0xFF1B2127 : 0xFFF3F6F8);
                c.drawCircle(x, y, z, q);
            }
        }

        void arrows(Thing o, float v) {
            line(o.m);
            PathMeasure pm = new PathMeasure(at, false);
            float[] g = new float[2], h = new float[2];
            q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(Math.max(1.1f * dp, v * 0.16f)); q.setColor(0xD0FFFFFF);
            float k = Math.max(2 * dp, v * 0.28f);
            for (float d = 34 * dp; d < pm.getLength() - 12 * dp; d += 68 * dp) if (pm.getPosTan(d, g, h)) {
                c.drawLine(g[0] - h[0] * k - h[1] * k, g[1] - h[1] * k + h[0] * k, g[0] + h[0] * k * .4f, g[1] + h[1] * k * .4f, q);
                c.drawLine(g[0] - h[0] * k + h[1] * k, g[1] - h[1] * k - h[0] * k, g[0] + h[0] * k * .4f, g[1] + h[1] * k * .4f, q);
            }
        }

        boolean free(float x, float y, float hw, float hh) {
            RectF n = new RectF(x - hw, y - hh, x + hw, y + hh);
            for (RectF o : taken) if (RectF.intersects(o, n)) return false;
            taken.add(n);
            return true;
        }

        void words(String s, float x, float y, int col) {
            q.setTextAlign(Paint.Align.CENTER);
            q.setStyle(Paint.Style.STROKE); q.setStrokeWidth(3.4f * dp); q.setColor(light ? 0xF0FFFFFF : 0xF005080B);
            c.drawText(s, x, y, q);
            q.setStyle(Paint.Style.FILL); q.setColor(col);
            c.drawText(s, x, y, q);
        }

        /** A name along its line, where the line is straight enough to read. */
        boolean along(Thing o) {
            line(o.m);
            PathMeasure pm = new PathMeasure(at, false);
            q.setTypeface(PhoneActivity.MED);
            float size = 12.5f * dp, len = pm.getLength();
            q.setTextSize(size);
            float tw = q.measureText(o.name);
            if (len < tw * 1.1f) return false;
            float[] g = new float[2], h = new float[2];
            for (float f : new float[]{0.5f, 0.35f, 0.65f, 0.2f, 0.8f}) {
                float d = Math.max(tw / 2, Math.min(len - tw / 2, len * f));
                if (!pm.getPosTan(d - tw / 2, g, null) || !pm.getPosTan(d + tw / 2, h, null)) continue;
                if (Math.hypot(h[0] - g[0], h[1] - g[1]) < tw * 0.92f) continue;
                float x = (g[0] + h[0]) / 2, y = (g[1] + h[1]) / 2, ang = (float) Math.toDegrees(Math.atan2(h[1] - g[1], h[0] - g[0]));
                if (x < W * 0.05f || x > W * 0.95f || y < H * 0.05f || y > H * 0.95f) continue;
                if (ang > 90 || ang < -90) ang += 180;
                double z = Math.toRadians(ang);
                float hw = (float) (Math.abs(Math.cos(z)) * tw + Math.abs(Math.sin(z)) * size) / 2, hh = (float) (Math.abs(Math.sin(z)) * tw + Math.abs(Math.cos(z)) * size) / 2;
                if (!free(x, y, hw * 0.95f, hh * 0.95f)) continue;
                c.save();
                c.rotate(ang, x, y);
                words(o.name, x, y - 6 * dp, o.kind == LIFT ? (light ? 0xFF1B2127 : 0xFFFFE9A8) : light ? 0xFF10151A : 0xFFFFFFFF);
                c.restore();
                return true;
            }
            return false;
        }

        void peak(Thing o) {
            float x = X(o.m[0]), y = Y(o.m[1]), z = 5 * dp;
            q.setTypeface(PhoneActivity.MED);
            q.setTextSize(12 * dp);
            if (!free(x, y - 6 * dp, q.measureText(o.name) / 2, 14 * dp)) return;
            at.reset();
            at.moveTo(x, y - z); at.lineTo(x + z, y + z * 0.7f); at.lineTo(x - z, y + z * 0.7f); at.close();
            fill(light ? 0xFF1B2127 : 0xFFF3F6F8);
            words(o.name, x, y - 9 * dp, light ? 0xFF1B2127 : 0xFFF3F6F8);
        }
    }

    /** You, your friends and the meeting point. Friends off the view sit on its edge, in their direction. */
    private void live(Canvas c, World w, int W, int H) {
        way(c, w, W, H);
        PhoneRadio s = PhoneRadio.on;
        Note meet = s == null ? null : s.meetPoint();
        if (meet != null) {
            float mx = W / 2f + (w.x(meet.lon) - x) / mpp, my = H / 2f + (w.y(meet.lat) - y) / mpp;
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * dp); p.setColor(0xFF05080B); p.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(mx, my, mx, my - 26 * dp, p);
            p.setStrokeWidth(1.8f * dp); p.setColor(0xFFFFFFFF);
            c.drawLine(mx, my, mx, my - 26 * dp, p);
            path.reset(); path.moveTo(mx, my - 27 * dp); path.lineTo(mx + 18 * dp, my - 20 * dp); path.lineTo(mx, my - 13 * dp); path.close();
            p.setStyle(Paint.Style.FILL); p.setColor(a.ACCENT); c.drawPath(path, p);
            tag(c, meet.name.isEmpty() ? "Meet here" : "Meet at " + meet.name, mx, my + 15 * dp, a.ACCENT);
        }
        if (here != null) {
            float mx = W / 2f + (w.x(here.getLongitude()) - x) / mpp, my = H / 2f + (w.y(here.getLatitude()) - y) / mpp;
            p.setStyle(Paint.Style.FILL); p.setColor((a.ACCENT & 0xFFFFFF) | 0x26000000);
            c.drawCircle(mx, my, Math.min(W, here.getAccuracy() / mpp), p);
            float d = here.hasSpeed() && here.getSpeed() > 2 && here.hasBearing() ? here.getBearing() : heading;
            for (int k = 0; k < 3; k++) {
                float r = (k == 0 ? 11.5f : k == 1 ? 9.5f : 5.5f) * dp;
                p.setColor(k == 0 ? 0xFF05080B : k == 1 ? 0xFFFFFFFF : Store.COLORS[Math.floorMod(Store.color(a), Store.COLORS.length)]);
                if (!Float.isNaN(d) && k < 2) {
                    c.save(); c.rotate(d, mx, my);
                    path.reset(); path.moveTo(mx - r * .8f, my - r * .5f); path.lineTo(mx, my - r * 1.9f); path.lineTo(mx + r * .8f, my - r * .5f); path.close();
                    c.drawPath(path, p); c.restore();
                }
                c.drawCircle(mx, my, r, p);
            }
        }
        if (s == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        for (PhoneRadio.Friend f : s.friends()) {
            if (Double.isNaN(f.lat)) continue;
            float fx = W / 2f + (w.x(f.lon) - x) / mpp, fy = H / 2f + (w.y(f.lat) - y) / mpp, m = 20 * dp;
            boolean off = fx < 0 || fy < 0 || fx > W || fy > H;
            if (off) {
                float k = Math.min((W / 2f - m) / Math.max(1, Math.abs(fx - W / 2f)), (H / 2f - m) / Math.max(1, Math.abs(fy - H / 2f)));
                fx = W / 2f + (fx - W / 2f) * k; fy = H / 2f + (fy - H / 2f) * k;
            }
            long age = (now - f.placed) / 60_000;
            boolean old = age >= 2;
            int col = Store.COLORS[Math.floorMod(f.colour, Store.COLORS.length)];
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF05080B); c.drawCircle(fx, fy, 14 * dp, p);
            p.setColor(old ? Look.mix(col, 0xFF6E767F, 0.6f) : col); c.drawCircle(fx, fy, 12 * dp, p);
            p.setColor(Look.on(col)); p.setTypeface(PhoneActivity.KEY); p.setTextSize(14 * dp); p.setTextAlign(Paint.Align.CENTER);
            c.drawText(f.name.isEmpty() ? "?" : f.name.substring(0, 1).toUpperCase(Locale.ROOT), fx, fy + 5 * dp, p);
            String far = here == null ? "" : dist(Geo.metres(here.getLatitude(), here.getLongitude(), f.lat, f.lon));
            if (!off) tag(c, f.name + (old ? ", " + age + " min ago" : far.isEmpty() ? "" : ", " + far), fx, fy + 28 * dp, 0xFFFFFFFF);
        }
    }

    private static String dist(double m) { return m < 1000 ? Math.round(m / 10) * 10 + " m" : String.format(Locale.US, "%.1f km", m / 1000); }

    private void tag(Canvas c, String s, float x, float y, int col) {
        p.setTypeface(PhoneActivity.MED); p.setTextSize(13 * dp); p.setTextAlign(Paint.Align.CENTER);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4 * dp); p.setColor(0xF005080B); c.drawText(s, x, y, p);
        p.setStyle(Paint.Style.FILL); p.setColor(col); c.drawText(s, x, y, p);
    }

    private void scale(Canvas c, int H) {
        int[] steps = {20, 50, 100, 200, 500, 1000, 2000};
        int n = steps[steps.length - 1];
        for (int k : steps) if (k / mpp > 56 * dp) { n = k; break; }
        float w = n / mpp, x = 16 * dp, y = H - 16 * dp;
        p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND);
        for (int k = 0; k < 2; k++) { p.setStrokeWidth((k == 0 ? 4.5f : 2) * dp); p.setColor(k == 0 ? 0xD005080B : 0xFFFFFFFF); c.drawLine(x, y, x + w, y, p); }
        tag(c, n < 1000 ? n + " m" : n / 1000 + " km", x + w / 2, y - 7 * dp, 0xFFFFFFFF);
    }
}
