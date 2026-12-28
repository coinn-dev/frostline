package com.frostline.radio;

import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/** People I don't want to hear or see. Kept on my own devices, by the number their radio has. Any thread. */
final class Blocked {
    private static final int MOST = 200;
    private static volatile Map<Integer, String> now;
    private Blocked() { }

    static boolean has(SharedPreferences p, int id) { return all(p).containsKey(id); }

    /** Id and name, oldest first. */
    static Map<Integer, String> all(SharedPreferences p) {
        Map<Integer, String> m = now;
        return m != null ? m : (now = parse(p.getString("blocked", "")));
    }

    static synchronized void set(SharedPreferences p, int id, String name, boolean on) {
        Map<Integer, String> m = new LinkedHashMap<>(all(p));
        if (on) { m.put(id, name.replace('\n', ' ')); if (m.size() > MOST) m.remove(m.keySet().iterator().next()); } else m.remove(id);
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Integer, String> e : m.entrySet()) b.append(e.getKey()).append('|').append(e.getValue()).append('\n');
        keep(p, b.toString(), System.currentTimeMillis());
    }

    /** The list from my other device. Only a newer one counts. @return true if it was taken */
    static synchronized boolean take(SharedPreferences p, String text, long at) {
        if (at <= p.getLong("blockedTs", 0)) return false;
        keep(p, text, at);
        return true;
    }
    private static void keep(SharedPreferences p, String text, long at) { p.edit().putString("blocked", text).putLong("blockedTs", at).apply(); now = parse(text); }

    private static Map<Integer, String> parse(String s) {
        Map<Integer, String> m = new LinkedHashMap<>();
        for (String l : s.split("\n")) {
            int i = l.indexOf('|');
            if (i > 0) try { m.put(Integer.parseInt(l.substring(0, i)), l.substring(i + 1)); } catch (NumberFormatException ignored) { }
        }
        return m;
    }

    /** To my other device. */
    static void push(android.content.Context c, SharedPreferences p) {
        try {
            com.google.android.gms.wearable.PutDataMapRequest r = com.google.android.gms.wearable.PutDataMapRequest.create("/blocked");
            r.getDataMap().putString("text", p.getString("blocked", ""));
            r.getDataMap().putLong("ts", p.getLong("blockedTs", 0));
            com.google.android.gms.wearable.Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (RuntimeException ignored) { }               // no watch, no phone
    }

    static void forTests() { now = null; }
}
