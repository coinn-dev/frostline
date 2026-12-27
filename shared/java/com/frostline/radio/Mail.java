package com.frostline.radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.SystemClock;

import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The last resort: small, already encrypted messages through the internet, for friends Bluetooth can't reach.
 * Connects for a moment, swaps, and disconnects. Never voice. Use from one thread.
 */
final class Mail {
    static final String SERVER = "https://frostline-relay.3d-kids-ease.workers.dev";
    private static final long SWAP_MS = 5 * 60_000L, DAY_LIMIT = 1_000_000;

    private final Context ctx;
    private final Handler h;
    private final SharedPreferences prefs;
    private final Supplier<byte[]> whereIAm;       // a sealed SEEN note, or null
    private final Consumer<byte[]> arrived;
    private final DataSaver data = new DataSaver(DAY_LIMIT);
    private NetLink net;
    private boolean open, swapping;
    private long next, wait = SWAP_MS;

    Mail(Context c, Handler h, SharedPreferences p, Supplier<byte[]> whereIAm, Consumer<byte[]> arrived) {
        ctx = c; this.h = h; prefs = p; this.whereIAm = whereIAm; this.arrived = arrived;
    }

    /** groupKey null: no group code, so nothing may go out. */
    void group(byte[] groupKey, int myId) { net = groupKey == null ? null : new NetLink(SERVER, groupKey, myId, prefs.getInt("mailAfter", -1)); }

    void newGroup() { prefs.edit().remove("mailAfter").apply(); }

    /** apart: somebody can't be reached by Bluetooth. */
    void tick(boolean apart, boolean allowed) {
        boolean was = open;
        open = apart && allowed && net != null;
        if (net != null) net.setOpen(open);
        if (open && !was) next = Math.min(next, now() + 3_000);
        if (open && now() >= next) swap();
    }

    /** One sealed packet: type, then the rest. Kept only if it is needed. */
    void offer(byte[] packet) {
        if (net == null || !open) return;
        net.send(packet);
        if (!net.hasMail()) return;
        next = Math.min(next, now() + 1_500);
        h.postDelayed(this::due, 1_600);
    }
    private void due() { if (open && now() >= next) swap(); }

    long usedToday() { return data.usedToday(System.currentTimeMillis()); }

    private void swap() {
        if (swapping) return;
        ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
        NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (c == null || !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return;
        boolean metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        byte[] me = whereIAm.get();
        if (me != null) net.send(me);
        int cost = net.cost();
        if (!data.allow(DataSaver.Kind.QUICK, true, metered, DataSaver.Mode.SMALL_MESSAGES, cost, System.currentTimeMillis())) return;
        swapping = true;
        NetLink n = net;
        new Thread(() -> {
            List<byte[]> got = null;
            try { got = n.swap(); } catch (IOException | RuntimeException ignored) { }
            List<byte[]> in = got;
            h.post(() -> {
                swapping = false;
                int bytes = cost;
                if (in != null) for (byte[] f : in) bytes += f.length + 1;
                data.used(DataSaver.Kind.QUICK, bytes, metered, System.currentTimeMillis());
                wait = in != null ? SWAP_MS : Math.min(30 * 60_000L, Math.max(60_000, wait == SWAP_MS ? 60_000 : wait * 2));
                next = now() + wait;
                if (in == null || n != net) return;
                prefs.edit().putInt("mailAfter", n.after()).apply();
                for (byte[] f : in) arrived.accept(f);
            });
        }, "mail").start();
    }
    private static long now() { return SystemClock.elapsedRealtime(); }
}
