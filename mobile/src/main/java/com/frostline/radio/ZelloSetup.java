package com.frostline.radio;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The bridge's Zello login. The private key and password are encrypted with a key that never leaves this phone's
 * secure storage. The watch gets a pass signed here that lasts 30 days, never the private key itself.
 */
final class ZelloSetup {
    private static final String ALIAS = "frostline-zello";
    static final long LIFE_S = 30 * 86400L;

    private ZelloSetup() { }

    static boolean ready(Context c) { return !Store.sp(c).getString("zKey", "").isEmpty(); }

    static void save(Context c, String channel, String user, String pass, String issuer, String pem) throws GeneralSecurityException {
        if (pem == null) pem = open(Store.sp(c).getString("zKey", ""));       // left empty: keep the saved one
        if (pass.isEmpty()) pass = open(Store.sp(c).getString("zPass", ""));
        key(pem);                                                            // throws if it isn't a usable key
        Store.sp(c).edit().putString("zChannel", channel).putString("zUser", user).putString("zIssuer", issuer)
                .putString("zPass", lock(pass)).putString("zKey", lock(pem)).apply();
        push(c);
    }

    /** A login to try out: {password, 30 day pass}. Empty boxes mean the saved ones. */
    static String[] trial(Context c, String pass, String issuer, String pem) throws GeneralSecurityException {
        if (pem == null) pem = open(Store.sp(c).getString("zKey", ""));
        if (pass.isEmpty()) pass = open(Store.sp(c).getString("zPass", ""));
        return new String[]{pass, token(issuer, key(pem), System.currentTimeMillis() / 1000 + LIFE_S)};
    }

    static void forget(Context c) {
        Store.sp(c).edit().remove("zChannel").remove("zUser").remove("zIssuer").remove("zPass").remove("zKey").remove("zState").apply();
        send(c, "", "", "", "", 0);
    }

    /** Makes a fresh pass and sends the login to the watch. */
    static void push(Context c) throws GeneralSecurityException {
        if (!ready(c)) return;
        long exp = System.currentTimeMillis() / 1000 + LIFE_S;
        String t = token(Store.sp(c).getString("zIssuer", ""), key(open(Store.sp(c).getString("zKey", ""))), exp);
        send(c, Store.sp(c).getString("zChannel", ""), Store.sp(c).getString("zUser", ""), open(Store.sp(c).getString("zPass", "")), t, exp);
    }

    private static void send(Context c, String channel, String user, String pass, String token, long exp) {
        PutDataMapRequest r = PutDataMapRequest.create("/zello");
        r.getDataMap().putString("channel", channel);
        r.getDataMap().putString("user", user);
        r.getDataMap().putString("pass", pass);
        r.getDataMap().putString("token", token);
        r.getDataMap().putLong("exp", exp);
        r.getDataMap().putLong("ts", System.currentTimeMillis());
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    /** Accepts the key as Zello shows it, with or without the BEGIN and END lines. */
    static PrivateKey key(String pem) throws GeneralSecurityException {
        String p = pem;
        int a = p.indexOf("-----BEGIN PRIVATE KEY-----"), b = p.indexOf("-----END PRIVATE KEY-----");
        if (a >= 0 && b > a) p = p.substring(a + 27, b);
        p = p.replaceAll("\\s", "");
        if (p.length() < 200 || !p.matches("[A-Za-z0-9+/=]+")) throw new GeneralSecurityException("not a private key");
        byte[] der;
        try { der = Base64.decode(p, Base64.DEFAULT); } catch (IllegalArgumentException e) { throw new GeneralSecurityException(e); }
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    /** A JSON web token with the two claims Zello reads: who issued it and when it ends. */
    static String token(String issuer, PrivateKey k, long exp) throws GeneralSecurityException {
        String body = b64("{\"typ\":\"JWT\",\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + b64(("{\"iss\":" + org.json.JSONObject.quote(issuer) + ",\"exp\":" + exp + "}").getBytes(StandardCharsets.UTF_8));
        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(k);
        s.update(body.getBytes(StandardCharsets.US_ASCII));
        return body + "." + b64(s.sign());
    }

    private static String b64(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); }

    // ------------------------------------------------------------ storage

    private static SecretKey vault() throws GeneralSecurityException {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
            if (k != null) return k;
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            return g.generateKey();
        } catch (java.io.IOException e) { throw new GeneralSecurityException(e); }
    }

    private static String lock(String s) throws GeneralSecurityException {
        Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
        x.init(Cipher.ENCRYPT_MODE, vault());
        return Base64.encodeToString(x.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(x.doFinal(s.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    private static String open(String s) throws GeneralSecurityException {
        String[] p = s.split(":");
        if (p.length != 2) throw new GeneralSecurityException("nothing saved");
        Cipher x = Cipher.getInstance("AES/GCM/NoPadding");
        x.init(Cipher.DECRYPT_MODE, vault(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
        return new String(x.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }
}
