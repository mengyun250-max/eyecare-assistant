package com.eyecare.app;

import android.animation.ValueAnimator;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.eyecare.app.usage.UsageEngine;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 用眼数据面板：24 小时柱状图 + 总用量 + 应用排行 + 护眼休息。
 *
 * 视觉参考同类屏幕时间产品：深色、大圆角卡片、蓝色强调、应用图标 + 细进度条。
 * 只读展示，不改设置；统计在单线程池完成，结果回主线程渲染。
 */
public final class UsagePanel extends FrameLayout {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Context ctx;
    private final boolean embedded;

    private final int bgColor;
    private final int cardColor;
    private final int chipColor;
    private final int titleColor;
    private final int bodyColor;
    private final int faintColor;
    private final int accentColor;
    private final int accentDim;
    private final int trackColor;
    private final int dividerColor;

    private final ScrollView scroll;
    private final LinearLayout emptyBox;
    private final TextView emptyTitle;
    private final TextView emptySub;
    private final TextView dateTv;
    private final TextView datePrev;
    private final TextView dateNext;
    private final TextView totalTv;
    private final TextView breakRateTv;
    private final TextView breakDurTv;
    private final TextView breakDurLabelTv;
    private final LinearLayout breakValues;
    private final LinearLayout breakBreakdown;
    private final TextView breakEmptyTv;
    private final TextView breakDoneTv;
    private final TextView breakEarlyTv;
    private final TextView breakSkipTv;
    private final RestBar breakBar;
    private final HourChart hourChart;
    private final ChartIcon barBtn;
    private final ChartIcon lineBtn;
    private final LinearLayout appList;
    private final TextView appMoreTv;
    private TextView appRightTv;

    private ExecutorService io;
    private volatile int gen;
    private boolean everRendered;
    private boolean lineMode = false;
    private int mode = MODE_TODAY;
    private volatile int availDays = -1;
    private static volatile long availDaysDay = -1L;
    private static volatile int availDaysCached = -1;
    private long anchorDay = -1L;
    private int lastDataMode = -1;
    private long lastDataAnchor = -1L;
    private Runnable onClose;
    private UsageEngine.DayUse lastDay;
    private List<UsageEngine.DayUse> lastRange;
    private Map<String, Drawable> lastIcons;
    private Drawable defaultIcon;
    private HourSheet hourSheet;
    private int sheetToken;

    // 加载态：骨架页 + 首屏缓存
    private View skelPage;
    private final List<View> skelBoxes = new ArrayList<View>();
    private ValueAnimator breathe;
    private Runnable skelTask;
    private long skelShownAt;
    private boolean skelShown;
    private static final LinkedHashMap<String, Snapshot> snapCache = new LinkedHashMap<>();
    private static final HashMap<String, Long> snapCacheAt = new HashMap<>();
    private static final int SNAP_CACHE_MAX = 4;
    private static final HashMap<String, Drawable> iconCache = new HashMap<>();
    private static final long CACHE_MS = 5 * 60 * 1000L;

    private static final int MODE_TODAY = 0;
    private static final int MODE_YESTERDAY = 1;
    private static final int MODE_7 = 2;
    private static final int MODE_14 = 3;
    private static final int MODE_28 = 4;
    private static final int MODE_CUSTOM = 5;

    public UsagePanel(Context c) {
        this(c, false);
    }

