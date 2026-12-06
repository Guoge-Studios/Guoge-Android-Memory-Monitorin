package com.ges.gamm.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.DynamicDrawableSpan;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import com.ges.gamm.R;
import com.ges.gamm.access.Access;
import com.ges.gamm.freeze.FreezeRepository;
import com.ges.gamm.memory.MemoryData;
import com.ges.gamm.memory.MemoryData.Process;
import com.ges.gamm.memory.MemoryData.Snapshot;
import com.ges.gamm.memory.MemoryRepository;
import com.ges.gamm.memory.ProcessCsv;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int EXPORT_REQUEST = 17;
    private static final int PROCESS_EXPORT_REQUEST = 18;
    private static final int[] SAMPLE_SECONDS = {5, 10, 30};
    private static final int PAGE_SIZE = 35;
    private static final int[] NAV_ICONS = {R.drawable.ic_dashboard, R.drawable.ic_processes,
            R.drawable.ic_freeze, R.drawable.ic_history, R.drawable.ic_settings};
    private static final String[] NAV_LABELS = {"概览", "进程", "冻结", "日志", "设置"};
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Float> trend = new ArrayList<>();
    private final Set<String> selected = new LinkedHashSet<>();
    private final Runnable tick = () -> requestSample(false);

    private Palette palette;
    private Access access;
    private MemoryRepository memory;
    private FreezeRepository freezes;
    private LinearLayout shell, nav, page, dynamic;
    private ScrollView scroll;
    private TextView accessChip;
    private Snapshot snapshot, processSample;
    private SharedPreferences preferences;
    private boolean professional, showAlerts, animatePages;
    private int sampleChoice;
    private boolean candidatesLoaded, candidateReadFailed;
    private String journalError = "";
    private File pendingProcessCsv;
    private boolean capturingExport;
    private FreezeRepository.Overview overview;
    private int tab, processFilter, processLimit = PAGE_SIZE, freezeLimit = PAGE_SIZE;
    private String processQuery = "", freezeQuery = "", freezeStatus = "";
    private boolean byPss = true, destroyed, resumed, sampling, resample, working, authorizing;
    private boolean readingJournal, refreshJournal;
    private long lastProcessSample;
    private Access.Mode observedMode = Access.Mode.LOCAL;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            tab = state.getInt("tab");
            String pending = state.getString("process_csv");
            if (pending != null) pendingProcessCsv = new File(getCacheDir(), pending);
        }
        preferences = getSharedPreferences("display", MODE_PRIVATE);
        professional = preferences.getBoolean("professional", false);
        showAlerts = preferences.getBoolean("alerts", true);
        animatePages = preferences.getBoolean("animations", true);
        byPss = preferences.getBoolean("sort_pss", true);
        sampleChoice = Math.max(0, Math.min(SAMPLE_SECONDS.length - 1, preferences.getInt("interval", 0)));
        palette = new Palette(this);
        access = new Access(this, () -> handler.post(this::onAccessChanged));
        memory = new MemoryRepository(getApplicationContext(), access);
        freezes = new FreezeRepository(getApplicationContext(), access);
        buildShell();
        showPage(false);
        if (state != null) {
            String savedMode = state.getString("mode");
            if (Access.Mode.ADB.name().equals(savedMode)) {
                WORK.execute(() -> handler.post(() -> {
                    if (!destroyed) access.chooseAdb();
                }));
            } else if (Access.Mode.ROOT.name().equals(savedMode)) {
                requestRoot();
            }
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("tab", tab);
        state.putString("mode", access.mode().name());
        if (pendingProcessCsv != null) state.putString("process_csv", pendingProcessCsv.getName());
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        requestSample(false);
        if (isJournalPage()) requestJournal();
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        // Keep the selected transport alive until any in-flight operation is journaled.
        WORK.execute(() -> {
            freezes.close();
            handler.post(access::close);
        });
        super.onDestroy();
    }

    private void buildShell() {
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        shell = column();
        shell.setBackgroundColor(palette.surface);
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
            shell.setPadding(safe.left, safe.top, safe.right, Math.max(safe.bottom, keyboard.bottom));
            return insets;
        });
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(shell);
        shell.requestApplyInsets();

        LinearLayout appBar = row();
        appBar.setPadding(dp(20), dp(7), dp(16), dp(7));
        appBar.setMinimumHeight(dp(64));
        ImageView mark = icon(R.drawable.ic_chip, palette.onContainer);
        mark.setBackground(round(palette.primaryContainer, 15));
        mark.setPadding(dp(10), dp(10), dp(10), dp(10));
        appBar.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout brand = column();
        brand.setPadding(dp(10), 0, dp(6), 0);
        brand.addView(text("GAMM", 22, palette.text, true));
        brand.addView(text("Android 内存监控", 12, palette.secondary, false));
        appBar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        accessChip = button(access.mode().label, null, false, this::showAccess);
        appBar.addView(accessChip);
        shell.addView(appBar);

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        nav = row();
        nav.setBackgroundColor(palette.nav);
        nav.setPadding(dp(8), dp(6), dp(8), dp(5));
        shell.addView(nav, new LinearLayout.LayoutParams(-1, -2));
    }

    private boolean isJournalPage() { return tab == 2 || tab == 3; }

    private void updateNav() {
        nav.removeAllViews();
        for (int i = 0; i < NAV_LABELS.length; i++) {
            int destination = i;
            boolean current = i == tab;
            LinearLayout item = column();
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(58));
            item.setPadding(0, dp(3), 0, dp(3));
            item.setBackground(clickBackground(Color.TRANSPARENT, 18));
            item.setContentDescription(NAV_LABELS[i]);
            item.setSelected(current);
            ImageView image = icon(NAV_ICONS[i], current ? palette.onContainer : palette.secondary);
            FrameLayout indicator = new FrameLayout(this);
            if (current) indicator.setBackground(round(palette.primaryContainer, 16));
            indicator.addView(image, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
            item.addView(indicator, new LinearLayout.LayoutParams(dp(48), dp(32)));
            TextView label = text(NAV_LABELS[i], 12, current ? palette.text : palette.secondary, current);
            label.setGravity(Gravity.CENTER);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            item.addView(label);
            item.setOnClickListener(v -> {
                if (tab == destination) return;
                tab = destination;
                showPage(true);
                if (isJournalPage()) requestJournal();
                if (tab == 1 && lastProcessSample == 0) requestSample(true);
            });
            nav.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }
    }

    private void showPage(boolean animate) {
        updateNav();
        scroll.removeAllViews();
        page = column();
        page.setPadding(dp(20), dp(15), dp(20), dp(18));
        page.setFocusableInTouchMode(true);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        if (tab == 0) title("内存概览", professional ? "RAM、交换空间与进程内存趋势" : "查看手机内存还剩多少", R.drawable.ic_refresh,
                "刷新内存", () -> requestSample(true));
        if (tab == 1) {
            title(professional ? "进程内存" : "应用内存",
                    professional ? "查看应用与系统进程，每项可打开详情" : "查看哪些应用占用较多内存",
                    R.drawable.ic_refresh, "刷新进程", () -> requestSample(true));
            search(professional ? "按名称、PID 或 UID 搜索" : "按应用名称搜索", processQuery, query -> {
                processQuery = query;
                processLimit = PAGE_SIZE;
                render();
            });
        }
        if (tab == 2) {
            title("应用冻结", "选中应用后可批量冻结，并恢复原启用状态", R.drawable.ic_refresh,
                    "刷新应用", this::requestJournal);
            search("按应用名称或包名搜索", freezeQuery, query -> {
                freezeQuery = query;
                freezeLimit = PAGE_SIZE;
                render();
            });
        }
        if (tab == 3) title("操作日志", "冻结、恢复和状态核对均记录在本机",
                R.drawable.ic_download, "导出 CSV", this::chooseExport);
        if (tab == 4) title("设置", "显示、采样与使用帮助", R.drawable.ic_settings,
                "打开使用教程", () -> showGuide("使用教程", R.string.guide));
        dynamic = column();
        page.addView(dynamic, new LinearLayout.LayoutParams(-1, -2));
        render();
        scroll.scrollTo(0, 0);
        page.requestFocus();
        if (animate && animatePages) {
            page.setAlpha(0f);
            page.setTranslationY(dp(8));
            page.animate().alpha(1f).translationY(0).setDuration(180).start();
        }
    }

    private void title(String name, String subtitle, int icon, String info, Runnable click) {
        LinearLayout header = row();
        LinearLayout copy = column();
        TextView heading = text(name, 29, palette.text, true);
        heading.setAccessibilityHeading(true);
        copy.addView(heading);
        copy.addView(text(subtitle, 13, palette.secondary, false));
        header.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        ImageView action = icon(icon, palette.primary);
        action.setPadding(dp(12), dp(12), dp(12), dp(12));
        action.setBackground(clickBackground(palette.elevated, 24));
        action.setContentDescription(info);
        action.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        action.setOnClickListener(v -> click.run());
        header.addView(action, new LinearLayout.LayoutParams(dp(48), dp(48)));
        page.addView(header);
        space(page, 16);
    }

    private interface QueryListener { void changed(String value); }

    private void search(String hint, String value, QueryListener listener) {
        EditText search = new EditText(this);
        search.setSingleLine();
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setTextColor(palette.text);
        search.setHintTextColor(palette.secondary);
        search.setTextSize(15);
        search.setHint(hint);
        search.setText(value);
        search.setBackground(round(palette.elevated, 28));
        search.setPadding(dp(17), dp(9), dp(17), dp(9));
        android.graphics.drawable.Drawable icon = getDrawable(R.drawable.ic_search).mutate();
        icon.setTint(palette.secondary);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null);
        search.setCompoundDrawablePadding(dp(12));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                listener.changed(value.toString());
            }
            @Override public void afterTextChanged(Editable value) {}
        });
        page.addView(search, new LinearLayout.LayoutParams(-1, dp(52)));
        space(page, 12);
    }

    private void requestSample(boolean force) {
        if (destroyed) return;
        handler.removeCallbacks(tick);
        if (sampling) {
            resample |= force;
            return;
        }
        sampling = true;
        Access.Mode mode = access.mode();
        Snapshot previous = snapshot;
        boolean processes = mode != Access.Mode.LOCAL
                && (force || android.os.SystemClock.elapsedRealtime() - lastProcessSample >= 15_000
                || lastProcessSample == 0);
        long started = android.os.SystemClock.elapsedRealtime();
        WORK.execute(() -> {
            Snapshot result = null;
            try {
                result = memory.sample(mode, previous, processes);
            } catch (RuntimeException ignored) {
                // A failed sample leaves the last successful observation visible.
            }
            Snapshot observed = result;
            handler.post(() -> {
                if (destroyed) return;
                sampling = false;
                if (observed != null && mode == access.mode()) {
                    snapshot = observed;
                    if (processes) {
                        lastProcessSample = started;
                        processSample = observed;
                    }
                    if (trend.size() == 60) trend.remove(0);
                    trend.add(snapshot.usedRatio());
                    if (tab == 0 || (tab == 1 && (processes || previous == null))) render();
                } else if (observed == null && force) {
                    message("内存采样失败，请稍后重试");
                }
                if (resample) {
                    resample = false;
                    if (resumed) requestSample(true);
                } else if (resumed) handler.postDelayed(tick, SAMPLE_SECONDS[sampleChoice] * 1000L);
            });
        });
    }

    private void requestJournal() {
        if (readingJournal) {
            refreshJournal = true;
            return;
        }
        readingJournal = true;
        boolean candidates = tab == 2;
        if (candidates) candidateReadFailed = false;
        WORK.execute(() -> {
            FreezeRepository.Overview value = null;
            try {
                value = freezes.overview(candidates);
            } catch (RuntimeException ignored) {
                // Surface storage or package-manager errors on the active page.
            }
            FreezeRepository.Overview result = value;
            handler.post(() -> {
                if (destroyed) return;
                readingJournal = false;
                journalError = result == null ? "读取应用或日志失败，请点刷新重试。" : "";
                if (candidates) {
                    candidatesLoaded = result != null;
                    candidateReadFailed = result == null;
                } else if (result != null) {
                    candidatesLoaded = false;
                }
                if (result != null) {
                    overview = result;
                    if (candidates) {
                        Set<String> available = new LinkedHashSet<>();
                        for (FreezeRepository.Candidate item : result.candidates()) available.add(item.id());
                        selected.retainAll(available);
                    }
                } else {
                    message(journalError);
                }
                if (isJournalPage()) render();
                if (refreshJournal) {
                    refreshJournal = false;
                    requestJournal();
                } else if (isJournalPage() && overview != null
                        && overview.owned().stream().anyMatch(owned -> !owned.ready())) {
                    handler.postDelayed(() -> {
                        if (resumed && isJournalPage() && !working) requestJournal();
                    }, 15_000);
                }
            });
        });
    }

    private void onAccessChanged() {
        if (destroyed) return;
        Access.Mode mode = access.mode();
        accessChip.setText(mode.label);
        if (mode != observedMode) {
            observedMode = mode;
            snapshot = null;
            processSample = null;
            lastProcessSample = 0;
            selected.clear();
            requestSample(true);
            if (isJournalPage()) requestJournal();
            render();
        }
        if (!access.notice().isEmpty()) message(access.notice());
    }

    private void render() {
        if (dynamic == null || destroyed) return;
        dynamic.removeAllViews();
        switch (tab) {
            case 0 -> renderHome();
            case 1 -> renderProcesses();
            case 2 -> renderFreeze();
            case 3 -> renderHistory();
            case 4 -> renderSettings();
            default -> throw new IllegalStateException("Unknown tab");
        }
    }

    private void renderHome() {
        if (snapshot == null) {
            note("正在获取设备内存数据");
            return;
        }
        Snapshot data = snapshot;
        LinearLayout hero = panel(palette.primaryContainer, 30);
        hero.addView(text("物理内存", 14, palette.onContainer, true));
        space(hero, 4);
        int percent = Math.round(data.usedRatio() * 100);
        hero.addView(text(percent + "%", 48, palette.onContainer, true));
        hero.addView(text(size(Math.max(0, data.totalKb() - data.availableKb())) + " 已用 · "
                + size(data.totalKb()) + " 总量", 15, palette.onContainer, false));
        space(hero, 13);
        ProgressBar usage = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        usage.setProgressTintList(ColorStateList.valueOf(palette.primary));
        usage.setProgressBackgroundTintList(ColorStateList.valueOf(palette.outline));
        usage.setProgress(percent);
        usage.setContentDescription("已用内存 " + percent + "%");
        hero.addView(usage, new LinearLayout.LayoutParams(-1, dp(10)));
        space(hero, 10);
        String available = "可用 " + size(data.availableKb());
        if (professional) available += "   ·   低内存阈值 " + size(data.thresholdKb());
        hero.addView(text(available, 12, palette.onContainer, false));
        add(hero);

        if (data.low()) {
            LinearLayout warning = panel(palette.alert, 22);
            coloredHeading(warning, R.drawable.ic_warning, "Android 已报告低内存", palette.onAlert);
            add(warning);
        }
        addBreakdown(data);
        renderTrend();
        if (professional) renderMemoryStats(data);
        renderAnalysis(data);
        TextView copyright = text("Guoge Android Memory Monitoring\n© 2026 Guoge Studios", 12, palette.secondary, false);
        copyright.setGravity(Gravity.CENTER);
        dynamic.addView(copyright);
    }

    private void addBreakdown(Snapshot data) {
        LinearLayout card = panel(palette.card, 24);
        coloredHeading(card, R.drawable.ic_analytics, "已用内存构成", palette.text);
        space(card, 8);
        Snapshot measured = processSample;
        boolean hasSample = measured != null && measured.mode() == data.mode();
        MemoryData.Breakdown breakdown = MemoryData.breakdown(hasSample ? measured : data);
        int[] colors = {palette.primary, palette.onAlert, palette.secondary};
        String[] labels = {"系统进程", "用户软件进程", "未知占用"};
        long[] sizes = {breakdown.systemKb(), breakdown.appsKb(), breakdown.unknownKb()};
        boolean hasPss = breakdown.measured() > 0;
        LinearLayout bar = row();
        bar.setBackground(round(palette.elevated, 8));
        bar.setClipToOutline(true);
        bar.setGravity(Gravity.FILL_VERTICAL);
        bar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        for (int i = 0; i < sizes.length; i++) {
            if (sizes[i] == 0) continue;
            View segment = new View(this);
            segment.setBackgroundColor(colors[i]);
            bar.addView(segment, new LinearLayout.LayoutParams(0, -1, sizes[i]));
        }
        card.addView(bar, new LinearLayout.LayoutParams(-1, dp(13)));
        space(card, 6);
        for (int i = 0; i < sizes.length; i++) {
            LinearLayout legend = row();
            View swatch = new View(this);
            swatch.setBackground(round(colors[i], 4));
            legend.addView(swatch, new LinearLayout.LayoutParams(dp(9), dp(9)));
            spaceHorizontal(legend, 8);
            LinearLayout values = column();
            pair(values, labels[i], !hasPss && i < 2 ? "未采集" : size(sizes[i]));
            legend.addView(values, new LinearLayout.LayoutParams(0, -2, 1));
            card.addView(legend);
        }
        if (!hasPss) {
            card.addView(text(data.mode() == Access.Mode.LOCAL ? "授权后才能区分系统和应用占用。"
                    : "设备未返回可用的进程内存数据。", 12, palette.secondary, false));
        } else if (professional) {
            card.addView(text("按 PSS 汇总 · " + breakdown.measured() + " 个进程 · "
                    + DateFormat.getTimeInstance().format(new Date((hasSample ? measured : data).timestamp()))
                    + "\n未知占用 = 总 RAM − 可用 RAM − 已统计 PSS。", 12, palette.secondary, false));
        }
        if (breakdown.excessKb() > 0) {
            card.addView(text("本次进程估算合计比设备已用内存多 " + size(breakdown.excessKb())
                    + "，未知占用按 0 显示。", 12, palette.secondary, false));
        }
        add(card);
    }

    private void renderTrend() {
        LinearLayout chart = panel(palette.card, 24);
        coloredHeading(chart, R.drawable.ic_analytics, "本次会话的内存趋势", palette.text);
        space(chart, 12);
        chart.addView(new MemoryChart(this, trend, palette.primary, palette.outline),
                new LinearLayout.LayoutParams(-1, dp(120)));
        space(chart, 6);
        chart.addView(text("已用 RAM · " + trend.size() + " 个采样点 · "
                + DateFormat.getTimeInstance().format(new Date(snapshot.timestamp())), 12, palette.secondary, false));
        add(chart);
    }

    private void renderMemoryStats(Snapshot data) {
        LinearLayout stats = panel(palette.card, 24);
        coloredHeading(stats, R.drawable.ic_chip, "内存明细", palette.text);
        space(stats, 10);
        pair(stats, "空闲页 / 文件缓存", size(data.field("MemFree")) + " / " + size(data.field("Cached")));
        pair(stats, "缓冲区 / 可回收 Slab", size(data.field("Buffers")) + " / " + size(data.field("SReclaimable")));
        pair(stats, "匿名页 / 共享内存", size(data.field("AnonPages")) + " / " + size(data.field("Shmem")));
        pair(stats, "内核 Slab / 页表", size(data.field("Slab")) + " / " + size(data.field("PageTables")));
        long swap = data.field("SwapTotal"), free = data.field("SwapFree");
        pair(stats, "交换空间已用 / 总量", size(swap < 0 || free < 0 ? -1 : Math.max(0, swap - free))
                + " / " + size(swap));
        pair(stats, "ZRAM 原始 / 压缩数据", size(data.zramOriginalKb()) + " / " + size(data.zramStoredKb()));
        pair(stats, "ZRAM 实占 RAM", size(data.zramRamKb()));
        pair(stats, "内存压力 PSI（10 秒）", pressure(data.pressureSome()) + " / " + pressure(data.pressureFull()));
        stats.addView(text("PSI 依次为部分任务停滞与全部非空闲任务停滞的时间比例。", 12,
                palette.secondary, false));
        add(stats);
    }

    private void renderAnalysis(Snapshot data) {
        LinearLayout analysis = panel(palette.card, 24);
        coloredHeading(analysis, R.drawable.ic_analytics, professional ? "应用 PSS 排名" : "占用较多的应用", palette.text);
        space(analysis, 8);
        if (data.mode() == Access.Mode.LOCAL) {
            analysis.addView(text("授权后可查看各应用的内存占用。", 14,
                    palette.secondary, false));
            space(analysis, 8);
            analysis.addView(button("选择授权", R.drawable.ic_key, true, this::showAccess));
        } else {
            long measured = data.processes().stream().filter(p -> p.pssKb() >= 0).count();
            if (professional) analysis.addView(text("已采集 " + data.processes().size() + " 个进程 · " + measured + " 个有 PSS",
                    13, palette.secondary, false));
            List<MemoryData.AppUsage> top = MemoryData.appUsage(data.processes());
            for (int i = 0; i < Math.min(3, top.size()); i++) {
                MemoryData.AppUsage app = top.get(i);
                String value = size(app.pssKb());
                if (app.measured() < app.processes()) value += "（部分）";
                pair(analysis, app.name(), value);
            }
            if (!data.status().isEmpty()) analysis.addView(text(data.status(), 13, palette.secondary, false));
        }
        add(analysis);

        if (showAlerts && data.mode() != Access.Mode.LOCAL
                && (professional || !data.alerts().isEmpty())) {
            LinearLayout alerts = panel(data.alerts().isEmpty() ? palette.card : palette.alert, 24);
            int color = data.alerts().isEmpty() ? palette.text : palette.onAlert;
            coloredHeading(alerts, R.drawable.ic_warning, "内存异常提示", color);
            space(alerts, 8);
            if (data.alerts().isEmpty()) {
                boolean hasAppPss = data.processes().stream().anyMatch(p -> !p.system() && p.pssKb() >= 0);
                String status = hasAppPss ? "当前采样没有命中异常阈值。" : "等待应用进程的 PSS 采样。";
                alerts.addView(text(status, 14, color, false));
            }
            int limit = Math.min(8, data.alerts().size());
            for (int i = 0; i < limit; i++) {
                MemoryData.Alert alert = data.alerts().get(i);
                MemoryData.AppUsage app = alert.app();
                String reason = alert.heavy() ? "占用偏高 · PSS " + size(app.pssKb()) : "PSS 快速上升";
                if (!professional) reason = alert.heavy() ? "内存占用较高" : "内存占用快速上升";
                if (alert.growthKb() > 0) reason += " · 增长 " + size(alert.growthKb());
                if (app.measured() < app.processes()) reason += " · 仅统计可读取进程";
                alerts.addView(item(app.name(), reason, "", () -> {
                    processQuery = app.name();
                    processFilter = 1;
                    processLimit = PAGE_SIZE;
                    tab = 1;
                    showPage(true);
                }));
            }
            if (data.alerts().size() > limit) alerts.addView(text("共 " + data.alerts().size() + " 个应用命中",
                    12, color, false));
            if (professional) alerts.addView(text("阈值为 PSS 达到 384 MiB 与物理内存 10% 中的较大值，"
                    + "或相邻采样同时增长至少 64 MiB 和 50%。", 12, color, false));
            add(alerts);
        }
    }

    private void renderProcesses() {
        if (access.mode() == Access.Mode.LOCAL) {
            note("系统及应用进程列表需要 Shizuku 或 Root 授权。");
            add(button("选择授权", R.drawable.ic_key, true, this::showAccess));
            return;
        }
        if (snapshot == null || snapshot.mode() != access.mode()) {
            note("正在采集进程内存");
            return;
        }
        if (!professional) {
            renderSimpleApps();
            return;
        }
        add(button("采集并导出全部进程 CSV", R.drawable.ic_download, true, this::chooseProcessExport));
        LinearLayout sorts = row();
        sorts.addView(button(byPss ? "PSS 排序" : "RSS 排序", null, false, () -> {
            byPss = !byPss;
            preferences.edit().putBoolean("sort_pss", byPss).apply();
            processLimit = PAGE_SIZE;
            render();
        }));
        spaceHorizontal(sorts, 8);
        String[] filters = {"全部进程", "用户应用", "系统进程"};
        sorts.addView(button(filters[processFilter], null, false, () ->
                new AlertDialog.Builder(this).setTitle("进程范围").setSingleChoiceItems(filters, processFilter,
                        (dialog, index) -> {
                            processFilter = index;
                            processLimit = PAGE_SIZE;
                            dialog.dismiss();
                            render();
                        }).setNegativeButton("取消", null).show()));
        add(sorts);
        if (!snapshot.status().isEmpty()) note(snapshot.status());
        String query = processQuery.trim().toLowerCase(Locale.ROOT);
        List<Process> matches = new ArrayList<>();
        for (Process process : snapshot.processes()) {
            if (processFilter == 1 && process.system() || processFilter == 2 && !process.system()) continue;
            if (process.name().toLowerCase(Locale.ROOT).contains(query)
                    || Integer.toString(process.pid()).contains(query)
                    || Integer.toString(process.uid()).contains(query)) matches.add(process);
        }
        matches.sort(Comparator.comparingLong((Process p) -> p.value(byPss)).reversed());
        note(matches.size() + " 个进程 · PSS 按比例分摊共享页，RSS 包含所驻留的共享页。");
        if (matches.isEmpty()) return;
        LinearLayout list = panel(palette.card, 22);
        int limit = Math.min(matches.size(), processLimit);
        for (int i = 0; i < limit; i++) {
            Process process = matches.get(i);
            String kind = process.system() ? "系统 · UID" : "应用 · UID";
            list.addView(item(process.name(), "PID " + process.pid() + " · " + kind + " " + process.uid()
                    + "\nPSS " + size(process.pssKb()) + " · RSS " + size(process.rssKb()),
                    size(process.value(byPss)), () -> detail(process)));
            if (i + 1 < limit) divider(list);
        }
        add(list);
        if (matches.size() > limit) add(button("显示更多进程", null, false, () -> {
            processLimit += PAGE_SIZE;
            render();
        }));
    }

    private void renderSimpleApps() {
        String query = processQuery.trim().toLowerCase(Locale.ROOT);
        List<MemoryData.AppUsage> matches = new ArrayList<>();
        for (MemoryData.AppUsage app : MemoryData.appUsage(snapshot.processes())) {
            if (app.name().toLowerCase(Locale.ROOT).contains(query)) matches.add(app);
        }
        if (matches.isEmpty()) {
            note(query.isEmpty() ? "暂时没有可读取的应用内存数据。" : "没有找到匹配的应用。");
            return;
        }
        LinearLayout list = panel(palette.card, 22);
        int limit = Math.min(processLimit, matches.size());
        for (int i = 0; i < limit; i++) {
            MemoryData.AppUsage app = matches.get(i);
            String detail = app.measured() < app.processes() ? "部分进程无法读取" : "";
            list.addView(item(app.name(), detail, size(app.pssKb()), null));
            if (i + 1 < limit) divider(list);
        }
        add(list);
        if (matches.size() > limit) add(button("显示更多应用", null, false, () -> {
            processLimit += PAGE_SIZE;
            render();
        }));
    }

    private void renderSettings() {
        LinearLayout display = panel(palette.card, 24);
        coloredHeading(display, R.drawable.ic_settings, "显示与采样", palette.text);
        space(display, 8);
        display.addView(item("显示模式", professional ? "展示进程详情、内存指标与 CSV 导出"
                : "查看可用内存和应用排名", professional ? "专业版" : "简洁版",
                () -> new AlertDialog.Builder(this).setTitle("显示模式")
                        .setSingleChoiceItems(new String[] {"简洁版", "专业版"}, professional ? 1 : 0,
                                (dialog, index) -> {
                                    professional = index == 1;
                                    preferences.edit().putBoolean("professional", professional).apply();
                                    processLimit = PAGE_SIZE;
                                    dialog.dismiss();
                                    render();
                                }).setNegativeButton("取消", null).show()));
        display.addView(item("自动刷新间隔", "应用处于前台时", SAMPLE_SECONDS[sampleChoice] + " 秒",
                () -> new AlertDialog.Builder(this).setTitle("自动刷新间隔")
                        .setSingleChoiceItems(new String[] {"5 秒", "10 秒", "30 秒"}, sampleChoice,
                                (dialog, index) -> {
                                    sampleChoice = index;
                                    preferences.edit().putInt("interval", index).apply();
                                    handler.removeCallbacks(tick);
                                    requestSample(false);
                                    dialog.dismiss();
                                    render();
                                }).setNegativeButton("取消", null).show()));
        display.addView(item("内存异常提示", "在首页提示高占用或快速增长的应用",
                showAlerts ? "开启" : "关闭", () -> {
                    showAlerts = !showAlerts;
                    preferences.edit().putBoolean("alerts", showAlerts).apply();
                    render();
                }));
        display.addView(item("页面切换动效", "控制底部导航的过渡动画",
                animatePages ? "开启" : "关闭", () -> {
                    animatePages = !animatePages;
                    preferences.edit().putBoolean("animations", animatePages).apply();
                    render();
                }));
        add(display);

        LinearLayout help = panel(palette.card, 24);
        coloredHeading(help, R.drawable.ic_history, "内置文档", palette.text);
        help.addView(item("使用教程", "授权、看图、导出和恢复应用", "",
                () -> showGuide("使用教程", R.string.guide)));
        divider(help);
        help.addView(item("名词对照", "RAM、PSS、RSS、PSI 等指标", "",
                () -> showGuide("名词对照", R.string.glossary)));
        add(help);
    }

    private void showGuide(String title, int resource) {
        ScrollView body = new ScrollView(this);
        TextView doc = text(getString(resource), 15, palette.text, false);
        doc.setPadding(dp(22), dp(8), dp(22), dp(16));
        doc.setLineSpacing(dp(4), 1f);
        doc.setTextIsSelectable(true);
        body.addView(doc);
        new AlertDialog.Builder(this).setTitle(title).setView(body)
                .setPositiveButton("关闭", null).show();
    }

    private void detail(Process process) {
        Access.Mode source = access.mode();
        TextView data = text("正在读取进程详情", 13, palette.text, false);
        data.setTypeface(Typeface.MONOSPACE);
        data.setTextIsSelectable(true);
        data.setPadding(dp(18), dp(10), dp(18), dp(12));
        ScrollView body = new ScrollView(this);
        body.addView(data);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(process.name())
                .setView(body).setPositiveButton("关闭", null).show();
        WORK.execute(() -> {
            String result;
            try {
                result = memory.detail(source, process);
            } catch (RuntimeException e) {
                result = "读取进程详情失败。";
            }
            String text = result;
            handler.post(() -> {
                if (!destroyed && dialog.isShowing()) data.setText(text);
            });
        });
    }

    private void renderFreeze() {
        boolean root = access.mode() == Access.Mode.ROOT;
        if (!freezeStatus.isEmpty()) note(freezeStatus);
        if (!journalError.isEmpty()) note(journalError);
        if (!root) {
            note("批量冻结和恢复需要 Root 授权。");
            add(button("选择授权", R.drawable.ic_key, true, this::showAccess));
        }
        if (overview == null) {
            if (journalError.isEmpty()) note("正在读取应用状态");
            return;
        }
        List<String> all = new ArrayList<>();
        LinearLayout frozen = panel(palette.card, 22);
        coloredHeading(frozen, R.drawable.ic_freeze, "GAMM 已记录的冻结", palette.text);
        if (overview.owned().isEmpty()) {
            space(frozen, 6);
            frozen.addView(text("当前没有已记录的冻结。", 14, palette.secondary, false));
        }
        for (FreezeRepository.Owned owned : overview.owned()) {
            if (owned.ready()) all.add(owned.id());
            Runnable restore = owned.ready() && root && !working
                    ? () -> confirm(Collections.singletonList(owned.id()), true) : null;
            frozen.addView(item(owned.label(), owned.id(), owned.ready() ? "恢复" : "待核对", restore));
        }
        if (!all.isEmpty() && root) {
            TextView restore = button("一键恢复全部（" + all.size() + "）", null, false,
                    () -> confirm(all, true));
            restore.setEnabled(!working);
            frozen.addView(restore);
        }
        add(frozen);
        if (!candidatesLoaded) {
            if (!candidateReadFailed) note("正在读取可冻结应用");
            return;
        }

        TextView execute = button(working ? "正在处理批量操作"
                : getString(R.string.freeze_selected, selected.size()),
                null, true, () -> confirm(new ArrayList<>(selected), false));
        execute.setEnabled(!working && !selected.isEmpty());
        if (root) add(execute);
        note("冻结后应用暂时无法启动或收发通知。列表已排除系统和受保护应用。");

        String query = freezeQuery.trim().toLowerCase(Locale.ROOT);
        List<FreezeRepository.Candidate> matches = new ArrayList<>();
        for (FreezeRepository.Candidate app : overview.candidates()) {
            if (app.label().toLowerCase(Locale.ROOT).contains(query)
                    || app.id().toLowerCase(Locale.ROOT).contains(query)) matches.add(app);
        }
        if (matches.isEmpty()) {
            note(readingJournal ? "正在读取可冻结应用" : "没有匹配的可冻结应用。");
            return;
        }
        LinearLayout list = panel(palette.card, 22);
        int limit = Math.min(matches.size(), freezeLimit);
        for (int i = 0; i < limit; i++) {
            FreezeRepository.Candidate app = matches.get(i);
            LinearLayout pair = row();
            pair.addView(item(app.label(), professional ? app.id() : "", "", null),
                    new LinearLayout.LayoutParams(0, -2, 1));
            CheckBox check = new CheckBox(this);
            check.setButtonTintList(new ColorStateList(new int[][] {{android.R.attr.state_checked}, {}},
                    new int[] {palette.primary, palette.secondary}));
            check.setContentDescription("选择 " + app.label());
            check.setChecked(selected.contains(app.id()));
            check.setEnabled(!working);
            check.setOnCheckedChangeListener((view, checked) -> {
                if (checked) selected.add(app.id());
                else selected.remove(app.id());
                execute.setText(getString(R.string.freeze_selected, selected.size()));
                execute.setEnabled(!selected.isEmpty() && !working);
            });
            if (root) pair.addView(check, new LinearLayout.LayoutParams(dp(48), dp(48)));
            list.addView(pair);
            if (i + 1 < limit) divider(list);
        }
        add(list);
        if (matches.size() > limit) add(button("显示更多应用", null, false, () -> {
            freezeLimit += PAGE_SIZE;
            render();
        }));
    }

    private void confirm(List<String> ids, boolean restore) {
        if (working || ids.isEmpty() || access.mode() != Access.Mode.ROOT) return;
        String action = restore ? "恢复" : "冻结";
        String info = restore ? "所选 " + ids.size() + " 个应用会回到冻结前的启用状态。"
                : "所选 " + ids.size() + " 个应用将被停用，并可能暂时停止运行和收发通知。"
                + "确认后可从冻结页恢复。";
        new AlertDialog.Builder(this).setTitle(action + "应用").setMessage(info)
                .setNegativeButton("取消", null).setPositiveButton("确认" + action,
                        (dialog, which) -> change(ids, restore)).show();
    }

    private void change(List<String> ids, boolean restore) {
        working = true;
        freezeStatus = "";
        render();
        WORK.execute(() -> {
            String summary;
            try {
                FreezeRepository.Batch result = freezes.change(ids, restore);
                summary = "已完成 " + result.applied() + " 项 · 失败 " + result.failed() + " 项 · 待核对 "
                        + result.pending() + " 项";
                if (!result.firstIssue().isEmpty()) summary += "\n" + result.firstIssue();
            } catch (RuntimeException e) {
                summary = "操作中断，请刷新日志核对已处理的项目。";
            }
            String outcome = summary;
            handler.post(() -> {
                if (destroyed) return;
                working = false;
                freezeStatus = outcome;
                selected.removeAll(ids);
                message(outcome);
                requestJournal();
                render();
            });
        });
    }

    private void renderHistory() {
        if (!journalError.isEmpty()) note(journalError);
        if (overview == null || overview.events().isEmpty()) {
            note(overview == null ? "正在读取操作日志" : "暂无冻结或恢复记录。");
            return;
        }
        note("显示最近 " + overview.events().size() + " 条 · 可导出完整 CSV");
        DateFormat dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        LinearLayout list = panel(palette.card, 22);
        for (FreezeRepository.Event event : overview.events()) {
            String action = switch (event.action()) {
                case "FREEZE" -> "冻结";
                case "RESTORE" -> "恢复";
                default -> "状态核对";
            };
            String status = switch (event.status()) {
                case "APPLIED" -> "完成";
                case "PENDING" -> "待核对";
                case "CONFLICT" -> "状态冲突";
                case "INTERRUPTED" -> "已中断";
                default -> "失败";
            };
            String time = dates.format(new Date(event.time()));
            list.addView(item(event.label(), action + " · " + time + "\n" + event.id(), status,
                    () -> new AlertDialog.Builder(this).setTitle(action + " · " + status)
                            .setMessage(event.id() + "\n" + time + "\n批次 " + event.batch()
                                    + "\n" + state(event.before()) + " → " + state(event.after())
                                    + "\n" + event.detail())
                            .setPositiveButton("关闭", null).show()));
            divider(list);
        }
        add(list);
    }

    private static String state(int state) {
        return switch (state) {
            case 0 -> "默认";
            case 1 -> "显式启用";
            case 3 -> "用户停用";
            default -> "未确认";
        };
    }

    private void chooseExport() {
        chooseCsv(EXPORT_REQUEST, "GAMM-operations.csv");
    }

    private void chooseProcessExport() {
        Access.Mode source = access.mode();
        if (!professional || source == Access.Mode.LOCAL || capturingExport || pendingProcessCsv != null) return;
        capturingExport = true;
        message("正在采集全部可读进程");
        WORK.execute(() -> {
            File cache = null;
            boolean ready = false;
            try {
                Snapshot data = memory.sample(source, null, true);
                if (!data.processes().isEmpty() && source == access.mode()) {
                    cache = File.createTempFile("gamm-processes-", ".csv", getCacheDir());
                    try (OutputStreamWriter writer = new OutputStreamWriter(
                            Files.newOutputStream(cache.toPath()), StandardCharsets.UTF_8)) {
                        writer.write('\uFEFF');
                        ProcessCsv.write(data, writer);
                    }
                    ready = true;
                }
            } catch (IOException | RuntimeException ignored) {
                // Leave the destination untouched if sampling or preparation fails.
            }
            File captured = cache;
            boolean success = ready;
            handler.post(() -> {
                capturingExport = false;
                if (destroyed || !success) {
                    removeExport(captured);
                    message("未能准备进程快照，请检查授权或本机存储后重试");
                    return;
                }
                pendingProcessCsv = captured;
                if (!chooseCsv(PROCESS_EXPORT_REQUEST, "GAMM-processes-" + System.currentTimeMillis() + ".csv")) {
                    pendingProcessCsv = null;
                    removeExport(captured);
                }
            });
        });
    }

    private boolean chooseCsv(int request, String name) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(intent, request);
            return true;
        } catch (android.content.ActivityNotFoundException e) {
            message("设备没有可用的文件选择器");
            return false;
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        boolean processes = requestCode == PROCESS_EXPORT_REQUEST;
        if (!processes && requestCode != EXPORT_REQUEST) return;
        File csv = processes ? pendingProcessCsv : null;
        if (processes) pendingProcessCsv = null;
        if (resultCode != RESULT_OK || result == null || result.getData() == null) {
            removeExport(csv);
            return;
        }
        if (processes && (csv == null || !csv.isFile())) {
            message("临时进程快照已失效，请重新采集");
            return;
        }
        Uri uri = result.getData();
        WORK.execute(() -> {
            String status;
            try (OutputStream stream = getContentResolver().openOutputStream(uri, "wt")) {
                if (stream == null) throw new IOException("No output stream");
                if (processes) {
                    try (InputStream input = Files.newInputStream(csv.toPath())) {
                        byte[] buffer = new byte[8192];
                        for (int count; (count = input.read(buffer)) != -1; ) {
                            stream.write(buffer, 0, count);
                        }
                    }
                } else {
                    try (OutputStreamWriter writer = new OutputStreamWriter(stream, StandardCharsets.UTF_8)) {
                        writer.write('\uFEFF');
                        freezes.export(writer);
                    }
                }
                status = processes ? "进程内存快照已导出" : "操作日志已导出";
            } catch (IOException | RuntimeException e) {
                status = "导出失败，请检查保存位置";
            } finally {
                removeExport(csv);
            }
            String exported = status;
            handler.post(() -> message(exported));
        });
    }

    private static void removeExport(File csv) {
        if (csv == null) return;
        try {
            Files.deleteIfExists(csv.toPath());
        } catch (IOException ignored) {
            // The system can clean up files left in the application cache.
        }
    }

    private void showAccess() {
        if (working) {
            message("请等待本次操作记录核对完成");
            return;
        }
        if (authorizing) {
            message("请在 Root 管理器中完成授权");
            return;
        }
        new AlertDialog.Builder(this).setTitle("选择授权方式")
                .setItems(new String[] {"本机预览 · RAM 概览", "ADB · Shizuku 进程监控",
                        "Root · 进程监控与可逆冻结"}, (dialog, index) -> {
                    if (index == 0) access.useLocal();
                    if (index == 1) access.chooseAdb();
                    if (index == 2) requestRoot();
                }).setNegativeButton("取消", null).show();
    }

    private void requestRoot() {
        authorizing = true;
        message("正在请求 Root 授权");
        WORK.execute(() -> {
            boolean granted = access.probeRoot();
            handler.post(() -> {
                authorizing = false;
                if (!destroyed) access.useRoot(granted);
            });
        });
    }

    private void coloredHeading(LinearLayout panel, int resource, String name, int color) {
        LinearLayout heading = row();
        heading.addView(icon(resource, color), new LinearLayout.LayoutParams(dp(22), dp(22)));
        spaceHorizontal(heading, 8);
        TextView label = text(name, 16, color, true);
        label.setAccessibilityHeading(true);
        heading.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        panel.addView(heading);
    }

    private LinearLayout item(String name, String description, String trailing, Runnable click) {
        LinearLayout row = row();
        row.setMinimumHeight(dp(60));
        row.setPadding(dp(4), dp(9), dp(4), dp(9));
        LinearLayout copy = column();
        copy.addView(text(name, 15, palette.text, true));
        if (!description.isEmpty()) copy.addView(text(description, 12, palette.secondary, false));
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
        if (!trailing.isEmpty()) {
            TextView value = text(trailing, 13, palette.primary, true);
            value.setPadding(dp(9), 0, 0, 0);
            row.addView(value);
        }
        if (click != null) {
            row.setBackground(clickBackground(Color.TRANSPARENT, 12));
            if (trailing.isEmpty()) row.addView(icon(R.drawable.ic_chevron, palette.secondary),
                    new LinearLayout.LayoutParams(dp(20), dp(20)));
            row.setOnClickListener(v -> click.run());
        }
        return row;
    }

    private void pair(LinearLayout panel, String label, String value) {
        LinearLayout row = row();
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(text(label, 13, palette.secondary, false), new LinearLayout.LayoutParams(0, -2, 1));
        TextView right = text(value, 13, palette.text, true);
        right.setGravity(Gravity.END);
        row.addView(right);
        panel.addView(row);
    }

    private void note(String value) {
        TextView label = text(value, 13, palette.secondary, false);
        label.setPadding(dp(4), dp(2), dp(4), dp(2));
        add(label);
    }

    private void add(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(12);
        dynamic.addView(view, params);
    }

    private void divider(LinearLayout parent) {
        View divider = new View(this);
        divider.setBackgroundColor(palette.outline);
        parent.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private LinearLayout panel(int color, int radius) {
        LinearLayout box = column();
        box.setPadding(dp(17), dp(15), dp(17), dp(15));
        box.setBackground(round(color, radius));
        return box;
    }

    private TextView button(String label, Integer resource, boolean filled, Runnable click) {
        int base = filled ? palette.primary : palette.elevated;
        int foreground = filled ? palette.onPrimary : palette.primary;
        TextView button = new TextView(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        button.setText(label);
        button.setIncludeFontPadding(false);
        button.setTextSize(13);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(48));
        button.setPadding(dp(14), dp(6), dp(14), dp(6));
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[] {-android.R.attr.state_enabled}, round(palette.outline, 24));
        background.addState(new int[] {}, round(base, 24));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(foreground & 0x00ffffff | 0x22000000),
                background, round(Color.WHITE, 24)));
        button.setTextColor(new ColorStateList(new int[][] {{-android.R.attr.state_enabled}, {}},
                new int[] {palette.secondary, foreground}));
        if (resource != null) {
            android.graphics.drawable.Drawable drawable = getDrawable(resource).mutate();
            drawable.setBounds(0, 0, dp(17), dp(17));
            drawable.setTintList(button.getTextColors());
            SpannableString caption = new SpannableString("\uFFFC\u00A0 " + label);
            caption.setSpan(new ImageSpan(drawable, DynamicDrawableSpan.ALIGN_CENTER), 0, 1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            button.setText(caption);
            button.setContentDescription(label);
        }
        button.setOnClickListener(v -> click.run());
        return button;
    }

    private RippleDrawable clickBackground(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(palette.primary & 0x00ffffff | 0x22000000),
                round(color, radius), round(Color.WHITE, radius));
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private ImageView icon(int resource, int color) {
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageResource(resource);
        icon.setImageTintList(ColorStateList.valueOf(color));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    private TextView text(String value, int sp, int color, boolean emphasis) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(sp);
        text.setTextColor(color);
        if (emphasis) text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return text;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void space(LinearLayout parent, int size) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(size)));
    }

    private void spaceHorizontal(LinearLayout parent, int size) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(dp(size), 1));
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void message(String value) {
        if (!destroyed) Toast.makeText(this, value, Toast.LENGTH_SHORT).show();
    }

    private static String size(long kb) {
        if (kb < 0) return "不可读";
        if (kb < 1024) return kb + " KiB";
        if (kb < 1024L * 1024) return String.format(Locale.getDefault(), "%.0f MiB", kb / 1024d);
        return String.format(Locale.getDefault(), "%.2f GiB", kb / (1024d * 1024));
    }

    private static String pressure(double value) {
        return value < 0 ? "不可读" : String.format(Locale.getDefault(), "%.1f%%", value);
    }
}
