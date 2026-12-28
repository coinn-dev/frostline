package com.frostline.radio;

import android.location.Location;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Base64;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Who is in range and who isn't, short messages, and the meeting point. All of it goes over the mesh as Notes, which 4.3
 * watches pass on but don't show. Main thread, except heard(), place() and carry().
 */
final class Group {
    static final class Line { final long at = System.currentTimeMillis(); final String who, text; Line(String w, String t) { who = w; text = t; } }

    private final RadioService s;
    private final Handler h;
    private volatile FriendWatch watch = new FriendWatch();
    private final Mailbag bag = new Mailbag();
    final MeetPoint meet = new MeetPoint();
    private final Set<Integer> able = Collections.synchronizedSet(new HashSet<>());     // friends whose Frostline can answer a note
    private final Set<Integer> opus = Collections.synchronizedSet(new HashSet<>());     // friends who understand the new voice format
    private final ArrayDeque<Line> lines = new ArrayDeque<>();
    private final Mail mail;
    private long lastSaid, startedAt;
    private int lastMessage;

    Group(RadioService s, Handler h) {
        this.s = s;
        this.h = h;
        mail = new Mail(s, h, Prefs.sp(s), this::seen, s::fromMail, s::fromLive, id -> watch.near(id), s::changed);
    }

    // ---- calls somebody missed

    final CatchUp catchUp = new CatchUp(new CatchUp.Host() {
        @Override public void send(int to, byte[] b) { s().sendBody(to, b); }
        @Override public boolean near(int id) { return watch.reachable(id); }
        @Override public boolean quiet() { return s().quietNow(); }
        @Override public void got(CatchUp.Missed m) {
            String who = name(m.from);
            add(who, "Missed call, " + m.seconds + " s");
            s().tellMissed("Missed call from " + who, m.seconds + " s. Tap to hear it");
            s().buzz(200);
            s().changed();
        }
        @Override public void delivered(int id) { add("", name(id) + " has the call they missed"); s().changed(); }
    });
    private RadioService s() { return s; }
    private final Runnable catching = this::catchTick;
    private void catchTick() { long ms = catchUp.tick(now()); if (ms >= 0) s.later(catching, ms); }
    void catchSoon() { h.post(() -> s.later(catching, 1_050)); }
    /** Main thread. */
    void caught(int from, byte[] d) { s.busyFetching(); if (catchUp.received(from, d, 0, d.length, now())) catchTick(); }
    /** The setting was changed. */
    void catchSetting() { catchUp.enable(Prefs.get(s, Prefs.CATCH_UP) == 1); if (s.linkedAny()) hello(0); }

    // ---- life

    void start() { startedAt = now(); reset(); tick.run(); }

    /** Another channel or group code. */
    void reset() {
        watch = new FriendWatch();
        able.clear();
        opus.clear();
        small.clear();
        catchUp.clear();
        catchUp.enable(Prefs.get(s, Prefs.CATCH_UP) == 1);
        String k = Prefs.sp(s).getString("groupKey", "");
        mail.group(k.isEmpty() ? null : Base64.decode(k, Base64.NO_WRAP), s.id());
    }

    void stop() { mail.stop(); if (pinning != null) pinning.stop(); pinning = null; }

    void leave() { if (s.linkedAny()) s.sendNote(Note.hello(id(), Note.RADIO_LEAVING), 0); }

    private final Runnable tick = this::tickRun;
    private void tickRun() {
        boolean deep = deep();
        if (s.linkedAny() && now() - lastSaid >= (deep ? FriendWatch.DEEP_HELLO_MS : FriendWatch.HELLO_EVERY_MS) - 5_000) hello(0);
        check();
        s.measure();
        s.trail.clock();
        shareDay(false);
        boolean apart = apart();
        mail.tick(apart, Prefs.get(s, Prefs.DATA), s.helping);
        s.later(tick, (apart || s.helping) && Prefs.get(s, Prefs.DATA) != 0 && !Prefs.code(s).isEmpty() ? 60_000 : deep && s.strong() ? FriendWatch.DEEP_TICK_MS : deep ? 60_000 : FriendWatch.HELLO_EVERY_MS);
    }

    private long linkedAt, checkedAt;

