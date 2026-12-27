package com.frostline.radio;

/**
 * One friend's dot on the talk-screen ring. No Android classes, no timers, no allocation per frame.
 *
 * Every new position starts a straight, constant-speed glide to where the friend will be when the
 * next position is due. Direction and size both come from that one moving point.
 *
 * Use one clock everywhere: SystemClock.elapsedRealtime().
 */
public final class FriendDot {
    public static final float NEAR_IN = 15f, NEAR_OUT = 18f;    // metres: "right beside you"
    private static final float GROW_FROM = 150f;                // starts growing here
    private static final long STALE_MS = 20_000, FORGET_MS = 90_000;

    /** Results of the last frame(). */
    public float angle;      // degrees clockwise from the top of the ring
    public float scale;      // 1 far away, 2 right beside you
    public float alpha;      // fades when the position is old
    public float metres;
    public boolean beside;   // pulse the dot; its direction is being held
    public boolean visible;

    private final Track me = new Track(), friend = new Track();
    private double lat0, lon0, cosLat;
    private boolean origin, gliding;
    private double fromX, fromY, toX, toY;
    private long glideStart, glideMs = 1000;
    private float bearing, accuracy = 10f;
    private boolean haveBearing;
    private float drawnAngle, drawnScale, drawnAlpha;
    private long lastFrame;

    public void myFix(double lat, double lon, float accuracyMetres, long now) {
        accuracy = accuracyMetres;
        add(me, lat, lon, now);
    }

    public void friendFix(double lat, double lon, long now) {
        add(friend, lat, lon, now);
    }

    /** heading: compass degrees from true north. Returns true if a redraw is worth it. */
    public boolean frame(float heading, long now) {
        boolean oldBeside = beside, oldVisible = visible;
        visible = me.set && friend.set && now - friend.at < FORGET_MS;
        if (!visible) return oldVisible;

        // Straight line at constant speed; may run on a little if the next position is late.
        double t = Math.min(1.5, (now - glideStart) / (double) glideMs);
        double x = fromX + (toX - fromX) * t, y = fromY + (toY - fromY) * t;
        metres = (float) Math.hypot(x, y);

        float in = Math.max(NEAR_IN, accuracy), out = in + (NEAR_OUT - NEAR_IN);
        beside = beside ? metres < out : metres < in;
        if (!beside || !haveBearing) {
            float want = (float) Math.toDegrees(Math.atan2(x, y));
            // Never snap: after a hold, turn to the live direction at a steady 180 degrees a second.
            float most = haveBearing ? 0.18f * Math.max(0, Math.min(100, now - lastFrame)) : 360f;
            bearing += Math.max(-most, Math.min(most, wrap(want - bearing)));
            haveBearing = true;
        }
        lastFrame = now;
        angle = wrap(bearing - heading);
        float close = (GROW_FROM - metres) / (GROW_FROM - NEAR_IN);
        scale = 1f + Math.max(0f, Math.min(1f, close));
        long age = now - friend.at;
        alpha = age < STALE_MS ? 1f : Math.max(0.35f, 1f - (age - STALE_MS) / 40_000f);

        boolean draw = !oldVisible || beside || oldBeside || Math.abs(wrap(angle - drawnAngle)) > 0.4f
                || Math.abs(scale - drawnScale) > 0.01f || Math.abs(alpha - drawnAlpha) > 0.03f;
        if (draw) { drawnAngle = angle; drawnScale = scale; drawnAlpha = alpha; }
        return draw;
    }

    private void add(Track k, double lat, double lon, long now) {
        if (!origin) { lat0 = lat; lon0 = lon; cosLat = Math.cos(Math.toRadians(lat)); origin = true; }
        double t = Math.min(1.5, (now - glideStart) / (double) glideMs);
        double x = fromX + (toX - fromX) * t, y = fromY + (toY - fromY) * t;
        k.add((lon - lon0) * 111_320 * cosLat, (lat - lat0) * 110_540, now);
        if (!me.set || !friend.set) return;

        glideMs = Math.max(500, Math.min(4000, Math.min(me.gap, friend.gap)));
        long then = now + glideMs;
        toX = friend.x(then) - me.x(then);
        toY = friend.y(then) - me.y(then);
        if (!gliding || Math.hypot(toX - x, toY - y) > 300) { // first position, or a real jump
            fromX = friend.x(now) - me.x(now);
            fromY = friend.y(now) - me.y(now);
            gliding = true;
        } else { fromX = x; fromY = y; }
        glideStart = now;
    }

    private static float wrap(float d) {
        d %= 360f;
        return d > 180f ? d - 360f : d <= -180f ? d + 360f : d;
    }

    /** Last position plus a steadied speed, so a dot leads instead of trailing. */
    private static final class Track {
        boolean set;
        double px, py, vx, vy;
        long at, gap = 1000;

        void add(double x, double y, long now) {
            if (set && now - at < 200) return;
            if (set) {
                double dt = (now - at) / 1000.0;
                gap = now - at;
                if (dt > 20) { vx = vy = 0; }
                else {
                    double mx = (x - px) / dt, my = (y - py) / dt, sp = Math.hypot(mx, my);
                    if (sp > 40) { mx *= 40 / sp; my *= 40 / sp; }
                    vx += (mx - vx) * 0.5;
                    vy += (my - vy) * 0.5;
                }
            }
            px = x; py = y; at = now; set = true;
        }
        // Coast for at most 3 s: after that nobody can guess where a rider turned.
        double x(long t) { return px + vx * Math.min(3000, t - at) / 1000.0; }
        double y(long t) { return py + vy * Math.min(3000, t - at) / 1000.0; }
    }
}
