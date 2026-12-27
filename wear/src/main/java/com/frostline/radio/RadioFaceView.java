package com.frostline.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.location.Location;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The radio: one big orange key standing on a contour map.
 *   top band     channel, then who you talk to (tap to change)
 *   middle band  talk: press anywhere across the whole band, not just the key
 *   bottom band  MAP and MENU
 * The bezel (or touch bezel) changes channel.
 */
public class RadioFaceView extends View {

    public interface Callbacks {
        void onPttDown();
        void onPttUp();
        void onChannelDelta(int delta);
        void onOff();
        void onMap();
        void onSettings();
        void onTalkTo();
    }

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Callbacks cb;

    private int talk = Ui.ACCENT;
    private float sizeF = 0.58f;
    private String label = "Hold to talk";
    private long maxTalkMs = 120_000;

    private RadioService.Snapshot s;
    private int channel = 1;
    private String status = "Starting";
    private boolean pressed;
    private int keyDown;          // 1 = map, 2 = menu, while a finger is on it

    private float cx, cy, R, topEdge, bottomEdge;

    public RadioFaceView(Context c) {
        super(c);
        setHapticFeedbackEnabled(true);
        applyPrefs(c);
    }

    public void setCallbacks(Callbacks cb) { this.cb = cb; }

    public void applyPrefs(Context c) {
        Ui.load(c);
        talk = Ui.talkColor(c);
        sizeF = Prefs.SIZE_F[Prefs.get(c, Prefs.SIZE)];
        label = Prefs.label(c);
        maxTalkMs = Prefs.maxTalkMs(c);
        channel = Prefs.get(c, Prefs.CH);
        invalidate();
    }

    public void setChannel(int ch) { channel = ch; invalidate(); }

    public void setStatus(String st) { status = st; invalidate(); }

    public void setSnapshot(RadioService.Snapshot n) {
        boolean same = same(s, n);                          // the radio reports often; redraw only when something on screen changed
        s = n;
        status = n.status;
        channel = n.channel;
        if (!same) invalidate();
    }

    static boolean same(RadioService.Snapshot a, RadioService.Snapshot b) {
        return a != null && a.channel == b.channel && a.state == b.state && a.standby == b.standby && a.later == b.later && a.coded == b.coded && (a.peers > 0) == (b.peers > 0) && a.zello == b.zello && a.tx == b.tx && a.rx == b.rx
                && a.rxColor == b.rxColor && a.rxId == b.rxId && a.rxPrivate == b.rxPrivate && a.tracking == b.tracking && a.replying == b.replying
                && a.targeted == b.targeted && a.txStartAt == b.txStartAt && java.util.Objects.equals(a.rxName, b.rxName)
                && java.util.Objects.equals(a.targetName, b.targetName) && java.util.Arrays.equals(a.people, b.people);
    }

    private String clock = "";
    private long clockMinute = -1;

    private String clock() {                                 // worked out once a minute, not once a frame
        long m = System.currentTimeMillis() / 60_000;
        if (m != clockMinute) {
            clockMinute = m;
            clock = android.text.format.DateFormat.getTimeFormat(getContext()).format(new java.util.Date()).replaceAll("[^0-9:]", "");
        }
        return clock;
    }

