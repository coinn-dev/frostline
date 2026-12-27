package com.frostline.radio;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;

import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Builds an offline map pack on the phone, before the trip, and sends it to the watch:
 *  - runs, lifts, forest, water, roads, buildings and peaks from OpenStreetMap
 *  - a 128 x 128 terrain grid from the open Terrain Tiles set, or Open-Meteo if that is down
 *  - contour lines every 20 m, traced here with marching squares
 * The phone does all the heavy work; the watch only reads a small binary file.
 */
final class MapPackBuilder {
    interface Progress { void step(String what); }

    static final int GRID = 128, CONTOUR = 20;
    static final double HALF_KM = 5.0;           // pack covers about 10 x 10 km
    static final int MAGIC = 0x464C5031;         // "FLP1"

    static final class Result { File file; int runs, lifts, contours; boolean haveRuns; }

    private MapPackBuilder() { }

    static Result build(Context c, String name, double lat, double lon, Progress pr) throws IOException {
        pr.step("Runs and lifts");
        List<Feature> fs = new ArrayList<>();
        boolean haveRuns = true;
        try {
            overpass(lat, lon, fs);
        } catch (IOException e) {
            haveRuns = false;                          // busy server: still send the terrain
        }
        Result r = new Result();
        byte[] bytes = pack(name, lat, lon, fs, pr, r);
        File f = store(c, name, bytes);
        pr.step("Sending to watch");
        send(c, f.getName(), bytes);
        r.file = f;
        r.haveRuns = haveRuns;
        return r;
    }

    private static File store(Context c, String name, byte[] bytes) throws IOException {
        File dir = new File(c.getFilesDir(), "packs");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("storage");
        File f = new File(dir, slug(name) + ".flp");
        try (OutputStream o = new FileOutputStream(f)) { o.write(bytes); }
        return f;
    }

