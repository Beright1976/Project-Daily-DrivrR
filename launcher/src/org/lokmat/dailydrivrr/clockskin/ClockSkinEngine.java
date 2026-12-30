package org.lokmat.dailydrivrr.clockskin;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Environment;
import android.util.Xml;

import org.lokmat.dailydrivrr.coproc.CoprocClient;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Standard Full-Android ClockSkin (clock_skin.xml) Engine.
 *
 * Compatible with:
 *  - Factory C17S / InsideClockSkin faces (all 19 verified arraytypes)
 *  - Community WatchFace Designer (WFD) & Universal Launcher faces in /sdcard/clockskin/
 *  - Both extracted folders and .zip packages
 *  - Built-in Tactical Daily DrivrR fallback watchface (zero external files required)
 */
public class ClockSkinEngine {

    public static class SkinEntry {
        public final String id;
        public final String title;
        public final File path; // null = built-in
        public final boolean isZip;
        public Bitmap preview;

        public SkinEntry(String id, String title, File path, boolean isZip) {
            this.id = id;
            this.title = title;
            this.path = path;
            this.isZip = isZip;
        }
    }

    public static class DrawableItem {
        public String name;
        public int centerX;
        public int centerY;
        public int rotate;     // 1=hour, 2=minute, 3=second, 4=month, 5=weekday, 6=battery
        public int mulrotate = 1;
        public float angle;
        public int direction = 1; // 1=CW, 2=CCW
        public int arraytype;
        public int range;
        public String pkg;
        public String cls;
        public Bitmap bitmap;
        public List<Bitmap> frames = new ArrayList<>();
    }

    public static class LoadedSkin {
        public final SkinEntry entry;
        public final List<DrawableItem> drawables = new ArrayList<>();
        public float baseSize = 400f; // Standard ClockSkin reference canvas (400x400 or 480x480)

        public LoadedSkin(SkinEntry entry) {
            this.entry = entry;
        }
    }

    /** Smart remapping for legacy ODM hotspots (<arraytype>100</arraytype>) */
    private static final Map<String, String> ODM_PACKAGE_REMAP = new HashMap<>();
    static {
        ODM_PACKAGE_REMAP.put("com.wiite.dbf.androidp_contacts", "com.android.dialer");
        ODM_PACKAGE_REMAP.put("com.wiite.dbf.wiitemms", "com.android.messaging");
        ODM_PACKAGE_REMAP.put("com.wiite.camera", "com.android.camera2");
        ODM_PACKAGE_REMAP.put("com.wiite.browser", "org.chromium.webview_shell");
        ODM_PACKAGE_REMAP.put("com.wiite.filemanager", "com.android.documentsui");
        ODM_PACKAGE_REMAP.put("com.sprots.wiiteer.fitness", "__OPEN_SHADE__");
        ODM_PACKAGE_REMAP.put("com.wiite.wiite_heartrate", "__TOGGLE_HR__");
        ODM_PACKAGE_REMAP.put("com.wiite.wearhealthuart", "__OPEN_SHADE__");
    }

    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private long animStartMs = System.currentTimeMillis();

    public List<SkinEntry> scanSkins(Context ctx) {
        List<SkinEntry> result = new ArrayList<>();
        result.add(new SkinEntry("builtin_tactical", "Daily DrivrR Tactical", null, false));
        result.add(new SkinEntry("builtin_r1_minimal", "R1 Signal Minimal", null, false));

        File[] roots = new File[] {
            new File(Environment.getExternalStorageDirectory(), "clockskin"),
            new File(Environment.getExternalStorageDirectory(), "ClockSkin"),
            new File("/data/local/tmp/clockskin"),
            new File(ctx.getExternalFilesDir(null), "clockskin")
        };

        for (File root : roots) {
            if (root == null || !root.isDirectory()) continue;
            File[] children = root.listFiles();
            if (children == null) continue;
            for (File child : children) {
                if (child.isDirectory() && new File(child, "clock_skin.xml").isFile()) {
                    SkinEntry se = new SkinEntry(child.getAbsolutePath(), child.getName(), child, false);
                    File prev = new File(child, "clock_skin_model.png");
                    if (prev.isFile()) se.preview = BitmapFactory.decodeFile(prev.getAbsolutePath());
                    result.add(se);
                } else if (child.isFile() && (child.getName().endsWith(".zip") || child.getName().endsWith(".clockskin"))) {
                    SkinEntry se = new SkinEntry(child.getAbsolutePath(),
                            child.getName().replace(".zip", "").replace(".clockskin", ""), child, true);
                    result.add(se);
                }
            }
        }
        return result;
    }