    public void reject() { performHapticFeedback(HapticFeedbackConstants.REJECT); }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        cx = w / 2f;
        cy = h / 2f;
        R = Math.min(w, h) / 2f;
    }

    /** "340° · 420 m" to the caller, if both positions are known. */
    private String fix(int id) {
        RadioService svc = RadioService.get();
        if (svc == null) return null;
        Location me = svc.myFix();
        RadioService.Friend f = svc.friendById(id);
        if (me == null || f == null || Double.isNaN(f.lat) || System.currentTimeMillis() - f.posTime > 5 * 60_000L) return null;
        return Ui.brg(Ui.bearing(me.getLatitude(), me.getLongitude(), f.lat, f.lon)) + " · "
                + Ui.dist(Ui.meters(me.getLatitude(), me.getLongitude(), f.lat, f.lon));
    }

    @Override protected void onDraw(Canvas c) {
        float kh = R * (0.20f + sizeF * 0.40f), hw = kh * 1.50f, depth = R * 0.10f;        // the key: as big as the round glass allows
        float ky = cy + R * 0.005f;
        topEdge = ky - kh - R * 0.03f;
        bottomEdge = ky + kh + R * 0.11f;
        if (s != null && (s.peers > 0 || s.later)) arrange(s.rx ? s.rxId : 0);
        android.graphics.Bitmap bd = Ui.backdrop(getWidth(), getHeight(), wells(), Prefs.saver(getContext()));
        if (bd != null) c.drawBitmap(bd, 0, 0, null); else c.drawColor(Ui.BG);
        long now = SystemClock.uptimeMillis();
        boolean later = s != null && s.later, linked = s != null && (s.peers > 0 || later), tx = s != null && s.tx, rx = s != null && s.rx;

        // ---- top: net and channel, then who the next press talks to
        p.setStyle(Paint.Style.FILL);                       // a cleared label, like the printed one on a cutting mat
        p.setColor(Ui.BG);
        float ph = 0.56f, lw = linked && s.targeted ? 0.66f : 0.46f;
        c.drawRoundRect(cx - R * lw, cy - R * 1.1f, cx + R * lw, cy - R * ph, R * 0.05f, R * 0.05f, p);
        halo(c, clock() + (channel != 1 ? " · " + Ui.ch(channel) : "") + (s != null && s.zello == 2 ? " · ZELLO" : ""), cx + aside() * R, cy - R * 0.855f, R * 0.085f, Ui.T1, Ui.MONO_B, R * 0.92f);
        String to = !linked ? s == null || s.state == RadioService.OFF ? "RADIO OFF" : s.standby ? "OUT OF RANGE" : "NO FRIENDS YET" : later ? "OUT OF RANGE" : s.replying ? "↩ " + Ui.call(s.targetName) : "→ " + (s.targeted ? Ui.call(s.targetName) : "ALL");
        float y2 = cy - R * 0.69f;
        float w = halo(c, to, cx, y2, R * 0.15f, keyDown == 3 || (linked && s.replying) ? Ui.ACCENT_TEXT : linked ? Ui.T1 : Ui.T2, Ui.MONO_B, R * 1.05f);
        if (linked) {
            if (!later) Ui.chevron(c, p, cx + w / 2 + R * 0.09f, y2 + R * 0.01f, R * 0.10f, Ui.T2, 0);
            if (s.targeted && !later) Ui.lock(c, p, cx - w / 2 - R * 0.08f, y2, R * 0.08f, Ui.T2);
        }

        // ---- the talk key
        long talked = tx ? Math.max(0, now - s.txStartAt) : 0;
        int fill = rx ? Ui.tint(Prefs.COLORS[Math.floorMod(s.rxColor, Prefs.COLORS.length)]) : tx ? (Ui.redKey && talk == Ui.ACCENT ? Ui.T1 : Ui.LIVE) : linked ? talk : Ui.S2;
        boolean down = pressed || tx;
        float l = cx - hw, r = cx + hw, t = ky - kh, b = ky + kh + depth, k = R * 0.12f, m = R * 0.05f;
        float sink = Key.plate(c, p, l, t, r, b, k, depth, fill, down);
        if (Look.contrast(fill, Ui.BG) < 1.9) {               // a cap close to the background gets an outline
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(R * 0.014f);
            p.setColor(Ui.T1);
            c.drawRoundRect(l, t + sink, r, b - depth + sink, k, k, p);
        }
        int on = Ui.onColor(fill);
        p.setStyle(Paint.Style.FILL);                      // a shallow flat dish for the finger
        p.setColor(Look.mix(fill, on == 0xFFFFFFFF ? 0xFFFFFFFF : 0xFF000000, down ? 0.03f : 0.055f));
        c.drawRoundRect(l + m, t + m + sink, r - m, b - depth - m + sink, k * 0.72f, k * 0.72f, p);
        float mid = ky + sink, inner = (hw - m) * 1.80f;
        String tag, main, second = null, sub = null;
        boolean mono = false;
        if (rx) {
            tag = s.rxPrivate ? "ONLY TO YOU" : "TALKING";
            main = Ui.call(s.rxName);
            sub = fix(s.rxId);
        } else if (tx) {
            long secs = talked / 1000;
            tag = later ? "RECORDING" : "ON AIR";
            main = String.format(Locale.US, "%02d:%02d", secs / 60, secs % 60);
            sub = later ? "Sent when they're back" : "→ " + (s.targeted || s.replying ? Ui.call(s.targetName) : "ALL");
            mono = true;
        } else if (!linked) {
            boolean off = s == null || s.state == RadioService.OFF;
            tag = "";
            main = off ? "TAP TO" : "LOOKING";
            second = off ? "START" : null;
            if (!off) sub = s.standby ? "They join when close" : "Friends open Frostline too";
        } else {
            tag = later ? "SENDS LATER" : s.replying ? "REPLY" : s.targeted ? "PRIVATE" : "";
            main = label.toUpperCase(Locale.ROOT);
            int cut = main.lastIndexOf(' ');
            if (main.length() > 9 && cut > 0) { second = main.substring(cut + 1); main = main.substring(0, cut); }
        }
        int soft = Look.mix(on, fill, 0.22f);
        if (!tag.isEmpty()) Ui.text(c, p, tag, cx, mid - kh * 0.70f, R * 0.075f, soft, Ui.MONO_B, inner);
        if (second != null) {
            Ui.text(c, p, main, cx, mid - kh * 0.30f, kh * 0.42f, on, Ui.KEY, inner);
            Ui.text(c, p, second, cx, mid + kh * 0.33f, kh * 0.92f, on, Ui.KEY, inner);
        } else {
            Ui.text(c, p, main, cx, mid + (sub == null ? kh * 0.08f : -kh * 0.02f), kh * 0.74f, on, mono ? Ui.MONO_B : Ui.KEY, inner);
        }
        if (sub != null) Ui.text(c, p, sub, cx, mid + kh * 0.56f, R * 0.095f, soft, Ui.MED, inner);
        if (tx) {
            if (maxTalkMs > 0) {                           // time used
                float x0 = l + m * 2.2f, x1 = r - m * 2.2f, y = b - depth - m * 1.9f + sink;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(R * 0.022f);
                p.setColor(Look.mix(fill, on, 0.25f));
                c.drawLine(x0, y, x1, y, p);
                p.setColor(on);
                c.drawLine(x0, y, x0 + (x1 - x0) * Math.min(1f, talked / (float) maxTalkMs), y, p);
            }
            postInvalidateDelayed(1000 - (talked % 1000));   // the only redraw timer: the talk clock
        }

        // ---- bottom: two keys
        float by = cy + R * 0.735f, bh = R * 0.15f, bw = R * 0.46f, gap = R * 0.025f;
        RadioService way = RadioService.get();
        if (way != null && way.trail.nav.active()) guided(c, cx - gap - bw, by - bh, cx - gap, by + bh, way.trail.nav, keyDown == 1);
        else small(c, cx - gap - bw, by - bh, cx - gap, by + bh, "MAP", s != null && s.tracking, keyDown == 1);
        small(c, cx + gap, by - bh, cx + gap + bw, by + bh, "MENU", false, keyDown == 2);
        if (linked) people(c);               // last: a friend straight ahead passes over the clock
    }

    // ---- the ring: everyone in the group, round the edge of the watch

    private final java.util.Map<Integer, FriendDot> dots = new java.util.HashMap<>();
    private final java.util.Map<Integer, Long> placed = new java.util.HashMap<>();
    private Location mine;
    private float heading = Float.NaN, meetAt = Float.NaN;
    private long pulsed;

    /** The wrist turned, or time passed. Redraws only if a dot really moved. heading NaN: no compass, dots stay in their places. */
    void turn(float trueHeading) {
        RadioService svc = RadioService.get();
        if (svc == null || s == null) return;
        long now = SystemClock.elapsedRealtime();
        boolean had = !Float.isNaN(heading), moved = had == Float.isNaN(trueHeading), slow = false;
        heading = trueHeading;
        if (Float.isNaN(heading)) { if (moved) invalidate(); return; }
        Location me = svc.myFix();
        boolean step = me != null && me != mine;
        mine = me;
        for (RadioService.Person q : s.people) {
            RadioService.Friend f = svc.friendById(q.id);
            if (f == null || Double.isNaN(f.lat) || me == null) continue;
            FriendDot d = dots.computeIfAbsent(q.id, k -> new FriendDot());
            Long at = placed.get(q.id);
            if (at == null) d.myFix(me.getLatitude(), me.getLongitude(), me.hasAccuracy() ? me.getAccuracy() : 15, now);
            else if (step) d.myFix(me.getLatitude(), me.getLongitude(), me.hasAccuracy() ? me.getAccuracy() : 15, now);
            if (at == null || at != f.posTime) {
                placed.put(q.id, f.posTime);
                if (System.currentTimeMillis() - f.posTime < 60_000) d.friendFix(f.lat, f.lon, now);
            }
            boolean r = d.frame(heading, now);
            if (d.beside) slow = true; else moved |= r;
        }
        float m = Float.NaN;
        if (me != null && svc.group.meet.active(now) != null) m = svc.group.meet.bearing(me.getLatitude(), me.getLongitude()) - heading;
        if (Float.isNaN(m) != Float.isNaN(meetAt) || Math.abs(FindActivity.wrap(m - meetAt)) > 0.7f) { meetAt = m; moved = true; }
        if (slow && now - pulsed > 110) { pulsed = now; moved = true; }        // a slow breath, not a full-speed animation
        if (moved) invalidate();
    }

    /**
     * Each dot sits in that friend's direction and grows as they come closer; right beside you it breathes and holds still, because
     * GPS can't tell which side they are on. Without a position a friend waits at the side. Full: right here. Ring: through a friend.
     * Ten fit; after that the last one counts the rest.
     */
    private void arrange(int talking) {
        RadioService.Person[] ps = s.people;
        int n = Math.min(ps.length, 10), more = ps.length - n;
        int right = (n + 1) / 2, left = n / 2;
        at = new float[n];
        size = new float[n];
        talker = talking;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            boolean r = i % 2 == 0;
            int side = r ? right : left, k = i / 2;
            FriendDot d = dots.get(ps[i].id);
            boolean known = d != null && d.visible && !Float.isNaN(heading) && !(more > 0 && i == n - 1);
            at[i] = known ? (d.angle + 360) % 360 : ((r ? 90 : 270) + ((k - (side - 1) / 2f) * 16.5f + 1) * (r ? 1 : -1) + 360) % 360;
            size[i] = !known ? 0.080f : 0.072f + 0.050f * (d.scale - 1);
            if (known && d.beside) size[i] *= 1 + 0.07f * (float) Math.sin(SystemClock.elapsedRealtime() / 260.0);
            if (ps[i].id == talking && talking != 0) size[i] = Math.max(size[i], 0.112f);
            order[i] = i;
        }
        java.util.Arrays.sort(order, (x, y) -> Float.compare(at[x], at[y]));
        for (int pass = 0; pass < 6 && n > 1; pass++) for (int j = 0; j < n; j++) {      // friends in one direction stand side by side
            int x = order[j], y = order[(j + 1) % n];
            float gap = ((at[y] - at[x]) % 360 + 360) % 360, want = (float) Math.toDegrees((size[x] + size[y] + 0.012f) / 0.9f);
            if (gap < want && !(n == 2 && j == 1)) { at[x] -= (want - gap) / 2; at[y] += (want - gap) / 2; }
        }
    }
    private float[] at = {}, size = {};                      // where each friend's dot sits, in degrees, and how big
    private int talker;

    private void people(Canvas c) {
        RadioService.Person[] ps = s.people;
        int n = at.length, more = ps.length - n;
        if (!Float.isNaN(meetAt)) {
            double a = Math.toRadians(meetAt);
            Ui.diamond(c, p, cx + (float) Math.sin(a) * R * 0.945f, cy - (float) Math.cos(a) * R * 0.945f, R * 0.048f, Ui.ACCENT, Ui.T1);        // on the very rim: the clock stays readable
        }
        List<Float> top = new ArrayList<>();
        for (int i = 0; i < n; i++) if (Math.cos(Math.toRadians(at[i])) > 0.84) top.add((float) Math.sin(Math.toRadians(at[i])) * 0.89f);
        float was = aside();
        topDots = new float[top.size()];
        for (int i = 0; i < topDots.length; i++) topDots[i] = top.get(i);
        if (was != aside()) postInvalidateOnAnimation();       // the clock was drawn before the dots were placed
        for (int i = 0; i < n; i++) {
            double a = Math.toRadians(at[i]);
            float rr = R * (0.985f - size[i]), x = cx + (float) Math.sin(a) * rr, y = cy - (float) Math.cos(a) * rr;
            boolean last = more > 0 && i == n - 1;
            Ui.person(c, p, x, y, R * size[i], last ? Ui.S3 : Ui.tint(Prefs.COLORS[Math.floorMod(ps[i].color, Prefs.COLORS.length)]),
                    last ? "+" + (more + 1) : ps[i].initial, last || ps[i].near);
        }
    }

    /** The clock steps aside for a friend straight ahead. In half screens. */
    private float aside() {
        if (s == null || s.peers == 0 || channel != 1 || s.zello == 2) return 0;
        float best = 0, room = -9;
        for (float x : new float[]{0, -0.14f, 0.14f, -0.27f, 0.27f}) {
            float free = 9;
            for (float a : topDots) free = Math.min(free, Math.abs(a - x));
            if (free > 0.30f) return x;
            if (free > room) { room = free; best = x; }
        }
        return best;
    }
    private float[] topDots = {};                            // where friends' dots near the top were last drawn

    /** Every friend pulls the grid towards their dot, in their colour and in a way of their own. Closer pulls harder, whoever talks hardest. */
    private float[][] wells() {
        if (s == null || s.peers == 0 || at.length == 0) return new float[0][];
        float[][] l = new float[Math.min(at.length, s.people.length > at.length ? at.length - 1 : at.length)][];
        for (int i = 0; i < l.length; i++) {
            RadioService.Person q = s.people[i];
            FriendDot d = dots.get(q.id);
            double a = Math.toRadians(at[i]);
            float pull = Pull.strength(d != null && d.visible ? d.metres : Float.NaN, q.near, false, q.id == talker && talker != 0);
            l[i] = new float[]{(float) Math.sin(a) * 0.82f, (float) -Math.cos(a) * 0.82f, (0.24f + 0.14f * pull) * Pull.reach(q.id), 0.88f * pull, Pull.twist(q.id) * (0.5f + pull),
                    Float.intBitsToFloat(Ui.tint(Prefs.COLORS[Math.floorMod(q.color, Prefs.COLORS.length)]) & 0xFFFFFF)};
        }
        return l;
    }

    /** The map key while directions are on: the next turn, and how far. */
    private void guided(Canvas c, float l, float t, float r, float b, Nav n, boolean down) {
        float d = R * 0.055f, sink = Key.plate(c, p, l, t, r, b, R * 0.07f, d, Ui.ACCENT, down), y = (t + b - d) / 2 + sink;
        String far = n.far();
        if (far.isEmpty() || far.equals("Now")) { Ui.text(c, p, far.isEmpty() ? "MAP" : "NOW", (l + r) / 2, y, R * 0.135f, Ui.ON_ACCENT, Ui.KEY, 0); return; }
        Ui.turn(c, p, l + R * 0.095f, y, R * 0.12f, Ui.ON_ACCENT, n.turn());
        Ui.text(c, p, far.toUpperCase(Locale.ROOT), l + R * 0.30f, y, R * 0.115f, Ui.ON_ACCENT, Ui.KEY, R * 0.27f);
    }

    /** Text over the map lines: a soft edge in the background colour keeps it readable. */
    private float halo(Canvas c, String t, float x, float y, float size, int color, android.graphics.Typeface tf, float maxW) {
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        float w = p.measureText(t);
        if (w > maxW) p.setTextSize(size * maxW / w);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(R * 0.035f);
        p.setColor(Ui.BG);
        c.drawText(t, x, y + p.getTextSize() * 0.35f, p);
        return Ui.text(c, p, t, x, y, size, color, tf, maxW);
    }

    private void small(Canvas c, float l, float t, float r, float b, String legend, boolean live, boolean down) {
        float d = R * 0.055f, sink = Key.plate(c, p, l, t, r, b, R * 0.07f, d, Ui.S2, down);
        float y = (t + b - d) / 2 + sink, x = (l + r) / 2 + (live ? R * 0.03f : 0);
        float w = Ui.text(c, p, legend, x, y, R * 0.135f, Ui.T1, Ui.KEY, 0);
        if (live) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.LIVE);
            c.drawCircle(x - w / 2 - R * 0.05f, y, R * 0.024f, p);
        }
    }
    private final android.content.BroadcastReceiver minute = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context c, android.content.Intent i) { invalidate(); }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getContext().registerReceiver(minute, new android.content.IntentFilter(android.content.Intent.ACTION_TIME_TICK));     // system tick, once a minute
    }

    @Override protected void onDetachedFromWindow() {
        getContext().unregisterReceiver(minute);
        super.onDetachedFromWindow();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (cb == null) return true;
        float y = e.getY(), x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                if (y < topEdge) {                                    // whole top band
                    keyDown = 3;
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    invalidate();
                } else if (y > bottomEdge) {                          // whole bottom band, split in two
                    keyDown = x < cx ? 1 : 2;
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    invalidate();
                } else {                                              // whole middle band = talk
                    pressed = true;
                    cb.onPttDown();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (keyDown != 0) {
                    int k = keyDown;
                    keyDown = 0;
                    invalidate();
                    if (k == 1) cb.onMap(); else if (k == 2) cb.onSettings(); else cb.onTalkTo();
                }
                // fall through
            case MotionEvent.ACTION_CANCEL:
                keyDown = 0;
                if (pressed) {
                    pressed = false;
                    cb.onPttUp();
                    invalidate();
                }
                return true;
            default:
                return true;
        }
    }
}
