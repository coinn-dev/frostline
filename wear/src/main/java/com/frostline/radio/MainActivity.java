package com.frostline.radio;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements RadioService.Listener, RadioFaceView.Callbacks, android.hardware.SensorEventListener {

    private static final int MAX_CH = 16;
    private final Handler h = new Handler(Looper.getMainLooper());
    private RadioFaceView face;
    private Vibrator vibrator;
    private boolean pttHeld, pendingStart;
    private RadioService.Snapshot snap;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        vibrator = getSystemService(Vibrator.class);
        face = new RadioFaceView(this);
        face.setCallbacks(this);
        setContentView(face);
        if (!Prefs.sp(this).getBoolean(Prefs.PROFILE_SET, false)) {
            startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_ONBOARD, true));
        }
    }

    private static long checkedAt;

    @Override protected void onResume() {
        super.onResume();
        face.applyPrefs(this);
        long nowMs = android.os.SystemClock.elapsedRealtime();
        if (checkedAt == 0 || nowMs - checkedAt > 3600_000L) {        // ask the phone for news once an hour, not every time the wrist comes up
            checkedAt = nowMs;
            new Thread(() -> { Updater.report(getApplicationContext()); PhoneLink.syncZello(getApplicationContext()); Updater.sync(getApplicationContext()); }).start();
        }
        if (Prefs.sp(this).getBoolean(Prefs.PROFILE_SET, false)) ensurePermissionsThenStart();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // "Launch = talk": opening Frostline (e.g. by double-pressing the Home key) starts talking
        if (Prefs.get(this, Prefs.LAUNCH_TALK) == 1) {
            RadioService s = RadioService.get();
            if (s != null && s.isLinked() && !s.isTalking()) feedback(s.startTalk());
        }
    }

    @Override protected void onStart() {
        super.onStart();
        RadioService.setListener(this);
        front = true;
        compass();
    }

    @Override protected void onStop() {
        if (pttHeld || pendingStart) onPttUp();
        RadioService.setListener(null);
        front = false;
        compass();
        Faces.refresh(this);                                 // colours may have been changed
        super.onStop();
    }

    // ---------------------------------------------------------------- permissions

    private String[] required() {
        List<String> l = new ArrayList<>();
        l.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 31) {
            l.add(Manifest.permission.BLUETOOTH_SCAN);
            l.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            l.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            l.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return l.toArray(new String[0]);
    }

    private boolean hasRequired() {
        for (String p : required()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private boolean asked;

    private void ensurePermissionsThenStart() {
        if (hasRequired()) { startRadio(); return; }
        if (asked) return;
        asked = true;
        List<String> ask = new ArrayList<>();
        for (String p : required()) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) ask.add(p);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ask.add(Manifest.permission.POST_NOTIFICATIONS);
        face.setStatus("Allow permissions");
        requestPermissions(ask.toArray(new String[0]), 1);
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (hasRequired()) startRadio();
        else { face.setStatus("Tap the button to allow access"); asked = false; }
    }

    private void startRadio() {
        startForegroundService(new Intent(this, RadioService.class)
                .putExtra(RadioService.EXTRA_CHANNEL, Prefs.get(this, Prefs.CH)));
    }

    // ---------------------------------------------------------------- radio state

    @Override public void onRadio(RadioService.Snapshot s) {
        snap = s;
        face.setSnapshot(s);
        compass();
        boolean keepOn = Prefs.get(this, Prefs.KEEP_ON) == 1 && s.peers > 0;
        if (keepOn) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ---------------------------------------------------------------- which way friends are

    private static final long ASK_MS = 10_000;
    private final float[] rot = new float[9], out = new float[9], ori = new float[3];
    private boolean front, turning;
    private float heading = Float.NaN, north;
    private long drawn, northAt;

    /** On only while this screen is open and there is somebody to point at. */
    private void compass() {
        boolean want = front && snap != null && snap.people.length > 0;
        if (want == turning) return;
        turning = want;
        android.hardware.SensorManager sm = getSystemService(android.hardware.SensorManager.class);
        h.removeCallbacks(ask);
        if (!want) { RadioService r = RadioService.get(); if (r != null) r.lookedAway(); sm.unregisterListener(this); heading = Float.NaN; face.turn(Float.NaN); return; }
        android.hardware.Sensor c = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ROTATION_VECTOR);
        if (c == null) c = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
        if (c != null) sm.registerListener(this, c, 33_000);
        h.postDelayed(ask, 4_000);                            // a glance at the clock asks nobody for anything
    }

    private final Runnable ask = new Runnable() {
        @Override public void run() {
            RadioService s = RadioService.get();
            if (s != null) s.watching();
            h.postDelayed(this, ASK_MS);
        }
    };

    @Override public void onSensorChanged(android.hardware.SensorEvent e) {
        android.hardware.SensorManager.getRotationMatrixFromVector(rot, e.values);
        boolean flipped = getDisplay() != null && getDisplay().getRotation() == android.view.Surface.ROTATION_180;      // buttons on the left
        android.hardware.SensorManager.remapCoordinateSystem(rot, flipped ? android.hardware.SensorManager.AXIS_MINUS_X : android.hardware.SensorManager.AXIS_X,
                flipped ? android.hardware.SensorManager.AXIS_MINUS_Y : android.hardware.SensorManager.AXIS_Y, out);
        float az = (float) Math.toDegrees(android.hardware.SensorManager.getOrientation(out, ori)[0]);
        heading = Float.isNaN(heading) ? az : FindActivity.wrap(heading + 0.3f * FindActivity.wrap(az - heading));
        long now = android.os.SystemClock.uptimeMillis();
        if (now - drawn < (Prefs.saver(this) ? 90 : 33)) return;
        drawn = now;
        RadioService s = RadioService.get();
        android.location.Location me = s == null ? null : s.myFix();
        if (me != null && (northAt == 0 || now - northAt > 600_000)) {               // compass north is up to 20 degrees off map north
            northAt = now;
            north = new android.hardware.GeomagneticField((float) me.getLatitude(), (float) me.getLongitude(), (float) me.getAltitude(), System.currentTimeMillis()).getDeclination();
        }
        face.turn(heading + north);
    }

    @Override public void onAccuracyChanged(android.hardware.Sensor x, int a) { }

    // ---------------------------------------------------------------- push-to-talk

    private final Runnable delayedStart = () -> {
        pendingStart = false;
        RadioService s = RadioService.get();
        pttHeld = s != null && s.startTalk();
        feedback(pttHeld);
    };

    @Override public void onPttDown() {
        RadioService s = RadioService.get();
        if (!hasRequired() || s == null) { asked = false; ensurePermissionsThenStart(); return; }
        if (!s.isLinked()) { startRadio(); feedback(false); return; }   // not linked: search again
        if (Prefs.get(this, Prefs.MODE) == 1) {                       // tap on / tap off
            if (s.isTalking()) { s.stopTalk(); feedbackStop(); }
            else feedback(s.startTalk());
            return;
        }
        int delay = Prefs.DELAY_MS[Prefs.get(this, Prefs.DELAY)];     // anti-pocket press delay
        if (delay == 0) delayedStart.run();
        else { pendingStart = true; h.postDelayed(delayedStart, delay); }
    }

    @Override public void onPttUp() {
        if (Prefs.get(this, Prefs.MODE) == 1) return;
        if (pendingStart) { h.removeCallbacks(delayedStart); pendingStart = false; return; }
        RadioService s = RadioService.get();
        if (pttHeld && s != null) { s.stopTalk(); feedbackStop(); }
        pttHeld = false;
    }

    /** Haptics feel like a real key: a firm clunk going down, a lighter click coming up. */
    private int hapticLevel() {
        int hap = Prefs.get(this, Prefs.HAPTIC);
        if (Prefs.get(this, Prefs.GLOVE) == 1 && hap > 0) hap = 2;   // gloves: feel it through the layers
        return hap;
    }

    private void effect(int predefined) {
        if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createPredefined(predefined));
    }

    private void feedback(boolean ok) {
        if (!ok) {                                                   // refused: a dead double click
            face.reject();
            effect(VibrationEffect.EFFECT_DOUBLE_CLICK);
            return;
        }
        int hap = hapticLevel();
        if (hap == 1) effect(VibrationEffect.EFFECT_CLICK);
        else if (hap == 2) effect(VibrationEffect.EFFECT_HEAVY_CLICK);
    }

    private void feedbackStop() {
        int hap = hapticLevel();
        if (hap == 1) effect(VibrationEffect.EFFECT_TICK);
        else if (hap == 2) effect(VibrationEffect.EFFECT_CLICK);
    }

    private void vibe(long[] t) {
        if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createWaveform(t, -1));
    }

    // ---------------------------------------------------------------- other controls

    @Override public void onChannelDelta(int d) {
        int ch = ((Prefs.get(this, Prefs.CH) - 1 + d) % MAX_CH + MAX_CH) % MAX_CH + 1;
        Prefs.put(this, Prefs.CH, ch);
        face.setChannel(ch);
        if (hapticLevel() > 0) effect(VibrationEffect.EFFECT_TICK);   // a detent for every channel step
        PhoneLink.pushProfile(this);          // phone header shows the same channel plate
        if (hasRequired()) startRadio();
    }

    @Override public void onOff() {
        startService(new Intent(this, RadioService.class).setAction(RadioService.ACTION_STOP));
        finish();
    }

    @Override public void onMap() { startActivity(new Intent(this, MapActivity.class)); }

    @Override public void onSettings() { startActivity(new Intent(this, SettingsActivity.class)); }

    @Override public void onTalkTo() {
        if (RadioService.get() == null) return;
        startActivity(new Intent(this, TalkToActivity.class));
    }


    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_STEM_1 || k == KeyEvent.KEYCODE_STEM_2 || k == KeyEvent.KEYCODE_STEM_3) {
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) onPttDown();
            else if (e.getAction() == KeyEvent.ACTION_UP) onPttUp();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
}