    /** embedded=true 时由外层模态框提供标题栏和关闭按钮，面板只负责可滚动内容。 */
    public UsagePanel(Context c, boolean embedded) {
        super(c);
        this.embedded = embedded;
        Context appCtx = c.getApplicationContext();
        ctx = appCtx != null ? appCtx : c;

        Configuration cfg = ctx.getResources().getConfiguration();
        boolean dark = (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        bgColor = Color.parseColor(dark ? "#0A0F18" : "#F2F4F7");
        cardColor = Color.parseColor(dark ? "#111A27" : "#FFFFFF");
        chipColor = Color.parseColor(dark ? "#1A2536" : "#E9EDF3");
        titleColor = Color.parseColor(dark ? "#EDF4FF" : "#101826");
        bodyColor = Color.parseColor(dark ? "#A6B4C8" : "#566274");
        faintColor = Color.parseColor(dark ? "#74869D" : "#8A96A7");
        accentColor = Color.parseColor(dark ? "#4DA8FF" : "#168CFF");
        accentDim = Color.parseColor(dark ? "#2477C9" : "#5FAEFF");
        trackColor = Color.parseColor(dark ? "#1D2A3C" : "#E3E9F1");
        dividerColor = Color.parseColor(dark ? "#1A2637" : "#E6ECF4");

        setBackgroundColor(embedded ? Color.TRANSPARENT : bgColor);

        scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(embedded ? 12f : 16f), dp(embedded ? 0f : 14f),
                dp(embedded ? 12f : 16f), dp(22));
        scroll.addView(col, new FrameLayout.LayoutParams(MP, WC));
        addView(scroll, new FrameLayout.LayoutParams(MP, MP));

        // ---- 标题 + 关闭 ----
        if (!embedded) {
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = text("用眼数据", 24, titleColor, true);
            title.setLetterSpacing(0.02f);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
            TextView close = text("✕", 17, bodyColor, false);
            close.setGravity(Gravity.CENTER);
            close.setPadding(dp(10), dp(4), dp(10), dp(4));
            close.setBackground(round(chipColor, 14));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dismissHourSheet();
                    if (onClose != null) onClose.run();
                }
            });
            head.addView(title);
            head.addView(close);
            col.addView(head, new LinearLayout.LayoutParams(MP, WC));
        }

        // ---- 24 小时图表卡片 ----
        LinearLayout chartCard = new LinearLayout(ctx);
        chartCard.setOrientation(LinearLayout.VERTICAL);
        chartCard.setPadding(dp(16), dp(16), dp(16), dp(14));
        chartCard.setBackground(roundGrad(dark ? 0xFF17243A : 0xFFFFFFFF,
                dark ? 0xFF0F1929 : 0xFFFDFEFF, 24));
        LinearLayout.LayoutParams chartCardLp = new LinearLayout.LayoutParams(MP, WC);
        chartCardLp.topMargin = dp(embedded ? 8 : 14);
        col.addView(chartCard, chartCardLp);

        LinearLayout chartHead = new LinearLayout(ctx);
        chartHead.setOrientation(LinearLayout.HORIZONTAL);
        chartHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView chartLabel = text("应用使用趋势", 12.5f, faintColor, false);
        chartHead.addView(chartLabel);

        LinearLayout dateNav = new LinearLayout(ctx);
        dateNav.setOrientation(LinearLayout.HORIZONTAL);
        dateNav.setGravity(Gravity.CENTER_VERTICAL);
        dateNav.setBackground(round(chipColor, 15));

        datePrev = arrow("‹");
        dateNext = arrow("›");
        dateTv = text("今天", 12.5f, titleColor, false);
        dateTv.setGravity(Gravity.CENTER);
        dateTv.setSingleLine(true);
        dateTv.setMinWidth(dp(54));
        dateTv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showDateMenu(); }
        });
        datePrev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { shiftDay(-1); }
        });
        dateNext.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { shiftDay(1); }
        });
        dateNav.addView(datePrev, new LinearLayout.LayoutParams(dp(32), dp(30)));
        dateNav.addView(dateTv, new LinearLayout.LayoutParams(WC, dp(30)));
        dateNav.addView(dateNext, new LinearLayout.LayoutParams(dp(32), dp(30)));
        LinearLayout.LayoutParams dateNavLp = new LinearLayout.LayoutParams(WC, dp(30));
        dateNavLp.leftMargin = dp(10);
        chartHead.addView(dateNav, dateNavLp);
        chartHead.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        barBtn = new ChartIcon(false);
        lineBtn = new ChartIcon(true);
        chartHead.addView(barBtn, new LinearLayout.LayoutParams(dp(34), dp(26)));
        LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(dp(34), dp(26));
        lineLp.leftMargin = dp(2);
        chartHead.addView(lineBtn, lineLp);
        barBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setLineMode(false); }
        });
        lineBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setLineMode(true); }
        });
        chartCard.addView(chartHead, new LinearLayout.LayoutParams(MP, WC));

        hourChart = new HourChart(ctx, accentColor, accentDim, trackColor, titleColor, faintColor, cardColor);
        LinearLayout.LayoutParams hourLp = new LinearLayout.LayoutParams(MP, dp(242));
        hourLp.topMargin = dp(6);
        chartCard.addView(hourChart, hourLp);
        hourChart.setOnHourLongPress(new HourChart.OnHourLongPress() {
            @Override public void onHour(int hour) { requestHourDetail(hour); }
        });
        hourChart.setOnDayLongPress(new HourChart.OnDayLongPress() {
            @Override public void onDay(long dayStart) { jumpToDay(dayStart); }
        });

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(12), 0, 0);
        TextView totalLabel = text("总使用量", 20, bodyColor, false);
        totalLabel.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        footer.addView(totalLabel);
        totalTv = text("—", 20, titleColor, true);
        totalTv.setGravity(Gravity.END);
        footer.addView(totalTv, new LinearLayout.LayoutParams(WC, WC));

        chartCard.addView(footer, new LinearLayout.LayoutParams(MP, WC));

        // ---- 概览：休息达标（所有日期模式常显） ----
        LinearLayout overview = new LinearLayout(ctx);
        overview.setOrientation(LinearLayout.VERTICAL);
        overview.setPadding(dp(18), dp(16), dp(18), dp(16));
        overview.setBackground(round(cardColor, 22));
        LinearLayout.LayoutParams overviewLp = new LinearLayout.LayoutParams(MP, WC);
        overviewLp.topMargin = dp(14);
        col.addView(overview, overviewLp);

        LinearLayout breakLabels = new LinearLayout(ctx);
        breakLabels.setOrientation(LinearLayout.HORIZONTAL);
        breakLabels.setGravity(Gravity.CENTER_VERTICAL);
        TextView breakTitle = text("休息达标", 12.5f, bodyColor, false);
        breakTitle.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        breakDurLabelTv = text("今日休息", 12.5f, bodyColor, false);
        breakDurLabelTv.setGravity(Gravity.END);
        breakLabels.addView(breakTitle);
        breakLabels.addView(breakDurLabelTv);
        overview.addView(breakLabels, new LinearLayout.LayoutParams(MP, WC));

        breakEmptyTv = text("", 12.5f, bodyColor, false);
        breakEmptyTv.setVisibility(GONE);
        LinearLayout.LayoutParams breakEmptyLp = new LinearLayout.LayoutParams(MP, WC);
        breakEmptyLp.topMargin = dp(6);
        overview.addView(breakEmptyTv, breakEmptyLp);

        breakValues = new LinearLayout(ctx);
        breakValues.setOrientation(LinearLayout.HORIZONTAL);
        breakValues.setGravity(Gravity.CENTER_VERTICAL);
        breakRateTv = text("—", 20, accentColor, true);
        breakRateTv.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        breakDurTv = text("—", 20, titleColor, true);
        breakDurTv.setGravity(Gravity.END);
        breakValues.addView(breakRateTv);
        breakValues.addView(breakDurTv);
        overview.addView(breakValues, new LinearLayout.LayoutParams(MP, WC));

        breakBar = new RestBar(ctx, trackColor, accentDim);
        LinearLayout.LayoutParams breakBarLp = new LinearLayout.LayoutParams(MP, dp(4));
        breakBarLp.topMargin = dp(4);
        overview.addView(breakBar, breakBarLp);

        breakBreakdown = new LinearLayout(ctx);
        breakBreakdown.setOrientation(LinearLayout.HORIZONTAL);
        breakBreakdown.setGravity(Gravity.CENTER_VERTICAL);
        breakDoneTv = text("", 12, faintColor, false);
        breakEarlyTv = text("", 12, faintColor, false);
        breakEarlyTv.setGravity(Gravity.CENTER);
        breakSkipTv = text("", 12, faintColor, false);
        breakSkipTv.setGravity(Gravity.END);
        breakBreakdown.addView(breakDoneTv);
        breakBreakdown.addView(breakEarlyTv, new LinearLayout.LayoutParams(0, WC, 1f));
        breakBreakdown.addView(breakSkipTv);
        LinearLayout.LayoutParams breakBdLp = new LinearLayout.LayoutParams(MP, WC);
        breakBdLp.topMargin = dp(6);
        overview.addView(breakBreakdown, breakBdLp);

        // ---- 应用排行（无外卡片，直接铺在底色上，更接近系统用量页） ----
        LinearLayout appHead = new LinearLayout(ctx);
        appHead.setOrientation(LinearLayout.HORIZONTAL);
        appHead.setGravity(Gravity.CENTER_VERTICAL);
        appHead.setPadding(0, dp(28), 0, dp(2));
        TextView appTitle = text("使用最多的应用", 17, titleColor, true);
        appTitle.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        appRightTv = text("", 11.5f, faintColor, false);
        appHead.addView(appTitle);
        appHead.addView(appRightTv);
        col.addView(appHead, new LinearLayout.LayoutParams(MP, WC));

        appList = new LinearLayout(ctx);
        appList.setOrientation(LinearLayout.VERTICAL);
        col.addView(appList, new LinearLayout.LayoutParams(MP, WC));
        appMoreTv = text("", 11, faintColor, false);
        appMoreTv.setPadding(0, dp(8), 0, 0);
        appMoreTv.setVisibility(GONE);
        col.addView(appMoreTv);

        // ---- 空态 ----
        emptyBox = new LinearLayout(ctx);
        emptyBox.setOrientation(LinearLayout.VERTICAL);
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(dp(30), dp(30), dp(30), dp(30));
        emptyTitle = text("", 16, titleColor, true);
        emptyTitle.setGravity(Gravity.CENTER);
        emptySub = text("", 12, bodyColor, false);
        emptySub.setGravity(Gravity.CENTER);
        emptySub.setLineSpacing(dp(4), 1f);
        emptyBox.addView(emptyTitle, new LinearLayout.LayoutParams(MP, WC));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(MP, WC);
        subLp.topMargin = dp(8);
        emptyBox.addView(emptySub, subLp);
        emptyBox.setVisibility(GONE);
        addView(emptyBox, new FrameLayout.LayoutParams(MP, MP, Gravity.CENTER));
        emptyBox.setClickable(true);
        emptyBox.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                leaveEmpty();
            }
        });
    }

    public void refresh() {
        dismissHourSheet();
        try { UsageEngine.syncArchiveAsync(ctx); } catch (Throwable ignored) { }
        final int myGen = ++gen;
        if (!everRendered && !renderCacheIfFresh()) scheduleSkeleton();
        final ExecutorService ex = executor();
        try {
            ex.execute(new Runnable() {
                @Override public void run() {
                    if (myGen != gen) return;
                    final Snapshot snap = query();
                    if (myGen != gen) return;
                    post(new Runnable() {
                        @Override public void run() {
                            if (myGen != gen) return;
                            render(snap);
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }
    }

    @Override protected void onDetachedFromWindow() {
        gen++;
        dismissHourSheet();
        stopBreathe();
        if (skelTask != null) { removeCallbacks(skelTask); skelTask = null; }
        if (io != null) {
            io.shutdownNow();
            io = null;
        }
        super.onDetachedFromWindow();
    }

    // ---------- 查询 ----------

    private Snapshot query() {
        Snapshot s = new Snapshot();
        try { s.ok = UsageEngine.available(ctx); } catch (Throwable ignored) { s.ok = false; }
        if (!s.ok) return s;
        long today = startOfDay(System.currentTimeMillis());
        if (availDays < 0) {
            if (availDaysDay == today && availDaysCached >= 0) {
                availDays = availDaysCached;
            } else {
                int n = 0;
                try {
                    long from = addDays(today, -(UsageEngine.MAX_DAYS - 1));
                    long first = UsageEngine.earliestDataDay(ctx, from, addDays(today, 1));
                    if (first > 0L && first <= today) {
                        n = (int) ((today - first) / 86400000L) + 1;
                    }
                } catch (Throwable ignored) { n = 0; }
                if (n > UsageEngine.MAX_DAYS) n = UsageEngine.MAX_DAYS;
                availDays = n;
                availDaysCached = n;
                availDaysDay = today;
            }
        }
        try {
            if (mode == MODE_TODAY) {
                s.day = UsageEngine.today(ctx);
                s.br = UsageEngine.breaksToday(ctx);
                s.continuousMs = UsageEngine.continuousUseMs(ctx);
            } else if (mode == MODE_7 || mode == MODE_14 || mode == MODE_28) {
                int requested = mode == MODE_7 ? 7 : (mode == MODE_14 ? 14 : 28);
                int n = requested;
                long end = anchorDay > 0 ? anchorDay : today;
                long wantStart = addDays(end, -(n - 1));
                long first = UsageEngine.earliestDataDay(ctx, wantStart, addDays(end, 1));
                if (first > wantStart && first <= end) {
                    n = (int) ((end - first) / 86400000L) + 1;
                    if (n < 1) n = 1;
                }
                s.requestedDays = requested;
                s.range = UsageEngine.daysEnding(ctx, end, n);
                s.isRange = true;
                s.rangeDays = s.range == null ? 0 : s.range.size();
                s.rangeStart = (s.range == null || s.range.isEmpty()) ? 0L : s.range.get(0).dayStart;
                s.day = aggregate(s.range);
                s.br = breaksOf(s.range);
            } else {
                long day = anchorDay > 0 ? anchorDay : today;
                s.day = UsageEngine.dayAt(ctx, day);
                s.continuousMs = 0L;
                s.br = UsageEngine.breaksBetween(ctx, day, day + 86400000L);
            }
        } catch (Throwable ignored) { }
        s.icons = loadIcons(s.day);
        return s;
    }

    // ---------- 小时明细 ----------

    /** 当前单日视图对应的本地 0 点（今天/昨天/自定义）。 */
    private long dayStartForSheet() {
        long today = startOfDay(System.currentTimeMillis());
        return anchorDay > 0 ? anchorDay : today;
    }

    /**
     * 长按图表某一小时后触发：先高亮该列，再在后台读这一小时的明细，
     * 数据与图标都准备好后回主线程弹底部明细卡。
     */
    private void requestHourDetail(final int hour) {
        if (hour < 0 || hour > 23) return;
        final long day = dayStartForSheet();
        final int token = ++sheetToken;
        final Map<String, Drawable> base = lastIcons;
        hourChart.setDetailHour(hour);
        final ExecutorService ex = executor();
        try {
            ex.execute(new Runnable() {
                @Override public void run() {
                    UsageEngine.HourUse use = null;
                    try { use = UsageEngine.hourAt(ctx, day, hour); } catch (Throwable ignored) { }
                    final Map<String, Drawable> icons = hourIcons(use, base);
                    final UsageEngine.HourUse u = use;
                    post(new Runnable() {
                        @Override public void run() {
                            if (token != sheetToken) return;
                            if (getWindowToken() == null) return;
                            showHourSheet(hour, u, icons);
                        }
                    });
                }
            });
        } catch (Throwable ignored) { }
    }

    /** 补这一小时里所有应用的图标；已有日榜图标直接复用，避免主线程 IO。 */
    private Map<String, Drawable> hourIcons(UsageEngine.HourUse use, Map<String, Drawable> base) {
        HashMap<String, Drawable> map = new HashMap<String, Drawable>();
        if (base != null) map.putAll(base);
        if (use == null || use.apps == null || use.apps.isEmpty()) return map;
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return map;
        for (int i = 0; i < use.apps.size(); i++) {
            UsageEngine.AppUse a = use.apps.get(i);
            if (a == null || a.pkg == null || map.containsKey(a.pkg)) continue;
            Drawable d = loadIcon(pm, a.pkg);
            if (d != null) map.put(a.pkg, d);
        }
        return map;
    }

    private void showHourSheet(int hour, UsageEngine.HourUse use, Map<String, Drawable> icons) {
        if (hourSheet == null) {
            hourSheet = new HourSheet(ctx, cardColor, titleColor, bodyColor, faintColor,
                    accentColor, chipColor);
            hourSheet.setOnDismiss(new Runnable() {
                @Override public void run() { hourChart.setDetailHour(-1); }
            });
        }
        hourSheet.show(this, hour, use, icons);
        // 弹层没弹出来（窗口 token 失效等）时不要留下一条高亮
        hourChart.setDetailHour(hourSheet.isShowing() ? hour : -1);
    }

    private void dismissHourSheet() {
        sheetToken++;
        if (hourSheet != null) hourSheet.dismiss();
        hourChart.setDetailHour(-1);
    }

    private static long startOfDay(long ms) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long addDays(long day, int delta) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(day);
        cal.add(Calendar.DAY_OF_MONTH, delta);
        return cal.getTimeInMillis();
    }

    private UsageEngine.DayUse aggregate(List<UsageEngine.DayUse> days) {
        if (days == null || days.isEmpty()) return null;
        long screen = 0L, unlock = 0L, total = 0L, longest = 0L, longestCont = 0L;
        long[] hourly = new long[24];
        HashMap<String, long[]> agg = new HashMap<String, long[]>();
        HashMap<String, String> labels = new HashMap<String, String>();
        for (UsageEngine.DayUse d : days) {
            if (d == null) continue;
            screen += d.screenOnMs;
            unlock += d.unlockCount;
            total += d.totalForegroundMs;
            if (d.longestSessionMs > longest) longest = d.longestSessionMs;
            if (d.longestContinuousMs > longestCont) longestCont = d.longestContinuousMs;
            for (int i = 0; i < 24; i++) hourly[i] += d.hourlyMs[i];
            if (d.apps == null) continue;
            for (UsageEngine.AppUse a : d.apps) {
                if (a == null || a.pkg == null) continue;
                long[] v = agg.get(a.pkg);
                if (v == null) { v = new long[2]; agg.put(a.pkg, v); labels.put(a.pkg, a.label); }
                v[0] += a.ms;
                v[1] += a.sessions;
            }
        }
        List<UsageEngine.AppUse> apps = new ArrayList<UsageEngine.AppUse>();
        for (Map.Entry<String, long[]> e : agg.entrySet()) {
            apps.add(new UsageEngine.AppUse(e.getKey(), labels.get(e.getKey()), e.getValue()[0], (int) e.getValue()[1]));
        }
        Collections.sort(apps, new Comparator<UsageEngine.AppUse>() {
            @Override public int compare(UsageEngine.AppUse a, UsageEngine.AppUse b) {
                return Long.compare(b.ms, a.ms);
            }
        });
        long start = days.get(0) == null ? startOfDay(System.currentTimeMillis()) : days.get(0).dayStart;
        return new UsageEngine.DayUse(start, screen, unlock, total, longest, 0L, longestCont, apps, hourly);
    }

    /** 区间内所有日期的休息统计；空区间返回 null（界面显示空态）。 */
    private UsageEngine.BreakStats breaksOf(List<UsageEngine.DayUse> days) {
        if (days == null || days.isEmpty()) return null;
        UsageEngine.DayUse first = days.get(0);
        UsageEngine.DayUse last = days.get(days.size() - 1);
        if (first == null || last == null) return null;
        return UsageEngine.breaksBetween(ctx, first.dayStart, last.dayStart + 86400000L);
    }

    private Map<String, Drawable> loadIcons(UsageEngine.DayUse day) {
        HashMap<String, Drawable> map = new HashMap<String, Drawable>();
        if (day == null || day.apps == null) return map;
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return map;
        for (int i = 0; i < day.apps.size(); i++) {
            UsageEngine.AppUse a = day.apps.get(i);
            if (a == null || a.pkg == null || map.containsKey(a.pkg)) continue;
            Drawable d = loadIcon(pm, a.pkg);
            if (d != null) map.put(a.pkg, d);
        }
        return map;
    }

    private Drawable loadIcon(PackageManager pm, String pkg) {
        if (pkg == null) return null;
        synchronized (iconCache) {
            Drawable cached = iconCache.get(pkg);
            if (cached != null) return cached;
        }
        if (pm == null) return null;
        Drawable d = null;
        try { d = pm.getApplicationIcon(pkg); } catch (Throwable ignored) { }
        if (d != null) {
            synchronized (iconCache) {
                if (iconCache.size() < 256) iconCache.put(pkg, d);
            }
        }
        return d;
    }

    /** 渲染兜底用的系统默认图标；只用于显示，不写进图标缓存。 */
    private Drawable defaultIcon() {
        if (defaultIcon == null) {
            try {
                PackageManager pm = ctx.getPackageManager();
                if (pm != null) defaultIcon = pm.getDefaultActivityIcon();
            } catch (Throwable ignored) { }
        }
        return defaultIcon;
    }

    private ExecutorService executor() {
        if (io == null || io.isShutdown()) io = Executors.newSingleThreadExecutor();
        return io;
    }

    // ---------- 渲染 ----------

    private void render(Snapshot s) {
        if (skelTask != null) { removeCallbacks(skelTask); skelTask = null; }
        hideSkeleton(true);
        everRendered = true;
        remember(s);
        dateTv.setText(dateLabel(s));
        updateToggles();

        UsageEngine.DayUse day = s.day;
        lastDay = day;
        lastRange = s.range;
        lastIcons = s.icons;
        if (day == null) {
            showEmpty(s.ok);
            return;
        }
        boolean empty = !s.ok || (day.screenOnMs <= 0 && day.totalForegroundMs <= 0 && day.unlockCount <= 0);
        if (empty) {
            showEmpty(s.ok);
            return;
        }
        showContent();

        int highlight = -1;
        if (s.isRange && s.range != null && !s.range.isEmpty()) {
            int n = s.range.size();
            long[] vals = new long[n];
            long[] starts = new long[n];
            String[] labels = new String[n];
            Calendar cal = Calendar.getInstance();
            for (int i = 0; i < n; i++) {
                UsageEngine.DayUse d = s.range.get(i);
                if (d != null) {
                    vals[i] = d.screenOnMs;
                    starts[i] = d.dayStart;
                }
                cal.setTimeInMillis(d == null ? System.currentTimeMillis() : d.dayStart);
                labels[i] = (cal.get(Calendar.MONTH) + 1) + "/" + cal.get(Calendar.DAY_OF_MONTH);
            }
            hourChart.setData(vals, labels, -1, lineMode, false);
            hourChart.setDayStarts(starts);
        } else {
            highlight = (mode == MODE_TODAY)
                    ? Calendar.getInstance().get(Calendar.HOUR_OF_DAY) : -1;
            hourChart.setData(day.hourlyMs, null, highlight, lineMode, true);
        }
        totalTv.setText(durShort(day.screenOnMs));

        UsageEngine.BreakStats br = s.br;
        int done = br == null ? 0 : br.completed;
        int early = br == null ? 0 : br.early;
        int skip = br == null ? 0 : br.skipped;
        int total = br == null ? 0 : br.total;
        int full = Math.max(0, done - early);
        int base = Math.max(0, total - skip);
        boolean today = mode == MODE_TODAY;
        boolean hasBreak = total > 0;
        String breakLabel;
        if (s.isRange) breakLabel = "区间休息";
        else if (today) breakLabel = "今日休息";
        else if (mode == MODE_YESTERDAY) breakLabel = "昨日休息";
        else breakLabel = "当日休息";
        breakDurLabelTv.setText(breakLabel);
        breakDurLabelTv.setVisibility(hasBreak ? VISIBLE : GONE);
        breakValues.setVisibility(hasBreak ? VISIBLE : GONE);
        breakBar.setVisibility(hasBreak ? VISIBLE : GONE);
        breakBreakdown.setVisibility(hasBreak ? VISIBLE : GONE);
        breakEmptyTv.setVisibility(hasBreak ? GONE : VISIBLE);
        if (!hasBreak) {
            breakRateTv.setText("—");
            breakDurTv.setText("—");
            if (s.isRange) breakEmptyTv.setText("这段时间内还没有休息记录");
            else if (today) breakEmptyTv.setText("今天还没有休息记录，完成休息后会显示达标率");
            else if (mode == MODE_YESTERDAY) breakEmptyTv.setText("昨天还没有休息记录");
            else breakEmptyTv.setText("这一天还没有休息记录");
            breakBar.setFraction(0f);
        } else {
            breakRateTv.setText(base > 0 ? Math.round(full * 100f / base) + "%" : "—");
            breakDurTv.setText(durBreak(br == null ? 0L : br.breakSec));
            breakDoneTv.setText("完成 " + full);
            breakEarlyTv.setText("提前 " + early);
            breakSkipTv.setText("跳过 " + skip);
            breakBar.setFraction(base > 0 ? (float) full / (float) base : 0f);
        }
        renderApps(day, s.icons);
        lastDataMode = mode;
        lastDataAnchor = anchorDay;
    }

    private String dateLabel(Snapshot s) {
        long today = startOfDay(System.currentTimeMillis());
        long anchor = anchorDay > 0 ? anchorDay : today;
        switch (mode) {
            case MODE_TODAY: return "今天";
            case MODE_YESTERDAY: return "昨天";
            case MODE_7: return rangeLabel(s, 7, anchor);
            case MODE_14: return rangeLabel(s, 14, anchor);
            case MODE_28: return rangeLabel(s, 28, anchor);
            default:
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(anchor);
                return (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日";
        }
    }

    public void setOnClose(Runnable r) {
        onClose = r;
    }

    private TextView arrow(String s) {
        TextView v = text(s, 20, bodyColor, false);
        v.setGravity(Gravity.CENTER);
        return v;
    }

    private void updateToggles() {
        if (barBtn == null || lineBtn == null) return;
        barBtn.setBackground(round(lineMode ? chipColor : accentColor, 9));
        lineBtn.setBackground(round(lineMode ? accentColor : chipColor, 9));
        barBtn.setActive(!lineMode);
        lineBtn.setActive(lineMode);
    }

    private void setLineMode(boolean line) {
        lineMode = line;
        updateToggles();
        redrawChart();
    }

    private void redrawChart() {
        if (lastRange != null && !lastRange.isEmpty()) {
            int n = lastRange.size();
            long[] vals = new long[n];
            long[] starts = new long[n];
            String[] labels = new String[n];
            Calendar cal = Calendar.getInstance();
            for (int i = 0; i < n; i++) {
                UsageEngine.DayUse d = lastRange.get(i);
                if (d != null) {
                    vals[i] = d.screenOnMs;
                    starts[i] = d.dayStart;
                }
                cal.setTimeInMillis(d == null ? System.currentTimeMillis() : d.dayStart);
                labels[i] = (cal.get(Calendar.MONTH) + 1) + "/" + cal.get(Calendar.DAY_OF_MONTH);
            }
            hourChart.setData(vals, labels, -1, lineMode, false);
            hourChart.setDayStarts(starts);
        } else if (lastDay != null) {
            int highlight = mode == MODE_TODAY ? Calendar.getInstance().get(Calendar.HOUR_OF_DAY) : -1;
            hourChart.setData(lastDay.hourlyMs, null, highlight, lineMode, true);
        }
    }

    /** 长按范围图里的某一天：直接跳到该日的单日视图。 */
    private void jumpToDay(long dayStart) {
        long today = startOfDay(System.currentTimeMillis());
        long d0 = startOfDay(dayStart);
        if (d0 > today) d0 = today;
        anchorDay = d0;
        if (d0 == today) mode = MODE_TODAY;
        else if (d0 == addDays(today, -1)) mode = MODE_YESTERDAY;
        else mode = MODE_CUSTOM;
        refresh();
    }

    private void shiftDay(int delta) {
        long today = startOfDay(System.currentTimeMillis());
        long anchor = anchorDay > 0 ? anchorDay : today;
        long nd = addDays(anchor, delta);
        if (nd > today) nd = today;
        anchorDay = nd;
        if (mode == MODE_7 || mode == MODE_14 || mode == MODE_28) {
            refresh();
            return;
        }
        if (nd == today) mode = MODE_TODAY;
        else if (nd == addDays(today, -1)) mode = MODE_YESTERDAY;
        else mode = MODE_CUSTOM;
        refresh();
    }

    private String rangeLabel(Snapshot s, int n, long end) {
        long start = (s != null && s.rangeStart > 0L)
                ? s.rangeStart : addDays(end, -(n - 1));
        Calendar a = Calendar.getInstance();
        Calendar b = Calendar.getInstance();
        a.setTimeInMillis(start);
        b.setTimeInMillis(end);
        return (a.get(Calendar.MONTH) + 1) + "/" + a.get(Calendar.DAY_OF_MONTH)
                + "–" + (b.get(Calendar.MONTH) + 1) + "/" + b.get(Calendar.DAY_OF_MONTH);
    }

    private void showDateMenu() {
        final long today = startOfDay(System.currentTimeMillis());
        final List<String> items = new ArrayList<String>();
        final List<Integer> modes = new ArrayList<Integer>();
        items.add("今天");
        modes.add(Integer.valueOf(MODE_TODAY));
        items.add("昨天");
        modes.add(Integer.valueOf(MODE_YESTERDAY));
        items.add("过去7天");
        modes.add(Integer.valueOf(MODE_7));
        int extra = availDays > 0 ? availDays : UsageEngine.MAX_DAYS;
        if (extra > 7) {
            items.add(extra >= UsageEngine.MAX_DAYS
                    ? "过去" + UsageEngine.MAX_DAYS + "天" : "过去" + extra + "天");
            modes.add(Integer.valueOf(MODE_28));
        }
        final Dialog d = new Dialog(getContext());
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(cardColor, 16));
        card.setPadding(dp(16), dp(14), dp(16), dp(8));
        TextView title = text("显示时间", 17, titleColor, true);
        title.setPadding(0, 0, 0, dp(6));
        card.addView(title);
        for (int i = 0; i < items.size(); i++) {
            final int target = modes.get(i).intValue();
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(items.get(i), 14, bodyColor, false);
            label.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1.0f));
            row.addView(label);
            TextView mark = text(mode == target ? "✓" : "", 14, accentColor, false);
            mark.setGravity(Gravity.CENTER);
            row.addView(mark, new LinearLayout.LayoutParams(dp(24), dp(44)));
            row.setMinimumHeight(dp(44));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (target == MODE_TODAY) { mode = MODE_TODAY; anchorDay = today; }
                    else if (target == MODE_YESTERDAY) { mode = MODE_YESTERDAY; anchorDay = addDays(today, -1); }
                    else if (target == MODE_7) { mode = MODE_7; anchorDay = today; }
                    else { mode = MODE_28; anchorDay = today; }
                    refresh();
                    d.dismiss();
                }
            });
            card.addView(row, new LinearLayout.LayoutParams(MP, dp(44)));
            if (i != items.size() - 1) {
                View div = new View(getContext());
                div.setBackgroundColor(dividerColor);
                LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(MP, Math.max(1, dp(0.6f)));
                dl.topMargin = dp(2);
                dl.bottomMargin = dp(2);
                card.addView(div, dl);
            }
        }
        View pickDiv = new View(getContext());
        pickDiv.setBackgroundColor(dividerColor);
        LinearLayout.LayoutParams pdl = new LinearLayout.LayoutParams(MP, Math.max(1, dp(0.6f)));
        pdl.topMargin = dp(2);
        pdl.bottomMargin = dp(2);
        card.addView(pickDiv, pdl);
        LinearLayout pickRow = new LinearLayout(getContext());
        pickRow.setOrientation(LinearLayout.HORIZONTAL);
        pickRow.setGravity(Gravity.CENTER_VERTICAL);
        pickRow.setMinimumHeight(dp(44));
        TextView pickLabel = text("选择日期", 14, bodyColor, false);
        pickLabel.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        pickRow.addView(pickLabel);
        TextView pickMark = text("›", 20, bodyColor, false);
        pickMark.setGravity(Gravity.CENTER);
        pickRow.addView(pickMark, new LinearLayout.LayoutParams(dp(24), dp(44)));
        pickRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                d.dismiss();
                showDatePicker();
            }
        });
        card.addView(pickRow, new LinearLayout.LayoutParams(MP, dp(44)));
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.32f);
            w.setLayout(dp(300), WC);
            w.setGravity(Gravity.CENTER);
        }
        d.show();
    }

    private void showDatePicker() {
        new DateCalendarPicker();
    }

    private void renderApps(UsageEngine.DayUse day, Map<String, Drawable> icons) {
        appList.removeAllViews();
        appMoreTv.setVisibility(GONE);
        List<UsageEngine.AppUse> apps = day == null ? null : day.apps;
        if (apps == null || apps.isEmpty()) {
            if (appRightTv != null) appRightTv.setText("");
            TextView hint = text(mode == MODE_TODAY
                    ? "今天还没有应用使用记录" : "该时段还没有应用使用记录", 12, faintColor, false);
            hint.setPadding(0, dp(12), 0, dp(2));
            appList.addView(hint);
            return;
        }

        int total = apps.size();
        if (appRightTv != null) appRightTv.setText("共 " + total + " 个");
        long maxMs = 1;
        long sumMs = Math.max(1, day.totalForegroundMs);
        for (int i = 0; i < total; i++) {
            UsageEngine.AppUse a = apps.get(i);
            if (a != null && a.ms > maxMs) maxMs = a.ms;
        }

        int added = 0;
        for (int i = 0; i < total; i++) {
            UsageEngine.AppUse a = apps.get(i);
            if (a == null || a.ms <= 0) continue;
            Drawable icon = icons == null ? null : icons.get(a.pkg);
            if (icon == null) icon = defaultIcon();
            float frac = (float) ((double) a.ms / (double) maxMs);
            float pct = (float) (a.ms * 100.0 / sumMs);
            appList.addView(appRow(a, icon, frac, pct));
            added++;
        }
        if (added == 0) {
            TextView hint = text(mode == MODE_TODAY
                    ? "今天还没有应用使用记录" : "该时段还没有应用使用记录", 12, faintColor, false);
            hint.setPadding(0, dp(12), 0, dp(2));
            appList.addView(hint);
        }
    }

    private View appRow(UsageEngine.AppUse a, Drawable icon, float frac, float pct) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(13), 0, dp(13));

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (icon != null) iv.setImageDrawable(icon);
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        ivLp.rightMargin = dp(12);
        row.addView(iv, ivLp);

        LinearLayout mid = new LinearLayout(ctx);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));

        LinearLayout nameRow = new LinearLayout(ctx);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(safeLabel(a), 15.5f, titleColor, false);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        nameRow.addView(name);
        mid.addView(nameRow);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(7), 0, 0);
        View fill = new View(ctx);
        fill.setBackground(round(accentDim, 3));
        View rest = new View(ctx);
        rest.setBackground(round(trackColor, 3));
        LinearLayout.LayoutParams fillLp = new LinearLayout.LayoutParams(0, dp(3),
                Math.max(0.02f, Math.min(1f, frac)));
        bar.addView(fill, fillLp);
        if (frac < 1f) {
            bar.addView(rest, new LinearLayout.LayoutParams(0, dp(3), Math.max(0.01f, 1f - frac)));
        }
        mid.addView(bar, new LinearLayout.LayoutParams(MP, dp(3)));
        row.addView(mid);

        LinearLayout right = new LinearLayout(ctx);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        TextView time = text(durShort(a.ms), 13.5f, bodyColor, false);
        time.setGravity(Gravity.END);
        TextView pctTv = text(fmtPct(pct), 11.5f, faintColor, false);
        pctTv.setGravity(Gravity.END);
        pctTv.setPadding(0, dp(2), 0, 0);
        right.addView(time);
        right.addView(pctTv);
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(dp(92), WC);
        timeLp.leftMargin = dp(10);
        row.addView(right, timeLp);
        return row;
    }

    // ---------- 空态/加载 ----------

    /** 120ms 内还没出数据才显示骨架，避免快速命中时闪一下。 */
    private void scheduleSkeleton() {
        if (skelTask != null) return;
        skelTask = new Runnable() {
            @Override public void run() {
                skelTask = null;
                if (everRendered) return;
                showLoading();
            }
        };
        postDelayed(skelTask, 120L);
    }

    private boolean renderCacheIfFresh() {
        String key = cacheKey();
        Snapshot cached;
        long at;
        synchronized (snapCache) {
            cached = snapCache.get(key);
            Long t = snapCacheAt.get(key);
            at = t == null ? 0L : t;
        }
        if (cached == null || at <= 0L) return false;
        if (SystemClock.elapsedRealtime() - at > CACHE_MS) {
            synchronized (snapCache) {
                snapCache.remove(key);
                snapCacheAt.remove(key);
            }
            return false;
        }
        render(cached);
        return true;
    }

    private void remember(Snapshot s) {
        if (s == null) return;
        String key = cacheKey();
        long now = SystemClock.elapsedRealtime();
        synchronized (snapCache) {
            snapCache.remove(key);
            snapCache.put(key, s);
            snapCacheAt.put(key, now);
            while (snapCache.size() > SNAP_CACHE_MAX) {
                java.util.Iterator<String> it = snapCache.keySet().iterator();
                if (!it.hasNext()) break;
                String old = it.next();
                it.remove();
                snapCacheAt.remove(old);
            }
        }
    }

    private String cacheKey() {
        long anchor = anchorDay > 0 ? anchorDay : startOfDay(System.currentTimeMillis());
        return mode + ":" + anchor;
    }

    private void showLoading() {
        if (everRendered) return;
        ensureSkeleton();
        skelShown = true;
        skelShownAt = SystemClock.elapsedRealtime();
        emptyBox.setVisibility(GONE);
        scroll.setVisibility(GONE);
        skelPage.animate().cancel();
        skelPage.setAlpha(0f);
        skelPage.setVisibility(VISIBLE);
        skelPage.animate().alpha(1f).setDuration(MainActivity.D_FAST)
                .setInterpolator(MainActivity.STANDARD).start();
        startBreathe();
    }

    private void hideSkeleton(boolean fade) {
        if (skelPage == null) return;
        stopBreathe();
        skelShown = false;
        if (skelPage.getVisibility() != VISIBLE) return;
        if (!fade) {
            skelPage.setVisibility(GONE);
            skelPage.setAlpha(0f);
            return;
        }
        final View p = skelPage;
        p.animate().cancel();
        p.animate().alpha(0f).setDuration(MainActivity.D_FAST)
                .setInterpolator(MainActivity.EXIT).withEndAction(new Runnable() {
            @Override public void run() { p.setVisibility(GONE); }
        }).start();
    }

    private void startBreathe() {
        stopBreathe();
        if (!animatorsOn()) {
            for (int i = 0; i < skelBoxes.size(); i++) skelBoxes.get(i).setAlpha(1f);
            return;
        }
        breathe = ValueAnimator.ofFloat(0.55f, 1f);
        breathe.setDuration(MainActivity.D_LOOP);
        breathe.setRepeatCount(ValueAnimator.INFINITE);
        breathe.setRepeatMode(ValueAnimator.REVERSE);
        breathe.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float v = (Float) a.getAnimatedValue();
                for (int i = 0; i < skelBoxes.size(); i++) skelBoxes.get(i).setAlpha(v);
            }
        });
        breathe.start();
    }

    private void stopBreathe() {
        if (breathe != null) {
            breathe.cancel();
            breathe = null;
        }
    }

    private boolean animatorsOn() {
        try {
            return MainActivity.motion();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private View skelBlock(int wDp, int hDp, int color, float radiusDp, float leftDp, float topDp) {
        View v = new View(ctx);
        v.setBackground(round(color, (int) radiusDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(wDp), dp(hDp));
        lp.leftMargin = dp(leftDp);
        lp.topMargin = dp(topDp);
        v.setLayoutParams(lp);
        skelBoxes.add(v);
        return v;
    }

    private void ensureSkeleton() {
        if (skelPage != null) return;
        boolean dark = (ctx.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int box = dark ? 0xFF22303F : 0xFFE6ECF4;
        int box2 = dark ? 0xFF1B2735 : 0xFFDDE6F0;
        int plot = dark ? 0xFF0E1725 : 0xFFF6F9FD;

        LinearLayout page = new LinearLayout(ctx);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(embedded ? 12f : 16f), dp(embedded ? 0f : 14f),
                dp(embedded ? 12f : 16f), dp(22));
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        page.setContentDescription("正在加载用眼数据");

        // 头部：加载时仍能关闭
        if (!embedded) {
            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = text("用眼数据", 24, titleColor, true);
            title.setLetterSpacing(0.02f);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
            TextView close = text("✕", 17, bodyColor, false);
            close.setGravity(Gravity.CENTER);
            close.setPadding(dp(10), dp(4), dp(10), dp(4));
            close.setBackground(round(chipColor, 14));
            close.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { if (onClose != null) onClose.run(); }
            });
            head.addView(title);
            head.addView(close);
            page.addView(head, new LinearLayout.LayoutParams(MP, WC));
        }

        // 图表卡
        LinearLayout chart = new LinearLayout(ctx);
        chart.setOrientation(LinearLayout.VERTICAL);
        chart.setPadding(dp(16), dp(16), dp(16), dp(14));
        chart.setBackground(roundGrad(dark ? 0xFF17243A : 0xFFFFFFFF,
                dark ? 0xFF0F1929 : 0xFFFDFEFF, 24));
        LinearLayout.LayoutParams chartLp = new LinearLayout.LayoutParams(MP, WC);
        chartLp.topMargin = dp(embedded ? 8 : 14);
        page.addView(chart, chartLp);

        LinearLayout chartHead = new LinearLayout(ctx);
        chartHead.setOrientation(LinearLayout.HORIZONTAL);
        chartHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView chartLabel = text("应用使用趋势", 12.5f, faintColor, false);
        chartHead.addView(chartLabel);

        LinearLayout dateNav = new LinearLayout(ctx);
        dateNav.setOrientation(LinearLayout.HORIZONTAL);
        dateNav.setGravity(Gravity.CENTER_VERTICAL);
        dateNav.setBackground(round(chipColor, 15));
        TextView prev = arrow("‹");
        TextView today = text("今天", 12.5f, titleColor, false);
        today.setGravity(Gravity.CENTER);
        today.setSingleLine(true);
        today.setMinWidth(dp(54));
        TextView nextArrow = arrow("›");
        dateNav.addView(prev, new LinearLayout.LayoutParams(dp(32), dp(30)));
        dateNav.addView(today, new LinearLayout.LayoutParams(WC, dp(30)));
        dateNav.addView(nextArrow, new LinearLayout.LayoutParams(dp(32), dp(30)));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(WC, dp(30));
        dlp.leftMargin = dp(10);
        chartHead.addView(dateNav, dlp);
        chartHead.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        chartHead.addView(skelBlock(24, 16, box, 8f, 0, 0));
        chartHead.addView(skelBlock(24, 16, box, 8f, 2, 0));
        chart.addView(chartHead, new LinearLayout.LayoutParams(MP, WC));

        View plotView = new View(ctx);
        plotView.setBackground(round(plot, 12));
        LinearLayout.LayoutParams plotLp = new LinearLayout.LayoutParams(MP, dp(242));
        plotLp.topMargin = dp(6);
        chart.addView(plotView, plotLp);

        LinearLayout foot = new LinearLayout(ctx);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, dp(12), 0, 0);
        foot.addView(text("总使用量", 20, bodyColor, false), new LinearLayout.LayoutParams(0, WC, 1f));
        foot.addView(skelBlock(80, 24, box, 5f, 0, 0));
        chart.addView(foot, new LinearLayout.LayoutParams(MP, WC));

        // 概览卡
        LinearLayout overview = new LinearLayout(ctx);
        overview.setOrientation(LinearLayout.VERTICAL);
        overview.setPadding(dp(18), dp(16), dp(18), dp(16));
        overview.setBackground(round(cardColor, 22));
        LinearLayout.LayoutParams ovLp = new LinearLayout.LayoutParams(MP, WC);
        ovLp.topMargin = dp(14);
        page.addView(overview, ovLp);

        LinearLayout breakLabels = new LinearLayout(ctx);
        breakLabels.setOrientation(LinearLayout.HORIZONTAL);
        breakLabels.setGravity(Gravity.CENTER_VERTICAL);
        TextView breakTitle = text("休息达标", 12.5f, bodyColor, false);
        breakTitle.setLayoutParams(new LinearLayout.LayoutParams(0, WC, 1f));
        breakLabels.addView(breakTitle);
        breakLabels.addView(text("今日休息", 12.5f, bodyColor, false));
        overview.addView(breakLabels, new LinearLayout.LayoutParams(MP, WC));

        LinearLayout breakValues = new LinearLayout(ctx);
        breakValues.setOrientation(LinearLayout.HORIZONTAL);
        breakValues.setGravity(Gravity.CENTER_VERTICAL);
        breakValues.addView(skelBlock(56, 24, box, 6f, 0, 0));
        breakValues.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        breakValues.addView(skelBlock(80, 24, box, 6f, 0, 0));
        overview.addView(breakValues, new LinearLayout.LayoutParams(MP, WC));

        View barTrack = new View(ctx);
        barTrack.setBackground(round(trackColor, 2));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(MP, dp(4));
        barLp.topMargin = dp(4);
        overview.addView(barTrack, barLp);

        LinearLayout breakBreakdown = new LinearLayout(ctx);
        breakBreakdown.setOrientation(LinearLayout.HORIZONTAL);
        breakBreakdown.setGravity(Gravity.CENTER_VERTICAL);
        breakBreakdown.addView(skelBlock(46, 10, box2, 4f, 0, 0));
        breakBreakdown.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        breakBreakdown.addView(skelBlock(46, 10, box2, 4f, 0, 0));
        breakBreakdown.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
        breakBreakdown.addView(skelBlock(46, 10, box2, 4f, 0, 0));
        LinearLayout.LayoutParams bdLp = new LinearLayout.LayoutParams(MP, WC);
        bdLp.topMargin = dp(6);
        overview.addView(breakBreakdown, bdLp);

        // 排行
        LinearLayout appHead = new LinearLayout(ctx);
        appHead.setOrientation(LinearLayout.HORIZONTAL);
        appHead.setGravity(Gravity.CENTER_VERTICAL);
        appHead.setPadding(0, dp(28), 0, dp(2));
        TextView appTitle = text("使用最多的应用", 17, titleColor, true);
        appHead.addView(appTitle, new LinearLayout.LayoutParams(0, WC, 1f));
        page.addView(appHead, new LinearLayout.LayoutParams(MP, WC));

        LinearLayout rows = new LinearLayout(ctx);
        rows.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 6; i++) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MP, dp(68));
            rows.addView(row, rlp);
            View iconBox = new View(ctx);
            iconBox.setBackground(round(box2, 10));
            row.addView(iconBox, new LinearLayout.LayoutParams(dp(42), dp(42)));
            row.addView(skelBlock(118 + (i % 2) * 24, 16, box, 6f, 12, 0));
            row.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
            View timeBar = new View(ctx);
            timeBar.setBackground(round(box, 6));
            row.addView(timeBar, new LinearLayout.LayoutParams(dp(44), dp(12)));
        }
        page.addView(rows);

        skelPage = page;
        skelPage.setVisibility(GONE);
        addView(skelPage, new FrameLayout.LayoutParams(MP, MP));
    }

    private void showEmpty(boolean permissionOk) {
        scroll.setVisibility(GONE);
        emptyBox.setVisibility(VISIBLE);
        if (!permissionOk) {
            emptyTitle.setText("需要开启应用使用情况权限");
            emptySub.setText("系统设置 → 权限 → 使用情况访问 → 护眼助手");
        } else if (mode == MODE_TODAY) {
            emptyTitle.setText("今天还没有用眼数据");
            emptySub.setText("解锁、使用应用后，这里会显示屏幕时间与分应用排行");
        } else if (mode == MODE_YESTERDAY) {
            emptyTitle.setText("昨天还没有用眼数据");
            emptySub.setText("当天没有记录到屏幕时间与分应用排行");
        } else if (mode == MODE_7 || mode == MODE_14 || mode == MODE_28) {
            emptyTitle.setText("这段时间还没有用眼数据");
            emptySub.setText("这段时间没有记录到屏幕时间与分应用排行");
        } else {
            emptyTitle.setText("这一天还没有用眼数据");
            emptySub.setText("当天没有记录到屏幕时间与分应用排行");
        }
    }

    /** 空数据页点击任意位置后，回到最近一次有数据的视图；没有可回退的视图则回到今天。 */
    private void leaveEmpty() {
        if (lastDataMode >= 0) {
            mode = lastDataMode;
            anchorDay = lastDataAnchor;
            showContent();
            refresh();
        } else {
            mode = MODE_TODAY;
            anchorDay = startOfDay(System.currentTimeMillis());
            refresh();
        }
    }

    private void showContent() {
        emptyBox.setVisibility(GONE);
        scroll.setVisibility(VISIBLE);
    }

    // ---------- 小工具 ----------

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        return tv;
    }

    private View vLine() {
        View v = new View(ctx);
        v.setBackgroundColor(dividerColor);
        return v;
    }

    private int dp(float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable roundGrad(int top, int bottom, int radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{top, bottom});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private String safeLabel(UsageEngine.AppUse a) {
        if (a == null) return "—";
        if (a.label != null && a.label.length() > 0) return a.label;
        return a.pkg == null ? "—" : a.pkg;
    }

    private String durShort(long ms) {
        if (ms <= 0L) return "—";
        long sec = ms / 1000L;
        if (sec < 60) return "＜1分";
        long min = sec / 60L;
        if (min < 60) return min + "分";
        long h = min / 60L;
        long m = min % 60L;
        if (m == 0) return h + "时";
        return h + "时" + m + "分";
    }

    private String durBreak(long sec) {
        if (sec <= 0L) return "0秒";
        int s = (int) Math.min(sec, Integer.MAX_VALUE);
        return Util.durBrief(s).replace(" ", "");
    }

    private String fmtPct(float pct) {
        if (pct < 0.05f) return "0.0%";
        return String.format(Locale.US, "%.1f%%", pct);
    }

    private String todayLabel() {
        Calendar cal = Calendar.getInstance();
        return (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日";
    }

    private static final class Snapshot {
        boolean ok;
        UsageEngine.DayUse day;
        List<UsageEngine.DayUse> range;
        boolean isRange;
        long rangeStart;
        int requestedDays;
        int rangeDays;
        UsageEngine.BreakStats br;
        long continuousMs;
        Map<String, Drawable> icons;
    }

    // ---------- 24 小时柱状图 ----------

    private final class ChartIcon extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean line;
        private boolean active;

        ChartIcon(boolean line) {
            super(ctx);
            this.line = line;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1.8f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        void setActive(boolean a) {
            active = a;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            p.setColor(active ? titleColor : bodyColor);
            float left = w * 0.22f;
            float right = w * 0.78f;
            if (line) {
                android.graphics.Path path = new android.graphics.Path();
                path.moveTo(left, h * 0.68f);
                path.lineTo(w * 0.38f, h * 0.40f);
                path.lineTo(w * 0.53f, h * 0.58f);
                path.lineTo(w * 0.68f, h * 0.30f);
                path.lineTo(right, h * 0.36f);
                canvas.drawPath(path, p);
            } else {
                float barW = (right - left) / 5f;
                float[] hs = {0.40f, 0.62f, 0.34f};
                for (int i = 0; i < 3; i++) {
                    float x = left + (i * 2) * barW;
                    canvas.drawRoundRect(new RectF(x, h * (1f - hs[i]), x + barW, h * 0.74f),
                            barW * 0.3f, barW * 0.3f, p);
                }
            }
        }
    }

    /**
     * 年/月/日日历选择器：标题 2026年12月，点击标题展开年份切换与月份网格。
     * 有归档数据的日期/月份/年份才可点击；没有数据的方向不显示箭头。
     */
    private final class DateCalendarPicker {
        private final Dialog dialog;
        private final int minYear = 2000;
        private final long todayStart;
        private final int todayYear;
        private final int todayMonth;
        private final int selectedYear;
        private final int selectedMonth;
        private final int selectedDay;
        private final boolean hasSelectedDay;
        private int year;
        private int month;
        private boolean quickMode;
        private int quickYear;
        private int[] dataYears = new int[0];
        private final LinearLayout weekRow;
        private final LinearLayout grid;
        private final LinearLayout monthGrid;
        private final TextView titleTv;
        private final TextView titleHint;
        private final TextView prevArrow;
        private final TextView nextArrow;

        DateCalendarPicker() {
            Calendar tc = Calendar.getInstance();
            todayStart = startOfDay(tc.getTimeInMillis());
            tc.setTimeInMillis(todayStart);
            todayYear = tc.get(Calendar.YEAR);
            todayMonth = tc.get(Calendar.MONTH);

            long anchor = anchorDay > 0 ? startOfDay(anchorDay) : todayStart;
            if (anchor > todayStart) anchor = todayStart;
            Calendar init = Calendar.getInstance();
            init.setTimeInMillis(anchor);
            year = init.get(Calendar.YEAR);
            month = init.get(Calendar.MONTH);
            if (year < minYear) {
                year = minYear;
                month = 0;
            }
            if (year > todayYear || (year == todayYear && month > todayMonth)) {
                year = todayYear;
                month = todayMonth;
            }

            boolean single = mode == MODE_TODAY || mode == MODE_YESTERDAY || mode == MODE_CUSTOM;
            hasSelectedDay = single;
            if (single) {
                selectedYear = init.get(Calendar.YEAR);
                selectedMonth = init.get(Calendar.MONTH);
                selectedDay = init.get(Calendar.DAY_OF_MONTH);
            } else {
                selectedYear = -1;
                selectedMonth = -1;
                selectedDay = -1;
            }

            dialog = new Dialog(getContext());
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout card = new LinearLayout(getContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(round(cardColor, 20));
            card.setPadding(dp(16), dp(18), dp(16), dp(12));

            LinearLayout header = new LinearLayout(getContext());
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            prevArrow = arrow("‹");
            prevArrow.setGravity(Gravity.CENTER);
            header.addView(prevArrow, new LinearLayout.LayoutParams(dp(40), dp(44)));

            LinearLayout titleRow = new LinearLayout(getContext());
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER);
            titleRow.setClickable(true);
            titleRow.setContentDescription("切换年份和月份");
            titleTv = text("", 21, titleColor, false);
            titleTv.setGravity(Gravity.CENTER_VERTICAL);
            titleRow.addView(titleTv, new LinearLayout.LayoutParams(WC, WC));
            titleHint = text("▾", 12, bodyColor, false);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(WC, WC);
            hintLp.leftMargin = dp(3);
            titleRow.addView(titleHint, hintLp);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            titleLp.gravity = Gravity.CENTER;
            header.addView(titleRow, titleLp);

            nextArrow = arrow("›");
            nextArrow.setGravity(Gravity.CENTER);
            header.addView(nextArrow, new LinearLayout.LayoutParams(dp(40), dp(44)));
            card.addView(header, new LinearLayout.LayoutParams(MP, WC));

            weekRow = new LinearLayout(getContext());
            weekRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams weekLp = new LinearLayout.LayoutParams(MP, WC);
            weekLp.topMargin = dp(4);
            String[] weekdays = {"一", "二", "三", "四", "五", "六", "日"};
            for (int i = 0; i < weekdays.length; i++) {
                TextView w = text(weekdays[i], 11.5f, accentColor, false);
                w.setGravity(Gravity.CENTER);
                weekRow.addView(w, new LinearLayout.LayoutParams(0, dp(28), 1f));
            }
            card.addView(weekRow, weekLp);

            grid = new LinearLayout(getContext());
            grid.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(MP, WC);
            gridLp.topMargin = dp(2);
            card.addView(grid, gridLp);

            monthGrid = new LinearLayout(getContext());
            monthGrid.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams monthLp = new LinearLayout.LayoutParams(MP, WC);
            monthLp.topMargin = dp(10);
            card.addView(monthGrid, monthLp);

            prevArrow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (quickMode) stepQuickYear(-1);
                    else moveMonth(-1);
                }
            });
            nextArrow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (quickMode) stepQuickYear(1);
                    else moveMonth(1);
                }
            });
            titleRow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    toggleQuickMode();
                }
            });

            dialog.setContentView(card);
            Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(0));
                w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(0.32f);
                int width = dp(336);
                int screenW = getResources().getDisplayMetrics().widthPixels;
                width = Math.min(width, screenW - dp(24));
                w.setLayout(Math.max(dp(280), width), WC);
                w.setGravity(Gravity.CENTER);
            }
            refreshCalendar();
            dialog.show();
        }

        private void toggleQuickMode() {
            if (quickMode) {
                quickMode = false;
                refreshCalendar();
                return;
            }
            quickMode = true;
            quickYear = year;
            dataYears = UsageEngine.archivedYears(ctx);
            refreshQuickPanel();
        }

        private void stepQuickYear(int delta) {
            int target = nearestDataYear(quickYear + delta, delta > 0 ? 1 : -1);
            if (target < 0) return;
            quickYear = target;
            refreshQuickPanel();
        }

        private int nearestDataYear(int from, int dir) {
            int y = from;
            while (y >= minYear && y <= todayYear) {
                if (yearHasData(y)) return y;
                y += dir;
            }
            return -1;
        }

        private boolean yearHasData(int y) {
            if (y < minYear || y > todayYear) return false;
            if (y == todayYear || y == year) return true;
            for (int i = 0; i < dataYears.length; i++) {
                if (dataYears[i] == y) return true;
            }
            return false;
        }

        private void moveMonth(int delta) {
            int idx = year * 12 + month + delta;
            int minIdx = minYear * 12;
            int maxIdx = todayYear * 12 + todayMonth;
            if (idx < minIdx || idx > maxIdx) return;
            year = idx / 12;
            month = idx % 12;
            refreshCalendar();
        }

        private boolean[] monthData(int y, int m) {
            long start = dayStartOf(y, m, 1);
            long end = dayStartOf(y, m + 1, 1);
            boolean[] flags = UsageEngine.archivedDays(ctx, start, end);
            if (flags == null) flags = new boolean[0];
            if (todayStart >= start && todayStart < end) {
                int ti = (int) ((todayStart - start) / 86400000L);
                if (ti >= 0 && ti < flags.length) flags[ti] = true;
            }
            return flags;
        }

        private boolean monthHasData(int y, int m) {
            int idx = y * 12 + m;
            if (idx < minYear * 12 || idx > todayYear * 12 + todayMonth) return false;
            boolean[] flags = monthData(y, m);
            for (int i = 0; i < flags.length; i++) {
                if (flags[i]) return true;
            }
            return false;
        }

        private void setArrowVisible(TextView tv, boolean visible) {
            tv.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
            tv.setEnabled(visible);
            tv.setClickable(visible);
            tv.setTextColor(bodyColor);
        }

        private void refreshCalendar() {
            titleTv.setText(year + "年" + (month + 1) + "月");
            titleHint.setText("▾");
            weekRow.setVisibility(View.VISIBLE);
            grid.setVisibility(View.VISIBLE);
            monthGrid.setVisibility(View.GONE);

            int prevY = year;
            int prevM = month - 1;
            if (prevM < 0) {
                prevM = 11;
                prevY--;
            }
            int nextY = year;
            int nextM = month + 1;
            if (nextM > 11) {
                nextM = 0;
                nextY++;
            }
            int curIdx = year * 12 + month;
            int minIdx = minYear * 12;
            int maxIdx = todayYear * 12 + todayMonth;
            setArrowVisible(prevArrow, curIdx > minIdx && monthHasData(prevY, prevM));
            setArrowVisible(nextArrow, curIdx < maxIdx && monthHasData(nextY, nextM));

            grid.removeAllViews();
            boolean[] flags = monthData(year, month);
            Calendar cal = Calendar.getInstance();
            cal.clear();
            cal.set(Calendar.YEAR, year);
            cal.set(Calendar.MONTH, month);
            cal.set(Calendar.DAY_OF_MONTH, 1);
            int firstOffset = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7;
            int daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            int rows = (firstOffset + daysInMonth + 6) / 7;
            int cell = 0;
            for (int r = 0; r < rows; r++) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int col = 0; col < 7; col++, cell++) {
                    int day = cell - firstOffset + 1;
                    if (day < 1 || day > daysInMonth) {
                        View blank = new View(getContext());
                        blank.setLayoutParams(new LinearLayout.LayoutParams(0, dp(42), 1f));
                        blank.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                        row.addView(blank);
                        continue;
                    }
                    FrameLayout holder = new FrameLayout(getContext());
                    holder.setLayoutParams(new LinearLayout.LayoutParams(0, dp(42), 1f));
                    TextView dayTv = new TextView(getContext());
                    dayTv.setGravity(Gravity.CENTER);
                    dayTv.setTextSize(15);
                    dayTv.setText(String.valueOf(day));
                    holder.addView(dayTv, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));

                    final long dayStart = dayStartOf(year, month, day);
                    boolean future = dayStart > todayStart;
                    boolean selected = hasSelectedDay && day == selectedDay
                            && year == selectedYear && month == selectedMonth;
                    boolean isToday = dayStart == todayStart;
                    boolean hasData = day <= flags.length && flags[day - 1];
                    boolean enabled = !future && (hasData || selected || isToday);
                    if (selected) {
                        dayTv.setTextColor(Color.WHITE);
                        dayTv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                        dayTv.setBackground(round(accentColor, 18));
                        holder.setOnClickListener(dayClickListener(dayStart));
                    } else if (!enabled) {
                        dayTv.setTextColor(faintColor);
                        dayTv.setAlpha(0.8f);
                    } else {
                        dayTv.setTextColor(isToday ? accentColor : titleColor);
                        if (isToday) {
                            dayTv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                        }
                        holder.setOnClickListener(dayClickListener(dayStart));
                    }
                    row.addView(holder);
                }
                grid.addView(row);
            }
        }

        private void refreshQuickPanel() {
            titleTv.setText(quickYear + "年");
            titleHint.setText("▴");
            weekRow.setVisibility(View.GONE);
            grid.setVisibility(View.GONE);
            monthGrid.setVisibility(View.VISIBLE);
            int prevY = nearestDataYear(quickYear - 1, -1);
            int nextY = nearestDataYear(quickYear + 1, 1);
            setArrowVisible(prevArrow, prevY >= 0);
            setArrowVisible(nextArrow, nextY >= 0);
            buildMonthGrid();
        }

        private void buildMonthGrid() {
            monthGrid.removeAllViews();
            Calendar yc = Calendar.getInstance();
            yc.clear();
            yc.set(quickYear, 0, 1, 0, 0, 0);
            long yearStart = startOfDay(yc.getTimeInMillis());
            yc.clear();
            yc.set(quickYear + 1, 0, 1, 0, 0, 0);
            long yearEnd = startOfDay(yc.getTimeInMillis());
            boolean[] days = UsageEngine.archivedDays(ctx, yearStart, yearEnd);
            boolean[] months = new boolean[12];
            if (days != null && days.length > 0) {
                Calendar walk = Calendar.getInstance();
                walk.setTimeInMillis(yearStart);
                for (int i = 0; i < days.length; i++) {
                    if (days[i]) months[walk.get(Calendar.MONTH)] = true;
                    walk.add(Calendar.DAY_OF_MONTH, 1);
                }
            }
            if (quickYear == todayYear) months[todayMonth] = true;
            for (int r = 0; r < 4; r++) {
                LinearLayout row = new LinearLayout(getContext());
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int col = 0; col < 3; col++) {
                    final int m = r * 3 + col;
                    FrameLayout holder = new FrameLayout(getContext());
                    boolean future = quickYear > todayYear
                            || (quickYear == todayYear && m > todayMonth);
                    boolean selected = quickYear == year && m == month;
                    boolean enabled = !future && (months[m] || selected);
                    TextView tv = text((m + 1) + "月", 14, enabled ? titleColor : faintColor, false);
                    tv.setGravity(Gravity.CENTER);
                    if (selected && enabled) {
                        tv.setTextColor(Color.WHITE);
                        tv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                        tv.setBackground(round(accentColor, 17));
                        int ph = dp(13);
                        int pv = dp(6);
                        tv.setPadding(ph, pv, ph, pv);
                    } else if (!enabled) {
                        tv.setAlpha(0.8f);
                    }
                    holder.addView(tv, new FrameLayout.LayoutParams(WC, WC, Gravity.CENTER));
                    if (enabled) {
                        final int fm = m;
                        holder.setOnClickListener(new View.OnClickListener() {
                            @Override public void onClick(View v) {
                                year = quickYear;
                                month = fm;
                                quickMode = false;
                                refreshCalendar();
                            }
                        });
                    }
                    row.addView(holder, new LinearLayout.LayoutParams(0, dp(44), 1f));
                }
                monthGrid.addView(row);
            }
        }

        private View.OnClickListener dayClickListener(final long dayStart) {
            return new View.OnClickListener() {
                @Override public void onClick(View v) {
                    dialog.dismiss();
                    jumpToDay(dayStart);
                }
            };
        }

        private long dayStartOf(int y, int m, int d) {
            Calendar cal = Calendar.getInstance();
            cal.clear();
            cal.set(y, m, d, 0, 0, 0);
            cal.set(Calendar.MILLISECOND, 0);
            return cal.getTimeInMillis();
        }
    }

    /** 休息达标进度条：轨道常显，填充长度跟随完成率。 */
    private static final class RestBar extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float fraction = 0f;

        RestBar(Context c, int trackColor, int fillColor) {
            super(c);
            trackPaint.setColor(trackColor);
            fillPaint.setColor(fillColor);
        }

        void setFraction(float f) {
            float clamped = Math.max(0f, Math.min(1f, f));
            if (Math.abs(clamped - fraction) < 0.001f) return;
            fraction = clamped;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h / 2f;
            canvas.drawRoundRect(new RectF(0, 0, w, h), r, r, trackPaint);
            if (fraction > 0f) {
                canvas.drawRoundRect(new RectF(0, 0, w * fraction, h), r, r, fillPaint);
            }
        }
    }

    private static final class HourChart extends View {
        private static final long HOUR_MAX_MS = 60L * 60000L;
        private static final int HOURS = 24;

        /** 长按某一小时的回调；只在小时轴模式触发。 */
        interface OnHourLongPress {
            void onHour(int hour);
        }

        /** 长按某一天的回调；只在日轴模式触发。 */
        interface OnDayLongPress {
            void onDay(long dayStart);
        }

        private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int accent;
        private final int accentDim;
        private final int track;
        private final int labelColor;
        private final int faintColor;
        private long[] data = new long[HOURS];
        private String[] labels;
        private long[] dayStarts;
        private int[] dayTicks;
        private int selected = -1;
        private int detailHour = -1;
        private int bubbleIdx = -1;
        private int cardColor;
        private final Runnable hideBubbleTask = new Runnable() {
            @Override public void run() {
                if (bubbleIdx >= 0) { bubbleIdx = -1; invalidate(); }
            }
        };
        private boolean lineMode = false;
        private boolean hourly = true;
        private OnHourLongPress hourListener;
        private OnDayLongPress dayListener;
        private final float touchSlop;
        private float downX, downY;
        private boolean pressing;
        private final Runnable pressTask = new Runnable() {
            @Override public void run() {
                if (!pressing) return;
                if (!hourly) {
                    pressing = false;
                    bubbleIdx = -1;
                    removeCallbacks(hideBubbleTask);
                    int idx = rangeAtX(downX);
                    if (idx < 0 || dayStarts == null || idx >= dayStarts.length) return;
                    long d = dayStarts[idx];
                    if (d <= 0L) return;
                    invalidate();
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    if (dayListener != null) dayListener.onDay(d);
                    return;
                }
                pressing = false;
                bubbleIdx = -1;
                removeCallbacks(hideBubbleTask);
                int hour = hourAtX(downX);
                if (hour < 0) return;
                detailHour = hour;
                invalidate();
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                if (hourListener != null) hourListener.onHour(hour);
            }
        };

        HourChart(Context c, int accent, int accentDim, int track, int labelColor, int faintColor,
                  int cardBg) {
            super(c);
            this.accent = accent;
            this.accentDim = accentDim;
            this.track = track;
            this.cardColor = cardBg;
            this.labelColor = labelColor;
            this.faintColor = faintColor;
            touchSlop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(dp(2f));
            linePaint.setStrokeCap(Paint.Cap.ROUND);
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            fillPaint.setStyle(Paint.Style.FILL);
            gridPaint.setStyle(Paint.Style.STROKE);
            gridPaint.setStrokeWidth(dp(1f));
        }

        private float dp(float v) {
            return v * getResources().getDisplayMetrics().density;
        }

        void setOnHourLongPress(OnHourLongPress l) {
            hourListener = l;
        }

        void setOnDayLongPress(OnDayLongPress l) {
            dayListener = l;
        }

        void setDayStarts(long[] starts) {
            dayStarts = starts;
        }

        void setDetailHour(int hour) {
            detailHour = hour;
            bubbleIdx = -1;
            removeCallbacks(hideBubbleTask);
            invalidate();
        }

        void setData(long[] d, String[] lbs, int hour, boolean line, boolean hourlyMode) {
            data = d == null ? new long[0] : d;
            labels = lbs;
            selected = hour;
            lineMode = line;
            hourly = hourlyMode;
            dayStarts = null;
            detailHour = -1;
            bubbleIdx = -1;
            removeCallbacks(hideBubbleTask);
            pressing = false;
            removeCallbacks(pressTask);
            invalidate();
        }

        /** 长按落点对应的小时：x 轴等分 24 格，结果夹在 0~23。 */
        int hourAtX(float x) {
            float chartW = getWidth() - dp(22f);
            if (chartW <= 0f) return -1;
            float slot = chartW / HOURS;
            int hour = (int) Math.floor(x / slot);
            if (hour < 0) hour = 0;
            if (hour > HOURS - 1) hour = HOURS - 1;
            return hour;
        }

        /** 日轴落点对应的下标：柱状按槽位，折线按最近的点。 */
        int rangeAtX(float x) {
            int n = data.length;
            float chartW = getWidth() - dp(22f);
            if (n <= 0 || chartW <= 0f) return -1;
            if (lineMode) {
                if (n == 1) return 0;
                float step = chartW / (float) (n - 1);
                int i = Math.round(x / step);
                if (i < 0) i = 0;
                if (i > n - 1) i = n - 1;
                return i;
            }
            float step = chartW / (float) n;
            int i = (int) Math.floor(x / step);
            if (i < 0) i = 0;
            if (i > n - 1) i = n - 1;
            return i;
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent ev) {
            if (data.length <= 0) return false;
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    pressing = true;
                    removeCallbacks(pressTask);
                    removeCallbacks(hideBubbleTask);
                    postDelayed(pressTask, 400L);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if (pressing && (Math.abs(ev.getX() - downX) > touchSlop
                            || Math.abs(ev.getY() - downY) > touchSlop)) {
                        pressing = false;
                        removeCallbacks(pressTask);
                        if (bubbleIdx >= 0) { bubbleIdx = -1; invalidate(); }
                    }
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (pressing) {
                        pressing = false;
                        removeCallbacks(pressTask);
                        int hour = hourly ? hourAtX(ev.getX()) : rangeAtX(ev.getX());
                        if (hour >= 0) {
                            bubbleIdx = bubbleIdx == hour ? -1 : hour;
                            invalidate();
                            removeCallbacks(hideBubbleTask);
                            if (bubbleIdx >= 0) postDelayed(hideBubbleTask, 6000L);
                        }
                    } else {
                        pressing = false;
                        removeCallbacks(pressTask);
                    }
                    return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    pressing = false;
                    removeCallbacks(pressTask);
                    return true;
                default:
                    return true;
            }
        }

        @Override protected void onDetachedFromWindow() {
            pressing = false;
            removeCallbacks(pressTask);
            removeCallbacks(hideBubbleTask);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            int n = data.length;
            if (w <= 0 || h <= 0 || n <= 0) return;
            int padTop = (int) dp(18f);
            int padBottom = (int) dp(30f);
            int padRight = (int) dp(22f);
            int chartW = w - padRight;
            int chartH = h - padTop - padBottom;
            if (chartW <= 0 || chartH <= 0) return;
            if (!hourly) {
                long max = 1;
                for (long v : data) if (v > max) max = v;
                long axisMax = niceRangeMax(max);
                txtPaint.setTextSize(dp(9.5f));
                dayTicks = buildDayTicks(n, chartW);
                drawGrid(canvas, chartW, padTop, chartH, axisMax);
                if (lineMode) drawLine(canvas, chartW, h, n, padTop, padBottom, chartH, axisMax);
                else drawBars(canvas, chartW, h, n, padTop, padBottom, chartH, axisMax);
                drawYLabels(canvas, chartW, padTop, chartH, axisMax);
                if (bubbleIdx >= 0) drawDayBubble(canvas, chartW, padTop, chartH, n, axisMax);
                return;
            }
            // 小时轴：柱子、阶梯线、网格统一使用 x(h) = chartW * h / 24
            drawHourGrid(canvas, chartW, padTop, chartH);
            if (detailHour >= 0 && detailHour < HOURS) drawHourHighlight(canvas, chartW, padTop, chartH);
            if (lineMode) drawStep(canvas, chartW, padTop, chartH);
            else drawHourBars(canvas, chartW, padTop, chartH);
            drawHourLabels(canvas, chartW, h);
            drawHourYAxis(canvas, chartW, padTop, chartH);
            if (bubbleIdx >= 0) drawHourBubble(canvas, chartW, padTop, chartH);
        }

        /** 范围模式（日轴）的纵轴上限：按分钟取整，至少 4 格。 */
        private long niceRangeMax(long max) {
            long step = 60000L;
            long v = ((max + step - 1) / step) * step;
            if (v < step * 4) v = step * 4;
            return v;
        }

        private void drawGrid(Canvas canvas, int chartW, int padTop, int chartH, long axisMax) {
            gridPaint.setColor(track);
            gridPaint.setAlpha(150);
            for (int i = 0; i <= 3; i++) {
                float y = padTop + chartH - chartH * i / 3f;
                canvas.drawLine(0, y, chartW, y, gridPaint);
            }
        }

        private void drawYLabels(Canvas canvas, int chartW, int padTop, int chartH, long axisMax) {
            txtPaint.setColor(labelColor);
            txtPaint.setTextAlign(Paint.Align.RIGHT);
            txtPaint.setTextSize(dp(10f));
            txtPaint.setAlpha(255);
            Paint.FontMetrics fm = txtPaint.getFontMetrics();
            float labelX = chartW + dp(19f);
            for (int i = 0; i <= 3; i++) {
                long v = axisMax * i / 3;
                float gridY = padTop + chartH - chartH * i / 3f;
                float baseY = gridY - (fm.ascent + fm.descent) / 2f;
                canvas.drawText(String.valueOf(v / 60000L), labelX, baseY, txtPaint);
            }
            txtPaint.setTextSize(dp(9f));
            txtPaint.setColor(faintColor);
            txtPaint.setAlpha(220);
            canvas.drawText("分", labelX, dp(9f), txtPaint);
            txtPaint.setTextAlign(Paint.Align.CENTER);
        }

        private void drawBars(Canvas canvas, int chartW, int h, int n, int padTop, int padBottom,
                              int chartH, long axisMax) {
            float step = (float) chartW / n;
            float barW = Math.min(step * 0.72f, dp(20f));
            float bottom = padTop + chartH;
            float radius = Math.min(barW * 0.22f, dp(4f));
            for (int i = 0; i < n; i++) {
                float cx = step * i + step / 2f;
                float left = cx - barW / 2f;
                float right = cx + barW / 2f;
                if (data[i] <= 0) {
                    barPaint.setColor(track);
                    barPaint.setAlpha(150);
                    canvas.drawRoundRect(new RectF(left, bottom - dp(2f), right, bottom), dp(1f), dp(1f), barPaint);
                } else {
                    float bh = (float) ((double) data[i] / (double) axisMax) * chartH;
                    if (bh < dp(2f)) bh = dp(2f);
                    boolean sel = i == selected || i == bubbleIdx;
                    barPaint.setColor(sel ? accent : accentDim);
                    barPaint.setAlpha(sel ? 255 : 235);
                    canvas.drawRoundRect(new RectF(left, bottom - bh, right, bottom), radius, radius, barPaint);
                }
                String lb = xLabel(i, n);
                if (lb != null) {
                    txtPaint.setColor(faintColor);
                    txtPaint.setTextSize(dp(9.5f));
                    txtPaint.setAlpha(220);
                    drawX(canvas, lb, cx, chartW, h - dp(14f), false);
                }
            }

        }

        private void drawLine(Canvas canvas, int chartW, int h, int n, int padTop, int padBottom,
                              int chartH, long axisMax) {
            float step = n <= 1 ? chartW : (float) chartW / (float) (n - 1);
            float bottom = padTop + chartH;
            float[] xs = new float[n];
            float[] ys = new float[n];
            for (int i = 0; i < n; i++) {
                xs[i] = step * i;
                if (i == 0) xs[i] = 0;
                if (i == n - 1) xs[i] = chartW;
                ys[i] = bottom - (float) ((double) data[i] / (double) axisMax) * chartH;
            }
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(xs[0], ys[0]);
            for (int i = 1; i < n; i++) {
                float mx = (xs[i - 1] + xs[i]) / 2f;
                p.cubicTo(mx, ys[i - 1], mx, ys[i], xs[i], ys[i]);
            }
            android.graphics.Path fill = new android.graphics.Path(p);
            fill.lineTo(xs[n - 1], bottom);
            fill.lineTo(xs[0], bottom);
            fill.close();
            fillPaint.setShader(new LinearGradient(0, padTop, 0, bottom,
                    (accent & 0x00FFFFFF) | 0x4A000000,
                    (accent & 0x00FFFFFF) | 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawPath(fill, fillPaint);
            fillPaint.setShader(null);
            linePaint.setColor(accent);
            linePaint.setAlpha(250);
            canvas.drawPath(p, linePaint);
            for (int i = 0; i < n; i++) {
                boolean hi = i == selected || i == bubbleIdx;
                barPaint.setColor(hi ? accent : accentDim);
                barPaint.setAlpha(hi ? 255 : 220);
                canvas.drawCircle(xs[i], ys[i], dp(hi ? 3.4f : 2.0f), barPaint);
            }
            for (int i = 0; i < n; i++) {
                String lb = xLabel(i, n);
                if (lb != null) {
                    txtPaint.setColor(faintColor);
                    txtPaint.setTextSize(dp(9.5f));
                    txtPaint.setAlpha(220);
                    drawX(canvas, lb, xs[i], chartW, h - dp(14f), true);
                }
            }

        }

        private void drawX(Canvas canvas, String lb, float cx, int w, float y, boolean edgeAnchor) {
            if (lb == null || lb.isEmpty()) return;
            float tw = txtPaint.measureText(lb);
            if (edgeAnchor && cx <= dp(2f)) {
                txtPaint.setTextAlign(Paint.Align.LEFT);
                canvas.drawText(lb, dp(1f), y, txtPaint);
            } else if (edgeAnchor && cx >= w - dp(2f)) {
                txtPaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(lb, w - dp(1f), y, txtPaint);
            } else {
                float tx = cx;
                if (tx - tw / 2f < 0f) tx = tw / 2f;
                if (tx + tw / 2f > w) tx = w - tw / 2f;
                txtPaint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(lb, tx, y, txtPaint);
            }
            txtPaint.setTextAlign(Paint.Align.CENTER);
        }

        /** 日轴标签：7/14/28 天模式用日期（M/d），等分包含首尾，按可用宽度限制个数。 */
        private String xLabel(int i, int n) {
            if (labels == null || i >= labels.length || labels[i] == null || labels[i].isEmpty()) return null;
            if (dayTicks == null) return null;
            for (int t : dayTicks) {
                if (t == i) return labels[i];
            }
            return null;
        }

        /** 等分取标签下标：首尾一定在，中间按宽度上限均匀分布，避免末端贴在一起。 */
        private int[] buildDayTicks(int n, int chartW) {
            if (n <= 0) return new int[0];
            if (n == 1) return new int[]{0};
            String probe = labels != null && labels.length > 0 && labels[n - 1] != null
                    ? labels[n - 1] : "11/28";
            float labelW = txtPaint.measureText(probe);
            float gap = dp(10f);
            int fit = labelW <= 0f ? 5 : (int) Math.floor(chartW / (labelW + gap)) + 1;
            int k = Math.min(5, Math.max(2, fit));
            int span = n - 1;
            // 只在能整除时取等分下标，保证每个标签都落在数据点上且彼此间距一致
            while (k > 2 && span % (k - 1) != 0) k--;
            if (k > span + 1) k = span + 1;
            int step = Math.max(1, span / Math.max(1, k - 1));
            int[] idx = new int[k];
            for (int j = 0; j < k; j++) idx[j] = Math.min(span, j * step);
            idx[k - 1] = span;
            return idx;
        }

        /** 小时轴网格：横线 0/20/40/60 分钟，竖虚线每 2 小时（含 0 与 24）。 */
        private void drawHourGrid(Canvas canvas, int chartW, int padTop, int chartH) {
            gridPaint.setColor(track);
            gridPaint.setAlpha(150);
            for (int i = 0; i <= 3; i++) {
                float y = padTop + chartH - chartH * i / 3f;
                canvas.drawLine(0, y, chartW, y, gridPaint);
            }
        }

        /** 长按那一小时的高亮：整列一层淡淡的强调色，柱/线切换后都看得见。 */
        private void drawHourHighlight(Canvas canvas, int chartW, int padTop, int chartH) {
            float slot = chartW / (float) HOURS;
            barPaint.setColor(accent);
            barPaint.setAlpha(26);
            canvas.drawRect(slot * detailHour, padTop, slot * (detailHour + 1),
                    padTop + chartH, barPaint);
        }

        private String pad2(int v) {
            return v < 10 ? "0" + v : String.valueOf(v);
        }

        private String bubbleDuration(int hour) {
            long v = hour < data.length ? data[hour] : 0L;
            if (v < 0L) v = 0L;
            if (v > HOUR_MAX_MS) v = HOUR_MAX_MS;
            long sec = Math.round(v / 1000.0);
            long m = sec / 60L;
            long secRest = sec % 60L;
            if (m <= 0L) return secRest + "秒";
            return m + "分" + secRest + "秒";
        }

        /** 点按柱子/阶梯线后的气泡：第一行小时区间，第二行该小时时长。 */
        private void drawHourBubble(Canvas canvas, int chartW, int padTop, int chartH) {
            int hh = bubbleIdx;
            if (hh < 0 || hh >= HOURS) return;
            float slot = chartW / (float) HOURS;
            float cx = slot * (hh + 0.5f);
            float anchorY = yOfHour(hh, padTop + chartH, chartH);
            String t1 = pad2(hh) + ":00-" + pad2(hh + 1) + ":00";
            drawBubble(canvas, chartW, padTop, chartH, cx, anchorY, t1, bubbleDuration(hh));
        }

        /** 日轴气泡：第一行日期，第二行当天总时长。 */
        private void drawDayBubble(Canvas canvas, int chartW, int padTop, int chartH,
                                   int n, long axisMax) {
            int i = bubbleIdx;
            if (i < 0 || i >= n) return;
            float cx;
            if (lineMode) {
                float step = n <= 1 ? chartW : (float) chartW / (float) (n - 1);
                cx = step * i;
                if (i == 0) cx = 0f;
                if (i == n - 1) cx = chartW;
            } else {
                float step = (float) chartW / n;
                cx = step * i + step / 2f;
            }
            float bottom = padTop + chartH;
            long v = i < data.length ? data[i] : 0L;
            float y = bottom - (float) ((double) v / (double) Math.max(1L, axisMax)) * chartH;
            String lb = (labels != null && i < labels.length) ? labels[i] : null;
            drawBubble(canvas, chartW, padTop, chartH, cx, y, dayLabel(lb), dayDuration(v));
        }

        private String dayLabel(String lb) {
            if (lb == null || lb.isEmpty()) return "";
            int p = lb.indexOf('/');
            if (p <= 0 || p >= lb.length() - 1) return lb;
            return lb.substring(0, p) + "月" + lb.substring(p + 1) + "日";
        }

        private String dayDuration(long ms) {
            long min = Math.round(Math.max(0L, ms) / 60000.0);
            long hh = min / 60L;
            long mm = min % 60L;
            if (hh <= 0L) return mm + "分";
            return hh + "时" + mm + "分";
        }

        private void drawBubble(Canvas canvas, int chartW, int padTop, int chartH,
                                float cx, float anchorY, String t1, String t2) {
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
            txtPaint.setTextSize(dp(9.5f));
            float w1 = txtPaint.measureText(t1);
            Paint.FontMetrics fm1 = txtPaint.getFontMetrics();
            float h1 = fm1.descent - fm1.ascent;
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            txtPaint.setTextSize(dp(12f));
            float w2 = txtPaint.measureText(t2);
            Paint.FontMetrics fm2 = txtPaint.getFontMetrics();
            float h2 = fm2.descent - fm2.ascent;

            float padX = dp(9f);
            float padY = dp(7f);
            float gap = dp(2f);
            float bw = Math.max(w1, w2) + padX * 2f;
            float bh = h1 + gap + h2 + padY * 2f;
            float left = cx - bw / 2f;
            if (left < dp(2f)) left = dp(2f);
            if (left + bw > chartW - dp(2f)) left = chartW - dp(2f) - bw;
            float top = anchorY - dp(7f) - bh;
            boolean above = top >= padTop;
            if (!above) top = anchorY + dp(7f);
            float maxTop = padTop + chartH - bh;
            if (top > maxTop) top = maxTop;
            if (top < padTop) top = padTop;

            RectF box = new RectF(left, top, left + bw, top + bh);
            fillPaint.setShader(null);
            fillPaint.setColor(cardColor);
            fillPaint.setAlpha(252);
            canvas.drawRoundRect(box, dp(8f), dp(8f), fillPaint);

            float tip = cx;
            if (tip < left + dp(10f)) tip = left + dp(10f);
            if (tip > left + bw - dp(10f)) tip = left + bw - dp(10f);
            android.graphics.Path tri = new android.graphics.Path();
            if (above) {
                tri.moveTo(tip - dp(5f), top + bh - dp(0.5f));
                tri.lineTo(tip + dp(5f), top + bh - dp(0.5f));
                tri.lineTo(tip, top + bh + dp(5f));
            } else {
                tri.moveTo(tip - dp(5f), top + dp(0.5f));
                tri.lineTo(tip + dp(5f), top + dp(0.5f));
                tri.lineTo(tip, top - dp(5f));
            }
            tri.close();
            canvas.drawPath(tri, fillPaint);

            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(dp(1f));
            linePaint.setColor(faintColor);
            linePaint.setAlpha(48);
            canvas.drawRoundRect(box, dp(8f), dp(8f), linePaint);
            linePaint.setStrokeWidth(dp(2f));
            linePaint.setAlpha(250);

            txtPaint.setTextAlign(Paint.Align.CENTER);
            txtPaint.setAlpha(235);
            txtPaint.setColor(faintColor);
            txtPaint.setTextSize(dp(9.5f));
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
            float b1 = top + padY - fm1.ascent;
            canvas.drawText(t1, left + bw / 2f, b1, txtPaint);
            txtPaint.setAlpha(255);
            txtPaint.setColor(labelColor);
            txtPaint.setTextSize(dp(12f));
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
            float b2 = top + padY + h1 + gap - fm2.ascent;
            canvas.drawText(t2, left + bw / 2f, b2, txtPaint);
            txtPaint.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        }

        /** 小时柱：严格落在 [h, h+1) 内，左右各留 7% 间隙，超过 60 分钟截断。 */
        private void drawHourBars(Canvas canvas, int chartW, int padTop, int chartH) {
            float slot = chartW / (float) HOURS;
            float gap = slot * 0.07f;
            float barW = slot - gap * 2f;
            float bottom = padTop + chartH;
            float radius = Math.min(barW * 0.22f, dp(4f));
            for (int i = 0; i < HOURS; i++) {
                long v = i < data.length ? data[i] : 0L;
                if (v > HOUR_MAX_MS) v = HOUR_MAX_MS;
                float left = slot * i + gap;
                float right = slot * (i + 1) - gap;
                if (v <= 0L) {
                    barPaint.setColor(track);
                    barPaint.setAlpha(150);
                    canvas.drawRoundRect(new RectF(left, bottom - dp(2f), right, bottom),
                            dp(1f), dp(1f), barPaint);
                } else {
                    float bh = (float) ((double) v / (double) HOUR_MAX_MS) * chartH;
                    if (bh < dp(2f)) bh = dp(2f);
                    boolean sel = i == selected || i == detailHour || i == bubbleIdx;
                    barPaint.setColor(sel ? accent : accentDim);
                    barPaint.setAlpha(sel ? 255 : 235);
                    canvas.drawRoundRect(new RectF(left, bottom - bh, right, bottom),
                            radius, radius, barPaint);
                }
            }
        }

        /** 阶梯线：每小时水平一段，整点处竖直跳变，和柱子/网格共用小时边界。 */
        private void drawStep(Canvas canvas, int chartW, int padTop, int chartH) {
            float slot = chartW / (float) HOURS;
            float bottom = padTop + chartH;
            int n = Math.min(HOURS, data.length);
            if (n <= 0) return;

            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(0f, yOfHour(0, bottom, chartH));
            for (int i = 0; i < n; i++) {
                float y = yOfHour(i, bottom, chartH);
                float right = slot * (i + 1);
                p.lineTo(right, y);
                if (i + 1 < n) p.lineTo(right, yOfHour(i + 1, bottom, chartH));
            }
            if (n < HOURS) p.lineTo(chartW, yOfHour(n - 1, bottom, chartH));

            android.graphics.Path fill = new android.graphics.Path(p);
            fill.lineTo(chartW, bottom);
            fill.lineTo(0f, bottom);
            fill.close();
            fillPaint.setShader(new LinearGradient(0, padTop, 0, bottom,
                    (accent & 0x00FFFFFF) | 0x4A000000,
                    (accent & 0x00FFFFFF) | 0x00000000, Shader.TileMode.CLAMP));
            canvas.drawPath(fill, fillPaint);
            fillPaint.setShader(null);

            linePaint.setColor(accent);
            linePaint.setAlpha(250);
            canvas.drawPath(p, linePaint);

            int hi = detailHour >= 0 ? detailHour : bubbleIdx;
            if (hi >= 0 && hi < n) {
                float y = yOfHour(hi, bottom, chartH);
                linePaint.setAlpha(255);
                linePaint.setStrokeWidth(dp(3f));
                canvas.drawLine(slot * hi, y, slot * (hi + 1), y, linePaint);
                linePaint.setStrokeWidth(dp(2f));
            }
        }

        private float yOfHour(int hour, float bottom, int chartH) {
            long v = hour < data.length ? data[hour] : 0L;
            if (v < 0L) v = 0L;
            if (v > HOUR_MAX_MS) v = HOUR_MAX_MS;
            return bottom - (float) ((double) v / (double) HOUR_MAX_MS) * chartH;
        }

        /**
         * 小时轴横标签：每 2 根柱子标一个，数字是该柱子的起始整点，
         * 居中压在柱子下面（0 → 00:00–01:00，22 → 22:00–23:00）。
         * 24 没有对应的柱子，不画，右端由最右刻度线表示。
         */
        private void drawHourLabels(Canvas canvas, int chartW, int h) {
            txtPaint.setColor(faintColor);
            txtPaint.setTextSize(dp(9.5f));
            txtPaint.setAlpha(220);
            txtPaint.setTextAlign(Paint.Align.CENTER);
            float slot = chartW / (float) HOURS;
            float y = h - dp(14f);
            for (int hour = 0; hour < HOURS; hour += 2) {
                canvas.drawText(String.valueOf(hour), slot * (hour + 0.5f), y, txtPaint);
            }
        }

        /** 小时轴纵标签：固定 0/20/40/60 分钟，右上角标一个「分」。 */
        private void drawHourYAxis(Canvas canvas, int chartW, int padTop, int chartH) {
            txtPaint.setColor(labelColor);
            txtPaint.setTextAlign(Paint.Align.RIGHT);
            txtPaint.setTextSize(dp(10f));
            txtPaint.setAlpha(255);
            Paint.FontMetrics fm = txtPaint.getFontMetrics();
            float labelX = chartW + dp(19f);
            for (int i = 0; i <= 3; i++) {
                float gridY = padTop + chartH - chartH * i / 3f;
                float baseY = gridY - (fm.ascent + fm.descent) / 2f;
                canvas.drawText(String.valueOf(i * 20), labelX, baseY, txtPaint);
            }
            txtPaint.setTextSize(dp(9f));
            txtPaint.setColor(faintColor);
            txtPaint.setAlpha(220);
            canvas.drawText("分", labelX, dp(9f), txtPaint);
            txtPaint.setTextAlign(Paint.Align.CENTER);
        }
    }

    // ---------- 7 天柱状图 ----------

    private static final class WeekChart extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int accent;
        private final int accentDim;
        private final int track;
        private final int faintColor;
        private long[] starts = new long[7];
        private long[] vals = new long[7];

        WeekChart(Context c, int accent, int accentDim, int track, int faintColor) {
            super(c);
            this.accent = accent;
            this.accentDim = accentDim;
            this.track = track;
            this.faintColor = faintColor;
            txt.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));
        }

        void setWeek(long[] s, long[] v) {
            starts = s == null ? new long[7] : s;
            vals = v == null ? new long[7] : v;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            long max = 1;
            for (int i = 0; i < 7; i++) if (vals[i] > max) max = vals[i];

            int padTop = 18;
            int padBottom = 18;
            int chartH = h - padTop - padBottom;
            float step = (float) w / 7f;
            float barW = Math.max(6f, step * 0.44f);
            float r = barW * 0.45f;
            txt.setTextSize(step * 0.20f);
            txt.setTextAlign(Paint.Align.CENTER);

            for (int i = 0; i < 7; i++) {
                float cx = step * i + step / 2f;
                float bh = (float) ((double) vals[i] / (double) max) * chartH;
                if (bh < 2f && vals[i] > 0) bh = 2f;
                float left = cx - barW / 2f;
                float right = cx + barW / 2f;
                float bottom = padTop + chartH;
                paint.setColor(track);
                canvas.drawRoundRect(new RectF(left, bottom - 3f, right, bottom), 2f, 2f, paint);
                if (vals[i] > 0) {
                    paint.setColor(i == 6 ? accent : accentDim);
                    paint.setAlpha(i == 6 ? 255 : 150);
                    canvas.drawRoundRect(new RectF(left, bottom - bh, right, bottom), r, r, paint);
                }
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(starts[i]);
                txt.setColor(faintColor);
                txt.setTextSize(step * 0.22f);
                canvas.drawText((cal.get(Calendar.MONTH) + 1) + "/" + cal.get(Calendar.DAY_OF_MONTH),
                        cx, h - 4f, txt);
            }
        }
    }
}
