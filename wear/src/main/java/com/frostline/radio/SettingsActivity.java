package com.frostline.radio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Vibrator;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.function.Supplier;

/** Settings. Tap a row to change it; turn the bezel to scroll. */
public class SettingsActivity extends Activity {
    private void nextChannel() {
        int ch = Prefs.get(this, Prefs.CH) % 16 + 1;
        Prefs.put(this, Prefs.CH, ch);
        PhoneLink.pushProfile(this);
        if (RadioService.get() != null) startForegroundService(new Intent(this, RadioService.class).putExtra(RadioService.EXTRA_CHANNEL, ch));
    }

    static final String EXTRA_ADVANCED = "advanced";
    static final String EXTRA_ONBOARD = "onboard", EXTRA_MORE = "more", EXTRA_COLOURS = "colours", EXTRA_MAPS = "maps";

    private ScrollView sv;
    private LinearLayout list;
    private boolean onboard, more, colours;
    private Vibrator vibrator;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        onboard = getIntent().getBooleanExtra(EXTRA_ONBOARD, false);
        more = getIntent().getBooleanExtra(EXTRA_MORE, false);
        colours = getIntent().getBooleanExtra(EXTRA_COLOURS, false);
        vibrator = getSystemService(Vibrator.class);
        sv = WearList.scroller(this);
        list = WearList.column(this);
        sv.addView(list);
        setContentView(sv);
        build();
    }

    @Override protected void onResume() {
        super.onResume();
        sv.requestFocus();
        build();
    }

    @Override public boolean onGenericMotionEvent(MotionEvent ev) {
        return WearList.rotary(sv, ev) || super.onGenericMotionEvent(ev);
    }

    private void build() {
        Ui.load(this);
        sv.setBackground(Ui.backdropDrawable());
        list.removeAllViews();
        Context c = this;
        if (onboard) {
            list.addView(WearList.title(c, "Welcome to Frostline"));
            list.addView(WearList.note(c, "Friends see your name and colour, and feel your buzz when you call"));
        } else if (colours) {
            buildColours();
            return;
        } else if (getIntent().getBooleanExtra(EXTRA_MAPS, false)) {
            buildMaps();
            return;
        } else if (!more) {
            // The short menu: only what you need on the mountain, as big keys.
            android.widget.ImageView logo = new android.widget.ImageView(c);
            Faces.Now live = Faces.Now.of(c);
            logo.setImageDrawable(new Logo(live.app, live.dot, live.on, WearList.dp(c, 44)));
            logo.setContentDescription("Frostline, " + live.title());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WearList.dp(c, 44), WearList.dp(c, 44));
            lp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = WearList.dp(c, 6);
            list.addView(logo, lp);
            list.addView(WearList.title(c, "Menu"));
            String update = Updater.waiting(c);
            if (update != null) list.addView(WearList.button(c, "Update to " + update, true, this::update));
            TextView help = WearList.button(c, "Help", true, () -> startActivity(new Intent(c, HelpActivity.class)));
            help.setBackground(new Key(Ui.LIVE, WearList.dp(c, 8)));
            help.setTextColor(Ui.onColor(Ui.LIVE));
            list.addView(help);
            list.addView(WearList.button(c, "Messages", false, () -> startActivity(new Intent(c, MessagesActivity.class))));
            RadioService now = RadioService.get();
            CatchUp.Missed miss = now == null ? null : now.group.catchUp.next(android.os.SystemClock.elapsedRealtime());
            if (miss != null && !miss.played) list.addView(WearList.button(c, "Play missed call", true, () -> { if (!now.playMissed()) Toast.makeText(c, "Somebody is talking", Toast.LENGTH_SHORT).show(); }));
            if (now != null && now.replay.any()) list.addView(WearList.button(c, "Play last call", false, () -> { if (!now.playAgain()) Toast.makeText(c, "Somebody is talking", Toast.LENGTH_SHORT).show(); }));
            list.addView(WearList.button(c, "Directions", false, () -> startActivity(new Intent(c, DirectionsActivity.class))));
            list.addView(WearList.button(c, "Find a friend", false, () -> startActivity(new Intent(c, TalkToActivity.class).putExtra(TalkToActivity.EXTRA_FIND, true))));
            list.addView(WearList.button(c, "Group today", false, () -> startActivity(new Intent(c, DayActivity.class))));
            row("Lifts close", () -> LastLift.time(Prefs.get(c, Prefs.CLOSE)), () -> Trail.setClose(c, LastLift.next(Prefs.get(c, Prefs.CLOSE))), 0);
            choice("Call volume", Prefs.VOICE, VOLUMES);
            row("Colours", () -> Prefs.get(c, Prefs.DISPLAY) == 1 ? "Night, all red" : Look.groundName(Prefs.get(c, Prefs.GROUND)), this::openColours, Ui.ACCENT);
            if (Bridge.configured(c)) {
                row("iPhone friends", () -> {
                    RadioService s = RadioService.get();
                    return s != null ? s.bridge.describe() : Prefs.get(c, Prefs.ZELLO) == 1 ? "On" : "Off";
                }, () -> {
                    Prefs.put(c, Prefs.ZELLO, 1 - Prefs.get(c, Prefs.ZELLO));
                    RadioService s = RadioService.get();
                    if (s != null) s.bridge.apply(true);
                    list.postDelayed(this::build, 4000);
                }, 0);
                RadioService z = RadioService.get();
                if (z != null && z.bridge.online()) list.addView(WearList.button(c, "Send them my spot", false, () -> {
                    Toast.makeText(c, "Finding you", Toast.LENGTH_SHORT).show();
                    z.shareWithZello(ok -> Toast.makeText(c, ok ? "Sent to your iPhone friends" : z.bridge.locations() ? "No GPS yet" : "This channel doesn't take locations", Toast.LENGTH_LONG).show());
                }));
            }
            list.addView(WearList.button(c, "More settings", false,
                    () -> startActivity(new Intent(c, SettingsActivity.class).putExtra(EXTRA_MORE, true))));
            list.addView(WearList.button(c, "Radio off", false, () -> {
                startService(new Intent(c, RadioService.class).setAction(RadioService.ACTION_STOP));
                finishAffinity();
            }));
            return;
        } else {
            list.addView(WearList.title(c, getIntent().getBooleanExtra(EXTRA_ADVANCED, false) ? "Advanced" : "More settings"));
        }

        if (!getIntent().getBooleanExtra(EXTRA_ADVANCED, false)) {
        list.addView(WearList.header(c, "You"));
        row("Name", () -> Prefs.myName(c), () -> editText("Your name", Prefs.NAME, Prefs.myName(c), 16, true), 0);
        row("Colour", () -> Prefs.COLOR_NAMES[Prefs.myColorIdx(c)], () -> {
            Prefs.put(c, Prefs.COLOR, (Prefs.myColorIdx(c) + 1) % Prefs.COLORS.length);
            profileChanged();
        }, Prefs.COLORS[Prefs.myColorIdx(c)]);
        row("I ride", () -> Prefs.SPORTS[Prefs.mySport(c)], () -> {
            Prefs.put(c, Prefs.SPORT, (Prefs.mySport(c) + 1) % Prefs.SPORTS.length);
            profileChanged();
        }, 0);
        }
        if (onboard) {
            list.addView(WearList.header(c, "Your group"));
            row("Channel", () -> Ui.ch(Prefs.get(c, Prefs.CH)) + " · next ›", this::nextChannel, 0);
            list.addView(WearList.note(c, "Everybody nearby on the same channel can talk"));
            list.addView(WearList.button(c, "Done", true, () -> {
                Prefs.sp(c).edit().putBoolean(Prefs.PROFILE_SET, true).apply();
                PhoneLink.pushProfile(c);
                finish();
            }));
            list.addView(WearList.note(c, "Then press the big button to talk. You can change all this later in Menu"));
            return;
        }

        if (!getIntent().getBooleanExtra(EXTRA_ADVANCED, false)) {
            list.addView(WearList.header(c, "Talking"));
            choice("Talk button", Prefs.MODE, new String[]{"Hold to talk", "Tap on, tap off"});
            choice("Noise cancelling", Prefs.NOISE, NOISE_NAMES);
            row("Noise remover", () -> Cleaner.describe(Prefs.sp(c)), () -> { }, 0);
            list.addView(WearList.button(c, "Hear my voice", false, () -> {
                RadioService s = RadioService.get();
                boolean ok = s != null && s.testVoice();
                Toast.makeText(c, ok ? "Talk for 4 seconds, then listen" : "Open the radio first, and wait until nobody is talking", Toast.LENGTH_LONG).show();
            }));
            row("Catch-up calls", () -> Prefs.get(c, Prefs.CATCH_UP) == 1 ? "On" : "Off", () -> {
                Prefs.put(c, Prefs.CATCH_UP, 1 - Prefs.get(c, Prefs.CATCH_UP));
                RadioService s = RadioService.get();
                if (s != null) s.group.catchSetting();
            }, 0);
            list.addView(WearList.note(c, "Friends who missed a call get it once they're back in range. Both sides need this on"));
            choice("Read messages out loud", Prefs.ALOUD, new String[]{"Off", "On"});
            list.addView(WearList.note(c, "\"Wait for me\" and the like: a strong buzz, then a voice reads it 5 seconds later"));
            choice("Gloves", Prefs.GLOVE, new String[]{"Off", "On, stronger clicks"});
            list.addView(WearList.header(c, "Map and days"));
            choice("Friends see where I am", Prefs.SHARE_POS, new String[]{"Off", "While recording, or when they look"});
            choice("Units", Prefs.UNITS, new String[]{"km/h and m", "mph and ft"});
            list.addView(WearList.button(c, "Resort maps", false, () -> startActivity(new Intent(c, SettingsActivity.class).putExtra(EXTRA_MAPS, true))));
            list.addView(WearList.button(c, "Send today to phone", false, this::sendDay));
            list.addView(WearList.header(c, "Battery"));
            choice("Power", Prefs.POWER, new String[]{"Balanced", "Maximum saving"});
            RadioService on = RadioService.get();
            if (on != null) list.addView(WearList.panel(c, "Battery used", on.batteryUse()));
            list.addView(WearList.note(c, "Maximum saving is slower to find friends and tracks your runs less often. It comes on by itself at 30%"));
            list.addView(WearList.button(c, "Advanced", false, () -> startActivity(new Intent(c, SettingsActivity.class).putExtra(EXTRA_MORE, true).putExtra(EXTRA_ADVANCED, true))));
            list.addView(WearList.note(c, "Frostline " + BuildConfig.VERSION_NAME.replace(" dev", "") + (BuildConfig.DEV ? " dev" : "")));
            return;
        }

        list.addView(WearList.header(c, "Talk button"));
        choice("Size", Prefs.SIZE, new String[]{"Small", "Medium", "Large", "Huge"});
        row("Label", () -> Prefs.label(c), () -> editText("Button label, blank for default", Prefs.LABEL,
                Prefs.sp(c).getString(Prefs.LABEL, ""), 14, false), 0);
        choice("Press delay", Prefs.DELAY, new String[]{"None", "0.15 s", "0.3 s", "0.5 s"});
        choice("Talk limit", Prefs.MAXTALK, new String[]{"15 s", "30 s", "60 s", "2 min", "No limit"});
        choice("Click strength", Prefs.HAPTIC, new String[]{"Off", "Light", "Strong"});
        choice("Beep before talking", Prefs.TALK_TONE, new String[]{"Off", "On"});
        choice("Opening the app", Prefs.LAUNCH_TALK, new String[]{"Shows the radio", "Starts talking"});
        list.addView(WearList.note(c, "The talk limit stops a button pressed in a pocket from talking all day"));

        list.addView(WearList.header(c, "Group"));
        row("Channel", () -> Ui.ch(Prefs.get(c, Prefs.CH)) + " · next ›", this::nextChannel, 0);
        row("Private code", () -> Prefs.code(c).isEmpty() ? "Off, the channel is enough" : Code.show(Prefs.code(c)) + (Code.weak(Prefs.code(c)) ? ", easy to guess" : ""), () -> startActivity(new Intent(c, CodeActivity.class)), 0);
        choice("Relay for friends", Prefs.RELAY, new String[]{"Off", "On"});
        choice("Mobile data a day", Prefs.DATA, new String[]{"Off", "1 MB, messages only", "50 MB, with voice", "200 MB, with voice"});
        row("Used today", () -> { RadioService s = RadioService.get(); return s == null ? "Radio is off" : String.format(java.util.Locale.US, "%.1f MB", s.group.dataUsed() / 1e6); }, () -> { }, 0);
        list.addView(WearList.note(c, "Used only when a friend is out of range. An hour of talking is about 15 MB. Wi-Fi doesn't count. Only works with a private code"));
        choice("Reply to private calls", Prefs.AUTO_REPLY, new String[]{"Off", "Next press, within 20 s"});
        list.addView(WearList.note(c, "Everybody nearby on the same channel can talk. With a private code, only those who have it. Relaying passes voice on to friends out of range"));

        list.addView(WearList.header(c, "Sound"));
        choice("Play calls through", Prefs.SPEAKER, new String[]{"Media", "Alarm, may be louder"});
        row("Last call heard", () -> { RadioService s = RadioService.get(); return s == null || s.lastCall.isEmpty() ? "None yet" : s.lastCall; }, () -> { }, 0);
        row("Last call sent", () -> { RadioService s = RadioService.get(); return s == null || s.lastSent.isEmpty() ? "None yet" : s.lastSent; }, () -> { }, 0);
        choice("Mic boost", Prefs.MIC, new String[]{"1×", "2×", "3×", "4×"});
        list.addView(WearList.note(c, "Quiet talking and whispers are turned up by themselves"));
        choice("Wind filter", Prefs.WIND, new String[]{"Off", "On"});
        choice("Sound after a call", Prefs.END_TONE, new String[]{"Off", "Beep", "Double beep", "Chirp"});

        list.addView(WearList.header(c, "Who's calling"));
        row("Default buzz", () -> Vibes.NAMES[Prefs.get(c, Prefs.DEF_VIBE)], () -> {
            int v = (Prefs.get(c, Prefs.DEF_VIBE) + 1) % Vibes.NAMES.length;
            Prefs.put(c, Prefs.DEF_VIBE, v);
            Vibes.play(vibrator, v, "Frostline");
        }, 0);
        boolean any = false;
        for (int id : Prefs.contacts(c)) {
            any = true;
            final String name = Prefs.contactName(c, id);
            int colorIdx = Prefs.sp(c).getInt("cc_" + id, 0);
            row(name, () -> Vibes.label(Prefs.vibeFor(c, id), name), () -> {
                int v = (Prefs.vibeFor(c, id) + 1) % Vibes.NAMES.length;
                Prefs.setVibe(c, id, v);
                Vibes.play(vibrator, v, name);
            }, Prefs.COLORS[Math.floorMod(colorIdx, Prefs.COLORS.length)]);
        }
        if (!any) list.addView(WearList.note(c, "Friends appear here after you link once, so you can give each a buzz"));
        else list.addView(WearList.button(c, "Forget all callers", false, () -> { Prefs.forgetContacts(c); build(); }));

        if (BuildConfig.DEV) {
            list.addView(WearList.header(c, "Developer"));
            list.addView(WearList.button(c, "Test broadcast to everyone", true, () -> {
                RadioService s = RadioService.get();
                boolean ok = s != null && s.testBroadcast();
                Toast.makeText(c, ok ? "Sending 10 notes. Results in about 16 s" : "Nobody is linked, or you're talking", Toast.LENGTH_LONG).show();
            }));
            row("Test results", () -> { RadioService s = RadioService.get(); return s == null || s.testResult.isEmpty() ? "None yet. Tap to refresh" : s.testResult; }, () -> { }, 0);
            list.addView(WearList.note(c, "Plays on every watch in the group, even if somebody is talking. Only this version has it"));
        }

        list.addView(WearList.header(c, "Tracking"));
        choice("GPS", Prefs.GPS_RATE, new String[]{"Every 1 s", "Every 3 s", "Every 5 s"});
        list.addView(WearList.note(c, "GPS slows down by itself on lifts and breaks"));
        choice("Map detail", Prefs.DETAIL, new String[]{"Simple", "Everything"});
        choice("Send day to phone", Prefs.AUTO_SEND, new String[]{"Manually", "When I stop"});
        list.addView(WearList.button(c, "Reset today's stats", false, () -> {
            RadioService s = RadioService.get();
            if (s != null) s.tracker.reset();
            Toast.makeText(c, "Stats reset", Toast.LENGTH_SHORT).show();
        }));

        list.addView(WearList.header(c, "Display"));
        choice("Keep screen on", Prefs.KEEP_ON, new String[]{"Off", "While linked"});
    }

    private void sendDay() {
        RadioService s = RadioService.get();
        boolean ok = s != null && s.sendRideNow();
        Toast.makeText(this, ok ? "Sent to Frostline on your phone" : "Nothing recorded yet", Toast.LENGTH_SHORT).show();
    }

    /** Pick a resort to look at. The one you are standing in opens by itself. */
    private List<Atlas.Resort> found;

    private void findResort() {
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setHint("Nozawa");
        new AlertDialog.Builder(this).setTitle("Resort name").setView(e).setPositiveButton("Find", (d, w) -> {
            found = e.getText().toString().trim().isEmpty() ? null : Atlas.find(this, e.getText().toString(), 12);
            build();
            sv.scrollTo(0, 0);
        }).setNegativeButton("Cancel", null).show();
        e.requestFocus();
    }

    private void buildMaps() {
        Context c = this;
        list.addView(WearList.title(c, "Resort maps"));
        list.addView(WearList.button(c, "Find a resort", true, this::findResort));
        RadioService s = RadioService.get();
        android.location.Location me = s == null ? null : s.myFix();
        List<PisteData.Pack> all = new java.util.ArrayList<>();
        if (found != null) for (Atlas.Resort r : found) all.add(PisteData.pack(r));
        else {
            if (me != null) for (Atlas.Resort r : Atlas.near(c, me.getLatitude(), me.getLongitude(), 5)) if (Geo.metres(me.getLatitude(), me.getLongitude(), r.lat, r.lon) < 60_000) all.add(PisteData.pack(r));
            all.addAll(PisteData.packs(c));
        }
        if (found != null && found.isEmpty()) list.addView(WearList.note(c, "No resort by that name"));
        for (PisteData.Pack k : all) {
            boolean on = k.file.equals(PisteData.packFile);
            android.view.View v = WearList.button(c, k.name, on, () -> new Thread(() -> {
                PisteData.loadPack(getApplicationContext(), k);
                runOnUiThread(this::finish);
            }).start());
            list.addView(v);
        }
        list.addView(WearList.note(c, "About 1,600 resorts in Japan, Australia, Italy, France and the US are on this watch. For other countries, use the phone app"));
        list.addView(WearList.note(c, "Map data \u00a9 OpenStreetMap contributors, through OpenSkiMap. Terrain: Terrain Tiles, Mapzen and sources"));
    }

    static final String[] NOISE_NAMES = {"Off", "Standard", "Strong"};
    static final String[] VOLUMES = {"Normal, uses watch volume", "Loud", "Louder", "Maximum"};

    /** Installs an update the phone sent. */
    private void update() {
        RadioService s = RadioService.get();
        if (s != null && s.tracker.on) {
            Toast.makeText(this, "Stop recording your day first", Toast.LENGTH_LONG).show();
            return;
        }
        if (!Updater.allowed(this)) {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:" + getPackageName())));
                Toast.makeText(this, "Allow Frostline, then tap Update again", Toast.LENGTH_LONG).show();
            } catch (RuntimeException e) {                    // some watches have no such screen
                Toast.makeText(this, "Run the PC installer once to allow updates", Toast.LENGTH_LONG).show();
            }
            return;
        }
        Toast.makeText(this, "Updating. Frostline will close", Toast.LENGTH_LONG).show();
        new Thread(() -> {
            try { Updater.install(getApplicationContext()); }
            catch (java.io.IOException e) { runOnUiThread(() -> Toast.makeText(this, "Update didn't install", Toast.LENGTH_LONG).show()); }
        }).start();
    }

    private void openColours() { startActivity(new Intent(this, SettingsActivity.class).putExtra(EXTRA_COLOURS, true)); }

    private void buildColours() {
        Context c = this;
        int ground = Prefs.get(c, Prefs.GROUND), talk = Prefs.get(c, Prefs.TALK_COLOR);
        list.addView(WearList.title(c, "Colours"));
        row("Night mode", () -> Prefs.get(c, Prefs.DISPLAY) == 1 ? "On, all red" : "Off", () -> {
            Prefs.put(c, Prefs.DISPLAY, 1 - Prefs.get(c, Prefs.DISPLAY));
            build();
        }, 0);
        if (Ui.night) {
            list.addView(WearList.note(c, "Turn night mode off to pick colours"));
            return;
        }
        android.view.View look = new android.view.View(c) {                             // what it will look like, live
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas k) {
                int w = getWidth(), h = getHeight();
                float r = WearList.dp(c, 8), d = w * 0.022f;
                k.clipPath(Key.outline(0, 0, w, h, r));
                k.drawColor(Ui.BG);
                android.graphics.Bitmap b = Ui.backdrop(w, w);
                if (b != null) k.drawBitmap(b, 0, (h - w) / 2f, null);
                Key.plate(k, p, w * 0.27f, h * 0.24f, w * 0.73f, h * 0.80f, r, d, Ui.talkColor(c), false);
                Ui.text(k, p, "TALK", w / 2f, h * 0.51f, h * 0.30f, Ui.onColor(Ui.talkColor(c)), Ui.KEY, 0);
            }
        };
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(-1, WearList.dp(c, 84));
        lp.bottomMargin = WearList.dp(c, 6);
        list.addView(look, lp);
        int[] tk = new int[Look.ACCENTS.length + 1];
        String[] tn = new String[tk.length];
        tk[0] = Look.key(ground);
        tn[0] = "Match";
        for (int i = 0; i < Look.ACCENTS.length; i++) { tk[i + 1] = Look.accent(i, ground); tn[i + 1] = Look.ACCENT_NAMES[i]; }
        boolean light = Look.isLight(ground);
        int base = Look.base(ground);
        row("Mode", () -> light ? "Light" : "Dark", () -> { Prefs.put(c, Prefs.GROUND, Look.id(base, !light)); PhoneLink.pushLook(c); build(); }, 0);
        String[] pn = {"Topography", "Grid", "Plain"};
        row("Pattern", () -> pn[Prefs.get(c, Prefs.BACKDROP) % 3], () -> { Prefs.put(c, Prefs.BACKDROP, (Prefs.get(c, Prefs.BACKDROP) + 1) % 3); build(); }, 0);
        if (Prefs.get(c, Prefs.BACKDROP) % 3 == 1) row("Gravity", () -> Prefs.get(c, Prefs.GRAVITY) == 1 ? "On, friends bend it" : "Off", () -> { Prefs.put(c, Prefs.GRAVITY, 1 - Prefs.get(c, Prefs.GRAVITY)); build(); }, 0);
        list.addView(WearList.header(c, "Colour: " + Look.BASE_NAMES[base]));
        WearList.swatches(list, Look.keys(light), Look.names(), Look.place(ground), i -> { Prefs.put(c, Prefs.GROUND, Look.id(Look.ORDER[i], light)); PhoneLink.pushLook(c); build(); });
        list.addView(WearList.header(c, "Talk button: " + tn[talk]));
        WearList.swatches(list, tk, tn, talk, i -> { Prefs.put(c, Prefs.TALK_COLOR, i); build(); });
        list.addView(WearList.note(c, "Light is easiest to read in full sun. Dark saves battery, Mono most of all"));
    }

    private void profileChanged() {
        PhoneLink.pushProfile(this);
        build();
    }

    private void choice(String title, String key, String[] names) {
        row(title, () -> names[Math.floorMod(Prefs.get(this, key), names.length)],
                () -> Prefs.put(this, key, (Prefs.get(this, key) + 1) % names.length), 0);
    }

    private void row(String title, Supplier<String> value, Runnable onTap, int dot) {
        list.addView(WearList.row(this, title, value, onTap, dot));
    }

    private void editText(String title, String key, String current, int max, boolean profile) {
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setText(current);
        e.setSelectAllOnFocus(true);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(e)
                .setPositiveButton("Save", (d, w) -> {
                    String v = e.getText().toString().trim();
                    if (v.length() > max) v = v.substring(0, max);
                    if (profile && v.isEmpty()) return;
                    Prefs.sp(this).edit().putString(key, v).apply();
                    if (profile) profileChanged(); else build();
                })
                .setNegativeButton("Cancel", null)
                .show();
        e.requestFocus();
    }
}

