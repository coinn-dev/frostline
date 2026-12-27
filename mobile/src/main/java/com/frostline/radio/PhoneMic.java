package com.frostline.radio;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.NoiseSuppressor;
import android.os.Process;
import android.os.SystemClock;

/** One press of the phone's talk key: microphone, noise out, packed for the air. */
final class PhoneMic extends Thread {
    interface Sender { void voice(int type, byte[] packet); void stopped(String why); }

    private static final long LIMIT_MS = 120_000;            // a stuck finger can't talk all day
    private final Sender to;
    private final boolean opus;
    private volatile boolean on = true;

    private final java.util.function.BooleanSupplier small;

    PhoneMic(boolean opus, java.util.function.BooleanSupplier small, Sender to) { super("mic"); this.opus = opus; this.small = small; this.to = to; }

    void finish() { on = false; }

    @SuppressLint("MissingPermission")
    @Override public void run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        boolean ai = VoiceLib.OK;
        AudioRecord r = null;
        NoiseSuppressor ns = null;
        MicChain chain = null;
        Cleaner deep = null;
        VoicePack.Out pack = null;
        String why = null;
        long end = SystemClock.elapsedRealtime() + LIMIT_MS;
        try {
            int min = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            r = new AudioRecord(ai ? MediaRecorder.AudioSource.VOICE_RECOGNITION : MediaRecorder.AudioSource.VOICE_COMMUNICATION, 48_000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 48_000));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
            if (NoiseSuppressor.isAvailable() && (ns = NoiseSuppressor.create(r.getAudioSessionId())) != null) ns.setEnabled(!ai);     // one noise filter, not two
            r.startRecording();
            deep = Cleaner.get();
            chain = new MicChain(ai ? 2 : 0, true, 2, deep);
            pack = new VoicePack.Out(opus);
            short[] in = new short[MicChain.IN];
            int tail = 6;                                    // 60 ms more after letting go: the last sound is still on its way through
            while (on || tail-- > 0) {
                for (int got = 0; got < in.length; ) {
                    int n = r.read(in, got, in.length - got);
                    if (n <= 0) throw new IllegalStateException();
                    got += n;
                }
                if (chain.add(in)) {
                    pack.small(small.getAsBoolean());
                    int n = pack.pack(chain.out);
                    if (n > 0) to.voice(pack.type, java.util.Arrays.copyOf(pack.packet, n));
                }
                if (SystemClock.elapsedRealtime() > end) { why = "Talk limit reached"; break; }
            }
        } catch (RuntimeException e) { why = "The microphone is busy"; }
        if (chain != null) chain.close();
        if (deep != null) deep.flush();
        if (pack != null) pack.close();
        if (ns != null) ns.release();
        if (r != null) { try { r.stop(); } catch (RuntimeException ignored) { } r.release(); }
        to.stopped(why);
    }
}