    /** Everybody is linked and nothing is going on: only the Bluetooth chip stays up. A call, a message or a lost friend wakes the watch. */
    boolean deep() {
        return watch.allLinked() && now() - linkedAt > FriendWatch.SETTLE_MS && !s.tracker.on && !s.helping && !s.trail.nav.active()
                && !s.trail.closing() && meet.active(now()) == null && !mail.someoneFar();
    }

    /** Nothing got through for half a second: get the internet ready now, not after they are gone. */
    void stuck(int id) { watch.stuck(id, now()); again(); }
    boolean missing() { return watch.anyoneOut() || watch.anyoneSlipping(now()); }

    private boolean apart() { return s.anyLong() || watch.anyoneOut() || watch.anyoneSlipping(now()) || mail.someoneFar() || !s.linkedAny() && now() - startedAt > 60_000; }

    private final SmallVoice small = new SmallVoice();
    /** Everybody about can send the voice that Bluetooth's furthest mode needs. */
    boolean allCanSmall() {
        List<Integer> ids = new ArrayList<>();
        long recent = System.currentTimeMillis() - 180_000;
        for (RadioService.Friend f : s.friends()) if (f.id > 0 && (f.direct || f.time > recent)) ids.add(f.id);
        return VoiceLib.OK && !s.oldBridge() && small.allCan(ids);
    }
    boolean smallVoice() { return small.needed(now()); }
    void extreme(boolean any) { if (small.mine(any) && s.linkedAny()) hello(0); }

    private void hello(int flags) { s.fresh.save(Prefs.sp(s)); s.sendNote(Note.hello(id(), flags | (VoiceLib.OK ? Note.CAN_OPUS | small.flags() | catchUp.flags() : 0)), 0); lastSaid = now(); }

    // ---- who is where

    void heard(int id, boolean direct) { watch.heard(id, null, direct, now()); }

    void linked(int id, String name) {
        linkedAt = now();
        watch.linked(id, name, now());
        catchUp.back(id, now());
        catchSoon();
        hello(Note.ANSWER_ME);
        if (now() - dayAt > 60_000) shareDay(true);
        check();
    }

    void lost(int id) {
        watch.linkLost(id, now());
        if (s.linkedAny()) hello(Note.ANSWER_ME);           // still there, through somebody else?
        s.later(slipped, 1_000);                            // a second to come back by itself, then every other way at once
        s.later(look, 20_500);
    }
    private final Runnable look = this::check, slipped = () -> { if (missing()) again(); };

    void place(int id, String name, double lat, double lon, double alt, int kmh) {
        watch.heard(id, name, false, now());
        watch.position(id, lat, lon, alt, now());
        h.post(() -> { if (meet.position(id, lat, lon, 10, now())) arrived(name); if (now() - checkedAt > 60_000) check(); });      // awake anyway
    }

    void me(Location l) {
        watch.myPosition(l.getLatitude(), l.getLongitude(), l.hasAltitude() ? l.getAltitude() : 0, now());
        Note m = meet.active(now());
        if (m != null && meet.position(s.id(), l.getLatitude(), l.getLongitude(), l.hasAccuracy() ? l.getAccuracy() : 15, now())) {
            share(Note.about(Note.ARRIVED, id(), m.id));
            s.buzz(80);
            done();
        }
    }

    /** Can everybody who would hear this understand the new voice format? One older friend in range and it stays with the old one. */
    boolean everyoneHasOpus(int target) {
        if (!VoiceLib.OK) return false;
        if (target > 0) return opus.contains(target) || mail.online(target);
        if (s.oldBridge()) return false;
        long recent = System.currentTimeMillis() - 180_000;
        int n = 0;
        for (RadioService.Friend f : s.friends()) if (f.id > 0 && (f.direct || f.time > recent)) { if (!opus.contains(f.id) && !mail.online(f.id)) return false; n++; }
        return n > 0 || !s.linkedAny();                         // only the internet to talk over: everybody there has the new one
    }

    void forget(int id) { watch.left(id); able.remove((Integer) id); }

    /** A phone left somewhere to pass calls on, not a person. */
    boolean helper(int id) { return watch.isHelper(id); }
    boolean isOut(int id) { return watch.isOut(id); }

