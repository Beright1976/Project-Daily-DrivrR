package org.lokmat.dailydrivrr.ui;

import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.lokmat.dailydrivrr.ai.AgentBridge;
import org.lokmat.dailydrivrr.coproc.CoprocClient;

import java.util.List;
import java.util.Locale;

/**
 * Swipe-Up Shade — Custom 480x640 Quick Tiles + Software Volume Slider + Live Notifications.
 */
public class QuickShadeView extends LinearLayout {

    public interface ShadeCallback {
        void onCloseRequested();
        void onOpenRecentsRequested();
        void onAskAiAbout(String text);
        void onPolicyChanged(String newPolicy);
    }

    private final Context ctx;
    private final CoprocClient coproc;
    private final AgentBridge agent;
    private final ShadeCallback callback;

    private final LinearLayout notifContainer;
    private final TextView sensorBanner;
    private final Button tileWifi, tileBt, tileTorch, tileDnd, tileRotate, tileRecents,
            tileHr, tileSpo2, tileTilt, tilePolicy, tileSyncRtc, tileReprobe;
    private boolean torchOn = false;

    public QuickShadeView(Context context, CoprocClient coproc, AgentBridge agent, ShadeCallback cb) {
        super(context);
        this.ctx = context;
        this.coproc = coproc;
        this.agent = agent;
        this.callback = cb;

        setOrientation(VERTICAL);
        setBackgroundColor(0xF50A0E14);
        setPadding(16, 14, 16, 14);

        // Top Bar
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(ctx);
        title.setText("SHADE & QUICK TILES");
        title.setTextColor(0xFFFF4D00);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextSize(13f);
        title.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        top.addView(title);

        Button closeBtn = makePillButton("▼ HOME", 0xFF1E293B, 0xFFE2E8F0);
        closeBtn.setOnClickListener(v -> { if (callback != null) callback.onCloseRequested(); });
        top.addView(closeBtn);
        addView(top);

        // Scrollable Body
        ScrollView scroll = new ScrollView(ctx);
        scroll.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        body.setPadding(0, 10, 0, 16);

        // Sensor telemetry status banner
        sensorBanner = new TextView(ctx);
        sensorBanner.setTextColor(0xFF94A3B8);
        sensorBanner.setTypeface(Typeface.MONOSPACE);
        sensorBanner.setTextSize(11f);
        sensorBanner.setPadding(10, 8, 10, 8);
        sensorBanner.setBackground(roundBox(0xFF131A24, 14));
        body.addView(sensorBanner);

        // Quick Tiles 3x3 Grid (all essential Android + Watch + AI tiles)
        GridLayout grid = new GridLayout(ctx);
        grid.setColumnCount(3);
        grid.setPadding(0, 10, 0, 10);

        tileWifi = makeTile("WI-FI", v -> toggleWifi());
        tileBt = makeTile("BT", v -> toggleBluetooth());
        tileTorch = makeTile("TORCH", v -> toggleTorch());
        tileDnd = makeTile("DND", v -> toggleDnd());
        tileRotate = makeTile("ROTATE", v -> toggleAutoRotate());
        tileRecents = makeTile("RECENTS", v -> {
            if (callback != null) callback.onOpenRecentsRequested();
        });
        tileHr = makeTile("HR PPG", v -> toggleHr());
        tileSpo2 = makeTile("SpO2", v -> toggleSpo2());
        tileTilt = makeTile("TILT", v -> toggleTilt());
        tilePolicy = makeTile("KSU TIER", v -> {
            String next = agent.cyclePolicyTier();
            refreshTiles();
            if (callback != null) callback.onPolicyChanged(next);
        });
        tileSyncRtc = makeTile("SYNC RTC", v -> {
            coproc.syncRtc();
            Toast.makeText(ctx, "Synced MCU RTC", Toast.LENGTH_SHORT).show();
        });
        tileReprobe = makeTile("MCU SYNC", v -> {
            coproc.reprobe();
            Toast.makeText(ctx, "Probing PixArt MCU (~7s)...", Toast.LENGTH_SHORT).show();
        });

        for (Button b : new Button[]{
                tileWifi, tileBt, tileTorch,
                tileDnd, tileRotate, tileRecents,
                tileHr, tileSpo2, tileTilt,
                tilePolicy, tileSyncRtc, tileReprobe}) {
            GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
            lp.width = 0;
            lp.height = 62;
            lp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            lp.setMargins(4, 4, 4, 4);
            b.setLayoutParams(lp);
            grid.addView(b);
        }
        body.addView(grid);

        // Software Volume & Brightness Sliders
        body.addView(makeVolumeControl());
        body.addView(makeBrightnessControl());

        // Brightness + Android Settings Row
        LinearLayout utilRow = new LinearLayout(ctx);
        utilRow.setOrientation(HORIZONTAL);
        utilRow.setPadding(0, 8, 0, 10);
        Button sysSettings = makePillButton("⚙ ANDROID SETTINGS", 0xFF1E293B, 0xFFCBD5E1);
        sysSettings.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        sysSettings.setOnClickListener(v -> {
            try { ctx.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception ignored) {}
        });
        utilRow.addView(sysSettings);

        Button notifPerm = makePillButton("🔔 NOTIF ACCESS", 0xFF1E293B, 0xFFFDE68A);
        LayoutParams nlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = 8;
        notifPerm.setLayoutParams(nlp);
        notifPerm.setOnClickListener(v -> {
            try { ctx.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Exception ignored) {}
        });
        utilRow.addView(notifPerm);
        body.addView(utilRow);

        // Notifications Header
        TextView nh = new TextView(ctx);
        nh.setText("NOTIFICATIONS");
        nh.setTextColor(0xFF64748B);
        nh.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        nh.setTextSize(11f);
        nh.setPadding(4, 6, 4, 6);
        body.addView(nh);

        notifContainer = new LinearLayout(ctx);
        notifContainer.setOrientation(VERTICAL);
        body.addView(notifContainer);

        scroll.addView(body);
        addView(scroll);

        refreshTiles();
        renderNotifications(DailyNotificationService.getSnapshot());
    }

