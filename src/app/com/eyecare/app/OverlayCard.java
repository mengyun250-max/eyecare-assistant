package com.eyecare.app;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

/**
 * Floating-card break reminder.
 * Dim scrim + centered rounded card. The user's background image only fills the
 * card header, so the body text always sits on a plain surface and stays readable.
 * Double-tap anywhere dismisses early. There is intentionally no close button.
 *
 * 布局两套参数共用同一套视图（只改 LayoutParams，不重建视图，故不会闪）：
 *   竖屏 = 上图下文，头图高度按「屏上真实剩余高度 − 正文高度」收敛，卡片永不出屏；
 *   横屏 = 左图右文，卡片给固定宽高，天然贴合 16:9。
 */
public class OverlayCard {

    private static final String TAG = "eyecare-overlay";
    private static final int DEFAULT_SEC = 20;
    private static final int DEFAULT_ACCENT = 0xFF2F7D57;

    private static OverlayCard inst;

    private Context ctx;
    private WindowManager wm;
    private View root;
    private TextView numView;
    private View barFill;
    private ImageView headerImage;
    private GradientDrawable fillBg;
    private Overlay.Callback cb;
    private Runnable ticker;
    private int total;
    private int left;
    private boolean early;
    private boolean finishing;

    // 布局相关（横竖屏共用，只换参数）
    private FrameLayout frame;
    private LinearLayout card;
    private FrameLayout header;
    private LinearLayout body;
    private FrameLayout.LayoutParams cardLp;
    private LinearLayout.LayoutParams headLp;
    private LinearLayout.LayoutParams bodyLp;
    private TextView msgView;
    private TextView titleView;
    private FrameLayout barView;
    private LinearLayout.LayoutParams barLp;
    private TextView hintView;
    private int imgW0, imgH0;  // 原图尺寸：横屏靠它把图片列宽按比例反推出来
    private int idealH;        // 按原图比例算出的理想头高，0 = 无图
    private int headBaseH;     // 无图时头图的默认高度
    private boolean land;
    private int lastW, lastH;
    private File bgPick;
    private boolean forceRest;

    private final Handler h = new Handler(Looper.getMainLooper());

    static synchronized OverlayCard get() {
        if (inst == null) inst = new OverlayCard();
        return inst;
    }

    boolean isShowing() {
        return root != null;
    }

    void updateText(String title, String message) {
        if (titleView != null && title != null && !title.isEmpty()) titleView.setText(title);
        if (msgView != null && message != null && !message.isEmpty()) msgView.setText(message);
    }

    void dismissEarly() {
        finishInternal(true);
    }