    /** A resort that ships inside the app: no download at all. Null if it isn't one of them. */
    static Result builtIn(Context c, String name) throws IOException {
        String file = slug(name) + ".flp";
        try (InputStream ix = c.getAssets().open("packs/index.txt")) {
            for (String line : read(ix).split("\n")) {
                String[] p = line.split("\\|");
                if (p.length < 6 || !p[0].equals(file)) continue;
                byte[] bytes;
                try (InputStream in = c.getAssets().open("packs/" + file)) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int k;
                    while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
                    bytes = b.toByteArray();
                }
                Result r = new Result();
                r.file = store(c, name, bytes);
                r.runs = Integer.parseInt(p[4]);
                r.lifts = Integer.parseInt(p[5].trim());
                r.haveRuns = true;
                send(c, file, bytes);
                return r;
            }
        } catch (java.io.FileNotFoundException e) { /* not bundled */ }
        return null;
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int k;
        while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
        return b.toString("UTF-8");
    }

    /** One thing on the map. Kinds: 0 run, 1 lift, 2 forest, 3 water, 4 stream, 5 road, 6 run area, 7 peak, 8 building. */
    static final class Feature { int kind, diff; String name = ""; double[] ll; }

    static byte[] pack(String name, double lat, double lon, List<Feature> fs, Progress pr, Result res) throws IOException {
        double dLat = HALF_KM / 110.54, dLon = HALF_KM / (111.32 * Math.cos(Math.toRadians(lat)));
        double lat0 = lat - dLat, lat1 = lat + dLat, lon0 = lon - dLon, lon1 = lon + dLon;
        pr.step("Terrain");
        short[] elev;
        try {
            elev = Terrain.tiles(lat0, lon0, lat1, lon1, GRID);
        } catch (IOException e) {
            elev = Terrain.openMeteo(lat0, lon0, lat1, lon1, GRID);     // second source
        }

        pr.step("Contours");
        List<float[]> contours = contours(elev, lat0, lon0, lat1, lon1, CONTOUR);

        pr.step("Packing");
        ByteArrayOutputStream bos = new ByteArrayOutputStream(512 * 1024);
        try (DataOutputStream out = new DataOutputStream(bos)) {
            out.writeInt(MAGIC);
            out.writeUTF(name);
            out.writeDouble(lat);
            out.writeDouble(lon);
            out.writeLong(System.currentTimeMillis());
            out.writeInt(fs.size());
            for (Feature x : fs) {
                if (x.kind == 1) res.lifts++; else if (x.kind == 0) res.runs++;
                out.writeByte(x.kind);
                out.writeByte(x.diff);
                out.writeUTF(x.name);
                out.writeInt(x.ll.length);
                for (double v : x.ll) out.writeFloat((float) v);
            }
            out.writeInt(GRID);
            out.writeInt(GRID);
            out.writeDouble(lat0);
            out.writeDouble(lon0);
            out.writeDouble(lat1);
            out.writeDouble(lon1);
            for (short s : elev) out.writeShort(s);
            out.writeInt(contours.size());
            for (float[] seg : contours) {
                out.writeShort((short) seg[0]);
                for (int k = 1; k < 5; k++) out.writeFloat(seg[k]);
            }
        }
        res.contours = contours.size();
        return bos.toByteArray();
    }

    static void send(Context c, String fileName, byte[] bytes) {
        PutDataMapRequest r = PutDataMapRequest.create("/mappack/" + fileName);
        r.getDataMap().putAsset("pack", Asset.createFromBytes(bytes));
        r.getDataMap().putString("file", fileName);
        long ts = System.currentTimeMillis();
        r.getDataMap().putLong("ts", ts);
        Store.sp(c).edit().putLong("sent_" + fileName, ts).apply();
        Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
    }

    static String slug(String s) {
        String x = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return x.isEmpty() ? "resort" : x;
    }

    // ------------------------------------------------------------ marching squares

    /** Contour segments: {level, lat1, lon1, lat2, lon2}. */
    static List<float[]> contours(short[] e, double lat0, double lon0, double lat1, double lon1, int step) {
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (short v : e) { min = Math.min(min, v); max = Math.max(max, v); }
        List<float[]> out = new ArrayList<>();
        double dy = (lat1 - lat0) / (GRID - 1), dx = (lon1 - lon0) / (GRID - 1);
        for (int level = (int) Math.ceil(min / (double) step) * step; level <= max; level += step) {
            for (int r = 0; r < GRID - 1; r++) {
                for (int col = 0; col < GRID - 1; col++) {
                    double a = e[r * GRID + col], b = e[r * GRID + col + 1];
                    double cc = e[(r + 1) * GRID + col + 1], d = e[(r + 1) * GRID + col];
                    int idx = (a >= level ? 1 : 0) | (b >= level ? 2 : 0) | (cc >= level ? 4 : 0) | (d >= level ? 8 : 0);
                    if (idx == 0 || idx == 15) continue;
                    // edge points: bottom (a-b), right (b-c), top (d-c), left (a-d); x = col, y = row
                    double[] bot = {col + t(a, b, level), r}, rgt = {col + 1, r + t(b, cc, level)};
                    double[] top = {col + t(d, cc, level), r + 1}, lft = {col, r + t(a, d, level)};
                    double[][] segs;
                    switch (idx) {
                        case 1: case 14: segs = new double[][]{lft, bot}; break;
                        case 2: case 13: segs = new double[][]{bot, rgt}; break;
                        case 3: case 12: segs = new double[][]{lft, rgt}; break;
                        case 4: case 11: segs = new double[][]{rgt, top}; break;
                        case 6: case 9: segs = new double[][]{bot, top}; break;
                        case 7: case 8: segs = new double[][]{lft, top}; break;
                        case 5: segs = new double[][]{lft, top, bot, rgt}; break;
                        case 10: segs = new double[][]{lft, bot, rgt, top}; break;
                        default: segs = new double[0][];
                    }
                    for (int k = 0; k + 1 < segs.length; k += 2) {
                        out.add(new float[]{level,
                                (float) (lat0 + segs[k][1] * dy), (float) (lon0 + segs[k][0] * dx),
                                (float) (lat0 + segs[k + 1][1] * dy), (float) (lon0 + segs[k + 1][0] * dx)});
                    }
                }
            }
        }
        return out;
    }

    private static double t(double a, double b, double level) {
        return a == b ? 0.5 : Math.max(0, Math.min(1, (level - a) / (b - a)));
    }

    // ------------------------------------------------------------ network

    static String get(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15000);
        h.setReadTimeout(30000);
        h.setRequestProperty("User-Agent", "Frostline/2.5 (Android snow radio companion)");
        try (InputStream in = new BufferedInputStream(h.getInputStream())) {
            if (h.getResponseCode() != 200) throw new IOException("server " + h.getResponseCode());
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
            return b.toString("UTF-8");
        } finally {
            h.disconnect();
        }
    }

    /** Resort search by name (OpenStreetMap Nominatim). Returns {name, lat, lon}. */
    static List<String[]> search(String q) throws IOException {
        String json = get("https://nominatim.openstreetmap.org/search?format=json&limit=5&q=" + URLEncoder.encode(q, "UTF-8"));
        List<String[]> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String n = o.optString("display_name", q);
                int cut = n.indexOf(',', n.indexOf(',') + 1);
                out.add(new String[]{cut > 0 ? n.substring(0, cut) : n, o.optString("lat"), o.optString("lon")});
            }
        } catch (Exception e) {
            throw new IOException("bad search result");
        }
        return out;
    }

    private static void overpass(double lat, double lon, List<Feature> fs) throws IOException {
        int radius = (int) (HALF_KM * 1000 * 1.2);
        String at = "(around:" + radius + "," + lat + "," + lon + ");";
        String q = "[out:json][timeout:60];("
                + "way[\"piste:type\"=\"downhill\"]" + at
                + "way[\"aerialway\"][\"aerialway\"!=\"pylon\"][\"aerialway\"!=\"station\"]" + at
                + "way[\"natural\"~\"^(wood|water)$\"]" + at + "way[\"landuse\"=\"forest\"]" + at
                + "way[\"waterway\"~\"^(stream|river)$\"]" + at
                + "way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|service|living_street)$\"]" + at
                + "way[\"building\"]" + at + "node[\"natural\"=\"peak\"]" + at
                + ");out tags geom;";
        IOException last = null;
        for (String server : new String[]{"https://overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter",
                "https://overpass.private.coffee/api/interpreter"}) {
            HttpURLConnection h = (HttpURLConnection) new URL(server).openConnection();
            try {
                h.setConnectTimeout(15000);
                h.setReadTimeout(90000);
                h.setDoOutput(true);
                h.setRequestMethod("POST");
                h.setRequestProperty("User-Agent", "Frostline/2.5 (Android snow radio companion)");
                try (OutputStream o = h.getOutputStream()) {
                    o.write(("data=" + URLEncoder.encode(q, "UTF-8")).getBytes(StandardCharsets.UTF_8));
                }
                if (h.getResponseCode() != 200) throw new IOException("server " + h.getResponseCode());
                parse(h.getInputStream(), fs);
                return;
            } catch (IOException | IllegalStateException e) {
                last = e instanceof IOException ? (IOException) e : new IOException("bad map data");
                fs.clear();
            } finally {
                h.disconnect();
            }
        }
        throw last;
    }

    /** Reads OpenStreetMap elements (Overpass JSON) into features. An error page instead of JSON throws. */
    static void parse(InputStream in, List<Feature> fs) throws IOException {
        try (JsonReader r = new JsonReader(new InputStreamReader(new BufferedInputStream(in, 16384), StandardCharsets.UTF_8))) {
            r.beginObject();
            while (r.hasNext()) {
                if (!"elements".equals(r.nextName())) { r.skipValue(); continue; }
                r.beginArray();
                while (r.hasNext()) readElement(r, fs);
                r.endArray();
            }
            r.endObject();
        }
    }

    private static void readElement(JsonReader r, List<Feature> fs) throws IOException {
        double[] ll = new double[64];
        int n = 0;
        java.util.Map<String, String> t = new java.util.HashMap<>();
        double nla = Double.NaN, nlo = Double.NaN;
        r.beginObject();
        while (r.hasNext()) {
            String k = r.nextName();
            if ("lat".equals(k)) nla = r.nextDouble();
            else if ("lon".equals(k)) nlo = r.nextDouble();
            else if ("geometry".equals(k)) {
                r.beginArray();
                while (r.hasNext()) {
                    if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue; }
                    double la = Double.NaN, lo = Double.NaN;
                    r.beginObject();
                    while (r.hasNext()) {
                        String g = r.nextName();
                        if ("lat".equals(g)) la = r.nextDouble(); else if ("lon".equals(g)) lo = r.nextDouble(); else r.skipValue();
                    }
                    r.endObject();
                    if (Double.isNaN(la)) continue;
                    if (n + 2 > ll.length) ll = Arrays.copyOf(ll, ll.length * 2);
                    ll[n++] = la;
                    ll[n++] = lo;
                }
                r.endArray();
            } else if ("tags".equals(k)) {
                r.beginObject();
                while (r.hasNext()) { String key = r.nextName(); t.put(key, r.nextString()); }
                r.endObject();
            } else {
                r.skipValue();
            }
        }
        r.endObject();
        Feature f = new Feature();
        String en = t.get("name:en"), nm = t.get("name");
        f.name = en != null ? en : nm != null ? nm : t.getOrDefault("piste:name", "");
        if ("peak".equals(t.get("natural")) && !Double.isNaN(nla)) {
            if (f.name.isEmpty()) return;
            f.kind = 7;
            try { f.diff = 0; f.name += t.containsKey("ele") ? " " + Math.round(Float.parseFloat(t.get("ele"))) : ""; }
            catch (NumberFormatException ignored) { }
            f.ll = new double[]{nla, nlo};
            fs.add(f);
            return;
        }
        if (n < 4) return;
        ll = Arrays.copyOf(ll, n);
        boolean closed = ll[0] == ll[n - 2] && ll[1] == ll[n - 1];
        String aw = t.get("aerialway"), natural = t.get("natural"), hw = t.get("highway"), ww = t.get("waterway");
        double tol, minArea = 0;
        if ("downhill".equals(t.get("piste:type"))) {
            f.kind = closed && !"no".equals(t.getOrDefault("area", "yes")) ? 6 : 0;
            f.diff = diff(t.getOrDefault("piste:difficulty", ""));
            tol = 3;
        } else if (aw != null && !aw.matches("pylon|station|goods|zip_line") && !closed) {
            f.kind = 1;
            f.diff = aw.matches("gondola|cable_car|mixed_lift") ? 2 : "chair_lift".equals(aw) ? 1 : 0;
            tol = 3;
        } else if (closed && ("wood".equals(natural) || "forest".equals(t.get("landuse")))) { f.kind = 2; tol = 14; minArea = 4000; f.name = ""; }
        else if (closed && "water".equals(natural)) { f.kind = 3; tol = 8; minArea = 1500; }
        else if (ww != null && ww.matches("stream|river")) { f.kind = 4; tol = 12; f.name = ""; }
        else if (hw != null && hw.matches("motorway|trunk|primary|secondary|tertiary|unclassified|residential|service|living_street")) {
            f.kind = 5;
            f.diff = hw.matches("motorway|trunk|primary|secondary|tertiary") ? 1 : 0;
            tol = 6;
            f.name = "";
        } else if (closed && t.containsKey("building")) { f.kind = 8; tol = 2; minArea = 150; f.name = ""; }
        else return;
        if (minArea > 0 && area(ll) < minArea) return;
        f.ll = simplify(ll, tol);
        fs.add(f);
    }

    private static int diff(String d) {
        switch (d) {
            case "novice": case "easy": return 1;
            case "intermediate": return 2;
            case "advanced": return 3;
            case "expert": case "extreme": return 4;
            case "freeride": return 5;
            default: return 0;
        }
    }

    /** Square metres of a closed outline. */
    private static double area(double[] ll) {
        double kx = 111320 * Math.cos(Math.toRadians(ll[0])), a = 0;
        for (int i = 0; i + 3 < ll.length; i += 2)
            a += (ll[i + 1] - ll[1]) * kx * (ll[i + 2] - ll[0]) * 110540 - (ll[i + 3] - ll[1]) * kx * (ll[i] - ll[0]) * 110540;
        return Math.abs(a) / 2;
    }

    /** Douglas-Peucker: drops points that move the line by less than tol metres. */
    static double[] simplify(double[] ll, double tol) {
        int n = ll.length / 2;
        boolean[] keep = new boolean[n];
        keep[0] = keep[n - 1] = true;
        double kx = 111320 * Math.cos(Math.toRadians(ll[0])), ky = 110540;
        java.util.ArrayDeque<int[]> st = new java.util.ArrayDeque<>();
        st.push(new int[]{0, n - 1});
        while (!st.isEmpty()) {
            int[] s = st.pop();
            double ax = ll[2 * s[0] + 1] * kx, ay = ll[2 * s[0]] * ky, dx = ll[2 * s[1] + 1] * kx - ax, dy = ll[2 * s[1]] * ky - ay;
            double len = dx * dx + dy * dy, best = tol * tol;
            int at = -1;
            for (int i = s[0] + 1; i < s[1]; i++) {
                double x = ll[2 * i + 1] * kx - ax, y = ll[2 * i] * ky - ay;
                double u = len == 0 ? 0 : Math.max(0, Math.min(1, (x * dx + y * dy) / len));
                double ex = x - u * dx, ey = y - u * dy, d = ex * ex + ey * ey;
                if (d > best) { best = d; at = i; }
            }
            if (at > 0) { keep[at] = true; st.push(new int[]{s[0], at}); st.push(new int[]{at, s[1]}); }
        }
        int k = 0;
        double[] out = new double[ll.length];
        for (int i = 0; i < n; i++) if (keep[i]) { out[k++] = ll[2 * i]; out[k++] = ll[2 * i + 1]; }
        return Arrays.copyOf(out, k);
    }
}
