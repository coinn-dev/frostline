package com.frostline.radio;

/**
 * The waiting room between Bluetooth and the speaker. Voice arrives in bursts and the speaker needs it steadily, so a
 * little is held back. If it runs dry it fades out, builds up a bigger reserve and carries on: one short gap instead of
 * a stutter. If too much piles up after a hiccup, it catches up by shortening the pauses between words.
 */
final class Jitter {
    static final int F = 320;                                  // 20 ms
    private static final int START = 12, MOST = 35, CONCEAL = 4;  // frames: 240 ms to begin with, 700 ms at most

    private final short[] ring = new short[F * 400];           // 8 s
    private int head, size, target = START, waited, missing;
    private boolean filling = true, ended = true, skipped;
    private float usual = 300;                                 // average level of the voice
    private final short[] last = new short[F];
    int gaps, gapMs, worstMs, frames;                          // for "Last call" in Advanced

    synchronized void begin() {
        target = Math.max(START, target - 3);                  // remember a bad link, forgive it slowly
        filling = true;
        ended = false;
        waited = 0;
        missing = 0;
        gaps = gapMs = worstMs = frames = 0;
    }

    synchronized void add(short[] s, int n) {
        for (int i = 0; i < n; i++) {
            if (size == ring.length) { head = (head + 1) % ring.length; size--; }
            ring[(head + size++) % ring.length] = s[i];
        }
    }

    synchronized void end() { ended = true; }

    synchronized void clear() { size = 0; ended = true; }

    synchronized boolean done() { return ended && size == 0; }

    synchronized int queuedMs() { return size / 16; }

    /** Fills out with the next 20 ms. @return true if it is voice, false if silence. */
    synchronized boolean take(short[] out) {
        if (filling) {
            waited++;
            if (size > 0 && (ended || size >= target * F)) {
                filling = false;
                if (missing > 0) { gaps++; gapMs += missing * 20; worstMs = Math.max(worstMs, missing * 20); }
                missing = 0;
                pull(out);
                for (int i = 0; i < 80; i++) out[i] = (short) (out[i] * i / 80);       // no click coming back in
                keep(out);
                return true;
            }
            if (frames > 0 && !ended) missing++;
            java.util.Arrays.fill(out, (short) 0);
            return false;
        }
        if (size == 0) {
            if (ended) { filling = true; java.util.Arrays.fill(out, (short) 0); return false; }
            missing++;
            if (missing <= CONCEAL) {                           // cover up to 80 ms with a fading echo of the last sound
                for (int i = 0; i < F; i++) out[i] = last[i] = (short) (last[F - 1 - i] * (0.75f - 0.35f * i / F));
                return true;
            }
            filling = true;
            target = Math.min(MOST, target + 6);
            java.util.Arrays.fill(out, (short) 0);
            return false;
        }
        if (missing > 0) { gaps++; gapMs += missing * 20; worstMs = Math.max(worstMs, missing * 20); }
        missing = 0;
        pull(out);
        int spare = size / F - target;
        if (!skipped && spare > 8 && (level(out) < usual * 0.25f || spare > 60)) {      // behind: leave out a pause
            for (int i = 0; i < F; i++) last[i] = out[i];
            pull(out);
            for (int i = 0; i < F; i++) out[i] = (short) ((last[i] * (F - i) + out[i] * i) / F);
            skipped = true;
        } else skipped = false;
        keep(out);
        return true;
    }

    private void pull(short[] out) {
        int n = Math.min(F, size);
        for (int i = 0; i < n; i++) out[i] = ring[(head + i) % ring.length];
        for (int i = n; i < F; i++) out[i] = 0;
        head = (head + n) % ring.length;
        size -= n;
        frames++;
    }

    private void keep(short[] out) {
        System.arraycopy(out, 0, last, 0, F);
        float l = level(out);
        usual += (l - usual) * (l > usual ? 0.2f : 0.01f);
    }

    private static float level(short[] s) {
        float a = 0;
        for (int i = 0; i < F; i += 2) a += Math.abs(s[i]);
        return a / (F / 2);
    }
}
