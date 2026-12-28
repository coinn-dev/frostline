package com.frostline.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** The phone as a radio of its own: no watch needed. The talk key stays at the bottom; everything else scrolls. */
final class RadioTab implements SensorEventListener {
    private static final int PIN = Integer.MIN_VALUE;         // the meeting point, among the friends
    static final int ASK_ON = 21, ASK_MIC = 22;
    static final int LIVE = 0xFFFF4B3A;
    private static final int[] QUICK = {0, 1, 5, 3, 2, 4};

    private final PhoneActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout friends, talkLines;
    private GridStage stage;
    private View talk;
    private TextView big, small, title, note, log, regroup, target, again, missed;
    private String drawn = "", face = "";
    private boolean holding, on;

    RadioTab(PhoneActivity a) { this.a = a; }

    /** The grid with everybody on it, then the same friends as a list. The keys stay in the strip above the tabs. */
    void show(LinearLayout root, LinearLayout dock) {
        drawn = face = "";
        PhoneRadio s = PhoneRadio.on;
        FrameLayout top = new FrameLayout(a);
        top.addView(stage = new GridStage(a), new FrameLayout.LayoutParams(-1, -1));
        stage.picked = id -> { PhoneRadio r = PhoneRadio.on; Note pin = r == null || id != PIN ? null : r.meetPoint(); if (pin != null) { PhoneNav.of(a).go(pin.name.isEmpty() ? "the meeting point" : pin.name, pin.lat, pin.lon, 0); a.go(PhoneActivity.MAPS); return; } if (r != null) for (PhoneRadio.Friend f : r.friends()) if (f.id == id) person(f); };
        LinearLayout words = column();
        words.addView(title = a.over(a.text("", 32, a.T1, PhoneActivity.KEY)));
        words.addView(note = a.over(a.text("", 15, a.T2, PhoneActivity.REG)));
        note.setLineSpacing(0, 1.3f);
        note.setPadding(0, a.dp(7), 0, 0);
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-1, -2);
        at.setMargins(a.dp(16), a.dp(20), a.dp(s == null ? 16 : 84), 0);
        top.addView(words, at);
        if (s != null) {
            android.widget.ImageView off = new android.widget.ImageView(a);
            off.setImageDrawable(new TabIcon(TabIcon.POWER, a.T1, 0, a.getResources().getDisplayMetrics().density));
            off.setScaleType(android.widget.ImageView.ScaleType.CENTER);
            off.setPadding(0, 0, 0, a.dp(5));
            off.setBackground(new Key(a.S2, a.dp(12)));
            off.setContentDescription("Turn the radio off");
            off.setOnClickListener(v -> dialog("Turn the radio off?").setMessage("Friends won't be able to reach this phone.").setNegativeButton("Keep it on", null)
                    .setPositiveButton("Turn off", (d, w) -> { a.startService(new Intent(a, PhoneRadio.class).setAction("off")); h.postDelayed(a::build, 300); }).show());
            at = new FrameLayout.LayoutParams(a.dp(52), a.dp(54), Gravity.TOP | Gravity.END);
            at.setMargins(0, a.dp(16), a.dp(16), 0);
            top.addView(off, at);
        }
        a.stage(top);

        friends = null;
        log = null;
        regroup = null;
        if (s != null) {
            friends = a.card("Friends");
            log = a.text("", 15, a.T2, PhoneActivity.REG);
            log.setLineSpacing(0, 1.5f);
            a.card("Messages").addView(log);
        }

