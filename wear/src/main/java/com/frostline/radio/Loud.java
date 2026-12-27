package com.frostline.radio;

/**
 * Makes speech as loud as a watch speaker allows. Used on both ends of a call.
 *  1. High-pass at 350 Hz: a watch speaker can't play lows, they only eat headroom.
 *  2. Presence boost around 2.4 kHz, where the ear and the tiny speaker are both most sensitive.
 *  3. Levelling by average loudness (not by peak), so quiet talkers come up to the same level.
 *  4. A smooth limiter, so the boost gets dense instead of crackly.
 * No allocation, a few multiplies per sample.
 */
final class Loud {
    private static final int GATE = 90;                 // average level below this is hiss, not voice
    /** a / cbrt(1 + a^3) * 32000 for a = 0..32 in steps of 1/64: a cube root per sample is the costliest thing here. */
    private static final float[] LIMIT = new float[2050];
    static { for (int i = 0; i < LIMIT.length; i++) { double a = i / 64.0; LIMIT[i] = (float) (a / Math.cbrt(1 + a * a * a) * 32000); } }

    private final float target, maxGain;
    private final float[] hp, pk;                       // biquads: b0 b1 b2 a1 a2
    private float h1, h2, k1, k2, gain = 2f;

    Loud(int rate, float target, float maxGain, boolean presence) {
        this.target = target;
        this.maxGain = maxGain;
        hp = highPass(rate, 350, 0.707f);
        pk = peak(rate, 2400, 0.8f, presence ? 7f : 0f);
    }

    // ---- the speaker side: as loud as it goes
    private static final float[] LOW = {0, 8000, 13000, 26000}, HIGH = {0, 11000, 21000, 55000}, MOST = {4, 14, 30, 60}, LIFT = {3, 7, 9, 11};
    private float[] cut2, lp;
    private float c1, c2, l1, l2, lowGain = 2, highGain = 2, lowT, highT;
    private float[] band;

    /**
     * For playback. level 0 leaves the voice nearly alone. Above that, lows and highs are brought up separately: vowels
     * carry most of the energy, consonants most of the words, and a tiny speaker is only loud from about 1 kHz up. With
     * one volume for both, the vowels use up all the room.
     */
    static Loud forSpeaker(int rate, int level) {
        Loud l = new Loud(rate, 3500f, MOST[level], level, LIFT[level]);
        if (level == 0) return l;
        l.lp = lowPass(rate, 1400, 0.707f);
        l.cut2 = highPass(rate, level == 3 ? 520 : 420, 0.707f);
        l.lowT = LOW[level];
        l.highT = HIGH[level];
        l.band = new float[320];
        l.floor = 8;
        return l;
    }

    private Loud(int rate, float target, float maxGain, int level, float lift) {
        this.target = target;
        this.maxGain = maxGain;
        hp = highPass(rate, 350, 0.707f);
        pk = peak(rate, 2600, 0.7f, lift);
    }

    private void speaker(short[] s, int n) {
        double lo = 0, hi = 0;
        for (int i = 0; i < n; i++) {
            float x = s[i], y = hp[0] * x + h1;
            h1 = hp[1] * x - hp[3] * y + h2;
            h2 = hp[2] * x - hp[4] * y;
            float q = cut2[0] * y + c1;
            c1 = cut2[1] * y - cut2[3] * q + c2;
            c2 = cut2[2] * y - cut2[4] * q;
            float z = pk[0] * q + k1;
            k1 = pk[1] * q - pk[3] * z + k2;
            k2 = pk[2] * q - pk[4] * z;
            float l = lp[0] * z + l1;
            l1 = lp[1] * z - lp[3] * l + l2;
            l2 = lp[2] * z - lp[4] * l;
            band[i] = l;
            band[n + i] = z - l;
            lo += l * l;
            hi += (z - l) * (z - l);
        }
        float rl = (float) Math.sqrt(lo / n), rh = (float) Math.sqrt(hi / n), rms = (float) Math.sqrt((lo + hi) / n);
        floor = settle(floor, rms);
        float wl, wh;
        if (rms < Math.max(12f, floor * 1.6f)) { wl = Math.min(lowGain, 6); wh = Math.min(highGain, 6); }      // a pause: don't pump up hiss
        else {
            float most = Math.min(maxGain, Math.max(8f, 5000f / Math.max(floor, 1f)));
            wl = Math.min(most, lowT / Math.max(rl, 1));
            wh = Math.min(Math.min(most, wl * 5), highT / Math.max(rh, 1));
        }
        float nl = lowGain + (wl - lowGain) * (wl < lowGain ? 0.6f : 0.3f), nh = highGain + (wh - highGain) * (wh < highGain ? 0.6f : 0.3f);
        float gl = lowGain, gh = highGain, sl = (nl - gl) / n, sh = (nh - gh) / n;
        for (int i = 0; i < n; i++) {
            gl += sl;
            gh += sh;
            s[i] = limit(band[i] * gl + band[n + i] * gh);
        }
        lowGain = nl;
        highGain = nh;
    }

