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
 * 节奏调整小组件：一键切换办公/日常/高强度预设，展示当前真实间隔与休息时长。
 * 所有读写都走应用已有的 Settings/Config/ReminderService，不引入新的状态。
 */
public class RhythmWidget extends AppWidgetProvider {
    static final String ACTION_PRESET = "com.eyecare.app.action.RHYTHM_PRESET";
    static final String EXTRA_INTERVAL = "intervalSec";
    static final String EXTRA_BREAK = "breakSec";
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
            final BroadcastReceiver.PendingResult result = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        applyPreset(app, interval, breakSec);
                        updateAll(app);
                        try {
                            EyecareWidget.requestUpdate(app);
                        } catch (Throwable ignored) {
                        }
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
            }, "rhythm-widget-preset").start();
            return;
        }
        super.onReceive(context, intent);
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
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    updateAll(app);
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
                + "，休息 " + breakText + "。点按打开护眼助手。";
        for (int id : ids) {
            try {
                Bundle options = manager.getAppWidgetOptions(id);
                float widthDp = options == null ? 0f
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                float heightDp = options == null ? 0f
                        : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                if (widthDp <= 0f) widthDp = 250f;
                if (heightDp <= 0f) heightDp = 110f;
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
        boolean overlay = false;
        try {
            overlay = Overlay.get().isShowing();
        } catch (Throwable ignored) {
        }
        if (overlay) {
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
                ? buildCompact(c, p, matched, mode, intervalText, breakText, widthDp, heightDp)
                : buildTall(c, p, matched, mode, intervalText, breakText, widthDp, heightDp);
        v.setOnClickPendingIntent(R.id.widget_root, WidgetUi.openMain(c, 2001));
        v.setContentDescription(R.id.widget_root, desc);
        return v;
    }

    private static RemoteViews buildCompact(Context c, WidgetUi.Palette p, int matched,
                                            String mode, String intervalText, String breakText,
                                            float widthDp, float heightDp) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.eyecare_rhythm_widget);
        float hs = WidgetUi.clamp(heightDp / 70f, 1f, 1.6f);
        float ws = WidgetUi.clamp(widthDp / 250f, 0.9f, 1.25f);
        float scale = Math.min(1.3f, Math.min(hs, ws));
        float hPad = WidgetUi.clamp(widthDp * 0.045f, 10f, 14f);
        float vPad = WidgetUi.clamp(heightDp * 0.10f, 5f, 12f);
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float leftMax = Math.max(34f, contentW * 0.24f);
        float titleSp = WidgetUi.fitTextSp(c, "护眼节奏", 10.5f * scale, leftMax, 8.5f, true);
        float pillSp = WidgetUi.fitTextSp(c, mode, 9.5f * scale, leftMax, 8f, true);
        float leftW = Math.max(
                WidgetUi.measureDp(c, "护眼节奏", titleSp, true),
                WidgetUi.measureDp(c, mode, pillSp, true));

        float maxChipsW = contentW * 0.50f;
        float chipSp = 9.2f * scale;
        float chipsW = 4f;
        for (String name : PRESET_NAMES) {
            chipsW += WidgetUi.measureDp(c, name, chipSp, true) + 6f;
        }
        if (chipsW > maxChipsW) {
            float factor = Math.max(1f, (maxChipsW - 4f) / Math.max(1f, chipsW - 4f));
            chipSp = Math.max(7.5f, chipSp * factor);
            chipsW = 4f;
            for (String name : PRESET_NAMES) {
                chipsW += WidgetUi.measureDp(c, name, chipSp, true) + 6f;
            }
        }

        float labelSp = 9f * scale;
        float labelW = Math.max(
                WidgetUi.measureDp(c, "间隔", labelSp, false),
                WidgetUi.measureDp(c, "休息", labelSp, false));
        float midW = Math.max(24f, contentW - leftW - 8f - chipsW - 6f);
        float valueAvail = Math.max(18f, midW - labelW - 2f);
        float valueSp = 10.5f * scale;
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, intervalText, valueSp, valueAvail, 8f, true));
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, breakText, valueSp, valueAvail, 8f, true));

        v.setTextViewText(R.id.widget_title, "护眼节奏");
        v.setTextColor(R.id.widget_title, p.title);
        v.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        v.setTextViewText(R.id.widget_pill, mode);
        v.setTextColor(R.id.widget_pill, p.accent);
        v.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);

        v.setTextViewText(R.id.rhythm_interval_label, "间隔");
        v.setTextColor(R.id.rhythm_interval_label, p.body);
        v.setTextViewTextSize(R.id.rhythm_interval_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        v.setTextViewText(R.id.rhythm_interval, intervalText);
        v.setTextColor(R.id.rhythm_interval, p.title);
        v.setTextViewTextSize(R.id.rhythm_interval, TypedValue.COMPLEX_UNIT_SP, valueSp);

        v.setTextViewText(R.id.rhythm_break_label, "休息");
        v.setTextColor(R.id.rhythm_break_label, p.body);
        v.setTextViewTextSize(R.id.rhythm_break_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        v.setTextViewText(R.id.rhythm_break, breakText);
        v.setTextColor(R.id.rhythm_break, p.title);
        v.setTextViewTextSize(R.id.rhythm_break, TypedValue.COMPLEX_UNIT_SP, valueSp);

        for (int i = 0; i < PRESET_NAMES.length; i++) {
            int id = PRESET_IDS[i];
            boolean selected = i == matched;
            v.setTextViewText(id, PRESET_NAMES[i]);
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, chipSp);
            v.setTextColor(id, selected ? p.onAccent : p.body);
            v.setInt(id, "setBackgroundResource",
                    selected ? R.drawable.widget_chip_selected : R.drawable.widget_chip);
            v.setOnClickPendingIntent(id, presetIntent(c, i));
        }
        return v;
    }

    private static RemoteViews buildTall(Context c, WidgetUi.Palette p, int matched,
                                         String mode, String intervalText, String breakText,
                                         float widthDp, float heightDp) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.eyecare_rhythm_widget_tall);
        float hs = WidgetUi.clamp(heightDp / 110f, 1f, 1.6f);
        float ws = WidgetUi.clamp(widthDp / 250f, 0.9f, 1.25f);
        float scale = Math.min(1.35f, Math.min(hs, ws));
        float hPad = WidgetUi.clamp(widthDp * 0.05f, 10f, 16f);
        float vPad = WidgetUi.clamp(heightDp * 0.08f, 8f, 16f);
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float titleMax = Math.max(34f, contentW * 0.40f);
        float titleSp = WidgetUi.fitTextSp(c, "护眼节奏", 13f * scale, titleMax, 10f, true);
        float pillSp = WidgetUi.fitTextSp(c, mode, 11f * scale,
                Math.max(24f, contentW * 0.26f - 16f), 9f, true);
        float colW = Math.max(28f, (contentW - 10f) / 2f);
        float labelSp = 11f * scale;
        labelSp = Math.min(labelSp, WidgetUi.fitTextSp(c, "间隔", labelSp, colW, 9f, false));
        labelSp = Math.min(labelSp, WidgetUi.fitTextSp(c, "休息", labelSp, colW, 9f, false));
        float valueSp = 24f * scale;
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, intervalText, valueSp, colW, 14f, true));
        valueSp = Math.min(valueSp,
                WidgetUi.fitTextSp(c, breakText, valueSp, colW, 14f, true));
        float buttonW = Math.max(24f, (contentW - 8f) / 3f);
        float chipSp = 11f * scale;
        for (String name : PRESET_NAMES) {
            chipSp = Math.min(chipSp,
                    WidgetUi.fitTextSp(c, name, chipSp, buttonW, 8.5f, true));
        }

        v.setTextViewText(R.id.widget_title, "护眼节奏");
        v.setTextColor(R.id.widget_title, p.title);
        v.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        v.setTextViewText(R.id.widget_pill, mode);
        v.setTextColor(R.id.widget_pill, p.accent);
        v.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);

        v.setTextViewText(R.id.rhythm_interval_label, "间隔");
        v.setTextColor(R.id.rhythm_interval_label, p.body);
        v.setTextViewTextSize(R.id.rhythm_interval_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        v.setTextViewText(R.id.rhythm_interval, intervalText);
        v.setTextColor(R.id.rhythm_interval, p.title);
        v.setTextViewTextSize(R.id.rhythm_interval, TypedValue.COMPLEX_UNIT_SP, valueSp);

        v.setTextViewText(R.id.rhythm_break_label, "休息");
        v.setTextColor(R.id.rhythm_break_label, p.body);
        v.setTextViewTextSize(R.id.rhythm_break_label, TypedValue.COMPLEX_UNIT_SP, labelSp);
        v.setTextViewText(R.id.rhythm_break, breakText);
        v.setTextColor(R.id.rhythm_break, p.title);
        v.setTextViewTextSize(R.id.rhythm_break, TypedValue.COMPLEX_UNIT_SP, valueSp);

        for (int i = 0; i < PRESET_NAMES.length; i++) {
            int id = PRESET_IDS[i];
            boolean selected = i == matched;
            v.setTextViewText(id, PRESET_NAMES[i]);
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, chipSp);
            v.setTextColor(id, selected ? p.onAccent : p.body);
            v.setInt(id, "setBackgroundResource",
                    selected ? R.drawable.widget_chip_selected : R.drawable.widget_chip);
            v.setOnClickPendingIntent(id, presetIntent(c, i));
        }
        return v;
    }

    private static PendingIntent presetIntent(Context c, int index) {
        Intent intent = new Intent(c, RhythmWidget.class);
        intent.setAction(ACTION_PRESET);
        intent.putExtra(EXTRA_INTERVAL, PRESETS[index][0]);
        intent.putExtra(EXTRA_BREAK, PRESETS[index][1]);
        return PendingIntent.getBroadcast(c, 5100 + index, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
