package com.frostline.radio;

import java.util.TimeZone;

/** Counts mobile data and keeps it under the daily limit. Wi-Fi is free. The last megabyte of a day is for messages, never voice. */
final class DataSaver {
    static final int OFF = 0;
    /** What the setting means: Off, 1 MB, 50 MB, 200 MB a day. */
    static final long[] LIMIT = {0, 1_000_000, 50_000_000, 200_000_000};
    private static final long FOR_MESSAGES = 1_000_000, DAY_MS = 86_400_000L;

    private long day, used;

    DataSaver(long day, long used) { this.day = day; this.used = used; }

    synchronized boolean message(int mode, boolean metered, int bytes, long t) {
        if (mode == OFF) return false;
        roll(t);
        return !metered || used + bytes <= LIMIT[mode];
    }
    synchronized boolean voice(int mode, boolean metered, long t) {
        if (mode == OFF) return false;
        roll(t);
        return !metered || used < LIMIT[mode] - FOR_MESSAGES;
    }
    /** What was really sent and received, wrapping included. */
    synchronized void used(int bytes, boolean metered, long t) { roll(t); if (metered) used += bytes; }
    synchronized long usedToday(long t) { roll(t); return used; }
    synchronized long day() { return day; }
    private void roll(long t) { long d = (t + TimeZone.getDefault().getOffset(t)) / DAY_MS; if (d != day) { day = d; used = 0; } }
}
