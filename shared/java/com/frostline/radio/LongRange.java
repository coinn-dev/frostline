package com.frostline.radio;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertisingSetCallback;
import android.bluetooth.le.AdvertisingSetParameters;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.ScanSettings;

/**
 * Bluetooth's long-range mode ("coded PHY"): slower, but heard further away. Used only on links that
 * are getting weak, and to find friends who have dropped out. Needs support on both watches.
 */
public final class LongRange {
    private static final int GO_LONG = -80, GO_SHORT = -68, LOOK = -72, FALL = 7;
    private boolean asked;
    private int last;

    /** Weak or getting there: worth measuring again in 2 s, because a rider covers 30 m in that time. */
    public boolean slipping() { return last != 0 && last < LOOK; }
    /** Comfortable enough to measure only now and then. */
    public boolean strong() { return last == 0 || last > -70; }

    /** Should this link go long now? Below the line, or falling towards it fast: the change itself needs a working link. */
    static boolean goLong(int before, int now) { return now < GO_LONG || now < LOOK - 2 && before != 0 && before - now >= FALL; }

    /** A call is stuck: don't wait for the next reading. */
    @SuppressWarnings("MissingPermission")
    public void stuck(BluetoothGatt g, boolean supported) {
        if (asked || g == null || !supported) return;
        try { g.setPreferredPhy(BluetoothDevice.PHY_LE_CODED_MASK, BluetoothDevice.PHY_LE_CODED_MASK, BluetoothDevice.PHY_OPTION_S2); asked = true; } catch (RuntimeException ignored) { }
    }
    /** The link was made in the long-range mode. */
    public void born() { asked = true; }

    public static boolean supported(BluetoothAdapter a) {
        return a != null && a.isLeCodedPhySupported() && a.isLeExtendedAdvertisingSupported();
    }

    /**
     * One LongRange per link, on the side that owns the BluetoothGatt. Call gatt.readRemoteRssi() every
     * 10 s and pass the result here. smallVoice: this group is using Opus. The current format needs twice
     * the data, so it gets the less extreme long-range setting.
     */
    @SuppressWarnings("MissingPermission")
    public void signal(BluetoothGatt gatt, int rssi, boolean bothSupportIt, boolean smallVoice) {
        int before = last;
        last = rssi;
        if (!bothSupportIt) return;
        try {
            if (!asked && goLong(before, rssi)) {
                gatt.setPreferredPhy(BluetoothDevice.PHY_LE_CODED_MASK, BluetoothDevice.PHY_LE_CODED_MASK,
                        smallVoice ? BluetoothDevice.PHY_OPTION_S8 : BluetoothDevice.PHY_OPTION_S2);
                asked = true;
            } else if (asked && rssi > GO_SHORT) { // close again: the faster mode uses less battery
                gatt.setPreferredPhy(BluetoothDevice.PHY_LE_1M_MASK, BluetoothDevice.PHY_LE_1M_MASK,
                        BluetoothDevice.PHY_OPTION_NO_PREFERRED);
                asked = false;
            }
        } catch (RuntimeException ignored) { }          // the link carries on as it was
    }

    /** Call from onPhyUpdate: if the change failed, allow another try later. */
    public void changed(int txPhy, int status) {
        asked = status == BluetoothGatt.GATT_SUCCESS && txPhy == BluetoothDevice.PHY_LE_CODED;
    }

    /** Runs beside the normal advertising, only while someone is missing. data: the existing service data. */
    @SuppressWarnings("MissingPermission")
    public static boolean advertise(BluetoothLeAdvertiser adv, AdvertiseData data, AdvertisingSetCallback cb) {
        try {
            adv.startAdvertisingSet(new AdvertisingSetParameters.Builder()
                    .setLegacyMode(false).setConnectable(true).setScannable(false)
                    .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED).setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
                    .setInterval(AdvertisingSetParameters.INTERVAL_HIGH)
                    .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build(), data, null, null, null, cb);
            return true;
        } catch (RuntimeException e) { return false; }
    }

    @SuppressWarnings("MissingPermission")
    public static void hush(BluetoothLeAdvertiser adv, AdvertisingSetCallback cb) { if (adv != null) try { adv.stopAdvertisingSet(cb); } catch (RuntimeException ignored) { } }

    /**
     * Opens the Bluetooth connection to a friend heard only in the long-range mode. An ordinary call would try the short-range
     * one and fail. Blocking, up to 8 s. @return keep it until the channel is open, then close it. Null if it didn't work
     */
    @SuppressWarnings("MissingPermission")
    public static BluetoothGatt reach(android.content.Context c, BluetoothDevice d) {
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        boolean[] ok = {false};
        BluetoothGatt g = null;
        try {
            g = d.connectGatt(c, false, new android.bluetooth.BluetoothGattCallback() {
                @Override public void onConnectionStateChange(BluetoothGatt x, int status, int state) { ok[0] = status == BluetoothGatt.GATT_SUCCESS && state == android.bluetooth.BluetoothProfile.STATE_CONNECTED; done.countDown(); }
            }, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_CODED_MASK | BluetoothDevice.PHY_LE_1M_MASK);
            if (g != null && done.await(8, java.util.concurrent.TimeUnit.SECONDS) && ok[0]) return g;
        } catch (RuntimeException | InterruptedException ignored) { }
        if (g != null) try { g.disconnect(); g.close(); } catch (RuntimeException ignored) { }
        return null;
    }

    /** Add to the existing scan settings so long-range adverts are heard as well as normal ones. */
    public static ScanSettings.Builder listen(ScanSettings.Builder b) {
        return b.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED);
    }
}
