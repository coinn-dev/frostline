package com.frostline.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/**
 * The day card's moment: your route, coloured by speed from cold slate to patrol orange to white-hot.
 * Lift rides (slow climbs) are thin grey, like lifts on the trail map.
 */
public class RouteView extends View {
    private int slow, mid, fast, lift, ground, ink, dim;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF rf = new RectF();
    private double[] pts = new double[0];
    private float top = 1;

    public RouteView(Context c) {
        super(c);
        p.setStrokeCap(Paint.Cap.ROUND);
    }

    /** Slow runs fade into the background, fast ones reach the main colour and then the text colour. */
    void setColours(int bg, int text, int muted, int accent) {
        ground = bg; ink = text; dim = muted; mid = accent;
        slow = Look.mix(bg, accent, 0.45f);
        fast = Look.mix(accent, text, 0.75f);
        lift = muted;
    }

    void setDay(GpxStats g) {
        pts = g.pts;
        top = Math.max(20f, g.topKmh);
        invalidate();
    }

    int speedColor(float t) {
        t = Math.max(0, Math.min(1, t));
        return t < 0.6f ? lerp(slow, mid, t / 0.6f) : lerp(mid, fast, (t - 0.6f) / 0.4f);
    }

    private static int lerp(int a, int b, float t) {
        int r = (int) (((a >> 16) & 255) + (((b >> 16) & 255) - ((a >> 16) & 255)) * t);
        int g = (int) (((a >> 8) & 255) + (((b >> 8) & 255) - ((a >> 8) & 255)) * t);
        int bl = (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), d = getResources().getDisplayMetrics().density;
        rf.set(0, 0, w, h);
        clip.reset();
        clip.addRoundRect(rf, 4 * d, 4 * d, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        c.drawColor(ground);
        int n = pts.length / 4;
        if (n < 2) {
            p.setColor(dim);
            p.setTextSize(13 * d);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("No route recorded", w / 2, h / 2, p);
            c.restore();
            return;
        }
        double minLa = 90, maxLa = -90, minLo = 180, maxLo = -180;
        for (int i = 0; i < n; i++) {
            minLa = Math.min(minLa, pts[4 * i]); maxLa = Math.max(maxLa, pts[4 * i]);
            minLo = Math.min(minLo, pts[4 * i + 1]); maxLo = Math.max(maxLo, pts[4 * i + 1]);
        }
        double kx = Math.cos(Math.toRadians((minLa + maxLa) / 2));
        double spanX = Math.max(1e-6, (maxLo - minLo) * kx), spanY = Math.max(1e-6, maxLa - minLa);
        float pad = 20 * d;
        double scale = Math.min((w - 2 * pad) / spanX, (h - 2 * pad) / spanY);
        float ox = (float) ((w - spanX * scale) / 2), oy = (float) ((h - spanY * scale) / 2);

        // tactical frame: metric grid, north marker, scale bar
        double mPerPx = 110540 / scale;
        double[] steps = {100, 250, 500, 1000, 2000, 5000};
        double step = steps[steps.length - 1];
        for (double st : steps) if (st / mPerPx >= 48 * d) { step = st; break; }
        float gpx = (float) (step / mPerPx);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1);
        p.setColor((ink & 0x00FFFFFF) | 0x18000000);
        for (float gx = ox % gpx; gx < w; gx += gpx) c.drawLine(gx, 0, gx, h, p);
        for (float gy = oy % gpx; gy < h; gy += gpx) c.drawLine(0, gy, w, gy, p);
        p.setStyle(Paint.Style.FILL);
        p.setTypeface(android.graphics.Typeface.create("monospace", android.graphics.Typeface.BOLD));
        p.setTextSize(11 * d);
        p.setTextAlign(Paint.Align.CENTER);
        p.setColor(ink);
        c.drawText("N", w - 14 * d, 18 * d, p);
        p.setColor(dim);
        p.setStrokeWidth(1.5f * d);
        c.drawLine(10 * d, h - 10 * d, 10 * d + gpx, h - 10 * d, p);
        c.drawLine(10 * d, h - 13 * d, 10 * d, h - 7 * d, p);
        c.drawLine(10 * d + gpx, h - 13 * d, 10 * d + gpx, h - 7 * d, p);
        p.setTypeface(android.graphics.Typeface.MONOSPACE);
        p.setTextSize(10 * d);
        p.setTextAlign(Paint.Align.LEFT);
        c.drawText(step >= 1000 ? (int) (step / 1000) + " km" : (int) step + " m", 14 * d + gpx, h - 7 * d, p);

        p.setStyle(Paint.Style.STROKE);
        for (int pass = 0; pass < 2; pass++) {              // lifts underneath, runs on top
            for (int i = 1; i < n; i++) {
                boolean up = pts[4 * i + 3] > 0.5;
                if ((pass == 0) != up) continue;
                float x0 = ox + (float) ((pts[4 * (i - 1) + 1] - minLo) * kx * scale);
                float y0 = oy + (float) ((maxLa - pts[4 * (i - 1)]) * scale);
                float x1 = ox + (float) ((pts[4 * i + 1] - minLo) * kx * scale);
                float y1 = oy + (float) ((maxLa - pts[4 * i]) * scale);
                if (up) { p.setColor(lift); p.setStrokeWidth(1.5f * d); }
                else { p.setColor(speedColor((float) (pts[4 * i + 2] / top))); p.setStrokeWidth(3f * d); }
                c.drawLine(x0, y0, x1, y1, p);
            }
        }
        // start and finish
        p.setStyle(Paint.Style.FILL);
        p.setColor(ink);
        c.drawCircle(ox + (float) ((pts[1] - minLo) * kx * scale), oy + (float) ((maxLa - pts[0]) * scale), 3.5f * d, p);
        c.restore();
    }
}
