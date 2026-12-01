package com.eyecare.app;

import android.widget.FrameLayout;
import android.graphics.drawable.GradientDrawable;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 全屏悬浮提醒页：不切应用、不抢焦点、双击任意位置提前结束 */
class OverlayFull {
    private static final String TAG = "eyecare-overlay";
    private static OverlayFull inst;


    private Context ctx;
    private WindowManager wm;
    private View root;
    private TextView numView;
    private View spacerTop;
    /** 上一次算出的文字位置/暗晕（有图时才有，纯色底为 null） */
    private PosterFit.Hint fitHint;
    private int bandWpx = 0;      // 图片清晰带宽度；0 表示铺满整屏
    private Config cfgRef;        // 重建（转屏）时要用
    private java.io.File lastBg;  // 本次用的背景图，重建时复用，避免顺序/随机模式换图
    private boolean rebuilding;
    /** 倒计时代次：换窗/收尾时自增，旧链上排队的那一拍回来直接作废 */
    private int tickGen;
    // ---- 转屏就地重排要用到的构建期信息（不拆窗，所以这些必须留着）----
    private String bgName = "";          // 本次用的背景图文件名（"" = 无图纯色底）
    private String fitMode = BgRender.COVER;
    private int padH, bgColor;           // 左右内边距 / 纯色底色
    private boolean bgDark, bgIsDarkBg, hasImg;
    private int inkTitle, inkBody;       // 标题/正文的基准色（取色兜底要用）
    private int bgGen;                   // 后台换背景的代次（与倒计时代次无关）
    private android.graphics.drawable.Drawable curBg;   // 当前方向的背景层
    private boolean curBgLand;
    private android.graphics.drawable.Drawable offBg;   // 另一方向预合成的背景层
    private boolean offBgLand;
    private View barFill;
    private VertText titleV;       // 标题（可独立拖动/缩放/旋转，可竖排）
    private VertText msgV;         // 说明文字（同上）
    private LinearLayout barWrap;  // 进度条外层：跟随文案块一起移动
    private final Handler h = new Handler(Looper.getMainLooper());
    private Runnable ticker;
    private boolean tickStarted;          // 是否已经在“首次可见”后启动倒计时
    private long hiddenSince;             // 不可见开始时间；0 表示当前可见
    private Overlay.Callback cb;
    private boolean early;
    private int total;
    private int left;

    static synchronized OverlayFull get() {
        if (inst == null) inst = new OverlayFull();
        return inst;
    }

    boolean isShowing() { return root != null; }

