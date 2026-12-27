package com.frostline.radio;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Bluetooth's furthest mode carries an eighth of the usual data. A voice fits through it only if everybody who talks sends a
 * smaller one, so the group agrees first: each version says that it can, and whoever has such a link says that it's needed.
 */
final class SmallVoice {
    static final int NORMAL = 32_000, SMALL = 12_000;
    private static final long FORGET_MS = 11 * 60_000L;      // hellos come every ten minutes at the slowest
    private final Set<Integer> can = new HashSet<>();
    private final Map<Integer, Long> need = new HashMap<>();
    private boolean mine;

    synchronized void heard(int id, int flags, long now) {
        if ((flags & Note.CAN_SMALL) != 0) can.add(id); else can.remove(id);
        if ((flags & Note.NEED_SMALL) != 0) need.put(id, now); else need.remove(id);
    }
    /** One of my own links is in the furthest mode, or no longer. @return true if that is news for the group */
    synchronized boolean mine(boolean extreme) { boolean news = mine != extreme; mine = extreme; return news; }
    synchronized boolean allCan(Collection<Integer> ids) { return !ids.isEmpty() && can.containsAll(ids); }
    synchronized boolean needed(long now) { need.values().removeIf(t -> now - t > FORGET_MS); return mine || !need.isEmpty(); }
    synchronized int flags() { return Note.CAN_SMALL | (mine ? Note.NEED_SMALL : 0); }
    synchronized void left(int id) { can.remove(id); need.remove(id); }
    synchronized void clear() { can.clear(); need.clear(); }
}
