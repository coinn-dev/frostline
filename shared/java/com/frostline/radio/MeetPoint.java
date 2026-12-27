package com.frostline.radio;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The Regroup point: where it is, who has arrived, and when it is finished. */
public final class MeetPoint {
    private static final long LIFE_MS = 3 * 3_600_000L, STAY_MS = 8_000;

    private Note point;
    private long madeAt;
    private final Set<Integer> arrived = new HashSet<>();
    private final Map<Integer, Long> insideSince = new HashMap<>();

    /** A new point from me or a friend. The newest one wins. Returns true if it is now the active one. */
    public synchronized boolean set(Note n, long now) {
        long made = now - n.ageSeconds * 1000L;
        if (n.kind != Note.MEET || now - made > LIFE_MS) return false;
        if (point != null && point.id != n.id && made < madeAt) return false;
        if (point != null && point.id == n.id) return false;
        point = n; madeAt = made;
        arrived.clear(); insideSince.clear();
        return true;
    }

    public synchronized void clear(int pointId) { if (point != null && point.id == pointId) point = null; }
    public synchronized Note active(long now) {
        if (point != null && now - madeAt > LIFE_MS) point = null;
        return point;
    }

    /** Any rider's position, mine included. True once, when that rider has just arrived. */
    public synchronized boolean position(int rider, double lat, double lon, float accuracy, long now) {
        if (active(now) == null || arrived.contains(rider)) return false;
        double d = Geo.metres(lat, lon, point.lat, point.lon);
        if (d > Math.max(35, Math.min(60, accuracy + 20))) { insideSince.remove(rider); return false; }
        Long since = insideSince.get(rider);
        if (since == null) { insideSince.put(rider, now); return false; }
        return now - since >= STAY_MS && arrived.add(rider);  // riding past doesn't count
    }

    public synchronized void arrived(int rider, int pointId) { if (point != null && point.id == pointId) arrived.add(rider); }
    public synchronized int arrivedCount() { return arrived.size(); }

    /** True once everybody is there: say "Everyone's here" and clear the marker. */
    public synchronized boolean finished(Set<Integer> everyone) {
        if (point == null || everyone.size() < 2 || !arrived.containsAll(everyone)) return false;
        point = null;
        return true;
    }

    public synchronized float metres(double lat, double lon) { return point == null ? -1 : (float) Geo.metres(lat, lon, point.lat, point.lon); }
    public synchronized float bearing(double lat, double lon) { return point == null ? 0 : Geo.bearing(lat, lon, point.lat, point.lon); }
}
