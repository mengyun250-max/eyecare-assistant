package com.eyecare.app;

import android.content.Context;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;

/**
 * 屏幕尺寸 / 安全区适配的统一入口。
 * 目标：小屏不挤、大屏不散、平板居中、横竖屏都不压系统栏。
 * 所有数值都从当前窗口的 DisplayMetrics 现算，不缓存，转屏/分屏/折叠展开都自动跟着变。
 */
final class Ui {

    private Ui() { }

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static int wPx(Context c) { return c.getResources().getDisplayMetrics().widthPixels; }

    static int hPx(Context c) { return c.getResources().getDisplayMetrics().heightPixels; }

    static int wDp(Context c) {
        return Math.round(wPx(c) / c.getResources().getDisplayMetrics().density);
    }

    static int hDp(Context c) {
        return Math.round(hPx(c) / c.getResources().getDisplayMetrics().density);
    }

    /** 排版缩放范围：0.4x ~ 3.6x（原 2.2x 在大屏/竖排海报字下偏小） */
    static final float SCALE_MIN = 0.35f, SCALE_MAX = 3.6f;

    /**
     * 标题与文案的基准字号（sp），随屏幕短边自适应：
     * 手机（360dp）保持 18sp / 14sp；平板（≥600dp）按短边温和放大到最高 26sp / 20sp，
     * 这样在 3.6x 满格时，手机可达 ~65sp / 50sp，平板可达 ~94sp / 72sp，且两者上限差距收敛。
     */
    static float baseTitleSp(Context c) {
        int sw = Math.min(wDp(c), hDp(c));
        return sw >= 600 ? Math.min(26f, sw * 0.036f) : 18f;
    }

    static float baseMsgSp(Context c) {
        int sw = Math.min(wDp(c), hDp(c));
        return sw >= 600 ? Math.min(20f, sw * 0.028f) : 14f;
    }

    /** 平板 / 展开态判据：最短边 ≥ 600dp（对齐 Android 的 sw600dp 分界） */
    static boolean tablet(Context c) {
        return Math.min(wDp(c), hDp(c)) >= 600;
    }

    /**
     * 设置页内容列的左右留白。
     * 手机（窄屏）固定 16dp，和原来完全一致；
     * 屏幕宽过 640dp 后内容列不再拉宽，多出来的宽度转成左右留白，避免一行文字横跨全屏。
     */
    static int gutter(Context c) {
        return Math.max(dp(c, 16), (wPx(c) - dp(c, 640)) / 2);
    }

    /** 弹窗宽度：屏宽的比例与 dp 上限取小（手机上比例生效，平板/横屏不会糊满整屏） */
    static int dialogW(Context c, float frac, float maxDp) {
        return Math.min((int) (wPx(c) * frac), dp(c, maxDp));
    }

    static int dialogH(Context c, float frac, float maxDp) {
        return Math.min((int) (hPx(c) * frac), dp(c, maxDp));
    }

    /** 系统栏 + 刘海的安全区，单位 px，返回 {left, top, right, bottom}；取不到时全 0 */
    static int[] bars(View v) {
        int[] r = new int[4];
        try {
            WindowInsets wi = v.getRootWindowInsets();
            if (wi != null) bars(wi, r);
        } catch (Throwable ignored) { }
        return r;
    }

    static void bars(WindowInsets wi, int[] out) {
        if (wi == null || out == null || out.length < 4) return;
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = Api30.bars(wi);
                out[0] = i.left; out[1] = i.top; out[2] = i.right; out[3] = i.bottom;
            } else {
                out[0] = wi.getSystemWindowInsetLeft();
                out[1] = wi.getSystemWindowInsetTop();
                out[2] = wi.getSystemWindowInsetRight();
                out[3] = wi.getSystemWindowInsetBottom();
            }
        } catch (Throwable ignored) { }
    }

    /** 顶部状态栏/刘海高度（px），悬浮窗是铺满全屏的，要自己让开 */
    static int topInset(Context c) {
        int h = 0;
        try {
            int id = c.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) h = c.getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    int t = Api30.bars(wm.getCurrentWindowMetrics().getWindowInsets()).top;
                    if (t > h) h = t;
                }
            }
        } catch (Throwable ignored) { }
        return h;
    }

    /** API 30+ 的 WindowMetrics / Insets 只在真机上存在，单独成类避免老系统做类验证时炸掉 */
    private static final class Api30 {
        static android.graphics.Insets bars(WindowInsets wi) {
            return wi.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
        }
    }
}
