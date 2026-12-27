package com.frostline.radio;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Holds messages for friends who are out of range and sends them when they come back.
 * Nothing is sent on a repeating timer: only at once, one retry, and when a friend returns.
 */
public final class Mailbag {
    private static final long RETRY_MS = 6_000, QUICK_LIFE = 15 * 60_000L, MEET_LIFE = 3 * 3_600_000L;

    private static final class Item {
        Note note; long made, sent; int tries;
        final Set<Integer> waiting = new HashSet<>();
    }

    private final Map<Integer, Item> items = new LinkedHashMap<>();
    private final Map<Integer, Boolean> seen = new LinkedHashMap<Integer, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<Integer, Boolean> e) { return size() > 200; }
    };

    /** friends: everyone it should reach, in range or not. Send the returned message now. */
    public synchronized Note add(Note n, Iterable<Integer> friends, long now) {
        if (n.kind == Note.MEET || n.kind == Note.MEET_CLEAR) { // a new point replaces the old one
            for (Iterator<Item> i = items.values().iterator(); i.hasNext(); ) if (i.next().note.kind == Note.MEET) i.remove();
        }
        Item it = new Item();
        it.note = n; it.made = it.sent = now; it.tries = 1;
        for (int f : friends) it.waiting.add(f);
        if (!it.waiting.isEmpty()) items.put(n.id, it);
        seen.put(n.id, true);
        return n;
    }

    /** True the first time a message arrives. Send an ACK either way. */
    public synchronized boolean isNew(Note n) { return seen.put(n.id, true) == null; }

    public synchronized void acked(int messageId, int byFriend) {
        Item it = items.get(messageId);
        if (it != null && it.waiting.remove(byFriend) && it.waiting.isEmpty()) items.remove(messageId);
    }

    /** Call when FriendWatch reports BACK. Send these to that friend. */
    public synchronized List<Note> friendBack(int friend, long now) {
        expire(now);
        List<Note> out = new ArrayList<>();
        for (Item it : items.values()) if (it.waiting.contains(friend)) { it.sent = now; it.tries = 1; out.add(aged(it, now)); }
        return out;
    }

    /** Call when nextCheck() comes round. Sends each message at most once more. */
    public synchronized List<Note> retry(long now) {
        expire(now);
        List<Note> out = new ArrayList<>();
        for (Item it : items.values()) if (it.tries == 1 && now - it.sent >= RETRY_MS) { it.tries = 2; it.sent = now; out.add(aged(it, now)); }
        return out;
    }

    /** Time of the next retry, or -1 to sleep. */
    public synchronized long nextCheck() {
        long t = -1;
        for (Item it : items.values()) if (it.tries == 1 && (t < 0 || it.sent + RETRY_MS < t)) t = it.sent + RETRY_MS;
        return t;
    }

    /** For "Sent to 3, waiting for Sam". */
    public synchronized Set<Integer> stillWaiting(int messageId) {
        Item it = items.get(messageId);
        return it == null ? new HashSet<Integer>() : new HashSet<>(it.waiting);
    }

    private static Note aged(Item it, long now) { return it.note.aged(it.note.ageSeconds + (int) ((now - it.made) / 1000)); }

    private void expire(long now) {
        for (Iterator<Item> i = items.values().iterator(); i.hasNext(); ) {
            Item it = i.next();
            if (now - it.made > (it.note.kind == Note.QUICK ? QUICK_LIFE : MEET_LIFE)) i.remove();
        }
    }
}
