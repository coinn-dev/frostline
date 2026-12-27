package com.frostline.radio;

import java.nio.ByteBuffer;
import java.util.*;

/** Sends, receives and relays Frostline packets across every link. Use from one thread. */
final class Core {
    interface Link { void send(byte[] packet, boolean voice); }
    interface Receiver { void packet(Link link, int type, int from, int to, int hops, byte[] data, byte[] raw); }

    final int me;
    private final Receiver receiver;
    private final List<Link> links = new ArrayList<>();
    private final LinkedHashMap<Long, Boolean> seen = new LinkedHashMap<Long, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) { return size() > 512; }
    };
    private byte[] key;
    private int number;
    boolean relay = true;
    Fresh fresh;                                             // null: take recordings for real

    Core(int me, byte[] key, Receiver r) { this.me = me; this.key = key; receiver = r; number = new Random().nextInt(65_536); }

    void setKey(byte[] k) { key = k; }
    byte[] key() { return key; }
    void add(Link l) { if (!links.contains(l)) links.add(l); }
    void remove(Link l) { links.remove(l); }

    /** Returns the packet, so it can also go to the internet mailbox. */
    byte[] send(int type, int to, byte[] data) {
        number = (number + 1) & 0xffff;
        byte[] p = Proto.packet(type, me, number, to, data, key);
        seen.put(id(me, number), true);
        boolean voice = type == Proto.VOICE || type == Proto.NOTE && VoicePack.isVoice(data, 0, data.length);
        for (Link l : new ArrayList<>(links)) l.send(p, voice);
        return p;
    }

    void received(Link from, byte[] p) {
        if (p.length < Proto.HEADER) return;
        int type = p[0] & 255 & ~Proto.LOCKED;
        if (type < 1 || type > 10) return;
        ByteBuffer b = ByteBuffer.wrap(p);
        int sender = b.getInt(1), n = b.getShort(5) & 0xffff, left = p[7] & 255, to = b.getInt(8);
        if (sender == me || sender == 0 || left < 1 || left > Proto.HOPS || seen.containsKey(id(sender, n))) return;
        byte[] data = Proto.open(p, key);     // checked before remembering, so a forged packet can't block a real one
        if (data == null) return;
        if (key != null && fresh != null && !fresh.ok(sender, type <= Proto.TALK_END || type == Proto.STOP_TALKING || type == Proto.NOTE && VoicePack.isVoice(data, 0, data.length), Proto.number(p))) return;
        seen.put(id(sender, n), true);
        if (relay && left > 1 && to != me) {
            byte[] copy = p.clone();
            copy[7] = (byte) (left - 1);
            boolean voice = type == Proto.VOICE || type == Proto.NOTE && VoicePack.isVoice(data, 0, data.length);
            for (Link l : new ArrayList<>(links)) if (l != from) l.send(copy, voice);
        }
        if (to == 0 || to == me) receiver.packet(from, type, sender, to, Proto.HOPS - left, data, p);
    }

    private static long id(int from, int n) { return (long) from << 16 | n; }
}
