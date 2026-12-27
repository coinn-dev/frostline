package com.frostline.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.location.Location;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Slopes-style trail map + live stats, drawn directly (no map SDK, works offline). */
public class MapView extends View {

    public interface Callbacks {
        void onToggleRec();
        void onLoadMap();
        void onPickMap();
        void onFind();
        void onDirections();
        void onGo(String name, double lat, double lon, int friend);
    }

    private static final int GREEN = 0xFF3DBB5A, BLUE = 0xFF3D8BFF, ORANGE = 0xFFFF9800, GREY = 0xFF9E9E9E;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private Callbacks cb;

    private double cLat = Double.NaN, cLon = Double.NaN;
    private float mpp = 4f;                 // metres per pixel
    private boolean follow = true, statsPage;
    private String msg;
    private float downX, downY, lastX, lastY;
    private boolean dragging;
    private float cx, cy, R;
    private double kx, ky;
    private float[] seg = new float[4096];
    // metre coordinates relative to a fixed origin: converted once, so a redraw is only scale + offset
    private double oLat = Double.NaN, oLon;
    private float kx0;
    private float[][] pisteM = new float[0][];
    private int pisteVer = -1;
    private float[] trackM = new float[0];
    private int trackDone;
    private android.graphics.Bitmap terrain;          // smooth orange elevation shading, built once per pack
    private int terrainVer = -1;
    private int terrainLook, viewVer = -1;
    private boolean away;                             // the loaded resort is not where you are now
    private float[] contourM = new float[0], contourIdx = new float[0];
    private short[] idxLevel = new short[0];
    private float[][] box = new float[0][];          // min x, min y, max x, max y of each feature, in metres
    private final android.graphics.Path path = new android.graphics.Path();
    private final java.util.ArrayList<RectF> placed = new java.util.ArrayList<>();
    private final android.graphics.Paint bmpPaint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
    private final RectF tr = new RectF();
    private float offX, offY;
    private android.graphics.PathEffect dash;

    public MapView(Context c) {
        super(c);
        p.setTextAlign(Paint.Align.CENTER);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setTypeface(Ui.MED);
    }

    public void setCallbacks(Callbacks cb) { this.cb = cb; }

    public void setMessage(String m) { msg = m; invalidate(); }

    public void setFallbackCenter(double lat, double lon) {
        myLat = lat;
        myLon = lon;
        invalidate();
    }

    public void zoom(float factor) {
        mpp = Math.max(0.6f, Math.min(60f, mpp / factor));
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        cx = w / 2f;
        cy = h / 2f;
        R = Math.min(w, h) / 2f;
    }

    private float px(double lon) { return cx + (float) ((lon - cLon) * kx / mpp); }

    private float py(double lat) { return cy - (float) ((lat - cLat) * ky / mpp); }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(ground());
        RadioService s = RadioService.get();
        Tracker t = s == null ? null : s.tracker;
        Location me = t == null ? null : t.fix;
        placeView(me);

        if (statsPage) { drawStats(c, t); return; }

