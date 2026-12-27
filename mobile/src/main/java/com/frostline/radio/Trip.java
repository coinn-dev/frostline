package com.frostline.radio;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Snow trip itinerary from an .ics calendar file, matched to resorts, with live mountain conditions
 * from Open-Meteo (forecast, snowfall, snow depth, wind). Phone only.
 */
final class Trip {

    static final class Day {
        String title, location, resort;
        long start, end;
        double lat = Double.NaN, lon = Double.NaN;
        // live
        String cond = "";
        double tMax = Double.NaN, tMin = Double.NaN, snowCm = Double.NaN, depthCm = Double.NaN, windKmh = Double.NaN;
        String note = "";
    }

    /** Resort names people write in calendars, with the coordinates map packs use. */
    static final String[][] KNOWN = {
            {"thredbo", "Thredbo", "-36.5055", "148.3066"}, {"perisher", "Perisher", "-36.4050", "148.4120"},
            {"charlotte pass", "Charlotte Pass", "-36.4310", "148.3310"}, {"selwyn", "Selwyn Snow Resort", "-35.9040", "148.4520"},
            {"falls creek", "Falls Creek", "-36.8650", "147.2810"}, {"hotham", "Mt Hotham", "-36.9776", "147.1347"},
            {"buller", "Mt Buller", "-37.1460", "146.4430"}, {"baw baw", "Mt Baw Baw", "-37.8400", "146.2680"},
            {"coronet", "Coronet Peak", "-44.9200", "168.7350"}, {"remarkables", "The Remarkables", "-45.0540", "168.8130"},
            {"cardrona", "Cardrona", "-44.8740", "168.9510"}, {"mt hutt", "Mt Hutt", "-43.4760", "171.5300"},
            {"goryu", "Hakuba Goryu and 47", "36.6643", "137.8205"},
            {"hakuba 47", "Hakuba Goryu and 47", "36.6643", "137.8205"},
            {"hakuba47", "Hakuba Goryu and 47", "36.6643", "137.8205"},
            {"tsugaike", "Hakuba Tsugaike", "36.7469", "137.8539"},
            {"rusutsu", "Rusutsu", "42.7313", "140.9147"},
            {"kiroro", "Kiroro", "43.0628", "141.0057"},
            {"furano", "Furano", "43.3332", "142.3396"},
            {"tomamu", "Tomamu", "43.0717", "142.6165"},
            {"nozawa", "Nozawa Onsen", "36.9167", "138.4575"},
            {"shiga kogen", "Shiga Kogen", "36.7146", "138.4930"},
            {"myoko", "Myoko Akakura", "36.8817", "138.1481"},
            {"akakura", "Myoko Akakura", "36.8817", "138.1481"},
            {"zao onsen", "Zao Onsen", "38.1504", "140.4033"},
            {"naeba", "Naeba", "36.7936", "138.7712"},
            {"teine", "Sapporo Teine", "43.0867", "141.2043"},
            {"niseko", "Niseko Grand Hirafu", "42.8620", "140.7050"}, {"hakuba", "Hakuba Happo-one", "36.6980", "137.8340"},
    };

    private Trip() { }

    // ------------------------------------------------------------ .ics

