package com.frostline.radio;

import java.security.SecureRandom;

/** The group code: made strong, tidied up, judged. Digits only when we make it, so it can be typed on a watch. */
final class Code {
    static final int MIN = 6, MOST = 16;

    /** 16 digits: ten million billion of them. A fast computer that tries six digits in seconds needs centuries. */
    static String make() {
        SecureRandom r = new SecureRandom();
        while (true) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < MOST; i++) b.append((char) ('0' + r.nextInt(10)));
            if (!weak(b.toString())) return b.toString();
        }
    }

    /** "1234 5678" and "1234-5678" are 12345678. Anything with letters stays as typed. */
    static String clean(String s) {
        String t = s.trim(), d = t.replaceAll("[\\s-]", "");
        return d.matches("[0-9]+") ? d : t;
    }

    /** Could be guessed from a recording by somebody who wants to. */
    static boolean weak(String s) {
        int kinds = (s.matches(".*[0-9].*") ? 10 : 0) + (s.matches(".*[a-z].*") ? 26 : 0) + (s.matches(".*[A-Z].*") ? 26 : 0) + (s.matches(".*[^0-9a-zA-Z].*") ? 10 : 0);
        return s.length() * Math.log(Math.max(2, kinds)) / Math.log(2) < 39.5 || s.chars().distinct().count() < 5 || "0123456789012345678901234567890".contains(s) || "98765432109876543210987654321".contains(s);
    }

    /** 1234 5678 1234 5678 */
    static String show(String s) { return s.matches("[0-9]{11,}") ? s.replaceAll("(.{4})(?=.)", "$1 ") : s; }

    private Code() { }
}
