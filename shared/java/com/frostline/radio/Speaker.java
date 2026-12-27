package com.frostline.radio;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

/**
 * Plays calls on a thread of its own. The speaker is fed every 20 ms from the first word to the last, with silence if
 * need be, so it never stops and starts in the middle of a sentence.
 */
final class Speaker {
    static final int RATE = 16_000;
    final Jitter jitter = new Jitter();
    private volatile Listen ear;
    private volatile long notBefore;
    private volatile boolean alarm;
    private Thread thread;
    private Runnable after;

    /** @param after runs once the last word has actually been heard */
    synchronized void begin(Listen l, long notBeforeUptime, boolean alarmChannel, Runnable after) {
        ear = l;
        notBefore = notBeforeUptime;
        alarm = alarmChannel;
        this.after = after;
        jitter.begin();
        if (thread == null) { thread = new Thread(this::run, "speaker"); thread.start(); }
    }

    void add(short[] pcm, int n) { jitter.add(pcm, n); }

    void end() { jitter.end(); }

    /** Quiet, now: I am about to talk. */
    void hush() { jitter.clear(); }

    private void run() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        AudioTrack t = null;
        short[] f = new short[Jitter.F];
        boolean ch = alarm;
        try {
            t = make(ch);
            t.play();
            while (true) {
                if (SystemClock.uptimeMillis() < notBefore) java.util.Arrays.fill(f, (short) 0);        // the buzz goes first
                else if (jitter.take(f)) { Listen l = ear; if (l != null) l.process(f, f.length); }
                if (t.write(f, 0, f.length) < 0) break;
                if (jitter.done()) {
                    java.util.Arrays.fill(f, (short) 0);
                    for (int i = 0; i < 6; i++) t.write(f, 0, f.length);       // push the last word out of the speaker's own queue
                    Runnable r = null;
                    synchronized (this) {
                        if (jitter.done()) { r = after; after = null; thread = null; }
                    }
                    if (r != null) { r.run(); return; }
                }
            }
        } catch (RuntimeException e) {                          // no speaker to be had: let the call end normally
            Runnable r;
            synchronized (this) { r = after; after = null; thread = null; }
            jitter.end();
            if (r != null) r.run();
        } finally {
            synchronized (this) { if (thread == Thread.currentThread()) thread = null; }
            if (t != null) { try { t.stop(); } catch (RuntimeException ignored) { } t.release(); }
        }
    }

    private static AudioTrack make(boolean alarm) {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(alarm ? AudioAttributes.USAGE_ALARM : AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, RATE / 8 * 2))              // about 125 ms: the waiting room is Jitter, not here
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        // Since Android 12 a track waits for its whole buffer to fill before it makes a sound, and again after every hiccup
        if (Build.VERSION.SDK_INT >= 31) try { t.setStartThresholdInFrames(Jitter.F * 2); } catch (RuntimeException ignored) { }
        return t;
    }
}
