package com.frostline.radio;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Knows who is in range, who has stopped behind the group, and who is waiting at the same lift.
 * Feed it what arrives; call check() every 15 s and just after a link drops.
 */
public final class FriendWatch {
    public enum Range { NEAR, THROUGH_A_FRIEND, WEAK, OUT_OF_RANGE }
    public enum What { OUT_OF_RANGE, BACK, YOU_ARE_OUT_OF_RANGE, YOU_ARE_BACK, LEFT_BEHIND, SAME_LIFT }

    public static final class Event {
        public final What what; public final int rider; public final String text;
        Event(What w, int r, String t) { what = w; rider = r; text = t; }
    }

    /** Send a HELLO if nothing else has been sent for this long. */
    public static final long HELLO_EVERY_MS = 120_000;
    /** Everybody has a direct link: Bluetooth itself says when somebody goes, so nobody needs a hello and the watch can sleep. */
    public static final long DEEP_TICK_MS = 300_000, DEEP_HELLO_MS = 600_000, SETTLE_MS = 300_000;
    private static final long SILENT_MS = 300_000, AFTER_DROP_MS = 20_000;
    private static final long STOPPED_MS = 100_000, REMIND_MS = 10 * 60_000L, HISTORY_MS = 150_000;
    private static final int WEAK_IN = -88, WEAK_OUT = -82;

    private static final class Fix { double lat, lon, alt; long at; }
    private static final class Rider {
        String name = "Friend"; long heard = -1, dropped = -1, behindTold = -REMIND_MS, liftTold = -REMIND_MS, together = -1;
        boolean direct, weak, out, reunion, linked, speaks, helper;
        long failing = -1;                                   // when a call to or from them last got stuck
        final ArrayDeque<Fix> trail = new ArrayDeque<>();
        Fix last() { return trail.peekLast(); }
    }

    private final Map<Integer, Rider> friends = new LinkedHashMap<>();
    private final Rider me = new Rider();
    private boolean alone;

    /** Any packet from this friend. direct: it came straight from them, not through a relay. */
    public synchronized void heard(int id, String name, boolean direct, long now) {
        Rider r = rider(id);
        if (name != null && !name.isEmpty()) r.name = name;
        r.heard = now; r.dropped = -1;
        r.direct = direct;
        if (!direct) r.weak = false;
    }

    /** Version 4.4 and later say hello every two minutes, so silence means something. A 4.3 watch is silent whenever it is idle. */
    public synchronized void speaks(int id) { rider(id).speaks = true; }

    /** A direct Bluetooth link is open: they are in range, however quiet. */
    public synchronized void linked(int id, String name, long now) { heard(id, name, true, now); rider(id).linked = true; }

    public synchronized boolean isOut(int id) { Rider r = friends.get(id); return r != null && r.out; }
    /** Heard over Bluetooth, directly or through somebody, and not lost since. */
    public synchronized boolean near(int id) { Rider r = friends.get(id); return r != null && r.heard >= 0 && !r.out && r.dropped < 0 && r.failing < 0; }

    /** Could a message reach them over Bluetooth? A stuck call a moment ago doesn't count against it. */
    public synchronized boolean reachable(int id) { Rider r = friends.get(id); return r != null && r.heard >= 0 && !r.out && r.dropped < 0; }

    /** Nothing has got through for half a second in the middle of a call: from now on it goes the other ways as well. */
    public synchronized void stuck(int id, long now) { rider(id).failing = now; }
    /** Has a link just dropped, or is one stuck? True long before anybody is told, so that the other ways are ready. */
    public synchronized boolean anyoneSlipping(long now) {
        for (Rider r : friends.values()) {
            if (r.failing >= 0 && now - r.failing > 30_000) r.failing = -1;
            if (!r.helper && (r.failing >= 0 || !r.linked && r.dropped >= 0)) return true;
        }
        return false;
    }
    public synchronized boolean anyoneOut() { for (Rider r : friends.values()) if (r.out && !r.helper) return true; return false; }
    /** A phone left somewhere to pass calls on. It isn't a person: nobody needs to hear that it is out of range, or wait for it. */
    public synchronized void helper(int id, boolean is) { rider(id).helper = is; }
    public synchronized boolean isHelper(int id) { Rider r = friends.get(id); return r != null && r.helper; }

