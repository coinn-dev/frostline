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
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** The phone as a radio of its own: no watch needed. The talk key stays at the bottom; everything else scrolls. */
final class RadioTab implements SensorEventListener {
    static final int ASK_ON = 21, ASK_MIC = 22;
    private static final int LIVE = 0xFFFF4B3A;
    private static final int[] QUICK = {0, 1, 5, 3, 2, 4};

    private final PhoneActivity a;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout friends, talkLines;
    private View talk;
    private TextView big, small, note, log, regroup, target;
    private String drawn = "", face = "";
    private boolean holding, on;

    RadioTab(PhoneActivity a) { this.a = a; }

    /** Fills the page and the strip above the tabs. */
    void show(LinearLayout root, LinearLayout dock) {
        drawn = face = "";
        PhoneRadio s = PhoneRadio.on;
        LinearLayout card = a.card("Friends");
        note = a.text("", 14, a.T2, PhoneActivity.REG);
        note.setLineSpacing(0, 1.3f);
        card.addView(note);
        friends = column();
        card.addView(friends);

        regroup = null;
        log = null;
        if (s != null) {
            LinearLayout send = a.card("Send to everyone");
            for (int i = 0; i < QUICK.length; i += 2) {
                LinearLayout row = new LinearLayout(a);
                for (int k = 0; k < 2; k++) {
                    int which = QUICK[i + k];
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
                    if (k == 1) lp.setMarginStart(a.dp(8));
                    row.addView(a.button(Note.QUICK_TEXT[which], false, v -> { if (PhoneRadio.on != null) PhoneRadio.on.quick(which); }), lp);
                }
                send.addView(row, a.gap(i == 0 ? 0 : 8));
            }
            send.addView(regroup = a.button("Meet at my spot", true, v -> {
                PhoneRadio r = PhoneRadio.on;
                if (r != null) if (r.meeting()) r.endRegroup(); else r.regroup();
            }), a.gap(8));
            send.addView(log = a.text("", 14, a.T2, PhoneActivity.REG), a.gap(14));
            log.setLineSpacing(0, 1.45f);
        }

        LinearLayout set = a.card("Radio setup");
        SharedPreferences p = PhoneRadio.prefs(a);
        String code = p.getString("code", "");
        row(set, "Group code", code.isEmpty() ? "Not set" : code, v -> askCode());
        row(set, "Channel", String.format(Locale.US, "CH %02d", PhoneRadio.channel(a)), v -> {
            p.edit().putInt("channel", PhoneRadio.channel(a) % 16 + 1).apply();
            again();
        });
        row(set, "Friends see where I am", PhoneRadio.flag(a, "share") ? "While the radio is on" : "Off", v -> flip("share"));
        long used = s == null ? 0 : s.dataUsed();
        row(set, "Mobile data a day", PhoneRadio.data(a) == 0 ? "Off" : code.isEmpty() ? "Needs a group code" : LIMITS[PhoneRadio.data(a)] + (used > 0 ? String.format(Locale.US, ", %.1f used", used / 1e6) : ""), v -> {
            p.edit().putInt("dataLimit", (PhoneRadio.data(a) + 1) % LIMITS.length).apply();       // the radio reads it by itself within 15 s
            a.build();
        });
        TextView why = a.text("Used only when a friend is out of range. An hour of talking is about 15 MB. Wi-Fi doesn't count.", 13, a.T2, PhoneActivity.REG);
        why.setLineSpacing(0, 1.3f);
        set.addView(why, a.gap(10));
        row(set, "Noise remover", Cleaner.describe(p), v -> { });
        if (s != null) set.addView(a.button("Radio off", false, v -> {
            a.startService(new Intent(a, PhoneRadio.class).setAction("off"));
            h.postDelayed(a::build, 300);
        }), a.gap(16));

        dock.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(12));
        target = a.text("", 14, a.ACCENT_TEXT, PhoneActivity.MED);
        target.setGravity(Gravity.CENTER);
        target.setPadding(0, a.dp(8), 0, a.dp(12));
        target.setOnClickListener(v -> { if (PhoneRadio.on != null) PhoneRadio.on.talkTo(0); });
        dock.addView(target);
        talkLines = column();
        talkLines.setGravity(Gravity.CENTER);
        talkLines.setMinimumHeight(a.dp(124));
        talkLines.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(20));
        big = a.text("", 34, a.ON_ACCENT, PhoneActivity.KEY);
        big.setGravity(Gravity.CENTER);
        small = a.text("", 14, a.ON_ACCENT, PhoneActivity.MED);
        small.setGravity(Gravity.CENTER);
        small.setPadding(0, a.dp(8), 0, 0);
        talkLines.addView(big);
        talkLines.addView(small);
        talkLines.setOnTouchListener(this::press);
        talkLines.setOnClickListener(v -> { if (PhoneRadio.on == null) turnOn(); });
        talk = talkLines;
        dock.addView(talk, new LinearLayout.LayoutParams(-1, -2));
        start();
        draw();
    }

    private static final String[] LIMITS = {"Off", "1 MB, messages only", "50 MB, with voice", "200 MB, with voice"};

    private void row(LinearLayout card, String name, String value, View.OnClickListener l) {
        LinearLayout r = column();
        r.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(15));
        r.setBackground(new Key(a.S2, a.dp(9)));
        r.addView(a.text(name, 13, a.T2, PhoneActivity.REG));
        TextView v = a.text(value, 18, a.T1, PhoneActivity.KEY);
        v.setPadding(0, a.dp(4), 0, 0);
        r.addView(v);
        r.setOnClickListener(l);
        card.addView(r, a.gap(card.getChildCount() == 0 ? 0 : 8));
    }

    private LinearLayout column() { LinearLayout l = new LinearLayout(a); l.setOrientation(LinearLayout.VERTICAL); return l; }

    // ------------------------------------------------------------ live part

    private final Runnable soon = this::draw;
    private final Runnable every = new Runnable() { @Override public void run() { draw(); h.postDelayed(this, 1000); } };

    void start() {
        if (on) return;
        on = true;
        SensorManager sm = a.getSystemService(SensorManager.class);
        Sensor c = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (c != null) sm.registerListener(this, c, 200_000);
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
    }
    @Override public void onAccuracyChanged(Sensor s, int x) { }

    private void draw() {
        if (!on) return;
        PhoneRadio s = PhoneRadio.on;
        if (s != null && !s.visible) { s.changed = () -> { h.removeCallbacks(soon); h.post(soon); }; s.setVisible(true); }
        if ((s == null) != (regroup == null)) { h.post(a::build); return; }        // switched on or off elsewhere
        int mode = s == null ? 0 : s.mode();
        List<PhoneRadio.Friend> all = s == null ? new ArrayList<>() : s.friends();

        String main = s == null ? "TURN ON" : mode == 1 ? "ON AIR" : mode == 2 ? "LISTEN" : "HOLD TO TALK", sub = s == null ? "Works without a watch" : s.status();
        if (!(main + sub).equals(face)) {
            face = main + sub;
            int fill = mode == 1 ? LIVE : mode == 2 ? Store.COLORS[Math.floorMod(s.talkerColour(), Store.COLORS.length)] : a.ACCENT, ink = Look.on(fill);
            talk.setBackground(new Key(fill, a.dp(16)));
            big.setText(main);
            big.setTextColor(ink);
            small.setText(sub);
            small.setTextColor(ink);
        }
        String only = "";
        if (s != null && s.talkingTo() != 0) for (PhoneRadio.Friend f : all) if (f.id == s.talkingTo()) only = "Only " + f.name + " hears you. Tap for everyone";
        target.setText(only);
        target.setVisibility(only.isEmpty() ? View.GONE : View.VISIBLE);

        note.setText(s == null ? "Turn the radio on to talk with Frostline watches and phones nearby. No signal needed." : "Looking for friends. They need the same channel and group code.");
        note.setVisibility(s == null || all.isEmpty() ? View.VISIBLE : View.GONE);
        if (s != null) {
            regroup.setText((s.meeting() ? "Clear meeting point" + s.meetText() : "Meet at my spot").toUpperCase(Locale.ROOT));
            String l = String.join("\n", s.log());
            log.setText(l);
            log.setVisibility(l.isEmpty() ? View.GONE : View.VISIBLE);
        }

        StringBuilder key = new StringBuilder();
        for (PhoneRadio.Friend f : all) key.append(f.id).append(f.name).append(s.describe(f)).append(s.isOut(f)).append(f.colour);
        if (key.toString().equals(drawn)) return;              // don't rebuild under somebody's finger
        drawn = key.toString();
        friends.removeAllViews();
        for (PhoneRadio.Friend f : all) {
            boolean out = s.isOut(f);
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(a.dp(14), a.dp(11), a.dp(14), a.dp(15));
            r.setBackground(new Key(a.S2, a.dp(9)));
            android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();     // full: here. Ring: out of range
            dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            int col = Look.asText(Store.COLORS[Math.floorMod(f.colour, Store.COLORS.length)], a.S2);
            if (out) dot.setStroke(a.dp(3), col); else dot.setColor(col);
            View d = new View(a);
            d.setBackground(dot);
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
            dl.setMarginEnd(a.dp(14));
            r.addView(d, dl);
            LinearLayout t = column();
            t.addView(a.text(f.name, 20, a.T1, PhoneActivity.KEY));
            TextView what = a.text(s.describe(f), 14, a.T2, PhoneActivity.REG);
            what.setLineSpacing(0, 1.3f);
            what.setPadding(0, a.dp(4), 0, 0);
            t.addView(what);
            r.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
            r.setOnClickListener(v -> person(f));
            friends.addView(r, a.gap(friends.getChildCount() == 0 ? 0 : 8));
        }
    }

    private void person(PhoneRadio.Friend f) {
        PhoneRadio s = PhoneRadio.on;
        if (s == null) return;
        dialog(f.name).setItems(new String[]{"Talk only to " + f.name, "Find " + f.name}, (d, w) -> {
            if (w == 0) s.talkTo(f.id);
            else {
                s.find(f.id);
                Toast.makeText(a, "Asking where they are", Toast.LENGTH_LONG).show();
            }
        }).show();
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
        EditText e = new EditText(a);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setText(p.getString("code", ""));
        dialog("Group code").setMessage("Type the same code as on every watch. Leave it empty for none.").setView(e)
                .setNegativeButton("Cancel", null).setPositiveButton("Save", (d, w) -> {
                    String c = e.getText().toString().trim();
                    if (c.equals(p.getString("code", ""))) return;
                    new Thread(() -> {                           // making the key is slow on purpose
                        try {
                            p.edit().putString("code", c).putString("key", c.isEmpty() ? "" : Base64.encodeToString(Proto.groupKey(c), Base64.NO_WRAP)).remove("mailAfter").commit();
                            a.runOnUiThread(this::again);
                        } catch (java.security.GeneralSecurityException x) { a.runOnUiThread(() -> Toast.makeText(a, "Couldn't save the code", Toast.LENGTH_LONG).show()); }
                    }, "key").start();
                }).show();
    }

    private AlertDialog.Builder dialog(String title) { return new AlertDialog.Builder(a).setTitle(title); }
}
