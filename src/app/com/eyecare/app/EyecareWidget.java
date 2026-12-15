package com.eyecare.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import com.eyecare.app.usage.UsageEngine;

/**
 * 桌面小组件：只读本应用已有的用眼数据与休息配置，不新增权限。
 * 所有数据读取都在后台线程完成，界面只展示真实值，不制造或补全数据。
 */
public class EyecareWidget extends AppWidgetProvider {
    private static final long SERVICE_REFRESH_MS = 60000L;
    private static final Object LOCK = new Object();
    private static long sLastServiceRefresh = 0L;

    private static final int TONE_BODY = 0;
    private static final int TONE_ACCENT = 1;
    private static final int TONE_WARN = 2;
    private static final String COUNTDOWN_FORMAT = "%s";
    private static final float SMALL_BREAKPOINT_DP = 180f;

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "eyecare-widget-update", result);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        // 尺寸变化后重新选择布局并按当前宽高调整字号
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "eyecare-widget-resize", result);
    }

    /** 立即在后台刷新全部小组件（应用回到前台、离开前台时调用）。 */
    public static void requestUpdate(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, EyecareWidget.class));
            if (ids == null || ids.length == 0) return;
            Context app = context.getApplicationContext();
            startUpdate(app, "eyecare-widget-request", null);
        } catch (Throwable ignored) {
        }
    }

    /** 休息服务循环调用：只在有小组件且距离上次超过 1 分钟时刷新。 */
    static void refreshIfDue(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, EyecareWidget.class));
            if (ids == null || ids.length == 0) return;
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                if (now - sLastServiceRefresh < SERVICE_REFRESH_MS) return;
                sLastServiceRefresh = now;
            }
            Context app = context.getApplicationContext();
            startUpdate(app, "eyecare-widget-refresh", null);
        } catch (Throwable ignored) {
        }
    }

    private static void startUpdate(Context context, String name,
                                    final BroadcastReceiver.PendingResult result) {
        final Context app = context.getApplicationContext();
        final PendingResult[] holder = new PendingResult[]{result};
        final Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    AppWidgetManager manager = AppWidgetManager.getInstance(app);
                    int[] ids = manager.getAppWidgetIds(
                            new ComponentName(app, EyecareWidget.class));
                    if (ids != null && ids.length > 0) {
                        updateWidgets(app, manager, ids);
                    }
                } catch (Throwable ignored) {
                } finally {
                    PendingResult pending;
                    synchronized (holder) {
                        pending = holder[0];
                        holder[0] = null;
                    }
                    if (pending != null) {
                        try {
                            pending.finish();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }, name);
        thread.start();
    }

    private static void updateWidgets(Context context, AppWidgetManager manager, int[] ids) {
        Snapshot snapshot = load(context);
        Palette palette = Palette.of(context);
        for (int id : ids) {
            try {
                Bundle options = manager.getAppWidgetOptions(id);
                int minWidth = options == null ? 0
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                int minHeight = options == null ? 0
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                float widthDp = minWidth > 0 ? minWidth : 250f;
                float heightDp = minHeight > 0 ? minHeight : 110f;
                boolean small = widthDp < SMALL_BREAKPOINT_DP;
                boolean tall = heightDp >= 160f;
                RemoteViews views = tall
                        ? (small
                        ? buildNarrowTall(context, snapshot, palette, widthDp, heightDp)
                        : buildTall(context, snapshot, palette, widthDp, heightDp))
                        : small
                        ? buildSmall(context, snapshot, palette, widthDp, heightDp)
                        : buildWide(context, snapshot, palette, widthDp, heightDp);
                manager.updateAppWidget(id, views);
            } catch (Throwable ignored) {
            }
        }
    }

    private static RemoteViews buildWide(Context context, Snapshot s, Palette p,
                                         float widthDp, float heightDp) {
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget);
        float hs = clamp(heightDp / 110f, 1f, 1.6f);
        boolean large = widthDp >= 260f;
        float hPad = large ? 16f : 14f;
        float vPad = 10f + (hs - 1f) * 3f;
        setRootPadding(context, views, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float headerScale = Math.min(1.25f, hs);
        float titleSp = (large ? 13f : 12f) * headerScale;
        float pillSp = (large ? 11.5f : 10.5f) * headerScale;
        float iconW = 16f;
        float pillW = measureDp(context, s.pillWide, pillSp, false) + 16f;
        float titleAvail = contentW - iconW - 6f - pillW - 2f;
        if (titleAvail < 48f) {
            pillSp = Math.max(8.5f, pillSp - 1f);
            pillW = measureDp(context, s.pillWide, pillSp, false) + 16f;
            titleAvail = contentW - iconW - 6f - pillW - 2f;
        }
        titleSp = fitTextSp(context, "护眼助手", titleSp,
                Math.max(30f, titleAvail), 9f, true);
        pillSp = fitTextSp(context, s.pillWide, pillSp,
                Math.max(30f, contentW * 0.45f), 8f, false);

        float textScale = Math.min(1.45f, hs);
        float maxRightTextW = Math.max(28f, contentW * 0.46f - 9f);
        float metricLabelSp = fitTextSp(context, "休息达标", (large ? 12f : 11f) * textScale,
                maxRightTextW, 9f, false);
        float metricValueSp = fitTextSp(context, s.breakRate, (large ? 16f : 15f) * textScale,
                maxRightTextW, 10f, true);
        metricValueSp = Math.min(metricValueSp, fitTextSp(context, "00:00", metricValueSp,
                maxRightTextW, 10f, true));
        metricValueSp = Math.min(metricValueSp, fitTextSp(context, s.status, metricValueSp,
                maxRightTextW, 10f, true));
        float gap = large ? 14f : 12f;
        float rightW = rightWidth(context, s, metricLabelSp, metricValueSp);
        float leftW = contentW - rightW - gap;
        for (int i = 0; i < 8 && leftW < 58f; i++) {
            metricLabelSp = Math.max(9f, metricLabelSp - 0.5f);
            metricValueSp = Math.max(10f, metricValueSp - 0.5f);
            rightW = rightWidth(context, s, metricLabelSp, metricValueSp);
            leftW = contentW - rightW - gap;
        }

        String valueText = large ? s.valueWide : s.valueSmall;
        float labelSp = fitTextSp(context, "今日用眼", (large ? 12f : 11f) * textScale,
                Math.max(32f, leftW), 9f, false);
        float valueSp = fitTextSp(context, valueText, (large ? 30f : 36f) * Math.min(1.5f, hs),
                Math.max(34f, leftW), 14f, true);

        views.setTextViewText(R.id.widget_title, "护眼助手");
        views.setTextColor(R.id.widget_title, p.title);
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        views.setTextViewText(R.id.widget_pill, s.pillWide);
        views.setTextColor(R.id.widget_pill, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);
        views.setTextViewText(R.id.widget_label, "今日用眼");
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextViewTextSize(R.id.widget_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_value, valueText);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextViewTextSize(R.id.widget_value, TypedValue.COMPLEX_UNIT_SP, valueSp);
        bindMetrics(context, views, s, p, metricLabelSp, metricValueSp);
        return views;
    }

    private static RemoteViews buildSmall(Context context, Snapshot s, Palette p,
                                          float widthDp, float heightDp) {
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget_small);
        float hs = clamp(heightDp / 110f, 1f, 1.7f);
        float vs = Math.min(1.35f, hs);
        float hPad = 10f;
        float vPad = 8f + (hs - 1f) * 3f;
        setRootPadding(context, views, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);
        float colGap = 8f;
        float colW = Math.max(24f, (contentW - colGap) / 2f);

        float statusSp = fitTextSp(context, s.status, 11f * Math.min(1.15f, hs),
                Math.max(24f, contentW * 0.42f), 8f, true);
        float statusW = measureDp(context, s.status, statusSp, true);
        float titleAvail = contentW - 14f - 4f - statusW - 4f;
        float titleSp = fitTextSp(context, "护眼助手", 12f * vs,
                Math.max(26f, titleAvail), 9f, true);
        float labelSp = fitTextSp(context, "今日用眼", 11f * vs, contentW, 9f, false);
        float valueSp = fitTextSp(context, s.valueSmall, 30f * hs, contentW, 14f, true);

        float metricLabelSp = 11f * Math.min(1.35f, hs);
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "休息达标", metricLabelSp, colW, 9f, false));
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "下次休息", metricLabelSp, colW, 9f, false));
        float metricValueSp = 14f * Math.min(1.45f, hs);
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.breakRate, metricValueSp, colW, 10f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, "00:00", metricValueSp, colW, 10f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.status, metricValueSp, colW, 10f, true));

        views.setTextViewText(R.id.widget_title, "护眼助手");
        views.setTextColor(R.id.widget_title, p.title);
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        views.setTextViewText(R.id.widget_pill, s.status);
        views.setTextColor(R.id.widget_pill, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, statusSp);
        views.setTextViewText(R.id.widget_label, "今日用眼");
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextViewTextSize(R.id.widget_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_value, s.valueSmall);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextViewTextSize(R.id.widget_value, TypedValue.COMPLEX_UNIT_SP, valueSp);
        bindMetrics(context, views, s, p, metricLabelSp, metricValueSp);
        return views;
    }

    /**
     * 高版布局：头部分隔、主指标与两项次级指标上下分层，利用 layout_weight 填满额外高度。
     * 字体大小同时受高度缩放与宽度实测约束，窄高与宽高两种比例都不会溢出。
     */
    private static RemoteViews buildTall(Context context, Snapshot s, Palette p,
                                         float widthDp, float heightDp) {
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget_tall);
        float hs = clamp(heightDp / 160f, 1f, 4f);
        float hPad = clamp(widthDp * 0.055f, 12f, 24f);
        float vPad = clamp(heightDp * 0.055f, 10f, 28f);
        setRootPadding(context, views, hPad, vPad);
        float contentW = Math.max(80f, widthDp - 2f * hPad);
        boolean verbose = widthDp >= 236f;

        float titleSp = 13f * hs;
        float pillSp = fitTextSp(context, s.pillWide, 11.5f * hs,
                contentW * 0.42f, 8f, false);
        float pillW = measureDp(context, s.pillWide, pillSp, false) + 16f;
        float titleAvail = contentW - 16f - 6f - pillW - 2f;
        titleSp = fitTextSp(context, "护眼助手", titleSp,
                Math.max(30f, titleAvail), 9f, true);

        String valueText = verbose ? s.valueWide : s.valueSmall;
        float labelSp = fitTextSp(context, "今日用眼", 12f * hs, contentW, 10f, false);
        float valueSp = fitTextSp(context, valueText, 34f * hs, contentW, 16f, true);

        float metricAvail = Math.max(40f, contentW - 14f);
        float metricLabelSp = 12f * hs;
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "休息达标", metricLabelSp, metricAvail, 9.5f, false));
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "下次休息", metricLabelSp, metricAvail, 9.5f, false));
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "提醒状态", metricLabelSp, metricAvail, 9.5f, false));
        float metricValueSp = 18f * hs;
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.breakRate, metricValueSp, metricAvail, 11f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, "00:00", metricValueSp, metricAvail, 11f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.status, metricValueSp, metricAvail, 11f, true));

        views.setTextViewText(R.id.widget_title, "护眼助手");
        views.setTextColor(R.id.widget_title, p.title);
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        views.setTextViewText(R.id.widget_pill, s.pillWide);
        views.setTextColor(R.id.widget_pill, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);
        views.setTextViewText(R.id.widget_label, "今日用眼");
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextViewTextSize(R.id.widget_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_value, valueText);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextViewTextSize(R.id.widget_value, TypedValue.COMPLEX_UNIT_SP, valueSp);
        bindMetrics(context, views, s, p, metricLabelSp, metricValueSp);
        return views;
    }

    /**
     * 窄高布局：宽度不足以并排两项指标时改为纵向堆叠，避免字号被挤到过小；
     * 三段主体按权重平分高度，使窄高组件也充分占用空间。
     */
    private static RemoteViews buildNarrowTall(Context context, Snapshot s, Palette p,
                                               float widthDp, float heightDp) {
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget_narrow_tall);
        float hs = clamp(heightDp / 160f, 1f, 4f);
        float hPad = clamp(widthDp * 0.06f, 10f, 18f);
        float vPad = clamp(heightDp * 0.055f, 10f, 26f);
        setRootPadding(context, views, hPad, vPad);
        float contentW = Math.max(70f, widthDp - 2f * hPad);

        float statusSp = fitTextSp(context, s.status, 11.5f * hs,
                Math.max(24f, contentW * 0.42f), 8f, true);
        float statusW = measureDp(context, s.status, statusSp, true);
        float titleAvail = contentW - 14f - 4f - statusW - 4f;
        float titleSp = fitTextSp(context, "护眼助手", 13f * hs,
                Math.max(26f, titleAvail), 9f, true);
        float labelSp = fitTextSp(context, "今日用眼", 12f * hs, contentW, 10f, false);
        float valueSp = fitTextSp(context, s.valueSmall, 34f * hs, contentW, 16f, true);

        float metricAvail = Math.max(30f, contentW - 13f);
        float metricLabelSp = 12f * hs;
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "休息达标", metricLabelSp, metricAvail, 9.5f, false));
        metricLabelSp = Math.min(metricLabelSp,
                fitTextSp(context, "下次休息", metricLabelSp, metricAvail, 9.5f, false));
        float metricValueSp = 18f * hs;
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.breakRate, metricValueSp, metricAvail, 11f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, "00:00", metricValueSp, metricAvail, 11f, true));
        metricValueSp = Math.min(metricValueSp,
                fitTextSp(context, s.status, metricValueSp, metricAvail, 11f, true));

        views.setTextViewText(R.id.widget_title, "护眼助手");
        views.setTextColor(R.id.widget_title, p.title);
        views.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        views.setTextViewText(R.id.widget_pill, s.status);
        views.setTextColor(R.id.widget_pill, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, statusSp);
        views.setTextViewText(R.id.widget_label, "今日用眼");
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextViewTextSize(R.id.widget_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_value, s.valueSmall);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextViewTextSize(R.id.widget_value, TypedValue.COMPLEX_UNIT_SP, valueSp);
        bindMetrics(context, views, s, p, metricLabelSp, metricValueSp);
        return views;
    }

    private static void bindMetrics(Context context, RemoteViews views, Snapshot s, Palette p,
                                    float labelSp, float valueSp) {
        views.setTextViewText(R.id.widget_break_label, "休息达标");
        views.setTextColor(R.id.widget_break_label, p.body);
        views.setTextViewTextSize(R.id.widget_break_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_break, s.breakRate);
        views.setTextColor(R.id.widget_break, p.title);
        views.setTextViewTextSize(R.id.widget_break, TypedValue.COMPLEX_UNIT_SP, valueSp);
        views.setTextViewText(R.id.widget_countdown_label,
                s.hasCountdown ? "下次休息" : "提醒状态");
        views.setTextColor(R.id.widget_countdown_label, p.body);
        views.setTextViewTextSize(R.id.widget_countdown_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        views.setTextViewText(R.id.widget_status, s.status);
        views.setTextColor(R.id.widget_status, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_status, TypedValue.COMPLEX_UNIT_SP, valueSp);
        views.setTextColor(R.id.widget_countdown, toneColor(p, s.tone));
        views.setTextViewTextSize(R.id.widget_countdown, TypedValue.COMPLEX_UNIT_SP, valueSp);
        if (s.hasCountdown) {
            views.setViewVisibility(R.id.widget_status, View.GONE);
            views.setViewVisibility(R.id.widget_countdown, View.VISIBLE);
            // 先把 Chronometer 设为倒计时，再设置基准时间，避免先按正计时渲染一帧。
            if (Build.VERSION.SDK_INT >= 31) {
                views.setChronometerCountDown(R.id.widget_countdown, true);
            } else {
                views.setBoolean(R.id.widget_countdown, "setCountDown", true);
            }
            views.setChronometer(R.id.widget_countdown, s.countdownBase,
                    COUNTDOWN_FORMAT, true);
        } else {
            views.setViewVisibility(R.id.widget_countdown, View.GONE);
            views.setViewVisibility(R.id.widget_status, View.VISIBLE);
        }
        views.setContentDescription(R.id.widget_root, s.desc);
        views.setOnClickPendingIntent(R.id.widget_root, openIntent(context));
    }

    private static float rightWidth(Context context, Snapshot s, float labelSp, float valueSp) {
        float w = measureDp(context, "休息达标", labelSp, false);
        w = Math.max(w, measureDp(context, "下次休息", labelSp, false));
        w = Math.max(w, measureDp(context, s.breakRate, valueSp, true));
        w = Math.max(w, measureDp(context, "00:00", valueSp, true));
        w = Math.max(w, measureDp(context, s.status, valueSp, true));
        // 3dp 竖条 + 6dp 间距
        return w + 9f;
    }

    private static int toneColor(Palette p, int tone) {
        if (tone == TONE_ACCENT) return p.accent;
        if (tone == TONE_WARN) return p.warn;
        return p.body;
    }

    private static PendingIntent openIntent(Context context) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, 0, intent, flags);
    }

    private static Snapshot load(Context context) {
        Snapshot s = new Snapshot();
        Config cfg = null;
        try {
            cfg = Config.load(context, null);
        } catch (Throwable ignored) {
        }
        long now = System.currentTimeMillis();
        boolean enabled = cfg == null || cfg.enabled;
        boolean quiet = false;
        if (cfg != null && cfg.quietOn) {
            try {
                quiet = Config.inQuiet(cfg, now);
            } catch (Throwable ignored) {
            }
        }

        boolean available = false;
        try {
            available = UsageEngine.available(context);
        } catch (Throwable ignored) {
        }

        UsageEngine.DayUse day = null;
        UsageEngine.BreakStats breaks = null;
        if (available) {
            try {
                day = UsageEngine.today(context);
            } catch (Throwable ignored) {
            }
            try {
                breaks = UsageEngine.breaksToday(context);
            } catch (Throwable ignored) {
            }
        }

        long total = day == null ? 0L : day.screenOnMs;
        boolean hasBreak = breaks != null && breaks.total > 0;
        int breakBase = breaks == null ? 0 : Math.max(0, breaks.total - breaks.skipped);

        s.label = "今日用眼";
        s.valueWide = durationWide(total);
        s.valueSmall = durationSmall(total);
        s.breakRate = hasBreak && breakBase > 0 ? breaks.ratePercent + "%" : "—";
        s.pillWide = "● 用眼中";
        s.status = "用眼中";
        s.tone = TONE_BODY;
        String descStatus = "用眼中";

        if (!available) {
            s.valueWide = "--";
            s.valueSmall = "--";
            s.breakRate = "—";
            s.pillWide = "● 未授权";
            s.status = "未授权";
            s.tone = TONE_WARN;
            s.desc = "护眼助手。需要开启使用情况访问。点按打开护眼助手。";
            return s;
        }

        if (!enabled) {
            s.pillWide = "● 已暂停";
            s.status = "已暂停";
            descStatus = "休息提醒已关闭";
            s.tone = TONE_BODY;
        } else if (quiet) {
            s.pillWide = "● 免打扰";
            s.status = "免打扰";
            String end = "";
            try {
                end = Util.hm(Config.quietEndAt(cfg, now));
            } catch (Throwable ignored) {
            }
            descStatus = end == null || end.length() == 0 ? "免打扰中" : "免打扰至 " + end;
            s.tone = TONE_BODY;
        } else {
            long nextAt = cfg == null ? 0L : cfg.nextAt;
            if (nextAt > now) {
                s.hasCountdown = true;
                s.countdownBase = SystemClock.elapsedRealtime() + (nextAt - now);
                s.tone = TONE_ACCENT;
                descStatus = "下次休息倒计时进行中";
            } else if (nextAt > 0L) {
                s.tone = TONE_WARN;
                s.pillWide = "● 该休息";
                s.status = "该休息";
                descStatus = "该休息一下了";
            } else {
                s.tone = TONE_BODY;
            }
        }

        StringBuilder desc = new StringBuilder("护眼助手。今日用眼 ");
        desc.append(s.valueWide);
        if (hasBreak) {
            desc.append("，休息达标 ").append(s.breakRate);
        }
        desc.append("。").append(s.hasCountdown ? "下次休息倒计时进行中" : descStatus)
                .append("。点按打开护眼助手。");
        s.desc = desc.toString();
        return s;
    }

    private static String durationWide(long ms) {
        if (ms <= 0L) return "0 分钟";
        long minutes = ms / 60000L;
        if (minutes <= 0L) return "不到 1 分钟";
        long hours = minutes / 60L;
        long mins = minutes % 60L;
        if (hours > 0L) {
            return mins > 0L ? hours + " 小时 " + mins + " 分" : hours + " 小时";
        }
        return minutes + " 分钟";
    }

    private static String durationSmall(long ms) {
        if (ms <= 0L) return "0 分";
        long minutes = ms / 60000L;
        if (minutes <= 0L) return "<1 分";
        long hours = minutes / 60L;
        long mins = minutes % 60L;
        if (hours > 0L) {
            return hours + ":" + (mins < 10L ? "0" + mins : String.valueOf(mins));
        }
        return minutes + " 分";
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float measureDp(Context context, String text, float sp, boolean bold) {
        if (text == null || text.length() == 0 || sp <= 0f) return 0f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (bold) paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(100f);
        float w = paint.measureText(text);
        float dm = context.getResources().getDisplayMetrics().density;
        float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        return w * sp * scaledDensity / (100f * dm);
    }

    private static float fitTextSp(Context context, String text, float desiredSp,
                                   float maxWidthDp, float minSp, boolean bold) {
        if (text == null || text.length() == 0 || maxWidthDp <= 0f) return desiredSp;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (bold) paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(100f);
        float w = paint.measureText(text);
        if (w <= 0f) return desiredSp;
        float dm = context.getResources().getDisplayMetrics().density;
        float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        float usable = Math.max(0f, maxWidthDp - 2f);
        float maxSp = usable * dm * 100f / (w * scaledDensity);
        return Math.max(minSp, Math.min(desiredSp, maxSp));
    }

    private static void setRootPadding(Context context, RemoteViews views,
                                       float hPadDp, float vPadDp) {
        float density = context.getResources().getDisplayMetrics().density;
        int h = Math.round(hPadDp * density);
        int v = Math.round(vPadDp * density);
        views.setViewPadding(R.id.widget_root, h, v, h, v);
    }

    private static final class Snapshot {
        String label;
        String valueWide;
        String valueSmall;
        String breakRate;
        String pillWide;
        String status;
        String desc;
        boolean hasCountdown;
        long countdownBase;
        int tone;
    }

    private static final class Palette {
        int title;
        int body;
        int accent;
        int warn;

        static Palette of(Context context) {
            Palette p = new Palette();
            boolean dark = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            if (dark) {
                p.title = 0xFFE6E1E9;
                p.body = 0xFFB9B6C3;
                p.accent = 0xFFAEC6FF;
                p.warn = 0xFFE2B866;
            } else {
                p.title = 0xFF15161B;
                p.body = 0xFF4A4B54;
                p.accent = 0xFF3C5A96;
                p.warn = 0xFF8A5A00;
            }
            return p;
        }
    }
}
