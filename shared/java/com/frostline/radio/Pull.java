package com.frostline.radio;

/**
 * How a friend pulls the gravity grid. Everybody has a pull of their own, worked out from their number, so it is the same on
 * every watch and phone: some swirl left, some right, some tight, some wide. Closer pulls harder, and whoever talks hardest.
 */
final class Pull {
    private static int mix(int id) { int h = id * 0x9E3779B9; h ^= h >>> 15; h *= 0x85EBCA6B; return (h ^ h >>> 13) & 0x7FFFFFFF; }

    /** Which way and how hard the grid swirls: -0.62 to -0.18, or 0.18 to 0.62. */
    static float twist(int id) { int h = mix(id); return ((h & 1) == 0 ? 1 : -1) * (0.18f + 0.44f * (h >> 1 & 255) / 255f); }
    /** How far it reaches, 0.84 to 1.2. A strong swirl is a tight one. */
    static float reach(int id) { return 1.2f - 0.36f * (Math.abs(twist(id)) - 0.18f) / 0.44f; }

    /** @param metres NaN if nobody knows where they are */
    static float strength(float metres, boolean direct, boolean out, boolean talking) {
        if (talking) return 1;
        if (out) return 0.2f;
        if (Float.isNaN(metres)) return direct ? 0.55f : 0.42f;
        return 0.42f + 0.40f * (1 - (float) Math.min(1, Math.log1p(Math.max(0, metres) / 15) / Math.log1p(100)));       // 1.5 km and beyond: the least
    }
}
