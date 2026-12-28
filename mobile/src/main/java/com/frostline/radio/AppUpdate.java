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
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * New versions of this app, from the releases on GitHub. Looks twice a day at most, downloads only when asked, and installs
 * only a file signed with the same key as this app. The watch then gets its part from here.
 */
public final class AppUpdate extends BroadcastReceiver {
    private static final String REPO = "coinn-dev/frostline", FILE = "Frostline-Phone.apk", DEV_FILE = "Frostline-Phone-DEV.apk", DONE = "com.frostline.radio.APP_INSTALLED";
    static volatile int percent = -1;                        // of a download under way

    static String mine(Context c) { try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (PackageManager.NameNotFoundException e) { return "0"; } }

    /** The newer version on offer, or null. */
    static String ready(Context c) { String v = Store.sp(c).getString("newVersion", ""); return newer(v, mine(c)) ? v : null; }

    static boolean newer(String a, String b) {
        int[] x = parts(a), y = parts(b);
        for (int i = 0; i < 3; i++) if (x[i] != y[i]) return x[i] > y[i];
        return false;
    }
    private static int[] parts(String s) {
        int[] o = new int[3];
        String[] p = s.replaceAll("[^0-9.].*$", "").split("\\.");
        if (p.length == 2 && p[1].length() > 2) p = new String[]{p[0], p[1].substring(0, 2), p[1].substring(2)};     // 4.151 is 4.15.1, so 4.16 is newer
        for (int i = 0; i < Math.min(3, p.length); i++) try { o[i] = Integer.parseInt(p[i]); } catch (NumberFormatException ignored) { }
        return o;
    }

    /** Blocking. @return true if there is something new since last time */
    static boolean check(Context c, boolean now) {
        long at = Store.sp(c).getLong("updateLook", 0), t = System.currentTimeMillis();
        if (!now && t - at < 12 * 3_600_000L && t >= at) return false;
        try {
            HttpURLConnection h = open("https://api.github.com/repos/" + REPO + "/releases/latest");
            int code = h.getResponseCode();
            if (code != 200 && code != 404) throw new IOException("" + code);
            String was = Store.sp(c).getString("newVersion", ""), v = "", url = "";
            if (code == 200) try (InputStream in = h.getInputStream()) { String[] r = read(new String(all(in), StandardCharsets.UTF_8), BuildConfig.DEV); if (r != null) { v = r[0]; url = r[1]; } }
            h.disconnect();
            Store.sp(c).edit().putLong("updateLook", t).putString("newVersion", v).putString("newUrl", url).apply();
            if (!newer(v, mine(c)) || v.equals(was)) return false;
            tell(c, v);
            return true;
        } catch (IOException | JSONException | RuntimeException e) { return false; }
    }

    /** Version and download address, or null if the release has no app in it. */
    static String[] read(String json) throws JSONException { return read(json, false); }
    /** dev: the developer's own version stays one, if the release has it. */
    static String[] read(String json, boolean dev) throws JSONException {
        String[] normal = null;
        JSONObject o = new JSONObject(json);
        String v = o.getString("tag_name").replaceFirst("^[vV]", "");
        JSONArray a = o.getJSONArray("assets");
        for (int i = 0; i < a.length(); i++) {
            String u = a.getJSONObject(i).getString("browser_download_url");
            if (!u.startsWith("https://github.com/" + REPO + "/releases/download/")) continue;
            String file = a.getJSONObject(i).getString("name");
            if (dev && file.equals(DEV_FILE)) return new String[]{v, u};
            if (file.equals(FILE)) normal = new String[]{v, u};
        }
        return normal;
    }

    private static HttpURLConnection open(String u) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(u).openConnection();
        h.setConnectTimeout(15_000);
        h.setReadTimeout(30_000);
        h.setRequestProperty("User-Agent", "Frostline");
        return h;
    }
    private static byte[] all(InputStream in) throws IOException { ByteArrayOutputStream b = new ByteArrayOutputStream(); byte[] q = new byte[8192]; for (int k; (k = in.read(q)) > 0 && b.size() < 1 << 20; ) b.write(q, 0, k); return b.toByteArray(); }

    /** Downloads, checks and hands it to Android, which asks before installing. Blocking. @return what went wrong, or null */
    static String get(Context c, IntConsumer step) {
        File f = new File(c.getCacheDir(), "update.apk");
        try {
            percent = 0;
            HttpURLConnection h = open(Store.sp(c).getString("newUrl", ""));
            if (h.getResponseCode() != 200) return "Couldn't download it. Try again later";
            long size = h.getContentLengthLong(), n = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(f)) {
                byte[] b = new byte[65_536];
                for (int k; (k = in.read(b)) > 0; ) {
                    out.write(b, 0, k);
                    n += k;
                    int p = size > 0 ? (int) (n * 100 / size) : 50;
                    if (p != percent) { percent = p; step.accept(p); }
                }
            }
            if (size > 0 && n != size) return "The download was cut off. Try again";
            if (!ours(c, f)) return "This Frostline came from somewhere else, so it can't be updated. Remove it and install the one from GitHub, once";
            install(c, f);
            return null;
        } catch (IOException | RuntimeException e) { return "Couldn't download it. Check your internet"; }
        finally { percent = -1; f.delete(); }
    }

    private static boolean ours(Context c, File f) {
        PackageManager pm = c.getPackageManager();
        try {
            PackageInfo a = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNING_CERTIFICATES), b = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            if (a == null || a.signingInfo == null || b.signingInfo == null || !c.getPackageName().equals(a.packageName) || a.getLongVersionCode() <= b.getLongVersionCode()) return false;
            Set<Signature> x = new HashSet<>(Arrays.asList(a.signingInfo.getApkContentsSigners())), y = new HashSet<>(Arrays.asList(b.signingInfo.getApkContentsSigners()));
            return !x.isEmpty() && x.equals(y);
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private static void install(Context c, File f) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams sp = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        sp.setAppPackageName(c.getPackageName());
        int id = pi.createSession(sp);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("frostline", 0, f.length())) {
                byte[] b = new byte[65_536];
                for (int k; (k = in.read(b)) > 0; ) out.write(b, 0, k);
                s.fsync(out);
            }
            s.commit(PendingIntent.getBroadcast(c, id, new Intent(c, AppUpdate.class).setAction(DONE), PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0)).getIntentSender());
        } catch (IOException | RuntimeException e) { pi.abandonSession(id); throw e; }
    }

    private static void tell(Context c, String v) { note(c, "Frostline " + v + " is out", "Tap to update"); }
    private static void note(Context c, String title, String text) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_LOW));
        nm.notify(15, new Notification.Builder(c, "updates").setSmallIcon(R.drawable.ic_stat_radio).setContentTitle(title).setContentText(text)
                .setContentIntent(PendingIntent.getActivity(c, 15, new Intent(c, PhoneActivity.class).putExtra("setup", true), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)).setAutoCancel(true).build());
    }

    @Override public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) { note(c, "Frostline is now " + mine(c), WatchUpdate.behind(c) ? "Tap to update your watch too" : "Tap to open it"); return; }
        if (!DONE.equals(i.getAction())) return;
        int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) try { c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (RuntimeException ignored) { }
        } else if (st != PackageInstaller.STATUS_SUCCESS && st != PackageInstaller.STATUS_FAILURE_ABORTED) note(c, "The update didn't install", "Try again from Setup");
    }
}
