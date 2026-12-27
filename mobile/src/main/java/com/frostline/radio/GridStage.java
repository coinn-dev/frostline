package com.frostline.radio;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * The watch's gravity grid, large, and with a job. You are in the middle, up is where the phone points. Every friend sits in
 * their real direction, nearer when they are nearer, and pulls the grid in their colour and in a way of their own (Pull).
 * Closer pulls harder, whoever talks hardest, and the grid ripples round them. It moves only while something moves.
 */
@SuppressLint("ViewConstructor")
final class GridStage extends View {
    static final class Mark { int id, colour; String name, far; float bearing, metres; boolean out, talking; }        // bearing NaN: direction unknown

    private static final class Body {
        Mark m; float x, y, tx, ty, pull, tpull, twist, wide; boolean fresh = true;
    }

    private final PhoneActivity a;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), lit = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float dp;
    private final Map<Integer, Body> bodies = new HashMap<>();
    private final List<Body> order = new ArrayList<>();
    private float heading = Float.NaN, shown = Float.NaN, me, tme;           // me: how hard I pull, more while I talk
    private float calm, tcalm;                              // the watch's own four pulls: strong while nobody is here
    private static final float[][] CALM = {{0.10f, 0.40f, 0.66f, 0.55f}, {0.92f, 0.70f, 0.70f, -0.50f}, {0.86f, 0.26f, -0.50f, 0.35f}, {0.22f, 0.94f, -0.48f, 0.45f}};
    private boolean gravity;                                // off: a straight grid, and nothing moves but the friends
    private boolean on, onAir, moving, hearing;
    private long last, talkedAt;
    private float[] fine = new float[0], bold = new float[0];
    private int nf, nb;
    IntConsumer picked;

    GridStage(PhoneActivity a) {
        super(a);
        this.a = a;
        dp = getResources().getDisplayMetrics().density;
        p.setStrokeCap(Paint.Cap.ROUND);
        lit.setStyle(Paint.Style.STROKE);
        lit.setStrokeCap(Paint.Cap.ROUND);
    }

    static boolean gravity(android.content.Context c) { return Store.sp(c).getBoolean("gravity", true); }

    // ------------------------------------------------------------ what is going on

    void set(boolean on, boolean onAir, List<Mark> marks) {
        this.on = on;
        this.onAir = onAir;
        gravity = gravity(a);
        tme = onAir ? 1 : on ? 0.5f : 0;
        tcalm = marks.isEmpty() ? 1 : 0.35f;
        if (last == 0 && me == 0 && calm == 0) { me = tme; calm = tcalm; }
        hearing = false;
        HashSet<Integer> here = new HashSet<>();
        for (Mark m : marks) {
            here.add(m.id);
            Body b = bodies.computeIfAbsent(m.id, k -> new Body());
            b.m = m;
            b.tpull = Pull.strength(Float.isNaN(m.bearing) ? Float.NaN : m.metres, true, m.out, m.talking);
            b.twist = Pull.twist(m.id);
            b.wide = Pull.reach(m.id);
            hearing |= m.talking;
        }
        bodies.keySet().retainAll(here);
        order.clear();
        order.addAll(bodies.values());
        order.sort((q, r) -> Integer.compare(q.m.id, r.m.id));
        place();
        wake();
    }

    void turn(float h) {
        if (Float.isNaN(h) ? Float.isNaN(heading) : Math.abs(((h - heading) % 360 + 540) % 360 - 180) < 2.5f) return;     // a hand is never quite still
        heading = h;
        if (Float.isNaN(shown)) shown = h;
        wake();
    }

    private float cx() { return getWidth() / 2f; }
    private float cy() { return getHeight() * 0.57f; }
    private float reach() { return Math.min(getWidth() / 2f - 44 * dp, getHeight() * 0.36f); }

    /** Where everybody belongs: direction true, distance squeezed, so 20 m and 2 km both fit. */
    private void place() {
        if (getWidth() == 0) return;
        float r = reach(), near = 62 * dp;
        int lost = 0, i = 0;
        for (Body b : order) if (Float.isNaN(b.m.bearing)) lost++;
        for (Body b : order) {
            double t, d;
            if (Float.isNaN(b.m.bearing)) { t = Math.PI * (0.12 + 0.76 * (i++ + 0.5) / Math.max(1, lost)); d = r; }       // along the bottom
            else {
                t = Math.toRadians(b.m.bearing - (Float.isNaN(shown) ? 0 : shown) - 90);
                d = near + (r - near) * Math.min(1, Math.log1p(b.m.metres / 15) / Math.log1p(1_500 / 15.0));
            }
            b.tx = cx() + (float) (Math.cos(t) * d);
            b.ty = cy() + (float) (Math.sin(t) * d);
        }
        for (int k = 0; k < 8; k++) for (Body b : order) for (Body c : order) {              // no two on top of each other
            if (b == c) continue;
            float dx = c.tx - b.tx, dy = c.ty - b.ty, d = (float) Math.hypot(dx, dy), gap = 66 * dp;
            if (d >= gap) continue;
            if (d < 1) { dx = 1; dy = 0; d = 1; }
            float push = (gap - d) / 2;
            b.tx -= dx / d * push; b.ty -= dy / d * push;
            c.tx += dx / d * push; c.ty += dy / d * push;
        }
        for (Body b : order) {
            b.tx = Math.max(38 * dp, Math.min(getWidth() - 38 * dp, b.tx));
            b.ty = Math.max(118 * dp, Math.min(getHeight() - 46 * dp, b.ty));
            if (b.fresh) { b.x = b.tx; b.y = b.ty; b.pull = b.tpull; b.fresh = false; }
        }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { for (Body b : order) b.fresh = true; place(); }

    private void wake() { if (!moving) { moving = true; last = 0; } invalidate(); }

    /** Eases towards where things belong. @return false once everything is there */
    private boolean step() {
        long now = System.nanoTime();
        float dt = last == 0 ? 0.016f : Math.min(0.05f, (now - last) / 1e9f);
        last = now;
        boolean still = !ValueAnimator.areAnimatorsEnabled();
        float k = still ? 1 : 1 - (float) Math.exp(-dt * 7);
        boolean busy = false;
        if (!Float.isNaN(heading)) {
            float d = ((heading - shown) % 360 + 540) % 360 - 180;
            shown += d * k;
            busy = Math.abs(d) > 0.3f;
            place();
        }
        for (Body b : order) {
            b.x += (b.tx - b.x) * k;
            b.y += (b.ty - b.y) * k;
            b.pull += (b.tpull - b.pull) * k;
            busy |= Math.abs(b.tx - b.x) + Math.abs(b.ty - b.y) > 0.5f || Math.abs(b.tpull - b.pull) > 0.01f;
        }
        me += (tme - me) * k;
        calm += (tcalm - calm) * k;
        busy |= Math.abs(tme - me) + Math.abs(tcalm - calm) > 0.01f;
        if (onAir || hearing) talkedAt = now;
        return busy || gravity && !still && (onAir || hearing);
    }

    // ------------------------------------------------------------ drawing

    private float bx, by;

    /** Pulls a point of the grid towards every body. */
    private void bend(float x, float y, float time) {
        if (!gravity) { bx = x; by = y; return; }
        float ox = x, oy = y, q = 74 * dp, z = 88 * dp;
        for (float[] m : CALM) {
            float dx = x - m[0] * getWidth(), dy = y - m[1] * getHeight(), e = calm * (float) Math.exp(-(dx * dx + dy * dy) / (2 * z * z));
            ox -= e * (m[2] * dx - m[3] * dy);
            oy -= e * (m[2] * dy + m[3] * dx);
        }
        for (int i = -1; i < order.size(); i++) {
            Body b = i < 0 ? null : order.get(i);
            float mx = b == null ? cx() : b.x, my = b == null ? cy() : b.y, s = b == null ? me : b.pull, dx = x - mx, dy = y - my, d2 = dx * dx + dy * dy;
            float w = q * (0.75f + 0.45f * s) * (b == null ? 1 : b.wide), e = (float) Math.exp(-d2 / (2 * w * w));
            float in = 0.74f * s * e, twist = (b == null ? 0.34f : b.twist * 1.25f) * s * e;
            if (b == null ? onAir : b.m.talking) {                                   // rings running outwards
                float d = (float) Math.sqrt(d2), f = (float) Math.exp(-d / (150 * dp));
                in += 0.10f * f * (float) Math.sin(d / (15 * dp) - time * 7) * Math.min(1, d / (40 * dp));
            }
            ox -= in * dx - twist * dy;
            oy -= in * dy + twist * dx;
        }
        bx = ox;
        by = oy;
    }

    private void grid(float time) {
        float cell = 25 * dp, seg = 12.5f * dp, W = getWidth(), H = getHeight(), over = 60 * dp;
        int cols = (int) Math.ceil((W + 2 * over) / cell / 2), rows = (int) Math.ceil((H + 2 * over) / cell / 2) + 1;
        int most = ((2 * cols + 1) * (int) ((H + 2 * over) / seg + 2) + (2 * rows + 1) * (int) ((W + 2 * over) / seg + 2)) * 4;
        if (fine.length < most) { fine = new float[most]; bold = new float[most]; }
        nf = nb = 0;
        for (int dir = 0; dir < 2; dir++) {
            int n = dir == 0 ? cols : rows;
            float end = (dir == 0 ? H : W) + over;
            for (int i = -n; i <= n; i++) {
                float at = (dir == 0 ? cx() : cy()) + i * cell, px = 0, py = 0;
                boolean strong = i % 5 == 0;
                float[] o = strong ? bold : fine;
                int k = strong ? nb : nf;
                boolean first = true;
                for (float t = -over; t <= end; t += seg) {
                    bend(dir == 0 ? at : t, dir == 0 ? t : at, time);
                    if (!first && k + 4 <= o.length) { o[k++] = px; o[k++] = py; o[k++] = bx; o[k++] = by; }
                    px = bx; py = by; first = false;
                }
                if (strong) nb = k; else nf = k;
            }
        }
    }

    @Override protected void onDraw(Canvas c) {
        boolean more = step();
        float time = (System.nanoTime() / 1_000_000 % 1_000_000) / 1000f, W = getWidth(), H = getHeight();
        grid(more ? time : 0);
        p.setStyle(Paint.Style.STROKE);
        p.setColor(on ? a.GRID : Look.mix(a.BG, a.GRID, 0.75f));
        p.setStrokeWidth(1f * dp);
        c.drawLines(fine, 0, nf, p);
        p.setColor(on ? Look.mix(a.GRID, a.GRID_STRONG, 0.75f) : a.GRID);
        p.setStrokeWidth(1.4f * dp);
        c.drawLines(bold, 0, nb, p);
        if (onAir) glow(c, cx(), cy(), 190 * dp, RadioTab.LIVE);
        for (Body b : order) if (!b.m.out && (gravity || b.m.talking)) glow(c, b.x, b.y, (b.m.talking ? 210 : 104) * dp, b.m.colour);

        p.setStyle(Paint.Style.FILL);                                               // the grid runs out into the page below
        p.setShader(new android.graphics.LinearGradient(0, H - 64 * dp, 0, H, a.BG & 0xFFFFFF, a.BG, Shader.TileMode.CLAMP));
        c.drawRect(0, H - 64 * dp, W, H, p);
        p.setShader(null);

        me(c);
        for (Body b : order) friend(c, b);
        // about 45 pictures a second look the same as 120 here. In the phone's battery saver, 15
        if (more) postInvalidateDelayed(getContext().getSystemService(android.os.PowerManager.class).isPowerSaveMode() ? 60 : 14); else { moving = false; last = 0; }
    }

    /** The lines near somebody take their colour. */
    private void glow(Canvas c, float x, float y, float r, int col) {
        lit.setShader(new RadialGradient(x, y, r, new int[]{col, col & 0xFFFFFF | 0xB0000000, col & 0xFFFFFF}, new float[]{0, 0.35f, 1}, Shader.TileMode.CLAMP));
        for (int pass = 0; pass < 2; pass++) {
            float[] g = pass == 0 ? fine : bold;
            int n = pass == 0 ? nf : nb;
            lit.setStrokeWidth((pass == 0 ? 1.2f : 1.7f) * dp);
            int from = -1;
            for (int i = 0; i <= n; i += 4) {
                boolean in = i < n && Math.abs(g[i] - x) < r && Math.abs(g[i + 1] - y) < r;
                if (in && from < 0) from = i;
                if (!in && from >= 0) { c.drawLines(g, from, i - from, lit); from = -1; }
            }
        }
        lit.setShader(null);
    }

    private void me(Canvas c) {
        float x = cx(), y = cy(), r = 12 * dp;
        int col = onAir ? RadioTab.LIVE : on ? a.T1 : a.T3;
        p.setStyle(Paint.Style.FILL);
        for (int k = 0; k < 2; k++) {
            float z = k == 0 ? r * 1.42f : r;
            p.setColor(k == 0 ? a.BG : col);
            path.reset();
            path.moveTo(x, y - z * 1.25f); path.lineTo(x + z, y + z); path.lineTo(x, y + z * 0.52f); path.lineTo(x - z, y + z); path.close();
            c.drawPath(path, p);
        }
        if (!Float.isNaN(shown) && on) {                                             // north, on the edge of the ring
            double t = Math.toRadians(-shown - 90);
            float d = reach() + 26 * dp, nx = x + (float) Math.cos(t) * d, ny = y + (float) Math.sin(t) * d;
            if (ny > 110 * dp) words(c, "N", nx, ny + 5 * dp, 13, a.T2, PhoneActivity.KEY);
        }
    }

    private void friend(Canvas c, Body b) {
        float r = (b.m.talking ? 25 : 20) * dp;
        p.setStyle(Paint.Style.FILL);
        p.setColor(a.BG);
        c.drawCircle(b.x, b.y, r + 4 * dp, p);
        p.setColor(b.m.out ? a.S1 : b.m.colour);
        c.drawCircle(b.x, b.y, r, p);
        int ink = Look.on(b.m.colour);
        if (b.m.out) {                                                              // a ring: not in range
            ink = Look.asText(b.m.colour, a.S1);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * dp);
            p.setColor(ink);
            c.drawCircle(b.x, b.y, r - 1.5f * dp, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(PhoneActivity.KEY);
        p.setTextSize(r * 1.05f);
        p.setColor(ink);
        c.drawText(b.m.name.isEmpty() ? "?" : b.m.name.substring(0, 1).toUpperCase(Locale.ROOT), b.x, b.y + r * 0.37f, p);
        words(c, b.m.name, b.x, b.y + r + 18 * dp, 15, a.T1, PhoneActivity.KEY);
        if (!b.m.far.isEmpty()) words(c, b.m.far, b.x, b.y + r + 33 * dp, 12.5f, a.T2, PhoneActivity.MED);
    }

    private void words(Canvas c, String s, float x, float y, float size, int col, android.graphics.Typeface f) {
        p.setTypeface(f);
        p.setTextSize(size * getResources().getDisplayMetrics().scaledDensity);
        p.setTextAlign(Paint.Align.CENTER);
        float half = p.measureText(s) / 2 + 4 * dp;
        x = Math.max(half, Math.min(getWidth() - half, x));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(5 * dp);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(a.BG);
        c.drawText(s, x, y, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(col);
        c.drawText(s, x, y, p);
    }

    // ------------------------------------------------------------ touch

    @SuppressLint("ClickableViewAccessibility")                                     // the same friends are listed below as ordinary buttons
    @Override public boolean onTouchEvent(MotionEvent e) {
        Body best = null;
        float d = 40 * dp;
        for (Body b : order) { float q = (float) Math.hypot(e.getX() - b.x, e.getY() - b.y); if (q < d) { d = q; best = b; } }
        if (best == null) return false;
        if (e.getActionMasked() == MotionEvent.ACTION_UP && picked != null) { playSoundEffect(android.view.SoundEffectConstants.CLICK); picked.accept(best.m.id); }
        return true;
    }

    // ------------------------------------------------------------ the still one, behind the other tabs

    /** The watch's own four pulls, on a tall screen. Painted once, quietly: it sits behind text. */
    static android.graphics.Bitmap still(int w, int h, int ground, int line, int strong, float dp, boolean gravity) {
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565);
        Canvas c = new Canvas(b);
        c.drawColor(ground);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        float[][] pull = {{0.12f, 0.20f, 0.62f, 0.55f}, {0.94f, 0.44f, 0.66f, -0.50f}, {0.80f, 0.06f, -0.50f, 0.35f}, {0.20f, 0.82f, -0.48f, 0.45f}};
        float cell = 27 * dp, reach = 96 * dp;
        Path q = new Path();
        for (int pass = 0; pass < 2; pass++) {
            p.setColor(Look.mix(ground, pass == 0 ? line : strong, pass == 0 ? 0.42f : 0.36f));
            p.setStrokeWidth((pass == 0 ? 1 : 1.3f) * dp);
            q.reset();
            for (int dir = 0; dir < 2; dir++) for (int i = -4; i * cell < (dir == 0 ? w : h) + 4 * cell; i++) {
                if ((i % 5 == 0) != (pass == 1)) continue;
                boolean first = true;
                for (float t = -4 * cell; t < (dir == 0 ? h : w) + 4 * cell; t += 10 * dp) {
                    float x = dir == 0 ? i * cell : t, y = dir == 0 ? t : i * cell, ox = x, oy = y;
                    if (gravity) for (float[] m : pull) {
                        float dx = x - m[0] * w, dy = y - m[1] * h, e = (float) Math.exp(-(dx * dx + dy * dy) / (2 * reach * reach));
                        ox -= e * (m[2] * dx - m[3] * dy);
                        oy -= e * (m[2] * dy + m[3] * dx);
                    }
                    if (first) q.moveTo(ox, oy); else q.lineTo(ox, oy);
                    first = false;
                }
            }
            c.drawPath(q, p);
        }
        return b;
    }
}
