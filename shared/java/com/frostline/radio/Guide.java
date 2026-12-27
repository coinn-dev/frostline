package com.frostline.radio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Finds the way across a resort: down the runs, up the lifts, and on foot where the map leaves a gap. Works from the map
 * file alone, with no signal. It knows what is drawn on the map, not what is open today.
 * Metres from a corner point: x east, y north.
 */
final class Guide {
    static final int RUN = 0, LIFT = 1, WALK = 2;
    private static final int AREA = 6;                       // an open slope, drawn as an outline
    private static final float JOIN = 28, GAP = 170, HIKE = 350, NEAR = 60, FAR = 400;

    interface Height { float at(double lat, double lon); }

    /** One thing to do: a run, a lift or a short walk. */
    static final class Step {
        int kind, diff, turn;                                // turn into it: -1 left, 0 straight on, 1 right
        boolean guess;                                       // nobody has drawn this slope: it runs beside the lift of this name
        String name = "";
        float[] m;                                           // x, y, x, y
        float len;
    }
    static final class Route {
        final List<Step> steps = new ArrayList<>();
        double lat, lon;                                     // where it ends
        String to = "";
        float seconds;
        int lifts, hardest;                                  // hardest: 1 green, 2 blue, 3 black, 4 double black or off the groomed runs
        boolean guess;                                       // part of it isn't drawn on the map
        boolean harder;                                      // there was no way within the limit
        float metres() { float n = 0; for (Step s : steps) n += s.len; return n; }
    }

    private static final class Way { int kind, diff; String name; float[] m; boolean guess; }

    final double lat0, lon0, kx;
    static final double KY = 110_540;
    private final Height height;
    private final List<Way> ways = new ArrayList<>();
    private float[] nx = new float[4096], ny = new float[4096], nh = new float[4096];
    private int[] nw = new int[4096];                        // the way each point belongs to
    private byte[] end = new byte[4096];                     // 1: an end of something, 2: bottom of a lift, 4: top of a lift
    private int n, e;
    private int[] ef = new int[16384], et = new int[16384];  // from, to
    private float[] ec = new float[16384];                   // seconds
    private byte[] ek = new byte[16384];                     // 0: along its own way, 1: a step across, 2: on foot
    private int[] first;                                     // edges of node i: first[i] to first[i + 1], in order[]
    private int[] order;
    private final Map<Long, int[]> cells = new HashMap<>();

    Guide(double lat, double lon, Height h) { lat0 = lat; lon0 = lon; kx = 111_320 * Math.cos(Math.toRadians(lat)); height = h; }

    float x(double lon) { return (float) ((lon - lon0) * kx); }
    float y(double lat) { return (float) ((lat - lat0) * KY); }
    double lat(float y) { return lat0 + y / KY; }
    double lon(float x) { return lon0 + x / kx; }

    // ------------------------------------------------------------ the network

