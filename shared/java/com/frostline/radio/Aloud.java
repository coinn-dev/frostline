package com.frostline.radio;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * A quick message ("Wait for me"): one strong buzz of two seconds, five seconds to get ready, then it is read out loud.
 * Calls always go first: it waits for them, and one that starts in the middle makes it begin again afterwards.
 * Android's own voice does the reading. A device without one buzzes and shows the message, as before. Any thread.
 */
final class Aloud {
    static final long BUZZ_MS = 2_000, WAIT_MS = 5_000;
    private static final long TOO_OLD_MS = 90_000, AGAIN_MS = 1_000, STUCK_MS = 20_000, KEEP_MS = 30_000;

    interface Host {
        boolean quiet();                                   // nobody is talking, and nothing is playing
        AudioAttributes sound();
        void begin();                                      // about to speak: volume up, music down
        void end();
    }
    /** What does the speaking. Tests bring their own. */
    interface Voice { void say(String text, AudioAttributes how, Runnable done); void hush(); void close(); }

    private static final class Line { final String text; final long due; Line(String t, long d) { text = t; due = d; } }

    private final Context c;
    private final Handler h;
    private final Host host;
    private final PowerManager.WakeLock awake;
    private final ArrayDeque<Line> lines = new ArrayDeque<>();
    private Line now;
    private int turn;
    Voice voice;

    Aloud(Context c, Handler h, Host host) {
        this.c = c; this.h = h; this.host = host;
        awake = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Frostline:aloud");
        awake.setReferenceCounted(false);
    }

    static void buzz(Context c) {
        Vibrator v = c.getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(BUZZ_MS, 255));
    }

    /** "Sam says: wait for me", with the short units spelled out so that they are read properly. */
    static String spoken(String who, String what) {
        String s = what.replaceAll("(\\d) km\\b", "$1 kilometres").replaceAll("(\\d) m\\b", "$1 metres").replaceAll("\\b1 min\\b", "1 minute").replaceAll("(\\d) min\\b", "$1 minutes").replaceAll("[()]", ",");
        return who + " says: " + s;
    }

    /** Right after the buzz has begun. */
    void later(String text) {
        h.post(() -> {
            if (voice == null) voice = new Android();      // it needs a moment to start, so begin now
            h.removeCallbacks(shut);
            lines.add(new Line(text, SystemClock.elapsedRealtime() + BUZZ_MS + WAIT_MS));
            awake.acquire(TOO_OLD_MS + 30_000);
            plan();
        });
    }

    /** Somebody talks: be quiet, and start this message again when they are done. */
    void stop() { if (h.getLooper().isCurrentThread()) stopNow(); else h.post(this::stopNow); }
    private void stopNow() { if (now == null) return; Line l = now; finish(); lines.addFirst(l); plan(); }

    /** The radio goes off. */
    void close() {
        lines.clear();
        h.removeCallbacks(next); h.removeCallbacks(shut);
        if (now != null) finish();
        shutNow();
        if (awake.isHeld()) awake.release();
    }

    private void plan() {
        h.removeCallbacks(next);
        if (now != null) return;
        if (lines.isEmpty()) { if (awake.isHeld()) awake.release(); h.removeCallbacks(shut); h.postDelayed(shut, KEEP_MS); return; }
        h.postDelayed(next, Math.max(0, lines.peek().due - SystemClock.elapsedRealtime()));
    }

    private final Runnable next = this::speak, shut = this::shutNow, stuck = () -> { if (now != null) { finish(); plan(); } };
    private void speak() {
        if (now != null || lines.isEmpty()) return;
        long late = SystemClock.elapsedRealtime() - lines.peek().due;
        if (late > TOO_OLD_MS) { lines.poll(); plan(); return; }        // it is on the screen anyway
        if (!host.quiet()) { h.postDelayed(next, AGAIN_MS); return; }
        now = lines.poll();
        int mine = ++turn;
        host.begin();
        h.postDelayed(stuck, STUCK_MS);
        voice.say(now.text, host.sound(), () -> h.post(() -> { if (mine == turn && now != null) { finish(); plan(); } }));
    }
    private void finish() {
        turn++;
        now = null;
        h.removeCallbacks(stuck);
        if (voice != null) voice.hush();
        host.end();
    }
    private void shutNow() { if (voice != null) voice.close(); voice = null; }

    /** Android's voice. */
    private final class Android implements Voice {
        private TextToSpeech t;
        private boolean ready, failed, closed;
        private Runnable waiting, done;

        Android() {
            try { t = new TextToSpeech(c, s -> h.post(() -> started(s))); } catch (RuntimeException e) { failed = true; }
        }
        private void started(int status) {
            if (closed) return;
            if (status != TextToSpeech.SUCCESS) failed = true;
            else {
                try {
                    Locale l = Locale.getDefault();        // the messages are in English
                    if (!"en".equals(l.getLanguage()) || t.setLanguage(l) < TextToSpeech.LANG_AVAILABLE) t.setLanguage(Locale.US);
                    t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String id) { }
                        @Override public void onDone(String id) { over(); }
                        @Override public void onError(String id) { over(); }
                    });
                    ready = true;
                } catch (RuntimeException e) { failed = true; }
            }
            Runnable w = waiting;
            waiting = null;
            if (w != null) w.run();
        }
        private void over() { Runnable d = done; done = null; if (d != null) d.run(); }

        @Override public void say(String text, AudioAttributes how, Runnable d) {
            done = d;
            if (!ready && !failed) { waiting = () -> say(text, how, d); return; }
            boolean ok = false;
            if (ready) try { t.setAudioAttributes(how); ok = t.speak(text, TextToSpeech.QUEUE_FLUSH, new Bundle(), "f") == TextToSpeech.SUCCESS; } catch (RuntimeException ignored) { }
            if (!ok) over();
        }
        @Override public void hush() { done = null; waiting = null; if (ready) try { t.stop(); } catch (RuntimeException ignored) { } }
        @Override public void close() { closed = true; hush(); if (t != null) try { t.shutdown(); } catch (RuntimeException ignored) { } }
    }
}