        if (!Double.isNaN(cLat)) {
            if (!Double.isNaN(oLat) && PisteData.distKm(cLat, cLon, oLat, oLon) > 40) {      // jumped to another area
                oLat = Double.NaN;
                pisteVer = terrainVer = layerVer = -1;
                trackDone = 0;
            }
            if (Double.isNaN(oLat)) { oLat = cLat; oLon = cLon; kx0 = (float) (111320 * Math.cos(Math.toRadians(oLat))); }
            kx = kx0;
            ky = 110540;
            offX = (float) ((cLon - oLon) * kx0);
            offY = (float) ((cLat - oLat) * ky);
            drawLayer(c);
            if (me != null && full) drawRings(c, me);
            if (t != null) drawTrack(c, t);
            if (s != null) drawWay(c, s.trail.nav, me);
            busy.clear();
            if (me != null) { float r = R * 0.10f; busy.add(new RectF(px(me.getLongitude()) - r, py(me.getLatitude()) - r, px(me.getLongitude()) + r, py(me.getLatitude()) + r)); }
            if (s != null) seatFriends(s, me);
            drawNames(c);
            if (s != null) { drawMeet(c, s); drawFriends(c, s, me, false); }
            if (me != null) drawMe(c, me);
        }
        drawOverlay(c, t, me);
        if (s != null && !Double.isNaN(cLat)) drawFriends(c, s, me, true);         // the ones off the map, on the very edge
    }

    /**
     * What the map centres on. On the mountain that is you. Anywhere else (at home, checking a map you just sent
     * from the phone) it is the resort: centring on you would show an empty map hundreds of km from the runs.
     */
    private void placeView(Location me) {
        boolean pack = PisteData.packName != null && !Double.isNaN(PisteData.cLat);
        away = pack && (me == null ? Double.isNaN(myLat) || PisteData.distKm(myLat, myLon, PisteData.cLat, PisteData.cLon) > 12
                : PisteData.distKm(me.getLatitude(), me.getLongitude(), PisteData.cLat, PisteData.cLon) > 12);
        if (viewVer != PisteData.version) {                    // a new map arrived: show it
            viewVer = PisteData.version;
            follow = true;
            if (away) fitRuns();
        }
        if (!follow) return;
        if (away) { cLat = fitLat; cLon = fitLon; }
        else if (me != null) { cLat = me.getLatitude(); cLon = me.getLongitude(); }
        else if (!Double.isNaN(myLat)) { cLat = myLat; cLon = myLon; }
        else if (Double.isNaN(cLat) && !Double.isNaN(PisteData.cLat)) { cLat = PisteData.cLat; cLon = PisteData.cLon; }
    }

    private double myLat = Double.NaN, myLon, fitLat, fitLon;

    /** Zoom and centre so every run is on screen. */
    private void fitRuns() {
        double midLat = 0, midLon = 0;
        full = Prefs.get(getContext(), Prefs.DETAIL) == 1;
        int n = 0;
        for (PisteData.Line l : PisteData.lines) if (l.kind <= PisteData.K_LIFT) n += l.ll.length / 2;
        double a0 = PisteData.gLat0, a1 = PisteData.gLat1, o0 = PisteData.gLon0, o1 = PisteData.gLon1;
        if (n > 20) {                                   // ignore the outermost few percent: one far backcountry run shouldn't shrink the rest
            double[] all = new double[n * 2];
            int k = 0;
            for (PisteData.Line l : PisteData.lines) if (l.kind <= PisteData.K_LIFT)
                for (int i = 0; i + 1 < l.ll.length; i += 2) { all[k++] = l.ll[i]; all[k++] = l.ll[i + 1]; }
            double[] mine = resort(all);
            n = mine.length / 2;
            double[] la = new double[n], lo = new double[n];
            for (int i = 0; i < n; i++) { la[i] = mine[2 * i]; lo[i] = mine[2 * i + 1]; }
            java.util.Arrays.sort(la);
            java.util.Arrays.sort(lo);
            midLat = la[n / 2];
            midLon = lo[n / 2];
            a0 = la[n * 5 / 100]; a1 = la[n * 95 / 100]; o0 = lo[n * 5 / 100]; o1 = lo[n * 95 / 100];
        }
        fitLat = (a0 + a1) / 2;
        fitLon = (o0 + o1) / 2;
        double high = (a1 - a0) * 110540 / (R * 1.0), wide = (o1 - o0) * 111320 * Math.cos(Math.toRadians(fitLat)) / (R * 1.35);
        mpp = (float) Math.max(2, Math.min(full ? 40 : 11, Math.max(high, wide)));       // inside the blocks and zoom keys
        if (!full && Math.max(high, wide) > 11 && midLat != 0) { fitLat = midLat; fitLon = midLon; }      // too wide to fit: open where most runs are
        double my = 110540, mx = 111320 * Math.cos(Math.toRadians(fitLat)), gh = (PisteData.gLat1 - PisteData.gLat0) * my / 2, gw = (PisteData.gLon1 - PisteData.gLon0) * mx / 2;
        if (gh > 500 && gw > 500) {                          // open inside the terrain, so its square edge never shows
            mpp = (float) Math.min(mpp, Math.min(gh, gw) * 0.98 / R);
            double ry = R * mpp / my, rx = R * mpp / mx;
            fitLat = Math.max(PisteData.gLat0 + ry, Math.min(PisteData.gLat1 - ry, fitLat));
            fitLon = Math.max(PisteData.gLon0 + rx, Math.min(PisteData.gLon1 - rx, fitLon));
        }
    }

    /**
     * A map often holds the neighbours too. Points no more than about 700 m apart belong together; the biggest such patch
     * near the middle of the map is the resort it is named after.
     */
    private static double[] resort(double[] ll) {
        double my = 110540 / 350.0, mx = 111320 * Math.cos(Math.toRadians(PisteData.cLat)) / 350;
        java.util.HashMap<Long, List<Integer>> cells = new java.util.HashMap<>();
        for (int i = 0; i < ll.length; i += 2)
            cells.computeIfAbsent(Math.round(ll[i] * my) << 32 ^ Math.round(ll[i + 1] * mx) & 0xFFFFFFFFL, q -> new ArrayList<>()).add(i);
        List<Integer> best = null;
        double top = -1;
        java.util.HashSet<Long> done = new java.util.HashSet<>();
        for (Long start : cells.keySet()) {
            if (!done.add(start)) continue;
            List<Integer> got = new ArrayList<>();
            java.util.ArrayDeque<Long> todo = new java.util.ArrayDeque<>();
            todo.add(start);
            double score = 0;
            while (!todo.isEmpty()) {
                long at = todo.poll(), y = at >> 32, x = (int) at;
                for (int i : cells.get(at)) {
                    got.add(i);
                }
                int f = cells.get(at).get(0);
                score += Math.exp(-PisteData.distKm(ll[f], ll[f + 1], PisteData.cLat, PisteData.cLon) / 1.5);
                for (int a = -2; a <= 2; a++) for (int b = -2; b <= 2; b++) {
                    long k = (y + a) << 32 ^ (x + b) & 0xFFFFFFFFL;
                    if (cells.containsKey(k) && done.add(k)) todo.add(k);
                }
            }
            if (score > top) { top = score; best = got; }
        }
        double[] o = new double[best.size() * 2];
        for (int i = 0; i < best.size(); i++) { o[2 * i] = ll[best.get(i)]; o[2 * i + 1] = ll[best.get(i) + 1]; }
        return o;
    }

    private static int ground() { return Ui.MAP_BG; }

    private static int lift() { return Ui.tint(Ui.light ? 0xFF4A5057 : 0xFFC4C9CE); }

    // ---------------------------------------------------------------- layers

    private android.graphics.Bitmap layer;
    private double layerX, layerY;
    private boolean full;                             // the Map detail setting
    private float layerMpp;
    private int layerVer = -1, layerLook;
    private int vw, vh;                               // size of the surface being drawn on

    /**
     * Everything that doesn't move is drawn once into a bitmap a third larger than the screen, then slid around.
     * It is redrawn only when you zoom or get near its edge, so following you and dragging cost almost nothing.
     */
    private void drawLayer(Canvas c) {
        int size = Math.round(getWidth() * 1.34f), look = ((Ui.ACCENT * 31 + ground()) * 31 + Ui.T1) * 2 + Prefs.get(getContext(), Prefs.DETAIL);
        full = Prefs.get(getContext(), Prefs.DETAIL) == 1;
        float dx = (float) (layerX - offX) / mpp, dy = (float) (offY - layerY) / mpp, room = (size - getWidth()) / 2f;
        if (layer == null || layer.getWidth() != size || layerVer != PisteData.version || layerLook != look || layerMpp != mpp
                || pisteVer != PisteData.version || Math.abs(dx) > room || Math.abs(dy) > room) {
            if (layer == null || layer.getWidth() != size)
                layer = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565);
            Canvas lc = new Canvas(layer);
            float sx = cx, sy = cy;
            cx = cy = size / 2f;
            vw = vh = size;
            names.clear();
            lc.drawColor(ground());
            int ver = PisteData.version;
            cachePistes();
            if (full) {
                drawTerrain(lc);
                drawGround(lc);
                drawPistes(lc);
            } else {
                drawTerrain(lc);
                drawSimple(lc);
            }
            cx = sx;
            cy = sy;
            layerX = offX; layerY = offY; layerMpp = mpp; layerVer = ver; layerLook = look;
            dx = dy = 0;
        }
        c.drawBitmap(layer, cx - size / 2f + dx, cy - size / 2f + dy, null);
        slideX = cx - size / 2f + dx;
        slideY = cy - size / 2f + dy;
    }

    /** Hypsometric shading: from the ground colour in the valleys to your main colour on the peaks, lit from the north-west, with contours. */
    private void drawTerrain(Canvas c) {
        short[] e = PisteData.elev;
        if (e == null) return;
        if (terrainVer != PisteData.version || terrainLook != Ui.ACCENT * 31 + ground()) buildTerrain();
        float x0 = (float) ((PisteData.gLon0 - oLon) * kx0), x1 = (float) ((PisteData.gLon1 - oLon) * kx0);
        float y0 = (float) ((PisteData.gLat0 - oLat) * 110540), y1 = (float) ((PisteData.gLat1 - oLat) * 110540);
        float inv = 1f / mpp;
        tr.set(cx + (x0 - offX) * inv, cy - (y1 - offY) * inv, cx + (x1 - offX) * inv, cy - (y0 - offY) * inv);
        bmpPaint.setAlpha(full ? 255 : Ui.light ? 170 : 230);     // the simple map: just enough to see the mountain
        if (terrain != null) c.drawBitmap(terrain, null, tr, bmpPaint);
        if (!full) return;
        // contours: every 20 m when zoomed in, every 100 m always
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, R * 0.004f));
        p.setColor(contour(0x3C000000));
        int k = full && mpp < 9 ? projectSegs(contourM) : 0;
        if (k > 0) c.drawLines(seg, 0, k, p);
        p.setStrokeWidth(Math.max(1.5f, R * 0.006f));
        p.setColor(contour(full ? 0x78000000 : 0x4A000000));
        k = projectSegs(contourIdx);
        if (k > 0) c.drawLines(seg, 0, k, p);
    }

    private void buildTerrain() {
        short[] e = PisteData.elev;
        int w = PisteData.gw, h = PisteData.gh, up = Math.max(1, 384 / w), W = w * up, H = h * up;
        float range = Math.max(1, PisteData.eMax - PisteData.eMin);
        float cell = (float) ((PisteData.gLat1 - PisteData.gLat0) * 110540 / (h - 1)) * 0.9f;   // rise that counts as fully lit
        float[] lit = new float[w * h];                              // slope light at each grid point
        for (int r = 0; r < h; r++) for (int q = 0; q < w; q++) {
            int e0 = Math.max(0, q - 1), e1 = Math.min(w - 1, q + 1), n0 = Math.max(0, r - 1), n1 = Math.min(h - 1, r + 1);
            float east = (e[r * w + e1] - e[r * w + e0]) / (float) (e1 - e0), north = (e[n1 * w + q] - e[n0 * w + q]) / (float) (n1 - n0);
            lit[r * w + q] = Math.max(-1, Math.min(1, (east - north) / cell));
        }
        int[] px = new int[W * H], shades = new int[256 * 33];        // every height and light once, not every pixel
        for (int i = 0; i < 256; i++) for (int j = 0; j < 33; j++) shades[i * 33 + j] = ramp(i / 255f, (j - 16) / 16f);
        for (int Y = 0; Y < H; Y++) {
            float gy = (H - 1 - Y) / (float) up;                     // bitmap top = north = last grid row
            int r0 = Math.min(h - 2, (int) gy);
            float fy = Math.min(1, gy - r0);
            for (int X = 0; X < W; X++) {
                float gx = X / (float) up;
                int c0 = Math.min(w - 2, (int) gx);
                float fx = Math.min(1, gx - c0);
                float v = (e[r0 * w + c0] * (1 - fx) + e[r0 * w + c0 + 1] * fx) * (1 - fy)
                        + (e[(r0 + 1) * w + c0] * (1 - fx) + e[(r0 + 1) * w + c0 + 1] * fx) * fy;   // smooth (bilinear)
                float t = (v - PisteData.eMin) / range;
                float l = (lit[r0 * w + c0] * (1 - fx) + lit[r0 * w + c0 + 1] * fx) * (1 - fy)
                        + (lit[(r0 + 1) * w + c0] * (1 - fx) + lit[(r0 + 1) * w + c0 + 1] * fx) * fy;
                px[Y * W + X] = shades[Math.max(0, Math.min(255, (int) (t * 255 + 0.5f))) * 33 + Math.max(0, Math.min(32, (int) (l * 16 + 16.5f)))];
            }
        }
        terrain = android.graphics.Bitmap.createBitmap(px, W, H, android.graphics.Bitmap.Config.RGB_565).copy(android.graphics.Bitmap.Config.RGB_565, true);
        Canvas tc = new Canvas(terrain);                             // forest and water go into the bitmap: free to redraw
        android.graphics.Paint fp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        double sx = W / (PisteData.gLon1 - PisteData.gLon0), sy = H / (PisteData.gLat1 - PisteData.gLat0);
        for (PisteData.Line l : PisteData.lines) {
            if (l.kind != PisteData.K_WOOD && l.kind != PisteData.K_WATER) continue;
            path.reset();
            for (int i = 0; i + 1 < l.ll.length; i += 2) {
                float x = (float) ((l.ll[i + 1] - PisteData.gLon0) * sx), y = (float) ((PisteData.gLat1 - l.ll[i]) * sy);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            fp.setColor(l.kind == PisteData.K_WATER ? Ui.tint(Ui.light ? 0xFF8FC4EA : 0xFF1D5C86)
                    : Ui.night ? 0x66000000 : Ui.light ? 0x5A5E8F63 : 0x8C16301C);
            tc.drawPath(path, fp);
        }
        terrainVer = PisteData.version;
        terrainLook = Ui.ACCENT * 31 + ground();
        // contours to metres, split into normal and index lines
        float[] cs = PisteData.contours;
        short[] lv = PisteData.contourLevel;
        int ni = 0;
        for (short l : lv) if (l % 100 == 0) ni++;
        float[] a = new float[(lv.length - ni) * 4], b = new float[ni * 4];
        int ia = 0, ib = 0;
        for (int i = 0; i < lv.length; i++) {
            float[] dst = lv[i] % 100 == 0 ? b : a;
            int o = lv[i] % 100 == 0 ? ib : ia;
            dst[o] = (float) ((cs[i * 4 + 1] - oLon) * kx0);
            dst[o + 1] = (float) ((cs[i * 4] - oLat) * 110540);
            dst[o + 2] = (float) ((cs[i * 4 + 3] - oLon) * kx0);
            dst[o + 3] = (float) ((cs[i * 4 + 2] - oLat) * 110540);
            if (lv[i] % 100 == 0) ib += 4; else ia += 4;
        }
        short[] il = new short[ni];
        for (int i = 0, q = 0; i < lv.length; i++) if (lv[i] % 100 == 0) il[q++] = lv[i];
        idxLevel = il;
        contourM = a;
        contourIdx = b;
    }

    /** One terrain colour: height t in 0..1, slope light in -1..1 (positive faces the light). */
    private static int ramp(float t, float light) {
        int low = ground(), peak = Ui.light ? Look.mix(0xFFFFFFFF, Ui.ACCENT, 0.36f) : Look.mix(0xFF000000, Ui.ACCENT, 0.40f);
        float k = t * t * (3 - 2 * t);
        int col = Look.mix(low, peak, 0.10f + 0.90f * k);
        return light < 0 ? Look.mix(col, 0xFF000000, -light * (Ui.light ? 0.30f : 0.55f)) : Look.mix(col, 0xFFFFFFFF, light * (Ui.light ? 0.45f : 0.20f));
    }

    private static int contour(int alpha) {
        return ((Ui.light ? Look.mix(Ui.ACCENT, 0xFF000000, 0.6f) : Look.mix(Ui.ACCENT, 0xFFFFFFFF, 0.45f)) & 0x00FFFFFF) | alpha;
    }

    /** Segment list (x1,y1,x2,y2 in metres) to screen, culling off-screen. */
    private int projectSegs(float[] m) {
        if (seg.length < m.length) seg = new float[m.length];
        float w = vw, h = vh, inv = 1f / mpp;
        int k = 0;
        for (int i = 0; i + 3 < m.length; i += 4) {
            float x0 = cx + (m[i] - offX) * inv, y0 = cy - (m[i + 1] - offY) * inv;
            float x1 = cx + (m[i + 2] - offX) * inv, y1 = cy - (m[i + 3] - offY) * inv;
            if ((x0 < 0 && x1 < 0) || (x0 > w && x1 > w) || (y0 < 0 && y1 < 0) || (y0 > h && y1 > h)) continue;
            seg[k++] = x0; seg[k++] = y0; seg[k++] = x1; seg[k++] = y1;
        }
        return k;
    }

    private void cachePistes() {
        if (pisteVer == PisteData.version) return;
        List<PisteData.Line> lines = PisteData.lines;
        float[][] m = new float[lines.size()][], bb = new float[lines.size()][];
        for (int i = 0; i < m.length; i++) {
            double[] ll = lines.get(i).ll;
            float[] v = new float[ll.length], b = {1e9f, 1e9f, -1e9f, -1e9f};
            int kind = lines.get(i).kind, e = ll.length;
            // runs are stored top to bottom, so the arrows point downhill
            boolean flip = kind == PisteData.K_RUN && height(ll[0], ll[1]) < height(ll[e - 2], ll[e - 1]) - 5;
            if (flip) for (int a = 0, z = e - 2; a < z; a += 2, z -= 2) {
                double t0 = ll[a], t1 = ll[a + 1];
                ll[a] = ll[z]; ll[a + 1] = ll[z + 1]; ll[z] = t0; ll[z + 1] = t1;
            }
            for (int k = 0; k < ll.length; k += 2) {
                v[k] = (float) ((ll[k + 1] - oLon) * kx0);
                v[k + 1] = (float) ((ll[k] - oLat) * 110540);
                b[0] = Math.min(b[0], v[k]); b[1] = Math.min(b[1], v[k + 1]); b[2] = Math.max(b[2], v[k]); b[3] = Math.max(b[3], v[k + 1]);
            }
            m[i] = v;
            bb[i] = b;
        }
        pisteM = m;
        box = bb;
        Integer[] o = new Integer[m.length];
        for (int i = 0; i < o.length; i++) o[i] = i;
        java.util.Arrays.sort(o, (a, b) -> Float.compare(span(b), span(a)));
        bySize = o;
        pisteVer = PisteData.version;
    }

    static float height(double la, double lo) {
        short[] e = PisteData.elev;
        if (e == null) return 0;
        int r = (int) Math.round((la - PisteData.gLat0) / (PisteData.gLat1 - PisteData.gLat0) * (PisteData.gh - 1));
        int q = (int) Math.round((lo - PisteData.gLon0) / (PisteData.gLon1 - PisteData.gLon0) * (PisteData.gw - 1));
        return e[Math.max(0, Math.min(PisteData.gh - 1, r)) * PisteData.gw + Math.max(0, Math.min(PisteData.gw - 1, q))];
    }

    private Integer[] bySize = new Integer[0];

    private float span(int i) { return Math.max(box[i][2] - box[i][0], box[i][3] - box[i][1]); }

    private boolean onScreen(int i) {
        float[] b = box[i];
        float hw = vw / 2f * mpp, hh = vh / 2f * mpp;
        return b[2] > offX - hw && b[0] < offX + hw && b[3] > offY - hh && b[1] < offY + hh;
    }

    private void toPath(float[] m) {
        path.reset();
        float inv = 1f / mpp;
        for (int i = 0; i + 1 < m.length; i += 2) {
            float x = cx + (m[i] - offX) * inv, y = cy - (m[i + 1] - offY) * inv;
            if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
    }

    static int grade(int d) {
        return d == PisteData.D_EASY ? GREEN : d == PisteData.D_INTER ? BLUE : d == PisteData.D_FREERIDE ? ORANGE
                : d == PisteData.D_ADV || d == PisteData.D_EXPERT ? 0xFF000000 : GREY;
    }

    /** Creeks, roads, buildings, open run areas: the ground the runs sit on. Finer things appear as you zoom in. */
    private void drawGround(Canvas c) {
        List<PisteData.Line> lines = PisteData.lines;
        if (pisteM.length != lines.size()) return;
        p.setStrokeJoin(Paint.Join.ROUND);
        for (int i = 0; i < pisteM.length; i++) {
            PisteData.Line l = lines.get(i);
            int kd = l.kind;
            if (!full && kd != PisteData.K_AREA && !(kd == PisteData.K_ROAD && l.diff == 1)) continue;      // simple: main roads only
            if (kd < PisteData.K_STREAM || kd == PisteData.K_PEAK || !onScreen(i)) continue;
            if (kd == PisteData.K_STREAM) {
                if (mpp > 12) continue;
                toPath(pisteM[i]);
                stroke(c, Ui.tint(Ui.light ? 0xFF4C97CC : 0xFF3F86B5), Math.max(1.2f, R * 0.007f));
            } else if (kd == PisteData.K_ROAD) {
                if (mpp > (l.diff == 1 ? 40 : 9)) continue;
                float w = Math.max(l.diff == 1 ? 3f : 2f, Math.min(R * 0.04f, (l.diff == 1 ? 9f : 6f) / mpp));
                toPath(pisteM[i]);
                stroke(c, Ui.light ? 0xFF7C848C : 0xFF000000, w + 2.5f);
                stroke(c, Ui.tint(Ui.light ? 0xFFFFFFFF : 0xFF8D8579), w);
            } else if (kd == PisteData.K_BUILDING) {
                if (mpp > 5) continue;
                toPath(pisteM[i]);
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.tint(Ui.light ? 0xFF6B737B : 0xFFA9A297));
                c.drawPath(path, p);
            } else if (kd == PisteData.K_AREA) {
                toPath(pisteM[i]);
                p.setStyle(Paint.Style.FILL);
                p.setColor((Ui.tint(grade(l.diff)) & 0x00FFFFFF) | 0x50000000);
                c.drawPath(path, p);
            }
        }
    }

    private void stroke(Canvas c, int col, float w) {
        p.setStyle(Paint.Style.STROKE);
        p.setColor(col);
        p.setStrokeWidth(w);
        c.drawPath(path, p);
    }

    private void drawPistes(Canvas c) {
        List<PisteData.Line> lines = PisteData.lines;
        if (pisteM.length != lines.size()) return;
        placed.clear();
        float w = Math.max(R * 0.020f, Math.min(R * 0.05f, (full ? 26f : 20f) / mpp));       // runs widen towards their real width
        int casing = Ui.light ? 0xFFFFFFFF : 0xFF000000;
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        for (int pass = 0; pass < 2; pass++) {                                   // all casings first: crossings join cleanly
            for (int i = 0; i < pisteM.length; i++) {
                PisteData.Line l = lines.get(i);
                if (l.kind != PisteData.K_RUN || !onScreen(i) || (!full && l.diff == PisteData.D_FREERIDE)) continue;
                boolean black = l.diff == PisteData.D_ADV || l.diff == PisteData.D_EXPERT;
                toPath(pisteM[i]);
                if (pass == 0) stroke(c, black ? (Ui.light ? 0xFFFFFFFF : Ui.tint(0xFFD5D9DD)) : casing, w + (black ? Math.max(2f, w * 0.30f) : Math.max(2.5f, w * 0.45f)));
                else {
                    stroke(c, black ? 0xFF000000 : Ui.tint(grade(l.diff)), w);
                    if (l.diff == PisteData.D_EXPERT) stroke(c, Ui.tint(0xFFE5342B), w * 0.34f);
                }
            }
        }
        if (mpp < (full ? 9 : 4.5f)) for (int i = 0; i < pisteM.length; i++) {
            PisteData.Line l = lines.get(i);
            if (l.kind == PisteData.K_RUN && onScreen(i) && (full || l.diff != PisteData.D_FREERIDE)) arrows(c, pisteM[i], w, l.diff == PisteData.D_ADV ? Ui.tint(0xFFFFFFFF) : l.diff == PisteData.D_EXPERT ? Ui.tint(0xFFFFFFFF) : 0xFF000000);
        }
        for (int i = 0; i < pisteM.length; i++)
            if (lines.get(i).kind == PisteData.K_LIFT && onScreen(i)) lift(c, pisteM[i], lines.get(i).diff);
        // names: lifts and runs along their line, peaks upright. First come, first placed; no overlaps
        if (mpp < 14) for (int i = 0; i < pisteM.length && placed.size() < (full ? 5 : 1); i++)
            if (lines.get(i).kind == PisteData.K_PEAK && onScreen(i)) peak(c, pisteM[i], lines.get(i).name);
        int most = full ? 14 : 6;
        java.util.HashSet<String> said = new java.util.HashSet<>();
        if (mpp < (full ? 8 : 6)) for (int i : bySize) {                          // biggest first, each name once
            if (placed.size() >= most) break;
            PisteData.Line l = lines.get(i);
            if (l.kind > PisteData.K_LIFT || l.name.isEmpty() || (!full && l.diff == PisteData.D_FREERIDE && l.kind == PisteData.K_RUN)
                    || !onScreen(i) || said.contains(l.name)) continue;
            int was = placed.size();
            along(c, pisteM[i], l.name, l.kind == PisteData.K_LIFT);
            if (placed.size() > was) said.add(l.name);
        }
        heights(c);
    }

    // ---------------------------------------------------------------- the simple map

    private final java.util.HashSet<Long> taken = new java.util.HashSet<>();
    private final List<Trail> shown = new ArrayList<>();

    /**
     * What you need at a glance: the main runs, the lifts, nothing else. Resorts have a hundred lines on top of each
     * other, so zoomed out only the longest stay, and any that would run alongside one already drawn waits until you
     * zoom in.
     */
    private void drawSimple(Canvas c) {
        if (pisteM.length != PisteData.lines.size()) return;
        if (trailVer != pisteVer) joinTrails();
        placed.clear();
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        pick(true);
        int cable = Look.mix(ground(), Ui.T1, 0.78f);
        List<Trail> lifts = new ArrayList<>(shown);
        for (Trail t : lifts) {                                                 // a thin line with a station at each end
            toPath(t.m);
            stroke(c, ground(), R * 0.030f);
            stroke(c, cable, R * 0.012f);
            p.setStyle(Paint.Style.FILL);
            for (int e = 0; e < 2; e++) {
                int k = e == 0 ? 0 : t.m.length - 2;
                c.drawCircle(cx + (t.m[k] - offX) / mpp, cy - (t.m[k + 1] - offY) / mpp, R * 0.021f, p);
            }
        }
        pick(false);
        float w = Math.max(R * 0.030f, Math.min(R * 0.062f, 20f / mpp));
        for (int pass = 0; pass < 2; pass++) for (Trail t : shown) {
            boolean black = t.diff == PisteData.D_ADV || t.diff == PisteData.D_EXPERT;
            soft(t.m);
            if (pass == 0) stroke(c, ground(), w + R * 0.018f);            // a gap where lines cross
            else if (!black) stroke(c, Ui.tint(grade(t.diff)), w);
            else {
                stroke(c, Ui.light ? 0xFF000000 : Ui.tint(0xFFE9ECEF), w);       // black runs: black, edged in white on a dark map
                if (!Ui.light) stroke(c, 0xFF000000, w * 0.56f);
            }
        }
        if (mpp > 11.5f) return;                                                  // names only once there is room for them
        java.util.HashSet<String> said = new java.util.HashSet<>();
        for (int pass = 0; pass < 2; pass++) for (Trail t : pass == 0 ? lifts : shown) {          // lifts first: that is what people meet at
            if (placed.size() >= (pass == 0 ? 3 : 5)) break;
            if (t.name.isEmpty() || said.contains(t.name)) continue;
            int was = placed.size();
            along(c, t.m, t.name, t.lift);
            if (placed.size() > was) said.add(t.name);
        }
    }

    private static final class Trail { float[] m; int diff; String name; boolean lift; double len; float x0, y0, x1, y1; }

    private List<Trail> trails = new ArrayList<>();
    private int trailVer = -1;

    private static double length(float[] m) {
        double n = 0;
        for (int k = 2; k + 1 < m.length; k += 2) n += Math.hypot(m[k] - m[k - 2], m[k + 1] - m[k - 1]);
        return n;
    }

    /** Map data cuts every run into short pieces. Put them back together: same grade, one starting where another ends. */
    private void joinTrails() {
        List<PisteData.Line> lines = PisteData.lines;
        boolean[] used = new boolean[pisteM.length];
        List<Trail> out = new ArrayList<>();
        for (int i : bySize) {
            PisteData.Line l = lines.get(i);
            if (used[i] || pisteM[i].length < 4 || l.kind > PisteData.K_LIFT || (l.kind == PisteData.K_RUN && l.diff == PisteData.D_FREERIDE)) continue;
            used[i] = true;
            java.util.ArrayDeque<float[]> parts = new java.util.ArrayDeque<>();
            parts.add(pisteM[i]);
            String name = l.name;
            if (l.kind == PisteData.K_RUN) for (int way = 0; way < 2; way++) for (int hops = 0; hops < 30; hops++) {
                float[] end = way == 0 ? parts.getLast() : parts.getFirst();
                int q = end.length, a = way == 0 ? q - 2 : 0, b = way == 0 ? Math.max(0, q - 6) : Math.min(q - 2, 4);
                double ux = end[a] - end[b], uy = end[a + 1] - end[b + 1], best = -0.2;      // no sharper than a right angle and a bit
                int pick = -1;
                for (int k = 0; k < pisteM.length; k++) {
                    float[] m = pisteM[k];
                    PisteData.Line o = lines.get(k);
                    if (used[k] || m.length < 4 || o.kind != PisteData.K_RUN || o.diff != l.diff) continue;
                    int e = way == 0 ? 0 : m.length - 2, f = way == 0 ? Math.min(m.length - 2, 4) : Math.max(0, m.length - 6);
                    if (Math.abs(m[e] - end[a]) > 30 || Math.abs(m[e + 1] - end[a + 1]) > 30) continue;
                    double vx = m[f] - m[e], vy = m[f + 1] - m[e + 1], cos = (ux * vx + uy * vy) / Math.max(1, Math.hypot(ux, uy) * Math.hypot(vx, vy));
                    if (!name.isEmpty() && name.equals(o.name)) cos += 1;
                    if (cos > best) { best = cos; pick = k; }
                }
                if (pick < 0) break;
                used[pick] = true;
                if (way == 0) parts.addLast(pisteM[pick]); else parts.addFirst(pisteM[pick]);
                if (name.isEmpty()) name = lines.get(pick).name;
            }
            int n = 0;
            for (float[] m : parts) n += m.length;
            Trail t = new Trail();
            t.m = new float[n];
            n = 0;
            for (float[] m : parts) { System.arraycopy(m, 0, t.m, n, m.length); n += m.length; }
            t.diff = l.diff;
            t.name = name;
            t.lift = l.kind == PisteData.K_LIFT;
            t.len = length(t.m);
            t.x0 = t.x1 = t.m[0];
            t.y0 = t.y1 = t.m[1];
            for (int k = 0; k + 1 < t.m.length; k += 2) {
                t.x0 = Math.min(t.x0, t.m[k]); t.x1 = Math.max(t.x1, t.m[k]);
                t.y0 = Math.min(t.y0, t.m[k + 1]); t.y1 = Math.max(t.y1, t.m[k + 1]);
            }
            out.add(t);
        }
        out.sort((a, b) -> Double.compare(b.len, a.len));
        trails = out;
        trailVer = pisteVer;
    }

    /** Longest first; skip what is tiny at this zoom, or mostly beside something already chosen. */
    private void pick(boolean lift) {
        taken.clear();
        shown.clear();
        double cell = Math.max(20, mpp * R * (lift ? 0.075 : 0.05)), hx = vw / 2.0 * mpp, hy = vh / 2.0 * mpp;
        double least = mpp > 3 ? R * (lift ? 0.20 : 0.14) * mpp : 0;
        for (Trail t : trails) {
            if (t.lift != lift) continue;
            if (t.len < least) break;
            float[] m = t.m;
            int all = 0, near = 0;
            List<Long> mine = new ArrayList<>();
            for (int k = 2; k + 1 < m.length; k += 2) {
                int steps = Math.max(1, (int) Math.ceil(Math.hypot(m[k] - m[k - 2], m[k + 1] - m[k - 1]) / (cell / 2)));
                for (int q = 0; q < steps; q++) {
                    long gx = Math.round((m[k - 2] + (m[k] - m[k - 2]) * q / steps) / cell), gy = Math.round((m[k - 1] + (m[k + 1] - m[k - 1]) * q / steps) / cell);
                    boolean hit = false;
                    for (int a = -1; a <= 1 && !hit; a++) for (int b = -1; b <= 1 && !hit; b++) hit = taken.contains((gx + a) << 32 ^ (gy + b) & 0xFFFFFFFFL);
                    all++;
                    if (hit) near++;
                    mine.add(gx << 32 ^ gy & 0xFFFFFFFFL);
                }
            }
            if (mpp > 2.2f && near > all * 0.62) continue;
            taken.addAll(mine);
            if (t.x1 > offX - hx && t.x0 < offX + hx && t.y1 > offY - hy && t.y0 < offY + hy) shown.add(t);
        }
    }

    /** The line with its small wiggles left out and its corners rounded. */
    private void soft(float[] m) {
        path.reset();
        float inv = 1f / mpp, gap = R * 0.055f, px = cx + (m[0] - offX) * inv, py = cy - (m[1] - offY) * inv;
        path.moveTo(px, py);
        for (int i = 2; i + 1 < m.length; i += 2) {
            float x = cx + (m[i] - offX) * inv, y = cy - (m[i + 1] - offY) * inv;
            boolean end = i + 3 >= m.length;
            if (!end && Math.hypot(x - px, y - py) < gap) continue;
            path.quadTo(px, py, (px + x) / 2, (py + y) / 2);
            if (end) path.lineTo(x, y);
            px = x;
            py = y;
        }
    }

    /** Chevrons down the middle of a run, pointing downhill. */
    private void arrows(Canvas c, float[] m, float w, int col) {
        float every = R * (full ? 0.30f : 0.60f), d = every * 0.5f, a = Math.max(R * 0.014f, w * 0.30f), inv = 1f / mpp;
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.8f, w * 0.17f));
        p.setColor(col);
        float x0 = cx + (m[0] - offX) * inv, y0 = cy - (m[1] - offY) * inv;
        for (int i = 2; i + 1 < m.length; i += 2) {
            float x1 = cx + (m[i] - offX) * inv, y1 = cy - (m[i + 1] - offY) * inv, dx = x1 - x0, dy = y1 - y0;
            float len = (float) Math.hypot(dx, dy);
            if (len < 0.01f) continue;
            dx /= len; dy /= len;
            while (d < len) {
                float x = x0 + dx * d, y = y0 + dy * d;
                d += every;
                if (x < 0 || y < 0 || x > vw || y > vh) continue;
                c.drawLine(x - dx * a - dy * a, y - dy * a + dx * a, x + dx * a * 0.4f, y + dy * a * 0.4f, p);
                c.drawLine(x - dx * a + dy * a, y - dy * a - dx * a, x + dx * a * 0.4f, y + dy * a * 0.4f, p);
            }
            d -= len;
            x0 = x1; y0 = y1;
        }
    }

    /** A cable with towers across it and a station at each end. Gondolas are heavier than chairs, chairs than T-bars. */
    private void lift(Canvas c, float[] m, int type) {
        int col = Ui.tint(Ui.light ? 0xFF22272C : 0xFFF1F3F4), back = Ui.light ? 0xFFFFFFFF : 0xFF000000;
        float w = R * (type == 2 ? 0.014f : 0.009f), inv = 1f / mpp;
        toPath(m);
        stroke(c, (back & 0x00FFFFFF) | 0xB0000000, w + 3f);
        stroke(c, col, w);
        float every = R * 0.13f, d = every, tick = mpp > 7 ? R * 0.013f : R * 0.022f;
        float x0 = cx + (m[0] - offX) * inv, y0 = cy - (m[1] - offY) * inv;
        p.setStrokeCap(Paint.Cap.BUTT);
        for (int i = 0; i + 1 < m.length; i += 2) {
            float x1 = cx + (m[i] - offX) * inv, y1 = cy - (m[i + 1] - offY) * inv, dx = x1 - x0, dy = y1 - y0;
            float len = (float) Math.hypot(dx, dy);
            if (len > 0.01f) {
                dx /= len; dy /= len;
                for (; full && d < len; d += every) {
                    float x = x0 + dx * d, y = y0 + dy * d;
                    c.drawLine(x - dy * tick, y + dx * tick, x + dy * tick, y - dx * tick, p);
                }
                d -= len;
            }
            x0 = x1; y0 = y1;
            if (i == 0 || i + 3 > m.length) {
                float q = R * (type == 2 ? 0.026f : 0.020f) * (mpp > 7 || !full ? 0.65f : 1f);
                p.setStyle(Paint.Style.FILL);
                p.setColor(back);
                c.drawRect(x1 - q - 2, y1 - q - 2, x1 + q + 2, y1 + q + 2, p);
                p.setColor(col);
                c.drawRect(x1 - q, y1 - q, x1 + q, y1 + q, p);
                p.setStyle(Paint.Style.STROKE);
            }
        }
        p.setStrokeCap(Paint.Cap.ROUND);
    }

    private boolean free(float x, float y, float hw, float hh) {
        if (y - hh < cy - R * (full ? TOP : 0.62f) || y + hh > cy + R * (full ? BOT : 0.7f) || (x - cx) * (x - cx) + (y - cy) * (y - cy) > R * R * 0.62f) return false;
        for (RectF r : placed) if (r.intersects(x - hw, y - hh, x + hw, y + hh)) return false;
        placed.add(new RectF(x - hw, y - hh, x + hw, y + hh));
        return true;
    }

    /** A name set along its line, where the line is nearest the middle of the screen and straight enough to read. */
    private void along(Canvas c, float[] m, String name, boolean isLift) {
        float size = R * (full ? 0.075f : 0.088f), inv = 1f / mpp;
        p.setTypeface(Ui.KEY);
        p.setTextSize(size);
        String t = name.toUpperCase(Locale.ROOT);
        float tw = p.measureText(t), best = 1e9f, x0 = 0, y0 = 0, total = 0, at = 0;
        for (int i = 0; i + 1 < m.length; i += 2) {
            float x = cx + (m[i] - offX) * inv, y = cy - (m[i + 1] - offY) * inv;
            if (i > 0) {
                float len = (float) Math.hypot(x - x0, y - y0);
                for (float d = 0; d < len; d += R * 0.08f) {
                    float px = x0 + (x - x0) * d / len, py = y0 + (y - y0) * d / len, q = (px - cx) * (px - cx) + (py - cy) * (py - cy);
                    if (q < best) { best = q; at = total + d; }
                }
                total += len;
            }
            x0 = x; y0 = y;
        }
        if (total < tw * 1.15f) return;
        at = Math.max(tw * 0.55f, Math.min(total - tw * 0.55f, at));
        toPath(m);
        android.graphics.PathMeasure pm = new android.graphics.PathMeasure(path, false);
        float[] a = new float[2], b = new float[2], mid = new float[2];
        if (!pm.getPosTan(at - tw / 2, a, null) || !pm.getPosTan(at + tw / 2, b, null) || !pm.getPosTan(at, mid, null)) return;
        if (Math.hypot(b[0] - a[0], b[1] - a[1]) < tw * 0.93f) return;            // too curly
        float ang = (float) Math.toDegrees(Math.atan2(b[1] - a[1], b[0] - a[0]));
        if (ang > 90 || ang < -90) ang += 180;
        double ra = Math.toRadians(ang);
        float hw = (float) (Math.abs(Math.cos(ra)) * tw + Math.abs(Math.sin(ra)) * size) / 2, hh = (float) (Math.abs(Math.sin(ra)) * tw + Math.abs(Math.cos(ra)) * size) / 2;
        float mx = (a[0] + b[0]) / 2, my = (a[1] + b[1]) / 2;
        if (!free(mx, my, hw * 0.9f, hh * 0.9f)) return;
        Name n = new Name();
        n.t = t; n.x = mx; n.y = my; n.ang = ang; n.size = size; n.hw = hw; n.hh = hh; n.lift = isLift;
        names.add(n);
    }

    private static final class Name { String t; float x, y, ang, size, hw, hh; boolean lift; }
    private final List<Name> names = new ArrayList<>();
    private final List<RectF> busy = new ArrayList<>();          // you, your friends and their distances
    private float slideX, slideY;

    /** Names of lifts and runs, drawn after we know where people are: a name steps aside for a person, or waits. */
    private void drawNames(Canvas c) {
        for (Name n : names) {
            double a = Math.toRadians(n.ang);
            float x = n.x + slideX, y = n.y + slideY, up = n.size * (n.lift ? 0.35f : 0.42f);
            for (float side : new float[]{0, -1.5f, 1.9f, -2.9f}) {
                float qx = x - (float) Math.sin(a) * side * n.size, qy = y + (float) Math.cos(a) * side * n.size;
                if (hits(qx, qy, n.hw * 0.92f, n.hh * 0.92f)) continue;
                c.save();
                c.rotate(n.ang, qx, qy);
                label(c, n.t, qx, qy - up, n.size, n.lift ? Ui.tint(Ui.light ? 0xFF22272C : 0xFFFFE9A8) : Ui.T1);
                c.restore();
                break;
            }
        }
    }
    private boolean hits(float x, float y, float hw, float hh) {
        for (RectF r : busy) if (r.intersects(x - hw, y - hh, x + hw, y + hh)) return true;
        return false;
    }

    private final java.util.HashMap<Integer, float[]> seats = new java.util.HashMap<>();

    /** Where each friend's distance goes: below them, or wherever there is room beside you and the others. */
    private void seatFriends(RadioService s, Location me) {
        seats.clear();
        List<RadioService.Friend> l = new ArrayList<>();
        for (RadioService.Friend f : s.friends()) {
            if (Double.isNaN(f.lat)) continue;
            float x = px(f.lon), y = py(f.lat), r = R * 0.11f;
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) > R * R * 0.70f) continue;
            busy.add(new RectF(x - r, y - r, x + r, y + r));
            l.add(f);
        }
        p.setTypeface(Ui.KEY);
        p.setTextSize(R * 0.075f);
        for (RadioService.Friend f : l) {
            String t = far(f, me);
            if (t.isEmpty()) continue;
            float x = px(f.lon), y = py(f.lat), w = p.measureText(t) / 2 + R * 0.01f, h = R * 0.042f;
            float[][] tries = {{x, y + R * 0.155f}, {x, y - R * 0.155f}, {x + R * 0.13f + w, y}, {x - R * 0.13f - w, y}};
            for (float[] q : tries) if (!hits(q[0], q[1], w, h)) { busy.add(new RectF(q[0] - w, q[1] - h, q[0] + w, q[1] + h)); seats.put(f.id, q); break; }
        }
    }
    private static String far(RadioService.Friend f, Location me) {
        long ageMin = (System.currentTimeMillis() - f.posTime) / 60000;
        return ageMin >= 2 ? ageMin + " min ago" : me == null ? "" : Ui.dist(Ui.meters(me.getLatitude(), me.getLongitude(), f.lat, f.lon));
    }

    private void drawMeet(Canvas c, RadioService s) {
        Note m = s.group.meet.active(android.os.SystemClock.elapsedRealtime());
        if (m != null) Ui.diamond(c, p, px(m.lon), py(m.lat), R * 0.07f, Ui.ACCENT, Ui.T1);
    }

    /** The way ahead: a wide light line with your colour inside, unlike any run. Dashed where it is only a direction. */
    private void drawWay(Canvas c, Nav n, Location me) {
        if (!n.active()) return;
        Guide.Follow f = n.follow();
        path.reset();
        if (f == null) {
            if (n.searching() || me == null) return;
            path.moveTo(px(me.getLongitude()), py(me.getLatitude()));
            path.lineTo(px(n.lon()), py(n.lat()));
        } else for (int i = f.step; i < f.r.steps.size(); i++) {
            float[] m = f.r.steps.get(i).m;
            for (int k = 0; k + 1 < m.length; k += 2) {
                float x = px(f.g.lon(m[k])), y = py(f.g.lat(m[k + 1]));
                if (k == 0 && i == f.step) path.moveTo(x, y); else path.lineTo(x, y);
            }
        }
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        if (f == null) p.setPathEffect(new android.graphics.DashPathEffect(new float[]{R * 0.06f, R * 0.07f}, 0));
        else stroke(c, ground(), R * 0.082f);
        stroke(c, Ui.T1, R * 0.062f);
        stroke(c, Ui.ACCENT, R * 0.036f);
        p.setPathEffect(null);
        float x = px(n.lon()), y = py(n.lat());
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.T1);
        c.drawCircle(x, y, R * 0.055f, p);
        p.setColor(Ui.ACCENT);
        c.drawCircle(x, y, R * 0.036f, p);
    }

    // ---- take me there

    private String pickName;
    private double pickLat, pickLon;
    private int pickFriend;

    /** The friend, meeting point, lift or run under the finger. */
    private boolean pick(float x, float y) {
        RadioService s = RadioService.get();
        pickName = null;
        if (s == null || Double.isNaN(cLat)) return false;
        float best = R * 0.13f;
        for (RadioService.Friend f : s.friends()) {
            if (Double.isNaN(f.lat)) continue;
            float d = (float) Math.hypot(px(f.lon) - x, py(f.lat) - y);
            if (d < best) { best = d; pickName = f.name; pickLat = f.lat; pickLon = f.lon; pickFriend = f.id; }
        }
        Note m = s.group.meet.active(android.os.SystemClock.elapsedRealtime());
        if (m != null && Math.hypot(px(m.lon) - x, py(m.lat) - y) < best) { pickName = "Meeting point"; pickLat = m.lat; pickLon = m.lon; pickFriend = 0; return true; }
        if (pickName != null) return true;
        if (pisteM.length != PisteData.lines.size()) return false;
        float mx = offX + (x - cx) * mpp, my = offY - (y - cy) * mpp, reach = R * 0.10f * mpp;
        int at = -1;
        for (int i = 0; i < pisteM.length; i++) {
            PisteData.Line l = PisteData.lines.get(i);
            float[] b = box[i];
            if (l.kind > PisteData.K_LIFT || l.name.isEmpty() || mx < b[0] - reach || mx > b[2] + reach || my < b[1] - reach || my > b[3] + reach) continue;
            float d = Guide.away(pisteM[i], mx, my);
            if (d < reach) { reach = d; at = i; }
        }
        if (at < 0) return false;
        DirectionsActivity.Place q = DirectionsActivity.place(PisteData.lines.get(at), null);
        pickName = q.name; pickLat = q.lat; pickLon = q.lon; pickFriend = 0;
        return true;
    }

    /** What to do next and how far, on a plate you can press. */
    private void guide(Canvas c, Nav n, float dy) {
        String far = n.far().toUpperCase(Locale.ROOT);
        Ui.text(c, p, n.title().toUpperCase(Locale.ROOT), cx, cy - R * 0.79f + dy, R * 0.082f, Ui.T1, Ui.KEY, R * 0.92f);
        float w = Ui.text(c, p, far.isEmpty() ? "..." : far, cx + R * 0.09f, cy - R * 0.65f + dy, R * 0.16f, Ui.T1, Ui.KEY, R * 0.6f);
        if (!far.isEmpty()) Ui.turn(c, p, cx - w / 2 - R * 0.04f, cy - R * 0.65f + dy, R * 0.13f, Ui.T1, n.turn());
    }

    private void peak(Canvas c, float[] m, String name) {
        float x = cx + (m[0] - offX) / mpp, y = cy - (m[1] - offY) / mpp, q = R * 0.032f;
        p.setTypeface(Ui.KEY);
        p.setTextSize(R * 0.07f);
        String t = name.toUpperCase(Locale.ROOT);
        if (!free(x, y - q, p.measureText(t) / 2, R * 0.07f)) return;
        path.reset();
        path.moveTo(x, y - q); path.lineTo(x + q, y + q * 0.7f); path.lineTo(x - q, y + q * 0.7f); path.close();
        stroke(c, ground(), 4f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.T1);
        c.drawPath(path, p);
        label(c, t, x, y - q - R * 0.02f, R * 0.07f, Ui.T1);
    }

    /** Heights written on the 100 m contours, a few per screen. */
    private void heights(Canvas c) {
        if (!full && mpp > 8) return;
        float inv = 1f / mpp;
        int n = 0, max = full ? 5 : 2;
        p.setTypeface(Ui.KEY);
        p.setTextSize(R * 0.055f);
        for (int i = 0; i < idxLevel.length && n < max; i += 7) {
            float x = cx + (contourIdx[i * 4] - offX) * inv, y = cy - (contourIdx[i * 4 + 1] - offY) * inv;
            if (Math.abs(x - cx) > R * 0.6f || Math.abs(y - cy) > R * 0.5f || !free(x, y, R * 0.16f, R * 0.13f)) continue;
            float dx = contourIdx[i * 4 + 2] - contourIdx[i * 4], dy = -(contourIdx[i * 4 + 3] - contourIdx[i * 4 + 1]);
            float ang = (float) Math.toDegrees(Math.atan2(dy, dx));
            if (ang > 90 || ang < -90) ang += 180;
            c.save();
            c.rotate(ang, x, y);
            label(c, String.valueOf(idxLevel[i]), x, y + R * 0.02f, R * 0.055f, contour(0xFF000000));
            c.restore();
            n++;
        }
    }

    /** Metre coordinates to screen segments, culling off-screen ones. Only adds and multiplies. */
    private int projectM(float[] m, int len) {
        int need = (len / 2) * 4;
        if (seg.length < need) seg = new float[need];
        int k = 0;
        float w = getWidth(), h = getHeight(), inv = 1f / mpp;
        float x0 = cx + (m[0] - offX) * inv, y0 = cy - (m[1] - offY) * inv;
        for (int i = 2; i < len; i += 2) {
            float x1 = cx + (m[i] - offX) * inv, y1 = cy - (m[i + 1] - offY) * inv;
            boolean off = (x0 < 0 && x1 < 0) || (x0 > w && x1 > w) || (y0 < 0 && y1 < 0) || (y0 > h && y1 > h);
            if (!off) { seg[k++] = x0; seg[k++] = y0; seg[k++] = x1; seg[k++] = y1; }
            x0 = x1;
            y0 = y1;
        }
        return k;
    }

    private void drawTrack(Canvas c, Tracker t) {
        int n = t.n;
        if (n < 2) return;
        if (n < trackDone) trackDone = 0;                   // track was reset or thinned
        if (trackM.length < n * 2) trackM = java.util.Arrays.copyOf(trackM, n * 2 + 1024);
        for (int i = trackDone; i < n; i++) {               // convert only the new points
            trackM[2 * i] = (float) ((t.lon[i] - oLon) * kx0);
            trackM[2 * i + 1] = (float) ((t.lat[i] - oLat) * 110540);
        }
        trackDone = n;
        int k = projectM(trackM, n * 2);
        p.setStyle(Paint.Style.STROKE);
        if (k == 0) return;
        p.setColor(ground());                               // your line: main text colour with a casing, so it reads over any run
        p.setStrokeWidth(R * 0.034f);
        c.drawLines(seg, 0, k, p);
        p.setColor(Ui.T1);
        p.setStrokeWidth(R * 0.016f);
        c.drawLines(seg, 0, k, p);
    }

    /** Range rings round you: read distance at a glance. */
    private void drawRings(Canvas c, Location me) {
        float[] steps = {100, 250, 500, 1000, 2500, 5000};
        float step = steps[steps.length - 1];
        for (float st : steps) if (st / mpp >= R * 0.32f) { step = st; break; }
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        float mx = px(me.getLongitude()), my = py(me.getLatitude());
        p.setColor((Ui.T1 & 0x00FFFFFF) | 0x90000000);
        if (dash == null) dash = new android.graphics.DashPathEffect(new float[]{R * 0.02f, R * 0.02f}, 0);
        p.setPathEffect(dash);
        for (int k = 1; k <= 2; k++) c.drawCircle(mx, my, step * k / mpp, p);
        p.setPathEffect(null);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTypeface(Ui.MED);
        p.setTextSize(R * 0.065f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.T3);
        c.drawText(Ui.dist(step), mx + step / mpp * 0.71f + R * 0.01f, my - step / mpp * 0.71f, p);
        p.setTextAlign(Paint.Align.CENTER);
    }

    /** Friends as diamonds with callsign and distance; off-screen friends as pointers on the rim. */
    private void drawFriends(Canvas c, RadioService s, Location me, boolean rim) {
        long now = System.currentTimeMillis();
        for (RadioService.Friend f : s.friends()) {
            if (Double.isNaN(f.lat)) continue;
            float x = px(f.lon), y = py(f.lat);
            boolean stale = now - f.posTime >= 120_000;
            int col = stale ? Ui.T3 : Ui.tint(Prefs.COLORS[Math.floorMod(f.colorIdx, Prefs.COLORS.length)]);
            float dx = x - cx, dy = y - cy;
            boolean out = dx * dx + dy * dy > R * R * 0.70f;
            if (out != rim) continue;
            String initial = f.name.isEmpty() ? "?" : f.name.substring(0, 1).toUpperCase(Locale.ROOT);
            if (out) {                                        // that way: same dot as on the talk screen, no label to clutter the map
                float d = (float) Math.hypot(dx, dy);
                Ui.person(c, p, cx + dx / d * R * 0.90f, cy + dy / d * R * 0.90f, R * 0.075f, col, initial, !stale);
                continue;
            }
            Ui.person(c, p, x, y, R * 0.085f, col, initial, !stale);
            float[] at = seats.get(f.id);
            if (at != null) label(c, far(f, me), at[0], at[1] + R * 0.027f, R * 0.075f, Ui.T1);
        }
    }

    private void drawMe(Canvas c, Location me) {
        float x = px(me.getLongitude()), y = py(me.getLatitude());
        if (me.hasAccuracy()) {
            p.setStyle(Paint.Style.FILL);
            p.setColor((Ui.ACCENT & 0x00FFFFFF) | 0x22000000);
            c.drawCircle(x, y, Math.min(R, me.getAccuracy() / mpp), p);
        }
        boolean moving = me.hasBearing() && me.hasSpeed() && me.getSpeed() > 1.5f;
        float r = R * 0.075f;
        for (int pass = 0; pass < 3; pass++) {               // dark edge, white body, your colour: stands out over any run
            float k = pass == 0 ? r * 1.25f : pass == 1 ? r : r * 0.58f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(pass == 0 ? 0xFF000000 : pass == 1 ? 0xFFFFFFFF : Ui.tint(Prefs.COLORS[Prefs.myColorIdx(getContext())]));
            if (moving && pass < 2) {                         // a point showing which way you are heading
                c.save();
                c.rotate(me.getBearing(), x, y);
                path.reset();
                path.moveTo(x - k * 0.86f, y - k * 0.5f);
                path.lineTo(x, y - k * 1.95f);
                path.lineTo(x + k * 0.86f, y - k * 0.5f);
                path.close();
                c.drawPath(path, p);
                c.restore();
            }
            c.drawCircle(x, y, k, p);
        }
    }

    private static final float TOP = 0.54f, BOT = 0.60f;       // inner edges of the top and bottom blocks

    private boolean needMap(Location me) {
        if (away) return false;
        if (me == null) return PisteData.lines.isEmpty() && PisteData.elev == null;
        return !PisteData.near(me.getLatitude(), me.getLongitude()) || (PisteData.lines.isEmpty() && PisteData.elev == null);
    }

    private final float[] keys = new float[8 * 4];           // where the keys were last drawn, for press feedback
    private int keyCount;
    private float touchX = -1, touchY = -1;

    /** A key on the map. Returns how far its legend has sunk. */
    private float key(Canvas c, float l, float t, float r, float b, float cut, float depth, int face) {
        if (keyCount < 8) { int i = keyCount++ * 4; keys[i] = l; keys[i + 1] = t; keys[i + 2] = r; keys[i + 3] = b; }
        return Key.plate(c, p, l, t, r, b, cut, depth, face, touchX >= l && touchX <= r && touchY >= t && touchY <= b);
    }

    private boolean onKey(float x, float y) {
        for (int i = 0; i < keyCount * 4; i += 4) if (x >= keys[i] && y >= keys[i + 1] && x <= keys[i + 2] && y <= keys[i + 3]) return true;
        return false;
    }

    private static final long KEYS_MS = 5_000;
    private long keysUntil = android.os.SystemClock.uptimeMillis() + KEYS_MS;

    /** The keys step aside after a few seconds, so the map has the whole glass. Any touch brings them back. */
    private boolean keysShown() { return android.os.SystemClock.uptimeMillis() < keysUntil; }
    private void showKeys() {
        keysUntil = android.os.SystemClock.uptimeMillis() + KEYS_MS;
        removeCallbacks(redraw);
        postDelayed(redraw, KEYS_MS + 50);
        invalidate();
    }
    private final Runnable redraw = this::invalidate;
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); showKeys(); }

    /** "ON SKYLINE", "AT GONDOLA ADAM", or "" */
    private String where(Location me) {
        if (me == null || pisteM.length != PisteData.lines.size() || Double.isNaN(oLat)) return "";
        float x = (float) ((me.getLongitude() - oLon) * kx0), y = (float) ((me.getLatitude() - oLat) * 110540), best = 45;
        PisteData.Line at = null;
        for (int i = 0; i < pisteM.length; i++) {
            PisteData.Line l = PisteData.lines.get(i);
            float[] b = box[i], m = pisteM[i];
            if (l.kind > PisteData.K_LIFT || l.name.isEmpty() || x < b[0] - best || x > b[2] + best || y < b[1] - best || y > b[3] + best) continue;
            for (int k = 0; k + 3 < m.length; k += 2) {
                float dx = m[k + 2] - m[k], dy = m[k + 3] - m[k + 1], n = dx * dx + dy * dy, u = n == 0 ? 0 : Math.max(0, Math.min(1, ((x - m[k]) * dx + (y - m[k + 1]) * dy) / n));
                float d = (float) Math.hypot(m[k] + u * dx - x, m[k + 1] + u * dy - y) + (l.kind == PisteData.K_LIFT ? 12 : 0);
                if (d < best) { best = d; at = l; }
            }
        }
        return at == null ? "" : ((at.kind == PisteData.K_LIFT ? "AT " : "ON ") + at.name).toUpperCase(Locale.ROOT);
    }

    private void drawOverlay(Canvas c, Tracker t, Location me) {
        Context ctx = getContext();
        boolean tracking = t != null && t.on;
        String place = where(me);
        if (!keysShown() && msg == null && !needMap(me) && !Double.isNaN(cLat)) {
            keyCount = 0;
            String s = tracking ? Prefs.speedNum(ctx, t.kmh) + " " + Prefs.speedUnit(ctx) : "";
            RadioService w = RadioService.get();
            if (w != null && w.trail.nav.active()) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.BG);
                c.drawRoundRect(cx - R * 0.56f, cy - R * 0.88f, cx + R * 0.56f, cy - R * 0.54f, R * 0.10f, R * 0.10f, p);
                guide(c, w.trail.nav, 0);
                return;
            }
            if (!s.isEmpty()) label(c, s, cx, cy - R * 0.74f, R * 0.17f, Ui.T1);
            if (!place.isEmpty()) label(c, place, cx, cy - R * (s.isEmpty() ? 0.78f : 0.62f), R * 0.085f, Ui.T1);
            return;
        }
        float w = getWidth(), h = getHeight();

        // ---- keys floating on the map, which runs to the edge of the glass
        int fill = tracking ? Ui.LIVE : Ui.ACCENT;
        keyCount = 0;
        float dTop = key(c, cx - R * 0.56f, cy - R * 0.87f, cx + R * 0.56f, cy - R * TOP, R * 0.10f, R * 0.04f, Ui.S1);
        float dRec = key(c, cx - R * 0.52f, cy + R * BOT, cx - R * 0.02f, cy + R * 0.86f, R * 0.09f, R * 0.05f, tracking ? fill : Ui.S2);
        float dFind = key(c, cx + R * 0.02f, cy + R * BOT, cx + R * 0.52f, cy + R * 0.86f, R * 0.09f, R * 0.05f, Ui.ACCENT);

        // ---- top: speed while recording, else what the map shows
        String big, small;
        if (tracking) {
            big = Prefs.speedNum(ctx, t.kmh) + " " + Prefs.speedUnit(ctx);
            double alt = t.altitude();
            small = !place.isEmpty() ? place : Double.isNaN(alt) ? "NO ALTITUDE YET" : Prefs.vert(ctx, alt) + " HIGH";
        } else if (away) {
            big = PisteData.packName;
            small = "CHANGE MAP";
        } else {
            big = "TODAY";
            small = !place.isEmpty() ? place : PisteData.packName != null ? PisteData.packName.toUpperCase(Locale.ROOT) : "TAP FOR STATS";
        }
        RadioService sv = RadioService.get();
        if (sv != null && sv.trail.nav.active()) guide(c, sv.trail.nav, dTop);
        else {
            Ui.text(c, p, small, cx, cy - R * 0.79f + dTop, R * 0.07f, Ui.T2, Ui.MONO, R * 0.9f);
            Ui.text(c, p, big.toUpperCase(Locale.ROOT), cx, cy - R * 0.66f + dTop, R * 0.14f, Ui.T1, Ui.KEY, R * 1.0f);
        }

        // ---- a message, or the offer to load runs
        String m = msg != null ? msg : needMap(me) ? (me == null ? "PICK A RESORT" : "LOAD TRAIL MAP") : null;
        if (m != null) {
            boolean action = msg == null;
            Key.plate(c, p, cx - R * 0.70f, cy - R * 0.50f, cx + R * 0.70f, cy - R * 0.24f, R * 0.06f, R * 0.03f, action ? Ui.S3 : Ui.S2, false);
            Ui.text(c, p, m, cx, cy - R * 0.385f, R * (action ? 0.13f : 0.085f), Ui.T1, action ? Ui.KEY : Ui.KEY, R * 1.25f);
        }
        else if (pickName != null) {
            float d = key(c, cx - R * 0.70f, cy - R * 0.51f, cx + R * 0.70f, cy - R * 0.21f, R * 0.08f, R * 0.045f, Ui.ACCENT);
            Ui.text(c, p, "TAKE ME TO", cx, cy - R * 0.445f + d, R * 0.068f, Ui.ON_ACCENT, Ui.MED, 0);
            Ui.text(c, p, pickName.toUpperCase(Locale.ROOT), cx, cy - R * 0.33f + d, R * 0.125f, Ui.ON_ACCENT, Ui.KEY, R * 1.24f);
        }
        if (Double.isNaN(cLat)) Ui.text(c, p, "Waiting for GPS", cx, cy + R * 0.1f, R * 0.09f, Ui.T2, Ui.MED, 0);

        // ---- zoom, on the sides
        for (int i = -1; i <= 1; i += 2) {
            float x = cx + i * R * 0.80f, hw = R * 0.12f, hh = R * 0.15f;
            float dz = key(c, x - hw, cy - hh, x + hw, cy + hh, R * 0.05f, R * 0.045f, Ui.S2);
            Ui.plusMinus(c, p, x, cy - R * 0.022f + dz, R * 0.17f, Ui.T1, i > 0);
        }

        // ---- back to you (or to the resort) after dragging
        if (!follow) {
            float bw = R * 0.36f, by = cy + R * 0.44f, bh = R * 0.10f;
            float dr = key(c, cx - bw, by - bh, cx + bw, by + bh + R * 0.045f, R * 0.05f, R * 0.045f, Ui.S2);
            Ui.text(c, p, away ? "RESET" : "FIND ME", cx, by + dr, R * 0.105f, Ui.T1, Ui.KEY, 0);
        }

        // ---- bottom: record
        long sec = tracking ? t.elapsedMs() / 1000 : 0;
        String label = tracking ? String.format(Locale.US, "%d:%02d", sec / 3600, (sec / 60) % 60) : "REC";
        int col = tracking ? Ui.onColor(fill) : Ui.T1;
        float lx = cx - R * 0.245f, ly = cy + R * 0.705f + dRec, w2 = Ui.text(c, p, label, lx, ly, R * 0.125f, col, Ui.KEY, R * 0.30f);
        p.setStyle(Paint.Style.FILL);                      // a dot to record, a square to stop
        p.setColor(tracking ? col : Ui.LIVE);
        float mx = lx - w2 / 2 - R * 0.045f, q = R * 0.024f;
        if (tracking) c.drawRect(mx - q, ly - q, mx + q, ly + q, p); else c.drawCircle(mx, ly, q, p);
        Ui.text(c, p, "FIND", cx + R * 0.27f, cy + R * 0.705f + dFind, R * 0.125f, Ui.ON_ACCENT, Ui.KEY, R * 0.4f);
    }

    private void drawStats(Canvas c, Tracker t) {
        Context ctx = getContext();
        android.graphics.Bitmap bd = Ui.backdrop(getWidth(), getHeight());
        if (bd != null) c.drawBitmap(bd, 0, 0, null); else c.drawColor(Ui.BG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Ui.BG);                                   // a clear panel: numbers never sit on lines
        c.drawRoundRect(cx - R * 0.80f, cy - R * 0.84f, cx + R * 0.80f, cy + R * 0.80f, R * 0.12f, R * 0.12f, p);
        Ui.text(c, p, "TODAY", cx, cy - R * 0.70f, R * 0.16f, Ui.ACCENT_TEXT, Ui.KEY, 0);
        if (t == null || (t.n == 0 && !t.on)) {
            Ui.text(c, p, "Nothing recorded yet", cx, cy - R * 0.06f, R * 0.10f, Ui.T1, Ui.MED, 0);
            Ui.text(c, p, "Press Record on the map", cx, cy + R * 0.10f, R * 0.08f, Ui.T2, Ui.REG, 0);
        } else {
            long min = t.elapsedMs() / 60000;
            String[][] rows = {
                    {"Top speed", Prefs.speedNum(ctx, t.maxKmh) + " " + Prefs.speedUnit(ctx)},
                    {"Runs", String.valueOf(t.runs)},
                    {"Vertical", Prefs.vert(ctx, t.vertM)},
                    {"Distance", Prefs.dist(ctx, t.distM)},
                    {"Time", String.format(Locale.US, "%d:%02d", min / 60, min % 60)},
            };
            float y = cy - R * 0.44f, step = R * 0.22f;
            for (String[] r : rows) {
                float half = (float) Math.sqrt(Math.max(0, R * R - (y - cy) * (y - cy))) * 0.80f;
                p.setStyle(Paint.Style.FILL);
                p.setTypeface(Ui.REG);
                p.setTextSize(R * 0.085f);
                p.setColor(Ui.T2);
                p.setTextAlign(Paint.Align.LEFT);
                c.drawText(r[0], cx - half, y + R * 0.03f, p);
                p.setTypeface(Ui.KEY);
                p.setTextSize(R * 0.15f);
                p.setColor(Ui.T1);
                p.setTextAlign(Paint.Align.RIGHT);
                c.drawText(r[1], cx + half, y + R * 0.05f, p);
                y += step;
            }
            p.setTextAlign(Paint.Align.CENTER);
        }
        Key.plate(c, p, cx - R * 0.34f, cy + R * 0.58f, cx + R * 0.34f, cy + R * 0.82f, R * 0.06f, R * 0.035f, Ui.S2, false);
        Ui.text(c, p, "MAP", cx, cy + R * 0.685f, R * 0.13f, Ui.T1, Ui.KEY, 0);
    }

    // ---------------------------------------------------------------- helpers

    private void label(Canvas c, String t, float x, float y, float size, int color) {
        p.setTextSize(size);
        p.setTypeface(Ui.KEY);
        p.setTextAlign(Paint.Align.CENTER);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5f);
        p.setColor(ground());
        c.drawText(t, x, y, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawText(t, x, y, p);
    }

    // ---------------------------------------------------------------- touch

    private boolean hidden;                                   // this touch only brings the keys back

    private void letGo() {
        if (touchX < 0) return;
        touchX = touchY = -1;
        performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_RELEASE);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                dragging = false;
                hidden = !statsPage && !keysShown() && keyCount == 0;
                showKeys();
                if (!statsPage && onKey(downX, downY)) {
                    touchX = downX;
                    touchY = downY;
                    performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_PRESS);
                    invalidate();
                }
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float x = e.getX(), y = e.getY();
                if (!dragging && Math.hypot(x - downX, y - downY) > 12) { dragging = true; letGo(); }
                if (dragging && !statsPage && !Double.isNaN(cLat)) {
                    follow = false;
                    cLon -= (x - lastX) * mpp / kx;
                    cLat += (y - lastY) * mpp / ky;
                    invalidate();
                }
                lastX = x;
                lastY = y;
                return true;
            }
            case MotionEvent.ACTION_UP:
                letGo();
                if (!dragging && !hidden) tap(e.getX(), e.getY());
                else if (!dragging && Math.abs(downY - cy) < R * 0.5f) pick(downX, downY);
                return true;
            case MotionEvent.ACTION_CANCEL:
                letGo();
                return true;
            default:
                return true;
        }
    }

    private void tap(float x, float y) {
        if (statsPage) { statsPage = false; invalidate(); return; }
        float dy = y - cy, dx = x - cx;
        if (dy > R * BOT) { if (cb != null) { if (dx < 0) cb.onToggleRec(); else cb.onFind(); } return; }
        if (dy < -R * TOP) {
            RadioService w = RadioService.get();
            if (w != null && w.trail.nav.active()) { if (cb != null) cb.onDirections(); return; }
            Tracker t = w == null ? null : w.tracker;
            if (away && (t == null || !t.on)) { if (cb != null) cb.onPickMap(); }
            else statsPage = true;
            invalidate();
            return;
        }
        if (!follow && Math.abs(dy - R * 0.44f) < R * 0.13f && Math.abs(dx) < R * 0.42f) { follow = true; invalidate(); return; }
        if (msg == null && dy < -R * 0.19f) {
            Tracker t = RadioService.get() == null ? null : RadioService.get().tracker;
            Location me = t == null ? null : t.fix;
            if (needMap(me)) { if (cb != null) { if (me == null) cb.onPickMap(); else cb.onLoadMap(); } return; }
            if (pickName != null && dy > -R * 0.53f && dy < -R * 0.19f) { String n = pickName; pickName = null; if (cb != null) cb.onGo(n, pickLat, pickLon, pickFriend); invalidate(); return; }
        }
        if (Math.abs(dy) < R * 0.28f && dx < -R * 0.58f) { zoom(1 / 1.6f); return; }
        if (Math.abs(dy) < R * 0.28f && dx > R * 0.58f) { zoom(1.6f); return; }
        pick(x, y);
        invalidate();
    }
}
