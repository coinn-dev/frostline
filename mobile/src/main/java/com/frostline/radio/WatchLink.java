package com.frostline.radio;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;

import java.util.List;
import java.util.function.Consumer;

/**
 * Is my watch there, is Frostline on it, and do the two trust each other? A phone and a watch app only see each other if
 * both are signed with the same key, so a watch that is there but silent says that something is wrong with the app on it.
 */
final class WatchLink {
    enum State { LOOKING, NO_WATCH, SILENT, READY }

    State state = State.LOOKING;
    String name = "", node = "";
    private final Context c;
    private boolean asked;

    WatchLink(Context c) { this.c = c.getApplicationContext(); }

    /** Main thread. changed is told only when something is different. */
    void look(Consumer<WatchLink> changed) {
        try {
            Wearable.getNodeClient(c).getConnectedNodes().addOnFailureListener(e -> set(State.NO_WATCH, null, changed)).addOnSuccessListener(ns -> {
                if (ns.isEmpty()) { set(State.NO_WATCH, null, changed); return; }
                Wearable.getCapabilityClient(c).getCapability("frostline_watch", CapabilityClient.FILTER_REACHABLE)
                        .addOnFailureListener(e -> set(State.SILENT, ns.get(0), changed))
                        .addOnSuccessListener(k -> { Node w = pick(ns, new java.util.ArrayList<>(k.getNodes())); set(judge(true, w != null, Store.sp(c).getString("watchVn", null)), w != null ? w : ns.get(0), changed); });
            });
        } catch (RuntimeException e) { set(State.NO_WATCH, null, changed); }        // a phone without Google's services
    }
    private static Node pick(List<Node> all, List<Node> with) { for (Node n : with) if (n.isNearby()) return n; return with.isEmpty() ? null : with.get(0); }

    /** Watches from before 4.23 don't announce themselves, but one that has told its version was fine. */
    static State judge(boolean watch, boolean announced, String version) {
        return !watch ? State.NO_WATCH : announced || version != null && AppUpdate.newer("4.23", version) ? State.READY : State.SILENT;
    }

    private void set(State s, Node n, Consumer<WatchLink> changed) {
        String called = n == null ? "" : n.getDisplayName(), id = n == null ? "" : n.getId();
        boolean other = s != state || !called.equals(name);
        state = s; name = called; node = id;
        if (s == State.READY && !asked && Store.sp(c).getString("watchVn", null) == null) { asked = true; send("/hello"); }      // a new phone app: the watch tells its version by itself
        if (other) changed.accept(this);
    }

    private void send(String what) { try { Wearable.getMessageClient(c).sendMessage(node, what, new byte[0]); } catch (RuntimeException ignored) { } }
    /** The watch buzzes, so that one can feel it works. */
    void buzz() { send("/buzz"); }

    String title() {
        switch (state) {
            case LOOKING: return "Looking for your watch";
            case NO_WATCH: return "No watch connected";
            case SILENT: return name + ": no answer";
            default: return name + " is connected";
        }
    }
    String help() {
        switch (state) {
            case LOOKING: return "One moment.";
            case NO_WATCH: return "Your watch has to be paired with this phone first, in the watch's own app. Turn Bluetooth on and keep the watch close. Frostline then finds it by itself. No watch? The phone works without one.";
            case SILENT: return "The watch is paired, but Frostline on it doesn't answer.\n1. Not on the watch yet? See New watch below.\n2. It is on there? Open it once.\n3. Still nothing? The watch app and this app come from different places. Remove Frostline from the watch and put it on again from the same place as this one.";
            default: return "";
        }
    }

    /** Opens the watch maker's app, where watches are paired. */
    static void openPairing(Activity a) {
        for (String p : new String[]{"com.samsung.android.app.watchmanager", "com.google.android.apps.wear.companion"}) {
            Intent i = a.getPackageManager().getLaunchIntentForPackage(p);
            if (i != null) { a.startActivity(i); return; }
        }
        String id = "details?id=com.samsung.android.app.watchmanager";
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://" + id))); }
        catch (android.content.ActivityNotFoundException e) { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/" + id))); }
    }
}
