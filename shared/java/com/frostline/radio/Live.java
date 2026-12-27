package com.frostline.radio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

/**
 * One open line to the relay: messages at once, and voice for friends out of Bluetooth range. Lives until it breaks;
 * Mail opens the next one. Everything on it is already encrypted.
 */
final class Live {
    interface Host {
        void open(Live l);
        /** A kept message with its number, or just the number (packet null): everything up to it is here. */
        void kept(Live l, int number, byte[] packet);
        void stored(Live l, int number);
        /** Voice, a position or a help call: now or never. */
        void now(byte[] packet);
        void people(Live l, int[] ids, boolean[] voice);
        void bytes(int n);
        void closed(Live l);
    }

    private static final int WRAP = 100;               // rough TLS and TCP bytes around each message, answer included
    private static final int TOGETHER = 3, HOLD_MS = 130, BEHIND = 90;

    private static final class Out {
        final int[] to; final byte[] b;                // to != null: voice, may be joined with the next piece
        Out(int[] to, byte[] b) { this.to = to; this.b = b; }
    }
    private static final Out BYE = new Out(null, null);

    private final String url;
    private final Host host;
    private final LinkedBlockingDeque<Out> out = new LinkedBlockingDeque<>();
    private volatile WebSock ws;
    private volatile boolean ended;
    final boolean voice;
    volatile long heardAt = System.nanoTime();

    Live(String url, boolean voice, Host host) { this.url = url; this.voice = voice; this.host = host; }

    void start() { new Thread(this::read, "live").start(); }

    void close() {
        ended = true;
        out.offer(BYE);
        WebSock w = ws;
        if (w != null) new Thread(() -> {                             // not on the main thread, and the last words go out first
            try { Thread.sleep(400); } catch (InterruptedException ignored) { }
            w.close();
        }, "live-end").start();
    }

    private void read() {
        try {
            WebSock w = new WebSock(url);
            ws = w;
            if (ended) { w.close(); return; }
            w.patience(6 * 60_000);
            host.bytes(5_000);
            heardAt = System.nanoTime();
            new Thread(() -> write(w), "live-out").start();
            host.open(this);
            w.run(new WebSock.Sink() {
                @Override public void text(String s) { heardAt = System.nanoTime(); }
                @Override public void binary(byte[] b) { heardAt = System.nanoTime(); host.bytes(b.length + WRAP); in(b); }
            });
        } catch (IOException | RuntimeException ignored) {
        } finally {
            ended = true;
            out.offer(BYE);
            if (ws != null) ws.close();
            host.closed(this);
        }
    }

    private void in(byte[] b) {
        if (b.length < 1) return;
        ByteBuffer v = ByteBuffer.wrap(b, 1, b.length - 1);
        switch (b[0]) {
            case 1: { if (b.length < 17) return; int n = v.getInt(); byte[] p = new byte[v.remaining()]; v.get(p); p[7] = 3; host.kept(this, n, p); return; }
            case 4: if (b.length >= 5) host.kept(this, v.getInt(), null); return;
            case 5: if (b.length >= 5) host.stored(this, v.getInt()); return;
            case 3: one(java.util.Arrays.copyOfRange(b, 1, b.length)); return;
            case 2:
                while (v.remaining() > 2) {
                    int n = v.getShort() & 0xffff;
                    if (n > v.remaining()) return;
                    byte[] p = new byte[n];
                    v.get(p);
                    one(p);
                }
                return;
            case 6: {
                int n = v.remaining() / 5;
                int[] ids = new int[n];
                boolean[] talk = new boolean[n];
                for (int i = 0; i < n; i++) { ids[i] = v.getInt(); talk[i] = v.get() == 1; }
                host.people(this, ids, talk);
                return;
            }
            default:
        }
    }
    private void one(byte[] p) { if (p.length >= 12) { p[7] = 3; host.now(p); } }       // a few hops, to reach friends beside me

    // ---- sending, from any thread

    void keep(byte[] p) { put(null, join((byte) 1, p)); }
    void position(byte[] p) { put(null, join((byte) 3, p)); }
    void help(byte[] p) { put(null, join((byte) 7, p)); }
    void voice(byte[] p, int[] to) { if (out.size() < BEHIND || edge(p)) put(to, p); }   // over three seconds behind: skip words, never the start or end
    void ping() { put(null, new byte[0]); }

    private void put(int[] to, byte[] b) { if (!ended) out.offer(new Out(to, b)); }
    private static byte[] join(byte kind, byte[] p) { return ByteBuffer.allocate(p.length + 1).put(kind).put(p).array(); }

    /** Every message carries about 100 bytes of wrapping, as much as a piece of voice: send three pieces at a time. */
    private void write(WebSock w) {
        try {
            for (Out o; (o = out.take()) != BYE; ) {
                if (o.to == null) {
                    if (o.b.length == 0) w.text("p"); else w.binary(o.b);
                    host.bytes(o.b.length + WRAP);
                    continue;
                }
                ByteArrayOutputStream m = new ByteArrayOutputStream();
                m.write(2);
                m.write(o.to.length);
                for (int id : o.to) m.write(ByteBuffer.allocate(4).putInt(id).array());
                long until = System.nanoTime() + HOLD_MS * 1_000_000L;
                add(m, o.b);
                for (int k = 1; k < (out.size() > 4 * TOGETHER ? 10 : TOGETHER) && !edge(o.b); k++) {      // catching up after a bad patch: more at a time
                    Out x = out.poll(Math.max(0, until - System.nanoTime()), TimeUnit.NANOSECONDS);
                    if (x == null) break;
                    if (x.to == null || !java.util.Arrays.equals(x.to, o.to) || m.size() + x.b.length > 1_500) { out.offerFirst(x); break; }
                    add(m, x.b);
                    if (edge(x.b)) break;
                }
                w.binary(m.toByteArray());
                host.bytes(m.size() + WRAP);
            }
        } catch (IOException | InterruptedException | RuntimeException e) { w.close(); }
    }
    private static boolean edge(byte[] p) { int t = p[0] & 31; return t == 1 || t == 3; }         // the start and the end of a call don't wait
    private static void add(ByteArrayOutputStream m, byte[] p) { m.write(p.length >> 8); m.write(p.length); m.write(p, 0, p.length); }
}
