package com.frostline.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.location.Location;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Frostline radio engine: a self-organising Bluetooth relay mesh. No group size limit.
 *
 * Each watch keeps up to 5 direct links to nearby friends (a safe number for a watch's radio). Every voice
 * and position packet carries [origin, sequence, hops-left]; each watch plays it once and passes it on to
 * its other links. So a group of any size forms a chain/web across the mountain, and friends out of direct
 * range still hear each other through whoever is in between.
 *
 * Joining is always possible: while a watch has a free link slot it keeps advertising (low power), and
 * linked watches take a short low-power scan every 90 s so separate groups on the same channel merge.
 * Voice: 8 kHz IMA-ADPCM in self-contained 20 ms frames (~33 kbit/s).
 */
@SuppressLint("MissingPermission")
public class RadioService extends Service implements Tracker.Sink {

    static final String ACTION_HELP = "com.frostline.radio.HELP";
    public static final String ACTION_STOP = "com.frostline.radio.STOP";
    public static final String ACTION_TRACK = "com.frostline.radio.TRACK";
    public static final String EXTRA_CHANNEL = "channel";
    public static final String EXTRA_ON = "on";

    public static final int OFF = 0, SEARCHING = 1, CONNECTING = 2, CONNECTED = 3;

    static final UUID SVC_UUID = UUID.fromString("f0571e00-7a1d-4c55-9a6b-f2057d10c0de");
    // link-local
    private static final int T_HELLO = 16;
    // mesh (relayed): payload = [origin:4][seq:2][ttl:1][target:4] + body   (target 0 = everyone)
    static final int T_START = 1, T_AUDIO = 2, T_END = 3, T_POS = 4, T_FIND = 5, T_BRIDGE = 6, T_HELP = 7, T_BATT = 8, T_REPORT = 9, T_NOTE = 9, T_TEST = 10;      // 9 carries both: a Note starts with a 1, a report is text
    private static final int MESH_HDR = 11, TTL = 8;
    private static final long REPLY_WINDOW_MS = 20_000;

    private static final int RATE = 8000, FRAME = 160, MAX_LINKS = 5;
    private static final long IDLE_OFF_MS = 180_000, BUSY_SCAN_MS = 30_000, RESCAN_EVERY_MS = 90_000,
            GLANCE_MS = 5_000, STANDBY_EVERY_MS = 45_000, STANDBY_FOR_MS = 3 * 3600_000L, POS_EVERY_MS = 45_000, LOOK_MS = 14_000, MAX_VOICE_DELAY = 450, RX_TIMEOUT_MS = 3000,
            HEARD_MS = 180_000;
    private static final int NOTIF_ID = 7;
    private static final String NOTIF_CH = "radio";

    /** What the UI needs to draw. */
    public static final class Snapshot {
        public int state, channel, peers, group, zello, rxColor, rxSport, rxId;
        public String status, rxName, targetName;
        public Person[] people = new Person[0];     // everyone heard lately, in a steady order
        public boolean later, coded, standby, tx, rx, tracking, rxPrivate, replying, targeted;
        public long txEndsAt, txStartAt;
    }

    public static final class Person {
        final int id, color;
        final String initial;
        final boolean near;                                     // linked straight to me, not through somebody
        Person(int id, int color, String name, boolean near) {
            this.id = id; this.color = color; this.near = near;
            String n = name == null ? "" : name.trim();
            initial = n.isEmpty() ? "?" : n.substring(0, n.offsetByCodePoints(0, 1)).toUpperCase(java.util.Locale.ROOT);
        }
        @Override public boolean equals(Object o) { return o instanceof Person && ((Person) o).id == id && ((Person) o).color == color && ((Person) o).near == near && ((Person) o).initial.equals(initial); }
        @Override public int hashCode() { return id; }
    }

    public interface Listener { void onRadio(Snapshot s); }

    public interface MapListener { void onMapData(); }

    /** Any rider heard on this channel, directly or through the mesh. */
    public static final class Friend {
        public int id, colorIdx, sport;
        public String name = "Friend";
        public double lat = Double.NaN, lon = Double.NaN;
        public float kmh;
        public long time, posTime;
        public int batt = -1;         // percent, once they warn that it is low
        public int hops = 1;          // 1 = linked directly; more = through relaying friends
        public volatile boolean direct;
    }

    static final class Peer {
        final BluetoothSocket sock;
        final OutputStream out;
        final boolean iInitiated;
        volatile int id;
        volatile boolean greeted;                           // has said who they are, with our code
        volatile String name = "Friend";
        final Outbox box;
        volatile android.bluetooth.BluetoothGatt pace;     // only used to ask for a quicker link while somebody talks
        final LinkPace rhythm = new LinkPace();
        final LongRange far = new LongRange();              // the slower, further-reaching Bluetooth mode while the link is weak
        volatile boolean quiet;     // closed on purpose: no "signal lost" buzz

        Peer(BluetoothSocket s, OutputStream o, boolean mine) {
            sock = s; out = o; iInitiated = mine;
            box = new Outbox(o, () -> closeQuietly(s));       // its reader thread reports the loss
        }
    }

    private static volatile RadioService instance;
    private static volatile Listener listener;
    private static volatile MapListener mapListener;

    public static RadioService get() { return instance; }

    public static void setListener(Listener l) {
        listener = l;
        RadioService s = instance;
        if (s != null) s.publish();
    }

    public static void setMapListener(MapListener l) {
        mapListener = l;
        RadioService s = instance;
        if (s != null) s.tracker.watch(l != null || s.trail.nav.active());
    }
    static boolean mapOpen() { return mapListener != null; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Peer> peers = new CopyOnWriteArrayList<>();
    private final Set<Integer> connecting = Collections.synchronizedSet(new HashSet<>());
    private final ConcurrentHashMap<Integer, Friend> friends = new ConcurrentHashMap<>();
    private final Object rxGate = new Object();
    private final Map<Long, Boolean> seen = new LinkedHashMap<Long, Boolean>(2048, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Boolean> e) { return size() > 2048; }
    };

    private int myId;
    private int seq = new SecureRandom().nextInt(65536);
    private BluetoothAdapter adapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private volatile BluetoothServerSocket server;

    private volatile boolean running, tx, rx, scanning;
    final Fresh fresh = new Fresh();
    private volatile int state = OFF;
    private volatile String status = "Starting", rxName = "";
    private volatile int rxColor, rxSport, rxOrigin, rxId;
    private volatile boolean rxPrivate;
    private volatile int talkTarget, txTarget, replyTo;
    private volatile String talkTargetName = "Everyone", replyName = "";
    private volatile long replyUntil;
    private volatile long txEndsAt, txStartAt, lastRxAt;
    private int rxLastSeq;
    private int channel = 1;
    private boolean advertising;
    private String lastNotif;

    private final VoicePack.In ear = new VoicePack.In();
    private final Speaker speaker = new Speaker();
    volatile String lastSent = "";
    volatile String lastCall = "";                            // for Advanced: how the last call went
    private long callAt;
    private int savedVolume = -1;             // watch volume before a call raised it

    private PowerManager.WakeLock rxLock, helpLock;
    private ToneGenerator tone;
    private Vibrator vibrator;
    Tracker tracker;
    private volatile Seal seal;               // null = open channel, no private code
    Bridge bridge;                            // to Zello; idle unless switched on
    Group group;                              // who is in range, messages, the meeting point
    Trail trail;                              // directions, and when the lifts close
    final Replay replay = new Replay();
    private long lastPosSent;

    // ================================================================ lifecycle

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        myId = Prefs.myId(this);
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        vibrator = getSystemService(Vibrator.class);
        rxLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:rx");
        rxLock.setReferenceCounted(false);
        helpLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:help");
        helpLock.setReferenceCounted(false);
        tracker = new Tracker(this, this);
        bridge = new Bridge(this);
        group = new Group(this, main);
        aloud = new Aloud(this, main, new Aloud.Host() {
            @Override public boolean quiet() { return quietNow() && speaker.jitter.queuedMs() == 0; }
            @Override public android.media.AudioAttributes sound() {
                return new android.media.AudioAttributes.Builder().setUsage(Prefs.get(RadioService.this, Prefs.SPEAKER) == 1 ? android.media.AudioAttributes.USAGE_ALARM : android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build();
            }
            @Override public void begin() { main.removeCallbacks(restoreVolume); if (Prefs.get(RadioService.this, Prefs.VOICE) > 0) raiseVolume(); }
            @Override public void end() { if (rxOrigin == 0) main.postDelayed(restoreVolume, 500); }
        });
        trail = new Trail(this, main);
        Cleaner.load(this, Prefs.sp(this));
        seal = Prefs.seal(this);
        fresh.load(Prefs.sp(this));
        registerReceiver(battery, new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(NOTIF_CH, "Radio", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startFg();
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown("Radio off");
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null && Prefs.get(this, Prefs.RADIO_ON) != 1) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY; }
        Prefs.put(this, Prefs.RADIO_ON, 1);
        if (ACTION_TRACK.equals(action)) {
            setTracking(intent.getBooleanExtra(EXTRA_ON, !tracker.on));
            if (!running) { running = true; channel = Prefs.get(this, Prefs.CH); refreshDiscovery(); bridge.apply(true); group.start(); }
            publish();
            return START_STICKY;
        }
        int ch = intent == null ? Prefs.get(this, Prefs.CH) : intent.getIntExtra(EXTRA_CHANNEL, running ? channel : Prefs.get(this, Prefs.CH));
        if (ACTION_HELP.equals(action)) main.post(() -> { if (!helping) help(true); });       // works even if the radio was off
        if (!running) {
            running = true;
            channel = ch;
            refreshDiscovery();
            bridge.apply(true);
            group.start();
        } else if (ch != channel) {
            channel = ch;
            dropAll();
            friends.clear();
            group.reset();
            talkTarget = 0;
            talkTargetName = "Everyone";
            replyUntil = 0;
            refreshDiscovery();
        } else if (peers.isEmpty() && (!scanning || standby)) {
            refreshDiscovery();
        }
        publish();
        return START_STICKY;                                // the system may close us to save memory: come back by ourselves
    }

    @Override public void onDestroy() {
        shutdown("Radio off");
        fresh.save(Prefs.sp(this));
        try { unregisterReceiver(battery); } catch (IllegalArgumentException ignored) { }
        speaker.end();
        ear.close();
        if (tone != null) tone.release();
        io.shutdown();
        instance = null;
        Faces.refresh(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    private boolean fgLoc;

    void startFg() {
        // Location is declared whenever allowed: it lets the watch answer "where are you?" with the screen off.
        boolean loc = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        int radio = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        try {
            startForeground(NOTIF_ID, buildNotification(status), loc ? radio | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : radio);
            fgLoc = loc;
        } catch (RuntimeException e) {
            if (!fgLoc) startForeground(NOTIF_ID, buildNotification(status), radio);     // else it still holds the earlier grant
        }
    }

    private void shutdown(String why) {
        if (running) group.leave();
        Prefs.put(this, Prefs.RADIO_ON, 0);
        boolean wasTracking = tracker.on;
        running = false;
        if (helping) {                                     // tell them now: the links close a moment later
            helping = false;
            byte[] b = helpBody(HELP_OFF);
            originate(T_HELP, b, b.length);
        }
        main.removeCallbacksAndMessages(null);
        restoreVolume.run();                                // it was waiting for the end of the call, and has just been thrown away
        cancelAll();
        telling.set(false);                                 // a waiting screen update was just thrown away: let the next one through
        if (helpLock.isHeld()) helpLock.release();
        stopLive();
        trail.stop();
        replay.stop();
        group.catchUp.stop();
        aloud.close();
        bridge.apply(false);
        if (wasTracking) setTracking(false);
        dropAll();
        group.stop();
        state = OFF;
        status = why;
        publish();
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    private long linkedAt;                                 // when I last had the group (elapsed time), 0 = not this session
    private boolean standby;

    /** Just lost them: every 45 s. After ten minutes every 90 s, after half an hour every 3 min. Opening Frostline looks at once. */
    private long standbyEvery() {
        long gone = linkedAt == 0 ? 600_000 : SystemClock.elapsedRealtime() - linkedAt;
        long every = gone < 600_000 ? STANDBY_EVERY_MS : gone < 1_800_000 ? STANDBY_EVERY_MS * 2 : STANDBY_EVERY_MS * 4;
        return Prefs.saver(this) ? every * 2 : every;
    }

    private final Runnable idleOff = () -> {
        if (!peers.isEmpty()) return;
        boolean had = linkedAt != 0 && SystemClock.elapsedRealtime() - linkedAt < STANDBY_FOR_MS;
        if (had || bridge.wanted()) {                       // out of range, not finished: a short look every 45 s until they are back
            standby = true;
            stopAdv();
            if (server != null) startAdv(server.getPsm(), true);
            stopScan();
            if (!bridge.online()) status = "Out of range, listening";
            publish();
            later(this.glance, standbyEvery());
        } else if (tracker.on) {               // keep tracking the day, just stop looking for friends
            stopScan();
            stopAdv();
            closeServer();
            state = OFF;
            status = "Nobody nearby · tap to retry";
            publish();
        } else {
            shutdown("Nobody on " + Ui.ch(channel) + ", radio off");
            stopSelf();
        }
    };

    // ================================================================ timers that survive sleep

    /**
     * A Handler's clock stops while the watch sleeps, so "stop scanning in 5 s" could come minutes late with the radio on
     * all along. These run on time: by the handler if awake, else by an alarm.
     */
    private final Map<Runnable, android.app.AlarmManager.OnAlarmListener> alarms = new java.util.HashMap<>();
    private final Map<Runnable, Runnable> posts = new java.util.HashMap<>();

    void later(Runnable r, long ms) {                       // main thread
        cancel(r);
        Runnable once = () -> { cancel(r); r.run(); };
        android.app.AlarmManager.OnAlarmListener a = once::run;
        posts.put(r, once);
        alarms.put(r, a);
        main.postDelayed(once, ms);
        try {
            getSystemService(android.app.AlarmManager.class).setExact(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + ms, "frostline", a, main);
        } catch (RuntimeException ignored) { }
    }

    void cancel(Runnable r) {
        Runnable once = posts.remove(r);
        if (once != null) main.removeCallbacks(once);
        android.app.AlarmManager.OnAlarmListener a = alarms.remove(r);
        if (a != null) getSystemService(android.app.AlarmManager.class).cancel(a);
    }

    private void cancelAll() { for (Runnable r : new java.util.ArrayList<>(posts.keySet())) cancel(r); }

    private void again(long ms) { main.removeCallbacks(retry); main.postDelayed(retry, ms); }

    private final Runnable retry = () -> { if (running) refreshDiscovery(); };

    // ================================================================ tracking

    void setTracking(boolean on) {
        if (on == tracker.on) return;
        if (on) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return;
            tracker.start(Prefs.gpsMs(this));
        } else {
            tracker.stop();
            saveRide(Prefs.get(this, Prefs.AUTO_SEND) == 1);
            group.shareDay(true);
        }
        trail.locate();
        startFg();
        publish();
        notifyMap();
    }

    /** Re-sends today's ride to the phone (for Slopes). */
    boolean sendRideNow() {
        if (tracker.n < 2) return false;
        saveRide(true);
        return true;
    }

    /** A full day is tens of thousands of points: written on another thread, so stopping never freezes the watch. */
    private void saveRide(boolean send) {
        final Tracker t = tracker.copy();
        final android.content.Context c = getApplicationContext();
        new Thread(() -> {
            File gpx = t.writeGpx(new File(c.getFilesDir(), "rides"), Prefs.myName(c), Prefs.SPORTS[Prefs.mySport(c)]);
            if (gpx != null && send) PhoneLink.sendRide(c, gpx);
        }, "save").start();
    }

    @Override public void onFix(Location l) {
        group.me(l);
        trail.fix(l);
        notifyMap();
        long now = SystemClock.uptimeMillis();
        long every = Prefs.saver(this) ? POS_EVERY_MS * 2 : POS_EVERY_MS;
        if (Prefs.get(this, Prefs.SHARE_POS) != 1 || peers.isEmpty() || now - lastPosSent < every - 1000) return;
        if (sentFix != null && now - lastPosSent < 60_000 && sentFix.distanceTo(l) < 20) return;      // standing in a queue: every send wakes every friend
        sendPos(l);
    }

    private Location sentFix;

    private void sendPos(Location l) {
        sentFix = l;
        lastPosSent = SystemClock.uptimeMillis();
        byte[] name = nameBytes();
        final byte[] body = ByteBuffer.allocate(13 + name.length)
                .putFloat((float) l.getLatitude()).putFloat((float) l.getLongitude())
                .putShort((short) (l.hasAltitude() ? l.getAltitude() : 0))
                .put((byte) Math.min(255, Math.round(l.hasSpeed() ? l.getSpeed() * 3.6f : 0)))
                .put((byte) Prefs.myColorIdx(this)).put((byte) Prefs.mySport(this))
                .put(name).array();
        io.execute(() -> originate(T_POS, body, body.length));
    }

    public Collection<Friend> friends() { return friends.values(); }

    public Friend friendById(int id) { return friends.get(id); }

    public Location myFix() {
        Location a = tracker.fix, b = liveFix;
        if (a == null || b == null) return a == null ? b : a;
        return a.getElapsedRealtimeNanos() >= b.getElapsedRealtimeNanos() ? a : b;
    }

    // ================================================================ find a friend

    private volatile long beaconMs = 4000;                    // how often to answer: faster for somebody close who is looking
    private Location liveFix;
    private long liveUntil, lookUntil, beaconUntil, lastFindBuzz;
    private boolean liveOn;

    private final android.location.LocationListener liveGps = l -> { liveFix = l; group.me(l); if (!trail.nav.active()) trail.fix(l); notifyMap(); };

    /** A position asked for by the directions. */
    void guided(Location l) { liveFix = l; group.me(l); notifyMap(); }

    /** GPS for a short while without recording a day. Main thread. */
    void live(long ms) {
        liveUntil = Math.max(liveUntil, SystemClock.uptimeMillis() + ms);
        runLive();
    }

    private long liveEnds() { return Math.max(liveUntil, lookUntil); }

    private void runLive() {
        if (!liveOn && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startFg();
            try {
                getSystemService(android.location.LocationManager.class).requestLocationUpdates(
                        android.location.LocationManager.GPS_PROVIDER, 1000, 0f, liveGps, Looper.getMainLooper());
                liveOn = true;
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        main.removeCallbacks(liveTick);
        main.post(liveTick);
        later(liveEnd, liveEnds() - SystemClock.uptimeMillis() + 1000);
    }

    private final Runnable liveEnd = this::stopLive;

    private final Runnable liveTick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            Location l = myFix();
            boolean fresh = l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 20_000_000_000L;
            if (now < beaconUntil && fresh && now - lastPosSent > pace() - 300) sendPos(l);
            if (now < liveEnds()) main.postDelayed(this, now < beaconUntil ? pace() : 4000); else stopLive();
        }
    };

    private void stopLive() {
        main.removeCallbacks(liveTick);
        cancel(liveEnd);
        if (liveOn) getSystemService(android.location.LocationManager.class).removeUpdates(liveGps);
        liveOn = false;
        liveUntil = lookUntil = beaconUntil = 0;
    }

    /** Asks one friend's watch for fresh positions for the next half minute. */
    void askPosition(int id) {
        if (id != 0 && !peers.isEmpty()) io.execute(() -> originate(T_FIND, new byte[]{1}, 1, id));
    }

    /** A friend is looking for me. Answered only if I share my position; my wrist gets a short buzz the first time. */
    private void onFind(int who, boolean glance, boolean brief) {
        if (Prefs.get(this, Prefs.SHARE_POS) != 1) return;
        long now = SystemClock.uptimeMillis();
        if (!glance) {                                       // their talk screen asks by itself: no need to bother anybody
            if (now - lastFindBuzz > 120_000) buzz(80);
            lastFindBuzz = now;
        }
        Friend f = friends.get(who);
        Location l = myFix();
        float m = f == null || l == null || Double.isNaN(f.lat) ? 100 : (float) Geo.metres(l.getLatitude(), l.getLongitude(), f.lat, f.lon);
        long every = ShareRate.sendEveryMs(m, Prefs.saver(this), false);
        beaconMs = now < beaconUntil ? Math.min(beaconMs, every) : every;
        long lease = brief ? LOOK_MS : 35_000;               // brief: they ask again every 10 s for as long as they look
        beaconUntil = Math.max(beaconUntil, now + lease);
        live(lease);
    }

    /** Voice comes first: no more than one position every 3 s while somebody talks. */
    private long pace() { return voiceOn ? Math.max(3000, beaconMs) : beaconMs; }

    /** The talk screen or the map is open: my own position, and quick ones from the friends nearest to me, so their dots move. */
    void watching() {
        lookUntil = SystemClock.uptimeMillis() + LOOK_MS;
        runLive();
        askNear();
        measure();
    }

    /** The screen went off or changed: GPS stops now, unless something else needs it. */
    void lookedAway() {
        if (lookUntil == 0) return;
        lookUntil = 0;
        if (liveUntil <= SystemClock.uptimeMillis()) stopLive();
    }

    private void askNear() {
        Location l = myFix();
        java.util.List<Friend> fs = new java.util.ArrayList<>();
        long now = System.currentTimeMillis();
        for (Friend f : friends.values()) if (f.id > 0 && (f.direct || now - f.time < HEARD_MS)) fs.add(f);
        if (fs.isEmpty() || peers.isEmpty() || voiceOn) return;
        fs.sort((a, b) -> Double.compare(away(l, a), away(l, b)));
        for (Friend f : fs.subList(0, Math.min(5, fs.size()))) { int id = f.id; io.execute(() -> originate(T_FIND, new byte[]{2, 1}, 2, id)); }
    }
    private static double away(Location l, Friend f) { return l == null || Double.isNaN(f.lat) ? 1e9 : Geo.metres(l.getLatitude(), l.getLongitude(), f.lat, f.lon); }

    /** Riders heard in the last 3 minutes (directly or relayed). */
    private int groupSize() {
        long now = System.currentTimeMillis();
        int n = 0;
        for (Friend f : friends.values()) if (f.direct || now - f.time < HEARD_MS) n++;
        return n;
    }

    // ================================================================ discovery

    /** Re-evaluates advertising/scanning for the current number of links. */
    private void refreshDiscovery() {
        if (!running) return;
        cancel(scanPause);
        cancel(glance);
        cancel(calm);
        standby = false;
        quietScans = 0;
        if (adapter == null) { status = "No Bluetooth on this watch"; publish(); return; }
        if (!adapter.isEnabled()) {
            status = "Turn Bluetooth on";
            publish();
            main.removeCallbacks(retry);
            main.postDelayed(retry, 5000);
            return;
        }
        if (peers.size() >= MAX_LINKS) {         // radio full: others join through our friends
            stopScan();
            stopAdv();
            closeServer();
            return;
        }
        if (server == null) {
            final BluetoothServerSocket ss;
            try {
                ss = adapter.listenUsingInsecureL2capChannel();
            } catch (IOException | SecurityException e) {
                status = "Bluetooth busy, retrying";
                publish();
                main.removeCallbacks(retry);
                main.postDelayed(retry, 5000);
                return;
            }
            server = ss;
            new Thread(() -> {
                while (true) {
                    try { onLink(ss.accept(), 0, false, false); } catch (IOException e) { return; }
                }
            }, "accept").start();
        }
        boolean linked = !peers.isEmpty();
        boolean gentle = linked || Prefs.saver(this);      // saver: slower to find friends, far less radio time
        stopAdv();
        startAdv(server.getPsm(), gentle);
        stopScan();
        startScan(gentle);
        cancel(idleOff);
        if (!linked) {
            state = SEARCHING;
            status = "Searching on " + Ui.ch(channel);
            later(idleOff, IDLE_OFF_MS);
            if (!gentle) later(calm, 45_000);
        } else {
            linkedAt = SystemClock.elapsedRealtime();
            later(scanPause, BUSY_SCAN_MS);
        }
        publish();
    }

    /** Searching hard for 45 s is enough for a friend standing here; then an easier pace. */
    private final Runnable calm = () -> {
        if (!running || !peers.isEmpty() || !scanning) return;
        stopScan();
        startScan(true);
    };

    private int quietScans;

    /** Linked, or on standby: scan off. Advertising stays on (the Bluetooth chip does that alone), so others can still join us. */
    private final Runnable scanPause = this::pauseScan;

    private void pauseScan() {
        if (!running) return;
        if (peers.isEmpty()) {
            if (!standby) return;
            stopScan();
            if (linkedAt != 0 && SystemClock.elapsedRealtime() - linkedAt >= STANDBY_FOR_MS) { idleOff.run(); return; }
            later(glance, standbyEvery());
            return;
        }
        stopScan();
        linkedAt = SystemClock.elapsedRealtime();
        long wait = quietScans > 6 ? 900_000 : RESCAN_EVERY_MS << Math.min(2, quietScans);         // nobody new? look less often: 90 s, 3 min, 6 min, and 15 min after half an hour
        quietScans++;
        later(glance, Prefs.saver(this) ? wait * 2 : wait);
    }

    /** One short, sharp look: a linked watch finds a second group to merge with, a lost one finds its friends. */
    private final Runnable glance = this::glanceRun;

    private void glanceRun() {
        if (!running || peers.size() >= MAX_LINKS || (peers.isEmpty() && !standby)) return;
        startScan(false);
        later(scanPause, GLANCE_MS);
    }

    /** The first advertised byte: the channel, or a mix of channel and group code. */
    private byte air() { Seal g = seal; return g == null ? (byte) channel : g.channel(channel); }

    /** Is this advert from my channel and group? */
    boolean ours(byte advertised) { return advertised == air(); }

    /** Watches that turned out to have another code: left alone for a while, so they don't cost battery. */
    private final Map<Integer, Long> strangers = new ConcurrentHashMap<>();

    private void hangUp(Peer p) {
        p.quiet = true;
        if (p.id != 0) strangers.put(p.id, SystemClock.elapsedRealtime() + 5 * 60_000L);
    }

    /** The group code changed: leave everyone and look again with the new one. Main thread. */
    void regroup() {
        seal = Prefs.seal(this);
        strangers.clear();
        if (!running) return;
        dropAll();
        friends.clear();
        group.reset();
        talkTarget = 0;
        talkTargetName = "Everyone";
        replyUntil = 0;
        state = SEARCHING;
        status = "Searching on " + Ui.ch(channel);
        refreshDiscovery();
        publish();
    }

    /** A packet ready for the air: sealed when there is a group code. */
    private byte[] pack(int type, byte[] p, int head) {
        Seal g = seal;
        if (g == null) return frame(type, p, p.length);
        try {
            byte[] c = g.close(type, p, head);
            return frame(type | Seal.FLAG, c, c.length);
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    private void startAdv(int psm, boolean lowPower) {
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) return;
        byte[] data = ByteBuffer.allocate(8).put(air()).putInt(myId).putShort((short) psm)
                .put((byte) peers.size()).array();
        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(lowPower ? AdvertiseSettings.ADVERTISE_MODE_LOW_POWER : AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build();
        AdvertiseData ad = new AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(new ParcelUuid(SVC_UUID), data)
                .build();
        try {
            advertiser.startAdvertising(settings, ad, advCb);
            advertising = true;
        } catch (RuntimeException ignored) { }
        if (seekFar()) {
            boolean quick = justLost();
            farAdv = LongRange.advertise(advertiser, ad, farCb, quick);
            if (quick) later(easeOff, 60_000);
        }
    }

    private boolean farAdv;
    private long lostAt = -600_000;
    /** The first minute after losing somebody they are still close to the edge: call often and listen all the time. */
    private boolean justLost() { return lostWithin(59_000); }
    private boolean lostWithin(long ms) { return SystemClock.elapsedRealtime() - lostAt < ms && !Prefs.saver(this); }
    private final Runnable easeOff = () -> { if (running && farAdv && server != null) { stopAdv(); startAdv(server.getPsm(), true); } };
    private final android.bluetooth.le.AdvertisingSetCallback farCb = new android.bluetooth.le.AdvertisingSetCallback() { };

    /** Somebody I know is missing: call and listen in the long-range mode too. It costs more, so never otherwise. */
    private boolean seekFar() { return LongRange.supported(adapter) && (group.missing() || peers.isEmpty() && linkedAt != 0); }

    private void stopAdv() {
        if (farAdv) { LongRange.hush(advertiser, farCb); farAdv = false; }
        if (advertising && advertiser != null) {
            try { advertiser.stopAdvertising(advCb); } catch (RuntimeException ignored) { }
        }
        advertising = false;
    }

    private final AdvertiseCallback advCb = new AdvertiseCallback() {
        @Override public void onStartFailure(int errorCode) { advertising = false; }
    };

    private void startScan(boolean lowPower) {
        if (voiceOn && !peers.isEmpty()) return;
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) return;
        List<ScanFilter> filters = Collections.singletonList(new ScanFilter.Builder()
                .setServiceData(new ParcelUuid(SVC_UUID), new byte[]{air()}, new byte[]{(byte) 0xFF})
                .build());
        ScanSettings.Builder sb = new ScanSettings.Builder()
                .setScanMode(seekFar() && lostWithin(40_000) ? ScanSettings.SCAN_MODE_LOW_LATENCY : lowPower ? ScanSettings.SCAN_MODE_LOW_POWER : ScanSettings.SCAN_MODE_BALANCED);
        // linked friends keep advertising: let the Bluetooth chip report each once instead of waking us for every one
        if (!peers.isEmpty() && adapter.isOffloadedFilteringSupported()) sb.setCallbackType(ScanSettings.CALLBACK_TYPE_FIRST_MATCH);
        if (seekFar()) LongRange.listen(sb);
        ScanSettings settings = sb.build();
        try {
            scanner.startScan(filters, settings, scanCb);
            scanning = true;
        } catch (RuntimeException ignored) { }
    }

    private void stopScan() {
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCb); } catch (RuntimeException ignored) { }
        }
        scanning = false;
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult r) { handleScan(r); }
        @Override public void onBatchScanResults(List<ScanResult> results) { for (ScanResult r : results) handleScan(r); }
    };

    private boolean linkedTo(int id) {
        for (Peer p : peers) if (p.id == id) return true;
        return false;
    }

    private void handleScan(ScanResult r) {
        if (!scanning || peers.size() + connecting.size() >= MAX_LINKS) return;
        ScanRecord rec = r.getScanRecord();
        if (rec == null) return;
        byte[] d = rec.getServiceData(new ParcelUuid(SVC_UUID));
        if (d == null || d.length < 8) return;
        ByteBuffer b = ByteBuffer.wrap(d);
        byte ch = b.get();
        final int peerId = b.getInt();
        final int psm = b.getShort() & 0xFFFF;
        int peerLinks = b.get() & 0xFF;
        if (!ours(ch) || peerId == myId || peerLinks >= MAX_LINKS) return;
        Long until = strangers.get(peerId);
        if (until != null && SystemClock.elapsedRealtime() < until) return;
        // Lower id calls higher id. A watch with no links calls anyone, so newcomers can always join.
        if (myId > peerId && !peers.isEmpty()) return;
        if (linkedTo(peerId) || !connecting.add(peerId)) return;
        if (peers.isEmpty()) { state = CONNECTING; status = "Connecting"; publish(); }
        stopScan();
        final boolean wasLinked = !peers.isEmpty();
        final BluetoothDevice dev = r.getDevice();
        final boolean longWay = !r.isLegacy() && r.getPrimaryPhy() == BluetoothDevice.PHY_LE_CODED;
        new Thread(() -> {
            android.bluetooth.BluetoothGatt hold = longWay ? LongRange.reach(this, dev) : null;
            try {
                BluetoothSocket s = dev.createInsecureL2capChannel(psm);
                s.connect();
                onLink(s, peerId, true, hold != null);
            } catch (IOException | SecurityException ignored) {
            } finally {
                if (hold != null) try { hold.close(); } catch (RuntimeException ignored) { }
                connecting.remove(peerId);
                main.post(() -> {
                    if (!running) return;
                    if (peers.isEmpty()) refreshDiscovery();
                    else if (!wasLinked || posts.containsKey(scanPause)) startScan(true);
                });
            }
        }, "connect").start();
    }

    // ================================================================ links

    private void onLink(BluetoothSocket s, int knownId, boolean mine, boolean longWay) {
        OutputStream o;
        try { o = s.getOutputStream(); } catch (IOException e) { closeQuietly(s); return; }
        final Peer p = new Peer(s, o, mine);
        if (longWay) p.far.born();
        synchronized (peers) {
            if (!running || peers.size() >= MAX_LINKS) { closeQuietly(s); return; }
            p.id = knownId;
            peers.add(p);
        }
        p.box.stuck = () -> stuck(p);
        p.box.put(pack(T_HELLO, hello(), 0), false);
        p.box.start();
        new Thread(() -> readLoop(p), "rx").start();
        main.postDelayed(() -> { if (!p.greeted && peers.contains(p)) { p.quiet = true; closeQuietly(p.sock); } }, 15_000);      // whoever says nothing doesn't keep a place from a friend
        main.post(() -> {
            boolean first = state != CONNECTED;
            state = CONNECTED;
            cancel(idleOff);
            linkedAt = SystemClock.elapsedRealtime();
            openPace(p);
            if (first) buzz(60);
            refreshDiscovery();                  // advertise new link count, go low power
            updateStatus();
            publish();
        });
    }

    private byte[] nameBytes() {
        byte[] n = Prefs.myName(this).getBytes(StandardCharsets.UTF_8);
        if (n.length <= 48) return n;
        byte[] c = new byte[48];
        System.arraycopy(n, 0, c, 0, 48);
        return c;
    }

    private byte[] hello() {
        byte[] name = nameBytes();
        return ByteBuffer.allocate(9 + name.length).putInt(myId).putInt(Prefs.myColorIdx(this))
                .put((byte) Prefs.mySport(this)).put(name).array();
    }

    private void onHello(Peer p, byte[] buf, int len) {
        if (len < 9) return;
        ByteBuffer b = ByteBuffer.wrap(buf, 0, len);
        int id = b.getInt();
        int color = b.getInt();
        int sport = b.get();
        String name = new String(buf, 9, len - 9, StandardCharsets.UTF_8).trim();
        if (name.isEmpty()) name = "Friend";
        if (id == myId) { p.quiet = true; closeQuietly(p.sock); return; }
        synchronized (peers) {
            p.id = id;
            for (Peer q : peers) {
                if (q == p || q.id != id) continue;
                // Two links to the same watch (both called at once): keep the one the lower id started.
                boolean pByLower = p.iInitiated == (myId < id);
                Peer drop = pByLower ? q : p;
                drop.quiet = true;
                closeQuietly(drop.sock);
                if (drop == p) return;
            }
        }
        p.name = name;
        if (Blocked.has(Prefs.sp(this), id)) { main.post(() -> { updateStatus(); publish(); }); return; }
        Prefs.saveContact(this, id, name, color, sport);
        Friend f = friend(id, name, color, sport);
        f.direct = true;
        f.hops = 1;
        final String called = name;
        main.post(() -> { group.linked(id, called); updateStatus(); publish(); notifyMap(); });
    }

    /** Neither heard nor seen any more, or again. Main thread. */
    void block(int id, String name, boolean on) {
        Blocked.set(Prefs.sp(this), id, name, on);
        Blocked.push(this, Prefs.sp(this));
        blockedChanged();
    }
    void blockedChanged() {
        main.post(() -> {
            for (int id : Blocked.all(Prefs.sp(this)).keySet()) {
                if (rxOrigin == id) endRx(false);
                if (talkTarget == id) setTarget(0, "Everyone");
                friends.remove(id);
                helpKnown.remove(id);
                getSystemService(NotificationManager.class).cancel("help" + id, 10);
                group.forget(id);
            }
            updateStatus();
            publish();
            notifyMap();
        });
    }

    private Friend friend(int id, String name, int color, int sport) {
        Friend f = friends.computeIfAbsent(id, k -> new Friend());
        f.id = id;
        f.name = name;
        f.colorIdx = color;
        f.sport = sport;
        f.time = System.currentTimeMillis();
        return f;
    }

    private void updateStatus() {
        if (peers.isEmpty()) return;
        int g = Math.max(groupSize(), peers.size());
        status = g == 1 ? "Linked with " + peers.get(0).name : g + " friends on the line";
    }

    /**
     * Looking for new friends uses the same radio as the voice, for half a second at a time, and that is heard. So while
     * anybody talks the search waits.
     */
    private volatile boolean voiceOn;

    private final Runnable voiceOver = this::voiceEnded;

    private void voiceEnded() {
        voiceOn = false;
        hurry(false);
        if (running && (!peers.isEmpty() || standby)) later(glance, 20_000);
    }

    /** Quick while somebody talks, calm when it is quiet and the signal is good. See LinkPace. */
    private void hurry(boolean on) { for (Peer p : peers) p.rhythm.set(p.pace, on, peers.size() <= 3, p.far.level() == LongRange.EXTREME); }

    private void openPace(Peer p) {
        if (!p.iInitiated || p.sock == null) return;
        try { p.pace = p.sock.getRemoteDevice().connectGatt(this, false, new android.bluetooth.BluetoothGattCallback() {
                @Override public void onReadRemoteRssi(android.bluetooth.BluetoothGatt g, int rssi, int status) {
                    if (status != android.bluetooth.BluetoothGatt.GATT_SUCCESS) return;
                    main.post(() -> {
                        if (p.pace != g) return;
                        p.far.signal(g, rssi, LongRange.supported(adapter), group.allCanSmall());
                        extremes();
                        if (p.far.slipping()) later(measureAgain, slips++ < 30 ? 2_000 : 15_000); else slips = 0;
                        p.rhythm.signal(rssi);
                        p.rhythm.set(g, voiceOn, peers.size() <= 3, p.far.level() == LongRange.EXTREME);
                    });
                }
                @Override public void onPhyUpdate(android.bluetooth.BluetoothGatt g, int tx, int rx, int status) { main.post(() -> { p.far.changed(tx, status); extremes(); }); }
            }, BluetoothDevice.TRANSPORT_LE); }
        catch (RuntimeException ignored) { }
    }

    /** Tells the group when a link of mine starts or stops needing the smaller voice. */
    private void extremes() { boolean any = false; for (Peer p : peers) any |= p.far.level() == LongRange.EXTREME; group.extreme(any); if (anyLong() != wasLong) { wasLong = !wasLong; if (wasLong) group.again(); } }
    private boolean wasLong;
    /** A link is weak enough for long range: time to have another way ready. */
    boolean anyLong() { for (Peer p : peers) if (p.far.level() != LongRange.NORMAL) return true; return false; }

    private long measuredAt;
    private int slips;                                       // readings in a row with a weak link
    private final Runnable measureAgain = () -> { measuredAt = 0; measure(); };
    /** Every link I measure is comfortably strong. */
    boolean strong() { for (Peer p : peers) if (!p.far.strong()) return false; return true; }

    /** A call to or from this friend has been stuck for half a second. Any thread. */
    private void stuck(Peer p) {
        main.post(() -> {
            if (!running || !peers.contains(p)) return;
            p.far.stuck(p.pace, LongRange.supported(adapter), group.allCanSmall());
            extremes();
            group.stuck(p.id);
        });
    }

    /** How strong are the links I made? Asked when something arrived anyway, so it never wakes the watch. Main thread. */
    void measure() {
        long now = SystemClock.elapsedRealtime();
        if (measuredAt != 0 && now - measuredAt < 15_000) return;
        measuredAt = now;
        for (Peer p : peers) { android.bluetooth.BluetoothGatt g = p.pace; if (g != null) try { g.readRemoteRssi(); } catch (RuntimeException ignored) { } }
    }

    private static void closePace(Peer p) {
        android.bluetooth.BluetoothGatt g = p.pace;
        p.pace = null;
        if (g != null) try { g.close(); } catch (RuntimeException ignored) { }
    }

    private void voiceRadio(boolean on) {
        voiceOn = voiceOn || on;
        main.post(() -> {
            if (!running) return;
            if (on) {
                hurry(true);
                stopScan();
                cancel(glance);
                cancel(scanPause);
                later(voiceOver, 130_000);                    // in case the end of the call never arrives
            } else later(voiceOver, 3000);
        });
    }

    private void onLinkLost(Peer p) {
        p.box.close();
        closePace(p);
        if (!peers.remove(p)) return;
        main.post(this::extremes);
        closeQuietly(p.sock);
        if (!linkedTo(p.id)) {
            Friend f = friends.get(p.id);
            if (f != null) f.direct = false;
            if (running && !p.quiet && !Blocked.has(Prefs.sp(this), p.id)) { if (!group.helper(p.id)) lostAt = SystemClock.elapsedRealtime(); group.lost(p.id); }
        }
        if (!running) return;
        if (peers.isEmpty()) {
            linkedAt = SystemClock.elapsedRealtime();
            if (!p.quiet) buzz(120);
            refreshDiscovery();
            if (!p.quiet) { status = "Lost the group, searching"; publish(); }
        } else {
            refreshDiscovery();
            updateStatus();
            publish();
        }
        notifyMap();
    }

    private void dropAll() {
        stopTalk();
        for (Peer p : peers) { p.quiet = true; p.box.flush(300); p.box.close(); closePace(p); closeQuietly(p.sock); }
        peers.clear();
        for (Friend f : friends.values()) f.direct = false;
        stopScan();
        stopAdv();
        closeServer();
    }

    private void closeServer() {
        BluetoothServerSocket ss = server;
        server = null;
        if (ss != null) try { ss.close(); } catch (IOException ignored) { }
    }

    private static void closeQuietly(BluetoothSocket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    // ================================================================ mesh

    /** @return true the first time this packet is seen. */
    private boolean markSeen(int origin, int s) {
        long key = ((long) origin << 16) | (s & 0xFFFF);
        synchronized (seen) { return seen.put(key, Boolean.TRUE) == null; }
    }

    /** Sends a new packet of our own into the mesh. */
    private void originate(int type, byte[] body, int len) { originate(type, body, len, 0); }

    private void originate(int type, byte[] body, int len, int target) {
        int s;
        synchronized (seen) { s = seq = (seq + 1) & 0xFFFF; }
        markSeen(myId, s);
        byte[] payload = new byte[MESH_HDR + len];
        ByteBuffer.wrap(payload).putInt(myId).putShort((short) s).put((byte) TTL).putInt(target);
        if (len > 0) System.arraycopy(body, 0, payload, MESH_HDR, len);
        if (type == T_START) voiceRadio(true); else if (type == T_END) voiceRadio(false);
        byte[] f = pack(type, payload, MESH_HDR);
        boolean mine = type == T_AUDIO || type == T_NOTE && VoicePack.isVoice(body, 0, len);
        sendAll(f, null, mine);
        if (type == T_START) group.catchUp.begin(target, SystemClock.elapsedRealtime());
        else if (mine) group.catchUp.add(s, type == T_NOTE, body, len);
        else if (type == T_END) { group.catchUp.end(SystemClock.elapsedRealtime()); group.catchSoon(); }
        if (type <= T_END || type == T_NOTE && VoicePack.isVoice(body, 0, len)) bridge.mesh(type, myId, s, target, body, 0, len);
        if (goesFar(type, body, 0, len)) group.say(unframe(f));
    }

    /** What the internet passes on at once: calls and help calls. Notes have their own way there. */
    private static boolean goesFar(int kind, byte[] b, int off, int len) {
        return kind >= T_START && kind <= T_END || kind == T_HELP || kind == T_NOTE && VoicePack.isVoice(b, off, len);
    }

    // ================================================================ help and low battery

    static final int HELP_ON = 1, HELP_OFF = 0, HELP_SEEN = 2;
    private static final long HELP_EVERY_MS = 10_000;
    volatile boolean helping;                                 // I asked for help
    final Set<String> helpSeen = Collections.synchronizedSet(new java.util.LinkedHashSet<>());
    private final Map<Integer, Long> helpKnown = new ConcurrentHashMap<>();      // who is asking, and when last heard
    private int helpZello;                                    // 0 nothing sent, 1 without a position, 2 with one
    private int battSent = 100;

    /** Calls the whole group, over and over with a fresh position, until it is cancelled. Main thread. */
    void help(boolean on) {
        main.removeCallbacks(helpTick);
        if (on) {
            helping = true;
            helpLock.acquire(4 * 3600_000L);                  // the one thing that must never doze: keep calling until cancelled
            helpSeen.clear();
            helpZello = 0;
            buzz(500);
            helpTick.run();
            group.again();
        } else if (helping) {
            helping = false;
            if (helpLock.isHeld()) helpLock.release();
            sendHelp(HELP_OFF, 0);
            main.postDelayed(group::again, 2_000);                  // after the all-clear has gone out
        }
    }

    private final Runnable helpTick = new Runnable() {
        @Override public void run() {
            if (!helping) return;
            live(HELP_EVERY_MS * 3);
            sendHelp(HELP_ON, 0);
            Location l = myFix();
            if (bridge.online() && (helpZello < 1 || helpZello < 2 && l != null)) {
                helpZello = l != null ? 2 : 1;                        // once more with the position when GPS has it
                bridge.sendText("HELP: " + Prefs.myName(RadioService.this) + " needs help"
                        + (l == null ? ". Position to follow" : String.format(java.util.Locale.US, " here: https://maps.google.com/?q=%.5f,%.5f", l.getLatitude(), l.getLongitude())));
            }
            main.postDelayed(this, HELP_EVERY_MS);
        }
    };

    private void sendHelp(int what, int target) {
        byte[] b = helpBody(what);
        try { io.execute(() -> originate(T_HELP, b, b.length, target)); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    private byte[] helpBody(int what) {
        Location l = myFix();
        byte[] n = nameBytes();
        return ByteBuffer.allocate(10 + n.length).put((byte) what).putFloat(l == null ? Float.NaN : (float) l.getLatitude())
                .putFloat(l == null ? Float.NaN : (float) l.getLongitude()).put((byte) Prefs.myColorIdx(this)).put(n).array();
    }

    private void onHelp(int origin, int target, byte[] buf, int off, int len) {
        ByteBuffer b = ByteBuffer.wrap(buf, off, len);
        int what = b.get();
        float la = b.getFloat(), lo = b.getFloat();
        int color = b.get() & 0xFF;
        String name = new String(buf, off + 10, len - 10, StandardCharsets.UTF_8).trim();
        if (what == HELP_SEEN) {
            if (target == myId && helping && helpSeen.add(name)) buzz(300);
            return;
        }
        Friend old = friends.get(origin);
        Friend f = friend(origin, name.isEmpty() ? "Friend" : name, color, old == null ? 0 : old.sport);
        if (!Float.isNaN(la)) { f.lat = la; f.lon = lo; f.posTime = f.time; }
        notifyMap();
        if (what == HELP_OFF) {
            if (helpKnown.remove(origin) != null) main.post(() -> {
                getSystemService(NotificationManager.class).cancel("help" + origin, 10);      // only theirs: somebody else may still need help
                alert(11, f.name + " is OK", "Help call cancelled", false, null);
                HelpActivity.cancelled(origin);
            });
            return;
        }
        Long last = helpKnown.put(origin, SystemClock.elapsedRealtime());
        if (last != null && SystemClock.elapsedRealtime() - last < 120_000) return;      // already alarmed; later packets only move the arrow
        main.post(() -> {
            if (vibrator != null) vibrator.vibrate(VibrationEffect.createWaveform(new long[]{0, 700, 200, 700, 200, 700, 500, 200, 150, 200, 150, 200, 500, 700, 200, 700, 200, 700}, -1),
                    new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build());
            live(60_000);                                    // so the alarm can say how far away they are
            raiseVolume();
            beep(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 4000);
            main.postDelayed(restoreVolume, 4500);
            Intent i = new Intent(this, HelpActivity.class).putExtra(HelpActivity.EXTRA_ID, origin).putExtra(HelpActivity.EXTRA_NAME, f.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            alert(10, origin, f.name + " NEEDS HELP", "Tap to find them", true, i);
            try { startActivity(i); } catch (RuntimeException ignored) { }      // allowed when the app is on screen; else the alert does it
        });
    }

    /** Tells the person asking that I have seen it. */
    void helpSeen(int origin) { sendHelp(HELP_SEEN, origin); }

    private void alert(int id, String title, String text, boolean urgent, Intent open) { alert(id, 0, title, text, urgent, open); }

    /** who: each caller for help keeps an alert of their own. 0 is nobody in particular. */
    private void alert(int id, int who, String title, String text, boolean urgent, Intent open) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        String ch = urgent ? "help" : "group";
        nm.createNotificationChannel(new NotificationChannel(ch, urgent ? "Help calls" : "Group alerts",
                urgent ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(this, who != 0 ? who : id, open != null ? open : new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder n = new Notification.Builder(this, ch).setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(title)
                .setContentText(text).setContentIntent(pi).setAutoCancel(true);
        if (urgent) n.setCategory(Notification.CATEGORY_ALARM).setFullScreenIntent(pi, true);
        if (who != 0) nm.notify("help" + who, id, n.build()); else nm.notify(id, n.build());
    }

    private int usedFrom = -1, percent;
    private long usedSince;

    /** "9% in 1 h 40 min, about 5% an hour", for the whole watch since the radio came on or it left the charger. */
    String batteryUse() {
        long min = (SystemClock.elapsedRealtime() - usedSince) / 60_000;
        int used = usedFrom - percent;
        if (usedFrom < 0) return "Charging";
        if (min < 30 || used < 1) return "Measuring. Look again after half an hour off the charger";
        return used + "% in " + (min >= 60 ? min / 60 + " h " : "") + min % 60 + " min, about " + Math.round(used * 60f / min) + "% an hour";
    }

    private final android.content.BroadcastReceiver battery = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            int max = i.getIntExtra("scale", 100), pct = i.getIntExtra("level", 100) * 100 / Math.max(1, max);
            boolean charging = i.getIntExtra("plugged", 0) != 0;
            Prefs.low = !charging && (pct <= 30 || Prefs.low && pct <= 35);        // the last third lasts longer: maximum saving by itself
            if (charging) usedFrom = -1; else if (usedFrom < 0) { usedFrom = pct; usedSince = SystemClock.elapsedRealtime(); }
            percent = pct;
            if (charging || pct > 25) { battSent = 100; return; }
            int step = pct <= 5 ? 5 : pct <= 15 ? 15 : 100;
            if (step < battSent && !peers.isEmpty()) {        // once at 15 %, once at 5 %
                battSent = step;
                try { io.execute(() -> originate(T_BATT, new byte[]{(byte) pct}, 1)); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
            }
        }
    };

    // ---------------------------------------------------------------- what the Zello bridge needs

    int id() { return myId; }

    boolean busy() { return tx || rxOrigin != 0; }

    void bridgeBeacon(boolean online) {
        if (peers.isEmpty()) return;
        try { io.execute(() -> originate(T_BRIDGE, new byte[]{(byte) (online ? 1 : 0), 1}, 2)); }
        catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    void bridgeChanged() { if (running) publish(); }

    private final short[] injectPcm = new short[1024];

    /** Something from a Zello friend: pass it to the group and play it here, exactly as if a rider had sent it. */
    void inject(int type, int origin, byte[] body, int len, int target) {
        if (instance == null) return;
        int s;
        synchronized (seen) { s = seq = (seq + 1) & 0xFFFF; }
        markSeen(origin, s);
        byte[] payload = new byte[MESH_HDR + len];
        ByteBuffer.wrap(payload).putInt(origin).putShort((short) s).put((byte) TTL).putInt(target);
        System.arraycopy(body, 0, payload, MESH_HDR, len);
        if (target != myId) sendAll(pack(type, payload, MESH_HDR), null, type == T_AUDIO || type == T_NOTE);
        deliver(type, origin, s, target, 1, payload, payload.length, injectPcm);
    }

    /** One message to the Zello channel saying where I am. Waits up to 30 s for GPS. Main thread. */
    void shareWithZello(java.util.function.Consumer<Boolean> done) {
        live(35_000);
        final long until = SystemClock.uptimeMillis() + 30_000;
        main.post(new Runnable() {
            @Override public void run() {
                Location l = myFix();
                if (!bridge.locations()) done.accept(false);
                else if (l != null && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 20_000_000_000L) {
                    bridge.sendLocation(l);
                    done.accept(true);
                } else if (SystemClock.uptimeMillis() < until) main.postDelayed(this, 1000);
                else done.accept(false);
            }
        });
    }

    private void readLoop(Peer p) {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO); } catch (RuntimeException ignored) { }
        byte[] buf = new byte[1024];
        short[] pcm = new short[1024];
        try {
            DataInputStream in = new DataInputStream(new BufferedInputStream(p.sock.getInputStream(), 4096));
            while (true) {
                int type = in.read();
                if (type < 0) break;
                int len = in.readUnsignedShort();
                if (len > buf.length) break;
                in.readFully(buf, 0, len);
                Seal g = seal;
                if (((type & Seal.FLAG) != 0) != (g != null)) { hangUp(p); break; }      // other group, or no code
                int kind = type & ~Seal.FLAG;
                if (kind == T_HELLO) {
                    byte[] h = g == null ? buf : g.open(kind, buf, len, 0);
                    if (h == null) { hangUp(p); break; }                                       // wrong code: hang up
                    if (g != null && h.length >= 4 && !fresh.ok(ByteBuffer.wrap(h).getInt(), true, Seal.number(buf, 0))) { p.quiet = true; closeQuietly(p.sock); break; }      // a recording of a friend
                    p.greeted = true;
                    onHello(p, h, g == null ? len : h.length);
                } else if (kind >= T_START && kind <= T_TEST && len >= MESH_HDR) onMesh(p, type, buf, len, pcm);
            }
        } catch (IOException | RuntimeException ignored) {      // whatever a stranger sends ends that link, never the app
        } finally {
            main.post(() -> onLinkLost(p));
        }
    }

    private void onMesh(Peer from, int type, byte[] buf, int len, short[] pcm) {
        ByteBuffer b = ByteBuffer.wrap(buf, 0, len);
        int origin = b.getInt();
        int s = b.getShort() & 0xFFFF;
        int ttl = b.get() & 0xFF;
        int target = b.getInt();
        if (origin == myId || origin == 0) return;
        int kind = type & ~Seal.FLAG, plainLen = len;
        byte[] plain = buf;
        if (kind != type) {                                    // check it is really from the group before anything else
            synchronized (seen) { if (seen.containsKey(((long) origin << 16) | (s & 0xFFFF))) return; }
            Seal g = seal;
            plain = g == null ? null : g.open(kind, buf, len, MESH_HDR);
            if (plain == null) return;
            plainLen = plain.length;
            if (!fresh.ok(origin, kind <= T_END || kind == T_TEST || kind == T_NOTE && VoicePack.isVoice(plain, MESH_HDR, plainLen - MESH_HDR), Seal.number(buf, MESH_HDR))) return;      // a recording
        }
        if (!markSeen(origin, s)) return;
        if (kind == T_START) voiceRadio(true); else if (kind == T_END) voiceRadio(false);
        int hops = Math.max(1, TTL - ttl + 1);
        boolean no = Blocked.has(Prefs.sp(this), origin);      // still passed on for the others, but not for me
        if (from != null && origin > 0 && !no) group.heard(origin, hops == 1);
        if (kind == T_NOTE && from != null && kind != type && plainLen > MESH_HDR + 1 && plain[MESH_HDR + 1] != Note.HELLO && plain[MESH_HDR + 1] != Note.VOICE) group.carry(type, buf, len);          // one watch with internet serves everybody nearby

        if (from != null && kind != type && goesFar(kind, plain, MESH_HDR, plainLen - MESH_HDR)) {
            byte[] p = new byte[len + 1];
            p[0] = (byte) type;
            System.arraycopy(buf, 0, p, 1, len);
            group.say(p);
        }

        // pass it on first (so playback never delays the rest of the group)
        if (ttl > 1 && peers.size() > (from == null ? 0 : 1) && Prefs.get(this, Prefs.RELAY) == 1) {
            byte[] f = frame(type, buf, len);
            f[3 + 6] = (byte) (ttl - 1);
            sendAll(f, from, kind == T_AUDIO || kind == T_NOTE && VoicePack.isVoice(plain, MESH_HDR, plainLen - MESH_HDR));
        }

        if (!no) deliver(kind, origin, s, target, hops, plain, plainLen, pcm);
    }

    /** A packet seen for the first time, whether from Bluetooth or from Zello. */
    private void deliver(int type, int origin, int s, int target, int hops, byte[] buf, int len, short[] pcm) {
        int bodyOff = MESH_HDR, bodyLen = len - MESH_HDR;
        if (type <= T_END || type == T_NOTE && VoicePack.isVoice(buf, bodyOff, bodyLen)) bridge.mesh(type, origin, s, target, buf, bodyOff, bodyLen);
        boolean forMe = target == 0 || target == myId;   // private calls for others: relay only, never play
        switch (type) {
            case T_START: {
                if (bodyLen < 2) return;
                int color = buf[bodyOff] & 0xFF, sport = buf[bodyOff + 1] & 0xFF;
                String name = new String(buf, bodyOff + 2, bodyLen - 2, StandardCharsets.UTF_8).trim();
                if (name.isEmpty()) name = Prefs.contactName(this, origin);
                Prefs.saveContact(this, origin, name, color, sport);
                friend(origin, name, color, sport).hops = hops;
                if (!forMe) break;
                boolean mine;
                synchronized (rxGate) {
                    mine = rxOrigin == 0 && !tx;
                    if (mine) rxOrigin = origin;
                }
                if (mine) beginRx(origin, name, color, sport, s, target != 0);
                break;
            }
            case T_AUDIO:
                onVoice(origin, s, forMe, buf, bodyOff, bodyLen, false);
                break;
            case T_END:
                if (forMe && rxOrigin == origin) endRx(true);
                break;
            case T_HELP:
                if (bodyLen >= 10) onHelp(origin, target, buf, bodyOff, bodyLen);
                break;
            case T_TEST:                                       // a test broadcast is next: make room for it
                if (rxOrigin != 0 && rxOrigin != origin) endRx(false);
                if (tx) stopTalk();
                testFrom = origin;
                break;
            case T_REPORT: {
                if (VoicePack.isVoice(buf, bodyOff, bodyLen)) { onVoice(origin, s, forMe, buf, bodyOff, bodyLen, true); break; }
                if (CatchUp.is(buf, bodyOff, bodyLen)) {
                    if (forMe) { byte[] d = java.util.Arrays.copyOfRange(buf, bodyOff, len); main.post(() -> group.caught(origin, d)); }
                    break;
                }
                Note note = Note.fromBytes(buf, bodyOff, bodyLen);
                if (note != null) {
                    if (forMe) { boolean net = pcm == injectPcm;           // notes only ever come in this way from the internet
                        main.post(() -> group.note(origin, note, net)); }
                    break;
                }
                if (BuildConfig.DEV && target == myId && bodyLen > 0) report(origin, new String(buf, bodyOff, bodyLen, StandardCharsets.UTF_8));
                break;
            }
            case T_BATT: {
                if (bodyLen < 1) return;
                Friend f = friends.get(origin);
                if (f == null) return;
                f.batt = Math.min(100, buf[bodyOff] & 0xFF);
                main.post(() -> alert(11, f.name + "'s watch is at " + f.batt + "%", "They may drop off soon", false, null));
                buzz(120);
                break;
            }
            case T_BRIDGE:
                if (bodyLen > 0) bridge.heard(origin, buf[bodyOff] == 1);
                if (bodyLen > 0 && buf[bodyOff] == 1 && (bodyLen < 2 || buf[bodyOff + 1] != 1)) bridgeSeen = SystemClock.elapsedRealtime();
                break;
            case T_FIND:
                if (target == myId) { boolean glance = bodyLen > 0 && buf[bodyOff] == 2, brief = glance && bodyLen > 1; main.post(() -> onFind(origin, glance, brief)); }
                break;
            case T_POS: {
                if (bodyLen < 13) return;
                main.post(this::measure);
                ByteBuffer pb = ByteBuffer.wrap(buf, bodyOff, bodyLen);
                float lat = pb.getFloat(), lon = pb.getFloat();
                int alt = pb.getShort();
                float kmh = pb.get() & 0xFF;
                int color = pb.get() & 0xFF, sport = pb.get() & 0xFF;
                String name = new String(buf, bodyOff + 13, bodyLen - 13, StandardCharsets.UTF_8).trim();
                if (name.isEmpty()) name = Prefs.contactName(this, origin);
                Friend f = friend(origin, name, color, sport);
                f.hops = hops;
                f.lat = lat;
                f.lon = lon;
                f.kmh = kmh;
                f.posTime = f.time;
                group.place(origin, name, lat, lon, alt, Math.round(kmh));
                notifyMap();
                main.post(() -> { if (!peers.isEmpty()) { updateStatus(); publish(); } });
                break;
            }
            default:
                break;
        }
    }

    // ================================================================ receive

    private void beginRx(int origin, String name, int color, int sport, int s, boolean priv) {
        rxLock.acquire(150_000);
        aloud.stop();
        replay.begin(name);
        group.catchUp.stop();
        ear.begin();
        rxLastSeq = s;
        lastRxAt = SystemClock.uptimeMillis();
        callAt = lastRxAt;
        long buzzMs = Vibes.play(vibrator, Prefs.vibeFor(this, origin), name);   // who's calling, by feel
        int lvl = Prefs.get(this, Prefs.VOICE);
        speaker.begin(listen = new Listen(lvl), lastRxAt + Math.min(buzzMs, MAX_VOICE_DELAY), Prefs.get(this, Prefs.SPEAKER) == 1, () -> main.post(this::heard));
        main.removeCallbacks(restoreVolume);
        if (lvl > 0) raiseVolume();
        rxName = name;
        rxId = origin;
        rxColor = color;
        rxSport = sport;
        rxPrivate = priv;
        rx = true;
        publish();
        main.postDelayed(rxWatchdog, 1000);
    }

    /** If the talker drops out of range mid-message (no END arrives), stop after 3 s of silence. */
    private final Runnable rxWatchdog = new Runnable() {
        @Override public void run() {
            if (!rx) return;
            if (SystemClock.uptimeMillis() - lastRxAt > 500) for (Peer p : peers) if (p.id == rxId) stuck(p);
            if (SystemClock.uptimeMillis() - lastRxAt > RX_TIMEOUT_MS) { io.execute(() -> endRx(false)); return; }
            main.postDelayed(this, 1000);
        }
    };

    private void playAudio(byte[] buf, int off, int len, boolean note) {
        synchronized (ear) {
            int n = ear.unpack(buf, off, len, note);
            if (n > 0) { speaker.add(ear.pcm, n); replay.add(buf, off, len, note, n); }
        }
    }

    /** The last voices again. false: somebody is talking, or there is nothing yet. */
    boolean playAgain() {
        if (rx || tx || !replay.any()) return false;
        aloud.stop();
        rxLock.acquire(40_000);
        int lvl = Prefs.get(this, Prefs.VOICE);
        main.removeCallbacks(restoreVolume);
        if (lvl > 0) raiseVolume();
        speaker.hush();
        Listen l = new Listen(lvl);
        speaker.begin(listen = l, 0, Prefs.get(this, Prefs.SPEAKER) == 1, () -> main.post(() -> main.postDelayed(restoreVolume, 500)));
        replay.play(speaker, l);
        return true;
    }

    /** The oldest missed call not heard yet. @return false if somebody is talking or there is none */
    boolean playMissed() {
        CatchUp.Missed m = group.catchUp.next(SystemClock.elapsedRealtime());
        if (rx || tx || m == null) return false;
        aloud.stop();
        rxLock.acquire(m.seconds * 1000L + 10_000);
        int lvl = Prefs.get(this, Prefs.VOICE);
        main.removeCallbacks(restoreVolume);
        if (lvl > 0) raiseVolume();
        replay.stop();
        group.catchUp.playing(m);
        speaker.hush();
        Listen l = new Listen(lvl);
        speaker.begin(listen = l, 0, Prefs.get(this, Prefs.SPEAKER) == 1, () -> main.post(() -> main.postDelayed(restoreVolume, 500)));
        m.sound.play(speaker, l, () -> { group.catchUp.played(m, SystemClock.elapsedRealtime()); publish(); });
        getSystemService(NotificationManager.class).cancel(15);
        return true;
    }

    /** A call I missed has arrived. */
    void tellMissed(String title, String text) { alert(15, title, text, false, new Intent(this, MessagesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }

    private PowerManager.WakeLock fetch;
    /** Pieces of a missed call are coming or going: stay awake until a moment after the last one. */
    void busyFetching() {
        if (fetch == null) { fetch = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:catchup"); fetch.setReferenceCounted(false); }
        fetch.acquire(3_000);
    }

    boolean quietNow() { return !tx && rxOrigin == 0; }

    /** One private packet to a friend, not kept for the internet. */
    void sendBody(int to, byte[] b) { try { io.execute(() -> originate(T_NOTE, b, b.length, to)); } catch (java.util.concurrent.RejectedExecutionException ignored) { } }

    /** A piece of somebody's voice, in either format. */
    private void onVoice(int origin, int s, boolean forMe, byte[] buf, int off, int len, boolean note) {
        if (!forMe || rxOrigin != origin) return;
        if ((short) (s - rxLastSeq) <= 0) return;           // late copy via a slower path: skip
        rxLastSeq = s;
        group.catchUp.heardLive(origin, s);
        if (note) { group.speaksOpus(origin); Listen l = listen; if (l != null) l.clean = true; }
        lastRxAt = SystemClock.uptimeMillis();
        playAudio(buf, off, len, note);
    }

    private volatile boolean toneDue;

    /** The last word has been heard. */
    private void heard() {
        if (rx) return;                                       // somebody else is already talking
        Jitter j = speaker.jitter;
        lastCall = (lastRxAt - callAt) / 1000 + " s, " + (j.gaps == 0 ? "no gaps" : j.gaps + (j.gaps == 1 ? " gap" : " gaps") + ", longest " + j.worstMs + " ms");
        if (testFrom != 0 && testFrom == rxId) {              // tell the tester how it sounded here
            final int to = testFrom;
            testFrom = 0;
            Friend f = friends.get(to);
            byte[] b = (lastCall + (f != null && f.hops > 1 ? ", through " + (f.hops - 1) + (f.hops == 2 ? " friend" : " friends") : "")).getBytes(StandardCharsets.UTF_8);
            try { io.execute(() -> originate(T_REPORT, b, b.length, to)); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
        }
        if (toneDue) endTone();
        toneDue = false;
        main.removeCallbacks(restoreVolume);
        main.postDelayed(restoreVolume, 500);
        rxLock.acquire(1000);
    }

    private void endRx(boolean normal) {
        int from;
        synchronized (rxGate) {
            if (rxOrigin == 0) return;
            from = rxOrigin;
            rxOrigin = 0;
        }
        if (rxPrivate && Prefs.get(this, Prefs.AUTO_REPLY) == 1) {   // next press answers them privately
            replyTo = from;
            replyName = rxName;
            replyUntil = SystemClock.uptimeMillis() + REPLY_WINDOW_MS;
            main.postDelayed(this::publish, REPLY_WINDOW_MS + 50);
        }
        toneDue = normal;
        rx = false;
        speaker.end();
        main.removeCallbacks(rxWatchdog);
        rxLock.acquire(speaker.jitter.queuedMs() + 3000);       // long enough for the last words, the beep and the volume
        publish();
    }

    /** Calls play at full watch volume, whatever it was set to, and it goes back afterwards. */
    private int channelOut() { return Prefs.get(this, Prefs.SPEAKER) == 1 ? AudioManager.STREAM_ALARM : AudioManager.STREAM_MUSIC; }

    private int savedStream;

    private void raiseVolume() {
        try {
            AudioManager am = getSystemService(AudioManager.class);
            int st = channelOut(), max = am.getStreamMaxVolume(st), now = am.getStreamVolume(st);
            if (now >= max) return;
            if (savedVolume < 0) { savedVolume = now; savedStream = st; }
            am.setStreamVolume(st, max, 0);
        } catch (RuntimeException ignored) { }
    }

    private final Runnable restoreVolume = () -> {
        if (savedVolume < 0) return;
        try { getSystemService(AudioManager.class).setStreamVolume(savedStream, savedVolume, 0); }
        catch (RuntimeException ignored) { }
        savedVolume = -1;
    };

    /** The tone player holds an audio channel open, so it exists only from the first beep to a minute after the last. */
    private synchronized void beep(int kind, int ms) {
        try {
            if (tone == null) tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
            tone.startTone(kind, ms);
        } catch (RuntimeException ignored) { }
        main.removeCallbacks(hush);
        main.postDelayed(hush, 60_000);
    }

    private final Runnable hush = this::freeTone;

    private synchronized void freeTone() {
        if (tone != null) tone.release();
        tone = null;
    }

    private void endTone() {
        switch (Prefs.get(this, Prefs.END_TONE)) {
            case 1: beep(ToneGenerator.TONE_PROP_BEEP, 90); break;
            case 2: beep(ToneGenerator.TONE_PROP_BEEP2, 200); break;
            case 3: beep(ToneGenerator.TONE_PROP_ACK, 200); break;
            default: break;
        }
    }

    // ================================================================ transmit

    public boolean isLinked() { return !peers.isEmpty() || bridge.online() || group.canTalkFar() || later(); }
    /** Nobody would hear me now, but friends who were here get it when they are back. */
    private boolean later() { return running && peers.isEmpty() && group.catchUp.canLeave(SystemClock.elapsedRealtime()); }

    public boolean isTalking() { return tx; }

    /** Who the next press talks to: 0 = everyone on the channel. */
    public void setTarget(int id, String name) {
        talkTarget = id;
        talkTargetName = id == 0 ? "Everyone" : name;
        replyUntil = 0;
        publish();
    }

    public int getTarget() { return talkTarget; }

    private boolean replying() { return talkTarget == 0 && replyUntil > SystemClock.uptimeMillis(); }

    /** @return false if nobody is linked, someone else is talking, or no mic permission. */
    public boolean startTalk() {
        if (!isLinked()) return false;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        synchronized (rxGate) {
            if (rxOrigin != 0 || tx) return false;
            tx = true;
            talkNo++;
        }
        testing = false;
        replay.stop();
        group.catchUp.stop();
        aloud.stop();
        speaker.hush();
        if (peers.isEmpty()) main.post(this::look);
        txTarget = talkTarget != 0 ? talkTarget : replying() ? replyTo : 0;
        replyUntil = 0;
        long max = Prefs.maxTalkMs(this);
        txStartAt = SystemClock.uptimeMillis();
        txEndsAt = max == 0 ? Long.MAX_VALUE : txStartAt + max;
        publish();
        new Thread(this::txLoop, "tx").start();
        return true;
    }

    public void stopTalk() {
        if (!tx) return;
        tx = false;
        publish();
    }

    private NoiseCut noiseCut;                 // kept between presses: it remembers what the wind sounds like
    private int noiseCutLevel;

    /** The watch's own echo, noise and gain filters: all off. Two noise filters in a row chop up quiet voices, and only one side talks at a time. */
    private static void platformFilters(int session, boolean noise) {
        try {
            if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) enable(android.media.audiofx.AcousticEchoCanceler.create(session), false);
            if (android.media.audiofx.NoiseSuppressor.isAvailable()) enable(android.media.audiofx.NoiseSuppressor.create(session), noise);
            if (android.media.audiofx.AutomaticGainControl.isAvailable()) enable(android.media.audiofx.AutomaticGainControl.create(session), false);
        } catch (RuntimeException ignored) { }
    }

    private static void enable(android.media.audiofx.AudioEffect e, boolean on) { if (e != null) e.setEnabled(on); }

    // ---------------------------------------------------------------- test broadcast (developer's version only)

    private volatile int testFrom;                          // whose test I am hearing
    private final Map<Integer, String> reports = new java.util.concurrent.ConcurrentHashMap<>();
    volatile String testResult = "";

    /** Ten rising notes to everybody, whoever is talking and whoever I last called. Their watches answer with how it arrived. */
    boolean testBroadcast() {
        if (!BuildConfig.DEV || !isLinked()) return false;
        if (rxOrigin != 0) endRx(false);
        synchronized (rxGate) {
            if (tx) return false;
            tx = true;
        }
        testing = false;
        speaker.hush();
        reports.clear();
        testResult = "Sending";
        txTarget = 0;
        txStartAt = SystemClock.uptimeMillis();
        txEndsAt = txStartAt + 60_000;
        publish();
        new Thread(this::testLoop, "test").start();
        return true;
    }

    private void testLoop() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        droppedBefore = dropped();
        java.util.List<Friend> asked = new java.util.ArrayList<>();
        long recent = System.currentTimeMillis() - HEARD_MS;
        for (Friend f : friends.values()) if (f.id > 0 && (f.direct || f.time > recent)) asked.add(f);
        byte[] name = nameBytes(), start = ByteBuffer.allocate(2 + name.length).put((byte) Prefs.myColorIdx(this)).put((byte) Prefs.mySport(this)).put(name).array();
        originate(T_TEST, null, 0, 0);
        originate(T_START, start, start.length, 0);
        short[] pcm = new short[FRAME * 2];
        byte[] enc = new byte[Adpcm.HEADER + FRAME];
        Adpcm e = new Adpcm();
        double ph = 0;
        long t0 = SystemClock.uptimeMillis();
        for (int k = 0; k < 250 && tx; k++) {                  // 10 s, at the speed of real talk, never silent: any gap is heard
            double hz = 500 * Math.pow(2, (k / 25) / 6.0);
            for (int i = 0; i < pcm.length; i++) {
                ph += 2 * Math.PI * hz / RATE;
                double v = Math.sin(ph) + 0.4 * Math.sin(2 * ph), t = (k * pcm.length + i) / (double) RATE;
                pcm[i] = (short) (4500 * v * (0.7 + 0.3 * Math.sin(2 * Math.PI * 4 * t)));
            }
            originate(T_AUDIO, enc, e.encodeFrame(pcm, pcm.length, enc), 0);
            long wait = t0 + (k + 1) * 40L - SystemClock.uptimeMillis();
            if (wait > 0) SystemClock.sleep(wait);
        }
        originate(T_END, null, 0, 0);
        int lost = dropped() - droppedBefore;
        lastSent = "Test, " + (lost <= 0 ? "nothing lost" : lost * 40 + " ms lost");
        tx = false;
        publish();
        main.postDelayed(() -> {
            StringBuilder b = new StringBuilder();
            for (Friend f : asked) b.append(b.length() == 0 ? "" : "\n").append(f.name).append(": ").append(reports.containsKey(f.id) ? reports.get(f.id) : "no answer, may need 4.3");
            testResult = (b.length() == 0 ? "Nobody to ask" : b.toString()) + "\nLeft this watch: " + (lost <= 0 ? "all of it" : "all but " + lost * 40 + " ms");
            alert(12, "Test broadcast", testResult, false, null);
            buzz(120);
        }, 6000);
    }

    private void report(int from, String text) { reports.put(from, text); }

    // ---------------------------------------------------------------- hear myself

    private volatile boolean testing;
    private final java.util.ArrayList<byte[]> tape = new java.util.ArrayList<>();
    private boolean tapeNote;

    /** Records four seconds and plays them back exactly as a friend would hear them, without using Bluetooth. */
    boolean testVoice() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        synchronized (rxGate) {
            if (rxOrigin != 0 || tx) return false;
            tx = true;
            talkNo++;
        }
        testing = true;
        replay.stop();
        group.catchUp.stop();
        aloud.stop();
        speaker.hush();
        tape.clear();
        txStartAt = SystemClock.uptimeMillis();
        txEndsAt = txStartAt + 4000;
        buzz(60);
        new Thread(this::txLoop, "tx").start();
        return true;
    }

    private volatile Listen listen;                         // the call being heard

    private void playTape() {
        testing = false;
        rxLock.acquire(15_000);
        int lvl = Prefs.get(this, Prefs.VOICE);
        main.post(() -> { main.removeCallbacks(restoreVolume); if (lvl > 0) raiseVolume(); });
        speaker.begin(listen = new Listen(lvl), 0, Prefs.get(this, Prefs.SPEAKER) == 1, () -> main.post(() -> main.postDelayed(restoreVolume, 500)));
        listen.clean = tapeNote;
        VoicePack.In d = new VoicePack.In();
        for (byte[] b : tape) { int n = d.unpack(b, 0, b.length, tapeNote); if (n > 0) speaker.add(d.pcm, n); }
        d.close();
        speaker.end();
        tape.clear();
    }

    /** Out to the group, or onto the tape. */
    private void say(int type, byte[] body, int len) {
        if (!testing) originate(type, body, len, txTarget);
        else if (type == T_AUDIO || type == T_NOTE) { tapeNote = type == T_NOTE; tape.add(java.util.Arrays.copyOf(body, len)); }
    }

    /** Voice that never left because a link was too slow, over the last call. For Advanced. */
    private int droppedBefore;

    private int dropped() { int n = 0; for (Peer p : peers) n += p.box.dropped; return n; }

    private volatile int talkNo;                            // which press this is
    private volatile long bridgeSeen = -60_000;             // when a Zello bridge last spoke up

    /** Is a bridge from before 4.15 about? It passes only the old voice format on to Zello. Newer ones translate. */
    boolean oldBridge() { return SystemClock.elapsedRealtime() - bridgeSeen < 50_000; }

    private void txLoop() {
        if (!VoiceLib.OK || Prefs.get(this, Prefs.AI_SLOW) == 1 || !txNatural()) txPlain();
    }

    /**
     * The new way: 48 kHz from the microphone, RNNoise, then Opus if everybody can hear it.
     * @return false if the microphone won't do this, before anything was sent
     */
    private boolean txNatural() {
        final int no = talkNo;
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        int min = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return false;
        droppedBefore = dropped();
        boolean timedOut = false, started = false;
        AudioRecord rec = null;
        MicChain chain = null;
        Cleaner deep = null;
        VoicePack.Out pack = null;
        try {
            if (Prefs.get(this, Prefs.TALK_TONE) == 1) {
                beep(ToneGenerator.TONE_PROP_BEEP, 60);
                SystemClock.sleep(90);
            }
            // Not VOICE_COMMUNICATION: that adds the maker's own noise gate, which cuts holes in quiet speech before we ever hear it
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 48_000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 48_000 * 2));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) return false;
            platformFilters(rec.getAudioSessionId(), false);
            rec.startRecording();
            if (rec.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) return false;
            chain = new MicChain(Prefs.get(this, Prefs.NOISE), Prefs.get(this, Prefs.WIND) == 1, Prefs.MIC_X[Prefs.get(this, Prefs.MIC)], deep = Cleaner.get());
            pack = new VoicePack.Out(testing || group.everyoneHasOpus(txTarget));
            byte[] name = nameBytes(), start = ByteBuffer.allocate(2 + name.length).put((byte) Prefs.myColorIdx(this)).put((byte) Prefs.mySport(this)).put(name).array();
            say(T_START, start, start.length);
            started = true;
            short[] in = new short[MicChain.IN];
            int tail = 6;                                    // 60 ms more after letting go: the last sound is still on its way through
            while (no == talkNo && (tx || tail-- > 0)) {
                if (SystemClock.uptimeMillis() > txEndsAt) { timedOut = true; break; }
                int got = 0;
                while (got < in.length) {
                    int n = rec.read(in, got, in.length - got);
                    if (n <= 0) break;
                    got += n;
                }
                if (got < in.length) break;
                if (!chain.add(in)) continue;
                pack.small(!testing && group.smallVoice());
                int n = pack.pack(chain.out);
                if (n > 0) say(pack.type, pack.packet, n);
            }
            if (chain.tooSlow) Prefs.put(this, Prefs.AI_SLOW, 1);
        } catch (RuntimeException ignored) {
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (RuntimeException ignored) { }
                rec.release();
            }
            if (chain != null) chain.close();
            if (deep != null) deep.flush();
            if (pack != null) pack.close();
            if (started) endTalk(no, timedOut);
        }
        return started;
    }

    /** The press is over: tell everybody, then this watch's screen. */
    private void endTalk(int no, boolean timedOut) {
        if (no != talkNo) return;                            // already talking again
        say(T_END, null, 0);
        boolean test = testing;
        if (!test) {
            int lost = dropped() - droppedBefore;
            lastSent = (SystemClock.uptimeMillis() - txStartAt) / 1000 + " s, " + (lost <= 0 ? "nothing lost" : lost * 40 + " ms lost");
        }
        tx = false;
        publish();
        if (test) playTape();
        else if (timedOut) buzz(250);
    }

    /** The way of 4.4 and before, for a device that can't do the above. */
    private void txPlain() {
        final int no = talkNo;
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO); } catch (RuntimeException ignored) { }
        droppedBefore = dropped();
        boolean timedOut = false;
        int micGain = Prefs.MIC_X[Prefs.get(this, Prefs.MIC)];
        boolean wind = Prefs.get(this, Prefs.WIND) == 1;
        int rate = RATE;
        boolean halve = false;
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            rate = 16000;
            halve = true;
            min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        }
        AudioRecord rec = null;
        try {
            if (Prefs.get(this, Prefs.TALK_TONE) == 1) {
                beep(ToneGenerator.TONE_PROP_BEEP, 60);
                SystemClock.sleep(90);
            }
            // Not VOICE_COMMUNICATION: that adds the maker's own noise gate, which cuts holes in quiet speech before we ever hear it
            boolean ours = Prefs.get(this, Prefs.NOISE) > 0;
            rec = new AudioRecord(ours ? MediaRecorder.AudioSource.VOICE_RECOGNITION : MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate * 2));       // a second, so a busy moment loses nothing
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("mic");
            platformFilters(rec.getAudioSessionId(), false);
            rec.startRecording();
            byte[] name = nameBytes();
            byte[] start = ByteBuffer.allocate(2 + name.length).put((byte) Prefs.myColorIdx(this))
                    .put((byte) Prefs.mySport(this)).put(name).array();
            say(T_START, start, start.length);
            short[] in = new short[halve ? FRAME * 2 : FRAME];
            short[] frame = new short[FRAME];
            byte[] enc = new byte[Adpcm.HEADER + FRAME];
            short[] pair = new short[FRAME * 2];              // 40 ms per packet: half the radio bursts and wake-ups of 20 ms
            int held = 0;
            Adpcm encoder = new Adpcm();
            int cut = Prefs.get(this, Prefs.NOISE);
            SmoothVolume mic = SmoothVolume.forMic(micGain, RATE);       // even level into the codec, whispers included, never clipped
            QuietGate gate = new QuietGate(cut, RATE);                    // closed between words, so nobody hears the wind turned up
            if (cut > 0 && (noiseCut == null || noiseCutLevel != cut)) { noiseCut = new NoiseCut(cut); noiseCutLevel = cut; }
            if (cut > 0) noiseCut.restart();
            float hpY = 0, hpX = 0;
            while (tx) {
                if (SystemClock.uptimeMillis() > txEndsAt) { timedOut = true; break; }
                int n = rec.read(in, 0, in.length);
                if (n <= 0) break;
                int m = (halve ? n / 2 : n) & ~1;
                for (int i = 0; i < m; i++) {
                    int s = halve ? (in[2 * i] + in[2 * i + 1]) >> 1 : in[i];
                    if (wind) {                       // ~300 Hz high-pass: cuts wind rumble, keeps voice
                        float y = 0.81f * (hpY + s - hpX);
                        hpX = s;
                        hpY = y;
                        s = (int) y;
                    }
                    frame[i] = (short) Math.max(-32768, Math.min(32767, s));
                }
                if (cut > 0) noiseCut.process(frame, m);
                gate.listen(frame, m);
                mic.process(frame, m, cut == 0 || gate.isOpen());
                gate.apply(frame, m);
                System.arraycopy(frame, 0, pair, held, m);
                held += m;
                if (held < FRAME * 2) continue;
                say(T_AUDIO, enc, encoder.encodeFrame(pair, held, enc));
                held = 0;
            }
            if (held > 0) say(T_AUDIO, enc, encoder.encodeFrame(pair, held, enc));
        } catch (IOException | RuntimeException ignored) {
        } finally {
            if (rec != null) {
                try { rec.stop(); } catch (RuntimeException ignored) { }
                rec.release();
            }
            endTalk(no, timedOut);
        }
    }

    private static byte[] frame(int type, byte[] data, int len) {
        byte[] f = new byte[3 + len];
        f[0] = (byte) type;
        f[1] = (byte) (len >> 8);
        f[2] = (byte) len;
        if (len > 0) System.arraycopy(data, 0, f, 3, len);
        return f;
    }

    // ---------------------------------------------------------------- what Group needs

    /** Main thread. Returns the packet as it went out, for the mailbox. */
    byte[] sendNote(Note n, int target) {
        int s;
        synchronized (seen) { s = seq = (seq + 1) & 0xFFFF; }
        markSeen(myId, s);
        byte[] b = n.toBytes(), p = new byte[MESH_HDR + b.length];
        ByteBuffer.wrap(p).putInt(myId).putShort((short) s).put((byte) TTL).putInt(target).put(b);
        byte[] f = pack(T_NOTE, p, MESH_HDR);
        sendAll(f, null, false);                           // only queues; each link has its own thread
        return unframe(f);
    }

    /** From the mailbox: handled like any other packet, and passed on to friends without internet. */
    void fromMail(byte[] p) {
        if (running && p.length > MESH_HDR && (p[0] & ~Seal.FLAG) == T_NOTE) onMesh(null, p[0] & 0xFF, java.util.Arrays.copyOfRange(p, 1, p.length), p.length - 1, injectPcm);
    }

    private final short[] livePcm = new short[1024];

    /** A piece of a call or a help call from the internet, on its own thread: played here and passed on to friends beside me. */
    void fromLive(byte[] p) {
        int kind = p[0] & ~Seal.FLAG;
        if (!running || p.length <= MESH_HDR || (p[0] & Seal.FLAG) == 0 || !(kind >= T_START && kind <= T_END || kind == T_HELP || kind == T_NOTE)) return;
        onMesh(null, p[0] & 0xFF, java.util.Arrays.copyOfRange(p, 1, p.length), p.length - 1, kind == T_NOTE ? injectPcm : livePcm);
    }

    static byte[] unframe(byte[] f) {                       // type + length + rest  ->  type + rest
        byte[] p = new byte[f.length - 2];
        p[0] = f[0];
        System.arraycopy(f, 3, p, 1, f.length - 3);
        return p;
    }

    boolean linkedAny() { return !peers.isEmpty(); }

    void look() { if (running && peers.size() < MAX_LINKS) refreshDiscovery(); }

    void tellGroup(String title, String text) { alert(13, title, text, false, new Intent(this, MessagesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }

    Aloud aloud;
    /** A friend's quick message. The buzz is ours, so the notification keeps still. */
    void message(String who, String text) {
        Aloud.buzz(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel c = new NotificationChannel("quick", "Quick messages", NotificationManager.IMPORTANCE_HIGH);
        c.enableVibration(false);
        c.setSound(null, null);
        nm.createNotificationChannel(c);
        nm.notify(13, new Notification.Builder(this, "quick").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(who).setContentText(text)
                .setContentIntent(PendingIntent.getActivity(this, 13, new Intent(this, MessagesActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).setAutoCancel(true).build());
        if (Prefs.get(this, Prefs.ALOUD) == 1) aloud.later(Aloud.spoken(who, text));
    }

    void changed() { publish(); notifyMap(); }

    /** Directions and closing time: quiet, because the wrist has felt its own buzz. */
    void tellWay(String title, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel c = new NotificationChannel("way", "Directions", NotificationManager.IMPORTANCE_DEFAULT);
        c.enableVibration(false);
        c.setSound(null, null);
        nm.createNotificationChannel(c);
        nm.notify(14, new Notification.Builder(this, "way").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(this, 14, new Intent(this, MapActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).setAutoCancel(true).build());
    }
    void clearWay() { getSystemService(NotificationManager.class).cancel(14); }
    void feel(long[] pattern) { if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1)); }

    private void sendAll(byte[] f, Peer except, boolean voice) {
        for (Peer p : peers) if (p != except) p.box.put(f, voice);
    }

    // ================================================================ UI plumbing

    void buzz(long ms) {
        if (vibrator != null && vibrator.hasVibrator())
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
    }

    private void notifyMap() {
        if (mapListener == null) return;
        main.post(() -> {
            MapListener m = mapListener;
            if (m != null) m.onMapData();
        });
    }

    private final java.util.concurrent.atomic.AtomicBoolean telling = new java.util.concurrent.atomic.AtomicBoolean();

    /** Several changes at once become one update. */
    private void publish() { if (telling.compareAndSet(false, true)) main.post(this::tell); }

    private void tell() {
            telling.set(false);
            Listener l = listener;
            if (l != null) l.onRadio(snapshot());
            Faces.refresh(this);
            String st = peers.isEmpty() && bridge.online() ? "On Zello" : farStatus();
            String text = Ui.ch(channel) + " · " + (tracker.on ? "Recording · " : "") + st;
            if (running && !text.equals(lastNotif)) {
                lastNotif = text;
                getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(text));
            }
    }

    /** The usual line, or who the internet reaches. */
    private String farStatus() {
        int n = group.farOnline();
        if (n == 0) return status;
        return peers.isEmpty() ? n + (n == 1 ? " friend" : " friends") + " over the internet" : status + ", " + n + " online";
    }

    boolean isOn() { return running; }

    Snapshot snapshot() {
            Snapshot s = new Snapshot();
            s.state = state;
            s.channel = channel;
            s.zello = !bridge.wanted() ? 0 : bridge.online() ? 2 : 1;
            boolean far = peers.isEmpty() && group.canTalkFar();
            s.peers = Math.max(peers.size(), s.zello == 2 || far ? 1 : 0);
            s.later = s.peers == 0 && later();
            s.group = groupSize();
            s.status = peers.isEmpty() && s.zello == 2 ? "On Zello" : farStatus();
            s.coded = seal != null;
            s.standby = standby;
            long recent = System.currentTimeMillis() - HEARD_MS;
            java.util.List<Friend> fs = new java.util.ArrayList<>();
            for (Friend f : friends.values()) if (f.direct || f.time > recent) fs.add(f);
            fs.sort((a, b) -> Integer.compare(a.id, b.id));
            s.people = new Person[fs.size()];
            for (int i = 0; i < s.people.length; i++) { Friend f = fs.get(i); s.people[i] = new Person(f.id, f.colorIdx, f.name, f.direct); }
            s.tx = tx;
            s.rx = rx;
            s.rxName = rxName;
            s.rxColor = rxColor;
            s.rxSport = rxSport;
            s.rxId = rxId;
            s.txEndsAt = txEndsAt;
            s.txStartAt = txStartAt;
            s.tracking = tracker.on;
            s.rxPrivate = rxPrivate;
            s.replying = replying();
            s.targeted = talkTarget != 0;
            s.targetName = s.replying ? replyName : talkTargetName;
            return s;
    }

    private Notification buildNotification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, RadioService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, NOTIF_CH)
                .setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle("Frostline")
                .setContentText(text)
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stat_radio), "Turn off", stop).build())
                .build();
    }
}
