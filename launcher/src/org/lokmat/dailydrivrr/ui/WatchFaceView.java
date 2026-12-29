package org.lokmat.dailydrivrr.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import org.lokmat.dailydrivrr.clockskin.ClockSkinEngine;
import org.lokmat.dailydrivrr.coproc.CoprocClient;

/**
 * Center Home Screen — Renders standard ClockSkin faces (or built-in Tactical / R1 faces)
 * at smooth frame pacing with hotspot tap support and long-press face switcher.
 */
public class WatchFaceView extends View {

    public interface ActionListener {
        void onHotspotPackage(String pkg);
        void onLongPressWatchFace();
    }

    private final ClockSkinEngine engine;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ClockSkinEngine.LoadedSkin loadedSkin;
    private CoprocClient.Telemetry telemetry;
    private int batteryPct = 100;
    private boolean charging = false;
    private int notifCount = 0;
    private String aiProviderLabel = "NVIDIA NIM";
    private String policyTier = "confirm_root";
    private ActionListener actionListener;
    private boolean running = false;

    private float downX, downY;
    private boolean longPressFired = false;
    private final Runnable longPressTask = () -> {
        longPressFired = true;
        if (actionListener != null) actionListener.onLongPressWatchFace();
    };

    private final Runnable tickTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            invalidate();
            // 16ms if animated ClockSkin, otherwise 250ms smooth seconds
            boolean hasAnim = loadedSkin != null && loadedSkin.entry != null && loadedSkin.entry.path != null;
            handler.postDelayed(this, hasAnim ? 50 : 250);
        }
    };

    public WatchFaceView(Context context, ClockSkinEngine engine) {
        super(context);
        this.engine = engine;
    }

    public void setActionListener(ActionListener listener) {
        this.actionListener = listener;
    }

    public void setLoadedSkin(ClockSkinEngine.LoadedSkin skin) {
        this.loadedSkin = skin;
        invalidate();
    }

    public void updateState(CoprocClient.Telemetry tel, int bat, boolean chg,
                            int notifs, String aiLabel, String policy) {
        this.telemetry = tel;
        this.batteryPct = bat;
        this.charging = chg;
        this.notifCount = notifs;
        this.aiProviderLabel = aiLabel;
        this.policyTier = policy;
        invalidate();
    }

    public void startRendering() {
        if (running) return;
        running = true;
        handler.post(tickTask);
    }

    public void stopRendering() {
        running = false;
        handler.removeCallbacks(tickTask);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        engine.render(canvas, getWidth(), getHeight(), loadedSkin,
                telemetry, batteryPct, charging, notifCount, aiProviderLabel, policyTier);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX();
                downY = event.getY();
                longPressFired = false;
                handler.postDelayed(longPressTask, 550);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(event.getX() - downX, event.getY() - downY) > 18f) {
                    handler.removeCallbacks(longPressTask);
                }
                return true;
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPressTask);
                if (!longPressFired && Math.hypot(event.getX() - downX, event.getY() - downY) < 20f) {
                    String pkg = engine.hitTestHotspot(loadedSkin, event.getX(), event.getY(), getWidth(), getHeight());
                    if (pkg != null && actionListener != null) {
                        actionListener.onHotspotPackage(pkg);
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressTask);
                return true;
        }
        return super.onTouchEvent(event);
    }
}
