package com.frostline.radio;

import android.content.Context;


import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Trail map: runs + lifts from OpenStreetMap (the same open data many ski apps use).
 * Downloaded once while you have internet, then cached on the watch for offline use on the mountain.
 */
final class PisteData {

    static final int K_RUN = 0, K_LIFT = 1, K_WOOD = 2, K_WATER = 3, K_STREAM = 4, K_ROAD = 5, K_AREA = 6, K_PEAK = 7, K_BUILDING = 8;
    static final int D_UNKNOWN = 0, D_EASY = 1, D_INTER = 2, D_ADV = 3, D_EXPERT = 4, D_FREERIDE = 5;

    static final class Line {
        int kind, diff;
        String name;
        double[] ll;   // lat,lon,lat,lon...
    }

    static volatile List<Line> lines = Collections.emptyList();
    static volatile int version;              // bumps when lines change, so views re-cache
    static volatile double cLat = Double.NaN, cLon = Double.NaN;

    // terrain from a phone-built map pack (null when only runs/lifts are known)
    static volatile String packName, packFile;
    static volatile short[] elev;
    static volatile int gw, gh, eMin, eMax;
    static volatile double gLat0, gLon0, gLat1, gLon1;
    static volatile float[] contours;        // lat1, lon1, lat2, lon2 per segment
    static volatile short[] contourLevel;
    private static final int MAGIC = 0x464C5031;

    static File packDir(Context c) { return new File(c.getFilesDir(), "maps"); }

    /** Maps sent from the phone. */
    static File[] sent(Context c) {
        File[] fs = packDir(c).listFiles((d, n) -> n.endsWith(".flp"));
        return fs == null ? new File[0] : fs;
    }

    static final class Pack { String file, name; double lat, lon; File sent; Atlas.Resort atlas; }

    private static List<Pack> builtIn;

