package com.frostline.radio;

/**
 * Evens out quiet and loud voices without clipping. Use in place of the current automatic volume.
 * A steady volume control sets the level; a limiter that looks 5 ms ahead eases peaks down before
 * they arrive, so they are never chopped off. Mono, blocks of 10 or 20 ms. Adds 5 ms.
 */
public final class SmoothVolume {
    private final int AHEAD;                                  // 5 ms
    private final float ease, release, block;                // speeds below are per 20 ms
    private static final float CEILING = 29_000f;
    private static final float UP = 0.08f, AWAY = 0.02f;
    private static final double QUIETER = 1.015, LOUDER = 0.95;

    private final float target, maxGain;
    private final float[] delay, need;
    private int at;
    private float gain, level, limit = 1f, hold = 1f;
    private boolean started;

    private SmoothVolume(float target, float startGain, float maxGain, int rate) {
        AHEAD = rate / 200;
        delay = new float[AHEAD];
        need = new float[AHEAD];
        ease = 960f / rate;
        release = 80f / rate;
        block = rate / 50f;
        this.target = target;
        this.gain = startGain;
        this.maxGain = maxGain;
    }

    /** How loud it will probably be, so the first word starts at the right volume. */
    SmoothVolume expect(float usual) {
        level = usual;
        gain = Math.min(maxGain, target / Math.max(usual, 1f));
        started = true;
        return this;
    }

    /** For the microphone. boost: the "Mic boost" value, 1 to 4. */
    public static SmoothVolume forMic(int boost, int rate) { return new SmoothVolume(3_500f, 3f, 10f * boost, rate); }

    /** For incoming voice. callVolume: the "voiceLevel" setting, 0 to 3. */
    public static SmoothVolume forSpeaker(int callVolume, int rate) {
        float[] loud = {4_500f, 9_000f, 12_000f, 17_000f};
        return new SmoothVolume(loud[Math.max(0, Math.min(3, callVolume))], 1.5f, 16f, rate);
    }

    /** talking: QuietGate.isOpen(). The volume only moves during speech, so noise is never turned up. */
    public void process(short[] s, int n, boolean talking) {
        if (n <= 0) return;
        double e = 0;
        for (int i = 0; i < n; i++) e += (double) s[i] * s[i];
        float rms = (float) Math.sqrt(e / n), next = gain;
        if (talking && rms > level * 0.25f && rms > 15f) { // skip the dips between syllables
            level = started ? level + (rms - level) * (rms > level ? UP : AWAY) * Math.min(1, n / block) : rms;
            float want = Math.min(maxGain, target / Math.max(level, 1f));
            // Slow enough that the voice keeps its own ups and downs: about 6 dB a second up, 22 down. At once for the first word.
            float up = started ? (float) Math.pow(QUIETER, n / block) : 4f, down = started ? (float) Math.pow(LOUDER, n / block) : 0.2f;
            next = Math.max(gain * down, Math.min(gain * up, want));
            started = true;
        } else if (talking) {
            level *= 0.99f;
        }
        float step = (next - gain) / n;
        for (int i = 0; i < n; i++) {
            gain += step;
            float x = s[i] * gain;
            need[at] = Math.min(1f, CEILING / Math.max(1f, Math.abs(x)));
            float out = delay[at];
            delay[at] = x;
            at = (at + 1) % AHEAD;

            float lowest = 1f;
            for (float v : need) if (v < lowest) lowest = v;
            hold = lowest < hold ? lowest : hold + (lowest - hold) * release;    // let go over about 12 ms
            limit += (hold - limit) * (hold < limit ? ease : 1f);             // ease in over 5 ms
            s[i] = (short) Math.max(-32_000, Math.min(32_000, Math.round(out * limit)));
        }
        gain = next;
    }
}
