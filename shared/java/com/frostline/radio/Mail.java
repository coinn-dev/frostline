package com.frostline.radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.SystemClock;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/**
 * The internet, for friends Bluetooth can't reach. While somebody is missing it keeps one line open (Live): messages
 * arrive in moments and voice gets through. On a low battery it drops to a quick swap every five minutes (NetLink).
 * With everybody in range it only looks in every quarter of an hour, in case somebody started the day elsewhere.
 * Use from one thread, except say() and the questions about who is online.
 */
final class Mail implements Live.Host {
    static String server = "https://frostline-relay.3d-kids-ease.workers.dev";
    private static final long SWAP_MS = 5 * 60_000L, LOOK_MS = 15 * 60_000L, PING_MS = 4 * 60_000L, PLACE_MS = 60_000, FAR_MS = 10 * 60_000L;
    private static final int LOW_BATTERY = 20;

    private final Context ctx;
    private final Handler h;
    private final SharedPreferences prefs;
    private final Supplier<byte[]> whereIAm;       // a sealed SEEN note, or null
    private final Consumer<byte[]> arrived, now;   // kept messages, on my thread; voice and help, on the line's own
    private final IntPredicate near;               // in Bluetooth range?
    private final Runnable changed;
    private final DataSaver data;
    private final ConnectivityManager cm;
    private NetLink net;
    private int me, mode;
    private boolean open, swapping, urgent, watching;
    private long next, wait = SWAP_MS, lookAt, savedAt, farAt = -FAR_MS;
    // the open line
    private volatile Live live;                    // set as soon as we try
    private volatile boolean up, metered = true;
    private volatile Map<Integer, Boolean> online = new HashMap<>();
    private final ArrayDeque<byte[]> onTheWay = new ArrayDeque<>();
    private long tryAt, again = 5_000, pingAt, askedAt, sentAt, placeAt, upAt;

    Mail(Context c, Handler h, SharedPreferences p, Supplier<byte[]> whereIAm, Consumer<byte[]> arrived, Consumer<byte[]> now, IntPredicate near, Runnable changed) {
        ctx = c; this.h = h; prefs = p; this.whereIAm = whereIAm; this.arrived = arrived; this.now = now; this.near = near; this.changed = changed;
        data = new DataSaver(p.getLong("dataDay", 0), p.getLong("dataUsed", 0));
        cm = c.getSystemService(ConnectivityManager.class);
        lookAt = now() + 60_000;
    }

    /** groupKey null: no group code, so nothing may go out. */
    void group(byte[] groupKey, int myId) {
        drop();
        me = myId;
        net = null;
        if (groupKey == null) return;
        String whose = Integer.toHexString(java.util.Arrays.hashCode(groupKey));
        if (!whose.equals(prefs.getString("mailOf", ""))) prefs.edit().remove("mailAfter").apply();      // every group's mailbox counts from its own start
        prefs.edit().putString("mailOf", whose).apply();
        net = new NetLink(server, groupKey, myId, prefs.getInt("mailAfter", -1));
    }

    void stop() { open = urgent = false; drop(); watchNetwork(false); save(true); }

    /** apart: somebody can't be reached by Bluetooth. mode: the setting, 0 is off. urgent: a help call is on. */
    void tick(boolean apart, int mode, boolean urgent) {
        this.mode = mode;
        this.urgent = urgent;
        boolean was = open;
        open = (apart || urgent) && mode != DataSaver.OFF && net != null;
        if (net != null) net.setOpen(open);
        watchNetwork(open);
        if (open && !was) { next = Math.min(next, now() + 3_000); tryAt = 0; again = 5_000; }
        if (mode == DataSaver.OFF || net == null) { drop(); return; }
        line();
        if (up) hold(); else if (open ? now() >= next && live == null : now() >= lookAt) swap();
        save(false);
    }

    /** Somebody is out there that Bluetooth can't reach, so the line is worth keeping. */
    boolean someoneFar() { return now() - farAt < FAR_MS; }

    // ---- the line

    private boolean lowBattery() {
        BatteryManager b = ctx.getSystemService(BatteryManager.class);
        int pct = b == null ? 100 : b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return pct > 0 && pct < LOW_BATTERY && !b.isCharging();
    }