    /** A line of the map. ll: lat, lon, lat, lon. Lifts carry their type in diff: 2 gondola, 1 chair, 3 chair that also takes
     *  people down, 0 drag lift. A run of 6 is a link trail. */
    void add(int kind, int diff, String name, double[] ll) {
        if (ll.length < 4 || kind != RUN && kind != LIFT && kind != AREA) return;
        int k = ll.length / 2;
        float[] m = new float[k * 2], h = new float[k];
        for (int i = 0; i < k; i++) { m[2 * i] = x(ll[2 * i + 1]); m[2 * i + 1] = y(ll[2 * i]); h[i] = height.at(ll[2 * i], ll[2 * i + 1]); }
        Way w = new Way();
        w.kind = kind; w.diff = diff; w.name = name == null ? "" : name; w.m = m;
        int id = ways.size();
        ways.add(w);
        if (kind == AREA) { area(id, w, h); return; }
        if (kind == LIFT ? h[0] > h[k - 1] : h[0] < h[k - 1] - 1) { turn(m); float t = h[0]; h[0] = h[k - 1]; h[k - 1] = t; }
        if (kind == LIFT) {
            int a = node(m[0], m[1], h[0], id, 3), b = node(m[2 * k - 2], m[2 * k - 1], h[k - 1], id, 5);
            float t = 150 + length(m) / (diff == 2 ? 5f : 2.5f);            // queue, then the ride
            edge(a, b, t, 0);
            if (diff >= 2) edge(b, a, t + 60, 0);
            return;
        }
        boolean flat = Math.abs(h[0] - h[k - 1]) < 8;                       // a link between slopes: ridden both ways
        int was = -1;
        for (int i = 0; i < k; i++) {
            float ax = i == 0 ? m[0] : m[2 * i - 2], ay = i == 0 ? m[1] : m[2 * i - 1], d = (float) Math.hypot(m[2 * i] - ax, m[2 * i + 1] - ay);
            int cut = i == 0 ? 1 : Math.max(1, (int) (d / 30));
            for (int q = 1; q <= cut; q++) {
                float px = ax + (m[2 * i] - ax) * q / cut, py = ay + (m[2 * i + 1] - ay) * q / cut;
                int now = node(px, py, height.at(lat(py), lon(px)), id, i == 0 || i == k - 1 && q == cut ? 1 : 0);
                if (was >= 0) { float c = d / cut / (flat ? 3 : 8); edge(was, now, c, 0); if (flat) edge(now, was, c * 1.3f, 0); }
                was = now;
            }
        }
    }

    /** Down an open slope from any corner to any lower one. */
    private void area(int id, Way w, float[] h) {
        int k = h.length, by = Math.max(1, (k + 23) / 24), c = 0;
        int[] at = new int[k / by + 1];
        for (int i = 0; i < k; i += by) at[c++] = node(w.m[2 * i], w.m[2 * i + 1], h[i], id, 1);
        for (int i = 0; i < c; i++) for (int j = 0; j < c; j++) if (nh[at[i]] > nh[at[j]] || i < j && nh[at[i]] == nh[at[j]])
            edge(at[i], at[j], dist(at[i], at[j]) / 6, 0);
    }

    private static void turn(float[] m) {
        for (int a = 0, z = m.length - 2; a < z; a += 2, z -= 2) {
            float t = m[a]; m[a] = m[z]; m[z] = t;
            t = m[a + 1]; m[a + 1] = m[z + 1]; m[z + 1] = t;
        }
    }

    private int node(float x, float y, float h, int way, int what) {
        if (n == nx.length) { int k = n * 2; nx = Arrays.copyOf(nx, k); ny = Arrays.copyOf(ny, k); nh = Arrays.copyOf(nh, k); nw = Arrays.copyOf(nw, k); end = Arrays.copyOf(end, k); }
        nx[n] = x; ny[n] = y; nh[n] = h; nw[n] = way; end[n] = (byte) what;
        return n++;
    }
    private void edge(int a, int b, float sec, int kind) {
        if (e == ef.length) { int k = e * 2; ef = Arrays.copyOf(ef, k); et = Arrays.copyOf(et, k); ec = Arrays.copyOf(ec, k); ek = Arrays.copyOf(ek, k); }
        ef[e] = a; et[e] = b; ec[e] = sec; ek[e++] = (byte) kind;
    }
    private float dist(int a, int b) { return (float) Math.hypot(nx[a] - nx[b], ny[a] - ny[b]); }

    private static final int CELL = 60;
    private static long cell(int x, int y) { return (long) x << 32 ^ y & 0xFFFFFFFFL; }

    /** Points within r of a place, as an array ending in -1. */
    private int[] near(float x, float y, float r) {
        int[] o = new int[64];
        int c = 0, k = (int) (r / CELL) + 1, cx = (int) Math.floor(x / CELL), cy = (int) Math.floor(y / CELL);
        for (int a = -k; a <= k; a++) for (int b = -k; b <= k; b++) {
            int[] l = cells.get(cell(cx + a, cy + b));
            if (l != null) for (int i = 1; i <= l[0]; i++) if (Math.hypot(nx[l[i]] - x, ny[l[i]] - y) <= r) { if (c + 1 >= o.length) o = Arrays.copyOf(o, c * 2); o[c++] = l[i]; }
        }
        o[c] = -1;
        return o;
    }

