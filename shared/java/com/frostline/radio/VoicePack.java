package com.frostline.radio;

/**
 * Voice on the air. 4.5 and later understand Opus: 16 kHz, no hiss, half the data. It travels as a Note packet, which older
 * watches pass on. Older friends get the 8 kHz format they know. A packet is 40 ms either way.
 */
final class VoicePack {
    static final int T_AUDIO = 2, T_NOTE = 9;
    private static final int HEAD = 3;

    /** Is this Note packet voice? */
    static boolean isVoice(byte[] b, int off, int len) { return len > HEAD && b[off] == 1 && b[off + 1] == Note.VOICE; }

    static final class Out {
        final int type;
        private long opus;
        private int bits = SmallVoice.NORMAL;
        private final Rate down = Rate.down(2);
        private final Adpcm old = new Adpcm();
        private final short[] low = new short[320];
        private byte count;
        final byte[] packet = new byte[400];

        Out(boolean everyoneHasOpus) {
            opus = everyoneHasOpus && VoiceLib.OK ? VoiceLib.encoderNew(bits) : 0;
            type = opus != 0 ? T_NOTE : T_AUDIO;
        }
        /** The furthest Bluetooth mode needs a smaller voice. Can change in the middle of a call; the listener notices nothing. */
        void small(boolean small) {
            int want = small ? SmallVoice.SMALL : SmallVoice.NORMAL;
            if (opus == 0 || want == bits) return;
            long n = VoiceLib.encoderNew(want);
            if (n == 0) return;
            VoiceLib.encoderFree(opus);
            opus = n;
            bits = want;
        }
        /** 640 samples at 16 kHz. @return bytes in packet, 0 if there is nothing to send */
        int pack(short[] pcm) {
            if (opus == 0) {
                down.run(pcm, 0, 640, low, 0);
                return old.encodeFrame(low, 320, packet);
            }
            packet[0] = 1;
            packet[1] = Note.VOICE;
            packet[2] = count++;
            int n = VoiceLib.encode(opus, pcm, 640, packet, HEAD);
            return n <= 0 ? 0 : HEAD + n;
        }
        void close() { if (opus != 0) VoiceLib.encoderFree(opus); }
    }

    /** One caller at a time. Always 16 kHz out. */
    static final class In {
        private long opus;
        private int last = -1;
        private Rate up = Rate.up(2);
        private final Adpcm old = new Adpcm();
        private final short[] low = new short[1024];
        final short[] pcm = new short[4096];

        /** A new call starts. */
        synchronized void begin() {
            close();
            last = -1;
            up = Rate.up(2);
        }
        /** @return samples in pcm */
        synchronized int unpack(byte[] b, int off, int len, boolean note) {
            if (!note) {
                int n = old.decodeFrame(b, off, len, low);
                return n <= 0 ? 0 : up.run(low, 0, n, pcm, 0);
            }
            if (!VoiceLib.OK) return 0;
            if (opus == 0 && (opus = VoiceLib.decoderNew()) == 0) return 0;
            int c = b[off + 2] & 255, lost = last < 0 ? 0 : (c - last - 1) & 255, n = 0;
            last = c;
            short[] one = new short[1920];
            for (int i = 0; i < Math.min(lost, 3) && lost < 200; i++) {
                int k = VoiceLib.decode(opus, b, 0, 0, one);
                if (k > 0) { System.arraycopy(one, 0, pcm, n, k); n += k; }
            }
            int k = VoiceLib.decode(opus, b, off + HEAD, len - HEAD, one);
            if (k > 0 && n + k <= pcm.length) { System.arraycopy(one, 0, pcm, n, k); n += k; }
            return n;
        }
        synchronized void close() { if (opus != 0) VoiceLib.decoderFree(opus); opus = 0; }
    }
}