    private void line() {
        boolean want = open && (urgent || !lowBattery());
        if (!want) { if (live != null) drop(); return; }
        if (live != null) {
            if (voiceOk() != live.voice) { drop(); tryAt = 0; }        // the setting, the network or the limit changed
            else return;
        }
        if (now() < tryAt || !connected() || !urgent && !data.message(mode, metered, 10_000, clock())) return;
        tryAt = now() + again;
        again = Math.min(5 * 60_000L, again * 2);
        Live l = new Live(net.liveAddress(voiceOk()), voiceOk(), this);
        live = l;
        l.start();
        h.postDelayed(() -> { if (live == l && !up) { drop(); if (open) next = Math.min(next, now()); } }, 25_000);
    }

    private boolean voiceOk() { return data.voice(mode, metered, clock()); }

    private boolean connected() {
        NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false;
        metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        return true;
    }

    /** Looks after an open line. */
    private void hold() {
        Live l = live;
        if (l == null) return;
        for (int id : online.keySet()) if (!near.test(id)) farAt = now();
        long quiet = (System.nanoTime() - l.heardAt) / 1_000_000;
        if (!onTheWay.isEmpty() && now() - sentAt > 10_000 || askedAt != 0 && now() - askedAt > 12_000 && quiet > now() - askedAt) { broken(l); return; }
        if (quiet < 10_000) askedAt = 0;
        if (askedAt == 0 && quiet > PING_MS && now() - pingAt > PING_MS) {
            l.ping();
            pingAt = askedAt = now();
            h.postDelayed(() -> { if (live == l) hold(); }, 12_500);
        }
        if (!data.message(mode, metered, 0, clock()) && !urgent) { drop(); return; }
        boolean keep = now() >= next;
        if (!keep && (!l.voice || now() - placeAt < PLACE_MS - 2_000)) return;
        byte[] here = whereIAm.get();                                 // kept every five minutes, passing by every minute
        placeAt = now();
        if (keep) next = now() + SWAP_MS;
        if (here == null) return;
        if (keep) { net.send(here); flush(); } else l.position(here);
    }

    private void broken(Live l) { drop(); tryAt = 0; line(); }

    private void drop() {
        Live l = live;
        live = null;
        boolean was = up;
        up = false;
        askedAt = 0;
        onTheWay.clear();
        online = new HashMap<>();
        if (l != null) l.close();
        if (was) changed.run();
    }

    private void flush() {
        Live l = live;
        if (!up || l == null) return;
        for (byte[] f : net.waiting()) if (!onTheWay.contains(f)) {
            if (onTheWay.isEmpty()) sentAt = now();
            onTheWay.add(f);
            l.keep(f);
        }
        if (!onTheWay.isEmpty()) h.postDelayed(() -> { if (live == l) hold(); }, 10_500);
    }

