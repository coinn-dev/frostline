package com.frostline.radio;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * One login to one Zello channel, through Zello's published Channel API. Knows nothing about Bluetooth: the radio
 * hands it 8 kHz voice and gets 8 kHz voice back. Reconnects by itself, except when Zello refuses the login.
 */
final class ZelloLink {
    static final int OFF = 0, CONNECTING = 1, ONLINE = 2, REFUSED = 3;
    static final String URL = "wss://zello.io/ws";

    interface Host {
        void zState(int state, int people, String detail);
        /** @return false to ignore this message (someone else is talking). */
        boolean zStart(String user, String name, boolean toMe);
        void zVoice(short[] pcm, int n);
        void zEnd();
        void zLocation(String user, String name, double lat, double lon);
    }

    interface Codec {
        void startEncode() throws IOException;
        void encode(short[] pcm8k, int n, Consumer<byte[]> packets);
        void startDecode() throws IOException;
        void decode(byte[] packet, Consumer<short[]> pcm8k);
        void close();
    }

    private static final int WAIT_ID = -1, NONE = 0;

    private final String url, channel, user, pass, token;
    private final Host host;
    private final Codec codec;
    private final ScheduledExecutorService out = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "zello-out"));
    private final Map<String, String> names = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger backlog = new java.util.concurrent.atomic.AtomicInteger();
    private volatile WebSock ws;
    private volatile boolean stop;
    private volatile int state = OFF, people;
    volatile boolean locations;
    private int seq = 1;
    // sending; touched only on the "out" thread
    private int startSeq, txId = NONE;
    private boolean ending;
    private long asked;
    private final List<byte[]> held = new ArrayList<>();
    // receiving; touched only on the reader thread
    private long rxId = -1;
    private final short[] rest = new short[160];
    private int restN;

    ZelloLink(String url, String channel, String user, String pass, String token, Codec codec, Host host) {
        this.url = url; this.channel = channel; this.user = user; this.pass = pass; this.token = token;
        this.codec = codec; this.host = host;
    }

    int state() { return state; }

    int people() { return people; }

    void start() {
        new Thread(this::loop, "zello").start();
        out.scheduleWithFixedDelay(() -> { WebSock w = ws; if (w != null) try { w.ping(); } catch (IOException e) { w.close(); } }, 30, 30, TimeUnit.SECONDS);
    }

    void stop() {
        stop = true;
        WebSock w = ws;
        if (w != null) w.close();
        out.execute(codec::close);
        out.shutdown();
        set(OFF, null);
    }

    private void set(int s, String detail) {
        state = s;
        if (s != ONLINE) people = 0;
        host.zState(s, people, detail);
    }

    private void loop() {
        long wait = 2000;
        while (!stop) {
            set(CONNECTING, null);
            long t0 = System.nanoTime();
            WebSock w = null;
            try {
                w = new WebSock(url);
                ws = w;
                if (stop) { w.close(); return; }
                w.text(new JSONObject().put("command", "logon").put("seq", 1).put("auth_token", token).put("username", user)
                        .put("password", pass).put("channels", new JSONArray().put(channel))
                        .put("platform_name", "Frostline").put("features", new JSONObject().put("profiles", true)).toString());
                seq = 1;
                w.run(new WebSock.Sink() {
                    @Override public void text(String s) { onText(s); }
                    @Override public void binary(byte[] b) { onData(b); }
                });
            } catch (IOException | JSONException | RuntimeException e) {
                if (w != null) w.close();
            }
            ws = null;
            endRx();
            if (!out.isShutdown()) try { out.execute(this::resetTx); } catch (java.util.concurrent.RejectedExecutionException ignored) { }
            if (stop || state == REFUSED) return;
            set(CONNECTING, "No connection to Zello");
            if (System.nanoTime() - t0 > 60_000_000_000L) wait = 2000;
            try { Thread.sleep(wait); } catch (InterruptedException e) { return; }
            wait = Math.min(60_000, wait * 2);
        }
    }

    private void refuse(String why) {
        set(REFUSED, why);
        WebSock w = ws;
        if (w != null) w.close();
    }

    private void onText(String s) {
        try {
            JSONObject o = new JSONObject(s);
            String cmd = o.optString("command");
            if (cmd.isEmpty()) {
                int q = o.optInt("seq");
                String err = o.optString("error");
                if (q == 1 && !err.isEmpty()) { refuse("not authorized".equals(err) ? "Zello refused the login" : err); return; }
                if (q > 1) { int id = o.optInt("stream_id"); out.execute(() -> onStarted(q, id, !err.isEmpty())); }
                return;
            }
            switch (cmd) {
                case "on_channel_status":
                    locations = o.optBoolean("locations_supported");
                    people = Math.max(0, o.optInt("users_online") - 1);          // without the bridge itself
                    if ("online".equals(o.optString("status"))) set(ONLINE, null);
                    else if ("configuration".equals(o.optString("error_type"))) refuse(o.optString("error", "Channel can't be joined"));
                    else set(CONNECTING, o.optString("error", null));
                    break;
                case "on_stream_start": {
                    String from = o.optString("from");
                    if (from.isEmpty() || from.equalsIgnoreCase(user) || !"opus".equals(o.optString("codec", "opus"))) break;
                    endRx();
                    Object f = o.opt("for");
                    if (!host.zStart(from, name(from), f instanceof String && user.equalsIgnoreCase((String) f))) break;
                    try { codec.startDecode(); } catch (IOException | RuntimeException e) { host.zEnd(); break; }
                    restN = 0;
                    rxId = o.optLong("stream_id");
                    break;
                }
                case "on_stream_stop":
                    if (o.optLong("stream_id") == rxId) endRx();
                    break;
                case "on_location":
                    if (o.has("latitude") && o.has("longitude"))
                        host.zLocation(o.optString("from"), name(o.optString("from")), o.getDouble("latitude"), o.getDouble("longitude"));
                    break;
                case "on_user_profiles": {
                    JSONArray a = o.optJSONArray("profiles");
                    for (int i = 0; a != null && i < a.length(); i++) {
                        JSONObject p = a.getJSONObject(i);
                        names.put(p.optString("username"), p.optString("display_name", p.optString("username")));
                    }
                    break;
                }
                case "on_error":
                    break;                                                  // the server closes after it: the loop reconnects
                default:
                    break;
            }
        } catch (JSONException ignored) { }
    }

    private String name(String u) { String n = names.get(u); return n == null || n.isEmpty() ? u : n; }

    /** Voice packet: [1][stream id:4][packet id:4][opus]. */
    private void onData(byte[] b) {
        if (rxId < 0 || b.length < 10 || b[0] != 1 || (ByteBuffer.wrap(b).getInt(1) & 0xFFFFFFFFL) != (rxId & 0xFFFFFFFFL)) return;
        byte[] d = java.util.Arrays.copyOfRange(b, 9, b.length);
        try {
            codec.decode(d, pcm -> {
                for (short v : pcm) {                                        // regroup into the radio's 20 ms frames
                    rest[restN++] = v;
                    if (restN == rest.length) { host.zVoice(rest, restN); restN = 0; }
                }
            });
        } catch (RuntimeException e) { endRx(); }
    }

    private void endRx() {
        if (rxId < 0) return;
        rxId = -1;
        host.zEnd();
    }

    // ------------------------------------------------------------ sending

    /** Begins a message to the channel, or to one person in it. */
    void voiceStart(String onlyFor) {
        if (state != ONLINE) return;
        run(() -> {
            resetTx();
            try {
                codec.startEncode();
                startSeq = ++seq;
                asked = System.nanoTime();
                JSONObject o = new JSONObject().put("command", "start_stream").put("seq", startSeq).put("channel", channel)
                        .put("type", "audio").put("codec", "opus").put("codec_header", "gD4CFA==").put("packet_duration", 40);   // 16 kHz, 2 frames of 20 ms
                if (onlyFor != null) o.put("for", onlyFor);
                txId = WAIT_ID;
                send(o.toString());
            } catch (IOException | JSONException | RuntimeException e) { txId = NONE; }
        });
    }

    void voice(short[] pcm, int n) {
        if (state != ONLINE || backlog.get() > 150) return;                  // three seconds behind: skip, don't pile up
        short[] c = java.util.Arrays.copyOf(pcm, n);
        backlog.incrementAndGet();
        if (!run(() -> {
            backlog.decrementAndGet();
            if (txId == NONE || ending) return;
            if (txId == WAIT_ID && System.nanoTime() - asked > 6_000_000_000L) { resetTx(); return; }
            try { codec.encode(c, c.length, this::frame); } catch (RuntimeException e) { finish(); }
        })) backlog.decrementAndGet();
    }

    void voiceEnd() { run(() -> { if (txId == WAIT_ID) ending = true; else finish(); }); }

    void sendText(String t) {
        run(() -> {
            try { send(new JSONObject().put("command", "send_text_message").put("seq", ++seq).put("channel", channel).put("text", t).toString()); }
            catch (JSONException ignored) { }
        });
    }

    void sendLocation(double lat, double lon, float acc, String who) {
        run(() -> {
            try {
                send(new JSONObject().put("command", "send_location").put("seq", ++seq).put("channel", channel).put("latitude", lat)
                        .put("longitude", lon).put("accuracy", acc).put("formatted_address", who).toString());
            } catch (JSONException ignored) { }
        });
    }

    private boolean run(Runnable r) {
        try { out.execute(r); return true; } catch (java.util.concurrent.RejectedExecutionException e) { return false; }
    }

    private byte[] half;

    /** Every packet carries about 80 bytes of wrapping on the mobile network, more than the voice in it: send two frames at a time. */
    private void frame(byte[] d) {
        if (half == null) { half = d; return; }
        byte[] a = half;
        half = null;
        if (a.length == 0 || d.length == 0 || a[0] != d[0] || (a[0] & 3) != 0) { packet(a); packet(d); }
        else packet(join(a, d));
    }

    /** Two Opus frames as one packet (RFC 6716, 3.2.4): a header saying "two, different sizes", the first one's size, both. */
    static byte[] join(byte[] a, byte[] b) {
        int n = a.length - 1;
        ByteBuffer o = ByteBuffer.allocate(a.length + b.length + 1).put((byte) (a[0] | 2));
        if (n < 252) o.put((byte) n); else o.put((byte) (252 + (n & 3))).put((byte) ((n - 252 - (n & 3)) / 4));
        o.put(a, 1, n).put(b, 1, b.length - 1);
        return java.util.Arrays.copyOf(o.array(), o.position());
    }

    private void packet(byte[] d) {
        if (txId == WAIT_ID) { held.add(d); return; }                        // Zello hasn't answered yet
        WebSock w = ws;
        if (w == null || txId == NONE) return;
        try { w.binary(ByteBuffer.allocate(9 + d.length).put((byte) 1).putInt(txId).putInt(0).put(d).array()); }
        catch (IOException e) { w.close(); }
    }

    private void onStarted(int q, int id, boolean failed) {
        if (q != startSeq || txId != WAIT_ID) return;
        if (failed || id == 0) { resetTx(); return; }
        txId = id;
        for (byte[] d : held) packet(d);
        held.clear();
        if (ending) finish();
    }

    private void finish() {
        if (half != null && txId != NONE) packet(half);
        if (txId > 0 || txId < WAIT_ID) try {
            send(new JSONObject().put("command", "stop_stream").put("seq", ++seq).put("stream_id", txId).put("channel", channel).toString());
        } catch (JSONException ignored) { }
        resetTx();
    }

    private void resetTx() { txId = NONE; ending = false; held.clear(); half = null; }

    private void send(String s) {
        WebSock w = ws;
        if (w != null) try { w.text(s); } catch (IOException e) { w.close(); }
    }
}
