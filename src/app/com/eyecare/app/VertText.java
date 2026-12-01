package com.eyecare.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.TextView;

/**
 * 竖排文字（标题 / 文案用）。
 *
 * 为什么继承 TextView：排版页和全屏页里对这两个元素调的都是 setText / setTextSize /
 * setTextColor / setTypeface / setShadowLayer 这一套，继承之后调用点一个都不用改，
 * 也不会因为换了控件类型让字体、颜色、缩放、旋转的既有逻辑失配。横排时完全走 super，
 * 画面和以前一模一样，等于零风险。
 *
 * 竖排时自己排自己画：每列自上而下逐字（方块字一列一列排）；列高上限按屏高比例取，
 * 超了就换列；遇到「，。」这类不能落在列首的标点，挤在上一列末尾。列宽等于最宽的那个
 * 字的步进，所以方块字对齐、英文数字也不会重叠。
 * 列序有两种：默认右起左行（中文竖排的读法），可选左起右行 —— 只影响列的摆放位置，
 * 列内容与换列规则完全一样，所以两种方向占的宽度是同一个值，位置不会跑。
 */
class VertText extends TextView {
    /** 竖排时不该出现在列首的标点 */
    private static final String NO_START = "，。、；：！？）」』】》〉〕｝,.;:!?)]}%‰℃…—～·";
    /** 竖排时需要顺时针转 90° 才顺眼的符号（括号/破折号/书名的书名号等） */
    private static final String ROTATE = "（）【】《》〈〉「」『』〔〕｛｝—…～()[]{}";

    private boolean vert;
    /** 列序方向：false 右起左行（第 1 列在最右，默认）/ true 左起右行（第 1 列在最左） */
    private boolean vertLtr;
    private float shadowR, shadowDx, shadowDy;
    private int shadowC;

    private String[] cols = new String[0];
    private int rows;
    private float charW = 1f, lineH = 1f, colGap = 0f;

    VertText(Context c) {
        super(c);
        setIncludeFontPadding(false);
    }

    /** 开关竖排；状态没变时什么都不做（edLook 每拖一下就调一次，不能每次都重排） */
    void setVertical(boolean v) {
        if (vert == v) return;
        vert = v;
        requestLayout();
        invalidate();
    }

    @Override public void setText(CharSequence text, BufferType type) {
        CharSequence old = getText();
        super.setText(text, type);
        if (vert && (old == null || text == null || !old.toString().equals(text.toString()))) {
            requestLayout();
            invalidate();
        }
    }

    boolean isVertical() { return vert; }

    /** 列往哪边生长。横排时无所谓，但记下来，切回竖排立刻生效 */
    void setVertLtr(boolean ltr) {
        if (vertLtr == ltr) return;
        vertLtr = ltr;
        if (vert) {
            requestLayout();
            invalidate();
        }
    }

    boolean isVertLtr() { return vertLtr; }

    /** 竖排也想要文字阴影（TextView.setShadowLayer 只作用于它自己的横排绘制） */
    void setTextShadow(float radius, float dx, float dy, int color) {
        shadowR = radius;
        shadowDx = dx;
        shadowDy = dy;
        shadowC = color;
        if (vert) invalidate();
    }

    private static boolean noStart(char ch) {
        return NO_START.indexOf(ch) >= 0;
    }

