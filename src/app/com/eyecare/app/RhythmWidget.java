package com.eyecare.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.RemoteViews;

/**
 * 节奏调整小组件：一键切换办公/日常/高强度预设，并可直接调整间隔与休息时长。
 * 所有读写都走应用已有的 Settings/Config/ReminderService，不引入新的状态；
 * 组件内点击只做对应操作，不打开护眼助手。
 */
public class RhythmWidget extends AppWidgetProvider {
    static final String ACTION_PRESET = "com.eyecare.app.action.RHYTHM_PRESET";
    static final String ACTION_STEP = "com.eyecare.app.action.RHYTHM_STEP";
    static final String EXTRA_INTERVAL = "intervalSec";
    static final String EXTRA_BREAK = "breakSec";
    static final String EXTRA_FIELD = "field";
    static final String EXTRA_DELTA = "delta";
    private static final String FIELD_INTERVAL = "interval";
    private static final String FIELD_BREAK = "break";
    private static final int[][] PRESETS = {{2400, 40}, {1200, 20}, {600, 20}};
    private static final String[] PRESET_NAMES = {"办公", "日常", "高强度"};
    private static final int[] PRESET_IDS = {
            R.id.rhythm_preset_office,
            R.id.rhythm_preset_daily,
            R.id.rhythm_preset_intense
    };

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "rhythm-widget-update", result);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "rhythm-widget-resize", result);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = intent == null ? null : intent.getAction();
        if (ACTION_PRESET.equals(action)) {
            final int interval = intent.getIntExtra(EXTRA_INTERVAL, -1);
            final int breakSec = intent.getIntExtra(EXTRA_BREAK, -1);
            if (!isPreset(interval, breakSec)) return;
            final Context app = context.getApplicationContext();
            final BroadcastReceiver.PendingResult result = goAsync();
            runBg("rhythm-widget-preset", app, result, new Runnable() {
                @Override
                public void run() {
                    applyPreset(app, interval, breakSec);
                    updateAll(app);
                    refreshMainWidget(app);
                }
            });
            return;
        }
        if (ACTION_STEP.equals(action)) {
            final String field = intent.getStringExtra(EXTRA_FIELD);
            final int delta = intent.getIntExtra(EXTRA_DELTA, 0);
            if ((!FIELD_INTERVAL.equals(field) && !FIELD_BREAK.equals(field))
                    || (delta != -1 && delta != 1)) {
                return;
            }
            final Context app = context.getApplicationContext();
            final BroadcastReceiver.PendingResult result = goAsync();
            runBg("rhythm-widget-step", app, result, new Runnable() {
                @Override
                public void run() {
                    boolean changed = applyStep(app, field, delta);
                    if (changed) {
                        updateAll(app);
                        refreshMainWidget(app);
                    }
                }
            });
            return;
        }
        super.onReceive(context, intent);
    }

    private static void runBg(String name, final Context app,
                              final BroadcastReceiver.PendingResult result,
                              final Runnable work) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    work.run();
                } catch (Throwable ignored) {
                } finally {
                    if (result != null) {
                        try {
                            result.finish();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }, name).start();
    }

    private static void refreshMainWidget(Context app) {
        try {
            EyecareWidget.requestUpdate(app);
        } catch (Throwable ignored) {
        }
    }

    /** 立即后台刷新全部节奏组件。 */
    public static void requestUpdate(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, RhythmWidget.class));
            if (ids == null || ids.length == 0) return;
            startUpdate(context.getApplicationContext(), "rhythm-widget-request", null);
        } catch (Throwable ignored) {
        }
    }

    private static void startUpdate(Context context, String name,
                                    final BroadcastReceiver.PendingResult result) {
        final Context app = context.getApplicationContext();
        runBg(name, app, result, new Runnable() {
            @Override
            public void run() {
                updateAll(app);
            }
        });
    }

    private static void updateAll(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, RhythmWidget.class));
            if (ids == null || ids.length == 0) return;
            updateWidgets(context, manager, ids);
        } catch (Throwable ignored) {
        }
    }

    private static void updateWidgets(Context context, AppWidgetManager manager, int[] ids) {
        Config cfg = Config.load(context, null);
        WidgetUi.Palette palette = WidgetUi.Palette.of(context);
        int matched = matchPreset(cfg);
        String mode = matched >= 0 ? PRESET_NAMES[matched] : "自定义";
        String intervalText = duration(cfg.interval);
        String breakText = duration(cfg.breakSec);
        String desc = "护眼节奏。当前 " + mode + "，间隔 " + intervalText
                + "，休息 " + breakText + "。";
        for (int id : ids) {
            try {
                Bundle options = manager.getAppWidgetOptions(id);
                float widthDp = options == null ? 0f
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                float heightDp = options == null ? 0f
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                if (widthDp <= 0f) widthDp = 250f;
                if (heightDp <= 0f) heightDp = 80f;
                RemoteViews views = build(context, palette, matched, mode,
                        intervalText, breakText, desc, widthDp, heightDp);
                manager.updateAppWidget(id, views);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isPreset(int interval, int breakSec) {
        for (int[] preset : PRESETS) {
            if (preset[0] == interval && preset[1] == breakSec) return true;
        }
        return false;
    }

    private static int matchPreset(Config cfg) {
        if (cfg == null) return -1;
        for (int i = 0; i < PRESETS.length; i++) {
            if (cfg.interval == PRESETS[i][0] && cfg.breakSec == PRESETS[i][1]) return i;
        }
        return -1;
    }

    private static void applyPreset(Context context, int interval, int breakSec) {
        if (overlayShowing()) {
            // 休息中：nextAt 由休息结束回调重排，只改节奏值
            Settings.put(context, "intervalSec", interval, "breakSec", breakSec,
                    "interval", Math.max(1, interval / 60));
        } else {
            long now = System.currentTimeMillis();
            long next = now + interval * 1000L;
            Settings.put(context, "intervalSec", interval, "breakSec", breakSec,
                    "interval", Math.max(1, interval / 60), "lastTick", 0L, "nextAt", next);
            try {
                if (Config.load(context, null).enabled) Scheduler.schedule(context, next);
            } catch (Throwable ignored) {
            }
        }
        try {
            ReminderService.start(context);
        } catch (Throwable ignored) {
        }
    }

    /** 与 App 的节奏 stepper 保持同一步进与边界；只改当前字段，保留其余节奏。 */
    private static boolean applyStep(Context context, String field, int delta) {
        Config cfg;
        try {
            cfg = Config.load(context, null);
        } catch (Throwable ignored) {
            return false;
        }
        if (cfg == null) return false;
        if (FIELD_INTERVAL.equals(field)) {
            int cur = clampInt(cfg.interval, ReminderService.INT_MIN, ReminderService.INT_MAX);
            int step = Math.max(1, ReminderService.stepFor(cur));
            int iv = clampInt(cur + delta * step, ReminderService.INT_MIN, ReminderService.INT_MAX);
            if (iv == cur) return false;
            if (overlayShowing()) {
                Settings.put(context, "intervalSec", iv, "interval", Math.max(1, iv / 60));
            } else {
                long now = System.currentTimeMillis();
                long next = now + iv * 1000L;
                Settings.put(context, "intervalSec", iv, "interval", Math.max(1, iv / 60),
                        "lastTick", 0L, "nextAt", next);
                try {
                    if (Config.load(context, null).enabled) Scheduler.schedule(context, next);
                } catch (Throwable ignored) {
                }
            }
            try {
                ReminderService.start(context);
            } catch (Throwable ignored) {
            }
            return true;
        }
        int cur = clampInt(cfg.breakSec, ReminderService.BK_MIN, ReminderService.BK_MAX);
        int step = Math.max(1, ReminderService.stepFor(cur));
        int bv = clampInt(cur + delta * step, ReminderService.BK_MIN, ReminderService.BK_MAX);
        if (bv == cur) return false;
        Settings.put(context, "breakSec", bv);
        try {
            ReminderService.start(context);
        } catch (Throwable ignored) {
        }
        return true;
    }

    private static boolean overlayShowing() {
        try {
            return Overlay.get().isShowing();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String duration(int sec) {
        int s = Math.max(0, sec);
        if (s >= 3600) {
            int h = s / 3600;
            int m = (s % 3600) / 60;
            return m == 0 ? h + " 小时" : h + " 小时 " + m + " 分";
        }
        if (s >= 60) {
            int m = s / 60;
            int r = s % 60;
            return r == 0 ? m + " 分钟" : m + " 分 " + r + " 秒";
        }
        return s + " 秒";
    }

    private static RemoteViews build(Context c, WidgetUi.Palette p, int matched, String mode,
                                     String intervalText, String breakText, String desc,
                                     float widthDp, float heightDp) {
        RemoteViews v = heightDp < 78f
                ? buildCompact(c, p, intervalText, breakText, widthDp, heightDp)
                : buildTall(c, p, matched, mode, intervalText, breakText, widthDp, heightDp);
        v.setContentDescription(R.id.widget_root, desc);
        return v;
    }

    /** 单行极窄高（40dp 起）：只保留间隔/休息各自 −/值/+，全部可点。 */
    private static RemoteViews buildCompact(Context c, WidgetUi.Palette p,
                                            String intervalText, String breakText,
                                            float widthDp, float heightDp) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.eyecare_rhythm_widget);
        float ws = WidgetUi.clamp(widthDp / 200f, 0.85f, 1.25f);
        float hs = WidgetUi.clamp(heightDp / 40f, 0.9f, 1.3f);
        float scale = Math.min(ws, hs);
        float hPad = WidgetUi.clamp(widthDp * 0.04f, 6f, 10f);
        float vPad = WidgetUi.clamp(heightDp * 0.08f, 2f, 5f);
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(50f, widthDp - 2f * hPad);
        float clusterW = Math.max(30f, (contentW - 4f) / 2f);
        float labelSp = WidgetUi.fitTextSp(c, "间隔", 8.5f * scale, clusterW, 7f, false);
        labelSp = Math.min(labelSp, WidgetUi.fitTextSp(c, "休息", labelSp, clusterW, 7f, false));
        float btnSp = 9.5f * scale;
        float btnPadH = WidgetUi.clamp(4f * scale, 2.5f, 5f);
        float btnPadV = WidgetUi.clamp(1.5f * scale, 1f, 3f);
        float btnW = WidgetUi.measureDp(c, "−", btnSp, true) + 2f * btnPadH;
        float valueAvail = Math.max(12f, clusterW - 2f * btnW - 4f);
        float valueSp = 10.5f * scale;
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, intervalText, valueSp, valueAvail, 7f, true));
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, breakText, valueSp, valueAvail, 7f, true));
        bindStepper(c, v, p, R.id.rhythm_interval_label, R.id.rhythm_interval,
                R.id.rhythm_interval_minus, R.id.rhythm_interval_plus,
                "间隔", intervalText, FIELD_INTERVAL, labelSp, valueSp,
                btnSp, btnPadH, btnPadV, "减少间隔", "增加间隔");
        bindStepper(c, v, p, R.id.rhythm_break_label, R.id.rhythm_break,
                R.id.rhythm_break_minus, R.id.rhythm_break_plus,
                "休息", breakText, FIELD_BREAK, labelSp, valueSp,
                btnSp, btnPadH, btnPadV, "减少休息", "增加休息");
        return v;
    }

    /** 标准/高布局：头部 + 间隔行 + 休息行 + 预设行（布局权重占满高度）。 */
    private static RemoteViews buildTall(Context c, WidgetUi.Palette p, int matched, String mode,
                                         String intervalText, String breakText,
                                         float widthDp, float heightDp) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.eyecare_rhythm_widget_tall);
        float hPad = WidgetUi.clamp(widthDp * 0.05f, 10f, 20f);
        float vPad = WidgetUi.clamp(heightDp * 0.045f, 4f, 16f);
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float titleBase = WidgetUi.clamp(heightDp * 0.065f, 12f, 28f);
        float pillBase = WidgetUi.clamp(heightDp * 0.052f, 9.5f, 22f);
        float pillSp = WidgetUi.fitTextSp(c, mode, pillBase,
                Math.max(24f, contentW * 0.38f - 16f), 8f, true);
        float pillW = WidgetUi.measureDp(c, mode, pillSp, true) + 16f;
        float titleAvail = Math.max(30f, contentW - 16f - 5f - 6f - pillW - 2f);
        float titleSp = WidgetUi.fitTextSp(c, "护眼节奏", titleBase, titleAvail, 9.5f, true);
        float headerLine = Math.max(titleSp * 1.25f, pillSp * 1.25f + 6f);

        float presetSp = WidgetUi.clamp(heightDp * 0.062f, 9.5f, 26f);
        float presetPadH = WidgetUi.clamp(widthDp * 0.012f, 2f, 8f);
        float presetPadV = WidgetUi.clamp(heightDp * 0.006f, 2f, 4f);
        float presetW = Math.max(24f, (contentW - 8f) / 3f - 2f * presetPadH);
        for (String name : PRESET_NAMES) {
            presetSp = Math.min(presetSp,
                    WidgetUi.fitTextSp(c, name, presetSp, presetW, 8f, true));
        }
        float bodyAvail = heightDp - 2f * vPad - headerLine - 10f;
        float rowH = Math.max(24f, bodyAvail / 2.65f);
        float btnSp = WidgetUi.clamp(rowH * 0.24f, 10f, 42f);
        float btnPadH = WidgetUi.clamp(rowH * 0.10f, 4f, 14f);
        float btnPadV = WidgetUi.clamp(rowH * 0.07f, 3f, 10f);
        float btnW = Math.max(WidgetUi.measureDp(c, "−", btnSp, true),
                WidgetUi.measureDp(c, "+", btnSp, true)) + 2f * btnPadH;
        float pairW = 2f * btnW + 4f + 6f;
        float valAvail = Math.max(20f, contentW - pairW - 2f);
        float labelSp = WidgetUi.clamp(rowH * 0.18f, 8.5f, 30f);
        labelSp = Math.min(labelSp,
                WidgetUi.fitTextSp(c, "间隔", labelSp, valAvail, 8f, false));
        labelSp = Math.min(labelSp,
                WidgetUi.fitTextSp(c, "休息", labelSp, valAvail, 8f, false));
        float valueSp = WidgetUi.clamp(rowH * 0.40f, 11f, 72f);
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, intervalText, valueSp, valAvail, 9f, true));
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, breakText, valueSp, valAvail, 9f, true));
        float need = labelSp * 1.22f + valueSp * 1.25f + 1f;
        if (need > rowH * 0.94f && valueSp > 8f) {
            float allowed = Math.max(5f, rowH * 0.94f - labelSp * 1.22f - 1f);
            valueSp = Math.min(valueSp, allowed / 1.25f);
        }

        v.setTextViewText(R.id.widget_title, "护眼节奏");
        v.setTextColor(R.id.widget_title, p.title);
        v.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        v.setTextViewText(R.id.widget_pill, mode);
        v.setTextColor(R.id.widget_pill, p.accent);
        v.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);

        bindStepper(c, v, p, R.id.rhythm_interval_label, R.id.rhythm_interval,
                R.id.rhythm_interval_minus, R.id.rhythm_interval_plus,
                "间隔", intervalText, FIELD_INTERVAL, labelSp, valueSp,
                btnSp, btnPadH, btnPadV, "减少间隔", "增加间隔");
        bindStepper(c, v, p, R.id.rhythm_break_label, R.id.rhythm_break,
                R.id.rhythm_break_minus, R.id.rhythm_break_plus,
                "休息", breakText, FIELD_BREAK, labelSp, valueSp,
                btnSp, btnPadH, btnPadV, "减少休息", "增加休息");

        for (int i = 0; i < PRESET_NAMES.length; i++) {
            int id = PRESET_IDS[i];
            boolean selected = i == matched;
            v.setTextViewText(id, PRESET_NAMES[i]);
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, presetSp);
            v.setTextColor(id, selected ? p.onAccent : p.body);
            v.setInt(id, "setBackgroundResource",
                    selected ? R.drawable.widget_chip_selected : R.drawable.widget_chip);
            WidgetUi.setPadding(c, v, id, presetPadH, presetPadV);
            v.setOnClickPendingIntent(id, presetIntent(c, i));
        }
        return v;
    }

    private static void bindStepper(Context c, RemoteViews v, WidgetUi.Palette p,
                                    int labelId, int valueId, int minusId, int plusId,
                                    String label, String value, String field,
                                    float labelSp, float valueSp, float btnSp,
                                    float btnPadH, float btnPadV,
                                    String minusDesc, String plusDesc) {
        v.setTextViewText(labelId, label);
        v.setTextColor(labelId, p.body);
        v.setTextViewTextSize(labelId, TypedValue.COMPLEX_UNIT_SP, labelSp);
        v.setTextViewText(valueId, value);
        v.setTextColor(valueId, p.title);
        v.setTextViewTextSize(valueId, TypedValue.COMPLEX_UNIT_SP, valueSp);

        v.setTextViewTextSize(minusId, TypedValue.COMPLEX_UNIT_SP, btnSp);
        v.setTextColor(minusId, p.accent);
        WidgetUi.setPadding(c, v, minusId, btnPadH, btnPadV);
        v.setContentDescription(minusId, minusDesc);
        v.setOnClickPendingIntent(minusId, stepIntent(c, field, -1, 5110, minusDesc));

        v.setTextViewTextSize(plusId, TypedValue.COMPLEX_UNIT_SP, btnSp);
        v.setTextColor(plusId, p.accent);
        WidgetUi.setPadding(c, v, plusId, btnPadH, btnPadV);
        v.setContentDescription(plusId, plusDesc);
        v.setOnClickPendingIntent(plusId, stepIntent(c, field, 1, 5112, plusDesc));
    }

    private static PendingIntent presetIntent(Context c, int index) {
        Intent intent = new Intent(c, RhythmWidget.class);
        intent.setAction(ACTION_PRESET);
        intent.putExtra(EXTRA_INTERVAL, PRESETS[index][0]);
        intent.putExtra(EXTRA_BREAK, PRESETS[index][1]);
        return PendingIntent.getBroadcast(c, 5100 + index, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent stepIntent(Context c, String field, int delta,
                                            int baseRequestCode, String desc) {
        Intent intent = new Intent(c, RhythmWidget.class);
        intent.setAction(ACTION_STEP);
        intent.putExtra(EXTRA_FIELD, field);
        intent.putExtra(EXTRA_DELTA, delta);
        int code = baseRequestCode + (FIELD_BREAK.equals(field) ? 2 : 0)
                + (delta > 0 ? 1 : 0);
        return PendingIntent.getBroadcast(c, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
