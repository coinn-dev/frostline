package com.frostline.radio;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Surface;
import android.view.WindowManager;

/**
 * Points you to a friend. GPS on both watches gives the direction and distance, the compass turns the arrow with your
 * wrist. While this is open, their watch is asked for a fresh position every few seconds.
 */
public class FindActivity extends Activity implements SensorEventListener {
    static final String EXTRA_ID = "id", EXTRA_NAME = "name";
    private static final long ASK_MS = 25_000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final float[] rot = new float[9], out = new float[9], ori = new float[3];
    private FindView v;
    private SensorManager sm;
    private int id;
    private float heading = Float.NaN, shown = Float.NaN;
    private boolean wasFacing;
    private long lastDraw;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        id = getIntent().getIntExtra(EXTRA_ID, 0);
        v = new FindView(this);
        v.name = getIntent().getStringExtra(EXTRA_NAME);
        setContentView(v);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        sm = getSystemService(SensorManager.class);
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 3);
    }

    @Override protected void onStart() {
        super.onStart();
        Sensor s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (s == null) s = sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR);
        if (s != null) sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI);
        Sensor mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);           // only to know when it needs calibrating
        if (mag != null) sm.registerListener(this, mag, SensorManager.SENSOR_DELAY_NORMAL);
        ask.run();
        tick.run();
    }

    @Override protected void onStop() {
        h.removeCallbacksAndMessages(null);
        sm.unregisterListener(this);
        super.onStop();
    }

    private final Runnable ask = new Runnable() {
        @Override public void run() {
            RadioService s = RadioService.get();
            if (s != null) { s.live(ASK_MS + 10_000); s.askPosition(id); }
            h.postDelayed(this, ASK_MS);
        }
    };

    private final Runnable tick = new Runnable() {
        @Override public void run() { update(); h.postDelayed(this, 1000); }
    };

    private void update() {
        RadioService s = RadioService.get();
        RadioService.Friend f = s == null ? null : s.friendById(id);
        Location me = s == null ? null : s.myFix();
        v.noFix = me == null;
        if (me == null || f == null || Double.isNaN(f.lat)) {
            v.meters = Double.NaN;
        } else {
            v.name = f.name;
            v.meters = Ui.meters(me.getLatitude(), me.getLongitude(), f.lat, f.lon);
            v.error = (me.hasAccuracy() ? me.getAccuracy() : 10) + 6;
            v.ageS = Math.max(0, (System.currentTimeMillis() - f.posTime) / 1000);
            if (!Float.isNaN(heading)) {
                float north = new GeomagneticField((float) me.getLatitude(), (float) me.getLongitude(), (float) me.getAltitude(),
                        System.currentTimeMillis()).getDeclination();          // compass north is up to 20 degrees off map north
                v.turn = wrap((float) Ui.bearing(me.getLatitude(), me.getLongitude(), f.lat, f.lon) - heading - north);
            }
        }
        boolean facing = v.facing();
        if (facing && !wasFacing) {
            Vibrator vb = getSystemService(Vibrator.class);
            if (vb != null) vb.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK));
        }
        wasFacing = facing;
        v.invalidate();
    }

    static float wrap(float d) { d = (d % 360 + 360) % 360; return d > 180 ? d - 360 : d; }

    @Override public void onSensorChanged(SensorEvent e) {
        if (e.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) return;
        SensorManager.getRotationMatrixFromVector(rot, e.values);
        boolean flipped = getDisplay() != null && getDisplay().getRotation() == Surface.ROTATION_180;      // buttons on the left
        SensorManager.remapCoordinateSystem(rot, flipped ? SensorManager.AXIS_MINUS_X : SensorManager.AXIS_X,
                flipped ? SensorManager.AXIS_MINUS_Y : SensorManager.AXIS_Y, out);
        float az = (float) Math.toDegrees(SensorManager.getOrientation(out, ori)[0]);
        heading = Float.isNaN(heading) ? az : wrap(heading + 0.28f * wrap(az - heading));           // steady, but quick to follow
        if (e.timestamp - lastDraw > 45_000_000L && Math.abs(wrap(heading - (Float.isNaN(shown) ? heading + 90 : shown))) > 1) {
            lastDraw = e.timestamp;
            shown = heading;
            update();
        }
    }

    @Override public void onAccuracyChanged(Sensor s, int a) {
        if (s.getType() == Sensor.TYPE_MAGNETIC_FIELD) v.badCompass = a <= SensorManager.SENSOR_STATUS_ACCURACY_LOW;
    }
}
