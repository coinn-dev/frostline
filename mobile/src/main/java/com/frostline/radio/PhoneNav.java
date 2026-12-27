package com.frostline.radio;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.Calendar;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Directions on the phone, fed by whoever has a position: the open map, or the radio with the phone in a pocket. Main thread. */
@SuppressLint("StaticFieldLeak")                            // the application's context, not a screen's
final class PhoneNav implements Nav.Host {
    static final String[] HARDEST = {"Green", "Blue", "Black"};
    private static PhoneNav one;
    static PhoneNav of(Context c) { if (one == null) one = new PhoneNav(c.getApplicationContext()); return one; }

    private final Context c;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "way"));
    final Nav nav = new Nav(this, worker, h::post);
    Runnable changed;                                        // the map, while it is on screen
    private Location last;

    private PhoneNav(Context c) { this.c = c; }

    @Override public Guide guide() { return TrailMap.guide(); }
    @Override public int limit() { return hardest(c) + 1; }
    static int hardest(Context c) { return Store.sp(c).getInt("hardest", 1); }
    @Override public double[] friend(int id) {
        PhoneRadio r = PhoneRadio.on;
        if (r != null) for (PhoneRadio.Friend f : r.friends()) if (f.id == id && !Double.isNaN(f.lat)) return new double[]{f.lat, f.lon};
        return null;
    }
    @Override public void changed() { Runnable r = changed; if (r != null) r.run(); PhoneRadio p = PhoneRadio.on; if (p != null) p.guiding(nav.active()); }

    @Override public void say(String title, String text, int turn) {
        Vibrator v = c.getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(turn < 0 ? new long[]{0, 110, 120, 110} : turn > 0 ? new long[]{0, 480} : new long[]{0, 220}, -1));     // left: two short. Right: one long
        if (changed == null) tell(title, text);
    }

    private void tell(String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel q = new NotificationChannel("way", "Directions and closing time", NotificationManager.IMPORTANCE_HIGH);
        q.enableVibration(false);
        q.setSound(null, null);
        nm.createNotificationChannel(q);
        nm.notify(14, new Notification.Builder(c, "way").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(c, 14, new Intent(c, PhoneActivity.class).putExtra("maps", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).setAutoCancel(true).build());
    }

    void go(String to, double lat, double lon, int friend) {
        if (friend != 0 && PhoneRadio.on != null) PhoneRadio.on.find(friend);
        nav.go(to, lat, lon, friend);
    }
    void stop() { nav.stop(); c.getSystemService(NotificationManager.class).cancel(14); }

    void fix(Location l) {
        last = l;
        nav.moved(l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : 15, l.hasSpeed() ? l.getSpeed() : 0, SystemClock.elapsedRealtime());
        int today = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if (Store.sp(c).getInt("startDay", -1) != today && l.getAccuracy() < 40 && TrailMap.covers(l.getLatitude(), l.getLongitude()))
            Store.sp(c).edit().putInt("startDay", today).putFloat("startLat", (float) l.getLatitude()).putFloat("startLon", (float) l.getLongitude()).apply();
    }

    /** From the radio, now and then: is it nearly time for the last lift? */
    void clock() {
        int close = Store.sp(c).getInt("liftsClose", 0);
        if (close == 0) return;
        Calendar k = Calendar.getInstance();
        int now = k.get(Calendar.HOUR_OF_DAY) * 60 + k.get(Calendar.MINUTE), today = k.get(Calendar.DAY_OF_YEAR), left = close - now, kept = Store.sp(c).getInt("closeSaid", 0), said = kept >> 2 == today ? kept & 3 : 0;
        if (left <= 0 || left > 120 || said >= 2) return;
        Location l = last;
        boolean here = l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 300_000_000_000L && Store.sp(c).getInt("startDay", -1) == today;
        worker.execute(() -> {
            Guide.Route back = null;
            if (here) try { Guide g = guide(); back = g == null ? null : g.find(l.getLatitude(), l.getLongitude(), Store.sp(c).getFloat("startLat", 0), Store.sp(c).getFloat("startLon", 0), "", 3); } catch (RuntimeException | OutOfMemoryError ignored) { }
            Guide.Route b = back;
            int which = LastLift.due(close, now, b == null ? 0 : Math.round(b.seconds / 60), said);
            if (which == 0) return;
            h.post(() -> {
                Store.sp(c).edit().putInt("closeSaid", today << 2 | said | (which == 2 ? 3 : 1)).apply();
                say(LastLift.title(which, close, now), LastLift.text(which, close, now, b), 0);
                if (changed != null) tell(LastLift.title(which, close, now), LastLift.text(which, close, now, b));
            });
        });
    }
}
