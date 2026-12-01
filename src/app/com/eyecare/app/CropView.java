package com.eyecare.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 裁剪画布（参考 L1 图片编辑器的手感）。
 * <p>
 * 与旧版的区别：
 * <ul>
 *   <li>进入裁剪时默认给 80% 的内缩框，不贴图片/屏幕边；</li>
 *   <li>图片区域支持双指缩放（1–4 倍）与跟手平移，把手仍按屏幕固定尺寸画；</li>
 *   <li>把手改成屏幕固定 11dp 的白色实心方块，命中半径 22dp；</li>
 *   <li>在框外按下拖动 = 重新画一个框。</li>
 * </ul>
 * 裁剪结果按原图像素坐标换算，不是把屏幕缩略图再截一次。
 */
class CropView extends View {

    private static final int NONE = 0;
    private static final int MOVE = 1;
    private static final int TL = 2, TR = 3, BL = 4, BR = 5;
    private static final int L = 6, R = 7, T = 8, B = 9;   // 四边把手
    private static final int NEW = 10;                     // 框外拖拽重画

    private static final float MIN_ZOOM = 1f;
    private static final float MAX_ZOOM = 4f;

    private Bitmap bmp;
    private final RectF fit = new RectF();   // zoom=1 时的图片矩形
    private final RectF img = new RectF();   // 当前显示矩形（含缩放/平移）
    private final RectF crop = new RectF();  // 裁剪框（控件坐标）
    private float ratio = 0f;                // 0 = 自由
    private float zoom = 1f;
    private float panX, panY;                // 相对 fit.center 的平移

    private final Paint pBmp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint pMask = new Paint();
    private final Paint pLine = new Paint();
    private final Paint pGrid = new Paint();
    private final Paint pHandle = new Paint();

    private int mode = NONE;
    private float lastX, lastY;
    private float downX, downY;
    private boolean dragging;

    private boolean pinching;
    private float pinchStartDist, pinchStartZoom;
    private float pinchU, pinchV;            // 按下时双指中点落在图片上的比例位置