    /** Is every friend I know of on a direct link? Somebody reached through a friend still needs to hear from me. */
    public synchronized boolean allLinked() {
        int n = 0;
        for (Rider r : friends.values()) { if (r.heard < 0 || r.helper) continue; if (!r.linked || r.out) return false; n++; }
        return n > 0;
    }

    public synchronized void linkLost(int id, long now) {
        Rider r = rider(id);
        r.dropped = now;
        r.direct = r.linked = false;
        r.failing = -1;
        for (Rider x : friends.values()) if (x.linked) return;
        for (Rider x : friends.values()) if (x.dropped < 0) x.dropped = now;     // that was my last link: I can't reach the others either
    }

    /** They turned the radio off or left on purpose, so don't raise an alarm. */
    public synchronized void left(int id) { friends.remove(id); }

    public synchronized void signal(int id, int rssi) {
        Rider r = rider(id);
        r.weak = r.weak ? rssi < WEAK_OUT : rssi < WEAK_IN;
    }

    public synchronized void position(int id, double lat, double lon, double alt, long now) { add(rider(id), lat, lon, alt, now); }
    public synchronized void myPosition(double lat, double lon, double alt, long now) { add(me, lat, lon, alt, now); }

    public synchronized Range range(int id) {
        Rider r = friends.get(id);
        return r == null || r.out ? Range.OUT_OF_RANGE : !r.direct ? Range.THROUGH_A_FRIEND : r.weak ? Range.WEAK : Range.NEAR;
    }

    /** liftHere: name of the lift within about 80 m of me, from the trail map, or null. */
    public synchronized List<Event> check(String liftHere, float heading, long now) {
        List<Event> out = new ArrayList<>();
        List<Integer> gone = new ArrayList<>(), back = new ArrayList<>();
        int here = 0, people = 0;
        for (Map.Entry<Integer, Rider> e : friends.entrySet()) {
            Rider r = e.getValue();
            if (r.heard < 0) continue;
            boolean lost = !r.linked && (r.dropped >= 0 && now - r.dropped >= AFTER_DROP_MS || r.speaks && now - r.heard > SILENT_MS);
            if (lost && !r.out) gone.add(e.getKey());
            if (!lost && r.out) back.add(e.getKey());
            r.out = lost;
            if (r.helper) { gone.remove(e.getKey()); back.remove(e.getKey()); } else { people++; if (!lost) here++; }
        }
        boolean nobody = here == 0 && people > 0;
        if (nobody && !alone && !gone.isEmpty()) {
            alone = true; // one buzz, not one per friend
            out.add(new Event(What.YOU_ARE_OUT_OF_RANGE, 0, people == 1
                    ? "Out of range of " + first().name + lastSeen(first(), heading, now)
                    : "You're out of range of everyone"));
        } else {
            for (int id : gone) out.add(new Event(What.OUT_OF_RANGE, id, friends.get(id).name + " is out of range" + lastSeen(friends.get(id), heading, now)));
        }
        if (alone && here > 0) { alone = false; out.add(new Event(What.YOU_ARE_BACK, 0, "Back in range")); }
        for (int id : back) out.add(new Event(What.BACK, id, friends.get(id).name + " is back in range"));

        for (Map.Entry<Integer, Rider> e : friends.entrySet()) {
            Rider r = e.getValue();
            if (r.helper || r.last() == null || me.last() == null) continue;
            double apart = Geo.metres(me.last().lat, me.last().lon, r.last().lat, r.last().lon);
            boolean fresh = now - r.last().at < 75_000;
            // Met up after at least 3 minutes apart: worth one nudge, once we have both stopped here.
            if (fresh && apart < 120) {
                if (r.together < 0 || now - r.together > 180_000) r.reunion = true;
                r.together = now;
            } else if (apart > 250) r.reunion = false;
            if (fresh && !r.out && now - r.behindTold >= REMIND_MS && apart > 250 && stopped(r, now)
                    && moved(me, now) > 200 && !onLift(me, now) && mostOthersMoving(e.getKey(), now)) {
                r.behindTold = now;
                out.add(new Event(What.LEFT_BEHIND, e.getKey(), r.name + " has stopped, " + where(r, heading)));
            }
            if (liftHere != null && r.reunion && fresh && !r.out && apart < 120 && now - r.liftTold >= REMIND_MS
                    && !onLift(r, now) && moved(me, now, 20_000) < 40) {
                r.reunion = false;
                r.liftTold = now;
                out.add(new Event(What.SAME_LIFT, e.getKey(), r.name + " is at " + liftHere + " too"));
            }
        }
        return out;
    }

