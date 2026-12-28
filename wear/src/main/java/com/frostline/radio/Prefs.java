package com.frostline.radio;

import android.content.Context;
import android.content.SharedPreferences;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Every setting, profile field and caller in one place. All options are stored as an index. */
final class Prefs {
    // profile
    static final String NAME = "name", ID = "id", COLOR = "color", SPORT = "sport",
            PROFILE_SET = "profileSet", PROFILE_TS = "profileTs";
    // radio + button
    static final String CH = "ch", MODE = "pttMode", SIZE = "btnSize", LABEL = "label",
            GLOVE = "glove", DELAY = "pressDelay", MAXTALK = "maxTalk", HAPTIC = "haptic",
            TALK_TONE = "talkTone", END_TONE = "endTone", MIC = "micBoost", WIND = "wind", NOISE = "noiseCut", SPEAKER = "speaker",
            VOICE = "voiceLevel", KEEP_ON = "keepOn", LAUNCH_TALK = "launchTalk", DEF_VIBE = "defVibe";
    // slopes
    static final String GPS_RATE = "gpsRate", SHARE_POS = "sharePos", UNITS = "units", AUTO_SEND = "autoSend";
    // group
    static final String RELAY = "relay", AUTO_REPLY = "autoReply";
    static final String DISPLAY = "display", POWER = "power";
    static final String GROUND = "ground", ACCENT = "accent", TALK_COLOR = "talkColor", BACKDROP = "background", GRAVITY = "gravity", CATCH_UP = "catchUp", ALOUD = "aloud", DETAIL = "mapDetail", ZELLO = "zelloOn", RADIO_ON = "radioOn", DATA = "mobileData", AI_SLOW = "aiSlow", HARDEST = "hardest", CLOSE = "liftsClose";

    static final int[] DELAY_MS = {0, 150, 300, 500};
    static final int[] MAXTALK_S = {15, 30, 60, 120, 0};   // 0 = no limit
    static final int[] GPS_MS = {1000, 3000, 5000};
    static final int[] MIC_X = {1, 2, 3, 4};
    static final float[] SIZE_F = {0.40f, 0.47f, 0.53f, 0.58f};
    /** Average level to aim for, and the most a quiet voice may be amplified to get there. */
    static final float[] VOICE_TARGET = {3500f, 6500f, 10000f, 14000f}, VOICE_GAIN = {4f, 10f, 18f, 30f};

    static final int[] COLORS = {0xFF29B6F6, 0xFFFF7043, 0xFF66BB6A, 0xFFFFCA28,
            0xFFAB47BC, 0xFFEC407A, 0xFF26C6DA, 0xFFF5F5F5};
    static final String[] COLOR_NAMES = {"Ice blue", "Orange", "Green", "Yellow", "Purple", "Pink", "Teal", "White"};
    static final String[] SPORTS = {"Snowboard", "Ski"};