    CropView(Context c) {
        super(c);
        pMask.setColor(0x99000000);
        pLine.setColor(0xFFFFFFFF);
        pLine.setStyle(Paint.Style.STROKE);
        pLine.setStrokeWidth(dp(1.5f));
        pGrid.setColor(0x55FFFFFF);
        pGrid.setStyle(Paint.Style.STROKE);
        pGrid.setStrokeWidth(dp(0.8f));
        pHandle.setColor(0xFFFFFFFF);
        pHandle.setStyle(Paint.Style.FILL);
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    void setBitmap(Bitmap b) {
        bmp = b;
        crop.setEmpty();
        zoom = 1f;
        panX = panY = 0f;
        if (b != null && getWidth() > 0 && getHeight() > 0) {
            computeImgRect();
            resetInset();
        }
        requestLayout();
        invalidate();
    }

    /** 进入裁剪的初始框：图片矩形的 80%，四周留边，避免把手贴到屏幕边 */
    void resetInset() {
        if (bmp == null || img.isEmpty()) return;
        float w = img.width() * 0.8f, h = img.height() * 0.8f;
        crop.set(img.centerX() - w / 2f, img.centerY() - h / 2f,
                img.centerX() + w / 2f, img.centerY() + h / 2f);
        invalidate();
    }

    /** 换一张同尺寸的位图（如镜像），保留当前裁剪框与缩放，不重置 */
    void replaceBitmap(Bitmap b) {
        bmp = b;
        requestLayout();
        invalidate();
    }

    void setRatio(float r) {
        ratio = r;
        zoom = 1f;
        panX = panY = 0f;
        applyTransform();
        if (bmp == null || img.isEmpty()) return;
        if (ratio <= 0f) {
            if (crop.isEmpty()) resetInset();
            invalidate();
            return;
        }
        // 以当前框中心为基准调整到这个比例（框还没建立就用整图），不再每次跳回最大框
        float cx = crop.isEmpty() ? img.centerX() : crop.centerX();
        float cy = crop.isEmpty() ? img.centerY() : crop.centerY();
        float w = crop.isEmpty() ? img.width() : crop.width();
        float h = w / ratio;
        if (h > img.height()) { h = img.height(); w = h * ratio; }
        placeCrop(cx, cy, w, h);
        invalidate();
    }

    /** 回到整图（「原始」= 不裁剪）：框铺满当前位图，比例锁成它的宽高比 */
    void resetFull() {
        if (bmp == null || img.isEmpty()) return;
        zoom = 1f;
        panX = panY = 0f;
        applyTransform();
        ratio = img.width() / (float) img.height();
        crop.set(img);
        invalidate();
    }

    void reset() {
        if (bmp == null || img.isEmpty()) return;
        zoom = 1f;
        panX = panY = 0f;
        applyTransform();
        if (ratio <= 0f) {
            crop.set(img);
        } else {
            float w = img.width(), h = w / ratio;
            if (h > img.height()) {
                h = img.height();
                w = h * ratio;
            }
            placeCrop(img.centerX(), img.centerY(), w, h);
        }
        invalidate();
    }

    /** 以中心点放置固定尺寸的框，并保证整体落在图片内 */
    private void placeCrop(float cx, float cy, float w, float h) {
        w = Math.max(dp(56), Math.min(w, img.width()));
        h = Math.max(dp(56), Math.min(h, img.height()));
        if (ratio > 0f) {
            if (w / h > ratio) w = h * ratio; else h = w / ratio;
            if (w > img.width()) { w = img.width(); h = w / ratio; }
            if (h > img.height()) { h = img.height(); w = h * ratio; }
        }
        float l = cx - w / 2f, t = cy - h / 2f, r = l + w, b = t + h;
        if (l < img.left) { l = img.left; r = l + w; }
        if (r > img.right) { r = img.right; l = r - w; }
        if (t < img.top) { t = img.top; b = t + h; }
        if (b > img.bottom) { b = img.bottom; t = b - h; }
        crop.set(l, t, r, b);
    }

    /** 输出裁剪框对应的原图像素区域 */
    Rect srcRect() {
        if (bmp == null || img.isEmpty() || crop.isEmpty()) return null;
        float s = img.width() / (float) bmp.getWidth();
        if (s <= 0) return null;
        int x = Math.round((crop.left - img.left) / s);
        int y = Math.round((crop.top - img.top) / s);
        int w = Math.round(crop.width() / s);
        int h = Math.round(crop.height() / s);
        x = Math.max(0, Math.min(x, bmp.getWidth() - 1));
        y = Math.max(0, Math.min(y, bmp.getHeight() - 1));
        w = Math.max(1, Math.min(w, bmp.getWidth() - x));
        h = Math.max(1, Math.min(h, bmp.getHeight() - y));
        return new Rect(x, y, x + w, y + h);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        computeImgRect();
        if (crop.isEmpty()) resetInset();
        else clampCropIntoImage();
    }

    private void computeImgRect() {
        if (bmp == null || getWidth() <= 0 || getHeight() <= 0) return;
        // 画布四周留 24dp 安全边：裁剪框最多贴到图片边，不会贴到屏幕边。
        float pad = dp(24);
        float vw = getWidth() - pad * 2f, vh = getHeight() - pad * 2f;
        if (vw <= dp(40) || vh <= dp(40)) { vw = getWidth(); vh = getHeight(); }
        float s = Math.min(vw / bmp.getWidth(), vh / bmp.getHeight());
        float w = bmp.getWidth() * s, h = bmp.getHeight() * s;
        fit.set((getWidth() - w) / 2f, (getHeight() - h) / 2f,
                (getWidth() + w) / 2f, (getHeight() + h) / 2f);
        applyTransform();
    }

    private void applyTransform() {
        if (fit.isEmpty()) return;
        float cx = fit.centerX() + panX, cy = fit.centerY() + panY;
        float w = fit.width() * zoom, h = fit.height() * zoom;
        img.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f);
    }

    private void clampCropIntoImage() {
        if (crop.isEmpty() || img.isEmpty()) return;
        float w = Math.min(crop.width(), img.width());
        float h = Math.min(crop.height(), img.height());
        placeCrop(crop.centerX(), crop.centerY(), w, h);
    }

    @Override protected void onDraw(Canvas c) {
        if (bmp == null || img.isEmpty()) return;
        c.drawBitmap(bmp, null, img, pBmp);
        if (crop.isEmpty()) return;

        // 框外遮罩
        c.drawRect(0, 0, getWidth(), crop.top, pMask);
        c.drawRect(0, crop.bottom, getWidth(), getHeight(), pMask);
        c.drawRect(0, crop.top, crop.left, crop.bottom, pMask);
        c.drawRect(crop.right, crop.top, getWidth(), crop.bottom, pMask);

        // 边框 + 三分线
        c.drawRect(crop, pLine);
        for (int i = 1; i <= 2; i++) {
            float x = crop.left + crop.width() * i / 3f;
            float y = crop.top + crop.height() * i / 3f;
            c.drawLine(x, crop.top, x, crop.bottom, pGrid);
            c.drawLine(crop.left, y, crop.right, y, pGrid);
        }

        // 8 个屏幕固定 11dp 的实心方块把手（L1 的做法）：不随图片缩放变小
        float hs = dp(11f) / 2f;
        drawHandle(c, crop.left, crop.top, hs);
        drawHandle(c, crop.centerX(), crop.top, hs);
        drawHandle(c, crop.right, crop.top, hs);
        drawHandle(c, crop.right, crop.centerY(), hs);
        drawHandle(c, crop.right, crop.bottom, hs);
        drawHandle(c, crop.centerX(), crop.bottom, hs);
        drawHandle(c, crop.left, crop.bottom, hs);
        drawHandle(c, crop.left, crop.centerY(), hs);
    }

