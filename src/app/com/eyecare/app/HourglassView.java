package com.eyecare.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.View;

/**
 * 像素沙漏（元胞自动机）。
 *
 * 渲染交给一张 GW×GH 的索引位图放大，形状由元胞自动机自然涌现，
 * 不手绘几何轮廓。算法来自开源项目 pixel-hourglass（MIT）。
 *
 * 双分辨率（本轮新增）：
 *  · 全屏 48×66dp → 72×99 细网格 + 双线性过滤，每格约 2.3px，不再是一块块的；
 *  · 卡片 22×30dp → 32×44 粗网格，保持原来那种颗粒清晰的观感。
 *
 * 翻转已移除（用户反馈翻转逻辑有问题）。
 */
class HourglassView extends View {

    private static final int WALL_T = 1;

    private SandGrid grid;
    private Bitmap bmp;
    private int[] pixels;
    private int[] sandLut;
    private final Paint pxPaint = new Paint();
    private final Rect dst = new Rect();

    private int gw = 32, gh = 44, neckHalf = 2, capRows = 4;
    private boolean fine;

    private float target = 1f;
    private float shown = 1f;
    private int color = 0xFFFFFFFF;
    private boolean running = false;
    private boolean built = false;
    private long lastNs = 0L;

    private final Runnable frame = new Runnable() {
        @Override public void run() {
            running = false;
            invalidate();
            if (Math.abs(target - shown) > 0.0004f) {
                running = true;
                postDelayed(this, 45);          // 约 22fps，流沙足够连贯
            }
        }
    };

    HourglassView(Context c) {
        super(c);
        setWillNotDraw(false);
        setClickable(false);                    // 翻转已移除，不再吃触摸
        setFocusable(false);
        buildLut();
    }

    /** 金色沙的 256 级明暗表：每粒沙带固定随机 shade，堆起来才有颗粒感。 */
    private void buildLut() {
        int base = 0xFFE8B44A;
        int br = (base >> 16) & 0xFF, bg = (base >> 8) & 0xFF, bb = base & 0xFF;
        sandLut = new int[256];
        for (int i = 0; i < 256; i++) {
            float g = 0.80f + 0.34f * (i / 255f);
            int r = Math.min(255, (int) (br * g));
            int gg = Math.min(255, (int) (bg * g));
            int b2 = Math.min(255, (int) (bb * g));
            sandLut[i] = 0xFF000000 | (r << 16) | (gg << 8) | b2;
        }
    }

    void setProgress(float p) {
        target = Math.max(0f, Math.min(1f, p));
        kick();
    }

    void setColor(int c) {
        color = c;
        invalidate();
    }

    private void kick() {
        if (!running) {
            running = true;
            post(frame);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        kick();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(frame);
        running = false;
        if (bmp != null) { bmp.recycle(); bmp = null; }
        grid = null;
        built = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        // 尺寸变了要按新档位重建网格
        if (bmp != null) { bmp.recycle(); bmp = null; }
        grid = null;
        built = false;
        kick();
    }

    private void ensureGrid() {
        if (built) return;
        int width = getWidth(), height = getHeight();
        if (width <= 0 || height <= 0) return;
        float dpH = height / getResources().getDisplayMetrics().density;
        fine = dpH >= 45f;                       // 全屏 66dp → 细档；卡片 30dp → 粗档
        gw = fine ? 72 : 32;
        gh = fine ? 99 : 38;
        neckHalf = fine ? 5 : 2;                 // 颈口收细（相对宽度约 0.14 / 0.13）
        capRows = Math.max(3, Math.round(gh * 0.09f));
        int bulbHalf = Math.round(gw * 0.42f);
        grid = new SandGrid(gw, gh, WALL_T, neckHalf, bulbHalf, capRows);
        grid.fillTop(0.86f);
        bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888);
        pixels = new int[gw * gh];
        pxPaint.setFilterBitmap(fine);            // 细档开双线性，柔化格子
        pxPaint.setAntiAlias(fine);
        pxPaint.setDither(false);
        shown = target;                           // 首帧直接到位
        built = true;
    }

    // ============================ 绘制 ============================

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        ensureGrid();
        if (grid == null) return;

        long now = System.nanoTime();
        float dt = lastNs == 0L ? 0.05f : Math.min(0.4f, (now - lastNs) / 1e9f);
        lastNs = now;
        shown += (target - shown) * Math.min(1f, dt * 6f);
        if (Math.abs(target - shown) < 0.0012f) shown = target;

        drive();
        paintScene(cv);
    }

    private void paintScene(Canvas cv) {
        if (grid == null || bmp == null) return;
        int wall = (color & 0x00FFFFFF) | 0x66000000;   // 玻璃壁 = 前景色 40%
        grid.paintInto(pixels, wall, sandLut);
        bmp.setPixels(pixels, 0, gw, 0, 0, gw, gh);
        dst.set(0, 0, getWidth(), getHeight());
        cv.drawBitmap(bmp, null, dst, pxPaint);
    }

    /** 按进度把上瓶该剩的沙量追出来：差多少跑多少步，最多 4 步。 */
    private void drive() {
        if (grid == null || grid.totalSand <= 0) return;
        int want = Math.round(grid.totalSand * shown);
        int now = grid.countAbove();
        int guard = 0;
        while (now > want && guard < 4) {
            grid.step(0f);
            int n2 = grid.countAbove();
            if (n2 >= now) break;               // 颈口堵住，本帧不再尝试
            now = n2;
            guard++;
        }
    }
}