    @Override public void open(Live l) {
        h.post(() -> { if (live != l) return; up = true; upAt = now(); pingAt = now(); placeAt = 0; next = now(); flush(); hold(); changed.run(); });
    }
    @Override public void kept(Live l, int n, byte[] p) {
        h.post(() -> {
            if (live != l || net == null) return;
            net.upTo(n);
            prefs.edit().putInt("mailAfter", net.after()).apply();
            if (p != null) arrived.accept(p);
        });
    }
    @Override public void stored(Live l, int n) {
        h.post(() -> {
            if (live != l || net == null) return;
            byte[] f = onTheWay.poll();
            if (f != null) net.kept(f);
            sentAt = now();
            net.upTo(n);
            prefs.edit().putInt("mailAfter", net.after()).apply();
        });
    }
    @Override public void now(byte[] p) { now.accept(p); }
    @Override public void people(Live l, int[] ids, boolean[] voice) {
        Map<Integer, Boolean> m = new HashMap<>();
        for (int i = 0; i < ids.length; i++) if (ids[i] != me) m.put(ids[i], voice[i]);
        h.post(() -> {
            if (live != l) return;
            online = m;
            for (int id : m.keySet()) if (!near.test(id)) farAt = now();
            changed.run();
        });
    }
    @Override public void bytes(int n) { data.used(n, metered, clock()); }
    @Override public void closed(Live l) {
        h.post(() -> {
            if (live != l) return;
            if (up && now() - upAt > 60_000) again = 5_000;           // it worked for a while: try again soon
            tryAt = now() + again;
            drop();
            next = Math.min(next, now() + 30_000);                    // no line for now: at least look in the mailbox
            h.postDelayed(this::line, again + 100);
        });
    }

    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        private Network last;
        @Override public void onAvailable(Network n) {
            boolean other = last != null && !n.equals(last);
            last = n;
            h.postDelayed(() -> { if (other && live != null) drop(); tryAt = 0; again = 5_000; if (open) line(); }, 1_500);
        }
        @Override public void onLost(Network n) { h.post(() -> { if (n.equals(last)) drop(); }); }
    };
    private void watchNetwork(boolean on) {
        if (on == watching) return;
        watching = on;
        try { if (on) cm.registerDefaultNetworkCallback(network); else cm.unregisterNetworkCallback(network); } catch (RuntimeException ignored) { }
    }

    // ---- voice and help calls. Any thread

    /** Friends online who Bluetooth can't reach and who want voice. */
    private int[] far(int from) {
        return online.entrySet().stream().filter(e -> e.getValue() && e.getKey() != from && !near.test(e.getKey())).mapToInt(Map.Entry::getKey).sorted().toArray();
    }

    boolean canTalk() { Live l = live; return up && l != null && l.voice && far(0).length > 0; }

    boolean online(int id) { return up && online.containsKey(id); }

    int farOnline() { int n = 0; if (up) for (int id : online.keySet()) if (!near.test(id)) n++; return n; }

    /**
     * A sealed piece of a call or a help call, mine or one passing through. It goes out only if somebody online is out of
     * Bluetooth range, and only from one of us: the speaker if they are online, else whoever of us online has the lowest number.
     */
    void say(byte[] p) {
        Live l = live;
        if (!up || l == null || p.length < 12 || (p[0] & SEALED) == 0) return;
        int from = (p[1] & 255) << 24 | (p[2] & 255) << 16 | (p[3] & 255) << 8 | p[4] & 255, type = p[0] & 31;
        boolean help = type == 7;
        if (!help && !l.voice) return;
        Map<Integer, Boolean> all = online;
        if (from != me) {
            if (all.containsKey(from)) return;
            for (Map.Entry<Integer, Boolean> e : all.entrySet()) if (e.getKey() < me && (help || e.getValue()) && near.test(e.getKey())) return;
        }
        if (help) { l.help(p); return; }
        int[] to = far(from);
        if (to.length > 0) l.voice(p, to);
    }
    private static final int SEALED = 32;          // Frostline's "encrypted" flag on the packet type

    // ---- the mailbox

    /** One sealed packet: type, then the rest. Kept only if it is needed. */
    void offer(byte[] packet) {
        if (net == null || !open) return;
        net.send(packet);
        if (!net.hasMail()) return;
        if (up) { flush(); return; }
        next = Math.min(next, now() + 1_500);
        h.postDelayed(this::due, 1_600);
    }
    private void due() { if (open && !up && now() >= next) swap(); }

    long usedToday() { return data.usedToday(clock()); }

    private void swap() {
        if (swapping || net == null || !connected()) return;
        boolean metered = this.metered;
        if (open) { byte[] here = whereIAm.get(); if (here != null) net.send(here); }
        int cost = net.cost();
        if (!data.message(mode, metered, cost, clock())) return;
        swapping = true;
        lookAt = now() + LOOK_MS;
        NetLink n = net;
        new Thread(() -> {
            List<byte[]> got = null;
            try { got = n.swap(); } catch (IOException | RuntimeException ignored) { }
            List<byte[]> in = got;
            h.post(() -> {
                swapping = false;
                int bytes = cost;
                if (in != null) for (byte[] f : in) bytes += f.length + 1;
                data.used(bytes, metered, clock());
                wait = in != null ? SWAP_MS : Math.min(30 * 60_000L, Math.max(60_000, wait == SWAP_MS ? 60_000 : wait * 2));
                next = now() + wait;
                if (in == null || n != net) return;
                prefs.edit().putInt("mailAfter", n.after()).apply();
                for (byte[] f : in) { from(f); arrived.accept(f); }
            });
        }, "mail").start();
    }
    /** Something recent in the mailbox from a friend who isn't near: they are out there. */
    private void from(byte[] p) {
        int id = (p[1] & 255) << 24 | (p[2] & 255) << 16 | (p[3] & 255) << 8 | p[4] & 255;
        if (id != me && !near.test(id)) farAt = now();
    }

    private void save(boolean must) {
        if (!must && now() - savedAt < 60_000) return;
        savedAt = now();
        long u = data.usedToday(clock());
        prefs.edit().putLong("dataDay", data.day()).putLong("dataUsed", u).apply();
    }
    private static long clock() { return System.currentTimeMillis(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
}
