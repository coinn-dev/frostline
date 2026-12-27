package com.frostline.radio;

/** Distance in metres and compass bearing. Accurate enough within a resort. */
final class Geo {
    private Geo() {}
    static double metres(double la1, double lo1, double la2, double lo2) {
        return Math.hypot((la2 - la1) * 110_540, (lo2 - lo1) * 111_320 * Math.cos(Math.toRadians((la1 + la2) / 2)));
    }
    static float bearing(double la1, double lo1, double la2, double lo2) {
        double x = (lo2 - lo1) * 111_320 * Math.cos(Math.toRadians((la1 + la2) / 2)), y = (la2 - la1) * 110_540;
        return (float) ((Math.toDegrees(Math.atan2(x, y)) + 360) % 360);
    }
}
