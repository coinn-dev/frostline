package com.frostline.radio;

import android.media.MediaCodec;
import android.media.MediaFormat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** Opus both ways with Android's own codec. The radio works at 8 kHz, Zello at 16 kHz and up: this converts. */
final class OpusCodec implements ZelloLink.Codec {
    private static final String OPUS = "audio/opus";
    private MediaCodec enc, dec;
    private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
    private long encUs, decUs;
    private short p1, p2, p3;                       // last input samples, for smooth doubling of the rate
    private int outRate = 48000;
    private float[] taps = new float[0], hist = new float[0];
    private int phase;

    @Override public void startEncode() throws IOException {
        release(enc);
        enc = MediaCodec.createEncoderByType(OPUS);
        MediaFormat f = MediaFormat.createAudioFormat(OPUS, 16000, 1);
        f.setInteger(MediaFormat.KEY_BIT_RATE, 14000);
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096);
        enc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        enc.start();
        encUs = 0;
        p1 = p2 = p3 = 0;
    }

    @Override public void encode(short[] pcm8k, int n, Consumer<byte[]> packets) {
        int i = enc.dequeueInputBuffer(50_000);
        if (i >= 0) {
            ByteBuffer b = enc.getInputBuffer(i);
            b.clear();
            b.order(ByteOrder.nativeOrder());
            for (int k = 0; k < n; k++) {
                short x = pcm8k[k];
                b.putShort(p2);
                b.putShort((short) Math.max(-32768, Math.min(32767, (9 * (p2 + p1) - p3 - x) >> 4)));      // halfway between, 4-point
                p3 = p2; p2 = p1; p1 = x;
            }
            enc.queueInputBuffer(i, 0, n * 4, encUs, 0);
            encUs += n * 1_000_000L / 8000;
        }
        for (int o; (o = enc.dequeueOutputBuffer(info, 2000)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) {
            if (o < 0) continue;
            if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                byte[] d = new byte[info.size];
                ByteBuffer b = enc.getOutputBuffer(o);
                b.position(info.offset);
                b.get(d);
                packets.accept(d);
            }
            enc.releaseOutputBuffer(o, false);
        }
    }

    @Override public void startDecode() throws IOException {
        release(dec);
        dec = MediaCodec.createDecoderByType(OPUS);
        MediaFormat f = MediaFormat.createAudioFormat(OPUS, 48000, 1);
        ByteBuffer head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
        head.put("OpusHead".getBytes(StandardCharsets.US_ASCII)).put((byte) 1).put((byte) 1).putShort((short) 0).putInt(48000).putShort((short) 0).put((byte) 0);
        head.flip();
        ByteBuffer skip = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(0), roll = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(80_000_000L);
        skip.flip();
        roll.flip();
        f.setByteBuffer("csd-0", head);
        f.setByteBuffer("csd-1", skip);
        f.setByteBuffer("csd-2", roll);
        dec.configure(f, null, null, 0);
        dec.start();
        decUs = 0;
        rate(48000);
    }

    @Override public void decode(byte[] packet, Consumer<short[]> pcm8k) {
        int i = dec.dequeueInputBuffer(50_000);
        if (i >= 0) {
            ByteBuffer b = dec.getInputBuffer(i);
            b.clear();
            if (packet.length > b.remaining()) { dec.queueInputBuffer(i, 0, 0, decUs, 0); return; }
            b.put(packet);
            dec.queueInputBuffer(i, 0, packet.length, decUs, 0);
            decUs += 20_000;
        }
        for (int o; (o = dec.dequeueOutputBuffer(info, 5000)) != MediaCodec.INFO_TRY_AGAIN_LATER; ) {
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { rate(dec.getOutputFormat().getInteger(MediaFormat.KEY_SAMPLE_RATE)); continue; }
            if (o < 0) continue;
            ByteBuffer b = dec.getOutputBuffer(o).order(ByteOrder.nativeOrder());
            b.position(info.offset);
            b.limit(info.offset + info.size);
            short[] s = new short[info.size / 2];
            b.asShortBuffer().get(s);
            dec.releaseOutputBuffer(o, false);
            if (s.length > 0) pcm8k.accept(down(s));
        }
    }

    private void rate(int r) {
        outRate = r;
        taps = lowPass(Math.max(1, r / 8000));
        hist = new float[taps.length - 1];
        phase = 0;
    }

    /** Filter for dropping to 8 kHz without the high notes folding back as whistles. */
    static float[] lowPass(int factor) {
        if (factor == 1) return new float[]{1};
        int n = factor * 16 + 1;
        float[] t = new float[n];
        double sum = 0, fc = 0.45 / factor;
        for (int i = 0; i < n; i++) {
            double x = i - (n - 1) / 2.0, w = 0.54 - 0.46 * Math.cos(2 * Math.PI * i / (n - 1));
            double v = (x == 0 ? 2 * fc : Math.sin(2 * Math.PI * fc * x) / (Math.PI * x)) * w;
            t[i] = (float) v;
            sum += v;
        }
        for (int i = 0; i < n; i++) t[i] /= (float) sum;
        return t;
    }

    private short[] down(short[] s) {
        int factor = Math.max(1, outRate / 8000), h = hist.length;
        float[] x = new float[h + s.length];
        System.arraycopy(hist, 0, x, 0, h);
        for (int i = 0; i < s.length; i++) x[h + i] = s[i];
        short[] out = new short[(s.length - phase + factor - 1) / factor];
        int k = 0, i = phase;
        for (; i < s.length; i += factor) {
            float y = 0;
            for (int j = 0; j < taps.length; j++) y += x[i + j] * taps[j];
            out[k++] = (short) Math.max(-32768, Math.min(32767, Math.round(y)));
        }
        phase = i - s.length;
        System.arraycopy(x, x.length - h, hist, 0, h);
        return out;
    }

    private static void release(MediaCodec c) {
        if (c == null) return;
        try { c.stop(); } catch (RuntimeException ignored) { }
        c.release();
    }

    @Override public void close() { release(enc); release(dec); enc = dec = null; }
}
