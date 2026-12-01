package com.eyecare.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * 把「数字放哪儿」算出来，而不是写死一个百分比。
 *
 * 做法参考壁纸引擎那一套（Muzei 的 dim、锁屏时钟的 scrim、三星自适应时钟的避让），
 * 但只用手机上确定能跑的东西：
 *   1) 合成后的壁纸降到 32×64 网格，逐格算亮度、边缘能量、暖色（肤色）比例；
 *   2) 先看"居中"能不能用：够暗（亮字好读）且不压肤色 → 直接居中，不动画面构图；
 *   3) 居中不行才做三维搜索（高度 × 窗口宽 × 水平位置），
 *      宁可把数字缩成角标，也不让它压在脸上；
 *   4) 都找不到理想的，退回居中偏上的默认位置。
 *
 * 另外提供局部径向暗晕：只压数字周围一块椭圆，不把整幅中间压暗。
 */
class PosterFit {
    private static final int COLS = 32;
    private static final int ROWS = 64;
    private static final float[] CAND_Y = {0.12f, 0.16f, 0.22f, 0.28f, 0.34f};
    private static final float[] CAND_W = {0.62f, 0.45f, 0.32f};

    static class Hint {
        float topPct = 0.24f;
        float cxPct = 0.5f;
        float widthPct = 0.62f;
        float scale = 1f;
        float glow = 0.24f;
        boolean bright;
    }

    static Hint analyze(Bitmap b) {
        Hint h = new Hint();
        if (b == null || b.getWidth() < 8 || b.getHeight() < 8) return h;
        float[] luma, energy, warm;
        try {
            Bitmap small = Bitmap.createScaledBitmap(b, COLS, ROWS, true);
            luma = new float[COLS * ROWS];
            warm = new float[COLS * ROWS];
            for (int y = 0; y < ROWS; y++) {
                for (int x = 0; x < COLS; x++) {
                    int i = y * COLS + x;
                    int p = small.getPixel(x, y);
                    int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, bl = p & 0xFF;
                    luma[i] = (0.299f * r + 0.587f * g + 0.114f * bl) / 255f;
                    warm[i] = (r > bl + 18 && r > 90 && g < r + 10) ? 1f : 0f;
                }
            }
            small.recycle();
            energy = new float[COLS * ROWS];
            for (int y = 0; y < ROWS; y++) {
                for (int x = 0; x < COLS; x++) {
                    int i = y * COLS + x;
                    float v = luma[i], e = 0f;
                    if (x + 1 < COLS) e += Math.abs(luma[i + 1] - v);
                    if (y + 1 < ROWS) e += Math.abs(luma[i + COLS] - v);
                    energy[i] = e;
                }
            }
        } catch (Throwable t) {
            return h;
        }

        // ① 居中能不能用
        float cScore = -1e9f, cPct = 0.16f, cE = 0f, cL = 0f, cW = 0f;
        for (float pct : CAND_Y) {
            float[] s = band(luma, energy, warm, pct, 0.5f, 0.62f);
            float sc = -0.5f * s[0] * 8f + 0.5f * (1f - s[1]) - 3f * s[2];
            if (sc > cScore) {
                cScore = sc; cPct = pct; cE = s[0]; cL = s[1]; cW = s[2];
            }
        }
        if (cL < 0.28f && cW < 0.06f) {
            apply(h, cPct, 0.5f, 0.62f, cE, cL);
            return h;
        }

        // ② 居中不行：找一块够干净、够暗、不压肤色的地方，允许缩小成角标
        float best = -1e9f, bPct = 0.16f, bCx = 0.5f, bW = 0.62f, bE = 0f, bL = 0f;
        for (float pct : CAND_Y) {
            for (float wr : CAND_W) {
                int steps = 12;
                for (int k = 0; k <= steps; k++) {
                    float cx = 0.22f + (0.56f * k) / steps;
                    if (cx + wr / 2f > 0.985f || cx - wr / 2f < 0.015f) continue;
                    float[] s = band(luma, energy, warm, pct, cx, wr);
                    float sc = -0.5f * s[0] * 8f + 0.5f * (1f - s[1]) - 3f * s[2]
                            + 0.25f * (wr - 0.32f)
                            - 0.5f * Math.abs(cx - 0.5f)
                            + (pct <= 0.16f ? 0.03f : 0f);
                    if (sc > best) {
                        best = sc; bPct = pct; bCx = cx; bW = wr;
                        bE = s[0]; bL = s[1];
                    }
                }
            }
        }
        if (best < -1e8f) {
            apply(h, 0.16f, 0.5f, 0.62f, cE, cL);
            return h;
        }
        apply(h, bPct, bCx, bW, bE, bL);
        return h;
    }

