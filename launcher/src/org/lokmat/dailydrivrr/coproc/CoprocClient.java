package org.lokmat.dailydrivrr.coproc;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dual-device telemetry provider:
 *  - On LOKMAT 5 MAX (C17S): talks to c17s_coprocd on 127.0.0.1:7172 (PixArt PAR2802QN)
 *  - On LOKMAT 9 MAX / generic Android: falls back cleanly to Android SensorManager
 */
public class CoprocClient implements SensorEventListener {

    public static class Telemetry {
        public boolean hardwareReady;
        public String source = "fallback";
        public int fwVersion;
        public String bleMac = "--:--:--:--:--:--";
        public boolean bleConnected;
        public int liveHrBpm;
        public int lastHrBpm;
        public boolean onWrist;
        public int liveSpo2Pct;
        public int lastSpo2Pct;
        public int steps;
        public int distance;
        public int calories;
        public boolean hrEnabled;
        public boolean spo2Enabled;
        public boolean stepsEnabled = true;
        public boolean tiltEnabled = true;
    }

    public interface Listener {
        void onTelemetryUpdated(Telemetry telemetry);
    }

    private static final String HOST = "127.0.0.1";
    private static final int PORT = 7172;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pollExec = Executors.newSingleThreadExecutor();
    private final ExecutorService cmdExec = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Telemetry latest = new Telemetry();
    private volatile boolean running = false;
    private SensorManager sensorManager;

    public CoprocClient(Context context) {
        this.context = context.getApplicationContext();
    }

    public void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onTelemetryUpdated(latest);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public Telemetry getLatest() {
        return latest;
    }

    public void start() {
        if (running) return;
        running = true;
        setupFallbackSensors();
        pollExec.execute(this::pollLoop);
    }

    public void stop() {
        running = false;
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
    }

    private void setupFallbackSensors() {
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager == null) return;
        Sensor step = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
        if (step != null) {
            sensorManager.registerListener(this, step, SensorManager.SENSOR_DELAY_UI);
        }
        Sensor hr = sensorManager.getDefaultSensor(Sensor.TYPE_HEART_RATE);
        if (hr != null) {
            sensorManager.registerListener(this, hr, SensorManager.SENSOR_DELAY_UI);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (latest.hardwareReady) return; // c17s_coprocd takes precedence when online
        if (event.sensor.getType() == Sensor.TYPE_STEP_COUNTER && event.values.length > 0) {
            latest.steps = (int) event.values[0];
            latest.source = "android_sensor";
            notifyListeners();
        } else if (event.sensor.getType() == Sensor.TYPE_HEART_RATE && event.values.length > 0) {
            int bpm = (int) event.values[0];
            if (bpm > 0) {
                latest.liveHrBpm = bpm;
                latest.lastHrBpm = bpm;
                latest.source = "android_sensor";
                notifyListeners();
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    private void pollLoop() {
        while (running) {
            boolean ok = fetchOnce("{\"cmd\":\"get_telemetry\"}\n");
            try {
                Thread.sleep(ok ? 2500 : 6000);
            } catch (InterruptedException ignored) {
                break;
            }
        }
    }

    public void setSensor(String sensor, boolean enable) {
        if ("hr".equals(sensor)) {
            latest.hrEnabled = enable;
            if (enable) latest.spo2Enabled = false;
        } else if ("spo2".equals(sensor)) {
            latest.spo2Enabled = enable;
            if (enable) latest.hrEnabled = false;
        } else if ("tilt".equals(sensor)) {
            latest.tiltEnabled = enable;
        } else if ("steps".equals(sensor)) {
            latest.stepsEnabled = enable;
        }
        notifyListeners();
        String payload = "{\"cmd\":\"set_sensor\",\"sensor\":\"" + sensor + "\",\"enable\":" + enable + "}\n";
        cmdExec.execute(() -> fetchOnce(payload));
    }

    public void syncRtc() {
        cmdExec.execute(() -> fetchOnce("{\"cmd\":\"sync_rtc\"}\n"));
    }

    public void reprobe() {
        cmdExec.execute(() -> fetchOnce("{\"cmd\":\"reprobe\"}\n"));
    }

    private boolean fetchOnce(String requestLine) {
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(HOST, PORT), 1000);
            sock.setSoTimeout(3500);
            OutputStream os = sock.getOutputStream();
            os.write(requestLine.getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            String line = br.readLine();
            if (line == null || line.isEmpty()) return false;
            JSONObject obj = new JSONObject(line);
            if ("telemetry".equals(obj.optString("type"))) {
                latest.hardwareReady = obj.optBoolean("hardware_ready", false);
                latest.source = latest.hardwareReady ? "par2802qn" : "coprocd_standby";
                latest.fwVersion = obj.optInt("fw_version", 0);
                latest.bleMac = obj.optString("ble_mac", latest.bleMac);
                latest.bleConnected = obj.optBoolean("ble_connected", false);
                if (obj.has("hr_enabled")) latest.hrEnabled = obj.optBoolean("hr_enabled", latest.hrEnabled);
                if (obj.has("spo2_enabled")) latest.spo2Enabled = obj.optBoolean("spo2_enabled", latest.spo2Enabled);
                if (obj.has("steps_enabled")) latest.stepsEnabled = obj.optBoolean("steps_enabled", latest.stepsEnabled);
                if (obj.has("tilt_enabled")) latest.tiltEnabled = obj.optBoolean("tilt_enabled", latest.tiltEnabled);
                latest.liveHrBpm = obj.optInt("live_hr_bpm", 0);
                latest.lastHrBpm = obj.optInt("last_hr_bpm", 0);
                latest.onWrist = obj.optBoolean("on_wrist", false);
                latest.liveSpo2Pct = obj.optInt("live_spo2_pct", 0);
                latest.lastSpo2Pct = obj.optInt("last_spo2_pct", 0);
                latest.steps = obj.optInt("steps", 0);
                latest.distance = obj.optInt("distance", 0);
                latest.calories = obj.optInt("calories", 0);
                notifyListeners();
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void notifyListeners() {
        mainHandler.post(() -> {
            for (Listener l : listeners) {
                l.onTelemetryUpdated(latest);
            }
        });
    }
}
