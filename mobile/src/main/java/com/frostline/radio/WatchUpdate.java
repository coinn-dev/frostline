package com.frostline.radio;

import android.content.Context;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Sends the watch app bundled in this phone app to the watch when the watch has an older one. */
final class WatchUpdate {
    private WatchUpdate() { }

    static String bundled(Context c) { return c.getString(R.string.watch_version_name); }

    static boolean behind(Context c) {
        long theirs = Store.sp(c).getLong("watchVc", 0);
        return theirs > 0 && theirs < c.getResources().getInteger(R.integer.watch_version_code);
    }

    static void reported(Context c, DataMap m) {
        Store.sp(c).edit().putLong("watchVc", m.getLong("vc")).putString("watchVn", m.getString("vn"))
                .putString("watchWaiting", m.getString("waiting", "")).apply();
        if (!behind(c)) Wearable.getDataClient(c).deleteDataItems(android.net.Uri.parse("wear://*/update"));      // done: free the space
    }

    /** Blocking. True once Google's sync has taken it; the watch reports back when it has arrived. */
    static boolean send(Context c) {
        try (InputStream in = c.getAssets().open("frostline-watch.apk")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(5 << 20);
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
            PutDataMapRequest r = PutDataMapRequest.create("/update");
            r.getDataMap().putAsset("apk", Asset.createFromBytes(b.toByteArray()));
            r.getDataMap().putLong("vc", c.getResources().getInteger(R.integer.watch_version_code));
            r.getDataMap().putLong("size", b.size());
            r.getDataMap().putLong("ts", System.currentTimeMillis());
            Tasks.await(Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent()), 60, TimeUnit.SECONDS);
            Store.sp(c).edit().putString("updateSent", bundled(c)).apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