    private Prefs() { }

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences("frost", Context.MODE_PRIVATE);
    }

    static int def(String k) {
        switch (k) {
            case CH: return 1;
            case MIC: return 2;
            case VOICE: return 3;
            case NOISE: case DATA: return 2;
            case SIZE: return 3;
            case MAXTALK: return 3;
            case HAPTIC: case TALK_TONE: case END_TONE: case WIND:
            case HARDEST: case GPS_RATE: case SHARE_POS: case AUTO_SEND: case RELAY: case AUTO_REPLY: case BACKDROP: case GRAVITY: case CATCH_UP: case ALOUD: return 1;
            default: return 0;
        }
    }

    static int get(Context c, String k) { return sp(c).getInt(k, def(k)); }

    static void put(Context c, String k, int v) { sp(c).edit().putInt(k, v).apply(); }

    // ------------------------------------------------------------ profile

    static int myId(Context c) {
        int id = sp(c).getInt(ID, 0);
        if (id == 0) {
            id = new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1;
            sp(c).edit().putInt(ID, id).apply();
        }
        return id;
    }

    static String myName(Context c) { return sp(c).getString(NAME, "Rider " + (myId(c) % 1000)); }

    static int myColorIdx(Context c) { return Math.floorMod(get(c, COLOR), COLORS.length); }

    static int mySport(Context c) { return Math.floorMod(get(c, SPORT), SPORTS.length); }

    static void saveProfile(Context c, String name, int colorIdx, int sport, long ts) {
        sp(c).edit().putString(NAME, name).putInt(COLOR, colorIdx).putInt(SPORT, sport)
                .putBoolean(PROFILE_SET, true).putLong(PROFILE_TS, ts).apply();
    }

    static String label(Context c) {
        String l = sp(c).getString(LABEL, "");
        if (l.isEmpty()) l = get(c, MODE) == 1 ? "Tap to talk" : "Hold to talk";
        return l;
    }

    /** 0 = no limit. */
    static long maxTalkMs(Context c) { return MAXTALK_S[Math.floorMod(get(c, MAXTALK), MAXTALK_S.length)] * 1000L; }

    /** Maximum battery saving: gentler Bluetooth, slower GPS and position sharing. */
    static boolean saver(Context c) { return low || get(c, POWER) == 1; }
    static volatile boolean low;                             // 30 % or less: saves by itself until it is charged

    static int gpsMs(Context c) { return saver(c) ? GPS_MS[2] : GPS_MS[get(c, GPS_RATE)]; }

    // ------------------------------------------------------------ callers

    static void saveContact(Context c, int id, String name, int colorIdx, int sport) {
        SharedPreferences s = sp(c);
        Set<String> set = new HashSet<>(s.getStringSet("contacts", Collections.emptySet()));
        set.add(String.valueOf(id));
        s.edit().putStringSet("contacts", set).putString("cn_" + id, name)
                .putInt("cc_" + id, colorIdx).putInt("cs_" + id, sport).apply();
    }

    static List<Integer> contacts(Context c) {
        List<Integer> l = new ArrayList<>();
        for (String s : sp(c).getStringSet("contacts", Collections.emptySet())) {
            try { l.add(Integer.parseInt(s)); } catch (NumberFormatException ignored) { }
        }
        l.sort((a, b) -> contactName(c, a).compareToIgnoreCase(contactName(c, b)));
        return l;
    }

    static void forgetContacts(Context c) {
        SharedPreferences.Editor e = sp(c).edit();
        for (int id : contacts(c)) e.remove("cn_" + id).remove("cc_" + id).remove("cs_" + id).remove("cv_" + id);
        e.remove("contacts").apply();
    }

    static String contactName(Context c, int id) { return sp(c).getString("cn_" + id, "Friend"); }

    static int vibeFor(Context c, int id) {
        int def = get(c, DEF_VIBE);
        return id == 0 ? def : sp(c).getInt("cv_" + id, def);
    }

    static void setVibe(Context c, int id, int v) { sp(c).edit().putInt("cv_" + id, v).apply(); }

    // ------------------------------------------------------------ units

    static boolean imperial(Context c) { return get(c, UNITS) == 1; }

    static String speedNum(Context c, float kmh) {
        return String.valueOf(Math.round(imperial(c) ? kmh * 0.621371f : kmh));
    }

    static String speedUnit(Context c) { return imperial(c) ? "mph" : "km/h"; }

    static String dist(Context c, double m) {
        if (imperial(c)) return String.format(Locale.US, "%.1f mi", m / 1609.34);
        return m < 1000 ? Math.round(m) + " m" : String.format(Locale.US, "%.1f km", m / 1000);
    }

    static String vert(Context c, double m) {
        if (imperial(c)) return String.format(Locale.US, "%,d ft", Math.round(m * 3.28084));
        return String.format(Locale.US, "%,d m", Math.round(m));
    }

    static String code(Context c) { return sp(c).getString("groupCode", ""); }

    /** Saves a group code, or none. Slow: call off the main thread. */
    static void setCode(Context c, String code) throws java.security.GeneralSecurityException {
        String k = code.isEmpty() ? "" : android.util.Base64.encodeToString(Seal.derive(code), android.util.Base64.NO_WRAP);
        sp(c).edit().putString("groupCode", code).putString("groupKey", k).commit();
    }

    static Seal seal(Context c) {
        String k = sp(c).getString("groupKey", "");
        return k.isEmpty() ? null : Seal.of(android.util.Base64.decode(k, android.util.Base64.NO_WRAP));
    }
}
