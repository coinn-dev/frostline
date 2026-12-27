package com.frostline.radio;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * One small message between watches. Send toBytes() as packet type 9: version 4.3 passes type 9 on
 * to other watches but ignores it, so old and new versions can share a group. 11 to 60 bytes.
 */
public final class Note {
    /** Bump only for changes old versions can't read. */
    public static final byte HELLO = 1, MEET = 2, MEET_CLEAR = 3, ARRIVED = 4, QUICK = 5, ACK = 6, VOICE = 7, SEEN = 8, DAY = 9;
    /** Flags in a HELLO, so a watch only uses what everyone listening understands. */
    public static final int CAN_OPUS = 1, CAN_LONG_RANGE = 2, RADIO_LEAVING = 4, ANSWER_ME = 8, CAN_SMALL = 16, NEED_SMALL = 32, BOOSTER = 64, CAN_CATCH_UP = 128;
    /** Quick messages are sent as a number, so each watch can show its own wording. */
    public static final String[] QUICK_TEXT = {"At the lift", "Wait for me", "Go ahead without me",
            "Going in for food", "Last run", "On my way", "Yes", "No"};

    private static final byte FORMAT = 1;
    private static final int MAX_NAME = 36;

    public final byte kind;
    public final int id;         // same id = same message, however many times it arrives
    public final int about;      // MEET_CLEAR, ARRIVED, ACK: the id it refers to. QUICK, MEET, SEEN: clock time, seconds
    public final int value;      // QUICK: index into QUICK_TEXT. HELLO: flags. DAY: runs, see DayBoard
    public final int ageSeconds; // how old it was when sent
    public final double lat, lon; // NaN if none
    public final String name;    // MEET: name of the place, may be empty

    public Note(byte kind, int id, int about, int value, int ageSeconds, double lat, double lon, String name) {
        this.kind = kind; this.id = id; this.about = about; this.value = value;
        this.ageSeconds = Math.max(0, Math.min(65_535, ageSeconds));
        this.lat = lat; this.lon = lon; this.name = name == null ? "" : name;
    }

    public static Note hello(int id, int flags) { return new Note(HELLO, id, 0, flags, 0, Double.NaN, Double.NaN, ""); }
    public static Note quick(int id, int which) { return new Note(QUICK, id, clock(), which, 0, Double.NaN, Double.NaN, ""); }
    public static Note meet(int id, double lat, double lon, String place) { return new Note(MEET, id, clock(), 0, 0, lat, lon, place); }
    public static Note about(byte kind, int id, int about) { return new Note(kind, id, about, 0, 0, Double.NaN, Double.NaN, ""); }

    /** Where I am, for friends reached only over the internet. */
    public static Note seen(int id, double lat, double lon, String name) { return new Note(SEEN, id, clock(), 0, 0, lat, lon, name); }
    static int clock() { return (int) (System.currentTimeMillis() / 1000); }

    /** The same message, sent again later. */
    public Note aged(int seconds) { return new Note(kind, id, about, value, seconds, lat, lon, name); }

    public byte[] toBytes() {
        byte[] n = cut(name);
        boolean place = !Double.isNaN(lat) && !Double.isNaN(lon);
        ByteBuffer b = ByteBuffer.allocate(14 + (place ? 8 : 0) + n.length);
        b.put(FORMAT).put(kind).putInt(id).putInt(about).put((byte) value).putShort((short) ageSeconds).put((byte) (place ? 1 : 0));
        if (place) b.putInt((int) Math.round(lat * 1e7)).putInt((int) Math.round(lon * 1e7)); // about 1 cm
        return b.put(n).array();
    }

    /** null if it isn't one of ours or is damaged. */
    public static Note fromBytes(byte[] a, int off, int len) {
        try {
            ByteBuffer b = ByteBuffer.wrap(a, off, len);
            if (b.get() != FORMAT) return null;
            byte kind = b.get();
            int id = b.getInt(), about = b.getInt(), value = b.get() & 255, age = b.getShort() & 65_535;
            double lat = Double.NaN, lon = Double.NaN;
            if (b.get() == 1) {
                lat = b.getInt() / 1e7; lon = b.getInt() / 1e7;
                if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            }
            if (kind < HELLO || kind == VOICE || kind > DAY || (kind == SEEN && Double.isNaN(lat)) || (kind == MEET && Double.isNaN(lat))) return null;
            if (kind == QUICK && value >= QUICK_TEXT.length) return null;
            byte[] n = new byte[Math.min(MAX_NAME, b.remaining())];
            b.get(n);
            return new Note(kind, id, about, value, age, lat, lon, new String(n, StandardCharsets.UTF_8).trim());
        } catch (BufferUnderflowException | IndexOutOfBoundsException e) {
            return null;
        }
    }

    private static byte[] cut(String s) { // never split a character: Japanese names use 3 bytes each
        byte[] all = s.getBytes(StandardCharsets.UTF_8);
        while (all.length > MAX_NAME) {
            s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
            all = s.getBytes(StandardCharsets.UTF_8);
        }
        return all;
    }
}
