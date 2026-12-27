package com.frostline.radio;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;

/** A keypad for the private code, for those who want one. Everyone types the same digits once. */
public class CodeActivity extends Activity {
    static final int MIN = Code.MIN, MAX = Code.MOST;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        setContentView(new Pad(this));
    }

    private void save(String code, Pad pad) {
        pad.busy = true;
        pad.invalidate();
        new Thread(() -> {
            boolean ok = true;
            try { Prefs.setCode(getApplicationContext(), code); } catch (java.security.GeneralSecurityException e) { ok = false; }
            final boolean done = ok;
            runOnUiThread(() -> {
                Toast.makeText(this, !done ? "Couldn't save the code" : code.isEmpty() ? "Off: everybody on the channel can talk" : "Only friends with this code now", Toast.LENGTH_LONG).show();
                RadioService s = RadioService.get();
                if (done && s != null) s.regroup();
                finish();
            });
        }).start();
    }

    static final class Pad extends View {
        private static final String[] KEYS = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "DEL", "0", "OK"};
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        String text;
        boolean busy;
        private int down = -1;

        Pad(Context c) { super(c); text = Prefs.code(c); }

        private boolean okOn() { return text.isEmpty() || text.length() >= MIN; }

        /** The pad narrows at top and bottom to stay inside the round glass. */
        private float[] cell(int i) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, R = Math.min(cx, cy), g = R * 0.035f, h = R * 0.265f, top = cy - R * 0.44f;
            int row = i / 3, col = i % 3;
            float w = R * (row == 3 ? 0.36f : 0.50f), x = cx + (col - 1) * (w + g), y = top + row * (h + g);
            return new float[]{x - w / 2, y, x + w / 2, y + h};
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, R = Math.min(cx, cy);
            c.drawColor(Ui.BG);
            Ui.text(c, p, busy ? "SAVING" : text.isEmpty() ? "PRIVATE CODE" : Code.show(text), cx, cy - R * 0.72f, R * (text.isEmpty() || busy ? 0.15f : 0.20f), text.isEmpty() ? Ui.T2 : Ui.T1, text.isEmpty() || busy ? Ui.KEY : Ui.MONO_B, R * 1.0f);
            Ui.text(c, p, busy ? "" : text.isEmpty() ? "Not needed. OK leaves it off" : okOn() ? Code.weak(text) ? "Easy to guess. 12 or more is better" : "Same on every watch" : (MIN - text.length()) + " more", cx, cy - R * 0.55f, R * 0.08f, Ui.T2, Ui.MED, R * 1.2f);
            for (int i = 0; i < 12; i++) {
                float[] r = cell(i);
                boolean ok = i == 11, dim = busy || (ok && !okOn());
                float d = R * 0.04f, sink = Key.plate(c, p, r[0], r[1], r[2], r[3], R * 0.07f, d, ok && !dim ? Ui.ACCENT : dim ? Ui.S1 : Ui.S2, down == i);
                Ui.text(c, p, KEYS[i], (r[0] + r[2]) / 2, (r[1] + r[3] - d) / 2 + sink, R * (i == 9 || i == 11 ? 0.12f : 0.18f), ok && !dim ? Ui.ON_ACCENT : dim ? Ui.T3 : Ui.T1, Ui.KEY, 0);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (busy) return true;
            int hit = -1;
            float best = 1e9f;
            for (int i = 0; i < 12; i++) {                      // nearest key wins: no dead gaps for a thick finger
                float[] r = cell(i);
                float dx = Math.max(0, Math.max(r[0] - e.getX(), e.getX() - r[2])), dy = Math.max(0, Math.max(r[1] - e.getY(), e.getY() - r[3])), d = dx * dx + dy * dy;
                if (d < best) { best = d; hit = i; }
            }
            if (best > getWidth() * getWidth() * 0.01f) hit = -1;
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                down = hit;
                if (hit >= 0) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_PRESS);
            } else if (e.getAction() == MotionEvent.ACTION_UP) {
                if (down >= 0) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_RELEASE);
                if (hit >= 0 && hit == down) press(hit);
                down = -1;
            } else if (e.getAction() == MotionEvent.ACTION_CANCEL) down = -1;
            if (e.getAction() != MotionEvent.ACTION_MOVE) invalidate();
            return true;
        }

        void press(int i) {
            if (i == 9) { if (!text.isEmpty()) text = text.substring(0, text.length() - 1); }
            else if (i == 11) { if (okOn()) ((CodeActivity) getContext()).save(text, this); }
            else if (text.length() < MAX) text += KEYS[i];
        }
    }
}