    public LoadedSkin loadSkin(SkinEntry entry) {
        LoadedSkin skin = new LoadedSkin(entry);
        if (entry == null || entry.path == null) return skin;

        try {
            if (entry.isZip) {
                try (ZipFile zf = new ZipFile(entry.path)) {
                    ZipEntry xmlEntry = findZipEntry(zf, "clock_skin.xml");
                    if (xmlEntry != null) {
                        String prefix = xmlEntry.getName().contains("/")
                                ? xmlEntry.getName().substring(0, xmlEntry.getName().lastIndexOf('/') + 1)
                                : "";
                        try (InputStream is = zf.getInputStream(xmlEntry)) {
                            parseClockSkinXml(is, skin, name -> loadFromZip(zf, prefix + name),
                                    name -> openStreamFromZip(zf, prefix + name));
                        }
                    }
                }
            } else {
                File xmlFile = new File(entry.path, "clock_skin.xml");
                if (xmlFile.isFile()) {
                    try (InputStream is = new FileInputStream(xmlFile)) {
                        parseClockSkinXml(is, skin, name -> {
                            File f = new File(entry.path, name);
                            return f.isFile() ? BitmapFactory.decodeFile(f.getAbsolutePath()) : null;
                        }, name -> {
                            File f = new File(entry.path, name);
                            return f.isFile() ? new FileInputStream(f) : null;
                        });
                    }
                }
            }

            // Detect reference canvas dimension from largest background drawable
            for (DrawableItem d : skin.drawables) {
                if (d.bitmap != null && d.arraytype == 0 && d.rotate == 0) {
                    int maxDim = Math.max(d.bitmap.getWidth(), d.bitmap.getHeight());
                    if (maxDim >= 360) {
                        skin.baseSize = maxDim;
                        break;
                    }
                }
            }
        } catch (Exception ignored) {}
        return skin;
    }

    private interface BitmapLoader { Bitmap load(String name); }
    private interface StreamLoader { InputStream open(String name) throws Exception; }

    private ZipEntry findZipEntry(ZipFile zf, String targetName) {
        for (ZipEntry ze : Collections.list(zf.entries())) {
            if (ze.getName().equalsIgnoreCase(targetName) || ze.getName().endsWith("/" + targetName)) {
                return ze;
            }
        }
        return null;
    }

    private Bitmap loadFromZip(ZipFile zf, String path) {
        try {
            ZipEntry ze = zf.getEntry(path);
            if (ze == null) return null;
            try (InputStream is = zf.getInputStream(ze)) {
                return BitmapFactory.decodeStream(is);
            }
        } catch (Exception e) {
            return null;
        }
    }

    private InputStream openStreamFromZip(ZipFile zf, String path) throws Exception {
        ZipEntry ze = zf.getEntry(path);
        return ze != null ? zf.getInputStream(ze) : null;
    }