    private void check() {
        checkedAt = now();
        for (FriendWatch.Event e : watch.check(null, Float.NaN, now())) {
            boolean away = e.what == FriendWatch.What.OUT_OF_RANGE || e.what == FriendWatch.What.YOU_ARE_OUT_OF_RANGE;
            if (e.what == FriendWatch.What.BACK) for (Note n : bag.friendBack(e.rider, now())) send(n, e.rider);
            if (away) { again(); s.look(); s.buzz(e.what == FriendWatch.What.OUT_OF_RANGE ? 250 : 400); }
            if (away || e.what == FriendWatch.What.LEFT_BEHIND) {
                add("", e.text);
                s.tellGroup(e.what == FriendWatch.What.LEFT_BEHIND ? "Left behind?" : "Out of range", e.text);
            } else if (e.what != FriendWatch.What.BACK) add("", e.text);
        }
        s.changed();
    }

    // ---- messages

    /** false: nobody to hold it for. */
    boolean quick(int which) {
        Note n = Note.quick(id(), which);
        lastMessage = n.id;
        add("You", Note.QUICK_TEXT[which]);
        share(n);
        return s.linkedAny() || !able.isEmpty();
    }

    private Spot pinning;
    boolean pinning() { return pinning != null; }

    /** Pins where I am at this moment, not where I last was. told gets one line about how it went. */
    void meetHere(java.util.function.Consumer<String> told) {
        if (pinning != null) return;
        boolean[] over = {false};
        Spot f = Spot.find(s, h, s.myFix(), l -> {
            over[0] = true;
            pinning = null;
            if (l == null) { told.accept("Couldn't find where you are. Go outside and try again"); s.changed(); return; }
            Note n = Note.meet(id(), l.getLatitude(), l.getLongitude(), "");
            lastMessage = n.id;
            meet.set(n, now());
            add("You", "Meet here" + Spot.rough(l));
            share(n);
            s.guided(l);
            s.buzz(80);
            told.accept("Pinned where you are" + Spot.rough(l));
            s.changed();
        });
        if (!over[0]) pinning = f;
    }

    void endMeet() {
        Note m = meet.active(now());
        if (m == null) return;
        meet.clear(m.id);
        share(Note.about(Note.MEET_CLEAR, id(), m.id));
        s.changed();
    }

    /** "Waiting for Sam" under the last message, or "" when everybody who can answer has it. */
    String waiting() {
        List<String> names = new ArrayList<>();
        for (int id : bag.stillWaiting(lastMessage)) names.add(name(id));
        return names.isEmpty() ? "" : "Waiting for " + String.join(", ", names);
    }

    private String name(int id) { RadioService.Friend f = s.friendById(id); return f != null ? f.name : Prefs.contactName(s, id); }

    List<Line> lines() { return new ArrayList<>(lines); }

    private void add(String who, String text) { lines.addFirst(new Line(who, text)); if (lines.size() > 12) lines.removeLast(); }

    private void share(Note n) {
        bag.add(n, new ArrayList<>(able), now());
        send(n, 0);
        retryLater();
    }
    private void send(Note n, int to) { mail.offer(s.sendNote(n, to)); lastSaid = now(); }
    private void retryLater() {
        long t = bag.nextCheck();
        if (t >= 0) h.postDelayed(() -> { for (Note n : bag.retry(now())) send(n, 0); retryLater(); }, Math.max(100, t - now()));
    }

    void note(int from, Note n, boolean internet) {
        able.add(from);
        if (!internet) watch.speaks(from);
        RadioService.Friend f = s.friendById(from);
        String name = name(from);
        long age = n.kind == Note.QUICK || n.kind == Note.MEET || n.kind == Note.SEEN ? Math.max(0, Note.clock() - n.about) : 0;
        switch (n.kind) {
            case Note.HELLO:
                small.heard(from, n.value, now());
                watch.helper(from, (n.value & Note.BOOSTER) != 0);
                if (!internet) { catchUp.hello(from, n.value, now()); catchSoon(); }
                if ((n.value & Note.CAN_OPUS) != 0) opus.add(from); else opus.remove(from);
                if ((n.value & Note.RADIO_LEAVING) != 0) watch.left(from);
                else if ((n.value & Note.ANSWER_ME) != 0 && !internet) h.postDelayed(() -> { if (s.linkedAny()) hello(0); }, new Random().nextInt(1_500));
                return;
            case Note.DAY: if (DayBoard.take(Prefs.sp(s), from, n)) PhoneLink.pushDay(s); break;
            case Note.ACK: bag.acked(n.about, from); break;
            case Note.ARRIVED: meet.arrived(from, n.about); arrived(name); break;
            case Note.SEEN:
                if (f != null && System.currentTimeMillis() - age * 1000 > f.posTime) { f.lat = n.lat; f.lon = n.lon; f.posTime = System.currentTimeMillis() - age * 1000; }
                break;
            default:
                if (bag.isNew(n) && age < (n.kind == Note.QUICK ? 1_800 : 10_800)) {
                    String late = age > 90 ? " (" + age / 60 + " min ago)" : "";
                    if (n.kind == Note.QUICK) message(name, Note.QUICK_TEXT[n.value] + late);
                    else if (n.kind == Note.MEET) { if (meet.set(n.aged((int) age), now())) message(name, "Meet " + (n.name.isEmpty() ? "here" : "at " + n.name) + how() + late); }
                    else if (n.kind == Note.MEET_CLEAR) { meet.clear(n.about); add(name, "Cleared the meeting point"); }
                }
                byte[] ack = s.sendNote(Note.about(Note.ACK, id(), n.id), from);
                if (internet) mail.offer(ack);
        }
        s.changed();
    }