    /** A chairlift or drag lift with no run anywhere near its top: people do ski down there, only nobody has drawn it. */
    private void slopes() {
        int k = ways.size(), was = n;
        for (int i = 0; i < was; i++) {
            Way l = ways.get(nw[i]);
            if ((end[i] & 4) == 0 || l.guess || l.diff == 2 || i == 0) continue;
            int foot = i - 1;                                                  // a lift's two ends are added together
            float drop = nh[i] - nh[foot], len = length(l.m);
            if (drop < 5 || len > 1_600 || drop / len > 0.45f) continue;
            boolean alone = true;
            for (int j = 0; j < was && alone; j++) alone = ways.get(nw[j]).kind == LIFT || dist(i, j) > GAP;
            if (!alone) continue;
            Way w = new Way();
            w.kind = RUN; w.diff = 0; w.name = l.name; w.guess = true;
            w.m = l.m.clone();
            turn(w.m);
            ways.add(w);
            int a = node(nx[i], ny[i], nh[i], k, 1), b = node(nx[foot], ny[foot], nh[foot], k, 1);
            k++;
            edge(a, b, len / 4, 0);
        }
    }

    /** All lines are in: join them where they meet or nearly meet. */
    Guide ready() {
        slopes();
        for (int i = 0; i < n; i++) {
            long c = cell((int) Math.floor(nx[i] / CELL), (int) Math.floor(ny[i] / CELL));
            int[] l = cells.get(c);
            if (l == null) cells.put(c, l = new int[8]);
            if (l[0] + 1 == l.length) cells.put(c, l = Arrays.copyOf(l, l.length * 2));
            l[++l[0]] = i;
        }
        for (int i = 0; i < n; i++) {
            boolean tip = end[i] != 0;
            for (int j : near(nx[i], ny[i], tip ? HIKE : 90)) {
                if (j < 0) break;
                if (nw[j] == nw[i]) continue;
                float d = dist(i, j), up = nh[j] - nh[i];
                if (d <= JOIN) edge(i, j, 1 + d / 4, 1);
                else if (tip && d <= GAP ? up < 12 || d < 60 && up < 20 : (end[j] & 2) != 0 && up < (tip ? 15 : 8)) edge(i, j, 15 + d * (d > GAP ? 2.4f : up > 0 ? 1.6f : 1.1f), 2);      // further only to a lift
            }
        }
        first = new int[n + 1];
        order = new int[e];
        for (int i = 0; i < e; i++) first[ef[i] + 1]++;
        for (int i = 0; i < n; i++) first[i + 1] += first[i];
        int[] at = first.clone();
        for (int i = 0; i < e; i++) order[at[ef[i]]++] = i;
        return this;
    }

    boolean empty() { return n == 0; }

    // ------------------------------------------------------------ the way

    /** 1 green to 4 double black. A run the map doesn't grade counts as blue. */
    static int hard(int kind, int diff) { return kind == LIFT ? 0 : diff == 0 ? 2 : diff == 5 ? 4 : diff == 6 ? 1 : diff; }

