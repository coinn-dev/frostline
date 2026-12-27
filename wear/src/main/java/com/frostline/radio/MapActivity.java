package com.frostline.radio;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.MotionEvent;

import java.io.IOException;

/** Map screen. Swipe-to-close is off here (so you can pan): press the Back key to return. */
public class MapActivity extends Activity implements RadioService.MapListener, MapView.Callbacks {

    static final String EXTRA_LOAD = "load";
    private MapView mv;
    private boolean loading;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mv = new MapView(this);
        mv.setCallbacks(this);
        setContentView(mv);
        new Thread(() -> {
            Location l = bestLocation();
            PisteData.loadBest(this, l == null ? Double.NaN : l.getLatitude(), l == null ? Double.NaN : l.getLongitude());
            mv.postInvalidate();
            int n = PhoneLink.syncPacks(getApplicationContext());         // maps sent while the watch was off
            if (n > 0) mv.post(() -> flash(n == 1 ? PisteData.packName + " added" : n + " maps added"));
        }).start();
        if (!hasLocation()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
        } else {
            seedCenter();
            if (getIntent().getBooleanExtra(EXTRA_LOAD, false)) onLoadMap();
        }
        begin(getIntent(), 0);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); begin(i, 0); }

    @Override protected void onStart() {
        super.onStart();
        Ui.load(this);
        RadioService.setMapListener(this);
        mv.invalidate();
        look.run();
    }

    /** While the map is open: where am I, and where are the others? */
    private final Runnable look = new Runnable() {
        @Override public void run() {
            RadioService s = RadioService.get();
            if (s != null) s.watching();
            mv.postDelayed(this, 10_000);
        }
    };

    @Override protected void onStop() {
        RadioService.setMapListener(null);
        mv.removeCallbacks(look);
        RadioService s = RadioService.get();
        if (s != null) s.lookedAway();
        super.onStop();
    }

    private boolean redrawQueued;

    /** GPS fixes and friend positions arrive often: coalesce them into at most 2 redraws a second. */
    @Override public void onMapData() {
        if (redrawQueued) return;
        redrawQueued = true;
        mv.postDelayed(() -> { redrawQueued = false; mv.invalidate(); }, 500);
    }

    private boolean hasLocation() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (hasLocation()) {
            seedCenter();
            if (getIntent().getBooleanExtra(EXTRA_LOAD, false)) onLoadMap();
        } else {
            mv.setMessage("The map needs location access");
        }
    }

    @SuppressLint("MissingPermission")
    private Location bestLocation() {
        RadioService s = RadioService.get();
        if (s != null && s.tracker.fix != null) return s.tracker.fix;
        if (!hasLocation()) return null;
        LocationManager lm = getSystemService(LocationManager.class);
        Location best = null;
        for (String prov : lm.getProviders(true)) {
            Location l = lm.getLastKnownLocation(prov);
            if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
        }
        return best;
    }

    private void seedCenter() {
        Location l = bestLocation();
        if (l != null) mv.setFallbackCenter(l.getLatitude(), l.getLongitude());
    }

    @Override public void onToggleRec() {
        if (!hasLocation()) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, 2);
            return;
        }
        RadioService s = RadioService.get();
        boolean on = !(s != null && s.tracker.on);
        startForegroundService(new Intent(this, RadioService.class)
                .setAction(RadioService.ACTION_TRACK).putExtra(RadioService.EXTRA_ON, on));
        mv.setMessage(on ? "Recording, finding GPS" : "Day saved" +
                (Prefs.get(this, Prefs.AUTO_SEND) == 1 ? " and sent to phone" : ""));
        mv.postDelayed(() -> mv.setMessage(null), 4000);
    }

    private void flash(String m) {
        mv.setMessage(m);
        mv.postDelayed(() -> mv.setMessage(null), 4000);
    }

    @Override public void onFind() {
        startActivity(new Intent(this, TalkToActivity.class).putExtra(TalkToActivity.EXTRA_FIND, true));
    }

    @Override public void onDirections() { startActivity(new Intent(this, DirectionsActivity.class)); }

    @Override public void onGo(String name, double lat, double lon, int friend) {
        RadioService s = RadioService.get();
        if (s != null) s.trail.go(name, lat, lon, friend); else flash("Open the radio first");
    }

    /** From the phone's notification: the radio may still be starting. */
    private void begin(Intent i, int tries) {
        String to = i.getStringExtra("to");
        if (to == null) return;
        RadioService s = RadioService.get();
        if (s != null) { i.removeExtra("to"); s.trail.go(to, i.getDoubleExtra("lat", 0), i.getDoubleExtra("lon", 0), 0); return; }
        if (tries == 0) try { startForegroundService(new Intent(this, RadioService.class)); } catch (RuntimeException e) { return; }
        if (tries < 20) mv.postDelayed(() -> begin(i, tries + 1), 300);
    }

    @Override public void onPickMap() {
        startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_MAPS, true));
    }

    @Override public void onLoadMap() {
        if (loading) return;
        Location l = bestLocation();
        if (l == null) {
            mv.setMessage("No GPS yet. Send the map from your phone");
            mv.postDelayed(() -> mv.setMessage(null), 4000);
            return;
        }
        loading = true;
        mv.setMessage("Loading trail map");
        new Thread(() -> {
            String m;
            try {
                int runs = PisteData.download(this, l.getLatitude(), l.getLongitude());
                m = runs == 0 ? "No ski runs mapped here" : runs + " runs loaded";
            } catch (IOException e) {
                m = "No internet. Send the map from your phone";
            }
            final String fm = m;
            runOnUiThread(() -> {
                loading = false;
                mv.setMessage(fm);
                mv.postDelayed(() -> mv.setMessage(null), 4000);
            });
        }).start();
    }

    @Override public boolean onGenericMotionEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            float v = -ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (v != 0) mv.zoom(v > 0 ? 1.25f : 0.8f);
            return true;
        }
        return super.onGenericMotionEvent(ev);
    }
}
