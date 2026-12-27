package com.frostline.radio;

/** Has this phone been in one spot for five minutes? GPS wobbles by a few metres, so a spot is 30 m wide. */
final class Stillness {
    private static final long LONG_MS = 300_000;
    private static final double SPOT = 30;
    private double lat = Double.NaN, lon;
    private long since;
    private boolean still;

    /** A new position. @return true while it hasn't moved for five minutes */
    boolean at(double la, double lo, float accuracy, long now) {
        if (Double.isNaN(lat) || Geo.metres(lat, lon, la, lo) > Math.max(SPOT, accuracy)) { lat = la; lon = lo; since = now; still = false; }
        else if (now - since >= LONG_MS) still = true;
        return still;
    }
    /** The phone felt itself being carried off. */
    void moved(long now) { lat = Double.NaN; still = false; since = now; }
    boolean still() { return still; }
}
