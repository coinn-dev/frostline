package com.frostline.radio;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Everybody's day side by side: top speed, runs, metres down. Watches that record a day tell the group. */
final class DayBoard {
    static final class Day { int id, kmh, runs, down; float km; String name; }
    private DayBoard() { }

    private static int stamp() { return Calendar.getInstance().get(Calendar.DAY_OF_YEAR); }

    /** The date travels in the id, so a message that waited in the mailbox overnight isn't taken for today. */
    static Note note(String name, float kmh, int runs, double down, double metres) {
        int about = clip(down, 32_767) << 17 | clip(kmh, 255) << 9 | clip(metres / 200, 511);
        return new Note(Note.DAY, stamp() << 23 | new Random().nextInt(1 << 23), about, Math.min(255, runs), 0, Double.NaN, Double.NaN, name);
    }
    private static int clip(double v, int most) { return (int) Math.max(0, Math.min(most, Math.round(v))); }

    /** @return false if it is from another day */
    static boolean take(SharedPreferences p, int id, Note n) {
        if (n.id >>> 23 != stamp()) return false;
        List<Day> l = list(p);
        l.removeIf(d -> d.id == id);
        Day d = new Day();
        d.id = id; d.name = n.name.replace('|', ' ').replace('\n', ' '); d.runs = n.value;
        d.down = n.about >>> 17; d.kmh = n.about >>> 9 & 255; d.km = (n.about & 511) / 5f;
        l.add(d);
        keep(p, l);
        return true;
    }

    /** The same list from another of my devices. */
    static void merge(SharedPreferences p, String other) {
        List<Day> l = list(p), o = parse(other);
        for (Day d : o) { l.removeIf(q -> q.id == d.id); l.add(d); }
        if (!o.isEmpty()) keep(p, l);
    }

    private static void keep(SharedPreferences p, List<Day> l) {
        StringBuilder b = new StringBuilder().append(stamp());
        for (Day q : l) b.append('\n').append(q.id).append('|').append(q.name).append('|').append(q.kmh).append('|').append(q.runs).append('|').append(q.down).append('|').append(q.km);
        p.edit().putString("dayBoard", b.toString()).apply();
    }

    /** Today, most metres down first. */
    static List<Day> list(SharedPreferences p) { return parse(p.getString("dayBoard", "")); }
    private static List<Day> parse(String kept) {
        List<Day> l = new ArrayList<>();
        String[] s = kept.split("\n");
        if (!s[0].equals(String.valueOf(stamp()))) return l;
        for (int i = 1; i < s.length; i++) try {
            String[] q = s[i].split("\\|");
            Day d = new Day();
            d.id = Integer.parseInt(q[0]); d.name = q[1]; d.kmh = Integer.parseInt(q[2]); d.runs = Integer.parseInt(q[3]); d.down = Integer.parseInt(q[4]); d.km = Float.parseFloat(q[5]);
            l.add(d);
        } catch (RuntimeException ignored) { }
        l.sort((a, b) -> b.down - a.down);
        return l;
    }

    /** The headlines: name, what, how much. */
    static List<String[]> best(List<Day> l, boolean miles) {
        List<String[]> o = new ArrayList<>();
        if (l.isEmpty()) return o;
        Day a = l.get(0), b = l.get(0), c = l.get(0);
        for (Day d : l) { if (d.kmh > a.kmh) a = d; if (d.runs > b.runs) b = d; if (d.down > c.down) c = d; }
        o.add(new String[]{a.name, "Fastest", speed(a.kmh, miles)});
        o.add(new String[]{b.name, "Most runs", String.valueOf(b.runs)});
        o.add(new String[]{c.name, "Most vertical", down(c.down, miles)});
        return o;
    }
    static String speed(int kmh, boolean miles) { return miles ? Math.round(kmh * 0.621371f) + " mph" : kmh + " km/h"; }
    static String down(int m, boolean miles) { return miles ? String.format(Locale.US, "%,d ft", Math.round(m * 3.28084)) : String.format(Locale.US, "%,d m", m); }
}
