package com.frostline.radio;

import android.content.Context;

import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Talks to the Frostline phone app: sends ride files (for Slopes) and syncs the rider profile. */
final class PhoneLink {
    private PhoneLink() { }

    static void sendRide(Context c, File gpx) {
        try {
            byte[] b = Files.readAllBytes(gpx.toPath());
            PutDataMapRequest r = PutDataMapRequest.create("/ride/" + gpx.getName());
            r.getDataMap().putAsset("gpx", Asset.createFromBytes(b));
            r.getDataMap().putString("file", gpx.getName());
            r.getDataMap().putLong("ts", System.currentTimeMillis());
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (IOException | RuntimeException ignored) { }
    }

    static void pushProfile(Context c) {
        try {
            long ts = System.currentTimeMillis();
            Prefs.sp(c).edit().putLong(Prefs.PROFILE_TS, ts).apply();
            PutDataMapRequest r = PutDataMapRequest.create("/profile");
            DataMap m = r.getDataMap();
            m.putString("name", Prefs.myName(c));
            m.putInt("color", Prefs.myColorIdx(c));
            m.putInt("sport", Prefs.mySport(c));
            m.putInt("ch", Prefs.get(c, Prefs.CH));
            m.putLong("ts", ts);
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }
    }

    /** Applies a profile edited on the phone, if it is newer than ours. */
    static boolean applyProfile(Context c, DataMap m) {
        long ts = m.getLong("ts");
        if (ts <= Prefs.sp(c).getLong(Prefs.PROFILE_TS, 0)) return false;
        String name = m.getString("name", "").trim();
        if (name.isEmpty()) return false;
        Prefs.saveProfile(c, name, m.getInt("color"), m.getInt("sport"), ts);
        faces(c);
        return true;
    }

    // ------------------------------------------------------------ colours

    static void pushLook(Context c) {
        try {
            long ts = System.currentTimeMillis();
            Prefs.sp(c).edit().putLong("lookTs", ts).apply();
            PutDataMapRequest r = PutDataMapRequest.create("/look");
            r.getDataMap().putInt("ground", Prefs.get(c, Prefs.GROUND));
            r.getDataMap().putInt("accent", Prefs.get(c, Prefs.ACCENT));
            r.getDataMap().putLong("ts", ts);
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }
    }

    static void applyLook(Context c, DataMap m) {
        long ts = m.getLong("ts");
        if (ts <= Prefs.sp(c).getLong("lookTs", 0)) return;
        Prefs.sp(c).edit().putInt(Prefs.GROUND, m.getInt("ground")).putInt(Prefs.ACCENT, m.getInt("accent"))
                .putLong("lookTs", ts).apply();
        faces(c);
    }
    private static void faces(Context c) { new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> Faces.refresh(c)); }

    // ------------------------------------------------------------ resort maps

    /** Stores one map sent by the phone and makes it the active one. Blocking. */
    static synchronized boolean savePack(Context c, DataMap m) {
        Asset a = m.getAsset("pack");
        if (a == null) return false;
        String name = m.getString("file", "resort.flp").replaceAll("[^a-zA-Z0-9._-]", "_");
        long ts = m.getLong("ts");
        File dir = PisteData.packDir(c), f = new File(dir, name), part = new File(dir, name + ".part");
        if (f.exists() && Prefs.sp(c).getLong("packTs_" + name, 0) >= ts) return false;      // already have it
        if (!dir.exists() && !dir.mkdirs()) return false;
        try (java.io.InputStream in = com.google.android.gms.tasks.Tasks.await(
                Wearable.getDataClient(c).getFdForAsset(a), 60, java.util.concurrent.TimeUnit.SECONDS).getInputStream();
             java.io.OutputStream out = new java.io.FileOutputStream(part)) {
            byte[] buf = new byte[16384];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
        } catch (Exception e) {
            part.delete();
            return false;
        }
        if (!part.renameTo(f) || !PisteData.loadPack(c, f)) { f.delete(); return false; }
        Prefs.sp(c).edit().putLong("packTs_" + name, ts).apply();
        reportPacks(c);
        return true;
    }

