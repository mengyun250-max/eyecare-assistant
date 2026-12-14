package com.eyecare.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import com.eyecare.app.usage.UsageEngine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 小时明细底部弹层。
 *
 * <p>点图表某小时后弹出：标题是「13:00–14:00 · 使用 42 分钟」，
 * 下面按用量列这一小时的全部应用（图标 + 名称 + 分钟 + 百分比），
 * 竖屏卡片高度最多 5 行、横屏最多 3 行，超过时在卡片内滑动。该小时没有记录时给一句空态提示。
 * 横屏下卡片收窄居中，不占满屏幕；在卡片顶部标题区向下拖动可以关闭。
 *
 * <p>用 {@link PopupWindow} 实现：全屏透明遮罩 + 贴底圆角卡片，
 * 点遮罩或按返回键都会关闭。调用方负责在后台线程把数据和图标准备好，
 * 这里只做纯 UI 组装，不读系统数据。
 */
final class HourSheet {

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private final Context ctx;
    private final int cardColor;
    private final int titleColor;
    private final int bodyColor;
    private final int faintColor;
    private final int accentColor;
    private final int chipColor;

    private PopupWindow popup;
    private Runnable onDismiss;
    private Drawable fallbackIcon;

    HourSheet(Context c, int card, int title, int body, int faint, int accent, int chip) {
        ctx = c;
        cardColor = card;
        titleColor = title;
        bodyColor = body;
        faintColor = faint;
        accentColor = accent;
        chipColor = chip;
    }

    /** 弹层关闭（点遮罩 / 返回键 / 面板销毁）后的回调。 */
    void setOnDismiss(Runnable r) {
        onDismiss = r;
    }

    boolean isShowing() {
        return popup != null && popup.isShowing();
    }

