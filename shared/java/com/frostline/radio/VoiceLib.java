package com.frostline.radio;

/** RNNoise and Opus, in native code (see the native folder). If it can't load, calls work as they did before 4.5. */
final class VoiceLib {
    static final boolean OK;
    static {
        boolean ok = false;
        try { System.loadLibrary("frostvoice"); ok = true; } catch (UnsatisfiedLinkError | SecurityException ignored) { }
        OK = ok;
    }
    private VoiceLib() { }

    static native long cleanNew();
    /** 480 samples at 48 kHz, changed in place. @return how likely it is speech, 0 to 1 */
    static native float clean(long h, short[] pcm, float keep);
    static native void cleanFree(long h);

    static native long encoderNew(int bitsPerSecond);
    /** @return bytes written, or below 0 */
    static native int encode(long h, short[] pcm, int n, byte[] out, int at);
    static native void encoderFree(long h);

    static native long decoderNew();
    /** len 0 = lost packet: fills the hole with something plausible. @return samples */
    static native int decode(long h, byte[] in, int at, int len, short[] out);
    static native void decoderFree(long h);
}
