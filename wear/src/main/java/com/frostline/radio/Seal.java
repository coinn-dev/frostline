package com.frostline.radio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The group code. Everything a watch sends is encrypted and signed with a key made from the code (AES-128-GCM), so
 * watches without it can neither listen nor talk. The channel byte that watches advertise is mixed with the code too,
 * so different groups on one channel don't even try to link. A short code can be guessed by someone determined with a
 * recording and a fast computer, so Code suggests a long one. Fresh stops recordings from being played back.
 */
final class Seal {
    static final int EXTRA = 20, FLAG = 0x20;                  // 8 bytes nonce + 12 bytes signature; FLAG marks a sealed packet type
    private final SecretKeySpec key;
    private final byte tag;

    private Seal(byte[] k) {
        key = new SecretKeySpec(k, 0, 16, "AES");
        tag = k[16];
    }

    /** Slow on purpose (a second or so on a watch): done once per code, then the result is kept. */
    static byte[] derive(String code) throws GeneralSecurityException {
        PBEKeySpec s = new PBEKeySpec(code.toCharArray(), "frostline group v1".getBytes(StandardCharsets.US_ASCII), 120_000, 160);
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(s).getEncoded();
    }

    static Seal of(byte[] derived) { return new Seal(derived); }

    /** What to advertise in place of the plain channel number: never equal to a real channel. */
    byte channel(int ch) { return (byte) (0x80 | ((tag * 31 + ch * 37) & 0x7F)); }

    private final ThreadLocal<Cipher> ciphers = new ThreadLocal<>();      // finding a cipher costs more than using it

    private Cipher cipher(int mode, int type, byte[] head, int len, long nonce, int origin) throws GeneralSecurityException {
        Cipher c = ciphers.get();
        if (c == null) ciphers.set(c = Cipher.getInstance("AES/GCM/NoPadding"));
        c.init(mode, key, new GCMParameterSpec(96, ByteBuffer.allocate(12).putInt(origin).putLong(nonce).array()));
        byte[] aad = new byte[len > 6 ? len : len + 1];
        aad[0] = (byte) type;
        for (int i = 0, k = 1; i < len; i++) if (i != 6) aad[k++] = head[i];     // byte 6 is the hop count: relays change it
        c.updateAAD(aad);
        return c;
    }

    /** head stays readable (relays need it) but is signed; the rest is encrypted. */
    byte[] close(int type, byte[] p, int head) throws GeneralSecurityException {
        long nonce = Fresh.number();                         // used once, and says when
        int origin = head >= 4 ? ByteBuffer.wrap(p).getInt() : 0;
        byte[] body = cipher(Cipher.ENCRYPT_MODE, type, p, head, nonce, origin).doFinal(p, head, p.length - head);
        return ByteBuffer.allocate(head + 8 + body.length).put(p, 0, head).putLong(nonce).put(body).array();
    }

    static long number(byte[] b, int head) { return ByteBuffer.wrap(b).getLong(head); }

    /** @return the plain packet, or null if it wasn't made with this code. */
    byte[] open(int type, byte[] b, int len, int head) {
        if (len < head + EXTRA) return null;
        ByteBuffer w = ByteBuffer.wrap(b, 0, len);
        int origin = head >= 4 ? w.getInt(0) : 0;
        try {
            byte[] body = cipher(Cipher.DECRYPT_MODE, type, b, head, w.getLong(head), origin).doFinal(b, head + 8, len - head - 8);
            return ByteBuffer.allocate(head + body.length).put(b, 0, head).put(body).array();
        } catch (GeneralSecurityException e) { return null; }
    }
}