    /** @param limit the hardest run to use: 1 green, 2 blue, 3 black. Only broken if there is no other way: see Route.harder
     *  @return null if the map has no way there */
    Route find(double fromLat, double fromLon, double toLat, double toLon, String name, int limit) {
        if (n == 0) return null;
        float sx = x(fromLon), sy = y(fromLat), gx = x(toLon), gy = y(toLat), gh = height.at(toLat, toLon), sh = height.at(fromLat, fromLon);
        float[] cost = new float[n], goal = new float[n];
        int[] by = new int[n];
        boolean[] done = new boolean[n];
        Arrays.fill(cost, Float.MAX_VALUE);
        Arrays.fill(goal, -1);
        Arrays.fill(by, -1);
        boolean any = false;
        for (float r : new float[]{NEAR, FAR}) {
            for (int j : near(gx, gy, r)) {
                if (j < 0) break;
                float d = (float) Math.hypot(nx[j] - gx, ny[j] - gy);
                if (d > JOIN && gh - nh[j] > 12) continue;                  // no climbing at the end
                goal[j] = d * 1.2f;
                any = true;
            }
            if (any) break;
        }
        if (!any) return null;
        PriorityQueue<Long> q = new PriorityQueue<>();
        int ride = riding(sx, sy);
        if (ride >= 0) { cost[ride] = 60; q.add(key(60, ride)); }           // on a lift already: the way starts at its top
        else for (float r : new float[]{NEAR, FAR}) {
            for (int j : near(sx, sy, r)) {
                if (j < 0) break;
                float d = (float) Math.hypot(nx[j] - sx, ny[j] - sy);
                if (d > JOIN && nh[j] - sh > 8) continue;
                cost[j] = d * (r == NEAR ? 0.6f : 1.2f);
                q.add(key(cost[j], j));
            }
            if (!q.isEmpty()) break;
        }
        int best = -1;
        float least = Float.MAX_VALUE;
        while (!q.isEmpty()) {
            long k = q.poll();
            int i = (int) (k & 0xFFFFFF);
            if (done[i]) continue;
            done[i] = true;
            if (cost[i] >= least) break;
            if (goal[i] >= 0 && cost[i] + goal[i] < least) { least = cost[i] + goal[i]; best = i; }
            for (int a = first[i]; a < first[i + 1]; a++) {
                int id = order[a], j = et[id];
                if (done[j]) continue;
                float c = cost[i] + ec[id];
                if (ek[id] == 0) {
                    Way w = ways.get(nw[i]);
                    int over = hard(w.kind, w.diff) - limit;
                    if (over > 0) c += dist(i, j) * 12 * over;                // a long way round is better than a run that is too hard
                }
                if (c < cost[j]) { cost[j] = c; by[j] = id; q.add(key(c, j)); }
            }
        }
        if (best < 0) return null;
        List<Integer> path = new ArrayList<>();
        int at = best;
        while (by[at] >= 0) { path.add(by[at]); at = ef[by[at]]; }
        java.util.Collections.reverse(path);
        return route(path, at, best, sx, sy, gx, gy, toLat, toLon, name, limit);
    }
    private static long key(float c, int i) { return (long) (c * 8) << 24 | i; }

    /** The top of the lift I am sitting on, or -1. Riding under a lift is far more common, so a run close by wins. */
    private int riding(float x, float y) {
        int best = -1;
        float close = 16;
        for (int i = 0; i < n; i++) {
            if ((end[i] & 4) == 0) continue;
            float[] m = ways.get(nw[i]).m;
            if (Math.hypot(m[0] - x, m[1] - y) < 50 || Math.hypot(m[m.length - 2] - x, m[m.length - 1] - y) < 40) continue;
            float d = away(m, x, y);
            if (d < close) { close = d; best = i; }
        }
        if (best >= 0) for (int j : near(x, y, 34)) { if (j < 0) break; if (ways.get(nw[j]).kind != LIFT) return -1; }
        return best;
    }

