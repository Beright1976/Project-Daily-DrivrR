package org.lokmat.dailydrivrr;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.os.BatteryManager;
import android.os.Bundle;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.lokmat.dailydrivrr.ai.AgentBridge;
import org.lokmat.dailydrivrr.clockskin.ClockSkinEngine;
import org.lokmat.dailydrivrr.coproc.CoprocClient;
import org.lokmat.dailydrivrr.ui.AiAgentView;
import org.lokmat.dailydrivrr.ui.AppDrawerView;
import org.lokmat.dailydrivrr.ui.DailyNotificationService;
import org.lokmat.dailydrivrr.ui.QuickShadeView;
import org.lokmat.dailydrivrr.ui.WatchFaceView;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Project Daily DrivrR — Dual-Device Watchface & R1 AI Home Launcher
 * Targets: LOKMAT APPLLP 5 MAX (C17S, API 29) & LOKMAT APPLLP 9 MAX (API 35)
 *
 * Navigation on Watchface (Center):
 *   Swipe Up    -> Notifications, Shade & Quick Tiles
 *   Swipe Right -> App Drawer
 *   Swipe Left  -> Rabbit R1-Inspired AI Agent Interface
 *   Long Press  -> ClockSkin Watchface Switcher (/sdcard/clockskin + built-in)
 */
public class MainActivity extends Activity {

    private static final int REQ_VOICE = 1001;
    private static final int REQ_CAMERA = 1002;
    private static final int REQ_PERMS = 1003;
    private static final String PREF_SKIN_ID = "selected_clockskin_id";

    private enum Pane { HOME, SHADE, DRAWER, AI }

    private FrameLayout root;
    private ClockSkinEngine skinEngine;
    private CoprocClient coprocClient;
    private AgentBridge agentBridge;

    private WatchFaceView watchFaceView;
    private QuickShadeView shadeView;
    private AppDrawerView drawerView;
    private AiAgentView aiView;

