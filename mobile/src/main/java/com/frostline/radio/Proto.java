package com.frostline.radio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.*;

/**
 * The language Frostline 4.3 watches speak. Packet: type(1) then from(4) number(2) hops left(1) to(4) data.
 * With a group code, bit 32 is set on the type and data becomes nonce(8) + AES-GCM text.
 * On a Bluetooth link a 2-byte length follows the type.
 */
final class Proto {
    static final UUID SERVICE = UUID.fromString("f0571e00-7a1d-4c55-9a6b-f2057d10c0de");
    static final int TALK = 1, VOICE = 2, TALK_END = 3, POSITION = 4, ASK_POSITION = 5, HELP = 7, STOP_TALKING = 10, NOTE = 9, INTRO = 16;
    static final int HEADER = 12, HOPS = 8, LOCKED = 32;

    private Proto() {}

    /** The group's key from its code. Slow on purpose: call off the main thread. */
    static byte[] groupKey(String code) throws GeneralSecurityException {
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(
                new PBEKeySpec(code.toCharArray(), "frostline group v1".getBytes(StandardCharsets.US_ASCII), 120_000, 160)).getEncoded();
    }

    static byte channelByte(int channel, byte[] key) {
        return (byte) (key == null ? channel : ((channel * 37 + key[16] * 31) & 127) | 128);
    }

    static byte[] packet(int type, int from, int number, int to, byte[] data, byte[] key) {
        byte[] head = ByteBuffer.allocate(11).putInt(from).putShort((short) number).put((byte) HOPS).putInt(to).array();
        return seal(type, head, data, key);
    }
    static byte[] intro(int id, int colour, int sport, String name, byte[] key) {
        byte[] n = cut(name, 48);
        return seal(INTRO, new byte[0], ByteBuffer.allocate(9 + n.length).putInt(id).putInt(colour).put((byte) sport).put(n).array(), key);
    }

    private static byte[] seal(int type, byte[] head, byte[] data, byte[] key) {
        if (key == null) return ByteBuffer.allocate(1 + head.length + data.length).put((byte) type).put(head).put(data).array();
        try {
            long nonce = Fresh.number();                     // used once, and says when
            byte[] text = cipher(Cipher.ENCRYPT_MODE, type, head, nonce, key).doFinal(data);
            return ByteBuffer.allocate(9 + head.length + text.length).put((byte) (type | LOCKED)).put(head).putLong(nonce).put(text).array();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    static long number(byte[] p) { return ByteBuffer.wrap(p).getLong((p[0] & 255 & ~LOCKED) == INTRO ? 1 : HEADER); }

    /** The data inside, or null if it isn't for this group or was changed. */
    static byte[] open(byte[] p, byte[] key) {
        int type = p[0] & 255 & ~LOCKED, head = type == INTRO ? 0 : 11;
        boolean locked = (p[0] & LOCKED) != 0;
        if (locked != (key != null) || p.length < 1 + head) return null;
        if (!locked) return java.util.Arrays.copyOfRange(p, 1 + head, p.length);
        if (p.length < 1 + head + 8 + 12) return null; // the security tag is 12 bytes
        try {
            byte[] h = java.util.Arrays.copyOfRange(p, 1, 1 + head);
            long nonce = ByteBuffer.wrap(p).getLong(1 + head);
            return cipher(Cipher.DECRYPT_MODE, type, h, nonce, key).doFinal(p, 9 + head, p.length - 9 - head);
        } catch (GeneralSecurityException e) { return null; }
    }

    private static Cipher cipher(int mode, int type, byte[] head, long nonce, byte[] key) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        int from = head.length >= 4 ? ByteBuffer.wrap(head).getInt() : 0;
        c.init(mode, new SecretKeySpec(key, 0, 16, "AES"), new GCMParameterSpec(96, ByteBuffer.allocate(12).putInt(from).putLong(nonce).array()));
        byte[] also = new byte[head.length > 6 ? head.length : head.length + 1]; // hops left (byte 6) changes on the way, so it isn't covered
        also[0] = (byte) type;
        for (int i = 0, k = 1; i < head.length; i++) if (i != 6) also[k++] = head[i];
        c.updateAAD(also);
        return c;
    }

    static byte[] cut(String s, int max) {
        while (s.getBytes(StandardCharsets.UTF_8).length > max) s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s.getBytes(StandardCharsets.UTF_8);
    }
    static String text(byte[] d, int off) {
        return off >= d.length ? "" : new String(d, off, d.length - off, StandardCharsets.UTF_8).replaceAll("\\p{Cntrl}", "").trim();
    }
}
