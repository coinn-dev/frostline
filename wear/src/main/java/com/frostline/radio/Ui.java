package com.frostline.radio;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.Locale;

/**
 * Frostline design system: field equipment. Flat blocks, large legends, colours the rider picks (see {@link Look}).
 * Night mode replaces them all with red on black, which keeps night vision and draws the least power on OLED.
 */
final class Ui {
    static int BG, S1, S2, S3, LINE, EDGE, T1, T2, T3, ACCENT, ON_ACCENT, ACCENT_TEXT, LIVE, GRID, GRID_STRONG, MAP_BG;
    static boolean night, light, redKey;
    static int back;                                  // 0 topography, 1 grid, 2 plain
    static boolean gravity = true;                    // friends pull the grid. Off: straight lines

    static {
        apply(false, 0);
    }

    static void load(Context c) {
        back = Prefs.get(c, Prefs.BACKDROP);
        gravity = Prefs.get(c, Prefs.GRAVITY) == 1;
        if (topo == null && back == 0) {
            try (java.io.InputStream in = c.getResources().openRawResource(R.raw.topo)) {
                byte[] b = new byte[TN * TN];
                new java.io.DataInputStream(in).readFully(b);
                topo = b;
            } catch (java.io.IOException | RuntimeException ignored) { }
        }
        apply(Prefs.get(c, Prefs.DISPLAY) == 1, Prefs.get(c, Prefs.GROUND));
    }

    static void apply(boolean n, int ground) {
        redKey = !n && Look.redKey(ground);
        night = n;
        light = !n && Look.isLight(ground);
        if (!n) {
            int[] g = Look.ground(ground);
            BG = g[0]; S1 = g[1]; S2 = g[2]; S3 = g[3]; EDGE = g[4]; T1 = g[5]; T2 = g[6]; T3 = g[7]; GRID = g[8]; GRID_STRONG = g[9]; MAP_BG = g[10];
            LINE = (T1 & 0x00FFFFFF) | 0x1A000000;
            ACCENT = Look.key(ground);
            LIVE = 0xFFF03A2E;
        } else {
            BG = 0xFF000000; S1 = 0xFF1A0706; S2 = 0xFF2A0C0A; S3 = 0xFF3B110E; LINE = 0x33FF3B30; EDGE = 0xFF5A1A15;
            T1 = 0xFFFF5A4E; T2 = 0xFFD0453C; T3 = 0xFFA0352E; GRID = 0xFF46130F; GRID_STRONG = 0xFF74221B; MAP_BG = 0xFF000000;
            ACCENT = 0xFFFF3B30; LIVE = 0xFFFF3B30;
        }
        ON_ACCENT = Look.on(ACCENT);
        ACCENT_TEXT = night ? ACCENT : Look.asText(Look.asText(ACCENT, S1), BG);
    }

    /** The talk button follows the accent unless the rider gave it its own colour. */
    static int talkColor(Context c) {
        int i = Prefs.get(c, Prefs.TALK_COLOR);
        if (night) return S3;                                     // dim until you talk, so on-air stands out
        return i == 0 ? ACCENT : Look.accent(i - 1, Prefs.get(c, Prefs.GROUND));
    }

    /** In night mode every colour becomes a red of similar brightness. */
    static int tint(int c) {
        if (!night) return c;
        int l = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000;
        l = Math.max(60, Math.min(255, l));
        return Color.argb(Color.alpha(c), l, l * 22 / 100, l * 19 / 100);
    }

    static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface MONO = Typeface.create("monospace", Typeface.NORMAL);
    static final Typeface MONO_B = Typeface.create("monospace", Typeface.BOLD);
    /** Key legends: condensed bold caps, like lettering printed on a radio. */
    static final Typeface KEY = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    private static android.graphics.Bitmap backdrop;
    private static int bdW, bdH;
    private static int bdKey;

