package com.frostline.radio;

/**
 * What an incoming voice goes through before the speaker. The old way turned everything up until it clipped, and turned the
 * wind up between words. Now: shape the voice for a tiny speaker, close the gaps between words, then an even volume whose
 * limiter eases peaks down instead of chopping them.
 */
final class Listen {
    private static final float[] LIFT = {3, 5, 6, 7};       // around 2.6 kHz, where the ear and the speaker are both best
    private final float[] hp = Loud.highPass(Speaker.RATE, 350, 0.707f), pk;
    private float h1, h2, k1, k2;
    private final QuietGate gate = new QuietGate(2, Speaker.RATE);
    private final SmoothVolume volume;

    /** level: the call volume setting, 0 to 3. */
    Listen(int level) {
        pk = Loud.peak(Speaker.RATE, 2600, 0.7f, LIFT[level]);
        volume = SmoothVolume.forSpeaker(level, Speaker.RATE);
    }

    /** Blocks of up to 20 ms. */
    void process(short[] s, int n) {
        gate.listen(s, n);
        for (int i = 0; i < n; i++) {
            float x = s[i], y = hp[0] * x + h1;
            h1 = hp[1] * x - hp[3] * y + h2;
            h2 = hp[2] * x - hp[4] * y;
            float z = pk[0] * y + k1;
            k1 = pk[1] * y - pk[3] * z + k2;
            k2 = pk[2] * y - pk[4] * z;
            s[i] = (short) Math.max(-32768, Math.min(32767, Math.round(z)));
        }
        volume.process(s, n, gate.isOpen());
        gate.apply(s, n);
    }
}
