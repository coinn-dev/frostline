package com.frostline.radio;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.MediaStore;

import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Phone-side storage: rider profile, received rides, and saving files to Downloads/Frostline. */
final class Store {
    static final int[] COLORS = {0xFF29B6F6, 0xFFFF7043, 0xFF66BB6A, 0xFFFFCA28,
            0xFFAB47BC, 0xFFEC407A, 0xFF26C6DA, 0xFFF5F5F5};
    static final String[] SPORTS = {"Snowboard", "Ski"};

    static final class Ride { String file; Uri uri; long ts; GpxStats day; }

    private Store() { }

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("frost_phone", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------ profile

    static String name(Context c) { return sp(c).getString("name", ""); }
    static int color(Context c) { return sp(c).getInt("color", 0); }
    static int sport(Context c) { return sp(c).getInt("sport", 0); }
    static int channel(Context c) { return sp(c).getInt("ch", 1); }

    static void saveAndPushProfile(Context c, String name, int color, int sport) {
        long ts = System.currentTimeMillis();
        sp(c).edit().putString("name", name).putInt("color", color).putInt("sport", sport).putLong("ts", ts).apply();
        looks(c);
        PutDataMapRequest r = PutDataMapRequest.create("/profile");
        DataMap m = r.getDataMap();
        m.putString("name", name);
        m.putInt("color", color);
        m.putInt("sport", sport);
        m.putLong("ts", ts);
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    /** Profile edited on the watch. */
    static void applyProfile(Context c, DataMap m) {
        long ts = m.getLong("ts");
        if (ts <= sp(c).getLong("ts", 0)) return;
        sp(c).edit().putString("name", m.getString("name", "")).putInt("color", m.getInt("color"))
                .putInt("sport", m.getInt("sport")).putInt("ch", m.getInt("ch", 1)).putLong("ts", ts).apply();
        looks(c);
    }

    static int ground(Context c) { return sp(c).getInt("ground", 0); }
    static int accent(Context c) { return sp(c).getInt("accent", 0); }

    /** Colours are shared: change them here and the watch follows, and the other way round. */
    static void saveAndPushLook(Context c, int ground, int accent) {
        long ts = System.currentTimeMillis();
        sp(c).edit().putInt("ground", ground).putInt("accent", accent).putLong("lookTs", ts).apply();
        looks(c);
        PutDataMapRequest r = PutDataMapRequest.create("/look");
        r.getDataMap().putInt("ground", ground);
        r.getDataMap().putInt("accent", accent);
        r.getDataMap().putLong("ts", ts);
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    static void applyLook(Context c, DataMap m) {
        if (m.getLong("ts") <= sp(c).getLong("lookTs", 0)) return;
        sp(c).edit().putInt("ground", m.getInt("ground")).putInt("accent", m.getInt("accent")).putLong("lookTs", m.getLong("ts")).apply();
        looks(c);
    }
    /** The widget and the notification follow my colours. */
    private static void looks(Context c) { HomeLogo.refresh(c); PhoneRadio r = PhoneRadio.on; if (r != null) r.recolour(); }

    /** The group code goes to my own watch too. It is deleted from the sync store once it is there. */
    static void pushCode(Context c, String code) {
        PutDataMapRequest r = PutDataMapRequest.create("/code");
        r.getDataMap().putString("code", code);
        r.getDataMap().putLong("ts", System.currentTimeMillis());
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    /** When the lifts close, minutes since midnight, 0 for no warning. The same on phone and watch. */
    static void setClose(Context c, int min) {
        long ts = System.currentTimeMillis();
        sp(c).edit().putInt("liftsClose", min).putLong("closeTs", ts).remove("closeSaid").apply();
        PutDataMapRequest r = PutDataMapRequest.create("/close");
        r.getDataMap().putInt("min", min);
        r.getDataMap().putLong("ts", ts);
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }
    static void applyClose(Context c, DataMap m) {
        if (m.getLong("ts") <= sp(c).getLong("closeTs", 0)) return;
        sp(c).edit().putInt("liftsClose", m.getInt("min")).putLong("closeTs", m.getLong("ts")).remove("closeSaid").apply();
    }

    /** Starts directions on the watch. */
    static void guideWatch(Context c, String to, double lat, double lon) {
        PutDataMapRequest r = PutDataMapRequest.create("/goto");
        r.getDataMap().putString("to", to);
        r.getDataMap().putDouble("lat", lat);
        r.getDataMap().putDouble("lon", lon);
        r.getDataMap().putInt("hardest", PhoneNav.hardest(c));
        r.getDataMap().putLong("ts", System.currentTimeMillis());
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    /** What the watch says it has: "file@timestamp". */
    static void applyWatchPacks(Context c, DataMap m) {
        ArrayList<String> l = m.getStringArrayList("files");
        sp(c).edit().putStringSet("watchPacks", new java.util.HashSet<>(l == null ? new ArrayList<>() : l)).apply();
    }

    static boolean onWatch(Context c, String file) {
        long sent = sp(c).getLong("sent_" + file, 0);
        for (String s : sp(c).getStringSet("watchPacks", new java.util.HashSet<>()))
            if (sent == 0 ? s.startsWith(file + "@") : s.equals(file + "@" + sent)) return true;
        return false;
    }

    // ------------------------------------------------------------ rides

    static synchronized void addRide(Context c, String file, Uri uri, GpxStats day) {
        try {
            JSONArray a = new JSONArray(sp(c).getString("rides", "[]"));
            JSONObject o = day.toJson(new JSONObject());
            o.put("file", file);
            o.put("uri", uri.toString());
            o.put("ts", System.currentTimeMillis());
            a.put(o);
            sp(c).edit().putString("rides", a.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static List<Ride> rides(Context c) {
        List<Ride> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("rides", "[]"));
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.getJSONObject(i);
                Ride r = new Ride();
                r.file = o.getString("file");
                r.uri = Uri.parse(o.getString("uri"));
                r.ts = o.getLong("ts");
                r.day = GpxStats.fromJson(o);
                l.add(r);
            }
        } catch (JSONException ignored) { }
        return l;
    }

    // ------------------------------------------------------------ map packs

    /** {name, file, runs, lifts}, newest first; one per resort. */
    static synchronized void addPack(Context c, String name, String file, int runs, int lifts) {
        try {
            JSONArray a = new JSONArray(sp(c).getString("packs", "[]")), b = new JSONArray();
            for (int i = 0; i < a.length(); i++) if (!a.getJSONObject(i).optString("file").equals(file)) b.put(a.getJSONObject(i));
            b.put(new JSONObject().put("name", name).put("file", file).put("runs", runs).put("lifts", lifts));
            sp(c).edit().putString("packs", b.toString()).apply();
        } catch (JSONException ignored) { }
    }

    static List<String[]> packs(Context c) {
        List<String[]> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp(c).getString("packs", "[]"));
            for (int i = a.length() - 1; i >= 0; i--) {
                JSONObject o = a.getJSONObject(i);
                l.add(new String[]{o.optString("name"), o.optString("file"), String.valueOf(o.optInt("runs")), String.valueOf(o.optInt("lifts"))});
            }
        } catch (JSONException ignored) { }
        return l;
    }

    /** Saves bytes to Downloads/Frostline/ and returns a shareable content Uri. */
    static Uri saveToDownloads(Context c, String name, String mime, InputStream in) throws IOException {
        ContentResolver cr = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, mime);
        v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/Frostline");
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("Downloads unavailable");
        try (OutputStream out = cr.openOutputStream(uri)) {
            if (out == null) throw new IOException("cannot write");
            byte[] buf = new byte[16384];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
        }
        v.clear();
        v.put(MediaStore.Downloads.IS_PENDING, 0);
        cr.update(uri, v, null, null);
        return uri;
    }
}
