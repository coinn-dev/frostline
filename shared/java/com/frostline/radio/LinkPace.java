package com.frostline.radio;

import android.bluetooth.BluetoothGatt;

/**
 * How often a link wakes both radios. Talking: every 11 to 15 ms. Quiet and close by: every 100 to 125 ms, a third of the
 * usual wake-ups. Quiet but weak: the usual 30 to 50 ms, because every chance to repeat something helps the link hold on.
 * One per link, on the side that made it.
 */
final class LinkPace {
    static final int UNKNOWN = -1, USUAL = BluetoothGatt.CONNECTION_PRIORITY_BALANCED, QUICK = BluetoothGatt.CONNECTION_PRIORITY_HIGH, CALM = BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER;
    private static final int STRONG = -72, WEAK = -79;
    private int now = USUAL, strong;
    private boolean close;

    /** Two good readings in a row before it relaxes; one bad one ends it. */
    void signal(int rssi) {
        strong = rssi > STRONG ? strong + 1 : 0;
        if (strong >= 2) close = true;
        if (rssi < WEAK) close = false;
    }

    /** extreme: one packet lasts longer than the quick rhythm allows. */
    static int want(boolean talking, boolean few, boolean close, boolean extreme) { return extreme ? USUAL : want(talking, few, close); }
    static int want(boolean talking, boolean few, boolean close) { return talking ? few ? QUICK : USUAL : close ? CALM : USUAL; }

    /** Asks only when something changes. */
    @SuppressWarnings("MissingPermission")
    void set(BluetoothGatt g, boolean talking, boolean few, boolean extreme) {
        int w = want(talking, few, close, extreme);
        if (w == now || g == null) return;
        try { if (g.requestConnectionPriority(w)) now = w; } catch (RuntimeException ignored) { }
    }
    boolean close() { return close; }
}
