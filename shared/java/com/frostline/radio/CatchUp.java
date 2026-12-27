package com.frostline.radio;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Calls that didn't get through. The talker keeps the call for two hours and offers it to each friend who should have heard
 * it. Whoever heard nearly all of it says so; anybody else fetches it a few pieces at a time, between live calls, and carries
 * on where it stopped if the link goes. Bluetooth only. Everything is in memory and gone when the radio goes off.
 *
 * It travels as packet type 9 with format 2, and a second byte that versions before 4.16 take for a hello: they pass it on,
 * don't read it, and don't put it in the internet mailbox.
 */
final class CatchUp {
    interface Host {
        void send(int to, byte[] body);
        boolean near(int id);
        /** Nobody is talking: the radio is free. */
        boolean quiet();
        /** A missed call has arrived, whole. */
        void got(Missed m);
        /** A friend who had missed my call has it now. */
        void delivered(int id);
    }

    static final class Missed {
        final int from, seconds, clock; final boolean onlyMe; final Replay sound; boolean played; long playedAt;
        Missed(int from, int seconds, int clock, boolean onlyMe, Replay sound) { this.from = from; this.seconds = seconds; this.clock = clock; this.onlyMe = onlyMe; this.sound = sound; }
    }

    static final long KEEP_MS = 2 * 3_600_000L;
    private static final int PIECE = 440, WINDOW = 4, MOST_PIECES = 900, MOST_BYTES = 3 << 20, MOST_CALLS = 30, SHORTEST = 12;
    private static final byte OFFER = 1, NEED = 2, DATA = 3, DONE = 4;
    private static final long[] AGAIN = {1_000, 8_000, 25_000, 60_000, 300_000};

    private static final class Wait { long next; int tries; boolean asked; }
    private static final class Out {
        int id, first, last, count, clock; long at; boolean onlyOne;
        byte[] b = new byte[4096]; int n;
        final Map<Integer, Wait> to = new HashMap<>();
        int pieces() { return (n + PIECE - 1) / PIECE; }
    }
    private static final class In {
        int from, id, size, seconds, clock, tries; boolean onlyMe; long last;
        byte[] b; final BitSet have = new BitSet(), asked = new BitSet();
        int pieces() { return (size + PIECE - 1) / PIECE; }
    }

    private final Host host;
    private volatile boolean on;
    private final Map<Integer, Long> can = new HashMap<>();
    private final List<Out> kept = new ArrayList<>();
    private Out talking;
    private final Map<Integer, Heard> heard = new HashMap<>();   // friend -> the numbers of the pieces of voice I heard from them, for the last 20 minutes of talk or so
    private final Map<Long, In> coming = new HashMap<>();
    private final java.util.LinkedHashSet<Long> finished = new java.util.LinkedHashSet<>();
    private final List<Missed> inbox = new ArrayList<>();
    private Missed now;

    CatchUp(Host h) { host = h; }

    synchronized void clear() { can.clear(); kept.clear(); talking = null; heard.clear(); coming.clear(); finished.clear(); inbox.clear(); now = null; }
    synchronized void enable(boolean yes) { if (on && !yes) { kept.clear(); talking = null; coming.clear(); } on = yes; }
    int flags() { return on && VoiceLib.OK ? Note.CAN_CATCH_UP : 0; }

    /** A hello: does this friend take part? They may also just have come back. */
    synchronized void hello(int id, int flags, long t) {
        if ((flags & Note.RADIO_LEAVING) != 0) { can.remove(id); heard.remove(id); kept.removeIf(o -> o.to.remove(id) != null && o.to.isEmpty()); return; }
        if ((flags & Note.CAN_CATCH_UP) == 0) { can.remove(id); return; }
        can.put(id, t);
        back(id, t);
    }
    /** They are in reach again: offer what they missed soon. */
    synchronized void back(int id, long t) { for (Out o : kept) { Wait w = o.to.get(id); if (w != null) { w.tries = Math.min(w.tries, 1); w.next = Math.min(w.next, t + 1_500); } } }

    /** With nobody in range: is there a friend who would get this later? */
    synchronized boolean canLeave(long t) { if (on) for (long at : can.values()) if (t - at < KEEP_MS) return true; return false; }

    // ---- my own calls

