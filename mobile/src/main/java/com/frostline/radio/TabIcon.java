package com.frostline.radio;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** The five tab signs and the power sign, drawn as lines on a 24-unit square so they share one weight. */
final class TabIcon extends Drawable {
    static final int POWER = 5;
    private final int which, pill, size, wide, high;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int ink;

    /** pill: the colour behind it, 0 for none. */
    TabIcon(int which, int ink, int pill, float dp) {
        this.which = which; this.ink = ink; this.pill = pill;
        size = Math.round(24 * dp); wide = Math.round(60 * dp); high = Math.round(32 * dp);
    }
    @Override public int getIntrinsicWidth() { return which == POWER ? size : wide; }
    @Override public int getIntrinsicHeight() { return which == POWER ? size : high; }

    @Override public void draw(Canvas c) {
        android.graphics.Rect b = getBounds();
        if (pill != 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(pill);
            c.drawRoundRect(b.left, b.top, b.right, b.bottom, high / 2f, high / 2f, p);
        }
        c.save();
        c.translate(b.exactCenterX() - size / 2f, b.exactCenterY() - size / 2f);
        c.scale(size / 24f, size / 24f);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2.1f);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(ink);
        Path q = new Path();
        switch (which) {
            case 0:                                                     // a voice going out both ways
                c.drawCircle(12, 12, 1.8f, p);
                c.drawArc(6.5f, 6.5f, 17.5f, 17.5f, -45, 90, false, p); c.drawArc(6.5f, 6.5f, 17.5f, 17.5f, 135, 90, false, p);
                c.drawArc(2.5f, 2.5f, 21.5f, 21.5f, -45, 90, false, p); c.drawArc(2.5f, 2.5f, 21.5f, 21.5f, 135, 90, false, p);
                break;
            case 1:                                                     // a snowflake
                for (int i = 0; i < 6; i++) { c.save(); c.rotate(i * 60, 12, 12); c.drawLine(12, 12, 12, 3, p); c.drawLine(12, 6.6f, 9.7f, 4.6f, p); c.drawLine(12, 6.6f, 14.3f, 4.6f, p); c.restore(); }
                break;
            case 2:                                                     // a folded map
                q.moveTo(3, 6.5f); q.lineTo(9, 4); q.lineTo(15, 6.5f); q.lineTo(21, 4); q.lineTo(21, 17.5f); q.lineTo(15, 20); q.lineTo(9, 17.5f); q.lineTo(3, 20); q.close();
                q.moveTo(9, 4); q.lineTo(9, 17.5f); q.moveTo(15, 6.5f); q.lineTo(15, 20);
                break;
            case 3:                                                     // a day's ups and downs
                q.moveTo(2.5f, 19.5f); q.lineTo(9, 7); q.lineTo(12.5f, 13); q.lineTo(15.5f, 9); q.lineTo(21.5f, 19.5f); q.close();
                break;
            case 4:                                                     // sliders
                for (int i = 0; i < 3; i++) { float y = 6 + i * 6, x = i == 1 ? 15 : 8.5f; q.moveTo(3, y); q.lineTo(x - 2.4f, y); q.moveTo(x + 2.4f, y); q.lineTo(21, y); c.drawCircle(x, y, 2.3f, p); }
                break;
            default:
                c.drawArc(4, 5, 20, 21, -60, 300, false, p);
                q.moveTo(12, 2.6f); q.lineTo(12, 11.5f);
        }
        c.drawPath(q, p);
        c.restore();
    }
    @Override public void setAlpha(int a) { }
    @Override public void setColorFilter(ColorFilter f) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