    /**
     * Collects maps the phone has sent that never reached {@link PhoneListener}: the watch was off, the app was
     * installed later, or the system had stopped it. Runs whenever the map opens. Blocking.
     */
    static int syncPacks(Context c) {
        int got = 0;
        try {
            com.google.android.gms.wearable.DataItemBuffer b = com.google.android.gms.tasks.Tasks.await(
                    Wearable.getDataClient(c).getDataItems(android.net.Uri.parse("wear://*/mappack"),
                            com.google.android.gms.wearable.DataClient.FILTER_PREFIX), 10, java.util.concurrent.TimeUnit.SECONDS);
            try {
                for (com.google.android.gms.wearable.DataItem i : b)
                    if (savePack(c, com.google.android.gms.wearable.DataMapItem.fromDataItem(i).getDataMap())) got++;
            } finally {
                b.release();
            }
            reportPacks(c);
        } catch (Exception ignored) { }
        return got;
    }

    /** Tells the phone which maps are really here, so it can say "On watch" and mean it. */
    static void reportPacks(Context c) {
        try {
            java.util.ArrayList<String> l = new java.util.ArrayList<>();
            for (File f : PisteData.sent(c)) l.add(f.getName() + "@" + Prefs.sp(c).getLong("packTs_" + f.getName(), 0));
            java.util.Collections.sort(l);
            PutDataMapRequest r = PutDataMapRequest.create("/packs");
            r.getDataMap().putStringArrayList("files", l);
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------ group code

    /** The code set on the phone, so nobody has to type 16 digits on a watch. Blocking: making the key is slow on purpose. */
    static void saveCode(Context c, DataMap m) {
        long ts = m.getLong("ts");
        String code = m.getString("code", "");
        try { Wearable.getDataClient(c).deleteDataItems(android.net.Uri.parse("wear://*/code")); } catch (RuntimeException ignored) { }      // don't leave it in the sync store
        if (ts <= Prefs.sp(c).getLong("codeTs", 0) || code.length() > 64) return;
        Prefs.sp(c).edit().putLong("codeTs", ts).commit();
        if (code.equals(Prefs.code(c))) return;
        try { Prefs.setCode(c, code); } catch (java.security.GeneralSecurityException e) { return; }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { RadioService s = RadioService.get(); if (s != null) s.regroup(); });
    }

    // ------------------------------------------------------------ Zello

    /** The Zello login from the phone. The private key stays there: only a pass that expires is sent. */
    static void saveZello(Context c, DataMap m) {
        String token = m.getString("token", "");
        if (m.getLong("ts") <= Prefs.sp(c).getLong("zTs", 0)) return;
        Prefs.sp(c).edit().putString("zChannel", m.getString("channel", "")).putString("zUser", m.getString("user", ""))
                .putString("zPass", m.getString("pass", "")).putString("zToken", token).putLong("zExp", m.getLong("exp"))
                .putLong("zTs", m.getLong("ts")).apply();
        try { Wearable.getDataClient(c).deleteDataItems(android.net.Uri.parse("wear://*/zello")); }        // don't leave a password in the sync store
        catch (RuntimeException ignored) { }
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            RadioService s = RadioService.get();
            if (s != null) s.bridge.apply(true); else reportZello(c, token.isEmpty() ? "Off" : Prefs.get(c, Prefs.ZELLO) == 1 ? "On" : "Off");
        });
    }

    /** Collects a login sent while this app wasn't running. Blocking. */
    static void syncZello(Context c) {
        try {
            com.google.android.gms.wearable.DataItemBuffer b = com.google.android.gms.tasks.Tasks.await(
                    Wearable.getDataClient(c).getDataItems(android.net.Uri.parse("wear://*/zello")), 10, java.util.concurrent.TimeUnit.SECONDS);
            try { for (com.google.android.gms.wearable.DataItem i : b) saveZello(c, com.google.android.gms.wearable.DataMapItem.fromDataItem(i).getDataMap()); }
            finally { b.release(); }
        } catch (Exception ignored) { }
    }

    /** The group's day, for the phone's Days tab: it has no radio of its own switched on most of the time. */
    static void pushDay(Context c) { put(c, "/group", Prefs.sp(c).getString("dayBoard", "")); }

    static void askZello(Context c) { put(c, "/askzello", ""); }

    static void reportZello(Context c, String state) { put(c, "/statezello", state); }

    private static void put(Context c, String path, String text) {
        try {
            PutDataMapRequest r = PutDataMapRequest.create(path);
            r.getDataMap().putString("text", text);
            if (text.isEmpty()) r.getDataMap().putLong("ts", System.currentTimeMillis());
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }
    }
}