    private GestureDetector gestureDetector;
    private Pane currentPane = Pane.HOME;
    private int batteryPct = 100;
    private boolean charging = false;
    private int notifCount = 0;

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (level >= 0 && scale > 0) batteryPct = (level * 100) / scale;
            charging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL);
            pushWatchState();
        }
    };

    private final CoprocClient.Listener coprocListener = tel -> {
        pushWatchState();
        if (shadeView != null) shadeView.updateTelemetry(tel);
    };

    private final DailyNotificationService.Listener notifListener = items -> {
        notifCount = items != null ? items.size() : 0;
        runOnUiThread(() -> {
            pushWatchState();
            if (shadeView != null) shadeView.renderNotifications(items);
        });
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        skinEngine = new ClockSkinEngine();
        coprocClient = new CoprocClient(this);
        agentBridge = new AgentBridge(this, coprocClient);

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF080A0D);

        // 1. Center Watchface
        watchFaceView = new WatchFaceView(this, skinEngine);
        watchFaceView.setActionListener(new WatchFaceView.ActionListener() {
            @Override
            public void onHotspotPackage(String pkg) {
                if ("__OPEN_SHADE__".equals(pkg)) {
                    showPane(Pane.SHADE);
                } else if ("__OPEN_AI__".equals(pkg)) {
                    showPane(Pane.AI);
                } else if ("__OPEN_DRAWER__".equals(pkg)) {
                    showPane(Pane.DRAWER);
                } else if ("__TOGGLE_HR__".equals(pkg)) {
                    boolean next = !coprocClient.getLatest().hrEnabled;
                    coprocClient.setSensor("hr", next);
                    Toast.makeText(MainActivity.this, "HR PPG " + (next ? "ON (wear wrist 15s)" : "OFF"), Toast.LENGTH_SHORT).show();
                } else if ("__TOGGLE_SPO2__".equals(pkg)) {
                    boolean next = !coprocClient.getLatest().spo2Enabled;
                    coprocClient.setSensor("spo2", next);
                    Toast.makeText(MainActivity.this, "SpO2 " + (next ? "ON (hold still 20s)" : "OFF"), Toast.LENGTH_SHORT).show();
                } else {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(launch);
                    }
                }
            }

            @Override
            public void onLongPressWatchFace() {
                showSkinPicker();
            }
        });

        // 2. Swipe-Up Notification Shade & Quick Tiles
        shadeView = new QuickShadeView(this, coprocClient, agentBridge, new QuickShadeView.ShadeCallback() {
            @Override public void onCloseRequested() { showPane(Pane.HOME); }
            @Override public void onOpenRecentsRequested() { openRecents(); }
            @Override public void onAskAiAbout(String text) {
                showPane(Pane.AI);
                aiView.submitPrompt(text);
            }
            @Override public void onPolicyChanged(String newPolicy) {
                pushWatchState();
                aiView.refreshStatus();
            }
        });
        shadeView.setVisibility(View.GONE);

        // 3. Swipe-Right (pull right page) App Drawer
        drawerView = new AppDrawerView(this, () -> showPane(Pane.HOME), this::openRecents);
        drawerView.setVisibility(View.GONE);

        // 4. Swipe-Left R1 AI Agent View
        aiView = new AiAgentView(this, agentBridge, new AiAgentView.AiCallback() {
            @Override public void onCloseRequested() { showPane(Pane.HOME); }
            @Override public void onVoiceCaptureRequested() { launchVoiceCapture(); }
            @Override public void onCameraVisionRequested() { launchCameraVision(); }
            @Override public void onProviderOrPolicyChanged() {
                pushWatchState();
                shadeView.refreshTiles();
            }
        });
        aiView.setVisibility(View.GONE);

        FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        root.addView(watchFaceView, full);
        root.addView(shadeView, full);
        root.addView(drawerView, full);
        root.addView(aiView, full);
        setContentView(root);

        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            private static final int SWIPE_MIN_DIST = 55;
            private static final int SWIPE_MIN_VEL = 50;

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();

                if (currentPane == Pane.HOME) {
                    if (Math.abs(dy) > Math.abs(dx) && dy < -SWIPE_MIN_DIST && Math.abs(vy) > SWIPE_MIN_VEL) {
                        showPane(Pane.SHADE); // Swipe Up -> Shade & Quick Tiles
                        return true;
                    }
                    if (Math.abs(dx) > Math.abs(dy) && (Math.abs(vx) > SWIPE_MIN_VEL || Math.abs(dx) > 95)) {
                        if (dx < -SWIPE_MIN_DIST) {
                            showPane(Pane.DRAWER); // Pull right page in (finger R->L) -> App Drawer on Right
                            return true;
                        } else if (dx > SWIPE_MIN_DIST) {
                            showPane(Pane.AI); // Pull left page in (finger L->R) -> AI Interface on Left
                            return true;
                        }
                    }
                }
                return false;
            }
        });

        // Prevent Android 10 edge-back gesture from stealing horizontal watchface swipes
        watchFaceView.post(() -> {
            int w = watchFaceView.getWidth();
            int h = watchFaceView.getHeight();
            if (w > 0 && h > 0) {
                List<android.graphics.Rect> rects = new ArrayList<>();
                rects.add(new android.graphics.Rect(0, h / 4, w, (h * 3) / 4));
                watchFaceView.setSystemGestureExclusionRects(rects);
            }
        });

        loadSavedClockSkin();
        requestEssentialPermissions();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (currentPane == Pane.HOME) {
            gestureDetector.onTouchEvent(ev);
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        coprocClient.addListener(coprocListener);
        coprocClient.start();
        DailyNotificationService.addListener(notifListener);
        watchFaceView.startRendering();
        aiView.refreshStatus();
        shadeView.refreshTiles();
        pushWatchState();
    }

    @Override
    protected void onPause() {
        super.onPause();
        watchFaceView.stopRendering();
        coprocClient.removeListener(coprocListener);
        DailyNotificationService.removeListener(notifListener);
        try { unregisterReceiver(batteryReceiver); } catch (Exception ignored) {}
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        coprocClient.stop();
        aiView.shutdown();
    }

    @Override
    public void onBackPressed() {
        if (currentPane != Pane.HOME) {
            showPane(Pane.HOME);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        showPane(Pane.HOME);
    }

    private void openRecents() {
        new Thread(() -> {
            String res = agentBridge.runSuShell("input keyevent KEYCODE_APP_SWITCH");
            if (res.startsWith("su error")) {
                runOnUiThread(() -> Toast.makeText(this, "Recents requires KSU root or Power double-tap", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void showPane(Pane target) {
        currentPane = target;
        watchFaceView.setVisibility(target == Pane.HOME ? View.VISIBLE : View.GONE);
        shadeView.setVisibility(target == Pane.SHADE ? View.VISIBLE : View.GONE);
        drawerView.setVisibility(target == Pane.DRAWER ? View.VISIBLE : View.GONE);
        aiView.setVisibility(target == Pane.AI ? View.VISIBLE : View.GONE);
        if (target == Pane.SHADE) shadeView.refreshTiles();
        if (target == Pane.DRAWER) drawerView.reloadApps();
        if (target == Pane.AI) aiView.refreshStatus();
    }

    private void pushWatchState() {
        watchFaceView.updateState(
                coprocClient.getLatest(),
                batteryPct,
                charging,
                notifCount,
                agentBridge.getActiveProviderLabel(),
                agentBridge.getPolicyTier());
    }

    private void loadSavedClockSkin() {
        SharedPreferences sp = getSharedPreferences("daily_drivrr_ui", MODE_PRIVATE);
        String savedId = sp.getString(PREF_SKIN_ID, "builtin_tactical");
        List<ClockSkinEngine.SkinEntry> skins = skinEngine.scanSkins(this);
        ClockSkinEngine.SkinEntry chosen = skins.get(0);
        for (ClockSkinEngine.SkinEntry s : skins) {
            if (s.id.equals(savedId)) { chosen = s; break; }
        }
        watchFaceView.setLoadedSkin(skinEngine.loadSkin(chosen));
    }

    private void showSkinPicker() {
        List<ClockSkinEngine.SkinEntry> skins = skinEngine.scanSkins(this);
        String[] titles = new String[skins.size()];
        for (int i = 0; i < skins.size(); i++) {
            ClockSkinEngine.SkinEntry s = skins.get(i);
            titles[i] = (s.path == null ? "★ " : "⌚ ") + s.title;
        }
        new AlertDialog.Builder(this)
                .setTitle("ClockSkin Watchface (/sdcard/clockskin)")
                .setItems(titles, (d, which) -> {
                    ClockSkinEngine.SkinEntry chosen = skins.get(which);
                    getSharedPreferences("daily_drivrr_ui", MODE_PRIVATE)
                            .edit().putString(PREF_SKIN_ID, chosen.id).apply();
                    watchFaceView.setLoadedSkin(skinEngine.loadSkin(chosen));
                })
                .show();
    }

    private void launchVoiceCapture() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Daily DrivrR AI...");
            startActivityForResult(intent, REQ_VOICE);
        } catch (Exception e) {
            Toast.makeText(this, "No Android STT service installed — type command or install offline voice pack.", Toast.LENGTH_LONG).show();
        }
    }

    private void launchCameraVision() {
        try {
            Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            startActivityForResult(cam, REQ_CAMERA);
        } catch (Exception e) {
            Toast.makeText(this, "Camera capture unavailable: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_VOICE) {
            ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty()) {
                aiView.submitPrompt(matches.get(0));
            }
        } else if (req == REQ_CAMERA && data.getExtras() != null) {
            Bitmap bmp = (Bitmap) data.getExtras().get("data");
            if (bmp != null) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.JPEG, 78, baos);
                String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                aiView.attachVisionImage(b64);
            }
        }
    }

    private void requestEssentialPermissions() {
        String[] want = new String[] {
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.READ_EXTERNAL_STORAGE
        };
        List<String> missing = new ArrayList<>();
        for (String p : want) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
        }
    }
}
