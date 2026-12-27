package com.frostline.radio;

import android.graphics.Color;

/** The colours you can pick. The same file is used by the watch and the phone, so an index means the same on both. */
final class Look {
    /**
     * One colour sets everything. Backgrounds stay neutral, near black or near white, with a soft tint of it; the keys
     * carry the full colour, tuned separately for dark and light. Saved by position: add new ones at the end.
     */
    static final String[] BASE_NAMES = {"Mono", "Grey", "Green", "Teal", "Blue", "Indigo", "Purple", "Pink", "Red", "Orange", "Olive", "Gold", "Lime", "Mint", "Cyan", "Sky", "Lavender", "Magenta", "Rose", "Coral", "Amber", "Yellow", "Sand", "Ice"};
    private static final int[] KEY_DARK = {0xFFFFFFFF, 0xFFA9B4C0, 0xFF2BE080, 0xFF14D9C4, 0xFF4D94FF, 0xFF7C8CFF, 0xFFA974FF, 0xFFFF6FB5, 0xFFFF4D4D, 0xFFFF7A1A, 0xFFB5C334, 0xFFFFC21A, 0xFFB4F02A, 0xFF6FF0B8, 0xFF1FD6F5, 0xFF5CC2FF, 0xFFC4A8FF, 0xFFFF4FD8, 0xFFFF7A8A, 0xFFFF8061, 0xFFFFA01F, 0xFFFFE32E, 0xFFE3C79A, 0xFFBFE6FF};
    private static final int[] KEY_LIGHT = {0xFF14171A, 0xFF55606C, 0xFF087A3E, 0xFF00857A, 0xFF1560E8, 0xFF3A3FD4, 0xFF7A2BE8, 0xFFD61F7E, 0xFFD91E2E, 0xFFF26200, 0xFF6B7600, 0xFFF0AE00, 0xFF6FA800, 0xFF0B7A5C, 0xFF00779A, 0xFF0A78CC, 0xFF6F55C9, 0xFFC014A0, 0xFFC93A52, 0xFFD03A1A, 0xFFF28C00, 0xFFF5CC00, 0xFF8F6B3A, 0xFF3B7C9E};
    /** The order to show them in: round the colour wheel, neutrals last. */
    static final int[] ORDER = {8, 19, 9, 20, 11, 21, 12, 10, 2, 13, 3, 14, 15, 4, 5, 6, 16, 17, 7, 18, 22, 23, 1, 0};

    static int key(int id) { return (isLight(id) ? KEY_LIGHT : KEY_DARK)[base(id)]; }

    /** For the picker, in ORDER. */
    static int[] keys(boolean light) {
        int[] o = new int[ORDER.length];
        for (int i = 0; i < o.length; i++) o[i] = (light ? KEY_LIGHT : KEY_DARK)[ORDER[i]];
        return o;
    }

    static String[] names() {
        String[] o = new String[ORDER.length];
        for (int i = 0; i < o.length; i++) o[i] = BASE_NAMES[ORDER[i]];
        return o;
    }

    /** Where this look's colour sits in ORDER. */
    static int place(int id) {
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i] == base(id)) return i;
        return 0;
    }

    /** Red keys would hide that you are on air, so there the talk key turns white (or black) instead. */
    static boolean redKey(int id) { int b = base(id); return b == 8 || b == 18 || b == 19; }      // Red, Rose, Coral

    private static final int NEW = 32;                    // saved values below this are from versions up to 3.5

    /** The saved value for a base colour and mode. */
    static int id(int base, boolean light) { return NEW + base * 2 + (light ? 1 : 0); }

    private static int norm(int id) {
        if (id >= NEW) return id - NEW;
        return new int[]{18, 2, 20, 10, 19}[Math.floorMod(id, 5)];    // Black was orange on black; then Graphite, Olive, Navy, Light
    }

    static int base(int id) { return (norm(id) >> 1) % BASE_NAMES.length; }

    static boolean isLight(int id) { return (norm(id) & 1) == 1; }

    static String groundName(int id) { return BASE_NAMES[base(id)] + (isLight(id) ? ", light" : ", dark"); }

    private static final int K = 0xFF000000, W = 0xFFFFFFFF;
    static final String[] ACCENT_NAMES = {"Orange", "Yellow", "Green", "Cyan", "Blue", "Pink", "Red", "Mono"};
    static final int[] ACCENTS = {0xFFFF7A1A, 0xFFFFC800, 0xFF35C46A, 0xFF22C3E0, 0xFF4A94FF, 0xFFFF6BA8, 0xFFFF4F42, 0xFFF4F5F6};

    private Look() { }

    /** BG, S1, S2, S3, EDGE, T1, T2, T3, pattern line, pattern strong line, map ground */
    static int[] ground(int id) {
        int key = key(id);
        if (isLight(id)) {
            int bg = mix(0xFFF6F7F8, key, 0.075f), ink = mix(key, K, 0.12f);
            return new int[]{bg, W, mix(0xFFDCE0E4, key, 0.12f), mix(0xFFC8CDD3, key, 0.14f), mix(0xFF8A929A, key, 0.22f), mix(0xFF101214, key, 0.05f),
                    mix(0xFF3A4047, key, 0.08f), mix(0xFF565D65, key, 0.08f), mix(bg, ink, 0.40f), mix(bg, ink, 0.78f), mix(0xFFF8F9FA, key, 0.03f)};
        }
        if (base(id) == 0) return new int[]{K, 0xFF17191C, 0xFF272A2E, 0xFF373B40, 0xFF4A4F56, 0xFFF4F5F6, 0xFFB6BBC1, 0xFF8A9097, 0xFF4B5056, 0xFF858B92, K};
        int bg = mix(0xFF08090B, key, 0.055f);
        return new int[]{bg, mix(0xFF15171A, key, 0.08f), mix(0xFF24272B, key, 0.11f), mix(0xFF34383D, key, 0.14f), mix(0xFF4A4F56, key, 0.25f), 0xFFF6F7F8,
                mix(0xFFC0C5CB, key, 0.14f), mix(0xFF969CA3, key, 0.14f), mix(bg, key, 0.30f), mix(bg, key, 0.62f), mix(0xFF040506, key, 0.035f)};
    }

    /** Mono is white on dark backgrounds and black on the light one. */
    static int accent(int i, int ground) {
        int k = Math.floorMod(i, ACCENTS.length);
        return k == 7 ? ground(ground)[5] : ACCENTS[k];
    }

    static double lum(int c) {
        double[] v = {Color.red(c) / 255.0, Color.green(c) / 255.0, Color.blue(c) / 255.0};
        for (int i = 0; i < 3; i++) v[i] = v[i] <= 0.03928 ? v[i] / 12.92 : Math.pow((v[i] + 0.055) / 1.055, 2.4);
        return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2];
    }

    static double contrast(int a, int b) {
        double x = lum(a), y = lum(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
    }

    /** Black or white, whichever reads better on this fill. */
    static int on(int fill) { return contrast(fill, 0xFF0C0D0E) >= contrast(fill, 0xFFFFFFFF) ? 0xFF0C0D0E : 0xFFFFFFFF; }

    /** The accent as text: darkened on light backgrounds until it is readable. */
    static int asText(int c, int bg) {
        for (int i = 0; i < 12 && contrast(c, bg) < 4.5; i++) c = lum(bg) > 0.4 ? mix(c, 0xFF000000, 0.12f) : mix(c, 0xFFFFFFFF, 0.12f);
        return c;
    }

    static int mix(int a, int b, float t) {
        return Color.rgb(Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }
}
