package com.frostline.radio;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** The logo, alive: the mountain in the app's colour, the waves in the colour of my dot, grey while the radio is off. */
final class Logo extends Drawable {
    static final int GROUND = 0xFF1D1A19, QUIET = 0xFF57514E;
    private static final float[] CAP = {54, 49.5f, 70.4f, 71.5f, 63.5f, 67.7f, 58.6f, 74.9f, 53, 68.1f, 47, 75.5f, 43.2f, 68.3f, 37.6f, 71.5f},
            BODY = {34.4f, 75.8f, 42, 71.7f, 46, 79.6f, 53.2f, 71.4f, 58.9f, 78.3f, 64.6f, 71.2f, 73.6f, 75.8f, 104, 116.6f, 4, 116.6f};
    private final int app, dot, px;
    private final boolean on;

    Logo(int app, int dot, boolean on, int px) { this.app = app; this.dot = dot; this.on = on; this.px = px; }

    /** @param shape what to cut it to, in a 100 by 100 square, or null for a circle */
    static void draw(Canvas c, float x, float y, float size, int app, int dot, boolean on, Path shape) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Path cut = new Path();
        if (shape == null) cut.addCircle(50, 50, 50, Path.Direction.CW); else cut.set(shape);
        Matrix m = new Matrix();
        m.setScale(size / 100, size / 100);
        m.postTranslate(x, y);
        cut.transform(m);
        p.setColor(GROUND);
        c.drawPath(cut, p);
        m.setTranslate(-18, -18);                            // the middle 72 of the icon's 108
        m.postScale(size / 72, size / 72);
        m.postTranslate(x, y);
        Path body = lines(BODY);
        body.transform(m);
        body.op(cut, Path.Op.INTERSECT);                     // smooth at the edge, which clipping isn't
        p.setColor(app);
        c.drawPath(body, p);
        Path cap = lines(CAP);
        cap.transform(m);
        p.setColor(0xFFFFFFFF);
        c.drawPath(cap, p);
        Path waves = new Path();
        for (float r : new float[]{11.6f, 20.4f}) {
            float cy = r < 15 ? 49.4f : 49f, half = r < 15 ? 51.7f : 49f;
            waves.addArc(new RectF(54 - r, cy - r, 54 + r, cy + r), 270 - half, half * 2);
        }
        waves.transform(m);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeWidth(4.4f * size / 72);
        p.setColor(on ? dot : QUIET);
        c.drawPath(waves, p);
    }
    private static Path lines(float[] a) {
        Path p = new Path();
        p.moveTo(a[0], a[1]);
        for (int i = 2; i < a.length; i += 2) p.lineTo(a[i], a[i + 1]);
        p.close();
        return p;
    }

    static Bitmap bitmap(int size, int app, int dot, boolean on, Path shape) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        draw(new Canvas(b), 0, 0, size, app, dot, on, shape);
        return b;
    }

    @Override public void draw(Canvas c) { android.graphics.Rect r = getBounds(); draw(c, r.left, r.top, Math.min(r.width(), r.height()), app, dot, on, null); }
    @Override public int getIntrinsicWidth() { return px; }
    @Override public int getIntrinsicHeight() { return px; }
    @Override public void setAlpha(int a) { }
    @Override public void setColorFilter(ColorFilter f) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