    private String how() {
        Location l = s.myFix();
        return l == null ? "" : ", " + Ui.dist(meet.metres(l.getLatitude(), l.getLongitude())) + " away";
    }

    /** From a friend: a strong buzz, and a little later a voice reads it. */
    private void message(String who, String text) {
        add(who, text);
        s.message(who, text);
    }

    private void tell(String who, String text) {
        add(who, text);
        s.buzz(200);
        s.tellGroup(who, text);
    }

    private void arrived(String name) { add(name, "Is at the meeting point"); done(); s.changed(); }

    private void done() {
        Set<Integer> all = new HashSet<>();
        all.add(s.id());
        long recent = System.currentTimeMillis() - 10 * 60_000L;
        for (RadioService.Friend f : s.friends()) if (f.id > 0 && f.time > recent && !watch.isHelper(f.id)) all.add(f.id);
        if (meet.finished(all)) tell("Meeting point", "Everyone's here");
    }

    // ---- the day

    private long dayAt = -3_600_000;
    private String daySaid = "";

    /** My day so far, to everybody. By itself no more than every 20 minutes, and only if it changed: 30 bytes each time. */
    void shareDay(boolean now) {
        Tracker t = s.tracker;
        if (t.runs == 0 || !now && (!t.on || now() - dayAt < 20 * 60_000L)) return;
        String d = t.runs + "/" + Math.round(t.maxKmh) + "/" + Math.round(t.vertM / 50) + "/" + s.friends().size();
        if (d.equals(daySaid)) return;
        daySaid = d; dayAt = now();
        Note n = DayBoard.note(Prefs.myName(s), t.maxKmh, t.runs, t.vertM, t.distM);
        DayBoard.take(Prefs.sp(s), s.id(), n);
        send(n, 0);
        PhoneLink.pushDay(s);
    }

    // ---- internet, last

    /** Mobile data was changed in the settings, or a help call started or ended. */
    void again() { h.post(tick); }

    /** Somebody out of Bluetooth range would hear me through the internet. */
    boolean canTalkFar() { return mail.canTalk(); }
    int farOnline() { return mail.farOnline(); }
    long dataUsed() { return mail.usedToday(); }

    /** A sealed piece of a call or a help call, on its way through this watch. Any thread. */
    void say(byte[] p) { mail.say(p); }

    /** This friend's voice came in the new format, so they can hear it too. */
    void speaksOpus(int id) { opus.add(id); }

    /** A friend's message passes through here: if somebody is missing, it goes to the mailbox too. Any thread. */
    void carry(int type, byte[] rest, int len) {
        byte[] p = ByteBuffer.allocate(len + 1).put((byte) type).put(rest, 0, len).array();
        h.post(() -> mail.offer(p));
    }

    private byte[] seen() {
        Location l = s.myFix();
        if (l == null || Prefs.get(s, Prefs.SHARE_POS) != 1 || SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() > 120_000_000_000L) return null;
        return s.sendNote(Note.seen(id(), l.getLatitude(), l.getLongitude(), Prefs.myName(s)), 0);
    }

    private static int id() { return new Random().nextInt(); }
    private static long now() { return SystemClock.elapsedRealtime(); }
}