    private static short limit(float v) {
        float a = Math.abs(v) / 32767f, q = Math.min(a * 64f, LIMIT.length - 2);
        int k = (int) q;
        float y = LIMIT[k] + (LIMIT[k + 1] - LIMIT[k]) * (q - k);
        return (short) (v < 0 ? -y : y);
    }

    private static float[] lowPass(int rate, float f, float q) {
        double w = 2 * Math.PI * f / rate, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
        return new float[]{(float) ((1 - c) / 2 / a0), (float) ((1 - c) / a0), (float) ((1 - c) / 2 / a0), (float) (-2 * c / a0), (float) ((1 - al) / a0)};
    }

    // ---- the microphone side: whispers
    private boolean mic;
    private float floor = 30, around = 20, held;        // background after and before noise cancelling; frames since the last word

    /** For the microphone: brings whispers up to the level of normal talking, as far as the background noise allows. */
    static Loud forMic(int rate, float target, float maxGain) {
        Loud l = new Loud(rate, target, maxGain, false);
        l.mic = true;
        return l;
    }

    /** The raw microphone, before noise cancelling: how loud is it out here? In a gale nobody whispers, so the boost holds back. */
    void hear(short[] s, int n) {
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) s[i] * s[i];
        around = settle(around, (float) Math.sqrt(sum / Math.max(1, n)));
    }

    /** Follows the quietest moments: down fast, up about 5 dB a second. */
    private static float settle(float level, float rms) { return rms < level ? level + (rms - level) * 0.3f : Math.min(rms, level * 1.012f + 0.02f); }

    /**
     * How much to amplify this frame. A fixed cut-off can't tell a whisper from hiss, so it goes by what stands out from
     * the quietest moments. Loud backgrounds lower the limit: boosting a gale helps nobody.
     */
    private float micGain(float rms) {
        floor = settle(floor, rms);
        float limit = Math.min(maxGain, Math.max(2f, Math.min(420f / Math.max(floor, 1f), 1300f / Math.max(around, 1f))));
        if (rms < Math.max(12f, floor * 2f)) {           // between words: wait, then ease off
            held++;
            return Math.min(limit, held < 40 ? gain : Math.max(3f, gain * 0.97f));
        }
        held = 0;
        return Math.min(limit, target / rms);
    }

    void reset() { h1 = h2 = k1 = k2 = 0; gain = 2f; }

    void process(short[] s, int n) {
        if (n <= 0) return;
        if (band != null) { speaker(s, n); return; }
        double sum = 0;
        for (int i = 0; i < n; i++) {
            float x = s[i];
            float y = hp[0] * x + h1;                   // transposed direct form II
            h1 = hp[1] * x - hp[3] * y + h2;
            h2 = hp[2] * x - hp[4] * y;
            float z = pk[0] * y + k1;
            k1 = pk[1] * y - pk[3] * z + k2;
            k2 = pk[2] * y - pk[4] * z;
            sum += z * z;
            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(z)));
        }
        float rms = (float) Math.sqrt(sum / n);
        float want = mic ? micGain(rms) : rms < GATE ? Math.min(gain, 2f) : Math.min(maxGain, target / rms);
        float next = gain + (want - gain) * (want < gain ? (mic ? 0.85f : 0.7f) : 0.25f);   // quick down, slower up
        int ramp = mic && next < gain ? Math.max(1, n / 5) : n;            // a sudden loud word after a whisper: turn down within 4 ms
        float g = gain, step = (next - gain) / ramp;    // ramp inside the frame: no clicks
        for (int i = 0; i < n; i++) {
            if (i < ramp) g += step;
            float x = s[i] * g / 32767f, a = Math.abs(x);
            float q = Math.min(a * 64f, LIMIT.length - 2);
            int k = (int) q;
            float y = LIMIT[k] + (LIMIT[k + 1] - LIMIT[k]) * (q - k);
            s[i] = (short) (x < 0 ? -y : y);
        }
        gain = next;
    }

    private static float[] highPass(int rate, float f, float q) {
        double w = 2 * Math.PI * f / rate, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al;
        return new float[]{(float) ((1 + c) / 2 / a0), (float) (-(1 + c) / a0), (float) ((1 + c) / 2 / a0),
                (float) (-2 * c / a0), (float) ((1 - al) / a0)};
    }

    private static float[] peak(int rate, float f, float q, float db) {
        double A = Math.pow(10, db / 40), w = 2 * Math.PI * f / rate, c = Math.cos(w), al = Math.sin(w) / (2 * q), a0 = 1 + al / A;
        return new float[]{(float) ((1 + al * A) / a0), (float) (-2 * c / a0), (float) ((1 - al * A) / a0),
                (float) (-2 * c / a0), (float) ((1 - al / A) / a0)};
    }
}