    private void parseClockSkinXml(InputStream is, LoadedSkin skin,
                                   BitmapLoader bmpLoader, StreamLoader streamLoader) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(is, "UTF-8");
        DrawableItem cur = null;
        String tag = null;

        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                tag = p.getName();
                if ("drawable".equalsIgnoreCase(tag)) {
                    cur = new DrawableItem();
                }
            } else if (ev == XmlPullParser.TEXT && cur != null && tag != null) {
                String val = p.getText().trim();
                if (!val.isEmpty()) {
                    switch (tag) {
                        case "name":      cur.name = val; break;
                        case "centerX":   cur.centerX = safeInt(val, 0); break;
                        case "centerY":   cur.centerY = safeInt(val, 0); break;
                        case "rotate":    cur.rotate = safeInt(val, 0); break;
                        case "mulrotate": cur.mulrotate = safeInt(val, 1); break;
                        case "angle":     cur.angle = safeFloat(val, 0f); break;
                        case "direction": cur.direction = safeInt(val, 1); break;
                        case "arraytype": cur.arraytype = safeInt(val, 0); break;
                        case "range":     cur.range = safeInt(val, 0); break;
                        case "pkg":       cur.pkg = val; break;
                        case "cls":       cur.cls = val; break;
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                if ("drawable".equalsIgnoreCase(p.getName()) && cur != null) {
                    if (cur.name != null) {
                        if (cur.name.endsWith(".xml")) {
                            loadArrayFrames(cur, bmpLoader, streamLoader);
                        } else {
                            cur.bitmap = bmpLoader.load(cur.name);
                        }
                    }
                    skin.drawables.add(cur);
                    cur = null;
                }
                tag = null;
            }
            ev = p.next();
        }
    }

    private void loadArrayFrames(DrawableItem item, BitmapLoader bmpLoader, StreamLoader streamLoader) {
        try (InputStream is = streamLoader.open(item.name)) {
            if (is == null) return;
            XmlPullParser p = Xml.newPullParser();
            p.setInput(is, "UTF-8");
            int ev = p.getEventType();
            String tag = null;
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) tag = p.getName();
                else if (ev == XmlPullParser.TEXT && "image".equalsIgnoreCase(tag)) {
                    String imgName = p.getText().trim();
                    if (!imgName.isEmpty()) {
                        Bitmap b = bmpLoader.load(imgName);
                        if (b != null) item.frames.add(b);
                    }
                } else if (ev == XmlPullParser.END_TAG) tag = null;
                ev = p.next();
            }
        } catch (Exception ignored) {}
    }

    public String hitTestHotspot(LoadedSkin skin, float touchX, float touchY, int viewW, int viewH) {
        if (skin == null || skin.entry == null || skin.entry.path == null || skin.drawables.isEmpty()) {
            // Built-in Tactical / R1 watchface direct tap zones
            if (viewH > 0 && viewW > 0) {
                float ny = touchY / (float) viewH;
                float nx = touchX / (float) viewW;
                if (ny >= 0.54f && ny <= 0.74f) {
                    if (nx < 0.35f) return "__TOGGLE_HR__";
                    if (nx < 0.66f) return "__TOGGLE_SPO2__";
                    return "__OPEN_SHADE__";
                }
                if (ny >= 0.76f && ny <= 0.90f) {
                    return "__OPEN_AI__"; // Big orange AI status pill
                }
                if (ny > 0.90f) {
                    if (nx < 0.34f) return "__OPEN_AI__";
                    if (nx > 0.66f) return "__OPEN_DRAWER__";
                    return "__OPEN_SHADE__";
                }
            }
            return null;
        }
        float scale = Math.min(viewW, viewH) / skin.baseSize;
        float cx = viewW * 0.5f;
        float cy = viewH * 0.5f;
        for (int i = skin.drawables.size() - 1; i >= 0; i--) {
            DrawableItem d = skin.drawables.get(i);
            if (d.arraytype == 100 && d.pkg != null && !d.pkg.isEmpty()) {
                float hx = cx + d.centerX * scale;
                float hy = cy + d.centerY * scale;
                float r = Math.max(d.range > 0 ? d.range : 28, 28) * scale;
                float dx = touchX - hx;
                float dy = touchY - hy;
                if (dx * dx + dy * dy <= r * r) {
                    String remapped = ODM_PACKAGE_REMAP.get(d.pkg);
                    return remapped != null ? remapped : d.pkg;
                }
            }
        }
        return null;
    }

    public void render(Canvas canvas, int w, int h, LoadedSkin skin,
                       CoprocClient.Telemetry tel, int batteryPct, boolean charging,
                       int notifCount, String aiProviderLabel, String policyTier) {
        canvas.drawColor(0xFF080A0D);
        if (skin == null || skin.entry == null || skin.entry.path == null || skin.drawables.isEmpty()) {
            String id = (skin != null && skin.entry != null) ? skin.entry.id : "builtin_tactical";
            if ("builtin_r1_minimal".equals(id)) {
                renderBuiltInR1Minimal(canvas, w, h, tel, batteryPct, charging, notifCount, aiProviderLabel);
            } else {
                renderBuiltInTactical(canvas, w, h, tel, batteryPct, charging, notifCount, aiProviderLabel, policyTier);
            }
            return;
        }
        renderClockSkin(canvas, w, h, skin, tel, batteryPct);
    }

    private void renderClockSkin(Canvas canvas, int w, int h, LoadedSkin skin,
                                 CoprocClient.Telemetry tel, int batteryPct) {
        Calendar cal = Calendar.getInstance();
        int hour24 = cal.get(Calendar.HOUR_OF_DAY);
        int hour12 = cal.get(Calendar.HOUR);
        int min = cal.get(Calendar.MINUTE);
        int sec = cal.get(Calendar.SECOND);
        int ms = cal.get(Calendar.MILLISECOND);
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        int dow = cal.get(Calendar.DAY_OF_WEEK) - 1; // 0=Sun..6=Sat

        float scale = Math.min(w, h) / skin.baseSize;
        float cx = w * 0.5f;
        float cy = h * 0.5f;

        for (DrawableItem d : skin.drawables) {
            if (d.arraytype == 100) continue; // hotspot only
            float px = cx + d.centerX * scale;
            float py = cy + d.centerY * scale;

            if (!d.frames.isEmpty()) {
                renderArrayDrawable(canvas, d, px, py, scale, hour24, min, sec, month, day, dow, batteryPct, tel);
                continue;
            }
            if (d.bitmap == null) continue;

            float deg = d.angle;
            float mul = d.mulrotate == 0 ? 1f : (d.mulrotate > 0 ? d.mulrotate : (1f / Math.abs(d.mulrotate)));
            float dir = (d.direction == 2) ? -1f : 1f;
            if (d.rotate == 1) {
                deg += dir * ((hour12 + min / 60f) * 30f) * mul;
            } else if (d.rotate == 2) {
                deg += dir * ((min + sec / 60f) * 6f) * mul;
            } else if (d.rotate == 3) {
                deg += dir * ((sec + ms / 1000f) * 6f) * mul;
            } else if (d.rotate == 4) {
                deg += dir * ((month - 1) * 30f) * mul;
            } else if (d.rotate == 5) {
                deg += dir * (dow * (360f / 7f)) * mul;
            } else if (d.rotate == 6) {
                deg += dir * (batteryPct * 3.6f) * mul;
            }

            canvas.save();
            canvas.translate(px, py);
            if (deg != 0f) canvas.rotate(deg);
            canvas.scale(scale, scale);
            canvas.drawBitmap(d.bitmap, -d.bitmap.getWidth() * 0.5f, -d.bitmap.getHeight() * 0.5f, bmpPaint);
            canvas.restore();
        }
    }

    private void renderArrayDrawable(Canvas canvas, DrawableItem d, float px, float py, float scale,
                                     int hour24, int min, int sec, int month, int day, int dow,
                                     int batteryPct, CoprocClient.Telemetry tel) {
        int n = d.frames.size();
        if (n == 0) return;

        // Multi-digit numeric arrays vs single-index frames
        switch (d.arraytype) {
            case 1: // Year/Month/Day or single digit
            case 2: // Month (1-12)
                drawSingleFrame(canvas, d.frames, (month - 1) % n, px, py, scale);
                break;
            case 4: // Day (1-31)
                drawNumberFrames(canvas, d.frames, day, 2, px, py, scale);
                break;
            case 5: // Weekday (0-6)
                drawSingleFrame(canvas, d.frames, dow % n, px, py, scale);
                break;
            case 6: // Hour:Min or Hour (2 digits)
                drawNumberFrames(canvas, d.frames, hour24, 2, px, py, scale);
                break;
            case 7: // Hour tens/units
                drawNumberFrames(canvas, d.frames, hour24, 2, px, py, scale);
                break;
            case 8: // Minute (2 digits)
                drawNumberFrames(canvas, d.frames, min, 2, px, py, scale);
                break;
            case 9: // Second (2 digits)
                drawNumberFrames(canvas, d.frames, sec, 2, px, py, scale);
                break;
            case 10: // Weather / AM-PM
                drawSingleFrame(canvas, d.frames, (hour24 >= 12 ? 1 : 0) % n, px, py, scale);
                break;
            case 11: // Steps
                drawNumberFrames(canvas, d.frames, tel != null ? tel.steps : 0, 1, px, py, scale);
                break;
            case 12: // Heart Rate
                int hr = tel != null ? (tel.liveHrBpm > 0 ? tel.liveHrBpm : tel.lastHrBpm) : 0;
                drawNumberFrames(canvas, d.frames, hr, 1, px, py, scale);
                break;
            case 13: // Battery %
                if (n <= 10) drawNumberFrames(canvas, d.frames, batteryPct, 1, px, py, scale);
                else drawSingleFrame(canvas, d.frames, Math.min(n - 1, (batteryPct * n) / 101), px, py, scale);
                break;
            case 14: // Calories
                drawNumberFrames(canvas, d.frames, tel != null ? tel.calories : 0, 1, px, py, scale);
                break;
            case 16: // Distance
                drawNumberFrames(canvas, d.frames, tel != null ? tel.distance : 0, 1, px, py, scale);
                break;
            case 62: // Animated loop
                long elapsed = System.currentTimeMillis() - animStartMs;
                int fps = Math.max(1, Math.abs(d.mulrotate) * 3);
                int idx = (int) ((elapsed * fps / 1000L) % n);
                drawSingleFrame(canvas, d.frames, idx, px, py, scale);
                break;
            default:
                drawSingleFrame(canvas, d.frames, 0, px, py, scale);
                break;
        }
    }

    private void drawSingleFrame(Canvas c, List<Bitmap> frames, int idx, float px, float py, float scale) {
        Bitmap b = frames.get(Math.max(0, Math.min(idx, frames.size() - 1)));
        c.save();
        c.translate(px, py);
        c.scale(scale, scale);
        c.drawBitmap(b, -b.getWidth() * 0.5f, -b.getHeight() * 0.5f, bmpPaint);
        c.restore();
    }

    private void drawNumberFrames(Canvas c, List<Bitmap> frames, int value, int minDigits, float px, float py, float scale) {
        String s = String.format(Locale.US, "%0" + minDigits + "d", Math.max(0, value));
        float totalW = 0f;
        for (int i = 0; i < s.length(); i++) {
            int digit = s.charAt(i) - '0';
            if (digit >= 0 && digit < frames.size()) totalW += frames.get(digit).getWidth() * scale;
        }
        float curX = px - totalW * 0.5f;
        for (int i = 0; i < s.length(); i++) {
            int digit = s.charAt(i) - '0';
            if (digit >= 0 && digit < frames.size()) {
                Bitmap b = frames.get(digit);
                c.save();
                c.translate(curX + b.getWidth() * scale * 0.5f, py);
                c.scale(scale, scale);
                c.drawBitmap(b, -b.getWidth() * 0.5f, -b.getHeight() * 0.5f, bmpPaint);
                c.restore();
                curX += b.getWidth() * scale;
            }
        }
    }

    private void renderBuiltInTactical(Canvas c, int w, int h, CoprocClient.Telemetry tel,
                                       int batteryPct, boolean charging, int notifCount,
                                       String aiLabel, String policyTier) {
        Calendar cal = Calendar.getInstance();
        String timeStr = new SimpleDateFormat("HH:mm", Locale.US).format(cal.getTime());
        String secStr = new SimpleDateFormat("ss", Locale.US).format(cal.getTime());
        String dateStr = new SimpleDateFormat("EEE, MMM d", Locale.US).format(cal.getTime()).toUpperCase(Locale.US);

        // Subtle outer border frame
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(0xFF1C2330);
        c.drawRoundRect(new RectF(14, 14, w - 14, h - 14), 28, 28, paint);

        // Top status pill: Battery + Coprocessor + Notifications
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(w * 0.044f);
        paint.setColor(batteryPct <= 20 ? 0xFFFF3B30 : 0xFF34D399);
        c.drawText((charging ? "⚡" : "BAT ") + batteryPct + "%", 34, 58, paint);

        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setColor(tel != null && tel.hardwareReady ? 0xFF38BDF8 : 0xFF94A3B8);
        String mcuTag = (tel != null && tel.hardwareReady)
                ? (tel.bleConnected ? "MCU·BLE" : "MCU·OK")
                : "SENS·STD";
        c.drawText(mcuTag, w - 34, 58, paint);

        // Center Hero Clock
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        paint.setTextSize(w * 0.255f);
        paint.setColor(0xFFF8FAFC);
        c.drawText(timeStr, w * 0.47f, h * 0.40f, paint);

        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(w * 0.082f);
        paint.setColor(0xFFFF4D00);
        c.drawText(secStr, w * 0.79f, h * 0.40f, paint);

        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(w * 0.05f);
        paint.setColor(0xFF94A3B8);
        c.drawText(dateStr, w * 0.5f, h * 0.485f, paint);

        // Biometric & Activity Complication Cards (HR | SpO2 | STEPS)
        float cardTop = h * 0.55f;
        float cardBot = h * 0.73f;
        float pad = 26f;
        float gap = 12f;
        float cardW = (w - pad * 2 - gap * 2) / 3f;

        int hr = tel != null ? (tel.liveHrBpm > 0 ? tel.liveHrBpm : tel.lastHrBpm) : 0;
        int spo2 = tel != null ? (tel.liveSpo2Pct > 0 ? tel.liveSpo2Pct : tel.lastSpo2Pct) : 0;
        int steps = tel != null ? tel.steps : 0;
        boolean hrOn = tel != null && tel.hrEnabled;
        boolean spo2On = tel != null && tel.spo2Enabled;

        drawComplicationCard(c, pad, cardTop, pad + cardW, cardBot,
                hrOn ? "● HR" : "HR", hr > 0 ? String.valueOf(hr) : (hrOn ? "..." : "--"),
                hrOn ? (tel.onWrist ? "LOCK" : "SCAN") : "BPM", 0xFFFB7185, hrOn);
        drawComplicationCard(c, pad + cardW + gap, cardTop, pad + cardW * 2 + gap, cardBot,
                spo2On ? "● SpO2" : "SpO2", spo2 > 0 ? spo2 + "%" : (spo2On ? "..." : "--"),
                spo2On ? (tel.onWrist ? "LOCK" : "SCAN") : "O2", 0xFF38BDF8, spo2On);
        drawComplicationCard(c, pad + (cardW + gap) * 2, cardTop, w - pad, cardBot,
                "STEPS", String.valueOf(steps), "TODAY", 0xFF34D399, false);

        // Bottom R1 AI + Swipe Navigation Hints
        float pillTop = h * 0.78f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF141A23);
        c.drawRoundRect(new RectF(pad, pillTop, w - pad, pillTop + h * 0.095f), 20, 20, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(0x66FF4D00);
        c.drawRoundRect(new RectF(pad, pillTop, w - pad, pillTop + h * 0.095f), 20, 20, paint);

        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(w * 0.038f);
        paint.setColor(0xFFFF6B2B);
        String aiTag = (aiLabel != null ? aiLabel : "AI READY") + "  •  " + (policyTier != null ? policyTier.toUpperCase(Locale.US) : "KSU");
        c.drawText(aiTag, w * 0.5f, pillTop + h * 0.06f, paint);

        // Subtle directional cues for 4-way watch launcher
        paint.setTextSize(w * 0.033f);
        paint.setColor(0xFF64748B);
        c.drawText("← AI AGENT    ▲ SHADE (" + notifCount + ")    APPS →", w * 0.5f, h - 26, paint);
    }

    private void renderBuiltInR1Minimal(Canvas c, int w, int h, CoprocClient.Telemetry tel,
                                        int batteryPct, boolean charging, int notifCount, String aiLabel) {
        c.drawColor(0xFF000000);
        Calendar cal = Calendar.getInstance();
        String hrStr = new SimpleDateFormat("HH", Locale.US).format(cal.getTime());
        String mnStr = new SimpleDateFormat("mm", Locale.US).format(cal.getTime());

        // Giant Rabbit-R1 Signal Orange + White stacked clock
        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        paint.setTextSize(w * 0.36f);
        paint.setColor(0xFFFFFFFF);
        c.drawText(hrStr, w * 0.5f, h * 0.38f, paint);
        paint.setColor(0xFFFF4D00);
        c.drawText(mnStr, w * 0.5f, h * 0.67f, paint);

        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize(w * 0.042f);
        paint.setColor(0xFFCBD5E1);
        int steps = tel != null ? tel.steps : 0;
        c.drawText((charging ? "⚡" : "") + batteryPct + "%  •  " + steps + " STEPS  •  " + notifCount + " MSG", w * 0.5f, h * 0.82f, paint);

        paint.setTextSize(w * 0.034f);
        paint.setColor(0xFF64748B);
        c.drawText("SWIPE LEFT FOR " + (aiLabel != null ? aiLabel.toUpperCase(Locale.US) : "AI"), w * 0.5f, h * 0.92f, paint);
    }

    private void drawComplicationCard(Canvas c, float l, float t, float r, float b,
                                      String label, String val, String unit, int accent, boolean active) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(active ? 0xFF1D1720 : 0xFF121822);
        c.drawRoundRect(new RectF(l, t, r, b), 18, 18, paint);
        if (active) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.5f);
            paint.setColor(accent);
            c.drawRoundRect(new RectF(l, t, r, b), 18, 18, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        float cx = (l + r) * 0.5f;
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize((r - l) * 0.16f);
        paint.setColor(accent);
        c.drawText(label, cx, t + (b - t) * 0.28f, paint);

        paint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        paint.setTextSize((r - l) * 0.28f);
        paint.setColor(0xFFF8FAFC);
        c.drawText(val, cx, t + (b - t) * 0.66f, paint);

        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextSize((r - l) * 0.13f);
        paint.setColor(0xFF64748B);
        c.drawText(unit, cx, t + (b - t) * 0.88f, paint);
    }

    private static int safeInt(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }

    private static float safeFloat(String s, float def) {
        try { return Float.parseFloat(s); } catch (Exception e) { return def; }
    }
}
