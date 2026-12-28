package com.frostline.radio;

import android.annotation.SuppressLint;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.*;
import android.location.*;
import android.media.AudioManager;
import android.os.*;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.*;

/** The radio. Runs with the screen off or the app closed, until it is turned off. */
@SuppressLint("MissingPermission")
public final class PhoneRadio extends Service {
    static volatile PhoneRadio on;

    static final class Friend {
        final int id; String name = "Friend"; int battery = -1;
        double lat = Double.NaN, lon; long placed, heard; boolean speaks, internet, opus; int colour;
        Friend(int i) { id = i; }
    }

    private final HandlerThread thread = new HandlerThread("radio");
    private Handler h;
    private final Fresh fresh = new Fresh();
    private Core core;
    private final Handler screen = new Handler(android.os.Looper.getMainLooper());
    private Watches watches;
    private WifiAir wifi;
    private Mail mail;
    private int me;
    private byte[] key;
    private final Map<Integer, Friend> friends = new LinkedHashMap<>();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private volatile FriendWatch watch = new FriendWatch();
    private final Mailbag outbox = new Mailbag();
    private final MeetPoint meet = new MeetPoint();
    private Location here, sent;
    private long sentAt, lastSent, startedAt;
    private boolean wifiOn;
    private PhoneMic mic;
    private final Speaker speaker = new Speaker();
    private final VoicePack.In ear = new VoicePack.In();
    private int lastVoice;
    final Replay replay = new Replay();
    private long bridgeSeen = -60_000;                       // when a Zello bridge from before 4.15 last spoke up: it knows only the old voice
    private int talker, talkTo;
    private long voiceAt;
    private PowerManager.WakeLock awake;
    volatile float heading = Float.NaN;
    volatile Runnable changed;
    volatile boolean visible;

