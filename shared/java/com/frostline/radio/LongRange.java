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
    private static final int GO_LONG = -80, GO_SHORT = -68;
    private boolean asked;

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
        if (!bothSupportIt) return;
        try {
            if (!asked && rssi < GO_LONG) {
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

    /** Add to the existing scan settings so long-range adverts are heard as well as normal ones. */
    public static ScanSettings.Builder listen(ScanSettings.Builder b) {
        return b.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED);
    }
}
