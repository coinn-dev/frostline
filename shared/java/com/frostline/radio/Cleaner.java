package com.frostline.radio;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * DeepFilterNet3, ready for the next press. Loading takes seconds, so it happens once, in the background, and it stays.
 * The first time it is also timed on this device: too slow and it is never used again here.
 */
final class Cleaner {
    static final int UNKNOWN = 0, LOADING = 1, READY = 2, TOO_SLOW = 3, MISSING = 4;
    private static final String MODEL = "voice.bin", KEY = "deepMs1", TRYING = "deepTrying";       // another key when the model or the library changes
    private static final float LIMIT_MS = 6f;                               // of every 10
    private static Cleaner one;
    private static volatile int state = UNKNOWN;

    private final long h;
    private boolean broken;
    private final SharedPreferences prefs;
    private Cleaner(long h, SharedPreferences p) { this.h = h; prefs = p; }

    static int state() { return state; }
    static String describe(SharedPreferences p) {
        switch (state) {
            case READY: return String.format(java.util.Locale.US, "Best (%.1f of 10 ms)", p.getFloat(KEY, 0));
            case TOO_SLOW: return String.format(java.util.Locale.US, "Light (best took %.1f of 10 ms)", p.getFloat(KEY, 0));
            case LOADING: return "Getting ready";
            case UNKNOWN: return "Starts with the radio";
            default: return "Light";
        }
    }

    /** Null until it is loaded, or if this device is too slow for it. */
    static synchronized Cleaner get() { return state == READY && !one.broken ? one : null; }

    static synchronized void load(Context c, SharedPreferences p) {
        if (state != UNKNOWN) return;
        if (!DeepLib.OK) { state = MISSING; return; }
        if (p.getFloat(KEY, 0) > LIMIT_MS) { state = TOO_SLOW; return; }
        if (p.getBoolean(TRYING, false)) {                                  // it took the app down last time: never again here
            p.edit().putFloat(KEY, 10).putBoolean(TRYING, false).apply();
            state = TOO_SLOW;
            return;
        }
        boolean proven = p.getFloat(KEY, 0) > 0;
        if (!proven) p.edit().putBoolean(TRYING, true).commit();
        state = LOADING;
        Context app = c.getApplicationContext();
        Thread t = new Thread(() -> {
            int s = MISSING;
            Cleaner k = null;
            try {
                long h = DeepLib.create(read(app));
                if (h != 0) {
                    k = new Cleaner(h, p);
                    float ms = p.getFloat(KEY, 0);
                    if (ms == 0) p.edit().putFloat(KEY, ms = k.time()).apply();
                    s = ms <= LIMIT_MS ? READY : TOO_SLOW;
                    if (s == TOO_SLOW) DeepLib.free(h); else k.flush();
                }
            } catch (IOException | RuntimeException | OutOfMemoryError ignored) { }
            if (!proven) p.edit().putBoolean(TRYING, false).commit();
            synchronized (Cleaner.class) { one = k; state = s; }
        }, "voice-load");
        t.start();
    }

    /** Milliseconds it needs for 10 ms of speech in noise, the most work there is. The best of a few tries: the device may be busy. */
    private float time() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        java.util.Random r = new java.util.Random(1);
        short[] f = new short[MicChain.IN];
        float best = Float.MAX_VALUE;
        for (int k = 0, n = 0; k < 4; k++) {
            long t = 0;
            for (int i = 0; i < 50; i++, n++) {
                for (int j = 0; j < f.length; j++) {
                    double at = (n * f.length + j) / 48_000.0;
                    f[j] = (short) (2500 * Math.sin(2 * Math.PI * 140 * at + 3 * Math.sin(12 * at)) * (1 + Math.sin(20 * at)) + r.nextGaussian() * 500);
                }
                long t0 = System.nanoTime();
                clean(f, 0);
                t += System.nanoTime() - t0;
            }
            best = Math.min(best, t / 50 / 1e6f);
        }
        return best;
    }

    /** It kept falling behind in a real call, whatever the test said. */
    void tooSlow() { broken = true; prefs.edit().putFloat(KEY, 10).apply(); state = TOO_SLOW; }

    synchronized boolean clean(short[] pcm, float keep) {
        if (broken) return false;
        if (!DeepLib.clean(h, pcm, keep)) broken = true;
        return !broken;
    }

    /** The end of the last call is still inside: push it out, or the next one starts with it. */
    void flush() { short[] f = new short[MicChain.IN]; for (int i = 0; i < 6; i++) { java.util.Arrays.fill(f, (short) 0); clean(f, 0); } }

    private static byte[] read(Context c) throws IOException {
        try (InputStream in = c.getAssets().open(MODEL)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(8_000_000);
            byte[] x = new byte[65_536];
            for (int n; (n = in.read(x)) > 0; ) b.write(x, 0, n);
            return b.toByteArray();
        }
    }
}