        dock.setBackgroundColor(a.BG);
        dock.setPadding(0, 0, 0, a.dp(12));
        if (s != null) {
            HorizontalScrollView side = new HorizontalScrollView(a);
            side.setHorizontalScrollBarEnabled(false);
            side.setClipToPadding(false);
            side.setPadding(a.dp(16), a.dp(10), a.dp(8), 0);
            LinearLayout row = new LinearLayout(a);
            row.addView(missed = chip("Play missed call", true, v -> { if (PhoneRadio.on != null) PhoneRadio.on.playMissed(); }));
            row.addView(regroup = chip("Meet here", true, v -> { PhoneRadio r = PhoneRadio.on; if (r != null) if (r.meeting()) r.endRegroup(); else r.regroup(); }));
            row.addView(again = chip("Play last call", false, v -> { if (PhoneRadio.on != null) PhoneRadio.on.playAgain(); }));
            for (int which : QUICK) row.addView(chip(Note.QUICK_TEXT[which], false, v -> {
                if (PhoneRadio.on == null) return;
                PhoneRadio.on.quick(which);
                Toast.makeText(a, "Sent: " + Note.QUICK_TEXT[which], Toast.LENGTH_SHORT).show();
            }));
            side.addView(row);
            dock.addView(side);
        }
        target = a.text("", 14, Look.asText(a.ACCENT, a.BG), PhoneActivity.MED);
        target.setGravity(Gravity.CENTER);
        target.setMinHeight(a.dp(44));
        target.setOnClickListener(v -> { if (PhoneRadio.on != null) PhoneRadio.on.talkTo(0); });
        dock.addView(target);
        talkLines = column();
        talkLines.setGravity(Gravity.CENTER);
        talkLines.setMinimumHeight(a.dp(128));
        talkLines.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(22));
        big = a.text("", 38, a.ON_ACCENT, PhoneActivity.KEY);
        big.setGravity(Gravity.CENTER);
        small = a.text("", 15, a.ON_ACCENT, PhoneActivity.MED);
        small.setGravity(Gravity.CENTER);
        small.setPadding(0, a.dp(7), 0, 0);
        talkLines.addView(big);
        talkLines.addView(small);
        talkLines.setOnTouchListener(this::press);
        talkLines.setOnClickListener(v -> { if (PhoneRadio.on == null) turnOn(); });
        talk = talkLines;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(a.dp(16), a.dp(10), a.dp(16), 0);
        dock.addView(talk, lp);
        start();
        draw();
    }

    private TextView chip(String s, boolean main, View.OnClickListener l) {
        TextView t = a.text(s, 16, main ? a.ON_ACCENT : a.T1, PhoneActivity.MED);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(a.dp(50));
        t.setPadding(a.dp(16), 0, a.dp(16), a.dp(5));
        t.setBackground(new Key(main ? a.ACCENT : a.S2, a.dp(12)));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(a.dp(8));
        t.setLayoutParams(lp);
        return t;
    }

    /** On the Setup tab: set once, then left alone. */
    void settings(LinearLayout set) {
        SharedPreferences p = PhoneRadio.prefs(a);
        String code = p.getString("code", "");
        a.item(set, "Channel", "Everybody nearby on the same channel can talk and see each other on the map", String.format(Locale.US, "%02d", PhoneRadio.channel(a)), v -> {
            p.edit().putInt("channel", PhoneRadio.channel(a) % 16 + 1).apply();
            again();
        });
        a.item(set, "Private code (optional)", code.isEmpty() ? "Off. The channel is enough to talk. Turn it on to keep strangers out." : Code.weak(code) ? "On, but easy to guess. Friends without it can't hear you." : "On. Friends without it can't hear you.", code.isEmpty() ? "OFF" : Code.show(code), v -> askCode());
        if (!code.isEmpty()) a.item(set, "Send the private code", "Sends the code to a friend. Only give it to people who may hear you and see where you are.", "SEND", v -> a.startActivity(android.content.Intent.createChooser(
                new android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, "Our Frostline private code: " + code + "\nIn the phone app: Setup, Private code. Channel " + PhoneRadio.channel(a) + "."), "Send the private code")));
        java.util.Map<Integer, String> no = Blocked.all(Store.sp(a));
        if (!no.isEmpty()) a.item(set, "Blocked people", String.join(", ", no.values()), String.valueOf(no.size()), v -> {
            Integer[] ids = no.keySet().toArray(new Integer[0]);
            dialog("Tap a name to unblock").setItems(no.values().toArray(new String[0]), (d, w) -> {
                if (PhoneRadio.on != null) PhoneRadio.on.block(ids[w], "", false); else { Blocked.set(Store.sp(a), ids[w], "", false); Blocked.push(a, Store.sp(a)); }
                a.build();
            }).setNegativeButton("Close", null).show();
        });
        a.item(set, "Friends see where I am", code.isEmpty() ? "While the radio is on. That is anybody nearby on your channel." : "While the radio is on", PhoneRadio.flag(a, "share") ? "ON" : "OFF", v -> flip("share"));
        long used = PhoneRadio.on == null ? 0 : PhoneRadio.on.dataUsed();
        a.item(set, "Mobile data a day", (code.isEmpty() ? "Only works with a private code. " : "") + "Used only when a friend is out of range. An hour of talking is about 15 to 20 MB. Wi-Fi doesn't count."
                + (used > 0 ? String.format(Locale.US, " Used today: %.1f MB.", used / 1e6) : ""), LIMITS[PhoneRadio.data(a)], v -> {
            p.edit().putInt("dataLimit", (PhoneRadio.data(a) + 1) % LIMITS.length).apply();       // the radio reads it by itself within 15 s
            a.build();
        });
        a.item(set, "Catch-up calls", "Friends who missed your call get it once they're back in Bluetooth range, and you get theirs. Works with everyone who has this on.", PhoneRadio.flag(a, "catchUp") ? "ON" : "OFF", v -> flip("catchUp"));
        a.item(set, "Read messages out loud", "\"Wait for me\" and the like: a strong buzz, then a voice reads it 5 seconds later.", PhoneRadio.flag(a, "aloud") ? "ON" : "OFF", v -> {
            p.edit().putBoolean("aloud", !PhoneRadio.flag(a, "aloud")).apply();
            a.build();
        });
        a.item(set, "Range booster", "For a spare phone. Leave it plugged in, high up with a clear view. It passes everyone's calls on, plays nothing and shares no position. Keep this off on the phone you carry.", PhoneRadio.booster(a) ? "ON" : "OFF", v -> {
            p.edit().putBoolean("booster", !PhoneRadio.booster(a)).apply();
            again();
        });
        a.item(set, "Noise remover", Cleaner.describe(p), null);
        int close = Store.sp(a).getInt("liftsClose", 0);
        a.item(set, "Lifts close", "Warns you, here and on your watch, in time for the last lift back", LastLift.time(close).toUpperCase(Locale.ROOT), v -> {
            android.app.TimePickerDialog t = new android.app.TimePickerDialog(a, (w, hour, min) -> { Store.setClose(a, hour * 60 + min); a.build(); }, close == 0 ? 16 : close / 60, close == 0 ? 30 : close % 60, android.text.format.DateFormat.is24HourFormat(a));
            t.setButton(AlertDialog.BUTTON_NEUTRAL, "No warning", (d, w) -> { Store.setClose(a, 0); a.build(); });
            t.show();
        });
    }
    private static final String[] LIMITS = {"OFF", "1 MB", "50 MB", "200 MB"};

    private LinearLayout column() { LinearLayout l = new LinearLayout(a); l.setOrientation(LinearLayout.VERTICAL); return l; }

    // ------------------------------------------------------------ live part

    private final Runnable soon = this::draw;
    private final Runnable every = new Runnable() { @Override public void run() { draw(); PhoneRadio r = PhoneRadio.on; if (r != null) r.looking(); h.postDelayed(this, 1000); } };

    void start() {
        if (on) return;
        on = true;
        SensorManager sm = a.getSystemService(SensorManager.class);
        Sensor c = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (c != null) sm.registerListener(this, c, SensorManager.SENSOR_DELAY_UI);
        h.postDelayed(every, 1000);
    }

    /** Another tab, or the app left the screen. The radio itself carries on. */
    void stop() {
        if (!on) return;
        on = false;
        h.removeCallbacksAndMessages(null);
        a.getSystemService(SensorManager.class).unregisterListener(this);
        PhoneRadio s = PhoneRadio.on;
        if (s == null) return;
        if (holding) { holding = false; s.talk(false); }
        s.changed = null;
        s.heading = Float.NaN;
        if (s.visible) s.setVisible(false);
    }

    private final float[] turn = new float[9], angles = new float[3];
    @Override public void onSensorChanged(SensorEvent e) {
        PhoneRadio s = PhoneRadio.on;
        if (s == null) return;
        SensorManager.getRotationMatrixFromVector(turn, e.values);
        s.heading = (float) Math.toDegrees(SensorManager.getOrientation(turn, angles)[0]);
        if (stage != null) stage.turn(s.heading);
    }
    @Override public void onAccuracyChanged(Sensor s, int x) { }

    private void draw() {
        if (!on) return;
        PhoneRadio s = PhoneRadio.on;
        if (s != null && !s.visible) { s.changed = () -> { h.removeCallbacks(soon); h.post(soon); }; s.setVisible(true); }
        if ((s == null) != (regroup == null)) { h.post(a::build); return; }        // switched on or off elsewhere
        int mode = s == null ? 0 : s.mode();
        List<PhoneRadio.Friend> all = s == null ? new ArrayList<>() : s.friends();
        String only = "";
        if (s != null && s.talkingTo() != 0) for (PhoneRadio.Friend f : all) if (f.id == s.talkingTo()) only = f.name;

        String main = s == null ? "TURN ON" : mode == 1 ? "ON AIR" : mode == 2 ? "LISTEN" : "HOLD TO TALK";
        String sub = s == null ? "Works without a watch" : mode == 2 ? s.status() : only.isEmpty() ? !s.heard() ? s.later() ? "Out of range. They get it when they're back" : "Nobody in range right now" : "Everyone hears you" : "Only " + only + " hears you";
        if (!(main + sub).equals(face)) {
            face = main + sub;
            int fill = mode == 1 ? LIVE : mode == 2 ? Store.COLORS[Math.floorMod(s.talkerColour(), Store.COLORS.length)] : a.ACCENT, ink = Look.on(fill);
            talk.setBackground(new Key(fill, a.dp(18)));
            big.setText(main);
            big.setTextColor(ink);
            small.setText(sub);
            small.setTextColor(ink);
        }
        target.setText(only.isEmpty() ? "" : "Talk to everyone instead");
        target.setVisibility(only.isEmpty() ? View.GONE : View.VISIBLE);

        String code = PhoneRadio.prefs(a).getString("code", "");
        title.setText((s == null ? "Radio off" : s.status()).toUpperCase(Locale.ROOT));
        String worn = HomeLogo.app(a) + " " + HomeLogo.dot(a) + (s != null);
        if (!worn.equals(note.getTag())) {
            note.setTag(worn);
            note.setCompoundDrawablePadding(a.dp(9));
            note.setCompoundDrawablesRelativeWithIntrinsicBounds(HomeLogo.logo(a, a.dp(30)), null, null, null);
            note.setGravity(Gravity.CENTER_VERTICAL);
        }
        note.setText(s == null ? "Talk to Frostline watches and phones nearby. No signal needed."
                : String.format(Locale.US, "Channel %02d", PhoneRadio.channel(a)) + (code.isEmpty() ? all.isEmpty() ? ". Friends on the same channel can talk." : "" : ", private code on" + (all.isEmpty() ? ". Friends need the same code." : "")));
        Location me = s == null ? null : s.where();
        List<GridStage.Mark> marks = new ArrayList<>();
        for (PhoneRadio.Friend f : all) {
            GridStage.Mark m = new GridStage.Mark();
            m.id = f.id;
            m.name = f.name;
            m.colour = Store.COLORS[Math.floorMod(f.colour, Store.COLORS.length)];
            m.out = s.isOut(f);
            m.talking = mode == 2 && s.talking() == f.id;
            boolean known = me != null && !Double.isNaN(f.lat);
            m.metres = known ? (float) Geo.metres(me.getLatitude(), me.getLongitude(), f.lat, f.lon) : 0;
            m.bearing = known ? Geo.bearing(me.getLatitude(), me.getLongitude(), f.lat, f.lon) : Float.NaN;
            m.far = known ? (m.out ? "last seen " : "") + (m.metres < 15 ? m.out ? "here" : "beside you" : m.metres < 1000 ? Math.round(m.metres / 5) * 5 + " m" : String.format(Locale.US, "%.1f km", m.metres / 1000)) : m.out ? "out of range" : "in range";
            marks.add(m);
        }
        Note pin = s == null ? null : s.meetPoint();
        if (pin != null && me != null) {                       // the meeting point stands among the friends
            GridStage.Mark m = new GridStage.Mark();
            m.id = PIN;
            m.name = pin.name.isEmpty() ? "Meet here" : pin.name;
            m.colour = a.ACCENT;
            m.metres = (float) Geo.metres(me.getLatitude(), me.getLongitude(), pin.lat, pin.lon);
            m.bearing = Geo.bearing(me.getLatitude(), me.getLongitude(), pin.lat, pin.lon);
            m.far = m.metres < 15 ? "you're here" : m.metres < 1000 ? Math.round(m.metres / 5) * 5 + " m" : String.format(Locale.US, "%.1f km", m.metres / 1000);
            marks.add(m);
        }
        stage.set(s != null, mode == 1, marks);
        if (s == null) return;
        CatchUp.Missed m0 = mode == 0 ? s.missed() : null;
        missed.setVisibility(m0 == null ? View.GONE : View.VISIBLE);
        if (m0 != null) { int n = s.catchUp.unheard(); missed.setText(m0.played ? "Play missed call again" : n > 1 ? "Play " + n + " missed calls" : "Play missed call, " + m0.seconds + " s"); }
        again.setVisibility(s.replay.any() && mode == 0 ? View.VISIBLE : View.GONE);
        regroup.setText(s.pinning() ? "Finding you" : s.meeting() ? "Clear meeting point" : "Meet here");
        String told = s.pinned();
        if (!told.isEmpty()) Toast.makeText(a, told, Toast.LENGTH_LONG).show();
        String l = String.join("\n", s.log());
        log.setText(l.isEmpty() ? "Messages and alerts show up here." : l);

        StringBuilder key = new StringBuilder();
        for (PhoneRadio.Friend f : all) key.append(f.id).append(f.name).append(s.describe(f)).append(s.isOut(f)).append(f.colour);
        if (key.toString().equals(drawn)) return;              // don't rebuild under somebody's finger
        drawn = key.toString();
        friends.removeAllViews();
        if (all.isEmpty()) {
            TextView t = a.text("Nobody yet. They appear by themselves once their radio is on nearby, on the same channel" + (code.isEmpty() ? "." : " and with the same private code."), 15, a.T2, PhoneActivity.REG);
            t.setLineSpacing(0, 1.35f);
            friends.addView(t);
        }
        for (PhoneRadio.Friend f : all) {
            boolean out = s.isOut(f);
            LinearLayout r = a.item(friends, f.name, s.describe(f), v -> person(f));
            GradientDrawable dot = new GradientDrawable();     // full: here. Ring: out of range
            dot.setShape(GradientDrawable.OVAL);
            int col = Look.asText(Store.COLORS[Math.floorMod(f.colour, Store.COLORS.length)], a.S1);
            if (out) dot.setStroke(a.dp(3), col); else dot.setColor(col);
            View d = new View(a);
            d.setBackground(dot);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(a.dp(16), a.dp(16));
            dl.setMarginEnd(a.dp(16));
            r.addView(d, 0, dl);
        }
    }

    private void person(PhoneRadio.Friend f) {
        PhoneRadio s = PhoneRadio.on;
        if (s == null) return;
        List<String> what = new ArrayList<>(Arrays.asList("Talk only to " + f.name, "Find " + f.name));
        if (!Double.isNaN(f.lat)) what.add("Directions to " + f.name);
        what.add("Block " + f.name);
        dialog(f.name).setItems(what.toArray(new String[0]), (d, w) -> {
            String k = what.get(w);
            if (w == 0) s.talkTo(f.id);
            else if (w == 1) { s.find(f.id); Toast.makeText(a, "Asking where they are", Toast.LENGTH_LONG).show(); }
            else if (k.startsWith("Directions")) { PhoneNav.of(a).go(f.name, f.lat, f.lon, f.id); a.go(PhoneActivity.MAPS); }
            else block(s, f);
        }).show();
    }

    private void block(PhoneRadio s, PhoneRadio.Friend f) {
        boolean open = PhoneRadio.prefs(a).getString("code", "").isEmpty();
        dialog("Block " + f.name + "?").setMessage("You won't hear them or see them, here and on your watch. They can still hear you" + (open ? " on this channel. To stop that, use a private code." : " while they have your private code. To stop that, change the code."))
                .setPositiveButton("Block", (d, w) -> { s.block(f.id, f.name, true); h.postDelayed(a::build, 300); }).setNegativeButton("Cancel", null).show();
    }

    // ------------------------------------------------------------ talking and turning on

    @SuppressLint("ClickableViewAccessibility")
    private boolean press(View v, MotionEvent e) {
        PhoneRadio s = PhoneRadio.on;
        if (s == null) return false;                            // off: an ordinary tap turns it on
        int k = e.getActionMasked();
        if (k == MotionEvent.ACTION_DOWN) {
            if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_MIC);
                return true;
            }
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            holding = true;
            s.talk(true);
        } else if ((k == MotionEvent.ACTION_UP || k == MotionEvent.ACTION_CANCEL) && holding) {
            holding = false;
            s.talk(false);
        }
        return true;
    }

    private void turnOn() {
        if (Store.name(a).trim().isEmpty()) {
            Toast.makeText(a, "Add your name first, so friends see who is calling", Toast.LENGTH_LONG).show();
            a.go(PhoneActivity.SETUP);
            return;
        }
        List<String> ask = new ArrayList<>();
        for (String p : needed()) if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) ask.add(p);
        if (ask.isEmpty()) go(); else a.requestPermissions(ask.toArray(new String[0]), ASK_ON);
    }

    private static List<String> needed() {
        List<String> l = new ArrayList<>(Arrays.asList(Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION));
        if (Build.VERSION.SDK_INT >= 31) l.addAll(Arrays.asList(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT));
        if (Build.VERSION.SDK_INT >= 33) l.addAll(Arrays.asList(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS));
        return l;
    }

    void answered(int code) {
        if (code != ASK_ON) return;
        boolean ok = a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                && (Build.VERSION.SDK_INT < 31 || a.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED);
        if (ok) { go(); return; }
        dialog("Permissions needed").setMessage("The radio needs Nearby devices and precise Location to find friends over Bluetooth.")
                .setPositiveButton("Open settings", (d, w) -> a.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", a.getPackageName(), null)))).setNegativeButton("Not now", null).show();
    }

    private void go() { a.startForegroundService(new Intent(a, PhoneRadio.class)); h.postDelayed(a::build, 500); }

    // ------------------------------------------------------------ setup

    private void flip(String k) {
        PhoneRadio.prefs(a).edit().putBoolean(k, !PhoneRadio.flag(a, k)).apply();
        again();
    }

    private void again() {
        if (PhoneRadio.on != null) a.startForegroundService(new Intent(a, PhoneRadio.class).setAction("again"));
        a.build();
    }

    private void askCode() {
        SharedPreferences p = PhoneRadio.prefs(a);
        String was = p.getString("code", "");
        EditText e = new EditText(a);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(Code.show(was));
        AlertDialog d = dialog("Private code").setMessage("You don't need one. With a code, only friends who typed the same one can hear you and see where you are, and mobile data can reach friends out of range. Leave it empty for an open channel. It goes to your own watch too.").setView(e)
                .setNegativeButton(was.isEmpty() ? "Cancel" : "Turn off", null).setNeutralButton("Make a strong one", null).setPositiveButton("Save", null).show();
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> { e.setText(Code.show(Code.make())); e.setSelection(e.length()); });
        if (!was.isEmpty()) d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> { e.setText(""); d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); });
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String c = Code.clean(e.getText().toString());
            if (c.equals(was)) { d.dismiss(); return; }
            if (!c.isEmpty() && c.length() < Code.MIN) { e.setError("At least " + Code.MIN); return; }
            d.dismiss();
            new Thread(() -> {                                   // making the key is slow on purpose
                try {
                    p.edit().putString("code", c).putString("key", c.isEmpty() ? "" : Base64.encodeToString(Proto.groupKey(c), Base64.NO_WRAP)).remove("mailAfter").commit();
                    try { Store.pushCode(a, c); } catch (RuntimeException ignored) { }      // no watch
                    a.runOnUiThread(() -> { again(); if (!c.isEmpty()) Toast.makeText(a, "Now send it to your friends: Send the private code", Toast.LENGTH_LONG).show(); });
                } catch (java.security.GeneralSecurityException x) { a.runOnUiThread(() -> Toast.makeText(a, "Couldn't save the code", Toast.LENGTH_LONG).show()); }
            }, "key").start();
        });
    }

    private AlertDialog.Builder dialog(String title) { return new AlertDialog.Builder(a).setTitle(title); }
}
