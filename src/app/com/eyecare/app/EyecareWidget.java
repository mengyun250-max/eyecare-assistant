package com.eyecare.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.widget.RemoteViews;

import com.eyecare.app.usage.UsageEngine;

/**
 * 桌面小组件：显示今日用眼、连续用眼与下次休息倒计时。
 * 只读本应用已有的用眼数据，不新增权限；所有查询都在后台线程完成。
 */
public class EyecareWidget extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "com.eyecare.app.action.WIDGET_REFRESH";
    private static final long SERVICE_REFRESH_MS = 60000L;
    private static final long MANUAL_REFRESH_MS = 3000L;
    private static final Object LOCK = new Object();
    private static long sLastServiceRefresh = 0L;
    private static long sLastManualRefresh = 0L;

    private static final int TONE_BODY = 0;
    private static final int TONE_ACCENT = 1;
    private static final int TONE_WARN = 2;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            if (context == null) {
                return;
            }
            long now = System.currentTimeMillis();
            boolean allowed = false;
            synchronized (LOCK) {
                if (now - sLastManualRefresh >= MANUAL_REFRESH_MS) {
                    sLastManualRefresh = now;
                    allowed = true;
                }
            }
            if (!allowed) {
                return;
            }
            BroadcastReceiver.PendingResult result = goAsync();
            startUpdate(context, "eyecare-widget-refresh", result);
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "eyecare-widget-update", result);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "eyecare-widget-resize", result);
    }

    /** 立即在后台刷新全部小组件（应用回到前台/离开前台时调用）。 */
    public static void requestUpdate(Context context) {
        if (context == null) {
            return;
        }
        startUpdate(context, "eyecare-widget-app", null);
    }

    /** 提醒服务每秒循环调用；这里按 60 秒节流，避免频繁读取使用统计。 */
    static void refreshIfDue(Context context) {
        if (context == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (now - sLastServiceRefresh < SERVICE_REFRESH_MS) {
                return;
            }
            sLastServiceRefresh = now;
        }
        startUpdate(context, "eyecare-widget-tick", null);
    }

    private static void startUpdate(final Context context, String threadName,
                                    final BroadcastReceiver.PendingResult result) {
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    AppWidgetManager manager = AppWidgetManager.getInstance(app);
                    ComponentName name = new ComponentName(app, EyecareWidget.class);
                    int[] ids = manager.getAppWidgetIds(name);
                    if (ids != null && ids.length > 0) {
                        updateWidgets(app, manager, ids);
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
        }, threadName);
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
                boolean small = minWidth > 0 && minWidth < 200;
                RemoteViews views = small
                        ? buildSmall(context, snapshot, palette)
                        : buildWide(context, snapshot, palette);
                manager.updateAppWidget(id, views);
            } catch (Throwable ignored) {
            }
        }
    }

    private static RemoteViews buildWide(Context context, Snapshot s, Palette p) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.eyecare_widget);
        bindCommon(context, views, s, p);
        views.setTextViewText(R.id.widget_label, "今日用眼");
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextViewText(R.id.widget_value, s.valueWide);
        views.setTextViewText(R.id.widget_sub, s.subWide);
        views.setTextViewText(R.id.widget_status, s.statusWide);
        return views;
    }

    private static RemoteViews buildSmall(Context context, Snapshot s, Palette p) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.eyecare_widget_small);
        bindCommon(context, views, s, p);
        views.setTextViewText(R.id.widget_value, s.valueSmall);
        views.setTextViewText(R.id.widget_sub, s.subSmall);
        views.setTextViewText(R.id.widget_status, s.statusSmall);
        return views;
    }

    private static void bindCommon(Context context, RemoteViews views, Snapshot s, Palette p) {
        views.setTextColor(R.id.widget_title, p.body);
        views.setTextColor(R.id.widget_refresh, p.accent);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextColor(R.id.widget_sub, p.body);
        views.setTextColor(R.id.widget_status, p.tone(s.tone));
        views.setProgressBar(R.id.widget_progress, 100, s.progress, false);
        views.setContentDescription(R.id.widget_root, s.desc);
        views.setOnClickPendingIntent(R.id.widget_root, openIntent(context));
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshIntent(context));
    }

    private static PendingIntent openIntent(Context context) {
        Intent open = null;
        try {
            open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        } catch (Throwable ignored) {
        }
        if (open == null) {
            open = new Intent(context, MainActivity.class);
            open.setAction(Intent.ACTION_MAIN);
            open.addCategory(Intent.CATEGORY_LAUNCHER);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        }
        return PendingIntent.getActivity(context, 0xEC01, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent refreshIntent(Context context) {
        Intent refresh = new Intent(context, EyecareWidget.class);
        refresh.setAction(ACTION_REFRESH);
        return PendingIntent.getBroadcast(context, 0xEC02, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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
        UsageEngine.DayUse day = null;
        long continuous = 0L;
        UsageEngine.BreakStats breaks = null;
        try {
            available = UsageEngine.available(context);
        } catch (Throwable ignored) {
        }
        if (available) {
            try {
                day = UsageEngine.today(context);
            } catch (Throwable ignored) {
            }
            try {
                continuous = UsageEngine.continuousUseMs(context);
            } catch (Throwable ignored) {
            }
            try {
                breaks = UsageEngine.breaksToday(context);
            } catch (Throwable ignored) {
            }
        }
        long total = day == null ? 0L : day.screenOnMs;
        s.subWide = "连续 " + durationShort(continuous)
                + (breaks != null && breaks.total > 0
                ? " · 休息达标 " + breaks.ratePercent + "%" : "");
        s.subSmall = "连续 " + durationTiny(continuous);
        s.tone = TONE_BODY;
        s.progress = 0;
        if (!available) {
            s.valueWide = "--";
            s.valueSmall = "--";
            s.statusWide = "需要开启使用情况访问";
            s.statusSmall = "需要授权";
            s.tone = TONE_WARN;
            s.desc = "护眼助手。需要开启使用情况访问。点按打开护眼助手。";
            return s;
        }
        s.valueWide = durationWide(total);
        s.valueSmall = durationSmall(total);
        if (!enabled) {
            s.statusWide = "护眼提醒已暂停";
            s.statusSmall = "提醒已暂停";
        } else if (quiet) {
            String end = "";
            try {
                end = Util.hm(Config.quietEndAt(cfg, now));
            } catch (Throwable ignored) {
            }
            s.statusWide = "免打扰中 · " + end + " 结束";
            s.statusSmall = "免打扰中";
        } else {
            int interval = cfg != null && cfg.interval > 0 ? cfg.interval : 1200;
            long nextAt = cfg == null ? 0L : cfg.nextAt;
            s.progress = progressOf(continuous, interval);
            if (nextAt > now) {
                long remain = nextAt - now;
                s.tone = TONE_ACCENT;
                if (remain < 60000L) {
                    s.statusWide = "马上该休息了";
                    s.statusSmall = "马上休息";
                } else {
                    s.statusWide = "下次休息约 " + countdown(remain, false);
                    s.statusSmall = "距休息 " + countdown(remain, true);
                }
            } else if (nextAt > 0L) {
                s.progress = 100;
                s.tone = TONE_ACCENT;
                s.statusWide = "该休息一下了";
                s.statusSmall = "该休息了";
            } else {
                s.statusWide = "点按打开护眼助手";
                s.statusSmall = "点按打开";
            }
        }
        String rateDesc = breaks != null && breaks.total > 0
                ? "，休息达标 " + breaks.ratePercent + "%" : "";
        s.desc = "护眼助手。今日用眼 " + s.valueWide + "，连续用眼 "
                + durationShort(continuous) + rateDesc + "。" + s.statusWide + "。";
        return s;
    }

    private static int progressOf(long continuousMs, int intervalSec) {
        if (intervalSec <= 0) {
            return 0;
        }
        long total = (long) intervalSec * 1000L;
        if (total <= 0L) {
            return 0;
        }
        long percent = continuousMs * 100L / total;
        if (percent < 0L) {
            percent = 0L;
        } else if (percent > 100L) {
            percent = 100L;
        }
        return (int) percent;
    }

    private static String durationWide(long ms) {
        long sec = ms / 1000L;
        if (sec <= 0L) {
            return "0 分钟";
        }
        if (sec < 60L) {
            return "不到 1 分钟";
        }
        long min = sec / 60L;
        if (min < 60L) {
            return min + " 分钟";
        }
        long h = min / 60L;
        long m = min % 60L;
        return h + " 小时" + (m > 0L ? " " + m + " 分" : "");
    }

    private static String durationSmall(long ms) {
        long sec = ms / 1000L;
        if (sec <= 0L) {
            return "0 分";
        }
        if (sec < 60L) {
            return "不足1分";
        }
        long min = sec / 60L;
        if (min < 60L) {
            return min + " 分";
        }
        long m = min % 60L;
        return (min / 60L) + ":" + (m < 10L ? "0" : "") + m;
    }

    private static String durationShort(long ms) {
        long sec = ms / 1000L;
        if (sec <= 0L) {
            return "0 分";
        }
        if (sec < 60L) {
            return "不足 1 分";
        }
        long min = sec / 60L;
        if (min < 60L) {
            return min + " 分";
        }
        long h = min / 60L;
        long m = min % 60L;
        return h + " 时" + (m > 0L ? " " + m + " 分" : "");
    }

    private static String durationTiny(long ms) {
        long sec = ms / 1000L;
        if (sec <= 0L) {
            return "0分";
        }
        if (sec < 60L) {
            return "不足1分";
        }
        long min = sec / 60L;
        if (min < 60L) {
            return min + "分";
        }
        long h = min / 60L;
        long m = min % 60L;
        return h + "时" + (m > 0L ? m + "分" : "");
    }

    private static String countdown(long remainMs, boolean compact) {
        if (remainMs <= 0L) {
            return compact ? "该休息了" : "该休息一下了";
        }
        long sec = (remainMs + 999L) / 1000L;
        if (sec < 60L) {
            return compact ? "不到1分" : "不到 1 分钟";
        }
        long min = (remainMs + 59999L) / 60000L;
        if (min < 60L) {
            return compact ? min + "分" : min + " 分钟";
        }
        long h = min / 60L;
        long m = min % 60L;
        if (compact) {
            return h + "时" + (m > 0L ? m + "分" : "");
        }
        return h + " 小时" + (m > 0L ? " " + m + " 分" : "");
    }

    private static final class Snapshot {
        String valueWide;
        String valueSmall;
        String subWide;
        String subSmall;
        String statusWide;
        String statusSmall;
        String desc;
        int progress;
        int tone;
    }

    private static final class Palette {
        int title;
        int body;
        int accent;
        int warn;

        static Palette of(Context context) {
            boolean dark = false;
            try {
                Configuration config = context.getResources().getConfiguration();
                dark = (config.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable ignored) {
            }
            Palette p = new Palette();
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

        int tone(int tone) {
            if (tone == TONE_ACCENT) {
                return accent;
            }
            if (tone == TONE_WARN) {
                return warn;
            }
            return body;
        }
    }
}