    /** Every map on the watch: the resorts built into the app, and any the phone has sent (these win). By name. */
    static synchronized List<Pack> packs(Context c) {
        if (builtIn == null) {
            List<Pack> l = new ArrayList<>();
            try (java.io.BufferedReader r = new java.io.BufferedReader(new InputStreamReader(c.getAssets().open("packs/index.txt"), StandardCharsets.UTF_8))) {
                for (String s; (s = r.readLine()) != null; ) {
                    String[] p = s.split("\\|");
                    if (p.length < 4) continue;
                    Pack k = new Pack();
                    k.file = p[0]; k.name = p[1]; k.lat = Double.parseDouble(p[2]); k.lon = Double.parseDouble(p[3]);
                    l.add(k);
                }
            } catch (IOException ignored) { }
            builtIn = l;
        }
        java.util.TreeMap<String, Pack> all = new java.util.TreeMap<>();
        java.util.Set<String> files = new java.util.HashSet<>();
        for (File f : sent(c)) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 512))) {
                if (in.readInt() != MAGIC) continue;
                Pack k = new Pack();
                k.file = f.getName(); k.name = in.readUTF(); k.lat = in.readDouble(); k.lon = in.readDouble(); k.sent = f;
                all.put(k.name + k.file, k);
                files.add(k.file);
            } catch (IOException ignored) { }
        }
        for (Pack k : builtIn) if (!files.contains(k.file)) all.put(k.name + k.file, k);
        return new ArrayList<>(all.values());
    }

    static Pack pack(Atlas.Resort r) { Pack k = new Pack(); k.file = r.file(); k.name = r.name; k.lat = r.lat; k.lon = r.lon; k.atlas = r; return k; }

    static boolean loadPack(Context c, Pack k) {
        try (InputStream in = k.sent != null ? new FileInputStream(k.sent) : k.atlas != null ? Atlas.open(c, k.atlas) : c.getAssets().open("packs/" + k.file)) {
            return loadPack(c, in, k.file);
        } catch (IOException e) { return false; }
    }

    static boolean loadPack(Context c, File f) {
        try (InputStream in = new FileInputStream(f)) { return loadPack(c, in, f.getName()); } catch (IOException e) { return false; }
    }

    /** Reads a pack built by the phone: runs, lifts, terrain grid and contours. Small and fast to parse. */
    private static synchronized boolean loadPack(Context c, InputStream raw, String file) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 32768))) {
            if (in.readInt() != MAGIC) return false;
            String name = in.readUTF();
            double la = in.readDouble(), lo = in.readDouble();
            in.readLong();
            int nl = in.readInt();
            List<Line> l = new ArrayList<>(nl);
            for (int i = 0; i < nl; i++) {
                Line x = new Line();
                x.kind = in.readByte();
                x.diff = in.readByte();
                x.name = in.readUTF();
                int m = in.readInt();
                x.ll = new double[m];
                for (int j = 0; j < m; j++) x.ll[j] = in.readFloat();
                l.add(x);
            }
            int w = in.readInt(), h = in.readInt();
            double a0 = in.readDouble(), o0 = in.readDouble(), a1 = in.readDouble(), o1 = in.readDouble();
            short[] e = new short[w * h];
            int mn = Integer.MAX_VALUE, mx = Integer.MIN_VALUE;
            for (int i = 0; i < e.length; i++) { e[i] = in.readShort(); mn = Math.min(mn, e[i]); mx = Math.max(mx, e[i]); }
            int nc = in.readInt();
            float[] cs = new float[nc * 4];
            short[] lv = new short[nc];
            for (int i = 0; i < nc; i++) {
                lv[i] = in.readShort();
                for (int k = 0; k < 4; k++) cs[i * 4 + k] = in.readFloat();
            }
            if (nc == 0) { Atlas.Contours t = Atlas.contours(e, w, h, a0, o0, a1, o1); cs = t.at; lv = t.level; }
            lines = l; cLat = la; cLon = lo; packName = name; packFile = file;
            elev = e; gw = w; gh = h; eMin = mn; eMax = mx; gLat0 = a0; gLon0 = o0; gLat1 = a1; gLon1 = o1;
            contours = cs; contourLevel = lv;
            version++;
            Prefs.sp(c).edit().putString("activePack", file).apply();
            return true;
        } catch (IOException | RuntimeException | OutOfMemoryError e) {      // damaged file
            return false;
        }
    }

    /** Picks the resort you are at. Away from any, the one you last looked at, else the last one the phone sent. */
    static void loadBest(Context c, double la, double lo) {
        Pack pick = null, active = null, newest = null;
        double best = 4.5;                                 // a full map with this place well inside it. Otherwise the app's own
        String want = Prefs.sp(c).getString("activePack", null);
        for (Pack k : packs(c)) {
            double d = Double.isNaN(la) ? 1e9 : distKm(la, lo, k.lat, k.lon);
            if (d < best) { best = d; pick = k; }
            if (k.file.equals(want)) active = k;
            if (k.sent != null && (newest == null || k.sent.lastModified() > newest.sent.lastModified())) newest = k;
        }
        if (pick == null && !Double.isNaN(la)) { Atlas.Resort r = Atlas.at(c, la, lo); if (r != null) pick = pack(r); }
        if (pick == null && want != null && want.startsWith("atlas-")) for (Atlas.Resort r : Atlas.all(c)) if (r.file().equals(want)) active = pack(r);
        if (pick == null) pick = active != null ? active : newest;
        if (pick == null) load(c);
        else if (packName == null || !pick.file.equals(packFile)) loadPack(c, pick);
    }

    private static final String[] SERVERS = {
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter"};

    private PisteData() { }

    private static File file(Context c) { return new File(c.getFilesDir(), "pistes.bin"); }

    static boolean near(double lat, double lon) {
        if (elev != null) return lat > gLat0 && lat < gLat1 && lon > gLon0 && lon < gLon1;
        return !Double.isNaN(cLat) && distKm(lat, lon, cLat, cLon) < 8;
    }

    static double distKm(double a1, double o1, double a2, double o2) {
        double kx = 111.32 * Math.cos(Math.toRadians((a1 + a2) / 2));
        double dx = (o1 - o2) * kx, dy = (a1 - a2) * 110.54;
        return Math.sqrt(dx * dx + dy * dy);
    }

    static synchronized void load(Context c) {
        File f = file(c);
        if (!f.exists() || !lines.isEmpty()) return;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
            double la = in.readDouble(), lo = in.readDouble();
            int count = in.readInt();
            List<Line> l = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Line x = new Line();
                x.kind = in.readByte();
                x.diff = in.readByte();
                x.name = in.readUTF();
                int m = in.readInt();
                x.ll = new double[m];
                for (int j = 0; j < m; j++) x.ll[j] = in.readFloat();
                l.add(x);
            }
            lines = l;
            cLat = la;
            cLon = lo;
            version++;
        } catch (IOException ignored) { }
    }

    private static void save(Context c, List<Line> l, double la, double lo) throws IOException {
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file(c))))) {
            out.writeDouble(la);
            out.writeDouble(lo);
            out.writeInt(l.size());
            for (Line x : l) {
                out.writeByte(x.kind);
                out.writeByte(x.diff);
                out.writeUTF(x.name == null ? "" : x.name);
                out.writeInt(x.ll.length);
                for (double v : x.ll) out.writeFloat((float) v);
            }
        }
    }

    /** Downloads runs + lifts within ~6 km. Blocking: call off the UI thread. Returns run count. */
    static int download(Context c, double la, double lo) throws IOException {
        String q = "[out:json][timeout:40];("
                + "way[\"piste:type\"=\"downhill\"](around:6000," + la + "," + lo + ");"
                + "way[\"aerialway\"][\"aerialway\"!=\"pylon\"][\"aerialway\"!=\"station\"](around:6000," + la + "," + lo + ");"
                + ");out tags geom;";
        String body = "data=" + URLEncoder.encode(q, "UTF-8");
        IOException last = null;
        for (String server : SERVERS) {
            try {
                List<Line> l = post(server, body);
                save(c, l, la, lo);
                elev = null;                 // these runs replace the resort map, terrain included
                packName = packFile = null;
                lines = l;
                cLat = la;
                cLon = lo;
                version++;
                int runs = 0;
                for (Line x : l) if (x.kind == K_RUN) runs++;
                return runs;
            } catch (IOException | IllegalStateException | NumberFormatException e) {
                last = e instanceof IOException ? (IOException) e : new IOException("bad map data");
            }
        }
        throw last == null ? new IOException("no server") : last;
    }

    /** Streams the response straight into lines: never holds the whole JSON in memory (old watches have little RAM). */
    private static List<Line> post(String url, String body) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(45000);
        h.setDoOutput(true);
        h.setRequestMethod("POST");
        h.setRequestProperty("User-Agent", "Frostline/2.5 (Wear OS snow radio)");
        h.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try (OutputStream o = h.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        if (h.getResponseCode() != 200) throw new IOException("server " + h.getResponseCode());
        List<Line> out = new ArrayList<>();
        try (android.util.JsonReader r = new android.util.JsonReader(
                new InputStreamReader(new BufferedInputStream(h.getInputStream(), 16384), StandardCharsets.UTF_8))) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"elements".equals(r.nextName())) { r.skipValue(); continue; }
                r.beginArray();
                while (r.hasNext()) { Line x = readElement(r); if (x != null) out.add(x); }
                r.endArray();
            }
            r.endObject();
        } finally {
            h.disconnect();
        }
        return out;
    }

    private static Line readElement(android.util.JsonReader r) throws IOException {
        double[] ll = new double[64];
        int n = 0;
        String aerial = null, diff = "", name = "";
        r.beginObject();
        while (r.hasNext()) {
            String k = r.nextName();
            if ("geometry".equals(k)) {
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) { r.skipValue(); continue; }
                    double la = Double.NaN, lo = Double.NaN;
                    r.beginObject();
                    while (r.hasNext()) {
                        String g = r.nextName();
                        if ("lat".equals(g)) la = r.nextDouble(); else if ("lon".equals(g)) lo = r.nextDouble(); else r.skipValue();
                    }
                    r.endObject();
                    if (Double.isNaN(la) || Double.isNaN(lo)) continue;
                    if (n + 2 > ll.length) ll = java.util.Arrays.copyOf(ll, ll.length * 2);
                    ll[n++] = la;
                    ll[n++] = lo;
                }
                r.endArray();
            } else if ("tags".equals(k)) {
                r.beginObject();
                while (r.hasNext()) {
                    String t = r.nextName();
                    if ("aerialway".equals(t)) aerial = r.nextString();
                    else if ("piste:difficulty".equals(t)) diff = r.nextString();
                    else if ("name".equals(t) || ("piste:name".equals(t) && name.isEmpty())) name = r.nextString();
                    else r.skipValue();
                }
                r.endObject();
            } else {
                r.skipValue();
            }
        }
        r.endObject();
        if (n < 4) return null;
        Line x = new Line();
        x.kind = aerial != null ? K_LIFT : K_RUN;
        x.diff = diff(diff);
        x.name = name;
        x.ll = java.util.Arrays.copyOf(ll, n);
        return x;
    }

    private static int diff(String d) {
        switch (d) {
            case "novice": case "easy": return D_EASY;
            case "intermediate": return D_INTER;
            case "advanced": return D_ADV;
            case "expert": case "extreme": return D_EXPERT;
            case "freeride": return D_FREERIDE;
            default: return D_UNKNOWN;
        }
    }
}
