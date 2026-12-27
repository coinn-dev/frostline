package com.frostline.radio;

/**
 * From the microphone to a clean, even voice. 48 kHz in, 16 kHz out.
 * Rumble off, noise out (DeepFilterNet3 where the device is fast enough, else RNNoise), quiet between words, a steady volume.
 *
 * Taking noise out always costs some voice. So the quieter it is around you, the more of the untouched sound stays in: what is
 * left of the noise is always the same distance below your voice. Indoors that is nearly the plain microphone, in a gale nearly nothing.
 */
final class MicChain {
    static final int IN = 480, OUT = 640;                    // 10 ms in, 40 ms out
    private static final float[] UNDER = {0, 0.028f, 0.014f};        // leftover noise against the voice: 31 or 37 dB below
    private static final float MOST = 0.8f;

    private static float around = 60, mine = 900;            // the noise and my voice, remembered from press to press

    private final float under, rumble;
    private final boolean clean;
    private final long light;
    private Cleaner deep;
    private final Rate down = Rate.down(3);
    private final SmoothVolume volume;
    private final short[] small = new short[160], held = new short[160];
    final short[] out = new short[OUT];
    private int have, hold, run;
    private float y, x0, gain, keep, low = Float.MAX_VALUE, lower = Float.MAX_VALUE;
    private long spent;
    private int blocks, age;
    boolean tooSlow;                                         // this device can't keep up: the caller should remember that

    /** noise: the setting, 0 to 2. deep: the good one, or null. */
    MicChain(int noise, boolean wind, int boost, Cleaner deep) {
        this.deep = noise > 0 ? deep : null;
        light = noise > 0 && VoiceLib.OK ? VoiceLib.cleanNew() : 0;
        clean = noise > 0 && (deep != null || light != 0);
        under = UNDER[noise];
        rumble = wind && deep == null ? 0.9883f : 0.9948f;   // about 90 or 40 Hz and below; the good one knows rumble by itself
        volume = SmoothVolume.forMic(boost, 16_000).expect(mine);
        keep = wanted();
    }

    private float wanted() { return Math.min(MOST, under * mine / Math.max(around, 1)); }

    /** @return true when out holds the next 40 ms */
    boolean add(short[] pcm) {
        double e = 0;
        for (int i = 0; i < IN; i++) {
            float x = pcm[i];
            y = rumble * (y + x - x0);
            x0 = x;
            pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(y)));
            e += y * y;
        }
        // The quietest 10 ms of the last second or two: it is never quieter than that out here
        float raw = (float) Math.sqrt(e / IN);
        low = Math.min(low, raw);
        lower = Math.min(lower, raw);
        if (++age % 100 == 0) { low = lower; lower = Float.MAX_VALUE; }
        if (age > 8) {
            if (hold == 0) around += (raw - around) * 0.04f;                 // between words: gusts and all
            around = Math.max(low, Math.min(around, Math.max(low * 8, 30)));
        }

        float speech = 1;
        if (clean && !tooSlow) {
            keep += (wanted() - keep) * 0.02f;
            long t = System.nanoTime();
            if (deep != null && !deep.clean(pcm, keep)) deep = null;
            if (deep == null) speech = light == 0 ? 1 : VoiceLib.clean(light, pcm, keep);
            spent += System.nanoTime() - t;
            if (++blocks == 100) {                           // over 8.5 of every 10 ms: the light one from here on
                if (spent > 100 * 8_500_000L) { if (deep != null) { deep.tooSlow(); deep = null; } else tooSlow = true; }
                spent = 0;
                blocks = 0;
            }
        }
        down.run(pcm, 0, IN, small, 0);
        double s = 0;
        for (int i = 0; i < 160; i++) s += small[i] * small[i];
        float voice = (float) Math.sqrt(s / 160);
        if (deep != null) speech = voice > Math.max(14, Math.max(mine * 0.08f, around * keep * 3)) ? 1 : 0;

        run = speech > 0.6f ? run + 1 : 0;
        if (run >= 2 || speech > 0.9f && deep == null) hold = 32;           // 320 ms after the last voice
        else if (hold > 0) hold--;
        boolean open = !clean || tooSlow || hold > 0;
        if (run >= 2 && voice > mine * 0.4f) mine += (voice - mine) * 0.03f;
        else if (run >= 2) mine += (voice - mine) * 0.004f;
        volume.process(small, 160, open);
        float want = open ? 1 : deep != null ? 0.3f : 0.12f, step = want > gain ? 1f / 80 : 1f / 2400;      // open in 5 ms, close in 150 ms
        for (int i = 0; i < 160; i++) {                      // 10 ms behind, so the first consonant isn't cut
            gain = gain < want ? Math.min(want, gain + step) : Math.max(want, gain - step);
            out[have + i] = (short) Math.round(held[i] * gain);
            held[i] = small[i];
        }
        have += 160;
        if (have < OUT) return false;
        have = 0;
        return true;
    }

    void close() { if (light != 0) VoiceLib.cleanFree(light); }
}