    static float away(float[] m, float x, float y) {
        float best = 1e9f;
        for (int i = 0; i + 3 < m.length; i += 2) {
            float dx = m[i + 2] - m[i], dy = m[i + 3] - m[i + 1], l = dx * dx + dy * dy, u = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - m[i]) * dx + (y - m[i + 1]) * dy) / l));
            best = Math.min(best, (float) Math.hypot(m[i] + u * dx - x, m[i + 1] + u * dy - y));
        }
        return best;
    }

    private static final class Pts {
        float[] a = new float[64]; int n;
        void add(float x, float y) { if (n >= 2 && Math.hypot(a[n - 2] - x, a[n - 1] - y) < 0.5) return; if (n + 2 > a.length) a = Arrays.copyOf(a, n * 2); a[n++] = x; a[n++] = y; }
        void all(float[] m) { for (int i = 0; i + 1 < m.length; i += 2) add(m[i], m[i + 1]); }
        float[] get() { return Arrays.copyOf(a, n); }
    }

    private Route route(List<Integer> path, int start, int last, float sx, float sy, float gx, float gy, double toLat, double toLon, String name, int limit) {
        Route r = new Route();
        r.lat = toLat; r.lon = toLon; r.to = name == null ? "" : name;
        List<Step> s = r.steps;
        Pts p = new Pts();
        p.add(sx, sy);
        Step now = null;
        if (Math.hypot(nx[start] - sx, ny[start] - sy) > 45 && riding(sx, sy) < 0) { p.add(nx[start], ny[start]); close(s, step(WALK, 0, ""), p); p = new Pts(); }
        int way = -1;
        for (int id : path) {
            int a = ef[id], b = et[id];
            if (ek[id] == 1) { continue; }
            if (ek[id] == 2) {
                if (now != null) { close(s, now, p); now = null; p = new Pts(); }
                way = -1;
                p.add(nx[a], ny[a]); p.add(nx[b], ny[b]);
                close(s, step(WALK, 0, ""), p);
                p = new Pts();
                p.add(nx[b], ny[b]);
                continue;
            }
            Way w = ways.get(nw[a]);
            if (nw[a] != way || now == null) {
                if (now != null) { close(s, now, p); p = new Pts(); }
                now = step(w.kind == LIFT ? LIFT : RUN, w.diff, w.name);
                now.guess = w.guess;
                way = nw[a];
                p.add(nx[a], ny[a]);
            }
            if (w.kind == LIFT) {
                float[] m = w.m.clone();
                if ((end[a] & 4) != 0) turn(m);
                p.all(m);
            } else if (w.kind == AREA) {                                      // straight across, not along its outline
                if (p.n >= 4 && Math.hypot(p.a[p.n - 2] - nx[a], p.a[p.n - 1] - ny[a]) < 1) p.n -= 2;
                p.add(nx[b], ny[b]);
            } else if (w.guess) p.all(w.m); else p.add(nx[b], ny[b]);
        }
        if (now != null) { close(s, now, p); p = new Pts(); }
        if (Math.hypot(gx - nx[last], gy - ny[last]) > 45) { p = new Pts(); p.add(nx[last], ny[last]); p.add(gx, gy); close(s, step(WALK, 0, ""), p); }
        tidy(s);
        if (s.isEmpty()) { p = new Pts(); p.add(sx, sy); p.add(gx + 0.6f, gy); close(s, step(WALK, 0, ""), p); }
        for (int i = 0; i < s.size(); i++) {
            Step k = s.get(i);
            if (i > 0) k.turn = way(s.get(i - 1).m, k.m);
            if (k.kind == LIFT) r.lifts++;
            r.guess |= k.guess;
            r.hardest = Math.max(r.hardest, k.kind == RUN ? hard(RUN, k.diff) : 0);
            r.seconds += k.kind == LIFT ? 150 + k.len / (k.diff == 2 ? 5 : 2.5f) : k.kind == WALK ? k.len * 1.2f : k.len / 6;
        }
        r.harder = r.hardest > limit;
        return r;
    }

    private static Step step(int kind, int diff, String name) { Step s = new Step(); s.kind = kind; s.diff = diff; s.name = name; return s; }
    private static void close(List<Step> l, Step s, Pts p) { s.m = p.get(); s.len = length(s.m); if (p.n >= 4) l.add(s); }

    private static float length(float[] m) { float n = 0; for (int i = 2; i + 1 < m.length; i += 2) n += Math.hypot(m[i] - m[i - 2], m[i + 1] - m[i - 1]); return n; }

    /** The map cuts runs into pieces, and a crossing isn't a turn: fewer, longer steps. */
    private static void tidy(List<Step> s) {
        for (int i = 0; i < s.size(); ) {
            Step a = s.get(i), b = i + 1 < s.size() ? s.get(i + 1) : null, z = i > 0 ? s.get(i - 1) : null;
            boolean stub = a.kind == RUN && !a.guess && a.len < 60 || a.kind == WALK && a.len < 35;
            if (b != null && a.kind == b.kind && a.kind != LIFT && a.guess == b.guess && (a.kind == WALK || a.name.equals(b.name) && (!a.name.isEmpty() || hard(RUN, a.diff) == hard(RUN, b.diff)))) {
                if (hard(RUN, b.diff) > hard(RUN, a.diff)) a.diff = b.diff;
                join(a, b); s.remove(i + 1); i = Math.max(0, i - 1);
            } else if (stub && b != null && s.size() > 1) { b.m = glue(a.m, b.m); b.len = length(b.m); s.remove(i); i = Math.max(0, i - 1); }
            else if (stub && b == null && z != null) { join(z, a); s.remove(i); }
            else i++;
        }
    }
    private static void join(Step a, Step b) { a.m = glue(a.m, b.m); a.len = length(a.m); }
    private static float[] glue(float[] a, float[] b) { float[] o = Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, o, a.length, b.length); return o; }

    /** Which way to turn from the end of one line into the start of another. */
    private static int way(float[] a, float[] b) {
        float[] u = lean(a, true), v = lean(b, false);
        double d = Math.toDegrees(Math.atan2(u[0] * v[1] - u[1] * v[0], u[0] * v[0] + u[1] * v[1]));     // left is positive
        return d > 28 ? -1 : d < -28 ? 1 : 0;
    }
    private static float[] lean(float[] m, boolean tail) {
        int z = m.length - 2, i = tail ? z : 0, j = i;
        while (tail ? j > 0 : j < z) { j += tail ? -2 : 2; if (Math.hypot(m[j] - m[i], m[j + 1] - m[i + 1]) > 45) break; }
        return tail ? new float[]{m[i] - m[j], m[i + 1] - m[j + 1]} : new float[]{m[j] - m[i], m[j + 1] - m[i + 1]};
    }

    // ------------------------------------------------------------ in words

    static final String[] GRADE = {"", "Green", "Blue", "Black", "Double black"};

    /** "Skyline", "Gondola Adam", "the blue run", "the chairlift" */
    static String name(Step s) {
        if (s.kind == WALK) return "Walk " + far(s.len);
        if (s.guess) return "the slope beside " + (s.name.isEmpty() ? "the lift" : s.name);
        if (s.kind == RUN && s.diff == 6) return s.name.isEmpty() ? "the link trail" : s.name;
        if (!s.name.isEmpty()) return s.name;
        if (s.kind == LIFT) return s.diff == 2 ? "the gondola" : s.diff > 0 ? "the chairlift" : "the drag lift";
        return s.diff == 0 ? "the run" : s.diff == 5 ? "the ungroomed run" : "the " + GRADE[hard(RUN, s.diff)].toLowerCase(Locale.ROOT) + " run";
    }
    /** "Left onto Skyline", "Take Gondola Adam", "Walk 80 m" */
    static String say(Step s, boolean begin) {
        if (s.kind == WALK) return name(s);
        if (s.kind == LIFT) return "Take " + name(s);
        if (s.guess) return "Down " + name(s);
        return (begin ? "Ride " : s.turn < 0 ? "Left onto " : s.turn > 0 ? "Right onto " : "Onto ") + name(s);
    }
    static String far(float m) { return m < 1000 ? Math.max(10, Math.round(m / 10) * 10) + " m" : String.format(Locale.US, "%.1f km", m / 1000); }
    /** "2 lifts, about 25 min, blue at most" */
    static String sum(Route r) {
        int min = Math.max(1, Math.round(r.seconds / 60));
        return (r.lifts == 0 ? "" : r.lifts + (r.lifts == 1 ? " lift, " : " lifts, ")) + "about " + min + " min" + (r.hardest == 0 ? "" : ", " + GRADE[r.hardest].toLowerCase(Locale.ROOT) + (r.hardest == 1 ? "" : " at most")) + (r.guess ? ", partly not drawn on the map" : "");
    }

    // ------------------------------------------------------------ following it

    /** Keeps the place on a route while its rider moves. */
    static final class Follow {
        static final int NOTHING = 0, SOON = 1, STEP = 2, LOST = 3, ARRIVED = 4;
        final Route r;
        final Guide g;
        int step;                                            // what the rider is doing now
        float toNext, left;                                  // metres to the end of this step, and of the whole way
        private final float[] m, at;                         // all points, and how far along each one is
        private final int[] of;
        private float along;
        private int said = -1, off;
        private boolean finished;

        Follow(Guide g, Route r) {
            this.g = g; this.r = r;
            int k = 0;
            for (Step s : r.steps) k += s.m.length;
            m = new float[k]; at = new float[k / 2]; of = new int[k / 2];
            k = 0;
            for (int i = 0; i < r.steps.size(); i++) for (int q = 0; q + 1 < r.steps.get(i).m.length; q += 2, k++) {
                m[2 * k] = r.steps.get(i).m[q]; m[2 * k + 1] = r.steps.get(i).m[q + 1];
                of[k] = i;
                at[k] = k == 0 ? 0 : at[k - 1] + (float) Math.hypot(m[2 * k] - m[2 * k - 2], m[2 * k + 1] - m[2 * k - 1]);
            }
            left = at[at.length - 1];
            toNext = r.steps.get(0).len;
        }

        /** The next thing to do, or null on the last step. */
        Step next() { return step + 1 < r.steps.size() ? r.steps.get(step + 1) : null; }
        Step now() { return r.steps.get(step); }

        /** @param accuracy metres, speed metres a second */
        int moved(double lat, double lon, float accuracy, float speed) {
            if (finished) return NOTHING;
            float x = g.x(lon), y = g.y(lat), best = 1e9f, where = along, off0 = 1e9f;
            int seg = -1;
            for (int i = 0; i + 1 < of.length; i++) {
                float dx = m[2 * i + 2] - m[2 * i], dy = m[2 * i + 3] - m[2 * i + 1], l = dx * dx + dy * dy;
                float u = l == 0 ? 0 : Math.max(0, Math.min(1, ((x - m[2 * i]) * dx + (y - m[2 * i + 1]) * dy) / l));
                float d = (float) Math.hypot(m[2 * i] + u * dx - x, m[2 * i + 1] + u * dy - y), here = at[i] + u * (at[i + 1] - at[i]);
                float jump = here - along;                    // a way can cross itself: the place next to the last one is likelier
                float score = d + (jump < -40 ? (-jump - 40) * 0.25f : jump > 250 ? (jump - 250) * 0.08f : 0);
                if (score < best) { best = score; off0 = d; where = here; seg = i; }
            }
            if (Math.hypot(x - g.x(r.lon), y - g.y(r.lat)) < 30 && at[at.length - 1] - where < 150) { finished = true; left = toNext = 0; return ARRIVED; }
            int kind = seg < 0 ? RUN : r.steps.get(of[seg + 1]).kind;
            if (off0 > Math.max(kind == LIFT ? 70 : 50, Math.min(90, accuracy + 25))) return ++off >= 3 ? LOST : NOTHING;
            off = 0;
            along = where;
            int was = step;
            step = of[seg + 1];
            if (at[seg + 1] - along < 1 && seg + 2 < of.length) step = of[seg + 2];
            left = at[at.length - 1] - along;
            float stop = 0;
            for (int i = 0; i < of.length; i++) if (of[i] == step) stop = at[i];
            toNext = Math.max(0, stop - along);
            if (left < 25) { finished = true; return ARRIVED; }
            if (next() != null && said < step && toNext < Math.max(60, Math.min(160, speed * 9))) { said = step; return SOON; }
            return step != was ? STEP : NOTHING;
        }
    }
}
