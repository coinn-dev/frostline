package com.frostline.radio;

import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.wear.tiles.TileService;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester;

/** What Frostline shows outside the app: the tile beside the watch face and the shortcut on it. Main thread. */
final class Faces {
    /** The radio as the outside sees it. */
    static final class Now {
        boolean on;
        int near, missed, app, dot;
        RadioService.Person[] people = new RadioService.Person[0];

        static Now of(Context c) {
            Now n = new Now();
            Ui.load(c);
            n.app = Ui.tint(Look.key(Look.id(Look.base(Prefs.get(c, Prefs.GROUND)), false)));      // the logo's ground is always dark
            n.dot = Ui.tint(Prefs.COLORS[Math.floorMod(Prefs.myColorIdx(c), Prefs.COLORS.length)]);
            RadioService s = RadioService.get();
            if (s == null || !s.isOn()) return n;
            RadioService.Snapshot z = s.snapshot();
            n.on = true;
            n.near = z.peers == 0 ? 0 : Math.max(z.peers, z.people.length);
            if (z.peers > 0) n.people = z.people;
            n.missed = s.group.catchUp.unheard();
            return n;
        }
        String title() { return !on ? "Radio off" : near == 0 ? "Looking" : near + " in range"; }
        String face() { return on + " " + near + " " + app + " " + dot; }
        String tile() {
            StringBuilder b = new StringBuilder(face()).append(' ').append(missed).append(' ').append(Ui.BG).append(' ').append(Ui.ACCENT);
            for (RadioService.Person p : people) b.append(' ').append(p.id).append(p.initial).append(p.color);
            return b.toString();
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final long PAUSE = 15_000;               // friends at the edge come and go: once in 15 s is plenty
    private static String face, tile;
    private static boolean was;
    private static long at = -PAUSE;
    private static Runnable later;

    /** Something may have changed. Cheap if it hasn't. */
    static void refresh(Context any) {
        Context c = any.getApplicationContext();
        Now n = Now.of(c);
        String f = n.face(), t = n.tile();
        if (f.equals(face) && t.equals(tile)) return;
        long now = SystemClock.elapsedRealtime();
        if (tile != null && n.on == was && now - at < PAUSE) {
            if (later == null) main.postDelayed(later = () -> { later = null; refresh(c); }, PAUSE - (now - at) + 50);
            return;
        }
        at = now;
        was = n.on;
        boolean dial = !f.equals(face);
        face = f;
        tile = t;
        try {
            if (dial) ComplicationDataSourceUpdateRequester.create(c, new ComponentName(c, FaceShortcut.class)).requestUpdateAll();
            TileService.getUpdater(c).requestUpdate(FrostTile.class);
        } catch (RuntimeException ignored) { }               // a watch without tiles
    }

    /** The whole tile as one picture, in the look of the app. */
    static Bitmap picture(int w, Now n) {
        Bitmap b = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(Ui.BG);
        float cx = w / 2f, logo = w * 0.27f;
        Logo.draw(c, cx - logo / 2, w * 0.085f, logo, n.app, n.dot, n.on, null);
        Ui.text(c, p, n.title().toUpperCase(java.util.Locale.ROOT), cx, w * 0.455f, w * 0.105f, Ui.T1, Ui.KEY, w * 0.84f);
        float y = w * 0.60f;
        if (n.missed > 0) Ui.text(c, p, n.missed == 1 ? "1 missed call" : n.missed + " missed calls", cx, y, w * 0.066f, Ui.T1, Ui.MED, w * 0.8f);
        else if (n.people.length > 0) {
            int all = n.people.length, shown = all > 5 ? 4 : all, spots = all > 5 ? 5 : all;
            float r = w * 0.052f, step = r * 2.5f, x = cx - step * (spots - 1) / 2;
            for (int i = 0; i < spots; i++, x += step) {
                boolean rest = i >= shown;
                int col = rest ? Ui.S2 : Ui.tint(Prefs.COLORS[Math.floorMod(n.people[i].color, Prefs.COLORS.length)]);
                p.setStyle(Paint.Style.FILL);
                p.setColor(col);
                c.drawCircle(x, y, r, p);
                Ui.text(c, p, rest ? "+" + (all - shown) : n.people[i].initial, x, y, r * 1.1f, Ui.onColor(col), Ui.MED, r * 1.8f);
            }
        } else Ui.text(c, p, n.on ? "Nobody in range yet" : "Friends can't reach you", cx, y, w * 0.060f, Ui.T2, Ui.REG, w * 0.8f);
        float half = w * 0.25f, top = w * 0.715f, end = w * 0.865f;
        Key.plate(c, p, cx - half, top, cx + half, end, w * 0.035f, w * 0.02f, Ui.ACCENT, false);
        Ui.text(c, p, n.on ? "OPEN" : "TURN ON", cx, (top + end) / 2 - w * 0.008f, w * 0.082f, Ui.ON_ACCENT, Ui.KEY, half * 1.8f);
        return b;
    }

    private Faces() { }
}