/** Shared list styling for the watch's scrolling screens. Sizes on a 4dp grid. */
final class WearList {
    private WearList() { }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static ScrollView scroller(Context c) {
        ScrollView sv = new ScrollView(c);
        sv.setBackgroundColor(Ui.BG);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFocusable(true);
        sv.setFocusableInTouchMode(true);
        return sv;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        int w = c.getResources().getDisplayMetrics().widthPixels;
        int side = Math.round(w * 0.08f / dp(c, 4)) * dp(c, 4);
        l.setPadding(side, dp(c, 48), side, dp(c, 72));
        return l;
    }

    static boolean rotary(ScrollView sv, MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            sv.smoothScrollBy(0, Math.round(-ev.getAxisValue(MotionEvent.AXIS_SCROLL) * dp(sv.getContext(), 64)));
            return true;
        }
        return false;
    }

    static TextView title(Context c, String t) {
        TextView v = text(c, t.toUpperCase(java.util.Locale.ROOT), 21, Ui.T1, true);
        v.setTypeface(Ui.KEY);
        v.setGravity(Gravity.CENTER);
        v.setPadding(0, 0, 0, dp(c, 8));
        return v;
    }

    static TextView header(Context c, String t) {
        TextView v = text(c, t, 13, Ui.T2, true);
        v.setPadding(dp(c, 16), dp(c, 16), 0, dp(c, 4));
        return v;
    }

    static TextView note(Context c, String t) {
        TextView v = text(c, t, 13, Ui.T2, false);
        v.setGravity(Gravity.CENTER);
        v.setBackground(flat(c, Ui.BG));         // a clearing in the pattern
        v.setPadding(dp(c, 8), dp(c, 8), dp(c, 8), dp(c, 8));
        return v;
    }

    static TextView text(Context c, String t, float sp, int color, boolean medium) {
        TextView v = new TextView(c);
        v.setText(t);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(medium ? Ui.MED : Ui.REG);
        v.setIncludeFontPadding(false);
        v.setLineSpacing(0, 1.2f);
        return v;
    }

    private static LinearLayout.LayoutParams lp(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(c, 2), 0, dp(c, 2));
        return lp;
    }

    /** Not a key: nothing happens when you press it, so it has no edge. */
    private static GradientDrawable flat(Context c, int col) { GradientDrawable d = new GradientDrawable(); d.setColor(col); d.setCornerRadius(dp(c, 8)); return d; }

    /** Something to read, on a block of its own so the pattern behind can't get between the letters. */
    static LinearLayout panel(Context c, String big, String small) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setBackground(flat(c, Ui.S1));
        r.setPadding(dp(c, 16), dp(c, 11), dp(c, 14), dp(c, 13));
        TextView a = text(c, big, 19, Ui.T1, true);
        a.setTypeface(Ui.KEY);
        r.addView(a);
        if (!small.isEmpty()) {
            TextView b = text(c, small, 14, Ui.T2, false);
            b.setPadding(0, dp(c, 4), 0, 0);
            r.addView(b);
        }
        r.setLayoutParams(lp(c));
        return r;
    }

    /** A setting: small name, large value. The whole block is the button. */
    static LinearLayout row(Context c, String title, Supplier<String> value, Runnable onTap, int dot) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(new Key(Ui.S1, dp(c, 8)));
        r.setPadding(dp(c, 16), dp(c, 10), dp(c, 12), dp(c, 13));
        r.setMinimumHeight(dp(c, 60));
        TextView t = text(c, title, 13, Ui.T2, false);
        TextView v = text(c, value.get(), 19, Ui.T1, true);
        v.setTypeface(Ui.KEY);
        v.setPadding(0, dp(c, 2), 0, 0);
        if (dot != 0) {
            GradientDrawable d = new GradientDrawable();
            d.setColor(dot);
            d.setCornerRadius(dp(c, 2));
            d.setSize(dp(c, 14), dp(c, 14));
            v.setCompoundDrawablesRelativeWithIntrinsicBounds(d, null, null, null);
            v.setCompoundDrawablePadding(dp(c, 8));
        }
        r.addView(t);
        r.addView(v);
        r.setOnClickListener(x -> {
            onTap.run();
            v.setText(value.get());
        });
        r.setLayoutParams(lp(c));
        return r;
    }

    /** Colour blocks, three to a row, big enough for a glove. The picked one is ticked. */
    static void swatches(LinearLayout list, int[] colors, String[] names, int picked, java.util.function.IntConsumer onPick) {
        Context c = list.getContext();
        LinearLayout line = null;
        int per = colors.length > 12 ? 4 : 3;
        for (int i = 0; i < colors.length; i++) {
            if (i % per == 0) {
                line = new LinearLayout(c);
                line.setLayoutParams(lp(c));
                list.addView(line);
            }
            final int idx = i;
            TextView s = text(c, i == picked ? "\u2713" : "", 22, Look.on(colors[i]), true);
            s.setGravity(Gravity.CENTER);
            s.setContentDescription(names[i]);
            boolean faint = Look.contrast(colors[i], Ui.BG) < 1.6;       // needs an outline to be seen
            s.setBackground(new Key(colors[i], i == picked ? Ui.T1 : Ui.EDGE, i == picked ? dp(c, 3) : faint ? dp(c, 1) : 0, dp(c, 8)));
            s.setOnClickListener(v -> { onPick.accept(idx); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(c, 48), 1);
            if (i % per > 0) p.setMarginStart(dp(c, 4));
            line.addView(s, p);
        }
        for (int i = colors.length; i % per != 0; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1);
            p.setMarginStart(dp(c, 4));
            line.addView(new android.view.View(c), p);
        }
    }

    static TextView button(Context c, String title, boolean primary, Runnable onTap) {
        TextView t = text(c, title.toUpperCase(java.util.Locale.ROOT), 17, primary ? Ui.ON_ACCENT : Ui.T1, true);
        t.setTypeface(Ui.KEY);
        t.setGravity(Gravity.CENTER);
        t.setMinimumHeight(dp(c, 56));
        t.setMinHeight(dp(c, 56));
        t.setPadding(dp(c, 12), dp(c, 7), dp(c, 12), dp(c, 10));
        t.setBackground(new Key(primary ? Ui.ACCENT : Ui.S2, dp(c, 8)));
        t.setOnClickListener(v -> onTap.run());
        t.setLayoutParams(lp(c));
        return t;
    }
}
