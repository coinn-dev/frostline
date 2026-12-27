package com.frostline.radio;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;

/**
 * What waits to go out to one friend. The microphone and the other links never wait for a slow link: it gets its own
 * thread, and if it falls more than a second behind, the oldest voice is dropped, never the start or end of a call.
 */
final class Outbox {
    static final int VOICE_MAX = 25;                            // packets of 40 ms
    static final long STUCK_MS = 500;
    private final OutputStream out;
    private final Runnable broken;
    private static final class Item { final long at = System.nanoTime() / 1_000_000; final byte[] f; final boolean voice; Item(byte[] f, boolean v) { this.f = f; voice = v; } }
    private final ArrayDeque<Item> q = new ArrayDeque<>();
    private int voice;
    private boolean running, stop, busy;
    volatile int dropped;
    volatile Runnable stuck;                                    // half a second of voice hasn't got through
    private long stuckAt = Long.MIN_VALUE / 2;

    Outbox(OutputStream out, Runnable broken) { this.out = out; this.broken = broken; }

    synchronized void start() { if (!running) { running = true; new Thread(this::run, "out").start(); } }

    void put(byte[] f, boolean isVoice) {
        boolean late = false;
        synchronized (this) {
            if (stop) return;
            if (running) {
                if (isVoice && ++voice > VOICE_MAX) {
                    for (java.util.Iterator<Item> i = q.iterator(); i.hasNext(); ) if (i.next().voice) { i.remove(); voice--; dropped++; break; }
                }
                q.add(new Item(f, isVoice));
                notifyAll();
                long now = System.nanoTime() / 1_000_000;
                if (isVoice && now - q.peek().at >= STUCK_MS && now - stuckAt > 5_000) { stuckAt = now; late = true; }
                if (!late) return;
            }
        }
        if (late) { Runnable r = stuck; if (r != null) r.run(); return; }
        write(f);
    }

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
                Item first = q.poll();
                b = first.f;
                if (first.voice) voice--;
                if (!q.isEmpty() && b.length + q.peek().f.length < 900) {      // behind: send several in one go
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(900);
                    o.write(b, 0, b.length);
                    while (!q.isEmpty() && o.size() + q.peek().f.length < 900) {
                        Item m = q.poll();
                        if (m.voice) voice--;
                        o.write(m.f, 0, m.f.length);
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
