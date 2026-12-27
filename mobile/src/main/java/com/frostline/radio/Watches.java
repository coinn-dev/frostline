package com.frostline.radio;

import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Finds and connects to Frostline watches and phones over Bluetooth, the same way watches find each other. */
@SuppressLint("MissingPermission")
final class Watches {
    interface Listener {
        void linked(Peer p);
        void lost(Peer p);
        void packet(Peer p, byte[] packet);
        void signal(Peer p, int rssi);
        void status();
        void stuck(Peer p);
    }
    private static final int MAX = 5;

    private static final class Item { final long at = now(); final byte[] f; final boolean voice; Item(byte[] f, boolean v) { this.f = f; voice = v; } }

    final class Peer implements Core.Link {
        final BluetoothSocket socket;
        final boolean iCalled;
        int id;
        String name = "";
        int colour;
        boolean introduced;
        private final ArrayDeque<Item> out = new ArrayDeque<>();
        private int voices;
        private boolean closed;
        private long stuckAt = -10_000;
        private BluetoothGatt gatt;
        private final LongRange far = new LongRange();
        private final LinkPace rhythm = new LinkPace();

        Peer(BluetoothSocket s, int id, boolean iCalled) { socket = s; this.id = id; this.iCalled = iCalled; }

        @Override public void send(byte[] p, boolean voice) { if (introduced) queue(p, voice); }

        private synchronized void queue(byte[] p, boolean voice) {
            if (closed) return;
            byte[] f = ByteBuffer.allocate(p.length + 2).put(p[0]).putShort((short) (p.length - 1)).put(p, 1, p.length - 1).array();
            if (voice && ++voices > 25) {          // a slow link drops the oldest second of voice, never messages
                for (Iterator<Item> i = out.iterator(); i.hasNext(); ) if (i.next().voice) { i.remove(); voices--; break; }
            }
            out.add(new Item(f, voice));
            notifyAll();
            if (voice && now() - out.peek().at >= 500 && now() - stuckAt > 5_000) { stuckAt = now(); h.post(() -> stuck(this)); }      // half a second of voice hasn't got through
        }

        private void write() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            try {
                OutputStream o = socket.getOutputStream();
                while (true) {
                    ByteArrayOutputStream many = new ByteArrayOutputStream(900);
                    synchronized (this) {
                        while (out.isEmpty() && !closed) wait();
                        if (closed) return;
                        while (!out.isEmpty() && (many.size() == 0 || many.size() + out.peek().f.length < 900)) {
                            Item m = out.poll();
                            if (m.voice) voices--;
                            many.write(m.f, 0, m.f.length);
                        }
                    }
                    o.write(many.toByteArray());
                    o.flush();
                }
            } catch (IOException | InterruptedException e) { close(); }
        }