    /**
     * 展示某一小时的明细。use 为 null 或没有任何应用时按空小时展示；
     * icons 是「包名 -> 图标」，缺图时回退系统默认图标。
     */
    void show(View anchor, int hour, UsageEngine.HourUse use, Map<String, Drawable> icons) {
        if (anchor == null || anchor.getWindowToken() == null) return;
        closeQuietly();

        int h = Math.max(0, Math.min(23, hour));
        long total = use == null ? 0L : Math.max(0L, use.totalMs);

        // ---- 整屏遮罩：点空白关闭 ----
        FrameLayout root = new FrameLayout(ctx);
        View scrim = new View(ctx);
        scrim.setBackgroundColor(0x73000000);
        scrim.setClickable(true);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dismiss(); }
        });
        root.addView(scrim, new FrameLayout.LayoutParams(MP, MP));

        // ---- 贴底圆角卡片 ----
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        boolean gotMetrics = false;
        if (wm != null) {
            try {
                wm.getDefaultDisplay().getRealMetrics(dm);
                gotMetrics = true;
            } catch (Throwable ignored) { }
        }
        if (!gotMetrics) dm = ctx.getResources().getDisplayMetrics();
        boolean landscape = dm.widthPixels > dm.heightPixels;
        int screenW = Math.max(1, dm.widthPixels);
        int screenH = Math.max(1, dm.heightPixels);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(10), dp(20), dp(26));
        card.setClickable(true);   // 卡片空白处吃掉点击，避免穿透到遮罩
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(cardColor);
        float r = dp(24f);
        bg.setCornerRadii(landscape
                ? new float[]{r, r, r, r, r, r, r, r}
                : new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        card.setBackground(bg);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setClickable(true);
        View handle = new View(ctx);
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(chipColor);
        hb.setCornerRadius(dp(2f));
        handle.setBackground(hb);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(36), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = dp(2);
        header.addView(handle, handleLp);

        String range = String.format(Locale.US, "%02d:00–%02d:00", h, (h + 1) % 24);
        TextView title = text(total > 0 ? range + " · 使用 " + minutesText(total) : range,
                15.5f, titleColor, true);
        title.setPadding(0, dp(14), 0, dp(2));
        header.addView(title);
        card.addView(header, new LinearLayout.LayoutParams(MP, WC));

        View.OnTouchListener drag = dragListener(card, scrim);
        header.setOnTouchListener(drag);
        card.setOnTouchListener(drag);

        List<UsageEngine.AppUse> apps = use == null ? null : use.apps;
        // 引擎已按时长降序，这里再排一遍兜底，保证“前 5 行”一定是最多的
        if (apps != null && apps.size() > 1) {
            apps = new ArrayList<UsageEngine.AppUse>(apps);
            Collections.sort(apps, new Comparator<UsageEngine.AppUse>() {
                @Override public int compare(UsageEngine.AppUse a, UsageEngine.AppUse b) {
                    return Long.compare(b.ms, a.ms);
                }
            });
        }
        LinearLayout list = null;
        if (apps != null && !apps.isEmpty()) {
            list = new LinearLayout(ctx);
            list.setOrientation(LinearLayout.VERTICAL);
            for (int i = 0; i < apps.size(); i++) {
                UsageEngine.AppUse a = apps.get(i);
                if (a == null) continue;
                list.addView(appRow(a, total, icons));
            }
        }
        if (list == null || list.getChildCount() == 0) {
            TextView empty = text("该小时没有使用记录", 12.5f, bodyColor, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(28), 0, dp(20));
            card.addView(empty);
        } else {
            RowScroll sc = new RowScroll(ctx, landscape ? 3 : 5);
            sc.addView(list, new FrameLayout.LayoutParams(MP, WC));
            card.addView(sc, new LinearLayout.LayoutParams(MP, WC));
        }

        FrameLayout.LayoutParams cardLp;
        if (landscape) {
            int cardW = Math.min(screenW - dp(40f), dp(480f));
            if (cardW < dp(220f)) cardW = screenW;
            cardLp = new FrameLayout.LayoutParams(cardW, WC,
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            cardLp.bottomMargin = dp(12f);
        } else {
            cardLp = new FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM);
        }
        root.addView(card, cardLp);

        // ---- PopupWindow：focusable 让返回键能直接关闭 ----
        final PopupWindow p = new PopupWindow(root, screenW, screenH, true);
        p.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        p.setOutsideTouchable(false);
        p.setFocusable(true);
        p.setClippingEnabled(false);
        p.setElevation(0f);
        if (Build.VERSION.SDK_INT >= 29) {
            p.setIsClippedToScreen(false);
            p.setIsLaidOutInScreen(true);
        }
        p.setOnDismissListener(new PopupWindow.OnDismissListener() {
            @Override public void onDismiss() {
                if (popup != p) return;
                popup = null;
                if (onDismiss != null) onDismiss.run();
            }
        });
        popup = p;
        try {
            p.showAtLocation(anchor, Gravity.TOP | Gravity.LEFT, 0, 0);
        } catch (Throwable t) {
            popup = null;
            try {
                p.setOnDismissListener(null);
                p.dismiss();
            } catch (Throwable ignored) { }
        }
    }

    /** 供调用方主动关闭（切换日期、面板销毁等）。 */
    void dismiss() {
        PopupWindow p = popup;
        popup = null;
        if (p != null) {
            try {
                p.setOnDismissListener(null);
                p.dismiss();
            } catch (Throwable ignored) { }
        }
        if (onDismiss != null) onDismiss.run();
    }

    /** 关闭旧弹层但不回调，避免替换内容时把新的高亮状态清掉。 */
    private void closeQuietly() {
        PopupWindow p = popup;
        popup = null;
        if (p == null) return;
        try {
            p.setOnDismissListener(null);
            p.dismiss();
        } catch (Throwable ignored) { }
    }

    // ---------- 行 ----------

    private View appRow(UsageEngine.AppUse a, long total, Map<String, Drawable> icons) {
        LinearLayout row = rowShell();

        ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Drawable d = icons == null ? null : icons.get(a.pkg);
        if (d == null) d = fallbackIcon();
        if (d != null) iv.setImageDrawable(d);
        row.addView(iv, new LinearLayout.LayoutParams(dp(30), dp(30)));

        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(0, WC, 1f);
        nameLp.leftMargin = dp(11);
        TextView name = text(labelOf(a), 13.5f, titleColor, false);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(name, nameLp);

        row.addView(valueColumn(minutesText(a.ms), pctText(a.ms, total)));
        return row;
    }

    private LinearLayout rowShell() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(5));
        return row;
    }

    private LinearLayout valueColumn(String minutes, String pct) {
        LinearLayout right = new LinearLayout(ctx);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        TextView m = text(minutes, 12.5f, bodyColor, false);
        m.setGravity(Gravity.END);
        TextView p = text(pct, 10.5f, faintColor, false);
        p.setGravity(Gravity.END);
        right.addView(m);
        right.addView(p);
        return right;
    }

    // ---------- 小工具 ----------

    /** 卡片顶部下拉关闭：拖动超过卡片四分之一高度（至少 56dp）即关闭，否则回弹。 */
    private View.OnTouchListener dragListener(final View card, final View scrim) {
        return new View.OnTouchListener() {
            private float downY;
            private boolean active;

            @Override public boolean onTouch(View v, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downY = e.getRawY();
                    active = true;
                    card.animate().cancel();
                    scrim.animate().cancel();
                    card.setTranslationY(0f);
                    scrim.setAlpha(1f);
                    return true;
                }
                if (!active) return false;
                if (action == MotionEvent.ACTION_MOVE) {
                    float dy = Math.max(0f, e.getRawY() - downY);
                    card.setTranslationY(dy);
                    float h = Math.max(1f, card.getHeight());
                    float alpha = 1f - Math.min(0.55f, dy / h * 0.55f);
                    scrim.setAlpha(Math.max(0.45f, alpha));
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    active = false;
                    float dy = Math.max(0f, e.getRawY() - downY);
                    int threshold = Math.max(dp(56f), Math.round(card.getHeight() * 0.25f));
                    if (action == MotionEvent.ACTION_UP && dy >= threshold) {
                        dismiss();
                        return true;
                    }
                    card.animate().translationY(0f).setDuration(140).start();
                    scrim.animate().alpha(1f).setDuration(140).start();
                    return true;
                }
                return false;
            }
        };
    }

    private TextView text(CharSequence s, float sizeSp, int color, boolean bold) {
        TextView v = new TextView(ctx);
        v.setText(s);
        v.setTextSize(sizeSp);
        v.setTextColor(color);
        if (bold) v.setTypeface(null, Typeface.BOLD);
        return v;
    }

    private int dp(float v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    private static String labelOf(UsageEngine.AppUse a) {
        String s = a == null ? null : a.label;
        if (s == null || s.trim().length() == 0) s = a == null ? null : a.pkg;
        if (s == null || s.length() == 0) s = "未知应用";
        return s;
    }

    private static String minutesText(long ms) {
        if (ms <= 0L) return "0 分钟";
        long min = Math.round(ms / 60000.0);
        if (min <= 0L) return "不到 1 分钟";
        return min + " 分钟";
    }

    private static String pctText(long ms, long total) {
        if (ms <= 0L || total <= 0L) return "0%";
        double p = ms * 100.0 / total;
        if (p > 0 && p < 0.5) return "＜1%";
        return String.format(Locale.US, "%.0f%%", p);
    }

    /** 应用列表容器：最多显示 maxRows 行，超出时在卡片内部滑动，不改变卡片高度。 */
    private static final class RowScroll extends ScrollView {
        private final int maxRows;

        RowScroll(Context c, int maxRows) {
            super(c);
            this.maxRows = maxRows;
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            View child = getChildAt(0);
            if (!(child instanceof ViewGroup)) return;
            ViewGroup group = (ViewGroup) child;
            int rows = group.getChildCount();
            if (rows <= maxRows || rows == 0) return;
            View first = group.getChildAt(0);
            int rowH = first == null ? 0 : first.getMeasuredHeight();
            int cap = rowH * maxRows;
            int content = getMeasuredHeight();
            if (rowH > 0 && content > cap) {
                setMeasuredDimension(getMeasuredWidth(), cap);
            }
        }
    }

    private Drawable fallbackIcon() {
        if (fallbackIcon == null) {
            try {
                fallbackIcon = ctx.getPackageManager().getDefaultActivityIcon();
            } catch (Throwable ignored) { }
        }
        return fallbackIcon;
    }
}
