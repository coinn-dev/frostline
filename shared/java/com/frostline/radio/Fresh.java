package com.frostline.radio;

import android.content.SharedPreferences;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stops a recording of our radio from being played back at us later. Every sealed packet has an 8-byte number that is used
 * once and can't be changed. It used to be random; now it holds a mark, the time and a counter. Versions before 4.19 don't
 * look inside, so they get along.
 *
 * Times are only compared with the newest one from the same friend, never trusted by themselves: a watch with a wrong
 * clock is still heard. Friends on an older version carry no time and are let through, until they first send one.
 */
final class Fresh {
    private static final long MARK = 0x4652L << 48;
    static final int QUICK_S = 120, SLOW_S = 3 * 3600 + 900;      // calls; messages, which the mailbox may keep for three hours

    // ---- sending
    private static final AtomicInteger count = new AtomicInteger(new java.security.SecureRandom().nextInt());
    private static volatile long base = Long.MIN_VALUE;            // seconds: the time when this device was started

    /** The clock of this device, in seconds. It never goes back, whatever happens to the clock on the screen. */
    static long now() {
        if (base == Long.MIN_VALUE) base = System.currentTimeMillis() / 1000 - SystemClock.elapsedRealtime() / 1000;
        return base + SystemClock.elapsedRealtime() / 1000;
    }
    static long number() { return MARK | (now() & 0xFFFFFFFFL) << 16 | count.incrementAndGet() & 0xFFFF; }

    // ---- receiving
    private final Map<Integer, Long> newest = new HashMap<>();     // friend -> their latest time
    private final Map<Long, Boolean> quick = few(8192), slow = few(8192);
    private static Map<Long, Boolean> few(int n) {
        return new LinkedHashMap<Long, Boolean>() { @Override protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) { return size() > n; } };
    }

    /** Only for a packet whose seal was right. call: part of a live call or a greeting. @return false for one from the past */
    synchronized boolean ok(int from, boolean call, long number) {
        Long last = newest.get(from);
        if ((number & 0xFFFFL << 48) != MARK) return last == null;
        long t = number >>> 16 & 0xFFFFFFFFL, now = now();
        if (last != null && t < last - (call ? QUICK_S : SLOW_S)) {
            // Older than what they sent before. Unless that was in the future and this is right now: then their clock was put right.
            if (last <= now + QUICK_S || Math.abs(t - now) > QUICK_S) return false;
            last = null;
        }
        if ((call ? quick : slow).put(number * 31 + from, Boolean.TRUE) != null) return false;
        if (last == null || t > last) { newest.put(from, t); if (newest.size() > 300) newest.remove(newest.entrySet().stream().min(Map.Entry.comparingByValue()).get().getKey()); }
        return true;
    }

    // ---- remembered while the app is off
    void load(SharedPreferences p) {
        long was = p.getLong("freshNow", 0);
        if (was > now()) base += was - now();
        synchronized (this) {
            for (String s : p.getString("freshSeen", "").split(",")) try {
                int i = s.indexOf(':');
                if (i > 0) newest.merge(Integer.parseInt(s.substring(0, i)), Long.parseLong(s.substring(i + 1)), Math::max);
            } catch (NumberFormatException ignored) { }
        }
    }
    void save(SharedPreferences p) {
        StringBuilder b = new StringBuilder();
        synchronized (this) { for (Map.Entry<Integer, Long> e : newest.entrySet()) b.append(b.length() == 0 ? "" : ",").append(e.getKey()).append(':').append(e.getValue()); }
        p.edit().putLong("freshNow", now()).putString("freshSeen", b.toString()).apply();
    }
}