    private void drawHandle(Canvas c, float x, float y, float hs) {
        c.drawRect(x - hs, y - hs, x + hs, y + hs, pHandle);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pinching = false;
                mode = hitTest(x, y);
                downX = lastX = x;
                downY = lastY = y;
                dragging = false;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() == 2 && bmp != null && !fit.isEmpty()) {
                    pinching = true;
                    mode = NONE;
                    dragging = false;
                    pinchStartDist = Math.max(1f, dist(e));
                    pinchStartZoom = zoom;
                    float fx = (e.getX(0) + e.getX(1)) / 2f;
                    float fy = (e.getY(0) + e.getY(1)) / 2f;
                    pinchU = (fx - img.left) / Math.max(1f, img.width());
                    pinchV = (fy - img.top) / Math.max(1f, img.height());
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pinching && e.getPointerCount() >= 2) {
                    applyPinch(e);
                    return true;
                }
                if (mode == NONE) return true;
                if (!dragging) {
                    if (Math.abs(x - downX) < dp(3) && Math.abs(y - downY) < dp(3)) return true;
                    dragging = true;
                    lastX = downX;
                    lastY = downY;
                }
                drag(x, y, x - lastX, y - lastY);
                lastX = x;
                lastY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (e.getPointerCount() <= 2) {
                    pinching = false;
                    mode = NONE;
                    dragging = false;
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = NONE;
                dragging = false;
                pinching = false;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    private float dist(MotionEvent e) {
        if (e.getPointerCount() < 2) return 1f;
        float dx = e.getX(0) - e.getX(1);
        float dy = e.getY(0) - e.getY(1);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private void applyPinch(MotionEvent e) {
        if (fit.isEmpty()) return;
        float d = Math.max(1f, dist(e));
        float z = pinchStartZoom * d / pinchStartDist;
        z = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
        zoom = z;
        float fx = (e.getX(0) + e.getX(1)) / 2f;
        float fy = (e.getY(0) + e.getY(1)) / 2f;
        float w = fit.width() * zoom, h = fit.height() * zoom;
        // 让开始时双指中点下面的那张图跟着手指走
        float cx = fx - (pinchU - 0.5f) * w;
        float cy = fy - (pinchV - 0.5f) * h;
        panX = cx - fit.centerX();
        panY = cy - fit.centerY();
        // 放大后允许移动，但别让图片完全滑出画布
        if (zoom <= MIN_ZOOM + 0.001f) {
            panX = panY = 0f;
        } else {
            float mx = (w - fit.width()) / 2f + dp(24);
            float my = (h - fit.height()) / 2f + dp(24);
            panX = Math.max(-mx, Math.min(panX, mx));
            panY = Math.max(-my, Math.min(panY, my));
        }
        applyTransform();
        invalidate();
    }

    private int hitTest(float x, float y) {
        // 把手优先，且不要求点在图内：图片贴边时也能抓
        float r = dp(22);
        if (near(x, y, crop.left, crop.top, r)) return TL;
        if (near(x, y, crop.right, crop.top, r)) return TR;
        if (near(x, y, crop.left, crop.bottom, r)) return BL;
        if (near(x, y, crop.right, crop.bottom, r)) return BR;
        float band = dp(22);
        if (Math.abs(x - crop.left) <= band && y >= crop.top && y <= crop.bottom) return L;
        if (Math.abs(x - crop.right) <= band && y >= crop.top && y <= crop.bottom) return R;
        if (Math.abs(y - crop.top) <= band && x >= crop.left && x <= crop.right) return T;
        if (Math.abs(y - crop.bottom) <= band && x >= crop.left && x <= crop.right) return B;
        if (crop.contains(x, y)) return MOVE;
        if (img.contains(x, y)) return NEW;
        return NONE;
    }

    private boolean near(float x, float y, float tx, float ty, float r) {
        return Math.abs(x - tx) <= r && Math.abs(y - ty) <= r;
    }

    private void drag(float x, float y, float dx, float dy) {
        float min = dp(56);
        float l = crop.left, t = crop.top, rr = crop.right, b = crop.bottom;

        if (mode == NEW) {
            float nl = Math.min(downX, x), nr = Math.max(downX, x);
            float nt = Math.min(downY, y), nb = Math.max(downY, y);
            nl = Math.max(img.left, nl);
            nt = Math.max(img.top, nt);
            nr = Math.min(img.right, nr);
            nb = Math.min(img.bottom, nb);
            float w = Math.max(min, nr - nl), h = Math.max(min, nb - nt);
            if (ratio > 0f) {
                if (w / h > ratio) w = h * ratio; else h = w / ratio;
            }
            // 以按下点为锚，向拖动方向展开
            float cl = (x < downX) ? nr - w : nl;
            float ct = (y < downY) ? nb - h : nt;
            placeCrop(cl + w / 2f, ct + h / 2f, w, h);
            return;
        }

        if (mode == MOVE) {
            float nl2 = l + dx, nt2 = t + dy;
            nl2 = Math.max(img.left, Math.min(nl2, img.right - crop.width()));
            nt2 = Math.max(img.top, Math.min(nt2, img.bottom - crop.height()));
            crop.set(nl2, nt2, nl2 + crop.width(), nt2 + crop.height());
            return;
        }

        // ---- 四边：只动那一条边；锁比例时另一维以对面的中线为锚对称伸缩 ----
        if (mode == L || mode == R) {
            float nl = mode == L ? l + dx : l;
            float nr = mode == R ? rr + dx : rr;
            nl = Math.max(img.left, Math.min(nl, nr - min));
            nr = Math.min(img.right, Math.max(nr, nl + min));
            float w = nr - nl;
            if (ratio > 0) {
                float h = w / ratio;
                if (h > img.height()) { h = img.height(); w = h * ratio; if (mode == L) nl = nr - w; else nr = nl + w; }
                float cy = (t + b) / 2f;
                t = cy - h / 2f;
                b = t + h;
                if (t < img.top) { t = img.top; b = t + h; }
                if (b > img.bottom) { b = img.bottom; t = b - h; }
            }
            crop.set(nl, t, nr, b);
            return;
        }
        if (mode == T || mode == B) {
            float nt = mode == T ? t + dy : t;
            float nb = mode == B ? b + dy : b;
            nt = Math.max(img.top, Math.min(nt, nb - min));
            nb = Math.min(img.bottom, Math.max(nb, nt + min));
            float h = nb - nt;
            if (ratio > 0) {
                float w = h * ratio;
                if (w > img.width()) { w = img.width(); h = w / ratio; if (mode == T) nt = nb - h; else nb = nt + h; }
                float cx = (l + rr) / 2f;
                l = cx - w / 2f;
                rr = l + w;
                if (l < img.left) { l = img.left; rr = l + w; }
                if (rr > img.right) { rr = img.right; l = rr - w; }
            }
            crop.set(l, nt, rr, nb);
            return;
        }

        // ---- 四角：对角锚点不动，且被拖角不能越过锚点 ----
        float ax, ay;
        if (mode == TL) { ax = rr; ay = b; }
        else if (mode == TR) { ax = l; ay = b; }
        else if (mode == BL) { ax = rr; ay = t; }
        else { ax = l; ay = t; }

        float nx = (mode == TL || mode == BL) ? l + dx : rr + dx;
        float ny = (mode == TL || mode == TR) ? t + dy : b + dy;
        nx = Math.max(img.left, Math.min(nx, img.right));
        ny = Math.max(img.top, Math.min(ny, img.bottom));
        float leftLimit = (mode == TL || mode == BL) ? Math.min(nx, ax - min) : Math.max(nx, ax + min);
        float topLimit = (mode == TL || mode == TR) ? Math.min(ny, ay - min) : Math.max(ny, ay + min);
        nx = leftLimit;
        ny = topLimit;

        float maxW = Math.max(min, (mode == TL || mode == BL) ? ax - img.left : img.right - ax);
        float maxH = Math.max(min, (mode == TL || mode == TR) ? ay - img.top : img.bottom - ay);
        float w = Math.min(Math.max(Math.abs(nx - ax), min), maxW);
        float h = Math.min(Math.max(Math.abs(ny - ay), min), maxH);
        if (ratio > 0) {
            if (w / h > ratio) w = h * ratio; else h = w / ratio;
            if (w > maxW) { w = maxW; h = w / ratio; }
            if (h > maxH) { h = maxH; w = h * ratio; }
            w = Math.max(min, Math.min(w, maxW));
            h = Math.max(min, Math.min(h, maxH));
        }
        boolean leftSide = (mode == TL || mode == BL);
        boolean topSide = (mode == TL || mode == TR);
        if (leftSide) { l = ax - w; rr = ax; } else { l = ax; rr = ax + w; }
        if (topSide) { t = ay - h; b = ay; } else { t = ay; b = ay + h; }
        crop.set(l, t, rr, b);
    }
}
