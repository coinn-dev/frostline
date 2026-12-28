package com.frostline.radio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.DataClient;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataItemBuffer;
import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/**
 * Updates Frostline without a computer. The phone app carries the new watch app and sends it over; the watch keeps it
 * until the rider taps Update, so a call or a recording is never cut off. Android itself refuses an update that was
 * not signed with the same key as the installed app, so nobody else can push one.
 */
public final class Updater extends BroadcastReceiver {
    private static final String DONE = "com.frostline.radio.INSTALL_STATUS", CH = "updates";

    static File file(Context c) { return new File(c.getFilesDir(), "update.apk"); }

    static long myVersion(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode(); }
        catch (PackageManager.NameNotFoundException e) { return 0; }
    }

    /** The version waiting to be installed, or null. A leftover from an update already done is thrown away. */
    static String waiting(Context c) {
        File f = file(c);
        if (!f.exists()) return null;
        PackageInfo p = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
        if (p == null || !c.getPackageName().equals(p.packageName) || p.getLongVersionCode() <= myVersion(c)) { f.delete(); return null; }
        return p.versionName;
    }

    /** Stores an update sent by the phone. Blocking. */
    static synchronized boolean receive(Context c, DataMap m) {
        Asset a = m.getAsset("apk");
        long vc = m.getLong("vc"), size = m.getLong("size");
        if (a == null || vc <= myVersion(c)) return false;
        File f = file(c), part = new File(c.getFilesDir(), "update.part");
        if (f.exists()) {
            PackageInfo p = c.getPackageManager().getPackageArchiveInfo(f.getPath(), 0);
            if (p != null && p.getLongVersionCode() >= vc) return false;
        }
        try (InputStream in = Tasks.await(Wearable.getDataClient(c).getFdForAsset(a), 10, TimeUnit.MINUTES).getInputStream();
             OutputStream out = new FileOutputStream(part)) {
            byte[] buf = new byte[32768];
            int k;
            while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
        } catch (Exception e) {
            part.delete();
            return false;
        }
        if (part.length() != size || !part.renameTo(f)) { part.delete(); return false; }
        String v = waiting(c);
        if (v == null) return false;
        report(c);
        notify(c, "Update " + v + " is ready", "Tap to install");
        return true;
    }

    /** Picks up an update that arrived while the listener wasn't running. Blocking. */
    static void sync(Context c) {
        try {
            DataItemBuffer b = Tasks.await(Wearable.getDataClient(c).getDataItems(Uri.parse("wear://*/update"),
                    DataClient.FILTER_PREFIX), 10, TimeUnit.SECONDS);
            try { for (DataItem i : b) receive(c, DataMapItem.fromDataItem(i).getDataMap()); } finally { b.release(); }
        } catch (Exception ignored) { }
    }

    /** Tells the phone which version is installed here and which is waiting. */
    static void report(Context c) {
        try {
            PutDataMapRequest r = PutDataMapRequest.create("/version");
            r.getDataMap().putLong("vc", myVersion(c));
            r.getDataMap().putString("vn", c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName);
            String w = waiting(c);
            r.getDataMap().putString("waiting", w == null ? "" : w);
            r.getDataMap().putLong("ts", System.currentTimeMillis());      // unchanged data wouldn't be sent again
            Wearable.getDataClient(c).putDataItem(r.asPutDataRequest().setUrgent());
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
    }

    /** Whether Android lets Frostline install updates. The PC installer turns this on. */
    static boolean allowed(Context c) { return c.getPackageManager().canRequestPackageInstalls(); }

    /** Installs the waiting update over this app. Frostline closes; settings, maps and days stay. Call off the main thread. */
    static void install(Context c) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) sp.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(sp);
        File f = file(c);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("frostline", 0, f.length())) {
                byte[] buf = new byte[65536];
                int k;
                while ((k = in.read(buf)) > 0) out.write(buf, 0, k);
                s.fsync(out);
            }
            Intent i = new Intent(c, Updater.class).setAction(DONE);
            s.commit(PendingIntent.getBroadcast(c, id, i, PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        } catch (IOException | RuntimeException e) {
            pi.abandonSession(id);
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
    }

    @Override public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) {
            file(c).delete();
            report(c);
            String v = "";
            try { v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException ignored) { }
            notify(c, "Updated to " + v, "Tap to open the radio");
            return;
        }
        if (!DONE.equals(i.getAction())) return;
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {             // Android wants a yes on screen first
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
        } else if (st != PackageInstaller.STATUS_SUCCESS && st != PackageInstaller.STATUS_FAILURE_ABORTED) {
            notify(c, "Update didn't install", st == PackageInstaller.STATUS_FAILURE_STORAGE ? "Not enough space on the watch" : "Use the PC installer this time");
        }
    }

    private static void notify(Context c, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH, "Updates", NotificationManager.IMPORTANCE_DEFAULT));
        boolean ready = waiting(c) != null;
        PendingIntent open = PendingIntent.getActivity(c, 9, new Intent(c, ready ? SettingsActivity.class : MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(9, new Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(title)
                .setContentText(text).setContentIntent(open).setAutoCancel(true).build());
    }
}