        private void read() {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
            try {
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 4096));
                while (true) {
                    int type = in.readUnsignedByte(), n = in.readUnsignedShort();
                    if (n > 1024) break;
                    byte[] p = new byte[n + 1];
                    p[0] = (byte) type;
                    in.readFully(p, 1, n);
                    h.post(() -> arrived(this, p));
                }
            } catch (IOException ignored) { }
            close();
            h.post(() -> gone(this));
        }

        void close() {
            synchronized (this) { closed = true; notifyAll(); }
            try { socket.close(); } catch (IOException ignored) { }
        }
    }

    private final Context ctx;
    private final BluetoothAdapter adapter;
    private final Handler h;
    private final Listener listener;
    private final int me;
    private final List<Peer> peers = new ArrayList<>();
    private final Set<Integer> calling = new HashSet<>();
    private final Map<Integer, Long> avoid = new HashMap<>();
    private BluetoothServerSocket door;
    private BluetoothLeAdvertiser advertiser;
    private java.util.function.Supplier<byte[]> intro;       // made anew for every link: it says when
    private byte[] key;
    Fresh fresh;
    private byte channel;
    private final Wake wake;
    private long aloneSince;
    private int looks;
    private boolean running, scanning, hard;
    private long searchHardUntil;
    String status = "Off";

    Watches(Context c, BluetoothAdapter a, int me, Handler h, Wake w, Listener l) { ctx = c; adapter = a; this.me = me; this.h = h; wake = w; listener = l; }

    int count() { int n = 0; for (Peer p : peers) if (p.introduced) n++; return n; }

    void start(int channelNumber, byte[] key, java.util.function.Supplier<byte[]> intro) {
        stop();
        this.key = key; this.intro = intro;
        channel = Proto.channelByte(channelNumber, key);
        running = true;
        searchHard();
        rssi.run();
    }

    void stop() {
        running = false;
        wake.cancel(again); wake.cancel(rest); wake.cancel(glance); wake.cancel(ease); wake.cancel(rssi); h.removeCallbacks(rssi);
        quiet();
        for (Peer p : new ArrayList<>(peers)) { p.close(); drop(p); }
        peers.clear(); calling.clear(); avoid.clear();
        if (door != null) try { door.close(); } catch (IOException ignored) { }
        door = null;
        status = "Off";
    }

    /** Someone is missing: look hard for two minutes, then gently. */
    void searchHard() { searchHardUntil = now() + 120_000; looks = 0; refresh(); }

    /** Between looks only the advert stays on, which the Bluetooth chip does by itself, so others can still find us. */
    static long lookEvery(boolean linked, int looks, long aloneMs) {
        if (linked) return looks < 1 ? 90_000 : looks < 3 ? 180_000 : looks < 7 ? 360_000 : 900_000;
        return aloneMs < 600_000 ? 0 : aloneMs < 1_800_000 ? 45_000 : 90_000;     // 0: keep looking
    }
    private static final long LOOK_MS = 6_000;

    /** Listening all the time finds a friend at the edge soonest, but only the first half minute is worth it. */
    private final Runnable ease = () -> { if (running && scanning) scan(true, true); };
    /** A spare phone, plugged in, that passes calls on: never rests, except while the radio carries a voice. */
    volatile boolean booster;
    private final Runnable rest = this::restNow, glance = this::look;

    private void restNow() {
        if (!running) return;
        if (booster) { if (!talking && !scanning && peers.size() < MAX) scan(true, false); wake.later(rest, 60_000); return; }
        long every = lookEvery(!peers.isEmpty(), looks++, now() - aloneSince);
        if (every == 0) { wake.later(rest, 60_000); return; }
        scan(false, false);
        wake.later(glance, every);
    }
    private void look() {
        if (!running || peers.size() >= MAX) return;
        if (talking) { wake.later(glance, 20_000); return; }          // the same radio carries the voice
        scan(true, true);
        wake.later(rest, LOOK_MS);
    }

    private void scan(boolean on, boolean sharp) {
        BluetoothLeScanner s = adapter.getBluetoothLeScanner();
        if (s == null) return;
        try {
            if (scanning) s.stopScan(found);
            scanning = false;
            if (!on) return;
            ScanSettings.Builder how = new ScanSettings.Builder().setScanMode(seekFar() && hard && searchHardUntil - now() > 95_000 ? ScanSettings.SCAN_MODE_LOW_LATENCY : sharp ? ScanSettings.SCAN_MODE_BALANCED : ScanSettings.SCAN_MODE_LOW_POWER);
            if (seekFar()) LongRange.listen(how);
            s.startScan(Collections.singletonList(new ScanFilter.Builder().setServiceData(new ParcelUuid(Proto.SERVICE), new byte[]{channel}, new byte[]{-1}).build()),
                    how.build(), found);
            scanning = true;
        } catch (RuntimeException ignored) { }
    }

    private final Runnable again = this::refresh;

    private void refresh() {
        wake.cancel(again); wake.cancel(rest); wake.cancel(glance);
        if (!running) return;
        if (!peers.isEmpty()) aloneSince = 0; else if (aloneSince == 0) aloneSince = now();
        if (!adapter.isEnabled()) { quiet(); door = null; say("Turn Bluetooth on"); wake.later(again, 30_000); return; }
        if (peers.size() >= MAX) { quiet(); say(null); return; }
        try {
            if (door == null) {
                BluetoothServerSocket d = door = adapter.listenUsingInsecureL2capChannel();
                new Thread(() -> answer(d), "door").start();
            }
            quiet();
            hard = now() < searchHardUntil;
            advertiser = adapter.getBluetoothLeAdvertiser();
            byte[] card = ByteBuffer.allocate(8).put(channel).putInt(me).putShort((short) door.getPsm()).put((byte) peers.size()).array();
            AdvertiseData ad = new AdvertiseData.Builder().addServiceData(new ParcelUuid(Proto.SERVICE), card).build();
            if (advertiser != null) advertiser.startAdvertising(new AdvertiseSettings.Builder()
                    .setAdvertiseMode(hard ? AdvertiseSettings.ADVERTISE_MODE_BALANCED : AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).setTimeout(0).build(),
                    ad, advertised);
            if (advertiser != null && seekFar()) farAdv = LongRange.advertise(advertiser, ad, farCb, hard || booster);
            scan(true, hard);
            say(null);
            // Android stops scans that run too long and blocks apps that restart them often, so refresh gently.
            wake.later(again, hard ? Math.max(30_000, searchHardUntil - now()) : 20 * 60_000L);
            if (!hard) wake.later(rest, peers.isEmpty() ? 60_000 : LOOK_MS);
            else if (!peers.isEmpty()) wake.later(rest, 30_000);
            wake.cancel(ease);
            if (hard && seekFar()) wake.later(ease, 26_000);
        } catch (IOException | RuntimeException e) {
            say("Bluetooth is busy, retrying");
            wake.later(again, 8_000);
        }
    }

    private void say(String s) {
        status = s != null ? s : count() > 0 ? "Linked" : calling.isEmpty() ? "Looking for friends" : "Connecting";
        listener.status();
    }

    private void quiet() {
        try {
            if (scanning && adapter.getBluetoothLeScanner() != null) adapter.getBluetoothLeScanner().stopScan(found);
            if (farAdv) { LongRange.hush(advertiser, farCb); farAdv = false; }
            if (advertiser != null) advertiser.stopAdvertising(advertised);
        } catch (RuntimeException ignored) { }
        scanning = false; advertiser = null;
    }

    private final AdvertiseCallback advertised = new AdvertiseCallback() { };
    private final ScanCallback found = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) {
            byte[] d = r.getScanRecord() == null ? null : r.getScanRecord().getServiceData(new ParcelUuid(Proto.SERVICE));
            if (d != null && d.length >= 8) h.post(() -> maybeCall(r.getDevice(), d, !r.isLegacy() && r.getPrimaryPhy() == BluetoothDevice.PHY_LE_CODED));
        }
        @Override public void onScanFailed(int code) { h.post(() -> { scanning = false; wake.later(again, 30_000); }); }
    };

    private void maybeCall(BluetoothDevice d, byte[] card, boolean longWay) {
        ByteBuffer b = ByteBuffer.wrap(card);
        byte ch = b.get();
        int id = b.getInt(), psm = b.getShort() & 0xffff, theirs = b.get() & 255;
        if (!running || ch != channel || id == me || theirs >= MAX || peers.size() + calling.size() >= MAX) return;
        Long until = avoid.get(id);
        if (until != null && now() < until) return;
        if (me > id && !peers.isEmpty()) return;           // the lower number calls, so both don't call at once
        for (Peer p : peers) if (p.id == id) return;
        if (!calling.add(id)) return;
        say(null);
        new Thread(() -> {
            BluetoothGatt hold = longWay ? LongRange.reach(ctx, d) : null;
            BluetoothSocket s = null;
            boolean ok = false;
            try {
                s = d.createInsecureL2capChannel(psm);
                s.connect();
                ok = true;
            } catch (IOException | RuntimeException e) { if (s != null) try { s.close(); } catch (IOException ignored) { } }
            if (hold != null) try { hold.close(); } catch (RuntimeException ignored) { }
            boolean far = hold != null;
            BluetoothSocket done = s;
            boolean good = ok;
            h.post(() -> {
                calling.remove(id);
                if (good) join(done, id, true, far);
                else { avoid.put(id, now() + 4_000); if (running) say(null); }
            });
        }, "call").start();
    }

    private void answer(BluetoothServerSocket d) {
        try {
            while (true) { BluetoothSocket s = d.accept(); h.post(() -> join(s, 0, false, false)); }
        } catch (IOException | RuntimeException e) { h.post(() -> { if (door == d) { door = null; if (running) wake.later(again, 2_000); } }); }
    }

    private void join(BluetoothSocket s, int id, boolean iCalled, boolean longWay) {
        Peer p = new Peer(s, id, iCalled);
        if (longWay) p.far.born();
        if (!running || peers.size() >= MAX) { p.close(); return; }
        peers.add(p);
        p.queue(intro.get(), false);
        new Thread(p::write, "out").start();
        new Thread(p::read, "in").start();
        if (iCalled) try { p.gatt = s.getRemoteDevice().connectGatt(ctx, false, new BluetoothGattCallback() {
            @Override public void onReadRemoteRssi(BluetoothGatt g, int rssi, int status) {
                if (status == BluetoothGatt.GATT_SUCCESS) h.post(() -> {
                    if (!peers.contains(p)) return;
                    listener.signal(p, rssi);
                    p.rhythm.signal(rssi);
                    p.far.signal(g, rssi, LongRange.supported(adapter), small.getAsBoolean());
                    p.rhythm.set(g, talking, peers.size() <= 3, p.far.level() == LongRange.EXTREME);
                    extremes();   // a watch without it just keeps the normal mode
                });
            }
            @Override public void onPhyUpdate(BluetoothGatt g, int tx, int rx, int status) { h.post(() -> { p.far.changed(tx, status); extremes(); }); }
        }, BluetoothDevice.TRANSPORT_LE); } catch (RuntimeException ignored) { }
        h.postDelayed(() -> { if (peers.contains(p) && !p.introduced) p.close(); }, 15_000);
        refresh();
    }

    private void arrived(Peer p, byte[] packet) {
        if (!peers.contains(p)) return;
        if ((packet[0] & 255 & ~Proto.LOCKED) != Proto.INTRO) { if (p.introduced) listener.packet(p, packet); return; }
        byte[] d = Proto.open(packet, key);
        if (d == null || d.length < 9) { if (p.id != 0) avoid.put(p.id, now() + 300_000); p.close(); return; } // another group
        int id = ByteBuffer.wrap(d).getInt();
        if (id == me || id == 0 || key != null && fresh != null && !fresh.ok(id, true, Proto.number(packet))) { p.close(); return; }      // me, or a recording of a friend
        p.id = id;
        p.colour = d[7] & 255;                             // the last byte of a 4-byte number
        p.name = Proto.text(d, 9);
        for (Peer o : new ArrayList<>(peers)) if (o != p && o.id == id) { // two links to one friend: both ends keep the same one
            Peer extra = p.iCalled != (me < id) ? p : o;
            extra.close(); drop(extra);
            if (extra == p) return;
        }
        boolean first = !p.introduced;
        p.introduced = true;
        if (first) listener.linked(p);
        say(null);
    }

    private void gone(Peer p) { if (peers.contains(p)) { drop(p); if (running) searchHard(); } }

    private void drop(Peer p) {
        peers.remove(p);
        extremes();
        if (p.gatt != null) try { p.gatt.close(); } catch (RuntimeException ignored) { }
        p.gatt = null;
        if (!p.introduced) return;
        for (Peer o : peers) if (o.id == p.id && o.introduced) return;
        listener.lost(p);
    }

    private int slips;

    /** A call to or from this friend is stuck. */
    void stuck(Peer p) { if (!peers.contains(p)) return; p.far.stuck(p.gatt, LongRange.supported(adapter), small.getAsBoolean()); extremes(); listener.stuck(p); }
    Peer linkTo(int id) { for (Peer p : peers) if (p.id == id && p.introduced) return p; return null; }

    /** Somebody I know is missing: call and listen in the long-range mode too. It costs more, so never otherwise. */
    java.util.function.BooleanSupplier missing = () -> false, small = () -> false;     // small: everybody can send the voice the furthest mode needs
    java.util.function.Consumer<Boolean> extreme = x -> { };
    private void extremes() { boolean any = false; for (Peer p : peers) any |= p.far.level() == LongRange.EXTREME; extreme.accept(any); }
    /** A link is weak enough for long range: time to have another way ready. */
    boolean anyLong() { for (Peer p : peers) if (p.far.level() != LongRange.NORMAL) return true; return false; }
    private boolean farAdv;
    private final android.bluetooth.le.AdvertisingSetCallback farCb = new android.bluetooth.le.AdvertisingSetCallback() { };
    private boolean seekFar() { return LongRange.supported(adapter) && (booster || missing.getAsBoolean()); }

    private boolean talking;
    /** Somebody talks: quick links. Otherwise calm ones, which is what saves the watches' batteries. */
    void talking(boolean on) { talking = on; if (booster && running && peers.size() < MAX && on == scanning) scan(!on, false); for (Peer p : peers) p.rhythm.set(p.gatt, on, peers.size() <= 3, p.far.level() == LongRange.EXTREME); }

    private final Runnable rssi = new Runnable() {
        @Override public void run() {
            boolean slipping = false;
            for (Peer p : peers) { slipping |= p.far.slipping(); if (p.gatt != null) try { p.gatt.readRemoteRssi(); } catch (RuntimeException ignored) { } }
            slips = slipping ? slips + 1 : 0;
            if (slipping) wake.later(this, slips < 30 ? 2_000 : 15_000); else { wake.cancel(this); h.postDelayed(this, 10_000); }
        }
    };
    private static long now() { return SystemClock.elapsedRealtime(); }
}
