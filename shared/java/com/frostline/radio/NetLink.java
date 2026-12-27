package com.frostline.radio;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;

/**
 * The group's mailbox on the internet. Collects small messages and swaps them in one short connection, for when
 * staying online costs too much battery. Only already-encrypted packets are accepted.
 */
public final class NetLink {
    private static final int HEADER = 12;
    private static final int MAX_FRAME = 200, MAX_BATCH = 16;
    private static final int ENCRYPTED = 32;    // Frostline's flag on the packet type
    private static final int OVERHEAD = 4_500;  // rough bytes for a new secure connection

    private final String address;
    private final int me;
    private final ArrayDeque<byte[]> queue = new ArrayDeque<>();
    private int after;
    private boolean open;

    /** after: load the saved value, or -1 the first time. groupKey: the key made from the group code. */
    public NetLink(String server, byte[] groupKey, int myId, int after) {
        me = myId; this.after = after;
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update("frostline mailbox v1".getBytes("US-ASCII"));
            StringBuilder s = new StringBuilder(server).append('/');
            for (byte b : d.digest(groupKey)) s.append(String.format("%02x", b));
            address = s.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }


    /** Set from Gateway.isMe() and FriendWatch: only while someone is out of range. */
    public synchronized void setOpen(boolean on) { open = on; if (!on) queue.clear(); }
    public synchronized boolean hasMail() { return !queue.isEmpty(); }
    public synchronized int after() { return after; }

    // ---- the live line (Live) carries the same messages, one at a time
    synchronized List<byte[]> waiting() { return new ArrayList<>(queue); }
    synchronized void kept(byte[] f) { queue.remove(f); }
    synchronized void upTo(int n) { after = Math.max(after, n); }
    String liveAddress(boolean voice) { return address.replaceFirst("^http", "ws") + "/live/" + Integer.toHexString(me) + "/" + after() + "/" + (voice ? 1 : 0); }

    public synchronized void send(byte[] f) {
        if (!open || f.length > MAX_FRAME || (f[0] & ENCRYPTED) == 0 || (f[0] & ~ENCRYPTED) <= 3) return; // never voice, never readable
        byte[] copy = f.clone();
        copy[7] = 1; // hops change on the way; levelled so the mailbox can spot repeats
        for (byte[] q : queue) if (Arrays.equals(q, copy)) return;
        queue.add(copy);
        if (queue.size() > MAX_BATCH) queue.removeFirst();
    }

    /** What the next swap will roughly cost. Ask DataSaver first. */
    public synchronized int cost() { int n = OVERHEAD; for (byte[] f : queue) n += f.length + 1; return n; }

    /**
     * Blocking; call off the main thread. Treat each returned frame like one that arrived over Bluetooth.
     * On failure nothing is lost: the messages stay queued.
     */
    public List<byte[]> swap() throws IOException {
        List<byte[]> sent;
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        synchronized (this) {
            sent = new ArrayList<>(queue);
            body.write(ByteBuffer.allocate(8).putInt(me).putInt(after).array());
        }
        for (byte[] f : sent) { body.write(f.length); body.write(f); }
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(8_000); c.setReadTimeout(8_000);
            c.setRequestMethod("POST"); c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.size());
            try (OutputStream o = c.getOutputStream()) { body.writeTo(o); }
            if (c.getResponseCode() != 200) throw new IOException("Relay said " + c.getResponseCode());
            List<byte[]> in = new ArrayList<>();
            int last;
            try (DataInputStream d = new DataInputStream(new BufferedInputStream(c.getInputStream()))) {
                last = d.readInt();
                for (int n; in.size() < 400 && (n = d.read()) > 0; ) {
                    byte[] f = new byte[n];
                    d.readFully(f);
                    if (n >= HEADER) { f[7] = (byte) 3; in.add(f); } // a few hops to reach friends beside me
                }
            }
            synchronized (this) { after = last; queue.removeAll(sent); }
            return in;
        } finally { c.disconnect(); }
    }
}