    private static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 按用户选的填充方式把原图合成成屏幕尺寸的背景 */
    private static android.graphics.Bitmap loadBg(Context c) {
        try {
            Config cfg = Config.load(c, null);
            String use = cfg.breakBg == null ? "" : cfg.breakBg;
            if (!"img".equals(use)) return null;   // 选了「默认背景」就不该用图
            java.io.File f = BgStore.pick(c, cfg);
            if (f == null || !f.exists()) return null;
            // 每张图有自己的填充方式（没设过就回落全局）
            return BgRender.compose(c, f, Config.fitOf(c, f.getName()));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 上深 → 中浅 → 下深的三段渐变，专门用来保证文字压在任何图上都能看清 */
    private static class ShadeDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint p = new android.graphics.Paint();
        private final int top, mid, bottom;

        ShadeDrawable(int top, int mid, int bottom) {
            this.top = top;
            this.mid = mid;
            this.bottom = bottom;
        }

        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            p.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.bottom,
                    new int[]{top, mid, mid, bottom},
                    new float[]{0f, 0.33f, 0.67f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            c.drawRect(b, p);
        }

        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** 取图片某个区域的平均亮度（0~1），网格采样，避免整图 getPixel 太慢 */
    private static float regionLuma(android.graphics.Bitmap b, int x, int y, int w, int h) {
        if (b == null || w <= 0 || h <= 0) return 0.5f;
        x = Math.max(0, Math.min(x, b.getWidth() - 1));
        y = Math.max(0, Math.min(y, b.getHeight() - 1));
        int x2 = Math.min(b.getWidth(), x + w);
        int y2 = Math.min(b.getHeight(), y + h);
        int stepX = Math.max(1, (x2 - x) / 40);
        int stepY = Math.max(1, (y2 - y) / 40);
        long sum = 0;
        int n = 0;
        for (int yy = y; yy < y2; yy += stepY) {
            for (int xx = x; xx < x2; xx += stepX) {
                int v = b.getPixel(xx, yy);
                sum += (299 * ((v >> 16) & 0xFF) + 587 * ((v >> 8) & 0xFF) + 114 * (v & 0xFF)) / 1000;
                n++;
            }
        }
        return n == 0 ? 0.5f : (sum / (float) n) / 255f;
    }

    private static boolean dark(Context c) {
        int mode = c.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    boolean show(Context c, Config cfg, Overlay.Callback callback) {
        return show(c, cfg, callback, -1, -1, -1);
    }

    boolean show(Context c, Config cfg, Overlay.Callback callback, int startLeft) {
        return show(c, cfg, callback, startLeft, -1, -1);
    }

    /**
     * @param startLeft 剩余秒数（转屏换窗时用，-1 表示从整段开始）
     * @param forceW    / @param forceH 目标像素尺寸（-1 = 用进程配置）。
     *                  换窗时必须传视窗实测尺寸：提醒页是服务弹的全屏窗，此时可能没有前台
     *                  Activity，进程的 DisplayMetrics 会停在上一次的方向上，照它合成背景
     *                  会得到一张比例不对的图（再被 FILL 拉满，就是"背景变形/位置漂"）。
     */
    boolean show(Context c, Config cfg, Overlay.Callback callback,
                 int startLeft, int forceW, int forceH) {
        if (root != null) { Log.w(TAG, "already showing"); return false; }
        this.ctx = c.getApplicationContext();
        this.cb = callback;
        this.total = Math.max(5, cfg.breakSec);
        this.left = startLeft > 0 ? Math.min(startLeft, total) : total;
        this.tickStarted = false;
        this.hiddenSince = 0L;
        this.cfgRef = cfg;
        this.early = false;
        final int tw = forceW > 0 ? forceW : swOf(ctx);
        final int th = forceH > 0 ? forceH : shOf(ctx);
        // 排版按方向取：横屏读 LH./TH. 那一套，没有就回落竖屏层
        final boolean land = isLandscape(ctx);

        boolean dk = dark(ctx);
        String bgMode = cfg.breakBg == null ? "" : cfg.breakBg;
        if ("dark".equals(bgMode)) dk = true;
        java.io.File bgFile = null;
        String bgFileName = "";
        String fitMode = BgRender.COVER;
        if ("img".equals(bgMode)) {
            // 图片背景统一用浅色字（导入时已按屏幕比例裁好，这里直接铺满不会变形）
            dk = true;
            // 只 pick 一次：顺序/随机模式下 pick 会推进游标，调两次会跳成两张图
            bgFile = (lastBg != null) ? lastBg : BgStore.pick(ctx, cfg);
            lastBg = bgFile;
            if (bgFile != null && bgFile.exists()) {
                bgFileName = bgFile.getName();
                fitMode = Config.fitOf(ctx, bgFileName, land);   // 填充方式也分方向
                // 排版按「这张图 → 模板 → 出厂默认」逐属性重读进这份只读视图
                Config.readLayout(ctx, bgFileName, cfg, land);
            } else {
                bgFile = null;
            }
        } else {
            // 纯色底有自己的排版层（__solid__），同样逐属性解析
            Config.readLayout(ctx, Config.SOLID, cfg, land);
        }
        int bg = Color.parseColor(dk ? "#121218" : "#FDFBFF");
        // 下面这些是"构建期事实"，转屏就地重排时要原样复用，所以存成字段
        this.bgName = bgFileName;
        this.fitMode = fitMode;
        this.padH = dp(ctx, 12);
        this.bgDark = dk;
        this.bgColor = bg;
        this.bgIsDarkBg = luma(bg) < 0.5f;
        this.inkTitle = Color.parseColor(dk ? "#E6E1E9" : "#1B1B21");
        this.inkBody = Color.parseColor(dk ? "#C7C5D0" : "#44474E");
        final int titleC = inkTitle;
        final int bodyC = inkBody;
        int accent = systemAccent(ctx, Color.parseColor(dk ? "#CFBCFF" : "#6750A4"));
        int accentSoft = withAlpha(accent, 0x2E);
        int track = accentSoft;
        int footC = Color.parseColor(dk ? "#8F8C99" : "#8A8A94");

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        // 背景层：和转屏时用的是同一个 buildBg()（同一套公式），换方向才不会"换一张脸"
        this.fitHint = null;
        android.graphics.drawable.Drawable bgLayer =
                buildBg(bgFile, fitMode, tw, th, cfg.layNumX, cfg.layNumY);
        this.hasImg = bgLayer != null;
        this.curBg = bgLayer;
        this.curBgLand = land;
        this.offBg = null;
        if (bgLayer != null) col.setBackground(bgLayer);
        else col.setBackgroundColor(bg);
        // 图片「清晰带」的几何：只有「适应/居中」才有明确边界；「填充/拉伸」铺满整屏
        int[] band = imageBand(ctx, bgFileName, fitMode, tw, th);
        this.bandWpx = band == null ? 0 : band[1];
        // ===== 壁纸式极简布局：一个很淡的大数字 + 底部一条细进度线，其余全部去掉 =====
        final boolean hasImg = this.hasImg;
        int sh0 = th;
        int padH = this.padH;
        col.setPadding(padH, 0, padH, (int) (sh0 * 0.08f));
        // 标题/文案/数字是通过 setTranslationX/Y 自由摆放到全屏任意位置的（包括贴边），
        // 必须关掉 clipToPadding / clipChildren，否则一旦移进 32dp 左右内边距或 8% 底边距就会被硬生生裁掉一截！
        col.setClipToPadding(false);
        col.setClipChildren(false);
        col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        // 底部内容列：最宽 520dp；有清晰带时不超过带子（+8dp），
        // 保证整块文案压在同一种底色上，不会一半压图一半压模糊底导致读不清
        int colMax = tw - 2 * padH;
        int colW = Math.min(colMax, dp(ctx, 520));
        if (bandWpx > 0 && bandWpx + dp(ctx, 8) < colW) {
            colW = Math.max(Math.min(colMax, dp(ctx, 240)), bandWpx + dp(ctx, 8));
        }

        // 顶部占位：让数字中心落在屏高 30%（高度等布局完成后按实测字高回填）
        final View spacerTop = new View(ctx);
        this.spacerTop = spacerTop;
        col.addView(spacerTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0));

        // 数字：全屏页唯一的主信息
        numView = new TextView(ctx);
        numView.setText(String.valueOf(left));
        // 字号随屏幕高度走：竖屏大屏仍是 132sp，横屏/小屏自动收，避免整屏被一个数字吃掉
        // 锁屏式排版：数字不要占满一屏。占了半屏的数字在真实照片背景上一定会压到主体
        // （Samsung One UI 9 的"自适应时钟"就是为这个把数字挪开人物），所以收小一档、
        // 用窄体 sans-serif-condensed 控宽度，绝不靠 setScaleX 拉伸（拉伸＝重采样＝发虚）。
        float userScale = Math.max(0.35f, Math.min(Ui.SCALE_MAX, cfg.layNumScale));
        // 基准按屏幕「长边」算：竖屏时就是屏高（与以前完全一致），横屏时也取同一个数，
        // 于是默认数字大小横竖屏完全一样 —— 不再出现"横屏数字小一半"。
        int longDp = Math.max(Ui.wDp(ctx), Ui.hDp(ctx));
        float digitSp = Math.min(hasImg ? 108f : 88f, longDp * (hasImg ? 0.14f : 0.12f))
                * userScale;
        numView.setTextSize(Math.max(16f, digitSp));

        numView.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 0)));
        numView.setLetterSpacing(-0.015f);
        numView.setGravity(Gravity.CENTER);
        numView.setTextColor(titleC);
        numView.setIncludeFontPadding(false);
        // 显示数字开关关掉时整块都不要：GONE 之后 spacerTop 保持 0，
        // 底部的文案仍然贴着底边，不会留下一片专属于数字的空白
        numView.setVisibility(cfg.fullDigit ? View.VISIBLE : View.GONE);
        col.addView(numView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 中间吃掉剩余空间，把文案与进度条压到底部
        View spacerMid = new View(ctx);
        col.addView(spacerMid, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 标题与文案是两个独立元素：各自的位置、字号倍率、旋转角都来自排版配置
        float capScale = Math.max(0.35f, Math.min(Ui.SCALE_MAX, cfg.layCapScale));
        titleV = new VertText(ctx);
        titleV.setVertical(Config.vertOf(cfg, 1));
        titleV.setVertLtr(Config.vertLtrOf(cfg, 1));
        titleV.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 1)));
        titleV.setText(cfg.title);
        titleV.setTextSize(Ui.baseTitleSp(ctx) * Math.max(Ui.SCALE_MIN, Math.min(Ui.SCALE_MAX, Config.scaleOf(cfg, 1))));
        titleV.setGravity(Gravity.CENTER);
        titleV.setTextColor(titleC);
        titleV.setIncludeFontPadding(false);
        titleV.setMaxWidth(tw - dp(ctx, 24));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        col.addView(titleV, tlp);

        msgV = new VertText(ctx);
        msgV.setVertical(Config.vertOf(cfg, 2));
        msgV.setVertLtr(Config.vertLtrOf(cfg, 2));
        msgV.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 2)));
        msgV.setText(cfg.message);
        msgV.setTextSize(Ui.baseMsgSp(ctx) * Math.max(Ui.SCALE_MIN, Math.min(Ui.SCALE_MAX, Config.scaleOf(cfg, 2))));
        msgV.setGravity(Gravity.CENTER);
        msgV.setTextColor(bodyC);
        msgV.setIncludeFontPadding(false);
        msgV.setLineSpacing(dp(ctx, 3), 1f);
        msgV.setMaxWidth(tw - dp(ctx, 24));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        col.addView(msgV, mlp);
        titleV.setVisibility(cfg.fullTitle && cfg.layTitleShown ? View.VISIBLE : View.GONE);
        msgV.setVisibility(cfg.fullCaption && cfg.layMsgShown ? View.VISIBLE : View.GONE);

        // 进度条：白色细线（壁纸/锁屏上的通用做法）。原来跟系统强调色，
        // 橙黄压在暗色照片上像一条脏线。有图时纯白、纯色底时用前景色。
        // 进度条和「双击关闭」提示都去掉了：小字在放大文案时会和正文叠在一起，
        // 进度条也会压到文案。双击关闭的手势照旧可用，只是不再写出来。
        barFill = null;
        barWrap = null;

        // 双击手势（onTap 吃掉单击，避免误触）
        final GestureDetector gd = new GestureDetector(ctx,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(MotionEvent e) { return true; }

                    @Override public boolean onSingleTapUp(MotionEvent e) { return true; }

                    @Override public boolean onDoubleTap(MotionEvent e) {
                        if (cfg.forceRest) return true;
                        finishInternal(true);
                        return true;
                    }
                });
        col.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent event) {
                gd.onTouchEvent(event);
                return true;
            }
        });
        col.setClickable(true);

        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                          | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);
        }

        try {
            wm.addView(col, lp);
            root = col;
        } catch (Throwable t) {
            Log.e(TAG, "addView failed", t);
            root = null;
            if (cb != null) cb.onFinish(false, 0);
            return true;      // 回调已经走过，收尾不归调用方管
        }

        // 转屏 / 分屏 / 折叠展开：窗口尺寸一变就**就地重排**，绝不拆窗。
        // 悬浮窗拆掉就是真的没有 surface，底下正在播的视频会直接露出来 —— 那才是"闪"。
        // 这里只换内容：同帧重摆元素/换预合成好的另一方向背景，窗口本身一直活着。
        final int[] built = {0, 0};
        col.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                int w = r - l, h = b - t;
                if (w <= 0 || h <= 0) return;
                if (built[0] == 0) { built[0] = w; built[1] = h; return; }  // 首帧只记录
                if (w == built[0] && h == built[1]) return;
                built[0] = w; built[1] = h;
                refit();        // 同一帧：换排版那套坐标 + 换预合成背景 + 重摆元素
                prebuild();     // 后台把"再转回去"要用的另一方向备好（不阻塞这一帧）
            }
        });

        // 首帧把内容摆好、上色；之后转屏由 refit() 重新调用同一套（applyInk/placeBlocks）
        // 布局落定后定位：先按基准位摆放，压到图片就整体上移（受状态栏/屏幕边界约束），
        // 位置稳定后再按各处亮度上色。
        // 必须挂 OnGlobalLayout：改字高/占位高度会再触发一次 layout，只有布局真正跑完，
        // numView.getHeight() 才是新值（用 post 会在这一帧的 traversal 之前就回来，量到旧值）。
        col.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            int guard;

            @Override public void onGlobalLayout() {
                if (root != col) { drop(); return; }
                if (fitDigit() && ++guard < 8) return;   // 还有变化：等下一次布局再量
                drop();
                placeBlocks();
                applyInk(cfg);
            }

            /** 定位取色都完成后就摘掉监听，后续倒计时不再触发 */
            void drop() {
                try { col.getViewTreeObserver().removeOnGlobalLayoutListener(this); }
                catch (Throwable ignored) { }
            }
        });

        // 倒计时：带上代次，换窗之后旧链上还排着的那一拍回来会被直接丢掉，
        // 所以不需要 h.removeCallbacksAndMessages(null) 那种"一刀切"（它会把看门狗也清掉）
        final int gen = ++tickGen;
        ticker = new Runnable() {
            @Override public void run() {
                if (gen != tickGen) return;      // 已被新一轮换窗取代
                if (root == null) return;
                if (!root.isShown()) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (hiddenSince == 0L) hiddenSince = now;
                    if (now - hiddenSince >= 2500L) {
                        Log.w(TAG, "overlay stayed hidden; abort break");
                        finishInternal(true);
                        return;
                    }
                    h.postDelayed(this, 200);
                    return;
                }
                hiddenSince = 0L;
                left--;
                if (left <= 0) {
                    finishInternal(false);
                    return;
                }
                if (numView != null) numView.setText(String.valueOf(left));
                updateBar(accent, track);
                h.postDelayed(this, 1000);
            }
        };
        startTickerWhenVisible(gen, col);
        // 首帧之后把另一方向的背景合成好：真正转屏时才能同帧换掉、不出现拉伸变形
        col.post(new Runnable() {
            @Override public void run() { prebuild(); }
        });
        return true;
    }

    /**
     * 把三个元素按排版配置摆好：位置用布局坐标反算 translation，
     * 缩放/旋转直接设在元素上（三个元素互不影响）。
     */
    private void placeBlocks() {
        if (root == null) return;
        Config cfg = cfgRef;
        if (cfg == null) return;
        int W = root.getWidth(), H = root.getHeight();
        if (W <= 0 || H <= 0) return;
        // 位置只有一个来源：配置比例 × 屏幕尺寸。
        // 横竖屏、填充方式、字号都不参与换算 —— 排版界面里把元素放在哪个比例，
        // 转屏后仍落在同一个比例位置（像素不同，比例相同）。
        // 大小由 setTextSize 完成（矢量排版不发虚），这里只摆位置和角度。
        applyPlace(titleV, cfg.layTitleX, cfg.layTitleY, 1f, cfg.layTitleRot);
        applyPlace(msgV, cfg.layMsgX, cfg.layMsgY, 1f, cfg.layMsgRot);
        applyPlace(numView, cfg.layNumX, cfg.layNumY, 1f, cfg.layNumRot);
    }

    private void applyPlace(View v, float x, float y, float scale, float rot) {
        if (v == null) return;
        int W = root.getWidth(), H = root.getHeight();
        if (W <= 0 || H <= 0) return;
        float sc = Math.max(0.35f, Math.min(Ui.SCALE_MAX, scale));
        v.setScaleX(sc);
        v.setScaleY(sc);
        v.setRotation(rot);
        int cx = v.getLeft() + v.getWidth() / 2;   // 不含 translation 的布局中心
        int cy = v.getTop() + v.getHeight() / 2;
        v.setTranslationX(x * W - cx);
        v.setTranslationY(y * H - cy);
    }

    /**
     * 屏幕是否横着。用「显示旋转」判断，而不是进程配置里的 DisplayMetrics：
     * 提醒页是前台服务弹的全屏窗口，此时应用可能没有前台 Activity，
     * 进程的资源配置会停在上一次 Activity 的方向上 —— 那样在横屏视频里
     * 会错读竖屏那套排版（横屏排好的位置看着就像"没保存上"）。
     */
    private static boolean isLandscape(Context c) {
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            c.getSystemService(Context.DISPLAY_SERVICE);
            android.view.Display d =
                    dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d != null) {
                int r = d.getRotation();
                return r == android.view.Surface.ROTATION_90
                        || r == android.view.Surface.ROTATION_270;
            }
        } catch (Throwable ignored) { }
        return swOf(c) > shOf(c);
    }

    private static int swOf(Context c) {
        return c.getResources().getDisplayMetrics().widthPixels;
    }

    private static int shOf(Context c) {
        return c.getResources().getDisplayMetrics().heightPixels;
    }

    /**
     * 按目标尺寸合成一套背景层（图画 + 局部暗晕 + 压暗渐变），供首次构建、转屏换向、
     * 以及"另一方向"的预合成共用。**必须只有这一处**，否则两个方向会长出两张不同的脸。
     * 纯计算，不碰窗口也不碰子视图，可以在工作线程里跑。
     */
    private android.graphics.drawable.Drawable buildBg(java.io.File f, String fit,
                                                       int tw, int th,
                                                       float glowX, float glowY) {
        if (f == null || !f.exists() || tw <= 0 || th <= 0 || ctx == null) return null;
        try {
            android.graphics.Bitmap backdrop = BgRender.compose(ctx, f, fit, tw, th);
            if (backdrop == null) backdrop = BgRender.source(ctx, f.getName());
            if (backdrop == null) return null;
            java.util.List<android.graphics.drawable.Drawable> layers = new java.util.ArrayList<>();
            // 只有「适应」「居中」会露出画布外的空白：模糊底垫底 + 清晰图做羽化边缘，两者自然融合
            boolean needBlur = BgRender.FIT.equals(fit) || BgRender.CENTER.equals(fit);
            if (needBlur) {
                android.graphics.Bitmap blur = BgRender.blurred(backdrop);
                if (blur != null) {
                    android.graphics.drawable.BitmapDrawable bb =
                            new android.graphics.drawable.BitmapDrawable(ctx.getResources(), blur);
                    bb.setGravity(Gravity.FILL);
                    layers.add(bb);
                }
                android.graphics.Bitmap src = BgRender.source(ctx, f.getName());
                android.graphics.Bitmap feathered = (src == null) ? null
                        : BgRender.feathered(src, tw, th, BgRender.CENTER.equals(fit));
                if (feathered != null) {
                    android.graphics.drawable.BitmapDrawable lb =
                            new android.graphics.drawable.BitmapDrawable(ctx.getResources(), feathered);
                    lb.setGravity(Gravity.FILL);
                    layers.add(lb);
                }
            } else {
                android.graphics.drawable.BitmapDrawable bd =
                        new android.graphics.drawable.BitmapDrawable(ctx.getResources(), backdrop);
                bd.setGravity(Gravity.FILL);
                layers.add(bd);
            }
            // 局部暗晕：位置完全由用户排版决定，不自动挪
            layers.add(new PosterFit.Glow(glowX, glowY, 0.30f));
            // 三段暗角：中段交回局部暗晕（整幅中间压暗会把画面闷掉），只留很轻的一层
            layers.add(new ShadeDrawable(0x66000000, 0x16000000, 0xB0000000));
            return new android.graphics.drawable.LayerDrawable(
                    layers.toArray(new android.graphics.drawable.Drawable[0]));
        } catch (Throwable t) {
            Log.w(TAG, "buildBg failed", t);
            return null;
        }
    }

    /**
     * 尺寸变了（转屏 / 分屏 / 折叠展开）：**在同一扇窗里**把内容换过来。
     * 窗口不拆、不重建，所以任何一帧都有内容盖住屏幕，底下永远不会露出来。
     * 分两段：这一刻同帧完成的（坐标/字号/padding/取色/摆位），和随后异步换掉的背景层。
     */
    private void refit() {
        if (root == null || ctx == null || cfgRef == null) return;
        final int vw = root.getWidth(), vh = root.getHeight();
        if (vw <= 0 || vh <= 0) return;
        final boolean land = isLandscape(ctx);
        // 1. 目标方向那一套排版（横屏读 LH./TH.，没有就回落竖屏层）
        if (bgName != null && !bgName.isEmpty()) Config.readLayout(ctx, bgName, cfgRef, land);
        else Config.readLayout(ctx, Config.SOLID, cfgRef, land);
        // 填充方式同样是分方向存的（fit_ / fitL_）。建窗时那份是当时方向的，
        // 转屏后必须重取，否则合成出来的图是"另一套填充方式"，还连带把模糊底的判断也带错。
        if (bgName != null && !bgName.isEmpty()) {
            fitMode = Config.fitOf(ctx, bgName, land);
        }
        // 2. 同帧几何：内边距、最大宽度、进度条、取色、元素位置
        root.setPadding(padH, 0, padH, (int) (vh * 0.08f));
        if (titleV != null) titleV.setMaxWidth(vw - dp(ctx, 24));
        if (msgV != null) msgV.setMaxWidth(vw - dp(ctx, 24));
        applyLook(cfgRef);          // 字号/字体/竖排/文字：两个方向可以完全不同
        applyInk(cfgRef);
        placeBlocks();
        // 字号变化会让 LinearLayout 再排一次，下一帧补摆一次（幂等、只在同一扇窗里）
        root.post(new Runnable() {
            @Override public void run() { if (root != null) placeBlocks(); }
        });
        // 3. 背景层：能同帧换就同帧换（预合成过的那一份），否则异步合成后替换
        if (offBg != null && offBgLand == land) {
            root.setBackground(offBg);
            android.graphics.drawable.Drawable t = curBg;
            curBg = offBg;
            offBg = t;
            boolean tl = curBgLand;
            curBgLand = offBgLand;
            offBgLand = tl;
            return;
        }
        final java.io.File f = lastBg;
        if (f == null || !f.exists()) return;
        final String fit = fitMode;
        final Config cfg = cfgRef;
        final int gen = ++bgGen;
        new Thread(new Runnable() {
            @Override public void run() {
                final android.graphics.drawable.Drawable d =
                        buildBg(f, fit, vw, vh, cfg.layNumX, cfg.layNumY);
                if (d == null) return;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (gen != bgGen || root == null || cfgRef != cfg) return;
                        root.setBackground(d);
                        curBg = d;
                        curBgLand = land;
                        prebuild();
                    }
                });
            }
        }, "eyecare-bg").start();
    }

    /**
     * 把"另一个方向"的背景提前合成好，转屏时才能同帧换掉、不出现拉伸变形。
     * 纯计算，放在工作线程；结果只写 offBg（带方向标记，方向对不上就自然丢弃）。
     */
    private void prebuild() {
        final java.io.File f = lastBg;
        if (f == null || !f.exists() || root == null || ctx == null || cfgRef == null) return;
        final int vw = root.getWidth(), vh = root.getHeight();
        if (vw <= 0 || vh <= 0) return;
        final boolean targetLand = !isLandscape(ctx);
        if (offBg != null && offBgLand == targetLand) return;
        final Config cfg = cfgRef;
        // 这里合成的是"另一个方向"的背景，填充方式必须取那一方向的，不能用当前这份
        final String fit = Config.fitOf(ctx, bgName, targetLand);
        // 目标方向那套的数字位置：两套可以不同，暗晕要跟着它走
        final String layer = (bgName == null || bgName.isEmpty()) ? Config.SOLID : bgName;
        final float gx = Layout.f(ctx, layer, Layout.NUM_X, targetLand);
        final float gy = Layout.f(ctx, layer, Layout.NUM_Y, targetLand);
        new Thread(new Runnable() {
            @Override public void run() {
                final android.graphics.drawable.Drawable d = buildBg(f, fit, vh, vw, gx, gy);
                if (d == null) return;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (root == null || cfgRef != cfg) return;
                        offBg = d;
                        offBgLand = targetLand;
                    }
                });
            }
        }, "eyecare-bg-pre").start();
    }

    /**
     * 按当前配置重新套用三个元素的字号 / 字体 / 竖排方向 / 文字。
     * 横竖两套排版是彼此独立的，转屏后这些都可能不同，只摆位置是不够的。
     */
    private void applyLook(Config cfg) {
        if (cfg == null || ctx == null) return;
        int longDp = Math.max(Ui.wDp(ctx), Ui.hDp(ctx));
        float userScale = Math.max(0.35f, Math.min(Ui.SCALE_MAX, cfg.layNumScale));
        float digitSp = Math.min(hasImg ? 108f : 88f, longDp * (hasImg ? 0.14f : 0.12f))
                * userScale;
        if (numView != null) {
            numView.setTextSize(Math.max(16f, digitSp));
            numView.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 0)));
            numView.setVisibility(cfg.fullDigit ? View.VISIBLE : View.GONE);
        }
        if (titleV != null) {
            titleV.setVertical(Config.vertOf(cfg, 1));
            titleV.setVertLtr(Config.vertLtrOf(cfg, 1));
            titleV.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 1)));
            CharSequence old = titleV.getText();
            if (cfg.title != null && (old == null || !cfg.title.contentEquals(old))) {
                titleV.setText(cfg.title);
            }
            titleV.setTextSize(Ui.baseTitleSp(ctx)
                    * Math.max(Ui.SCALE_MIN, Math.min(Ui.SCALE_MAX, Config.scaleOf(cfg, 1))));
            titleV.setVisibility(cfg.fullTitle && cfg.layTitleShown ? View.VISIBLE : View.GONE);
        }
        if (msgV != null) {
            msgV.setVertical(Config.vertOf(cfg, 2));
            msgV.setVertLtr(Config.vertLtrOf(cfg, 2));
            msgV.setTypeface(Fonts.get(ctx, Config.fontOf(cfg, 2)));
            CharSequence old = msgV.getText();
            if (cfg.message != null && (old == null || !cfg.message.contentEquals(old))) {
                msgV.setText(cfg.message);
            }
            msgV.setTextSize(Ui.baseMsgSp(ctx)
                    * Math.max(Ui.SCALE_MIN, Math.min(Ui.SCALE_MAX, Config.scaleOf(cfg, 2))));
            msgV.setVisibility(cfg.fullCaption && cfg.layMsgShown ? View.VISIBLE : View.GONE);
        }
    }

    /** 按当前配置给三个元素上色（首次绘制和转屏重排共用同一套规则） */
    private void applyInk(Config cfg) {
        if (cfg == null || ctx == null) return;
        if (!hasImg) {
            // 无图纯色底：不玩极淡，保证看得清
            int cN = Config.colorOf(cfg, 0), cT = Config.colorOf(cfg, 1),
                    cM = Config.colorOf(cfg, 2);
            // 默认背景是纯色（浅 #FDFBFF / 深 #121218）。排版里存下来的颜色是配着
            // 某张照片调的，白字放在浅色底上就是白上白 —— 实测这里存的就是 #EDEDF2。
            // 所以与底色太接近的颜色一律回落到主题前景色，剩下的交给透明度滑块。
            cN = readable(cN, inkTitle, bgIsDarkBg);
            cT = readable(cT, inkTitle, bgIsDarkBg);
            cM = readable(cM, inkBody, bgIsDarkBg);
            if (numView != null) numView.setTextColor(withAlpha(cN, alphaOf(cfg, 0)));
            if (titleV != null) titleV.setTextColor(withAlpha(cT, alphaOf(cfg, 1)));
            if (msgV != null) msgV.setTextColor(withAlpha(cM, alphaOf(cfg, 2)));
            return;
        }
        // 壁纸引擎的经验：不要按局部亮度把字翻成黑色（半张亮图上黑字最丑），
        // 统一用亮字 + 够用的暗角，再靠透明度滑块让用户自己调轻重。
        if (numView != null) {
            int nInk = Config.colorOf(cfg, 0) != 0 ? Config.colorOf(cfg, 0) : 0xFFFCFCFF;
            numView.setTextColor(withAlpha(nInk, alphaOf(cfg, 0)));
            numView.setShadowLayer(dp(ctx, 12), 0f, dp(ctx, 2), 0x59000000);
        }
        // 标题与文案各自独立开关
        if (cfg.fullTitle && titleV != null) {
            int tInk = Config.colorOf(cfg, 1) != 0 ? Config.colorOf(cfg, 1) : 0xFFFFFFFF;
            titleV.setTextColor(withAlpha(tInk, alphaOf(cfg, 1)));
            titleV.setShadowLayer(dp(ctx, 8), 0f, dp(ctx, 2), 0x66000000);
            titleV.setTextShadow(dp(ctx, 8), 0f, dp(ctx, 2), 0x66000000);
        }
        if (cfg.fullCaption && msgV != null) {
            int mInk = Config.colorOf(cfg, 2) != 0 ? Config.colorOf(cfg, 2) : 0xFFEDEDF2;
            msgV.setTextColor(withAlpha(mInk, alphaOf(cfg, 2)));
            msgV.setShadowLayer(dp(ctx, 8), 0f, dp(ctx, 2), 0x66000000);
            msgV.setTextShadow(dp(ctx, 8), 0f, dp(ctx, 2), 0x66000000);
        }
    }

    /**
     * 数字占位：只做两件事 —— 隐藏数字时把顶部占位归零、等字高量出来再放行。
     * 位置一律交给 placeBlocks（配置比例 × 屏高），这里不再算坐标：
     * 以前这里也写一遍 top / translationX 并做「避开图片清晰带 / 夹状态栏」，
     * 两套定位互相覆盖，转屏、切换填充方式、重建时就漂。
     * @return true 表示还需要等下一次布局再量
     */
    private boolean fitDigit() {
        if (root == null || numView == null || spacerTop == null) return false;
        if (cfgRef != null && !cfgRef.fullDigit) {
            // 不显示数字：占位归零，避免残留上一次算出的高度
            ViewGroup.LayoutParams zlp = spacerTop.getLayoutParams();
            if (zlp != null && zlp.height != 0) {
                zlp.height = 0;
                spacerTop.setLayoutParams(zlp);
                return true;
            }
            return false;
        }
        if (numView.getHeight() <= 1) {          // 还没量出字高：触发一次布局再回来
            numView.requestLayout();
            return true;
        }
        return false;
    }

    /**
     * 图片「清晰带」的几何，返回 {上沿 y, 宽度}（像素）。与 {@link BgRender#feathered} 同一套算法：
     * 只有「适应/居中」才会把图摆在屏幕中间露出模糊底，才有明确边界；
     * 「填充/拉伸」铺满整屏，返回 null 表示没有边界。
     */
    private static int[] imageBand(Context c, String name, String fit, int sw, int sh) {
        if (name == null || name.isEmpty()) return null;
        boolean fitM = BgRender.FIT.equals(fit), ctr = BgRender.CENTER.equals(fit);
        if (!fitM && !ctr) return null;
        try {
            java.io.File f = new java.io.File(BgStore.dir(c), name);
            if (!f.exists()) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            float w = o.outWidth, h = o.outHeight;
            if (w <= 0 || h <= 0) return null;
            float s;
            if (ctr) {
                s = (w > sw || h > sh) ? Math.min(sw / w, sh / h) : 1f;
            } else {
                s = Math.min(sw / w, sh / h);
            }
            int dh = Math.round(h * s);
            int dw = Math.round(w * s);
            return new int[]{Math.max(0, (sh - dh) / 2), Math.max(1, dw)};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 取系统强调色（跟随系统主题），取不到时用兜底色。 */
    private static int systemAccent(android.content.Context c, int fallback) {
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            if (c.getTheme().resolveAttribute(android.R.attr.colorAccent, tv, true)) {
                int col = tv.data;
                if (Color.alpha(col) > 0x20) return col;
            }
        } catch (Throwable ignored) { }
        return fallback;
    }

    /** 保留 RGB，替换 alpha */
    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    /** 相对亮度（0~1） */
    private static float luma(int color) {
        return (0.2126f * Color.red(color) + 0.7152f * Color.green(color)
                + 0.0722f * Color.blue(color)) / 255f;
    }

    /**
     * 纯色底上的取色兜底：颜色与底色太接近（浅底上的浅字、深底上的深字）就用主题前景色。
     * 阈值取 0.55 / 0.40 这两档：能救回白上白、黑上黑，正常选中性色不受影响。
     */
    static int readable(int color, int fallback, boolean darkBg) {
        if (color == 0) return fallback;
        float l = luma(color);
        if (darkBg ? l < 0.40f : l > 0.55f) return fallback;
        return color;
    }

    /** 配置里的透明度百分比（20~100）→ 0..255 的 alpha */
    private static int alphaOf(Config cfg, int kind) {
        int p = (cfg == null) ? 82 : Config.alphaPct(cfg, kind);
        if (p < 20) p = 20;
        if (p > 100) p = 100;
        return Math.round(255f * p / 100f);
    }

    private void updateBar(int accent, int track) {
        if (barFill == null) return;
        barFill.setScaleX(left / (float) Math.max(1, total));
    }

    /** 提前结束（双击） */
    void updateText(String title, String message) {
        if (titleV != null && title != null && !title.isEmpty()) titleV.setText(title);
        if (msgV != null && message != null && !message.isEmpty()) msgV.setText(message);
    }

    void dismissEarly() { finishInternal(true); }

    /** 等浮层真正可见后再开始倒计时；不可见超过 2.5 秒则结束本轮，不留后台空转。 */
    private void startTickerWhenVisible(final int gen, final View col) {
        final long start = android.os.SystemClock.uptimeMillis();
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (gen != tickGen || root == null || root != col) return;
                if (col.isShown()) {
                    if (tickStarted) return;
                    tickStarted = true;
                    hiddenSince = 0L;
                    if (numView != null) numView.setText(String.valueOf(left));
                    h.postDelayed(ticker, 1000);
                    return;
                }
                if (android.os.SystemClock.uptimeMillis() - start >= 2500L) {
                    Log.w(TAG, "overlay never became visible; abort break");
                    finishInternal(true);
                    return;
                }
                h.postDelayed(this, 50L);
            }
        }, 50L);
    }

    private void finishInternal(boolean isEarly) {
        if (root == null) { Log.w(TAG, "finish ignored (not showing)"); return; }
        tickGen++;                        // 让排队中的那一拍倒计时作废
        bgGen++;                          // 让还在合成的背景作废，别再往已拆的窗口上贴
        h.removeCallbacksAndMessages(null);
        ticker = null;
        early = isEarly;
        try { wm.removeView(root); } catch (Throwable ignored) { }
        root = null;
        numView = null;
        spacerTop = null;
        bandWpx = 0;
        cfgRef = null;
        lastBg = null;
        rebuilding = false;
        barFill = null;
        curBg = null;                 // 别再攥着整屏位图
        offBg = null;
        bgName = "";
        hasImg = false;
        Overlay.Callback c = cb;
        cb = null;
        // 实际休息秒数（重建/转屏后 left 仍然连续，所以这个数跨重建也准）
        int used = Math.max(0, total - left);
        if (c != null) c.onFinish(isEarly, used);
    }
}