package com.frostline.radio;

/** DeepFilterNet3 in native code (native/clean): the best noise remover, for devices fast enough. */
final class DeepLib {
    static final boolean OK;
    static {
        boolean ok = false;
        try { System.loadLibrary("frostclean"); ok = true; } catch (UnsatisfiedLinkError | SecurityException ignored) { }
        OK = ok;
    }
    private DeepLib() { }

    /** Slow. 0 if it can't be used. */
    static native long create(byte[] model);
    /** 480 samples at 48 kHz, changed in place, 30 ms late. keep: how much of the untouched sound stays, 0 to 1. false: it broke. */
    static native boolean clean(long h, short[] pcm, float keep);
    static native void free(long h);
}
