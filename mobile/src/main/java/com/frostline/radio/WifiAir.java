package com.frostline.radio;

import android.annotation.SuppressLint;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.wifi.aware.*;
import android.os.Build;
import android.os.Handler;
import java.util.*;

/** Mesh over Wi-Fi Aware: phones talk directly, with no hotspot and no internet. */
@SuppressLint("MissingPermission")
final class WifiAir {
    interface Heard { void frame(byte[] frame); }
    private static final String SERVICE = "frostline-radio";

    private final Context ctx;
    private final Handler h;
    private final Heard heard;
    private final WifiAwareManager manager;
    private final Map<PeerHandle, Integer> peers = new HashMap<>();      // to how many failures in a row
    private final Map<Integer, PeerHandle> inFlight = new HashMap<>();
    private WifiAwareSession session;
    private PublishDiscoverySession publish;
    private SubscribeDiscoverySession subscribe;
    private boolean running, attaching;
    private int number, max = 255;
    String problem = "";

    WifiAir(Context c, Handler h, Heard heard) {
        ctx = c; this.h = h; this.heard = heard;
        manager = supported(c) ? c.getSystemService(WifiAwareManager.class) : null;
    }

    static boolean supported(Context c) { return c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE); }


    void start() {
        if (manager == null) return;
        running = true;
        IntentFilter f = new IntentFilter(WifiAwareManager.ACTION_WIFI_AWARE_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(changed, f, null, h, Context.RECEIVER_EXPORTED);
        else ctx.registerReceiver(changed, f, null, h);
        attach();
    }

    void stop() {
        if (!running) return;
        running = false;
        try { ctx.unregisterReceiver(changed); } catch (RuntimeException ignored) { }
        h.removeCallbacks(retry);
        drop();
    }

    private final BroadcastReceiver changed = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { drop(); attach(); }
    };
    private final Runnable retry = this::attach;

    private void again() { attaching = false; drop(); if (running) { h.removeCallbacks(retry); h.postDelayed(retry, 15_000); } }

    private void drop() {
        peers.clear(); inFlight.clear();
        if (publish != null) publish.close();
        if (subscribe != null) subscribe.close();
        if (session != null) session.close();
        publish = null; subscribe = null; session = null;
    }

    private void attach() {
        if (!running || attaching || session != null) return;
        if (!manager.isAvailable()) { problem = "Turn Wi-Fi and Location on"; return; }
        problem = ""; attaching = true;
        manager.attach(new AttachCallback() {
            @Override public void onAttached(WifiAwareSession s) {
                attaching = false;
                if (!running) { s.close(); return; }
                session = s;
                if (manager.getCharacteristics() != null) max = manager.getCharacteristics().getMaxServiceSpecificInfoLength();
                try {
                    s.publish(new PublishConfig.Builder().setServiceName(SERVICE).build(), session(true), h);
                    s.subscribe(new SubscribeConfig.Builder().setServiceName(SERVICE).build(), session(false), h);
                } catch (RuntimeException e) { problem = "Wi-Fi: " + e.getMessage(); again(); }
            }
            @Override public void onAttachFailed() { problem = "Wi-Fi link busy, retrying"; again(); }
        }, h);
    }

    private DiscoverySessionCallback session(boolean publisher) {
        return new DiscoverySessionCallback() {
            @Override public void onPublishStarted(PublishDiscoverySession s) { if (running) publish = s; else s.close(); }
            @Override public void onSubscribeStarted(SubscribeDiscoverySession s) { if (running) subscribe = s; else s.close(); }
            @Override public void onSessionConfigFailed() { problem = "Wi-Fi link failed, retrying"; again(); }
            @Override public void onServiceDiscovered(PeerHandle p, byte[] info, List<byte[]> filter) { peers.put(p, 0); }
            @Override public void onServiceLost(PeerHandle p, int why) { peers.remove(p); }
            @Override public void onMessageReceived(PeerHandle p, byte[] f) { if (running) heard.frame(f); }
            @Override public void onMessageSendSucceeded(int id) {
                PeerHandle p = inFlight.remove(id);
                if (p != null && peers.containsKey(p)) peers.put(p, 0);
            }
            @Override public void onMessageSendFailed(int id) {
                PeerHandle p = inFlight.remove(id);
                Integer bad = p == null ? null : peers.get(p);
                if (bad == null) return;
                // Keep trying a friend for a while: they may ride back into range. Android 12+ also tells us when they are gone.
                if (bad >= 60) peers.remove(p); else peers.put(p, bad + 1);
            }
        };
    }

    /** Somebody answers, or did a moment ago. */
    boolean lively() { return running && !peers.isEmpty(); }

    void send(byte[] f) {
        if (f.length > max) return;
        byte[] copy = f.clone();
        h.post(() -> {
            if (subscribe == null) return;
            for (PeerHandle p : new ArrayList<>(peers.keySet())) {
                if (inFlight.size() > 40) inFlight.clear();
                int id = number++ & 0xffff;
                inFlight.put(id, p);
                try { subscribe.sendMessage(p, id, copy); } catch (RuntimeException e) { inFlight.remove(id); }
            }
        });
    }
}