    private LinearLayout makeVolumeControl() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setBackground(roundBox(0xFF131A24, 14));
        box.setPadding(12, 8, 12, 8);

        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        int maxVol = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        int curVol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 7;

        TextView lbl = new TextView(ctx);
        lbl.setText("VOLUME  " + curVol + "/" + maxVol);
        lbl.setTextColor(0xFFE2E8F0);
        lbl.setTypeface(Typeface.MONOSPACE);
        lbl.setTextSize(11f);
        box.addView(lbl);

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(maxVol);
        sb.setProgress(curVol);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && am != null) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, progress, 0);
                    int ringMax = am.getStreamMaxVolume(AudioManager.STREAM_RING);
                    am.setStreamVolume(AudioManager.STREAM_RING, (progress * ringMax) / Math.max(1, maxVol), 0);
                }
                lbl.setText("VOLUME  " + progress + "/" + maxVol);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sb);
        return box;
    }

    private LinearLayout makeBrightnessControl() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);
        box.setBackground(roundBox(0xFF131A24, 14));
        box.setPadding(12, 8, 12, 8);
        LayoutParams blp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        blp.topMargin = 8;
        box.setLayoutParams(blp);

        int curBri = 128;
        try { curBri = Settings.System.getInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS); }
        catch (Exception ignored) {}
        int curPct = Math.max(1, (curBri * 100) / 255);

        TextView lbl = new TextView(ctx);
        lbl.setText("BRIGHTNESS  " + curPct + "%");
        lbl.setTextColor(0xFFE2E8F0);
        lbl.setTypeface(Typeface.MONOSPACE);
        lbl.setTextSize(11f);
        box.addView(lbl);

        SeekBar sb = new SeekBar(ctx);
        sb.setMax(255);
        sb.setProgress(curBri);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int val = Math.max(10, progress);
                lbl.setText("BRIGHTNESS  " + ((val * 100) / 255) + "%");
                if (fromUser) {
                    if (Settings.System.canWrite(ctx)) {
                        Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                        Settings.System.putInt(ctx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, val);
                    } else {
                        new Thread(() -> agent.runSuShell("settings put system screen_brightness " + val)).start();
                    }
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(sb);
        return box;
    }

    public void updateTelemetry(CoprocClient.Telemetry t) {
        String s = String.format(Locale.US,
                "SRC:%s | HR:%d | SpO2:%d%% | STEPS:%d | BLE:%s",
                t.source.toUpperCase(Locale.US),
                t.liveHrBpm > 0 ? t.liveHrBpm : t.lastHrBpm,
                t.liveSpo2Pct > 0 ? t.liveSpo2Pct : t.lastSpo2Pct,
                t.steps,
                t.bleConnected ? "LINK" : "IDLE");
        sensorBanner.setText(s);
        refreshTiles();
    }

    public void renderNotifications(List<DailyNotificationService.NotifItem> items) {
        notifContainer.removeAllViews();
        if (items == null || items.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText(DailyNotificationService.isConnected()
                    ? "No active notifications."
                    : "Tap 🔔 NOTIF ACCESS to enable live notifications.");
            empty.setTextColor(0xFF64748B);
            empty.setTextSize(12f);
            empty.setPadding(8, 12, 8, 12);
            notifContainer.addView(empty);
            return;
        }
        for (DailyNotificationService.NotifItem item : items) {
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(VERTICAL);
            card.setBackground(roundBox(0xFF141C27, 14));
            card.setPadding(12, 10, 12, 10);
            LayoutParams clp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = 8;
            card.setLayoutParams(clp);

            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(item.title);
            tvTitle.setTextColor(0xFFF8FAFC);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setTextSize(13f);
            card.addView(tvTitle);

            TextView tvBody = new TextView(ctx);
            tvBody.setText(item.text);
            tvBody.setTextColor(0xFFCBD5E1);
            tvBody.setTextSize(12f);
            tvBody.setMaxLines(3);
            card.addView(tvBody);

            LinearLayout actions = new LinearLayout(ctx);
            actions.setOrientation(HORIZONTAL);
            actions.setPadding(0, 6, 0, 0);

            Button askBtn = makePillButton("ASK AI", 0xFF3B1D12, 0xFFFF6B2B);
            askBtn.setOnClickListener(v -> {
                if (callback != null) {
                    callback.onAskAiAbout("Summarize/help with this notification from " + item.pkg + ": " + item.title + " - " + item.text);
                }
            });
            actions.addView(askBtn);

            Button disBtn = makePillButton("DISMISS", 0xFF1E293B, 0xFF94A3B8);
            LayoutParams dlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dlp.leftMargin = 8;
            disBtn.setLayoutParams(dlp);
            disBtn.setOnClickListener(v -> DailyNotificationService.dismiss(item.key));
            actions.addView(disBtn);

            card.addView(actions);
            notifContainer.addView(card);
        }
    }

    public void refreshTiles() {
        WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        boolean wifiOn = wm != null && wm.isWifiEnabled();
        styleTile(tileWifi, "WI-FI\n" + (wifiOn ? "ON" : "OFF"), wifiOn);

        BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
        boolean btOn = ba != null && ba.isEnabled();
        styleTile(tileBt, "BT\n" + (btOn ? "ON" : "OFF"), btOn);

        styleTile(tileTorch, "TORCH\n" + (torchOn ? "ON" : "OFF"), torchOn);

        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        boolean dndOn = nm != null && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
        styleTile(tileDnd, "DND\n" + (dndOn ? "ON" : "OFF"), dndOn);

        int rot = 0;
        try { rot = Settings.System.getInt(ctx.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0); }
        catch (Exception ignored) {}
        styleTile(tileRotate, "ROTATE\n" + (rot == 1 ? "AUTO" : "LOCK"), rot == 1);

        styleTile(tileRecents, "▢\nRECENTS", false);
        styleTile(tileHr, "HR PPG\n" + (coproc.getLatest().hrEnabled ? "ON" : "OFF"), coproc.getLatest().hrEnabled);
        styleTile(tileSpo2, "SpO2\n" + (coproc.getLatest().spo2Enabled ? "ON" : "OFF"), coproc.getLatest().spo2Enabled);
        styleTile(tileTilt, "TILT\n" + (coproc.getLatest().tiltEnabled ? "ON" : "OFF"), coproc.getLatest().tiltEnabled);

        String tier = agent.getPolicyTier();
        String shortTier = "ksu_unrestricted".equals(tier) ? "KSU FULL"
                : ("confirm_root".equals(tier) ? "CONFIRM"
                : ("daily_driver".equals(tier) ? "DAILY" : "READONLY"));
        styleTile(tilePolicy, "AI MODE\n" + shortTier, "ksu_unrestricted".equals(tier));
        styleTile(tileSyncRtc, "MCU\nRTC", false);
        styleTile(tileReprobe, "MCU\n" + (coproc.getLatest().hardwareReady ? "ONLINE" : "PROBE"), coproc.getLatest().hardwareReady);
    }

    @SuppressWarnings("deprecation")
    private void toggleWifi() {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null && !wm.setWifiEnabled(!wm.isWifiEnabled())) {
                ctx.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
        } catch (Exception e) {
            ctx.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        postDelayed(this::refreshTiles, 350);
    }

    private void toggleBluetooth() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba != null) {
                if (ba.isEnabled()) ba.disable();
                else ba.enable();
                postDelayed(this::refreshTiles, 450);
                return;
            }
        } catch (Exception ignored) {}
        try {
            ctx.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
    }

    private void toggleDnd() {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.isNotificationPolicyAccessGranted()) {
                int next = (nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_ALL)
                        ? NotificationManager.INTERRUPTION_FILTER_PRIORITY
                        : NotificationManager.INTERRUPTION_FILTER_ALL;
                nm.setInterruptionFilter(next);
                refreshTiles();
                return;
            }
        } catch (Exception ignored) {}
        try {
            ctx.startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) {}
    }

    private void toggleAutoRotate() {
        int cur = 0;
        try { cur = Settings.System.getInt(ctx.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0); }
        catch (Exception ignored) {}
        int next = (cur == 1) ? 0 : 1;
        if (Settings.System.canWrite(ctx)) {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, next);
            refreshTiles();
        } else {
            new Thread(() -> {
                agent.runSuShell("settings put system accelerometer_rotation " + next);
                post(this::refreshTiles);
            }).start();
        }
    }

    private void toggleTorch() {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm != null && cm.getCameraIdList().length > 0) {
                torchOn = !torchOn;
                cm.setTorchMode(cm.getCameraIdList()[0], torchOn);
                refreshTiles();
            }
        } catch (Exception e) {
            Toast.makeText(ctx, "Torch unavailable: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void toggleHr() {
        boolean next = !coproc.getLatest().hrEnabled;
        coproc.setSensor("hr", next);
        refreshTiles();
    }

    private void toggleSpo2() {
        boolean next = !coproc.getLatest().spo2Enabled;
        coproc.setSensor("spo2", next);
        refreshTiles();
    }

    private void toggleTilt() {
        boolean next = !coproc.getLatest().tiltEnabled;
        coproc.setSensor("tilt", next);
        refreshTiles();
    }

    private Button makeTile(String text, OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setOnClickListener(l);
        return b;
    }

    private void styleTile(Button b, String label, boolean active) {
        b.setText(label);
        b.setTextColor(active ? 0xFFFFFFFF : 0xFF94A3B8);
        b.setBackground(roundBox(active ? 0xFFFF4D00 : 0xFF161F2C, 14));
    }

    private Button makePillButton(String text, int bg, int fg) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(11f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundBox(bg, 12));
        b.setPadding(14, 8, 14, 8);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        return b;
    }

    private GradientDrawable roundBox(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }
}
