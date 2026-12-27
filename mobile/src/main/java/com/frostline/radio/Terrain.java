package com.frostline.radio;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Ground height for a map: an n x n grid, row 0 in the south. */
final class Terrain {
    private static final int Z = 12;          // about 30 m per pixel at ski-resort latitudes

    private Terrain() { }

    /** Terrain Tiles (open data on AWS, no key): a handful of small PNGs whose colours encode height. */
    static short[] tiles(double lat0, double lon0, double lat1, double lon1, int n) throws IOException {
        Map<Long, Bitmap> tiles = new HashMap<>();
        short[] out = new short[n * n];
        for (int r = 0; r < n; r++) {
            double y = tileY(lat0 + (lat1 - lat0) * r / (n - 1)) * 256 - 0.5;
            for (int c = 0; c < n; c++) {
                double x = ((lon0 + (lon1 - lon0) * c / (n - 1)) + 180) / 360 * (1 << Z) * 256 - 0.5;
                int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
                double fx = x - xi, fy = y - yi;
                double h = (at(tiles, xi, yi) * (1 - fx) + at(tiles, xi + 1, yi) * fx) * (1 - fy)
                        + (at(tiles, xi, yi + 1) * (1 - fx) + at(tiles, xi + 1, yi + 1) * fx) * fy;
                out[r * n + c] = (short) Math.round(h);
            }
        }
        return out;
    }

    private static double tileY(double lat) {
        double a = Math.toRadians(lat);
        return (1 - Math.log(Math.tan(a) + 1 / Math.cos(a)) / Math.PI) / 2 * (1 << Z);
    }

    private static double at(Map<Long, Bitmap> tiles, int px, int py) throws IOException {
        int tx = Math.floorDiv(px, 256), ty = Math.floorDiv(py, 256);
        long key = ((long) tx << 32) | ty;
        Bitmap b = tiles.get(key);
        if (b == null) {
            HttpURLConnection h = (HttpURLConnection) new URL("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/"
                    + Z + "/" + Math.floorMod(tx, 1 << Z) + "/" + ty + ".png").openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(20000);
            try (InputStream in = h.getInputStream()) {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPremultiplied = false;
                o.inScaled = false;
                b = BitmapFactory.decodeStream(in, null, o);
            } finally {
                h.disconnect();
            }
            if (b == null || b.getWidth() != 256) throw new IOException("bad terrain tile");
            tiles.put(key, b);
        }
        int v = b.getPixel(Math.floorMod(px, 256), Math.floorMod(py, 256));
        return Color.red(v) * 256 + Color.green(v) + Color.blue(v) / 256.0 - 32768;
    }

    /** Open-Meteo: a coarse 24 x 24 grid (it limits requests), smoothed up to n x n. */
    static short[] openMeteo(double lat0, double lon0, double lat1, double lon1, int n) throws IOException {
        int m = 24;
        double[] g = new double[m * m];
        for (int s = 0; s < g.length; s += 96) {
            StringBuilder la = new StringBuilder(), lo = new StringBuilder();
            for (int k = s; k < Math.min(g.length, s + 96); k++) {
                if (k > s) { la.append(','); lo.append(','); }
                la.append(String.format(Locale.US, "%.5f", lat0 + (lat1 - lat0) * (k / m) / (m - 1)));
                lo.append(String.format(Locale.US, "%.5f", lon0 + (lon1 - lon0) * (k % m) / (m - 1)));
            }
            try {
                JSONArray e = new JSONObject(MapPackBuilder.get("https://api.open-meteo.com/v1/elevation?latitude=" + la
                        + "&longitude=" + lo)).getJSONArray("elevation");
                for (int k = s; k < Math.min(g.length, s + 96); k++) g[k] = e.getDouble(k - s);
            } catch (org.json.JSONException ex) {
                throw new IOException("bad elevation data");
            }
        }
        short[] out = new short[n * n];
        for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) {
            double y = r * (m - 1.0) / (n - 1), x = c * (m - 1.0) / (n - 1);
            int yi = Math.min(m - 2, (int) y), xi = Math.min(m - 2, (int) x);
            double fy = y - yi, fx = x - xi;
            out[r * n + c] = (short) Math.round((g[yi * m + xi] * (1 - fx) + g[yi * m + xi + 1] * fx) * (1 - fy)
                    + (g[(yi + 1) * m + xi] * (1 - fx) + g[(yi + 1) * m + xi + 1] * fx) * fy);
        }
        return out;
    }
}
