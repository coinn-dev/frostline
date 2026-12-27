package com.frostline.radio;

/**
 * Decides what may use the internet. Bluetooth always comes first and is free. Mobile data carries
 * only tiny messages, only when Bluetooth can't reach someone, and stops at a daily limit.
 */
public final class DataSaver {
    public enum Kind { HELP, MEET, QUICK, POSITION, VOICE, MAP, UPDATE }
    public enum Mode { NEVER, SMALL_MESSAGES, EVERYTHING }   // the setting; default SMALL_MESSAGES

    private static final long POSITION_GAP_MS = 5 * 60_000L, DAY_MS = 86_400_000L;
    private final long dailyLimit;
    private long day = -1, used, lastPosition = -POSITION_GAP_MS;

    public DataSaver(long dailyLimitBytes) { dailyLimit = dailyLimitBytes; }

    /** outOfRange: at least one person it is meant for can't be reached by Bluetooth. metered: not on Wi-Fi. */
    public synchronized boolean allow(Kind k, boolean outOfRange, boolean metered, Mode mode, int bytes, long wallClock) {
        if (k == Kind.HELP) return true;                  // help always goes out every way it can
        if (k == Kind.MAP || k == Kind.UPDATE) return !metered;
        if (!outOfRange) return false;                    // Bluetooth already did it
        if (!metered) return true;
        if (mode == Mode.NEVER) return false;
        roll(wallClock);
        if (mode == Mode.SMALL_MESSAGES) {
            if (k == Kind.VOICE || used + bytes > dailyLimit) return false;
            if (k == Kind.POSITION && wallClock - lastPosition < POSITION_GAP_MS) return false;
        }
        return true;
    }

    /** Count what was really sent and received, including connection overhead. */
    public synchronized void used(Kind k, int bytes, boolean metered, long wallClock) {
        roll(wallClock);
        if (metered) used += bytes;
        if (k == Kind.POSITION) lastPosition = wallClock;
    }
    public synchronized long usedToday(long wallClock) { roll(wallClock); return used; }
    private void roll(long t) { long d = t / DAY_MS; if (d != day) { day = d; used = 0; } }
}
