package com.frostline.radio;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Keeps the last 30 seconds of voices, as they came over the air, to hear again. About 120 KB. Nothing is written to storage. */
final class Replay {
    private static final int AHEAD_MS = 900;                 // more than the speaker ever waits for after a bad link (Jitter: 700), or it would never start
    private final int most;
    Replay() { this(30); }
    Replay(int seconds) { most = seconds * Speaker.RATE; }
    private static final class Bit { byte[] b; boolean note; int n, call; }

    private final ArrayDeque<Bit> bits = new ArrayDeque<>();
    private int total, call;
    private String who = "";
    private volatile int playing;                            // changes with every start and stop

    synchronized void begin(String name) { call++; who = name; stop(); }

    synchronized void add(byte[] b, int off, int len, boolean note, int samples) {
        Bit x = new Bit();
        x.b = java.util.Arrays.copyOfRange(b, off, off + len); x.note = note; x.n = samples; x.call = call;
        bits.add(x);
        total += samples;
        while (total > most) total -= bits.poll().n;
    }

    synchronized boolean any() { return total > Speaker.RATE / 2; }
    /** "Sam, 12 s" */
    synchronized String what() {
        int first = bits.isEmpty() ? 0 : bits.peek().call;
        return (first == call ? who : who + " and before") + ", " + Math.max(1, Math.round(total / (float) Speaker.RATE)) + " s";
    }

    void stop() { playing++; }

    /** Feeds the speaker at the pace of speech. The speaker's own "after" runs at the end, or never if a call cuts in. */
    void play(Speaker speaker, Listen ear) { play(speaker, ear, () -> { }); }
    /** whole: runs if it was played to the end. */
    void play(Speaker speaker, Listen ear, Runnable whole) {
        List<Bit> l;
        int mine;
        synchronized (this) { l = new ArrayList<>(bits); mine = ++playing; }
        new Thread(() -> {
            VoicePack.In d = new VoicePack.In();
            int was = -1;
            try {
                for (Bit x : l) {
                    while (mine == playing && speaker.jitter.queuedMs() > AHEAD_MS) Thread.sleep(20);
                    if (mine != playing) return;
                    if (x.call != was) { d.begin(); was = x.call; }
                    ear.clean = x.note;
                    int n = d.unpack(x.b, 0, x.b.length, x.note);
                    if (n > 0) speaker.add(d.pcm, n);
                }
                if (mine == playing) { speaker.end(); whole.run(); }
            } catch (InterruptedException ignored) { } finally { d.close(); }
        }, "replay").start();
    }
}