    private Rider first() { for (Rider r : friends.values()) if (!r.helper && r.heard >= 0) return r; return friends.values().iterator().next(); }
    private Rider rider(int id) {
        Rider r = friends.get(id);
        if (r == null) friends.put(id, r = new Rider());
        return r;
    }

    private static void add(Rider r, double lat, double lon, double alt, long now) {
        Fix f = new Fix(); f.lat = lat; f.lon = lon; f.alt = alt; f.at = now;
        r.trail.add(f);
        while (r.trail.size() > 2 && now - r.trail.peekFirst().at > HISTORY_MS) r.trail.removeFirst();
        while (r.trail.size() > 200) r.trail.removeFirst();
    }

    /** Straight-line metres moved over the recent past. */
    private static double moved(Rider r, long now) { return moved(r, now, STOPPED_MS); }
    private static double moved(Rider r, long now, long span) {
        Fix from = null;
        for (Fix f : r.trail) { if (now - f.at <= span) break; from = f; }
        if (from == null) from = r.trail.peekFirst();
        double far = 0;
        for (Fix f : r.trail) if (f.at >= from.at) far = Math.max(far, Geo.metres(from.lat, from.lon, f.lat, f.lon));
        return far;
    }
    private static boolean stopped(Rider r, long now) { return now - r.trail.peekFirst().at >= STOPPED_MS && moved(r, now) < 30; }
    private static boolean onLift(Rider r, long now) {
        Fix a = null, b = r.last();
        for (Fix f : r.trail) if (now - f.at <= 60_000) { a = f; break; }
        return a != null && b.at - a.at >= 25_000 && (b.alt - a.alt) / ((b.at - a.at) / 1000.0) > 0.4;
    }
    private boolean mostOthersMoving(int except, long now) {
        int moving = 0, all = 0;
        for (Map.Entry<Integer, Rider> e : friends.entrySet()) {
            Rider r = e.getValue();
            if (e.getKey() == except || r.helper || r.out || r.last() == null) continue;
            all++;
            if (moved(r, now) > 100) moving++;
        }
        return moving * 2 >= all; // a whole group at lunch raises nothing
    }

    private String lastSeen(Rider r, float heading, long now) {
        if (r.last() == null || me.last() == null) return "";
        long s = (now - r.last().at) / 1000;
        return ". Last seen " + where(r, heading) + ", " + (s < 90 ? s + " s ago" : s / 60 + " min ago");
    }
    private String where(Rider r, float heading) {
        Fix a = me.last(), b = r.last();
        double d = Geo.metres(a.lat, a.lon, b.lat, b.lon);
        String dist = d < 1000 ? Math.round(d / 10) * 10 + " m" : String.format(Locale.US, "%.1f km", d / 1000);
        if (Float.isNaN(heading)) return dist + " away";
        float t = ((Geo.bearing(a.lat, a.lon, b.lat, b.lon) - heading) % 360 + 360) % 360;
        return dist + (t < 45 || t >= 315 ? " ahead" : t < 135 ? " to your right" : t < 225 ? " behind you" : " to your left");
    }
}
