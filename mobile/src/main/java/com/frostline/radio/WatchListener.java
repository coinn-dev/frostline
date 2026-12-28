package com.frostline.radio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.Uri;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;

/** Receives finished days (GPX) and profile edits from the watch. */
public class WatchListener extends WearableListenerService {

    @Override public void onDataChanged(DataEventBuffer events) {
        for (DataEvent e : events) {
            if (e.getType() != DataEvent.TYPE_CHANGED) continue;
            String path = e.getDataItem().getUri().getPath();
            DataMap m = DataMapItem.fromDataItem(e.getDataItem()).getDataMap();
            if ("/profile".equals(path)) {
                Store.applyProfile(this, m);
            } else if ("/look".equals(path)) {
                Store.applyLook(this, m);
            } else if ("/askzello".equals(path)) {
                try { ZelloSetup.push(this); } catch (java.security.GeneralSecurityException | RuntimeException ignored) { }
            } else if ("/statezello".equals(path)) {
                Store.sp(this).edit().putString("zState", m.getString("text", "")).apply();
            } else if ("/group".equals(path)) {
                DayBoard.merge(Store.sp(this), m.getString("text", ""));
            } else if ("/close".equals(path)) {
                Store.applyClose(this, m);
            } else if ("/blocked".equals(path)) {
                if (Blocked.take(Store.sp(this), m.getString("text", ""), m.getLong("ts")) && PhoneRadio.on != null) PhoneRadio.on.blockedChanged();
            } else if ("/version".equals(path)) {
                WatchUpdate.reported(this, m);
            } else if ("/packs".equals(path)) {
                Store.applyWatchPacks(this, m);
            } else if (path != null && path.startsWith("/ride/")) {
                saveRide(m);
                try { Tasks.await(Wearable.getDataClient(this).deleteDataItems(e.getDataItem().getUri())); }
                catch (Exception ignored) { }
            }
        }
    }

    private void saveRide(DataMap m) {
        Asset a = m.getAsset("gpx");
        String file = m.getString("file", "Frostline_ride.gpx");
        if (a == null) return;
        try (InputStream in = Tasks.await(Wearable.getDataClient(this).getFdForAsset(a)).getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int k;
            while ((k = in.read(buf)) > 0) bos.write(buf, 0, k);
            byte[] gpx = bos.toByteArray();
            GpxStats day = GpxStats.parse(gpx);
            Uri uri = Store.saveToDownloads(this, file, "application/gpx+xml", new ByteArrayInputStream(gpx));
            Store.addRide(this, file, uri, day);
            notifyRide(file, day);
        } catch (Exception ignored) { }
    }

    private void notifyRide(String file, GpxStats day) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("rides", "Rides", NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, PhoneActivity.class).putExtra(PhoneActivity.EXTRA_SLOPES, true),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, "rides")
                .setSmallIcon(R.drawable.ic_stat_radio)
                .setContentTitle("Your day is ready")
                .setContentText(String.format(Locale.US, "%d %s · %,d m down · tap to open in Slopes",
                        day.runs, day.runs == 1 ? "run" : "runs", Math.round(day.vertM)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        nm.notify(file.hashCode(), n);
    }
}
