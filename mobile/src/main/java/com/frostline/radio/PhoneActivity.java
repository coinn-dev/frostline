package com.frostline.radio;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

/** Frostline on the phone: your rider profile, your days (to Slopes), and installing the watch app. */
public class PhoneActivity extends Activity {

    static final String EXTRA_SLOPES = "slopes";
    private static final String GPX = "application/gpx+xml";

    // the rider's colours, shared with the watch (see Look)
    int BG, S1, S2, S3, EDGE, T1, T2, T3, GRID, GRID_STRONG, ACCENT, ON_ACCENT, ACCENT_TEXT;
    static final Typeface KEY = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    private static final String[] TABS = {"Radio", "Trip", "Maps", "Days", "Setup"};
    static final int RADIO = 0, TRIP = 1, MAPS = 2, DAYS = 3, SETUP = 4;
    private int tab;
    private ScrollView scroll;
    private LinearLayout frame, bar, dock;                 // dock: the talk key, above the tabs
    private final RadioTab radio = new RadioTab(this);
    private String watchName;                         // null = not connected
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener onStore = (p, k) -> {
        // the watch confirmed a map, or its colours changed
        if ("watchPacks".equals(k) || "accent".equals(k) || "ground".equals(k) || "watchVc".equals(k) || "watchWaiting".equals(k) || "updateSent".equals(k) || "newVersion".equals(k) || "liftsClose".equals(k) || "dayBoard".equals(k) || "zState".equals(k) || "zKey".equals(k)) runOnUiThread(this::build);
    };
    private LinearLayout root;
    private EditText nameField;
    private int pickColor, pickSport;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame = new LinearLayout(this);
        frame.setOrientation(LinearLayout.VERTICAL);
        scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipToPadding(false);
        root.setClipChildren(false);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> { if (bt - t != ob - ot) v.post(this::fitStage); });
        scroll.addView(root);
        frame.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        frame.addView(dock, new LinearLayout.LayoutParams(-1, -2));
        bar = new LinearLayout(this);
        frame.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        frame.setOnApplyWindowInsetsListener((v, in) -> {      // Android 15 draws behind the system bars
            v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(), in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            return in.consumeSystemWindowInsets();
        });
        setContentView(frame);
        tab = Store.sp(this).getInt("tab5", RADIO);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        pickColor = Store.color(this);
        pickSport = Store.sport(this);
    }

    @Override protected void onStart() {
        super.onStart();
        shown = true;
        Store.sp(this).registerOnSharedPreferenceChangeListener(onStore);
        root.removeCallbacks(lookAgain);
        root.post(lookAgain);
    }

    WatchLink link;
    /** Every few seconds while the app is open, so that a watch shows up by itself. */
    private final Runnable lookAgain = new Runnable() {
        @Override public void run() {
            if (link == null) link = new WatchLink(PhoneActivity.this);
            link.look(l -> { watchName = l.state == WatchLink.State.READY || l.state == WatchLink.State.SILENT ? l.name : null; if (shown) build(); });
            root.postDelayed(this, 4_000);
        }
    };

    private boolean shown;

    /** Twice a day at most, and only a few KB: is there a new version? */
    private void lookForUpdate(boolean now) {
        new Thread(() -> { AppUpdate.check(getApplicationContext(), now); if (now) runOnUiThread(this::build); }).start();
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) { radio.answered(code); }

    @Override protected void onStop() {
        root.removeCallbacks(lookAgain);
        shown = false;
        radio.stop();
        Store.sp(this).unregisterOnSharedPreferenceChangeListener(onStore);
        if (map != null) map.rest();
        PhoneNav.of(this).changed = null;
        super.onStop();
    }

    private void colours() {
        int gi = Store.ground(this);
        int[] g = Look.ground(gi);
        BG = g[0]; S1 = g[1]; S2 = g[2]; S3 = g[3]; EDGE = g[4]; T1 = g[5]; T2 = g[6]; T3 = g[7]; GRID = g[8]; GRID_STRONG = g[9];
        ACCENT = Look.key(gi);
        ON_ACCENT = Look.on(ACCENT);
        ACCENT_TEXT = Look.asText(ACCENT, S1);
        frame.setBackgroundColor(BG);
        if (tab == RADIO || tab == MAPS) scroll.setBackgroundColor(BG); else scroll.setBackground(new Backdrop());
        getWindow().getDecorView().setBackgroundColor(BG);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(S1);
        getWindow().getDecorView().setSystemUiVisibility(Look.isLight(gi)
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
    }

    void go(int t) {
        tab = t;
        Store.sp(this).edit().putInt("tab5", t).apply();
        build();
        scroll.scrollTo(0, 0);
    }

    private void tabs() {
        bar.removeAllViews();
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            boolean on = i == tab;
            TextView t = text(TABS[i], 13, on ? T1 : T2, MED);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(72));
            t.setPadding(0, dp(9), 0, dp(9));
            t.setSelected(on);
            t.setCompoundDrawablesWithIntrinsicBounds(null, new TabIcon(i, on ? ON_ACCENT : T2, on ? ACCENT : 0, getResources().getDisplayMetrics().density), null, null);
            t.setCompoundDrawablePadding(dp(5));
            t.setBackgroundColor(S1);
            t.setOnClickListener(v -> go(idx));
            bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (getIntent() != null && !getIntent().getBooleanExtra("taken", false)) {
            getIntent().putExtra("taken", true);
            takeItinerary(getIntent());
        }
        if (getIntent().getBooleanExtra("maps", false)) { getIntent().removeExtra("maps"); tab = MAPS; }
        if (getIntent().getBooleanExtra("setup", false)) { getIntent().removeExtra("setup"); tab = SETUP; }
        lookForUpdate(false);
        build();
        // conditions older than 3 hours refresh themselves when you open the app
        if (trip != null && !trip.isEmpty() && System.currentTimeMillis() - Store.sp(this).getLong("tripAt", 0) > 3 * 3600_000L) refreshTrip();
        if (getIntent().getBooleanExtra(EXTRA_SLOPES, false)) {
            getIntent().removeExtra(EXTRA_SLOPES);
            List<Store.Ride> r = Store.rides(this);
            if (!r.isEmpty()) sendToSlopes(r.get(0).uri);
        }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); takeItinerary(i); }

    // ------------------------------------------------------------ trip itinerary

    private static final int PICK_ICS = 7;
    private List<Trip.Day> trip;
    private boolean refreshing;

    private void takeItinerary(Intent i) {
        if (i == null) return;
        Uri u = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) u = i.getData();
        else if (Intent.ACTION_SEND.equals(i.getAction())) u = i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (u != null) importIcs(u);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_ICS && res == RESULT_OK && data != null && data.getData() != null) importIcs(data.getData());
    }

    private void importIcs(Uri u) {
        try (InputStream in = getContentResolver().openInputStream(u)) {
            if (in == null) throw new java.io.IOException();
            List<Trip.Day> d = Trip.parse(in);
            if (d.isEmpty()) { Toast.makeText(this, "No events found in that file", Toast.LENGTH_LONG).show(); return; }
            trip = d;
            Trip.save(this, trip);
            go(TRIP);
            refreshTrip();
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't read that file. Export your itinerary as .ics", Toast.LENGTH_LONG).show();
        }
    }

    private void refreshTrip() {
        if (refreshing || trip == null || trip.isEmpty()) return;
        refreshing = true;
        build();
        final List<Trip.Day> t = trip;
        new Thread(() -> {
            Trip.refresh(t);
            Trip.save(this, t);
            runOnUiThread(() -> { refreshing = false; build(); });
        }).start();
    }

    private void tripCard() {
        if (trip == null) trip = Trip.load(this);
        LinearLayout card = card(root.getChildCount() > 2 ? "Your trip" : null);
        if (trip.isEmpty()) {
            TextView t = text("Add your snow trip itinerary as an .ics file from your calendar or booking email. "
                    + "Each resort day shows live snow and weather, and you can load its map onto the watch.", 14, T2, REG);
            t.setLineSpacing(0, 1.3f);
            card.addView(t);
        }
        long updated = Store.sp(this).getLong("tripAt", 0);
        if (!trip.isEmpty()) {
            TextView u = text(refreshing ? "Updating conditions…" : "Conditions from " + DateFormat.format("EEE h:mm a", updated)
                    + " · Open-Meteo", 12, refreshing ? ACCENT_TEXT : T3, MED);
            u.setPadding(0, 0, 0, dp(4));
            card.addView(u);
        }
        if (!trip.isEmpty()) tripHero(card);
        for (Trip.Day d : trip) tripDay(card, d);
        LinearLayout acts = new LinearLayout(this);
        acts.addView(button(trip.isEmpty() ? "Import itinerary (.ics)" : "Import new", trip.isEmpty(), v -> {
            Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/calendar", "text/plain", "application/octet-stream"});
            startActivityForResult(pick, PICK_ICS);
        }), new LinearLayout.LayoutParams(0, -2, 1));
        if (!trip.isEmpty()) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.setMargins(dp(8), 0, 0, 0);
            acts.addView(button("Refresh", true, v -> refreshTrip()), lp);
        }
        card.addView(acts, gap(16));
    }

    /** The overview: the trip's headline numbers, very large, in orange. */
    private void tripHero(LinearLayout card) {
        int days = 0;
        double snow = 0, base = Double.NaN, cold = Double.NaN;
        java.util.Set<String> resorts = new java.util.HashSet<>();
        for (Trip.Day d : trip) {
            if (d.resort == null) continue;
            days++;
            resorts.add(d.resort);
            if (!Double.isNaN(d.snowCm)) snow += d.snowCm;
            if (!Double.isNaN(d.depthCm)) base = Double.isNaN(base) ? d.depthCm : Math.max(base, d.depthCm);
            if (!Double.isNaN(d.tMin)) cold = Double.isNaN(cold) ? d.tMin : Math.min(cold, d.tMin);
        }
        String[][] big = {
                {String.valueOf(days), days == 1 ? "day on snow" : "days on snow"},
                {"+" + Math.round(snow), "cm new snow forecast"},
                {Double.isNaN(base) ? "–" : String.valueOf(Math.round(base)), "cm deepest base"},
                {Double.isNaN(cold) ? "–" : Math.round(cold) + "°", "coldest morning"},
        };
        Typeface display = KEY;
        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(2);
        for (String[] b : big) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setPadding(0, dp(8), dp(8), dp(12));
            TextView n = text(b[0], 56, ACCENT_TEXT, display);
            n.setLetterSpacing(-0.02f);
            n.setIncludeFontPadding(false);
            cell.addView(n);
            TextView l = text(b[1], 13, T2, REG);
            l.setPadding(dp(2), dp(2), 0, 0);
            cell.addView(l);
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f),
                    android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f));
            lp.width = 0;
            grid.addView(cell, lp);
        }
        card.addView(grid);
        if (!resorts.isEmpty()) {
            TextView r = text(String.join(" · ", resorts).toUpperCase(Locale.ROOT), 13, T2, MED);
            r.setPadding(0, 0, 0, dp(4));
            card.addView(r);
        }
    }

    private void tripDay(LinearLayout card, Trip.Day d) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(14), 0, dp(6));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.BOTTOM);
        top.addView(text(DateFormat.format("EEE d MMM", d.start).toString(), 15, T1, MED), new LinearLayout.LayoutParams(0, -2, 1));
        if (d.resort != null) top.addView(text(d.resort.toUpperCase(Locale.ROOT), 13, ACCENT_TEXT, MED));
        box.addView(top);
        String what = d.title == null ? "" : d.title;
        TextView w = text(what, 13, T2, REG);
        w.setPadding(0, dp(2), 0, 0);
        box.addView(w);
        if (!Double.isNaN(d.tMax)) {
            LinearLayout stats = new LinearLayout(this);
            stats.setPadding(0, dp(10), 0, 0);
            stat(stats, Double.isNaN(d.depthCm) ? "–" : Math.round(d.depthCm) + " cm", "Snow base");
            stat(stats, (d.snowCm > 0 ? "+" : "") + Math.round(d.snowCm) + " cm", "New snow");
            stat(stats, Math.round(d.tMin) + "/" + Math.round(d.tMax) + "°", "Low/high");
            stat(stats, Math.round(d.windKmh) + "", "Wind km/h");
            box.addView(stats);
            TextView cond = text(d.cond, 13, T1, REG);
            cond.setPadding(0, dp(8), 0, 0);
            box.addView(cond);
        } else if (!d.note.isEmpty()) {
            TextView n = text(d.note, 13, T3, REG);
            n.setPadding(0, dp(6), 0, 0);
            box.addView(n);
        } else if (d.resort == null && !refreshing) {
            TextView n = text("Not a resort day", 13, T3, REG);
            n.setPadding(0, dp(6), 0, 0);
            box.addView(n);
        }
        if (d.resort != null && !Double.isNaN(d.lat)) {
            boolean have = false;
            for (String[] pk : Store.packs(this)) if (pk[0].equals(d.resort)) have = true;
            if (!have) {
                TextView dl = text("LOAD MAP ONTO WATCH", 16, ACCENT_TEXT, KEY);
                dl.setPadding(0, dp(10), 0, dp(4));
                dl.setOnClickListener(v -> download(d.resort, d.lat, d.lon));
                box.addView(dl);
            }
        }
        card.addView(box);
    }

    int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    // ------------------------------------------------------------ screen

    void build() {
        if (isFinishing()) return;
        radio.stop();
        dock.removeAllViews();
        dock.setPadding(0, 0, 0, 0);
        colours();
        String typed = nameField == null ? Store.name(this) : nameField.getText().toString();
        root.removeAllViews();
        tabs();

        stage = null;
        PhoneNav.of(this).changed = null;
        boolean full = tab == RADIO || tab == MAPS;                     // these two are a picture first, edge to edge
        root.setPadding(dp(16), full ? 0 : dp(20), dp(16), dp(32));
        if (!full) {
            root.addView(over(text(TABS[tab].toUpperCase(Locale.ROOT), 38, T1, KEY)));
            String sub = tab == TRIP ? trip == null || trip.isEmpty() ? "Snow and weather for every day" : "" : tab == DAYS ? "What you rode, ready for Slopes"
                    : link == null || link.state == WatchLink.State.NO_WATCH || link.state == WatchLink.State.LOOKING ? "No watch connected. Tap for help" : link.state == WatchLink.State.SILENT ? link.name + " doesn't answer. Tap for help" : link.name + " connected" + (WatchUpdate.behind(this) ? ", update available" : "");
            if (!sub.isEmpty()) {
                TextView u = over(text(sub, 15, T2, REG));
                u.setPadding(0, dp(6), 0, 0);
                if (sub.endsWith("Tap for help")) u.setOnClickListener(v -> watchHelp());
                root.addView(u);
            }
        }

        switch (tab) {
            case RADIO: if (shown) radio.show(root, dock); break;
            case MAPS: mapView(); mapsCard(); break;
            case DAYS: daysTab(); break;
            case SETUP: setupTab(typed); break;
            default: startCard(); tripCard();
        }
    }

    private View stage;                                    // the picture at the top of Radio and Maps

    /** Edge to edge, and nearly as tall as the page: the next section peeks in below, so it is clear there is more. */
    void stage(View v) {
        stage = v;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, tall());
        lp.setMargins(-dp(16), 0, -dp(16), 0);
        root.addView(v, lp);
    }
    private int tall() { return Math.max(dp(300), Math.round((scroll.getHeight() > 0 ? scroll.getHeight() : getResources().getDisplayMetrics().heightPixels * 0.62f) - (tab == RADIO && PhoneRadio.on == null ? 0 : dp(58)))); }
    private void fitStage() {
        if (stage == null || stage.getLayoutParams().height == tall()) return;
        stage.getLayoutParams().height = tall();
        stage.requestLayout();
    }

    /** Text that stands on the grid: a halo of the ground colour keeps the lines off it. */
    TextView over(TextView t) { t.setShadowLayer(dp(7), 0, 0, BG); return t; }

    private final class Backdrop extends android.graphics.drawable.Drawable {
        private android.graphics.Bitmap b;
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect r = getBounds();
            if (r.isEmpty()) return;
            int key = (BG * 31 + GRID) * 31 + r.width() * 7 + r.height() + (GridStage.gravity(PhoneActivity.this) ? 0 : 1 << 30);
            if (still == null || stillKey != key) { still = GridStage.still(r.width(), r.height(), BG, GRID, GRID_STRONG, getResources().getDisplayMetrics().density, GridStage.gravity(PhoneActivity.this)); stillKey = key; }
            c.drawBitmap(still, r.left, r.top, null);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter f) { }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
    private static android.graphics.Bitmap still;
    private static int stillKey;

    /** One line in a card: what it is, and what it is set to. Lines are ruled off, not boxed. */
    LinearLayout item(LinearLayout card, String name, String value, View.OnClickListener l) {
        if (card.getChildCount() > 0 && "item".equals(card.getChildAt(card.getChildCount() - 1).getTag())) {
            View line = new View(this);
            line.setBackgroundColor(S3);
            card.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        }
        if (card.getChildCount() == 0 && card.getPaddingTop() > 0) card.setPadding(card.getPaddingLeft(), dp(6), card.getPaddingRight(), dp(6));
        LinearLayout r = new LinearLayout(this);
        r.setTag("item");
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(60));
        r.setPadding(0, dp(12), 0, dp(12));
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(text(name, 17, T1, MED));
        if (value != null && !value.isEmpty()) {
            TextView v = text(value, 14, T2, REG);
            v.setLineSpacing(0, 1.25f);
            v.setPadding(0, dp(4), 0, 0);
            t.addView(v);
        }
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        if (l != null) {
            r.setOnClickListener(l);
            android.util.TypedValue x = new android.util.TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, x, true);
            r.setBackgroundResource(x.resourceId);
        }
        card.addView(r);
        return r;
    }
    void item(LinearLayout card, String name, String value, String action, View.OnClickListener l) {
        LinearLayout r = item(card, name, value, l);
        TextView t = text(action, 16, ACCENT_TEXT, KEY);
        t.setPadding(dp(16), dp(10), 0, dp(10));
        r.addView(t);
    }

    /** The first things to do, in order, until they are done. Nothing here once everything is ready. */
    private void startCard() {
        boolean name = !Store.name(this).trim().isEmpty(), seen = Store.sp(this).getString("watchVn", null) != null, fresh = seen && !WatchUpdate.behind(this),
                told = Store.sp(this).getBoolean("told", false);
        if (name && fresh && told) return;
        LinearLayout card = card("Get ready");
        todo(card, name, "Add your name", "So friends see who is calling", v -> go(SETUP));
        todo(card, fresh, seen ? "Update your watch" : "Put Frostline on your watch", seen ? "Takes a minute or two" : "No watch? Skip this and use the Radio tab", v -> go(SETUP));
        todo(card, told, "Invite your friends", "Android and Galaxy Watch friends get this app, iPhone friends use Zello", v -> { Store.sp(this).edit().putBoolean("told", true).apply(); go(SETUP); });
        TextView t = text("Then turn the radio on. Everybody nearby on the same channel can talk.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(14), 0, dp(12));
        card.addView(t);
    }

    private void todo(LinearLayout card, boolean done, String what, String why, View.OnClickListener l) {
        item(card, what, done ? "" : why, done ? "\u2713" : "GO", done ? null : l);
    }

    private void daysTab() {
        groupDay();
        LinearLayout card;
        List<Store.Ride> rides = Store.rides(this);
        if (rides.isEmpty()) {
            card = card(root.getChildCount() > 2 ? "Your days" : null);
            TextView t = text("Record a day on your watch: open the map and tap Record. When you stop, the day "
                    + "appears here, ready for Slopes.", 14, T2, REG);
            t.setLineSpacing(0, 1.3f);
            card.addView(t);
        }
        boolean first = true;
        for (Store.Ride r : rides) {
            dayCard(r, first && root.getChildCount() > 2 ? "Your days" : null);
            first = false;
        }

    }

    /** Everybody's day, side by side. */
    private void groupDay() {
        List<DayBoard.Day> l = DayBoard.list(Store.sp(this));
        if (l.isEmpty()) return;
        LinearLayout card = card("Group today");
        if (l.size() > 1) {
            LinearLayout top = new LinearLayout(this);
            top.setPadding(0, 0, 0, dp(14));
            for (String[] b : DayBoard.best(l, false)) {
                LinearLayout q = new LinearLayout(this);
                q.setOrientation(LinearLayout.VERTICAL);
                q.addView(text(b[2], 24, ACCENT_TEXT, KEY));
                TextView who = text(b[0], 15, T1, MED);
                who.setPadding(0, dp(4), 0, dp(2));
                q.addView(who);
                q.addView(text(b[1], 13, T2, REG));
                top.addView(q, new LinearLayout.LayoutParams(0, -2, 1));
            }
            card.addView(top);
        }
        for (DayBoard.Day d : l) item(card, d.name, d.runs + (d.runs == 1 ? " run, " : " runs, ") + DayBoard.down(d.down, false) + " down, " + DayBoard.speed(d.kmh, false) + " top speed", null);
        TextView n = text("Days recorded on a watch. They travel with the group's radio.", 13, T2, REG);
        n.setPadding(0, dp(10), 0, dp(8));
        card.addView(n);
    }

    private void appCard() {
        LinearLayout card = card("Phone app");
        String v = AppUpdate.ready(this);
        int p = AppUpdate.percent;
        card.addView(text(p >= 0 ? "Downloading, " + p + "%" : v == null ? "Version " + AppUpdate.mine(this) : "Version " + v + " is out", 20, T1, KEY));
        TextView t = text(p >= 0 ? "Android asks before it installs." : v == null ? "Up to date. It looks for new versions by itself, twice a day." : "You have " + AppUpdate.mine(this) + ". The download is about 60 MB, so use Wi-Fi. Your watch is updated from here afterwards.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, 0);
        card.addView(t);
        if (p >= 0) return;
        card.addView(button(v == null ? "Look now" : "Update to " + v, v != null, b -> {
            if (v == null) { Toast.makeText(this, "Looking", Toast.LENGTH_SHORT).show(); lookForUpdate(true); return; }
            if (!getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(this, "Allow Frostline to install its own updates, then come back", Toast.LENGTH_LONG).show();
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", getPackageName(), null)));
                return;
            }
            new Thread(() -> {
                String bad = AppUpdate.get(getApplicationContext(), q -> { if (q % 5 == 0) runOnUiThread(this::build); });
                runOnUiThread(() -> { build(); if (bad != null) Toast.makeText(this, bad, Toast.LENGTH_LONG).show(); });
            }).start();
        }), gap(14));
    }

    private void setupTab(String typed) {
        if (AppUpdate.ready(this) != null || AppUpdate.percent >= 0) appCard();
        radio.settings(card("Radio"));
        LinearLayout card = card("You");
        TextView nl = label("Name");
        nl.setPadding(0, 0, 0, dp(8));
        card.addView(nl);
        nameField = new EditText(this);
        nameField.setSingleLine();
        nameField.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        nameField.setText(typed);
        nameField.setHint("Sam");
        nameField.setTextColor(T1);
        nameField.setHintTextColor(T3);
        nameField.setTextSize(16);
        nameField.setTypeface(REG);
        nameField.setPadding(dp(12), dp(12), dp(12), dp(12));
        nameField.setBackground(new Key(BG, EDGE, dp(1), dp(4)));
        card.addView(nameField, new LinearLayout.LayoutParams(-1, -2));

        card.addView(label("Colour, shown to friends on their map"));
        blocks(card, Store.COLORS, null, pickColor, 4, i -> { pickColor = i; build(); });

        card.addView(label("I ride"));
        LinearLayout seg = new LinearLayout(this);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        seg.setBackground(new Key(BG, EDGE, dp(1), dp(4)));
        for (int i = 0; i < Store.SPORTS.length; i++) {
            final int idx = i;
            boolean on = i == pickSport;
            TextView t = text(Store.SPORTS[i], 14, on ? ON_ACCENT : T1, MED);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(8), 0, dp(8));
            if (on) t.setBackground(new Key(ACCENT, dp(3)));
            t.setOnClickListener(v -> { pickSport = idx; build(); });
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        }
        card.addView(seg, new LinearLayout.LayoutParams(-1, -2));

        TextView save = button("Save and send to watch", true, v -> {
            String n = nameField.getText().toString().trim();
            if (n.isEmpty()) { Toast.makeText(this, "Type your name first", Toast.LENGTH_SHORT).show(); return; }
            Store.saveAndPushProfile(this, n, pickColor, pickSport);
            Toast.makeText(this, "Saved, your watch updates in a few seconds", Toast.LENGTH_SHORT).show();
        });
        card.addView(save, gap(20));

        if (AppUpdate.ready(this) == null && AppUpdate.percent < 0) appCard();
        updateCard();
        friendsCard();
        colourCard();
        installCard();
    }

    private boolean showInstall;

    /** Only for a watch that has never had Frostline: folded away so it doesn't scare anybody. */
    private void installCard() {
        LinearLayout card = card("New watch");
        TextView t = text("Putting Frostline on a watch for the first time takes about 10 minutes, once. After that it updates from this app.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        card.addView(t);
        card.addView(button(showInstall ? "Hide steps" : "Show steps", false, v -> { showInstall = !showInstall; build(); }), gap(14));
        if (!showInstall) return;
        step(card, 1, "Save the watch app to this phone", "Save watch app", v -> saveWatchApk());
        step(card, 2, "Install Wear Installer 2 from the Play Store", "Open Play Store", v -> openInstaller());
        step(card, 3, "On the watch, open Settings › About watch › Software information and tap Software version 5 times", null, null);
        step(card, 4, "In Developer options, turn on ADB debugging and Wireless debugging", null, null);
        step(card, 5, "In Wear Installer 2, enter the watch's IP address and port, pick Frostline-watch.apk from Downloads/Frostline, then install", null, null);
        step(card, 6, "Turn ADB debugging off again", null, null);
    }

    private void friendsCard() {
        LinearLayout card = card("Friends");
        card.addView(text("Android and Galaxy Watch", 20, T1, KEY));
        TextView t = text("Send them this app. Phones and watches then talk directly, with no signal needed.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, 0);
        card.addView(t);
        card.addView(button("Send the app", false, v -> { Store.sp(this).edit().putBoolean("told", true).apply(); shareApps(); }), gap(12));
        zelloCard(card);
    }

    /** iPhones can't run Frostline, but they can join through the free Zello app and this phone's internet. */
    private void zelloCard(LinearLayout card) {
        boolean have = ZelloSetup.ready(this);
        String st = Store.sp(this).getString("zState", ""), ch = Store.sp(this).getString("zChannel", "");
        TextView h = text("iPhone", 20, T1, KEY);
        h.setPadding(0, dp(24), 0, 0);
        card.addView(h);
        TextView t = text(have ? "Through Zello, in the channel " + ch + ". On your watch, turn on Menu, iPhone friends."
                + (st.isEmpty() ? "" : "\nWatch says: " + st)
                : "They use the free Zello app, and your watch joins them to the group. One person sets this up, once. Both ends need mobile signal.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, 0);
        card.addView(t);
        if (have) card.addView(button("Invite an iPhone friend", true, v -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, ZelloCheck.invite(ch, Store.sp(this).getString("zLink", ""))), "Invite an iPhone friend"))), gap(12));
        card.addView(button(have ? "Check or change" : "Set up", false, v -> startActivity(new Intent(this, ZelloActivity.class))), gap(have ? 8 : 12));
    }

    private boolean sending;

    /** Why isn't my watch there? The same words as on the card. */
    private void watchHelp() {
        if (link == null) return;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setTitle(link.title()).setMessage(link.help()).setNegativeButton("Close", null);
        if (link.state == WatchLink.State.NO_WATCH) b.setPositiveButton("Open the watch's app", (d, w) -> WatchLink.openPairing(this));
        b.show();
    }

    private void updateCard() {
        LinearLayout card = card("Your watch");
        if (link != null && link.state != WatchLink.State.READY) {
            card.addView(text(link.title(), 20, T1, KEY));
            TextView q = text(link.help(), 14, T2, REG);
            q.setLineSpacing(0, 1.3f);
            q.setPadding(0, dp(6), 0, 0);
            card.addView(q);
            if (link.state == WatchLink.State.NO_WATCH) card.addView(button("Open the watch's app", false, v -> WatchLink.openPairing(this)), gap(14));
            return;
        }
        String mine = WatchUpdate.bundled(this), theirs = Store.sp(this).getString("watchVn", null), waiting = Store.sp(this).getString("watchWaiting", "");
        String now, what;
        boolean offer = false;
        if (theirs == null) {
            now = "Not seen yet";
            what = "Open Frostline on the watch once.";
        } else if (!WatchUpdate.behind(this)) {
            now = "Version " + theirs;
            what = "Up to date.";
        } else if (mine.equals(waiting)) {
            now = "Version " + theirs + ", " + mine + " is on the watch";
            what = "On the watch, open Frostline, then Menu, and tap Update to " + mine + ".";
        } else if (sending || mine.equals(Store.sp(this).getString("updateSent", ""))) {
            now = "Sending " + mine;
            what = "This takes a minute or two over Bluetooth. Keep the watch near the phone.";
            offer = !sending;
        } else {
            now = "Version " + theirs;
            what = "Version " + mine + " is ready to send.";
            offer = true;
        }
        card.addView(text(now, 20, T1, KEY));
        TextView t = text((link == null || link.name.isEmpty() ? "" : link.title() + ". ") + what, 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(0, dp(6), 0, 0);
        card.addView(t);
        if (link != null && link.state == WatchLink.State.READY && theirs != null && !AppUpdate.newer("4.23", theirs)) card.addView(button("Buzz my watch", false, v -> link.buzz()), gap(14));
        if (offer) {
            boolean again = now.startsWith("Sending");
            card.addView(button(again ? "Send again" : "Update watch to " + mine, !again, v -> {
                sending = true;
                build();
                new Thread(() -> {
                    boolean ok = WatchUpdate.send(getApplicationContext());
                    runOnUiThread(() -> {
                        sending = false;
                        if (!ok) Toast.makeText(this, "Couldn't send it. Is the watch connected?", Toast.LENGTH_LONG).show();
                        build();
                    });
                }).start();
            }), gap(14));
        }
    }

    /** The app's own colours, here and on the watch. */
    private void colourCard() {
        LinearLayout card = card("App colours");
        int g = Store.ground(this), a = Store.accent(this);
        boolean light = Look.isLight(g);
        int base = Look.base(g);
        card.addView(label("Colour: " + Look.BASE_NAMES[base]));
        blocks(card, Look.keys(light), Look.names(), Look.place(g), 6, i -> { Store.saveAndPushLook(this, Look.id(Look.ORDER[i], light), a); build(); });
        card.addView(button(light ? "Switch to dark" : "Switch to light", false, v -> { Store.saveAndPushLook(this, Look.id(base, !light), a); build(); }), gap(14));
        item(card, "Gravity", "Friends bend the grid towards them. Off keeps the lines straight. Your watch has its own switch: Menu, Colours.", GridStage.gravity(this) ? "ON" : "OFF", v -> {
            Store.sp(this).edit().putBoolean("gravity", !GridStage.gravity(this)).apply();
            build();
        });
        item(card, "Logo on your home screen", "Looks like the app icon, in your colours. It also shows if the radio is on and who is in range.", "ADD", v -> {
            if (!HomeLogo.add(this)) Toast.makeText(this, "Hold an empty spot on your home screen, tap Widgets, then Frostline", Toast.LENGTH_LONG).show();
        });
    }

    private void blocks(LinearLayout into, int[] colors, String[] names, int picked, int perRow, java.util.function.IntConsumer onPick) {
        LinearLayout line = null;
        for (int i = 0; i < colors.length; i++) {
            if (i % perRow == 0) {
                line = new LinearLayout(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) lp.topMargin = dp(6);
                into.addView(line, lp);
            }
            final int idx = i;
            TextView b = text(i == picked ? "\u2713" : "", 22, Look.on(colors[i]), MED);
            b.setGravity(Gravity.CENTER);
            b.setContentDescription(names == null ? "Colour " + (i + 1) : names[i]);
            boolean faint = Look.contrast(colors[i], S1) < 1.6;
            b.setBackground(new Key(colors[i], i == picked ? T1 : EDGE, i == picked ? dp(3) : faint ? dp(1) : 0, dp(8)));
            b.setOnClickListener(v -> onPick.accept(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
            if (i % perRow > 0) lp.leftMargin = dp(6);
            line.addView(b, lp);
        }
    }

    // ------------------------------------------------------------ trail maps

    /** Popular resorts near you; search finds any other. Coordinates are the resort base. */
    private static final String[][] RESORTS = {
            {"Thredbo", "NSW", "-36.4925", "148.2803"}, {"Perisher", "NSW", "-36.3950", "148.3999"},
            {"Charlotte Pass", "NSW", "-36.4082", "148.3375"}, {"Selwyn Snow Resort", "NSW", "-35.9040", "148.4520"},
            {"Falls Creek", "VIC", "-36.8650", "147.2810"}, {"Mt Hotham", "VIC", "-36.9857", "147.1203"},
            {"Mt Buller", "VIC", "-37.1460", "146.4430"}, {"Mt Baw Baw", "VIC", "-37.8400", "146.2680"},
            {"Coronet Peak", "NZ", "-44.9200", "168.7350"}, {"The Remarkables", "NZ", "-45.0540", "168.8130"},
            {"Cardrona", "NZ", "-44.8657", "168.9457"}, {"Mt Hutt", "NZ", "-43.4921", "171.5356"},
            {"Niseko Grand Hirafu", "Japan", "42.8739", "140.6822"}, {"Hakuba Happo-one", "Japan", "36.6980", "137.8340"},
            {"Hakuba Goryu and 47", "Japan", "36.6643", "137.8205"},
            {"Hakuba Tsugaike", "Japan", "36.7469", "137.8539"},
            {"Rusutsu", "Japan", "42.7313", "140.9147"},
            {"Kiroro", "Japan", "43.0628", "141.0057"},
            {"Furano", "Japan", "43.3332", "142.3396"},
            {"Tomamu", "Japan", "43.0717", "142.6165"},
            {"Nozawa Onsen", "Japan", "36.9167", "138.4575"},
            {"Shiga Kogen", "Japan", "36.7146", "138.4930"},
            {"Myoko Akakura", "Japan", "36.8817", "138.1481"},
            {"Zao Onsen", "Japan", "38.1504", "140.4033"},
            {"Naeba", "Japan", "36.7936", "138.7712"},
            {"Sapporo Teine", "Japan", "43.0867", "141.2043"},
    };
    private static volatile String busy;            // resort being downloaded
    private static volatile String busyStep = "";
    private List<String[]> found;

    private TrailMap map;

    /** The mountain itself: you, your friends and the runs. */
    private void mapView() {
        if (map == null) { map = new TrailMap(this); map.open(); } else if (map.stale()) map.open();
        if (map.getParent() != null) ((android.view.ViewGroup) map.getParent()).removeView(map);
        android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        f.addView(map, new android.widget.FrameLayout.LayoutParams(-1, -1));
        TextView name = button(TrailMap.name().isEmpty() ? "Choose a resort" : TrailMap.name(), false, v -> {
            chooseMap();
        });
        map.changed = () -> name.setText((TrailMap.name().isEmpty() ? "Choose a resort" : TrailMap.name()).toUpperCase(Locale.ROOT));
        android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        at.setMargins(dp(10), dp(10), dp(10), 0);
        f.addView(name, at);
        LinearLayout keys = new LinearLayout(this);
        TextView me = button("Me", false, v -> { if (!map.me()) Toast.makeText(this, "You aren't on this map, or GPS hasn't found you yet", Toast.LENGTH_LONG).show(); });
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2);
        gap.setMarginStart(dp(8));
        keys.addView(button("Resort", false, v -> map.resort()));
        keys.addView(me, gap);
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(-2, -2);
        g2.setMarginStart(dp(8));
        keys.addView(button("Go to", true, v -> goTo()), g2);
        at = new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        at.setMargins(0, 0, dp(10), dp(10));
        f.addView(keys, at);

        LinearLayout way = new LinearLayout(this);                   // the next turn, over the map
        way.setGravity(Gravity.CENTER_VERTICAL);
        way.setPadding(dp(16), dp(12), dp(10), dp(12));
        GradientDrawable plate = new GradientDrawable();
        plate.setColor(S1);
        plate.setCornerRadius(dp(16));
        way.setBackground(plate);
        TurnView arrow = new TurnView(this);
        way.addView(arrow, new LinearLayout.LayoutParams(dp(38), dp(44)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(dp(14), 0, dp(8), 0);
        TextView far = text("", 26, T1, KEY), next = text("", 17, T1, MED), sum = text("", 14, T2, REG);
        words.addView(far);
        words.addView(next);
        next.setPadding(0, dp(3), 0, 0);
        sum.setPadding(0, dp(4), 0, 0);
        words.addView(sum);
        way.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        way.addView(button("Stop", false, v -> PhoneNav.of(this).stop()));
        way.setOnClickListener(v -> steps());
        at = new android.widget.FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        at.setMargins(dp(10), dp(10), dp(10), 0);
        f.addView(way, at);
        Nav n = PhoneNav.of(this).nav;
        Runnable show = () -> {
            boolean on = n.active();
            way.setVisibility(on ? View.VISIBLE : View.GONE);
            name.setVisibility(on ? View.GONE : View.VISIBLE);
            if (on) {
                far.setText(n.far().isEmpty() ? n.title() : n.far());
                next.setText(n.far().isEmpty() ? "" : n.title());
                next.setVisibility(n.far().isEmpty() ? View.GONE : View.VISIBLE);
                sum.setText("To " + n.to() + (n.sum().isEmpty() ? "" : ". " + n.sum()));
                arrow.set(n.turn(), n.far().isEmpty() ? T3 : ACCENT_TEXT);
            }
            map.invalidate();
        };
        PhoneNav.of(this).changed = show;
        show.run();
        map.tapped = this::place;
        stage(f);
    }

    /** Every step of the way, to read before setting off. */
    private void steps() {
        Guide.Follow f = PhoneNav.of(this).nav.follow();
        if (f == null) return;
        String[] s = new String[f.r.steps.size() - f.step];
        for (int i = 0; i < s.length; i++) {
            Guide.Step k = f.r.steps.get(f.step + i);
            s[i] = Guide.say(k, f.step + i == 0) + (k.kind == Guide.WALK ? "" : ", " + Guide.far(k.len) + (k.kind == Guide.RUN && !k.name.isEmpty() && k.diff > 0 ? ", " + (k.diff == 5 ? "ungroomed" : Guide.GRADE[Guide.hard(Guide.RUN, k.diff)].toLowerCase(Locale.ROOT)) : ""));
        }
        new android.app.AlertDialog.Builder(this).setTitle("To " + f.r.to).setItems(s, null).setPositiveButton("OK", null).show();
    }

    private static final String CARE = "This is the map's way. It can't know which lifts and runs are open, or avalanche danger. Follow the signs.";

    /** Something on the map was tapped, or picked from a list. */
    private void place(TrailMap.Place p) {
        List<String> what = new java.util.ArrayList<>();
        List<Runnable> does = new java.util.ArrayList<>();
        what.add("Take me there");
        does.add(() -> { PhoneNav.of(this).go(p.name, p.lat, p.lon, p.friend); if (!map.me()) Toast.makeText(this, "Starts once GPS has found you", Toast.LENGTH_LONG).show(); careOnce(); });
        if (watchName != null) { what.add("Show the way on my watch"); does.add(() -> { Store.guideWatch(this, p.name, p.lat, p.lon); Toast.makeText(this, "Sent to your watch", Toast.LENGTH_SHORT).show(); careOnce(); }); }
        if (PhoneRadio.on != null && p.friend == 0) { what.add("Everyone meet here"); does.add(() -> { PhoneRadio.on.meetAt(p.name, p.lat, p.lon); Toast.makeText(this, "Sent to the group", Toast.LENGTH_SHORT).show(); }); }
        new android.app.AlertDialog.Builder(this).setTitle(p.name).setItems(what.toArray(new String[0]), (d, i) -> does.get(i).run()).show();
    }
    private void careOnce() {
        if (Store.sp(this).getBoolean("cared", false)) return;
        new android.app.AlertDialog.Builder(this).setTitle("Before you follow it").setMessage(CARE + " To be told about turns with the phone in your pocket, turn the radio on.")
                .setPositiveButton("OK", (d, w) -> Store.sp(this).edit().putBoolean("cared", true).apply()).show();
    }

    private void goTo() {
        List<String> what = new java.util.ArrayList<>();
        List<Runnable> does = new java.util.ArrayList<>();
        PhoneRadio s = PhoneRadio.on;
        Note m = s == null ? null : s.meetPoint();
        if (m != null) { TrailMap.Place p = new TrailMap.Place(); p.name = m.name.isEmpty() ? "Meeting point" : m.name; p.lat = m.lat; p.lon = m.lon; what.add(p.name); does.add(() -> place(p)); }
        if (s != null) for (PhoneRadio.Friend f : s.friends()) if (!Double.isNaN(f.lat)) { TrailMap.Place p = new TrailMap.Place(); p.name = f.name; p.lat = f.lat; p.lon = f.lon; p.friend = f.id; what.add(f.name); does.add(() -> place(p)); }
        what.add("A lift"); does.add(() -> pickPlace(true));
        what.add("A run"); does.add(() -> pickPlace(false));
        what.add("Hardest run: " + PhoneNav.HARDEST[PhoneNav.hardest(this)]);
        does.add(() -> new android.app.AlertDialog.Builder(this).setTitle("Hardest run to use").setSingleChoiceItems(PhoneNav.HARDEST, PhoneNav.hardest(this), (d, i) -> {
            Store.sp(this).edit().putInt("hardest", i).apply();
            PhoneNav.of(this).nav.again();
            d.dismiss();
        }).show());
        new android.app.AlertDialog.Builder(this).setTitle("Directions to").setItems(what.toArray(new String[0]), (d, i) -> does.get(i).run()).show();
    }
    private void pickPlace(boolean lifts) {
        List<TrailMap.Place> l = TrailMap.places(lifts);
        String[] n = new String[l.size()];
        for (int i = 0; i < n.length; i++) n[i] = l.get(i).name;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this).setTitle(lifts ? "Which lift?" : "Which run?");
        if (n.length == 0) b.setMessage("This map has no names. Tap a friend, or drop a meeting point instead."); else b.setItems(n, (d, i) -> place(l.get(i)));
        b.show();
    }

    /** Which way next, drawn. */
    static final class TurnView extends View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path q = new android.graphics.Path();
        private int way, col;
        TurnView(android.content.Context c) { super(c); p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeCap(android.graphics.Paint.Cap.ROUND); p.setStrokeJoin(android.graphics.Paint.Join.ROUND); }
        void set(int way, int col) { this.way = way; this.col = col; setContentDescription(way < 0 ? "Left" : way > 0 ? "Right" : "Straight on"); invalidate(); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float x = getWidth() / 2f, y = getHeight() / 2f, h = Math.min(x, y) * 0.82f, d = way < 0 ? -1 : 1;
            p.setColor(col);
            p.setStrokeWidth(h * 0.30f);
            q.reset();
            if (way == 0) { q.moveTo(x, y + h); q.lineTo(x, y - h * 0.9f); q.moveTo(x - h * 0.6f, y - h * 0.3f); q.lineTo(x, y - h * 0.95f); q.lineTo(x + h * 0.6f, y - h * 0.3f); }
            else {
                q.moveTo(x - d * h * 0.6f, y + h); q.lineTo(x - d * h * 0.6f, y - h * 0.05f); q.quadTo(x - d * h * 0.6f, y - h * 0.45f, x - d * h * 0.2f, y - h * 0.45f); q.lineTo(x + d * h * 0.85f, y - h * 0.45f);
                q.moveTo(x + d * h * 0.3f, y - h); q.lineTo(x + d * h * 0.9f, y - h * 0.45f); q.lineTo(x + d * h * 0.3f, y + h * 0.1f);
            }
            c.drawPath(q, p);
        }
    }

    boolean light() { return Look.lum(BG) > 0.4; }

    private void mapsCard() {
        LinearLayout card = card("Resorts");
        TextView t = text("About 1,600 ski resorts in Japan, Australia, Italy, France and the US are in this app and on your watch. No signal needed. "
                + "For other countries, find the resort here at home and send it across.", 14, T2, REG);
        t.setLineSpacing(0, 1.3f);
        card.addView(t);

        // packs already on the watch
        for (String[] pk : Store.packs(this)) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(12), 0, 0);
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(text(pk[0], 15, T1, MED));
            boolean there = Store.onWatch(this, pk[1]);
            TextView meta = text((there ? "On watch" : watchName == null ? "Waiting for your watch to connect" : "Sending to watch")
                    + " · " + pk[2] + " runs · " + pk[3] + " lifts", 14, there ? T2 : ACCENT_TEXT, MED);
            meta.setPadding(0, dp(4), 0, 0);
            col.addView(meta);
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
            TextView again = text("SEND AGAIN", 16, ACCENT_TEXT, KEY);
            again.setPadding(dp(12), dp(12), 0, dp(12));
            again.setOnClickListener(v -> {
                try {
                    java.io.File f = new java.io.File(new java.io.File(getFilesDir(), "packs"), pk[1]);
                    MapPackBuilder.send(this, pk[1], java.nio.file.Files.readAllBytes(f.toPath()));
                    Toast.makeText(this, "Sent to your watch", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "Download it again", Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(again);
            card.addView(row);
        }

        if (busy != null) {
            TextView b = text(busy + " · " + busyStep, 14, ACCENT_TEXT, MED);
            b.setPadding(0, dp(16), 0, 0);
            card.addView(b);
        }

        // search
        card.addView(label("Find a resort"));
        LinearLayout sr = new LinearLayout(this);
        sr.setGravity(Gravity.CENTER_VERTICAL);
        EditText q = new EditText(this);
        q.setSingleLine();
        q.setHint("Resort name");
        q.setTextColor(T1);
        q.setHintTextColor(T3);
        q.setTextSize(16);
        q.setPadding(dp(12), dp(12), dp(12), dp(12));
        q.setBackground(new Key(BG, EDGE, dp(1), dp(4)));
        sr.addView(q, new LinearLayout.LayoutParams(0, -2, 1));
        TextView go = button("Find", false, v -> {
            String s = q.getText().toString().trim();
            if (s.isEmpty()) return;
            asked = s;
            found = null;
            known = Atlas.find(this, s, 15);
            if (known.isEmpty()) online(s); else build();
        });
        if (!asked.isEmpty()) q.setText(asked);
        q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        q.setOnEditorActionListener((v, id, e) -> { go.performClick(); return true; });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-2, -2);
        gp.setMargins(dp(8), 0, 0, 0);
        sr.addView(go, gp);
        card.addView(sr);
        if (known != null) {
            for (Atlas.Resort r : known) atlasRow(card, r);
            if (!known.isEmpty() && found == null) item(card, "Not the one?", "Look online for " + asked, "SEARCH", v -> online(asked));
        }
        if (found != null) {
            if (found.isEmpty()) card.addView(text("Nothing found. Try the resort's full name.", 13, T2, REG));
            for (String[] f : found) resortRow(card, f[0], "Search result", f[1], f[2]);
        }

        TrailMap.Pack cur = TrailMap.current();
        if (cur != null && cur.atlas != null && cur.atlas.high < 6 && cur.atlas.wide < 6) item(card, "More detail for " + cur.name, "Adds forest, water, roads and buildings. Needs internet", "GET", v -> download(cur.name, cur.lat, cur.lon));
        card.addView(label("Popular"));
        for (String[] r : RESORTS) resortRow(card, r[0], r[1] + ", built in", r[2], r[3]);
        TextView credit = text("Map data \u00a9 OpenStreetMap contributors, resort list from OpenSkiMap. Terrain: Terrain Tiles, Mapzen and sources.", 12, T3, REG);
        credit.setPadding(0, dp(12), 0, 0);
        card.addView(credit);
    }

    private String asked = "";
    private List<Atlas.Resort> known;

    private void online(String s) {
        new Thread(() -> {
            try {
                List<String[]> r = MapPackBuilder.search(s + " ski");
                runOnUiThread(() -> { found = r; build(); });
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(this, "Not in the app's list. Searching further needs internet", Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    /** Any resort at all, by name. Nearest first until something is typed. */
    private void chooseMap() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setHint("Resort name");
        android.widget.ListView l = new android.widget.ListView(this);
        box.addView(e);
        box.addView(l, new LinearLayout.LayoutParams(-1, dp(340)));
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this).setTitle("Show a resort").setView(box).setNegativeButton("Close", null).create();
        List<TrailMap.Pack> shown = new java.util.ArrayList<>();
        Runnable fill = () -> {
            String t = e.getText().toString().trim();
            shown.clear();
            List<String> n = new java.util.ArrayList<>();
            android.location.Location me = map.here();
            if (t.isEmpty()) {
                if (me != null) for (Atlas.Resort r : Atlas.near(this, me.getLatitude(), me.getLongitude(), 6)) if (Geo.metres(me.getLatitude(), me.getLongitude(), r.lat, r.lon) < 100_000) { shown.add(TrailMap.pack(r)); n.add(r.name + "\n" + r.where); }
                for (TrailMap.Pack k : TrailMap.packs(this)) { shown.add(k); n.add(k.name); }
            } else for (Atlas.Resort r : Atlas.find(this, t, 30)) { shown.add(TrailMap.pack(r)); n.add(r.name + "\n" + (r.local.isEmpty() ? "" : r.local + ", ") + r.where); }
            l.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1, n));
        };
        e.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { fill.run(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        l.setOnItemClickListener((p, v, i, id) -> { map.open(shown.get(i)); d.dismiss(); });
        fill.run();
        d.show();
    }

    private void atlasRow(LinearLayout card, Atlas.Resort r) {
        boolean rich = r.rich.equals(r.name);
        item(card, r.name, (r.local.isEmpty() ? "" : r.local + "\n") + r.where + (r.runs == 0 ? "\nIts runs aren't drawn yet" + (r.lifts == 0 ? "" : ", only the lifts") : ""), "SHOW", v -> {
            TrailMap.Pack k = TrailMap.pack(r);
            if (rich) for (TrailMap.Pack q : TrailMap.packs(this)) if (q.name.equals(r.name)) k = q;
            map.open(k);
            scroll.smoothScrollTo(0, 0);
        });
    }

    /** region "built in": tapping shows it. Anything else has to be downloaded first, and then goes to the watch as well. */
    private void resortRow(LinearLayout card, String name, String region, String lat, String lon) {
        double la = Double.parseDouble(lat), lo = Double.parseDouble(lon);
        if (!region.endsWith("built in")) { item(card, name, region, "DOWNLOAD", v -> download(name, la, lo)); return; }
        item(card, name, region.replace(", built in", ""), "SHOW", v -> {
            for (TrailMap.Pack k : TrailMap.packs(this)) if (k.name.equals(name)) map.open(k);
            scroll.smoothScrollTo(0, 0);
        });
    }

    private void download(String name, double lat, double lon) {
        if (busy != null) { Toast.makeText(this, "One map at a time", Toast.LENGTH_SHORT).show(); return; }
        busy = name;
        busyStep = "Starting";
        build();
        new Thread(() -> {
            String msg;
            try {
                MapPackBuilder.Result r = MapPackBuilder.builtIn(getApplicationContext(), name);      // instant, no internet
                if (r == null) r = MapPackBuilder.build(getApplicationContext(), name, lat, lon,
                        step -> { busyStep = step; runOnUiThread(this::build); });
                Store.addPack(this, name, r.file.getName(), r.runs, r.lifts);
                String file = r.file.getName();
                runOnUiThread(() -> { if (map != null) for (TrailMap.Pack k : TrailMap.packs(this)) if (k.file.equals(file)) map.open(k); });
                msg = !r.haveRuns ? name + ": terrain sent, but the trail server is busy. Download again later for the runs"
                        : r.runs == 0 ? name + " sent, but no runs are mapped there" : name + " downloaded, sending to your watch";
            } catch (Exception e) {
                msg = "Couldn't download " + name + ". Check your internet and try again.";
            }
            busy = null;
            final String m = msg;
            runOnUiThread(() -> { build(); Toast.makeText(this, m, Toast.LENGTH_LONG).show(); });
        }).start();
    }

    private void dayCard(Store.Ride r, String header) {
        LinearLayout card = card(header);
        GpxStats d = r.day;
        long start = d.start > 0 ? d.start : r.ts;
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.BOTTOM);
        top.addView(text(DateFormat.format("EEE d MMM", start).toString(), 16, T1, MED), new LinearLayout.LayoutParams(0, -2, 1));
        if (d.end > d.start && d.start > 0) {
            top.addView(text(DateFormat.format("H:mm", d.start) + "–" + DateFormat.format("H:mm", d.end), 13, T2, MED));
        }
        card.addView(top);

        RouteView route = new RouteView(this);
        route.setColours(BG, T1, T3, ACCENT);
        route.setDay(d);
        route.setContentDescription("Route map coloured by speed");
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(180));
        rp.setMargins(0, dp(12), 0, 0);
        card.addView(route, rp);

        // legend
        LinearLayout legend = new LinearLayout(this);
        legend.setGravity(Gravity.CENTER_VERTICAL);
        legend.setPadding(0, dp(8), 0, 0);
        legend.addView(text("Slow", 13, T3, REG));
        View bar = new View(this);
        GradientDrawable gb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{route.speedColor(0), route.speedColor(0.6f), route.speedColor(1)});
        gb.setCornerRadius(dp(2));
        bar.setBackground(gb);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(56), dp(4));
        bp.setMargins(dp(8), 0, dp(8), 0);
        legend.addView(bar, bp);
        legend.addView(text("Fast", 13, T3, REG));
        TextView lifts = text("Grey: lifts", 13, T3, REG);
        lifts.setPadding(dp(16), 0, 0, 0);
        legend.addView(lifts);
        card.addView(legend);

        // stats
        LinearLayout stats = new LinearLayout(this);
        stats.setPadding(0, dp(16), 0, 0);
        stat(stats, String.valueOf(d.runs), d.runs == 1 ? "Run" : "Runs");
        stat(stats, String.format(Locale.US, "%,d m", Math.round(d.vertM)), "Vertical");
        stat(stats, String.format(Locale.US, "%d", Math.round(d.topKmh)), "Top km/h");
        stat(stats, String.format(Locale.US, "%.1f km", d.distM / 1000), "Distance");
        card.addView(stats);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(button("Open in Slopes", true, v -> sendToSlopes(r.uri)), new LinearLayout.LayoutParams(0, -2, 1));
        TextView share = text("Share", 14, T1, MED);
        share.setPadding(dp(20), dp(12), dp(8), dp(12));
        share.setOnClickListener(v -> share(r.uri));
        actions.addView(share);
        card.addView(actions, gap(16));
    }

    private void stat(LinearLayout row, String value, String name) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(value, 15, T1, MED));
        TextView l = text(name, 13, T2, REG);
        l.setPadding(0, dp(4), 0, 0);
        col.addView(l);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void step(LinearLayout card, int n, String what, String action, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView num = text(String.valueOf(n), 13, T2, MED);
        num.setGravity(Gravity.CENTER);
        num.setBackground(new Key(S2, dp(4)));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(dp(24), dp(24));
        np.setMargins(0, 0, dp(12), 0);
        row.addView(num, np);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(what, 14, T1, REG);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(0, dp(2), 0, 0);
        body.addView(t);
        if (action != null) {
            TextView b = button(action, false, l);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-2, -2);
            bp.setMargins(0, dp(8), 0, 0);
            body.addView(b, bp);
        }
        row.addView(body, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(row);
    }

    // ------------------------------------------------------------ actions

    /** Opens the day directly in Slopes if installed, otherwise the share sheet. */
    private void sendToSlopes(Uri uri) {
        if (!mine(uri)) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType(GPX)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent probe = new Intent(Intent.ACTION_SEND).setType("*/*");
        for (ResolveInfo ri : getPackageManager().queryIntentActivities(probe, 0)) {
            CharSequence label = ri.loadLabel(getPackageManager());
            boolean slopes = (label != null && label.toString().toLowerCase(Locale.ROOT).contains("slopes"))
                    || ri.activityInfo.packageName.toLowerCase(Locale.ROOT).contains("slopes");
            if (slopes) {
                send.setComponent(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
                try { startActivity(send); return; } catch (ActivityNotFoundException | SecurityException ignored) { }
            }
        }
        Toast.makeText(this, "Pick Slopes, or in Slopes use Logbook › Import from File", Toast.LENGTH_LONG).show();
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType(GPX)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Send day to"));
    }

    /** After a new install Android may no longer let me hand on a file from before. It is still in the Downloads. */
    private boolean mine(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) { if (in != null) return true; } catch (java.io.IOException | RuntimeException ignored) { }
        Toast.makeText(this, "This day is from before you installed Frostline again. Its file is in Downloads/Frostline", Toast.LENGTH_LONG).show();
        return false;
    }

    private void share(Uri uri) {
        if (!mine(uri)) return;
        startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType(GPX)
                .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share day"));
    }

    private Uri watchApkUri;

    private Uri saveWatchApk() {
        if (watchApkUri != null) {
            Toast.makeText(this, "Already in Downloads/Frostline", Toast.LENGTH_SHORT).show();
            return watchApkUri;
        }
        try (InputStream in = getAssets().open("frostline-watch.apk")) {
            watchApkUri = Store.saveToDownloads(this, "Frostline-watch.apk", "application/vnd.android.package-archive", in);
            Toast.makeText(this, "Saved to Downloads/Frostline", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't save: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        return watchApkUri;
    }

    private void openInstaller() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=Wear%20Installer%202&c=apps")));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/search?q=Wear%20Installer%202&c=apps")));
        }
    }

    /** Shares this phone app, which carries the watch app inside: one file to pass around, for new friends and for updates. */
    private void shareApps() {
        Uri u;
        try (InputStream in = new java.io.FileInputStream(getApplicationInfo().sourceDir)) {
            u = Store.saveToDownloads(this, "Frostline-Phone.apk", "application/vnd.android.package-archive", in);
        } catch (Exception e) {
            Toast.makeText(this, "Couldn't save: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive")
                .putExtra(Intent.EXTRA_STREAM, u)
                .putExtra(Intent.EXTRA_TEXT, "Frostline, snow radio for Galaxy Watch. Install this on your phone, then open Setup to update your watch.")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Send Frostline to a friend"));
    }

    // ------------------------------------------------------------ views

    /** A section card; header null = continues the section above. */
    LinearLayout card(String header) {
        if (header != null) {
            TextView h = over(text(header, 20, T1, MED));
            h.setPadding(0, dp(28), 0, dp(10));
            root.addView(h);
        }
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        c.setBackground(new Key(S1, dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        if (header == null) lp.setMargins(0, dp(root.getChildCount() <= 2 ? 24 : 12), 0, 0);
        root.addView(c, lp);
        return c;
    }

    private TextView label(String s) {
        TextView t = text(s, 13, T2, REG);
        t.setPadding(0, dp(16), 0, dp(8));
        return t;
    }

    LinearLayout.LayoutParams gap(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(topDp), 0, 0);
        return lp;
    }

    TextView text(String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    TextView button(String s, boolean primary, View.OnClickListener l) {
        TextView t = text(s.toUpperCase(Locale.ROOT), 18, primary ? ON_ACCENT : T1, KEY);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(11), dp(16), dp(15));
        t.setMinHeight(dp(54));
        t.setBackground(new Key(primary ? ACCENT : S2, dp(9)));
        t.setOnClickListener(l);
        return t;
    }
}
