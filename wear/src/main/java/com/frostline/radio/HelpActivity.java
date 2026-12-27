package com.frostline.radio;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.location.Location;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.lang.ref.WeakReference;
import java.util.ArrayList;

/** Asking for help, and answering it. Asking takes a two second hold, so a glove or a fall can't do it by accident. */
public class HelpActivity extends Activity {
    static final String EXTRA_ID = "id", EXTRA_NAME = "name";
    private static WeakReference<HelpActivity> open = new WeakReference<>(null);
    private int id;
    private String name;
    private HelpView v;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        v = new HelpView(this);
        setContentView(v);
        read(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); read(i); }

    private void read(Intent i) {
        id = i.getIntExtra(EXTRA_ID, 0);
        name = i.getStringExtra(EXTRA_NAME);
        v.id = id;
        v.name = name == null ? "" : name;
        v.invalidate();
    }

    @Override protected void onStart() { super.onStart(); open = new WeakReference<>(this); v.tick.run(); }

    @Override protected void onStop() { v.removeCallbacks(v.tick); open.clear(); super.onStop(); }

    /** They are fine: close their alarm if it is showing. */
    static void cancelled(int id) {
        HelpActivity a = open.get();
        if (a != null && a.id == id) a.finish();
    }

    void find() {
        RadioService s = RadioService.get();
        if (s != null) s.helpSeen(id);
        startActivity(new Intent(this, FindActivity.class).putExtra(FindActivity.EXTRA_ID, id).putExtra(FindActivity.EXTRA_NAME, name));
        finish();
    }

    void seen() {
        RadioService s = RadioService.get();
        if (s != null) s.helpSeen(id);
        finish();
    }

    static final class HelpView extends View {
        static final long HOLD = 2000;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        int id;
        String name = "";
        long since;
        boolean preview;                                       // tests only: show the active state
        final Runnable tick = new Runnable() { @Override public void run() { invalidate(); postDelayed(this, 1000); } };

        HelpView(Context c) { super(c); }

        private RadioService radio() { return RadioService.get(); }

        private float touchY = -1;

        private void key(Canvas c, float cx, float cy, float hw, float hh, String t, int face, int ink, float R) {
            float d = R * 0.05f, sink = Key.plate(c, p, cx - hw, cy - hh, cx + hw, cy + hh, R * 0.09f, d, face, touchY > cy - hh && touchY < cy + hh);
            Ui.text(c, p, t, cx, cy - d / 2 + sink, R * 0.13f, ink, Ui.KEY, hw * 1.8f);
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, R = Math.min(cx, cy);
            int red = Ui.LIVE, on = Ui.onColor(red);
            RadioService s = radio();
            if (id != 0) {                                       // somebody else needs help
                c.drawColor(red);
                Ui.text(c, p, name.trim().toUpperCase(java.util.Locale.ROOT), cx, cy - R * 0.52f, R * 0.30f, on, Ui.KEY, R * 1.35f);
                Ui.text(c, p, "NEEDS HELP", cx, cy - R * 0.23f, R * 0.19f, on, Ui.KEY, R * 1.7f);
                String w = "No position yet";
                RadioService.Friend f = s == null ? null : s.friendById(id);
                Location me = s == null ? null : s.myFix();
                if (f != null && !Double.isNaN(f.lat)) w = me == null ? "Position received" : FindView.dist(getContext(), Ui.meters(me.getLatitude(), me.getLongitude(), f.lat, f.lon)) + " away";
                Ui.text(c, p, w, cx, cy - R * 0.03f, R * 0.11f, on, Ui.MED, R * 1.6f);
                key(c, cx, cy + R * 0.28f, R * 0.72f, R * 0.17f, "FIND THEM", 0xFF0C0D0E, 0xFFFFFFFF, R);
                key(c, cx, cy + R * 0.67f, R * 0.42f, R * 0.14f, "SEEN", 0xFFFFFFFF, 0xFF0C0D0E, R);
                return;
            }
            if (preview || (s != null && s.helping)) {
                c.drawColor(red);
                Ui.text(c, p, "CALLING", cx, cy - R * 0.60f, R * 0.22f, on, Ui.KEY, R * 1.2f);
                Ui.text(c, p, "FOR HELP", cx, cy - R * 0.37f, R * 0.22f, on, Ui.KEY, R * 1.6f);
                java.util.List<String> who = new ArrayList<>();
                if (s != null) synchronized (s.helpSeen) { who.addAll(s.helpSeen); }
                String st = !who.isEmpty() ? "Seen by " + String.join(", ", who) : s != null && !s.isLinked() ? "Nobody in range. Still trying" : "Waiting for an answer";
                Ui.text(c, p, st, cx, cy - R * 0.12f, R * 0.11f, on, Ui.MED, R * 1.75f);
                Ui.text(c, p, "Also phone for help", cx, cy + R * 0.09f, R * 0.10f, on, Ui.MED, R * 1.7f);
                Ui.text(c, p, "JAPAN 119 · AUS 000 · NZ 111", cx, cy + R * 0.23f, R * 0.11f, on, Ui.KEY, R * 1.7f);
                key(c, cx, cy + R * 0.58f, R * 0.52f, R * 0.17f, "I'M OK", 0xFFFFFFFF, 0xFF0C0D0E, R);
                return;
            }
            c.drawColor(Ui.BG);
            float done = since == 0 ? 0 : Math.min(1f, (SystemClock.uptimeMillis() - since) / (float) HOLD), r = R * 0.62f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(since == 0 ? red : Key.down(red));
            c.drawCircle(cx, cy, r, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(R * 0.08f);
            p.setColor(Ui.S2);
            c.drawCircle(cx, cy, R * 0.76f, p);
            p.setColor(Ui.T1);
            c.drawArc(cx - R * 0.76f, cy - R * 0.76f, cx + R * 0.76f, cy + R * 0.76f, -90, 360 * done, false, p);
            Ui.text(c, p, "HELP", cx, cy - R * 0.08f, R * 0.40f, on, Ui.KEY, 0);
            Ui.text(c, p, since == 0 ? "Hold for 2 seconds" : "Keep holding", cx, cy + R * 0.22f, R * 0.105f, on, Ui.MED, R * 1.1f);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float R = Math.min(getWidth(), getHeight()) / 2f, dy = e.getY() - getHeight() / 2f, dx = e.getX() - getWidth() / 2f;
            RadioService s = radio();
            int a = e.getAction();
            if (a != MotionEvent.ACTION_MOVE) {
                touchY = a == MotionEvent.ACTION_DOWN ? e.getY() : -1;
                if (id != 0 || (s != null && s.helping)) { performHapticFeedback(a == MotionEvent.ACTION_DOWN ? HapticFeedbackConstants.KEYBOARD_PRESS : HapticFeedbackConstants.KEYBOARD_RELEASE); invalidate(); }
            }
            if (id != 0) {
                if (a == MotionEvent.ACTION_UP) { if (dy > R * 0.48f) ((HelpActivity) getContext()).seen(); else if (dy > R * 0.08f) ((HelpActivity) getContext()).find(); }
                return true;
            }
            if (s != null && s.helping) {
                if (a == MotionEvent.ACTION_DOWN) armed = dy > R * 0.38f;
                if (a == MotionEvent.ACTION_UP && armed && dy > R * 0.38f) { s.help(false); ((HelpActivity) getContext()).finish(); }
                return true;
            }
            armed = false;
            if (a == MotionEvent.ACTION_DOWN && Math.hypot(dx, dy) < R * 0.85f) { since = SystemClock.uptimeMillis(); performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); post(hold); }
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) { since = 0; removeCallbacks(hold); invalidate(); }
            return true;
        }

        private boolean armed;                                  // the finger that started the call can't also cancel it

        private final Runnable hold = new Runnable() {
            @Override public void run() {
                if (since == 0) return;
                invalidate();
                if (SystemClock.uptimeMillis() - since < HOLD) { postDelayed(this, 40); return; }
                since = 0;
                getContext().startForegroundService(new Intent(getContext(), RadioService.class).setAction(RadioService.ACTION_HELP));
                postDelayed(HelpView.this::invalidate, 250);
            }
        };
    }
}