    static List<Day> parse(InputStream in) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                if ((l.startsWith(" ") || l.startsWith("\t")) && !lines.isEmpty())     // folded line
                    lines.set(lines.size() - 1, lines.get(lines.size() - 1) + l.substring(1));
                else lines.add(l);
            }
        }
        List<Day> out = new ArrayList<>();
        Day d = null;
        for (String l : lines) {
            if (l.equals("BEGIN:VEVENT")) { d = new Day(); continue; }
            if (l.equals("END:VEVENT")) { if (d != null && d.start > 0) out.add(d); d = null; continue; }
            if (d == null) continue;
            int c = l.indexOf(':');
            if (c < 0) continue;
            String key = l.substring(0, c), val = unescape(l.substring(c + 1));
            String name = key.contains(";") ? key.substring(0, key.indexOf(';')) : key;
            switch (name) {
                case "SUMMARY": d.title = val; break;
                case "LOCATION": d.location = val; break;
                case "DTSTART": d.start = time(key, val); break;
                case "DTEND": d.end = time(key, val); break;
                default: break;
            }
        }
        out.sort((a, b) -> Long.compare(a.start, b.start));
        for (Day x : out) match(x);
        return out;
    }

    private static String unescape(String s) {
        return s.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\").trim();
    }

    private static long time(String key, String v) {
        try {
            if (v.length() == 8) {                                    // all-day: 20260712
                SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
                return f.parse(v).getTime();
            }
            boolean utc = v.endsWith("Z");
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
            if (utc) f.setTimeZone(TimeZone.getTimeZone("UTC"));
            else if (key.contains("TZID=")) {
                String tz = key.substring(key.indexOf("TZID=") + 5);
                if (tz.contains(";")) tz = tz.substring(0, tz.indexOf(';'));
                f.setTimeZone(TimeZone.getTimeZone(tz.replace("\"", "")));
            }
            Date d = f.parse(utc ? v.substring(0, v.length() - 1) : v);
            return d == null ? 0 : d.getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    private static void match(Day d) {
        String hay = ((d.title == null ? "" : d.title) + " " + (d.location == null ? "" : d.location)).toLowerCase(Locale.ROOT);
        for (String[] k : KNOWN) {
            if (hay.contains(k[0])) {
                d.resort = k[1];
                d.lat = Double.parseDouble(k[2]);
                d.lon = Double.parseDouble(k[3]);
                return;
            }
        }
    }

    // ------------------------------------------------------------ live conditions

    /** Looks up unknown resorts by location, then pulls conditions for each resort day. Network: call off the UI thread. */
    static void refresh(List<Day> days) {
        for (Day d : days) {
            if (Double.isNaN(d.lat) && d.location != null && !d.location.isEmpty()) {
                try {
                    List<String[]> r = MapPackBuilder.search(d.location);
                    if (!r.isEmpty()) {
                        d.lat = Double.parseDouble(r.get(0)[1]);
                        d.lon = Double.parseDouble(r.get(0)[2]);
                        if (d.resort == null) d.resort = r.get(0)[0];
                    }
                } catch (Exception ignored) { }
            }
            if (Double.isNaN(d.lat)) continue;
            long daysAhead = (startOfDay(d.start) - startOfDay(System.currentTimeMillis())) / 86_400_000L;
            if (daysAhead > 15) { d.note = "Forecast opens 16 days before"; continue; }
            if (daysAhead < -1) { d.note = "Past day"; continue; }
            try {
                JSONObject j = new JSONObject(MapPackBuilder.get("https://api.open-meteo.com/v1/forecast?latitude=" + d.lat
                        + "&longitude=" + d.lon + "&daily=weather_code,temperature_2m_max,temperature_2m_min,snowfall_sum,wind_speed_10m_max"
                        + "&hourly=snow_depth&timezone=auto&forecast_days=16&past_days=1"));
                JSONObject daily = j.getJSONObject("daily");
                JSONArray dates = daily.getJSONArray("time");
                String want = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(d.start));
                for (int i = 0; i < dates.length(); i++) {
                    if (!want.equals(dates.getString(i))) continue;
                    d.tMax = daily.getJSONArray("temperature_2m_max").optDouble(i);
                    d.tMin = daily.getJSONArray("temperature_2m_min").optDouble(i);
                    d.snowCm = daily.getJSONArray("snowfall_sum").optDouble(i);
                    d.windKmh = daily.getJSONArray("wind_speed_10m_max").optDouble(i);
                    d.cond = weather(daily.getJSONArray("weather_code").optInt(i));
                }
                JSONObject hourly = j.getJSONObject("hourly");
                JSONArray ht = hourly.getJSONArray("time"), depth = hourly.getJSONArray("snow_depth");
                for (int i = 0; i < ht.length(); i++) {
                    if (ht.getString(i).startsWith(want + "T09")) { d.depthCm = depth.optDouble(i) * 100; break; }
                }
                d.note = "";
            } catch (Exception e) {
                d.note = "Conditions unavailable, check your internet";
            }
        }
    }

    private static long startOfDay(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    /** WMO weather codes, in words. */
    static String weather(int c) {
        if (c == 0) return "Clear";
        if (c <= 2) return "Partly cloudy";
        if (c == 3) return "Overcast";
        if (c == 45 || c == 48) return "Fog";
        if (c >= 51 && c <= 57) return "Drizzle";
        if (c >= 61 && c <= 67) return "Rain";
        if (c >= 71 && c <= 77) return "Snow";
        if (c >= 80 && c <= 82) return "Showers";
        if (c == 85 || c == 86) return "Snow showers";
        if (c >= 95) return "Thunderstorms";
        return "Mixed";
    }

    // ------------------------------------------------------------ storage

    static void save(Context c, List<Day> days) {
        JSONArray a = new JSONArray();
        try {
            for (Day d : days) {
                a.put(new JSONObject().put("title", d.title).put("loc", d.location).put("resort", d.resort)
                        .put("start", d.start).put("end", d.end).put("lat", d.lat).put("lon", d.lon)
                        .put("cond", d.cond).put("tmax", d.tMax).put("tmin", d.tMin).put("snow", d.snowCm)
                        .put("depth", d.depthCm).put("wind", d.windKmh).put("note", d.note));
            }
        } catch (Exception ignored) { }
        Store.sp(c).edit().putString("trip", a.toString()).putLong("tripAt", System.currentTimeMillis()).apply();
    }

    static List<Day> load(Context c) {
        List<Day> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(Store.sp(c).getString("trip", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Day d = new Day();
                d.title = o.optString("title", "");
                d.location = o.optString("loc", "");
                d.resort = o.has("resort") && !o.isNull("resort") ? o.optString("resort") : null;
                d.start = o.optLong("start");
                d.end = o.optLong("end");
                d.lat = o.optDouble("lat");
                d.lon = o.optDouble("lon");
                d.cond = o.optString("cond", "");
                d.tMax = o.optDouble("tmax");
                d.tMin = o.optDouble("tmin");
                d.snowCm = o.optDouble("snow");
                d.depthCm = o.optDouble("depth");
                d.windKmh = o.optDouble("wind");
                d.note = o.optString("note", "");
                out.add(d);
            }
        } catch (Exception ignored) { }
        return out;
    }
}
