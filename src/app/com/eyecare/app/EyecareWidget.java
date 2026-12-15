package com.eyecare.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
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
    private static final String COUNTDOWN_FORMAT = "下次休息 %s";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "eyecare-widget-update", result);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        // 尺寸变化后重新选择宽/小布局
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
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget);
        bindCommon(context, views, s, p, false);
        views.setTextViewText(R.id.widget_pill, s.pillWide);
        views.setTextColor(R.id.widget_pill, toneColor(p, s.tone));
        views.setTextColor(R.id.widget_break_label, p.body);
        views.setTextViewText(R.id.widget_break, s.breakWide);
        views.setTextColor(R.id.widget_break, p.title);
        return views;
    }

    private static RemoteViews buildSmall(Context context, Snapshot s, Palette p) {
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.eyecare_widget_small);
        bindCommon(context, views, s, p, true);
        return views;
    }

    private static void bindCommon(Context context, RemoteViews views, Snapshot s, Palette p,
                                   boolean small) {
        views.setTextViewText(R.id.widget_title, "护眼助手");
        views.setTextColor(R.id.widget_title, p.title);
        views.setTextColor(R.id.widget_label, p.body);
        views.setTextColor(R.id.widget_value, p.title);
        views.setTextViewText(R.id.widget_label, s.label);
        views.setTextViewText(R.id.widget_value, small ? s.valueSmall : s.valueWide);
        views.setTextViewText(R.id.widget_status, small ? s.statusSmall : s.statusWide);
        views.setTextColor(R.id.widget_status, toneColor(p, s.tone));
        if (s.hasCountdown) {
            views.setViewVisibility(R.id.widget_status, View.GONE);
            views.setViewVisibility(R.id.widget_countdown, View.VISIBLE);
            views.setTextColor(R.id.widget_countdown, toneColor(p, s.tone));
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
        s.breakWide = hasBreak && breakBase > 0 ? breaks.ratePercent + "%" : "—";
        s.pillWide = "● 用眼中";
        s.statusWide = "点按查看用眼详情";
        s.statusSmall = "点按查看";
        s.tone = TONE_BODY;

        if (!available) {
            s.valueWide = "--";
            s.valueSmall = "--";
            s.breakWide = "—";
            s.pillWide = "● 未授权";
            s.statusWide = "开启使用情况访问";
            s.statusSmall = "需要授权";
            s.tone = TONE_WARN;
            s.desc = "护眼助手。需要开启使用情况访问。点按打开护眼助手。";
            return s;
        }

        if (!enabled) {
            s.pillWide = "● 已暂停";
            s.statusWide = "休息提醒已关闭";
            s.statusSmall = "提醒已关闭";
            s.tone = TONE_BODY;
        } else if (quiet) {
            s.pillWide = "● 免打扰";
            String end = "";
            try {
                end = Util.hm(Config.quietEndAt(cfg, now));
            } catch (Throwable ignored) {
            }
            s.statusWide = end == null || end.length() == 0 ? "免打扰中" : "免打扰至 " + end;
            s.statusSmall = "免打扰中";
            s.tone = TONE_BODY;
        } else {
            long nextAt = cfg == null ? 0L : cfg.nextAt;
            if (nextAt > now) {
                s.hasCountdown = true;
                s.countdownBase = SystemClock.elapsedRealtime() + (nextAt - now);
                s.tone = TONE_ACCENT;
                s.statusWide = "下次休息倒计时中";
                s.statusSmall = "倒计时中";
            } else if (nextAt > 0L) {
                s.tone = TONE_WARN;
                s.pillWide = "● 该休息";
                s.statusWide = "该休息一下了";
                s.statusSmall = "该休息了";
            } else {
                s.tone = TONE_BODY;
            }
        }

        StringBuilder desc = new StringBuilder("护眼助手。今日用眼 ");
        desc.append(s.valueWide);
        if (hasBreak) {
            desc.append("，休息达标 ").append(s.breakWide);
        }
        desc.append("。").append(s.hasCountdown ? "下次休息倒计时进行中" : s.statusWide)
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
        if (minutes <= 0L) return "不足1分";
        long hours = minutes / 60L;
        long mins = minutes % 60L;
        if (hours > 0L) {
            return hours + ":" + (mins < 10L ? "0" + mins : String.valueOf(mins));
        }
        return minutes + " 分";
    }

    private static final class Snapshot {
        String label;
        String valueWide;
        String valueSmall;
        String breakWide;
        String pillWide;
        String statusWide;
        String statusSmall;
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
