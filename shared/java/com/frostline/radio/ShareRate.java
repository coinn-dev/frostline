package com.frostline.radio;

/** How often this watch should send its position. Fast only when close AND a friend is looking. */
public final class ShareRate {
    private ShareRate() {}

    /**
     * nearestWatcherMetres: distance to the closest friend whose ring is on screen now, or -1 if none.
     * Returns milliseconds between position messages.
     */
    public static long sendEveryMs(float nearestWatcherMetres, boolean powerSaver, boolean talking) {
        if (nearestWatcherMetres < 0) return powerSaver ? 30_000 : 15_000;  // as today
        long ms = nearestWatcherMetres < 60 ? 1_000
                : nearestWatcherMetres < 150 ? 2_000
                : nearestWatcherMetres < 400 ? 4_000 : 10_000;
        if (powerSaver) ms *= 2;
        return talking ? Math.max(ms, 3_000) : ms;                          // voice comes first
    }

    /** GPS rate to ask for: never faster than we send. */
    public static long gpsEveryMs(long sendEveryMs) {
        return Math.min(sendEveryMs, 5_000);
    }
}
