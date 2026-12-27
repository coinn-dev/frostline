package com.frostline.radio;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * A hardware key: a rounded cap standing on its own darker base. Pressing it pushes the cap down onto the base.
 * The same class draws every button and panel on watch and phone.
 */
final class Key extends Drawable {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    int face, edge, edgeW;
    private final float cut;
    private boolean pressed;

    Key(int face, int edge, int edgeW, float cut) {
        this.face = face;
        this.edge = edge;
        this.edgeW = edgeW;
        this.cut = cut;
    }

    Key(int face, float cut) { this(face, 0, 0, cut); }

    static int down(int face) { return Look.lum(face) > 0.25 ? Look.mix(face, 0xFF000000, 0.22f) : Look.mix(face, 0xFFFFFFFF, 0.14f); }

    static Path outline(float l, float t, float r, float b, float k) {
        PATH.reset();
        PATH.addRoundRect(l, t, r, b, k, k, Path.Direction.CW);
        return PATH;
    }

    static final float TRAVEL = 0.78f;                       // how much of its height a key sinks when pressed

    /**
     * One key: a matte cap with a flat face, a crisp top edge and a solid side you can see the height of. Three plain
     * rounded rectangles: no gradients, blur, layers or animation. depth = height of the cap; its face is the area above
     * that. Returns how far the face has sunk, so the legend can move with it.
     */
    static float plate(Canvas c, Paint p, float l, float t, float r, float b, float cut, float depth, int face, boolean down) {
        float d = down ? depth * TRAVEL : 0, w = Math.max(1f, depth * 0.11f);
        double lum = Look.lum(face);
        if (down) face = lum > 0.8 ? Look.mix(face, 0xFF000000, 0.04f) : lum > 0.12 ? Look.mix(face, 0xFF000000, 0.10f) : Look.mix(face, 0xFFFFFFFF, 0.06f);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Look.mix(face, 0xFF000000, lum > 0.12 ? 0.40f : 0.52f));
        c.drawRoundRect(l, t + d, r, b, cut, cut, p);
        p.setColor(Look.mix(face, 0xFFFFFFFF, down ? 0 : lum > 0.12 ? 0.34f : 0.17f));
        c.drawRoundRect(l, t + d, r, b - depth + d, cut, cut, p);
        p.setColor(face);
        c.drawRoundRect(l, t + d + w, r, b - depth + d, cut, cut, p);
        return d;
    }

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        if (cut <= 0) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(pressed ? down(face) : face);
            c.drawRect(b, p);
            return;
        }
        if (getCallback() instanceof android.view.View && (!((android.view.View) getCallback()).isClickable() || getCallback() instanceof android.widget.EditText)) {
            float h = edgeW / 2f;                            // a panel or a text box, not a button: flat, so only things you can press stand up
            p.setStyle(Paint.Style.FILL);
            p.setColor(face);
            c.drawRoundRect(b.left, b.top, b.right, b.bottom, cut, cut, p);
            if (edgeW > 0) {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(edgeW);
                p.setColor(edge);
                c.drawRoundRect(b.left + h, b.top + h, b.right - h, b.bottom - h, cut, cut, p);
            }
            return;
        }
        float depth = depth();
        c.save();
        if (pressed && getCallback() instanceof android.view.View) c.translate(0, -depth * TRAVEL);     // the view itself has moved down by this much
        plate(c, p, b.left, b.top, b.right, b.bottom, Math.min(cut, b.height() / 3f), depth, face, pressed);
        if (edgeW > 0) {
            float h = edgeW / 2f, k = Math.min(cut, b.height() / 3f), d = pressed ? depth * TRAVEL : 0;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(edgeW);
            p.setColor(edge);
            c.drawPath(outline(b.left + h, b.top + h + d, b.right - h, b.bottom - h - depth + d, k), p);
        }
        c.restore();
    }

    private float depth() { return Math.max(2f, cut * 0.50f); }

    @Override public boolean isStateful() { return true; }

    @Override protected boolean onStateChange(int[] state) {
        boolean now = false;
        for (int s : state) if (s == android.R.attr.state_pressed) now = true;
        if (now == pressed) return false;
        pressed = now;
        invalidateSelf();
        if (cut > 0 && getCallback() instanceof android.view.View) {       // the legend sinks with the cap; moving a view redraws nothing in it
            android.view.View v = (android.view.View) getCallback();
            v.setTranslationY(now ? depth() * TRAVEL : 0);
            v.performHapticFeedback(now ? android.view.HapticFeedbackConstants.KEYBOARD_PRESS : android.view.HapticFeedbackConstants.KEYBOARD_RELEASE);
        }
        return true;
    }

    @Override public void setAlpha(int a) { }

    @Override public void setColorFilter(ColorFilter f) { p.setColorFilter(f); }

    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
