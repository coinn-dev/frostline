package com.frostline.radio;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Joins the Bluetooth group to a Zello channel. To the mesh it looks like extra riders: each Zello friend gets an id of
 * their own (always negative, so their voice is never sent back to Zello). Private calls between Galaxy riders are
 * never passed on; a private call to a Zello friend goes to that person only.
 * If several watches in one group can bridge, the one with the lowest id that is online does it and the rest stand by.
 */
final class Bridge implements ZelloLink.Host {
    private static final long BEAT_MS = 20_000, STANDBY_MS = 55_000, PRIVATE_MS = 60_000;

    private final RadioService radio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer, String> users = new HashMap<>();              // rider id -> Zello user name
    private final Map<Integer, long[]> privateFrom = new HashMap<>();        // Zello rider id -> {who called them, when}
    private volatile ZelloLink link;
    private volatile boolean want;
    private volatile long standbyUntil;
    private volatile String detail = "";
    // voice going out to Zello
    private int cur, curSeq;
    private long curAt;
    private final Adpcm dec = new Adpcm();
    private final short[] pcm = new short[1024];
    // voice coming in from Zello
    private volatile int inId, inTarget;
    private Adpcm enc = new Adpcm();
    private final byte[] adpcm = new byte[Adpcm.HEADER + 80];

    Bridge(RadioService r) {
        radio = r;
        for (Map.Entry<String, ?> e : Prefs.sp(r).getAll().entrySet())
            if (e.getKey().startsWith("zu_")) users.put(id(String.valueOf(e.getValue())), String.valueOf(e.getValue()));
    }

    static boolean isZello(int id) { return id < 0; }

    static int id(String user) { return user.toLowerCase(Locale.ROOT).hashCode() | 0x80000000; }

    static boolean configured(android.content.Context c) { return !Prefs.sp(c).getString("zToken", "").isEmpty(); }

    /** Reads the settings again: on, off, or a new login. Main thread. */
    void apply(boolean running) {
        main.removeCallbacks(beat);
        drop();
        want = running && Prefs.get(radio, Prefs.ZELLO) == 1 && configured(radio);
        detail = "";
        if (want) beat.run(); else tell();
    }

    boolean wanted() { return want; }

    boolean online() { ZelloLink l = link; return l != null && l.state() == ZelloLink.ONLINE; }

    boolean locations() { ZelloLink l = link; return online() && l.locations; }

    String describe() {
        if (Prefs.get(radio, Prefs.ZELLO) != 1) return "Off";
        ZelloLink l = link;
        if (l == null) return standing() ? "Standby, another watch is on" : detail.isEmpty() ? "Starting" : detail;
        if (l.state() == ZelloLink.ONLINE) return "Online, " + l.people() + (l.people() == 1 ? " person" : " people");
        return detail.isEmpty() ? "Connecting" : detail;
    }

    private boolean standing() { return SystemClock.elapsedRealtime() < standbyUntil; }

    private final Runnable beat = new Runnable() {
        @Override public void run() {
            if (!want) return;
            radio.bridgeBeacon(online());
            if (standing()) {
                if (link != null) { drop(); tell(); }
            } else if (link == null) {
                SharedPreferences sp = Prefs.sp(radio);
                long exp = sp.getLong("zExp", 0), now = System.currentTimeMillis() / 1000;
                if (exp - now < 10 * 86400L) PhoneLink.askZello(radio);       // the phone makes a fresh pass, well ahead
                if (exp <= now) detail = "Open Frostline on your phone";
                else {
                    ZelloLink l = new ZelloLink(ZelloLink.URL, sp.getString("zChannel", ""), sp.getString("zUser", ""),
                            sp.getString("zPass", ""), sp.getString("zToken", ""), new OpusCodec(), Bridge.this);
                    link = l;
                    l.start();
                }
                tell();
            }
            main.postDelayed(this, BEAT_MS);
        }
    };

    private void drop() {
        ZelloLink l = link;
        link = null;
        if (l != null) l.stop();
        zEnd();
        synchronized (this) { cur = 0; }
    }

    private void tell() {
        main.post(() -> { radio.bridgeChanged(); PhoneLink.reportZello(radio, describe()); });
    }

