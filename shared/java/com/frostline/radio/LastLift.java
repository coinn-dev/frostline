package com.frostline.radio;

import java.util.Locale;

/** Warns twice before the lifts close, earlier if the way back is long. Times are minutes since midnight. */
final class LastLift {
    /** What the setting steps through. 0 is off. */
    static final int[] TIMES = {0, 15 * 60, 15 * 60 + 30, 16 * 60, 16 * 60 + 30, 17 * 60, 20 * 60, 21 * 60};
    private LastLift() { }

    static int next(int t) { for (int k : TIMES) if (k > t) return k; return 0; }
    static String time(int t) { return t == 0 ? "Off" : String.format(Locale.US, "%d:%02d", t / 60, t % 60); }

    /** @param back minutes back to where the day began, 0 if not known. said: 1 and 2, for the warnings already given
     *  @return 0 nothing yet, 1 the first warning, 2 the last one */
    static int due(int close, int now, int back, int said) {
        int left = close - now;
        if (close == 0 || left <= 0 || left > 180) return 0;
        if (left <= Math.max(15, back + 5)) return (said & 2) == 0 ? 2 : 0;
        return left <= Math.max(45, back + 20) && said == 0 ? 1 : 0;
    }

    static String title(int which, int close, int now) { return which == 2 ? "Head back now" : "Lifts close at " + time(close); }
    static String text(int which, int close, int now, Guide.Route back) {
        String left = "They close in " + (close - now) + " min";
        if (which == 2) left = "Lifts close in " + (close - now) + " min";
        return back == null || back.metres() < 200 ? left : left + ". Back to where you started: " + Guide.sum(back);
    }
}
