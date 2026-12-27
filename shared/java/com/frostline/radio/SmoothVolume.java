package com.frostline.radio;

/**
 * Evens out quiet and loud voices without clipping. Use in place of the current automatic volume.
 * A steady volume control sets the level; a limiter that looks 5 ms ahead eases peaks down before
 * they arrive, so they are never chopped off. 8 kHz mono, blocks of up to 160 samples. Adds 5 ms.
 */
public final class SmoothVolume {
    private static final int RATE = 8000, AHEAD = 40;
    private static final float CEILING = 29_000f;

    private final float target, maxGain;
    private final float[] delay = new float[AHEAD], need = new float[AHEAD];
    private int at;
    private float gain, level, limit = 1f, hold = 1f;
    private boolean started;

    private SmoothVolume(float target, float startGain, float maxGain) {
        this.target = target;
        this.gain = startGain;
        this.maxGain = maxGain;
    }

    /** For the microphone. boost: the "Mic boost" value, 1 to 4. */
    public static SmoothVolume forMic(int boost) { return new SmoothVolume(3_500f, 3f, 10f * boost); }

    /** For incoming voice. callVolume: the "voiceLevel" setting, 0 to 3. */
    public static SmoothVolume forSpeaker(int callVolume) {
        float[] loud = {4_500f, 14_000f, 19_000f, 24_000f};
        return new SmoothVolume(loud[Math.max(0, Math.min(3, callVolume))], 1.5f, 16f);
    }

    /** talking: QuietGate.isOpen(). The volume only moves during speech, so noise is never turned up. */
    public void process(short[] s, int n, boolean talking) {
        if (n <= 0) return;
        double e = 0;
        for (int i = 0; i < n; i++) e += (double) s[i] * s[i];
        float rms = (float) Math.sqrt(e / n), next = gain;
        if (talking && rms > level * 0.25f && rms > 15f) { // skip the dips between syllables
            level = started ? level + (rms - level) * (rms > level ? 0.35f : 0.12f) : rms;
            float want = Math.min(maxGain, target / Math.max(level, 1f));
            // Settles within a word: about 70 dB a second up, 95 down; faster for the first word.
            float up = started ? 1.18f : 4f, down = started ? 0.80f : 0.2f;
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
            hold = lowest < hold ? lowest : hold + (lowest - hold) * 0.01f;    // let go over about 12 ms
            limit += (hold - limit) * (hold < limit ? 0.12f : 1f);             // ease in over 5 ms
            s[i] = (short) Math.max(-32_000, Math.min(32_000, Math.round(out * limit)));
        }
        gain = next;
    }
}