    /** Another bridge in the group. The lowest id that is actually online carries on. */
    void heard(int origin, boolean theirsOnline) {
        if (!want || !theirsOnline || origin > radio.id()) return;
        boolean fresh = !standing();
        standbyUntil = SystemClock.elapsedRealtime() + STANDBY_MS;
        if (fresh) main.post(() -> { main.removeCallbacks(beat); beat.run(); });
    }

    // ------------------------------------------------------------ Bluetooth to Zello

    /** Every packet the mesh carries, ours included. */
    synchronized void mesh(int type, int origin, int s, int target, byte[] b, int off, int len) {
        ZelloLink l = link;
        if (l == null || origin <= 0 || target > 0 || !online()) return;      // target > 0: private between Galaxy riders
        long now = SystemClock.elapsedRealtime();
        if (type == RadioService.T_START) {
            if (cur != 0 && now - curAt < 3000) return;
            String only = null;
            if (target < 0) {
                only = users.get(target);
                if (only == null) return;
                privateFrom.put(target, new long[]{origin, now});
            }
            cur = origin;
            curSeq = s;
            curAt = now;
            l.voiceStart(only);
        } else if (origin == cur && type == RadioService.T_AUDIO) {
            if ((short) (s - curSeq) <= 0) return;
            curSeq = s;
            curAt = now;
            int n = dec.decodeFrame(b, off, len, pcm);
            for (int i = 0; i < n; i += 160) l.voice(java.util.Arrays.copyOfRange(pcm, i, Math.min(n, i + 160)), Math.min(160, n - i));
        } else if (origin == cur && type == RadioService.T_END) {
            cur = 0;
            l.voiceEnd();
        }
    }

    void sendText(String t) { ZelloLink l = link; if (l != null) l.sendText(t); }

    void sendLocation(android.location.Location p) {
        ZelloLink l = link;
        if (l != null) l.sendLocation(p.getLatitude(), p.getLongitude(), p.hasAccuracy() ? p.getAccuracy() : 20, Prefs.myName(radio) + " (Frostline)");
    }

    // ------------------------------------------------------------ Zello to Bluetooth

    @Override public void zState(int state, int people, String d) {
        detail = d == null ? "" : d;
        tell();
        if (state == ZelloLink.ONLINE) radio.bridgeBeacon(true);
    }

    private synchronized int rider(String user) {
        int id = id(user);
        if (users.put(id, user) == null) Prefs.sp(radio).edit().putString("zu_" + id, user).apply();
        return id;
    }

    private static byte[] label(String name) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        return n.length <= 40 ? n : java.util.Arrays.copyOf(n, 40);
    }

    @Override public boolean zStart(String user, String name, boolean toMe) {
        if (radio.busy()) return false;
        int id = rider(user), target = 0;
        if (toMe) {                                                          // an answer goes to whoever called them, else only to me
            long[] p;
            synchronized (this) { p = privateFrom.get(id); }
            target = p != null && SystemClock.elapsedRealtime() - p[1] < PRIVATE_MS ? (int) p[0] : radio.id();
        }
        enc = new Adpcm();
        inTarget = target;
        inId = id;
        byte[] n = label(name);
        radio.inject(RadioService.T_START, id, ByteBuffer.allocate(2 + n.length).put((byte) (id & 7)).put((byte) 0).put(n).array(), 2 + n.length, target);
        return true;
    }

    @Override public void zVoice(short[] s, int n) {
        int id = inId;
        if (id != 0) radio.inject(RadioService.T_AUDIO, id, adpcm, enc.encodeFrame(s, n, adpcm), inTarget);
    }

    @Override public void zEnd() {
        int id = inId;
        inId = 0;
        if (id != 0) radio.inject(RadioService.T_END, id, new byte[0], 0, inTarget);
    }

    @Override public void zLocation(String user, String name, double lat, double lon) {
        if (user.isEmpty()) return;
        int id = rider(user);
        byte[] n = label(name);
        byte[] b = ByteBuffer.allocate(13 + n.length).putFloat((float) lat).putFloat((float) lon).putShort((short) 0)
                .put((byte) 0).put((byte) (id & 7)).put((byte) 0).put(n).array();
        radio.inject(RadioService.T_POS, id, b, b.length, 0);
    }
}
