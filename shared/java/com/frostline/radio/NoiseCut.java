package com.frostline.radio;

/**
 * Background noise suppression for the microphone: wind, lift motors, crowds, jacket rustle.
 * Learns the noise in each of 129 frequency bands while you talk and turns each band down by how much of it is noise
 * (log-spectral amplitude estimator with minimum-controlled noise tracking). Between words the whole signal drops,
 * so friends hear quiet instead of hiss. One frame in, one frame out, 12 ms delay, no allocation.
 */
final class NoiseCut {
    private static final int N = 256, HOP = 160, OV = N - HOP, B = N / 2 + 1;
    private final float floor, over, pause;
    private final float[] win = new float[N], in = new float[N], tail = new float[OV], re = new float[N], im = new float[N];
    private final float[] noise = new float[B], smooth = new float[B], min = new float[B], next = new float[B], pres = new float[B], prev = new float[B], g = new float[B];
    private final float[] cos = new float[N / 2], sin = new float[N / 2];
    private int frames, hang;
    private float open = 1;

    /** strength 1 = standard, 2 = strong. */
    NoiseCut(int strength) {
        floor = strength >= 2 ? 0.08f : 0.18f;          // never remove everything: a trace of air sounds natural
        over = strength >= 2 ? 1.3f : 1f;
        pause = strength >= 2 ? 0.22f : 0.45f;
        for (int i = 0; i < N; i++)
            win[i] = i < OV ? (float) Math.sin(Math.PI / 2 * (i + 0.5) / OV) : i < HOP ? 1 : (float) Math.cos(Math.PI / 2 * (i - HOP + 0.5) / OV);
        for (int i = 0; i < N / 2; i++) { cos[i] = (float) Math.cos(2 * Math.PI * i / N); sin[i] = (float) Math.sin(2 * Math.PI * i / N); }
    }

    /** New press of the talk key: drop leftover sound, keep what was learned about the noise. */
    void restart() {
        java.util.Arrays.fill(in, 0);
        java.util.Arrays.fill(tail, 0);
        java.util.Arrays.fill(prev, 0);
        open = 1;
        hang = 12;
    }

