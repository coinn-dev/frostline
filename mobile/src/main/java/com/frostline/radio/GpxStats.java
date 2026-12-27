package com.frostline.radio;

import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Reads a Frostline GPX day: stats plus a light route (≤ 400 points) for the day card. */
final class GpxStats {
    long start, end;
    int runs;
    double vertM, distM;
    float topKmh;
    /** lat, lon, km/h, climbing (1/0) per point. */
    double[] pts = new double[0];

    static GpxStats parse(byte[] gpx) {
        List<double[]> raw = new ArrayList<>();    // lat, lon, ele, time
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        try {
            XmlPullParser x = Xml.newPullParser();
            x.setInput(new ByteArrayInputStream(gpx), "UTF-8");
            double[] cur = null;
            String tag = null;
            for (int e = x.getEventType(); e != XmlPullParser.END_DOCUMENT; e = x.next()) {
                if (e == XmlPullParser.START_TAG) {
                    tag = x.getName();
                    if ("trkpt".equals(tag)) {
                        cur = new double[]{Double.parseDouble(x.getAttributeValue(null, "lat")),
                                Double.parseDouble(x.getAttributeValue(null, "lon")), Double.NaN, 0};
                    }
                } else if (e == XmlPullParser.TEXT && cur != null && tag != null) {
                    String t = x.getText().trim();
                    if (t.isEmpty()) continue;
                    if ("ele".equals(tag)) cur[2] = Double.parseDouble(t);
                    else if ("time".equals(tag)) {
                        try { cur[3] = iso.parse(t).getTime(); } catch (ParseException ignored) { }
                    }
                } else if (e == XmlPullParser.END_TAG) {
                    if ("trkpt".equals(x.getName()) && cur != null) { raw.add(cur); cur = null; }
                    tag = null;
                }
            }
        } catch (Exception ignored) { }

        GpxStats g = new GpxStats();
        int n = raw.size();
        if (n < 2) return g;
        g.start = (long) raw.get(0)[3];
        g.end = (long) raw.get(n - 1)[3];

        double[] kmh = new double[n];
        boolean[] up = new boolean[n];
        double ema = Double.NaN, peak = 0, trough = 0;
        boolean down = false;
        for (int i = 1; i < n; i++) {
            double[] a = raw.get(i - 1), b = raw.get(i);
            double d = meters(a[0], a[1], b[0], b[1]);
            if (d < 400) g.distM += d;
            double dt = (b[3] - a[3]) / 1000.0;
            kmh[i] = dt >= 1 ? d / dt * 3.6 : kmh[i - 1];
            up[i] = !Double.isNaN(a[2]) && !Double.isNaN(b[2]) && b[2] > a[2] + 0.5;
            if (!Double.isNaN(b[2])) {                       // same run detector as the watch
                if (Double.isNaN(ema)) { ema = peak = trough = b[2]; continue; }
                double prev = ema;
                ema = ema * 0.7 + b[2] * 0.3;
                if (down && ema < prev) g.vertM += prev - ema;
                if (!down) {
                    peak = Math.max(peak, ema);
                    if (ema < peak - 30) { down = true; g.runs++; trough = ema; g.vertM += peak - ema; }
                } else {
                    trough = Math.min(trough, ema);
                    if (ema > trough + 30) { down = false; peak = ema; }
                }
            }
        }
        for (int i = 2; i < n - 1; i++) {                    // top speed from a 3-point average, sane values only
            double v = (kmh[i - 1] + kmh[i] + kmh[i + 1]) / 3;
            if (v < 130 && !up[i] && v > g.topKmh) g.topKmh = (float) v;
        }

        int step = Math.max(1, n / 400);
        List<Double> p = new ArrayList<>();
        for (int i = 0; i < n; i += step) {
            double[] r = raw.get(i);
            double v = 0;
            boolean climbing = false;
            for (int k = i; k < Math.min(n, i + step); k++) { v = Math.max(v, kmh[k]); climbing |= up[k]; }
            p.add(r[0]); p.add(r[1]); p.add(Math.min(v, 130)); p.add(climbing && v < 25 ? 1.0 : 0.0);
        }
        g.pts = new double[p.size()];
        for (int i = 0; i < g.pts.length; i++) g.pts[i] = p.get(i);
        return g;
    }

    static double meters(double la1, double lo1, double la2, double lo2) {
        double kx = 111320 * Math.cos(Math.toRadians((la1 + la2) / 2));
        double dx = (lo2 - lo1) * kx, dy = (la2 - la1) * 110540;
        return Math.sqrt(dx * dx + dy * dy);
    }

    JSONObject toJson(JSONObject o) throws JSONException {
        o.put("start", start).put("end", end).put("runs", runs).put("vert", vertM)
                .put("dist", distM).put("top", topKmh);
        JSONArray a = new JSONArray();
        for (double v : pts) a.put(Math.round(v * 1e6) / 1e6);
        o.put("pts", a);
        return o;
    }

    static GpxStats fromJson(JSONObject o) {
        GpxStats g = new GpxStats();
        g.start = o.optLong("start");
        g.end = o.optLong("end");
        g.runs = o.optInt("runs");
        g.vertM = o.optDouble("vert", 0);
        g.distM = o.optDouble("dist", 0);
        g.topKmh = (float) o.optDouble("top", 0);
        JSONArray a = o.optJSONArray("pts");
        if (a != null) {
            g.pts = new double[a.length()];
            for (int i = 0; i < g.pts.length; i++) g.pts[i] = a.optDouble(i);
        }
        return g;
    }
}
