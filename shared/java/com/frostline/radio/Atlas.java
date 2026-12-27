package com.frostline.radio;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.InflaterInputStream;

/**
 * Every open downhill resort in Japan, Australia, Italy, France and the United States: runs, lifts, link trails and the shape
 * of the ground, a few KB each, inside the app. Made from OpenSkiMap (OpenStreetMap data) and Terrain Tiles.
 */
final class Atlas {
    static final class Resort {
        String id, name, local, where, rich, key;             // rich: a fuller map that covers it, or ""
        int off, len, runs, lifts;
        double lat, lon, high, wide;                           // middle, and km from it to the edges
        String file() { return "atlas-" + id + ".flp"; }
    }
    static final class Line { int kind, diff; String name; double[] ll; }
    static final class Sheet { double lat0, lon0, lat1, lon1; int w, h; short[] e; final List<Line> lines = new ArrayList<>(); }

    static final int MAGIC = 0x464C5031;
    private static List<Resort> all;
    private Atlas() { }

    static synchronized List<Resort> all(Context c) {
        if (all != null) return all;
        List<Resort> l = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getAssets().open("resorts.csv"), StandardCharsets.UTF_8))) {
            for (String s; (s = r.readLine()) != null; ) {
                String[] q = s.split("\\|", -1);
                if (q.length < 14) continue;
                Resort k = new Resort();
                k.id = q[0]; k.name = q[1]; k.local = q[2]; k.where = q[4].isEmpty() ? q[3] : q[4] + ", " + q[3];
                k.lat = Double.parseDouble(q[5]); k.lon = Double.parseDouble(q[6]); k.high = Double.parseDouble(q[7]); k.wide = Double.parseDouble(q[8]);
                k.runs = Integer.parseInt(q[9]); k.lifts = Integer.parseInt(q[10]); k.off = Integer.parseInt(q[11]); k.len = Integer.parseInt(q[12]);
                k.rich = q[13];
                l.add(k);
            }
        } catch (IOException ignored) { }
        return all = l;
    }

    private static String plain(String s) { return " " + Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim(); }

    /** Every word typed has to begin a word of the name, region or country. Names that start with it first, then bigger resorts. */
    static List<Resort> find(Context c, String typed, int most) {
        List<Resort> o = new ArrayList<>();
        String t = plain(typed).trim();
        if (t.isEmpty()) return o;
        List<Resort> a = all(c);
        synchronized (Atlas.class) { for (Resort r : a) if (r.key == null) r.key = plain(r.name + " " + r.local + " " + r.where); }
        for (int loose = 0; loose < 2 && o.isEmpty(); loose++) for (Resort r : a) {
            boolean ok = true;
            for (String w : t.split(" ")) ok &= r.key.contains(loose == 0 ? " " + w : w);
            if (ok) o.add(r);
        }
        o.sort((x, y) -> Boolean.compare(y.key.startsWith(" " + t), x.key.startsWith(" " + t)));
        return o.size() > most ? new ArrayList<>(o.subList(0, most)) : o;
    }

    /** The resort whose map this place is on. Of several, the one it is most in the middle of. */
    static Resort at(Context c, double lat, double lon) {
        Resort best = null;
        double least = 1;
        for (Resort r : all(c)) {
            double y = Math.abs(lat - r.lat) * 110.54 / r.high, x = Math.abs(lon - r.lon) * 111.32 * Math.cos(Math.toRadians(lat)) / r.wide, d = Math.max(x, y);
            if (d < least) { least = d; best = r; }
        }
        return best;
    }

    static List<Resort> near(Context c, double lat, double lon, int most) {
        List<Resort> l = new ArrayList<>(all(c));
        l.sort((a, b) -> Double.compare(Geo.metres(lat, lon, a.lat, a.lon), Geo.metres(lat, lon, b.lat, b.lon)));
        return l.subList(0, Math.min(most, l.size()));
    }

    /** As an ordinary map file, which both apps read. */
    static InputStream open(Context c, Resort r) throws IOException {
        byte[] b = new byte[r.len];
        try (InputStream in = c.getAssets().open("atlas.bin")) {
            for (long k = r.off; k > 0; ) { long n = in.skip(k); if (n <= 0) throw new EOFException(); k -= n; }
            new DataInputStream(in).readFully(b);
        }
        return new ByteArrayInputStream(file(r.name, r.lat, r.lon, read(b)));
    }

    // ---- the packed form

    static Sheet read(byte[] packed) throws IOException {
        Sheet s = new Sheet();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(packed)), 16_384))) {
            if (in.readByte() != 1) throw new IOException("newer map");
            s.lon0 = in.readDouble(); s.lat0 = in.readDouble(); s.lon1 = in.readDouble(); s.lat1 = in.readDouble();
            int w = s.w = in.readUnsignedShort(), h = s.h = in.readUnsignedShort();
            short[] e = s.e = new short[w * h];
            for (int r = 0; r < h; r++) for (int q = 0; q < w; q++) {      // each height is a small step from its neighbours
                int i = r * w + q, guess = r == 0 ? q == 0 ? 0 : e[i - 1] : q == 0 ? e[i - w] : e[i - 1] + e[i - w] - e[i - w - 1];
                e[i] = (short) (guess + signed(in));
            }
            for (int n = whole(in); n > 0; n--) {
                Line l = new Line();
                int k = in.readUnsignedByte();
                l.kind = k >> 4; l.diff = k & 15;
                byte[] t = new byte[whole(in)];
                in.readFully(t);
                l.name = new String(t, StandardCharsets.UTF_8);
                l.ll = new double[whole(in) * 2];
                int x = 0, y = 0;
                for (int i = 0; i < l.ll.length; i += 2) { x += signed(in); y += signed(in); l.ll[i] = s.lat0 + y / 1e5; l.ll[i + 1] = s.lon0 + x / 1e5; }
                s.lines.add(l);
            }
        }
        return s;
    }
    private static int whole(DataInputStream in) throws IOException { int v = 0; for (int k = 0; k < 35; k += 7) { int b = in.readUnsignedByte(); v |= (b & 127) << k; if (b < 128) return v; } throw new IOException("damaged"); }
    private static int signed(DataInputStream in) throws IOException { int v = whole(in); return v >>> 1 ^ -(v & 1); }

    private static byte[] file(String name, double lat, double lon, Sheet s) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(256 * 1024);
        try (DataOutputStream o = new DataOutputStream(b)) {
            o.writeInt(MAGIC);
            o.writeUTF(name);
            o.writeDouble(lat);
            o.writeDouble(lon);
            o.writeLong(0);
            o.writeInt(s.lines.size());
            for (Line l : s.lines) {
                o.writeByte(l.kind);
                o.writeByte(l.diff);
                o.writeUTF(l.name);
                o.writeInt(l.ll.length);
                for (double v : l.ll) o.writeFloat((float) v);
            }
            o.writeInt(s.w);
            o.writeInt(s.h);
            o.writeDouble(s.lat0); o.writeDouble(s.lon0); o.writeDouble(s.lat1); o.writeDouble(s.lon1);
            for (short v : s.e) o.writeShort(v);
            o.writeInt(0);                                     // height lines are traced when the map opens
        }
        return b.toByteArray();
    }

    // ---- height lines

    /** The lines of equal height through a grid, south row first. */
    static final class Contours { float[] at; short[] level; }

    /** Every 20 m on a small map, less often on a big or steep one: more than that is only clutter, and slow to draw. */
    static Contours contours(short[] e, int w, int h, double lat0, double lon0, double lat1, double lon1) {
        for (int step = 20; ; step = step == 20 ? 50 : step * 2) {
            Contours c = trace(e, w, h, lat0, lon0, lat1, lon1, step);
            if (c != null) return c;
        }
    }
    private static Contours trace(short[] e, int w, int h, double lat0, double lon0, double lat1, double lon1, int step) {
        int most = 45_000, n = 0;
        float[] at = new float[16_384];
        short[] level = new short[4_096];
        double dy = (lat1 - lat0) / (h - 1), dx = (lon1 - lon0) / (w - 1);
        double[] p = new double[8];
        for (int r = 0; r < h - 1; r++) for (int q = 0; q < w - 1; q++) {
            int a = e[r * w + q], b = e[r * w + q + 1], c = e[(r + 1) * w + q + 1], d = e[(r + 1) * w + q];
            int lo = Math.min(Math.min(a, b), Math.min(c, d)), hi = Math.max(Math.max(a, b), Math.max(c, d));
            for (int l = Math.floorDiv(lo, step) * step + step; l <= hi; l += step) {
                int k = 0;                                       // where the line crosses the four sides, in order round the cell
                if (a >= l != b >= l) { p[k++] = q + (l - a) / (double) (b - a); p[k++] = r; }
                if (b >= l != c >= l) { p[k++] = q + 1; p[k++] = r + (l - b) / (double) (c - b); }
                if (c >= l != d >= l) { p[k++] = q + (l - d) / (double) (c - d); p[k++] = r + 1; }
                if (d >= l != a >= l) { p[k++] = q; p[k++] = r + (l - a) / (double) (d - a); }
                for (int i = 0; i + 3 < k; i += 4) {
                    if (n == most) { if (step < 200) return null; break; }
                    if (n == level.length) { level = Arrays.copyOf(level, n * 2); at = Arrays.copyOf(at, n * 8); }
                    at[4 * n] = (float) (lat0 + p[i + 1] * dy); at[4 * n + 1] = (float) (lon0 + p[i] * dx);
                    at[4 * n + 2] = (float) (lat0 + p[i + 3] * dy); at[4 * n + 3] = (float) (lon0 + p[i + 2] * dx);
                    level[n++] = (short) l;
                }
            }
        }
        Contours o = new Contours();
        o.at = Arrays.copyOf(at, n * 4);
        o.level = Arrays.copyOf(level, n);
        return o;
    }
}
