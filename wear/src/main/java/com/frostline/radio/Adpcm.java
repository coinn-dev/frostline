package com.frostline.radio;

/** IMA ADPCM, 4 bits per sample: 8 kHz voice = 32 kbit/s, so several friends fit on one Bluetooth radio. */
final class Adpcm {
    private static final int[] STEP = {7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371,
            408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272,
            2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
            12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};
    private static final int[] IDX = {-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8};

    private int pred, index;

    void reset() { pred = 0; index = 0; }

    private int enc(int s) {
        int step = STEP[index];
        int diff = s - pred;
        int code = 0;
        if (diff < 0) { code = 8; diff = -diff; }
        int vp = step >> 3;
        if (diff >= step) { code |= 4; diff -= step; vp += step; }
        step >>= 1;
        if (diff >= step) { code |= 2; diff -= step; vp += step; }
        step >>= 1;
        if (diff >= step) { code |= 1; vp += step; }
        pred += (code & 8) != 0 ? -vp : vp;
        pred = Math.max(-32768, Math.min(32767, pred));
        index = Math.max(0, Math.min(88, index + IDX[code]));
        return code;
    }

    private short dec(int code) {
        int step = STEP[index];
        int vp = step >> 3;
        if ((code & 4) != 0) vp += step;
        if ((code & 2) != 0) vp += step >> 1;
        if ((code & 1) != 0) vp += step >> 2;
        pred += (code & 8) != 0 ? -vp : vp;
        pred = Math.max(-32768, Math.min(32767, pred));
        index = Math.max(0, Math.min(88, index + IDX[code]));
        return (short) pred;
    }

    /** n must be even; writes n/2 bytes at off. */
    void encode(short[] in, int n, byte[] out, int off) {
        for (int i = 0, j = off; i < n; i += 2, j++) out[j] = (byte) (enc(in[i]) | (enc(in[i + 1]) << 4));
    }

    /** Writes 2*len samples. */
    void decode(byte[] in, int off, int len, short[] out) {
        for (int j = off, i = 0; j < off + len; j++) {
            out[i++] = dec(in[j] & 0x0F);
            out[i++] = dec((in[j] >> 4) & 0x0F);
        }
    }

    static final int HEADER = 3;

    /**
     * Self-contained frame: 3-byte decoder state + n/2 bytes of audio. Each frame decodes on its own,
     * so frames relayed along different paths through the group can't corrupt each other.
     */
    int encodeFrame(short[] in, int n, byte[] out) {
        out[0] = (byte) (pred >> 8);
        out[1] = (byte) pred;
        out[2] = (byte) index;
        encode(in, n, out, HEADER);
        return HEADER + n / 2;
    }

    /** @return samples written. */
    int decodeFrame(byte[] in, int off, int len, short[] out) {
        if (len <= HEADER) return 0;
        pred = (short) (((in[off] & 0xFF) << 8) | (in[off + 1] & 0xFF));
        index = Math.max(0, Math.min(88, in[off + 2] & 0xFF));
        decode(in, off + HEADER, len - HEADER, out);
        return (len - HEADER) * 2;
    }
}