    void process(short[] s, int n) {
        if (n != HOP) return;
        System.arraycopy(in, HOP, in, 0, OV);
        for (int i = 0; i < HOP; i++) in[OV + i] = s[i];
        for (int i = 0; i < N; i++) re[i] = in[i] * win[i];
        forward();
        boolean turn = frames > 0 && frames % 25 == 0;              // the noise minimum looks back 0.5 to 1 s
        float speech = 0;
        for (int k = 0; k < B; k++) {
            float P = re[k] * re[k] + im[k] * im[k] + 1f;
            float around = k == 0 || k == B - 1 ? P : 0.25f * (re[k - 1] * re[k - 1] + im[k - 1] * im[k - 1]) + 0.5f * P + 0.25f * (re[k + 1] * re[k + 1] + im[k + 1] * im[k + 1]);
            if (frames == 0) { noise[k] = P * 0.5f; smooth[k] = min[k] = next[k] = around; }
            smooth[k] = 0.8f * smooth[k] + 0.2f * around;
            if (turn) { min[k] = Math.min(next[k], smooth[k]); next[k] = smooth[k]; }
            else { min[k] = Math.min(min[k], smooth[k]); next[k] = Math.min(next[k], smooth[k]); }
            pres[k] = 0.75f * pres[k] + (smooth[k] > 5f * min[k] ? 0.25f : 0);
            float a = frames < 6 ? 0.6f : 0.93f + 0.07f * Math.max(pres[k], P > 6f * noise[k] ? 0.9f : 0);
            float cap = frames < 6 ? P : Math.min(P, 4f * noise[k]);         // one loud syllable can't pass as noise
            noise[k] = a * noise[k] + (1 - a) * cap;
            float nz = noise[k] * (k < 12 ? over * 1.25f : over);              // wind lives below 450 Hz
            float post = Math.min(P / nz, 1000f);
            float prio = Math.max(0.003f, 0.93f * prev[k] / nz + 0.07f * Math.max(0, post - 1));
            float v = prio / (1 + prio) * post;
            float gain = prio / (1 + prio) * lift(v);
            gain = Math.max(floor, Math.min(1f, gain));
            prev[k] = gain * gain * P;
            g[k] = gain;
            if (k >= 16 && k < 90) speech += pres[k] * (gain > 0.5f ? 1 : 0);
        }
        frames++;
        if (speech > 9) hang = 14; else if (hang > 0) hang--;
        float want = hang > 0 ? 1 : pause;
        open += (want - open) * (want > open ? 0.8f : 0.12f);
        for (int k = 0; k < B; k++) {
            float left = g[Math.max(0, k - 1)], right = g[Math.min(B - 1, k + 1)];
            float m = (0.25f * left + 0.5f * g[k] + 0.25f * right) * open;    // smoothing across bands avoids "musical" chirps
            re[k] *= m; im[k] *= m;
        }
        inverse();
        for (int i = 0; i < HOP; i++) {
            float y = re[i] * win[i] + (i < OV ? tail[i] : 0);
            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(y)));
        }
        for (int i = 0; i < OV; i++) tail[i] = re[HOP + i] * win[HOP + i];
    }

    /** exp(E1(v) / 2) looked up by the bits of v: 64 steps per doubling, from 1/1024 to 32. */
    private static final int LOW = Float.floatToRawIntBits(1f / 1024) >> 17, HIGH = (Float.floatToRawIntBits(32f) >> 17) - LOW;
    private static final float[] LIFT = new float[HIGH + 1];
    static { for (int i = 0; i <= HIGH; i++) LIFT[i] = (float) Math.exp(0.5 * expInt(Float.intBitsToFloat(((i + LOW) << 17) + (1 << 16)))); }

    private static float lift(float v) {
        int i = (Float.floatToRawIntBits(v) >> 17) - LOW;
        return LIFT[i < 0 ? 0 : i > HIGH ? HIGH : i];
    }

    /** Exponential integral E1, good to about 1 %. */
    private static float expInt(float x) {
        if (x < 1e-3f) x = 1e-3f;
        if (x > 20) return 0;
        if (x <= 1) return (float) -Math.log(x) - 0.57721566f + x * (0.99999193f + x * (-0.24991055f + x * (0.05519968f + x * (-0.00976004f + x * 0.00107857f))));
        return (float) (Math.exp(-x) / x * ((x * x + 2.334733f * x + 0.250621f) / (x * x + 3.330657f * x + 1.681534f)));
    }

    private static final int H = N / 2;
    private final float[] zr = new float[H], zi = new float[H];
    private static final int[] REV = new int[H];
    static { for (int i = 0; i < H; i++) REV[i] = Integer.reverse(i) >>> (32 - 7); }

    /** The signal is real, so a 256 point transform is done as one of 128 (half the work), then untangled. */
    private void forward() {                                  // re[] real in, re/im[0..128] out
        for (int i = 0; i < H; i++) { int j = REV[i]; zr[j] = re[2 * i]; zi[j] = re[2 * i + 1]; }
        half(-1);
        re[0] = zr[0] + zi[0]; im[0] = 0;
        re[H] = zr[0] - zi[0]; im[H] = 0;
        for (int k = 1; k < H; k++) {
            int m = H - k;
            float er = 0.5f * (zr[k] + zr[m]), ei = 0.5f * (zi[k] - zi[m]), or = 0.5f * (zi[k] + zi[m]), oi = 0.5f * (zr[m] - zr[k]);
            float c = cos[k], q = -sin[k];
            re[k] = er + or * c - oi * q;
            im[k] = ei + or * q + oi * c;
        }
    }

    private void inverse() {                                  // re/im[0..128] in, re[] real out
        for (int k = 0; k < H; k++) {
            int m = H - k;
            float er = 0.5f * (re[k] + re[m]), ei = 0.5f * (im[k] - im[m]), dr = 0.5f * (re[k] - re[m]), di = 0.5f * (im[k] + im[m]);
            float c = cos[k], q = sin[k], or = dr * c - di * q, oi = dr * q + di * c;
            int j = REV[k];
            zr[j] = er - oi;
            zi[j] = ei + or;
        }
        half(1);
        for (int i = 0; i < H; i++) { re[2 * i] = zr[i] / H; re[2 * i + 1] = zi[i] / H; }
    }

    private void half(int sign) {
        for (int i = 0; i < H; i += 2) {                      // first pass needs no multiplying
            float ar = zr[i], ai = zi[i], br = zr[i + 1], bi = zi[i + 1];
            zr[i] = ar + br; zi[i] = ai + bi; zr[i + 1] = ar - br; zi[i + 1] = ai - bi;
        }
        for (int len = 4; len <= H; len <<= 1) {
            int h = len / 2, step = N / len;
            for (int k = 0; k < h; k++) {
                float wr = cos[k * step], wi = sign * sin[k * step];
                for (int a = k; a < H; a += len) {
                    int b = a + h;
                    float xr = zr[b] * wr - zi[b] * wi, xi = zr[b] * wi + zi[b] * wr;
                    zr[b] = zr[a] - xr; zi[b] = zi[a] - xi;
                    zr[a] += xr; zi[a] += xi;
                }
            }
        }
    }
}