    synchronized void begin(int target, long t) {
        if (talking != null) end(t);                         // pressed again before the last word was out
        if (!on) return;
        Out o = new Out();
        for (Map.Entry<Integer, Long> e : can.entrySet()) if ((target == 0 || target == e.getKey()) && t - e.getValue() < KEEP_MS) o.to.put(e.getKey(), new Wait());
        if (o.to.isEmpty()) return;
        o.id = new java.util.Random().nextInt();
        o.onlyOne = target != 0;
        o.clock = Note.clock();
        talking = o;
    }
    synchronized void add(int number, boolean note, byte[] d, int len) {
        Out o = talking;
        if (o == null || len <= 0 || len > 1000 || o.n + len + 2 > PIECE * MOST_PIECES) return;
        if (o.count == 0) o.first = number & 0xffff;
        o.last = number & 0xffff;
        o.count++;
        if (o.n + len + 2 > o.b.length) o.b = java.util.Arrays.copyOf(o.b, o.b.length * 2 + len);
        o.b[o.n++] = (byte) (len >> 8 | (note ? 0x80 : 0));
        o.b[o.n++] = (byte) len;
        System.arraycopy(d, 0, o.b, o.n, len);
        o.n += len;
    }
    synchronized void end(long t) {
        Out o = talking;
        talking = null;
        if (o == null || o.count < SHORTEST) return;
        o.at = t;
        for (Wait w : o.to.values()) w.next = t + AGAIN[0];
        o.b = java.util.Arrays.copyOf(o.b, o.n);
        kept.add(o);
        int all = 0;
        for (Out k : kept) all += k.n;
        while (kept.size() > MOST_CALLS || all > MOST_BYTES && kept.size() > 1) all -= kept.remove(0).n;
    }

    // ---- what I heard live

    /** A piece of a live call that was really played here. */
    synchronized void heardLive(int from, int number) {
        if (!on) return;
        Heard r = heard.computeIfAbsent(from, k -> new Heard());
        number &= 0xffff;
        int ahead = r.last < 0 ? 0 : (number - r.last) & 0xffff;
        if (ahead < 32_768) { for (int i = 1; i <= ahead; i++) r.bits.clear((r.last + i + 32_768) & 0xffff); r.last = number; }      // numbers come round again: forget the far side
        r.bits.set(number);
    }
    private static final class Heard { final BitSet bits = new BitSet(65_536); int last = -1; }
    private int got(int from, int first, int last) {
        Heard r = heard.get(from);
        int n = 0;
        if (r != null) for (int i = 0; i <= ((last - first) & 0xffff); i++) if (r.bits.get((first + i) & 0xffff)) n++;
        return n;
    }
    /** A second at most may be missing from a long call, and next to nothing from a short one. */
    static boolean enough(int got, int sent) { return sent - got <= Math.max(5, Math.min(25, sent / 10)); }

    // ---- between the two

    static boolean is(byte[] b, int off, int len) { return len >= 7 && b[off] == 2 && b[off + 1] == Note.HELLO; }
    private static ByteBuffer body(byte op, int id, int more) { return ByteBuffer.allocate(7 + more).put((byte) 2).put(Note.HELLO).put(op).putInt(id); }

    /** @return true if tick() should run soon */
    synchronized boolean received(int from, byte[] d, int off, int len, long t) {
        if (!is(d, off, len) || from <= 0) return false;
        ByteBuffer b = ByteBuffer.wrap(d, off, len).slice();
        b.getShort();
        byte op = b.get();
        int id = b.getInt();
        try {
            if (op == OFFER) offered(from, id, b, t);
            else if (op == DATA) piece(from, id, b, t);
            else if (op == NEED) needed(from, id, b, t);
            else if (op == DONE) done(from, id);
        } catch (java.nio.BufferUnderflowException ignored) { }
        return true;
    }
    private static long key(int from, int id) { return (long) from << 32 | id & 0xffffffffL; }

