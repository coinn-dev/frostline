package com.frostline.radio;

import android.app.AlarmManager;
import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;

/**
 * Timers that keep time in a pocket. A Handler's clock stops while the phone sleeps, so "stop searching in 6 s" could come
 * minutes late, with the radio on all along. These come by the handler if the phone is awake, else by an alarm. One thread.
 */
final class Wake {
    private final Handler h;
    private final AlarmManager am;
    private final Map<Runnable, Runnable> posts = new HashMap<>();
    private final Map<Runnable, AlarmManager.OnAlarmListener> alarms = new HashMap<>();

    Wake(Context c, Handler h) { this.h = h; am = c.getSystemService(AlarmManager.class); }

    void later(Runnable r, long ms) {
        cancel(r);
        Runnable once = () -> { cancel(r); r.run(); };
        AlarmManager.OnAlarmListener a = once::run;
        posts.put(r, once);
        alarms.put(r, a);
        h.postDelayed(once, ms);
        try { am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + ms, "frostline", a, h); } catch (RuntimeException ignored) { }
    }

    void cancel(Runnable r) {
        Runnable once = posts.remove(r);
        if (once != null) h.removeCallbacks(once);
        AlarmManager.OnAlarmListener a = alarms.remove(r);
        if (a != null) am.cancel(a);
    }

    void stop() { for (Runnable r : new java.util.ArrayList<>(posts.keySet())) cancel(r); }
}