    // ---- settings
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("radio", MODE_PRIVATE); }
    static int channel(Context c) { return prefs(c).getInt("channel", Store.channel(c)); }     // starts on the watch's channel
    /** Mobile data a day: 0 off, 1 is 1 MB, 2 is 50 MB, 3 is 200 MB. Whoever had it off in 4.5 keeps it off. */
    static int data(Context c) { return prefs(c).getInt("dataLimit", flag(c, "data") ? 2 : 0); }
    static boolean flag(Context c, String k) { return prefs(c).getBoolean(k, true); }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent in, int flags, int startId) {
        if (in != null && "off".equals(in.getAction())) { prefs(this).edit().putBoolean("on", false).apply(); stopSelf(); return START_NOT_STICKY; }
        if (in == null && !prefs(this).getBoolean("on", false)) { stopSelf(); return START_NOT_STICKY; }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("radio", "Radio", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("friends", "Messages and alerts", NotificationManager.IMPORTANCE_HIGH));
        NotificationChannel quick = new NotificationChannel("quick", "Quick messages", NotificationManager.IMPORTANCE_HIGH);
        quick.enableVibration(false);                       // the buzz is ours
        quick.setSound(null, null);
        nm.createNotificationChannel(quick);
        nm.createNotificationChannel(new NotificationChannel("help", "Help calls", NotificationManager.IMPORTANCE_HIGH));
        if (!foreground()) { stopSelf(); return START_NOT_STICKY; }
        prefs(this).edit().putBoolean("on", true).apply();
        if (on != null && in != null && "missed".equals(in.getAction())) { playMissed(); return START_STICKY; }
        if (on == null) begin(); else if (in != null && "again".equals(in.getAction())) h.post(this::restart);
        return START_STICKY;
    }

    private boolean foreground() {
        Notification n = note("Looking for friends");
        int near = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        try { startForeground(1, n, near | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION); return true; }
        catch (RuntimeException e) {
            try { startForeground(1, n, near); return true; } catch (RuntimeException e2) { return false; }
        }
    }

    private PendingIntent open() { return PendingIntent.getActivity(this, 0, new Intent(this, PhoneActivity.class), PendingIntent.FLAG_IMMUTABLE); }

    private Notification note(String s) {
        PendingIntent off = PendingIntent.getService(this, 1, new Intent(this, PhoneRadio.class).setAction("off"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "radio").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle("Frostline radio is on").setContentText(s)
                .setLargeIcon(Logo.bitmap(192, HomeLogo.app(this), HomeLogo.dot(this), true, null)).setColor(HomeLogo.app(this))
                .setContentIntent(open()).setOngoing(true).setOnlyAlertOnce(true).addAction(new Notification.Action.Builder(null, "Turn off", off).build()).build();
    }

    private void alert(String chan, int id, String title, String text) { alert(chan, null, id, title, text); }
    private void alert(String chan, String tag, int id, String title, String text) {
        getSystemService(NotificationManager.class).notify(tag, id, new Notification.Builder(this, chan).setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(open()).setAutoCancel(true).build());
    }

    private void begin() {
        on = this;
        HomeLogo.refresh(this);
        SharedPreferences p = prefs(this);
        me = p.getInt("id", 0);
        if (me == 0) { me = new java.security.SecureRandom().nextInt(2_147_483_646) + 1; p.edit().putInt("id", me).apply(); }
        thread.start();
        h = new Handler(thread.getLooper());
        fresh.load(p);
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:call");
        awake.setReferenceCounted(false);
        startedAt = now();
        Cleaner.load(this, p);
        wake = new Wake(this, h);
        aloud = new Aloud(this, h, new Aloud.Host() {
            @Override public boolean quiet() { return mic == null && talker == 0 && speaker.jitter.queuedMs() == 0; }
            @Override public android.media.AudioAttributes sound() { return new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build(); }
            @Override public void begin() { getSystemService(AudioManager.class).requestAudioFocus(focus); }
            @Override public void end() { if (talker == 0 && mic == null) getSystemService(AudioManager.class).abandonAudioFocusRequest(focus); }
        });
        h.post(() -> {
            BluetoothManager bm = getSystemService(BluetoothManager.class);
            BluetoothAdapter a = bm == null ? null : bm.getAdapter();
            if (a != null) watches = new Watches(this, a, me, h, wake, links);
            if (watches != null) { watches.small = this::allCanSmall; watches.extreme = x -> {
                if (small.mine(x)) sayHello(0);
                if (watches.anyLong() != wasLong) { wasLong = !wasLong; if (wasLong) h.post(tick); }
            }; }
            if (watches != null) watches.missing = () -> watch.anyoneOut() || watch.anyoneSlipping(now()) || watches.count() == 0 && linkedAt != 0;
            wifi = new WifiAir(this, h, f -> core.received(wifiLink, f));
            mail = new Mail(this, h, p, this::seen, f -> core.received(netLink, f), f -> h.post(() -> core.received(netLink, f)), id -> watch.near(id), () -> h.post(this::show));
            restart();
            tick.run();
        });
    }

    private String joined = "";
    /** Applies the name, channel, private code and switches. */
    private void restart() {
        SharedPreferences p = prefs(this);
        String k = p.getString("key", "");
        key = k.isEmpty() ? null : Base64.decode(k, Base64.NO_WRAP);
        String where = channel(this) + " " + k;
        if (!where.equals(joined)) talkTo = 0;               // other people here: never keep talking to one who isn't
        joined = where;
        core = new Core(me, key, this::packet);
        core.fresh = fresh;
        if (watches != null) watches.fresh = fresh;
        synchronized (friends) { friends.clear(); }
        watch = new FriendWatch();
        small.clear();
        catchUp.clear();
        catchUp.enable(!booster(this) && flag(this, "catchUp"));
        mail.group(key, me);
        core.add(netLink);
        if (wifiOn) core.add(wifiLink);
        booster = booster(this);
        if (booster && stay == null) { stay = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:booster"); stay.setReferenceCounted(false); }
        if (stay != null) if (booster) stay.acquire(); else if (stay.isHeld()) stay.release();
        if (watches != null) watches.booster = booster;
        if (watches != null) { byte[] k0 = key; watches.start(channel(this), k0, () -> Proto.intro(me, Store.color(this), Store.sport(this), name(), k0)); }
        locate();
        sayHello(Note.ANSWER_ME);
        show();
    }

    /** A spare phone left plugged in with a clear view: passes everything on, stays silent, uses no GPS. */
    static boolean booster(Context c) { return prefs(c).getBoolean("booster", false); }
    private volatile boolean booster;
    private PowerManager.WakeLock stay;

    private String name() { if (booster(this)) return "Booster"; String n = Store.name(this).trim(); return n.isEmpty() ? "Phone " + me % 1000 : n; }

    private Wake wake;
    private final Stillness spot = new Stillness();
    private android.hardware.Sensor motion;                  // almost free: the phone's own "I'm being carried" signal
    private final android.hardware.TriggerEventListener carried = new android.hardware.TriggerEventListener() {
        @Override public void onTrigger(android.hardware.TriggerEvent e) { h.post(() -> { resting = false; spot.moved(now()); locate(); }); }
    };
    private boolean resting;
    private long fixedAt;

    /** GPS as seldom as will do: 3 s while somebody looks or directions run, 20 s on the move, a minute with nobody about, and off in one spot. */
    private long gpsEvery() {
        if (visible || guiding || now() < askedUntil && !(resting && now() - fixedAt < 120_000)) return 3_000;
        if (resting) return motion != null ? 300_000 : deep() ? 180_000 : 60_000;
        boolean nobody = (watches == null || watches.count() == 0) && !mail.someoneFar();
        // nobody has looked for me in ten minutes: often enough to say where I was last seen. A look brings it back at once
        if (deep() && now() - askedUntil > 600_000) return 180_000;
        return nobody || getSystemService(PowerManager.class).isPowerSaveMode() ? 60_000 : 20_000;
    }
    private long gpsMs;

    private void rest(boolean still) {
        if (still == resting) return;
        resting = still;
        android.hardware.SensorManager sm = getSystemService(android.hardware.SensorManager.class);
        if (!still) { sm.cancelTriggerSensor(carried, motion); return; }
        motion = sm.getDefaultSensor(android.hardware.Sensor.TYPE_SIGNIFICANT_MOTION);
        if (motion != null && !sm.requestTriggerSensor(carried, motion)) motion = null;
    }

    private void locate() {
        LocationManager lm = getSystemService(LocationManager.class);
        lm.removeUpdates(gps);
        if ((booster || !flag(this, "share")) && !visible && !guiding) return;
        gpsMs = gpsEvery();
        try { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsMs, 0, gps, thread.getLooper()); } catch (RuntimeException ignored) { }
    }

    private boolean guiding;
    /** Directions started or ended. */
    void guiding(boolean g) { if (h != null) h.post(() -> { if (g != guiding) { guiding = g; locate(); } }); }

    private long askedUntil = -600_000, lookedAt;
    private final Runnable rested = this::locate;

    /** The radio tab or the map is on screen: the nearest five say where they are, every 10 s. Any thread. */
    void looking() {
        if (h != null) h.post(() -> {
            if (now() - lookedAt < 10_000 || talker != 0 || mic != null || watches == null || watches.count() == 0) return;
            lookedAt = now();
            List<Friend> l = friends();
            l.removeIf(this::isOut);
            Location me = here;
            if (me != null) l.sort((x, y) -> Double.compare(Double.isNaN(x.lat) ? 1e9 : Geo.metres(me.getLatitude(), me.getLongitude(), x.lat, x.lon), Double.isNaN(y.lat) ? 1e9 : Geo.metres(me.getLatitude(), me.getLongitude(), y.lat, y.lon)));
            for (Friend f : l.subList(0, Math.min(5, l.size()))) core.send(Proto.ASK_POSITION, f.id, new byte[]{2, 1});
        });
    }

    void setVisible(boolean v) { visible = v; if (h != null) h.post(() -> { locate(); if (v) { if (watches != null && watches.count() == 0) watches.searchHard(); tick.run(); } }); }

    @Override public void onDestroy() {
        on = null;
        fresh.save(prefs(this));
        HomeLogo.refresh(this);
        if (h != null) h.post(() -> {
            h.removeCallbacksAndMessages(null);
            wake.stop();
            getSystemService(android.hardware.SensorManager.class).cancelTriggerSensor(carried, motion);
            if (core != null && watches != null) core.send(Proto.NOTE, 0, Note.hello(newId(), Note.RADIO_LEAVING).toBytes());
            if (mic != null) mic.finish();
            aloud.close();
            if (pinning != null) pinning.stop();
            speaker.end();
            ear.close();
            wifi.stop();
            mail.stop();
            getSystemService(LocationManager.class).removeUpdates(gps);
            h.postDelayed(() -> { if (watches != null) watches.stop(); thread.quitSafely(); }, 400); // lets the goodbye out
        });
        if (awake != null && awake.isHeld()) awake.release();
        if (stay != null && stay.isHeld()) stay.release();
        super.onDestroy();
    }

    // ---- links
    private final Core.Link wifiLink = (p, voice) -> { if ((p[0] & ~Proto.LOCKED) > Proto.TALK_END) wifi.send(p); };
    private final Core.Link netLink = (p, voice) -> {      // calls and help calls; notes are chosen in mail()
        int t = p[0] & ~Proto.LOCKED;
        if (voice || t >= Proto.TALK && t <= Proto.TALK_END || t == Proto.HELP) mail.say(p);
    };

    private final Watches.Listener links = new Watches.Listener() {
        @Override public void linked(Watches.Peer p) {
            core.add(p);
            if (Blocked.has(Store.sp(PhoneRadio.this), p.id)) return;      // still passes other people's calls on
            Friend f = friend(p.id, p.name);
            f.heard = now(); f.internet = false; f.colour = p.colour;
            linkedAt = now();
            watch.linked(f.id, f.name, now());
            catchUp.back(f.id, now());
            wake.later(catching, 1_600);
            buzz(60);
            sayHello(Note.ANSWER_ME);
            if (here != null && !booster && flag(PhoneRadio.this, "share")) sendPosition(here);
            events();
        }
        @Override public void lost(Watches.Peer p) {
            core.remove(p);
            if (Blocked.has(Store.sp(PhoneRadio.this), p.id)) return;
            watch.linkLost(p.id, now());
            sayHello(Note.ANSWER_ME);                      // still there, through somebody else?
            wake.later(gone, 20_500);
            wake.later(slipped, 1_000);                      // a second to come back by itself, then every other way at once
            show();
        }
        @Override public void packet(Watches.Peer p, byte[] b) { core.received(p, b); }
        @Override public void signal(Watches.Peer p, int rssi) { watch.signal(p.id, rssi); }
        @Override public void status() { show(); }
        @Override public void stuck(Watches.Peer p) { watch.stuck(p.id, now()); tick.run(); }
    };

    private final Runnable gone = this::events, slipped = this::slipping;
    private void slipping() { if (watch.anyoneSlipping(now())) tick.run(); }

    private Friend friend(int id, String name) {
        synchronized (friends) {
            Friend f = friends.get(id);
            if (f == null) { f = new Friend(id); if (friends.size() < 60) friends.put(id, f); }
            if (name != null && !name.isEmpty()) f.name = name;
            return f;
        }
    }
    private void heard(Friend f, boolean direct) { f.heard = now(); f.internet = false; watch.heard(f.id, f.name, direct, now()); }

    // ---- what arrives
    private void packet(Core.Link from, int type, int id, int to, int hops, byte[] d, byte[] raw) {
        boolean viaNet = from == netLink;
        if (viaNet && type != Proto.NOTE && type != Proto.HELP && (type < Proto.TALK || type > Proto.TALK_END)) return;
        if (Blocked.has(Store.sp(this), id)) return;
        Friend f = friend(id, null);
        if (!viaNet) heard(f, hops == 0);
        switch (type) {
            case Proto.TALK:
                if (d.length > 2) { f.colour = d[0] & 255; f.name = named(d, 2, f.name); }
                listen(f, to == me);
                break;
            case Proto.VOICE:
                if (talker == 0) listen(f, to == me);
                if (talker == id) play(d, raw, false);
                break;
            case Proto.TALK_END: if (talker == id) hush(); break;
            case Proto.POSITION:
                if (d.length < 13) break;
                ByteBuffer b = ByteBuffer.wrap(d);
                double la = b.getFloat(), lo = b.getFloat(), alt = b.getShort();
                f.colour = d[11] & 255;
                f.name = named(d, 13, f.name);
                place(f, la, lo, now());
                watch.position(id, la, lo, alt, now());
                arrive(f, la, lo);
                break;
            case Proto.ASK_POSITION:
                if (to != me || booster || !flag(this, "share")) break;
                if (here != null) sendPosition(here);
                boolean slow = now() >= askedUntil;
                askedUntil = Math.max(askedUntil, now() + (d.length > 1 ? 14_000 : 35_000));
                if (slow) locate();
                wake.later(rested, askedUntil - now() + 500);
                break;
            case Proto.HELP: help(f, d, to); break;
            case 8:
                if (d.length > 0) { f.battery = Math.min(100, d[0] & 255); note(f.name + "'s battery is at " + f.battery + "%", false); }
                break;
            case 6: if (d.length > 0 && d[0] == 1 && (d.length < 2 || d[1] != 1)) bridgeSeen = now(); break;
            case Proto.NOTE:
                if (VoicePack.isVoice(d, 0, d.length)) {
                    if (talker == 0) listen(f, to == me);
                    if (talker == id) play(d, raw, true);
                    break;
                }
                if (CatchUp.is(d, 0, d.length)) { if (to == me && !booster) { if (fetch == null) { fetch = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:catchup"); fetch.setReferenceCounted(false); } fetch.acquire(3_000); }
                    if (to == me && !booster && catchUp.received(id, d, 0, d.length, now())) catchTick(); break; }
                noted(f, Note.fromBytes(d, 0, d.length), viaNet, raw); break;
            case Proto.STOP_TALKING: if (mic != null) mic.finish(); break;
            default:
        }
        show();
    }

    private static String named(byte[] d, int off, String old) { String s = Proto.text(d, off); return s.isEmpty() ? old : s; }
    private static void place(Friend f, double la, double lo, long at) {
        if (Double.isNaN(la) || Double.isNaN(lo) || Math.abs(la) > 90 || Math.abs(lo) > 180) return;
        f.lat = la; f.lon = lo; f.placed = at;
    }

    private void help(Friend f, byte[] d, int to) {
        if (d.length < 10) return;
        ByteBuffer b = ByteBuffer.wrap(d);
        int kind = b.get();
        double la = b.getFloat(), lo = b.getFloat();
        if (kind == 2) return;
        f.name = named(d, 10, f.name);
        place(f, la, lo, now());
        if (kind == 0) { helped.remove(f.id); getSystemService(NotificationManager.class).cancel("help" + f.id, 9_000); note(f.name + " cancelled the help call", true); return; }
        Long last = helped.put(f.id, now());
        if (last != null && now() - last < 120_000) return;
        note(f.name + " needs help" + away(f), false);
        if (booster) return;                                // nobody is looking at this phone, so never say that somebody has seen it
        alert("help", "help" + f.id, 9_000, f.name + " needs help", "Call them" + (Double.isNaN(la) ? "" : String.format(Locale.US, ". Position %.5f, %.5f", la, lo)));
        buzz(1_200);
        // Tells their watch that somebody has received it.
        byte[] n = Proto.cut(name(), 48);
        core.send(Proto.HELP, f.id, ByteBuffer.allocate(10 + n.length).put((byte) 2).putFloat(Float.NaN).putFloat(Float.NaN).put((byte) 0).put(n).array());
    }
    private final Map<Integer, Long> helped = new HashMap<>();      // who called for help, and when I last heard it

    private void noted(Friend f, Note n, boolean viaNet, byte[] raw) {
        if (n == null) return;
        f.speaks = true;
        if (viaNet) f.internet = true; else watch.speaks(f.id);
        long age = n.kind == Note.QUICK || n.kind == Note.MEET || n.kind == Note.SEEN ? Math.max(0, Note.clock() - n.about) : 0;
        switch (n.kind) {
            case Note.HELLO:
                small.heard(f.id, n.value, now());
                watch.helper(f.id, (n.value & Note.BOOSTER) != 0);
                if (!viaNet) { catchUp.hello(f.id, n.value, now()); wake.later(catching, 1_600); }
                f.opus = (n.value & Note.CAN_OPUS) != 0;
                if ((n.value & Note.RADIO_LEAVING) != 0) { watch.left(f.id); synchronized (friends) { friends.remove(f.id); } }
                else if ((n.value & Note.ANSWER_ME) != 0) h.postDelayed(() -> sayHello(0), new Random().nextInt(1_500));
                return;
            case Note.DAY: DayBoard.take(Store.sp(this), f.id, n); break;
            case Note.ACK: outbox.acked(n.about, f.id); break;
            case Note.ARRIVED: meet.arrived(f.id, n.about); note(f.name + " is at the meeting point", true); finish(); break;
            case Note.SEEN:
                long at = now() - age * 1000;
                if (at > f.placed) { place(f, n.lat, n.lon, at); if (!n.name.isEmpty()) f.name = n.name; }
                break;
            default:
                if (outbox.isNew(n) && age < (n.kind == Note.QUICK ? 1_800 : 10_800)) {
                    String late = age > 90 ? " (" + age / 60 + " min ago)" : "";
                    if (n.kind == Note.QUICK) message(f.name, Note.QUICK_TEXT[n.value] + late, f.id);
                    else if (n.kind == Note.MEET) { if (meet.set(n.aged((int) age), now())) message(f.name, "Meet " + (n.name.isEmpty() ? "here" : "at " + n.name) + meetText() + late, f.id); }
                    else if (n.kind == Note.MEET_CLEAR) { meet.clear(n.about); note(f.name + " cancelled the meeting point", true); }
                }
                byte[] ack = core.send(Proto.NOTE, f.id, Note.about(Note.ACK, newId(), n.id).toBytes());
                if (viaNet) mail(ack);
        }
        if (!viaNet && n.kind != Note.HELLO && n.kind != Note.SEEN) mail(raw); // one person's signal serves everybody nearby
    }

    /** From a friend: a strong buzz, and a little later a voice reads it. */
    private void message(String who, String what, int id) {
        note(who + ": " + what, true);
        if (booster) return;
        Aloud.buzz(this);
        if (!visible) alert("quick", id, who, what);
        if (flag(this, "aloud")) aloud.later(Aloud.spoken(who, what));
    }
    Aloud aloud;

    private void tell(String who, String what, int id) {
        note(who + ": " + what, false);
        if (booster) return;
        if (visible) buzz(150); else alert("friends", id, who, what);
    }

    // ---- calls somebody missed
    final CatchUp catchUp = new CatchUp(new CatchUp.Host() {
        @Override public void send(int to, byte[] b) { core.send(Proto.NOTE, to, b); }
        @Override public boolean near(int id) { return watch.reachable(id); }
        @Override public boolean quiet() { return mic == null && talker == 0; }
        @Override public void got(CatchUp.Missed m) {
            String who = friend(m.from, null).name;
            note(who + ": missed call, " + m.seconds + " s", false);
            if (visible) buzz(150);
            else getSystemService(NotificationManager.class).notify(MISSED, new Notification.Builder(PhoneRadio.this, "friends").setSmallIcon(R.drawable.ic_stat_radio)
                    .setContentTitle("Missed call from " + who).setContentText(m.seconds + " s").setContentIntent(open()).setAutoCancel(true)
                    .addAction(new Notification.Action.Builder(null, "Play", PendingIntent.getService(PhoneRadio.this, 2, new Intent(PhoneRadio.this, PhoneRadio.class).setAction("missed"), PendingIntent.FLAG_IMMUTABLE)).build()).build());
            show();
        }
        @Override public void delivered(int id) { note(friend(id, null).name + " has the call they missed", true); show(); }
    });
    private PowerManager.WakeLock fetch;                     // awake until a moment after the last piece
    private static final int MISSED = 9_001;
    private final Runnable catching = this::catchTick;
    private void catchTick() { long ms = catchUp.tick(now()); if (ms >= 0) wake.later(catching, ms); }

    /** The oldest missed call not heard yet, from any thread. */
    void playMissed() {
        h.post(() -> {
            CatchUp.Missed m = catchUp.next(now());
            if (mic != null || talker != 0 || m == null) return;
            getSystemService(NotificationManager.class).cancel(MISSED);
            aloud.stop();
            awake.acquire(m.seconds * 1000L + 10_000);
            AudioManager am = getSystemService(AudioManager.class);
            am.requestAudioFocus(focus);
            replay.stop();
            catchUp.playing(m);
            speaker.hush();
            speaker.begin(listen = new Listen(1), 0, false, () -> h.post(() -> { if (talker == 0) am.abandonAudioFocusRequest(focus); }));
            m.sound.play(speaker, listen, () -> h.post(() -> { catchUp.played(m, now()); show(); }));
        });
    }

    // ---- talking
    private void listen(Friend f, boolean onlyMe) {
        if (mic != null || talker == f.id) return;
        if (talker != 0) return;
        talker = f.id; toMe = onlyMe; voiceAt = now();
        if (watches != null) watches.talking(true);
        awake.acquire(150_000);
        ear.begin();
        replay.begin(f.name);
        catchUp.stop();
        aloud.stop();
        lastVoice = -1;
        h.postDelayed(silence, 500);
        if (booster) return;                                // passed on, but not played: it sits in a room with other people
        AudioManager am = getSystemService(AudioManager.class);
        am.requestAudioFocus(focus);                       // music goes quiet for a moment
        speaker.begin(listen = new Listen(1), 0, false, () -> h.post(() -> { if (talker == 0) am.abandonAudioFocusRequest(focus); }));
    }
    private boolean toMe;
    private Listen listen;
    private final android.media.AudioFocusRequest focus = new android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()).build();

    private void play(byte[] d, byte[] raw, boolean note) {
        int s = (raw[5] & 255) << 8 | raw[6] & 255;
        voiceAt = now();
        if (lastVoice >= 0 && (short) (s - lastVoice) <= 0) return;      // a late copy that came the long way round
        lastVoice = s;
        catchUp.heardLive(talker, s);
        int n = ear.unpack(d, 0, d.length, note);
        if (note) { friend(talker, null).opus = true; if (listen != null) listen.clean = true; }
        if (n > 0) { if (!booster) speaker.add(ear.pcm, n); replay.add(d, 0, d.length, note, n); }
    }

    /** The last voices again, from any thread. */
    void playAgain() {
        h.post(() -> {
            if (mic != null || talker != 0 || !replay.any()) return;
            aloud.stop();
            awake.acquire(40_000);
            AudioManager am = getSystemService(AudioManager.class);
            am.requestAudioFocus(focus);
            catchUp.stop();
            speaker.hush();
            speaker.begin(listen = new Listen(1), 0, false, () -> h.post(() -> { if (talker == 0) am.abandonAudioFocusRequest(focus); }));
            replay.play(speaker, listen);
        });
    }

    /** Can everybody who would hear this understand the new voice format? One older friend in range and it stays with the old one. */
    private boolean everyoneHasOpus(int target) {
        if (!VoiceLib.OK || target == 0 && now() - bridgeSeen < 50_000) return false;
        int n = 0;
        synchronized (friends) {
            for (Friend f : friends.values()) {
                if (target != 0 ? f.id != target : f.heard == 0 || watch.isOut(f.id)) continue;
                if (f.id < 0) { n++; continue; }              // on Zello: the bridge translates
                if (!f.opus && !mail.online(f.id)) return false;
                n++;
            }
        }
        return n > 0 || watches == null || watches.count() == 0;     // only the internet to talk over: everybody there has the new one
    }
    private final Runnable silence = new Runnable() {
        @Override public void run() { if (talker == 0) return; if (now() - voiceAt > 500) { Watches.Peer p = watches == null ? null : watches.linkTo(talker); if (p != null) watches.stuck(p); } if (now() - voiceAt > 2_000) { hush(); show(); } else h.postDelayed(this, 500); }
    };
    private final Runnable calm = () -> { if (talker == 0 && mic == null && watches != null) watches.talking(false); };
    private void hush() {
        talker = 0;
        h.removeCallbacks(calm);
        h.postDelayed(calm, 5_000);
        h.removeCallbacks(silence);
        speaker.end();
        awake.acquire(2_500);
    }

    void talk(boolean start) {
        h.post(() -> {
            if (!start) { if (mic != null) mic.finish(); return; }
            if (mic != null) return;
            replay.stop();
            catchUp.stop();
            aloud.stop();
            if (talker != 0) { note("Wait for " + friend(talker, null).name + " to finish", true); show(); return; }
            boolean later = (watches == null || watches.count() == 0) && !mail.canTalk();
            if (later && !catchUp.canLeave(now())) { note("Nobody in range to hear you", true); show(); return; }
            if (later && watches != null) watches.searchHard();
            if (watches != null) watches.talking(true);
            byte[] n = Proto.cut(name(), 48);
            int to = talkTo;
            core.send(Proto.TALK, to, ByteBuffer.allocate(2 + n.length).put((byte) Store.color(this)).put((byte) Store.sport(this)).put(n).array());
            catchUp.begin(to, now());
            awake.acquire(150_000);
            buzz(30);
            mic = new PhoneMic(everyoneHasOpus(to), () -> small.needed(now()), new PhoneMic.Sender() {
                @Override public void voice(int type, byte[] p) { h.post(() -> { byte[] q = core.send(type, to, p); catchUp.add((q[5] & 255) << 8 | q[6] & 255, type == Proto.NOTE, p, p.length); }); }
                @Override public void stopped(String why) {
                    h.post(() -> { core.send(Proto.TALK_END, to, new byte[0]); mic = null; catchUp.end(now()); wake.later(catching, 1_050); if (later) note("Nobody in range. They get it when they're back", true); h.removeCallbacks(calm); h.postDelayed(calm, 5_000); awake.release(); if (why != null) note(why, true); show(); });
                }
            });
            mic.start();
            lastSent = now();
            show();
        });
    }
    /** Neither heard nor seen any more, or again. */
    void block(int id, String name, boolean on) {
        Blocked.set(Store.sp(this), id, name, on);
        Blocked.push(this, Store.sp(this));
        blockedChanged();
    }
    void blockedChanged() {
        h.post(() -> {
            for (int id : Blocked.all(Store.sp(this)).keySet()) {
                if (talker == id) hush();
                if (talkTo == id) talkTo = 0;
                watch.left(id);
                helped.remove(id);
                getSystemService(NotificationManager.class).cancel("help" + id, 9_000);
                synchronized (friends) { friends.remove(id); }
            }
            show();
        });
    }
    void talkTo(int id) { h.post(() -> { talkTo = id; show(); }); }

    // ---- messages and places
    void quick(int which) { h.post(() -> { share(Note.quick(newId(), which)); note("You: " + Note.QUICK_TEXT[which], true); show(); }); }

    private Spot pinning;
    private volatile String pinned = "";                              // what the screen tells about it, once
    boolean pinning() { return pinning != null; }
    String pinned() { String t = pinned; pinned = ""; return t; }

    /** "Meet here": where I am at this moment, not where I last was. */
    void regroup() {
        h.post(() -> {
            if (pinning != null) return;
            boolean[] over = {false};
            Spot s = Spot.find(this, h, here, l -> {
                over[0] = true;
                pinning = null;
                if (l == null) { pinned = "Couldn't find where you are. Check that Location is on, or go outside"; note(pinned, true); show(); return; }
                if (here == null || Spot.age(l) < Spot.age(here)) here = l;
                Note n = Note.meet(newId(), l.getLatitude(), l.getLongitude(), "");
                meet.set(n, now());
                share(n);
                pinned = "Pinned where you are" + Spot.rough(l) + ". Friends see it on their map";
                note("You: Meet here" + Spot.rough(l), true);
                show();
            });
            if (!over[0]) { pinning = s; show(); }
        });
    }
    /** A lift, a run or any spot picked on the map. */
    void meetAt(String place, double lat, double lon) {
        h.post(() -> {
            Note n = Note.meet(newId(), lat, lon, place);
            meet.set(n, now());
            share(n);
            note("You: Meet at " + place, true);
            show();
        });
    }
    void endRegroup() {
        h.post(() -> { Note m = meet.active(now()); if (m != null) { meet.clear(m.id); share(Note.about(Note.MEET_CLEAR, newId(), m.id)); note("Meeting point cleared", true); } show(); });
    }

    private void share(Note n) {
        List<Integer> able = new ArrayList<>();              // 4.3 watches can't answer, so don't wait for them
        synchronized (friends) { for (Friend f : friends.values()) if (f.speaks) able.add(f.id); }
        outbox.add(n, able, now());
        post(n, 0);
        scheduleRetry();
    }
    private void post(Note n, int to) { mail(core.send(Proto.NOTE, to, n.toBytes())); lastSent = now(); }
    private void scheduleRetry() {
        long t = outbox.nextCheck();
        if (t >= 0) h.postDelayed(() -> { for (Note n : outbox.retry(now())) post(n, 0); scheduleRetry(); }, Math.max(100, t - now()));
    }

    private void arrive(Friend f, double la, double lo) { if (meet.position(f.id, la, lo, 10, now())) { note(f.name + " is at the meeting point", true); finish(); } }
    private void finish() {
        Set<Integer> all = new HashSet<>(Collections.singleton(me));
        synchronized (friends) { for (Friend f : friends.values()) if (now() - f.heard < 10 * 60_000L && !watch.isHelper(f.id)) all.add(f.id); }
        if (meet.finished(all)) tell("Regroup", "Everyone's here", 8_000);
    }

    /** Asks a friend's watch where it is. It shares quickly for the next half minute. */
    void find(int id) { h.post(() -> core.send(Proto.ASK_POSITION, id, new byte[0])); }

    private final LocationListener gps = new LocationListener() {
        @Override public void onLocationChanged(Location l) {
            here = l;
            fixedAt = now();
            rest(spot.at(l.getLatitude(), l.getLongitude(), l.getAccuracy(), now()));
            if (gpsEvery() != gpsMs) locate();
            screen.post(() -> PhoneNav.of(PhoneRadio.this).fix(l));
            watch.myPosition(l.getLatitude(), l.getLongitude(), l.getAltitude(), now());
            Note m = meet.active(now());
            if (m != null && meet.position(me, l.getLatitude(), l.getLongitude(), l.getAccuracy(), now())) { share(Note.about(Note.ARRIVED, newId(), m.id)); finish(); }
            long since = now() - sentAt;
            if (!booster && flag(PhoneRadio.this, "share") && (sent == null || since >= 60_000 || since >= (now() < askedUntil ? 2_500 : 45_000) && sent.distanceTo(l) >= (now() < askedUntil ? 4 : 20))) sendPosition(l);
            show();
        }
        @Override public void onStatusChanged(String p, int s, Bundle b) { }
        @Override public void onProviderEnabled(String p) { }
        @Override public void onProviderDisabled(String p) { }
    };

    private void sendPosition(Location l) {
        if (!resting && now() - l.getElapsedRealtimeNanos() / 1_000_000 > 60_000) return;     // in one spot an old position is still right
        byte[] n = Proto.cut(name(), 48);
        core.send(Proto.POSITION, 0, ByteBuffer.allocate(13 + n.length).putFloat((float) l.getLatitude()).putFloat((float) l.getLongitude())
                .putShort((short) l.getAltitude()).put((byte) Math.min(255, Math.round(l.getSpeed() * 3.6f))).put((byte) Store.color(this)).put((byte) Store.sport(this)).put(n).array());
        sent = l; sentAt = lastSent = now();
    }

    private final SmallVoice small = new SmallVoice();
    private boolean allCanSmall() {
        List<Integer> ids = new ArrayList<>();
        synchronized (friends) { for (Friend f : friends.values()) if (f.id > 0 && f.heard > 0 && !watch.isOut(f.id)) ids.add(f.id); }
        return VoiceLib.OK && now() - bridgeSeen >= 50_000 && small.allCan(ids);
    }

    private void sayHello(int flags) {
        fresh.save(prefs(this));
        core.send(Proto.NOTE, 0, Note.hello(newId(), flags | (VoiceLib.OK ? Note.CAN_OPUS | small.flags() | catchUp.flags() : 0) | (booster ? Note.BOOSTER : 0)).toBytes());
        lastSent = now();
    }

    // ---- keeping watch
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean deep = deep();
            if (now() - lastSent >= (deep ? FriendWatch.DEEP_HELLO_MS : FriendWatch.HELLO_EVERY_MS)) sayHello(0);
            screen.post(() -> PhoneNav.of(PhoneRadio.this).clock());
            events();
            boolean apart = apart();
            // The phone-to-phone Wi-Fi link reaches further, but costs battery: only while someone is missing.
            if (!apart) apartSince = 0; else if (apartSince == 0) apartSince = now();
            boolean want = wifiTime(apart ? now() - apartSince : -1, wifi.lively(), System.currentTimeMillis()) && WifiAir.supported(PhoneRadio.this);
            if (want != wifiOn) { wifiOn = want; if (want) { core.add(wifiLink); wifi.start(); } else { core.remove(wifiLink); wifi.stop(); } }
            mail.tick(apart, data(PhoneRadio.this), false);
            if (gpsEvery() != gpsMs) locate();
            show();
            wake.later(this, visible || wifiOn ? 15_000 : apart ? 60_000 - System.currentTimeMillis() % 60_000 + 500 : deep ? FriendWatch.DEEP_TICK_MS : 110_000);
        }
    };
    private long apartSince, linkedAt;

    /** Everybody is linked and nothing is going on: only the Bluetooth chip stays up. A call, a message or a lost friend wakes the phone. */
    private boolean deep() {
        return !booster && watch.allLinked() && now() - linkedAt > FriendWatch.SETTLE_MS && !visible && !guiding && meet.active(now()) == null && !mail.someoneFar() && !closing();
    }
    private boolean closing() {
        int close = Store.sp(this).getInt("liftsClose", 0);
        java.util.Calendar c = java.util.Calendar.getInstance();
        int left = close - c.get(java.util.Calendar.HOUR_OF_DAY) * 60 - c.get(java.util.Calendar.MINUTE);
        return close != 0 && left > 0 && left <= 135;
    }

    /** The first ten minutes after losing somebody all the time, then one minute in four. By the clock, so two phones are on together. */
    static boolean wifiTime(long apartMs, boolean lively, long clock) { return apartMs >= 0 && (apartMs < 600_000 || lively || clock / 60_000 % 4 == 0); }

    private boolean wasLong;
    private boolean apart() { return booster || watches != null && watches.anyLong() || watch.anyoneOut() || watch.anyoneSlipping(now()) || mail.someoneFar() || (watches == null || watches.count() == 0) && now() - startedAt > 60_000; }

    private void events() {
        for (FriendWatch.Event e : watch.check(null, heading, now())) {
            if (e.what == FriendWatch.What.BACK) for (Note n : outbox.friendBack(e.rider, now())) post(n, e.rider);
            boolean bad = e.what == FriendWatch.What.OUT_OF_RANGE || e.what == FriendWatch.What.YOU_ARE_OUT_OF_RANGE;
            if (bad) { if (watches != null) watches.searchHard(); mail.tick(apart(), data(this), false); }
            if (bad || e.what == FriendWatch.What.LEFT_BEHIND) tell("Frostline", e.text, 7_000); else note(e.text, true);
        }
        show();
    }

    // ---- internet, last
    private void mail(byte[] packet) { mail.offer(packet); }

    private byte[] seen() {
        if (here == null || booster || !flag(this, "share") || !resting && now() - here.getElapsedRealtimeNanos() / 1_000_000 > 120_000) return null;
        return core.send(Proto.NOTE, 0, Note.seen(newId(), here.getLatitude(), here.getLongitude(), name()).toBytes());
    }

    // ---- for the screen
    private void note(String s, boolean quiet) {
        synchronized (log) { log.addFirst(new SimpleDateFormat("HH:mm", Locale.US).format(new Date()) + "  " + s); if (log.size() > 30) log.removeLast(); }
        if (!quiet && !booster) buzz(200);
    }
    private void buzz(long ms) { Vibrator v = getSystemService(Vibrator.class); if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms, -1)); }
    private void show() {
        Runnable r = changed;
        if (r != null) r.run();
        String s = status();
        HomeLogo.refresh(this);
        String look = s + HomeLogo.app(this) + HomeLogo.dot(this);
        if (!look.equals(shown)) { shown = look; getSystemService(NotificationManager.class).notify(1, note(s)); }
    }
    private String shown = "";

    /** 0 idle, 1 talking, 2 hearing someone. */
    int mode() { return mic != null ? 1 : talker != 0 ? 2 : 0; }
    String status() {
        if (mic != null) return talkTo == 0 ? "Talking to everyone" : "Talking to " + friend(talkTo, null).name;
        if (talker != 0) return friend(talker, null).name + (toMe ? " is talking only to you" : " is talking");
        if (watches == null) return "This phone has no Bluetooth";
        if (booster) return "Booster, " + watches.count() + (watches.count() == 1 ? " link" : " links");
        int n = near();
        int far = mail == null ? 0 : mail.farOnline();
        if (n > 0 && watches.count() > 0) return n + (n == 1 ? " friend in range" : " friends in range") + (far > 0 ? ", " + far + " online" : "");
        return far > 0 ? far + (far == 1 ? " friend" : " friends") + " over the internet" : watches.status;
    }
    private int near() { int n = 0; synchronized (friends) { for (Friend f : friends.values()) if (f.heard > 0 && !watch.isOut(f.id)) n++; } return n; }
    /** For the home screen. */
    int inRange() { return watches == null || watches.count() == 0 ? 0 : near(); }
    boolean isBooster() { return booster; }
    /** My colours were changed: the notification wears them too. */
    void recolour() { if (h != null) h.post(this::show); }
    int talkingTo() { return talkTo; }
    int talkerColour() { return talker == 0 ? 0 : friend(talker, null).colour; }
    List<String> log() { synchronized (log) { return new ArrayList<>(log); } }
    long dataUsed() { return mail == null ? 0 : mail.usedToday(); }
    /** Would anybody hear me now? */
    boolean heard() { return watches != null && watches.count() > 0 || mail != null && mail.canTalk(); }
    /** Nobody hears me now, but friends who were here get it later. */
    boolean later() { return !heard() && catchUp.canLeave(now()); }
    CatchUp.Missed missed() { return catchUp.next(now()); }
    Location where() { return here; }
    int talking() { return talker; }
    Note meetPoint() { return meet.active(now()); }
    boolean meeting() { return meet.active(now()) != null; }
    String meetText() {
        Location l = here;
        if (meet.active(now()) == null) return "";
        if (l == null) return "";
        float m = meet.metres(l.getLatitude(), l.getLongitude());
        return ", " + (m < 15 ? far(m) : far(m) + side(meet.bearing(l.getLatitude(), l.getLongitude())));
    }
    List<Friend> friends() { synchronized (friends) { return new ArrayList<>(friends.values()); } }

    String describe(Friend f) {
        boolean out = watch.isOut(f.id) || f.heard == 0, internet = f.internet || mail != null && mail.online(f.id);
        FriendWatch.Range r = watch.range(f.id);
        String s = f.heard == 0 ? "Reached over the internet" : out ? "Out of range" + (internet ? ", reached over the internet" : "") : r == FriendWatch.Range.THROUGH_A_FRIEND ? "In range through a friend" : r == FriendWatch.Range.WEAK ? "Signal is weak" : "In range";
        String a = away(f);
        if (!a.isEmpty()) {
            long age = (now() - f.placed) / 1000;
            s += "\n" + a.substring(2, 3).toUpperCase(Locale.US) + a.substring(3) + (age < 30 ? "" : age < 90 ? ", " + age + " s ago" : ", " + age / 60 + " min ago");
        }
        String at = out ? "" : TrailMap.where(f.lat, f.lon);
        if (!at.isEmpty()) s += "\n" + at;
        return s + (f.battery >= 0 ? "\nBattery " + f.battery + "%" : "");
    }
    boolean isOut(Friend f) { return f.heard == 0 || watch.isOut(f.id); }

    private String away(Friend f) {
        Location l = here;
        if (l == null || Double.isNaN(f.lat)) return "";
        float m = (float) Geo.metres(l.getLatitude(), l.getLongitude(), f.lat, f.lon);
        return ", " + (m < 15 ? far(m) : far(m) + side(Geo.bearing(l.getLatitude(), l.getLongitude(), f.lat, f.lon)));
    }
    private static String far(float m) { return m < 15 ? "right beside you" : m < 1000 ? Math.round(m / 5) * 5 + " m" : String.format(Locale.US, "%.1f km", m / 1000); }
    private String side(float bearing) {
        if (Float.isNaN(heading)) return " away";
        float t = ((bearing - heading) % 360 + 360) % 360;
        return t < 45 || t >= 315 ? " ahead" : t < 135 ? " to your right" : t < 225 ? " behind you" : " to your left";
    }
    private static int newId() { return new Random().nextInt(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
}