    private void offered(int from, int id, ByteBuffer b, long t) {
        int size = b.getInt(), first = b.getShort() & 0xffff, last = b.getShort() & 0xffff, count = b.getShort() & 0xffff, clock = b.getInt();
        boolean onlyMe = b.get() == 1;
        long k = key(from, id);
        if (!on || finished.contains(k) || size <= 0 || size > PIECE * MOST_PIECES || !coming.containsKey(k) && enough(got(from, first, last), count)) { host.send(from, body(DONE, id, 0).array()); return; }
        In i = coming.get(k);
        if (i == null) {
            if (coming.size() >= 6) return;                  // one after the other: they offer again
            i = new In();
            i.from = from; i.id = id; i.size = size; i.clock = clock; i.onlyMe = onlyMe; i.seconds = Math.max(1, Math.round(count * 0.04f));
            i.b = new byte[size];
            coming.put(k, i);
        }
        i.tries = 0;
        ask(i, t);
    }
    private void ask(In i, long t) {
        i.last = t;
        i.asked.clear();
        List<Integer> l = new ArrayList<>();
        for (int p = i.have.nextClearBit(0); p < i.pieces() && l.size() < WINDOW; p = i.have.nextClearBit(p + 1)) { l.add(p); i.asked.set(p); }
        ByteBuffer b = body(NEED, i.id, 1 + 2 * l.size()).put((byte) l.size());
        for (int p : l) b.putShort((short) p);
        host.send(i.from, b.array());
    }
    private void needed(int from, int id, ByteBuffer b, long t) {
        if (!host.quiet()) return;                           // a live call goes first: they ask again
        for (Out o : kept) if (o.id == id) {
            Wait w = o.to.get(from);
            if (w == null) return;
            w.asked = true;
            w.tries = Math.min(w.tries, 2);
            w.next = Math.max(w.next, t + AGAIN[2]);
            for (int n = b.get(); n > 0; n--) {
                int p = b.getShort() & 0xffff, at = p * PIECE;
                if (at < o.n) host.send(from, body(DATA, id, 2 + Math.min(PIECE, o.n - at)).putShort((short) p).put(o.b, at, Math.min(PIECE, o.n - at)).array());
            }
            return;
        }
    }
    private void piece(int from, int id, ByteBuffer b, long t) {
        In i = coming.get(key(from, id));
        if (i == null) return;
        int p = b.getShort() & 0xffff, at = p * PIECE;
        if (p >= i.pieces() || b.remaining() != Math.min(PIECE, i.size - at)) return;
        b.get(i.b, at, b.remaining());
        i.have.set(p);
        i.asked.clear(p);
        i.last = t;
        i.tries = 0;
        if (i.have.cardinality() == i.pieces()) whole(i); else if (i.asked.isEmpty() && host.quiet()) ask(i, t);
    }
    private void whole(In i) {
        long k = key(i.from, i.id);
        coming.remove(k);
        finished.add(k);
        if (finished.size() > 100) finished.remove(finished.iterator().next());
        host.send(i.from, body(DONE, i.id, 0).array());
        Replay r = new Replay(150);
        r.begin("");
        for (int at = 0; at + 2 < i.size; ) {
            int len = (i.b[at] & 0x7f) << 8 | i.b[at + 1] & 255;
            if (len == 0 || at + 2 + len > i.size) break;
            r.add(i.b, at + 2, len, (i.b[at] & 0x80) != 0, 640);
            at += 2 + len;
        }
        Missed m = new Missed(i.from, i.seconds, i.clock, i.onlyMe, r);
        inbox.add(m);
        inbox.sort((x, y) -> Integer.compare(x.clock, y.clock));
        if (inbox.size() > 10) { Missed old = inbox.get(0); for (Missed x : inbox) if (x.played) { old = x; break; } inbox.remove(old); }
        host.got(m);
    }
    private void done(int from, int id) {
        for (Iterator<Out> it = kept.iterator(); it.hasNext(); ) {
            Out o = it.next();
            if (o.id != id) continue;
            Wait w = o.to.remove(from);
            if (w != null && w.asked) host.delivered(from);
            if (o.to.isEmpty()) it.remove();
            return;
        }
    }

    /** Offers what is due and asks again for what got lost. @return ms until the next look, or -1 if nothing is waiting for time to pass */
    synchronized long tick(long t) {
        long next = Long.MAX_VALUE;
        boolean quiet = host.quiet();
        for (Iterator<Out> it = kept.iterator(); it.hasNext(); ) {
            Out o = it.next();
            if (t - o.at > KEEP_MS) { it.remove(); continue; }
            for (Map.Entry<Integer, Wait> e : o.to.entrySet()) {
                Wait w = e.getValue();
                if (!host.near(e.getKey())) { if (t - o.at < 180_000) next = Math.min(next, 30_000); continue; }      // later on, coming back is noticed
                if (w.next <= t && quiet) {
                    host.send(e.getKey(), body(OFFER, o.id, 15).putInt(o.n).putShort((short) o.first).putShort((short) o.last).putShort((short) o.count).putInt(o.clock).put((byte) (o.onlyOne ? 1 : 0)).array());
                    w.tries = Math.min(w.tries + 1, AGAIN.length - 1);
                    w.next = t + AGAIN[w.tries];
                }
                next = Math.min(next, Math.max(quiet ? 500 : 3_000, w.next - t));
            }
        }
        for (Iterator<In> it = coming.values().iterator(); it.hasNext(); ) {
            In i = it.next();
            if (t - i.last > KEEP_MS) { it.remove(); continue; }
            if (i.tries >= 6 || !host.near(i.from)) continue;                                   // their next offer starts it again
            if (t - i.last >= 2_500 && quiet) { i.tries++; ask(i, t); }
            next = Math.min(next, 2_600);
        }
        return next == Long.MAX_VALUE ? -1 : next;
    }

    // ---- hearing them

    /** The oldest one not heard yet, else the last one for another half hour, else null. */
    synchronized Missed next(long t) {
        for (Missed m : inbox) if (!m.played) return m;
        Missed last = null;
        for (Missed m : inbox) if (t - m.playedAt < 1_800_000 && (last == null || m.playedAt > last.playedAt)) last = m;
        return last;
    }
    synchronized int unheard() { int n = 0; for (Missed m : inbox) if (!m.played) n++; return n; }
    synchronized void played(Missed m, long t) { m.played = true; m.playedAt = t; }
    /** A live call or my own voice comes first. A missed call that was cut off stays unheard. */
    synchronized void stop() { if (now != null) now.sound.stop(); now = null; }
    synchronized void playing(Missed m) { stop(); now = m; }
}
