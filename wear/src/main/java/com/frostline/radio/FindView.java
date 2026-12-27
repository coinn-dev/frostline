package com.frostline.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Locale;

/** One arrow that points at a friend, and how far away they are. The whole screen turns your colour when you face them. */
public class FindView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    String name = "";
    double meters = Double.NaN;      // NaN = no position yet
    float turn = Float.NaN;          // degrees clockwise from the top of the watch to the friend; NaN = no compass
    float error = 10;                // how far off the two GPS positions may be together, in metres
    long ageS;
    boolean noFix, badCompass;

    static final float FACING = 14;

    public FindView(Context c) { super(c); }

    boolean near() { return !Double.isNaN(meters) && meters <= Math.max(12, error); }

    boolean facing() { return !near() && !stale() && !Double.isNaN(meters) && Math.abs(turn) <= FACING; }

    private boolean stale() { return ageS > 60; }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f, R = Math.min(cx, cy);
        boolean has = !Double.isNaN(meters), near = near(), hit = facing() || (near && !stale());
        int bg = hit ? Ui.ACCENT : Ui.BG, ink = hit ? Ui.onColor(Ui.ACCENT) : Ui.T1, soft = hit ? ink : Ui.T2;
        c.drawColor(bg);
        Ui.text(c, p, Ui.call(name), cx, cy - R * 0.78f, R * 0.13f, soft, Ui.KEY, R * 0.95f);
        if (!has) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(R * 0.03f);
            p.setColor(Ui.S3);
            c.drawCircle(cx, cy - R * 0.14f, R * 0.30f, p);
            Ui.text(c, p, noFix ? "FINDING YOU" : "WAITING", cx, cy + R * 0.36f, R * 0.17f, ink, Ui.KEY, R * 1.5f);
            Ui.text(c, p, noFix ? "Stand where you can see the sky" : "Asking their watch where it is", cx, cy + R * 0.55f, R * 0.085f, soft, Ui.REG, R * 1.5f);
            if (!noFix) Ui.text(c, p, "They need Frostline open", cx, cy + R * 0.67f, R * 0.085f, soft, Ui.REG, R * 1.3f);
            return;
        }
        float ay = cy - R * 0.16f;
        if (near) {                                        // GPS can't point any more: say so instead of spinning
            for (int i = 0; i < 3; i++) {
                p.setStyle(i == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
                p.setStrokeWidth(R * 0.035f);
                p.setColor(ink);
                c.drawCircle(cx, ay, R * (0.10f + i * 0.14f), p);
            }
        } else if (Float.isNaN(turn)) {
            Ui.text(c, p, "NO COMPASS", cx, ay, R * 0.14f, soft, Ui.KEY, 0);
        } else {
            if (!hit) {                                    // the gap at the top is where to bring the arrow
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.T3);
                c.drawCircle(cx, ay - R * 0.47f, R * 0.028f, p);
            }
            c.save();
            c.rotate(turn, cx, ay);
            float s = R * 0.42f;
            path.reset();
            path.moveTo(cx, ay - s);
            path.lineTo(cx + s * 0.80f, ay - s * 0.10f);
            path.moveTo(cx, ay - s);
            path.lineTo(cx - s * 0.80f, ay - s * 0.10f);
            path.moveTo(cx, ay - s);
            path.lineTo(cx, ay + s * 0.92f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(R * 0.135f);
            p.setColor(stale() ? Ui.T3 : ink);
            c.drawPath(path, p);
            c.restore();
        }
        Ui.text(c, p, near ? "CLOSE BY" : dist(getContext(), meters), cx, cy + R * 0.47f, R * 0.27f, ink, Ui.KEY, R * 1.5f);
        String s;
        if (stale()) s = "Last seen " + (ageS < 120 ? "1 min" : ageS / 60 + " min") + " ago";
        else if (near) s = "Look around or call them";
        else if (badCompass) s = "Wave your wrist in an 8";
        else if (Float.isNaN(turn)) s = "";
        else s = Math.abs(turn) <= FACING ? "Straight ahead" : Math.abs(turn) > 150 ? "Behind you" : turn > 0 ? "To your right" : "To your left";
        Ui.text(c, p, s, cx, cy + R * 0.70f, R * 0.105f, soft, Ui.MED, R * 1.25f);
    }

    static String dist(Context c, double m) {
        if (Prefs.get(c, Prefs.UNITS) == 1) {
            double ft = m * 3.28084;
            return ft < 1000 ? Math.round(ft / 10) * 10 + " FT" : String.format(Locale.US, "%.1f MI", m / 1609.34);
        }
        return m < 100 ? Math.round(m) + " M" : m < 1000 ? Math.round(m / 10) * 10 + " M" : String.format(Locale.US, "%.1f KM", m / 1000);
    }
}
