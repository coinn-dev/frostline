package com.frostline.radio;

/**
 * Closes the talk channel between words so leftover wind / engine noise isn't
 * boosted back up by the automatic volume. Mono, 20 ms blocks.
 *
 *   noiseCanceller.process(buf, n);
 *   gate.listen(buf, n);        // decide: is somebody talking?
 *   autoVolume.process(buf, n);
 *   gate.apply(buf, n);         // turn the gaps down AFTER the boost
 *
 * Adds one block (20 ms) of delay so the start of a word isn't clipped.
 */
public final class QuietGate {
    private final int RATE, MAX, MIN_LAG, MAX_LAG;          // 80-360 Hz voices

    private final float floorGain;   // how far gaps are turned down
    private final float openRatio;   // loudness over the background needed to open
    private final float[] hp1, hp2;
    private final float[] z = new float[4];
    private final float[] hist;
    private final short[] held;
    private float background = -1f, gain;
    private int hold, voicedRun;

    /** level: 0 off, 1 standard, 2 strong (same values as the noise cancelling setting). */
    public QuietGate(int level, int rate) {
        RATE = rate;
        MAX = rate / 50;
        MIN_LAG = rate / 363;
        MAX_LAG = rate / 80;
        hp1 = highPass(450f, rate);
        hp2 = highPass(450f, rate);
        hist = new float[MAX + MAX_LAG];
        held = new short[MAX];
        floorGain = level >= 2 ? 0.03f : level == 1 ? 0.10f : 1f;
        openRatio = level >= 2 ? 2.2f : 1.8f;
        gain = floorGain;
    }

    public boolean isOpen() { return hold > 0; }

    /** Call on the noise-cancelled audio, before the automatic volume. */
    public void listen(short[] s, int n) {
        if (n <= 0 || n > MAX) return;
        System.arraycopy(hist, n, hist, 0, hist.length - n);
        int base = hist.length - n;
        double e = 0;
        for (int i = 0; i < n; i++) {
            float x = biquad(hp2, biquad(hp1, s[i], 0), 2);
            hist[base + i] = s[i];
            e += x * x;
        }
        float level = (float) Math.sqrt(e / n) + 1f;
        if (background < 0) background = level;

        boolean loud = level > background * openRatio && level > 12f;
        float pitch = loud ? pitchStrength(n) : 0f; // the only costly step, skipped in the quiet
        boolean voiced = loud && pitch > 0.55f;
        voicedRun = voiced ? voicedRun + 1 : 0;

        // Opening needs a voice-like pitch (wind has none); staying open needs less of one.
        if (voicedRun >= 2 || (voiced && level > background * openRatio * 2f)) hold = 10;
        else if (hold > 0 && loud && pitch > 0.4f) hold = Math.max(hold, 6);
        else if (hold > 0) hold--;

        // Falls quickly, rises slowly; barely rises while someone is talking.
        if (level < background) background += (level - background) * 0.25f;
        else background += Math.min(level - background, background) * (hold > 0 ? 0.002f : 0.06f);
    }

    /** Call on the finished audio, after the automatic volume. */
    public void apply(short[] s, int n) {
        if (n <= 0 || n > MAX) return;
        float target = hold > 0 ? 1f : floorGain;
        // Open over 8 ms, close over about 100 ms.
        float step = target > gain ? 1f / (0.008f * RATE) : 1f / (0.1f * RATE);
        for (int i = 0; i < n; i++) {
            if (gain < target) gain = Math.min(target, gain + step);
            else if (gain > target) gain = Math.max(target, gain - step);
            short now = s[i];
            s[i] = (short) Math.round(held[i] * gain);
            held[i] = now;
        }
    }

    private float pitchStrength(int n) {
        int base = hist.length - n;
        float best = 0;
        double now = 1;
        for (int i = 0; i < n; i++) now += hist[base + i] * hist[base + i];
        for (int lag = MIN_LAG; lag <= MAX_LAG; lag++) {
            double dot = 0, then = 1;
            for (int i = 0; i < n; i++) {
                float b = hist[base + i - lag];
                dot += hist[base + i] * b;
                then += b * b;
            }
            best = Math.max(best, (float) (dot / Math.sqrt(now * then)));
        }
        return best;
    }

    private float biquad(float[] c, float x, int k) {
        float y = c[0] * x + z[k];
        z[k] = c[1] * x - c[3] * y + z[k + 1];
        z[k + 1] = c[2] * x - c[4] * y;
        return y;
    }

    private static float[] highPass(float hz, int RATE) {
        double w = 2 * Math.PI * hz / RATE, cos = Math.cos(w), al = Math.sin(w) / 1.4142, a0 = 1 + al;
        return new float[]{(float) ((1 + cos) / 2 / a0), (float) (-(1 + cos) / a0), (float) ((1 + cos) / 2 / a0),
                (float) (-2 * cos / a0), (float) ((1 - al) / a0)};
    }
}
