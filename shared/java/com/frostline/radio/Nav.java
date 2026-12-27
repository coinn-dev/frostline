package com.frostline.radio;

import java.util.concurrent.Executor;

/**
 * Directions to one place, or to a friend who may be moving: works out the way, notices a wrong turn, and says what comes
 * next. Everything on the main thread except the search itself.
 */
final class Nav {
    interface Host {
        /** The map that is open, ready to search. Null without one. Called on the worker. */
        Guide guide();
        int limit();                                         // hardest run: 1 green, 2 blue, 3 black
        double[] friend(int id);                             // lat, lon, or null
        /** Something to feel and read. turn: -1 left, 1 right, 0 neither */
        void say(String title, String text, int turn);
        void changed();
    }

    private final Host host;
    private final Executor worker, main;
    private String to = "";
    private double lat, lon, hereLat = Double.NaN, hereLon;
    private int friend, job;
    private boolean on, busy, told;
    private Guide.Follow follow;
    private float straight = -1;                             // metres as the crow flies, when the map knows no way
    private long foundAt = -1_000_000;

    Nav(Host h, Executor worker, Executor main) { host = h; this.worker = worker; this.main = main; }

    boolean active() { return on; }
    boolean searching() { return on && follow == null && straight < 0; }
    String to() { return to; }
    double lat() { return lat; }
    double lon() { return lon; }
    /** The way being followed, or null: a straight line, or still looking. */
    Guide.Follow follow() { return follow; }

    /** @param friend 0 for a place */
    void go(String to, double lat, double lon, int friend) {
        this.to = to; this.lat = lat; this.lon = lon; this.friend = friend;
        on = true; follow = null; straight = -1; told = false; foundAt = -1_000_000;
        job++;
        busy = false;
        if (!Double.isNaN(hereLat)) find(0);
        host.changed();
    }

    void stop() { if (!on) return; on = false; follow = null; job++; busy = false; host.changed(); }

    /** The hardest-run setting or the map changed. */
    void again() { if (on && !Double.isNaN(hereLat)) { told = false; job++; busy = false; find(foundAt); } }

    private void find(long now) {
        if (busy) return;
        busy = true;
        foundAt = now;
        int mine = job, most = host.limit();
        double a = hereLat, b = hereLon, c = lat, d = lon;
        String name = to;
        worker.execute(() -> {
            Guide g = null;
            Guide.Route r = null;
            try { g = host.guide(); if (g != null) r = g.find(a, b, c, d, name, most); } catch (RuntimeException | OutOfMemoryError ignored) { }
            Guide.Follow f = r == null ? null : new Guide.Follow(g, r);
            main.execute(() -> {
                if (mine != job) return;
                busy = false;
                boolean again = follow != null;
                follow = f;
                straight = f == null ? (float) Geo.metres(hereLat, hereLon, lat, lon) : -1;
                if (f != null) f.moved(hereLat, hereLon, 10, 0);
                if (!told) {
                    told = true;
                    if (f == null) host.say(to, "The map has no way there. Follow the line, " + Guide.far(straight) + " straight", 0);
                    else if (f.r.harder) host.say("Harder run ahead", "The only way to " + to + " uses " + runs(f.r, most), 0);
                    else host.say(title(), Guide.sum(f.r), 0);
                } else if (again && f != null) host.say(title(), "New way from here", 0);
                host.changed();
            });
        });
    }

    private static String runs(Guide.Route r, int most) {
        for (Guide.Step s : r.steps) if (s.kind == Guide.RUN && Guide.hard(Guide.RUN, s.diff) == r.hardest)
            return "a " + (s.diff == 5 ? "ungroomed" : Guide.GRADE[r.hardest].toLowerCase(java.util.Locale.ROOT)) + " run" + (s.name.isEmpty() ? "" : ", " + s.name);
        return "a harder run";
    }

    /** A new position of mine. now: any steady clock, ms. */
    void moved(double la, double lo, float accuracy, float speed, long now) {
        hereLat = la; hereLon = lo;
        if (!on || accuracy > 80) return;
        if (friend != 0) {
            double[] f = host.friend(friend);
            if (f != null) {
                boolean far = Geo.metres(lat, lon, f[0], f[1]) > 120;
                if (far && now - foundAt > 45_000 || follow == null && straight >= 0) { lat = f[0]; lon = f[1]; if (far) { find(now); return; } }
            }
        }
        if (follow == null) {
            if (straight >= 0) {
                straight = (float) Geo.metres(la, lo, lat, lon);
                if (straight < 30) { there(); return; }
            }
            if (straight < 0 || now - foundAt > 60_000) find(now);
            host.changed();
            return;
        }
        int e = follow.moved(la, lo, accuracy, speed);
        if (e == Guide.Follow.ARRIVED) { there(); return; }
        if (e == Guide.Follow.LOST && now - foundAt > 8_000) find(now);
        if (e == Guide.Follow.SOON) { Guide.Step n = follow.next(); if (n != null) host.say(Guide.say(n, false), "In " + Guide.far(follow.toNext), n.kind == Guide.RUN ? n.turn : 0); }
        host.changed();
    }

    private void there() { String t = to; stop(); host.say("You're there", t, 0); }

    // ---- for the screen

    /** "Left onto Skyline" */
    String title() {
        if (!on) return "";
        if (follow == null) return straight < 0 ? "Finding the way" : to;
        Guide.Step n = follow.next();
        return begins() ? Guide.say(follow.now(), true) : n == null ? to : Guide.say(n, false);
    }
    private boolean begins() { Guide.Step k = follow.now(); return k.len - follow.toNext < 50 && k.len > 70 && (follow.step == 0 || k.kind == Guide.LIFT); }
    /** "120 m", or "" while looking */
    String far() { return !on ? "" : follow == null ? straight < 0 ? "" : Guide.far(straight) : begins() ? "Now" : Guide.far(follow.next() == null ? follow.left : follow.toNext); }
    /** -1 left, 1 right, 0 straight on */
    int turn() { if (!on || follow == null || begins()) return 0; Guide.Step n = follow.next(); return n == null || n.kind != Guide.RUN ? 0 : n.turn; }
    /** "2 lifts, about 25 min, blue at most" */
    String sum() { return follow == null ? straight < 0 ? "" : "Straight line only" : Guide.sum(follow.r); }
}
