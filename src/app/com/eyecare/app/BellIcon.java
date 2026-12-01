package com.eyecare.app;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * 17dp 铃铛图标：给「提醒页」用，和「免打扰」的月亮区分开。
 * 直接画 Path，不依赖 base APK 里没有的 drawable 资源。
 */
final class BellIcon extends Drawable {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path body = new Path();
    private final Path clapper = new Path();

    BellIcon(int color) {
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);

        // 24x24 视图坐标，绘制时按实际 bounds 等比缩放
        body.moveTo(12f, 3.2f);
        body.cubicTo(10.9f, 3.2f, 10f, 4.1f, 10f, 5.2f);
        body.lineTo(10f, 6.1f);
        body.cubicTo(7.2f, 7f, 5.2f, 9.6f, 5.2f, 12.6f);
        body.lineTo(5.2f, 15.1f);
        body.lineTo(3.9f, 16.7f);
        body.cubicTo(3.6f, 17.1f, 3.9f, 17.7f, 4.4f, 17.7f);
        body.lineTo(19.6f, 17.7f);
        body.cubicTo(20.1f, 17.7f, 20.4f, 17.1f, 20.1f, 16.7f);
        body.lineTo(18.8f, 15.1f);
        body.lineTo(18.8f, 12.6f);
        body.cubicTo(18.8f, 9.6f, 16.8f, 7f, 14f, 6.1f);
        body.lineTo(14f, 5.2f);
        body.cubicTo(14f, 4.1f, 13.1f, 3.2f, 12f, 3.2f);
        body.close();

        clapper.addCircle(12f, 19.7f, 1.55f, Path.Direction.CW);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        float scale = Math.min(b.width(), b.height()) / 24f;
        int save = canvas.save();
        canvas.translate(b.exactCenterX() - 12f * scale, b.exactCenterY() - 12f * scale);
        canvas.scale(scale, scale);
        canvas.drawPath(body, paint);
        canvas.drawPath(clapper, paint);
        canvas.restoreToCount(save);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter cf) {
        paint.setColorFilter(cf);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
