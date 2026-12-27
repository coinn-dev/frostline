package com.frostline.radio;

import android.app.Activity;
import android.content.Intent;
import android.location.Location;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Where to? The meeting point, a friend, a lift or a run. */
public class DirectionsActivity extends Activity {
    private ScrollView sv;
    private LinearLayout list;
    private boolean runs;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        runs = getIntent().getBooleanExtra("runs", false);
        sv = WearList.scroller(this);
        sv.setBackground(Ui.backdropDrawable());
        list = WearList.column(this);
        sv.addView(list);
        setContentView(sv);
        Location l = here();
        new Thread(() -> {
            PisteData.loadBest(this, l == null ? Double.NaN : l.getLatitude(), l == null ? Double.NaN : l.getLongitude());
            runOnUiThread(this::build);
        }).start();
    }

    @Override protected void onResume() {
        super.onResume();
        sv.requestFocus();
        RadioService s = RadioService.get();
        if (s != null) s.live(35_000);
        build();
    }

    @Override public boolean onGenericMotionEvent(MotionEvent ev) { return WearList.rotary(sv, ev) || super.onGenericMotionEvent(ev); }

    private static Location here() { RadioService s = RadioService.get(); return s == null ? null : s.myFix(); }

    private void build() {
        list.removeAllViews();
        list.addView(WearList.title(this, runs ? "Runs" : "Directions"));
        RadioService s = RadioService.get();
        if (s == null) { list.addView(WearList.note(this, "Open the radio first")); return; }
        if (!runs) {
            Nav n = s.trail.nav;
            if (n.active()) {
                list.addView(WearList.panel(this, n.title() + (n.far().isEmpty() ? "" : "\n" + n.far()), "To " + n.to() + (n.sum().isEmpty() ? "" : ". " + n.sum())));
                list.addView(WearList.button(this, "Stop directions", true, () -> { s.trail.stop(); build(); }));
            }
            list.addView(WearList.row(this, "Hardest run", () -> Trail.HARDEST[Prefs.get(this, Prefs.HARDEST) % 3], () -> {
                Prefs.put(this, Prefs.HARDEST, (Prefs.get(this, Prefs.HARDEST) + 1) % 3);
                s.trail.nav.again();
            }, 0));
            Note m = s.group.meet.active(SystemClock.elapsedRealtime());
            if (m != null) go("Meeting point", m.lat, m.lon, 0, 0);
            long now = System.currentTimeMillis();
            for (RadioService.Friend f : s.friends()) if (!Double.isNaN(f.lat) && now - f.posTime < 30 * 60_000L)
                go(f.name, f.lat, f.lon, f.id, Ui.tint(Prefs.COLORS[Math.floorMod(f.colorIdx, Prefs.COLORS.length)]));
        }
        List<Place> all = places(runs ? PisteData.K_RUN : PisteData.K_LIFT);
        if (PisteData.packName == null && all.isEmpty()) list.addView(WearList.note(this, "No trail map here yet. Friends still work, in a straight line"));
        else if (!runs) {
            list.addView(WearList.button(this, "Pick a run", false, () -> { startActivity(new Intent(this, DirectionsActivity.class).putExtra("runs", true)); finish(); }));
            if (!all.isEmpty()) list.addView(WearList.header(this, "Lifts, " + PisteData.packName));
        }
        for (Place p : all.subList(0, Math.min(40, all.size()))) go(p.name, p.lat, p.lon, 0, runs ? Ui.tint(MapView.grade(p.diff) == 0xFF000000 && !Ui.light ? 0xFFFFFFFF : MapView.grade(p.diff)) : 0);
        list.addView(WearList.note(this, "This is the map's way. It can't know which lifts and runs are open, or avalanche danger. Follow the signs"));
    }

    static final class Place { String name; double lat, lon; int diff; double far; }

    /** Lifts by their lower end, runs by their top. Nearest first, or by name away from the mountain. */
    static List<Place> places(int kind) {
        Location l = here();
        boolean near = l != null && PisteData.near(l.getLatitude(), l.getLongitude());
        List<Place> o = new ArrayList<>();
        for (PisteData.Line x : PisteData.lines) {
            if (x.kind != kind || x.name.isEmpty()) continue;
            o.add(place(x, near ? l : null));
        }
        o.sort((a, b) -> near ? Double.compare(a.far, b.far) : a.name.compareToIgnoreCase(b.name));
        HashSet<String> said = new HashSet<>();
        o.removeIf(p -> !said.add(p.name));
        return o;
    }
    static Place place(PisteData.Line x, Location l) {
        int z = x.ll.length - 2;
        boolean first = MapView.height(x.ll[0], x.ll[1]) < MapView.height(x.ll[z], x.ll[z + 1]) == (x.kind == PisteData.K_LIFT);
        Place p = new Place();
        p.name = x.name; p.diff = x.diff;
        p.lat = x.ll[first ? 0 : z]; p.lon = x.ll[first ? 1 : z + 1];
        p.far = l == null ? 0 : Geo.metres(l.getLatitude(), l.getLongitude(), p.lat, p.lon);
        return p;
    }

    private void go(String name, double lat, double lon, int friend, int dot) {
        Location l = here();
        String far = l == null ? "" : Ui.dist(Geo.metres(l.getLatitude(), l.getLongitude(), lat, lon)) + " away";
        list.addView(WearList.row(this, far.isEmpty() || Geo.metres(l.getLatitude(), l.getLongitude(), lat, lon) > 50_000 ? "Take me to" : far, () -> name, () -> {
            RadioService s = RadioService.get();
            if (s == null) return;
            s.trail.go(name, lat, lon, friend);
            startActivity(new Intent(this, MapActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        }, dot));
    }
}
