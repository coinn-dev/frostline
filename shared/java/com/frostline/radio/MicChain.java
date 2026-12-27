package com.frostline.radio;

/**
 * From the microphone to a clean, even voice. 48 kHz in, 16 kHz out.
 * Wind rumble off, RNNoise, a gate that opens when RNNoise hears a voice, then an even volume.
 */
final class MicChain {
    static final int IN = 480, OUT = 640;                    // 10 ms in, 40 ms out
    /** A little of the untouched sound stays in: taking everything out makes voices hollow. */
    private static final float[] KEEP = {1f, 0.09f, 0.035f};

    private final float keep;
    private final boolean clean, wind;
    private final long h;
    private final Rate down = Rate.down(3);
    private final SmoothVolume volume;
    private final short[] small = new short[160], held = new short[160];
    final short[] out = new short[OUT];
    private int have, hold, run;
    private float y, x0, gain;
    private long spent;
    private int blocks;
    boolean tooSlow;                                         // this device can't keep up: the caller should remember that

    /** noise: the setting, 0 to 2. */
    MicChain(int noise, boolean wind, int boost) {
        long k = noise > 0 ? VoiceLib.cleanNew() : 0;
        h = k;
        clean = k != 0;
        keep = KEEP[noise];
        this.wind = wind;
        volume = SmoothVolume.forMic(boost, 16_000);
    }

    /** @return true when out holds the next 40 ms */
    boolean add(short[] pcm) {
        if (wind) for (int i = 0; i < IN; i++) {             // about 200 Hz and below
            float x = pcm[i];
            y = 0.974f * (y + x - x0);
            x0 = x;
            pcm[i] = (short) Math.max(-32768, Math.min(32767, Math.round(y)));
        }
        float speech = 1;
        if (clean && !tooSlow) {
            long t = System.nanoTime();
            speech = VoiceLib.clean(h, pcm, keep);
            spent += System.nanoTime() - t;
            if (++blocks == 100) { tooSlow = spent > 100 * 6_000_000L; spent = 0; blocks = 0; }      // over 6 of every 10 ms
        }
        down.run(pcm, 0, IN, small, 0);

        run = speech > 0.6f ? run + 1 : 0;
        if (run >= 2 || speech > 0.9f) hold = 32;            // 320 ms after the last voice
        else if (hold > 0) hold--;
        boolean open = !clean || tooSlow || hold > 0;
        volume.process(small, 160, open);
        float want = open ? 1 : 0.02f, step = want > gain ? 1f / 80 : 1f / 1600;      // open in 5 ms, close in 100 ms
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

    void close() { if (h != 0) VoiceLib.cleanFree(h); }
}
