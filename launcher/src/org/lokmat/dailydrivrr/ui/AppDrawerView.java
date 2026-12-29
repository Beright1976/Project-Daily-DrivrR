package org.lokmat.dailydrivrr.ui;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Swipe-Right App Drawer — Compact 3-column 480x640 drawer with ALL / DAILY / BLACK BOXX filters.
 */
public class AppDrawerView extends LinearLayout {

    public interface DrawerCallback {
        void onCloseRequested();
    }

    private static class AppEntry {
        final String label;
        final String pkg;
        final Drawable icon;
        final boolean isResearch;

        AppEntry(String label, String pkg, Drawable icon, boolean isResearch) {
            this.label = label;
            this.pkg = pkg;
            this.icon = icon;
            this.isResearch = isResearch;
        }
    }

    private final Context ctx;
    private final DrawerCallback callback;
    private final GridLayout grid;
    private final Button tabAll, tabDaily, tabBlackBoxx;
    private final List<AppEntry> allApps = new ArrayList<>();
    private String activeFilter = "all";
    private String query = "";

    public AppDrawerView(Context context, DrawerCallback cb, Runnable onRecents) {
        super(context);
        this.ctx = context;
        this.callback = cb;

        setOrientation(VERTICAL);
        setBackgroundColor(0xF7080B10);
        setPadding(14, 14, 14, 12);

        // Header (App Drawer is on the right -> Home is to the left)
        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        Button backBtn = makeChip("← HOME", 0xFF1E293B, 0xFFE2E8F0);
        backBtn.setOnClickListener(v -> { if (callback != null) callback.onCloseRequested(); });
        top.addView(backBtn);

        TextView title = new TextView(ctx);
        title.setText("  APPS");
        title.setTextColor(0xFFF8FAFC);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextSize(14f);
        title.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        top.addView(title);

        Button recBtn = makeChip("▢ RECENTS", 0xFF1E293B, 0xFFFF6B2B);
        recBtn.setOnClickListener(v -> { if (onRecents != null) onRecents.run(); });
        top.addView(recBtn);
        addView(top);

        // Filter Tabs: ALL | DAILY | BLACK BOXX
        LinearLayout tabs = new LinearLayout(ctx);
        tabs.setOrientation(HORIZONTAL);
        tabs.setPadding(0, 8, 0, 8);
        tabAll = makeChip("ALL", 0xFFFF4D00, 0xFFFFFFFF);
        tabDaily = makeChip("DAILY", 0xFF161F2C, 0xFF94A3B8);
        tabBlackBoxx = makeChip("BLACK BOXX", 0xFF161F2C, 0xFF94A3B8);
        for (Button b : new Button[]{tabAll, tabDaily, tabBlackBoxx}) {
            LayoutParams lp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(3, 0, 3, 0);
            b.setLayoutParams(lp);
            tabs.addView(b);
        }
        tabAll.setOnClickListener(v -> { activeFilter = "all"; renderGrid(); });
        tabDaily.setOnClickListener(v -> { activeFilter = "daily"; renderGrid(); });
        tabBlackBoxx.setOnClickListener(v -> { activeFilter = "blackboxx"; renderGrid(); });
        addView(tabs);

        // Compact Search Input
        EditText search = new EditText(ctx);
        search.setHint("Filter apps...");
        search.setHintTextColor(0xFF64748B);
        search.setTextColor(0xFFF8FAFC);
        search.setTextSize(13f);
        search.setSingleLine(true);
        search.setPadding(14, 8, 14, 8);
        search.setBackground(roundBox(0xFF131A24, 12));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s == null ? "" : s.toString().trim().toLowerCase(Locale.US);
                renderGrid();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        addView(search);

        // App Grid
        ScrollView scroll = new ScrollView(ctx);
        scroll.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        scroll.setPadding(0, 10, 0, 0);
        grid = new GridLayout(ctx);
        grid.setColumnCount(3);
        scroll.addView(grid);
        addView(scroll);

        reloadApps();
    }

    public void reloadApps() {
        allApps.clear();
        PackageManager pm = ctx.getPackageManager();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
        mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
        for (ResolveInfo ri : list) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(ctx.getPackageName())) continue;
            String label = String.valueOf(ri.loadLabel(pm));
            Drawable icon = ri.loadIcon(pm);
            boolean isResearch = isBlackBoxxPackage(pkg, label);
            allApps.add(new AppEntry(label, pkg, icon, isResearch));
        }
        Collections.sort(allApps, (a, b) -> a.label.compareToIgnoreCase(b.label));
        renderGrid();
    }

    private boolean isBlackBoxxPackage(String pkg, String label) {
        String p = (pkg + " " + label).toLowerCase(Locale.US);
        return p.contains("nethunter") || p.contains("offsec") || p.contains("kali")
                || p.contains("kernelsu") || p.contains("ksu") || p.contains("termux")
                || p.contains("kex") || p.contains("wireshark") || p.contains("nmap")
                || p.contains("rfanalyzer") || p.contains("sdr") || p.contains("magisk");
    }

    private void renderGrid() {
        styleTab(tabAll, "all".equals(activeFilter));
        styleTab(tabDaily, "daily".equals(activeFilter));
        styleTab(tabBlackBoxx, "blackboxx".equals(activeFilter));

        grid.removeAllViews();
        for (AppEntry app : allApps) {
            if ("daily".equals(activeFilter) && app.isResearch) continue;
            if ("blackboxx".equals(activeFilter) && !app.isResearch) continue;
            if (!query.isEmpty() && !app.label.toLowerCase(Locale.US).contains(query)
                    && !app.pkg.toLowerCase(Locale.US).contains(query)) continue;

            LinearLayout tile = new LinearLayout(ctx);
            tile.setOrientation(VERTICAL);
            tile.setGravity(Gravity.CENTER_HORIZONTAL);
            tile.setPadding(6, 10, 6, 10);
            tile.setBackground(roundBox(app.isResearch ? 0xFF1A1416 : 0xFF121822, 16));

            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = 0;
            glp.height = LayoutParams.WRAP_CONTENT;
            glp.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            glp.setMargins(5, 5, 5, 5);
            tile.setLayoutParams(glp);

            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(app.icon);
            iv.setLayoutParams(new LayoutParams(64, 64));
            tile.addView(iv);

            TextView tv = new TextView(ctx);
            tv.setText(app.label);
            tv.setTextColor(0xFFE2E8F0);
            tv.setTextSize(11f);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(0, 6, 0, 0);
            tile.addView(tv);

            tile.setOnClickListener(v -> {
                Intent launch = ctx.getPackageManager().getLaunchIntentForPackage(app.pkg);
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(launch);
                }
            });
            tile.setOnLongClickListener(v -> {
                Intent info = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + app.pkg));
                info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(info);
                return true;
            });

            grid.addView(tile);
        }
    }

    private void styleTab(Button b, boolean active) {
        b.setBackground(roundBox(active ? 0xFFFF4D00 : 0xFF161F2C, 10));
        b.setTextColor(active ? 0xFFFFFFFF : 0xFF94A3B8);
    }

    private Button makeChip(String text, int bg, int fg) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setTextColor(fg);
        b.setTextSize(11f);
        b.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        b.setBackground(roundBox(bg, 10));
        b.setPadding(10, 6, 10, 6);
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
