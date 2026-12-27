package com.frostline.radio;

/**
 * What an incoming voice goes through before the speaker: shaped for a tiny speaker, then an even volume whose limiter eases
 * peaks down instead of chopping them. Louder settings trade some of the voice's own ups and downs for loudness.
 * Voices from before 4.5 come with noise between the words, so there the gaps are closed first.
 */
final class Listen {
    private static final float[] LIFT = {0, 2, 4, 6}, LOWS = {120, 200, 260, 320};      // around 2.6 kHz, where the ear and the speaker are both best
    private final float[] hp, pk;
    private float h1, h2, k1, k2;
    private final QuietGate gate = new QuietGate(2, Speaker.RATE);
    private final SmoothVolume volume;
    /** The voice came in the new format: clean and even already. */
    volatile boolean clean;

    /** level: the call volume setting, 0 to 3. */
    Listen(int level) {
        hp = Loud.highPass(Speaker.RATE, LOWS[level], 0.707f);
        pk = Loud.peak(Speaker.RATE, 2600, 0.7f, LIFT[level]);
        volume = SmoothVolume.forSpeaker(level, Speaker.RATE).expect(3_500);
    }

    /** Blocks of up to 20 ms. */
    void process(short[] s, int n) {
        boolean gated = !clean;
        if (gated) gate.listen(s, n);
        for (int i = 0; i < n; i++) {
            float x = s[i], y = hp[0] * x + h1;
            h1 = hp[1] * x - hp[3] * y + h2;
            h2 = hp[2] * x - hp[4] * y;
            float z = pk[0] * y + k1;
            k1 = pk[1] * y - pk[3] * z + k2;
            k2 = pk[2] * y - pk[4] * z;
            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(z)));
        }
        volume.process(s, n, !gated || gate.isOpen());
        if (gated) gate.apply(s, n);
    }
}
