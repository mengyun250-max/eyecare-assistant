package com.eyecare.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.io.File;
import java.util.List;

/**
 * 提醒页背景小组件：展示当前背景或切换方式，并可直接切上一张/下一张。
 * 只读取 BgStore 现有图片和 Config 字段，不调用 BgStore.pick（不推进顺序游标），不伪造预览。
 */
public class BackgroundWidget extends AppWidgetProvider {
    static final String ACTION_PREV = "com.eyecare.app.action.BG_PREV";
    static final String ACTION_NEXT = "com.eyecare.app.action.BG_NEXT";
    private static final float SMALL_BREAKPOINT_DP = 200f;

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "bg-widget-update", result);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        BroadcastReceiver.PendingResult result = goAsync();
        startUpdate(context, "bg-widget-resize", result);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        final String action = intent == null ? null : intent.getAction();
        if (ACTION_PREV.equals(action) || ACTION_NEXT.equals(action)) {
            final boolean next = ACTION_NEXT.equals(action);
            final BroadcastReceiver.PendingResult result = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        switchImage(app, next);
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
            }, "bg-widget-action").start();
            return;
        }
        super.onReceive(context, intent);
    }

    /** 立即后台刷新全部背景组件。 */
    public static void requestUpdate(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(
                    new ComponentName(context, BackgroundWidget.class));
            if (ids == null || ids.length == 0) return;
            startUpdate(context.getApplicationContext(), "bg-widget-request", null);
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
            int[] ids = manager.getAppWidgetIds(
                    new ComponentName(context, BackgroundWidget.class));
            if (ids == null || ids.length == 0) return;
            Snapshot snapshot = loadSnapshot(context);
            WidgetUi.Palette palette = WidgetUi.Palette.of(context);
            for (int id : ids) {
                try {
                    Bundle options = manager.getAppWidgetOptions(id);
                    float widthDp = options == null ? 0f
                            : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                    float heightDp = options == null ? 0f
                            : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                    if (widthDp <= 0f) widthDp = 250f;
                    if (heightDp <= 0f) heightDp = 110f;
                    RemoteViews views = build(context, snapshot, palette, widthDp, heightDp);
                    manager.updateAppWidget(id, views);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Snapshot loadSnapshot(Context context) {
        Config cfg = Config.load(context, null);
        List<File> files = BgStore.list(context);
        Snapshot s = new Snapshot();
        int n = files.size();
        s.empty = n == 0;
        String auto = cfg.bgAuto == null ? "" : cfg.bgAuto;
        boolean useImg = "img".equals(cfg.breakBg);
        if (n == 0) {
            s.mode = "默认";
            s.placeholder = "暂无背景图";
            s.info = "还没有背景图";
        } else if (!useImg) {
            s.mode = "默认";
            s.placeholder = "默认背景";
            s.info = "使用默认背景";
        } else if ("seq".equals(auto)) {
            s.mode = "顺序";
            s.placeholder = "顺序切换";
            s.info = "共 " + n + " 张 · 顺序切换";
        } else if ("random".equals(auto)) {
            s.mode = "随机";
            s.placeholder = "随机切换";
            s.info = "共 " + n + " 张 · 随机切换";
        } else {
            s.mode = "固定";
            int idx = -1;
            if (cfg.bgCurrent != null) {
                for (int i = 0; i < n; i++) {
                    if (files.get(i).getName().equals(cfg.bgCurrent)) {
                        idx = i;
                        break;
                    }
                }
            }
            if (idx < 0) idx = 0;
            s.image = files.get(idx);
            s.info = "第 " + (idx + 1) + " / " + n + " 张";
        }
        s.desc = "护眼背景。当前" + s.mode + "，" + s.info + "。点按打开护眼助手。";
        return s;
    }

    private static void switchImage(Context context, boolean next) {
        List<File> files = BgStore.list(context);
        int n = files.size();
        if (n == 0) return;
        Config cfg = Config.load(context, null);
        int cur = -1;
        if (cfg.bgCurrent != null) {
            for (int i = 0; i < n; i++) {
                if (files.get(i).getName().equals(cfg.bgCurrent)) {
                    cur = i;
                    break;
                }
            }
        }
        int idx;
        if (cur >= 0) {
            idx = next ? (cur + 1) % n : (cur - 1 + n) % n;
        } else {
            String auto = cfg.bgAuto == null ? "" : cfg.bgAuto;
            if ("seq".equals(auto)) {
                int base = Math.abs(cfg.bgIndex) % n;
                idx = next ? base : (base - 1 + n) % n;
            } else {
                idx = next ? 0 : n - 1;
            }
        }
        Settings.put(context, "breakBg", "img", "bgAuto", "",
                "bgCurrent", files.get(idx).getName());
    }

    private static RemoteViews build(Context c, Snapshot s, WidgetUi.Palette p,
                                     float widthDp, float heightDp) {
        boolean small = widthDp < SMALL_BREAKPOINT_DP;
        RemoteViews v = new RemoteViews(c.getPackageName(),
                small ? R.layout.eyecare_bg_widget_small : R.layout.eyecare_bg_widget);
        float hPad = small ? 10f
                : WidgetUi.clamp(10f + (widthDp - 250f) * 0.01f, 10f, 16f);
        float vPad = heightDp < 120f ? 8f
                : WidgetUi.clamp(9f + (heightDp - 110f) * 0.04f, 9f, 16f);
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float pillSp;
        float pillW;
        float titleSp;
        float infoSp = 0f;
        float buttonSp;
        float placeholderSp;
        if (small) {
            pillSp = WidgetUi.fitTextSp(c, s.mode, 10f,
                    Math.max(20f, contentW * 0.40f - 14f), 7.5f, true);
            pillW = WidgetUi.measureDp(c, s.mode, pillSp, true) + 14f;
            titleSp = WidgetUi.fitTextSp(c, "护眼背景", 12f,
                    Math.max(30f, contentW - pillW - 4f), 9f, true);
            float buttonW = Math.max(24f, (contentW - 4f) / 2f - 8f);
            buttonSp = Math.min(
                    WidgetUi.fitTextSp(c, "上一张", 10f, buttonW, 8f, true),
                    WidgetUi.fitTextSp(c, "下一张", 10f, buttonW, 8f, true));
            buttonSp = Math.min(buttonSp,
                    WidgetUi.fitTextSp(c, "管理背景", 10f, contentW - 12f, 8f, true));
            placeholderSp = WidgetUi.fitTextSp(c, "暂无背景图", 10.5f,
                    Math.max(30f, contentW - 12f), 8.5f, false);
        } else {
            float rightW = Math.max(56f, contentW - 78f - 12f);
            pillSp = WidgetUi.fitTextSp(c, s.mode, 10f,
                    Math.max(20f, rightW * 0.36f), 8f, true);
            pillW = WidgetUi.measureDp(c, s.mode, pillSp, true) + 16f;
            titleSp = WidgetUi.fitTextSp(c, "护眼背景", 12.5f,
                    Math.max(30f, rightW - pillW - 4f), 9f, true);
            infoSp = WidgetUi.fitTextSp(c, s.info, 11f, rightW, 8.5f, false);
            float buttonW = Math.max(24f, (rightW - 4f) / 2f - 8f);
            buttonSp = Math.min(
                    WidgetUi.fitTextSp(c, "上一张", 11f, buttonW, 8f, true),
                    WidgetUi.fitTextSp(c, "下一张", 11f, buttonW, 8f, true));
            buttonSp = Math.min(buttonSp,
                    WidgetUi.fitTextSp(c, "管理背景", 11f, rightW - 12f, 8f, true));
            placeholderSp = WidgetUi.fitTextSp(c, "暂无背景图", 11f, 64f, 9f, false);
        }

        v.setTextViewText(R.id.widget_title, "护眼背景");
        v.setTextColor(R.id.widget_title, p.title);
        v.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        v.setTextViewText(R.id.widget_pill, s.mode);
        v.setTextColor(R.id.widget_pill, p.accent);
        v.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);
        if (!small) {
            v.setTextViewText(R.id.bg_info, s.info);
            v.setTextColor(R.id.bg_info, p.body);
            v.setTextViewTextSize(R.id.bg_info, TypedValue.COMPLEX_UNIT_SP, infoSp);
        }

        float previewW;
        float previewH;
        if (small) {
            previewW = Math.max(30f, contentW);
            previewH = Math.max(24f, heightDp - 2f * vPad - 18f - 26f - 10f);
        } else {
            previewW = 78f;
            previewH = Math.max(30f, heightDp - 2f * vPad);
        }
        Bitmap bitmap = s.image == null ? null
                : decodeRounded(c, s.image, previewW, previewH);
        if (bitmap != null) {
            v.setImageViewBitmap(R.id.bg_preview, bitmap);
            v.setViewVisibility(R.id.bg_preview, View.VISIBLE);
            v.setViewVisibility(R.id.bg_placeholder, View.GONE);
        } else {
            v.setViewVisibility(R.id.bg_preview, View.GONE);
            v.setViewVisibility(R.id.bg_placeholder, View.VISIBLE);
            String ph = s.image != null ? "无法预览" : s.placeholder;
            v.setTextViewText(R.id.bg_placeholder, ph);
            v.setTextColor(R.id.bg_placeholder, p.body);
            v.setTextViewTextSize(R.id.bg_placeholder,
                    TypedValue.COMPLEX_UNIT_SP, placeholderSp);
        }

        if (s.empty) {
            v.setTextViewText(R.id.bg_prev, "管理背景");
            v.setTextColor(R.id.bg_prev, p.title);
            v.setTextViewTextSize(R.id.bg_prev, TypedValue.COMPLEX_UNIT_SP, buttonSp);
            v.setViewVisibility(R.id.bg_next, View.GONE);
            v.setOnClickPendingIntent(R.id.bg_prev, WidgetUi.openMain(c, 3002));
        } else {
            v.setTextViewText(R.id.bg_prev, "上一张");
            v.setTextViewText(R.id.bg_next, "下一张");
            v.setTextColor(R.id.bg_prev, p.title);
            v.setTextColor(R.id.bg_next, p.title);
            v.setTextViewTextSize(R.id.bg_prev, TypedValue.COMPLEX_UNIT_SP, buttonSp);
            v.setTextViewTextSize(R.id.bg_next, TypedValue.COMPLEX_UNIT_SP, buttonSp);
            v.setViewVisibility(R.id.bg_next, View.VISIBLE);
            v.setOnClickPendingIntent(R.id.bg_prev, actionIntent(c, ACTION_PREV, 5201));
            v.setOnClickPendingIntent(R.id.bg_next, actionIntent(c, ACTION_NEXT, 5202));
        }
        v.setOnClickPendingIntent(R.id.widget_root, WidgetUi.openMain(c, 3001));
        v.setContentDescription(R.id.widget_root, s.desc);
        return v;
    }

    private static PendingIntent actionIntent(Context c, String action, int requestCode) {
        Intent intent = new Intent(c, BackgroundWidget.class);
        intent.setAction(action);
        return PendingIntent.getBroadcast(c, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static Bitmap decodeRounded(Context context, File file,
                                        float widthDp, float heightDp) {
        if (file == null || widthDp <= 0f || heightDp <= 0f) return null;
        try {
            float density = context.getResources().getDisplayMetrics().density;
            int targetW = Math.max(1, Math.min(480, Math.round(widthDp * density)));
            int targetH = Math.max(1, Math.min(480, Math.round(heightDp * density)));
            int maxPixels = 120000;
            if (targetW * targetH > maxPixels) {
                double scale = Math.sqrt(maxPixels / (double) (targetW * targetH));
                targetW = Math.max(1, (int) Math.round(targetW * scale));
                targetH = Math.max(1, (int) Math.round(targetH * scale));
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= targetW
                    && bounds.outHeight / (sample * 2) >= targetH) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap src = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (src == null) return null;
            Bitmap out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(out);
            float radius = 12f * density;
            Path clip = new Path();
            clip.addRoundRect(new RectF(0f, 0f, targetW, targetH),
                    radius, radius, Path.Direction.CW);
            canvas.clipPath(clip);
            float scale = Math.max(targetW / (float) src.getWidth(),
                    targetH / (float) src.getHeight());
            float drawW = src.getWidth() * scale;
            float drawH = src.getHeight() * scale;
            float dx = (targetW - drawW) / 2f;
            float dy = (targetH - drawH) / 2f;
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(src, null,
                    new RectF(dx, dy, dx + drawW, dy + drawH), paint);
            src.recycle();
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class Snapshot {
        String mode;
        String placeholder;
        String info;
        String desc;
        File image;
        boolean empty;
    }
}