    private static void apply(Hint h, float pct, float cx, float w, float e, float l) {
        h.topPct = pct;
        h.cxPct = cx;
        h.widthPct = w;
        h.scale = Math.max(0.6f, Math.min(1f, w / 0.62f));
        h.bright = l > 0.55f;
        h.glow = h.bright ? 0.52f : 0.22f;
        if (e > 0.22f) h.glow += 0.06f;
    }

    /** 一个候选窗口的 {平均边缘能量, 平均亮度, 暖色比例} */
    private static float[] band(float[] luma, float[] energy, float[] warm,
                               float pct, float cx, float width) {
        int cy = Math.round(pct * ROWS);
        int half = Math.max(1, Math.round(0.07f * ROWS));
        int y0 = Math.max(0, cy - half), y1 = Math.min(ROWS - 1, cy + half);
        int win = Math.max(3, Math.round(COLS * width));
        int sx = Math.max(0, Math.min(COLS - win, Math.round(cx * COLS - win / 2f)));
        float se = 0f, sl = 0f, sw = 0f;
        int n = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = sx; x < sx + win && x < COLS; x++) {
                int i = y * COLS + x;
                se += energy[i]; sl += luma[i]; sw += warm[i]; n++;
            }
        }
        if (n == 0) return new float[]{0f, 0f, 0f};
        return new float[]{se / n, sl / n, sw / n};
    }

    /** 椭圆暗晕：中心在数字上，横着铺，边缘渐隐 */
    static class Glow extends Drawable {
        private float cxPct, cyPct;
        private final float strength;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Glow(float cxPct, float cyPct, float strength) {
            this.cxPct = Math.max(0.05f, Math.min(0.95f, cxPct));
            this.cyPct = Math.max(0.05f, Math.min(0.9f, cyPct));
            this.strength = Math.max(0f, Math.min(0.7f, strength));
        }

        void setCenter(float x, float y) {
            float nx = Math.max(0.05f, Math.min(0.95f, x));
            float ny = Math.max(0.05f, Math.min(0.9f, y));
            if (Math.abs(nx - cxPct) > 0.002f || Math.abs(ny - cyPct) > 0.002f) {
                cxPct = nx;
                cyPct = ny;
                invalidateSelf();
            }
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty() || strength <= 0.001f) return;
            int cx = b.left + Math.round(b.width() * cxPct);
            int cy = b.top + Math.round(b.height() * cyPct);
            float rx = Math.max(b.width() * 0.42f, b.height() * 0.30f);
            float ry = Math.max(b.height() * 0.13f, b.width() * 0.16f);
            int a = Math.round(strength * 255f);
            paint.setShader(new RadialGradient(0f, 0f, 1f,
                    new int[]{a << 24, 0x00000000},
                    new float[]{0.0f, 1.0f}, Shader.TileMode.CLAMP));
            int save = c.save();
            c.translate(cx, cy);
            c.scale(rx, ry);
            c.drawCircle(0f, 0f, 1f, paint);
            c.restoreToCount(save);
        }

        @Override public void setAlpha(int alpha) { }
        @Override public void setColorFilter(ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
