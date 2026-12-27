package com.frostline.radio;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;

/**
 * What waits to go out to one friend. The microphone and the other links never wait for a slow link: it gets its own
 * thread, and if it falls more than a second behind, the oldest voice is dropped, never the start or end of a call.
 */
final class Outbox {
    private static final int VOICE_MAX = 25;                    // packets of 40 ms
    private final OutputStream out;
    private final Runnable broken;
    private final ArrayDeque<byte[]> q = new ArrayDeque<>();
    private int voice;
    private boolean running, stop, busy;
    volatile int dropped;

    Outbox(OutputStream out, Runnable broken) { this.out = out; this.broken = broken; }

    synchronized void start() { if (!running) { running = true; new Thread(this::run, "out").start(); } }

    void put(byte[] f, boolean isVoice) {
        synchronized (this) {
            if (stop) return;
            if (running) {
                if (isVoice && ++voice > VOICE_MAX) {
                    for (java.util.Iterator<byte[]> i = q.iterator(); i.hasNext(); ) if (isVoice(i.next())) { i.remove(); voice--; dropped++; break; }
                }
                q.add(f);
                notifyAll();
                return;
            }
        }
        write(f);
    }

    private static boolean isVoice(byte[] f) { return (f[0] & ~Seal.FLAG) == RadioService.T_AUDIO; }

    private void write(byte[] b) {
        try { out.write(b); out.flush(); } catch (IOException e) { broken.run(); }
    }

    private void run() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); } catch (RuntimeException ignored) { }
        while (true) {
            byte[] b;
            synchronized (this) {
                busy = false;
                notifyAll();
                while (q.isEmpty() && !stop) try { wait(); } catch (InterruptedException e) { return; }
                if (q.isEmpty()) return;
                busy = true;
                b = q.poll();
                if (isVoice(b)) voice--;
                if (!q.isEmpty() && b.length + q.peek().length < 900) {      // behind: send several in one go
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(900);
                    o.write(b, 0, b.length);
                    while (!q.isEmpty() && o.size() + q.peek().length < 900) {
                        byte[] m = q.poll();
                        if (isVoice(m)) voice--;
                        o.write(m, 0, m.length);
                    }
                    b = o.toByteArray();
                }
            }
            write(b);
        }
    }

    /** Waits a moment for everything to leave: used just before hanging up. */
    synchronized void flush(long ms) {
        long end = System.nanoTime() + ms * 1_000_000;
        while (running && (busy || !q.isEmpty())) {
            long left = (end - System.nanoTime()) / 1_000_000;
            if (left <= 0) return;
            try { wait(left); } catch (InterruptedException e) { return; }
        }
    }

    synchronized void close() { stop = true; q.clear(); notifyAll(); }
}