    /**
     * The background: real contour lines, a wavy grid, or nothing. Drawn once into a bitmap and reused,
     * so it costs nothing per frame.
     */
    static android.graphics.Bitmap backdrop(int w, int h) {
        if (w <= 0 || h <= 0 || back == 2) return null;
        int key = ((BG * 31 + GRID) * 31 + ACCENT) * 6 + back + (gravity ? 0 : 3);
        if (backdrop != null && bdW == w && bdH == h && bdKey == key) return backdrop;
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565);   // opaque: half the RAM of ARGB
        Canvas c = new Canvas(b);
        c.drawColor(BG);
        if (back == 0 && topo != null) {
            drawTopo(c, w, h);
            backdrop = b;
            bdW = w;
            bdH = h;
            bdKey = key;
            return b;
        }
        drawGrid(c, w, h, gravity ? PULL : new float[0][]);
        backdrop = b;
        bdW = w;
        bdH = h;
        bdKey = key;
        return b;
    }

    /** Where the grid is pulled: x, y, reach, strength, twist (all in half screens). Round the rim, so the pull shows past the key. */
    private static final float[][] PULL = {{-0.62f, -0.40f, 0.42f, 0.62f, 0.55f}, {0.66f, 0.42f, 0.46f, 0.66f, -0.50f}, {0.38f, -0.78f, 0.34f, -0.50f, 0.35f}, {-0.42f, 0.80f, 0.36f, -0.48f, 0.45f}};

    private static void bend(float[][] pull, float x, float y, float[] o) {
        float ox = x, oy = y;
        for (float[] m : pull) {
            float dx = x - m[0], dy = y - m[1], k = (float) Math.exp(-(dx * dx + dy * dy) / (2 * m[2] * m[2]));
            ox -= k * (m[3] * dx - m[4] * dy);
            oy -= k * (m[3] * dy + m[4] * dx);
        }
        o[0] = ox;
        o[1] = oy;
    }

    private static final int LINES = 20, STEPS = 90;      // lines each side of the middle, pieces in a line
    private static final float[][] segs = {new float[2 * 32 * STEPS * 4], new float[2 * 9 * STEPS * 4]};

    /** A square grid pulled out of shape. Every fifth line is stronger. A pull with a sixth number, a colour, tints the lines round it. */
    private static synchronized void drawGrid(Canvas c, int w, int h, float[][] pull) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        float[] o = new float[2];
        int[] n = new int[2];
        for (int dir = 0; dir < 2; dir++) for (int i = -LINES; i <= LINES; i++) {
            int kind = i % 5 == 0 ? 1 : 0;
            float a = i * 1.30f / LINES, px = 0, py = 0;
            for (int q = 0; q <= STEPS; q++) {
                float b = -1.30f + q * 2.60f / STEPS;
                bend(pull, dir == 0 ? a : b, dir == 0 ? b : a, o);
                float x = w / 2f * (1 + o[0]), y = h / 2f * (1 + o[1]);
                if (q > 0) { float[] g = segs[kind]; int k = n[kind]; g[k] = px; g[k + 1] = py; g[k + 2] = x; g[k + 3] = y; n[kind] = k + 4; }
                px = x; py = y;
            }
        }
        for (int pass = 0; pass < 2; pass++) {
            p.setColor(pass == 0 ? GRID : GRID_STRONG);
            p.setStrokeWidth(w / (pass == 0 ? 360f : 230f));
            c.drawLines(segs[pass], 0, n[pass], p);
        }
        for (float[] m : pull) if (m.length > 5) {
            int col = Float.floatToRawIntBits(m[5]) | 0xFF000000;
            float x = w / 2f * (1 + m[0]), y = h / 2f * (1 + m[1]), r = w / 2f * (0.34f + 0.34f * m[3]);
            p.setShader(new android.graphics.RadialGradient(x, y, r, new int[]{col, col & 0xFFFFFF | 0xC0000000, col & 0xFFFFFF}, new float[]{0, 0.45f, 1}, android.graphics.Shader.TileMode.CLAMP));
            for (int pass = 0; pass < 2; pass++) {
                p.setStrokeWidth(w / (pass == 0 ? 300f : 200f));
                float[] g = segs[pass];
                int from = -1;
                for (int i = 0; i <= n[pass]; i += 4) {
                    boolean in = i < n[pass] && Math.abs(g[i] - x) < r && Math.abs(g[i + 1] - y) < r;
                    if (in && from < 0) from = i;
                    if (!in && from >= 0) { c.drawLines(g, from, i - from, p); from = -1; }
                }
            }
            p.setShader(null);
        }
    }

    private static android.graphics.Bitmap living;
    private static float[][] livingPull = {};
    private static int livingKey;
    private static long livingAt;

    /**
     * The talk screen's grid, pulled down where friends are. Redrawn only once somebody has clearly moved, and never more
     * than a few times a second: the wrist turns far more often than that matters.
     * @return the ordinary backdrop if there is no grid or nobody to show
     */
    static android.graphics.Bitmap backdrop(int w, int h, float[][] pull, boolean saver) {
        if (back != 1 || !gravity || pull.length == 0 || w <= 0 || h <= 0) return backdrop(w, h);
        int key = (BG * 31 + GRID) * 31 + w;
        long now = android.os.SystemClock.uptimeMillis();
        boolean fresh = living != null && livingKey == key, moved = !fresh || pull.length != livingPull.length;
        if (!moved) for (int i = 0; i < pull.length && !moved; i++)
            moved = Math.hypot(pull[i][0] - livingPull[i][0], pull[i][1] - livingPull[i][1]) > 0.05 || Math.abs(pull[i][3] - livingPull[i][3]) > 0.06
                    || Float.floatToRawIntBits(pull[i][5]) != Float.floatToRawIntBits(livingPull[i][5]);
        if (fresh && (!moved || now - livingAt < (saver ? 1_500 : 250))) return living;
        if (!fresh) living = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGB_565);
        Canvas c = new Canvas(living);
        c.drawColor(BG);
        drawGrid(c, w, h, pull);
        livingPull = pull;
        livingKey = key;
        livingAt = now;
        return living;
    }

    /** The same backdrop as a Drawable, for list screens. */
    static android.graphics.drawable.Drawable backdropDrawable() {
        return new android.graphics.drawable.Drawable() {
            @Override public void draw(Canvas c) {
                android.graphics.Rect r = getBounds();
                android.graphics.Bitmap b = backdrop(r.width(), r.height());
                if (b != null) c.drawBitmap(b, r.left, r.top, null); else c.drawColor(BG);
            }
            @Override public void setAlpha(int a) { }
            @Override public void setColorFilter(android.graphics.ColorFilter f) { }
            @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
        };
    }

    /** A rider: their colour and initial. The same mark on the talk screen and the map. */
    static void person(Canvas c, Paint p, float x, float y, float r, int color, String initial, boolean near) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(BG);                                       // a gap, so it stands clear of whatever is behind it
        c.drawCircle(x, y, r * 1.28f, p);
        p.setColor(near ? color : S1);
        c.drawCircle(x, y, r, p);
        if (!near) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(r * 0.24f);
            p.setColor(color);
            c.drawCircle(x, y, r * 0.88f, p);
        }
        text(c, p, initial, x, y, r * (initial.length() > 1 ? 1.0f : 1.25f), near ? onColor(color) : T1, KEY, r * 1.7f);
    }

    private static final Path PATH = new Path();
    private static final RectF RF = new RectF();

    private Ui() { }

    // ------------------------------------------------------------ formats

    /** Channel plate, like a lift-tower number. */
    static String ch(int c) { return String.format(Locale.US, "CH %02d", c); }

    /** Callsign: the rider's name as a short code. */
    static String call(String name) {
        String n = name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
        return n.length() > 10 ? n.substring(0, 10) : n;
    }

    static String brg(double deg) { return String.format(Locale.US, "%03d°", Math.round((deg + 360) % 360) % 360); }

    static String dist(double m) {
        return m < 1000 ? Math.round(m / 10) * 10 + " m" : String.format(Locale.US, "%.1f km", m / 1000);
    }

    static double meters(double la1, double lo1, double la2, double lo2) {
        double kx = 111320 * Math.cos(Math.toRadians((la1 + la2) / 2));
        double dx = (lo2 - lo1) * kx, dy = (la2 - la1) * 110540;
        return Math.sqrt(dx * dx + dy * dy);
    }

    static double bearing(double la1, double lo1, double la2, double lo2) {
        double kx = Math.cos(Math.toRadians((la1 + la2) / 2));
        return Math.toDegrees(Math.atan2((lo2 - lo1) * kx, la2 - la1));
    }

    static int onColor(int fill) { return night ? (Look.lum(fill) > 0.12 ? 0xFF000000 : T1) : Look.on(fill); }

    // ------------------------------------------------------------ topography

    private static final int TN = 56;
    private static byte[] topo;                       // real ground: 4 x 4 km of the range above Thredbo

    private static float ground(float x, float y) {
        int xi = Math.max(0, Math.min(TN - 1, (int) Math.floor(x))), yi = Math.max(0, Math.min(TN - 1, (int) Math.floor(y)));
        return topo[yi * TN + xi] & 0xFF;
    }

    private static float cubic(float a, float b, float c, float d, float t) {
        return b + 0.5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
    }

    /** The mountain behind the buttons: faint height shading in your main colour, contour lines, every fifth one stronger. */
    private static void drawTopo(Canvas c, int w, int h) {
        int n = 150;
        float[] g = new float[n * n], row = new float[4];
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            float gx = 1 + x * (TN - 3f) / (n - 1), gy = 1 + y * (TN - 3f) / (n - 1), fx = gx - (int) gx, fy = gy - (int) gy;
            for (int k = 0; k < 4; k++) {
                float yy = (int) gy - 1 + k;
                row[k] = cubic(ground((int) gx - 1, yy), ground((int) gx, yy), ground((int) gx + 1, yy), ground((int) gx + 2, yy), fx);
            }
            g[y * n + x] = cubic(row[0], row[1], row[2], row[3], fy);
        }
        int[] px = new int[n * n], ramp = new int[256];
        for (int i = 0; i < 256; i++) ramp[i] = Look.mix(BG, night || BG == 0xFF000000 ? ACCENT : 0xFFFFFFFF, (night ? 0.10f : light ? 0.45f : 0.16f) * i / 255f * i / 255f);
        for (int i = 0; i < px.length; i++) px[i] = ramp[Math.max(0, Math.min(255, Math.round(g[i])))];
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(android.graphics.Bitmap.createBitmap(px, n, n, android.graphics.Bitmap.Config.ARGB_8888), null, new RectF(0, 0, w, h), p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        float sx = w / (n - 1f), sy = h / (n - 1f), step = 255f / 26;
        int line = GRID, strong = GRID_STRONG;
        float[] e = new float[8];
        for (int pass = 0; pass < 2; pass++) {
            p.setColor(pass == 0 ? line : strong);
            p.setStrokeWidth(w / (pass == 0 ? 330f : 200f));
            for (int y = 0; y < n - 1; y++) for (int x = 0; x < n - 1; x++) {
                float a = g[y * n + x], b = g[y * n + x + 1], d = g[(y + 1) * n + x], q = g[(y + 1) * n + x + 1];
                int lo = (int) Math.ceil(Math.min(Math.min(a, b), Math.min(d, q)) / step), hi = (int) Math.floor(Math.max(Math.max(a, b), Math.max(d, q)) / step);
                for (int l = lo; l <= hi; l++) {
                    if ((l % 5 == 0) != (pass == 1)) continue;
                    float v = l * step;
                    int k = 0;
                    if ((a < v) != (b < v)) { e[k++] = x + (v - a) / (b - a); e[k++] = y; }
                    if ((b < v) != (q < v)) { e[k++] = x + 1; e[k++] = y + (v - b) / (q - b); }
                    if ((d < v) != (q < v)) { e[k++] = x + (v - d) / (q - d); e[k++] = y + 1; }
                    if ((a < v) != (d < v)) { e[k++] = x; e[k++] = y + (v - a) / (d - a); }
                    for (int m = 0; m + 3 < k; m += 4) c.drawLine(e[m] * sx, e[m + 1] * sy, e[m + 2] * sx, e[m + 3] * sy, p);
                }
            }
        }
    }

    // ------------------------------------------------------------ markers

    /** Friend marker: a diamond, like a unit symbol. */
    static void diamond(Canvas c, Paint p, float x, float y, float s, int fill, int edge) {
        PATH.reset();
        PATH.moveTo(x, y - s); PATH.lineTo(x + s, y); PATH.lineTo(x, y + s); PATH.lineTo(x - s, y); PATH.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawPath(PATH, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(2f, s * 0.22f));
        p.setColor(edge);
        c.drawPath(PATH, p);
    }

    /** Small solid triangle pointing at angle (deg, 0 = up). */
    static void pointer(Canvas c, Paint p, float x, float y, float s, double deg, int color) {
        double a = Math.toRadians(deg);
        float sx = (float) Math.sin(a), cy = (float) -Math.cos(a);
        PATH.reset();
        PATH.moveTo(x + sx * s, y + cy * s);
        PATH.lineTo(x - sx * s * 0.6f - cy * s * 0.7f, y - cy * s * 0.6f + sx * s * 0.7f);
        PATH.lineTo(x - sx * s * 0.6f + cy * s * 0.7f, y - cy * s * 0.6f - sx * s * 0.7f);
        PATH.close();
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        c.drawPath(PATH, p);
    }

    // ------------------------------------------------------------ line icons

    private static void stroke(Paint p, int color, float s) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.5f, s * 0.11f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
    }

    /** Which way next: -1 left, 0 straight on, 1 right. */
    static void turn(Canvas c, Paint p, float x, float y, float s, int color, int way) {
        stroke(p, color, s * 1.5f);
        float h = s / 2, d = way < 0 ? -1 : 1;
        PATH.reset();
        if (way == 0) { PATH.moveTo(x, y + h); PATH.lineTo(x, y - h * 0.9f); PATH.moveTo(x - h * 0.6f, y - h * 0.3f); PATH.lineTo(x, y - h * 0.95f); PATH.lineTo(x + h * 0.6f, y - h * 0.3f); }
        else {
            PATH.moveTo(x - d * h * 0.6f, y + h); PATH.lineTo(x - d * h * 0.6f, y - h * 0.05f); PATH.quadTo(x - d * h * 0.6f, y - h * 0.45f, x - d * h * 0.2f, y - h * 0.45f); PATH.lineTo(x + d * h * 0.85f, y - h * 0.45f);
            PATH.moveTo(x + d * h * 0.3f, y - h); PATH.lineTo(x + d * h * 0.9f, y - h * 0.45f); PATH.lineTo(x + d * h * 0.3f, y + h * 0.1f);
        }
        c.drawPath(PATH, p);
    }

    static void lock(Canvas c, Paint p, float x, float y, float s, int color) {
        stroke(p, color, s);
        float h = s / 2;
        RF.set(x - h * 0.7f, y - h * 0.1f, x + h * 0.7f, y + h);
        c.drawRoundRect(RF, h * 0.18f, h * 0.18f, p);
        RF.set(x - h * 0.42f, y - h * 0.9f, x + h * 0.42f, y + h * 0.1f);
        c.drawArc(RF, 180, 180, false, p);
        c.drawLine(x - h * 0.42f, y - h * 0.4f, x - h * 0.42f, y - h * 0.1f, p);
        c.drawLine(x + h * 0.42f, y - h * 0.4f, x + h * 0.42f, y - h * 0.1f, p);
    }

    static void chevron(Canvas c, Paint p, float x, float y, float s, int color, int dir) {
        stroke(p, color, s);
        float h = s / 2;
        PATH.reset();
        if (dir < 0) { PATH.moveTo(x + h * 0.3f, y - h * 0.6f); PATH.lineTo(x - h * 0.3f, y); PATH.lineTo(x + h * 0.3f, y + h * 0.6f); }
        else if (dir > 0) { PATH.moveTo(x - h * 0.3f, y - h * 0.6f); PATH.lineTo(x + h * 0.3f, y); PATH.lineTo(x - h * 0.3f, y + h * 0.6f); }
        else { PATH.moveTo(x - h * 0.5f, y - h * 0.25f); PATH.lineTo(x, y + h * 0.25f); PATH.lineTo(x + h * 0.5f, y - h * 0.25f); }
        c.drawPath(PATH, p);
    }

    static void download(Canvas c, Paint p, float x, float y, float s, int color) {
        stroke(p, color, s);
        float h = s / 2;
        c.drawLine(x, y - h, x, y + h * 0.3f, p);
        PATH.reset();
        PATH.moveTo(x - h * 0.45f, y - h * 0.1f);
        PATH.lineTo(x, y + h * 0.35f);
        PATH.lineTo(x + h * 0.45f, y - h * 0.1f);
        c.drawPath(PATH, p);
        c.drawLine(x - h * 0.8f, y + h, x + h * 0.8f, y + h, p);
    }

    static void crosshair(Canvas c, Paint p, float x, float y, float s, int color) {
        stroke(p, color, s);
        float h = s / 2;
        c.drawCircle(x, y, h * 0.6f, p);
        c.drawLine(x, y - h, x, y - h * 0.75f, p);
        c.drawLine(x, y + h * 0.75f, x, y + h, p);
        c.drawLine(x - h, y, x - h * 0.75f, y, p);
        c.drawLine(x + h * 0.75f, y, x + h, y, p);
    }

    static void plusMinus(Canvas c, Paint p, float x, float y, float s, int color, boolean plus) {
        stroke(p, color, s);
        float h = s / 2;
        c.drawLine(x - h * 0.6f, y, x + h * 0.6f, y, p);
        if (plus) c.drawLine(x, y - h * 0.6f, x, y + h * 0.6f, p);
    }

    /** Centred text, shrunk to fit maxW. Returns drawn width. */
    static float text(Canvas c, Paint p, String t, float x, float y, float size, int color, Typeface tf, float maxW) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setTypeface(tf);
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        float w = p.measureText(t);
        if (maxW > 0 && w > maxW) { p.setTextSize(size * maxW / w); w = maxW; }
        c.drawText(t, x, y + p.getTextSize() * 0.35f, p);
        return w;
    }
}
