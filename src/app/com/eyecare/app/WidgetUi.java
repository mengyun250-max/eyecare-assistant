package com.eyecare.app;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.widget.RemoteViews;

/** 小组件公共绘制与度量工具，只依赖本包已有能力。 */
final class WidgetUi {
    private WidgetUi() {
    }

    static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    static float measureDp(Context context, String text, float sp, boolean bold) {
        if (text == null || text.length() == 0 || sp <= 0f) return 0f;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (bold) paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(100f);
        float w = paint.measureText(text);
        float dm = context.getResources().getDisplayMetrics().density;
        float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        return w * sp * scaledDensity / (100f * dm);
    }

    static float fitTextSp(Context context, String text, float desiredSp,
                           float maxWidthDp, float minSp, boolean bold) {
        if (text == null || text.length() == 0 || maxWidthDp <= 0f) return desiredSp;
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (bold) paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextSize(100f);
        float w = paint.measureText(text);
        if (w <= 0f) return desiredSp;
        float dm = context.getResources().getDisplayMetrics().density;
        float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
        float usable = Math.max(0f, maxWidthDp - 2f);
        float maxSp = usable * dm * 100f / (w * scaledDensity);
        return Math.max(minSp, Math.min(desiredSp, maxSp));
    }

    static void setRootPadding(Context context, RemoteViews views,
                               float hPadDp, float vPadDp) {
        float density = context.getResources().getDisplayMetrics().density;
        int h = Math.round(hPadDp * density);
        int v = Math.round(vPadDp * density);
        views.setViewPadding(R.id.widget_root, h, v, h, v);
    }

    static void setPadding(Context context, RemoteViews views, int viewId,
                           float hPadDp, float vPadDp) {
        float density = context.getResources().getDisplayMetrics().density;
        int h = Math.round(hPadDp * density);
        int v = Math.round(vPadDp * density);
        views.setViewPadding(viewId, h, v, h, v);
    }

    static PendingIntent openMain(Context context, int requestCode) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static final class Palette {
        int title;
        int body;
        int accent;
        int warn;
        int onAccent;

        static Palette of(Context context) {
            Palette p = new Palette();
            boolean dark = (context.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            if (dark) {
                p.title = 0xFFE6E1E9;
                p.body = 0xFFB9B6C3;
                p.accent = 0xFFAEC6FF;
                p.warn = 0xFFE2B866;
                p.onAccent = 0xFF15161B;
            } else {
                p.title = 0xFF15161B;
                p.body = 0xFF4A4B54;
                p.accent = 0xFF3C5A96;
                p.warn = 0xFF8A5A00;
                p.onAccent = 0xFFFFFFFF;
            }
            return p;
        }
    }
}