    /** @return 见 Overlay.show：false 表示被「已经在显示」拒绝，不会有回调 */
    boolean show(Context c, Config cfg, Overlay.Callback callback) {
        if (root != null) return false;
        ctx = c.getApplicationContext();
        cb = callback;
        wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        total = cfg.breakSec > 0 ? cfg.breakSec : DEFAULT_SEC;
        left = total;
        early = false;
        finishing = false;
        forceRest = cfg.forceRest;

        // 背景图只取一次：BgStore.pick 在「顺序/随机」模式下会推进游标，
        // 这里取一次留到异步解码用，避免同一次提醒里跳成两张不同的图。
        String bgUse = cfg.breakBg == null ? "" : cfg.breakBg;
        File bgFile = null;
        if ("img".equals(bgUse)) {
            bgFile = BgStore.pick(ctx, cfg);
            if (bgFile != null && !bgFile.exists()) bgFile = null;
        }
        bgPick = bgFile;

        // 服务里 DisplayMetrics 可能还是转屏前的值，尺寸一律问 Display.getRealSize()
        int[] sz = screenSize(ctx);
        land = sz[0] > sz[1];
        lastW = 0;
        lastH = 0;

        final boolean dark = dark(ctx);

        frame = new FrameLayout(ctx);
        frame.setBackgroundColor(0x99000000);
        final GestureDetector gd = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (cfg.forceRest) return true;
                dismissEarly();
                return true;
            }
        });
        frame.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                gd.onTouchEvent(e);
                return true;
            }
        });
        root = frame;

        buildCard(cfg);

        // 布局尺寸变化（转屏 / 分屏 / 挖孔变动）→ 按新方向重排。
        // 竖屏分支会顺带按真实可用高度重算头图，保证卡片永远不出屏。
        frame.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                int w = r - l;
                int h = b - t;
                if (w <= 0 || h <= 0) return;
                land = w > h * 1.1f;
                if (w == lastW && h == lastH) return;
                lastW = w;
                lastH = h;
                fitCard();
            }
        });

        // ---- add window
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            lp.setFitInsetsTypes(0);   // 不吃 insets，遮罩才铺满状态栏/导航栏区域
        }
        try {
            wm.addView(root, lp);
        } catch (Exception e) {
            Log.w(TAG, "addView failed", e);
            Overlay.Callback c2 = cb;
            reset();
            if (c2 != null) c2.onFinish(false, 0);
            return true;      // 回调已经走过，收尾不归调用方管
        }

        // 建好后用真实窗口尺寸再收敛一次（首帧前只有屏幕尺寸可用）
        frame.post(new Runnable() {
            @Override public void run() { fitCard(); }
        });

        // ---- enter animation
        frame.setAlpha(0f);
        card.setTranslationY(dp(ctx, 12));
        card.setScaleX(0.96f);
        card.setScaleY(0.96f);
        frame.animate().alpha(1f).setDuration(MainActivity.D_BASE)
                .setInterpolator(MainActivity.STANDARD).start();
        card.animate().translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(MainActivity.D_BASE).setInterpolator(MainActivity.STANDARD).start();

        // ---- countdown
        updateBar(left, total);
        ticker = new Runnable() {
            @Override public void run() {
                if (root == null || finishing) return;
                left--;
                if (left <= 0) {
                    finishInternal(false);
                    return;
                }
                if (numView != null) numView.setText(String.valueOf(left));
                updateBar(left, total);
                h.postDelayed(this, 1000);
            }
        };
        h.postDelayed(ticker, 1000);

        loadBgAsync(bgPick, dark);
        return true;
    }

    // ======================================================================
    // 卡片构建与横竖屏适配
    // ======================================================================

    /** 建一次视图。之后只有 LayoutParams 变，不再重建。 */
    private void buildCard(Config cfg) {
        final boolean dark = dark(ctx);
        final int surface = dark ? 0xFF1E2421 : 0xFFFFFFFF;
        final int titleC = dark ? 0xFFEAF1EC : 0xFF1F2A24;
        final int textC = dark ? 0xFFA9B5AE : 0xFF5A645E;
        final int hintC = dark ? 0xFF8A958F : 0xFF7A847E;
        final int track = dark ? 0xFF39423D : 0xFFDFE5E1;
        final int accent = dark ? 0xFF5FBF8F : DEFAULT_ACCENT;
        final int radius = dp(ctx, 20);
        final int onImg = 0xFFFFFFFF;

        int[] sz = screenSize(ctx);
        int maxCardW = land ? dp(ctx, 680) : dp(ctx, 420);
        int cardW = Math.min(sz[0] - dp(ctx, 40), maxCardW);

        // 头图理想高度：按原图比例 × 实际卡片宽度（竖屏用它；横屏头图是整列铺满，不用它）
        idealH = 0;
        headBaseH = dp(ctx, 132);
        int headH = headBaseH;
        if (bgPick != null) {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(bgPick.getAbsolutePath(), probe);
            if (probe.outWidth > 0 && probe.outHeight > 0) {
                imgW0 = probe.outWidth;
                imgH0 = probe.outHeight;
                idealH = (int) ((long) cardW * probe.outHeight / probe.outWidth);
                // 首帧先给一个保守高度（屏高 55% 上限），布局完成后 fitCard() 再按真实剩余高度收敛
                int firstMax = Math.min(dp(ctx, 620), (int) (sz[1] * 0.55f));
                headH = Math.max(dp(ctx, 88), Math.min(firstMax, idealH));
                Log.i(TAG, "card pic=" + probe.outWidth + "x" + probe.outHeight
                        + " land=" + land + " cardW=" + cardW
                        + " ideal=" + idealH + " first=" + headH);
            }
        }

        card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(surface);
        cardBg.setCornerRadius(radius);
        card.setBackground(cardBg);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        card.setClipToOutline(true);
        cardLp = new FrameLayout.LayoutParams(cardW,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        frame.addView(card, cardLp);

        // ---- header: 纯图片（不叠任何文字、不压遮罩），信息全部放正文侧
        GradientDrawable fallback = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{0xFF3F8F6B, 0xFF2B6B50});
        header = new FrameLayout(ctx);
        headLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, headH);
        card.addView(header, headLp);

        headerImage = new ImageView(ctx);
        // 有背景图时底色用卡片色：万一「适应/居中」在列里留了缝，也是卡片底色，不露绿块；
        // 没有背景图时才用绿色渐变当封面。
        if (bgPick == null) headerImage.setBackground(fallback);
        else headerImage.setBackgroundColor(surface);
        header.addView(headerImage, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        applyFit();

        // ---- body: title, message, progress bar, hint
        body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(ctx, 18), dp(ctx, 16), dp(ctx, 18), dp(ctx, 16));
        bodyLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        card.addView(body, bodyLp);

        String titleText = notEmpty(cfg.title) ? cfg.title : "让眼睛休息一下";
        String msgText = notEmpty(cfg.message) ? cfg.message
                : "放下手机，眺望远处，让眼睛和肩颈都放松一下。休息片刻，我们再继续。";

        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleView = tv(titleText, 20, titleC);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleRow.addView(titleView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 倒计时放在标题行右端（原来压在图片上）：数字吃标题让出的宽度
        LinearLayout numRow = new LinearLayout(ctx);
        numRow.setOrientation(LinearLayout.HORIZONTAL);
        numRow.setGravity(Gravity.BOTTOM);
        numView = tv(String.valueOf(left), 22, titleC);
        numView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        numView.setFontFeatureSettings("tnum");
        numView.setIncludeFontPadding(false);
        TextView unit = tv("秒", 11, textC);
        LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        unitLp.leftMargin = dp(ctx, 2);
        unitLp.bottomMargin = dp(ctx, 3);
        numRow.addView(numView);
        numRow.addView(unit, unitLp);
        LinearLayout.LayoutParams numRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        numRowLp.leftMargin = dp(ctx, 12);
        titleRow.addView(numRow, numRowLp);
        body.addView(titleRow);

        msgView = tv(msgText, 14, textC);
        msgView.setLineSpacing(dp(ctx, 4), 1f);
        msgView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        msgView.setMaxLines(land ? 4 : 6);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        msgLp.topMargin = dp(ctx, 8);
        body.addView(msgView, msgLp);

        // 进度条 + 提示同一行：进度条吃满剩余宽度，右侧跟一行小字「双击关闭」
        LinearLayout rowBar = new LinearLayout(ctx);
        rowBar.setOrientation(LinearLayout.HORIZONTAL);
        rowBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(ctx, 18);
        body.addView(rowBar, rowLp);

        barView = new FrameLayout(ctx);
        GradientDrawable trackBg = new GradientDrawable();
        trackBg.setColor(track);
        trackBg.setCornerRadius(dp(ctx, 2));
        barView.setBackground(trackBg);
        barLp = new LinearLayout.LayoutParams(0, dp(ctx, 4), 1f);
        rowBar.addView(barView, barLp);

        barFill = new View(ctx);
        fillBg = new GradientDrawable();
        fillBg.setColor(accent);
        fillBg.setCornerRadius(dp(ctx, 2));
        barFill.setBackground(fillBg);
        barFill.setPivotX(0f);
        barView.addView(barFill, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        hintView = tv("双击关闭", 11.5f, hintC);
        if (forceRest) hintView.setVisibility(View.GONE);
        hintView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hintView.setMaxLines(1);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hintLp.leftMargin = dp(ctx, 12);
        rowBar.addView(hintView, hintLp);

        // 首帧前先按当前方向摆一次，首帧后 fitCard() 用真实窗口尺寸再收敛
        fitCard();
    }

    /** 背景填充方式按当前方向读（横屏有自己的 fitL_xxx） */
    private void applyFit() {
        if (headerImage == null) return;
        String name = bgPick == null ? "" : bgPick.getName();
        String fit = Config.fitOf(ctx, name, land);
        ImageView.ScaleType st = ImageView.ScaleType.CENTER_CROP;
        if (BgRender.FIT.equals(fit)) st = ImageView.ScaleType.FIT_CENTER;
        else if (BgRender.STRETCH.equals(fit)) st = ImageView.ScaleType.FIT_XY;
        else if (BgRender.CENTER.equals(fit)) st = ImageView.ScaleType.CENTER;
        headerImage.setScaleType(st);
    }

    private void fitCard() {
        if (card == null || body == null || msgView == null || hintView == null) return;
        applyFit();
        if (land) applyLandscape();
        else applyPortrait();
    }

    /**
     * 横屏：左图右文。卡片给固定宽高，头图整列铺满，正文居中。
     * 高度一律卡在「真实可用高度」内，不再依赖 WRAP_CONTENT 自由生长。
     */
    private void applyLandscape() {
        int[] sz = screenSize(ctx);
        int fw = frame != null && frame.getWidth() > 0 ? frame.getWidth() : sz[0];
        int fh = frame != null && frame.getHeight() > 0 ? frame.getHeight() : sz[1];
        int[] bars = barInsets();
        int availW = fw - dp(ctx, 40);
        int availH = fh - bars[0] - bars[1] - dp(ctx, 12) * 2;

        // 标题与文案间距（横屏略大）
        LinearLayout.LayoutParams mp = (LinearLayout.LayoutParams) msgView.getLayoutParams();
        if (mp.topMargin != dp(ctx, 12)) {
            mp.topMargin = dp(ctx, 12);
            msgView.setLayoutParams(mp);
        }
        body.setPadding(dp(ctx, 22), dp(ctx, 20), dp(ctx, 22), dp(ctx, 20));
        if (numView != null) numView.setTextSize(26);

        hintView.setVisibility(forceRest ? View.GONE : View.VISIBLE);   // 先恢复，测量才准

        // ① 卡片高度由正文实测高度倒推（不再写死，正文多高卡片多高）
        int textW = Math.min(dp(ctx, 380), Math.max(dp(ctx, 220), availW - dp(ctx, 110)));
        msgView.setMaxLines(20);          // 先放开，量出自然高度
        landTextStyle(1f);
        measureBody(textW);
        int needH = body.getMeasuredHeight();
        // 卡片高度同时受「图片至少占卡宽 30%」约束：
        //   imgW >= 0.30*(imgW+textW) 且 imgW = cardH*r  →  cardH >= 0.43*textW/r
        // 竖图（r≈0.56）会被抬到 ~290dp，图片不再是一条细缝；横图/方图不受影响。
        double r = (imgW0 > 0 && imgH0 > 0) ? (double) imgW0 / (double) imgH0 : 0.72;
        int ratioH = (int) Math.round(0.43 * textW / r);
        int capH = availH;      // 上限只跟屏幕可用高度走，不再设 dp 死值
        int cardH = Math.min(Math.max(dp(ctx, 230), Math.max(needH, ratioH)), capH);

        // 字号随卡高放大：竖图卡片会被撑到 360dp，正文不放大就会上下大片空
        float k = Math.min(1.15f, Math.max(1f, cardH / (float) dp(ctx, 280)));
        if (k > 1f) {
            landTextStyle(k);
            measureBody(textW);
            int needH2 = body.getMeasuredHeight();
            if (needH2 > cardH) {
                if (needH2 <= capH) {
                    cardH = needH2;                 // 卡片跟着长，不裁字
                } else {
                    k = Math.max(1f, k * capH / (float) needH2);
                    landTextStyle(k);
                    measureBody(textW);
                    cardH = capH;
                }
            }
        }

        // 正文超出卡片上限时压行数（极端长文案才会走到）
        int othersH = Math.max(dp(ctx, 60), body.getMeasuredHeight() - msgView.getMeasuredHeight());
        int lineH = Math.max(dp(ctx, 16), msgView.getLineHeight() + dp(ctx, 6));
        int lines = Math.max(2, Math.min(20, (cardH - othersH) / Math.max(1, lineH)));
        msgView.setMaxLines(lines);

        // ② 图片列宽度由卡片高度 × 原图宽高比反推 —— 比例一致时 cover 不裁、fit 不留边
        int imgW;
        if (imgW0 > 0 && imgH0 > 0) {
            imgW = Math.round((float) cardH * imgW0 / imgH0);
        } else {
            imgW = Math.round(cardH * 0.72f);          // 无图：渐变块按竖版比例
        }
        // 上限只保证正文列有位置，不再按「可用宽一半」硬砍：
        // 砍窄会让列比例 ≠ 原图比例，「适应」就会上下透出底色（16:9 宽图正好卡在边界上）
        imgW = Math.max(dp(ctx, 110), Math.min(imgW, availW - dp(ctx, 240)));

        // ③ 卡片宽 = 图片列 + 正文列；超宽时先让正文列缩（图片比例优先，保持完整显示）
        int cardW = imgW + textW;
        if (cardW > availW) {
            int over = cardW - availW;
            int cutText = Math.min(over, Math.max(0, textW - dp(ctx, 240)));
            textW -= cutText;
            over -= cutText;
            if (over > 0) imgW = Math.max(dp(ctx, 110), imgW - over);
            cardW = imgW + textW;
        }

        card.setOrientation(LinearLayout.HORIZONTAL);
        cardLp.width = cardW;
        cardLp.height = cardH;
        card.setLayoutParams(cardLp);

        headLp.width = imgW;
        headLp.height = LinearLayout.LayoutParams.MATCH_PARENT;
        header.setLayoutParams(headLp);

        bodyLp.width = 0;
        bodyLp.height = LinearLayout.LayoutParams.MATCH_PARENT;
        bodyLp.weight = 1f;
        body.setLayoutParams(bodyLp);
        body.setGravity(Gravity.CENTER_VERTICAL);

        Log.i(TAG, "card land " + cardW + "x" + cardH + " imgW=" + imgW + " need=" + needH
                + " textW=" + textW + " lines=" + lines + " avail=" + availW + "x" + availH);
    }

    /**
     * 竖屏：上图下文。头图高度 = 理想比例高度，但绝不超过「可用高度 − 正文高度」；
     * 空间不够时先摘提示行，再压正文行数，保证整卡片落在屏幕内。
     */
    private void applyPortrait() {
        int[] sz = screenSize(ctx);
        int fw = frame != null && frame.getWidth() > 0 ? frame.getWidth() : sz[0];
        int fh = frame != null && frame.getHeight() > 0 ? frame.getHeight() : sz[1];
        int[] bars = barInsets();
        int availH = fh - bars[0] - bars[1] - dp(ctx, 24) * 2;
        int cardW = Math.min(fw - dp(ctx, 40), dp(ctx, 420));

        card.setOrientation(LinearLayout.VERTICAL);
        cardLp.width = cardW;
        cardLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
        card.setLayoutParams(cardLp);

        headLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
        header.setLayoutParams(headLp);

        bodyLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
        bodyLp.height = LinearLayout.LayoutParams.WRAP_CONTENT;
        bodyLp.weight = 0f;
        body.setLayoutParams(bodyLp);
        body.setGravity(Gravity.TOP);

        hintView.setVisibility(forceRest ? View.GONE : View.VISIBLE);
        // 横屏按卡高放大过字号/行距/进度条/内边距，切回竖屏全部还原
        landTextStyle(1f);
        body.setPadding(dp(ctx, 18), dp(ctx, 16), dp(ctx, 18), dp(ctx, 16));
        if (numView != null) numView.setTextSize(22);
        LinearLayout.LayoutParams mpl = (LinearLayout.LayoutParams) msgView.getLayoutParams();
        if (mpl.topMargin != dp(ctx, 8)) {
            mpl.topMargin = dp(ctx, 8);
            msgView.setLayoutParams(mpl);
        }

        int bodyH = body.getMeasuredHeight();
        int msgH = msgView.getMeasuredHeight();
        if (bodyH <= 0) {
            // 还没量过（首帧前）：只给保守头高，首帧后 fitCard() 会重算
            int want0 = idealH > 0 ? idealH : headBaseH;
            setHead(Math.max(dp(ctx, 88), Math.min(want0, availH / 2)));
            return;
        }
        // 提示已并入进度条那一行，藏它也省不出高度，所以只按正文行数收敛
        int others = Math.max(dp(ctx, 56), bodyH - msgH);
        int roomForMsg = availH - dp(ctx, 88) - others;
        int lineH = Math.max(dp(ctx, 16), msgView.getLineHeight() + dp(ctx, 4));
        int lines = Math.max(2, Math.min(20, roomForMsg / Math.max(1, lineH)));
        msgView.setMaxLines(lines);
        int usedMsg = Math.min(msgH, lines * lineH);
        int want = idealH > 0 ? idealH : headBaseH;
        int cap = availH - others - usedMsg;
        setHead(Math.max(dp(ctx, 72), Math.min(want, Math.max(dp(ctx, 72), cap))));
        Log.i(TAG, "card port " + cardW + " head=" + headLp.height + " bodyH=" + bodyH
                + " others=" + others + " lines=" + lines + " availH=" + availH);
    }

    /** 正文样式随卡高缩放：k=1 是竖屏基准（标题 20 / 文案 14 / 行距 4dp / 进度条 4dp） */
    private void landTextStyle(float k) {
        if (k < 1f) k = 1f;
        if (titleView != null) titleView.setTextSize(20f * k);
        if (msgView != null) {
            msgView.setTextSize(14f * k);
            msgView.setLineSpacing(dp(ctx, 4f + 10f * (k - 1f)), 1f);
        }
        if (barView != null && barLp != null) {
            barLp.height = Math.round(dp(ctx, 4f + 4f * (k - 1f)));
            barView.setLayoutParams(barLp);
        }
    }

    private void measureBody(int w) {
        body.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    }

    private void setHead(int h) {
        if (header == null || headLp == null) return;
        if (headLp.height != h) {
            headLp.height = h;
            header.setLayoutParams(headLp);
        }
    }

    /** 系统栏占位（遮罩是全屏窗，内容要自己躲开状态栏/导航栏/挖孔） */
    private int[] barInsets() {
        int[] r = new int[2];
        try {
            if (Build.VERSION.SDK_INT >= 30 && frame != null) {
                android.view.WindowInsets wi = frame.getRootWindowInsets();
                if (wi != null) {
                    android.graphics.Insets in = wi.getInsets(
                            android.view.WindowInsets.Type.systemBars()
                                    | android.view.WindowInsets.Type.displayCutout());
                    r[0] = in.top;
                    r[1] = in.bottom;
                }
            }
        } catch (Throwable ignored) { }
        return r;
    }

    /** 当前方向下的真实屏幕尺寸（服务里 DisplayMetrics 会过期，以 Display 为准） */
    private static int[] screenSize(Context c) {
        int[] r = new int[2];
        try {
            android.hardware.display.DisplayManager dm =
                    (android.hardware.display.DisplayManager)
                            c.getSystemService(Context.DISPLAY_SERVICE);
            android.view.Display d =
                    dm == null ? null : dm.getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (d != null) {
                android.graphics.Point p = new android.graphics.Point();
                d.getRealSize(p);
                if (p.x > 0 && p.y > 0) {
                    r[0] = p.x;
                    r[1] = p.y;
                    return r;
                }
            }
        } catch (Throwable ignored) { }
        r[0] = c.getResources().getDisplayMetrics().widthPixels;
        r[1] = c.getResources().getDisplayMetrics().heightPixels;
        return r;
    }

    /** Fill follows the remaining time and glides toward the next second. */
    private void updateBar(int left, int total) {
        if (barFill == null || total <= 0) return;
        float target = Math.max(0f, (left - 1f) / total);
        barFill.animate().cancel();
        barFill.animate().scaleX(target).setDuration(MainActivity.D_PROGRESS)
                .setInterpolator(MainActivity.STANDARD).start();
    }

    private void loadBgAsync(final File f, final boolean dark) {
        if (f == null) return;   // 用默认渐变/gradient fallback，不用等图
        final View r = root;
        final Context c = ctx;
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap b = loadBg(c, f);
                if (b == null) return;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (root != r || finishing || headerImage == null) {
                            return;
                        }
                        headerImage.setImageBitmap(b);
                        headerImage.setAlpha(0f);
                        headerImage.animate().alpha(1f).setDuration(MainActivity.D_BASE)
                                .setInterpolator(MainActivity.STANDARD).start();
                        int accent = accentFrom(b, dark);
                        if (accent != 0 && fillBg != null) fillBg.setColor(accent);
                    }
                });
            }
        }, "eyecare-bg").start();
    }

    /** Decodes the user's chosen image, downsampled. Returns null for the gradient fallback. */
    private static Bitmap loadBg(Context ctx, File f) {
        try {
            if (f == null || !f.exists()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int s = 1;
            while (o.outWidth / (s * 2) >= 900) s *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = s;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            Log.w(TAG, "loadBg failed", t);
            return null;
        }
    }

    /** Average color of the image, pushed toward a readable accent. 0 = keep default. */
    private static int accentFrom(Bitmap b, boolean dark) {
        try {
            Bitmap one = Bitmap.createScaledBitmap(b, 1, 1, true);
            float[] hsv = new float[3];
            Color.colorToHSV(one.getPixel(0, 0), hsv);
            if (hsv[1] < 0.12f) return 0;
            hsv[1] = Math.max(hsv[1], 0.45f);
            hsv[2] = dark ? 0.78f : 0.5f;
            return Color.HSVToColor(hsv);
        } catch (Throwable t) {
            return 0;
        }
    }

    private void finishInternal(boolean isEarly) {
        if (root == null || finishing) return;
        finishing = true;
        early = isEarly;
        h.removeCallbacks(ticker);
        if (barFill != null) barFill.animate().cancel();
        final View r = root;
        r.animate().alpha(0f).setDuration(MainActivity.D_FAST)
                .setInterpolator(MainActivity.EXIT).withEndAction(new Runnable() {
            @Override public void run() { removeNow(r); }
        }).start();
        h.postDelayed(new Runnable() {
            @Override public void run() { removeNow(r); }
        }, 500);
    }

    private void removeNow(View r) {
        if (root != r) return;
        try {
            wm.removeViewImmediate(r);
        } catch (Exception e) {
            Log.w(TAG, "removeView failed", e);
        }
        Overlay.Callback c = cb;
        boolean e = early;
        // 实际休息秒数 = 屏幕上真的跳过的次数。tick 只会迟到不会提前，
        // 所以这个数永远 ≤ 设置值，双击提前结束时就是已经走过的部分。
        int used = Math.max(0, total - left);
        reset();
        if (c != null) c.onFinish(e, used);
    }

    private void reset() {
        root = null;
        numView = null;
        barFill = null;
        headerImage = null;
        fillBg = null;
        cb = null;
        ticker = null;
        finishing = false;
        frame = null;
        card = null;
        header = null;
        body = null;
        cardLp = null;
        headLp = null;
        bodyLp = null;
        msgView = null;
        titleView = null;
        barView = null;
        barLp = null;
        hintView = null;
        bgPick = null;
        imgW0 = 0;
        imgH0 = 0;
        idealH = 0;
        headBaseH = 0;
        lastW = 0;
        lastH = 0;
    }

    private TextView tv(String text, float sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private static boolean notEmpty(String s) {
        return s != null && s.trim().length() > 0;
    }

    private static boolean dark(Context ctx) {
        int m = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return m == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