    /** 把文字拆成列。列宽/列高都是实测出来的，排版页和全屏页用同一套公式，位置才对得上 */
    private void buildCols() {
        CharSequence cs = getText();
        String s = cs == null ? "" : cs.toString();
        Paint p = getPaint();
        float size = Math.max(1f, getTextSize());
        lineH = size * 1.16f;
        colGap = size * 0.12f;
        // 列宽：取最宽的字的步进，方块字固定 size 的 0.92 倍起（标点会更窄，不能缩列）
        float mx = size * 0.92f;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == ' ') continue;
            mx = Math.max(mx, p.measureText(s, i, i + 1));
        }
        charW = mx;

        int sh = getResources().getDisplayMetrics().heightPixels;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int rowMax = Math.max(1, (int) Math.floor(sh * 0.72f / lineH));
        int colMax = Math.max(1, (int) Math.floor((sw * 0.90f + colGap) / (charW + colGap)));

        java.util.ArrayList<StringBuilder> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\r') continue;
            if (ch == '\n') {                       // 手写换行 = 强制换列
                out.add(cur);
                cur = new StringBuilder();
                continue;
            }
            if (cur.length() >= rowMax) {
                if (noStart(ch)) {                  // 避头点：挤在上一列末尾
                    cur.append(ch);
                    out.add(cur);
                    cur = new StringBuilder();
                    continue;
                }
                out.add(cur);
                cur = new StringBuilder();
            }
            cur.append(ch);
        }
        if (cur.length() > 0) out.add(cur);
        if (out.isEmpty()) out.add(new StringBuilder());

        // 列数到顶就截断，最后一列末尾换成省略号（宁可少写几个字，也不让它横着溢出屏幕）
        if (out.size() > colMax) {
            while (out.size() > colMax) out.remove(out.size() - 1);
            StringBuilder last = out.get(out.size() - 1);
            if (last.length() > 0) last.setCharAt(last.length() - 1, '…');
            else last.append('…');
        }

        cols = new String[out.size()];
        rows = 0;
        for (int i = 0; i < cols.length; i++) {
            cols[i] = out.get(i).toString();
            rows = Math.max(rows, cols[i].length());
        }
        if (rows < 1) rows = 1;
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        if (!vert) {
            super.onMeasure(wSpec, hSpec);
            return;
        }
        buildCols();
        int n = Math.max(1, cols.length);
        int padExtra = Math.round(Math.max(1f, getTextSize()) * 0.16f);
        int wantW = Math.round(n * charW + (n - 1) * colGap + padExtra * 2)
                + getPaddingLeft() + getPaddingRight();
        int wantH = Math.round(rows * lineH + padExtra * 2) + getPaddingTop() + getPaddingBottom();

        // 竖排元素在画布和全屏提醒页里都是靠坐标自由摆放的，buildCols() 已经按整屏宽高
        // （sw*0.90 / sh*0.78）算好了安全的列数与每列字数；这里绝不能再被父容器（如带 padding
        // 或剩余高度受限的 LinearLayout）传下来的 AT_MOST 压小，否则底部的字和左侧的列会被硬生生截掉！
        int wMode = MeasureSpec.getMode(wSpec);
        int hMode = MeasureSpec.getMode(hSpec);
        int mw = (wMode == MeasureSpec.EXACTLY) ? MeasureSpec.getSize(wSpec) : wantW;
        int mh = (hMode == MeasureSpec.EXACTLY) ? MeasureSpec.getSize(hSpec) : wantH;
        setMeasuredDimension(Math.max(1, mw), Math.max(1, mh));
    }

    @Override protected void onDraw(Canvas cv) {
        if (!vert) {
            super.onDraw(cv);
            return;
        }
        Paint p = getPaint();
        // 颜色/字体直接从 TextView 读回来：不依赖 TextView 内部在 onDraw 里补这两步
        p.setColor(getCurrentTextColor());
        p.setTypeface(getTypeface());
        p.setLetterSpacing(0f);
        Paint.Align oldAlign = p.getTextAlign();
        p.setTextAlign(Paint.Align.CENTER);
        if (shadowR > 0f) p.setShadowLayer(shadowR, shadowDx, shadowDy, shadowC);

        // 基线：让每个字在它那一格（lineH 高）里垂直居中
        float base0 = (lineH - (p.descent() - p.ascent())) / 2f - p.ascent();
        int n = cols.length;
        for (int ci = 0; ci < n; ci++) {
            String col = cols[ci];
            // 列序：右起左行时第 1 列在最右（传统竖排读法），左起右行时第 1 列在最左。
            // 只换位置、不换内容，所以两种方向下整块的宽高完全一致，元素位置不用重摆。
            float padExtra = Math.round(Math.max(1f, getTextSize()) * 0.16f);
            int pos = vertLtr ? ci : (n - 1 - ci);
            float x = getPaddingLeft() + padExtra + pos * (charW + colGap) + charW / 2f;
            for (int ri = 0; ri < col.length(); ri++) {
                char ch = col.charAt(ri);
                if (ch == ' ') continue;
                float y = getPaddingTop() + padExtra + ri * lineH + base0;
                if (ROTATE.indexOf(ch) >= 0) {
                    cv.save();
                    cv.rotate(90f, x, y + (p.ascent() + p.descent()) / 2f);
                    cv.drawText(String.valueOf(ch), x, y, p);
                    cv.restore();
                } else {
                    cv.drawText(String.valueOf(ch), x, y, p);
                }
            }
        }
        p.setTextAlign(oldAlign);
        p.clearShadowLayer();
    }
}
