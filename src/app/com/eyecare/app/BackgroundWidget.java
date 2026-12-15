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
 * 提醒页背景小组件：三图轮播预览当前背景，可切换上一张/下一张及固定/顺序/随机模式。
 * 只读取 BgStore 现有图片和 Config 字段，不调用 BgStore.pick（不推进顺序游标），不伪造预览；
 * 组件内的所有点击只做本组件的操作，不打开护眼助手。
 */
public class BackgroundWidget extends AppWidgetProvider {
    static final String ACTION_PREV = "com.eyecare.app.action.BG_PREV";
    static final String ACTION_NEXT = "com.eyecare.app.action.BG_NEXT";
    static final String ACTION_MODE = "com.eyecare.app.action.BG_MODE";
    static final String EXTRA_MODE = "mode";
    private static final String MODE_FIXED = "";
    private static final String MODE_SEQ = "seq";
    private static final String MODE_RANDOM = "random";
    private static final String[] MODE_KEYS = {MODE_FIXED, MODE_SEQ, MODE_RANDOM};
    private static final String[] MODE_LABELS = {"固定", "顺序", "随机"};
    private static final int[] MODE_IDS = {
            R.id.bg_mode_fixed,
            R.id.bg_mode_seq,
            R.id.bg_mode_random
    };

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
            final Context app = context.getApplicationContext();
            final BroadcastReceiver.PendingResult result = goAsync();
            runBg("bg-widget-action", app, result, new Runnable() {
                @Override
                public void run() {
                    switchImage(app, next);
                    updateAll(app);
                }
            });
            return;
        }
        if (ACTION_MODE.equals(action)) {
            final String mode = intent.getStringExtra(EXTRA_MODE);
            if (!isValidMode(mode)) return;
            final Context app = context.getApplicationContext();
            final BroadcastReceiver.PendingResult result = goAsync();
            runBg("bg-widget-mode", app, result, new Runnable() {
                @Override
                public void run() {
                    updateMode(app, mode);
                    updateAll(app);
                }
            });
            return;
        }
        super.onReceive(context, intent);
    }

    private static boolean isValidMode(String mode) {
        if (mode == null) return false;
        return MODE_FIXED.equals(mode) || MODE_SEQ.equals(mode) || MODE_RANDOM.equals(mode);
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
        Snapshot s = new Snapshot();
        Config cfg = null;
        try {
            cfg = Config.load(context, null);
        } catch (Throwable ignored) {
        }
        List<File> files = null;
        try {
            files = BgStore.list(context);
        } catch (Throwable ignored) {
        }
        int n = files == null ? 0 : files.size();
        s.empty = n == 0;
        boolean useImg = !s.empty && cfg != null && "img".equals(cfg.breakBg);
        if (s.empty) {
            s.mode = "无";
            s.modeKey = null;
            s.placeholder = "暂无背景图";
            s.info = "还没有背景图";
            s.desc = "护眼背景。还没有背景图。";
            s.useImage = false;
            return s;
        }
        if (!useImg) {
            s.mode = "默认";
            s.modeKey = null;
            s.placeholder = "默认背景";
            s.info = "未启用图片背景";
            s.desc = "护眼背景。当前使用默认背景。";
            s.useImage = false;
            return s;
        }
        String auto = cfg.bgAuto == null ? "" : cfg.bgAuto;
        int cur = indexOf(files, cfg.bgCurrent);
        int idx;
        s.useImage = true;
        if (MODE_SEQ.equals(auto)) {
            s.mode = "顺序";
            s.modeKey = MODE_SEQ;
            idx = Math.abs(cfg.bgIndex) % n;
            s.info = "下一张 · 第 " + (idx + 1) + " / " + n + " 张";
        } else if (MODE_RANDOM.equals(auto)) {
            s.mode = "随机";
            s.modeKey = MODE_RANDOM;
            idx = cur >= 0 ? cur : 0;
            s.info = "随机 · 共 " + n + " 张";
        } else {
            s.mode = "固定";
            s.modeKey = MODE_FIXED;
            idx = cur >= 0 ? cur : 0;
            s.info = "第 " + (idx + 1) + " / " + n + " 张";
        }
        s.centerFile = files.get(idx);
        s.hasNeighbors = n > 1;
        if (s.hasNeighbors) {
            s.prevFile = files.get((idx - 1 + n) % n);
            s.nextFile = files.get((idx + 1) % n);
        }
        s.placeholder = "无法预览";
        s.desc = "护眼背景。当前" + s.mode + "模式，" + s.info + "。";
        return s;
    }

    private static int indexOf(List<File> files, String name) {
        if (name == null || files == null) return -1;
        for (int i = 0; i < files.size(); i++) {
            if (name.equals(files.get(i).getName())) return i;
        }
        return -1;
    }

    /**
     * 当前预览对应的图片下标：固定随机取 bgCurrent，顺序取游标所指的下一张。
     * 只读，不调用 BgStore.pick，不推进顺序游标。
     */
    private static int previewIndex(Config cfg, List<File> files, int n) {
        if (files == null || n <= 0) return 0;
        int cur = cfg == null ? -1 : indexOf(files, cfg.bgCurrent);
        if (cfg == null || !"img".equals(cfg.breakBg)) return cur >= 0 ? cur : 0;
        String auto = cfg.bgAuto == null ? "" : cfg.bgAuto;
        if (MODE_SEQ.equals(auto)) return Math.abs(cfg.bgIndex) % n;
        return cur >= 0 ? cur : 0;
    }

    private static void switchImage(Context context, boolean next) {
        List<File> files;
        try {
            files = BgStore.list(context);
        } catch (Throwable ignored) {
            return;
        }
        if (files == null || files.isEmpty()) return;
        int n = files.size();
        Config cfg = null;
        try {
            cfg = Config.load(context, null);
        } catch (Throwable ignored) {
        }
        int cur = previewIndex(cfg, files, n);
        int idx = next ? (cur + 1) % n : (cur - 1 + n) % n;
        Settings.put(context, "breakBg", "img", "bgAuto", "",
                "bgIndex", 0, "bgCurrent", files.get(idx).getName());
    }

    private static void updateMode(Context context, String mode) {
        List<File> files;
        try {
            files = BgStore.list(context);
        } catch (Throwable ignored) {
            return;
        }
        if (files == null || files.isEmpty()) return;
        Config cfg = null;
        try {
            cfg = Config.load(context, null);
        } catch (Throwable ignored) {
        }
        if (MODE_FIXED.equals(mode)) {
            int idx = previewIndex(cfg, files, files.size());
            Settings.put(context, "breakBg", "img", "bgAuto", "",
                    "bgIndex", 0, "bgCurrent", files.get(idx).getName());
        } else {
            Settings.put(context, "breakBg", "img", "bgAuto", mode, "bgIndex", 0);
        }
    }

    private static RemoteViews build(Context c, Snapshot s, WidgetUi.Palette p,
                                     float widthDp, float heightDp) {
        boolean tall = heightDp >= 160f;
        boolean small = widthDp < 200f && !tall;
        int layout = tall ? R.layout.eyecare_bg_widget_tall
                : small ? R.layout.eyecare_bg_widget_small
                : R.layout.eyecare_bg_widget;
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        float hPad;
        float vPad;
        if (tall) {
            hPad = WidgetUi.clamp(widthDp * 0.05f, 12f, 22f);
            vPad = WidgetUi.clamp(heightDp * 0.04f, 10f, 22f);
        } else if (small) {
            hPad = WidgetUi.clamp(widthDp * 0.065f, 8f, 12f);
            vPad = WidgetUi.clamp(heightDp * 0.065f, 6f, 10f);
        } else {
            hPad = WidgetUi.clamp(widthDp * 0.048f, 10f, 16f);
            vPad = WidgetUi.clamp(heightDp * 0.07f, 8f, 14f);
        }
        WidgetUi.setRootPadding(c, v, hPad, vPad);
        float contentW = Math.max(60f, widthDp - 2f * hPad);

        float titleBase;
        float pillBase;
        float infoBase;
        float modeBase;
        float navBase;
        if (tall) {
            titleBase = WidgetUi.clamp(heightDp * 0.06f, 13f, 22f);
            pillBase = WidgetUi.clamp(heightDp * 0.05f, 11f, 18f);
            infoBase = WidgetUi.clamp(heightDp * 0.044f, 10.5f, 16f);
            modeBase = WidgetUi.clamp(heightDp * 0.043f, 9.5f, 15f);
            navBase = WidgetUi.clamp(heightDp * 0.05f, 10.5f, 18f);
        } else if (small) {
            titleBase = WidgetUi.clamp(heightDp * 0.105f, 10.5f, 14f);
            pillBase = WidgetUi.clamp(heightDp * 0.09f, 9f, 12f);
            infoBase = WidgetUi.clamp(heightDp * 0.085f, 9f, 11.5f);
            modeBase = WidgetUi.clamp(heightDp * 0.08f, 8f, 11f);
            navBase = 10f;
        } else {
            titleBase = WidgetUi.clamp(heightDp * 0.11f, 11f, 16f);
            pillBase = WidgetUi.clamp(heightDp * 0.09f, 9.5f, 14f);
            infoBase = WidgetUi.clamp(heightDp * 0.095f, 10f, 14f);
            modeBase = WidgetUi.clamp(heightDp * 0.085f, 8.5f, 12f);
            navBase = WidgetUi.clamp(heightDp * 0.095f, 9.5f, 14f);
        }

        float rightW = tall || small ? contentW : Math.max(40f, contentW * 0.54f - 12f);
        float pillSp = WidgetUi.fitTextSp(c, s.mode, pillBase,
                Math.max(20f, rightW * 0.38f - 14f), 8f, true);
        float pillW = WidgetUi.measureDp(c, s.mode, pillSp, true) + 14f;
        float titleSp = WidgetUi.fitTextSp(c, "护眼背景", titleBase,
                Math.max(30f, rightW - pillW - 4f), 9f, true);
        float infoSp = WidgetUi.fitTextSp(c, s.info, infoBase,
                Math.max(30f, rightW), 8.5f, false);

        float modePadH = WidgetUi.clamp(widthDp * 0.012f, 2f, 6f);
        float modePadV = WidgetUi.clamp(heightDp * 0.012f, 2f, 5f);
        float chipW = Math.max(30f, (Math.max(40f, rightW) - 8f) / 3f - 2f * modePadH);
        float modeSp = modeBase;
        for (String label : MODE_LABELS) {
            modeSp = Math.min(modeSp,
                    WidgetUi.fitTextSp(c, label, modeSp, chipW, 7.5f, true));
        }
        float navSp = 0f;
        float navPadH = 0f;
        float navPadV = 0f;
        if (!small) {
            navPadH = WidgetUi.clamp(widthDp * 0.018f, 4f, 10f);
            navSp = navBase;
            float navW = Math.max(30f, (Math.max(40f, rightW) - 4f) / 2f - 2f * navPadH);
            navSp = Math.min(navSp,
                    WidgetUi.fitTextSp(c, "上一张", navSp, navW, 8f, true));
            navSp = Math.min(navSp,
                    WidgetUi.fitTextSp(c, "下一张", navSp, navW, 8f, true));
            float targetH = WidgetUi.clamp(heightDp * 0.22f, 22f, 38f);
            navPadV = WidgetUi.clamp((targetH - navSp * 1.25f) / 2f, 2f, 10f);
        }

        v.setTextViewText(R.id.widget_title, "护眼背景");
        v.setTextColor(R.id.widget_title, p.title);
        v.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
        v.setTextViewText(R.id.widget_pill, s.mode);
        v.setTextColor(R.id.widget_pill, p.accent);
        v.setTextViewTextSize(R.id.widget_pill, TypedValue.COMPLEX_UNIT_SP, pillSp);
        v.setTextViewText(R.id.bg_info, s.info);
        v.setTextColor(R.id.bg_info, p.body);
        v.setTextViewTextSize(R.id.bg_info, TypedValue.COMPLEX_UNIT_SP, infoSp);

        for (int i = 0; i < MODE_IDS.length; i++) {
            int id = MODE_IDS[i];
            if (s.empty) {
                v.setViewVisibility(id, View.GONE);
                continue;
            }
            v.setViewVisibility(id, View.VISIBLE);
            boolean selected = s.modeKey != null && s.modeKey.equals(MODE_KEYS[i]);
            v.setTextViewText(id, MODE_LABELS[i]);
            v.setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_SP, modeSp);
            v.setTextColor(id, selected ? p.onAccent : p.body);
            v.setInt(id, "setBackgroundResource",
                    selected ? R.drawable.widget_chip_selected : R.drawable.widget_chip);
            WidgetUi.setPadding(c, v, id, modePadH, modePadV);
            v.setContentDescription(id, "切换为" + MODE_LABELS[i] + "模式");
            v.setOnClickPendingIntent(id, modeIntent(c, MODE_KEYS[i], 5210 + i));
        }

        float gap = tall ? 4f : (small ? 2f : 3f);
        float stageW;
        float stageH;
        float centerW;
        float sideW;
        if (tall) {
            float headerLine = Math.max(titleSp * 1.25f, pillSp * 1.25f + 6f);
            float infoLine = infoSp * 1.28f;
            float modeLine = modeSp * 1.25f + 2f * modePadV;
            float navLine = navSp * 1.25f + 2f * navPadV;
            stageW = contentW;
            stageH = Math.max(36f,
                    heightDp - 2f * vPad - headerLine - infoLine - modeLine
                            - navLine - 17f);
            float innerW = Math.max(24f, stageW - 2f * gap);
            centerW = innerW / 1.64f;
            sideW = innerW * 0.32f / 1.64f;
        } else if (small) {
            float headerLine = Math.max(titleSp * 1.25f, pillSp * 1.25f + 4f);
            float infoLine = infoSp * 1.28f;
            float modeLine = modeSp * 1.25f + 2f * modePadV;
            stageW = contentW;
            stageH = Math.max(24f,
                    heightDp - 2f * vPad - headerLine - infoLine - modeLine - 9f);
            float innerW = Math.max(24f, stageW - 2f * gap);
            centerW = innerW / 1.60f;
            sideW = innerW * 0.30f / 1.60f;
        } else {
            stageW = contentW * 0.46f;
            stageH = Math.max(28f, heightDp - 2f * vPad);
            float innerW = Math.max(20f, stageW - 2f * gap);
            centerW = innerW / 1.68f;
            sideW = innerW * 0.34f / 1.68f;
        }

        Bitmap centerBmp = null;
        Bitmap prevBmp = null;
        Bitmap nextBmp = null;
        if (s.useImage && s.centerFile != null) {
            centerBmp = decodeRounded(c, s.centerFile, centerW, stageH, 80000);
            if (centerBmp != null && s.hasNeighbors) {
                prevBmp = decodeRounded(c, s.prevFile, sideW, stageH, 15000);
                nextBmp = decodeRounded(c, s.nextFile, sideW, stageH, 15000);
            }
        }
        if (centerBmp != null) {
            v.setImageViewBitmap(R.id.bg_preview, centerBmp);
            v.setViewVisibility(R.id.bg_preview, View.VISIBLE);
            v.setViewVisibility(R.id.bg_placeholder, View.GONE);
            if (prevBmp != null) {
                v.setImageViewBitmap(R.id.bg_preview_prev, prevBmp);
                v.setViewVisibility(R.id.bg_preview_prev, View.VISIBLE);
            } else {
                v.setViewVisibility(R.id.bg_preview_prev, View.GONE);
            }
            if (nextBmp != null) {
                v.setImageViewBitmap(R.id.bg_preview_next, nextBmp);
                v.setViewVisibility(R.id.bg_preview_next, View.VISIBLE);
            } else {
                v.setViewVisibility(R.id.bg_preview_next, View.GONE);
            }
            if (s.hasNeighbors) {
                v.setContentDescription(R.id.bg_preview_prev, "上一张背景");
                v.setContentDescription(R.id.bg_preview_next, "下一张背景");
                v.setOnClickPendingIntent(R.id.bg_preview_prev,
                        actionIntent(c, ACTION_PREV, 5203));
                v.setOnClickPendingIntent(R.id.bg_preview_next,
                        actionIntent(c, ACTION_NEXT, 5204));
            }
        } else {
            v.setViewVisibility(R.id.bg_preview, View.GONE);
            v.setViewVisibility(R.id.bg_preview_prev, View.GONE);
            v.setViewVisibility(R.id.bg_preview_next, View.GONE);
            v.setViewVisibility(R.id.bg_placeholder, View.VISIBLE);
            String placeholder = s.useImage ? "无法预览" : s.placeholder;
            v.setTextViewText(R.id.bg_placeholder, placeholder);
            v.setTextColor(R.id.bg_placeholder, p.body);
            float phSp = WidgetUi.fitTextSp(c, placeholder,
                    WidgetUi.clamp(heightDp * 0.095f, 9.5f, 16f),
                    Math.max(30f, stageW - 10f), 8.5f, false);
            v.setTextViewTextSize(R.id.bg_placeholder,
                    TypedValue.COMPLEX_UNIT_SP, phSp);
        }

        if (!small) {
            boolean showNav = s.useImage && s.hasNeighbors && centerBmp != null;
            v.setViewVisibility(R.id.bg_prev, showNav ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.bg_next, showNav ? View.VISIBLE : View.GONE);
            if (showNav) {
                v.setTextViewText(R.id.bg_prev, "上一张");
                v.setTextViewText(R.id.bg_next, "下一张");
                v.setTextColor(R.id.bg_prev, p.title);
                v.setTextColor(R.id.bg_next, p.title);
                v.setTextViewTextSize(R.id.bg_prev, TypedValue.COMPLEX_UNIT_SP, navSp);
                v.setTextViewTextSize(R.id.bg_next, TypedValue.COMPLEX_UNIT_SP, navSp);
                WidgetUi.setPadding(c, v, R.id.bg_prev, navPadH, navPadV);
                WidgetUi.setPadding(c, v, R.id.bg_next, navPadH, navPadV);
                v.setOnClickPendingIntent(R.id.bg_prev,
                        actionIntent(c, ACTION_PREV, 5201));
                v.setOnClickPendingIntent(R.id.bg_next,
                        actionIntent(c, ACTION_NEXT, 5202));
            }
        }
        v.setContentDescription(R.id.widget_root, s.desc);
        return v;
    }

    private static PendingIntent actionIntent(Context c, String action, int requestCode) {
        Intent intent = new Intent(c, BackgroundWidget.class);
        intent.setAction(action);
        return PendingIntent.getBroadcast(c, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent modeIntent(Context c, String mode, int requestCode) {
        Intent intent = new Intent(c, BackgroundWidget.class);
        intent.setAction(ACTION_MODE);
        intent.putExtra(EXTRA_MODE, mode);
        return PendingIntent.getBroadcast(c, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static Bitmap decodeRounded(Context context, File file,
                                        float widthDp, float heightDp, int maxPixels) {
        if (file == null || widthDp <= 0f || heightDp <= 0f) return null;
        try {
            float density = context.getResources().getDisplayMetrics().density;
            int targetW = Math.max(1, Math.min(480, Math.round(widthDp * density)));
            int targetH = Math.max(1, Math.min(480, Math.round(heightDp * density)));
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
        String modeKey;
        String placeholder;
        String info;
        String desc;
        File prevFile;
        File centerFile;
        File nextFile;
        boolean empty;
        boolean useImage;
        boolean hasNeighbors;
    }
}
