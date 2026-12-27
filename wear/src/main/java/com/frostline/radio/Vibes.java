package com.frostline.radio;

import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.ArrayList;
import java.util.List;

/** Caller vibration patterns. "Morse initial" gives every friend a unique buzz automatically. */
final class Vibes {
    static final String[] NAMES = {"Morse initial", "Signature", "Heartbeat", "Triple tap",
            "Long buzz", "Rising", "Double long", "Woodpecker", "Silent"};
    static final int MORSE = 0, SILENT = 8;

    private static final long[][] T = {
            null,
            {0, 35, 55, 35, 90, 60, 20, 260},
            {0, 70, 90, 150},
            {0, 45, 70, 45, 70, 45},
            {0, 600},
            {0, 90, 90, 90, 90, 90},
            {0, 250, 120, 250},
            {0, 25, 35, 25, 35, 25, 35, 25, 35, 25, 35, 25},
            null,
    };
    private static final int[][] A = {
            null,
            {0, 255, 0, 255, 0, 90, 0, 255},
            {0, 200, 0, 255},
            {0, 255, 0, 255, 0, 255},
            {0, 255},
            {0, 50, 100, 150, 200, 255},
            {0, 255, 0, 255},
            {0, 255, 0, 255, 0, 255, 0, 255, 0, 255, 0, 255},
            null,
    };

    private static final String[] MORSE_CODE = {
            ".-", "-...", "-.-.", "-..", ".", "..-.", "--.", "....", "..", ".---", "-.-", ".-..", "--",
            "-.", "---", ".--.", "--.-", ".-.", "...", "-", "..-", "...-", ".--", "-..-", "-.--", "--..",
            "-----", ".----", "..---", "...--", "....-", ".....", "-....", "--...", "---..", "----."};

    private Vibes() { }

    static String morseFor(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        char ch = Character.toUpperCase(name.trim().charAt(0));
        if (ch >= 'A' && ch <= 'Z') return MORSE_CODE[ch - 'A'];
        if (ch >= '0' && ch <= '9') return MORSE_CODE[26 + ch - '0'];
        return null;
    }

    /** Friendly label, e.g. "Morse initial (S · · ·)". */
    static String label(int pattern, String name) {
        if (pattern == MORSE) {
            String m = morseFor(name);
            if (m == null) return NAMES[MORSE];
            return NAMES[MORSE] + " (" + Character.toUpperCase(name.trim().charAt(0)) + " "
                    + m.replace(".", "·").replace("-", "—") + ")";
        }
        return NAMES[Math.floorMod(pattern, NAMES.length)];
    }

    /** Plays the pattern; returns its length in ms. */
    static long play(Vibrator v, int pattern, String name) {
        pattern = Math.floorMod(pattern, NAMES.length);
        if (pattern == SILENT || v == null || !v.hasVibrator()) return 0;
        long[] t;
        int[] a;
        if (pattern == MORSE) {
            String m = morseFor(name);
            if (m == null) { t = T[1]; a = A[1]; }
            else {
                List<Long> tl = new ArrayList<>();
                List<Integer> al = new ArrayList<>();
                tl.add(0L); al.add(0);
                for (int i = 0; i < m.length(); i++) {
                    if (i > 0) { tl.add(70L); al.add(0); }
                    tl.add(m.charAt(i) == '.' ? 70L : 210L);
                    al.add(255);
                }
                t = new long[tl.size()];
                a = new int[al.size()];
                for (int i = 0; i < t.length; i++) { t[i] = tl.get(i); a[i] = al.get(i); }
            }
        } else { t = T[pattern]; a = A[pattern]; }
        v.vibrate(v.hasAmplitudeControl() ? VibrationEffect.createWaveform(t, a, -1)
                : VibrationEffect.createWaveform(t, -1));
        long sum = 0;
        for (long x : t) sum += x;
        return sum;
    }
}
