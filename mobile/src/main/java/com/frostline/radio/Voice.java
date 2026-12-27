package com.frostline.radio;

import android.annotation.SuppressLint;
import android.media.*;
import android.media.audiofx.*;
import android.os.Process;
import java.util.ArrayDeque;

/** Microphone and speaker. 8 kHz, as the watches use. */
final class Voice {
    interface Sender { void voice(byte[] packet); void stopped(String why); }

    static final class Mic extends Thread {
        private final Sender to;
        private volatile boolean on = true;
        private final long end = android.os.SystemClock.elapsedRealtime() + 120_000; // a stuck button can't talk all day
        Mic(Sender s) { super("mic"); to = s; }
        void finish() { on = false; }

        @SuppressLint("MissingPermission")
        @Override public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            AudioRecord r = null;
            NoiseSuppressor ns = null;
            String why = null;
            try {
                int min = AudioRecord.getMinBufferSize(8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                r = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 8000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 8000));
                if (r.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
                if (NoiseSuppressor.isAvailable() && (ns = NoiseSuppressor.create(r.getAudioSessionId())) != null) ns.setEnabled(true);
                r.startRecording();
                QuietGate gate = new QuietGate(1);
                SmoothVolume volume = SmoothVolume.forMic(2);
                Proto.Adpcm code = new Proto.Adpcm();
                short[] block = new short[160], pair = new short[320];
                float hp = 0, before = 0;
                for (int k = 0; ; k ^= 1) {
                    for (int got = 0; got < 160; ) {
                        int n = r.read(block, got, 160 - got);
                        if (n <= 0) throw new IllegalStateException();
                        got += n;
                    }
                    for (int i = 0; i < 160; i++) { // takes the rumble out of wind
                        float x = block[i];
                        hp = 0.87f * (hp + x - before);
                        before = x;
                        block[i] = (short) Math.max(-32768, Math.min(32767, Math.round(hp)));
                    }
                    gate.listen(block, 160);
                    volume.process(block, 160, gate.isOpen());
                    gate.apply(block, 160);
                    System.arraycopy(block, 0, pair, k * 160, 160);
                    if (k == 1) {
                        to.voice(code.encode(pair, 320));
                        if (!on) break;
                        if (android.os.SystemClock.elapsedRealtime() > end) { why = "Talk limit reached"; break; }
                    }
                }
            } catch (RuntimeException e) { why = "The microphone is busy"; }
            if (ns != null) ns.release();
            if (r != null) { try { r.stop(); } catch (RuntimeException ignored) { } r.release(); }
            to.stopped(why);
        }
    }

    /** Plays one caller. A short cushion hides uneven arrival. */
    static final class Speaker extends Thread {
        private static final int CUSHION = 960, MOST = 8000;
        private final ArrayDeque<short[]> queue = new ArrayDeque<>();
        private final Proto.Adpcm code = new Proto.Adpcm();
        private final AudioManager audio;
        private int held;
        private boolean ended;
        Speaker(AudioManager a) { super("speaker"); audio = a; }

        void add(byte[] packet) {
            short[] s = code.decode(packet);
            synchronized (this) {
                if (ended || s.length == 0) return;
                queue.add(s); held += s.length;
                while (held > MOST) held -= queue.poll().length;
                notifyAll();
            }
        }
        synchronized void end() { ended = true; notifyAll(); }

        @Override public void run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
            AudioAttributes at = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(at).build();
            AudioTrack t = null;
            try {
                audio.requestAudioFocus(focus);
                int min = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
                t = new AudioTrack.Builder().setAudioAttributes(at).setAudioFormat(new AudioFormat.Builder().setSampleRate(8000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()).setBufferSizeInBytes(Math.max(min, 2560)).build();
                QuietGate gate = new QuietGate(2);
                SmoothVolume volume = SmoothVolume.forSpeaker(1);
                t.play();
                short[] b = new short[160];
                boolean filling = true;
                while (true) {
                    short[] s;
                    synchronized (this) {
                        while (!ended && (queue.isEmpty() || filling && held < CUSHION)) { if (queue.isEmpty()) filling = true; wait(); }
                        filling = false;
                        s = queue.poll();
                        if (s == null) break;
                        held -= s.length;
                    }
                    for (int i = 0; i + 160 <= s.length; i += 160) {
                        System.arraycopy(s, i, b, 0, 160);
                        gate.listen(b, 160); volume.process(b, 160, gate.isOpen()); gate.apply(b, 160);
                        t.write(b, 0, 160);
                    }
                }
                t.write(new short[1600], 0, 1600);  // lets the last word out
                t.stop();
                Thread.sleep(250);
            } catch (RuntimeException | InterruptedException ignored) { }
            if (t != null) t.release();
            audio.abandonAudioFocusRequest(focus);
        }
    }
}
