package com.eyecare.app;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.io.FileInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import java.text.Collator;
import java.util.Iterator;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.util.DisplayMetrics;
import android.widget.CompoundButton;
import android.content.pm.ApplicationInfo;
import android.content.ClipboardManager;
import android.os.Handler;
import android.os.Looper;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.content.pm.PackageManager;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.os.Bundle;
import android.text.Editable;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.eyecare.app.usage.UsageEngine;

/** 主界面：与插件侧边栏面板同款布局（扁平、同色系、左对齐卡片） */
public class MainActivity extends Activity {

    private LinearLayout col;
    private ScrollView sv;
    private TextView statusTv;
    private final android.os.Handler uiH = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.widget.PopupWindow tipPop;
    private boolean dark;
    int BG, CARD, CHIP, SOFT, TITLE, BODY, ACCENT, ACCENT_ON, TRACK, DIVIDER, OK;
    JSONObject updMeta;
    int updCode;
    String updName;

    /** 权限状态缓存：一次 render 只算一遍，红字和清单共用 */
    private PermState permNow;
    private boolean jumpToPerm;
    /** 补查剩余次数：无障碍这类状态要等系统把服务绑上才会变，只查一次会抢在它前面 */
    private int permRecheckLeft;
    private final Runnable permRecheck = new Runnable() {
        @Override public void run() {
            if (col == null || permNow == null) return;
            if (uiBusy || overlayHasPage()) {
                // 二级页开着时不重绘（会打断用户），但要重新排期 —— 直接放弃的话，
                // 这一轮补查就永久作废了，用户关掉二级页后状态还停在旧值上
                if (permRecheckLeft > 1) {
                    permRecheckLeft--;
                    uiH.postDelayed(this, 1500);
                }
                return;
            }
            PermState now = permState(Config.load(MainActivity.this, null));
            if (!samePerm(permNow, now)) {
                render();                                 // 状态真的变了才重绘，没变就什么都不做
                return;
            }
            if (permRecheckLeft > 1) {
                permRecheckLeft--;
                uiH.postDelayed(this, 1500);
            }
        }
    };

    /** 主卡倒计时与下次提醒；refreshStatus 每秒只改这两处文字 */
    private TextView heroNum, heroNext;
    /** 0=暂停 1=休息 2=排期 3=运行；只在状态变化时改字号与颜色 */
    private int heroMode = -1;
    /** 媒体诊断详情是否展开：默认只显示「绿点 + 可用」 */
    private boolean showMediaDetail = false;

    private boolean showAllHistory = false;
    private boolean showCopy = false;
    private boolean showReminderSettings = false;
    private String previewNearName;      // 轮播当前停留页，重建时恢复
    private PreviewCarousel previewCarousel; // forceRest 切换时只改提示，不整页重建
    private boolean showAdv = false;
    private boolean showPerm = false;
    private boolean showAllWl = false;
    private boolean firstFocusDone = false;
    /** 重建恢复用：render() 这一次要落到哪个滚动位置；<0 表示按当前滚动位置 */
    private int restoreScrollY = -1;
    /** 应用图标缓存：搜索时列表会反复重建，避免每次都去 PackageManager 取 */
    private static final java.util.HashMap<String, Drawable> appIconCache = new java.util.HashMap<>();

    /**
     * 首次拿到窗口焦点（此时布局已完成）时把页面归位到顶部。
     * 否则开屏会被第一个可点击控件/输入框的抢焦点行为带着滚到中间。
     * 只执行一次，之后切换应用回来不会打断用户当前的滚动位置。
     */
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !firstFocusDone && sv != null) {
            firstFocusDone = true;
            sv.scrollTo(0, 0);
        }
        // 从系统设置返回时窗口会重新获焦，比 onResume 更贴近"用户已经看到主页"这个时刻
        if (hasFocus && firstFocusDone) schedulePermRecheck(400, 2);
    }

    /** 系统尺寸（状态栏 / 导航栏）：Android 15+ 强制 edge-to-edge，得自己把安全区留出来 */
    private int sysDimen(String name) {
        try {
            int id = getResources().getIdentifier(name, "dimen", "android");
            return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * 内容列的安全区 + 居中留白。
     * 竖屏手机：16dp + 状态栏/导航栏高度，和原来一致；
     * 横屏 / 平板：左右按 insets 让开侧边导航栏，宽屏再把内容列收到 640dp 居中。
     */
    private void applyChrome(WindowInsets in) {
        if (col == null) return;
        int[] b = new int[4];
        if (in != null) Ui.bars(in, b);
        else b = Ui.bars(sv);
        int side = Ui.gutter(this);
        col.setPadding(b[0] + side, b[1] + dp(12), b[2] + side, b[3] + dp(20));
    }

    /** 启动后静默检查更新；失败不打扰。 */
    private void maybeCheckUpdate() {
        try { UpdateChecker.check(this, false); } catch (Throwable ignored) { }
    }

    void showUpdateBar(JSONObject m, int code) {
        updMeta = m;
        updCode = code;
        updName = m.optString("name", String.valueOf(code));
        render();
    }

    void showUpdateDialog(JSONObject m, int code) {
        try {
            StringBuilder sb = new StringBuilder();
            org.json.JSONArray notes = m.optJSONArray("notes");
            if (notes != null) {
                for (int i = 0; i < notes.length(); i++) sb.append("· ").append(notes.optString(i)).append('\n');
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append("是否现在下载并安装？");
            final org.json.JSONObject meta = m;
            final int c = code;
            showAppDialog("发现新版本 " + m.optString("name", String.valueOf(code)), sb.toString().trim(),
                    "忽略此版本", new Runnable() {
                        @Override public void run() {
                            getSharedPreferences("update", 0).edit().putInt("ignored", c).apply();
                        }
                    }, "稍后", "更新", new Runnable() {
                        @Override public void run() {
                            UpdateChecker.startDownload(MainActivity.this, meta);
                        }
                    });
        } catch (Throwable ignored) { }
    }


    private FrameLayout updProgressFrame;
    private android.widget.ProgressBar updProgressBar;
    private TextView updProgressMsg;

    void showUpdateProgress(int percent, String status) {
        if (updProgressFrame == null) {
            FrameLayout frame = new FrameLayout(this);
            frame.setBackgroundColor(SCRIM);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(1);
            box.setPadding(dp(20.0f), dp(18.0f), dp(20.0f), dp(14.0f));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(24.0f));
            bg.setColor(this.CARD);
            bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
            box.setBackground(bg);
            frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));
            box.addView(tv("正在下载更新", 17.0f, this.TITLE, true));
            updProgressMsg = tv(status == null ? "准备下载…" : status, 12.0f, this.BODY, false);
            updProgressMsg.setPadding(0, dp(8.0f), 0, dp(8.0f));
            box.addView(updProgressMsg);
            updProgressBar = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            updProgressBar.setMax(1000);
            try {
                updProgressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(this.ACCENT));
                updProgressBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(this.TRACK));
            } catch (Throwable ignored) { }
            box.addView(updProgressBar, new LinearLayout.LayoutParams(-1, dp(6.0f)));
            TextView cancel = tv("取消下载", 14.0f, this.BODY, false);
            cancel.setGravity(17);
            cancel.setMinHeight(dp(44.0f));
            cancel.setBackground(ripple(this.SOFT, 12.0f));
            cancel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try { UpdateChecker.cancelDownload(MainActivity.this); } catch (Throwable ignored) { }
                }
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, dp(44.0f));
            clp.topMargin = dp(14.0f);
            box.addView(cancel, clp);
            overlayShowPage(frame, false, null, "update-progress");
            updProgressFrame = frame;
        }
        if (updProgressBar != null) {
            if (percent < 0) {
                updProgressBar.setIndeterminate(true);
            } else {
                updProgressBar.setIndeterminate(false);
                updProgressBar.setProgress(percent * 10);
            }
        }
        if (updProgressMsg != null && status != null) updProgressMsg.setText(status);
    }

    void hideUpdateProgress() {
        if (updProgressFrame != null) {
            updProgressFrame = null;
            updProgressBar = null;
            updProgressMsg = null;
            try { overlayCloseTop(); } catch (Throwable ignored) { }
        }
    }

    void showAppDialog(String title, String message, String negative, final Runnable onNegative,
                       String neutral, String positive, final Runnable onPositive) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(1);
        box.setPadding(dp(20.0f), dp(18.0f), dp(20.0f), dp(14.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24.0f));
        bg.setColor(this.CARD);
        bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        box.setBackground(bg);
        frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));
        box.addView(tv(title, 17.0f, this.TITLE, true));
        if (message != null && message.length() > 0) {
            TextView m = tv(message, 14.0f, BODY, false);
            m.setLineSpacing(dp(5.0f), 1.0f);
            m.setPadding(0, dp(12.0f), 0, dp(4.0f));
            box.addView(m);
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(0);
        row.setGravity(17);
        row.setPadding(0, dp(14.0f), 0, 0);
        if (negative != null) {
            TextView n = tv(negative, 14.0f, this.BODY, false);
            n.setGravity(17);
            n.setMinHeight(dp(44.0f));
            n.setBackground(ripple(this.SOFT, 12.0f));
            n.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    overlayCloseTop();
                    if (onNegative != null) onNegative.run();
                }
            });
            row.addView(n, new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f));
        }
        if (neutral != null) {
            TextView n = tv(neutral, 14.0f, this.BODY, false);
            n.setGravity(17);
            n.setMinHeight(dp(44.0f));
            n.setBackground(ripple(this.SOFT, 12.0f));
            n.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { overlayCloseTop(); }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f);
            lp.leftMargin = negative != null ? dp(10.0f) : 0;
            row.addView(n, lp);
        }
        if (positive != null) {
            TextView p = tv(positive, 14.0f, this.ACCENT_ON, true);
            p.setGravity(17);
            p.setMinHeight(dp(44.0f));
            p.setBackground(ripple(this.ACCENT, 12.0f));
            p.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    overlayCloseTop();
                    if (onPositive != null) onPositive.run();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f);
            lp.leftMargin = (negative != null || neutral != null) ? dp(10.0f) : 0;
            row.addView(p, lp);
        }
        box.addView(row);
        overlayShowPage(frame, false, null, "app-dialog");
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Dbg.install(getApplicationContext());   // 进程级崩溃兜底：写 crash.log，再交给系统
        BgStore.migrate(getApplicationContext());
        BgStore.purgeDefaultImages(getApplicationContext());   // 清掉 2.5.2~2.5.4 留下的内置默认图
        BgStore.purgeTrash(getApplicationContext());            // 永久撤销条不跨进程，冷启动清掉残留
        // 顺手清掉历史通知通道（旧通道是静默的，留着会在设置页里出现两条同名）
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.deleteNotificationChannel("eyecare");
                nm.deleteNotificationChannel("eyecare_v2");
                nm.deleteNotificationChannel("eyecare_v3");
            }
        } catch (Throwable ignored) { }
        sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(palette());
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col);
        // 二级页（排版/裁剪等）不再用独立 Dialog 窗口，改成挂在 Activity 自己的 overlay 层：
        // 和主页在同一个视图树里，配置变化时只换颜色，不会跟着窗口一起消失。
        FrameLayout outer = new FrameLayout(this);
        outer.addView(sv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlayHost = new FrameLayout(this);
        overlayHost.setVisibility(View.GONE);
        overlayHost.setClickable(true);
        outer.addView(overlayHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(outer);
        // 系统栏/刘海的位置随方向、分屏、折叠展开而变，交给 insets 现算，不再用固定 dimen
        sv.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                applyChrome(in);
                return in;
            }
        });
        applyChrome(null);
        // 阻止子控件在挂载时抢焦点（否则 ScrollView 会自动滚到那个控件，开屏就跑到中间）
        sv.setFocusableInTouchMode(true);
        sv.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        sv.requestFocus();
        // 切深色等配置变化会销毁重建（运行时 configChanges 只有 0x3，清单里的 uiMode 没被采纳），
        // 新 ScrollView 从 0 开始。滚动位置必须在 render() 之前交给它 ——
        // render() 结尾自己会 post 一次 scrollTo，只有它带着正确的 keepY，才不会被覆盖。
        if (b != null) {
            int saved = b.getInt("scrollY", -1);
            if (saved > 0) {
                restoreScrollY = saved;
                firstFocusDone = true;   // 跳过开屏那次强制归顶
            }
        }
        checkLastExit();
        render();
        maybeAskNotificationPermission();
        maybeCheckUpdate();
        UpdateChecker.cleanupAfterInstall(this);
        handleAction(getIntent());
        if (b != null) {
            edWantPanel = b.getBoolean("edPanel", false);
            edWantPick = b.getBoolean("edPick", false);
            edWantFolded = b.getBoolean("edFolded", false);
            // 重建时窗口方向可能还没转回来：拿窗口猜方向会先把"另一套排版"建出来。
            // 这里直接用上次保存的那一套，并且只在这次恢复里生效一次。
            edLandFromState = b.containsKey("edLand");
            if (edLandFromState) edLand = b.getBoolean("edLand", edLand);
            final java.util.ArrayList<String> pages = b.getStringArrayList("pageStack");
            if (pages != null && !pages.isEmpty()) {
                final int reSel = b.getInt("edSel", 0);
                // 排版编辑器要**同步**恢复：首帧是在整棵树 measure/layout 之后才提交的，
                // 只要这一页在首帧之前就挂上去，系统就没机会先画一帧只有主页的画面。
                // 其余二级页照旧等布局稳了再恢复（其中有的会去拉系统选择器，不能在这里同步做）。
                final java.util.ArrayList<String> later = new java.util.ArrayList<>();
                boolean editorDone = false;
                overlayRestoring = true;
                for (String t : pages) {
                    if (!editorDone && t != null && t.startsWith("editor:")) {
                        editorDone = true;
                        try {
                            openLayoutEditor(t.substring(7));
                            select(reSel, false);
                        } catch (Throwable ignored) { }
                    } else {
                        later.add(t);
                    }
                }
                overlayRestoring = false;
                if (editorDone) {
                    // 这一帧窗口还没挂 decor，hideBars 会静默失败：等布局稳了补一次，
                    // 否则重建后的横屏编辑器顶栏会压在状态栏上
                    sv.post(new Runnable() {
                        @Override public void run() {
                            if (overlayFullscreen) enterFullscreenWindow();
                        }
                    });
                }
                if (!later.isEmpty()) {
                    sv.post(new Runnable() {
                        @Override public void run() { restorePages(later, reSel); }
                    });
                }
            }
            edLandFromState = false;     // 只服务这一次重建恢复
        }
    }

    /**
     * 冷启动读一次上次退出：系统/清理器 force-stop 时写日志，供排查使用。
     * 不做 UI 提示；API 30 以下直接跳过。
     */
    private void checkLastExit() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            java.util.List<android.app.ApplicationExitInfo> list =
                    am.getHistoricalProcessExitReasons(getPackageName(), 0, 1);
            if (list == null || list.isEmpty()) return;
            android.app.ApplicationExitInfo info = list.get(0);
            if (info.getReason() != android.app.ApplicationExitInfo.REASON_USER_REQUESTED) return;
            long ts = info.getTimestamp();
            long seen = Settings.prefs(this).getLong("exitLoggedTs", 0L);
            if (ts <= seen) return;
            Settings.put(this, "exitLoggedTs", ts);
            Dbg.i("eyecare-exit", "last user-requested exit ts=" + ts
                    + " desc=" + info.getDescription());
        } catch (Throwable t) {
            Dbg.w("eyecare-exit", "read exit info failed: " + t);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAction(intent);
    }

    private void handleAction(Intent intent) {
        if (intent == null) return;
        if ("com.eyecare.app.TEST_BREAK".equals(intent.getAction())) {
            Settings.put(this, "enabled", true);
            ReminderService.startWithAction(this, ReminderService.ACTION_BREAK_NOW);
        }
    }

    /** onCreate 里已经 render 过一次，首次 onResume 不再重复整页重建 */
    private boolean firstResume = true;

    private FrameLayout overlayHost;     // 二级页容器（和主页同一个视图树）
    private Runnable edCloseAction;      // 排版页的关闭动作（返回键 / 各按钮共用）
    private Runnable edCommitAction;     // 排版页的保存并退出动作（侧滑确认卡用）
    private Runnable edDiscardAction;    // 排版页的放弃修改并退出动作（侧滑确认卡用）
    private boolean edWantPanel;         // 重建后要恢复的面板状态
    private boolean edWantPick;
    private boolean edWantFolded;
    private View[] collapsibleViews;     // 折叠时隐藏的那几块（重建后恢复折叠用）
    private View edPanelRef;             // 面板本体，用来判断"现在是不是开着"
    private View edVertRow;              // 排版面板里的「书写方向」行（数字没有竖排）
    private TextView edVertChip;         // 那一行右侧的当前值：横排 / 竖排← / 竖排→
    private TextView[] edVertChips;      // 书写方向子行里那三个选择
    private View edVertBox;              // 书写方向子行本体（选中数字时自动收回主行）
    private boolean edOpen;              // 排版页是否开着
    /** edLand 是从 Bundle 恢复来的（重建后的第一次开页要用它，而不是拿窗口方向反推） */
    private boolean edLandFromState;
    /** 正在按 Bundle 恢复页面：这一轮不能再播淡入，否则首帧就是"主页淡出" */
    private boolean overlayRestoring;
    private boolean uiBusy;          // 有二级弹窗（排版/预览）开着时，不叠权限卡
    /** 媒体暂停能力检测结果（null = 还没检测完） */
    private MediaCapability.Result mediaCap;
    /** 能力检测线程正在跑；用它防重复点击、并在按钮上显示“检测中…” */
    private boolean mediaCapChecking;

    @Override protected void onResume() {
        super.onResume();
        try { EyecareWidget.requestUpdate(this); } catch (Throwable ignored) { }
        try { RhythmWidget.requestUpdate(this); } catch (Throwable ignored) { }
        try { BackgroundWidget.requestUpdate(this); } catch (Throwable ignored) { }
        if (col != null && !firstResume) {
            // 组件或其它入口可能改过背景；回到页面时以配置里的当前背景为准，
            // 不让上一轮轮播停留页覆盖刚同步过来的图片。
            previewNearName = null;
            render();
        }
        firstResume = false;
        History.maybeClean(this);   // 服务没跑时也能在打开应用时补清一次
        Config cfg = Config.load(this, null);
        if (cfg.enabled) {
            ReminderService.start(this);
            try { com.eyecare.app.usage.UsageEngine.syncArchiveAsync(this); } catch (Throwable ignored) { }
        }
        // 回到页面时刷新一次媒体暂停能力（10s 缓存内直接复用；不后台定时轮询）
        if (!"notify".equals(cfg.mode)) refreshMediaCapability(false);
        // 判定改成读无障碍节点文案（视频的"暂停视频/播放视频"），
        // 不再需要录音与投屏授权，这里不再弹授权框。
        A11yKeeper.tickAsync(this);   // 回来就顺手修一次无障碍（没权限时它自己跳过）
        applyHideRecents(cfg.hideRecent);
        uiH.removeCallbacks(uiTick);
        lastOverlayShowing = Overlay.get().isShowing();   // 回来时以当前状态为基线，避免第一拍就重绘
        uiH.post(uiTick);
        // 从系统页回来时权限状态可能晚一两拍才落定（无障碍尤其），这里排一次补查
        schedulePermRecheck(700, 3);
        // 权限只在设置页里按需处理，不再自动弹任何自绘权限卡
    }

    /**
     * 横竖屏 / 分屏 / 折叠展开 / 深色模式切换：清单里已经声明 configChanges，系统不再重建 Activity，
     * 这里原地重排（重新取色、重算安全区）；排版编辑器只重排不重建，避免空窗和两次全量重建。
     */
    @Override public void onConfigurationChanged(android.content.res.Configuration cfg) {
        super.onConfigurationChanged(cfg);
        palette();
        if (sv != null) sv.setBackgroundColor(BG);
        applyChrome(null);
        if (edOpen) {
            // 编辑器开着（切画布方向 / 分屏 / 折叠展开）：什么都不重建。
            // 真正的套用交给画布的 layout 回调 —— 那一刻新尺寸已经就绪，
            // 换背景和摆位都发生在这一帧 draw 之前，所以第一帧画出来就是终态。
            edScalingKind = -1;                  // 中途转屏：取消进行中的缩放
            View page = overlayStack.isEmpty()
                    ? null : overlayStack.get(overlayStack.size() - 1);
            if (page != null) {
                page.requestLayout();
                page.requestApplyInsets();
            }
            return;
        }
        if (col == null) return;
        final int keep = sv == null ? 0 : sv.getScrollY();
        render();
        if (sv != null) sv.post(new Runnable() {
            @Override public void run() { sv.scrollTo(0, keep); }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        // Activity 被系统重建（OriginOS 切深色就是 destroy+create，configChanges 没被采纳），
        // 把"正在排版哪张图"存进 Bundle —— 和主页一样：靠状态重建页面，而不是靠窗口活着。
        // 主页滚动位置：OriginOS 切深色会销毁重建，不带这个值回来就会跳回顶部
        if (sv != null) out.putInt("scrollY", sv.getScrollY());
        if (!overlayTokens.isEmpty()) {
            out.putStringArrayList("pageStack", new java.util.ArrayList<>(overlayTokens));
            out.putInt("edSel", edSel);
            out.putBoolean("edLand", edLand);   // 哪一套排版：重建后直接落回去，别看窗口猜
            out.putBoolean("edPanel", !edWantPick && edPanelShown());
            out.putBoolean("edPick", edWantPick);
            out.putBoolean("edFolded", edWantFolded);
        }
    }

    @Override protected void onDestroy() {
        // 配置变化（方向 / 深色）引起的销毁重建：这里绝不能把方向钉回竖屏。
        // 新实例恢复编辑器时会按 edLand 把它钉回该在的方向，这里抢一次只会多触发一轮
        // 转屏 → 多一次重建 → 多闪一次主页（而且中间那轮会按竖屏那套把编辑器建出来）。
        if (!isChangingConfigurations()) releaseEditorOrientation();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (edOpen && edCropMode) { exitCropMode(); return; }
        if (overlayHasPage()) {
            String topToken = overlayTokens.isEmpty() ? null
                    : overlayTokens.get(overlayTokens.size() - 1);
            if (topToken != null && topToken.startsWith("editor:")) {
                if (Layout.isDirty(this, edBg, edLand)) {
                    confirmEditorExit();
                } else if (edCommitAction != null) {
                    edCommitAction.run();
                } else {
                    overlayCloseTop();
                }
                return;
            }
            overlayCloseTop();
            return;
        }
        super.onBackPressed();
    }

    /**
     * 排版页有未提交改动时按返回键 / 侧滑返回：弹出极简确认卡（保存并退出 / 放弃修改 / 继续编辑），
     * 防止手滑侧滑直接把调好的排版回滚清空。
     */
    private void confirmEditorExit() {
        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(14));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);

        card.addView(tv("保存当前排版修改？", FS_HEAD_S, TITLE, true));
        TextView sub = tv("当前背景图的排版已有改动，退出前请选择处理方式。",
                FS_CAPTION, BODY, false);
        sub.setAlpha(0.78f);
        sub.setPadding(0, dp(5), 0, dp(12));
        card.addView(sub);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);

        TextView discard = tv("放弃修改", FS_ROW, BODY, false);
        discard.setPadding(dp(12), dp(8), dp(12), dp(8));
        discard.setBackground(ripple(CHIP, R_PILL));
        discard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();   // 先收掉确认卡
                if (edDiscardAction != null) edDiscardAction.run();
            }
        });
        btns.addView(discard);

        View spc = new View(this);
        btns.addView(spc, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView keepEdit = tv("继续编辑", FS_ROW, BODY, false);
        keepEdit.setPadding(dp(14), dp(8), dp(14), dp(8));
        keepEdit.setBackground(ripple(CHIP, R_PILL));
        keepEdit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(keepEdit);

        TextView saveExit = tv("保存并退出", FS_TITLE, ACCENT_ON, true);
        saveExit.setPadding(dp(16), dp(8), dp(16), dp(8));
        saveExit.setBackground(ripple(ACCENT, R_PILL));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = dp(8);
        saveExit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();   // 先收掉确认卡
                if (edCommitAction != null) edCommitAction.run();
            }
        });
        btns.addView(saveExit, slp);
        card.addView(btns);

        fh.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.88f, 420), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        overlayShowPage(fh, false, null, null);
    }

    /**
     * 长按「↺」：只把当前元素的这些属性恢复默认 ——
     * 位置、大小、透明度、角度、颜色、字体。
     * 文字内容（titleText/msgText）和竖排方向属于「内容」不是「样式」，刻意不重置。
     */
    private void resetCurrentElem(final String bg) {
        if (edSel < 0 || edSel > 2) return;
        String[] props = {"X", "Y", "Scale", "Rot", "AlphaOff", "Color", "Font"};
        for (String p : props) {
            // 竖屏删键即可（会继续跟随模板/出厂默认）；
            // 横屏必须写回默认值 —— 删键会让它回落到竖屏那套，等于"重置成另一套的样子"
            Layout.resetProp(this, bg, Layout.propOf(edSel, p), edLand);
        }
        if (edLook != null) edLook.run();
        select(edSel);
        if (edColorRefresh != null) edColorRefresh.run();
        if (edSubSync != null) edSubSync.run();
        String[] names = {"数字", "标题", "文案"};
        Toast.makeText(this, "已重置「" + names[edSel] + "」的样式（文字与竖排保留）",
                Toast.LENGTH_SHORT).show();
    }

    /**
     * 「↺」重置菜单：本元素 / 本图 / 全部图片。
     * 以前「恢复默认」是长按底部按钮直接清全库（连模板一起），既难发现又不可撤销；
     * 现在改成菜单里点，且最后一项要再确认一次。
     */
    private void openResetMenu(final String bg) {
        final String elemName = edSel == 0 ? "数字" : (edSel == 1 ? "标题" : "文案");

        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);
        card.addView(tv("重置排版", FS_HEAD_S, TITLE, true));

        TextView r1 = tv("只重置「" + elemName + "」的位置/大小/角度/颜色/字体", FS_ROW, TITLE, false);
        r1.setPadding(dp(12), dp(12), dp(12), dp(12));
        r1.setBackground(ripple(CHIP, R_PILL));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = dp(10);
        r1.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();
                Layout.resetKind(MainActivity.this, bg, edSel, edLand);
                if (edLook != null) edLook.run();
                select(edSel);
                Toast.makeText(MainActivity.this, "已重置「" + elemName + "」",
                        Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(r1, lp1);

        TextView r2 = tv(edLand ? "重置这张图的横屏排版" : "重置这张图的竖屏排版",
                FS_ROW, TITLE, false);
        r2.setPadding(dp(12), dp(12), dp(12), dp(12));
        r2.setBackground(ripple(CHIP, R_PILL));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(8);
        r2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();
                Layout.reset(MainActivity.this, bg, edLand);   // 颜色也一起回默认，不再锁死旧色
                if (edLook != null) edLook.run();
                select(edSel);
                Toast.makeText(MainActivity.this,
                        edLand ? "已恢复这张图的横屏默认排版" : "已恢复这张图的竖屏默认排版",
                        Toast.LENGTH_SHORT).show();
            }
        });
        card.addView(r2, lp2);

        TextView rHint = tv("再看一遍操作教程", FS_ROW, TITLE, false);
        rHint.setPadding(dp(12), dp(12), dp(12), dp(12));
        rHint.setBackground(ripple(CHIP, R_PILL));
        LinearLayout.LayoutParams lph = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lph.topMargin = dp(8);
        rHint.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();
                showEditorTutorial();
            }
        });
        card.addView(rHint, lph);

        TextView r3 = tv("清空所有图片的独立排版…", FS_ROW, dark ? DANGER_ON_DARK : DANGER, true);
        r3.setPadding(dp(12), dp(12), dp(12), dp(12));
        r3.setBackground(ripple(CHIP, R_PILL));
        LinearLayout.LayoutParams lpw = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpw.topMargin = dp(8);
        r3.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();      // 先关菜单，再弹二次确认
                confirmResetAll();
            }
        });
        card.addView(r3, lpw);

        TextView cancel = tv("取消", FS_ROW, BODY, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(12), dp(8), dp(12), dp(8));
        cancel.setBackground(ripple(CHIP, R_PILL));
        LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp3.topMargin = dp(10);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        card.addView(cancel, lp3);

        fh.addView(card, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.86f, 400),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        overlayShowPage(fh, false, null, null);
    }

    /** 清空「所有图片」的独立排版（含模板）：不可撤销，所以单独一张确认卡 */
    private void confirmResetAll() {
        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(14));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);
        card.addView(tv("清空所有图片的排版？", FS_HEAD_S, TITLE, true));
        TextView sub = tv("每张图的独立排版都会被删掉，之后全部回到当前模板。这一步不能撤销。",
                FS_CAPTION, BODY, false);
        sub.setAlpha(0.8f);
        sub.setPadding(0, dp(6), 0, dp(4));
        card.addView(sub);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(12), 0, 0);
        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel);
        TextView okBtn = tv("全部清空", FS_TITLE, ACCENT_ON, true);
        okBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        okBtn.setBackground(ripple(dark ? DANGER_ON_DARK : DANGER, R_ROW));
        if (dark) okBtn.setTextColor(0xFF2B1412);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(8);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();
                Layout.resetAll(MainActivity.this);
                Layout.reset(MainActivity.this, null);
                Layout.reset(MainActivity.this, null, true);   // 横屏模板层一起清
                if (edLook != null) edLook.run();
                select(edSel);
                if (edColorRefresh != null) edColorRefresh.run();
                Toast.makeText(MainActivity.this, "已清空所有图片的单独排版",
                        Toast.LENGTH_SHORT).show();
            }
        });
        btns.addView(okBtn, olp);
        card.addView(btns);

        fh.addView(card, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.86f, 400),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        overlayShowPage(fh, false, null, null);
    }

    @Override protected void onPause() {
        super.onPause();
        try { EyecareWidget.requestUpdate(this); } catch (Throwable ignored) { }
        try { RhythmWidget.requestUpdate(this); } catch (Throwable ignored) { }
        try { BackgroundWidget.requestUpdate(this); } catch (Throwable ignored) { }
        uiH.removeCallbacks(uiTick);
    }

    /** 只请求系统运行时权限；不再套任何自绘权限卡。 */
    /** 常驻通知是「休息不可跳过」的安全出口，通知不可用时不要开启强制。 */
    private boolean notifExitAvailable() {
        try {
            if (!Permissions.hasNotifications(this)) return false;
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;
            if (Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel ch = nm.getNotificationChannel(ReminderService.CH_STATE);
                if (ch != null && ch.getImportance()
                        == android.app.NotificationManager.IMPORTANCE_NONE) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void maybeAskNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED) return;
        if (Settings.prefs(this).getBoolean("notifAsked", false)) return;
        Settings.put(this, "notifAsked", true);
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 101);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == 101) render();
    }


    // ---------- 设计令牌（第一步：值 = 现状，只做命名；第二步只改这里的值） ----------
    // 圆角阶梯已收敛成 8 / 12 / 16 / 24 四档（角色名保留，值统一）
    // 同心规则：内圆角 = 外圆角 − 间距；正圆（头像、开关滑块）在代码里按 h/2 画，不走这里
    private static final int R_TINY = 8;     // 极小内块
    private static final int R_TIGHT = 8;    // 紧凑行、小按钮
    private static final int R_INNER = 8;    // 内块、小贴片
    private static final int R_SMALL = 8;    // 小控件
    private static final int R_CHIP = 12;    // 胶囊、分段
    private static final int R_PILL = 12;    // 按钮、搜索框
    private static final int R_ROW = 12;     // 列表行
    private static final int R_MINI = 12;    // 迷你卡
    private static final int R_BOX = 16;     // 设置小卡
    private static final int R_CARD = 16;    // 内容卡
    private static final int R_DIALOG = 24;  // 弹窗
    private static final int R_DOCK = 24;    // 悬浮条

    // 动效令牌：时长按「变化的分量」分四档，曲线只管进出（Astryx 的层层借法）
    static final long D_TAP = 90;       // 跟手按压，不随节拍缩放
    static final long D_FAST = 160;     // 状态反馈、淡入淡出、小位移
    static final long D_BASE = 220;     // 弹层、卡片进出
    static final long D_SLOW = 320;     // 页面 / 整屏切换
    static final long D_LOOP = 1600;    // 循环：骨架呼吸
    static final long D_PROGRESS = 700; // 一次性进度、图表入场
    static final android.view.animation.Interpolator STANDARD =
            new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f); // 快出缓停
    static final android.view.animation.Interpolator EXIT =
            new android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f); // 退场加速

    /** 系统是否允许动画：与「开发者选项 → 动画程序时长缩放 = 关闭」和无障碍「移除动画」一致。
     *  一次性的 ViewPropertyAnimator 系统本来就会压成 0，这里只用来关掉循环动效。 */
    static boolean motion() {
        return android.animation.ValueAnimator.areAnimatorsEnabled();
    }

    // 字号阶梯（第二步已收档）：只保留 11 / 12 / 14 / 17 / 20 / 24 / 40 七档。
    // 旧值按最近档并入：9·10·10.5→11、11.5·12·12.5→12、13·13.5·14→14、14.5·15·16·16.5→17、18·20·22→20、24·26→24。
    private static final float FS_TINY = 10f;    // 仅作间距单位（10dp 小间距，历史遗留）
    private static final float FS_MICRO = 11.5f; // 微型标签、芯片
    private static final float FS_DIAG = 11.5f;  // 诊断、元信息
    private static final float FS_CAPTION = 11.5f; // 副文、说明
    private static final float FS_BODY_S = 12f;  // 正文（小）
    private static final float FS_LABEL = 12f;   // 行内标签
    private static final float FS_ROW = 14f;     // 紧凑行标题
    private static final float FS_TITLE = 14f;   // 行标题、卡标题
    private static final float FS_CARD = 14f;    // 卡标题（与行同级，靠粗体区分）
    private static final float FS_BASE = 14f;    // 行标题基准
    private static final float FS_HERO = 17f;    // 主卡标题
    private static final float FS_HEAD_S = 17f;  // 小标题、弹窗标题
    private static final float FS_S165 = 17f;    // 次级小标题（单处）
    private static final float FS_NUM = 20f;     // 中号数值
    private static final float FS_VALUE = 20f;   // 步进器数值
    private static final float FS_H2 = 17f;      // 大标题
    private static final float FS_LG = 20f;      // 图标字符
    private static final float FS_S10 = 11.5f;     // 极小标签（并入诊断档）
    private static final float FS_S9 = 11.5f;      // 极小提示（并入诊断档）
    private static final float FS_HEAD = 24f;    // 页面标题
    private static final float FS_PAGE = 24f;    // 首页大标题
    private static final float FS_COUNT = 40f;   // 倒计时

    // 间距（第二步：全部落到 4px/2px 网格）
    private static final int GAP_ROW = 8;     // 行内上下
    private static final int GAP_CARD_X = 16; // 卡片左右
    private static final int GAP_CARD_Y = 12; // 卡片上下
    private static final int GAP_BLOCK = 12;  // 卡片之间
    private static final int GAP_GROUP = 16;  // 卡内块之间

    // 语义色（现状是散在代码里的字面量）
    private static final int SCRIM = 0x66000000;
    private static final int DANGER = 0xFFB3261E;
    private static final int DANGER_ON_DARK = 0xFFF2B8B5;
    private static final int WARN = 0xFFC08A28;
    private static final int ERROR = 0xFFC0504D;

    private int palette() {
        dark = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        BG = Color.parseColor(dark ? "#0F0F14" : "#F2F1F6");
        CARD = Color.parseColor(dark ? "#1C1B22" : "#E9E8EF");
        CHIP = Color.parseColor(dark ? "#2A2E3C" : "#D8E0F6");
        SOFT = Color.parseColor(dark ? "#24222B" : "#F7F6FA");
        TITLE = Color.parseColor(dark ? "#E6E1E9" : "#15161B");
        BODY = Color.parseColor(dark ? "#B9B6C3" : "#4A4B54");
        ACCENT = Color.parseColor(dark ? "#AEC6FF" : "#3C5A96");
        ACCENT_ON = Color.parseColor(dark ? "#12203A" : "#FFFFFF");
        OK = Color.parseColor(dark ? "#A8E6BC" : "#245C36");
        TRACK = Color.parseColor(dark ? "#3A3945" : "#C9C6D4");
        DIVIDER = Color.parseColor(dark ? "#2A2833" : "#DCDAE3");
        return BG;
    }

    // ---------- 组件 ----------
    private TextView tv(CharSequence s, float size, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(null, Typeface.BOLD);
        v.setLineSpacing(dp(2.5f), 1f);
        return v;
    }

    /** 圆角裁剪：给图片这类自己画内容的 View 用，改的是外轮廓，不额外套一层容器 */
    private void roundClip(View v, float radius) {
        final float r = dp(radius);
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }

    private GradientDrawable bg(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(GAP_CARD_X), dp(GAP_CARD_Y), dp(GAP_CARD_X), dp(GAP_CARD_Y));
        c.setBackground(bg(CARD, R_CARD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(GAP_BLOCK);
        c.setLayoutParams(lp);
        return c;
    }

    /** 带箭头的入口行：图标 + 标题/副文 + ›，整行可点 */
    private static String hmOf(int mins) {
        return String.format(java.util.Locale.US, "%02d:%02d", (mins / 60) % 24, mins % 60);
    }

    /** 时段的显示文本：22:00 – 08:00 / 22:00 – 次日 08:00 */
    private String quietRangeText(Config c) {
        String a = hmOf(c.quietStart);
        String b = hmOf(c.quietEnd);
        return c.quietStart > c.quietEnd ? (a + " – 次日 " + b) : (a + " – " + b);
    }

    private interface ClockPick { void onPick(int minutes); }

    /** 两列滚轮选一个时刻：和「节奏」的 pickTime 同一套滚轮，只是没有秒 */
    private void pickClock(String title, int cur, final ClockPick cb) {
        FrameLayout ph = new FrameLayout(this);
        ph.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(12));
        box.setBackground(bg(CARD, R_DIALOG));

        TextView t = tv(title, FS_HERO, TITLE, true);
        box.addView(t);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, 0);
        final android.widget.NumberPicker hP = wheel(0, 23, cur / 60);
        final android.widget.NumberPicker mP = wheel(0, 59, cur % 60);
        row.addView(wheelCol(hP, "时"));
        row.addView(wheelCol(mP, "分"));
        box.addView(row);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(12), 0, 0);
        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(ripple(CHIP, R_PILL));
        TextView ok = tv("确定", FS_TITLE, ACCENT_ON, true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(ripple(ACCENT, R_PILL));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(84), dp(42));
        foot.addView(cancel, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(dp(84), dp(42));
        blp2.leftMargin = dp(10);
        foot.addView(ok, blp2);
        box.addView(foot);

        ph.addView(box, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.86f, 420), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cb.onPick(hP.getValue() * 60 + mP.getValue());
                overlayCloseTop();
            }
        });
        overlayShowPage(ph, false, null);
    }

    /** 时段改动后重算下一次提醒：静默里不排期，等结束再重新计时 */
    private void applyQuietSchedule() {
        Config c = Config.load(this, null);
        long now = System.currentTimeMillis();
        if (c.enabled && !Overlay.get().isShowing()) {
            long step = (long) Math.max(10, c.interval) * 1000L;
            long next = now + step;
            long qe = Config.quietEndAt(c, now);
            if (qe > 0L) {
                next = qe + step;
            }
            put("nextAt", next);
            ReminderService.start(this);
            Scheduler.schedule(this, next);
        }
        try {
            History.trackQuiet(this, Config.load(this, null), System.currentTimeMillis());
        } catch (Throwable ignored) { }
        refreshStatus();
    }

    /** 时段结束标签：跨天时带「次日」 */
    private static String quietEndLabel(Config c) {
        String b = hmOf(c.quietEnd);
        return c.quietStart > c.quietEnd ? ("次日 " + b) : b;
    }

    /** 时段面板的状态句：关闭 / 静默中 / 下次开始 */
    private String quietStatusText(Config c) {
        long now = System.currentTimeMillis();
        if (!c.quietOn) return "未开启";
        if (Config.inQuiet(c, now)) {
            return "免打扰中，" + Util.hm(Config.quietEndAt(c, now)) + " 结束";
        }
        long start = Config.quietNextStart(c, now);
        if (start <= 0L) return "适用日期为空";
        return quietStartWhen(c, start) + " " + hmOf(c.quietStart) + " 开始";
    }

    /** 下一次开始的相对日期：今天 / 明天 / 本周X / 下周X / 日期 */
    private String quietStartWhen(Config c, long start) {
        if (start <= 0L) return "";
        long now = System.currentTimeMillis();
        long today = dayStart(now);
        long startDay = dayStart(start);
        int diff = (int) ((startDay - today) / 86400000L);
        int mask = c.quietDays & 0x7F;
        long thisWeekStart = weekStart(now);
        long nextWeekStart = thisWeekStart + 7L * 86400000L;
        if (diff == 0) return "今天";
        if (Integer.bitCount(mask) == 1) {
            // 单日重复：用本周/下周，而不是“明天/后天”
            return (startDay >= thisWeekStart && startDay < nextWeekStart)
                    ? "本" + weekdayName(start) : "下" + weekdayName(start);
        }
        if (diff == 1) return "明天";
        if (startDay < nextWeekStart) return "本" + weekdayName(start);
        if (startDay < nextWeekStart + 7L * 86400000L) return "下" + weekdayName(start);
        return Util.md(start);
    }

    private static long dayStart(long ts) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ts);
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private static long weekStart(long ts) {
        long day = dayStart(ts);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(day);
        int dow = cal.get(java.util.Calendar.DAY_OF_WEEK); // 周日=1
        int offset = (dow + 5) % 7; // 周一=0
        return day - offset * 86400000L;
    }

    /** 时段面板的状态行：关闭时隐藏，开启时按是否静默着色 */
    private void applyQuietStatus(TextView v, Config c) {
        v.setText(quietStatusText(c));
        boolean on = c.quietOn;
        v.setVisibility(on ? View.VISIBLE : View.GONE);
        v.setTextColor(on && Config.inQuiet(c, System.currentTimeMillis()) ? ACCENT : BODY);
    }

    /** 周六 / 周日 */
    private static String weekdayName(long ts) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ts);
        int d = cal.get(java.util.Calendar.DAY_OF_WEEK);
        return d == 1 ? "周日" : ("周" + "一二三四五六".charAt(d - 2));
    }

    /** 时段面板里的一行：左侧标签，右侧可点的时间值 */
    private LinearLayout quietTimeRow(String label, final TextView value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        TextView l = tv(label, FS_CAPTION, BODY, false);
        row.addView(l, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        value.setSingleLine(true);
        value.setFontFeatureSettings("tnum");
        row.addView(value);
        return row;
    }

    private LinearLayout entryRow(int iconRes, String title, String sub, final Runnable action) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(GAP_ROW), 0, dp(GAP_ROW));
        r.setBackground(ripple(0x00000000, R_PILL));
        r.addView(icon(iconRes, BODY, 17));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        text.setLayoutParams(tlp);
        text.addView(tv(title, FS_CARD, TITLE, true));
        text.addView(tv(sub, FS_CAPTION, BODY, false));
        r.addView(text);
        ImageView arrow = icon(R.drawable.ic_chevron_down, BODY, 16);
        arrow.setRotation(-90f);
        r.addView(arrow);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return r;
    }

    /** 入口行（说明收进 tooltip，行内不再常驻副文）。 */
    private LinearLayout entryRow(int iconRes, String title, final Runnable action, final String tip) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(10), 0, dp(10));
        r.setBackground(ripple(0x00000000, R_SMALL));
        r.addView(icon(iconRes, BODY, 17));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.HORIZONTAL);
        text.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        text.setLayoutParams(tlp);
        text.addView(tv(title, FS_CARD, TITLE, true));
        text.addView(infoDot(tip));
        r.addView(text);
        ImageView arrow = icon(R.drawable.ic_chevron_down, BODY, 16);
        arrow.setRotation(-90f);
        r.addView(arrow);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return r;
    }

    /** 入口行：标题 + 右侧状态（无副文、无 i 标记）。 */
    private LinearLayout entryRowMeta(int iconRes, String title, CharSequence meta, int metaColor,
                                      final Runnable action) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(10), 0, dp(10));
        r.setBackground(ripple(0x00000000, R_SMALL));
        r.addView(icon(iconRes, BODY, 17));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        text.setLayoutParams(tlp);
        text.addView(tv(title, FS_CARD, TITLE, true));
        r.addView(text);
        if (meta != null) {
            TextView m = tv(meta, FS_CAPTION, metaColor, false);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = dp(6);
            m.setLayoutParams(mlp);
            r.addView(m);
        }
        ImageView arrow = icon(R.drawable.ic_chevron_down, BODY, 16);
        arrow.setRotation(-90f);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = dp(4);
        arrow.setLayoutParams(alp);
        r.addView(arrow);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return r;
    }

    /** 高级卡内的折叠行：标题 + 副文 + 上下箭头，点整行展开。 */
    private LinearLayout advFoldRow(int iconRes, String title, CharSequence meta, int metaColor,
                                    boolean expanded, float titleFp, final Runnable action) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(8), 0, dp(8));
        r.setBackground(ripple(0x00000000, R_PILL));
        r.addView(icon(iconRes, BODY, 17));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        text.setLayoutParams(tlp);
        text.addView(tv(title, titleFp, TITLE, true));
        r.addView(text);
        if (meta != null) {
            TextView m = tv(meta, FS_CAPTION, metaColor, false);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = dp(6);
            m.setLayoutParams(mlp);
            r.addView(m);
        }
        r.addView(icon(expanded ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down, BODY, 16));
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
        return r;
    }

    /** 说明信息不再常驻，收成小圆形 i 标记，点一下弹出。 */
    private TextView infoDot(final String tip) {
        TextView d = new TextView(this);
        d.setText("i");
        d.setTextSize(9.5f);
        d.setGravity(Gravity.CENTER);
        d.setTextColor(BODY);
        d.setTypeface(null, android.graphics.Typeface.BOLD);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0x00000000);
        g.setStroke(Math.max(1, dp(1)), (BODY & 0x00FFFFFF) | 0x66000000);
        d.setBackground(g);
        int sz = dp(15);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz, sz);
        lp.leftMargin = dp(5);
        lp.gravity = Gravity.CENTER_VERTICAL;
        d.setLayoutParams(lp);
        d.setContentDescription(tip);
        d.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTip(v, tip); }
        });
        return d;
    }

    /** 轻量 tooltip：显示在图标上方，点其它区域或 2.6 秒后自动消失。 */
    private void showTip(View anchor, String text) {
        if (tipPop != null) { tipPop.dismiss(); tipPop = null; }
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(12f);
        t.setLineSpacing(dp(2), 1f);
        t.setPadding(dp(12), dp(9), dp(12), dp(9));
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xF2232330);
        g.setCornerRadius(dp(10));
        t.setBackground(g);
        t.setMaxWidth(dp(300));
        t.measure(View.MeasureSpec.makeMeasureSpec(dp(300), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int w = t.getMeasuredWidth();
        int h = t.getMeasuredHeight();
        android.widget.PopupWindow pop = new android.widget.PopupWindow(t,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pop.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        pop.setOutsideTouchable(true);
        int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int x = Math.max(dp(12), Math.min(loc[0] + anchor.getWidth() / 2 - w / 2,
                dm.widthPixels - w - dp(12)));
        int y = loc[1] - h - dp(8);
        if (y < dp(24)) y = loc[1] + anchor.getHeight() + dp(8);
        pop.showAtLocation(getWindow().getDecorView(), Gravity.NO_GRAVITY, x, y);
        tipPop = pop;
        uiH.removeCallbacks(tipHide);
        uiH.postDelayed(tipHide, 2600);
    }

    private final Runnable tipHide = new Runnable() {
        @Override public void run() {
            if (tipPop != null) { tipPop.dismiss(); tipPop = null; }
        }
    };

    private LinearLayout headerRow(int iconRes, String title, View right) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(icon(iconRes, BODY, 16));
        TextView t1 = tv(title, FS_CARD, TITLE, true);
        t1.setPadding(dp(8), 0, 0, 0);
        t1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t1);
        if (right != null) r.addView(right);
        return r;
    }

    /** 同 headerRow(int)，但图标由代码直接绘制（base 资源里没有可用的铃铛）。 */
    private LinearLayout headerRow(Drawable iconDrawable, String title, View right) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(this);
        int s = dp(16);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setImageDrawable(iconDrawable);
        r.addView(iv);
        TextView t1 = tv(title, FS_CARD, TITLE, true);
        t1.setPadding(dp(8), 0, 0, 0);
        t1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t1);
        if (right != null) r.addView(right);
        return r;
    }

    /** 标题后紧跟 i 标记，右侧控件仍贴右；用于提醒页样式说明。 */
    private LinearLayout headerRowWithInfo(Drawable iconDrawable, String title, String tip, View right) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(this);
        int s = dp(16);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        iv.setImageDrawable(iconDrawable);
        r.addView(iv);
        TextView t1 = tv(title, FS_CARD, TITLE, true);
        t1.setPadding(dp(8), 0, dp(2), 0);
        r.addView(t1);
        r.addView(infoDot(tip));
        r.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        if (right != null) r.addView(right);
        return r;
    }

    /** 矢量图标（替代原来的 emoji，随主题着色） */
    private ImageView icon(int res, int color, float sizeDp) {
        ImageView iv = new ImageView(this);
        int s = dp(sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        try {
            Drawable d = getResources().getDrawable(res, getTheme());
            if (d != null) {
                d = d.mutate();
                d.setTint(color);
                iv.setImageDrawable(d);
            }
        } catch (Throwable ignored) { }
        return iv;
    }

    /** 圆角 + 水波纹，点击有反馈 */
    private Drawable ripple(int fill, float radius) {
        ColorStateList c = ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x22000000);
        return new RippleDrawable(c, bg(fill, radius), bg(0xFFFFFFFF, radius));
    }

    /** 顶部圆角的按压反馈：用于卡片第一行，避免出现直角灰色矩形。 */
    private Drawable rippleTop(int fill, float radius) {
        ColorStateList c = ColorStateList.valueOf(dark ? 0x33FFFFFF : 0x22000000);
        GradientDrawable mask = bg(0xFFFFFFFF, 0);
        float r = dp(radius);
        mask.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return new RippleDrawable(c, bg(fill, 0), mask);
    }

    /** 无底色行也给它点击反馈 */
    private void pressable(View v) {
        android.util.TypedValue out = new android.util.TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, out, true)) {
            v.setBackgroundResource(out.resourceId);
        }
        v.setClickable(true);
    }

    /** 子 View 在 col 里的纵向位置（用于滚动到嵌套卡片内部的行） */
    private int colTopOf(View v) {
        int y = 0;
        View cur = v;
        while (cur != null && cur != col) {
            y += cur.getTop();
            android.view.ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return y;
    }

    private View divider() {
        View v = new View(this);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.6f)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        v.setLayoutParams(lp);
        v.setBackgroundColor(DIVIDER);
        return v;
    }

    private TextView pill(String text, boolean filled) {
        TextView v = tv(text, FS_ROW, filled ? ACCENT_ON : ACCENT, true);
        v.setPadding(dp(14), dp(6), dp(14), dp(6));
        v.setBackground(bg(filled ? ACCENT : CHIP, R_MINI));
        return v;
    }

    private LinearLayout chipRow(String text) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.addView(pill(text, false));
        return r;
    }

    private EyeSwitch sw(String label, boolean checked,
                         android.widget.CompoundButton.OnCheckedChangeListener l) {
        EyeSwitch s = new EyeSwitch(this, label);
        s.setChecked(checked);
        s.setOnCheckedChangeListener(l);
        return s;
    }

    private EyeSwitch sw(boolean checked,
                         android.widget.CompoundButton.OnCheckedChangeListener l) {
        return sw(null, checked, l);
    }

    /**
     * 主卡标题前的小眼睛：16×16 画布，上下两弧合成杏仁形 + 实心瞳孔。
     * 用 Path 直接画，不走 drawable，省得为一个图标动 resources.arsc。
     */

    /** 长按移除：拿起 → 缩小淡出 → 收拢 */
    private void dropQuietApp(final LinearLayout strip, final View hs, final TextView sub,
                              final String pkg, final View cell) {
        cell.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        Config cc = Config.load(this, null);
        java.util.HashSet<String> set = new java.util.HashSet<>();
        if (cc.whitelist != null) set.addAll(cc.whitelist);
        set.remove(pkg);
        put("whitelist", set);
        sub.setText(set.isEmpty() ? "未选择应用" : (set.size() + " 个应用，前台时不提醒"));
        final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) cell.getLayoutParams();
        final int w0 = lp.width;
        final int m0 = lp.rightMargin;
        cell.animate().scaleX(1.18f).scaleY(1.18f).setDuration(110)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override public void run() {
                        cell.animate().scaleX(0.30f).scaleY(0.30f).alpha(0f)
                                .setDuration(D_FAST).setInterpolator(EXIT)
                                .withEndAction(new Runnable() {
                                    @Override public void run() {
                                        collapseCell(strip, hs, cell, lp, w0, m0);
                                    }
                                }).start();
                    }
                }).start();
    }

    /** 收拢被删图标的宽度与间距，后面的图标补位 */
    private void collapseCell(final LinearLayout strip, final View hs, final View cell,
                              final LinearLayout.LayoutParams lp, final int w0, final int m0) {
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(D_BASE);
        va.setInterpolator(STANDARD);
        va.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                float t = (float) a.getAnimatedValue();
                lp.width = Math.round(w0 * (1f - t));
                lp.rightMargin = Math.round(m0 * (1f - t));
                cell.requestLayout();
            }
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                strip.removeView(cell);
                if (strip.getChildCount() == 0) hs.setVisibility(View.GONE);
            }
        });
        va.start();
    }

    /** 免打扰页的图标条：原生横滑 + 边缘阻尼回弹（只做展示，长按移除） */
    private class DndStrip extends android.widget.HorizontalScrollView {
        private float over;
        private float lastX;
        private float touchStartX;
        private boolean moved;

        DndStrip(android.content.Context c) {
            super(c);
            setHorizontalScrollBarEnabled(false);
            setOverScrollMode(View.OVER_SCROLL_NEVER);
            setClipChildren(false);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            View kid = getChildCount() > 0 ? getChildAt(0) : null;
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    touchStartX = lastX;
                    moved = false;
                    over = 0f;
                    break;
                case android.view.MotionEvent.ACTION_MOVE: {
                    if (kid == null) break;
                    float x = e.getX();
                    float dx = x - lastX;
                    lastX = x;
                    if (Math.abs(x - touchStartX) > dp(4)) moved = true;
                    int max = kid.getWidth() - getWidth();
                    boolean atStart = getScrollX() <= 0;
                    boolean atEnd = max > 0 && getScrollX() >= max;
                    if ((atStart && dx > 0) || (atEnd && dx < 0)) {
                        float lim = dp(76);
                        over += dx * 0.42f;
                        if (over > lim) over = lim + (over - lim) * 0.35f;
                        if (over < -lim) over = -lim + (over + lim) * 0.35f;
                        kid.setTranslationX(over);
                    }
                    break;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (kid != null && Math.abs(over) > 0.5f) springBack(kid);
                    over = 0f;
                    break;
            }
            return super.onTouchEvent(e);
        }

        private void springBack(final View kid) {
            final float from = kid.getTranslationX();
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(from, 0f);
            va.setDuration(320);
            va.setInterpolator(new android.view.animation.OvershootInterpolator(1.6f));
            va.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                    kid.setTranslationX((float) a.getAnimatedValue());
                }
            });
            va.start();
        }
    }

    private class EyeGlyph extends View {
        private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path eye = new Path();
        private final float unit;
        private final float pupil;

        EyeGlyph(Context c) {
            super(c);
            unit = dp(16);
            pupil = unit * 0.145f;
            arcPaint.setStyle(Paint.Style.STROKE);
            arcPaint.setStrokeWidth(dp(1.35f));
            arcPaint.setStrokeCap(Paint.Cap.ROUND);
            arcPaint.setStrokeJoin(Paint.Join.ROUND);
            arcPaint.setColor(TITLE);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(TITLE);
            eye.moveTo(unit * 0.10f, unit * 0.50f);
            eye.cubicTo(unit * 0.29f, unit * 0.22f, unit * 0.71f, unit * 0.22f, unit * 0.90f, unit * 0.50f);
            eye.cubicTo(unit * 0.71f, unit * 0.78f, unit * 0.29f, unit * 0.78f, unit * 0.10f, unit * 0.50f);
            eye.close();
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension((int) Math.ceil(unit), (int) Math.ceil(unit));
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawPath(eye, arcPaint);
            canvas.drawCircle(unit * 0.5f, unit * 0.5f, pupil, dotPaint);
        }
    }

    /**
     * 统一开关：轨道负责表达开/关，滑块只负责“可操作”。
     * 不用阴影/渐变，避免在设置页里抢眼。
     */
    private class EyeSwitch extends android.widget.CompoundButton {
        private static final int TRACK_W_DP = 36;
        private static final int TRACK_H_DP = 22;
        private static final int VIEW_W_DP = 44;
        private static final int VIEW_H_DP = 44;
        private static final long STATE_MS = D_FAST;   // 与动效令牌同一档
        private static final long PRESS_MS = D_TAP;    // 跟手，不随节拍缩放

        private final int trackOff = TRACK;
        private final int trackOn = ACCENT;
        private final int thumbOff = dark ? BODY : SOFT;
        private final int thumbOn = ACCENT_ON;
        private final int borderColor = DIVIDER;

        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();

        private float fraction;
        private float press;
        private ValueAnimator stateAnim;
        private ValueAnimator pressAnim;

        EyeSwitch(Context c, String label) {
            super(c);
            setWillNotDraw(false);
            setButtonDrawable(null);
            setBackground(null);
            setText(null);
            setGravity(Gravity.CENTER);
            setPadding(0, 0, 0, 0);
            setMinWidth(0);
            setMinimumWidth(0);
            setMinHeight(0);
            setMinimumHeight(0);
            setClickable(true);
            setFocusable(true);
            setContentDescription(label);
            fraction = isChecked() ? 1f : 0f;
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dp(1));
        }

        @Override public void setChecked(boolean checked) {
            boolean was = isChecked();
            super.setChecked(checked);
            boolean now = isChecked();
            float target = now ? 1f : 0f;
            if (was == now) {
                if (!isAttachedToWindow()) {
                    cancelStateAnim();
                    fraction = target;
                    invalidate();
                }
                return;
            }
            if (isAttachedToWindow() && animatorsEnabled()) {
                animateState(target);
            } else {
                cancelStateAnim();
                fraction = target;
                invalidate();
            }
        }

        private boolean animatorsEnabled() {
            return android.animation.ValueAnimator.areAnimatorsEnabled();
        }

        private void animateState(float target) {
            cancelStateAnim();
            stateAnim = android.animation.ValueAnimator.ofFloat(fraction, target);
            stateAnim.setDuration(STATE_MS);
            stateAnim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
            stateAnim.addUpdateListener(a -> {
                fraction = (float) a.getAnimatedValue();
                invalidate();
            });
            stateAnim.start();
        }

        private void cancelStateAnim() {
            if (stateAnim != null) {
                stateAnim.cancel();
                stateAnim = null;
            }
        }

        private void animatePress(float target) {
            if (pressAnim != null) pressAnim.cancel();
            if (!isAttachedToWindow() || !animatorsEnabled()) {
                press = target;
                invalidate();
                return;
            }
            pressAnim = android.animation.ValueAnimator.ofFloat(press, target);
            pressAnim.setDuration(PRESS_MS);
            pressAnim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
            pressAnim.addUpdateListener(a -> {
                press = (float) a.getAnimatedValue();
                invalidate();
            });
            pressAnim.start();
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            if (isAttachedToWindow()) {
                animatePress(isPressed() && isEnabled() ? 1f : 0f);
            }
        }

        @Override public CharSequence getAccessibilityClassName() {
            return android.widget.Switch.class.getName();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(
                    resolveSize(dp(VIEW_W_DP), widthMeasureSpec),
                    resolveSize(dp(VIEW_H_DP), heightMeasureSpec));
        }

        private int mix(int a, int b, float t) {
            int alpha = Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t);
            int red = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
            int green = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
            int blue = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
            return Color.argb(alpha, red, green, blue);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = Math.min(getWidth(), dp(TRACK_W_DP));
            float h = dp(TRACK_H_DP);
            float left = (getWidth() - w) / 2f;
            float top = (getHeight() - h) / 2f;
            trackRect.set(left, top, left + w, top + h);

            float f = fraction;
            fillPaint.setColor(mix(trackOff, trackOn, f));
            canvas.drawRoundRect(trackRect, h / 2f, h / 2f, fillPaint);

            if (f < 0.99f) {
                borderPaint.setColor(borderColor);
                borderPaint.setAlpha(Math.round(Color.alpha(borderColor) * (1f - f)));
                float inset = dp(0.5f);
                RectF border = new RectF(trackRect);
                border.inset(inset, inset);
                canvas.drawRoundRect(border, h / 2f - inset, h / 2f - inset, borderPaint);
            }

            float thumbR = h / 2f - dp(3);
            float travel = w - h;
            float cx = left + h / 2f + travel * f;
            float cy = top + h / 2f;
            float scale = 1f - 0.06f * press;
            thumbPaint.setColor(mix(thumbOff, thumbOn, f));
            canvas.drawCircle(cx, cy, thumbR * scale, thumbPaint);
        }

        @Override protected void onDetachedFromWindow() {
            cancelStateAnim();
            if (pressAnim != null) {
                pressAnim.cancel();
                pressAnim = null;
            }
            super.onDetachedFromWindow();
        }
    }

    private Button plainBtn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13.5f);
        b.setTextColor(ACCENT);
        b.setBackground(bg(SOFT, R_BOX));
        b.setPadding(dp(12), dp(2), dp(12), dp(2));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setOnClickListener(l);
        return b;
    }

    /** 两列小标题+数值（对齐面板「节奏」卡） */
    private LinearLayout twoCols(String l1, String v1, String l2, String v2) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(2));

        LinearLayout a = new LinearLayout(this);
        a.setOrientation(LinearLayout.VERTICAL);
        a.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        a.addView(tv(l1, FS_BODY_S, BODY, false));
        a.addView(tv(v1, FS_PAGE, TITLE, false));
        row.addView(a);

        LinearLayout b2 = new LinearLayout(this);
        b2.setOrientation(LinearLayout.VERTICAL);
        b2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        b2.addView(tv(l2, FS_BODY_S, BODY, false));
        b2.addView(tv(v2, FS_PAGE, TITLE, false));
        row.addView(b2);
        return row;
    }

    /** 间隔 10s~2h：一分钟内每下 10 秒，之后每下 1 分钟 */
    private static int intervalStep(int sec) { return sec < 60 ? 10 : 60; }

    /** 休息 5~300 秒：一分钟内每下 5 秒，之后每下 15 秒 */
    private static int breakStep(int sec) { return sec < 60 ? 5 : 15; }

    /** 改间隔即时生效：只写这三个设置键，再按新节奏重排下一次提醒 */
    private void applyInterval(int sec) {
        int iv = Math.max(10, sec);
        // 休息中：nextAt 没有意义（间隔从休息结束才算），写进去会重新引入
        // 「休息里也在倒计时」这个病。只落节奏值，排期交给 onFinish。
        if (Overlay.get().isShowing()) {
            put("intervalSec", iv, "interval", Math.max(1, iv / 60));
            return;
        }
        long next = System.currentTimeMillis() + iv * 1000L;
        put("intervalSec", iv, "interval", Math.max(1, iv / 60), "lastTick", 0L, "nextAt", next);
        if (Config.load(this, null).enabled) Scheduler.schedule(this, next);
    }

    /** 秒数转「5 分钟 / 20 秒 / 1 分 30 秒 / 2 小时 10 分」，替代易混淆的 5:00 */
    private String durText(int sec) {
        int s = Math.max(0, sec);
        if (s >= 3600) {
            int h = s / 3600, m = (s % 3600) / 60;
            return m == 0 ? h + " 小时" : h + " 小时 " + m + " 分";
        }
        if (s >= 60) {
            int m = s / 60, r = s % 60;
            return r == 0 ? m + " 分钟" : m + " 分 " + r + " 秒";
        }
        return s + " 秒";
    }

    /**
     * 节奏卡片：间隔、休息各占一整行（标签在左、− 值 + 在右），
     * 数值按长度自动缩字号，长时不会折行也不会把 + 挤出屏幕。
     */
    private LinearLayout stepperRow(final int intervalSec, final int breakSec) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // ---- 间隔
        final int[] iv = {Math.max(ReminderService.INT_MIN, Math.min(ReminderService.INT_MAX, intervalSec))};
        final TextView iLabel = tv("间隔", FS_ROW, BODY, false);
        final TextView iVal = tv("", FS_VALUE, TITLE, false);
        iVal.setFontFeatureSettings("tnum");
        final Runnable iShow = new Runnable() {
            @Override public void run() {
                int tier = Util.durTier(iv[0]);
                iLabel.setText("间隔");
                String t = durText(iv[0]);
                iVal.setText(t);
                iVal.setTextSize(t.length() >= 8 ? 17 : (t.length() >= 7 ? 19 : 22));
            }
        };
        final Runnable iCommit = new Runnable() {
            @Override public void run() {
                try {
                    applyInterval(iv[0]);
                    render();
                    ReminderService.start(MainActivity.this);
                } catch (Throwable t) { android.util.Log.w("eyecare", "interval commit", t); }
            }
        };
        iShow.run();
        TextView iMinus = miniBtn("−", null);
        bindHold(iMinus, new HoldStep() {
            @Override public boolean run() {
                int nv = Math.max(ReminderService.INT_MIN, iv[0] - tierStep(iv[0]));
                if (nv == iv[0]) return false;
                iv[0] = nv; iShow.run(); return true;
            }
        }, iCommit);
        TextView iPlus = miniBtn("+", null);
        bindHold(iPlus, new HoldStep() {
            @Override public boolean run() {
                int nv = Math.min(ReminderService.INT_MAX, iv[0] + tierStep(iv[0]));
                if (nv == iv[0]) return false;
                iv[0] = nv; iShow.run(); return true;
            }
        }, iCommit);
        iVal.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickTime(true, iv[0]); }
        });
        wrap.addView(metricRow(iLabel, iMinus, iVal, iPlus, 10));

        // ---- 休息
        final int[] bv = {Math.max(ReminderService.BK_MIN, Math.min(ReminderService.BK_MAX, breakSec))};
        final TextView bLabel = tv("休息", FS_ROW, BODY, false);
        final TextView bVal = tv("", FS_VALUE, TITLE, false);
        bVal.setFontFeatureSettings("tnum");
        final Runnable bShow = new Runnable() {
            @Override public void run() {
                int tier = Util.durTier(bv[0]);
                bLabel.setText("休息");
                String t = durText(bv[0]);
                bVal.setText(t);
                bVal.setTextSize(t.length() >= 8 ? 17 : (t.length() >= 7 ? 19 : 22));
            }
        };
        final Runnable bCommit = new Runnable() {
            @Override public void run() {
                try {
                    put("breakSec", bv[0]);
                    render();
                    ReminderService.start(MainActivity.this);
                } catch (Throwable t) { android.util.Log.w("eyecare", "break commit", t); }
            }
        };
        bShow.run();
        TextView bMinus = miniBtn("−", null);
        bindHold(bMinus, new HoldStep() {
            @Override public boolean run() {
                int nv = Math.max(ReminderService.BK_MIN, bv[0] - tierStep(bv[0]));
                if (nv == bv[0]) return false;
                bv[0] = nv; bShow.run(); return true;
            }
        }, bCommit);
        TextView bPlus = miniBtn("+", null);
        bindHold(bPlus, new HoldStep() {
            @Override public boolean run() {
                int nv = Math.min(ReminderService.BK_MAX, bv[0] + tierStep(bv[0]));
                if (nv == bv[0]) return false;
                bv[0] = nv; bShow.run(); return true;
            }
        }, bCommit);
        bVal.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickTime(false, bv[0]); }
        });
        wrap.addView(metricRow(bLabel, bMinus, bVal, bPlus, 22));
        return wrap;
    }

    /** 一行：左侧标签占满剩余宽度，右侧 − 值 + 靠右成组 */
    private LinearLayout metricRow(TextView label, View minus, TextView value, View plus) {
        return metricRow(label, minus, value, plus, 10);
    }

    private LinearLayout metricRow(TextView label, View minus, TextView value, View plus, int topPad) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(topPad), 0, 0);
        label.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(10);
        vlp.rightMargin = dp(10);
        value.setLayoutParams(vlp);
        value.setSingleLine(true);
        row.addView(minus);
        row.addView(value);
        row.addView(plus);
        return row;
    }

    /** 时/分/秒三个可滑动滚轮选时间；不再自由输入，杜绝乱填 */
    private void pickTime(final boolean isInterval, final int cur) {
        final int min = isInterval ? ReminderService.INT_MIN : ReminderService.BK_MIN;
        final int max = isInterval ? ReminderService.INT_MAX : ReminderService.BK_MAX;
        final int hMax = max / 3600;

        FrameLayout ph = new FrameLayout(this);
        ph.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(16), dp(16), dp(12));
        box.setBackground(bg(CARD, R_DIALOG));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final android.widget.NumberPicker hP = wheel(0, hMax, cur / 3600);
        final android.widget.NumberPicker mP = wheel(0, 59, (cur % 3600) / 60);
        final android.widget.NumberPicker sP = wheel(0, 59, cur % 60);
        row.addView(wheelCol(hP, "时"));
        row.addView(wheelCol(mP, "分"));
        row.addView(wheelCol(sP, "秒"));
        TextView title = tv(isInterval ? "间隔" : "休息", FS_HERO, TITLE, true);
        box.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(row);

        TextView hint = tv("范围 " + Util.durBrief(min) + " ~ " + Util.durBrief(max), FS_BODY_S, BODY, false);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(8), dp(8), dp(8), 0);
        box.addView(hint);

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(12), 0, 0);
        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(ripple(CHIP, R_PILL));
        TextView ok = tv("确定", FS_TITLE, ACCENT_ON, true);
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(ripple(ACCENT, R_PILL));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(84), dp(42));
        foot.addView(cancel, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(dp(84), dp(42));
        blp2.leftMargin = dp(10);
        foot.addView(ok, blp2);
        box.addView(foot);

        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                long sec = (long) hP.getValue() * 3600 + mP.getValue() * 60L + sP.getValue();
                // 越界不退回原值：向上夹到最大值、向下夹到最小值
                if (sec < min) sec = min;
                if (sec > max) sec = max;
                if (isInterval) applyInterval((int) sec);
                else put("breakSec", (int) sec);
                overlayCloseTop();
                render();
                ReminderService.start(MainActivity.this);
            }
        });

        ph.addView(box, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.9f, 420), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        overlayShowPage(ph, false, null, isInterval ? "dur:1" : "dur:0");
    }

    private android.widget.NumberPicker wheel(int min, int max, int value) {
        // 滚轮数字的颜色由系统主题决定：深色模式 / Material You 动态色下会变成近白色 + 橙色，
        // 落在本页浅色卡片上几乎看不清。这里固定用同色系的 Material 主题起底，再自己刷颜色。
        int th = dark ? android.R.style.Theme_Material : android.R.style.Theme_Material_Light;
        android.widget.NumberPicker p = new android.widget.NumberPicker(
                new android.view.ContextThemeWrapper(this, th));
        p.setMinValue(min);
        p.setMaxValue(max);
        p.setValue(Math.max(min, Math.min(max, value)));
        p.setWrapSelectorWheel(false);
        p.setFormatter(new android.widget.NumberPicker.Formatter() {
            @Override public String format(int v) { return v < 10 ? "0" + v : String.valueOf(v); }
        });
        p.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        wheelInk(p);
        // 部分 ROM 在首次布局后才换掉内部画笔，挂载后再刷一遍
        p.post(new Runnable() {
            @Override public void run() { wheelInk(p); }
        });
        return p;
    }

    /**
     * 滚轮文字配色：中间可编辑的 EditText 与其余行共用的画笔，统一成本页标题色 + 加粗。
     * 只改配色和字号，不动取值/滚动逻辑；反射拿不到画笔时仍保留主题色，不影响选择器可用。
     */
    private void wheelInk(android.widget.NumberPicker p) {
        if (p == null) return;
        final float px = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, 22f, getResources().getDisplayMetrics());
        try {
            java.lang.reflect.Field f = android.widget.NumberPicker.class
                    .getDeclaredField("mSelectorWheelPaint");
            f.setAccessible(true);
            Object o = f.get(p);
            if (o instanceof android.graphics.Paint) {
                android.graphics.Paint paint = (android.graphics.Paint) o;
                paint.setColor(TITLE);
                paint.setFakeBoldText(true);
                paint.setTextSize(px);
            }
        } catch (Throwable ignored) {
            // 拿不到画笔就只靠下面的 EditText 上色
        }
        for (int i = 0; i < p.getChildCount(); i++) {
            android.view.View c = p.getChildAt(i);
            if (c instanceof android.widget.EditText) {
                android.widget.EditText e = (android.widget.EditText) c;
                e.setTextColor(TITLE);
                e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
                e.setTypeface(null, Typeface.BOLD);
                e.setBackground(null);
                e.setGravity(Gravity.CENTER);
                e.setPadding(0, 0, 0, 0);
            }
        }
        p.invalidate();
    }

    private LinearLayout wheelCol(android.widget.NumberPicker p, String label) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // 给滚轮固定高度：只露 3 行，行距拉开，数字不挤在一起。
        // 横屏/分屏时别把确认按钮挤出屏幕：屏高不够就收紧滚轮，至少留 300dp 给标题和按钮。
        int wh = Math.max(dp(96), Math.min(dp(150), Ui.hPx(this) - dp(300)));
        p.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, wh));
        col.addView(p);
        TextView t = tv(label, FS_LABEL, TITLE, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(2), 0, 0);
        col.addView(t);
        return col;
    }

    /** 步长跟显示单位一致：秒 1 / 分 60 / 时 3600 */
    private static int tierStep(int sec) { return ReminderService.stepFor(sec); }

    /** 长按连发用：返回 false 表示这一下没改变（到边界了），调停 */
    private interface HoldStep { boolean run(); }

    /**
     * 按下即走一步，长按 400ms 后连发，越按越快；抬手收尾一次（保存/重排）。
     * 保护：到边界即停、控件被重绘掉即停、收尾只执行一次且吞异常。
     */
    private void bindHold(final View btn, final HoldStep step, final Runnable commit) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        final boolean[] done = {false};
        btn.setOnTouchListener(new android.view.View.OnTouchListener() {
            private int count;
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        if (done[0]) return true;
                        count = 0;
                        step.run();
                        tick[0] = new Runnable() {
                            @Override public void run() {
                                if (!v.isAttachedToWindow() || count > 600) return;
                                count++;
                                if (!step.run()) return;      // 到边界：彻底停表
                                long delay = count < 6 ? 110 : (count < 16 ? 55 : 30);
                                h.postDelayed(this, delay);
                            }
                        };
                        h.postDelayed(tick[0], 400);
                        v.setPressed(true);
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        h.removeCallbacks(tick[0]);
                        v.setPressed(false);
                        v.performClick();
                        if (!done[0]) {
                            done[0] = true;
                            try { commit.run(); }
                            catch (Throwable t) { android.util.Log.w("eyecare", "step commit", t); }
                        }
                        return true;
                    default:
                        return false;
                }
            }
        });
        btn.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { h.removeCallbacks(tick[0]); }
        });
    }

    private TextView miniBtn(String text, View.OnClickListener l) {
        TextView v = tv(text, FS_HEAD_S, ACCENT, true);
        v.setGravity(Gravity.CENTER);
        // 热区从 30dp 提到 38dp：手指容易点中，视觉上也不突兀
        v.setWidth(dp(38));
        v.setHeight(dp(38));
        v.setBackground(ripple(SOFT, R_BOX));
        v.setOnClickListener(l);
        return v;
    }

    /** 节奏三档：办公 40/40、日常 20/20、高强度 10/20；自定义值不强行归类。 */
    private LinearLayout rhythmPresetRow(final Config cfg) {
        String[] names = {"办公", "日常", "高强度"};
        int[][] presets = {{2400, 40}, {1200, 20}, {600, 20}};
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < names.length; i++) {
            final int iv = presets[i][0];
            final int bk = presets[i][1];
            boolean on = cfg.interval == iv && cfg.breakSec == bk;
            TextView ch = tv(names[i], FS_DIAG, on ? ACCENT_ON : BODY, true);
            ch.setPadding(dp(8), dp(4), dp(8), dp(4));
            ch.setBackground(ripple(on ? ACCENT : CHIP, R_TIGHT));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(4);
            ch.setLayoutParams(lp);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        put("breakSec", bk);
                        applyInterval(iv);
                        ReminderService.start(MainActivity.this);
                        render();
                    } catch (Throwable t) {
                        android.util.Log.w("eyecare", "rhythm preset", t);
                    }
                }
            });
            row.addView(ch);
        }
        return row;
    }

    /** 分段控件：全屏提醒 / 通知提醒 */
    private LinearLayout segmented(final String mode) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setBackground(bg(SOFT, R_MINI));
        wrap.setPadding(dp(3), dp(3), dp(3), dp(3));
        wrap.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        String[] names = {"全屏提醒", "通知提醒"};
        String[] values = {"overlay", "notify"};
        for (int i = 0; i < names.length; i++) {
            final String val = values[i];
            boolean on = val.equals(mode);
            TextView seg = tv(names[i], FS_TITLE, on ? ACCENT_ON : BODY, true);
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(0, dp(8), 0, dp(8));
            seg.setBackground(ripple(on ? ACCENT : (dark ? CARD : Color.TRANSPARENT), R_PILL));
            seg.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            seg.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    put("mode", val);
                    // 从通知模式切回全屏时补一次能力检测，避免卡片一直停在“正在检测…”
                    if ("overlay".equals(val)) refreshMediaCapability(false);
                    render();
                }
            });
            wrap.addView(seg);
        }
        return wrap;
    }

    /** 可折叠行（iconRes 传 0 表示无图标） */
    private LinearLayout foldHeader(int iconRes, String title, final boolean expanded, final int kind) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(10), 0, dp(10));
        if (iconRes != 0) r.addView(icon(iconRes, BODY, 16));
        TextView t1 = tv(title, FS_TITLE, TITLE, true);
        if (iconRes != 0) t1.setPadding(dp(8), 0, 0, 0);
        t1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t1);
        r.addView(icon(expanded ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down, BODY, 18));
        pressable(r);
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (kind == 1) showAllHistory = !showAllHistory;
                else if (kind == 2) showCopy = !showCopy;
                else if (kind == 4) showPerm = !showPerm;
                else showAdv = !showAdv;
                render();
            }
        });
        return r;
    }

    // ---------- 渲染 ----------
    /** 状态行每秒自己走：倒计时是活数据，不该停在打开页面那一刻 */
    /** 上一秒浮窗是否在显示：由显示→消失，说明一次休息刚结束，整页刷一次（状态行 + 今日总和） */
    private boolean lastOverlayShowing;
    private final Runnable uiTick = new Runnable() {
        @Override public void run() {
            try {
                refreshStatus();
                boolean showing = Overlay.get().isShowing();
                if (lastOverlayShowing && !showing && !uiBusy && !overlayHasPage()) {
                    lastOverlayShowing = false;
                    render();                // 休息刚结束：这一页的「下次提醒」「共 N 次 · 今天休息 X」都过期了
                } else {
                    lastOverlayShowing = showing;
                }
            } catch (Throwable t) {
                // 一次重绘失败不能把这一秒一跳的刷新链打断（否则状态行永远停在旧值）
                android.util.Log.w("eyecare-ui", "uiTick", t);
            } finally {
                uiH.postDelayed(this, 1000L);
            }
        }
    };

    private static final int REQ_PICK_BG = 0x91;
    private static final int REQ_PICK_FONT = 0x92;
    /** 从文件导入字体时，导入完成后要应用到哪个元素（0 数字 / 1 标题 / 2 文案） */
    private int fontPickKind = 1;
    /** 字体页的「原地刷新」：重新填列表，不重建页面也不关栈 */
    private Runnable fontPageRefresh;
    private static final String BG_FILE = "breakbg.jpg";
    private static final String BG_TMP = "breakbg_preview.jpg";

    private void pickBgImage() {
        try {
            uiBusy = true;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);   // 一次可以选多张，逐张预览
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_BG);
        } catch (Throwable t) {
            try {
                Intent fb = new Intent(Intent.ACTION_GET_CONTENT);
                fb.setType("image/*");
                fb.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                fb.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(fb, REQ_PICK_BG);
            } catch (Throwable t2) {
                uiBusy = false;
                Toast.makeText(this, "没有可用的相册", Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** 打开系统文件选择器挑字体文件（ttf/otf 的 mime 各家不一，这里放开再按后缀和后端校验） */
    private void pickFontFile() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "font/ttf", "font/otf", "application/x-font-ttf",
                    "application/x-font-opentype", "application/octet-stream"});
            startActivityForResult(i, REQ_PICK_FONT);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的文件管理器", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 把选中的字体文件复制进 files/fonts 并应用到当前元素。
     * 复制完必须真的解析一次（Typeface.createFromFile），
     * 否则用户随手选个别的文件进来，列表里会多一个永远渲染不出来的空条目。
     */
    private void importFontFile(final android.net.Uri uri) {
        if (uri == null) return;
        final int kind = fontPickKind;
        String show = null;
        long size = -1;          // -1 = 提供方没给大小，当未知，别拦
        try {
            android.database.Cursor cu = getContentResolver().query(uri, null, null, null, null);
            if (cu != null) {
                int ci = cu.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                int si = cu.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (cu.moveToFirst()) {
                    if (ci >= 0) show = cu.getString(ci);
                    if (si >= 0 && !cu.isNull(si)) size = cu.getLong(si);
                }
                cu.close();
            }
        } catch (Throwable ignored) { }
        // 用户随手选个视频进来，全量拷进内部存储能把剩余空间写完；开线程之前先按声明大小拦一道
        if (size > 30L * 1024 * 1024) {
            Toast.makeText(this, "字体文件太大（超过 30MB）", Toast.LENGTH_SHORT).show();
            return;
        }
        String base = stripFontExt(show);
        base = base == null ? "" : base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (base.isEmpty()) base = "imported";
        String low = (show == null ? "" : show.toLowerCase(java.util.Locale.US));
        final String fileName = base + (low.endsWith(".otf") ? ".otf" : ".ttf");
        Toast.makeText(this, "正在导入…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean valid = false;
                final java.io.File dst = new java.io.File(Fonts.dir(MainActivity.this), fileName);
                // 先落 .part：校验没过时只删临时文件，列表里不会冒出永远渲染不出来的死条目，
                // 也不会出现"名字占着位置但文件是半个"的状态
                final java.io.File part = new java.io.File(dst.getAbsolutePath() + ".part");
                try {
                    java.io.InputStream in = getContentResolver().openInputStream(uri);
                    if (in != null) {
                        java.io.FileOutputStream fos = new java.io.FileOutputStream(part);
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                        fos.close();
                        in.close();
                        // 后缀不对的文件也接受，但必须是能被系统解析的字体
                        android.graphics.Typeface tf = android.graphics.Typeface.createFromFile(part);
                        valid = tf != null && part.length() > 20000;
                    }
                } catch (Throwable ignored) { }
                boolean ok = valid;
                // 同名旧文件先删掉：rename 到已存在的目标在个别文件系统上会直接失败
                if (ok && dst.exists() && !dst.delete()) ok = false;
                if (ok) ok = part.renameTo(dst);
                if (!ok) {
                    try { part.delete(); } catch (Throwable ignored) { }
                }
                final boolean done = ok;
                final boolean wasValid = valid;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!done) {
                            Toast.makeText(MainActivity.this,
                                    wasValid ? "字体保存失败，请检查剩余空间" : "这不是有效的字体文件",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Fonts.forget("file:" + fileName);
                        applyFont(kind, "file:" + fileName);
                        Toast.makeText(MainActivity.this,
                                "已导入并应用：" + fontDisplayName(fileName),
                                Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "font-import").start();
    }


    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) {
            if (!overlayHasPage()) uiBusy = false;
            return;
        }
        if (req == REQ_PICK_FONT) { importFontFile(data.getData()); return; }
        if (req != REQ_PICK_BG) return;
        uiBusy = true;
        final java.util.List<android.net.Uri> uris = new java.util.ArrayList<>();
        try {
            android.content.ClipData cd = data.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    android.content.ClipData.Item it = cd.getItemAt(i);
                    if (it != null && it.getUri() != null) uris.add(it.getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
        } catch (Throwable ignored) { }
        if (uris.isEmpty()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                final java.io.File tmp0 = new java.io.File(getFilesDir(), BG_TMP);
                final boolean ok = BgStore.saveOriginal(MainActivity.this, uris.get(0), tmp0);
                final int dup = ok && uris.size() == 1
                        ? BgDedup.findDuplicate(BgStore.list(MainActivity.this), tmp0) : -1;
                if (ok) {
                    // 预热：预览期间把现有图的哈希算好，点「应用」时不卡主线程
                    new Thread(new Runnable() {
                        @Override public void run() { BgDedup.warm(BgStore.list(MainActivity.this)); }
                    }).start();
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (ok && dup >= 0) {
                            uiBusy = false;
                            Toast.makeText(MainActivity.this,
                                    "这张已经添加过了（第 " + dup + " 张）", Toast.LENGTH_SHORT).show();
                        } else if (ok) {
                            showBgPreview(uris, 0);
                        } else {
                            if (!overlayHasPage()) uiBusy = false;
                            // 失败原因分清楚：老系统是解不了 HEIC/AVIF，不是图坏了
                            Toast.makeText(MainActivity.this, bgFailMsg(uris.get(0)),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    /**
     * 导入失败的原因：老系统上 HEIC/AVIF 是解码器不支持，不是"图片坏了"。
     * BgStore.saveOriginal() 走 BitmapFactory，能解的格式随系统版本变
     * （HEIC 要 28+、AVIF 要 31+），这里按 MIME 先判一次，别让用户以为文件坏了。
     * 判断只做提示用，不影响任何解码行为。
     */
    private String bgFailMsg(android.net.Uri uri) {
        String mime = null;
        if (uri != null) {
            try {
                mime = getContentResolver().getType(uri);   // 只有 content:// 才查得到
            } catch (Throwable ignored) { }
            if (mime == null) mime = uri.getLastPathSegment();   // 拿不到类型就看扩展名兜底
        }
        String s = mime == null ? "" : mime.toLowerCase();
        if (s.contains("heic") || s.contains("heif")
                || s.contains("avif") || s.contains("dng")) {
            return "这台设备解不了 HEIC/AVIF，先转成 JPG 或截图再导入";
        }
        return "图片读取失败";
    }

    /**
     * 预览背景。多选时是一个可翻页的相册：左右箭头或左右滑动切换、可移除单张，
     * 可以一张一张「使用」，也可以「全部使用」把剩下的按各自填充方式一次加入。
     * 填充方式按张记住（fit_<文件名>），不再是一个全局值。
     * 读图与合成全部在后台线程，主线程只做一次 setImageBitmap，切换不再卡。
     */
    private void showBgPreview(final java.util.List<android.net.Uri> uris, final int startIdx) {
        uiBusy = true;

        final java.util.List<android.net.Uri> picks = (uris == null)
                ? new java.util.ArrayList<android.net.Uri>()
                : new java.util.ArrayList<>(uris);
        final java.util.List<String> pickFits = new java.util.ArrayList<>();
        final String startFit = BgRender.COVER;
        for (int i = 0; i < picks.size(); i++) pickFits.add(startFit);
        final int[] idx = {Math.max(0, Math.min(startIdx, Math.max(0, picks.size() - 1)))};
        final int[] token = {0};

        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(SCRIM);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(bg(CARD, R_DIALOG));
        root.setPadding(dp(14), dp(14), dp(14), dp(12));
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.9f, 560), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        holder.addView(root, cardLp);
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        // 这一页只剩一个来路：新导入的图。改现有图直接进排版页，不再经过预览。
        TextView ttl = tv("导入背景", FS_HEAD_S, TITLE, true);
        ttl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        titleRow.addView(ttl);

        final TextView cropBtn = tv("裁剪", FS_CAPTION, ACCENT, false);
        cropBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        cropBtn.setBackground(ripple(CHIP, R_TIGHT));
        LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cblp.rightMargin = dp(6);
        titleRow.addView(cropBtn, cblp);
        final TextView removeBtn = tv("移除这张", FS_CAPTION, Color.parseColor("#C0504D"), false);
        removeBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        removeBtn.setBackground(ripple(CHIP, R_TIGHT));
        titleRow.addView(removeBtn);
        root.addView(titleRow);

        root.addView(tv("仅全屏提醒页生效；卡片模式仅用作头图", FS_CAPTION, BODY, false));
        final TextView seqTv = tv("", FS_CAPTION, ACCENT, false);
        seqTv.setPadding(0, dp(4), 0, 0);
        root.addView(seqTv);

        // 舞台：图 + 左右箭头（叠在图上，不额外占一行）+ 加载提示
        final FrameLayout stage = new FrameLayout(this);
        int scrW = getResources().getDisplayMetrics().widthPixels;
        int scrH = getResources().getDisplayMetrics().heightPixels;
        int availW = Ui.dialogW(this, 0.9f, 560) - dp(28);
        int maxH = (int) (scrH * 0.58f);
        int ih = maxH;
        int iw = (int) (maxH * (float) scrW / scrH);
        if (iw > availW) {
            iw = availW;
            ih = (int) (availW * (float) scrH / scrW);
        }
        LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(iw, ih);
        stageLp.topMargin = dp(12);
        stageLp.leftMargin = Math.max(0, (availW - iw) / 2);
        root.addView(stage, stageLp);

        final ImageView iv = new ImageView(this);
        iv.setBackground(bg(SOFT, R_PILL));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stage.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final TextView loading = tv("加载中…", FS_BODY_S, BODY, false);
        loading.setGravity(Gravity.CENTER);
        loading.setVisibility(View.GONE);
        stage.addView(loading, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final TextView arrowL = tv("‹", FS_HEAD, 0xFFFFFFFF, true);
        arrowL.setGravity(Gravity.CENTER);
        arrowL.setBackground(bg(SCRIM, R_CARD));
        FrameLayout.LayoutParams alL = new FrameLayout.LayoutParams(
                dp(34), dp(34), Gravity.START | Gravity.CENTER_VERTICAL);
        alL.leftMargin = dp(6);
        stage.addView(arrowL, alL);

        final TextView arrowR = tv("›", FS_HEAD, 0xFFFFFFFF, true);
        arrowR.setGravity(Gravity.CENTER);
        arrowR.setBackground(bg(SCRIM, R_CARD));
        FrameLayout.LayoutParams alR = new FrameLayout.LayoutParams(
                dp(34), dp(34), Gravity.END | Gravity.CENTER_VERTICAL);
        alR.rightMargin = dp(6);
        stage.addView(arrowR, alR);

        // 填充方式（每张独立）
        LinearLayout fitRow = new LinearLayout(this);
        fitRow.setOrientation(LinearLayout.HORIZONTAL);
        fitRow.setGravity(Gravity.CENTER_VERTICAL);
        fitRow.setPadding(0, dp(12), 0, 0);
        TextView fitLbl = tv("填充方式", FS_CAPTION, BODY, false);
        fitLbl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fitRow.addView(fitLbl);

        final String[] fits = {BgRender.COVER, BgRender.FIT, BgRender.STRETCH};
        final String[] fitNames = {"填充", "适应", "拉伸"};
        final TextView[] chips = new TextView[fits.length];

        final Runnable[] loadAndPaint = new Runnable[1];
        final Runnable[] repaintOnly = new Runnable[1];

        final TextView[] allBtnH = new TextView[1];   // refreshChrome 里要控制它显不显示
        final Runnable refreshChrome = new Runnable() {
            @Override public void run() {
                int n = picks.size();
                boolean many = n > 1;
                seqTv.setVisibility(many ? View.VISIBLE : View.GONE);
                if (many) seqTv.setText("第 " + (idx[0] + 1) + " / " + n + " 张");
                removeBtn.setVisibility(many ? View.VISIBLE : View.GONE);
                arrowL.setVisibility(many && idx[0] > 0 ? View.VISIBLE : View.INVISIBLE);
                arrowR.setVisibility(many && idx[0] + 1 < n ? View.VISIBLE : View.INVISIBLE);
                // 「全部使用」只对「一次导入多张、后面还有剩下的」有意义
                TextView ab = allBtnH[0];
                if (ab != null) {
                    boolean showAll = (n - idx[0]) > 1;
                    ab.setVisibility(showAll ? View.VISIBLE : View.GONE);
                }
                String cur = pickFits.isEmpty() ? BgRender.COVER : pickFits.get(idx[0]);
                for (int i = 0; i < chips.length; i++) {
                    if (chips[i] == null) continue;
                    boolean on = fits[i].equals(cur);
                    chips[i].setTextColor(on ? ACCENT_ON : BODY);
                    chips[i].setTypeface(null, on ? android.graphics.Typeface.BOLD
                            : android.graphics.Typeface.NORMAL);
                    chips[i].setBackground(ripple(on ? ACCENT : CHIP, R_CHIP));
                }
            }
        };

        // 只重新合成（切填充方式用，不重读原图）
        repaintOnly[0] = new Runnable() {
            @Override public void run() {
                if (pickFits.isEmpty()) return;
                final int my = ++token[0];
                final String fit = pickFits.get(idx[0]);
                loading.setVisibility(View.VISIBLE);
                new Thread(new Runnable() {
                    @Override public void run() {
                        final android.graphics.Bitmap b = composePreview(fit);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (my != token[0]) return;
                                loading.setVisibility(View.GONE);
                                if (b != null) iv.setImageBitmap(b);
                            }
                        });
                    }
                }).start();
            }
        };

        // 裁剪当前这张：裁完写回临时文件，再刷新预览
        cropBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showCropDialog(new Runnable() {
                    @Override public void run() {
                        repaintOnly[0].run();
                    }
                });
            }
        });

        // 切图：后台读原图 + 后台合成，主线程只 setImageBitmap 一次
        loadAndPaint[0] = new Runnable() {
            @Override public void run() {
                if (picks.isEmpty()) return;
                final int my = ++token[0];
                final String fit = pickFits.get(idx[0]);
                // 先把这一张记下来：切页后 idx 会变，失败提示要说对是哪张图
                final android.net.Uri curUri = (idx[0] >= 0
                        && idx[0] < picks.size()) ? picks.get(idx[0]) : null;
                loading.setVisibility(View.VISIBLE);
                new Thread(new Runnable() {
                    @Override public void run() {
                        boolean ok = BgStore.saveOriginal(MainActivity.this, picks.get(idx[0]),
                                    new java.io.File(getFilesDir(), BG_TMP));
                        final android.graphics.Bitmap b = ok ? composePreview(fit) : null;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (my != token[0]) return;
                                loading.setVisibility(View.GONE);
                                if (b != null) {
                                    iv.setImageBitmap(b);
                                } else {
                                    Toast.makeText(MainActivity.this, bgFailMsg(curUri),
                                            Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                }).start();
            }
        };

        final Runnable[] goNext = new Runnable[1];
        final Runnable[] goPrev = new Runnable[1];
        goNext[0] = new Runnable() {
            @Override public void run() {
                if (idx[0] + 1 < picks.size()) {
                    idx[0]++;
                    refreshChrome.run();
                    loadAndPaint[0].run();
                }
            }
        };
        goPrev[0] = new Runnable() {
            @Override public void run() {
                if (idx[0] > 0) {
                    idx[0]--;
                    refreshChrome.run();
                    loadAndPaint[0].run();
                }
            }
        };

        arrowL.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goPrev[0].run(); }
        });
        arrowR.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { goNext[0].run(); }
        });

        // 左右滑也能翻页
        final android.view.GestureDetector gd = new android.view.GestureDetector(this,
                new android.view.GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onFling(android.view.MotionEvent e1, android.view.MotionEvent e2, float vx, float vy) {
                        if (e1 == null || e2 == null) return false;
                        float dx = e2.getX() - e1.getX();
                        if (Math.abs(dx) < dp(40)) return false;
                        if (dx < 0) goNext[0].run(); else goPrev[0].run();
                        return true;
                    }
                });
        stage.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                gd.onTouchEvent(e);
                return true;
            }
        });

        for (int fi = 0; fi < fits.length; fi++) {
            final String mode = fits[fi];
            TextView ch = tv(fitNames[fi], FS_CAPTION, BODY, false);
            ch.setPadding(dp(10), dp(6), dp(10), dp(6));
            ch.setBackground(ripple(CHIP, R_CHIP));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.leftMargin = dp(5);
            ch.setLayoutParams(flp);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (pickFits.isEmpty()) return;
                    pickFits.set(idx[0], mode);
                    refreshChrome.run();
                    repaintOnly[0].run();
                }
            });
            chips[fi] = ch;
            fitRow.addView(ch);
        }
        root.addView(fitRow);

        // 底部：取消 / 全部使用 / 使用这张
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(10), 0, 0);

        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(14), dp(8), dp(14), dp(8));
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new java.io.File(getFilesDir(), BG_TMP).delete();
                overlayCloseTop();
            }
        });
        btns.addView(cancel);

        final TextView allBtn = tv("全部使用", FS_TITLE, BODY, false);
        allBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        allBtn.setBackground(ripple(CHIP, R_ROW));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = dp(8);
        btns.addView(allBtn, alp);
        allBtnH[0] = allBtn;

        final TextView ok = tv("使用这张", FS_TITLE, ACCENT_ON, true);
        ok.setPadding(dp(16), dp(8), dp(16), dp(8));
        ok.setBackground(ripple(ACCENT, R_ROW));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(8);
        btns.addView(ok, olp);
        root.addView(btns);


        // 移除当前这张：不落盘，直接从待选里去掉
        removeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (picks.size() <= 1) return;
                picks.remove(idx[0]);
                pickFits.remove(idx[0]);
                if (idx[0] >= picks.size()) idx[0] = picks.size() - 1;
                refreshChrome.run();
                loadAndPaint[0].run();
            }
        });

        // 用掉当前这张：落盘 + 从待选移除，剩下的继续留在预览里
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final java.io.File tmpNow = new java.io.File(getFilesDir(), BG_TMP);
                int dup = BgDedup.findDuplicate(BgStore.list(MainActivity.this), tmpNow);
                if (dup >= 0) {
                    Toast.makeText(MainActivity.this,
                            "这张已经添加过了（第 " + dup + " 张）", Toast.LENGTH_SHORT).show();
                } else {
                    String name = applyBgPreview(pickFits.get(idx[0]));
                    if (name == null) return;
                }
                picks.remove(idx[0]);
                pickFits.remove(idx[0]);
                if (picks.isEmpty()) {
                    overlayCloseTop();
                    return;
                }
                if (idx[0] >= picks.size()) idx[0] = picks.size() - 1;
                refreshChrome.run();
                loadAndPaint[0].run();
            }
        });

        // 剩下的按各自填充方式一次全部加入
        allBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final java.util.List<android.net.Uri> rest = new java.util.ArrayList<>(picks);
                final java.util.List<String> restFits = new java.util.ArrayList<>(pickFits);
                overlayCloseTop();
                new Thread(new Runnable() {
                    @Override public void run() {
                        int added = 0;
                        int skipped = 0;
                        int failed = 0;
                        // 从第 0 张开始：用过「使用这张」的已经从 picks 里移掉了，
                        // 剩下全是还没落盘的，不能只从当前预览位置往后加。
                        for (int i = 0; i < rest.size(); i++) {
                            java.io.File tmp = new java.io.File(getFilesDir(), BG_TMP);
                            if (!BgStore.saveOriginal(MainActivity.this, rest.get(i), tmp)) {
                                failed++;
                                android.util.Log.w("BgImport", "fail uri=" + rest.get(i));
                                continue;
                            }
                            int dup = BgDedup.findDuplicate(BgStore.list(MainActivity.this), tmp);
                            if (dup >= 0) {
                                skipped++;
                                android.util.Log.i("BgImport", "dup of #" + dup + " uri=" + rest.get(i));
                                continue;
                            }
                            if (applyBgFromTmp(restFits.get(i)) != null) {
                                added++;
                            } else {
                                failed++;
                                android.util.Log.w("BgImport", "rename-fail uri=" + rest.get(i));
                            }
                        }
                        android.util.Log.i("BgImport", "done total=" + rest.size()
                                + " added=" + added + " skipped=" + skipped + " failed=" + failed);
                        final int n = added;
                        final int m = skipped;
                        final int k = failed;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (n == 0 && m == 0 && k == 0) {
                                    Toast.makeText(MainActivity.this, "没有可加入的图片",
                                            Toast.LENGTH_SHORT).show();
                                } else {
                                    StringBuilder sb = new StringBuilder("已加入 ").append(n).append(" 张");
                                    if (m > 0) sb.append("，跳过 ").append(m).append(" 张重复");
                                    if (k > 0) sb.append("，").append(k).append(" 张读取失败");
                                    Toast.makeText(MainActivity.this, sb.toString(),
                                            Toast.LENGTH_LONG).show();
                                }
                                render();
                            }
                        });
                    }
                }).start();
            }
        });

        refreshChrome.run();
        loadAndPaint[0].run();

        overlayShowPage(holder, false, new Runnable() {
            @Override public void run() { uiBusy = false; }
        }, "preview");
    }

    /**
     * 排版编辑器（悬浮式）：
     *  - 数字 / 标题 / 文案 三个元素独立拖动、双指缩放与旋转；
     *  - 控制面板是底部可收起的悬浮层，收起后留一个悬浮球，不挡画面；
     *  - 长按或双击空白处也能收起/展开面板；
     *  - 画布会为面板让出高度，元素拖到底也不会被盖住。
     */
    private int edSel = 0;                    // 0 数字 1 标题 2 文案
    private View edPickCard;                  // 取色浮卡（取色时只留它，面板先收起）
    private FrameLayout[] edBoxes = new FrameLayout[3];

    // ---- 裁剪模式：在排版页里直接裁当前图片（不再有独立的前置裁剪页） ----
    private boolean edCropMode;                    // 是否处于裁剪模式
    private CropView edCropView;                   // 裁剪模式画布
    private android.graphics.Bitmap edCropSrc;     // 进入裁剪时的原图（重置用）
    private android.graphics.Bitmap edCropCur;     // 当前工作位图（旋转后会换）
    private int edCropRatio;                       // 0 自由 1 原始 2 1:1 3 3:4 4 4:3
    private TextView[] edCropChips;                // 裁剪底栏 7 格
    private View edCropTopBar;
    private View edCropBar;
    private LinearLayout edDockRef;
    private int[] edCropBoxVis;                    // 进入前三个元素框的可见性
    private boolean edCropWriting;                 // 正在写文件，防连点
    private android.graphics.drawable.Drawable edCropStageBg; // 进入裁剪前的画布背景，退出时还原
    private Runnable edPlaceAll;
    private Runnable edLook;                  // 重新套用三个元素的字体/大小/颜色
    private String edBg = "";                 // 正在排版的是哪张背景图（"" = 纯色底，走全局默认）
    /** 正在编辑哪一套排版：false 竖屏 / true 横屏（两套各存一份，互不影响） */
    private boolean edLand;
    /** 编辑器页是否已经在 overlay 栈里 */
    private boolean edPushed;
    /** 切层（横竖两套排版互换）已提交、视觉还没套用：等窗口真的转过去再一次性换 */
    private boolean edLayerPending;
    /** 切层前按目标方向预合成的背景层：转屏那一帧直接换上，没有"旧图被拉伸"的过渡帧 */
    private android.graphics.drawable.Drawable edNextBg;
    /** 顶栏那个「横屏/竖屏」按钮：切层后就地改文案与配色，不重建整页 */
    private TextView edOrientBtn;
    /** 顶栏中间那组（换图胶囊 + 横屏）：横屏时整组靠右，把中线让给数字 */
    private LinearLayout edNavWrap;
    /** 换图胶囊里的「N / M」：原地换图时直接改文本，不重建这一页 */
    private TextView edBgNameTv;
    /** 工具栏里的「填充方式」那一格：换图 / 切方向后要跟着显示当前的值 */
    private TextView edFitChip;
    /** 顶栏中间那组胶囊的本体（避让时按它的实际矩形算，而不是按整条 navWrap） */
    private View edNavPill;
    /** 三个元素的文字视图：窗口尺寸变了要重算 maxWidth */
    private TextView[] edEls;
    /** 编辑器画布引用：切填充方式时就地换背景层，不重建整页 */
    private View edStage;
    private PosterFit.Glow edNumGlow;
    private TextView[] edDegTags;              // 三个元素的角度标签，统一收掉用
    // 缩放锚点校正：MOVE 里只设标记，摆位放到 preDraw（layout 之后、绘制之前）
    private boolean edFixPending;
    private int edFixKind, edFixSx, edFixSy;
    private float edFixAx, edFixAy, edFixRot;
    private int edScalingKind = -1;
    // 画布层双指手势（小框上两指很难同时落进框里，所以缩放/旋转在画布任意位置都能用）
    private boolean stagePinch;
    private int stagePinchKind = -1;
    private float spScale0, spRot0, spDist0, spAng0;
    private float stagePinchScale, stagePinchRot;
    private View edGuideV;             // 拖动时的居中辅助竖线
    private float[] edBase = {72f, 18f, 13f}; // 三个元素的基准字号（与全屏页同一套公式）
    private final java.util.HashMap<String, TextView> edVals = new java.util.HashMap<>();
    private final java.util.HashMap<String, android.widget.SeekBar> edBars =
            new java.util.HashMap<>();
    private TextView[] edChips = new TextView[3];
    private TextView edFontNow;
    private View edTopBar;              // 顶栏胶囊（沉浸预览 / 拖动避让用）
    private Boolean edLightTone;        // 当前画布是否浅色工作台（默认背景 + 浅色主题）
    private View edPanelScreen;         // 底部抽屉
    private Runnable edCollapseBody;    // 重建后恢复折叠态
    private Runnable edColorRefresh;    // 刷新色板里「当前生效色」的高亮环
    private Runnable edSubSync;         // 刷新底部单行子条（大小/透明度滑块的状态）
    private TextView edSelChip;         // 底部那个「当前元素」循环开关

    private Runnable edDockAvoid;       // 重新评估「工具条要不要上移」
    private boolean edChromeHidden;     // 是否处于纯净预览（工具条已淡出）

    /**
     * 排版编辑器（无悬浮球版）。
     *  - 顶部胶囊：✕ 退出（有改动先确认）· ‹ 1/N › 换图 · ↺ 重置菜单 · ✓ 完成；
     *  - 底部紧凑抽屉：元素切换 + 竖排 + 大小/透明度/颜色/字体，把手一键折叠成迷你条；
     *  - 画布保持干净：不画任何角部手柄，四角是隐形热区，单指拖动、双指张合缩放/旋转；
     *  - 单击空白 = 纯净预览（工具条淡出），拖动元素时工具条自动压暗让位。
     */
    /**
     * 底部工具条宽度。竖屏屏窄，用 460dp 上限就够；横屏屏很宽，460dp 会横跨大半个屏幕，
     * 左右两侧的元素（尤其竖排文案）必然被压住 —— 横屏收窄到 360dp，避让才有腾挪余地。
     */
    private int dockWidth() {
        int cap = (Ui.wPx(this) > Ui.hPx(this)) ? dp(360) : dp(460);
        return Math.min(Ui.wPx(this) - dp(24), cap);
    }

    /** 填充方式的显示名：工具栏那一格直接用它，和当前值保持一致 */
    private static String fitLabel(String mode) {
        if (BgRender.FIT.equals(mode)) return "适应";
        if (BgRender.STRETCH.equals(mode)) return "拉伸";
        return "填充";
    }

    /** 排版界面里改填充方式：只落 `fit_<文件名>` 并就地换背景层，元素位置/字号/选中框都不动 */
    private void applyEditorFit(String mode) {
        final String name = edBg;
        if (name == null || name.isEmpty() || Config.SOLID.equals(name)) return;
        Config.setFit(this, name, edLand, mode);
        refreshEditorBackdrop();
    }

    /** 就地重建画布的背景层（不碰元素）：换填充方式后调用 */
    private void refreshEditorBackdrop() {
        final View st = edStage;
        final String name = edBg;
        if (st == null || name == null || name.isEmpty() || Config.SOLID.equals(name)) return;
        try {
            java.io.File f = new java.io.File(BgStore.dir(this), name);
            if (!f.exists()) return;
            android.graphics.Bitmap bmp = BgRender.compose(this, f,
                    Config.fitOf(this, name, edLand));
            if (bmp == null) bmp = BgRender.source(this, name);
            if (bmp == null) return;
            android.graphics.drawable.BitmapDrawable bd =
                    new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
            bd.setGravity(Gravity.FILL);
            java.util.List<android.graphics.drawable.Drawable> layers = new java.util.ArrayList<>();
            layers.add(bd);
            if (edNumGlow != null) layers.add(edNumGlow);
            layers.add(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{SCRIM, 0x16000000, 0xB0000000}));
            st.setBackground(new android.graphics.drawable.LayerDrawable(
                    layers.toArray(new android.graphics.drawable.Drawable[0])));
        } catch (Throwable ignored) { }
    }

    /**
     * 按目标方向合成排版画布的背景层（图上 + 数字暗晕 + 压暗渐变）。
     * 传 land 而不是读当前窗口方向：切层前就要在旧方向里把目标方向的那张图合成好，
     * 这样窗口转过去的第一帧直接换上新图，不会出现"旧图被 FILL 拉伸"的过渡帧。
     * 横竖两套的像素尺寸只是宽高互换，所以转屏之前就能算准。
     * 合成失败返回 null —— 调用方保持原背景，绝不置空。
     */
    private android.graphics.drawable.Drawable stageBg(String bg, boolean land,
                                                      PosterFit.Glow glow) {
        try {
            if (bg == null || bg.isEmpty()) return null;
            Config cfg = Config.load(this, bg, land);
            if (!"img".equals(cfg.breakBg)) return null;
            java.io.File f = Config.SOLID.equals(bg) ? BgStore.pick(this, cfg)
                    : new java.io.File(BgStore.dir(this), bg);
            if (f == null || !f.exists()) return null;
            int w = Ui.wPx(this), h = Ui.hPx(this);
            int tw = land ? Math.max(w, h) : Math.min(w, h);
            int th = land ? Math.min(w, h) : Math.max(w, h);
            String fit = Config.SOLID.equals(bg) ? BgRender.COVER : Config.fitOf(this, bg, land);
            android.graphics.Bitmap bmp = BgRender.compose(this, f, fit, tw, th);
            if (bmp == null) bmp = BgRender.source(this, f.getName());
            if (bmp == null) return null;
            android.graphics.drawable.BitmapDrawable bd =
                    new android.graphics.drawable.BitmapDrawable(getResources(), bmp);
            bd.setGravity(Gravity.FILL);
            java.util.List<android.graphics.drawable.Drawable> layers = new java.util.ArrayList<>();
            layers.add(bd);
            if (glow != null) layers.add(glow);
            layers.add(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{SCRIM, 0x16000000, 0xB0000000}));
            return new android.graphics.drawable.LayerDrawable(
                    layers.toArray(new android.graphics.drawable.Drawable[0]));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 按「当前窗口尺寸 + 当前编辑层（edLand）」把编辑器就地重排一遍。
     * 没有一处 remove/add、没有位图解码（背景在切层时已预合成），摆位走 setX/setY
     * 在 draw 之前生效 —— 所以新尺寸的第一帧画出来就是终态，中间没有空窗或错位帧。
     */
    private void edApplyLayout() {
        if (!edOpen || edStage == null) return;
        edScalingKind = -1;                        // 中途转屏：取消进行中的缩放
        if (edNextBg != null) {                    // 目标方向的背景已经合成好了
            edStage.setBackground(edNextBg);
            edNextBg = null;
        }
        // 基准字号取长边/短边，单纯转屏不变；分屏/折叠改变短边时要跟着重算
        Config c = edCfg();
        boolean hasImg = "img".equals(c.breakBg);
        float num = Math.min(hasImg ? 108f : 88f,
                Math.max(Ui.wDp(this), Ui.hDp(this)) * (hasImg ? 0.14f : 0.12f));
        float ttl = Ui.baseTitleSp(this), msg = Ui.baseMsgSp(this);
        if (edBase == null || edBase.length < 3
                || edBase[0] != num || edBase[1] != ttl || edBase[2] != msg) {
            edBase = new float[]{num, ttl, msg};
        }
        if (edEls != null) {
            int maxW = Ui.wPx(this) - dp(24);
            for (TextView t : edEls) if (t != null) t.setMaxWidth(maxW);
        }
        if (edPanelRef != null) {
            ViewGroup.LayoutParams lp = edPanelRef.getLayoutParams();
            if (lp != null) {
                int want = dockWidth();
                if (lp.width != want) {
                    lp.width = want;
                    edPanelRef.setLayoutParams(lp);
                }
            }
        }
        if (edNavWrap != null) {
            // 换图胶囊 + 横屏：横屏靠右、竖屏居中（切方向不重建页面，这里必须同步）
            edNavWrap.setGravity(Ui.wPx(this) > Ui.hPx(this) ? Gravity.END : Gravity.CENTER);
        }
        if (edFitChip != null) {                   // 填充方式是"每张图 × 每个方向"各一份
            edFitChip.setText(fitLabel(Config.fitOf(this, edBg, edLand)));
        }
        if (edOrientBtn != null) {                 // 顶栏按钮跟着当前层走
            edOrientBtn.setText(edLand ? "横屏" : "竖屏");
            edOrientBtn.setTextColor(0xFFFFFFFF);
            edOrientBtn.setBackground(ripple(0xDF181820, R_BOX));   // 亮底取消，只留文字变化
        }
        edLayerPending = false;
        if (edLook != null) edLook.run();          // 重读这一层：文字/字号/颜色/旋转/竖排/显隐
        if (edDockAvoid != null) edDockAvoid.run();
    }

    /** 编辑器画布方向：横屏排版强制横屏、竖屏排版强制竖屏（应用级强制方向盖过系统竖屏锁定） */
    private void applyEditorOrientation(boolean land) {
        try {
            setRequestedOrientation(land
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Throwable ignored) { }
    }

    /**
     * 退出编辑器：**保持你刚才编辑的那一套方向**，别再把窗口钉回竖屏。
     * 横屏编辑退出，主页就是横屏；竖屏编辑退出，主页就是竖屏。
     * 先显式钉一次（部分 ROM 不认 UNSPECIFIED，会停在被强制过的方向上），
     * 过 1.2 秒再交还传感器 —— 那时窗口已经落位，横着拿就还是横屏。
     */
    private void releaseEditorOrientation() {
        final boolean land = edLand;            // 刚编辑的是哪一套，就回哪个方向
        try {
            setRequestedOrientation(land
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } catch (Throwable ignored) { }
        uiH.postDelayed(new Runnable() {
            @Override public void run() {
                if (edOpen) return;          // 期间又进了编辑器：别抢它的方向
                try {
                    setRequestedOrientation(
                            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                } catch (Throwable ignored) { }
            }
        }, 1200);
    }

    /**
     * 切画布方向（横竖两套排版互换）：不再重建整页。
     * 顺序：提交当前那套 → 在旧方向里把目标那套的背景合成好 → 换层 → 钉方向；
     * 窗口真的转过去（onConfigurationChanged）之后再一次性套用视觉。
     * 全程不发延时重建，所以没有"新尺寸 + 旧坐标"和"旧尺寸 + 新坐标"的中介态。
     */
    private void switchEditorLand(final boolean toLand) {
        if (!edOpen) return;
        final String bg = edBg;
        if (edLand == toLand) return;
        Layout.commitEdit(this, bg, edLand);          // 离开的那一套：保留改动
        edLand = toLand;
        Layout.materialize(this, bg, toLand);         // 进入的那一套：先固化成独立的一份
        Layout.beginEdit(this, bg, toLand);           // 再开新事务
        edNextBg = stageBg(bg, toLand, edNumGlow);    // 预合成；失败则沿用旧图，不出现空白
        edLayerPending = true;
        // 窗口已经处在这个方向（系统不会再回调）：直接套用；否则钉方向等转屏回调
        if ((Ui.wPx(this) > Ui.hPx(this)) == toLand) edApplyLayout();
        else applyEditorOrientation(toLand);
    }

    /**
     * 原地换一张背景图继续编辑：页面不重建、窗口方向不动、overlay 不进不出。
     * 旧做法是「关页 → 重开」，中途 onHide 会把方向钉回竖屏，重开又钉横屏 ——
     * 横屏下换图就会看到 横→竖→横 加一次背景拉伸。
     */
    private void switchEditorBg(String nx) {
        if (!edOpen || edStage == null) return;
        if (nx == null || nx.isEmpty() || nx.equals(edBg)) return;
        Layout.commitEdit(this, edBg, edLand);      // 离开的那张图：保留改动
        edBg = nx;
        Layout.materialize(this, nx, edLand);       // 进来这张图：固化成独立一份
        Layout.beginEdit(this, nx, edLand);
        edNextBg = null;                            // 换图了，之前预合成的另一方向作废
        android.graphics.drawable.Drawable d = stageBg(nx, edLand, edNumGlow);
        if (d != null) edStage.setBackground(d);
        else edStage.setBackgroundColor(dark ? 0xFF121218 : 0xFFFDFBFF);
        edApplyLayout();                            // 重读这张图这一层的文字/字号/颜色/位置
        // overlay 栈里的 token 也跟着改，否则 Activity 被系统重建后会恢复成上一张图
        if (!overlayTokens.isEmpty()) {
            int last = overlayTokens.size() - 1;
            overlayTokens.set(last, "editor:" + nx);
        }
        // 胶囊上的「N / M」跟着走
        if (edBgNameTv != null) {
            java.util.List<java.io.File> all = BgStore.list(this);
            int pos = 0;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).getName().equals(nx)) { pos = i; break; }
            }
            edBgNameTv.setText((pos + 1) + " / " + all.size());
        }
    }


    // ======================= 裁剪模式：在排版页里直接裁当前图片 =======================

    /** 进入裁剪：把当前图片铺到画布上，换成裁剪专用的顶栏/底栏 */
    private void enterCropMode() {
        if (!edOpen || edStage == null || edCropMode) return;
        if (Config.SOLID.equals(edBg) || edBg.isEmpty()) return;
        java.io.File src = new java.io.File(BgStore.dir(this), edBg);
        android.graphics.Bitmap b = decodeCropFile(src);
        if (b == null) {
            Toast.makeText(this, "这张图片读不出来，先换一张试试", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!(edStage instanceof FrameLayout)) { b.recycle(); return; }
        // 画布背景是整屏合成图（同一张照片的 cover 版），CropView 里是 fit 版且透明；
        // 不铺一层不透明底的话，fit 图四周会透出底下那张放大的同一张图 —— 看起来就是“图片重叠”。
        // 先存下原背景，退出裁剪时（取消/完成前）原样还原。
        edCropStageBg = edStage.getBackground();
        edStage.setBackgroundColor(0xFF0E1116);
        edCropSrc = b;
        edCropCur = b;
        edCropRatio = 0;
        CropView cv = new CropView(this);
        cv.setBitmap(b);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = dp(56);
        lp.bottomMargin = dp(76);
        ((FrameLayout) edStage).addView(cv, lp);
        edCropView = cv;
        // 顶栏/底栏的高度与底栏的抬高量都跟着系统 inset 变，画布留白不能写死 56/76；
        // 等布局出来后按两条栏的真实位置反推，否则底栏会压住图片底部（用户反馈的问题）。
        edStage.post(new Runnable() {
            @Override public void run() {
                if (!edCropMode || edCropView != cv || edCropTopBar == null || edCropBar == null
                        || edCropBar.getHeight() <= 0 || edStage == null) return;
                int[] st = new int[2], tp = new int[2], bt = new int[2];
                edStage.getLocationInWindow(st);
                edCropTopBar.getLocationInWindow(tp);
                edCropBar.getLocationInWindow(bt);
                int top = (tp[1] - st[1]) + edCropTopBar.getHeight() + dp(8);
                int bottom = (st[1] + edStage.getHeight()) - bt[1] + dp(8);
                if (top < dp(8)) top = dp(8);
                if (bottom < dp(8)) bottom = dp(8);
                ViewGroup.MarginLayoutParams p = (ViewGroup.MarginLayoutParams) cv.getLayoutParams();
                if (p.topMargin != top || p.bottomMargin != bottom) {
                    p.topMargin = top;
                    p.bottomMargin = bottom;
                    cv.setLayoutParams(p);
                }
            }
        });

        edCropBoxVis = new int[edBoxes.length];
        for (int i = 0; i < edBoxes.length; i++) {
            edCropBoxVis[i] = edBoxes[i] == null ? View.GONE : edBoxes[i].getVisibility();
            if (edBoxes[i] != null) edBoxes[i].setVisibility(View.GONE);
        }
        if (edDegTags != null) {
            for (TextView t : edDegTags) if (t != null) t.setVisibility(View.GONE);
        }
        if (edGuideV != null) edGuideV.setVisibility(View.GONE);
        // getTop() 是相对父容器的；编辑页顶栏在安全区内，裁剪页 root 贴屏幕最上沿。
        // 用屏幕绝对坐标差，才能把裁剪顶栏放到与编辑顶栏相同高度（状态栏/挖孔下）。
        int cropTopY = edTopBar != null ? edTopBar.getTop() + edTopBar.getPaddingTop() : 0;
        if (edTopBar != null) edTopBar.setVisibility(View.GONE);
        if (edDockRef != null) edDockRef.setVisibility(View.GONE);
        if (edCropTopBar != null) {
            ViewGroup.LayoutParams cropTopLp = edCropTopBar.getLayoutParams();
            if (cropTopLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) cropTopLp).topMargin = cropTopY;
                edCropTopBar.setLayoutParams(cropTopLp);
            }
            edCropTopBar.setPadding(dp(10), 0, dp(10), dp(5));
            edCropTopBar.setVisibility(View.VISIBLE);
            final int dbgY = cropTopY;
            edCropTopBar.post(new Runnable() {
                @Override public void run() {
                    if (edCropTopBar == null) return;
                    int[] a = new int[2], b = new int[2];
                    edCropTopBar.getLocationOnScreen(a);
                    edCropTopBar.getLocationInWindow(b);
                    ViewGroup.MarginLayoutParams mp = (ViewGroup.MarginLayoutParams) edCropTopBar.getLayoutParams();
                    String cropMsg = "cropTopY=" + dbgY
                            + " barScreenY=" + a[1] + " barWinY=" + b[1]
                            + " topMargin=" + mp.topMargin
                            + " paddingTop=" + edCropTopBar.getPaddingTop()
                            + " h=" + edCropTopBar.getHeight();
                    ViewGroup cropPar = (ViewGroup) edCropTopBar.getParent();
                    if (cropPar != null) {
                        int[] p = new int[2];
                        cropPar.getLocationOnScreen(p);
                        cropMsg += " parentScreenY=" + p[1] + " parentH=" + cropPar.getHeight()
                                + " parentTop=" + cropPar.getTop();
                    }
                    android.util.Log.i("CropAlign", cropMsg);
                    try {
                        java.io.File cropLog = new java.io.File(getExternalFilesDir(null), "crop.txt");
                        java.io.FileOutputStream cropOut = new java.io.FileOutputStream(cropLog, false);
                        cropOut.write(cropMsg.getBytes("UTF-8"));
                        cropOut.close();
                    } catch (Throwable cropErr) {
                        android.util.Log.i("CropAlign", "file failed: " + cropErr);
                    }
                }
            });
        }
        if (edCropBar != null) edCropBar.setVisibility(View.VISIBLE);
        edCropMode = true;
        paintCropChips();
    }

    /** 退出裁剪：清掉内存图，把排版层的可见性按进入前还原 */
    private void exitCropMode() { exitCropMode(true); }

    /**
     * @param restoreBg true=还原进入裁剪前的画布背景（取消时用）；
     *                  false=保留当前深色底，调用方会马上重合成新背景（完成写回时用）。
     */
    private void exitCropMode(boolean restoreBg) {
        if (!edCropMode) return;
        if (edCropWriting) {
            Toast.makeText(this, "正在保存，稍等", Toast.LENGTH_SHORT).show();
            return;
        }
        edCropMode = false;
        if (edCropView != null && edStage instanceof FrameLayout) {
            ((FrameLayout) edStage).removeView(edCropView);
        }
        edCropView = null;
        if (edCropCur != null && edCropCur != edCropSrc) edCropCur.recycle();
        edCropCur = null;
        if (edCropSrc != null) { edCropSrc.recycle(); edCropSrc = null; }
        if (edCropBoxVis != null && edBoxes != null) {
            for (int i = 0; i < edBoxes.length && i < edCropBoxVis.length; i++) {
                if (edBoxes[i] != null) edBoxes[i].setVisibility(edCropBoxVis[i]);
            }
        }
        edCropBoxVis = null;
        if (edTopBar != null) edTopBar.setVisibility(View.VISIBLE);
        if (edDockRef != null) edDockRef.setVisibility(View.VISIBLE);
        if (edCropTopBar != null) edCropTopBar.setVisibility(View.GONE);
        if (edCropBar != null) edCropBar.setVisibility(View.GONE);
        if (restoreBg && edStage != null) edStage.setBackground(edCropStageBg);
        edCropStageBg = null;
    }

    /** 顺时针 90°；原图一直留着给「重置」用 */
    private void rotateCrop() {
        if (edCropWriting) return;
        if (edCropView == null || edCropCur == null) return;
        // 先回「自由」再换图：setBitmap 内部按 ratio 复位裁剪框，顺序反了会把旧比例带过去
        edCropRatio = 0;
        edCropView.setRatio(0f);
        try {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.postRotate(90);
            android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(
                    edCropCur, 0, 0, edCropCur.getWidth(), edCropCur.getHeight(), m, true);
            if (r != edCropCur) {
                if (edCropCur != edCropSrc) edCropCur.recycle();
                edCropCur = r;
                edCropView.setBitmap(r);
            }
        } catch (Throwable ignored) { }
        paintCropChips();
    }

    /** 镜像：水平翻转当前工作位图；只影响工作图，点 ✓ 才写回，✕ 不落盘 */
    private void mirrorCrop() {
        if (edCropWriting || edCropView == null || edCropCur == null) return;
        try {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(-1f, 1f);
            m.postTranslate(edCropCur.getWidth(), 0f);
            android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(
                    edCropCur, 0, 0, edCropCur.getWidth(), edCropCur.getHeight(), m, true);
            if (r != edCropCur) {
                if (edCropCur != edCropSrc) edCropCur.recycle();
                edCropCur = r;
                edCropView.replaceBitmap(r);
            }
        } catch (Throwable ignored) { }
        paintCropChips();
    }

    /** 重置：连旋转一起回到刚进裁剪时的原图 */
    private void resetCrop() {
        if (edCropWriting) return;
        if (edCropView == null || edCropSrc == null) return;
        edCropRatio = 0;
        edCropView.setRatio(0f);
        if (edCropCur != null && edCropCur != edCropSrc) edCropCur.recycle();
        edCropCur = edCropSrc;
        edCropView.setBitmap(edCropSrc);
        paintCropChips();
    }

    /** 比例值：0 自由、1 原始（进入裁剪时这张图的宽高比）、2 1:1、3 3:4、4 4:3 */
    private float cropRatioValue(int idx) {
        if (idx == 0) return 0f;
        if (idx == 1) {
            // 「原始」按进入裁剪时那张图算，不跟旋转后的工作位图走（旋转后仍然回到原图的宽高比）
            android.graphics.Bitmap b = edCropSrc != null ? edCropSrc : edCropCur;
            return b == null || b.getHeight() <= 0 ? 0f : b.getWidth() / (float) b.getHeight();
        }
        if (idx == 2) return 1f;
        if (idx == 3) return 3f / 4f;
        if (idx == 4) return 4f / 3f;
        if (idx == 5) return 16f / 9f;
        return 9f / 16f;
    }

    private void paintCropChips() {
        if (edCropChips == null) return;
        for (int i = 0; i < edCropChips.length; i++) {
            TextView t = edCropChips[i];
            if (t == null) continue;
            boolean on = i == edCropRatio;
            t.setTextColor(on ? 0xFFAEC6FF : 0xA6FFFFFF);
            t.setBackground(ripple(on ? 0x22FFFFFF : 0x00000000, R_PILL));
        }
    }

    /** ✓：把当前裁剪框写回 BgStore（原文件就地替换，排版数据不动） */
    private void applyCropMode() {
        if (!edCropMode || edCropView == null || edCropSrc == null || edCropWriting) return;
        final android.graphics.Bitmap src = edCropCur != null ? edCropCur : edCropSrc;
        android.graphics.Rect r = edCropView.srcRect();
        android.graphics.Bitmap out = src;
        if (r != null && r.width() > 0 && r.height() > 0
                && !(r.left <= 0 && r.top <= 0
                && r.right >= src.getWidth() && r.bottom >= src.getHeight())) {
            try {
                out = android.graphics.Bitmap.createBitmap(src, r.left, r.top, r.width(), r.height());
            } catch (Throwable ignored) {
                return;
            }
        }
        if (out == src && edCropCur == edCropSrc) { exitCropMode(); return; }
        final android.graphics.Bitmap result = out;
        final String name = edBg;
        edCropWriting = true;
        if (edCropBar != null) edCropBar.setAlpha(0.45f);   // 写盘期间给个“在忙”的反馈
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = writeCropFile(name, result);
                if (result != edCropCur && result != edCropSrc) result.recycle();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        edCropWriting = false;
                        if (edCropBar != null) edCropBar.setAlpha(1f);
                        if (!ok) {
                            Toast.makeText(MainActivity.this,
                                    "保存裁剪失败，图片没有改动", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        exitCropMode();        // 先还原旧底（万一重合成失败也不至于只剩黑底），下面立刻换新背景
                        edNextBg = null;
                        android.graphics.drawable.Drawable d = stageBg(edBg, edLand, edNumGlow);
                        if (d != null && edStage != null) edStage.setBackground(d);
                        Toast.makeText(MainActivity.this, "已更新这张图片", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }).start();
    }

    private boolean writeCropFile(String name, android.graphics.Bitmap bmp) {
        java.io.File dir = BgStore.dir(this);
        java.io.File dst = new java.io.File(dir, name);
        java.io.File nf = new java.io.File(dir, name + ".new");
        boolean ok = false;
        java.io.FileOutputStream fos = null;
        try {
            fos = new java.io.FileOutputStream(nf);
            ok = bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, fos);
            fos.flush();
        } catch (Throwable t) {
            ok = false;
        } finally {
            if (fos != null) { try { fos.close(); } catch (Throwable ignored) { } }
        }
        if (!ok) { nf.delete(); return false; }
        ok = nf.renameTo(dst);
        if (!ok && dst.exists()) {
            // 覆盖失败时先把原图挪成 .bak 再换新文件，换不回去就还原；绝不先删原图
            java.io.File bak = new java.io.File(dir, name + ".bak");
            bak.delete();
            if (dst.renameTo(bak)) {
                if (nf.renameTo(dst)) {
                    bak.delete();
                    ok = true;
                } else {
                    bak.renameTo(dst);
                    ok = false;
                }
            }
        }
        if (!ok) nf.delete();
        return ok;
    }

    private android.graphics.Bitmap decodeCropFile(java.io.File f) {
        if (f == null || !f.exists()) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int w = o.outWidth, h = o.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while (Math.max(w, h) / sample > 2400) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    private void openLayoutEditor(String bgName) {
        // 从主页进来：画布方向跟随当前屏幕方向（编辑哪一套就看哪一套，不会一进来就被转屏）；
        // 编辑器内部切方向走 switchEditorLand，不重建整页，也不会误改别的那一套。
        // 例外：Activity 被重建后的那次恢复，方向以 Bundle 里存的那一套为准 ——
        // 那一刻窗口可能还是竖的，按窗口推会先建出另一套排版，白闪一下再转回来。
        if (!edOpen && !edLandFromState) edLand = Ui.wPx(this) > Ui.hPx(this);
        uiBusy = true;
        // 换图/切层现在都是**原地**换内容，页面不重建 —— 所以闭包一律读字段 edBg，
        // 绝不能捕获一个 final 的旧值，否则提交/回滚会打到上一张图上。
        edBg = (bgName == null || bgName.isEmpty()) ? Config.SOLID : bgName;
        // 建页这一刻的方向：只用于进场时的背景合成。
        // 之后切方向不再重建页面，所以「提交/回滚/是否脏」这些动作一律现读 edLand，
        // 闭包里绝不能钉住这个快照，否则会打到另一套排版上。
        final boolean land0 = edLand;
        // 方向钉死：横屏那套必须在真横屏窗口里编辑（系统竖屏锁定盖不过应用强制方向），
        // 否则画布只能缩成一条、字小到没法拖。退出编辑器时恢复系统策略。
        applyEditorOrientation(land0);
        // 先把这一层固化成完整一份，再开编辑事务：物化写在 beginEdit 之前，
        // 回滚基线里就已经含这些值，所以「刚进来什么都没动」不会被判成有改动。
        Layout.materialize(this, edBg, land0);
        Layout.beginEdit(this, edBg, land0);
        final Config snap = edCfg();
        edOpen = true;
        edChromeHidden = false;

        final FrameLayout root = new FrameLayout(this);
        // 浅色模式下编辑页也是浅色工作台（默认背景时画布与真实提醒页同色）
        root.setBackgroundColor(Color.parseColor(dark ? "#0E0E12" : "#F2F4F7"));

        final FrameLayout stage = new FrameLayout(this);
        stage.setClipChildren(false);
        stage.setClipToPadding(false);
        // 画布 = 窗口本身：进编辑器时已经把方向钉死（横屏那套就真转横屏），
        // 所以这里 1:1 显示，不再需要"条状预览 + 等比缩字"那一套。
        root.addView(stage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        edStage = stage;

        final boolean hasImg = "img".equals(snap.breakBg);
        // 数字周围的暗晕：留引用，数字一动就跟着走（以前用的是进场快照，光晕会留在原地）
        final PosterFit.Glow numGlow =
                new PosterFit.Glow(snap.layNumX, snap.layNumY, 0.30f);
        edNumGlow = numGlow;
        // 背景层与切方向时用的是同一个函数：外面看起来完全一致，切层才不会换一张脸
        android.graphics.drawable.Drawable bgLayer = stageBg(edBg, land0, numGlow);
        if (bgLayer != null) stage.setBackground(bgLayer);
        // 图片模式加载失败时兜底用深色：保持浅色墨在画布上至少可读，也不假装是纯色底
        else stage.setBackgroundColor(hasImg || dark ? 0xFF121218 : 0xFFFDFBFF);
        // 和提醒页同一条公式（按长边），横竖屏默认一样大
        final float baseNum = Math.min(hasImg ? 108f : 88f,
                Math.max(Ui.wDp(this), Ui.hDp(this)) * (hasImg ? 0.14f : 0.12f));
        final float baseTitle = Ui.baseTitleSp(this), baseMsg = Ui.baseMsgSp(this);
        final float[] bases = {baseNum, baseTitle, baseMsg};
        edBase = bases;

        final TextView[] els = new TextView[3];
        for (int k = 0; k < 3; k++) {
            TextView t = k == 0 ? new TextView(this) : new VertText(this);
            // 数字示例用当前设置的休息秒数，别写死一个跟真实倒计时无关的 25
            t.setText(k == 0 ? String.valueOf(snap.breakSec) : k == 1 ? snap.title : snap.message);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            t.setMaxWidth(Ui.wPx(this) - dp(24));
            els[k] = t;
        }
        edEls = els;
        els[0].setLetterSpacing(-0.015f);

        final FrameLayout[] boxes = new FrameLayout[3];
        edBoxes = boxes;
        final TextView[] degTags = new TextView[3];
        for (int k = 0; k < 3; k++) {
            final int fk = k;
            FrameLayout box = new FrameLayout(this);
            // 内边距 8dp：框贴紧文字，数字框也不会顶到顶栏胶囊上（16dp 时刚好压上去）
            box.setPadding(dp(8), dp(8), dp(8), dp(8));
            GradientDrawable bgBox = new GradientDrawable();
            bgBox.setColor(0x1A000000);
            bgBox.setStroke(dp(2), 0xCCFFFFFF);
            bgBox.setCornerRadius(dp(R_INNER));
            box.setBackground(bgBox);
            FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.gravity = Gravity.CENTER;
            box.addView(els[k], clp);

            // 角度提示挂在画布层：放进框里会因为文字宽度变化反复重排，缩放时一直抖
            TextView deg = tv("0°", FS_DIAG, 0xFFFFFFFF, true);
            deg.setTag("deg");
            deg.setGravity(Gravity.CENTER);
            deg.setBackground(roundBg(0xCC000000, 7));
            deg.setVisibility(View.GONE);
            stage.addView(deg, new FrameLayout.LayoutParams(dp(52), dp(22)));
            degTags[k] = deg;

            box.setClipChildren(false);
            box.setClipToPadding(false);
            stage.addView(box, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            boxes[k] = box;
            box.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                     int ol, int ot, int or, int ob) {
                    if (edScalingKind == fk) return;
                    if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                        if (edPlaceAll != null) edPlaceAll.run();
                    }
                }
            });
            box.getViewTreeObserver().addOnPreDrawListener(
                    new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    if (!edFixPending || edFixKind != fk) return true;
                    edFixPending = false;
                    float hw = box.getWidth() / 2f, hh = box.getHeight() / 2f;
                    if (hw <= 0 || hh <= 0) return true;
                    float th = (float) Math.toRadians(edFixRot);
                    float co = (float) Math.cos(th), si = (float) Math.sin(th);
                    float ox = edFixSx * hw, oy = edFixSy * hh;
                    float ncx = edFixAx + (ox * co - oy * si);
                    float ncy = edFixAy + (ox * si + oy * co);
                    box.setX(ncx - hw);
                    box.setY(ncy - hh);
                    return true;
                }
            });
            edDegTags = degTags;
            bindEl(box, stage, k, els, numGlow);
        }

        edGuideV = new View(this);
        edGuideV.setClickable(false);
        edGuideV.setFocusable(false);
        edGuideV.setBackgroundColor(0x55FFFFFF);
        edGuideV.setVisibility(View.GONE);
        stage.addView(edGuideV, new FrameLayout.LayoutParams(dp(1),
                ViewGroup.LayoutParams.MATCH_PARENT));

        final boolean[] done = {false};
        final Runnable rollback = new Runnable() {
            @Override public void run() {
                Layout.rollbackEdit(MainActivity.this, edBg, edLand);
                edBg = "";
                render();
            }
        };

        // ================= 顶部：等高胶囊（统一 38dp 高、深色毛玻璃） =================
        final int glass = 0xDF181820;
        final int glassStroke = 0x28FFFFFF;
        final int hi = 0xFFAEC6FF;                  // 暗色底上的强调色（跟随明暗都看得清）

        final LinearLayout topBar = new LinearLayout(this);
        topBar.setClickable(false);      // 只做容器：空白处的触摸必须能穿透到画布
        topBar.setFocusable(false);
        edTopBar = topBar;
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(10), dp(5), dp(10), dp(5));      // 顶栏比原来紧一档
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.gravity = Gravity.TOP;
        root.addView(topBar, topLp);

        final int capH = dp(32);        // 胶囊高度：38 → 32（顶栏整体小一圈，少压画面）
        TextView btnClose = tv("✕", FS_ROW, 0xFFFFFFFF, true);
        btnClose.setGravity(Gravity.CENTER);
        btnClose.setBackground(ripple(glass, R_BOX));
        btnClose.setLayoutParams(new LinearLayout.LayoutParams(capH, capH));
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 有改动先问：旧版这里直接整轮回滚，手一滑心血全没
                if (Layout.isDirty(MainActivity.this, edBg, edLand)) {
                    confirmEditorExit();
                } else {
                    done[0] = true;
                    rollback.run();
                    if (edCloseAction != null) edCloseAction.run();
                }
            }
        });
        // 左簇：✕ + ↺（并排）。中间换图胶囊靠 weight=1 保持真居中，右侧只有 ✓完成 —— 左右对称
        final LinearLayout leftCluster = new LinearLayout(this);
        leftCluster.setOrientation(LinearLayout.HORIZONTAL);
        leftCluster.setGravity(Gravity.CENTER_VERTICAL);
        leftCluster.addView(btnClose, new LinearLayout.LayoutParams(capH, capH));
        topBar.addView(leftCluster, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout navWrap = new LinearLayout(this);
        navWrap.setOrientation(LinearLayout.HORIZONTAL);
        // 竖屏居中；横屏靠右（紧挨 ✓ 完成）。
        navWrap.setGravity(land0 ? Gravity.END : Gravity.CENTER);
        edNavWrap = navWrap;
        // 画布方向：竖屏 / 横屏 各存一套排版。点一下切到另一套继续编辑，
        // 两套互不影响；换方向时先把当前这套提交（等价于点「完成」）。
        TextView btnOrient = tv(edLand ? "横屏" : "竖屏", FS_MICRO, 0xFFFFFFFF, true);
        btnOrient.setGravity(Gravity.CENTER);
        btnOrient.setBackground(ripple(glass, R_BOX));      // 不再用亮色底提示，和别的胶囊一致
        btnOrient.setPadding(dp(10), 0, dp(10), 0);
        LinearLayout.LayoutParams orLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, capH);
        orLp.leftMargin = dp(6);
        btnOrient.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // 切层：当前那一套由 switchEditorLand 提交保留；进去的是**另一套独立事务**，
                // 所以退出时要不要回滚得由它自己的改动决定 —— done 必须复位，
                // 否则在横屏改完点 ✕ 不会撤销（旧版靠重建页面顺手复位，现在没有重建了）
                switchEditorLand(!edLand);
                done[0] = false;
            }
        });
        navWrap.addView(btnOrient, orLp);
        edOrientBtn = btnOrient;        // 切层后就地改文案/配色，不重建这一页
        topBar.addView(navWrap, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnReset = tv("↺", FS_TITLE, 0xFFFFFFFF, true);
        btnReset.setGravity(Gravity.CENTER);
        btnReset.setBackground(ripple(glass, R_BOX));
        LinearLayout.LayoutParams rstLp = new LinearLayout.LayoutParams(capH, capH);
        rstLp.leftMargin = dp(8);      // 和 ✕ 并排放在左侧，顶栏才是左右对称的
        leftCluster.addView(btnReset, rstLp);
        btnReset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openResetMenu(edBg); }
        });
        btnReset.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                resetCurrentElem(edBg);        // 长按 = 只重置当前这一个元素
                return true;
            }
        });

        TextView btnDone = tv("✓", FS_BODY_S, 0xFF0B1220, true);
        btnDone.setGravity(Gravity.CENTER);
        btnDone.setBackground(ripple(hi, R_BOX));
        LinearLayout.LayoutParams doneLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, capH);
        doneLp.leftMargin = dp(8);
        btnDone.setPadding(dp(12), 0, dp(12), 0);
        btnDone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                done[0] = true;
                Layout.commitEdit(MainActivity.this, edBg, edLand);
                edBg = "";
                // 先关页：onHide 会把方向钉回竖屏；再重绘主页，避免主页面按横屏建一遍
                if (edCloseAction != null) edCloseAction.run();
                render();
            }
        });
        topBar.addView(btnDone, doneLp);

        // ================= 底部：一条 52dp Dock（原地切换「主导航 / 大小 / 颜色」）=================
        // 关键点：任何模式下 Dock 高度都是 52dp，绝不往上叠子条 ——
        // 一旦往上弹，正好压在 Y=0.82 的文案上，边调边挡自己。
        final int hi2 = 0xFFAEC6FF;
        final LinearLayout bottomArea = new LinearLayout(this);
        bottomArea.setClickable(false);
        bottomArea.setFocusable(false);
        bottomArea.setOrientation(LinearLayout.VERTICAL);
        edPanelRef = bottomArea;
        edPanelScreen = bottomArea;
        final FrameLayout.LayoutParams baLp = new FrameLayout.LayoutParams(
                dockWidth(), ViewGroup.LayoutParams.WRAP_CONTENT);
        baLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        root.addView(bottomArea, baLp);

        final LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(dp(6), 0, dp(6), 0);
        GradientDrawable dockBg = new GradientDrawable();
        dockBg.setCornerRadius(dp(R_DOCK));
        dockBg.setColor(0xE0101016);           // 比顶栏更沉一点，文字才立得住
        dockBg.setStroke(dp(1), 0x1FFFFFFF);
        dock.setBackground(dockBg);
        dock.setElevation(dp(12));
        bottomArea.addView(dock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        edDockRef = dock;

        // ---- 裁剪模式底栏：旋转 / 重置 | 自由 原始 1:1 3:4 4:3 ----
        final LinearLayout cropBar = new LinearLayout(this);
        cropBar.setOrientation(LinearLayout.HORIZONTAL);
        cropBar.setGravity(Gravity.CENTER_VERTICAL);
        cropBar.setPadding(dp(4), 0, dp(4), 0);
        GradientDrawable cbBg = new GradientDrawable();
        cbBg.setCornerRadius(dp(R_DOCK));
        cbBg.setColor(0xE0101016);
        cbBg.setStroke(dp(1), 0x1FFFFFFF);
        cropBar.setBackground(cbBg);
        cropBar.setElevation(dp(12));
        cropBar.setVisibility(View.GONE);
        bottomArea.addView(cropBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        edCropBar = cropBar;
        // 左：三个动作（固定）；右：比例组（横向滚动，避免 10 格挤在一起）
        String[] actNames = {"旋转", "镜像"};
        for (int i = 0; i < actNames.length; i++) {
            final int act = i;
            TextView ch = tv(actNames[i], FS_DIAG, 0xA6FFFFFF, false);
            ch.setGravity(Gravity.CENTER);
            ch.setSingleLine(true);
            ch.setBackground(ripple(0x00000000, R_PILL));
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (edCropWriting) return;
                    if (act == 0) rotateCrop();
                    else mirrorCrop();
                }
            });
            cropBar.addView(ch, new LinearLayout.LayoutParams(dp(48),
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        View cropSep = new View(this);
        cropSep.setBackgroundColor(0x22FFFFFF);
        LinearLayout.LayoutParams cropSepLp = new LinearLayout.LayoutParams(dp(1), dp(24));
        cropSepLp.setMargins(dp(3), 0, dp(3), 0);
        cropSep.setLayoutParams(cropSepLp);
        cropBar.addView(cropSep);

        HorizontalScrollView ratioScroll = new HorizontalScrollView(this);
        ratioScroll.setHorizontalScrollBarEnabled(false);
        ratioScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout ratioRow = new LinearLayout(this);
        ratioRow.setOrientation(LinearLayout.HORIZONTAL);
        final String[] cropNames = {"自由", "原始", "1:1", "3:4", "4:3", "16:9", "9:16"};
        edCropChips = new TextView[cropNames.length];
        for (int i = 0; i < cropNames.length; i++) {
            TextView ch = tv(cropNames[i], FS_DIAG, 0xA6FFFFFF, false);
            ch.setGravity(Gravity.CENTER);
            ch.setSingleLine(true);
            ch.setLetterSpacing(0.02f);
            ch.setBackground(ripple(0x00000000, R_PILL));
            final int idx = i;
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (edCropWriting) return;
                    edCropRatio = idx;
                    if (edCropView != null) {
                        // 「原始」= 回到整图、不裁剪；其它比例以当前框中心重算
                        if (idx == 1) edCropView.resetFull();
                        else edCropView.setRatio(cropRatioValue(idx));
                    }
                    paintCropChips();
                }
            });
            edCropChips[i] = ch;
            ratioRow.addView(ch, new LinearLayout.LayoutParams(dp(46),
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }
        ratioScroll.addView(ratioRow, new HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        cropBar.addView(ratioScroll, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // ---- 裁剪模式顶栏：✕ / ↺ / 「裁剪」 / ✓完成 ----
        final LinearLayout cropTop = new LinearLayout(this);
        cropTop.setOrientation(LinearLayout.HORIZONTAL);
        cropTop.setGravity(Gravity.CENTER_VERTICAL);
        cropTop.setClickable(false);
        cropTop.setFocusable(false);
        cropTop.setPadding(dp(10), 0, dp(10), dp(5));
        cropTop.setVisibility(View.GONE);
        FrameLayout.LayoutParams ctLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctLp.gravity = Gravity.TOP;
        root.addView(cropTop, ctLp);
        edCropTopBar = cropTop;

        TextView cCancel = tv("✕", FS_ROW, 0xFFFFFFFF, true);
        cCancel.setGravity(Gravity.CENTER);
        cCancel.setBackground(ripple(glass, R_BOX));
        cropTop.addView(cCancel, new LinearLayout.LayoutParams(capH, capH));
        cCancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { exitCropMode(); }
        });

        TextView cReset = tv("↺", FS_TITLE, 0xFFFFFFFF, true);
        cReset.setGravity(Gravity.CENTER);
        cReset.setBackground(ripple(glass, R_BOX));
        LinearLayout.LayoutParams crLp = new LinearLayout.LayoutParams(capH, capH);
        crLp.leftMargin = dp(8);
        cropTop.addView(cReset, crLp);
        cReset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { resetCrop(); }
        });

        // 标题靠左，紧跟在 ✕/↺ 后面：屏幕上沿正中有摄像头挖孔，居中的胶囊会压在孔下
        TextView cTitle = tv("裁剪", FS_BODY_S, 0xFFFFFFFF, true);
        cTitle.setGravity(Gravity.CENTER);
        cTitle.setBackground(roundBg(glass, 16));
        cTitle.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout.LayoutParams ctTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, capH);
        ctTitleLp.leftMargin = dp(8);
        cropTop.addView(cTitle, ctTitleLp);
        cropTop.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView cDone = tv("✓", FS_BODY_S, 0xFF0B1220, true);
        cDone.setGravity(Gravity.CENTER);
        cDone.setBackground(ripple(hi, R_BOX));
        cDone.setPadding(dp(12), 0, dp(12), 0);
        cropTop.addView(cDone, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, capH));
        cDone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyCropMode(); }
        });

        // 收起态：右下角一颗可拖的小圆钮。点它展开；拖到任意贴边位置，松手自动吸附到最近的角
        // ---- 行 1：主导航。7 个格子等分，永远不会挤出圆角外（上一版就死在固定宽度上）----
        final LinearLayout rowMain = new LinearLayout(this);
        rowMain.setOrientation(LinearLayout.HORIZONTAL);
        rowMain.setGravity(Gravity.CENTER_VERTICAL);
        dock.addView(rowMain, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 底部只露「当前元素」这一个开关：点一下循环切换，长按改文字。
        // 三个都摆出来会挤掉后面的属性键，也没必要 —— 画布上直接点元素同样能选中。
        final TextView elemChip = tv("数字", FS_CAPTION, 0xFFFFFFFF, true);
        elemChip.setGravity(Gravity.CENTER);
        elemChip.setSingleLine(true);
        elemChip.setLetterSpacing(0.02f);
        // 这里不再放图标：小尺寸下圆弧箭头只会糊成一团，纯文字反而干净
        elemChip.setPadding(dp(10), 0, dp(10), 0);
        elemChip.setBackground(ripple(0x00000000, R_MINI));
        elemChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Config c = edCfg();
                for (int i = 1; i <= 3; i++) {          // 跳过被「显示」开关关掉的元素
                    int k = (edSel + i) % 3;
                    if (elemShown(c, k)) {
                        select(k);
                        return;
                    }
                }
            }
        });
        elemChip.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                if (edSel == 1 || edSel == 2) {
                    openTextEditor(edSel, els);         // 标题 / 文案：长按改文字
                } else {
                    Toast.makeText(MainActivity.this, "数字是倒计时，没有可改的文字",
                            Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        LinearLayout.LayoutParams elemLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1.45f);   // 首格多分一点：两字标签不再被挤掉
        elemChip.setPadding(dp(2), 0, dp(4), 0);
        rowMain.addView(elemChip, elemLp);
        edSelChip = elemChip;

        View sep = new View(this);
        sep.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(dp(1), dp(16));
        rowMain.addView(sep, sepLp);

        final TextView btnSize = tv("大小", FS_DIAG, 0xCCFFFFFF, false);
        final TextView btnAlpha = tv("透明", FS_DIAG, 0xCCFFFFFF, false);
        final TextView btnColor = tv("颜色", FS_DIAG, 0xCCFFFFFF, false);
        final TextView btnFont = tv("字体", FS_DIAG, 0xCCFFFFFF, false);
        final TextView btnFit = tv(fitLabel(Config.fitOf(this, edBg, edLand)), FS_DIAG,
                0xCCFFFFFF, false);
        edFitChip = btnFit;
        edVertChip = tv("横排", FS_DIAG, 0xCCFFFFFF, true);
        // 纯色底没有"填充方式"，这一格只在图片背景时出现
        final boolean canFit = !Config.SOLID.equals(edBg);
        TextView[] mainKeys = canFit
                ? new TextView[]{btnSize, btnAlpha, btnColor, btnFont, btnFit, edVertChip}
                : new TextView[]{btnSize, btnAlpha, btnColor, btnFont, edVertChip};
        for (TextView k : mainKeys) {
            k.setGravity(Gravity.CENTER);
            k.setSingleLine(true);
            k.setLetterSpacing(0.03f);
            k.setTextColor(0xA6FFFFFF);
            k.setBackground(ripple(0x00000000, R_MINI));
            rowMain.addView(k, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        // 第 8 格：直接裁当前这张图。只对图片背景出现，点开进入裁剪模式
        final TextView btnCrop = tv("裁剪", FS_DIAG, 0xA6FFFFFF, false);
        btnCrop.setGravity(Gravity.CENTER);
        btnCrop.setSingleLine(true);
        btnCrop.setLetterSpacing(0.03f);
        btnCrop.setBackground(ripple(0x00000000, R_MINI));
        if (canFit) {
            btnCrop.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { enterCropMode(); }
            });
            rowMain.addView(btnCrop, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        // 长按 = 把这一项恢复默认（不用进子条里再点一次 ↺）
        btnSize.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                edPutKind(edSel, "Scale", 1f);
                if (edLook != null) edLook.run();
                if (edSubSync != null) edSubSync.run();
                Toast.makeText(MainActivity.this, "大小已恢复 1.00×", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        btnColor.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                edPutKind(edSel, "Color", 0);
                if (edLook != null) edLook.run();
                if (edColorRefresh != null) edColorRefresh.run();
                Toast.makeText(MainActivity.this, "颜色已回到自动", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        edFontNow = null;      // 当前字体在字体页里看，不往 46dp 的格子里塞长名字
        edVertRow = edVertChip;

        // ---- 填充方式：在排版界面直接改，切完立刻就地换背景（不重建页面、不动元素位置）----
        final LinearLayout rowFit = new LinearLayout(this);
        rowFit.setOrientation(LinearLayout.HORIZONTAL);
        rowFit.setGravity(Gravity.CENTER_VERTICAL);
        rowFit.setVisibility(View.GONE);
        dock.addView(rowFit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView backFit = tv("‹", FS_NUM, 0xFFFFFFFF, true);
        backFit.setGravity(Gravity.CENTER);
        backFit.setBackground(ripple(0x00000000, R_PILL));
        backFit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rowFit.setVisibility(View.GONE);
                rowMain.setVisibility(View.VISIBLE);
            }
        });
        rowFit.addView(backFit, new LinearLayout.LayoutParams(dp(40), dp(44)));

        final TextView[] fitChips = new TextView[3];
        final String[] fitVals = {BgRender.COVER, BgRender.FIT, BgRender.STRETCH};
        final String[] fitNames = {"填充", "适应", "拉伸"};
        final Runnable syncFitChips = new Runnable() {
            @Override public void run() {
                String cur = Config.fitOf(MainActivity.this, edBg, edLand);
                for (int i = 0; i < fitChips.length; i++) {
                    if (fitChips[i] == null) continue;
                    boolean on = fitVals[i].equals(cur);
                    fitChips[i].setTextColor(on ? hi2 : 0xA6FFFFFF);
                    fitChips[i].setBackground(ripple(on ? 0x22FFFFFF : 0x00000000, R_PILL));
                }
                btnFit.setText(fitLabel(cur));      // 工具栏直接显示当前填充方式
            }
        };
        for (int i = 0; i < fitVals.length; i++) {
            final int idx = i;
            TextView chip = tv(fitNames[i], FS_CAPTION, 0xA6FFFFFF, true);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setLetterSpacing(0.03f);
            chip.setBackground(ripple(0x00000000, R_PILL));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    applyEditorFit(fitVals[idx]);
                    syncFitChips.run();
                }
            });
            rowFit.addView(chip, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            fitChips[i] = chip;
        }
        if (canFit) {
            btnFit.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rowMain.setVisibility(View.GONE);
                    rowFit.setVisibility(View.VISIBLE);
                    syncFitChips.run();
                }
            });
        }

        // ---- 书写方向：横排 / 竖排← / 竖排→（和「填充」同构：原地换行，选完自动收回）----
        // 箭头指的是「下一列往哪边生长」：← 右起左行（传统竖排，默认），→ 左起右行。
        final LinearLayout rowVert = new LinearLayout(this);
        rowVert.setOrientation(LinearLayout.HORIZONTAL);
        rowVert.setGravity(Gravity.CENTER_VERTICAL);
        rowVert.setVisibility(View.GONE);
        dock.addView(rowVert, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView backVert = tv("‹", FS_NUM, 0xFFFFFFFF, true);
        backVert.setGravity(Gravity.CENTER);
        backVert.setBackground(ripple(0x00000000, R_PILL));
        backVert.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                rowVert.setVisibility(View.GONE);
                rowMain.setVisibility(View.VISIBLE);
            }
        });
        rowVert.addView(backVert, new LinearLayout.LayoutParams(dp(40), dp(44)));

        final TextView[] vertChips = new TextView[3];
        final String[] vertNames = {"横排", "竖排←", "竖排→"};
        edVertChips = vertChips;
        edVertBox = rowVert;
        for (int i = 0; i < vertNames.length; i++) {
            final int idx = i;
            TextView chip = tv(vertNames[i], FS_CAPTION, 0xA6FFFFFF, true);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setLetterSpacing(0.03f);
            chip.setBackground(ripple(0x00000000, R_PILL));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (edSel == 0) return;
                    if (idx == 0) {
                        edPutKind(edSel, "Vert", false);
                    } else {
                        edPutKind(edSel, "Vert", true);
                        edPutKind(edSel, "VertLtr", idx == 2);
                    }
                    refreshVertChip();        // 主行那一格与三个选项一起同步
                    if (edLook != null) edLook.run();
                    rowVert.setVisibility(View.GONE);
                    rowMain.setVisibility(View.VISIBLE);
                }
            });
            rowVert.addView(chip, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            vertChips[i] = chip;
        }

        // ---- 行 2：大小 ⇄ 透明度（原地替换主导航，不额外占高度）----
        final LinearLayout rowSize = new LinearLayout(this);
        rowSize.setOrientation(LinearLayout.HORIZONTAL);
        rowSize.setGravity(Gravity.CENTER_VERTICAL);
        rowSize.setVisibility(View.GONE);
        dock.addView(rowSize, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final int[] subMode = {0};                       // 0 大小 / 1 透明度
        TextView backSize = tv("‹", FS_NUM, 0xFFFFFFFF, true);
        backSize.setGravity(Gravity.CENTER);
        backSize.setBackground(ripple(0x00000000, R_PILL));
        rowSize.addView(backSize, new LinearLayout.LayoutParams(dp(40), dp(44)));

        final TextView subToggle = tv("大小", FS_MICRO, hi2, true);
        subToggle.setGravity(Gravity.CENTER);
        subToggle.setSingleLine(true);
        subToggle.setBackground(ripple(0x22FFFFFF, R_PILL));
        rowSize.addView(subToggle, new LinearLayout.LayoutParams(dp(46), dp(32)));

        final android.widget.SeekBar subBar = new android.widget.SeekBar(this);
        subBar.setMax(1000);
        subBar.setPadding(dp(8), 0, dp(8), 0);
        android.content.res.ColorStateList tint =
                android.content.res.ColorStateList.valueOf(hi2);
        subBar.setProgressTintList(tint);
        subBar.setThumbTintList(tint);
        subBar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF));
        rowSize.addView(subBar, new LinearLayout.LayoutParams(0, dp(36), 1f));

        final TextView subVal = tv("", FS_MICRO, 0xE6FFFFFF, true);
        subVal.setMinWidth(dp(34));
        subVal.setGravity(Gravity.END);
        rowSize.addView(subVal);

        TextView subReset = tv("↺", FS_ROW, hi2, true);
        subReset.setGravity(Gravity.CENTER);
        subReset.setBackground(ripple(0x00000000, R_PILL));
        rowSize.addView(subReset, new LinearLayout.LayoutParams(dp(32), dp(40)));

        // ---- 行 3：颜色（同样原地替换；深色底上白点也看得见）----
        final LinearLayout rowColor = new LinearLayout(this);
        rowColor.setOrientation(LinearLayout.HORIZONTAL);
        rowColor.setGravity(Gravity.CENTER_VERTICAL);
        rowColor.setVisibility(View.GONE);
        dock.addView(rowColor, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView backColor = tv("‹", FS_NUM, 0xFFFFFFFF, true);
        backColor.setGravity(Gravity.CENTER);
        backColor.setBackground(ripple(0x00000000, R_PILL));
        rowColor.addView(backColor, new LinearLayout.LayoutParams(dp(36), dp(44)));

        final int[] palette = {0, 0xFFFFFFFF, 0xFF111114, 0xFFFFD84D,
                0xFFFF9F45, 0xFFFF6B6B, 0xFF9BE38B, 0xFF7FD1FF};
        final View[] dotViews = new View[palette.length];
        final View pkDot = new View(this);
        GradientDrawable pkBg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFF44336, 0xFFFFC107, 0xFF4CAF50, 0xFF00BCD4,
                        0xFF3F51B5, 0xFF9C27B0, 0xFFF44336});
        pkBg.setShape(GradientDrawable.OVAL);
        pkBg.setGradientType(GradientDrawable.SWEEP_GRADIENT);
        pkBg.setStroke(dp(1), 0x66FFFFFF);
        pkDot.setBackground(pkBg);
        for (int idx = 0; idx <= palette.length; idx++) {
            final int col = idx < palette.length ? palette[idx] : 0;
            FrameLayout slot = new FrameLayout(this);
            slot.setClickable(true);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(24), dp(24));
            dlp.gravity = Gravity.CENTER;
            if (idx == 0) {
                TextView autoDot = tv("A", FS_MICRO, 0xFFFFFFFF, true);
                autoDot.setGravity(Gravity.CENTER);
                dotViews[0] = autoDot;
                slot.addView(autoDot, dlp);
            } else if (idx < palette.length) {
                View dot = new View(this);
                dotViews[idx] = dot;
                slot.addView(dot, dlp);
            } else {
                slot.addView(pkDot, dlp);
            }
            if (idx < palette.length) {
                slot.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        edPutKind(edSel, "Color", col);
                        if (edLook != null) edLook.run();
                        if (edColorRefresh != null) edColorRefresh.run();
                    }
                });
            }
            rowColor.addView(slot, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        // ---- 三种模式的切换（高度恒定 52dp）----
        edDockAvoid = new Runnable() {
            @Override public void run() { evalDockAvoid(); }
        };

        final int[] MODE = {0};      // 0 主导航 / 1 大小 / 2 颜色
        final Runnable[] setMode = new Runnable[1];
        final Runnable[] refreshSub = new Runnable[1];

        refreshSub[0] = new Runnable() {
            @Override public void run() {
                Config c = edCfg();
                boolean sizeMode = subMode[0] == 0;
                subToggle.setText(sizeMode ? "大小" : "透明");
                if (sizeMode) {
                    float v = clamp(Config.scaleOf(c, edSel), Ui.SCALE_MIN, Ui.SCALE_MAX);
                    subBar.setProgress(Math.round((v - Ui.SCALE_MIN)
                            / (Ui.SCALE_MAX - Ui.SCALE_MIN) * 1000f));
                    subVal.setText(String.format(java.util.Locale.US, "%.2f×", v));
                    subReset.setVisibility(View.VISIBLE);
                } else {
                    float v = Config.alphaPct(c, edSel);
                    subBar.setProgress(Math.round((v - 20f) / 80f * 1000f));
                    subVal.setText(Math.round(v) + "%");
                    subReset.setVisibility(View.VISIBLE);
                }
            }
        };
        edSubSync = refreshSub[0];

        setMode[0] = new Runnable() {
            @Override public void run() {
                // mode: 0 主导航 / 1 大小 / 2 颜色
                rowMain.setVisibility(MODE[0] == 0 ? View.VISIBLE : View.GONE);
                rowSize.setVisibility(MODE[0] == 1 ? View.VISIBLE : View.GONE);
                rowColor.setVisibility(MODE[0] == 2 ? View.VISIBLE : View.GONE);
                if (MODE[0] == 0) {          // 回主行：两个"就地换行"的子行一起收掉
                    rowFit.setVisibility(View.GONE);
                    rowVert.setVisibility(View.GONE);
                }
                if (MODE[0] == 1) refreshSub[0].run();
                if (MODE[0] == 2 && edColorRefresh != null) edColorRefresh.run();
            }
        };

        btnSize.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                subMode[0] = 0;
                MODE[0] = 1;
                setMode[0].run();
            }
        });
        btnAlpha.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                subMode[0] = 1;          // 直接进「透明度」那一档
                MODE[0] = 1;
                setMode[0].run();
            }
        });
        btnAlpha.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                edPutKind(edSel, "AlphaOff", 0);   // 回到跟随主页的全局透明度
                if (edLook != null) edLook.run();
                if (edSubSync != null) edSubSync.run();
                Toast.makeText(MainActivity.this, "透明度已跟随主页设置", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        btnColor.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                MODE[0] = 2;
                setMode[0].run();
            }
        });
        btnFont.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openFontPicker(edSel); }
        });
        btnFont.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                // 字体 id 空串 = 系统字体
                edPutKind(edSel, "Font", "");
                if (edLook != null) edLook.run();
                Toast.makeText(MainActivity.this, "已回到系统字体", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        edVertChip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (edSel == 0) return;
                refreshVertChip();              // 先把三个选项的高亮刷对
                rowMain.setVisibility(View.GONE);
                rowVert.setVisibility(View.VISIBLE);
            }
        });
        edVertChip.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                // 和其它属性键一致：长按 = 这一项恢复默认（横排）
                if (edSel == 0) return true;
                edPutKind(edSel, "Vert", false);
                edPutKind(edSel, "VertLtr", false);
                refreshVertChip();
                if (edLook != null) edLook.run();
                Toast.makeText(MainActivity.this, "书写方向已恢复横排", Toast.LENGTH_SHORT).show();
                return true;
            }
        });
        View.OnClickListener backToMain = new View.OnClickListener() {
            @Override public void onClick(View v) {
                MODE[0] = 0;
                setMode[0].run();
            }
        };
        backSize.setOnClickListener(backToMain);
        backColor.setOnClickListener(backToMain);

        subBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean fromUser) {
                if (!fromUser) return;
                if (subMode[0] == 0) {
                    float v = Ui.SCALE_MIN + (Ui.SCALE_MAX - Ui.SCALE_MIN) * p / 1000f;
                    subVal.setText(String.format(java.util.Locale.US, "%.2f×", v));
                    edPutKind(edSel, "Scale", v);
                } else {
                    float v = 20f + 80f * p / 1000f;
                    subVal.setText(Math.round(v) + "%");
                    int base = Config.load(MainActivity.this, null).fullTextAlpha;
                    edPutKind(edSel, "AlphaOff", Math.round(v) - base);
                }
                if (edLook != null) edLook.run();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        subToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                subMode[0] = subMode[0] == 0 ? 1 : 0;
                refreshSub[0].run();
            }
        });
        subReset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (subMode[0] == 0) edPutKind(edSel, "Scale", 1f);
                else edPutKind(edSel, "AlphaOff", 0);
                if (edLook != null) edLook.run();
                refreshSub[0].run();
            }
        });

        // 当前生效颜色加高亮环
        edColorRefresh = new Runnable() {
            @Override public void run() {
                int cur = Config.colorOf(edCfg(), edSel);
                for (int i = 0; i < palette.length; i++) {
                    View dv = dotViews[i];
                    if (dv == null) continue;
                    boolean sel = (cur == palette[i]);
                    GradientDrawable g = new GradientDrawable();
                    g.setShape(GradientDrawable.OVAL);
                    g.setColor(i == 0 ? 0x26FFFFFF : palette[i]);
                    g.setStroke(dp(sel ? 2.2f : 1f),
                            sel ? hi2 : (palette[i] == 0xFFFFFFFF ? SCRIM : 0x55FFFFFF));
                    dv.setBackground(g);
                }
            }
        };

        // 安全区：顶栏让开状态栏/挖孔，Dock 让开手势条（隐藏系统栏后 systemBars() 会返回 0，
        // 所以用 ignoringVisibility + 手势区取最大，至少留 24dp）
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int top, bottom;
                if (Build.VERSION.SDK_INT >= 30) {
                    top = Api30.stableTop(in);
                    bottom = Api30.stableBottom(in);
                } else {
                    top = in.getStableInsetTop();
                    bottom = in.getStableInsetBottom();
                }
                // 与建页时的紧凑内边距保持一致（顶栏缩小一档后，这里也必须跟着改，
                // 否则 insets 一到就把 padding 撑回原样，白改）
                topBar.setPadding(dp(10), Math.max(top, dp(8)) + dp(5), dp(10), dp(5));
                baLp.bottomMargin = Math.max(dp(24), bottom) + dp(8);
                bottomArea.setLayoutParams(baLp);
                return in;
            }
        });

        // ================= 取色卡（浮在抽屉上方，不再依赖球的位置） =================
        final LinearLayout edPick = new LinearLayout(this);
        edPick.setOrientation(LinearLayout.VERTICAL);
        edPick.setPadding(dp(12), dp(10), dp(12), dp(8));
        edPick.setBackground(roundBg(0xF2141418, 14));
        edPick.setElevation(dp(10));
        edPick.setVisibility(View.GONE);
        final FrameLayout.LayoutParams pickLp = new FrameLayout.LayoutParams(dp(238),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        pickLp.bottomMargin = dp(124);   // 浮在 Dock(52) + 子条(46) 之上
        root.addView(edPick, pickLp);
        edPickCard = edPick;

        final float[] phsv = {0f, 1f, 1f};
        final int[] pkLast = {0};
        final boolean[] pkDrag = {false};
        final Config[] pkCfg = new Config[1];
        final View[] pkViews = new View[2];
        final android.graphics.Paint pkPaint =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final TextView pkHex = tv("", FS_MICRO, BODY, false);
        pkHex.setGravity(Gravity.END);
        pkHex.setAlpha(0.7f);

        final Runnable pkShow = new Runnable() {
            @Override public void run() {
                int col = android.graphics.Color.HSVToColor(phsv) | 0xFF000000;
                pkHex.setText(String.format("#%06X", 0xFFFFFF & col));
                if (pkViews[0] != null) pkViews[0].invalidate();
                if (pkViews[1] != null) pkViews[1].invalidate();
            }
        };
        final Runnable pkLive = new Runnable() {
            @Override public void run() {
                int col = android.graphics.Color.HSVToColor(phsv) | 0xFF000000;
                if (edSel >= 0 && edSel < 3) els[edSel].setTextColor(withAlpha2(col, 100));
                pkShow.run();
            }
        };
        final Runnable pkSync = new Runnable() {
            @Override public void run() {
                int cur = (pkCfg[0] != null && edSel >= 0) ? Config.colorOf(pkCfg[0], edSel) : 0;
                if (cur != 0 && cur != pkLast[0]) android.graphics.Color.colorToHSV(cur, phsv);
                pkLast[0] = cur;
                pkShow.run();
            }
        };
        final Runnable pkCommit = new Runnable() {
            @Override public void run() {
                if (pkCfg[0] == null || edSel < 0) return;
                int col = android.graphics.Color.HSVToColor(phsv) | 0xFF000000;
                edPutKind(edSel, "Color", col);
                pkLast[0] = col;
                if (edLook != null) edLook.run();
                if (edColorRefresh != null) edColorRefresh.run();
            }
        };
        final Runnable[] pkToggle = new Runnable[1];

        final View hueBar = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas cv) {
                int w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                pkPaint.setStyle(android.graphics.Paint.Style.FILL);
                pkPaint.setShader(new android.graphics.LinearGradient(0, 0, w, 0,
                        new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF,
                                0xFF0000FF, 0xFFFF00FF, 0xFFFF0000}, null,
                        android.graphics.Shader.TileMode.CLAMP));
                cv.drawRoundRect(0, 0, w, h, h / 2f, h / 2f, pkPaint);
                pkPaint.setShader(null);
                float x = h / 2f + (w - h) * (phsv[0] / 360f);
                x = Math.max(h / 2f, Math.min(w - h / 2f, x));
                pkPaint.setStyle(android.graphics.Paint.Style.STROKE);
                pkPaint.setStrokeWidth(dp(2.5f));
                pkPaint.setColor(0xFFFFFFFF);
                cv.drawCircle(x, h / 2f, h / 2f - dp(4), pkPaint);
                pkPaint.setStyle(android.graphics.Paint.Style.FILL);
            }

            @Override public boolean onTouchEvent(android.view.MotionEvent e) {
                int w = getWidth(), h = getHeight();
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        pkCfg[0] = edCfg();
                        pkSync.run();
                        pkDrag[0] = true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float f = (e.getX() - h / 2f) / Math.max(1f, w - h);
                        phsv[0] = Math.max(0f, Math.min(1f, f)) * 360f;
                        pkLive.run();
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        if (pkDrag[0]) pkCommit.run();
                        pkDrag[0] = false;
                        return true;
                }
                return true;
            }
        };

        final View svBox = new View(this) {
            @Override protected void onDraw(android.graphics.Canvas cv) {
                int w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                int pure = android.graphics.Color.HSVToColor(new float[]{phsv[0], 1f, 1f});
                pkPaint.setStyle(android.graphics.Paint.Style.FILL);
                pkPaint.setShader(new android.graphics.LinearGradient(0, 0, w, 0,
                        0xFFFFFFFF, pure, android.graphics.Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, w, h, pkPaint);
                pkPaint.setShader(new android.graphics.LinearGradient(0, 0, 0, h,
                        0x00000000, 0xFF000000, android.graphics.Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, w, h, pkPaint);
                pkPaint.setShader(null);
                float cx = dp(9) + (w - dp(18)) * phsv[1];
                float cy = dp(9) + (h - dp(18)) * (1f - phsv[2]);
                pkPaint.setStyle(android.graphics.Paint.Style.STROKE);
                pkPaint.setStrokeWidth(dp(2f));
                pkPaint.setColor(0xFFFFFFFF);
                cv.drawCircle(cx, cy, dp(7), pkPaint);
                pkPaint.setStyle(android.graphics.Paint.Style.FILL);
            }

            @Override public boolean onTouchEvent(android.view.MotionEvent e) {
                int w = getWidth(), h = getHeight();
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        pkCfg[0] = edCfg();
                        pkSync.run();
                        pkDrag[0] = true;
                    case android.view.MotionEvent.ACTION_MOVE: {
                        float sx = (e.getX() - dp(9)) / Math.max(1f, w - dp(18));
                        float sy = (e.getY() - dp(9)) / Math.max(1f, h - dp(18));
                        phsv[1] = Math.max(0f, Math.min(1f, sx));
                        phsv[2] = 1f - Math.max(0f, Math.min(1f, sy));
                        pkLive.run();
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        if (pkDrag[0]) pkCommit.run();
                        pkDrag[0] = false;
                        return true;
                }
                return true;
            }
        };
        pkViews[0] = hueBar;
        pkViews[1] = svBox;

        LinearLayout pkHead = new LinearLayout(this);
        pkHead.setOrientation(LinearLayout.HORIZONTAL);
        pkHead.setGravity(Gravity.CENTER_VERTICAL);
        pkHead.addView(tv("取色", FS_BODY_S, 0x99FFFFFF, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView pkDone = tv("完成", FS_LABEL, 0xFFFFFFFF, false);
        pkDone.setGravity(Gravity.CENTER);
        pkDone.setPadding(dp(12), dp(5), dp(12), dp(5));
        pkDone.setBackground(roundBg(0x26FFFFFF, 9));
        pkDone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (pkToggle[0] != null) pkToggle[0].run(); }
        });
        pkHead.addView(pkDone);
        LinearLayout.LayoutParams pkHeadLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pkHeadLp.bottomMargin = dp(8);
        edPick.addView(pkHead, pkHeadLp);
        edPick.addView(hueBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(124));
        svLp.topMargin = dp(8);
        edPick.addView(svBox, svLp);
        LinearLayout.LayoutParams hexlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hexlp.topMargin = dp(6);
        edPick.addView(pkHex, hexlp);

        final Runnable[] openPick = new Runnable[1];
        openPick[0] = new Runnable() {
            @Override public void run() {
                if (edPick.getVisibility() == View.VISIBLE) {
                    edPick.setVisibility(View.GONE);
                    return;
                }
                pkCfg[0] = edCfg();
                pkSync.run();
                edPick.setVisibility(View.VISIBLE);
            }
        };
        pkToggle[0] = openPick[0];
        pkDot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (edPick.getVisibility() == View.VISIBLE) {
                    edPick.setVisibility(View.GONE);
                } else {
                    pkCfg[0] = edCfg();
                    pkSync.run();
                    edPick.setVisibility(View.VISIBLE);
                }
            }
        });

        // ================= 定位 / 刷新 =================
        final Runnable relayout = new Runnable() {
            @Override public void run() {
                Config c = edCfg();
                int sw = Math.max(1, stage.getWidth()), sh = Math.max(1, stage.getHeight());
                for (int k = 0; k < 3; k++) {
                    float[] p = Config.posOf(c, k);
                    placeBox(boxes[k], stage, p[0], p[1]);
                }
                if (edDockAvoid != null) edDockAvoid.run();   // 布局一稳就评估一次
                // 暗晕跟着数字走
                FrameLayout nb = boxes[0];
                if (nb != null && nb.getWidth() > 0) {
                    numGlow.setCenter((nb.getX() + nb.getWidth() / 2f) / sw,
                            (nb.getY() + nb.getHeight() / 2f) / sh);
                }
            }
        };
        edPlaceAll = relayout;

        edLook = new Runnable() {
            @Override public void run() {
                applyEditorTone();
                Config c = edCfg();
                for (int k = 0; k < 3; k++) {
                    boolean shown = elemShown(c, k);
                    boxes[k].setVisibility(shown ? View.VISIBLE : View.GONE);
                    if (edChips[k] != null) {
                        edChips[k].setVisibility(shown ? View.VISIBLE : View.GONE);
                    }
                    TextView t = els[k];
                    if (k == 1) t.setText(c.title);
                    else if (k == 2) t.setText(c.message);
                    t.requestLayout();
                    boxes[k].requestLayout();
                    t.setTypeface(Fonts.get(MainActivity.this, Config.fontOf(c, k)));
                    t.setTextSize(edBase[k] * clamp(Config.scaleOf(c, k),
                            Ui.SCALE_MIN, Ui.SCALE_MAX));
                    int inkC = inkOf(c, k);
                    if (!"img".equals(c.breakBg)) {
                        // 纯色底和真实提醒页同一条规则：文字色彩和底色太接近就回落到主题墨色
                        int fb = (k == 0 ? (dark ? 0xFFE6E1E9 : 0xFF1B1B21)
                                : (dark ? 0xFFC7C5D0 : 0xFF44474E));
                        inkC = OverlayFull.readable(inkC, fb, dark);
                    }
                    t.setTextColor(withAlpha2(inkC, Config.alphaPct(c, k)));
                    if (t instanceof VertText) {
                        ((VertText) t).setVertical(Config.vertOf(c, k));
                        ((VertText) t).setVertLtr(Config.vertLtrOf(c, k));   // 列往哪边生长
                    }
                    boxes[k].setRotation(Config.rotOf(c, k));
                }
                relayout.run();
            }
        };

        // 点空白：先取消选中框；再点一下进入纯净预览（顶栏 + 抽屉一起淡出）
        stage.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                // 裁剪模式下画布手势全归 CropView；画布上下留白若漏到这一层，
                // 轻则把顶栏/裁剪底栏收起，重则把编辑顶栏和裁剪顶栏同时唤出来，叠成两层。
                if (edCropMode) return true;
                final int act = e.getActionMasked();
                // ---- 双指：画布任意位置都能缩放/旋转「当前选中的元素」----
                // 数字这种小框两指几乎不可能同时落进框里，所以角手势管不到的地方由这里兜住：
                // 两指张合 = 缩放，两指转动 = 旋转，锚点固定为框中心（位置语义不变）。
                if (!stagePinch && act == android.view.MotionEvent.ACTION_POINTER_DOWN
                        && e.getPointerCount() >= 2) {
                    int kind = (edSel >= 0 && edSel < 3) ? edSel : 0;
                    FrameLayout b = (edBoxes == null) ? null : edBoxes[kind];
                    if (b != null && b.getVisibility() == View.VISIBLE && b.getHeight() > 0) {
                        stagePinch = true;
                        stagePinchKind = kind;
                        edScalingKind = kind;
                        Config c = edCfg();
                        spScale0 = Config.scaleOf(c, kind);
                        spRot0 = b.getRotation();
                        stagePinchScale = spScale0;
                        stagePinchRot = spRot0;
                        float dxp = e.getX(1) - e.getX(0);
                        float dyp = e.getY(1) - e.getY(0);
                        spDist0 = Math.max(dp(24), (float) Math.hypot(dxp, dyp));
                        spAng0 = (float) Math.toDegrees(Math.atan2(dyp, dxp));
                        if (edGuideV != null) edGuideV.setVisibility(View.GONE);
                        if (edChromeHidden) setChromeHidden(false);   // 第一指可能已经把工具栏收掉了
                        select(kind);                                  // 顺手把选中框恢复出来
                        setChromeDim(true);
                        showDeg(edDegTags == null ? null : edDegTags[kind], b, spRot0);
                        return true;
                    }
                }
                if (stagePinch) {
                    if (act == android.view.MotionEvent.ACTION_MOVE && e.getPointerCount() >= 2) {
                        int kind = stagePinchKind;
                        FrameLayout b = (edBoxes == null || kind < 0) ? null : edBoxes[kind];
                        if (b == null) return true;
                        float dxp = e.getX(1) - e.getX(0);
                        float dyp = e.getY(1) - e.getY(0);
                        float dist = Math.max(dp(24), (float) Math.hypot(dxp, dyp));
                        float ang = (float) Math.toDegrees(Math.atan2(dyp, dxp));
                        stagePinchScale = clamp(spScale0 * (dist / spDist0),
                                Ui.SCALE_MIN, Ui.SCALE_MAX);
                        if (els[kind] != null) {
                            els[kind].setTextSize(edBase[kind] * stagePinchScale);
                        }
                        stagePinchRot = spRot0 + (ang - spAng0);
                        b.setRotation(stagePinchRot);
                        // 以框中心为锚点：缩放后中心不跑，位置就不会"漂"
                        edFixPending = true;
                        edFixKind = kind;
                        edFixSx = 0;
                        edFixSy = 0;
                        edFixAx = b.getX() + b.getWidth() / 2f;
                        edFixAy = b.getY() + b.getHeight() / 2f;
                        edFixRot = spRot0;
                        showDeg(edDegTags == null ? null : edDegTags[kind], b, stagePinchRot);
                        return true;
                    }
                    if (act == android.view.MotionEvent.ACTION_UP
                            || act == android.view.MotionEvent.ACTION_CANCEL) {
                        int kind = stagePinchKind;
                        FrameLayout b = (edBoxes == null || kind < 0) ? null : edBoxes[kind];
                        stagePinch = false;
                        edScalingKind = -1;
                        edFixPending = false;
                        setChromeDim(false);
                        if (b != null) {
                            final int fk = kind;
                            final float fs = stagePinchScale, fr = stagePinchRot;
                            final FrameLayout fb = b;
                            fb.post(new Runnable() {
                                @Override public void run() {
                                    int sw2 = Math.max(1, stage.getWidth());
                                    int sh2 = Math.max(1, stage.getHeight());
                                    edPutKind(fk, "Rot", fr);
                                    edPutKind(fk, "Scale", fs);
                                    edPutPos(fk,
                                            (fb.getX() + fb.getWidth() / 2f) / sw2,
                                            (fb.getY() + fb.getHeight() / 2f) / sh2);
                                    if (edDockAvoid != null) edDockAvoid.run();
                                }
                            });
                        }
                        return true;
                    }
                    return true;      // 双指期间其余事件（抬指/单指移动）一律吞掉
                }
                if (act == android.view.MotionEvent.ACTION_DOWN) {
                    if (edChromeHidden) {
                        setChromeHidden(false);
                    } else {
                        select(edSel, false);
                        setChromeHidden(true);
                    }
                }
                return false;
            }
        });

        edCloseAction = new Runnable() {
            @Override public void run() { overlayCloseTop(); }
        };
        edCommitAction = new Runnable() {
            @Override public void run() {
                done[0] = true;
                Layout.commitEdit(MainActivity.this, edBg, edLand);
                edBg = "";
                overlayCloseTop();      // 先关页（还原方向）
                render();

            }
        };
        edDiscardAction = new Runnable() {
            @Override public void run() {
                done[0] = true;
                rollback.run();
                overlayCloseTop();
            }
        };

        final Runnable onHide = new Runnable() {
            @Override public void run() {
                edPickCard = null;
                if (edCropCur != null && edCropCur != edCropSrc) edCropCur.recycle();
                edCropCur = null;
                if (edCropSrc != null) { edCropSrc.recycle(); edCropSrc = null; }
                edCropTopBar = null;
                edCropBar = null;
                edCropChips = null;
                edCropStageBg = null;
                edDockRef = null;
                edCropMode = false;
                edCropWriting = false;
                edCommitAction = null;
                edDiscardAction = null;
                edTopBar = null;
                edPanelScreen = null;
                edCollapseBody = null;
                edStage = null;
                edNumGlow = null;
                edEls = null;
                edVertChips = null;
                edVertBox = null;
                edOrientBtn = null;
                edNavWrap = null;
                edBgNameTv = null;
                edNavPill = null;
                edFitChip = null;
                stagePinch = false;
                stagePinchKind = -1;
                edScalingKind = -1;
                edNextBg = null;
                edLayerPending = false;
                uiBusy = false;
                edOpen = false;
                edPushed = false;
                releaseEditorOrientation();      // 退出编辑器：方向还给系统
                if (!done[0]) rollback.run();
            }
        };
        overlayShowPage(root, true, onHide, "editor:" + edBg);
        edPushed = true;

        root.post(new Runnable() {
            @Override public void run() {
                edLook.run();
                selectPanelOnly(edSel);
                root.requestApplyInsets();
            }
        });
        stage.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    // 新尺寸已就绪（转屏 / 分屏 / 切层都走这里）：换背景 + 重排一次。
                    // 纯计算，不解码、不增删视图，且在本帧 draw 之前完成 → 无空窗、无错位帧。
                    edApplyLayout();
                }
            }
        });

        root.post(new Runnable() {
            @Override public void run() {
                if (edDockAvoid != null) edDockAvoid.run();
            }
        });

        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    if (edDockAvoid != null) edDockAvoid.run();
                }
            }
        });

        // 第一次进这个页面：先讲一遍怎么用（只弹一次，之后右上角还会再给入口）
        if (!getSharedPreferences("eyecare", MODE_PRIVATE).getBoolean("edTutorV1", false)) {
            root.postDelayed(new Runnable() {
                @Override public void run() { showEditorTutorial(); }
            }, 420);
        }
    }

    /**
     * 排版页新手教程：只讲手能做出来的动作，不堆术语。
     * 用 overlay 页而不是 Dialog —— 和编辑器同一个视图树，转屏/切深色不会丢。
     */
    /**
     * 首次进入排版编辑器时的引导：不再整页铺说明书，而是在真实控件上开洞说三句话。
     * 1) 画布：点字选中、拖动、两指缩放；
     * 2) 底部段落芯片：切换要调的那一段；
     * 3) 右上角「✓ 完成」：保存入口。
     */
    private void showEditorTutorial() {
        getSharedPreferences("eyecare", MODE_PRIVATE)
                .edit().putBoolean("edTutorV1", true).apply();
        View decor = getWindow().getDecorView();
        View doneV = findTextByValue(decor, "✓");
        // 底栏首格会随选中项在「数字 / 标题 / 文案」之间切换，按文字找会在后两者时落空，
        // 导致「再看一遍教程」像是没反应；优先用记住的那一格。
        View chipsV = (edSelChip != null && edSelChip.isAttachedToWindow())
                ? edSelChip : findTextByValue(decor, "数字");
        if (doneV == null || chipsV == null) return;
        final CoachMark coach = new CoachMark(doneV, chipsV);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ((ViewGroup) decor).addView(coach, lp);
        coach.startWatch();
        coach.post(new Runnable() {
            @Override public void run() { coach.showStep(0); }
        });
    }

    /** 在视图树里按文字找控件（用于把引导气口对准真实按钮） */
    private View findTextByValue(View root, String text) {
        if (root instanceof TextView) {
            CharSequence cs = ((TextView) root).getText();
            if (cs != null && text.contentEquals(cs)) return root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findTextByValue(g.getChildAt(i), text);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** 三步式 coach mark：暗化全屏 + 在目标控件上开一个圆角洞 + 一句说明 */
    private final class CoachMark extends FrameLayout implements View.OnClickListener {
        private final View doneV;
        private final View chipsV;
        private final View dim;
        private final TextView bubble;
        private int step;
        private int holeL, holeT, holeR, holeB;

        CoachMark(View doneV, View chipsV) {
            super(MainActivity.this);
            this.doneV = doneV;
            this.chipsV = chipsV;
            setWillNotDraw(false);
            setClickable(true);
            dim = new View(MainActivity.this) {
                @Override protected void onDraw(android.graphics.Canvas c) {
                    paintDim(c);
                }
            };
            dim.setWillNotDraw(false);
            addView(dim, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            bubble = new TextView(MainActivity.this);
            bubble.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f);
            bubble.setTextColor(0xFFFFFFFF);
            bubble.setLineSpacing(dp(4), 1f);
            bubble.setPadding(dp(14), dp(11), dp(14), dp(11));
            GradientDrawable b = new GradientDrawable();
            b.setColor(0xF01E1F22);
            b.setCornerRadius(dp(12));
            bubble.setBackground(b);
            addView(bubble, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            setOnClickListener(this);
            bubble.setOnClickListener(this);
        }

        private final Runnable watch = new Runnable() {
            @Override public void run() {
                if (getParent() == null) return;
                if (!doneV.isAttachedToWindow()) { dismiss(); return; }
                postDelayed(this, 600);
            }
        };

        void startWatch() {
            removeCallbacks(watch);
            postDelayed(watch, 600);
        }

        private void dismiss() {
            removeCallbacks(watch);
            ViewGroup p = (ViewGroup) getParent();
            if (p != null) p.removeView(this);
        }

        void showStep(int s) {
            if (getParent() == null) return;
            step = s;
            bubble.setText(s == 0
                    ? "1 / 3\n\n点按画面中的文字即可选中；拖动可调整位置，双指可缩放大小。"
                    : s == 1
                    ? "2 / 3\n\n通过底部工具栏可切换需要调整的段落：数字、标题或文案。"
                    : "3 / 3\n\n完成编辑后点按「✓」保存；点按左上角「✕」不保存。");
            post(new Runnable() {
                @Override public void run() { layoutStep(); }
            });
        }

        private void layoutStep() {
            if (getParent() == null) return;
            if (getWidth() <= 0) {
                postDelayed(new Runnable() {
                    @Override public void run() { layoutStep(); }
                }, 80);
                return;
            }
            int[] d = new int[2];
            int[] c = new int[2];
            doneV.getLocationInWindow(d);
            chipsV.getLocationInWindow(c);
            int w = getWidth();
            if (step == 0) {
                holeL = dp(10);
                holeT = d[1] + doneV.getHeight() + dp(16);
                holeR = w - dp(10);
                holeB = c[1] - dp(14);
            } else if (step == 1) {
                // 找到整条底栏：从「数字」格往上取一层（rowMain）或两层（dock），
                // 只有宽度接近整屏、且高度像工具条时才采用，避免一口气框到整页。
                View bar = chipsV;
                if (chipsV.getParent() instanceof View) {
                    View p1 = (View) chipsV.getParent();
                    if (p1.getWidth() > bar.getWidth()) bar = p1;
                }
                if (bar.getParent() instanceof View) {
                    View p2 = (View) bar.getParent();
                    if (p2.getWidth() > bar.getWidth() && p2.getHeight() < dp(160)) bar = p2;
                }
                int[] b = new int[2];
                bar.getLocationInWindow(b);
                if (bar.getWidth() >= w - dp(80)) {
                    holeL = Math.max(0, b[0] - dp(5));
                    holeT = b[1] - dp(5);
                    holeR = Math.min(w, b[0] + bar.getWidth() + dp(5));
                    holeB = b[1] + bar.getHeight() + dp(5);
                } else {
                    holeL = Math.max(dp(8), c[0] - dp(12));
                    holeT = c[1] - dp(10);
                    holeR = Math.min(w - dp(8), c[0] + chipsV.getWidth() + dp(176));
                    holeB = c[1] + chipsV.getHeight() + dp(10);
                }
            } else {
                holeL = Math.max(dp(8), d[0] - dp(8));
                holeT = d[1] - dp(8);
                holeR = Math.min(w - dp(8), d[0] + doneV.getWidth() + dp(8));
                holeB = d[1] + doneV.getHeight() + dp(8);
            }
            if (holeB <= holeT + dp(8)) holeB = holeT + dp(8);
            dim.invalidate();
            placeBubble();
        }

        private void placeBubble() {
            int w = getWidth();
            int h = getHeight();
            int maxW = Math.min(dp(300), Math.max(dp(160), w - dp(56)));
            bubble.measure(android.view.View.MeasureSpec.makeMeasureSpec(maxW,
                            android.view.View.MeasureSpec.AT_MOST),
                    android.view.View.MeasureSpec.UNSPECIFIED);
            int bw = bubble.getMeasuredWidth();
            int bh = bubble.getMeasuredHeight();
            int x = Math.max(dp(16), Math.min(w - bw - dp(16), (holeL + holeR - bw) / 2));
            int y;
            if (step == 0) {
                // 第一格的目标是整块画布：气泡放竖直中部（照片区），避开顶部的数字与底部的说明文字
                y = Math.max(holeT + dp(12), holeT + (holeB - holeT - bh) / 2);
            } else if (step == 1) {
                int above = holeT - bh - dp(12);
                y = above >= dp(20) ? above : holeB + dp(12);
            } else {
                int below = holeB + dp(14);
                y = below + bh <= h - dp(20) ? below : Math.max(dp(20), holeT - bh - dp(12));
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bubble.getLayoutParams();
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.leftMargin = x;
            lp.topMargin = y;
            bubble.setLayoutParams(lp);
        }

        private void paintDim(android.graphics.Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (holeR <= holeL || holeB <= holeT) return;   // 还没定位好：先不遮屏，避免黑一帧
            android.graphics.Paint p = new android.graphics.Paint();
            p.setColor(0xCC000000);
            c.drawRect(0, 0, w, holeT, p);
            c.drawRect(0, holeB, w, h, p);
            c.drawRect(0, holeT, holeL, holeB, p);
            c.drawRect(holeR, holeT, w, holeB, p);
            android.graphics.Paint st = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            st.setStyle(android.graphics.Paint.Style.STROKE);
            st.setStrokeWidth(dp(2f));
            st.setColor(0xFF8FB8FF);
            c.drawRoundRect(holeL, holeT, holeR, holeB, dp(14), dp(14), st);
        }

        @Override public void onClick(View v) {
            if (step < 2) {
                showStep(step + 1);
            } else {
                dismiss();
            }
        }
    }


    /**
     * 工具条避让：在「当前元素上方 / 下方 / 底部」之间挑一个真正放得下的位置。
     *
     * 规则（按重要度）：
     *  1) 正在编辑的元素必须让开 —— 这是硬条件；
     *  2) 其它可见元素「尽量」不让它被压住 —— 会在候选位置里挑第一个不压它们的；
     *  3) 实在找不到（元素又高又居中，上下都没空隙），宁可压住别的元素，
     *     也不能压住当前正在编辑的那个。
     *
     * 只改 translationY：画布、元素、存下来的百分比坐标一个都不动。
     */
    /**
     * 工具条避让元素。
     * 竖屏：底部空间够，按原来的做法竖向找一条不压当前元素（也不压其它元素）的位置。
     * 横屏：屏幕只有三百多 dp 高，往上推必然压到字上（以前会一路推到顶栏下面），
     *       改成「只左右让」—— 工具条留在底部，看当前元素在哪半边就挪到另一半。
     */
    private void evalDockAvoid() {
        View area = edPanelScreen;
        if (area == null || edChromeHidden) return;
        // 上面还压着字体页/文字编辑页时不要动：用户看不见，关掉后位置会莫名其妙
        if (overlayStack != null && overlayStack.size() > 1) return;
        if (area.getVisibility() != View.VISIBLE) return;
        float dockH = area.getHeight();
        if (dockH <= 0) return;

        // 画布尺寸（parent 就是编辑器根容器，取不到再退回屏幕尺寸）
        View parent = (View) area.getParent();
        int W = (parent != null && parent.getWidth() > 0) ? parent.getWidth() : Ui.wPx(this);
        int H = (parent != null && parent.getHeight() > 0) ? parent.getHeight() : Ui.hPx(this);
        boolean land = W > H;

        float gap = dp(10);
        FrameLayout sel = (edSel >= 0 && edSel < 3) ? edBoxes[edSel] : null;
        boolean selOk = sel != null && sel.getVisibility() == View.VISIBLE && sel.getHeight() > 0;

        // 横竖屏走**同一套**二维搜索：横屏屏高很矮，只挑左右位置根本躲不开铺满底部的那行文案。
        // 顺序固定为「先贴底 → 逐格上移」，横向候选在竖屏只有一个（居中），横屏五个。
        float defaultTop = area.getTop();               // 布局位置，不受 translationY 影响
        float ceiling = dp(96);
        if (edTopBar != null && edTopBar.getBottom() > 0) ceiling = edTopBar.getBottom() + dp(6);
        float room = Math.max(0f, (W - area.getWidth()) / 2f - gap);
        float[] cands = land
                ? new float[]{0f, -room * 0.5f, room * 0.5f, -room, room}
                : new float[]{0f};

        float x = 0f, y = 0f;
        float minShift = Math.min(0f, ceiling - defaultTop);

        // 第一轮（严格）：既让开当前元素，也不压其它元素
        boolean found = false;
        for (float t = 0f; t >= minShift - 0.5f && !found; t -= dp(8)) {
            float top = defaultTop + t;
            for (float cand : cands) {
                if (dockHitsAny(area, cand, top, dockH, gap, -1)) continue;
                x = cand;
                y = t;
                found = true;
                break;
            }
        }
        // 第二轮（退让）：其它元素顾不上了，至少把当前元素让开
        if (!found) {
            for (float t = 0f; t >= minShift - 0.5f && !found; t -= dp(8)) {
                float top = defaultTop + t;
                for (float cand : cands) {
                    if (dockHitsAny(area, cand, top, dockH, gap, edSel)) continue;
                    x = cand;
                    y = t;
                    found = true;
                    break;
                }
            }
        }
        // 第三轮（兜底）：都在挡，挑"压得最少"的那个位置，但绝不往上顶到顶栏上面去
        if (!found) {
            float best = Float.MAX_VALUE;
            for (float t = 0f; t >= minShift - 0.5f; t -= dp(8)) {
                for (float cand : cands) {
                    float score = dockOverlapScore(area, cand, dockH, gap) + Math.abs(t) * 0.5f;
                    if (score < best - 0.5f) {
                        best = score;
                        x = cand;
                        y = t;
                    }
                }
            }
        }

        Object tag = area.getTag();
        float cx0 = 0f, cy0 = 0f;
        if (tag instanceof float[]) {
            float[] cur = (float[]) tag;
            cx0 = cur[0];
            cy0 = cur[1];
        }
        if (Math.abs(cx0 - x) < 0.5f && Math.abs(cy0 - y) < 0.5f) return;   // 没变化就别反复起动画
        area.setTag(new float[]{x, y});
        area.animate().cancel();
        area.animate().translationX(x).translationY(y)
                .setDuration(D_BASE).setInterpolator(STANDARD).start();
    }

    /** 工具条这条横带（top..bottom）会不会压到「其它」可见元素 */
    /**
     * 横屏候选位置的「遮挡分」：把工具条摆到该 x 上，与所有可见元素框的相交面积之和。
     * 当前编辑的那个元素加权 3 倍（优先保证它在编辑时不挡），面积为 0 就是完全不遮挡。
     */
    /**
     * 工具条摆到 (dx, top) 时，会不会压到元素框。
     * @param skipKind 要跳过的元素下标（-1 = 不跳过；传 edSel 就只看"别的元素"）
     */
    private boolean dockHitsAny(View dock, float dx, float top, float dockH, float gap,
                                int skipKind) {
        if (edBoxes == null) return false;
        float left = dock.getLeft() + dx, right = left + dock.getWidth();
        float bottom = top + dockH;
        for (int k = 0; k < 3; k++) {
            if (k == skipKind) continue;
            FrameLayout b = edBoxes[k];
            if (b == null || b.getVisibility() != View.VISIBLE || b.getHeight() <= 0) continue;
            float bl = b.getX() - gap, br = bl + b.getWidth() + gap * 2;
            float bt = b.getY() - gap, bb = bt + b.getHeight() + gap * 2;
            if (right > bl && left < br && bottom > bt && top < bb) return true;
        }
        return false;
    }

    private float dockOverlapScore(View dock, float dx, float dockH, float gap) {
        if (edBoxes == null) return 0f;
        float left = dock.getLeft() + dx, right = left + dock.getWidth();
        float top = dock.getTop(), bottom = top + dockH;
        float score = 0f;
        for (int k = 0; k < 3; k++) {
            FrameLayout b = edBoxes[k];
            if (b == null || b.getVisibility() != View.VISIBLE || b.getHeight() <= 0) continue;
            float bl = b.getX() - gap, br = bl + b.getWidth() + gap * 2;
            float bt = b.getY() - gap, bb = bt + b.getHeight() + gap * 2;
            float ow = Math.min(right, br) - Math.max(left, bl);
            float oh = Math.min(bottom, bb) - Math.max(top, bt);
            if (ow <= 0 || oh <= 0) continue;
            score += ow * oh * (k == edSel ? 3f : 1f);
        }
        return score;
    }

    private boolean hitsOtherBoxes(float top, float bottom, float gap) {
        if (edBoxes == null) return false;
        for (int k = 0; k < 3; k++) {
            if (k == edSel) continue;              // 当前编辑的元素单独由调用方保证
            FrameLayout b = edBoxes[k];
            if (b == null || b.getVisibility() != View.VISIBLE || b.getHeight() <= 0) continue;
            float bt = b.getY() - gap * 0.5f;
            float bb = b.getY() + b.getHeight() + gap * 0.5f;
            if (bottom > bt && top < bb) return true;
        }
        return false;
    }

    /** 当前窗口该让开的底部高度（隐藏系统栏后 systemBars 会返回 0，所以取稳定值） */
    private int bottomInset() {
        try {
            android.view.Window w = getWindow();
            if (w == null) return dp(24);
            android.view.WindowInsets in = w.getDecorView().getRootWindowInsets();
            if (in == null) return dp(24);
            if (Build.VERSION.SDK_INT >= 30) return Math.max(dp(24), Api30.stableBottom(in));
            return Math.max(dp(24), in.getStableInsetBottom());
        } catch (Throwable t) {
            return dp(24);
        }
    }

    /** 顶栏 + 底部抽屉一起淡出/淡入：看一眼真实画面，或者把被挡住的元素拖出来 */    /** 顶栏 + 底部抽屉一起淡出/淡入：看一眼真实画面，或者把被挡住的元素拖出来 */
    private void setChromeHidden(boolean hidden) {
        edChromeHidden = hidden;
        View[] vs = {edTopBar, edPanelScreen};
        for (final View v : vs) {
            if (v == null) continue;
            v.animate().cancel();
            if (hidden) {
                // 只是 alpha=0 的话按钮还在原地且仍可点（看不见却能误触），必须真的收掉
                v.animate().alpha(0f).setDuration(D_FAST).setInterpolator(EXIT)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (edChromeHidden) v.setVisibility(View.GONE);
                            }
                        }).start();
            } else {
                v.setAlpha(0f);
                v.setVisibility(View.VISIBLE);
                v.animate().alpha(1f).setDuration(D_FAST).setInterpolator(STANDARD).start();
            }
        }
        if (!hidden && edDockAvoid != null) edDockAvoid.run();
    }

    /** 拖动/缩放元素时把工具条压到半透明：既不误触，也看得见它底下的画面 */
    private void setChromeDim(boolean dim) {
        if (edChromeHidden) return;
        View[] vs = {edTopBar, edPanelScreen};
        for (View v : vs) {
            if (v == null) continue;
            v.setAlpha(dim ? 0.22f : 1f);
            // 绝对不要 setClickable：
            // ViewGroup 一旦 clickable，它自己的 onTouchEvent 就会返回 true，
            // 整条顶栏/底栏带子会把触摸全部吞掉 —— 元素（横屏顶部的数字）压在这条带子
            // 下面时就再也点不动、拖不动。让位只靠 alpha 就够，空白处照旧穿透给画布。
        }
    }

    /** 只切面板目标，不在画布上画选中框（刚进编辑器时用：面板有对象，画面干净） */
    private void selectPanelOnly(int kind) {
        select(kind, false);
    }

    /** 选中某个元素：亮它自己的框，面板的滑块 / 字体信息一起切过去 */
    private void select(int kind) {
        select(kind, kind >= 0);
    }

    private void select(int kind, boolean drawBox) {
        Config c = edCfg();
        if (kind >= 0 && !elemShown(c, kind)) {
            kind = firstShownElem(c);
        }
        // kind == -1 表示「不画选中框」（点空白处），但面板仍然绑定在 edSel 这个有效元素上。
        // 以前这里让 edSel=0、后面却继续用 kind(-1) 去读配置，结果面板读到的是「文案」的参数，
        // 一拖滑块就把文案的数值写进「数字」—— 现在下面所有取值统一走 edSel。
        if (kind >= 0) edSel = kind;
        if (edSel < 0 || !elemShown(c, edSel)) edSel = firstShownElem(c);
        for (int i = 0; i < 3; i++) {
            FrameLayout box = edBoxes[i];
            if (box == null) continue;
            boolean on = drawBox && (i == edSel);
            if (on) {
                GradientDrawable g = new GradientDrawable();
                g.setColor(0x14FFFFFF);
                g.setStroke(dp(2), 0xFFFFFFFF);
                g.setCornerRadius(dp(R_INNER));
                box.setBackground(g);
            } else {
                // 未选中的元素一律不画框：三个半透明大框互相咬合是上一版最乱的地方
                box.setBackground(null);
            }
            // 第 0 个孩子是文字本身；其余是四角手柄与角度标签。
            // 手柄只在选中这个元素时出现：画面上永远只有一组，不会三个元素各挂四个白圆。
            for (int ci = 1; ci < box.getChildCount(); ci++) {
                View ch = box.getChildAt(ci);
                if ("deg".equals(ch.getTag())) continue;
                ch.setVisibility(on ? View.VISIBLE : View.GONE);
            }
        }
        android.widget.SeekBar s1 = edBars.get("scale");
        if (s1 != null) {
            // 下限和画布上真正允许的范围（Ui.SCALE_MIN）对齐，别再出现"存了 0.35、滑块显示 0.4"
            s1.setProgress(Math.round((clamp(Config.scaleOf(c, edSel), Ui.SCALE_MIN, Ui.SCALE_MAX)
                    - Ui.SCALE_MIN) / (Ui.SCALE_MAX - Ui.SCALE_MIN) * 1000f));
        }
        android.widget.SeekBar s2 = edBars.get("alpha");
        if (s2 != null) {
            s2.setProgress(Math.round((Config.alphaPct(c, edSel) - 20f) / 80f * 1000f));
        }
        TextView v1 = edVals.get("scale");
        if (v1 != null) v1.setText(sliderVal("scale",
                clamp(Config.scaleOf(c, edSel), Ui.SCALE_MIN, Ui.SCALE_MAX)));
        TextView v2 = edVals.get("alpha");
        if (v2 != null) v2.setText(sliderVal("alpha", Config.alphaPct(c, edSel)));
        // 底部只有一个「当前元素」开关：文字跟着切，标题/文案带 ✎ 表示可以长按改字
        if (edSelChip != null) {
            String[] chipNames = {"数字", "标题", "文案"};
            int k = Math.max(0, Math.min(2, edSel));
            edSelChip.setText(chipNames[k]);
            edSelChip.setTextColor(0xFFFFFFFF);
        }
        if (edFontNow != null) {
            edFontNow.setText("字体：" + fontName(Config.fontOf(c, edSel)) + "  ›");
        }
        if (edColorRefresh != null) edColorRefresh.run();
        if (edSubSync != null) edSubSync.run();
        refreshVertChip();
        if (edDockAvoid != null) edDockAvoid.run();
    }

    /** 当前书写方向：0 横排 / 1 竖排右起左行 / 2 竖排左起右行（数字没有竖排） */
    private int edVertMode() {
        if (edSel != 1 && edSel != 2) return 0;
        Config c = edCfg();
        if (!Config.vertOf(c, edSel)) return 0;
        return Config.vertLtrOf(c, edSel) ? 2 : 1;
    }

    /** 「书写方向」行的状态：数字时不出现；标题/文案时显示横排、竖排← 还是 竖排→ */
    private void refreshVertChip() {
        if (edVertRow == null || edVertChip == null) return;
        boolean show = edSel == 1 || edSel == 2;
        edVertRow.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) {
            if (edVertBox != null && edVertBox.getVisibility() == View.VISIBLE) {
                edVertBox.setVisibility(View.GONE);
                View main = (View) edVertChip.getParent();   // 主行：自己的父容器
                if (main != null) main.setVisibility(View.VISIBLE);
            }
            return;
        }
        int m = edVertMode();
        boolean v = m != 0;
        edVertChip.setText(m == 0 ? "横排" : (m == 2 ? "竖排→" : "竖排←"));
        // 横排是默认状态：不描底色、不加粗，避免一进来就「全亮」；
        // 只有真的开了竖排，才用淡蓝字＋淡蓝底强调
        edVertChip.setTextColor(v ? 0xFFAEC6FF : 0x99FFFFFF);
        edVertChip.setTypeface(null, v ? android.graphics.Typeface.BOLD
                : android.graphics.Typeface.NORMAL);
        edVertChip.setBackground(v ? roundBg(0x24AEC6FF, 14) : ripple(0x00000000, R_MINI));
        if (edVertChips != null) {                  // 子行的三个选项跟着亮
            for (int i = 0; i < edVertChips.length; i++) {
                TextView chip = edVertChips[i];
                if (chip == null) continue;
                boolean on = (i == m);
                chip.setTextColor(on ? 0xFFAEC6FF : 0xA6FFFFFF);
                chip.setBackground(ripple(on ? 0x22FFFFFF : 0x00000000, R_PILL));
            }
        }
    }

    /** 背景图文件名缩短，面板里显示用 */
    private static String shortName(String n) {
        if (n == null || n.isEmpty()) return "默认背景";
        String t = n.replaceAll("\\.[A-Za-z0-9]+$", "");
        return t.length() > 14 ? t.substring(0, 14) : t;
    }

    /** 旋转角显示：-180..180，转了几圈也只显示这个范围，免得出现 725° */
    private static String degText(float r) {
        float rn = ((r % 360f) + 360f) % 360f;
        if (rn > 180f) rn -= 360f;
        return Math.round(rn) + "°";
    }

    /** 元素的文字颜色：配置里 0 表示"自动"，按元素回落到默认亮字 */
    private int inkOf(Config c, int kind) {
        int v = Config.colorOf(c, kind);
        if (v != 0) return v;
        return kind == 0 ? 0xFFFCFCFF : kind == 1 ? 0xFFFFFFFF : 0xFFEDEDF2;
    }

    /**
     * 默认背景 + 浅色主题时，画布是浅色的：选框、角度气泡、参考线全部换成深色系，
     * 否则白色描边在 #FDFBFF 上等于消失。图片背景仍是原来的深色工作台。
     * 只在状态变化时重建，避免拖动滑块时每帧分配。
     */
    private void applyEditorTone() {
        boolean light = !dark && !"img".equals(edCfg().breakBg);
        if (edLightTone != null && edLightTone == light) return;
        edLightTone = light;
        if (edBoxes != null) {
            for (int k = 0; k < edBoxes.length; k++) {
                FrameLayout box = edBoxes[k];
                if (box == null) continue;
                GradientDrawable b = new GradientDrawable();
                b.setColor(light ? 0x0E000000 : 0x1A000000);
                b.setStroke(dp(2), light ? 0xCC1B2430 : 0xCCFFFFFF);
                b.setCornerRadius(dp(R_INNER));
                box.setBackground(b);
            }
        }
        if (edDegTags != null) {
            for (TextView t : edDegTags) {
                if (t == null) continue;
                t.setTextColor(light ? 0xFF1B2430 : 0xFFFFFFFF);
                t.setBackground(roundBg(light ? 0xE6FFFFFF : 0xCC000000, 7));
            }
        }
        if (edGuideV != null) {
            edGuideV.setBackgroundColor(light ? 0x55000000 : 0x55FFFFFF);
        }
    }

    private String fontName(String id) {
        if (id == null || !id.startsWith("file:")) return "系统";
        return fontDisplayName(id.substring(5));
    }

    /**
     * 字体文件名 → 显示名。
     * 一律查 FONT_OFFER 这张表：下载来的、老版本下过的、都按文件名对上中文名；
     * 表里没有的（用户自己从文件导入的）才退回文件名。
     */
    private static String fontDisplayName(String fileName) {
        String f = stripFontExt(fileName == null ? "" : fileName);
        for (String[] o : FONT_OFFER) {
            if (stripFontExt(o[1]).equals(f)) return o[0];
        }
        return f;
    }

    /** 去掉 .ttf/.otf 后缀当显示名 */
    private static String stripFontExt(String name) {
        if (name == null) return "";
        String low = name.toLowerCase(java.util.Locale.US);
        if (low.endsWith(".ttf")) return name.substring(0, name.length() - 4);
        if (low.endsWith(".otf")) return name.substring(0, name.length() - 4);
        return name;
    }

    /**
     * 角部抓手：完全透明，只留触摸区。
     * 画面上看不到任何标记，但按住框角拖动照样能缩放/旋转。
     */
    private TextView cornerHandle(String s) {
        TextView v = new TextView(this);
        v.setBackground(null);
        v.setContentDescription(s);
        return v;
    }

    private TextView tabChip(String s, boolean on) {
        TextView v = tv(s, FS_LABEL, on ? ACCENT_ON : BODY, on);
        v.setPadding(dp(14), dp(8), dp(14), dp(8));
        v.setBackground(roundBg(on ? ACCENT : CHIP, 10));
        return v;
    }

    private Config cfgOf() { return edCfg(); }

    // ===== 写入纪律 =====
    // 排版：Layout.put(c, edBg, "titleX", x, "titleY", y) —— 只写传进来的属性，
    // 目标层永远是 edBg（编辑器里 bg 一定非空：纯色底是 __solid__）。
    // 设置：put(...) —— 只写传进来的那几个设置键。
    // 这里不再有"把 Config 整份保存"的入口，所以改一个属性不可能连带改别的。
    private void put(Object... kv) {
        Settings.put(this, kv);
        boolean bgChanged = false;
        for (int i = 0; kv != null && i + 1 < kv.length; i += 2) {
            if ("bgCurrent".equals(kv[i]) || "breakBg".equals(kv[i])
                    || "bgAuto".equals(kv[i]) || "bgIndex".equals(kv[i])) {
                bgChanged = true;
                break;
            }
        }
        if (bgChanged) {
            // 背景配置变了，下一次 render 应直接读配置，而不是沿用旧的轮播页码。
            previewNearName = null;
            try { BackgroundWidget.requestUpdate(this); } catch (Throwable ignored) { }
        }
    }

    /** 编辑器：按元素写一个属性，suffix = X/Y/Scale/Rot/Alpha/Color/Font/Vert */
    private void edPutKind(int kind, String suffix, Object v) {
        Layout.putFor(this, edBg, edLand, Layout.propOf(kind, suffix), v);
    }

    /** 编辑器：一次写元素的 x / y 两个属性 */
    private void edPutPos(int kind, float x, float y) {
        Layout.putFor(this, edBg, edLand,
                Layout.propOf(kind, "X"), x, Layout.propOf(kind, "Y"), y);
    }

    /** 编辑器里的读：带「这张图的排版」，没设过的属性逐条回落到模板/出厂默认 */
    private boolean edPickCardOn() {
        return edPickCard != null && edPickCard.getVisibility() == View.VISIBLE;
    }

    private Config edCfg() {
        return Config.load(this, edBg, edLand);
    }

    /** 该元素在主页「显示数字 / 显示标题 / 显示文案」开关下是否开启 */
    private static boolean elemShown(Config c, int k) {
        if (c == null) return true;
        return k == 0 ? c.fullDigit : (k == 1 ? c.fullTitle : c.fullCaption);
    }

    /** 第一个处于开启状态的元素下标（都关掉时回落 0） */
    private static int firstShownElem(Config c) {
        for (int k = 0; k < 3; k++) if (elemShown(c, k)) return k;
        return 0;
    }

    private void edDump(String where) {
        android.util.Log.i("eyecare", "DUMP@" + where + " " + Config.dumpLayouts(this));
    }

    /** 淡底 + 描边的圆角块：分段控件未选中态用它，深浅主题都能看清边界 */


    private final java.util.ArrayList<View> overlayStack = new java.util.ArrayList<>();
    private LinearLayout quietAppStrip;
    private TextView quietAppCount;
    private TextView quietAppAction;
    private HorizontalScrollView quietAppScroll;
    private final java.util.ArrayList<Runnable> overlayHides = new java.util.ArrayList<>();
    private final java.util.ArrayList<String> overlayTokens = new java.util.ArrayList<>();
    private boolean overlayFullscreen;

    /** 打开一个二级页；fullscreen=true 时把窗口切成直排全屏（排版画布需要真实全屏尺寸） */
    private void overlayShowPage(View content, boolean fullscreen, Runnable onHide) {
        overlayShowPage(content, fullscreen, onHide, null);
    }

    /** token 用来在 Activity 被系统重建后把同一页恢复出来（不保存控件状态，状态都在配置里） */
    private void overlayShowPage(View content, boolean fullscreen, Runnable onHide, String token) {
        if (overlayHost == null) return;
        if (overlayStack.isEmpty()) {
            overlayHost.removeAllViews();
            // 重建恢复时直接满不透明：这时候画面还没提交过，
            // 播淡入等于第一屏先露出主页再把它盖住 —— 那正是"重建时闪一下主页"。
            overlayHost.setAlpha(overlayRestoring ? 1f : 0f);
            overlayHost.setVisibility(View.VISIBLE);
            overlayFullscreen = fullscreen;
            if (fullscreen) enterFullscreenWindow();
            if (!overlayRestoring) overlayHost.animate().alpha(1f)
                    .setDuration(D_FAST).setInterpolator(STANDARD).start();
            else overlayHost.animate().cancel();
        }
        // 每一页都自己吞掉按下事件：否则点遮罩空白处，事件会继续派发给下层的
        // 底部工具条（字体页打开时点到「数字/标题/文案」就是这么来的）
        content.setClickable(true);
        overlayStack.add(content);
        overlayHides.add(onHide);
        overlayTokens.add(token);
        overlayHost.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** 关掉最上面那一页（各页面自己的收尾动作在这里跑） */
    /** 打开根级页面之前，先清掉可能残留的弹层（防止叠两层）。 */
    private void resetOverlayPages() {
        int guard = 0;
        while (guard++ < 6 && overlayHasPage()) {
            overlayCloseTop();
        }
    }

    private void overlayCloseTop() {
        if (overlayStack.isEmpty()) return;
        int last = overlayStack.size() - 1;
        View v = overlayStack.remove(last);
        Runnable r = overlayHides.remove(last);
        if (last < overlayTokens.size()) overlayTokens.remove(last);
        if (overlayHost != null) overlayHost.removeView(v);
        if (overlayStack.isEmpty() && overlayHost != null) {
            overlayHost.animate().cancel();
            overlayHost.setVisibility(View.GONE);
            if (overlayFullscreen) {
                overlayFullscreen = false;
                exitFullscreenWindow();
            }
        }
        if (r != null) r.run();
    }


    private boolean edPanelShown() {
        return edPanelRef != null && edPanelRef.getVisibility() == View.VISIBLE;
    }

    private boolean overlayHasPage() {
        return !overlayStack.isEmpty();
    }

    /** overlay 期间把 Activity 窗口切成直排全屏，让画布尺寸 = 全屏提醒页的尺寸 */
    private void enterFullscreenWindow() {
        try {
            android.view.Window win = getWindow();
            win.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                // 30 起 SYSTEM_UI_FLAG_* 被系统忽略，只有 InsetsController 真的能藏系统栏；
                // setDecorFitsSystemWindows 在高版本已无效，但低版本仍靠它，所以照旧保留
                win.setDecorFitsSystemWindows(false);
                Api30.hideBars(win);
            } else {
                win.getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
            }
        } catch (Throwable ignored) { }
    }

    private void exitFullscreenWindow() {
        try {
            android.view.Window win = getWindow();
            win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                win.setDecorFitsSystemWindows(true);
                Api30.showBars(win);      // 和 enter 对称：高版本只能用 InsetsController 还原
            } else {
                win.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
            applyChrome(null);
        } catch (Throwable ignored) { }
    }

    private GradientDrawable strokeRound(int fill, int radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(dp(1), stroke);
        return g;
    }

    private GradientDrawable roundBg(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private void placeBox(View box, FrameLayout stage, float x, float y) {
        int sw = stage.getWidth(), sh = stage.getHeight();
        if (sw <= 0 || sh <= 0 || box == null) return;
        // 还没量到自己的宽高时不能摆：那样会把左上角当成中心，元素整体偏右下半个框。
        // 第一次进编辑器就是这种情况（show() 之后这一帧还没 layout）。
        if (box.getWidth() <= 0 || box.getHeight() <= 0) return;
        box.setX(x * sw - box.getWidth() / 2f);
        box.setY(y * sh - box.getHeight() / 2f);
    }

    /** 旋转角显示：文字反向旋转抵消框的旋转，始终正着看；带兜底，手势被打断也会消失 */
    private void showDeg(TextView deg, View box, float rot) {
        if (deg == null || box == null) return;
        deg.setVisibility(View.VISIBLE);
        deg.setText(degText(rot));
        deg.setX(box.getX() + box.getWidth() / 2f - deg.getWidth() / 2f);
        float dy = box.getY() - dp(30);
        // 元素贴近顶部时标签会被顶出屏幕，改挂到框下面
        if (dy < dp(36)) dy = box.getY() + box.getHeight() + dp(8);
        deg.setY(dy);
        deg.removeCallbacks(degHider);
        deg.postDelayed(degHider, 1500);
    }

    /** 把所有角度标签收掉（延迟兜底 + 手势结束时共用） */
    private final Runnable degHider = new Runnable() {
        @Override public void run() {
            if (edDegTags == null) return;
            for (TextView t : edDegTags) if (t != null) t.setVisibility(View.GONE);
        }
    };

    /**
     * 元素手势（几何判定，不靠额外的视图去接事件）：
     *   按在框角 28dp 以内 → 径向拖缩放（对角固定）、绕圈拖旋转；
     *   按在框内其它位置 → 拖动移动。
     * 之前用独立抓手视图，按"看得见的那个角"时手指仍落在框里、事件进了拖动，
     * 于是角上怎么按都在拖整体 —— 改成按坐标算，就不会有这个问题。
     */
    private void bindEl(final View box, final FrameLayout stage, final int kind,
                        final TextView[] els, final PosterFit.Glow numGlow) {
        box.setOnTouchListener(new View.OnTouchListener() {
            float ddx, ddy;          // 拖动基准
            boolean moved;
            long lastTapAt;          // 双击改字计时
            int mode;                // -1 拖动 / 0 未定 / 1 缩放 / 2 旋转
            int csx = -1, csy = -1;  // 哪个角
            float c0x, c0y, hw0, hh0, s0, rot0, L, r0, anchorX, anchorY;
            float curScale, curRot, lastX, lastY, tSum, rSum, accum;
            float pinchDist0, pinchAng0;   // 双指起手的间距 / 角度
            long lastAvoidAt;              // 拖动中避让评估的节流时间戳
            final int[] sloc = new int[2];
            @Override public boolean onTouch(View view, android.view.MotionEvent e) {
                stage.getLocationOnScreen(sloc);
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN: {
                        setChromeDim(false);
                        if (edChromeHidden) setChromeHidden(false);
                        select(kind);   // 只在按下时刷新一次面板，别每帧调
                        float px = e.getRawX() - sloc[0];
                        float py = e.getRawY() - sloc[1];
                        int ci = hitCorner(kind, px, py);
                        if (ci >= 0) {
                            mode = 0;
                            csx = (ci == 0 || ci == 2) ? -1 : 1;
                            csy = (ci < 2) ? -1 : 1;
                            Config c = edCfg();
                            s0 = Config.scaleOf(c, kind);
                            rot0 = Config.rotOf(c, kind);
                            curScale = s0;
                            curRot = rot0;
                            hw0 = Math.max(1f, box.getWidth() / 2f);
                            hh0 = Math.max(1f, box.getHeight() / 2f);
                            c0x = box.getX() + hw0;
                            c0y = box.getY() + hh0;
                            lastX = px;
                            lastY = py;
                            float d0 = (float) Math.hypot(px - c0x, py - c0y);
                            r0 = Math.max((float) dp(120), d0);
                            // L 决定"拖多远算一倍"：跟着框的尺寸走，横屏的大框别被 320dp 卡住，
                            // 否则手指刚一动就冲到 3.6x（或反过来几乎没反应）
                            L = Math.max((float) dp(140),
                                    Math.min((float) dp(460),
                                            (float) Math.hypot(hw0, hh0) * 1.1f));
                            float th = (float) Math.toRadians(rot0);
                            float co = (float) Math.cos(th), si = (float) Math.sin(th);
                            float ox = csx * hw0, oy = csy * hh0;
                            anchorX = c0x - (ox * co - oy * si);
                            anchorY = c0y - (ox * si + oy * co);
                            tSum = 0f; rSum = 0f; accum = 0f;
                            edScalingKind = kind;
                            showDeg(edDegTags == null ? null : edDegTags[kind], box, rot0);
                            return true;
                        }
                        mode = -1;
                        ddx = view.getX() + sloc[0] - e.getRawX();
                        ddy = view.getY() + sloc[1] - e.getRawY();
                        moved = false;
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_POINTER_DOWN: {
                        // 双指：手指不必精确捏在框角上，任意位置张合=缩放、转动=改角度
                        if (e.getPointerCount() >= 2) {
                            Config c = edCfg();
                            mode = 3;
                            curScale = Config.scaleOf(c, kind);
                            curRot = box.getRotation();
                            s0 = curScale;
                            rot0 = curRot;
                            float dxp = e.getX(1) - e.getX(0);
                            float dyp = e.getY(1) - e.getY(0);
                            pinchDist0 = Math.max(dp(24), (float) Math.hypot(dxp, dyp));
                            pinchAng0 = (float) Math.toDegrees(Math.atan2(dyp, dxp));
                            edScalingKind = kind;
                            if (edGuideV != null) edGuideV.setVisibility(View.GONE);
                            showDeg(edDegTags == null ? null : edDegTags[kind], box, curRot);
                            setChromeDim(true);
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_MOVE: {
                        if (mode == 3) {
                            if (e.getPointerCount() < 2) return true;
                            float dxp = e.getX(1) - e.getX(0);
                            float dyp = e.getY(1) - e.getY(0);
                            float dist = Math.max(dp(24), (float) Math.hypot(dxp, dyp));
                            float ang = (float) Math.toDegrees(Math.atan2(dyp, dxp));
                            float nsc = clamp(s0 * (dist / pinchDist0),
                                    Ui.SCALE_MIN, Ui.SCALE_MAX);
                            curScale = nsc;
                            els[kind].setTextSize(edBase[kind] * nsc);
                            curRot = rot0 + (ang - pinchAng0);
                            box.setRotation(curRot);
                            showDeg(edDegTags == null ? null : edDegTags[kind], box, curRot);
                            return true;
                        }
                        if (mode == -1) {
                            if (e.getPointerCount() > 1) return true;
                            setChromeDim(true);
                            float nx = e.getRawX() + ddx - sloc[0];
                            float ny = e.getRawY() + ddy - sloc[1];
                            int sw = stage.getWidth(), sh = stage.getHeight();
                            nx = Math.max(-view.getWidth() * 0.3f,
                                    Math.min(sw - view.getWidth() * 0.7f, nx));
                            ny = Math.max(-view.getHeight() * 0.3f,
                                    Math.min(sh - view.getHeight() * 0.7f, ny));
                            // 中线辅助：拖动时现身，靠近中线变亮并吸过去
                            float mid = sw / 2f;
                            float cxNow = nx + view.getWidth() / 2f;
                            boolean snapMid = Math.abs(cxNow - mid) < dp(10);
                            if (edGuideV != null) {
                                edGuideV.setVisibility(View.VISIBLE);
                                edGuideV.setBackgroundColor(snapMid ? 0xCCFFFFFF : 0x44FFFFFF);
                                edGuideV.setX(mid - dp(0.5f));
                            }
                            if (snapMid) {
                                nx = mid - view.getWidth() / 2f;
                            }
                            view.setX(nx);
                            view.setY(ny);
                            moved = true;
                            if (edDockAvoid != null) {
                                long now2 = android.os.SystemClock.uptimeMillis();
                                if (now2 - lastAvoidAt > 90) {   // 拖动中实时让开，但别每帧都算
                                    lastAvoidAt = now2;
                                    edDockAvoid.run();
                                }
                            }
                            if (kind == 0 && numGlow != null && sw > 0 && sh > 0) {
                                numGlow.setCenter((nx + view.getWidth() / 2f) / sw,
                                        (ny + view.getHeight() / 2f) / sh);
                            }
                            return true;
                        }
                        float px = e.getRawX() - sloc[0];
                        float py = e.getRawY() - sloc[1];
                        float dx = px - lastX, dy = py - lastY;
                        lastX = px;
                        lastY = py;
                        float rx = px - c0x, ry = py - c0y;
                        float rr = Math.max(1f, (float) Math.hypot(rx, ry));
                        float ux = rx / rr, uy = ry / rr;
                        float tpx = dx * (-uy) + dy * ux;
                        float rpx = dx * ux + dy * uy;
                        tSum += tpx;
                        rSum += rpx;
                        if (mode == 0) {
                            float dz = dp(3);
                            if (Math.abs(tSum) > dz || Math.abs(rSum) > dz) {
                                mode = (Math.abs(tSum) > Math.abs(rSum)) ? 2 : 1;
                            }
                        }
                        if (mode == 2) {
                            accum += (float) Math.toDegrees(tpx / r0);
                            curRot = rot0 + accum;
                            box.setRotation(curRot);
                            showDeg(edDegTags == null ? null : edDegTags[kind], box, curRot);
                        } else if (mode == 1) {
                            float nsc = clamp(s0 * (1f + rSum / L), Ui.SCALE_MIN, Ui.SCALE_MAX);
                            if (Math.abs(nsc - curScale) / Math.max(0.01f, curScale) > 0.01f) {
                                curScale = nsc;
                                els[kind].setTextSize(edBase[kind] * nsc);
                                edFixPending = true;
                                edFixKind = kind;
                                edFixSx = csx;
                                edFixSy = csy;
                                edFixAx = anchorX;
                                edFixAy = anchorY;
                                edFixRot = rot0;
                            }
                        }
                        return true;
                    }
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL: {
                        // 必须放在最前面：下面 mode==-1 的分支有多个提前 return，
                        // 恢复一旦写在后面，拖完一次工具条就永久停在 22% 透明度（截图里的鬼影）
                        setChromeDim(false);
                        if (edDockAvoid != null) edDockAvoid.run();
                        if (mode == -1) {
                            if (edGuideV != null) edGuideV.setVisibility(View.GONE);
                            if (!moved) {
                                if ((kind == 1 || kind == 2)
                                        && e.getActionMasked() == android.view.MotionEvent.ACTION_UP) {
                                    long now = android.os.SystemClock.uptimeMillis();
                                    if (now - lastTapAt < 320L) {
                                        lastTapAt = 0L;
                                        openTextEditor(kind, els);
                                    } else {
                                        lastTapAt = now;
                                    }
                                }
                                return true;
                            }
                            int sw = stage.getWidth(), sh = stage.getHeight();
                            edPutPos(kind,
                                    (view.getX() + view.getWidth() / 2f) / Math.max(1, sw),
                                    (view.getY() + view.getHeight() / 2f) / Math.max(1, sh));
                            return true;
                        }
                        setChromeDim(false);
                        if (mode == 3) {
                            // 双指松手：和角手势走同一套落盘
                            edScalingKind = -1;
                            edFixPending = false;
                            final float fs = curScale, fr = curRot;
                            box.post(new Runnable() {
                                @Override public void run() {
                                    int sw2 = Math.max(1, stage.getWidth());
                                    int sh2 = Math.max(1, stage.getHeight());
                                    edPutKind(kind, "Rot", fr);
                                    edPutKind(kind, "Scale", fs);
                                    edPutPos(kind,
                                            (box.getX() + box.getWidth() / 2f) / sw2,
                                            (box.getY() + box.getHeight() / 2f) / sh2);
                                    if (kind == 0 && numGlow != null) {
                                        numGlow.setCenter(
                                                (box.getX() + box.getWidth() / 2f) / sw2,
                                                (box.getY() + box.getHeight() / 2f) / sh2);
                                    }
                                }
                            });
                            return true;
                        }
                        if (mode == 2) {
                            float rn = ((curRot % 360f) + 360f) % 360f;
                            if (rn > 180f) rn -= 360f;
                            float snap = Math.round(rn / 90f) * 90f;
                            if (Math.abs(snap - rn) < 6f) {
                                curRot += snap - rn;
                                box.setRotation(curRot);
                            }
                        }
                        edScalingKind = -1;
                        edFixPending = false;
                        box.post(new Runnable() {
                            @Override public void run() {
                                int sw = Math.max(1, stage.getWidth());
                                int sh = Math.max(1, stage.getHeight());
                                edPutKind(kind, "Rot", curRot);
                                edPutKind(kind, "Scale", curScale);
                                edPutPos(kind,
                                        (box.getX() + box.getWidth() / 2f) / sw,
                                        (box.getY() + box.getHeight() / 2f) / sh);
                            }
                        });
                        return true;
                    }
                }
                return true;
            }
        });
    }

    /**
     * 单独修改这张图的标题或文案：写进 L.<bg>.titleText / msgText，
     * 绝不改别的图或全局文案；点「恢复默认」则删掉该键，回落到全局默认文案。
     */
    private void openTextEditor(final int kind, final TextView[] els) {
        if (kind != 1 && kind != 2) return;
        final String prop = (kind == 1) ? Layout.TITLE_TEXT : Layout.MSG_TEXT;
        final String what = (kind == 1) ? "标题" : "说明文案";
        final Config baseCfg = Config.load(this, null);
        final String defText = (kind == 1) ? baseCfg.title : baseCfg.message;
        final Config curCfg = edCfg();
        final String curText = (kind == 1) ? curCfg.title : curCfg.message;

        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);

        card.addView(tv("编辑" + what, FS_HEAD_S, TITLE, true));
        boolean hasOwn = Layout.isSet(this, edBg, prop, edLand)
                && !Layout.s(this, edBg, prop).isEmpty();
        TextView sub = tv(hasOwn ? "当前使用这张图的独立文字" : "只保存在当前背景图，不影响其他图片",
                FS_CAPTION, BODY, false);
        sub.setAlpha(0.75f);
        sub.setPadding(0, dp(4), 0, dp(8));
        card.addView(sub);

        final EditText et = editText(curText);
        if (kind == 2) et.setMinLines(3);
        else et.setSingleLine(false);
        et.setSelection(et.getText().length());
        card.addView(et);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        btns.setPadding(0, dp(12), 0, 0);

        TextView resetBtn = tv("恢复默认", FS_LABEL, ACCENT, false);
        resetBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
        resetBtn.setBackground(ripple(0x00000000, R_CHIP));
        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Layout.remove(MainActivity.this, edBg, prop, edLand);
                overlayCloseTop();
                if (edLook != null) edLook.run();
                Toast.makeText(MainActivity.this, "已恢复默认" + what, Toast.LENGTH_SHORT).show();
            }
        });
        btns.addView(resetBtn);

        View spc = new View(this);
        btns.addView(spc, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel);

        TextView okBtn = tv("保存", FS_TITLE, ACCENT_ON, true);
        okBtn.setPadding(dp(20), dp(8), dp(20), dp(8));
        okBtn.setBackground(ripple(ACCENT, R_ROW));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(8);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String val = et.getText().toString().trim();
                if (val.isEmpty() || val.equals(defText)) {
                    // 恢复默认 = 回到全局默认文案。横屏不能只删键：删了会回落到竖屏那套的文字，
                    // 这里写空串把它钉成"这一层没有自己的文字"（readLayout 见空串就用全局默认）。
                    if (edLand) Layout.putFor(MainActivity.this, edBg, edLand, prop, "");
                    else Layout.remove(MainActivity.this, edBg, prop, false);
                } else {
                    Layout.putFor(MainActivity.this, edBg, edLand, prop, val);
                }
                overlayCloseTop();
                if (edLook != null) edLook.run();
            }
        });
        btns.addView(okBtn, olp);
        card.addView(btns);

        fh.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.88f, 420), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        // 键盘会盖住卡片：排版页把窗口切成了 FLAG_LAYOUT_NO_LIMITS + decorFitsSystemWindows(false)，
        // 窗口不因键盘缩放，卡片居中后下半截正好落在键盘底下。把 IME 高度做成 fh 自己的 padding，
        // CENTER 的居中区域就自动落在键盘上方；键盘收起（IME = 0）时 padding 归零，页面不留白。
        // fh 是 MATCH_PARENT 且自带点击监听，padding 不改它的边界，点空白照样能关。
        final int[] insetNow = { -1, -1 };   // 上次生效的 {顶栏, 键盘}，同一份 inset 不重复设 padding
        fh.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int top, ime;
                if (Build.VERSION.SDK_INT >= 30) {
                    top = Api30.barTop(in);
                    ime = Api30.imeBottom(in);
                } else {
                    top = in.getSystemWindowInsetTop();
                    ime = in.getSystemWindowInsetBottom();
                }
                if (top < 0) top = 0;
                if (ime < 0) ime = 0;
                if (top != insetNow[0] || ime != insetNow[1]) {
                    insetNow[0] = top;
                    insetNow[1] = ime;
                    v.setPadding(0, top, 0, ime);
                }
                return in;      // 不消费：卡片里的控件还要按原样拿 inset
            }
        });
        overlayShowPage(fh, false, null, null);
        // 这一页是刚 addView 进来的，首帧可能赶不上窗口那次分发，补发一次。
        // 只在监听外调：在监听里调会自己喂自己。
        fh.requestApplyInsets();
    }

    /** API 30+ 的 WindowInsets.Type 在老系统上不存在，单独成类，老系统做类验证时不会碰到 */
    private static final class Api30 {
        static int imeBottom(WindowInsets in) {
            return in.getInsets(WindowInsets.Type.ime()).bottom;
        }
        static int barTop(WindowInsets in) {
            // 连带刘海/挖孔一起算：排版页把系统栏藏了，systemBars().top 会是 0，
            // 只剩挖孔的区域还要让出来，否则卡片标题会压到挖孔上。
            return in.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout()).top;
        }
        /**
         * 藏掉系统栏。老系统的 SYSTEM_UI_FLAG_* 在 30 起被忽略，
         * 只有 InsetsController 能让排版页真正铺满；swipe 手势仍能临时唤出。
         */
        static void hideBars(android.view.Window w) {
            android.view.WindowInsetsController ic = w.getInsetsController();
            if (ic == null) return;      // 极早期窗口还没挂上 decor，什么也不用做
            ic.hide(WindowInsets.Type.systemBars());
            ic.setSystemBarsBehavior(
                    android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        /** 恢复系统栏，和 hideBars 成对调用 */
        /** 隐藏系统栏后 systemBars() 会返回 0，这里要的是「物理上该让开多少」 */
        static int stableTop(WindowInsets in) {
            return in.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() | WindowInsets.Type.displayCutout()).top;
        }

        /** 底部：系统栏 / 手势条 / 强制手势区取最大，避免工具条压在上滑返回的判定带上 */
        static int stableBottom(WindowInsets in) {
            int a = in.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()).bottom;
            int b = in.getInsets(WindowInsets.Type.systemGestures()).bottom;
            int c = in.getInsets(WindowInsets.Type.mandatorySystemGestures()).bottom;
            return Math.max(a, Math.max(b, c));
        }

        static void showBars(android.view.Window w) {
            android.view.WindowInsetsController ic = w.getInsetsController();
            if (ic != null) ic.show(WindowInsets.Type.systemBars());
        }
    }

    /** 命中哪个角：离框角 28dp 以内算命中（按框的实际旋转算），没命中返回 -1 */
    private int hitCorner(int kind, float px, float py) {
        FrameLayout box = edBoxes[kind];
        if (box == null) return -1;
        float hw = box.getWidth() / 2f, hh = box.getHeight() / 2f;
        if (hw <= 0 || hh <= 0) return -1;
        float cx = box.getX() + hw, cy = box.getY() + hh;
        float th = (float) Math.toRadians(Config.rotOf(edCfg(), kind));
        float co = (float) Math.cos(th), si = (float) Math.sin(th);
        // ① 小框（数字默认就很小，短边常常不到 46dp）根本不挂角手势：
        //    一个指尖就 24dp 宽，任何角判定圈都会把整块拖动区吃光，"想拖却拖不动"就是这么来的。
        //    小框的缩放/旋转交给双指（画布任意位置都能用）和底部滑块。
        if (Math.min(hw, hh) * 2f < dp(46)) return -1;
        // ② 大框才给角：半径取 24dp 与短边 0.42 倍中的小者，
        //    保证框中央永远留着不少于短边一半的纯拖动区。
        float max = Math.min(dp(24), Math.min(hw, hh) * 0.42f);
        int best = -1;
        float bestD = max;
        for (int i = 0; i < 4; i++) {
            float ox = ((i == 0 || i == 2) ? -1 : 1) * hw;
            float oy = ((i < 2) ? -1 : 1) * hh;
            float ax = cx + ox * co - oy * si;
            float ay = cy + ox * si + oy * co;
            float d = (float) Math.hypot(px - ax, py - ay);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 字体弹窗：跟随主题，分「内置 / 已下载 / 可下载」三段，行高统一、右侧有选中勾 */
    /** 网格格子：宽度由等分权重决定，高度按宽度正方形实测 */
    private FrameLayout squareCell() {
        return new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                int side = MeasureSpec.getSize(w);
                super.onMeasure(MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY));
            }
        };
    }

    /** 字体页的列表内容：系统 / 已下载 / 导入 / 可下载。刷新时整体重建。 */
    private void fillFontList(LinearLayout list, final int kind) {
        list.removeAllViews();
        String what = kind == 0 ? "数字" : kind == 1 ? "标题" : "文案";
        String rawCur = Config.fontOf(edCfg(), kind);
        final String cur = rawCur != null && rawCur.startsWith("file:") ? rawCur : "";
        // 内置字库整体去掉：只留一个系统字体（id 为空串）
        list.addView(fontSection("系统"));
        list.addView(fontRow(kind, "", "系统", cur));

        Fonts.sweep(this);              // 上次删失败改名藏起来的 .del 残留，这里补删
        java.io.File[] files = Fonts.dir(this).listFiles();
        boolean anyFile = false;
        if (files != null) {
            for (final java.io.File f : files) {
                if (!f.getName().endsWith(".ttf") && !f.getName().endsWith(".otf")) continue;
                if (!anyFile) {
                    list.addView(fontSection("已下载，长按可删除"));
                    anyFile = true;
                }
                View frow = fontRow(kind, "file:" + f.getName(),
                        fontDisplayName(f.getName()), cur);
                final java.io.File df = f;
                frow.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        confirmFontDelete(kind, df.getName());   // 删之前先问一次
                        return true;
                    }
                });
                list.addView(frow);
            }
        }

        list.addView(fontSection("导入"));
        LinearLayout impRow = new LinearLayout(this);
        impRow.setOrientation(LinearLayout.HORIZONTAL);
        impRow.setGravity(Gravity.CENTER_VERTICAL);
        impRow.setPadding(dp(10), 0, dp(10), 0);
        impRow.setBackground(ripple(0x00000000, R_PILL));
        TextView impName = tv("从文件导入", FS_TITLE, TITLE, false);
        impName.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        impRow.addView(impName);
        TextView impTip = tv("选 .ttf / .otf", FS_DIAG, BODY, false);
        impTip.setAlpha(0.7f);
        impRow.addView(impTip);
        impRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                fontPickKind = kind;
                pickFontFile();
            }
        });
        // 最小高度而不是死高：系统字号 1.5× 以上时固定 46dp 会把文字切掉
        impRow.setMinimumHeight(dp(46));
        impRow.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        list.addView(impRow);

        // 已经下过的字体只留在「已下载」段，不再重复出现在这里
        int offerLeft = 0;
        for (String[] o : FONT_OFFER) {
            if (!new java.io.File(Fonts.dir(this), o[1]).exists()) offerLeft++;
        }
        if (offerLeft > 0) {
            list.addView(fontSection("可下载"));
            TextView fitNote = tv("日文字体对简体字覆盖有限，缺字会回落到系统字体",
                    FS_MICRO, BODY, false);
            fitNote.setAlpha(0.6f);
            fitNote.setPadding(dp(4), 0, dp(4), dp(2));
            list.addView(fitNote);
        }
        for (final String[] o : FONT_OFFER) {
            final boolean got = new java.io.File(Fonts.dir(this), o[1]).exists();
            if (got) continue;                              // 已下载的交给上面那段
            final boolean busy = o[1].equals(dlFile);

            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            // 正在下载的那一行整行提亮，一眼看出"这行在处理"
            cell.setBackground(busy ? roundBg(0x22AEC6FF, 12) : ripple(0x00000000, R_PILL));

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(4), dp(4), dp(4));
            TextView nm = tv(o[0], FS_TITLE, TITLE, false);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(nm);
            final boolean failed = !busy && o[1].equals(dlFailName);
            TextView pill = tv(busy ? dlText() : (failed ? "重试" : (got ? "应用" : "下载")),
                    FS_CAPTION, busy ? 0xFF0B1220 : (failed ? 0xFFD9534F : ACCENT), true);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(dp(12), dp(6), dp(12), dp(6));
            if (busy) {
                // 下载中：实心淡蓝 + 等宽数字，百分比不会左右跳
                pill.setBackground(roundBg(0xFFAEC6FF, 10));
                pill.setTypeface(android.graphics.Typeface.MONOSPACE,
                        android.graphics.Typeface.BOLD);
            } else {
                pill.setBackground(strokeRound((ACCENT & 0x00FFFFFF) | 0x24000000, 10,
                        (ACCENT & 0x00FFFFFF) | 0x40000000));
            }
            pill.setMinWidth(dp(58));
            row.addView(pill);
            // 同样改成最小高度：大字号下这一行要能自己长高，不能把名字和按钮切掉
            row.setMinimumHeight(dp(44));
            cell.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // 下载进度条：平时不占位，只有正在下的那一行才露出来
            LinearLayout pw = new LinearLayout(this);
            pw.setOrientation(LinearLayout.VERTICAL);
            pw.setPadding(dp(6), 0, dp(6), dp(6));
            LinearLayout bar = new LinearLayout(this);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            // 轨道换成 40% 白：深色模式下原来的 DIVIDER 和背景几乎同色，等于看不见
            bar.setBackground(roundBg(0x66FFFFFF, 3));
            View fill = new View(this);
            fill.setBackground(roundBg(0xFFAEC6FF, 3));
            View rest = new View(this);
            bar.addView(fill, new LinearLayout.LayoutParams(0, dp(5), 0.01f));
            bar.addView(rest, new LinearLayout.LayoutParams(0, dp(5), 100f));
            pw.addView(bar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(5)));
            pw.setVisibility(busy ? View.VISIBLE : View.GONE);
            cell.addView(pw);
            if (busy) { dlPill = pill; dlFill = fill; dlRest = rest; dlBar = pw; }

            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (o[1].equals(dlFile)) {
                        // 再点一下就是取消：镜像被墙时进度条能卡好几分钟，得给用户一条退路。
                        // 真正收手在读循环里做，这里只置标记（不能在这一行直接删 .part，
                        // 下载线程还在往里写）
                        dlCancel = true;
                        Toast.makeText(MainActivity.this, "已取消下载",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (new java.io.File(Fonts.dir(MainActivity.this), o[1]).exists()) {
                        applyFont(kind, "file:" + o[1]);
                        Toast.makeText(MainActivity.this, "已应用到" + what + "：" + o[0],
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    // 就地切成「下载中」：只改这一行的按钮和进度条，不重建列表
                    // （重建会把滚动位置弹回顶部）
                    dlFile = o[1];
                    dlPct = -1;
                    dlPill = pill;
                    dlFill = fill;
                    dlRest = rest;
                    dlBar = pw;
                    pw.setVisibility(View.VISIBLE);
                    pill.setText(dlText());
                    // 下载期间字体页保持打开：关掉它会连带关掉下面的排版页
                    downloadFont(kind, o[0], o[1], o[2]);
                }
            });
            if (got) {   // 已下过的，这行也能长按删除，和「已下载」段一个规则
                cell.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) {
                        confirmFontDelete(kind, o[1]);
                        return true;
                    }
                });
            }
            list.addView(cell, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private void openFontPicker(final int kind) {
        final String what = kind == 0 ? "数字" : kind == 1 ? "标题" : "文案";

        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(8));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);

        card.addView(tv("字体", FS_HEAD_S, TITLE, true));
        TextView sub = tv("只作用于「" + what + "」，选中立即生效；下载的字体只存本机",
                FS_DIAG, BODY, false);
        sub.setAlpha(0.75f);
        sub.setPadding(0, dp(3), 0, dp(2));
        card.addView(sub);
        TextView sub2 = tv("长按下方「全部应用」可应用到所有图片", FS_DIAG, BODY, false);
        sub2.setAlpha(0.55f);
        sub2.setPadding(0, 0, 0, dp(2));
        card.addView(sub2);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(4), 0, dp(4));      // 上下留一点，滚动时半行不会贴着标题/按钮

        // 细线分隔：列表区和上方说明、下方按钮各有一道，滚动边界不再"糊在一起"
        View sepTop = new View(this);
        sepTop.setBackgroundColor(dark ? 0x1AFFFFFF : 0x0F000000);
        card.addView(sepTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.addView(list);

        // 列表高度按「屏幕剩下的空间」算：头部 + 底部按钮先扣掉，再留两倍边距，
        // 这样卡片整体一定放得进屏幕，不会出现内容压到标题或按钮上的情况
        int listH = Ui.hPx(this) - dp(340);
        listH = Math.max(dp(120), Math.min(listH, dp(420)));
        card.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, listH));

        // 列表内容整块交给 fillFontList：下载/导入/删除后原地刷新。
        // 以前是「关掉字体页再重开」，那一步会把下面的排版页一起关掉，
        // 排版页收尾时还会回滚到进编辑器时的快照 —— 刚应用的字体就被抹掉了。
        fontPageRefresh = new Runnable() {
            @Override public void run() { fillFontList(list, kind); }
        };
        fillFontList(list, kind);
        // 注意：这里以后不要再 overlayCloseTop()/openFontPicker() 刷新，
        // 那会连带关掉排版页并触发回滚。

        View sepBottom = new View(this);
        sepBottom.setBackgroundColor(dark ? 0x1AFFFFFF : 0x0F000000);
        card.addView(sepBottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(0, dp(6), 0, 0);
        // 全部应用：点=当前这张图的数字/标题/文案，长按=所有图片一起
        TextView allBtn = tv("全部应用", FS_TITLE, ACCENT, true);
        allBtn.setPadding(dp(2), dp(10), dp(2), dp(10));
        allBtn.setBackground(ripple(0x00000000, R_PILL));
        allBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { applyFontAll(kind, false); }
        });
        allBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                confirmFontAll(kind);   // 会写全部图片，先确认
                return true;
            }
        });
        foot.addView(allBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView close = tv("关闭", FS_TITLE, ACCENT, true);
        close.setPadding(dp(20), dp(10), dp(20), dp(10));
        close.setBackground(ripple(0x00000000, R_PILL));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        foot.addView(close);
        card.addView(foot);

        android.widget.ScrollView cardScroll = new android.widget.ScrollView(this);
        cardScroll.setVerticalScrollBarEnabled(false);
        cardScroll.addView(card);
        fh.addView(cardScroll, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.9f, 420), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        // 量完再限高：内容比屏幕高时整张卡改成内部滚动，绝不让它压到屏幕外
        cardScroll.post(new Runnable() {
            @Override public void run() {
                int maxH = Math.round(Ui.hPx(MainActivity.this) * 0.82f);
                if (cardScroll.getHeight() > maxH) {
                    android.view.ViewGroup.LayoutParams lp = cardScroll.getLayoutParams();
                    lp.height = maxH;
                    cardScroll.setLayoutParams(lp);
                }
            }
        });
        card.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        // 页面关掉后清掉刷新回调，避免野引用留着不放
        overlayShowPage(fh, false, new Runnable() {
            @Override public void run() { fontPageRefresh = null; }
        }, "font:" + kind);
    }

    /** 分区小标题 */
    private TextView fontSection(String t) {
        TextView v = tv(t, FS_DIAG, BODY, false);
        v.setAlpha(0.6f);
        v.setPadding(dp(4), dp(12), dp(4), dp(4));
        return v;
    }

    /** 一行字体：名称 + 用该字体渲染的示例 + 右侧选中勾 */
    private View fontRow(final int kind, final String id, String name, String curId) {
        boolean on = id.equals(curId);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), 0, dp(10), 0);
        row.setBackground(on ? strokeRound((ACCENT & 0x00FFFFFF) | 0x1F000000, 12,
                (ACCENT & 0x00FFFFFF) | 0x30000000) : ripple(0x00000000, R_PILL));

        TextView nm = tv(name, FS_LABEL, on ? ACCENT : TITLE, on);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nm.setLayoutParams(new LinearLayout.LayoutParams(dp(100),
                ViewGroup.LayoutParams.WRAP_CONTENT));   // 中文名最长 7 个字（站酷庆科黄油体），别截成省略号
        row.addView(nm);

        TextView sample = tv(sample(), FS_BASE, on ? ACCENT : BODY, false);
        sample.setTypeface(Fonts.get(this, id));
        sample.setMaxLines(1);
        sample.setEllipsize(android.text.TextUtils.TruncateAt.END);
        sample.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(sample);

        TextView tick = tv(on ? "✓" : "", FS_BASE, ACCENT, true);
        tick.setGravity(Gravity.END);
        tick.setLayoutParams(new LinearLayout.LayoutParams(dp(20),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(tick);

        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                applyFont(kind, id);        // applyFont 里会原地刷新列表的选中态
            }
        });
        // 高度交给内容：大字号时自适应长高，46dp 只当下限
        row.setMinimumHeight(dp(46));
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /**
     * 「全部应用」：把当前元素选中的字体套到 数字 / 标题 / 文案 三个元素上。
     * allImages=true 时连所有背景图的独立排版（以及纯色底那套）一起拉平，
     * 否则只改当前编辑的这张图。
     */
    /**
     * 长按「全部应用」的确认页。这一步会把字体写进每一张图的记录（还有模板），
     * 而且没有撤销，所以先问一次；确认后再关掉这一页、执行写入，
     * 字体页留在下面不动（不关它，免得连带关掉排版页触发回滚）。
     */
    private void confirmFontAll(final int kind) {
        final String id = Config.fontOf(edCfg(), kind);
        final int n = Math.max(1, BgStore.list(this).size());
        final String name = fontName(id);

        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);

        card.addView(tv("应用到所有图片？", FS_HEAD_S, TITLE, true));
        TextView sub = tv("把「" + name + "」写到全部 " + n
                + " 张图片的数字 / 标题 / 文案，并设为以后的默认字体。这一步不能撤销。",
                FS_CAPTION, BODY, false);
        sub.setAlpha(0.8f);
        sub.setPadding(0, dp(6), 0, dp(4));
        card.addView(sub);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(12), 0, 0);

        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel);

        TextView okBtn = tv("全部应用", FS_TITLE, ACCENT_ON, true);
        okBtn.setPadding(dp(20), dp(8), dp(20), dp(8));
        okBtn.setBackground(ripple(ACCENT, R_ROW));
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(8);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();          // 只收掉这一页，字体页留着
                applyFontAll(kind, true);
            }
        });
        btns.addView(okBtn, olp);
        card.addView(btns);

        fh.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.86f, 400), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }   // 吃掉空白点击，别误关
        });
        overlayShowPage(fh, false, null, null);   // 和字体页同一个窗口模式，切过去不会闪
    }

    private void applyFontAll(int kind, boolean allImages) {
        String id = Config.fontOf(edCfg(), kind);
        int n = 1;
        if (allImages) {
            // 模板也一起改：以后新加的图不用再手动套一遍
            for (int k = 0; k < 3; k++) {
                Layout.put(this, null, Layout.propOf(k, "Font"), id);
            }
            // 每张图只写它自己的那一个字体键，不碰别的属性
            java.util.List<java.io.File> fs = BgStore.list(this);
            n = Math.max(1, fs.size());
            for (java.io.File f : fs) {
                for (int k = 0; k < 3; k++) {
                    Layout.put(this, f.getName(), Layout.propOf(k, "Font"), id);
                }
            }
            for (int k = 0; k < 3; k++) {
                Layout.put(this, Config.SOLID, Layout.propOf(k, "Font"), id);
            }
        }
        for (int k = 0; k < 3; k++) edPutKind(k, "Font", id);
        if (edLook != null) edLook.run();
        if (edFontNow != null) edFontNow.setText("字体：" + fontName(id) + "  ›");
        if (fontPageRefresh != null) fontPageRefresh.run();
        Toast.makeText(this, allImages
                        ? ("已应用到全部 " + n + " 张图片的数字 / 标题 / 文案")
                        : ("已应用到这张图的数字 / 标题 / 文案"),
                Toast.LENGTH_SHORT).show();
    }

    /** 把字体只写到某个元素上，并刷新编辑器预览 */
    private void applyFont(int kind, String id) {
        edPutKind(kind, "Font", id);
        if (edLook != null) edLook.run();
        if (edFontNow != null) edFontNow.setText("字体：" + fontName(id) + "  ›");
        // 字体页原地刷新选中态；不要用「关掉重开」那一套，
        // 那会连带关掉下面的排版页，排版页收尾时回滚把刚存的字体又抹掉。
        if (fontPageRefresh != null) fontPageRefresh.run();
    }

    private String sample() { return Config.DEF_TITLE + " 25"; }

    /** 后台下载字体到 files/fonts，完成后提示 */
    /**
     * 字体源。实测（手机网络）优先级：
     *   gcore.jsdelivr  ~2s    testingcf.jsdelivr ~3s    cdn.jsdelivr 6s+
     *   gh-proxy / ghproxy 走 GitHub 中转，几十秒起步，只当兜底
     * raw.githubusercontent.com 在国内容易被 RST，jsDelivr 主域名也会被重置，
     * 所以这里按顺序逐个试，任意一个成功就落盘。清华 TUNA 之类不镜像 google/fonts
     * 的 ttf，所以只能从 jsDelivr 的这几个边缘节点取。
     */
    /**
     * 可下载字体表：{显示名, 落地文件名, 源站路径}。
     * 显示名只认这张表（fontDisplayName 也查它）——
     * 以前另抄一份"文件名→中文名"的映射，新加的字体忘了同步，列表里就冒出英文文件名。
     */
    private static final String[][] FONT_OFFER = {
                // 中文（简/繁）
                {"毛笔楷书", "MaShanZheng-Regular.ttf", "ofl/mashanzheng/MaShanZheng-Regular.ttf"},
                {"连笔行书", "ZhiMangXing-Regular.ttf", "ofl/zhimangxing/ZhiMangXing-Regular.ttf"},
                {"清秀手写", "LongCang-Regular.ttf", "ofl/longcang/LongCang-Regular.ttf"},
                {"毛笔草书", "LiuJianMaoCao-Regular.ttf", "ofl/liujianmaocao/LiuJianMaoCao-Regular.ttf"},
                {"圆润卡通", "ZCOOLKuaiLe-Regular.ttf", "ofl/zcoolkuaile/ZCOOLKuaiLe-Regular.ttf"},
                {"细雅宋体", "ZCOOLXiaoWei-Regular.ttf", "ofl/zcoolxiaowei/ZCOOLXiaoWei-Regular.ttf"},
                {"粗圆黑体", "ZCOOLQingKeHuangYou-Regular.ttf",
                        "ofl/zcoolqingkehuangyou/ZCOOLQingKeHuangYou-Regular.ttf"},
                {"思源黑体", "NotoSansSC.ttf", "ofl/notosanssc/NotoSansSC%5Bwght%5D.ttf"},
                {"思源黑体·繁", "NotoSansTC.ttf", "ofl/notosanstc/NotoSansTC%5Bwght%5D.ttf"},
                {"文楷·繁", "LXGWWenKaiTC-Regular.ttf",
                        "ofl/lxgwwenkaitc/LXGWWenKaiTC-Regular.ttf"},
                // 日式字形，观感适合当标题
                {"日式明朝", "ShipporiMinchoB1-Regular.ttf",
                        "ofl/shipporiminchob1/ShipporiMinchoB1-Regular.ttf"},
                {"日式老明朝", "ZenOldMincho-Regular.ttf", "ofl/zenoldmincho/ZenOldMincho-Regular.ttf"},
                {"日式圆体", "ZenMaruGothic-Regular.ttf", "ofl/zenmarugothic/ZenMaruGothic-Regular.ttf"},
                {"日式胖圆", "MochiyPopOne-Regular.ttf", "ofl/mochiypopone/MochiyPopOne-Regular.ttf"},
                {"日式手账圆", "HachiMaruPop-Regular.ttf", "ofl/hachimarupop/HachiMaruPop-Regular.ttf"},
                {"日式硬笔", "ZenKurenaido-Regular.ttf", "ofl/zenkurenaido/ZenKurenaido-Regular.ttf"},
                {"日式装饰楷", "KaiseiDecol-Regular.ttf", "ofl/kaiseidecol/KaiseiDecol-Regular.ttf"},
                {"日式毛笔", "YujiBoku-Regular.ttf", "ofl/yujiboku/YujiBoku-Regular.ttf"},
                {"日式行舞", "YujiMai-Regular.ttf", "ofl/yujimai/YujiMai-Regular.ttf"},
                {"日式古隶", "YujiSyuku-Regular.ttf", "ofl/yujisyuku/YujiSyuku-Regular.ttf"},
                {"日式粗黑", "DelaGothicOne-Regular.ttf", "ofl/delagothicone/DelaGothicOne-Regular.ttf"},
    };

    private static final String[] FONT_BASES = {
            "https://gcore.jsdelivr.net/gh/google/fonts@main/",
            "https://testingcf.jsdelivr.net/gh/google/fonts@main/",
            "https://cdn.jsdelivr.net/gh/google/fonts@main/",
            "https://gh-proxy.com/https://raw.githubusercontent.com/google/fonts/main/",
            "https://ghproxy.net/https://raw.githubusercontent.com/google/fonts/main/",
    };

    private boolean fontDlBusy;
    /** 正在下载的字体文件名（null = 没有在下的），进度只画这一行 */
    private String dlFile;
    private String dlFailName;      // 上一次下载失败的字体（那一行显示"重试"）
    private android.animation.ValueAnimator dlIndet;   // 总大小未知时的来回扫描动画
    /** 取消标记：用户点「正在下载」那一下置真，读循环和换源循环都靠它收手 */
    private volatile boolean dlCancel;
    private int dlPct = -1;
    private TextView dlPill;
    private View dlFill;
    private View dlRest;
    private View dlBar;

    /** 下载按钮上的字：知道总大小就显示百分比，不知道就先写「下载中」 */
    private String dlText() {
        return dlPct < 0 ? "下载中" : Math.max(0, Math.min(100, dlPct)) + "%";
    }

    /**
     * 下载进度：只更新当前那一行的按钮文字和进度条，不重建列表
     * （重建会把用户正在滚的位置弹回顶部）。pct < 0 表示总大小未知。
     */
    private void dlPaint(final int pct) {
        dlPct = pct;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (dlPill != null) dlPill.setText(dlText());
                if (pct >= 0) {
                    stopIndeterminate();
                    setBarWeight(pct);
                } else {
                    startIndeterminate();       // 不知道总大小：跑一段来回扫的动画
                }
            }
        });
    }

    /** 进度条按百分比铺开（fill / rest 两个子 View 的权重相加为 100） */
    private void setBarWeight(float pct) {
        if (dlFill == null || dlRest == null) return;
        float w = Math.max(0f, Math.min(100f, pct));
        try {
            LinearLayout.LayoutParams a =
                    (LinearLayout.LayoutParams) dlFill.getLayoutParams();
            LinearLayout.LayoutParams b =
                    (LinearLayout.LayoutParams) dlRest.getLayoutParams();
            a.weight = Math.max(w, 0.01f);
            b.weight = Math.max(100f - w, 0.01f);
            dlFill.setLayoutParams(a);
            dlRest.setLayoutParams(b);
        } catch (Throwable ignored) { }
    }

    /** 总大小未知时的"在动"视觉：填充段在 12%~ 之间来回扫 */
    private void startIndeterminate() {
        if (dlIndet != null) return;
        if (dlFill == null || dlRest == null) return;
        if (!motion()) {           // 系统关动画：给一段静态填充，不起无限循环
            setBarWeight(25f);
            return;
        }
        dlIndet = android.animation.ValueAnimator.ofFloat(0.08f, 0.42f);
        dlIndet.setDuration(D_PROGRESS);
        dlIndet.setInterpolator(new android.view.animation.LinearInterpolator());
        dlIndet.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        dlIndet.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        dlIndet.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(android.animation.ValueAnimator a) {
                Object v = a.getAnimatedValue();
                if (v instanceof Float) setBarWeight(((Float) v) * 100f);
            }
        });
        dlIndet.start();
    }

    private void stopIndeterminate() {
        if (dlIndet == null) return;
        dlIndet.cancel();
        dlIndet = null;
    }

    /** 下载收尾：清掉进度状态，把这一行恢复成普通行 */
    private void dlFinish() {
        stopIndeterminate();
        dlFile = null;
        dlPct = -1;
        dlPill = null;
        dlFill = null;
        dlRest = null;
        dlBar = null;
    }

    /**
     * 删除字体前的确认页。删了就不能用（也不会自动重下），
     * 而且用到它的数字/标题/文案会回到系统字体，先说清楚再删。
     */
    private void confirmFontDelete(final int kind, final String fileName) {
        final String name = fontDisplayName(fileName);
        final int use = Layout.countFont(this, "file:" + fileName);

        final FrameLayout fh = new FrameLayout(this);
        fh.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);

        card.addView(tv("删除这个字体？", FS_HEAD_S, TITLE, true));
        TextView sub = tv("「" + name + "」"
                + (use > 0 ? "现在正被 " + use + " 处用到，删掉后这些地方会回到系统字体。" : "只存在本机，删掉要重新下载。"),
                FS_CAPTION, BODY, false);
        sub.setAlpha(0.8f);
        sub.setPadding(0, dp(6), 0, dp(4));
        card.addView(sub);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(12), 0, 0);
        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel);
        TextView okBtn = tv("删除", FS_TITLE, ACCENT_ON, true);
        okBtn.setPadding(dp(22), dp(8), dp(22), dp(8));
        okBtn.setBackground(ripple(dark ? DANGER_ON_DARK : DANGER, R_ROW));
        if (dark) okBtn.setTextColor(0xFF2B1412);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        olp.leftMargin = dp(8);
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                overlayCloseTop();          // 只收确认页，字体页留着
                doFontDelete(kind, fileName);
            }
        });
        btns.addView(okBtn, olp);
        card.addView(btns);

        fh.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.86f, 400), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        fh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }   // 吃掉空白点击，别误关
        });
        overlayShowPage(fh, false, null, null);
    }

    /**
     * 真删：先删文件（删不掉就改名藏起来，下次进页补删），
     * 再把所有层里指向它的字体键清掉 —— 只删文件不清引用，
     * 画面还按那个字体渲染/名字还挂着，就成了"删不干净"。
     */
    private void doFontDelete(final int kind, final String fileName) {
        String id = "file:" + fileName;
        // 先清引用再删文件：清引用时不用读字体文件，顺序反过来也没问题，
        // 但先清能让"文件删不掉"时也不会留下半套状态。
        int used = Layout.purgeFont(this, id);
        boolean gone = Fonts.remove(this, fileName);
        try {
            if (edLook != null) edLook.run();
        } catch (Throwable ignored) { }
        try {
            if (edFontNow != null) {
                int k = edSel;
                edFontNow.setText("字体：" + fontName(Config.fontOf(edCfg(), k)) + "  ›");
            }
        } catch (Throwable ignored) { }
        if (fontPageRefresh != null) fontPageRefresh.run();
        if (!gone) {
            Toast.makeText(this, "字体文件被占用，已从列表移除，重启后再清一次",
                    Toast.LENGTH_SHORT).show();
        } else if (used > 0) {
            Toast.makeText(this, "已删除「" + fontDisplayName(fileName) + "」，"
                    + used + " 处已回到系统字体", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "已删除「" + fontDisplayName(fileName) + "」",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void downloadFont(final int kind, final String label, final String fileName,
                              final String path) {
        if (fontDlBusy) {
            Toast.makeText(this, "还在下载中，稍等", Toast.LENGTH_SHORT).show();
            return;
        }
        fontDlBusy = true;
        dlCancel = false;       // 新一轮下载，清掉上一轮留下的取消标记
        dlFailName = null;
        // 记住发起下载时排版的是哪一层：下载完可能已经退出编辑器，那时 edBg 已被清空，
        // 再按 edBg 写就会落到模板上。
        final String target = edBg;
        dlFile = fileName;      // 行状态由点击处就地切换，这里只兜底记住文件名
        dlPct = -1;
        new Thread(new Runnable() {
            @Override public void run() {
                java.io.File out = new java.io.File(Fonts.dir(MainActivity.this), fileName);
                boolean ok = false;
                for (String base : FONT_BASES) {
                    if (dlCancel) break;    // 已取消就别再换下一个镜像重试，用户等着这一行变回来
                    if (fetchFont(base + path, out, new Fonts.Progress() {
                        @Override public void onProgress(int pct) { dlPaint(pct); }
                    })) { ok = true; break; }
                }
                final boolean done = ok;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        fontDlBusy = false;
                        dlFinish();
                        if (done) {
                            dlFailName = null;
                            Fonts.forget("file:" + fileName);
                            Layout.put(MainActivity.this, target, Layout.propOf(kind, "Font"),
                                    "file:" + fileName);
                            if (edFontNow != null && edSel == kind) {
                                edFontNow.setText("字体：" + fontName("file:" + fileName) + "  ›");
                            }
                            if (edLook != null) edLook.run();
                            if (fontPageRefresh != null) fontPageRefresh.run();
                            Toast.makeText(MainActivity.this, label + " 已下载并应用",
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            dlFailName = dlCancel ? null : fileName;
                            if (fontPageRefresh != null) fontPageRefresh.run();
                            Toast.makeText(MainActivity.this,
                                    dlCancel ? "已取消" : "下载失败：网络不通，稍后再试",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }, "font-dl").start();
    }

    /** 从一个源抓字体到 out；必须「够大 + 能被系统解析」才算成功 */
    private boolean fetchFont(String url, java.io.File out, Fonts.Progress prog) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            // 默认 UA（Dalvik/…）会被 jsDelivr 某些节点直接 RST，必须显式给一个
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) eyecare");
            c.setRequestProperty("Accept", "*/*");
            // 镜像被墙时连接会一直挂着，别让用户干等几分钟：12s/40s 在这种场景下太长
            c.setConnectTimeout(8000);
            c.setReadTimeout(25000);
            c.setInstanceFollowRedirects(true);
            if (c.getResponseCode() != 200) return false;
            java.io.File tmp = new java.io.File(out.getAbsolutePath() + ".part");
            // 有的边缘节点用 chunked 或 gzip，getContentLength() 会是 -1；
            // 再读一次 header，仍取不到才算"总大小未知"
            long total = c.getContentLength();
            if (total <= 0) {
                try {
                    String cl = c.getHeaderField("Content-Length");
                    if (cl != null) total = Long.parseLong(cl.trim());
                } catch (Throwable ignored) { }
            }
            long read = 0;
            long lastPaint = 0;
            java.io.InputStream in = c.getInputStream();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                if (dlCancel) {
                    // 用户点了取消：先关流再删 .part，顺序反了在部分 ROM 上会删不掉
                    try { fos.close(); } catch (Throwable ignored) { }
                    try { in.close(); } catch (Throwable ignored) { }
                    try { tmp.delete(); } catch (Throwable ignored) { }
                    return false;
                }
                fos.write(buf, 0, n);
                read += n;
                if (prog != null) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastPaint > 120) {     // 限流：别把 UI 线程刷爆
                        lastPaint = now;
                        prog.onProgress(total > 0
                                ? (int) Math.min(99, read * 100 / total) : -1);
                    }
                }
            }
            fos.close();
            in.close();
            // 收尾前再确认一次：进度快满时才点到取消，也算取消，不留半份文件
            if (dlCancel) { try { tmp.delete(); } catch (Throwable ignored) { } return false; }
            if (prog != null) prog.onProgress(total > 0 ? 100 : -1);
            if (tmp.length() < 200000) { tmp.delete(); return false; }
            // 解析一次：源站返回 HTML 报错页时长度也可能够，只有真字体才能 createFromFile
            boolean valid = false;
            try {
                valid = android.graphics.Typeface.createFromFile(tmp) != null;
            } catch (Throwable ignored) { }
            if (!valid) { tmp.delete(); return false; }
            if (out.exists() && !out.delete()) { tmp.delete(); return false; }
            return tmp.renameTo(out);
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (c != null) { try { c.disconnect(); } catch (Throwable ignored) { } }
        }
    }

    private TextView label(String t) {
        TextView v = tv(t, FS_CAPTION, BODY, false);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(48),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return v;
    }

    private interface SliderCb { void onValue(float v); }

    /** 通用滑块行：min..max 线性映射到 0..1000 的 progress */
    /** 小圆按钮底：淡底 + 细描边 + 白色涟漪，用在换图箭头上 */
    private Drawable circleBtn() {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(dark ? 0x1AFFFFFF : 0x0D000000);
        g.setStroke(dp(1), dark ? 0x33FFFFFF : 0x22000000);
        return new RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x26FFFFFF : 0x14000000),
                g, null);
    }

    /** 滑块右侧的数值：大小按倍率、透明度按百分比 */
    private String sliderVal(String key, float v) {
        if ("scale".equals(key)) return String.format(java.util.Locale.US, "%.2f×", v);
        return Math.round(v) + "%";
    }

    private LinearLayout sliderRow(String key, String name, float[] range, float cur,
                                   final SliderCb cb) {
        final float min = range[0], max = range[1];
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(12), 0, dp(2));
        TextView lb = tv(name, FS_LABEL, BODY, false);
        lb.setLayoutParams(new LinearLayout.LayoutParams(dp(52),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(lb);
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(1000);
        sb.setPadding(0, dp(6), 0, dp(6));
        sb.setProgress(Math.round((cur - min) / (max - min) * 1000f));
        android.content.res.ColorStateList tint = android.content.res.ColorStateList.valueOf(ACCENT);
        sb.setProgressTintList(tint);
        sb.setThumbTintList(tint);
        sb.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(DIVIDER));
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int p, boolean fromUser) {
                if (!fromUser) return;
                float v = min + (max - min) * p / 1000f;
                TextView vv = edVals.get(key);
                if (vv != null) vv.setText(sliderVal(key, v));
                cb.onValue(v);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) { }
        });
        edBars.put(key, sb);
        row.addView(sb, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView val = tv(sliderVal(key, cur), FS_CAPTION, ACCENT, true);
        val.setGravity(Gravity.END);
        val.setLayoutParams(new LinearLayout.LayoutParams(dp(50),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        edVals.put(key, val);
        row.addView(val);
        return row;
    }

    private static int withAlpha2(int color, int alphaPct) {
        int a = Math.max(20, Math.min(100, alphaPct));
        return (color & 0x00FFFFFF) | (Math.round(255f * a / 100f) << 24);
    }

    /**
     * 裁剪当前预览图：自由裁剪 + 四角缩放，可选比例（自由/原始/1:1/3:4/4:3），
     * 支持 90° 旋转与重置。输出按原图像素直接裁，不会把图缩成屏幕大小。
     */
    private void showCropDialog(final Runnable onDone) {
        final java.io.File tmp = new java.io.File(getFilesDir(), BG_TMP);
        final android.graphics.Bitmap[] cur = new android.graphics.Bitmap[1];
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth > 0 && o.outWidth / (sample * 2) >= 2400) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            cur[0] = android.graphics.BitmapFactory.decodeFile(tmp.getAbsolutePath(), o);
        } catch (Throwable t) {
            cur[0] = null;
        }
        if (cur[0] == null) {
            Toast.makeText(this, "无法读取这张图", Toast.LENGTH_SHORT).show();
            return;
        }

        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(SCRIM);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(bg(CARD, R_DIALOG));
        root.setPadding(dp(14), dp(14), dp(14), dp(12));
        holder.addView(root, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.94f, 640), Ui.dialogH(this, 0.86f, 780),
                Gravity.CENTER));
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView hd = tv("裁剪", FS_HEAD_S, TITLE, true);
        hd.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(hd);
        TextView rotBtn = tv("旋转", FS_CAPTION, BODY, false);
        rotBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        rotBtn.setBackground(ripple(CHIP, R_TIGHT));
        head.addView(rotBtn);
        TextView mirBtn = tv("镜像", FS_CAPTION, BODY, false);
        mirBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        mirBtn.setBackground(ripple(CHIP, R_TIGHT));
        LinearLayout.LayoutParams mlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp2.leftMargin = dp(6);
        head.addView(mirBtn, mlp2);
        TextView rstBtn = tv("重置", FS_CAPTION, BODY, false);
        rstBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        rstBtn.setBackground(ripple(CHIP, R_TIGHT));
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp2.leftMargin = dp(6);
        head.addView(rstBtn, rlp2);
        root.addView(head);

        final CropView cv = new CropView(this);
        cv.setBitmap(cur[0]);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        clp.topMargin = dp(10);
        root.addView(cv, clp);

        // 比例选择
        LinearLayout ratioRow = new LinearLayout(this);
        ratioRow.setOrientation(LinearLayout.HORIZONTAL);
        ratioRow.setGravity(Gravity.CENTER_VERTICAL);
        ratioRow.setPadding(0, dp(10), 0, 0);
        final String[] labels = {"自由", "原始", "1:1", "3:4", "4:3"};
        final TextView[] rchips = new TextView[labels.length];
        final int[] picked = {0};
        final Runnable paintRatios = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < rchips.length; i++) {
                    boolean on = i == picked[0];
                    rchips[i].setTextColor(on ? ACCENT_ON : BODY);
                    rchips[i].setTypeface(null, on ? android.graphics.Typeface.BOLD
                            : android.graphics.Typeface.NORMAL);
                    rchips[i].setBackground(ripple(on ? ACCENT : CHIP, R_CHIP));
                }
            }
        };
        for (int i = 0; i < labels.length; i++) {
            final int fi = i;
            TextView ch = tv(labels[i], FS_CAPTION, BODY, false);
            ch.setPadding(dp(10), dp(6), dp(10), dp(6));
            ch.setBackground(ripple(CHIP, R_CHIP));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp.leftMargin = dp(5);
            ch.setLayoutParams(flp);
            ch.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    picked[0] = fi;
                    float r;
                    if (fi == 0) r = 0f;
                    else if (fi == 1) r = cur[0].getWidth() / (float) cur[0].getHeight();
                    else if (fi == 2) r = 1f;
                    else if (fi == 3) r = 3f / 4f;
                    else r = 4f / 3f;
                    cv.setRatio(r);
                    paintRatios.run();
                }
            });
            rchips[i] = ch;
            ratioRow.addView(ch);
        }
        root.addView(ratioRow);
        paintRatios.run();

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(10), 0, 0);

        TextView cancel = tv("取消", FS_TITLE, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setMinHeight(dp(44.0f));
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(ripple(CHIP, R_ROW));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel);

        TextView done = tv("完成", FS_TITLE, ACCENT_ON, true);
        done.setPadding(dp(20), dp(8), dp(20), dp(8));
        done.setMinHeight(dp(44.0f));
        done.setGravity(Gravity.CENTER);
        done.setBackground(ripple(ACCENT, R_ROW));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(8);
        btns.addView(done, dlp);
        root.addView(btns);

        // 旋转 90°：把当前位图转一下，裁剪框回到全图
        rotBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.postRotate(90);
                    android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(
                            cur[0], 0, 0, cur[0].getWidth(), cur[0].getHeight(), m, true);
                    cur[0] = r;
                    cv.setBitmap(r);
                    picked[0] = 0;
                    paintRatios.run();
                } catch (Throwable ignored) { }
            }
        });

        mirBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    m.setScale(-1, 1);
                    android.graphics.Bitmap r = android.graphics.Bitmap.createBitmap(
                            cur[0], 0, 0, cur[0].getWidth(), cur[0].getHeight(), m, true);
                    cur[0] = r;
                    cv.replaceBitmap(r);
                } catch (Throwable ignored) { }
            }
        });

        rstBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                picked[0] = 0;
                cv.setRatio(0f);
                cv.reset();
                paintRatios.run();
            }
        });

        done.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                android.graphics.Rect rect = cv.srcRect();
                if (rect == null) { overlayCloseTop(); return; }
                android.graphics.Bitmap out = null;
                try {
                    if (rect.width() >= cur[0].getWidth() && rect.height() >= cur[0].getHeight()) {
                        out = cur[0];   // 没裁到，直接原样
                    } else {
                        out = android.graphics.Bitmap.createBitmap(cur[0],
                                rect.left, rect.top, rect.width(), rect.height());
                    }
                } catch (Throwable ignored) { }
                overlayCloseTop();
                if (out == null) {
                    Toast.makeText(MainActivity.this, "裁剪失败", Toast.LENGTH_SHORT).show();
                    return;
                }
                final android.graphics.Bitmap fo = out;
                new Thread(new Runnable() {
                    @Override public void run() {
                        boolean ok = false;
                        try {
                            java.io.FileOutputStream fos = new java.io.FileOutputStream(tmp);
                            ok = fo.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, fos);
                            fos.flush();
                            fos.close();
                        } catch (Throwable ignored) { }
                        final boolean fok = ok;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (!fok) {
                                    Toast.makeText(MainActivity.this, "保存裁剪结果失败",
                                            Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                if (onDone != null) onDone.run();
                            }
                        });
                    }
                }).start();
            }
        });

        overlayShowPage(holder, false, null, "crop");
    }

    private static int bgSeq = 0;

    /** 把临时文件落成一张背景，记下它自己的填充方式，返回文件名 */
    private String applyBgPreview(String fit) {
        String nm = applyBgFromTmp(fit);
        if (nm == null) {
            Toast.makeText(this, "应用失败", Toast.LENGTH_SHORT).show();
            return null;
        }
        Toast.makeText(this, "背景已添加", Toast.LENGTH_SHORT).show();
        render();
        return nm;
    }

    /** 同上，但不刷新界面、不弹提示（批量加入时用） */
    private String applyBgFromTmp(String fit) {
        try {
            java.io.File tmp = new java.io.File(getFilesDir(), BG_TMP);
            java.io.File dst = new java.io.File(BgStore.dir(this),
                    "bg_" + System.currentTimeMillis() + "_" + (bgSeq++ % 1000) + ".jpg");
            if (!tmp.renameTo(dst)) return null;
            Config.setFit(this, dst.getName(), fit);
            put("breakBg", "img", "bgCurrent", dst.getName());
            return dst.getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 拖动排序：交换两个文件的文件名，列表按名字排序后顺序自然就换了 */
    private void swapBgOrder(java.io.File a, java.io.File b) {
        try {
            java.io.File dir = BgStore.dir(this);
            String na = a.getName();
            String nb = b.getName();
            java.io.File tmp = new java.io.File(dir, "swap_tmp.jpg");
            if (!a.renameTo(tmp)) return;
            if (!b.renameTo(new java.io.File(dir, na))) {
                tmp.renameTo(new java.io.File(dir, na));
                return;
            }
            tmp.renameTo(new java.io.File(dir, nb));
            String cur = Config.load(this, null).bgCurrent;
            if (na.equals(cur)) put("bgCurrent", nb);
            else if (nb.equals(cur)) put("bgCurrent", na);
            render();
        } catch (Throwable ignored) { }
    }

    /** 删除某一张；删掉的正好是当前用的就把设置退回默认背景 */
    /**
     * 删除背景图：先改名挪到回收位，界面上立刻消失；撤销条关闭前一直可以撤销。
     * 点空白 = 关闭撤销条并最终删除；点撤销 = 恢复。
     */
    private void deleteBgFile(final java.io.File f) {
        try {
            final String name = f.getName();
            final java.io.File trash = new java.io.File(f.getParentFile(), "trash_" + name);
            if (!f.renameTo(trash)) {
                Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show();
                return;
            }
            if (name.equals(Config.load(this, null).bgCurrent)) {
                java.util.List<java.io.File> rest = BgStore.list(this);
                put("bgCurrent", rest.isEmpty() ? "" : rest.get(0).getName());
                if (rest.isEmpty()) put("breakBg", "");
            }
            render();
            showUndo("已移出背景图", new Runnable() {
                @Override public void run() {
                    if (trash.renameTo(f)) render();
                }
            }, new Runnable() {
                @Override public void run() {
                    if (trash.exists()) trash.delete();
                }
            });
        } catch (Throwable ignored) { }
    }

    /** 批量删除前确认；删除后撤销条关闭前仍可撤销。用应用内自绘弹窗，避免系统白底弹窗和暗色界面割裂。 */
    private void confirmBgDelete(final java.util.List<java.io.File> files) {
        if (files == null || files.isEmpty()) return;
        final int n = files.size();
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16f), dp(16f), dp(16f), dp(14f));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(24f));
        cardBg.setColor(CARD);
        cardBg.setStroke(dp(1f), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cardBg);
        card.addView(tv(n == 1 ? "删除这张背景图？" : "删除 " + n + " 张背景图？", 17f, TITLE, true));
        TextView msg = tv("删除后可撤销；点空白彻底删除。", 12f, BODY, false);
        msg.setAlpha(0.8f);
        msg.setPadding(0, dp(6f), 0, 0);
        card.addView(msg);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        row.setPadding(0, dp(14f), 0, 0);
        TextView cancel = tv("取消", 14f, BODY, false);
        cancel.setPadding(dp(16f), dp(8f), dp(16f), dp(8f));
        cancel.setBackground(ripple(CHIP, 12f));
        cancel.setOnClickListener(v -> overlayCloseTop());
        row.addView(cancel);
        TextView del = tv("删除", 14f, ACCENT_ON, true);
        del.setPadding(dp(20f), dp(8f), dp(20f), dp(8f));
        del.setBackground(ripple(dark ? DANGER_ON_DARK : DANGER, 12f));
        if (dark) del.setTextColor(-13954030);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-2, -2);
        dlp.leftMargin = dp(8f);
        del.setOnClickListener(v -> {
            // 先关确认弹窗，再关背景页，最后执行删除（保持 645 的「删完回设置页」流程）
            overlayCloseTop();
            overlayCloseTop();
            deleteBgFiles(files);
        });
        row.addView(del, dlp);
        card.addView(row);
        card.setOnClickListener(v -> { });
        frame.setOnClickListener(v -> overlayCloseTop());
        frame.addView(card, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.86f, 400f),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        overlayShowPage(frame, false, null);
    }

    private void deleteBgFiles(final java.util.List<java.io.File> files) {
        try {
            final java.util.List<java.io.File> trashed = new java.util.ArrayList<>();
            final java.util.List<java.io.File> origs = new java.util.ArrayList<>();
            final java.io.File dir = BgStore.dir(this);
            Config before = Config.load(this, null);
            final String oldCurrent = before.bgCurrent == null ? "" : before.bgCurrent;
            final String oldBreak = before.breakBg == null ? "" : before.breakBg;
            for (java.io.File f : files) {
                if (f == null || !f.exists()) continue;
                java.io.File trash = new java.io.File(dir, "trash_" + f.getName());
                if (trash.exists()) {
                    trash = new java.io.File(dir,
                            "trash_" + System.currentTimeMillis() + "_" + f.getName());
                }
                if (f.renameTo(trash)) {
                    trashed.add(trash);
                    origs.add(f);
                }
            }
            if (trashed.isEmpty()) {
                Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show();
                return;
            }
            boolean currentDeleted = false;
            for (java.io.File f : origs) {
                if (f.getName().equals(oldCurrent)) currentDeleted = true;
            }
            if (currentDeleted) {
                java.util.List<java.io.File> rest = BgStore.list(this);
                put("bgCurrent", rest.isEmpty() ? "" : rest.get(0).getName());
                if (rest.isEmpty()) put("breakBg", "");
            }
            render();
            final int n = trashed.size();
            showUndo("已删除 " + n + " 张背景图", new Runnable() {
                @Override public void run() {
                    boolean allBack = true;
                    for (int i = 0; i < trashed.size(); i++) {
                        if (!trashed.get(i).renameTo(origs.get(i))) allBack = false;
                    }
                    if (allBack && !oldCurrent.isEmpty()
                            && new java.io.File(dir, oldCurrent).exists()) {
                        put("bgCurrent", oldCurrent, "breakBg", oldBreak);
                    }
                    render();
                }
            }, new Runnable() {
                @Override public void run() {
                    for (java.io.File f : trashed) f.delete();
                }
            });
        } catch (Throwable ignored) { }
    }

    /** 打开用眼数据面板；没有「使用情况访问」时先解释并给跳转。 */
    private void openUsagePanel() {
        if (!Permissions.usageSt(this).ok()) {
            new AlertDialog.Builder(this)
                    .setTitle("需要应用使用情况权限")
                    .setMessage("用于统计屏幕时间、分应用时长与连续用眼，数据只保存在本机。")
                    .setPositiveButton("去开启", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface dialog, int which) {
                            try {
                                startActivity(Permissions.jump(MainActivity.this, "usage"));
                            } catch (Throwable t) {
                                Toast.makeText(MainActivity.this,
                                        "没有找到使用情况设置页", Toast.LENGTH_SHORT).show();
                            }
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            return;
        }
        showUsageModal();
    }

    /** 用眼数据模态框：复用历史记录的圆角遮罩外壳，内容较大并随横竖屏/安全区自适应。 */
    private void showUsageModal() {
        final FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);

        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(24.0f));
        cardBg.setColor(dark ? 0xFF0A0F18 : 0xFFF2F4F7);
        cardBg.setStroke(dp(1.0f), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cardBg);
        card.setClipToOutline(true);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(12.0f), dp(12.0f), dp(12.0f), dp(4.0f));
        TextView title = tv("用眼数据", 17.0f, TITLE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("关闭");
        close.setBackground(ripple(0, 22.0f));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        ImageView closeIcon = icon(R.drawable.ic_close, BODY, 24.0f);
        close.addView(closeIcon, new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), Gravity.CENTER));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        closeLp.leftMargin = dp(8.0f);
        head.addView(close, closeLp);
        card.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        UsagePanel panel = new UsagePanel(this, true);
        card.addView(panel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        frame.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        frame.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                if (r - l == or - ol && b - t == ot - ob) return;
                fitUsageModal(frame, card, r - l, b - t, Ui.bars(v));
            }
        });
        frame.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int[] b = new int[4];
                Ui.bars(in, b);
                fitUsageModal(frame, card, v.getWidth(), v.getHeight(), b);
                return in;
            }
        });
        int sw = sv != null && sv.getWidth() > 0 ? sv.getWidth() : Ui.wPx(this);
        int sh = sv != null && sv.getHeight() > 0 ? sv.getHeight() : Ui.hPx(this);
        fitUsageModal(frame, card, sw, sh, sv != null ? Ui.bars(sv) : new int[4]);

        overlayShowPage(frame, false, null, "usage");
        panel.refresh();
    }

    private void fitUsageModal(FrameLayout frame, View card, int w, int h, int[] b) {
        if (w <= 0 || h <= 0) return;
        if (b == null || b.length < 4) b = new int[4];
        int hMargin = dp(6.0f);
        int vMargin = dp(10.0f);
        int padL = b[0] + hMargin;
        int padT = b[1] + vMargin;
        int padR = b[2] + hMargin;
        int padB = b[3] + vMargin;
        if (frame.getPaddingLeft() != padL || frame.getPaddingTop() != padT
                || frame.getPaddingRight() != padR || frame.getPaddingBottom() != padB) {
            frame.setPadding(padL, padT, padR, padB);
        }
        int availW = w - padL - padR;
        int availH = h - padT - padB;
        if (availW <= 0 || availH <= 0) return;
        int cardW = Math.min(availW, dp(w > h ? 760.0f : 460.0f));
        int cardH = Math.min(availH, dp(760.0f));
        ViewGroup.LayoutParams lp = card.getLayoutParams();
        if (lp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) lp;
            if (flp.width != cardW || flp.height != cardH || flp.gravity != Gravity.CENTER) {
                flp.width = cardW;
                flp.height = cardH;
                flp.gravity = Gravity.CENTER;
                card.setLayoutParams(flp);
            }
        }
    }

    private android.app.Dialog undoDialog;

    /** 底部撤销条：永久显示；点撤销恢复，点空白/返回关闭并最终删除 */
    private void showUndo(String msg, final Runnable undo, final Runnable onClose) {
        // 同一时间只留一条；出现新的删除时先结算上一条
        if (undoDialog != null) {
            try { undoDialog.dismiss(); } catch (Throwable ignored) { }
            undoDialog = null;
        }
        final android.app.Dialog d = new android.app.Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(bg(0xF0202024, R_MINI));
        r.setPadding(dp(16), dp(12), dp(8), dp(12));
        TextView t = tv(msg, FS_ROW, 0xFFFFFFFF, false);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t);
        TextView u = tv("撤销", FS_ROW, 0xFFAEC6FF, true);
        u.setPadding(dp(14), dp(8), dp(14), dp(8));
        final boolean[] restored = {false};
        u.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                restored[0] = true;
                d.dismiss();
                undo.run();
            }
        });
        r.addView(u);
        d.setContentView(r);
        d.setCancelable(true);
        d.setCanceledOnTouchOutside(true);
        d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
            @Override public void onDismiss(android.content.DialogInterface dialog) {
                if (!restored[0]) {
                    try { onClose.run(); } catch (Throwable ignored) { }
                }
                if (undoDialog == d) undoDialog = null;
            }
        });
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            android.view.WindowManager.LayoutParams wl = w.getAttributes();
            wl.width = Ui.dialogW(this, 0.88f, 560);
            wl.gravity = Gravity.BOTTOM;
            wl.y = dp(48);
            w.setAttributes(wl);
        }
        d.show();
        undoDialog = d;
    }

    /** 取图主色（缩到 1x1 取像素，够用且几乎零成本） */
    private int avgColor(android.graphics.Bitmap b) {
        try {
            android.graphics.Bitmap one = android.graphics.Bitmap.createScaledBitmap(b, 1, 1, true);
            int c = one.getPixel(0, 0);
            one.recycle();
            return c;
        } catch (Throwable t) {
            return 0xFF23232A;
        }
    }

    private static int blendColor(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /**
     * Activity 被系统重建后把二级页按原顺序恢复出来。
     * 只记「哪一页 + 必要标识」（哪张图 / 哪个元素），页面内的参数本来就在配置里，
     * 不另存一份控件状态 —— 和主页重建是同一种做法。
     */
    private void restorePages(java.util.ArrayList<String> pages, int sel) {
        for (String t : pages) {
            if (t == null) continue;
            try {
                if (t.startsWith("editor:")) {
                    openLayoutEditor(t.substring(7));
                    select(sel, false);
                } else if (t.startsWith("font:")) {
                    openFontPicker(Integer.parseInt(t.substring(5)));
                } else if ("histat".equals(t)) {
                    openHistCleanPicker();
                } else if ("whitelist".equals(t)) {
                    openQuietPage();
                } else if ("usage".equals(t)) {
                    if (Permissions.usageSt(this).ok()) showUsageModal();
                }
                // bggfull（背景大图）不恢复：它是看一眼就关的视图
            } catch (Throwable ignored) { }
        }
    }

    private static boolean copyTo(java.io.File src, java.io.File dst) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(src);
            java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private android.graphics.Bitmap composePreview(String fit) {
        try {
            java.io.File tmp = new java.io.File(getFilesDir(), BG_TMP);
            if (!tmp.exists()) return null;
            android.graphics.Bitmap full = BgRender.compose(this, tmp, fit);
            if (full == null) return null;
            int w = full.getWidth(), h = full.getHeight();
            android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(
                    full, Math.max(1, w / 2), Math.max(1, h / 2), true);
            if (small != full) full.recycle();
            return small;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 网格小图：按目标像素（短边）选采样，避免固定采样把本来就小的图缩糊。
     * targetPx 传格子在屏幕上的实际像素宽度即可。
     */
    private android.graphics.Bitmap loadThumb(java.io.File f, int targetPx) {
        try {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int srcMin = Math.min(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            if (targetPx > 0 && srcMin > 0) {
                while (srcMin / (sample * 2) >= targetPx) sample *= 2;
            }
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = Math.max(1, sample);
            o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 预览图专用解码：先探原图尺寸，再选一个仍能覆盖 targetPx 的 inSampleSize。
     * 图片网格的小缩略图继续用 loadThumb 的大采样，避免无谓占内存。
     */
    private android.graphics.Bitmap loadPreview(java.io.File f, int targetPx) {
        try {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int srcW = bounds.outWidth;
            int sample = 1;
            if (targetPx > 0 && srcW > 0) {
                while (srcW / (sample * 2) >= targetPx) sample *= 2;
            }
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888;
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 点缩略图看大图，点任意位置关闭 */
    private void showBgFull() {
        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(0xFF000000);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.graphics.Bitmap bmp = loadBgBitmap("", 2);
        if (bmp != null) iv.setImageBitmap(bmp);
        holder.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        holder.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        overlayShowPage(holder, true, null, "bggfull");
    }

    /** 预览大图：点当前页打开；双指 1x~4x，放大后单指平移；右上角 X / 点空白 / 返回键退出。 */
    private void openBgViewer(String name) {
        if (name == null) return;
        final java.io.File f = new java.io.File(BgStore.dir(this), name);
        if (!f.isFile()) { toastSaved("背景图已不存在"); return; }
        final android.graphics.Bitmap bmp = loadPreview(f, Math.min(Ui.wPx(this), 1600));
        if (bmp == null) { toastSaved("背景图读取失败"); return; }
        BgViewer v = new BgViewer(bmp);
        overlayShowPage(v.holder, true, new Runnable() {
            @Override public void run() {
                if (!bmp.isRecycled()) bmp.recycle();
            }
        }, "bgviewer");
    }

    /** 全屏背景查看器：只做缩放与平移，退出必须是有意动作（X / 点空白 / 返回）。 */
    private final class BgViewer {
        final FrameLayout holder;
        private final ImageView iv;
        private final android.graphics.Bitmap bmp;
        private float s = 1f, tx, ty;
        private float baseW, baseH;
        private final float[] last = new float[2];
        private float downX, downY;
        private boolean moved, multi, pinched;

        BgViewer(android.graphics.Bitmap b) {
            bmp = b;
            holder = new FrameLayout(MainActivity.this);
            holder.setBackgroundColor(0xFF000000);
            iv = new ImageView(MainActivity.this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(bmp);
            holder.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            holder.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                     int oldL, int oldT, int oldR, int oldB) {
                    if (baseW > 0f) return;
                    int vw = holder.getWidth();
                    int vh = holder.getHeight();
                    if (vw <= 0 || vh <= 0) return;
                    int iw = bmp.getWidth();
                    int ih = bmp.getHeight();
                    float fit = Math.min(vw / (float) iw, vh / (float) ih);
                    baseW = iw * fit;
                    baseH = ih * fit;
                    iv.setPivotX(vw / 2f);
                    iv.setPivotY(vh / 2f);
                }
            });

            final android.view.ScaleGestureDetector sd = new android.view.ScaleGestureDetector(
                    MainActivity.this, new android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override public boolean onScaleBegin(android.view.ScaleGestureDetector d) {
                            pinched = true;
                            return true;
                        }

                        @Override public boolean onScale(android.view.ScaleGestureDetector d) {
                            iv.animate().cancel();
                            zoomBy(d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                            return true;
                        }
                    });
            holder.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                    sd.onTouchEvent(e);
                    switch (e.getActionMasked()) {
                        case android.view.MotionEvent.ACTION_DOWN:
                            downX = e.getX();
                            downY = e.getY();
                            last[0] = downX;
                            last[1] = downY;
                            moved = false;
                            multi = false;
                            pinched = false;
                            break;
                        case android.view.MotionEvent.ACTION_POINTER_DOWN:
                            multi = true;
                            break;
                        case android.view.MotionEvent.ACTION_MOVE:
                            if (e.getPointerCount() == 1 && !multi) {
                                float dx = e.getX() - downX;
                                float dy = e.getY() - downY;
                                if (dx * dx + dy * dy > dp(8) * dp(8)) moved = true;
                                if (s > 1.001f && !sd.isInProgress()) {
                                    iv.animate().cancel();
                                    tx += e.getX() - last[0];
                                    ty += e.getY() - last[1];
                                    clampT();
                                    apply();
                                }
                                last[0] = e.getX();
                                last[1] = e.getY();
                            }
                            break;
                        case android.view.MotionEvent.ACTION_UP:
                            // 干净的单指点击即关闭；缩放或拖动过的手势不算点击，避免误关
                            if (!multi && !moved && !pinched) overlayCloseTop();
                            break;
                        default:
                            break;
                    }
                    return true;
                }
            });
        }

        private void apply() {
            iv.setScaleX(s);
            iv.setScaleY(s);
            iv.setTranslationX(tx);
            iv.setTranslationY(ty);
        }

        private void clampT() {
            float ax = Math.max(0f, (baseW * s - holder.getWidth()) / 2f);
            float ay = Math.max(0f, (baseH * s - holder.getHeight()) / 2f);
            if (tx < -ax) tx = -ax; else if (tx > ax) tx = ax;
            if (ty < -ay) ty = -ay; else if (ty > ay) ty = ay;
        }

        private void zoomBy(float factor, float fx, float fy) {
            float ns = Math.max(1f, Math.min(4f, s * factor));
            if (Math.abs(ns - s) < 0.0001f || baseW <= 0f) return;
            float k = ns / s;
            float cx = holder.getWidth() / 2f;
            float cy = holder.getHeight() / 2f;
            tx = fx - cx - (fx - cx - tx) * k;
            ty = fy - cy - (fy - cy - ty) * k;
            s = ns;
            clampT();
            apply();
        }
    }

    private android.graphics.Bitmap loadBgBitmap(String name, int sample) {
        try {
            java.io.File f;
            if (name == null || name.isEmpty()) {
                f = BgStore.pick(this, edCfg());
                if (f == null) return null;
            } else {
                f = new java.io.File(getFilesDir(), name);
                if (name.startsWith("bg_")) f = new java.io.File(BgStore.dir(this), name);
            }
            if (!f.exists()) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = Math.max(1, sample);
            return android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 按屏幕比例裁成 cover 存成指定文件。
     * 先 inJustDecodeBounds 读尺寸、按屏幕算 inSampleSize 降采样（防大图 OOM），再居中裁切，
     * 浮窗那边直接铺满就不会变形。
     */
    private boolean cropTo(android.net.Uri uri, String name) {
        try {
            android.graphics.BitmapFactory.Options probe = new android.graphics.BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            java.io.InputStream in = getContentResolver().openInputStream(uri);
            android.graphics.BitmapFactory.decodeStream(in, null, probe);
            if (in != null) in.close();
            if (probe.outWidth <= 0 || probe.outHeight <= 0) return false;

            int tw = getResources().getDisplayMetrics().widthPixels;
            int th = getResources().getDisplayMetrics().heightPixels;

            int sample = 1;
            while (probe.outWidth / (sample * 2) >= tw && probe.outHeight / (sample * 2) >= th) sample *= 2;

            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            in = getContentResolver().openInputStream(uri);
            android.graphics.Bitmap src = android.graphics.BitmapFactory.decodeStream(in, null, o);
            if (in != null) in.close();
            if (src == null) return false;

            int sw0 = src.getWidth();
            int sh0 = src.getHeight();
            float coverScale = Math.max(tw / (float) sw0, th / (float) sh0);

            android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(tw, th,
                    android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(out);

            if (coverScale > 2.2f) {
                // 小图（表情包之类）不能硬铺满：放大十几倍必糊。
                // 也不能"模糊块打底 + 清晰图居中"——两块的边界会形成一条硬切边，
                // 加上放大后的模糊区是灰扑扑一片，看着像没渲染完。
                // 改用：图片主色的柔和径向渐变铺满 + 圆角居中放清晰原图，整屏统一、没有边界。
                int base = avgColor(src);
                int deep = blendColor(base, 0xFF000000, 0.62f);
                // 光晕中心放在图片所在的位置，让底色和图片是一个整体
                android.graphics.RadialGradient rg = new android.graphics.RadialGradient(
                        tw / 2f, th * 0.24f, Math.max(tw, th) * 0.72f,
                        base, deep, android.graphics.Shader.TileMode.CLAMP);
                android.graphics.Paint bp = new android.graphics.Paint();
                bp.setShader(rg);
                bp.setDither(true);
                cv.drawRect(0, 0, tw, th, bp);

                // 图放上方空白区，别压在中部的文字上（之前居中直接盖住了"秒"和正文）
                float maxW = tw * 0.46f;
                float maxH = th * 0.21f;
                float s2 = Math.min(Math.min(maxW / sw0, maxH / sh0), 1.6f);
                float dw = sw0 * s2;
                float dh = sh0 * s2;
                float left = (tw - dw) / 2f;
                float top = th * 0.115f;
                float radius = dp(18);
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(new android.graphics.RectF(left, top, left + dw, top + dh),
                        radius, radius, android.graphics.Path.Direction.CW);
                cv.save();
                cv.clipPath(clip);
                android.graphics.Matrix m2 = new android.graphics.Matrix();
                m2.postScale(s2, s2);
                m2.postTranslate(left, top);
                cv.drawBitmap(src, m2, new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG));
                cv.restore();
            } else {
                // 分辨率够：cover 裁切铺满，不变形
                int sw = Math.round(sw0 * coverScale);
                int sh = Math.round(sh0 * coverScale);
                float dx = -(sw - tw) / 2f;
                float dy = -(sh - th) / 2f;
                android.graphics.Matrix mx = new android.graphics.Matrix();
                mx.postScale(coverScale, coverScale);
                mx.postTranslate(dx, dy);
                cv.drawBitmap(src, mx, new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG));
            }
            src.recycle();

            java.io.FileOutputStream fos =
                    new java.io.FileOutputStream(new java.io.File(getFilesDir(), name));
            out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, fos);
            fos.close();
            out.recycle();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把本任务从"最近任务"里隐藏／恢复（只作用于自己的 task） */
    private void applyHideRecents(boolean hide) {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            java.util.List<android.app.ActivityManager.AppTask> tasks = am.getAppTasks();
            int n = tasks == null ? -1 : tasks.size();
            android.util.Log.i("eyecare-ui", "hideRecents=" + hide + " tasks=" + n);
            if (tasks == null) return;
            for (android.app.ActivityManager.AppTask t : tasks) {
                android.app.ActivityManager.RecentTaskInfo info = t.getTaskInfo();
                t.setExcludeFromRecents(hide);
                android.util.Log.i("eyecare-ui",
                        "  task id=" + (info == null ? -1 : info.id)
                                + " base=" + (info == null ? null : info.baseIntent));
            }
        } catch (Throwable t) {
            android.util.Log.w("eyecare-ui", "hideRecents failed", t);
        }
    }

    private void refreshStatus() {
        if (heroNum == null || heroNext == null) return;
        Config c = Config.load(this, null);
        int mode;
        String num;
        String next;
        if (!c.enabled) {
            mode = 0;
            num = "已暂停";
            next = "打开开关后开始计时";
        } else if (Overlay.get().isShowing()) {
            // 休息中 nextAt 是 0（间隔不计时），这里不能掉进「正在排期…」
            mode = 1;
            num = "休息中";
            next = "结束后重新计时";
        } else if (Config.inQuiet(c, System.currentTimeMillis())) {
            mode = 4;
            long qe = Config.quietEndAt(c, System.currentTimeMillis());
            long total = Math.max(0L, (qe - System.currentTimeMillis() + 999L) / 1000L);
            if (total >= 3600L) {
                num = String.format(java.util.Locale.US, "%d:%02d:%02d",
                        total / 3600L, (total / 60L) % 60L, total % 60L);
            } else {
                num = String.format(java.util.Locale.US, "%02d:%02d", total / 60L, total % 60L);
            }
            next = "免打扰中，" + Util.hm(qe) + " 结束";
        } else if (c.nextAt <= 0) {
            mode = 2;
            num = "正在排期…";
            next = "稍后开始";
        } else {
            mode = 3;
            long total = Math.max(0, (c.nextAt - System.currentTimeMillis() + 999L) / 1000L);
            if (total >= 3600L) {
                num = String.format(java.util.Locale.US, "%d:%02d:%02d",
                        total / 3600L, (total / 60L) % 60L, total % 60L);
            } else {
                num = String.format(java.util.Locale.US, "%02d:%02d", total / 60L, total % 60L);
            }
            next = "下次提醒 " + Util.hm(c.nextAt);
        }
        heroNum.setText(num);
        heroNext.setText(next);
        if (mode != heroMode) {
            heroMode = mode;
            heroNum.setTextSize(mode == 0 || mode == 1 ? 34 : (mode == 2 ? 24 : 40));
            // 只有「已暂停」压到正文灰：状态先由卡面表达，开关只负责改状态
            heroNum.setTextColor(mode == 0 || mode == 4 ? BODY : TITLE);
        }
    }

    /**
     * 触发后台能力检测；10 秒缓存内不重复跑 shell/pm。
     * 页面 onResume 与用户点“检测媒体暂停能力”都走这里。
     */
    private void refreshMediaCapability(boolean force) {
        if (mediaCapChecking) return;
        if (col == null) return;   // 页面还没搭起来，等下一次 onResume
        Config cfg = Config.load(this, null);
        if ("notify".equals(cfg.mode)) return;
        MediaCapability.Result hit = MediaCapability.peek();
        if (!force && !MediaCapability.isStale(hit)) {
            boolean changed = mediaCap != hit;
            mediaCap = hit;
            if (changed) postCapabilityRender();
            return;
        }
        mediaCapChecking = true;
        startMediaCapCheck(force);
    }

    /** 检测完成后只重绘一次；有二级页/弹窗时跳过，避免打断用户现场。 */
    private void postCapabilityRender() {
        uiH.post(new Runnable() {
            @Override public void run() {
                if (isFinishing() || col == null) return;
                if (uiBusy || overlayHasPage()) return;
                render();
            }
        });
    }

    private void startMediaCapCheck(final boolean force) {
        final android.content.Context app = getApplicationContext() != null
                ? getApplicationContext() : this;
        new Thread(new Runnable() {
            @Override public void run() {
                MediaCapability.Result r = null;
                try {
                    r = MediaCapability.check(app, force);
                } catch (Throwable t) {
                    android.util.Log.w("eyecare-ui", "media capability: " + t);
                }
                final MediaCapability.Result res = r;
                uiH.post(new Runnable() {
                    @Override public void run() {
                        mediaCapChecking = false;
                        if (res != null) mediaCap = res;
                        if (isFinishing() || col == null) return;
                        // 二级页/弹窗开着时不重绘，避免把用户正在编辑的现场打断
                        if (uiBusy || overlayHasPage()) return;
                        render();
                    }
                });
            }
        }, "eyecare-media-cap").start();
    }

    private void detectMediaCapabilityNow() {
        if (mediaCapChecking) return;
        mediaCapChecking = true;
        render();   // 先把状态/按钮切成“检测中…”
        startMediaCapCheck(true);
    }

    /** 媒体暂停状态行：默认只显示「● 可用 ›」，点开才铺完整诊断，避免低频信息压住主卡。 */
    private LinearLayout mediaStatusRow(final Config cfg) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(8), 0, dp(2));
        r.setBackground(ripple(0x00000000, R_SMALL));

        String label;
        int color;
        if (mediaCapChecking || mediaCap == null) {
            label = "正在检测…";
            color = BODY;
        } else if (!cfg.pauseMedia) {
            label = "未开启";
            color = BODY;
        } else if (mediaCap.level == MediaCapability.Level.FULL) {
            label = "可用";
            color = Color.parseColor(dark ? "#8FD3A0" : "#2F7A46");
        } else {
            label = "当前不可用";
            color = Color.parseColor("#C0504D");
        }

        View dot = new View(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.rightMargin = dp(6);
        dot.setLayoutParams(dlp);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(color);
        dot.setBackground(dotBg);
        r.addView(dot);

        TextView t = tv("媒体暂停：" + label, FS_CAPTION, color, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(t);
        r.addView(icon(showMediaDetail ? R.drawable.ic_chevron_up : R.drawable.ic_chevron_down, BODY, 14));
        r.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showMediaDetail = !showMediaDetail;
                render();
            }
        });
        return r;
    }

    /**
     * “提醒方式”卡里的媒体暂停能力状态，仅在 fullMode（非通知模式）调用。
     * 只展示后台检测结果，本方法不发起任何 shell 调用。
     */
    private void addMediaCapabilitySection(LinearLayout c3, final Config cfg) {
        final MediaCapability.Result cap = mediaCap;
        final boolean checking = mediaCapChecking;
        int okColor = Color.parseColor(dark ? "#8FD3A0" : "#2F7A46");
        int warnColor = Color.parseColor("#C08A28");
        int badColor = Color.parseColor("#C0504D");

        String title;
        int titleColor;
        String sub;
        if (cap == null) {
            title = "媒体暂停：正在检测…";
            titleColor = BODY;
            sub = "正在检测通知使用权，完成后自动更新";
        } else if (cap.level == MediaCapability.Level.FULL) {
            title = "媒体暂停：可用";
            titleColor = okColor;
            sub = "通知监听已连接，休息时会暂停正在播放的媒体"
                    + (cap.playing > 0 ? "；当前 " + cap.playing + " 个会话正在播放" : "");
        } else {
            boolean lost = cfg.pauseMedia;
            title = lost ? "已开启，当前不可用" : "暂不可用：需要通知使用权";
            titleColor = badColor;
            sub = lost ? ("媒体暂停不可用：" + cap.reason) : cap.reason;
        }
        // 折叠行已经显示了状态，这里只铺详情，避免同一个「可用」出现两次。
        // 诊断是低频信息：字号比设置副文再降一级，左侧缩进，颜色也退后。
        TextView subTv = tv(sub, FS_MICRO, BODY, false);
        subTv.setAlpha(0.78f);
        subTv.setPadding(dp(10), dp(8), 0, 0);
        c3.addView(subTv);

        // FULL 不需要检测入口；PARTIAL/NONE（以及首次还没结果时）都允许手动重测。
        if (cap == null || cap.level == MediaCapability.Level.NONE) {
            LinearLayout detectRow = new LinearLayout(this);
            detectRow.setOrientation(LinearLayout.HORIZONTAL);
            detectRow.setGravity(Gravity.END);
            detectRow.setPadding(0, dp(5), 0, dp(1));
            TextView detect = tv(checking ? "检测中…" : "检测媒体暂停能力",
                    FS_MICRO, checking ? BODY : ACCENT, false);
            detect.setPadding(dp(8), dp(8), dp(8), dp(8));
            detect.setBackground(ripple(CHIP, R_TIGHT));
            detect.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!mediaCapChecking) detectMediaCapabilityNow();
                }
            });
            detectRow.addView(detect);
            c3.addView(detectRow);
        }
    }


    void render() {
        edDump("render");
        statusTv = null;
        heroNum = null;
        heroNext = null;
        heroMode = -1;
        palette();
        // 重建恢复优先（只消费一次），其余情况按当前滚动位置，避免重建后跳回顶部
        final int keepY = (sv == null) ? 0
                : (restoreScrollY >= 0 ? restoreScrollY : sv.getScrollY());
        restoreScrollY = -1;
        col.setBackgroundColor(BG);
        col.removeAllViews();
        previewCarousel = null;
        final Config cfg = Config.load(this, null);   // 主页面只看设置与模板

        // 标题行
        LinearLayout hRow = new LinearLayout(this);
        hRow.setOrientation(LinearLayout.HORIZONTAL);
        hRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView h = tv("护眼助手", FS_PAGE, TITLE, true);
        h.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hRow.addView(h);
        TextView aboutChip = tv("v" + appVersionName(), 12.0f, BODY, false);
        aboutChip.setPadding(dp(8.0f), dp(4.0f), dp(8.0f), dp(4.0f));
        aboutChip.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.aboutChip
            @Override // android.view.View.OnClickListener
            public void onClick(View view) { openAboutPage(); }
        });
        hRow.addView(aboutChip);
        col.addView(hRow);

        // 红字计数和下面的权限卡用同一份状态，避免两套口径对不上
        permNow = permState(cfg);

        // 主卡：总开关 + 倒计时 + 下次提醒。原来顶部的「运行中」和「护眼提醒已开启」说的是同一件事。
        LinearLayout c1 = card();
        // 标题行：小眼睛 + 护眼提醒；再下一行是数值 + 开关，开关挂到它实际控制的对象右侧
        LinearLayout heroHead = new LinearLayout(this);
        heroHead.setOrientation(LinearLayout.HORIZONTAL);
        heroHead.setGravity(Gravity.CENTER_VERTICAL);
        EyeGlyph heroEye = new EyeGlyph(this);
        heroEye.setLayoutParams(new LinearLayout.LayoutParams(dp(16), dp(16)));
        heroHead.addView(heroEye);
        TextView heroTitle = tv("护眼提醒", FS_CARD, TITLE, true);
        LinearLayout.LayoutParams htlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        htlp.leftMargin = dp(8);
        heroTitle.setLayoutParams(htlp);
        heroHead.addView(heroTitle);
        LinearLayout.LayoutParams hhlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hhlp.bottomMargin = dp(6);
        heroHead.setLayoutParams(hhlp);
        c1.addView(heroHead);

        LinearLayout heroRow = new LinearLayout(this);
        heroRow.setOrientation(LinearLayout.HORIZONTAL);
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        heroNum = tv("", FS_COUNT, TITLE, true);
        heroNum.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heroNum.setLineSpacing(0f, 1f);
        heroNum.setFontFeatureSettings("tnum");
        // 槽位按 40sp 的实际行高定高：切到「已暂停 / 休息中」时卡片不再上下跳
        TextView heroProbe = tv("0", FS_COUNT, TITLE, true);
        heroProbe.setLineSpacing(0f, 1f);
        heroProbe.measure(0, 0);
        heroNum.setMinHeight(Math.max(1, heroProbe.getMeasuredHeight()));
        heroRow.addView(heroNum);
        heroRow.addView(sw("护眼提醒", cfg.enabled, new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                put("enabled", v);
                if (v) put("lastTick", 0L, "nextAt", 0L);
                if (v) {
                    ReminderService.start(MainActivity.this);
                    Scheduler.schedule(MainActivity.this, System.currentTimeMillis()
                            + Math.max(10, Config.load(MainActivity.this, null).interval) * 1000L);
                    try { com.eyecare.app.usage.UsageEngine.syncArchiveAsync(MainActivity.this); } catch (Throwable ignored) { }
                } else {
                    ReminderService.stop(MainActivity.this);
                    Scheduler.cancel(MainActivity.this);
                    Overlay.get().dismissEarly();
                }
                render();
            }
        }));
        c1.addView(heroRow);

        heroNext = tv("", FS_CAPTION, BODY, false);
        heroNext.setPadding(0, dp(1), 0, 0);
        c1.addView(heroNext);

        // 权限缺失提示条：放在页面顶部、主卡之上；正常时不出现
        LinearLayout permBar = null;
        if (permNow.miss > 0) {
            permBar = new LinearLayout(this);
            permBar.setOrientation(LinearLayout.HORIZONTAL);
            permBar.setGravity(Gravity.CENTER_VERTICAL);
            permBar.setPadding(dp(12), dp(9), dp(12), dp(9));
            permBar.setBackground(ripple(dark ? 0x33F2C66D : 0xFFFFF3DA, R_SMALL));
            int amber = Color.parseColor(dark ? "#F2C66D" : "#8A5A00");
            permBar.addView(icon(R.drawable.ic_warning, amber, 15),
                    new LinearLayout.LayoutParams(dp(16), dp(16)));
            TextView warnTv = tv("缺 " + permNow.miss + " 项权限，去授权", FS_CAPTION, amber, true);
            warnTv.setPadding(dp(8), 0, 0, 0);
            warnTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            permBar.addView(warnTv);
            ImageView pArrow = icon(R.drawable.ic_chevron_down, amber, 14);
            pArrow.setRotation(-90f);
            permBar.addView(pArrow);
            permBar.setClickable(true);
            permBar.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    // 只带路到应用内清单；开哪一项由用户自己选
                    showPerm = true;
                    jumpToPerm = true;
                    render();
                }
            });
        }
        LinearLayout updBar = null;
        if (updMeta != null) {
            updBar = new LinearLayout(this);
            updBar.setOrientation(LinearLayout.HORIZONTAL);
            updBar.setGravity(Gravity.CENTER_VERTICAL);
            updBar.setPadding(dp(12), dp(9), dp(12), dp(9));
            updBar.setBackground(ripple(dark ? 0x33AEC6FF : 0xFFE8EEFF, R_SMALL));
            int upFg = ACCENT;
            updBar.addView(icon(R.drawable.ic_chevron_down, upFg, 15),
                    new LinearLayout.LayoutParams(dp(16), dp(16)));
            TextView updTv = tv("发现新版本 " + updName, FS_CAPTION, upFg, true);
            updTv.setPadding(dp(8), 0, 0, 0);
            updTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            updBar.addView(updTv);
            TextView updGo = tv("更新", FS_CAPTION, upFg, true);
            updGo.setPadding(dp(10), dp(4), dp(10), dp(4));
            updGo.setBackground(ripple(0x22FFFFFF, R_SMALL));
            updGo.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (updMeta != null) UpdateChecker.startDownload(MainActivity.this, updMeta);
                }
            });
            updBar.addView(updGo);
            ImageView updClose = icon(R.drawable.ic_close, upFg, 14);
            updClose.setPadding(dp(6), 0, 0, 0);
            updClose.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    getSharedPreferences(UpdateChecker.PREF, MODE_PRIVATE).edit().putInt("ignored", updCode).apply();
                    updMeta = null;
                    render();
                }
            });
            updBar.addView(updClose);
        }
        col.addView(c1);
        refreshStatus();

        // 节奏
        LinearLayout c2 = card();
        c2.addView(headerRow(R.drawable.ic_timer, "节奏", rhythmPresetRow(cfg)));
        c2.addView(stepperRow(cfg.interval, cfg.breakSec));
        col.addView(c2);

        // 提醒方式
        LinearLayout c3 = card();
        final String modeTip = "overlay".equals(cfg.mode)
                ? "以全屏方式显示休息倒计时。"
                : "以通知形式提示休息。";
        c3.addView(headerRow(R.drawable.ic_volume, "提醒方式", infoDot(modeTip)));
        LinearLayout segWrap = new LinearLayout(this);
        segWrap.setPadding(0, dp(10), 0, dp(6));
        LinearLayout seg = segmented(cfg.mode);
        segWrap.addView(seg);
        c3.addView(segWrap);


        // 通知模式不弹浮窗、也没有休息时长，媒体暂停这条链路根本不会执行，
        // 所以「休息时」这张卡只在全屏提醒下出现，免得变成拨了没反应的死开关。
        boolean fullMode = !"notify".equals(cfg.mode);
        col.addView(c3);
        LinearLayout cRest = null;
        if (fullMode) {
            cRest = card();
            cRest.addView(headerRow(R.drawable.ic_tune, "休息时", null));

            final boolean capNone = mediaCap != null
                    && mediaCap.level == MediaCapability.Level.NONE;

            // 媒体暂停：标题 + 状态小字 + 开关；状态不再单独占一行
            LinearLayout mediaRow = new LinearLayout(this);
            mediaRow.setOrientation(LinearLayout.HORIZONTAL);
            mediaRow.setGravity(Gravity.CENTER_VERTICAL);
            mediaRow.setPadding(0, dp(12), 0, 0);
            LinearLayout mText = new LinearLayout(this);
            mText.setOrientation(LinearLayout.VERTICAL);
            mText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout mTitle = new LinearLayout(this);
            mTitle.setOrientation(LinearLayout.HORIZONTAL);
            mTitle.setGravity(Gravity.CENTER_VERTICAL);
            mTitle.addView(tv("休息时暂停媒体播放", FS_BASE, TITLE, false));
            mTitle.addView(infoDot("休息期间暂停媒体播放；直播及游戏内音频不受影响。"));
            mText.addView(mTitle);
            mediaRow.addView(mText);
            if (cfg.pauseMedia) {
                final boolean capCheck = mediaCapChecking || mediaCap == null;
                final boolean capOff = mediaCap != null
                        && mediaCap.level == MediaCapability.Level.NONE;
                String capLabel = capCheck ? "检测中"
                        : capOff ? "需授权 ›" : "可用";
                int dotColor = capCheck ? BODY
                        : capOff ? Color.parseColor(dark ? "#F2C66D" : "#8A5A00")
                        : Color.parseColor(dark ? "#8FD3A0" : "#2F7A46");
                LinearLayout capBox = new LinearLayout(this);
                capBox.setOrientation(LinearLayout.HORIZONTAL);
                capBox.setGravity(Gravity.CENTER_VERTICAL);
                if (!capCheck) {
                    View dot = new View(this);
                    GradientDrawable dg = new GradientDrawable();
                    dg.setShape(GradientDrawable.OVAL);
                    dg.setColor(dotColor);
                    dot.setBackground(dg);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(6));
                    dlp.rightMargin = dp(5);
                    capBox.addView(dot, dlp);
                }
                TextView capTv = tv(capLabel, FS_MICRO, capOff ? dotColor : BODY, false);
                capBox.addView(capTv);
                // 状态小字始终可点：可用时展开媒体暂停详情（会话数量、诊断），
                // 不可用时同样展开看原因。
                capBox.setBackground(ripple(0x00000000, R_SMALL));
                capBox.setPadding(dp(4), dp(3), dp(6), dp(3));
                if (!capCheck) {
                    capBox.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            showMediaDetail = !showMediaDetail;
                            render();
                        }
                    });
                }
                LinearLayout.LayoutParams cblp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cblp.leftMargin = dp(6);
                cblp.rightMargin = dp(6);
                mediaRow.addView(capBox, cblp);
            }
            EyeSwitch mainSw = sw("休息时暂停媒体播放", cfg.pauseMedia, new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    if (v == cfg.pauseMedia) return;
                    if (v && capNone) {
                        // 能力不可用（NONE）时不允许新开启；已经开启的保留配置，仍可手动关闭。
                        b.setChecked(false);
                        Toast.makeText(MainActivity.this,
                                "媒体暂停暂不可用：需要通知使用权",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    put("pauseMedia", v);
                    render();
                }
            });
            if (capNone && !cfg.pauseMedia) {
                mainSw.setEnabled(false);
                mainSw.setAlpha(0.45f);
            }
            mediaRow.addView(mainSw);
            cRest.addView(mediaRow);

            if (showMediaDetail) addMediaCapabilitySection(cRest, cfg);

            // 休息不可跳过
            LinearLayout forceRow = new LinearLayout(this);
            forceRow.setOrientation(LinearLayout.HORIZONTAL);
            forceRow.setGravity(Gravity.CENTER_VERTICAL);
            forceRow.setPadding(0, dp(14), 0, 0);
            LinearLayout fText = new LinearLayout(this);
            fText.setOrientation(LinearLayout.VERTICAL);
            fText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout fTitle = new LinearLayout(this);
            fTitle.setOrientation(LinearLayout.HORIZONTAL);
            fTitle.setGravity(Gravity.CENTER_VERTICAL);
            fTitle.addView(tv("休息不可跳过", FS_BASE, TITLE, false));
            fTitle.addView(infoDot("启用后无法通过双击跳过休息；可通过常驻通知结束本次休息。"));
            fText.addView(fTitle);
            forceRow.addView(fText);
            forceRow.addView(sw("休息不可跳过", cfg.forceRest, new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    if (v == cfg.forceRest) return;
                    if (v && !notifExitAvailable()) {
                        toastSaved("先允许通知，才能用常驻通知结束休息");
                        b.setChecked(false);
                        return;
                    }
                    cfg.forceRest = v;
                    put("forceRest", v);
                    if (previewCarousel != null) previewCarousel.applyForceRest(v);
                }
            }));
            cRest.addView(forceRow);
        }


        // 低频入口各自独立成行，避免把两件事挤在同一张卡里。
        // 低频入口各自独立成卡：每张卡对应一个动作，入口更明确
        String dndMeta = "未开启";
        if (cfg.quietOn) {
            long next = Config.quietNextStart(cfg, System.currentTimeMillis());
            String when = quietStartWhen(cfg, next);
            dndMeta = when.length() == 0 ? quietRangeText(cfg) : when + " " + quietRangeText(cfg);
        }
        LinearLayout cDnd = card();
        cDnd.addView(entryRowMeta(R.drawable.ic_moon, "免打扰", dndMeta, BODY, new Runnable() {
            @Override public void run() { openQuietPage(); }
        }));

        LinearLayout cUsage = card();
        cUsage.addView(entryRowMeta(R.drawable.ic_list, "用眼数据", null, BODY, new Runnable() {
                    @Override public void run() { openUsagePanel(); }
                }));

        // 提醒页：预览置顶，显示项合成一排多选；背景网格移到独立页。
        LinearLayout c9 = card();
        if (fullMode) {
            final java.util.List<java.io.File> bgList = BgStore.list(this);
            final String curName = previewNearName != null ? previewNearName
                    : (cfg.bgCurrent == null ? "" : cfg.bgCurrent);
            final String styleNow = cfg.uiStyle == null ? "full" : cfg.uiStyle;
            final String previewNow = previewStyleOf(cfg);
            final boolean hasAdjust = true;

            // 整页/卡片：分段放标题行右侧，和预览不再抢一条水平线
            LinearLayout styleSeg = new LinearLayout(this);
            styleSeg.setOrientation(LinearLayout.HORIZONTAL);
            styleSeg.setGravity(Gravity.CENTER_VERTICAL);
            String[] styles = {"full", "card"};
            String[] styleNames = {"全屏", "卡片"};
            for (int i = 0; i < styles.length; i++) {
                final String smode = styles[i];
                boolean on = smode.equals(styleNow);
                TextView ch = tv(styleNames[i], FS_DIAG, on ? ACCENT_ON : BODY, on);
                ch.setPadding(dp(8), dp(4), dp(8), dp(4));
                ch.setBackground(ripple(on ? ACCENT : CHIP, R_TIGHT));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = dp(4);
                ch.setLayoutParams(clp);
                ch.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        put("uiStyle", smode);
                        render();
                    }
                });
                styleSeg.addView(ch);
            }
            String pageTip = "全屏模式展示完整休息页；卡片模式仅显示悬浮卡片。编辑功能仅作用于全屏提醒页。";
            c9.addView(headerRowWithInfo(new BellIcon(BODY), "提醒页", pageTip, styleSeg));

            // 舞台：相册式轮播，主图居中、左右露出相邻图；滑动落定后切换当前背景
            LinearLayout.LayoutParams stageLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(isLandscape() ? 120 : 168));
            stageLp.topMargin = dp(12);
            final TextView hint = tv("", 12.0f, BODY, false);
            hint.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hintLp.topMargin = dp(8);
            previewCarousel = new PreviewCarousel(
                    cfg, bgList, curName, hint, previewNow);
            FrameLayout previewStage = previewCarousel.build();
            stageLp.height = previewCarousel.stageHeight();
            c9.addView(previewStage, stageLp);
            c9.addView(hint, hintLp);

            // 两个动作等宽并排：短词不再被拉成通栏
            LinearLayout acts = new LinearLayout(this);
            acts.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams actsLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
            actsLp.topMargin = dp(12);

            LinearLayout change = new LinearLayout(this);
            change.setOrientation(LinearLayout.HORIZONTAL);
            change.setGravity(Gravity.CENTER);
            change.setBackground(ripple(CHIP, R_CHIP));
            change.addView(tv(bgList.isEmpty() ? "添加背景图" : "背景图 " + bgList.size() + " 张",
                    FS_BODY_S, ACCENT, false));
            ImageView changeChev = icon(R.drawable.ic_chevron_down, ACCENT, 14);
            changeChev.setRotation(-90f);
            LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ccLp.leftMargin = dp(4);
            change.addView(changeChev, ccLp);
            change.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openBgPage(); }
            });

            TextView tryBtn = tv("预览效果", FS_BODY_S, ACCENT, true);
            tryBtn.setGravity(Gravity.CENTER);
            tryBtn.setBackground(ripple(CHIP, R_CHIP));
            tryBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Config c = Config.load(MainActivity.this, null);
                    if (!c.enabled) { toastSaved("先打开总开关再预览"); return; }
                    ReminderService.startWithAction(MainActivity.this,
                            ReminderService.ACTION_BREAK_NOW);
                }
            });

            LinearLayout.LayoutParams halfA = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            LinearLayout.LayoutParams halfB = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            halfA.rightMargin = dp(6);
            halfB.leftMargin = dp(6);
            acts.addView(change, halfA);
            acts.addView(tryBtn, halfB);
            c9.addView(acts, actsLp);

            final LinearLayout[] ctrlsBox = new LinearLayout[1];
            if (hasAdjust) {
                // 分隔线 + 整行披露：调整显示不再是角落里一行裸字
                View pvHr = new View(this);
                LinearLayout.LayoutParams phlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
                phlp.topMargin = dp(12);
                pvHr.setLayoutParams(phlp);
                pvHr.setBackgroundColor(DIVIDER);
                c9.addView(pvHr);

                LinearLayout adjRow = new LinearLayout(this);
                adjRow.setOrientation(LinearLayout.HORIZONTAL);
                adjRow.setGravity(Gravity.CENTER_VERTICAL);
                adjRow.setMinimumHeight(dp(40));
                adjRow.setBackground(ripple(0x00000000, R_PILL));
                TextView adj = tv(showReminderSettings ? "收起调整" : "调整显示", FS_LABEL, ACCENT, false);
                adj.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                adjRow.addView(adj);
                ImageView adjChev = icon(R.drawable.ic_chevron_down, ACCENT, 14);
                adjChev.setRotation(showReminderSettings ? 180f : 0f);
                adjRow.addView(adjChev);
                adjRow.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showReminderSettings = !showReminderSettings;
                        adj.setText(showReminderSettings ? "收起调整" : "调整显示");
                        adjChev.setRotation(showReminderSettings ? 180f : 0f);
                        if (ctrlsBox[0] != null) {
                            ctrlsBox[0].setVisibility(showReminderSettings
                                    ? View.VISIBLE : View.GONE);
                        }
                    }
                });
                c9.addView(adjRow);
            }

            LinearLayout ctrls = new LinearLayout(this);
            ctrls.setOrientation(LinearLayout.VERTICAL);
            ctrlsBox[0] = ctrls;
            final int chipPad = dp(11);
            final float chipSp = 11.5f;

            // 预览样式：只改轮播预览，不改真实提醒页的 uiStyle。
            LinearLayout pRow = new LinearLayout(this);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            pRow.setGravity(Gravity.CENTER_VERTICAL);
            pRow.setPadding(0, dp(12), 0, 0);
            TextView pLbl = tv("预览样式", FS_BODY_S, BODY, false);
            pLbl.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pRow.addView(pLbl);
            // 拟真 = 按当前真实提醒页（整页/卡片）拟真；图片 = 旧卡片预览，只显示背景图。
            String[] pvStyles = {"real", "image"};
            String[] pvNames = {"拟真", "图片"};
            for (int i = 0; i < pvStyles.length; i++) {
                final String pmode = pvStyles[i];
                boolean on = pmode.equals(previewNow);
                TextView ch = tv(pvNames[i], chipSp, on ? ACCENT_ON : BODY, on);
                ch.setPadding(chipPad, dp(6), chipPad, dp(6));
                ch.setBackground(ripple(on ? ACCENT : CHIP, R_CHIP));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = dp(5);
                ch.setLayoutParams(clp);
                ch.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        put("previewStyle", pmode);
                        render();
                    }
                });
                pRow.addView(ch);
            }
            ctrls.addView(pRow);

            // 显示内容：数字 / 标题 / 文案 三个独立多选，不再各占一行
            if ("full".equals(styleNow)) {
                LinearLayout dRow = new LinearLayout(this);
                dRow.setOrientation(LinearLayout.HORIZONTAL);
                dRow.setGravity(Gravity.CENTER_VERTICAL);
                dRow.setPadding(0, dp(12), 0, 0);
                TextView dLbl = tv("显示内容", FS_BODY_S, BODY, false);
                dLbl.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                dRow.addView(dLbl);
                String[] names = {"数字", "标题", "文案"};
                boolean[] states = {cfg.fullDigit, cfg.fullTitle, cfg.fullCaption};
                String[] keys = {"fullDigit", "fullTitle", "fullCaption"};
                for (int i = 0; i < 3; i++) {
                    final String key = keys[i];
                    final boolean next = !states[i];
                    boolean on = states[i];
                    TextView ch = tv(names[i], chipSp, on ? ACCENT_ON : BODY, on);
                    ch.setPadding(chipPad, dp(6), chipPad, dp(6));
                    ch.setBackground(ripple(on ? ACCENT : CHIP, R_CHIP));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.leftMargin = dp(5);
                    ch.setLayoutParams(clp);
                    ch.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            put(key, next);
                            render();
                        }
                    });
                    dRow.addView(ch);
                }
                ctrls.addView(dRow);
            }

            // 自动切换：没有图片时这一行没有意义，直接不显示
            if (!bgList.isEmpty()) {
                LinearLayout aRow = new LinearLayout(this);
                aRow.setOrientation(LinearLayout.HORIZONTAL);
                aRow.setGravity(Gravity.CENTER_VERTICAL);
                aRow.setPadding(0, dp(12), 0, 0);
                String autoLbl = "背景切换";
                String curAuto = cfg.bgAuto == null ? "" : cfg.bgAuto;
                TextView aLbl = tv(autoLbl, FS_BODY_S, BODY, false);
                aLbl.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                aRow.addView(aLbl);
                String[] autos = {"", "seq", "random"};
                String[] autoNames = {"固定", "顺序", "随机"};
                for (int i = 0; i < autos.length; i++) {
                    final String mode = autos[i];
                    boolean on = mode.equals(curAuto);
                    TextView ch = tv(autoNames[i], chipSp, on ? ACCENT_ON : BODY, on);
                    ch.setPadding(chipPad, dp(6), chipPad, dp(6));
                    ch.setBackground(ripple(on ? ACCENT : CHIP, R_CHIP));
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    clp.leftMargin = dp(5);
                    ch.setLayoutParams(clp);
                    ch.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            put("bgAuto", mode, "bgIndex", 0);
                            render();
                        }
                    });
                    aRow.addView(ch);
                }
                ctrls.addView(aRow);
            }

            // 文字透明度只在整页样式下有意义
            if ("full".equals(styleNow)) {
                LinearLayout alCol = new LinearLayout(this);
                alCol.setOrientation(LinearLayout.VERTICAL);
                alCol.setPadding(0, dp(12), 0, 0);
                LinearLayout alTop = new LinearLayout(this);
                alTop.setOrientation(LinearLayout.HORIZONTAL);
                alTop.setGravity(Gravity.CENTER_VERTICAL);
                TextView alLbl = tv("文字透明度", FS_BODY_S, BODY, false);
                alLbl.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                alTop.addView(alLbl);
                final TextView alVal = tv(cfg.fullTextAlpha + "%", FS_BODY_S, ACCENT, true);
                alTop.addView(alVal);
                alCol.addView(alTop);

                android.widget.SeekBar sb = new android.widget.SeekBar(this);
                sb.setMax(80);
                sb.setProgress(cfg.fullTextAlpha - 20);
                sb.setPadding(0, dp(6), 0, 0);
                android.content.res.ColorStateList tint =
                        android.content.res.ColorStateList.valueOf(ACCENT);
                sb.setProgressTintList(tint);
                sb.setThumbTintList(tint);
                sb.setProgressBackgroundTintList(
                        android.content.res.ColorStateList.valueOf(DIVIDER));
                sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(android.widget.SeekBar bar, int p, boolean fromUser) {
                        int v = p + 20;
                        alVal.setText(v + "%");
                        if (!fromUser) return;
                        put("fullTextAlpha", v);
                        Config.clearAllAlphaOffsets(MainActivity.this);
                    }
                    @Override public void onStartTrackingTouch(android.widget.SeekBar bar) { }
                    @Override public void onStopTrackingTouch(android.widget.SeekBar bar) { }
                });
                alCol.addView(sb, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                ctrls.addView(alCol);
            }

            // 文字设置：一节到底——标题行右侧直接给「恢复默认」，不再做第二层折叠
            ctrls.addView(divider());
            LinearLayout copyHead = new LinearLayout(this);
            copyHead.setOrientation(LinearLayout.HORIZONTAL);
            copyHead.setGravity(Gravity.CENTER_VERTICAL);
            TextView copyTitle = tv("文字设置", FS_ROW, TITLE, true);
            copyTitle.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            copyHead.addView(copyTitle);
            TextView copyReset = tv("恢复默认", FS_CAPTION, ACCENT, true);
            copyReset.setPadding(dp(8), dp(4), dp(8), dp(4));
            copyReset.setBackground(ripple(0x00000000, R_SMALL));
            copyReset.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    put("title", Config.DEF_TITLE,
                            "message", Config.DEF_MESSAGE);
                    toastSaved("已恢复默认文案");
                    render();
                }
            });
            copyHead.addView(copyReset);
            LinearLayout.LayoutParams copyHeadLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            copyHeadLp.topMargin = dp(2);
            copyHead.setLayoutParams(copyHeadLp);
            ctrls.addView(copyHead);

            TextView titleLbl = tv("标题", FS_CAPTION, BODY, false);
            titleLbl.setPadding(0, dp(6), 0, 0);
            ctrls.addView(titleLbl);
            EditText et1 = editText(cfg.title);
            et1.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    put("title", s.toString());
                    cfg.title = s.toString();
                    refreshPreviewText();
                }
            });
            ctrls.addView(et1);
            TextView msgLbl = tv("说明文案", FS_CAPTION, BODY, false);
            msgLbl.setPadding(0, dp(6), 0, 0);
            ctrls.addView(msgLbl);
            EditText et2 = editText(cfg.message);
            et2.setMinLines(3);
            et2.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    put("message", s.toString());
                    cfg.message = s.toString();
                    refreshPreviewText();
                }
            });
            ctrls.addView(et2);

            if (hasAdjust) {
                ctrls.setVisibility(showReminderSettings ? View.VISIBLE : View.GONE);
                c9.addView(ctrls);
            }
        }
        // 历史：只留入口行，完整记录与清理都在独立页。
        final List<HistRow> all = History.get(this).recent(0);
        int todaySum = History.get(this).sumToday();
        String histMeta = all.isEmpty() ? "暂无记录" : (all.size() + " 次");
        LinearLayout cHist = card();
        cHist.addView(entryRowMeta(R.drawable.ic_clock, "历史记录", histMeta, BODY, new Runnable() {
            @Override public void run() { openHistoryPage(); }
        }));

        // 底部：权限与后台运行，不设章节标题，保持安静
        final PermState P = permNow;
        LinearLayout cAdv = card();
        LinearLayout permFold = advFoldRow(R.drawable.ic_shield, "权限设置",
                P.miss > 0 ? ("还差 " + P.miss + " 项") : "已全部授权",
                P.miss > 0 ? Color.parseColor(dark ? "#F2C66D" : "#8A5A00")
                        : Color.parseColor(dark ? "#8FD3A0" : "#2F7A46"),
                showPerm, FS_CARD, new Runnable() {
                    @Override public void run() { showPerm = !showPerm; render(); }
                });
        cAdv.addView(permFold);
        if (showPerm) {
            if (P.miss > 0) {
                LinearLayout warnRow = new LinearLayout(this);
                warnRow.setOrientation(LinearLayout.HORIZONTAL);
                warnRow.setGravity(Gravity.CENTER_VERTICAL);
                warnRow.setPadding(0, dp(8), 0, 0);
                warnRow.addView(icon(R.drawable.ic_warning, Color.parseColor("#C0504D"), 16));
                TextView wt = tv("还差 " + P.miss + " 项权限", FS_BASE,
                        Color.parseColor("#C0504D"), true);
                wt.setPadding(dp(6), 0, 0, 0);
                warnRow.addView(wt);
                cAdv.addView(warnRow);
                cAdv.addView(tv("点开自己开，回来即刷新", FS_CAPTION, BODY, false));
            }
            addPermRows(cAdv, P, P.miss > 0);

            cAdv.addView(divider());
            TextView bgTitle = tv("后台运行", FS_LABEL, TITLE, true);
            bgTitle.setPadding(0, dp(8), 0, 0);
            cAdv.addView(bgTitle);

            LinearLayout ka = new LinearLayout(this);
            ka.setOrientation(LinearLayout.HORIZONTAL);
            ka.setGravity(Gravity.CENTER_VERTICAL);
            ka.setPadding(0, dp(6), 0, dp(6));
            LinearLayout kw = new LinearLayout(this);
            kw.setOrientation(LinearLayout.VERTICAL);
            kw.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            kw.addView(tv("划掉后自动恢复", FS_TITLE, TITLE, true));
            kw.addView(tv("被最近任务划掉时自动重开", FS_CAPTION, BODY, false));
            ka.addView(kw);
            ka.addView(sw("划掉后自动恢复", cfg.keepAlive, new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    put("keepAlive", v);
                    if (!v) {
                        try { Scheduler.cancelWatchdog(MainActivity.this); } catch (Throwable ignored) { }
                    }
                    if (v && Config.load(MainActivity.this, null).enabled) {
                        ReminderService.start(MainActivity.this);
                    }
                }
            }));
            cAdv.addView(ka);

            cAdv.addView(divider());
            LinearLayout hd = new LinearLayout(this);
            hd.setOrientation(LinearLayout.HORIZONTAL);
            hd.setGravity(Gravity.CENTER_VERTICAL);
            hd.setPadding(0, dp(6), 0, dp(6));
            LinearLayout hw = new LinearLayout(this);
            hw.setOrientation(LinearLayout.VERTICAL);
            hw.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            hw.addView(tv("隐藏后台进程", FS_TITLE, TITLE, true));
            hw.addView(tv("不在最近任务列表里显示", FS_CAPTION, BODY, false));
            hd.addView(hw);
            hd.addView(sw("隐藏后台进程", cfg.hideRecent, new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                    put("hideRecent", v);
                    applyHideRecents(v);
                }
            }));
            cAdv.addView(hd);

        }

        if (jumpToPerm) {
            jumpToPerm = false;
            final View target = permFold;
            col.post(new Runnable() {
                @Override public void run() {
                    if (sv != null) sv.smoothScrollTo(0, Math.max(0, colTopOf(target) - dp(6)));
                }
            });
        }

        // 统一重排：View 对象不变，只换顺序，常用项靠前、低频项沉底
        col.removeAllViews();
        col.addView(hRow);   // 标题
        if (permBar != null) {
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            barLp.bottomMargin = dp(10);
            permBar.setLayoutParams(barLp);
            col.addView(permBar);   // 权限提示条
        }
        if (updBar != null) {
            LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            updLp.bottomMargin = dp(10);
            updBar.setLayoutParams(updLp);
            col.addView(updBar);   // 更新提示条
        }
        col.addView(c1);     // 主卡：总开关 + 倒计时
        col.addView(c2);     // 节奏
        col.addView(c3);     // 提醒方式
        if (cRest != null) col.addView(cRest);   // 休息时
        if (fullMode) col.addView(c9);   // 提醒页（预览 + 样式 + 背景入口）
        col.addView(cDnd);    // 免打扰
        col.addView(cUsage);  // 用眼数据
        col.addView(cHist);   // 历史记录
        col.addView(cAdv);    // 权限 / 后台运行

        // 所有改动都即时落盘（各控件自己保存），因此不再需要「已保存」按钮
        // 重建视图后在布局阶段就把滚动位置放回去（早于绘制），避免点一下开关屏幕先跳到顶部闪一下
        if (sv != null) {
            final boolean[] done = {false};
            final View.OnLayoutChangeListener[] holder = new View.OnLayoutChangeListener[1];
            holder[0] = new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                     int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (done[0]) return;
                    done[0] = true;
                    col.removeOnLayoutChangeListener(holder[0]);
                    int max = Math.max(0, col.getHeight() - sv.getHeight());
                    sv.scrollTo(0, Math.min(keepY, max));
                }
            };
            col.addOnLayoutChangeListener(holder[0]);
            col.post(new Runnable() {
                @Override public void run() {
                    if (done[0]) return;
                    done[0] = true;
                    col.removeOnLayoutChangeListener(holder[0]);
                    int max = Math.max(0, col.getHeight() - sv.getHeight());
                    sv.scrollTo(0, Math.min(keepY, max));
                }
            });
        }
    }

    private EditText editText(String value) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setTextSize(13);
        et.setTextColor(TITLE);
        et.setBackground(bg(SOFT, R_PILL));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        lp.bottomMargin = dp(8);
        et.setLayoutParams(lp);
        return et;
    }

    /** 00:00 形式的清理时刻 */
    private static String histAtText(int minutes) {
        int m = ((minutes % 1440) + 1440) % 1440;
        return String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    /** 背景图独立页：选择、导入、删除、排序和编辑都收在这里，主页只留预览入口。 */
    /** 背景图选择页：网格预览 + 点击选中（打开即保存，不用二次确认）。 */
    /** 提醒页背景选择：默认格 + 图片格（× 删除、长按拖动排序）+ 添加格；多选可批删。 */

    private void openBgPage() {
        if (overlayHasPage()) return;
        final FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(FS_TINY));
        GradientDrawable cbg = bg(CARD, R_DIALOG);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);
        frame.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.9f, 460), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        final boolean[] selecting = {false};
        final java.util.LinkedHashSet<String> picked = new java.util.LinkedHashSet<>();
        final Runnable[] build = new Runnable[1];
        final TextView[] delRef = new TextView[1];
        final int[] fileTotal = {0};

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = tv("提醒页背景", 17f, TITLE, true);
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView selBtn = tv("多选", 14f, ACCENT, true);
        selBtn.setPadding(dp(FS_TINY), dp(6), dp(FS_TINY), dp(6));
        selBtn.setBackground(ripple(CHIP, 12));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
        mlp.rightMargin = dp(6);
        head.addView(selBtn, mlp);
        final TextView editBtn = tv("编辑", 14f, ACCENT, true);
        editBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        editBtn.setBackground(ripple(CHIP, 12));
        head.addView(editBtn);
        card.addView(head);

        final TextView hint = tv("点图片切换；长按拖动排序", 12f, BODY, false);
        card.addView(hint);

        final ScrollView sc = new ScrollView(this);
        sc.setVerticalScrollBarEnabled(false);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(FS_TINY), 0, 0);
        sc.addView(body);
        card.addView(sc, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 固定 footer：删除按钮不随图片列表滚动，始终贴在模态框底部
        final LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(0, dp(6), 0, 0);
        footer.setVisibility(View.GONE);
        card.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        selBtn.setOnClickListener(v -> {
            if (!selecting[0]) {
                selecting[0] = true;
                picked.clear();
                build[0].run();
                return;
            }
            java.util.List<java.io.File> list = BgStore.list(this);
            if (picked.size() >= list.size()) {
                picked.clear();
            } else {
                for (java.io.File f : list) picked.add(f.getName());
            }
            build[0].run();
        });
        editBtn.setOnClickListener(v -> {
            if (selecting[0]) {
                selecting[0] = false;
                picked.clear();
                build[0].run();
                return;
            }
            Config c = Config.load(this, null);
            if (!"img".equals(c.breakBg) || c.bgCurrent == null || c.bgCurrent.isEmpty()) {
                toastSaved("先选一张背景图片");
                return;
            }
            String cur = c.bgCurrent;
            overlayCloseTop();
            openLayoutEditor(cur);
        });

        build[0] = () -> {
            body.removeAllViews();
            footer.removeAllViews();
            footer.setVisibility(View.GONE);
            delRef[0] = null;
            Config c = Config.load(this, null);
            final java.util.List<java.io.File> files = BgStore.list(this);
            fileTotal[0] = files.size();
            String bk = c.breakBg == null ? "" : c.breakBg;
            final String cur = c.bgCurrent == null ? "" : c.bgCurrent;
            final boolean curImg = "img".equals(bk) && !cur.isEmpty()
                    && new java.io.File(BgStore.dir(this), cur).exists();
            // 格子实际像素宽：卡片宽 - 左右内边距 32dp - 三处列间距 18dp，四等分
            final int cellPx = Math.max(1, (Ui.dialogW(this, 0.9f, 460f) - dp(50f)) / 4);
            selBtn.setVisibility(selecting[0] || !files.isEmpty() ? View.VISIBLE : View.GONE);
            selBtn.setText(selecting[0] ? (picked.size() >= files.size() ? "取消全选" : "全选") : "多选");
            editBtn.setText(selecting[0] ? "完成" : "编辑");
            editBtn.setVisibility(selecting[0] || !files.isEmpty() ? View.VISIBLE : View.GONE);
            title.setText(selecting[0] ? "已选 " + picked.size() + " 张" : "提醒页背景");
            hint.setText(selecting[0] ? "点图片勾选，可批量删除" : (files.isEmpty() ? "还没有背景图，添加一张" : "点图片切换；长按拖动排序"));

            LinearLayout grid = new LinearLayout(this);
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(0, dp(FS_TINY), 0, 0);
            final boolean sel = selecting[0];
            int cells = files.size() + (sel ? 0 : 1);
            for (int start = 0; start < cells; start += 4) {
                LinearLayout line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                if (start > 0) line.setPadding(0, dp(6), 0, 0);
                grid.addView(line, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
                for (int col = 0; col < 4; col++) {
                    int idx = start + col;
                    if (idx >= cells) break;
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cellPx, cellPx);
                    if (col > 0) clp.leftMargin = dp(6);
                    if (!sel && idx == cells - 1) {
                        FrameLayout cell = squareCell();
                        cell.setLayoutParams(clp);
                        GradientDrawable d = new GradientDrawable();
                        d.setCornerRadius(dp(8));
                        d.setColor(SOFT);
                        d.setStroke(dp(1), DIVIDER);
                        cell.setBackground(d);
                        TextView plus = tv("+", 24f, ACCENT, false);
                        plus.setGravity(Gravity.CENTER);
                        cell.addView(plus, new FrameLayout.LayoutParams(-1, -1));
                        cell.setOnClickListener(v -> {
                            overlayCloseTop();
                            pickBgImage();
                        });
                        line.addView(cell);
                    } else {
                        int fi = sel ? idx : idx;
                        final java.io.File f = files.get(fi);
                        final String name = f.getName();
                        FrameLayout cell = squareCell();
                        cell.setLayoutParams(clp);
                        ImageView iv = new ImageView(this);
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        iv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
                        android.graphics.Bitmap thumb = loadThumb(f, cellPx);
                        if (thumb != null) iv.setImageBitmap(thumb);
                        cell.addView(iv);
                        roundClip(cell, FS_TINY);
                        boolean current = !sel && curImg && name.equals(cur);
                        boolean checked = sel && picked.contains(name);
                        if (current || checked) addPreviewTick(cell);
                        iv.setOnClickListener(v -> {
                            if (selecting[0]) {
                                if (!picked.remove(name)) picked.add(name);
                                setPreviewTick(cell, picked.contains(name));
                                title.setText("已选 " + picked.size() + " 张");
                                hint.setText("点图片勾选，可批量删除");
                                selBtn.setText(picked.size() >= fileTotal[0] ? "取消全选" : "全选");
                                if (delRef[0] != null) {
                                    delRef[0].setText("删除选中（" + picked.size() + "）");
                                }
                                return;
                            }
                            put("bgCurrent", name, "breakBg", "img");
                            build[0].run();
                        });
                        iv.setOnLongClickListener(v -> {
                            if (selecting[0]) return false;
                            v.startDragAndDrop(android.content.ClipData.newPlainText("bg", name),
                                    new View.DragShadowBuilder(v), f, 0);
                            return true;
                        });
                        cell.setOnDragListener((v, e) -> {
                            if (e.getAction() == android.view.DragEvent.ACTION_DROP) {
                                Object st = e.getLocalState();
                                if (st instanceof java.io.File && !st.equals(f)) {
                                    swapBgOrder((java.io.File) st, f);
                                    build[0].run();
                                }
                            }
                            return true;
                        });
                        if (!sel) {
                            ImageView close = icon(R.drawable.ic_close, -1, FS_TINY);
                            close.setPadding(dp(5), dp(5), dp(5), dp(5));
                            GradientDrawable cd = bg(0xA6000000, 8f);
                            cd.setStroke(Math.max(1, dp(0.5f)), 0x4DFFFFFF);
                            close.setBackground(cd);
                            close.setOnClickListener(v -> {
                                overlayCloseTop();
                                deleteBgFile(f);
                            });
                            cell.addView(close, new FrameLayout.LayoutParams(dp(20), dp(20),
                                    Gravity.TOP | Gravity.RIGHT));
                        }
                        line.addView(cell);
                    }
                }
            }
            body.addView(grid);

            if (selecting[0]) {
                TextView del = tv("删除选中（" + picked.size() + "）", 12f, ERROR, true);
                delRef[0] = del;
                del.setGravity(Gravity.CENTER);
                del.setPadding(dp(FS_TINY), dp(8), dp(FS_TINY), dp(8));
                del.setBackground(ripple(CHIP, 12));
                del.setOnClickListener(v -> {
                    if (picked.isEmpty()) {
                        toastSaved("先选要删除的图片");
                        return;
                    }
                    java.util.ArrayList<java.io.File> list = new java.util.ArrayList<>();
                    for (java.io.File f : files) if (picked.contains(f.getName())) list.add(f);
                    confirmBgDelete(list);
                });
                footer.addView(del, new LinearLayout.LayoutParams(-1, -2));
                footer.setVisibility(View.VISIBLE);
                return;
            }
            if (files.isEmpty()) {
                TextView first = tv("点 + 添加第一张背景图", 12f, BODY, false);
                first.setGravity(Gravity.CENTER);
                first.setPadding(0, dp(12), 0, 0);
                body.addView(first);
            }
            TextView close = tv("关闭", 12f, ACCENT, true);
            close.setGravity(Gravity.CENTER);
            close.setPadding(dp(FS_TINY), dp(8), dp(FS_TINY), dp(8));
            close.setBackground(ripple(CHIP, 12));
            close.setOnClickListener(v -> overlayCloseTop());
            footer.addView(close, new LinearLayout.LayoutParams(-1, -2));
            footer.setVisibility(View.VISIBLE);
        };
        build[0].run();

        sc.post(() -> {
            int maxH = Math.round(Ui.hPx(this) * 0.72f);
            if (sc.getHeight() > maxH) {
                ViewGroup.LayoutParams lp = sc.getLayoutParams();
                lp.height = maxH;
                sc.setLayoutParams(lp);
            }
        });
        overlayShowPage(frame, false, new Runnable() {
            @Override public void run() { render(); }
        }, null);
    }

    /** 历史记录整页：分组 + 合并行 + 分页 + 清空二次确认。 */
    private void openHistoryPage() {
        final FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16.0f), dp(16.0f), dp(16.0f), dp(12.0f));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(24.0f));
        cardBg.setColor(this.CARD);
        cardBg.setStroke(dp(1.0f), this.dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cardBg);
        frame.addView(card, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(0);
        head.setGravity(16);
        TextView title = tv("历史记录", 17.0f, this.TITLE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        head.addView(title);
        FrameLayout histDone = new FrameLayout(this);
        histDone.setContentDescription("关闭");
        histDone.setBackground(ripple(0x00000000, 22.0f));
        histDone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                overlayCloseTop();
            }
        });
        ImageView histDoneIcon = icon(R.drawable.ic_close, this.BODY, 24.0f);
        histDone.addView(histDoneIcon, new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), Gravity.CENTER));
        LinearLayout.LayoutParams histDoneLp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        histDoneLp.leftMargin = dp(8.0f);
        head.addView(histDone, histDoneLp);
        card.addView(head);

        Config configLoad = Config.load(this, null);
        LinearLayout auto = new LinearLayout(this);
        auto.setOrientation(LinearLayout.HORIZONTAL);
        auto.setGravity(Gravity.CENTER_VERTICAL);
        auto.setPadding(dp(12.0f), dp(8.0f), dp(12.0f), dp(8.0f));
        GradientDrawable autoBg = bg(this.SOFT, 12.0f);
        autoBg.setStroke(dp(1.0f), this.DIVIDER);
        auto.setBackground(autoBg);
        auto.setMinimumHeight(dp(56.0f));
        final TextView autoLbl = tv("自动清理", 15.0f, this.BODY, false);
        autoLbl.setContentDescription("自动清理；向左滑动可清空历史记录");
        autoLbl.setSingleLine(true);
        autoLbl.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        final TextView plan = tv(histPlanText(configLoad) + " ›", 12.0f, this.ACCENT, false);
        plan.setSingleLine(true);
        plan.setPadding(dp(10.0f), dp(5.0f), dp(10.0f), dp(5.0f));
        plan.setBackground(ripple(this.CHIP, 12.0f));
        plan.setVisibility(configLoad.histAuto ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams planLp = new LinearLayout.LayoutParams(-2, -2);
        planLp.leftMargin = dp(8.0f);
        planLp.rightMargin = dp(8.0f);
        plan.setLayoutParams(planLp);
        plan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                openHistCleanPicker(new Runnable() {
                    @Override public void run() {
                        plan.setText(histPlanText(Config.load(MainActivity.this, null)) + " ›");
                    }
                });
            }
        });
        LinearLayout autoTop = new LinearLayout(this);
        autoTop.setOrientation(0);
        autoTop.setGravity(16);
        autoTop.addView(autoLbl);
        autoTop.addView(plan, planLp);
        autoTop.addView(sw("自动清理", configLoad.histAuto, new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton compoundButton, boolean z) {
                put("histAuto", z);
                if (z) put("histAtDone", System.currentTimeMillis());
                plan.setVisibility(z ? View.VISIBLE : View.GONE);
            }
        }));
        auto.addView(autoTop, new LinearLayout.LayoutParams(-1, -2));

        final int autoW = Ui.dialogW(this, 0.9f, 460.0f) - dp(32.0f);
        final int actionW = dp(72.0f);
        final HorizontalScrollView autoReveal = new HorizontalScrollView(this);
        autoReveal.setHorizontalScrollBarEnabled(false);
        autoReveal.setOverScrollMode(View.OVER_SCROLL_NEVER);
        autoReveal.setFillViewport(true);
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(0);
        autoRow.addView(auto, new LinearLayout.LayoutParams(autoW, -2));
        final TextView clearAction = tv("清空", 12.0f, this.ACCENT_ON, false);
        clearAction.setGravity(Gravity.CENTER);
        clearAction.setContentDescription("清空历史记录");
        // 动作块是行的右侧部分，不是独立圆角按钮：只保留外侧右圆角，左侧方角藏在行下面。
        GradientDrawable clearActionBg = new GradientDrawable();
        clearActionBg.setColor(ERROR);
        float clearCorner = dp(12.0f);
        clearActionBg.setCornerRadii(new float[]{
                0, 0, clearCorner, clearCorner, clearCorner, clearCorner, 0, 0
        });
        clearAction.setBackground(clearActionBg);
        autoRow.addView(clearAction, new LinearLayout.LayoutParams(actionW, -1));
        autoReveal.addView(autoRow, new HorizontalScrollView.LayoutParams(autoW + actionW, -2));
        // 左滑后前景与动作块要在接缝处拼成一条直边：前景右侧两角改直角；
        // 闭合时恢复完整圆角，避免自动清理面板失去右外角。
        autoReveal.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override public void onScrollChange(View v, int scrollX, int scrollY,
                                                 int oldScrollX, int oldScrollY) {
                float r = dp(12.0f);
                if (scrollX > 0) {
                    autoBg.setCornerRadii(new float[]{
                            r, r, 0, 0, 0, 0, r, r
                    });
                    // 接缝是同一行内部的分界，不能再画竖向描边，否则放大看像裂缝。
                    autoBg.setStroke(0, 0);
                } else {
                    autoBg.setCornerRadii(new float[]{
                            r, r, r, r, r, r, r, r
                    });
                    autoBg.setStroke(dp(1.0f), MainActivity.this.DIVIDER);
                }
            }
        });
        card.addView(autoReveal, new LinearLayout.LayoutParams(-1, -2));

        View histDivider = divider();
        LinearLayout.LayoutParams histDividerLp =
                (LinearLayout.LayoutParams) histDivider.getLayoutParams();
        histDividerLp.bottomMargin = dp(2.0f);
        card.addView(histDivider);

        final LinearLayout dayHeadHost = new LinearLayout(this);
        dayHeadHost.setOrientation(LinearLayout.VERTICAL);
        card.addView(dayHeadHost, new LinearLayout.LayoutParams(-1, -2));

        final ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        final LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        card.addView(footer);

        final List[] items = {null};
        final Map[] sums = {null};
        final int[] rawCount = {0};
        final int[] dayPage = {0};
        final Runnable[] refs = new Runnable[1];

        refs[0] = new Runnable() {
            @Override public void run() {
                body.removeAllViews();
                footer.removeAllViews();
                dayHeadHost.removeAllViews();
                List list = items[0];
                if (list == null) return;
                if (list.isEmpty()) {
                    body.addView(histEmpty());
                    scroll.scrollTo(0, 0);
                    clampScrollH(scroll, 140);
                    return;
                }
                int totalDays = histDayCount(list);
                if (dayPage[0] < 0) dayPage[0] = 0;
                if (dayPage[0] >= totalDays) dayPage[0] = Math.max(0, totalDays - 1);
                int[] bounds = histDayBounds(list, dayPage[0]);
                int startAt = bounds[0];
                int endAt = bounds[1];
                String day = Util.dayLabel(((HistItem) list.get(startAt)).r.ts);
                dayHeadHost.addView(histDayHead(day, daySummary(sums[0], day)),
                        new LinearLayout.LayoutParams(-1, -2));
                for (int i = startAt; i < endAt; i++) {
                    body.addView(histRow((HistItem) list.get(i), i == startAt, i == endAt - 1),
                            new LinearLayout.LayoutParams(-1, -2));
                }
                if (totalDays > 1) {
                    LinearLayout pager = new LinearLayout(MainActivity.this);
                    pager.setOrientation(LinearLayout.HORIZONTAL);
                    pager.setGravity(Gravity.CENTER);
                    pager.setPadding(0, dp(12.0f), 0, 0);
                    TextView prev = tv("‹", 20.0f, dayPage[0] > 0 ? ACCENT : BODY, false);
                    prev.setGravity(Gravity.CENTER);
                    prev.setContentDescription("更新一天");
                    prev.setEnabled(dayPage[0] > 0);
                    prev.setAlpha(dayPage[0] > 0 ? 1.0f : 0.35f);
                    prev.setBackground(ripple(0, 20.0f));
                    prev.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View view) {
                            if (dayPage[0] > 0) {
                                dayPage[0] = dayPage[0] - 1;
                                refs[0].run();
                            }
                        }
                    });
                    pager.addView(prev, new LinearLayout.LayoutParams(dp(44.0f), dp(36.0f)));

                    TextView page = tv("第 " + (dayPage[0] + 1) + " / " + totalDays + " 天",
                            12.0f, BODY, false);
                    page.setGravity(Gravity.CENTER);
                    page.setAlpha(0.72f);
                    LinearLayout.LayoutParams pageLp = new LinearLayout.LayoutParams(0, dp(36.0f), 1.0f);
                    pageLp.leftMargin = dp(4.0f);
                    pageLp.rightMargin = dp(4.0f);
                    pager.addView(page, pageLp);

                    TextView next = tv("›", 20.0f, dayPage[0] < totalDays - 1 ? ACCENT : BODY, false);
                    next.setGravity(Gravity.CENTER);
                    next.setContentDescription("更早一天");
                    next.setEnabled(dayPage[0] < totalDays - 1);
                    next.setAlpha(dayPage[0] < totalDays - 1 ? 1.0f : 0.35f);
                    next.setBackground(ripple(0, 20.0f));
                    next.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View view) {
                            if (dayPage[0] < totalDays - 1) {
                                dayPage[0] = dayPage[0] + 1;
                                refs[0].run();
                            }
                        }
                    });
                    pager.addView(next, new LinearLayout.LayoutParams(dp(44.0f), dp(36.0f)));
                    footer.addView(pager);
                }
                clampScrollH(scroll, (endAt - startAt) * 47 + 2);
                scroll.scrollTo(0, 0);
            }
        };

        final Runnable clearHistory = new Runnable() {
            @Override public void run() {
                History.get(MainActivity.this).clear();
                dayPage[0] = 0;
                rawCount[0] = 0;
                items[0] = new java.util.ArrayList();
                sums[0] = new java.util.HashMap();
                refs[0].run();
            }
        };
        clearAction.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                autoReveal.smoothScrollTo(0, 0);
                confirmClearHistory(rawCount[0], clearHistory);
            }
        });

        final int[] downScrollY = {0};
        final float[] startX = {0};
        final float[] startY = {0};
        // 以按下点为锥顶：横向锥只翻页，纵向只滚动；进入一种后本次手势不再切换。
        final int[] gestureMode = {0}; // 0=未定，1=左右锥翻页，2=纵向滚动
        scroll.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, android.view.MotionEvent motionEvent) {
                int action = motionEvent.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    gestureMode[0] = 0;
                    startX[0] = motionEvent.getX();
                    startY[0] = motionEvent.getY();
                    downScrollY[0] = scroll.getScrollY();
                    return false;
                }
                if (gestureMode[0] == 0 && (action == android.view.MotionEvent.ACTION_MOVE
                        || action == android.view.MotionEvent.ACTION_UP)) {
                    float dx = motionEvent.getX() - startX[0];
                    float dy = motionEvent.getY() - startY[0];
                    float adx = Math.abs(dx);
                    float ady = Math.abs(dy);
                    if (adx > dp(8.0f) || ady > dp(8.0f)) {
                        if (adx > ady * 2.0f) {
                            gestureMode[0] = 1;
                            if (action != android.view.MotionEvent.ACTION_UP) {
                                // 进入左右翻页锥后，立刻取消 ScrollView 的纵向拖拽并消费后续事件。
                                scroll.scrollTo(scroll.getScrollX(), downScrollY[0]);
                                android.view.MotionEvent cancel = android.view.MotionEvent.obtain(motionEvent);
                                cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                                scroll.onTouchEvent(cancel);
                                cancel.recycle();
                                return true;
                            }
                        } else if (ady > adx * 1.2f) {
                            gestureMode[0] = 2;
                        }
                    }
                }
                // 只有抬起结算这一条翻页路径，不需要防重复翻页的额外状态。
                if (action == android.view.MotionEvent.ACTION_UP
                        && gestureMode[0] == 1 && items[0] != null) {
                    float dx = motionEvent.getX() - startX[0];
                    float dy = motionEvent.getY() - startY[0];
                    if (Math.abs(dx) >= dp(56.0f) && Math.abs(dx) > Math.abs(dy) * 2.0f) {
                        scroll.scrollTo(scroll.getScrollX(), downScrollY[0]);
                        int total = histDayCount(items[0]);
                        if (dx < 0.0f && dayPage[0] < total - 1) {
                            dayPage[0] = dayPage[0] + 1;
                            refs[0].run();
                        } else if (dx > 0.0f && dayPage[0] > 0) {
                            dayPage[0] = dayPage[0] - 1;
                            refs[0].run();
                        }
                    }
                }
                return gestureMode[0] == 1;
            }
        });

        final Runnable loader = new Runnable() {
            @Override public void run() {
                final Handler handler = new Handler(Looper.getMainLooper());
                final long started = SystemClock.uptimeMillis();
                final Runnable skeleton = new Runnable() {
                    @Override public void run() {
                        if (frame.getParent() != null) {
                            if (items[0] != null) return;
                            body.removeAllViews();
                            for (int i = 0; i < 3; i++) {
                                body.addView(histSkeletonRow(),
                                        new LinearLayout.LayoutParams(-1, dp(44.0f)));
                            }
                            clampScrollH(scroll, 162);
                        }
                    }
                };
                handler.postDelayed(skeleton, 120L);
                new Thread(new Runnable() {
                    @Override public void run() {
                        final List<HistRow> rows = History.get(MainActivity.this).recent(0);
                        // 正在免打扰时段里：补一条“进行中”的行，让用户当场就能看到
                        try {
                            Config qc = Config.load(MainActivity.this, null);
                            long qNow = System.currentTimeMillis();
                            long qe = Config.quietEndAt(qc, qNow);
                            if (qe > 0L) {
                                long savedStart = Settings.prefs(MainActivity.this).getLong("quietHistStart", 0L);
                                long qStart = savedStart > 0L ? savedStart : qe - History.quietSpanMs(qc);
                                HistRow qr = new HistRow();
                                qr.ts = qStart;
                                qr.label = "免打扰";
                                qr.status = "quiet";
                                qr.reason = "quiet_now";
                                qr.breakSec = (int) Math.max(0L, (qNow - qStart) / 1000L);
                                rows.add(qr);
                                java.util.Collections.sort(rows, new java.util.Comparator<HistRow>() {
                                    @Override public int compare(HistRow a, HistRow b) {
                                        return Long.compare(b.ts, a.ts);
                                    }
                                });
                            }
                        } catch (Throwable ignored) { }
                        final List its = histItems(rows);
                        final Map sm = histDaySums(rows);
                        final int todaySec = History.get(MainActivity.this).sumToday();
                        int realN = 0;
                        for (HistRow rr : rows) if (!"quiet".equals(rr.status)) realN++;
                        final int realCount = realN;
                        handler.post(new Runnable() {
                            @Override public void run() {
                                handler.removeCallbacks(skeleton);
                                if (frame.getParent() == null) return;
                                items[0] = its;
                                sums[0] = sm;
                                rawCount[0] = realCount;
                                long spent = SystemClock.uptimeMillis() - started;
                                if (spent < 120) {
                                    refs[0].run();
                                    return;
                                }
                                long wait = Math.max(0L, 280 - (spent - 120));
                                if (wait <= 0) {
                                    refs[0].run();
                                } else {
                                    handler.postDelayed(refs[0], wait);
                                }
                            }
                        });
                    }
                }).start();
            }
        };
        loader.run();

        overlayShowPage(frame, false, new Runnable() {
            @Override public void run() {
                render();
            }
        }, null);
    }

    /** 自动清理设置：周期 + 时间。 */
    private void openHistCleanPicker() {
        openHistCleanPicker(null);
    }

    private void openHistCleanPicker(final Runnable after) {
        Config cfg = edCfg();
        final int[] at = {((cfg.histAt % 1440) + 1440) % 1440};
        final int[] every = {cfg.histEvery};
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0x7A000000);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(24));
        cbg.setColor(CARD);
        card.setBackground(cbg);
        frame.addView(card, new FrameLayout.LayoutParams(
                Ui.dialogW(this, 0.86f, 400), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        card.addView(tv("自动清理", 17f, TITLE, true));
        final TextView sub = tv("", 12f, BODY, false);
        sub.setAlpha(0.75f);
        sub.setPadding(0, dp(4), 0, dp(12));
        card.addView(sub);

        final Runnable plan = new Runnable() {
            @Override public void run() {
                String s = every[0] == 0 ? "每天 " : "每 " + every[0] + " 天 ";
                sub.setText(s + histAtText(at[0]) + " 清空一次历史记录");
            }
        };
        plan.run();

        LinearLayout periodRow = new LinearLayout(this);
        periodRow.setOrientation(LinearLayout.HORIZONTAL);
        periodRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView periodLabel = tv("清理周期", 12f, BODY, false);
        periodLabel.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        periodRow.addView(periodLabel);
        final int[] days = {0, 7, 30, 90};
        final String[] dayTxt = {"每天", "7 天", "30 天", "90 天"};
        final TextView[] chips = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            boolean on = days[i] == every[0];
            TextView chip = tv(dayTxt[i], 12f, on ? ACCENT_ON : BODY, on);
            chip.setPadding(dp(FS_TINY), dp(6), dp(FS_TINY), dp(6));
            chip.setBackground(ripple(on ? ACCENT : CHIP, 12));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = dp(5);
            chip.setLayoutParams(lp);
            chips[i] = chip;
            chip.setOnClickListener(v -> {
                every[0] = days[idx];
                for (int k = 0; k < chips.length; k++) {
                    boolean sel = days[k] == every[0];
                    chips[k].setTextColor(sel ? ACCENT_ON : BODY);
                    chips[k].setTypeface(android.graphics.Typeface.DEFAULT, sel ? android.graphics.Typeface.BOLD : 0);
                    chips[k].setBackground(ripple(sel ? ACCENT : CHIP, 12));
                }
                plan.run();
            });
            periodRow.addView(chip);
        }
        card.addView(periodRow);

        final TextView[] value = new TextView[2];
        String[] labels = {"小时", "分钟"};
        int[] steps = {60, 5};
        for (int r = 0; r < 2; r++) {
            final int step = steps[r];
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));
            TextView label = tv(labels[r], 12f, BODY, false);
            label.setLayoutParams(new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(label);
            TextView minus = tv("−", 20f, ACCENT, true);
            minus.setGravity(Gravity.CENTER);
            minus.setBackground(circleBtn());
            TextView plus = tv("＋", 20f, ACCENT, true);
            plus.setGravity(Gravity.CENTER);
            plus.setBackground(circleBtn());
            TextView val = tv("00", 20f, TITLE, true);
            val.setGravity(Gravity.CENTER);
            val.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            value[r] = val;
            row.addView(minus, new LinearLayout.LayoutParams(dp(42), dp(38)));
            row.addView(val);
            row.addView(plus, new LinearLayout.LayoutParams(dp(42), dp(38)));
            final Runnable refresh = new Runnable() {
                @Override public void run() {
                    value[0].setText(histAtText(at[0]).substring(0, 2));
                    value[1].setText(histAtText(at[0]).substring(3));
                    plan.run();
                }
            };
            minus.setOnClickListener(v -> {
                at[0] = (((at[0] - step) % 1440) + 1440) % 1440;
                refresh.run();
            });
            plus.setOnClickListener(v -> {
                at[0] = (at[0] + step) % 1440;
                refresh.run();
            });
            card.addView(row);
        }
        value[0].setText(histAtText(at[0]).substring(0, 2));
        value[1].setText(histAtText(at[0]).substring(3));

        card.addView(divider());
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(FS_TINY), 0, 0);
        TextView cancel = tv("取消", 14f, BODY, false);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setMinHeight(dp(44.0f));
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(ripple(CHIP, 12));
        cancel.setOnClickListener(v -> overlayCloseTop());
        TextView save = tv("保存", 14f, ACCENT_ON, true);
        save.setPadding(dp(20), dp(8), dp(20), dp(8));
        save.setMinHeight(dp(44.0f));
        save.setGravity(Gravity.CENTER);
        save.setBackground(ripple(ACCENT, 12));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.leftMargin = dp(FS_TINY);
        save.setOnClickListener(v -> {
            put("histAt", at[0], "histEvery", every[0], "histAtDone", System.currentTimeMillis());
            overlayCloseTop();
            render();
            if (after != null) after.run();
        });
        btns.addView(cancel);
        btns.addView(save, slp);
        card.addView(btns);
        overlayShowPage(frame, false, null, "histat");
    }

    private static String histPlanText(Config config) {
        String str;
        if (config.histEvery <= 0) {
            str = "每天";
        } else {
            str = "每 " + config.histEvery + " 天";
        }
        return str + " " + histAtText(config.histAt);
    }

    /* JADX WARN: Failed to calculate best type for var: r0v3 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r0v3 Object, new type: com.eyecare.app.MainActivity
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r0v8 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r0v8 Object, new type: com.eyecare.app.MainActivity
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r11v5 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r11v5 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.calculateFromBounds(FixTypesVisitor.java:159)
    	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.setBestType(FixTypesVisitor.java:136)
    	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.deduceType(FixTypesVisitor.java:241)
    	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.tryDeduceTypes(FixTypesVisitor.java:224)
    	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.visit(FixTypesVisitor.java:94)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 6 more
     */
    /* JADX WARN: Failed to calculate best type for var: r11v5 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r11v5 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r11v8 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r11v8 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v12 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v12 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v13 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v13 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v14 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v14 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v15 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v15 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v19 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v19 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v20 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v20 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v21 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v21 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v28 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v28 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v29 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v29 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v30 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v30 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v31 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v31 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v32 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v32 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r1v33 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r1v33 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v10 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v10 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v19 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v19 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v20 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v20 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v21 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v21 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v22 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v22 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v28 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v28 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v29 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v29 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v30 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v30 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r2v9 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r2v9 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r3v11 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r3v11 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r3v14 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r3v14 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r3v15 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r3v15 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r3v16 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r3v16 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r3v26 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r3v26 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v20 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v20 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v21 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v21 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v22 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v22 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v23 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v23 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v24 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v24 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r4v25 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r4v25 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r5v14 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r5v14 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r5v15 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r5v15 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r6v11 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r6v11 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r6v8 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r6v8 Object, new type: android.graphics.Canvas
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r8v10 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r8v10 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r8v11 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r8v11 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r8v7 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r8v7 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r8v8 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r8v8 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /* JADX WARN: Failed to calculate best type for var: r8v9 Object
    jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r8v9 Object, new type: float
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.calculateFromBounds(TypeInferenceVisitor.java:147)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.setBestType(TypeInferenceVisitor.java:125)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.lambda$runTypePropagation$2(TypeInferenceVisitor.java:103)
    	at java.base/java.util.ArrayList.forEach(ArrayList.java:1596)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.runTypePropagation(TypeInferenceVisitor.java:103)
    	at jadx.core.dex.visitors.typeinference.TypeInferenceVisitor.visit(TypeInferenceVisitor.java:75)
    Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
    	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
    	... 7 more
     */
    /*  JADX ERROR: Types fix failed
        jadx.core.utils.exceptions.JadxRuntimeException: Type update failed for variable: r11v5 Object, new type: float
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:109)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:59)
        	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.tryPossibleTypes(FixTypesVisitor.java:186)
        	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.deduceType(FixTypesVisitor.java:245)
        	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.tryDeduceTypes(FixTypesVisitor.java:224)
        	at jadx.core.dex.visitors.typeinference.FixTypesVisitor.visit(FixTypesVisitor.java:94)
        Caused by: java.lang.NullPointerException: Cannot invoke "jadx.core.dex.instructions.args.InsnArg.getType()" because "arg" is null
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.verifyType(TypeUpdate.java:210)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.queueTypeUpdate(TypeUpdate.java:171)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.sameFirstArgListener(TypeUpdate.java:454)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.requestUpdate(TypeUpdate.java:310)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.runUpdate(TypeUpdate.java:124)
        	at jadx.core.dex.visitors.typeinference.TypeUpdate.apply(TypeUpdate.java:91)
        	... 5 more
        */
    /**
     * 提醒页缩略预览：整页按 76:169；拟真卡片按原图比例自适应宽度，
     * 竖图收窄到无左右留白，头图尽量控制在 300dp 高度预算内。
     */

    private int previewCardW() { return dp(168); }
    private int previewCardMinW() { return dp(120); }
    private int previewCardBodyH() { return dp(84); }
    private int previewCardMinH() { return dp(132); }
    private int previewCardMaxH() { return dp(300); }

    /**
     * 拟真预览卡：竖图收窄卡片，让头图在 300dp 高度预算内完整铺满；
     * 极端竖图允许卡片超过 300dp，避免再用 FIT_CENTER 留白。
     */
    private int[] previewCardSize(java.io.File file) {
        int body = previewCardBodyH();
        int w = previewCardW();
        int h = previewCardMinH();
        if (file != null && file.exists()) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), o);
            if (o.outWidth > 0 && o.outHeight > 0) {
                int maxHeader = previewCardMaxH() - body;
                if (o.outHeight > o.outWidth) {
                    int idealW = Math.round((float) maxHeader * o.outWidth / o.outHeight);
                    w = Math.max(previewCardMinW(), Math.min(previewCardW(), idealW));
                }
                int header = Math.max(dp(32),
                        Math.round((float) w * o.outHeight / o.outWidth));
                h = header + body;
            }
        }
        return new int[]{w, h};
    }

    /** 提醒页卡片里的缩小预览：背景图/纯色 + 数字 + 标题 + 文案，按 Config 的排版参数绘制。 */
    private FrameLayout reminderPreview(Config cfg, String bg, String bgName, String style) {
        FrameLayout box = new FrameLayout(this);
        boolean imageOnly = "image".equals(style);
        boolean isCard = !imageOnly && "card".equals(cfg.uiStyle);
        int maxH = dp(isLandscape() ? 110 : 154);
        int maxW = Math.min(dp(272), Math.max(dp(120), Ui.wPx(this) - Ui.gutter(this) * 2 - dp(56)));
        boolean hasImg = "img".equals(bg) && bgName != null && !bgName.isEmpty();
        java.io.File file = hasImg ? new java.io.File(BgStore.dir(this), bgName) : null;
        if (file != null && !file.exists()) hasImg = false;

        int w;
        int h;
        android.graphics.Bitmap cardBmp = null;
        if (imageOnly) {
            w = dp(168);
            h = dp(132);
            if (hasImg) {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), o);
                if (o.outWidth > 0 && o.outHeight > 0) {
                    float aspect = (float) o.outWidth / (float) o.outHeight;
                    int needH = Math.round((float) maxW / aspect);
                    int bw;
                    int bh;
                    if (needH > maxH) {
                        bw = Math.round((float) maxH * aspect);
                        bh = maxH;
                    } else {
                        bw = maxW;
                        bh = needH;
                    }
                    bw = Math.max(dp(44), Math.min(maxW, bw));
                    bh = Math.max(dp(44), Math.min(maxH, bh));
                    cardBmp = loadPreview(file, bw);
                    w = bw;
                    h = bh;
                }
            }
        } else if (isCard) {
            int[] cardSize = previewCardSize(file);
            w = cardSize[0];
            h = cardSize[1];
            if (hasImg) cardBmp = loadPreview(file, w);
        } else {
            h = maxH;
            w = Math.round((float) maxH * 76.0f / 169.0f);
        }
        box.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        GradientDrawable bgd = new GradientDrawable();
        bgd.setCornerRadius((float) dp(12.0f));
        bgd.setColor(SOFT);
        bgd.setStroke(Math.max(1, dp(1.0f)), DIVIDER);
        box.setBackground(bgd);

        if (!hasImg) {
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER);
            TextView plus = tv("+", 20.0f, BODY, false);
            plus.setGravity(Gravity.CENTER);
            TextView tip = tv("添加背景图", 11.0f, BODY, false);
            tip.setGravity(Gravity.CENTER);
            tip.setPadding(0, dp(2.0f), 0, 0);
            col.addView(plus);
            col.addView(tip);
            box.addView(col, new FrameLayout.LayoutParams(-1, -1));
            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openBgPage(); }
            });
            roundClip(box, 14.0f);
            return box;
        }

        if (imageOnly) {
            // 图片预览就是旧卡片预览：保留图片比例，只显示背景图，不加文字层。
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (cardBmp != null) iv.setImageBitmap(cardBmp);
            box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            roundClip(box, 14.0f);
            return box;
        }

        if (isCard) {
            buildCardPreview(box, cfg, cardBmp, w, h);
            roundClip(box, 14.0f);
            return box;
        }

        android.graphics.Bitmap composed = BgRender.compose(this, file, Config.fitOf(this, bgName, false), w, h);
        ImageView photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.FIT_XY);
        if (composed != null) photo.setImageBitmap(composed);
        box.addView(photo, new FrameLayout.LayoutParams(-1, -1));

        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66000000, 0x16000000, 0x16000000, 0xB0000000}));
        box.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
        roundClip(box, 14.0f);

        ImageView textLayer = new ImageView(this);
        textLayer.setTag("previewFullText");
        textLayer.setScaleType(ImageView.ScaleType.FIT_XY);
        textLayer.setImageBitmap(previewTextBitmap(cfg, w, h, false));
        box.addView(textLayer, new FrameLayout.LayoutParams(-1, -1));
        return box;
    }

    /** 标题/文案只刷新已显示的预览文字，不整页重建，避免输入框失焦和轮播跳位。 */
    private void refreshPreviewText() {
        if (previewCarousel != null) previewCarousel.refreshText();
    }

    /** 卡片样式下的拟真小卡：头图 + 标题/倒计时 + 文案 + 进度条。 */
    private void buildCardPreview(FrameLayout box, Config cfg,
                                  android.graphics.Bitmap bmp, int w, int h) {
        int surface = dark ? 0xFF1E2421 : 0xFFFFFFFF;
        int titleC = dark ? 0xFFEAF1EC : 0xFF1F2A24;
        int textC = dark ? 0xFFA9B5AE : 0xFF5A645E;
        int hintC = dark ? 0xFF8A958F : 0xFF7A847E;
        int track = dark ? 0xFF39423D : 0xFFDFE5E1;
        int accent = dark ? 0xFF5FBF8F : ACCENT;

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setColor(surface);
        cbg.setCornerRadius(dp(12));
        card.setBackground(cbg);

        int bodyH = previewCardBodyH();
        int headH = Math.max(dp(32), h - bodyH);
        FrameLayout header = new FrameLayout(this);
        header.setBackgroundColor(surface);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (bmp != null) iv.setImageBitmap(bmp);
        header.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        card.addView(header, new LinearLayout.LayoutParams(-1, headH));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(9), dp(7), dp(9), dp(7));
        card.addView(body, new LinearLayout.LayoutParams(-1, bodyH));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        String titleText = cfg.title == null || cfg.title.isEmpty()
                ? Config.DEF_TITLE : cfg.title;
        TextView title = tv(titleText, 9.0f, titleC, true);
        title.setTag("previewCardTitle");
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView num = tv(String.valueOf(Math.max(5, cfg.breakSec)), 10.0f, titleC, true);
        num.setIncludeFontPadding(false);
        LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(-2, -2);
        numLp.leftMargin = dp(4);
        titleRow.addView(num, numLp);
        TextView unit = tv("秒", 5.5f, textC, false);
        unit.setIncludeFontPadding(false);
        LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(-2, -2);
        unitLp.leftMargin = dp(1);
        unitLp.bottomMargin = dp(2);
        titleRow.addView(unit, unitLp);
        body.addView(titleRow);

        String msgText = cfg.message == null || cfg.message.isEmpty()
                ? Config.DEF_MESSAGE
                : cfg.message;
        TextView msg = tv(msgText, 6.5f, textC, false);
        msg.setTag("previewCardMsg");
        msg.setLineSpacing(dp(1), 1f);
        msg.setMaxLines(2);
        msg.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(-1, -2);
        msgLp.topMargin = dp(3);
        body.addView(msg, msgLp);

        LinearLayout barRow = new LinearLayout(this);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        barRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams barRowLp = new LinearLayout.LayoutParams(-1, -2);
        barRowLp.topMargin = dp(5);
        body.addView(barRow, barRowLp);

        FrameLayout bar = new FrameLayout(this);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(track);
        tbg.setCornerRadius(dp(1));
        bar.setBackground(tbg);
        View fill = new View(this);
        fill.setBackgroundColor(accent);
        bar.addView(fill, new FrameLayout.LayoutParams(
                Math.max(dp(8), Math.min(w, Math.round(w * 0.55f))), dp(2)));
        barRow.addView(bar, new LinearLayout.LayoutParams(0, dp(2), 1f));

        TextView hint = tv("双击关闭", 5.5f, hintC, false);
        hint.setMaxLines(1);
        hint.setTag("forceRestHint");
        if (cfg.forceRest) hint.setVisibility(View.GONE);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-2, -2);
        hintLp.leftMargin = dp(4);
        barRow.addView(hint, hintLp);

        box.addView(card, new FrameLayout.LayoutParams(-1, -1));
        // 拟真卡在深色背景上容易和舞台融在一起，加 1dp 描边提升边界可见性
        View edge = new View(this);
        GradientDrawable edgeBg = new GradientDrawable();
        edgeBg.setColor(0x00000000);
        edgeBg.setCornerRadius(dp(12));
        edgeBg.setStroke(dp(1), dark ? 0xFF50625A : 0xFFD7E0D9);
        edge.setBackground(edgeBg);
        edge.setClickable(false);
        edge.setFocusable(false);
        edge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(edge, new FrameLayout.LayoutParams(-1, -1));
    }

    /** 预览的文字层位图；darkText=true 用在浅色的默认背景上。 */
    private android.graphics.Bitmap previewTextBitmap(Config cfg, int w, int h, boolean darkText) {
        int ink = darkText ? TITLE : -1;
        int alpha = Math.round(Math.max(0.2f, Math.min(1.0f, (float) cfg.fullTextAlpha / 100.0f)) * 255.0f);
        float scale = Math.max(0.78f, Math.min(1.28f, (float) h / (float) dp(169.0f)));
        int innerW = Math.max(1, w - dp(6.0f));
        float density = getResources().getDisplayMetrics().scaledDensity;
        android.graphics.Bitmap textBmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(textBmp);
        if (cfg.fullDigit) {
            android.graphics.Paint p = new android.graphics.Paint(1);
            p.setColor(ink);
            p.setAlpha(alpha);
            p.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            p.setTextSize(21.0f * scale * density);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
            canvas.drawText(String.valueOf(Math.max(5, cfg.breakSec)),
                    (float) w * cfg.layNumX, cfg.layNumY * h - (fm.ascent + fm.descent) / 2.0f, p);
        }
        StaticLayout titleLay = (cfg.fullTitle && cfg.layTitleShown)
                ? previewLayout(cfg.title == null ? "" : cfg.title, 5.2f * scale, true, ink, alpha, innerW, density)
                : null;
        StaticLayout msgLay = (cfg.fullCaption && cfg.layMsgShown)
                ? previewLayout(cfg.message == null ? "" : cfg.message, 4.0f * scale, false, ink, alpha, innerW, density)
                : null;
        float titleY = cfg.layTitleY * h;
        float msgY = cfg.layMsgY * h;
        int titleH = titleLay == null ? 0 : titleLay.getHeight();
        int msgH = msgLay == null ? 0 : msgLay.getHeight();
        if (titleH > 0 && msgH > 0) {
            float gap = msgY - titleY;
            float need = (titleH + msgH) / 2.0f + dp(1.5f);
            if (need > gap) {
                float shift = (need - gap) / 2.0f;
                titleY -= shift;
                msgY += shift;
            }
        }
        if (msgH > 0) {
            float mid = msgH / 2.0f + msgY;
            float limit = h - dp(2.0f);
            if (mid > limit) {
                float d = mid - limit;
                titleY -= d;
                msgY -= d;
            }
        }
        if (titleH > 0) {
            float top = titleY - titleH / 2.0f;
            float minTop = dp(2.0f);
            if (top < minTop) {
                float d = minTop - top;
                titleY += d;
                msgY += d;
            }
        }
        drawPreviewLayout(canvas, titleLay, titleY, w, innerW);
        drawPreviewLayout(canvas, msgLay, msgY, w, innerW);
        return textBmp;
    }

    /** 轮播预览样式：拟真跟随真实样式（整页/卡片），图片只显示背景图。 */
    private static String previewStyleOf(Config cfg) {
        return cfg != null && "image".equals(cfg.previewStyle) ? "image" : "real";
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    /** 预览页尺寸（只探边界、不解码），与 reminderPreview 的取尺寸规则一致。 */
    private int[] previewSize(Config cfg, File file, String style) {
        int maxH = dp(isLandscape() ? 110 : 154);
        int maxW = Math.min(dp(272), Math.max(dp(120), Ui.wPx(this) - Ui.gutter(this) * 2 - dp(56)));
        int w;
        int h;
        boolean imageOnly = "image".equals(style);
        boolean isCard = !imageOnly && "card".equals(cfg.uiStyle);
        if (imageOnly) {
            w = dp(168);
            h = dp(132);
            if (file != null && file.exists()) {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(), o);
                if (o.outWidth > 0 && o.outHeight > 0) {
                    float aspect = (float) o.outWidth / (float) o.outHeight;
                    int needH = Math.round((float) maxW / aspect);
                    if (needH > maxH) {
                        w = Math.round((float) maxH * aspect);
                        h = maxH;
                    } else {
                        w = maxW;
                        h = needH;
                    }
                    w = Math.max(dp(44), Math.min(maxW, w));
                    h = Math.max(dp(44), Math.min(maxH, h));
                }
            }
        } else if (isCard) {
            int[] cardSize = previewCardSize(file);
            w = cardSize[0];
            h = cardSize[1];
        } else {
            h = maxH;
            w = Math.round((float) maxH * 76.0f / 169.0f);
        }
        return new int[]{w, h};
    }

    /** 轮播第 0 页：默认背景的预览。整页模式按真实提醒页绘制；卡片模式用细边框 + 居中「默认」。 */
    private FrameLayout defaultBgPreview(Config cfg, int w, int h, String style) {
        boolean isFull = "real".equals(style) && !"card".equals(cfg.uiStyle);
        FrameLayout box = new FrameLayout(this);
        box.setLayoutParams(new LinearLayout.LayoutParams(w, h));

        if (!isFull) {
            // 卡片/图片模式：页面自身就是那一圈外框（SOFT 底 + 1dp 描边），这里不再加内框，
            // 只居中放「默认」两个字。
            TextView label = tv("无背景", 15.0f, dark ? 0xCCFFFFFF : 0x8C000000, false);
            box.addView(label, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        } else {
            GradientDrawable bgd = new GradientDrawable();
            bgd.setCornerRadius((float) dp(12.0f));
            bgd.setColor(Color.parseColor(dark ? "#121218" : "#FDFBFF"));
            bgd.setStroke(Math.max(1, dp(1.0f)), DIVIDER);
            box.setBackground(bgd);
            ImageView textLayer = new ImageView(this);
            textLayer.setTag("previewFullTextDark");
            textLayer.setScaleType(ImageView.ScaleType.FIT_XY);
            textLayer.setImageBitmap(previewTextBitmap(cfg, w, h, !dark));
            box.addView(textLayer, new FrameLayout.LayoutParams(-1, -1));

            TextView badge = tv("无背景", 11.0f, -1, false);
            badge.setPadding(dp(6.0f), dp(2.0f), dp(6.0f), dp(2.0f));
            badge.setBackground(bg(dark ? 0x40FFFFFF : 0x66000000, 10.0f));
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2);
            blp.leftMargin = dp(8.0f);
            blp.topMargin = dp(8.0f);
            box.addView(badge, blp);
        }
        roundClip(box, 14.0f);
        return box;
    }

    /**
     * 提醒页预览的相册式轮播：主图居中、左右露出相邻图的一部分。
     * 页面按窗口懒加载（当前 ±2 张），远离的回收，避免 100 张背景一次性解码；
     * 滑动停稳后把停留的那张写成当前背景（默认页 = 纯色背景）。
     */
    private final class PreviewCarousel {
        private final Config cfg;
        private final String previewStyle;
        private final List<String> names = new ArrayList<String>();
        private final FrameLayout stage;
        private final CarouselScroll hsv;
        private boolean positioned;
        private final LinearLayout row;
        private final List<FrameLayout> pages = new ArrayList<FrameLayout>();
        private final int gap = dp(8);
        private final boolean hasPhotos;
        private int maxPageH;
        private int applied;
        private boolean defaultHidden;
        private final TextView hint;
        private final Runnable snapR = new Runnable() {
            @Override public void run() { snapTo(nearest(), true); }
        };

        PreviewCarousel(Config cfg, List<File> list, String curName, TextView hint,
                        String previewStyle) {
            this.cfg = cfg;
            this.previewStyle = previewStyle;
            this.hint = hint;
            names.add(null);
            for (int i = 0; i < list.size(); i++) names.add(list.get(i).getName());
            hasPhotos = !list.isEmpty();
            applied = 0;
            if ("img".equals(cfg.breakBg) && curName != null) {
                for (int i = 1; i < names.size(); i++) {
                    if (names.get(i).equals(curName)) {
                        applied = i;
                        break;
                    }
                }
            }

            stage = new FrameLayout(MainActivity.this);
            stage.setClipChildren(false);
            stage.setClipToPadding(false);
            GradientDrawable sbg = new GradientDrawable();
            sbg.setCornerRadius(dp(R_MINI));
            sbg.setColor(SOFT);
            stage.setBackground(sbg);

            hsv = new CarouselScroll(MainActivity.this);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.setVerticalScrollBarEnabled(false);
            hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            hsv.setClipToPadding(false);
            hsv.setClipChildren(false);
            hsv.setFillViewport(false);

            row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setClipChildren(false);

            for (int i = 0; i < names.size(); i++) {
                File f = i == 0 ? null : list.get(i - 1);
                // 卡片模式下默认页跟随第一张照片的长宽，整页模式仍是 76:169
                int[] sz = previewSize(cfg, i == 0 && applied > 0
                        ? list.get(applied - 1)
                        : (i == 0 && !list.isEmpty() ? list.get(0) : f), previewStyle);
                FrameLayout page = new FrameLayout(MainActivity.this);
                page.setClipChildren(false);
                GradientDrawable pg = new GradientDrawable();
                pg.setCornerRadius(dp(12));
                pg.setColor(SOFT);
                pg.setStroke(Math.max(1, dp(1)), DIVIDER);
                page.setBackground(pg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(sz[0], sz[1]);
                if (i < names.size() - 1) lp.rightMargin = gap;
                row.addView(page, lp);
                pages.add(page);
                maxPageH = Math.max(maxPageH, sz[1]);
            }

            // 条件显示：有照片且当前正在用照片时，默认页不进入轮播
            if (hasPhotos && "img".equals(cfg.breakBg)) {
                hideDefaultPage();
                if (applied == 0) applied = 1;
            }

            hsv.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            stage.addView(hsv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            hsv.setOnScrollChangeListener(new View.OnScrollChangeListener() {
                @Override public void onScrollChange(View v, int x, int y, int ox, int oy) {
                    updateVisuals();
                    ensureWindow(nearest());
                    previewNearName = names.get(nearest());
                    uiH.removeCallbacks(snapR);
                    uiH.postDelayed(snapR, 120);
                }
            });
        }

        /** 只刷新已物化页的文字；不重建页面，保留输入焦点与滚动位置。 */
        void refreshText() {
            for (int i = 0; i < pages.size(); i++) {
                FrameLayout p = pages.get(i);
                if (p.getChildCount() == 0) continue;
                TextView title = (TextView) p.findViewWithTag("previewCardTitle");
                if (title != null) {
                    title.setText(cfg.title == null || cfg.title.isEmpty()
                            ? Config.DEF_TITLE : cfg.title);
                }
                TextView msg = (TextView) p.findViewWithTag("previewCardMsg");
                if (msg != null) {
                    msg.setText(cfg.message == null || cfg.message.isEmpty()
                            ? Config.DEF_MESSAGE : cfg.message);
                }
                ImageView full = (ImageView) p.findViewWithTag("previewFullText");
                if (full != null && full.getWidth() > 0 && full.getHeight() > 0) {
                    full.setImageBitmap(previewTextBitmap(cfg, full.getWidth(), full.getHeight(), false));
                }
                ImageView fullDark = (ImageView) p.findViewWithTag("previewFullTextDark");
                if (fullDark != null && fullDark.getWidth() > 0 && fullDark.getHeight() > 0) {
                    fullDark.setImageBitmap(previewTextBitmap(cfg, fullDark.getWidth(), fullDark.getHeight(), true));
                }
            }
        }

        private void updateHint() {
            if (hint == null) return;
            String auto = Config.load(MainActivity.this, null).bgAuto;
            String v;
            if (!hasPhotos) {
                v = "无背景";
            } else if ("seq".equals(auto)) {
                v = "顺序，第 " + applied + " 张";
            } else if ("random".equals(auto)) {
                v = "随机";
            } else {
                v = "固定";
            }
            hint.setText("当前背景：" + v);
        }

        /** 首帧定位：测量前补左右留白，布局时直接滚到当前页，避免先显示占位块或第 0 页。 */
        private final class CarouselScroll extends HorizontalScrollView {
            private boolean paddingReady;
            private final GestureDetector gd;

            CarouselScroll(android.content.Context c) {
                super(c);
                gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                    @Override public boolean onDown(android.view.MotionEvent e) {
                        return true;
                    }

                    @Override public boolean onSingleTapUp(android.view.MotionEvent e) {
                        if (!positioned) return false;
                        int i = pageAt((int) (e.getX() + getScrollX()));
                        if (i >= 0) {
                            snapTo(i, true);
                            if (i > 0) openBgViewer(names.get(i));
                        }
                        return true;
                    }
                });
            }

            @Override public boolean onTouchEvent(android.view.MotionEvent e) {
                if (e.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                    requestDisallowInterceptTouchEvent(true);
                }
                gd.onTouchEvent(e);
                return super.onTouchEvent(e);
            }

            private int pageAt(int x) {
                for (int i = 0; i < pages.size(); i++) {
                    FrameLayout p = pages.get(i);
                    if (x >= p.getLeft() && x < p.getRight()) return i;
                }
                return -1;
            }

            @Override protected void onMeasure(int wSpec, int hSpec) {
                if (!paddingReady) {
                    int w = MeasureSpec.getSize(wSpec);
                    if (w > 0) {
                        paddingReady = true;
                        row.setPadding(w / 2, 0, w / 2, 0);
                    }
                }
                super.onMeasure(wSpec, hSpec);
            }

            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                if (!positioned && getWidth() > 0) {
                    positioned = true;
                    scrollTo(targetX(applied), 0);
                    updateVisuals();
                }
            }
        }

        /** 轮播舞台高度跟随当前卡片，拟真卡片长高/变矮时不被裁也不留大块空区。 */
        int stageHeight() { return pageH(applied); }

        private int pageH(int i) {
            if (i < 0 || i >= pages.size()) return Math.max(dp(132), maxPageH);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) pages.get(i).getLayoutParams();
            return Math.max(dp(132), lp.height);
        }

        private void applyStageHeight() {
            if (stage == null) return;
            ViewGroup.LayoutParams lp = stage.getLayoutParams();
            if (lp == null) return;
            int h = stageHeight();
            if (lp.height != h) {
                lp.height = h;
                stage.setLayoutParams(lp);
            }
        }

        /** 只改卡片预览里的“双击关闭”提示，保留轮播位置和输入焦点。 */
        void applyForceRest(boolean forceRest) {
            for (FrameLayout page : pages) {
                View v = page.findViewWithTag("forceRestHint");
                if (v != null) v.setVisibility(forceRest ? View.GONE : View.VISIBLE);
            }
        }

        FrameLayout build() {
            ensureWindow(applied);
            updateHint();
            hsv.post(new Runnable() {
                @Override public void run() {
                    if (!positioned && hsv.getWidth() > 0) {
                        positioned = true;
                        hsv.scrollTo(targetX(applied), 0);
                        updateVisuals();
                    }
                }
            });
            return stage;
        }

        /** 第 i 页中心在 row 内的 x（按页面宽度直接推算，不依赖布局是否已完成）。 */
        private int pageCenterX(int i) {
            int x = row.getPaddingLeft();
            for (int k = 0; k < i; k++) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) pages.get(k).getLayoutParams();
                x += lp.width + lp.rightMargin;
            }
            LinearLayout.LayoutParams li = (LinearLayout.LayoutParams) pages.get(i).getLayoutParams();
            return x + li.width / 2;
        }

        private int contentWidth() {
            int x = row.getPaddingLeft() + row.getPaddingRight();
            for (int k = 0; k < pages.size(); k++) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) pages.get(k).getLayoutParams();
                x += lp.width + lp.rightMargin;
            }
            return x;
        }

        private int targetX(int i) {
            int x = pageCenterX(i) - hsv.getWidth() / 2;
            int max = Math.max(0, contentWidth() - hsv.getWidth());
            if (x < 0) x = 0;
            if (x > max) x = max;
            return x;
        }

        private int nearest() {
            int start = defaultHidden ? 1 : 0;
            if (start >= pages.size()) start = pages.size() - 1;
            int center = hsv.getScrollX() + hsv.getWidth() / 2;
            int best = start;
            int bestD = Integer.MAX_VALUE;
            for (int i = start; i < pages.size(); i++) {
                int d = Math.abs(pageCenterX(i) - center);
                if (d < bestD) {
                    bestD = d;
                    best = i;
                }
            }
            return best;
        }

        private void snapTo(int i, boolean animate) {
            if (defaultHidden && i == 0) i = 1;
            if (i >= pages.size()) return;
            ensureWindow(i);
            int x = targetX(i);
            if (animate) hsv.smoothScrollTo(x, 0);
            else hsv.scrollTo(x, 0);
            apply(i);
        }

        private void apply(int i) {
            if (i == applied) return;
            applied = i;
            applyStageHeight();
            if (i == 0) {
                put("breakBg", "", "bgAuto", "");
            } else {
                put("bgCurrent", names.get(i), "breakBg", "img");
                if (!defaultHidden) {
                    hideDefaultPage();
                    hsv.post(new Runnable() {
                        @Override public void run() {
                            hsv.scrollTo(targetX(applied), 0);
                            updateVisuals();
                        }
                    });
                }
            }
            updateHint();
        }

        /** 隐藏默认页并把宽度归零，让居中/吸附按剩余页重新计算。 */
        private void hideDefaultPage() {
            if (defaultHidden || pages.isEmpty()) return;
            defaultHidden = true;
            FrameLayout d = pages.get(0);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) d.getLayoutParams();
            lp.width = 0;
            lp.rightMargin = 0;
            d.setLayoutParams(lp);
            d.setVisibility(View.GONE);
        }

        private void updateVisuals() {
            int center = hsv.getScrollX() + hsv.getWidth() / 2;
            int half = Math.max(1, hsv.getWidth() / 2);
            for (int i = 0; i < pages.size(); i++) {
                FrameLayout p = pages.get(i);
                float t = Math.abs(pageCenterX(i) - center) / (float) half;
                if (t > 1f) t = 1f;
                p.setAlpha(1f - 0.45f * t);
                float s = 1f - 0.06f * t;
                p.setScaleX(s);
                p.setScaleY(s);
            }
        }

        private void ensureWindow(int center) {
            int last = pages.size() - 1;
            for (int i = Math.max(0, center - 2); i <= Math.min(last, center + 2); i++) {
                materialize(i);
            }
            for (int i = 0; i <= last; i++) {
                if (Math.abs(i - center) > 4) recycle(i);
            }
        }

        private void materialize(int i) {
            if (i < 0 || i >= pages.size()) return;
            if (i == 0 && defaultHidden) return;
            FrameLayout p = pages.get(i);
            if (p.getChildCount() > 0) return;
            View pv;
            if (i == 0) {
                if (hasPhotos) {
                    boolean imageLike = "image".equals(previewStyle)
                            || ("real".equals(previewStyle) && "card".equals(cfg.uiStyle));
                    if (imageLike) {
                        LinearLayout.LayoutParams plp = (LinearLayout.LayoutParams) p.getLayoutParams();
                        pv = defaultBgPreview(cfg, plp.width, plp.height, previewStyle);
                    } else {
                        int mh = dp(isLandscape() ? 110 : 154);
                        pv = defaultBgPreview(cfg, Math.round(mh * 76.0f / 169.0f), mh,
                                previewStyle);
                    }
                } else {
                    pv = reminderPreview(cfg, "", "", previewStyle);
                }
            } else {
                pv = reminderPreview(cfg, "img", names.get(i), previewStyle);
            }
            p.addView(pv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }

        private void recycle(int i) {
            if (i < 0 || i >= pages.size()) return;
            FrameLayout p = pages.get(i);
            if (p.getChildCount() > 0) p.removeAllViews();
        }
    }

    private void addPreviewTick(FrameLayout parent) {
        ImageView tick = icon(R.drawable.ic_check, ACCENT_ON, 10.0f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(18.0f), dp(18.0f), 51);
        tick.setPadding(dp(4.0f), dp(4.0f), dp(4.0f), dp(4.0f));
        tick.setBackground(bg(ACCENT, 8.0f));
        tick.setTag("preview-tick");
        parent.addView(tick, lp);
    }

    /** 只更新单个格子的勾选角标，避免多选时重建整张网格。 */
    private void setPreviewTick(FrameLayout parent, boolean checked) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            if ("preview-tick".equals(parent.getChildAt(i).getTag())) {
                parent.removeViewAt(i);
            }
        }
        if (checked) addPreviewTick(parent);
    }

    private StaticLayout previewLayout(String str, float f, boolean z, int i, int i2, int i3, float f2) {
        if (str == null || str.isEmpty()) {
            return null;
        }
        TextPaint textPaint = new TextPaint(1);
        textPaint.setColor(i);
        textPaint.setAlpha(i2);
        textPaint.setTextSize(f * f2);
        textPaint.setTypeface(z ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return StaticLayout.Builder.obtain(str, 0, str.length(), textPaint, i3).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setLineSpacing(0.0f, 0.95f).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
    }

    private void drawPreviewLayout(Canvas canvas, StaticLayout staticLayout, float f, int i, int i2) {
        if (staticLayout == null) {
            return;
        }
        canvas.save();
        canvas.translate((i - i2) / 2.0f, f - (staticLayout.getHeight() / 2.0f));
        staticLayout.draw(canvas);
        canvas.restore();
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void clampScrollH(ScrollView scrollView, int i) {
        if (scrollView == null) {
            return;
        }
        // 历史页的日期/摘要行固定在滚动区外，预留其高度，避免弹窗总高度膨胀。
        int iMin = Math.min(dp(i), Math.round(Ui.hPx(this) * 0.76f) - dp(116.0f));
        ViewGroup.LayoutParams layoutParams = scrollView.getLayoutParams();
        if (layoutParams != null && layoutParams.height != iMin) {
            layoutParams.height = iMin;
            scrollView.setLayoutParams(layoutParams);
        }
    }

    /** 第 page 天的第一条/最后一条下标；page 从 0 开始，按列表倒序的自然日分组。 */
    private int[] histDayBounds(List list, int page) {
        int start = -1;
        int days = 0;
        String lastDay = null;
        for (int i = 0; i < list.size(); i++) {
            String day = Util.dayLabel(((HistItem) list.get(i)).r.ts);
            if (!day.equals(lastDay)) {
                if (days == page) start = i;
                if (days > page) return new int[]{start, i};
                days++;
                lastDay = day;
            }
        }
        return start >= 0 ? new int[]{start, list.size()} : new int[]{0, 0};
    }

    /** 历史里一共有多少个自然日，用于页码和分页终止。 */
    private int histDayCount(List list) {
        int days = 0;
        String lastDay = null;
        for (int i = 0; i < list.size(); i++) {
            String day = Util.dayLabel(((HistItem) list.get(i)).r.ts);
            if (!day.equals(lastDay)) {
                days++;
                lastDay = day;
            }
        }
        return days;
    }

    private int histStatusColor(HistRow histRow) {
        if ("failed".equals(histRow.status)) {
            return Color.parseColor("#C0504D");
        }
        if (histRow.earlyExit) {
            return Color.parseColor("#C08A28");
        }
        if ("quiet".equals(histRow.status)) {
            return Color.parseColor("#7C8AB0");
        }
        return "skipped".equals(histRow.status) ? this.BODY : this.ACCENT;
    }

    private static final class HistItem {
        int count;
        long firstTs;
        HistRow r;
        boolean so;

        private HistItem() {
            this.count = 1;
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private List<HistItem> histItems(List<HistRow> list) {
        ArrayList arrayList = new ArrayList();
        for (HistRow histRow : list) {
            boolean z = "skipped".equals(histRow.status) && "screen_off".equals(histRow.reason);
            if (z && !arrayList.isEmpty()) {
                HistItem histItem = (HistItem) arrayList.get(arrayList.size() - 1);
                if (histItem.so && Util.dayLabel(histItem.r.ts).equals(Util.dayLabel(histRow.ts))) {
                    histItem.count++;
                    histItem.firstTs = histRow.ts;
                    continue;
                }
            }
            HistItem histItem2 = new HistItem();
            histItem2.r = histRow;
            histItem2.so = z;
            histItem2.firstTs = histRow.ts;
            arrayList.add(histItem2);
        }
        return arrayList;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private Map<String, int[]> histDaySums(List<HistRow> list) {
        HashMap map = new HashMap();
        for (HistRow histRow : list) {
            if ("quiet".equals(histRow.status)) continue;
            String strDayLabel = Util.dayLabel(histRow.ts);
            int[] iArr = (int[]) map.get(strDayLabel);
            if (iArr == null) {
                iArr = new int[2];
                map.put(strDayLabel, iArr);
            }
            iArr[0] = iArr[0] + 1;
            if (histRow.breakSec > 0) {
                iArr[1] = iArr[1] + histRow.breakSec;
            }
        }
        return map;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private String daySummary(Map<String, int[]> map, String str) {
        int[] iArr;
        String str2 = "";
        if (map == null || (iArr = map.get(str)) == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(iArr[0]);
        sb.append(" 次");
        if (iArr[1] > 0) {
            str2 = "，休息 " + Util.durBrief(iArr[1]);
        }
        sb.append(str2);
        return sb.toString();
    }

    /* JADX INFO: Access modifiers changed from: private */
    private View histDayHead(String str, String str2) {
        FrameLayout dayHead = new FrameLayout(this);
        dayHead.setPadding(0, dp(2.0f), 0, dp(6.0f));
        TextView dayView = tv(str, 13.5f, this.BODY, false);
        dayView.setAlpha(0.8f);
        dayHead.addView(dayView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL));
        if (str2 != null && str2.length() > 0) {
            TextView sumView = tv(str2.trim(), 13.5f, this.BODY, false);
            sumView.setAlpha(0.55f);
            sumView.setGravity(Gravity.END);
            sumView.setSingleLine(true);
            dayHead.addView(sumView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL));
        }
        return dayHead;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private View histRow(HistItem histItem, boolean z, boolean z2) {
        HistRow histRow = histItem.r;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(0);
        row.setGravity(16);

        TextView time = tv(Util.hm(histRow.ts), 13.0f, this.BODY, false);
        time.setAlpha(0.72f);
        time.setFontFeatureSettings("tnum");
        time.setGravity(5);
        LinearLayout.LayoutParams timeLp = new LinearLayout.LayoutParams(dp(40.0f), -2);
        timeLp.rightMargin = dp(10.0f);
        row.addView(time, timeLp);

        String title;
        if (histItem.count > 1) {
            title = "熄屏跳过 ×" + histItem.count;
        } else if (histRow.pkg != null && histRow.pkg.length() > 0) {
            String stored = histRow.label;
            title = (stored != null && !stored.isEmpty()) ? stored : Util.appLabel(this, histRow.pkg);
        } else {
            title = histRow.tailText();
        }
        TextView name = tv(title, 16.0f, this.TITLE, false);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1.0f));

        String tag = histTag(histItem);
        if (tag != null && (tag.equals(title)
                || ("跳过".equals(tag) && title.startsWith("熄屏跳过")))) {
            tag = null;
        }
        if (tag != null) {
            int tagColor = histStatusColor(histRow);
            boolean done = "完成".equals(tag);
            int ink = done ? OK : tagColor;
            TextView tagView = tv(tag, 11.0f, ink, false);
            tagView.setPadding(dp(6.0f), dp(2.0f), dp(6.0f), dp(2.0f));
            tagView.setBackground(bg((ink & 0x00FFFFFF) | 0x1F000000, 6.0f));
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(-2, -2);
            tagLp.leftMargin = dp(8.0f);
            row.addView(tagView, tagLp);
        }

        String dur = histDur(histItem);
        if (dur != null) {
            TextView durView = tv(dur, 13.0f, this.BODY, false);
            durView.setAlpha(0.75f);
            durView.setFontFeatureSettings("tnum");
            LinearLayout.LayoutParams durLp = new LinearLayout.LayoutParams(-2, -2);
            durLp.leftMargin = dp(10.0f);
            row.addView(durView, durLp);
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(1);
        row.setMinimumHeight(dp(46.0f));
        wrap.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (!z2) {
            View line = new View(this);
            line.setBackgroundColor(this.DIVIDER);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1.0f)));
            lineLp.leftMargin = dp(50.0f);
            wrap.addView(line, lineLp);
        }
        return wrap;
    }

    private String histTag(HistItem item) {
        HistRow r = item.r;
        if (item.count > 1) {
            return "跳过";
        }
        if ("failed".equals(r.status)) {
            return "失败";
        }
        if ("fallback".equals(r.mode)) {
            return "降级";
        }
        if (r.earlyExit) {
            return "提前结束";
        }
        if ("quiet".equals(r.status)) {
            return r.tailText();
        }
        if ("skipped".equals(r.status)) {
            return r.tailText() == null ? "跳过" : r.tailText();
        }
        if ("notify".equals(r.mode)) {
            return "通知提醒";
        }
        if ("ok".equals(r.status) && r.breakSec > 0 && !r.earlyExit) {
            return "完成";
        }
        return null;
    }

    private String histDur(HistItem item) {
        HistRow r = item.r;
        if (item.count > 1) {
            return Util.hm(item.firstTs) + "–" + Util.hm(r.ts);
        }
        if ("quiet".equals(r.status)) {
            return "quiet_now".equals(r.reason) ? "进行中" : Util.durBrief(r.breakSec);
        }
        return r.breakSec > 0 ? Util.durBrief(r.breakSec) : null;
    }

    private class HistRail extends View {
        private final int dotColor;
        private final boolean first;
        private final boolean last;

        HistRail(int i, boolean z, boolean z2) {
            super(MainActivity.this);
            this.dotColor = i;
            this.first = z;
            this.last = z2;
        }

        @Override // android.view.View
        protected void onDraw(Canvas canvas) {
            Canvas canvas2;
            float width = getWidth() / 2.0f;
            float height = getHeight() / 2.0f;
            float f = this.first ? height : 0.0f;
            float height2 = this.last ? height : getHeight();
            if (height2 - f > 0.5f) {
                Paint paint = new Paint(1);
                paint.setColor(MainActivity.this.DIVIDER);
                paint.setStrokeWidth(Math.max(1, MainActivity.this.dp(1.0f)));
                canvas2 = canvas;
                canvas2.drawLine(width, f, width, height2, paint);
            } else {
                canvas2 = canvas;
            }
            Paint paint2 = new Paint(1);
            paint2.setStyle(Paint.Style.FILL);
            paint2.setColor(this.dotColor);
            canvas2.drawCircle(width, height, MainActivity.this.dp(3.0f), paint2);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private View histSkeletonRow() {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        View view = new View(this);
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setShape(1);
        gradientDrawable.setColor(this.TRACK);
        view.setBackground(gradientDrawable);
        view.setAlpha(0.6f);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(dp(6.0f), dp(6.0f));
        layoutParams.leftMargin = dp(4.0f);
        layoutParams.rightMargin = dp(14.0f);
        linearLayout.addView(view, layoutParams);
        View view2 = new View(this);
        GradientDrawable gradientDrawable2 = new GradientDrawable();
        gradientDrawable2.setCornerRadius(dp(8.0f));
        gradientDrawable2.setColor(this.TRACK);
        view2.setBackground(gradientDrawable2);
        view2.setAlpha(0.6f);
        linearLayout.addView(view2, new LinearLayout.LayoutParams(dp(120.0f), dp(12.0f)));
        return linearLayout;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private View histEmpty() {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(1);
        linearLayout.setGravity(1);
        linearLayout.setPadding(0, dp(44.0f), 0, dp(30.0f));
        linearLayout.addView(tv("还没有休息记录", 17.0f, this.TITLE, true));
        TextView textViewTv = tv("休息完成后会出现在这里", 12.0f, this.BODY, false);
        textViewTv.setAlpha(0.75f);
        textViewTv.setPadding(0, dp(6.0f), 0, 0);
        linearLayout.addView(textViewTv);
        return linearLayout;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void confirmClearHistory(int i, final Runnable runnable) {
        FrameLayout frameLayout = new FrameLayout(this);
        frameLayout.setBackgroundColor(SCRIM);
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(1);
        linearLayout.setPadding(dp(16.0f), dp(16.0f), dp(16.0f), dp(14.0f));
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setCornerRadius(dp(24.0f));
        gradientDrawable.setColor(this.CARD);
        gradientDrawable.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        linearLayout.setBackground(gradientDrawable);
        linearLayout.addView(tv("清空历史记录？", 17.0f, this.TITLE, true));
        TextView textViewTv = tv("共 " + i + " 条记录会被删除，不能撤销。", 12.0f, this.BODY, false);
        textViewTv.setAlpha(0.8f);
        textViewTv.setPadding(0, dp(6.0f), 0, 0);
        linearLayout.addView(textViewTv);
        LinearLayout linearLayout2 = new LinearLayout(this);
        linearLayout2.setOrientation(0);
        linearLayout2.setGravity(8388613);
        linearLayout2.setPadding(0, dp(14.0f), 0, 0);
        TextView textViewTv2 = tv("取消", 14.0f, this.BODY, false);
        textViewTv2.setPadding(dp(16.0f), dp(8.0f), dp(16.0f), dp(8.0f));
        textViewTv2.setMinHeight(dp(44.0f));
        textViewTv2.setGravity(Gravity.CENTER);
        textViewTv2.setBackground(ripple(this.CHIP, 12.0f));
        textViewTv2.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.256
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.overlayCloseTop();
            }
        });
        linearLayout2.addView(textViewTv2);
        TextView textViewTv3 = tv("清空", 14.0f, this.ACCENT_ON, true);
        textViewTv3.setPadding(dp(20.0f), dp(8.0f), dp(20.0f), dp(8.0f));
        textViewTv3.setMinHeight(dp(44.0f));
        textViewTv3.setGravity(Gravity.CENTER);
        textViewTv3.setBackground(ripple(this.dark ? DANGER_ON_DARK : DANGER, 12.0f));
        if (this.dark) {
            textViewTv3.setTextColor(-13954030);
        }
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-2, -2);
        layoutParams.leftMargin = dp(8.0f);
        textViewTv3.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.257
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.overlayCloseTop();
                History.get(MainActivity.this).clear();
                Runnable runnable2 = runnable;
                if (runnable2 != null) {
                    runnable2.run();
                }
            }
        });
        linearLayout2.addView(textViewTv3, layoutParams);
        linearLayout.addView(linearLayout2);
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.258
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
            }
        });
        frameLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.259
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.overlayCloseTop();
            }
        });
        frameLayout.addView(linearLayout, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.86f, 400.0f), -2, 17));
        overlayShowPage(frameLayout, false, null);
    }

    private static final class PermState {
        Permissions.St a11y;
        Permissions.St alarm;
        Permissions.St battery;
        Permissions.St listener;
        boolean mediaNeeds;
        int miss;
        Permissions.St notif;
        Permissions.St overlay;
        boolean overlayNeeds;
        Permissions.St usage;

        private PermState() {
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private static boolean samePerm(PermState permState, PermState permState2) {
        return permState != null && permState2 != null && permState.miss == permState2.miss && permState.overlayNeeds == permState2.overlayNeeds && permState.mediaNeeds == permState2.mediaNeeds && permState.notif.state == permState2.notif.state && permState.overlay.state == permState2.overlay.state && permState.a11y.state == permState2.a11y.state && permState.usage.state == permState2.usage.state && permState.listener.state == permState2.listener.state && permState.battery.state == permState2.battery.state && permState.alarm.state == permState2.alarm.state;
    }

    private void schedulePermRecheck(int i, int i2) {
        this.uiH.removeCallbacks(this.permRecheck);
        this.permRecheckLeft = Math.max(1, i2);
        this.uiH.postDelayed(this.permRecheck, i);
    }

    /* JADX INFO: Access modifiers changed from: private */
    private PermState permState(Config config) {
        PermState permState = new PermState();
        permState.notif = Permissions.notifSt(this);
        permState.overlay = Permissions.overlaySt(this);
        permState.a11y = Permissions.a11ySt(this);
        permState.usage = Permissions.usageSt(this);
        permState.listener = Permissions.listenerSt(this);
        permState.battery = Permissions.batterySt(this);
        permState.alarm = Permissions.alarmSt(this);
        permState.overlayNeeds = !"notify".equals(config.mode);
        permState.mediaNeeds = config.pauseMedia && !"notify".equals(config.mode);
        int i = !permState.notif.ok() ? 1 : 0;
        if (permState.overlayNeeds && !permState.overlay.ok()) {
            i++;
        }
        if (!permState.a11y.ok() && !permState.usage.ok()) {
            i++;
        }
        if (permState.mediaNeeds && !permState.listener.ok()) {
            i++;
        }
        permState.miss = i;
        return permState;
    }

    private void addPermRows(LinearLayout linearLayout, PermState permState, boolean z) {
        ArrayList<Object[]> arrayList = new ArrayList();
        if (!z || !permState.notif.ok()) {
            arrayList.add(new Object[]{"允许通知", permState.notif, "notif"});
        }
        if ((permState.overlayNeeds || !z) && (!z || !permState.overlay.ok())) {
            arrayList.add(new Object[]{"悬浮窗", permState.overlay, "overlay"});
        }
        if (!z || !permState.a11y.ok()) {
            arrayList.add(new Object[]{"无障碍", permState.a11y, "a11y"});
        }
        if (!z || !permState.usage.ok()) {
            arrayList.add(new Object[]{"应用使用情况", permState.usage, "usage"});
        }
        if ((permState.mediaNeeds || !z) && (!z || !permState.listener.ok())) {
            arrayList.add(new Object[]{"通知使用权", permState.listener, "listener"});
        }
        if (!permState.alarm.ok()) {
            arrayList.add(new Object[]{"精确闹钟", permState.alarm, "alarm"});
        }
        arrayList.add(new Object[]{"允许后台高耗电", permState.battery, "battery"});
        Collections.sort(arrayList, new Comparator<Object[]>() { // from class: com.eyecare.app.MainActivity.260
            @Override // java.util.Comparator
            public int compare(Object[] objArr, Object[] objArr2) {
                return ((String) objArr[0]).length() - ((String) objArr2[0]).length();
            }
        });
        for (Object[] objArr : arrayList) {
            linearLayout.addView(permRow((String) objArr[0], (Permissions.St) objArr[1], (String) objArr[2]));
        }
        if (Permissions.restrictedBlocks(this)) {
            linearLayout.addView(restrictedRow());
        }
        linearLayout.addView(keeperRow());
    }

    private LinearLayout restrictedRow() {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(1);
        linearLayout.setPadding(0, dp(8.0f), 0, dp(3.0f));
        linearLayout.addView(tv("开关是灰的？先允许「受限制的设置」", 12.0f, Color.parseColor("#C08A28"), true));
        linearLayout.addView(tv("应用信息 → 右上角三个点 → 允许受限制的设置（点这里去）", 11.0f, this.BODY, false));
        pressable(linearLayout);
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.261
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                try {
                    MainActivity mainActivity = MainActivity.this;
                    mainActivity.startActivity(Permissions.appInfoIntent(mainActivity));
                } catch (Throwable unused) {
                    Toast.makeText(MainActivity.this, "打不开应用信息，请到「设置」里搜索", 0).show();
                }
            }
        });
        return linearLayout;
    }

    private LinearLayout keeperRow() {
        CharSequence charSequence;
        int color;
        CharSequence charSequence2;
        boolean zHasPerm = A11yKeeper.hasPerm(this);
        boolean zSwitchOn = A11yKeeper.switchOn(this);
        LinearLayout linearLayout = new LinearLayout(this);
        boolean z = false;
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        linearLayout.setPadding(0, dp(8.0f), 0, dp(8.0f));
        LinearLayout linearLayout2 = new LinearLayout(this);
        linearLayout2.setOrientation(1);
        linearLayout2.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayout2.addView(tv("自动恢复无障碍", 14.0f, this.TITLE, false));
        if (!zHasPerm) {
            charSequence = "Shizuku 授权后自动保持";
        } else if (!zSwitchOn) {
            charSequence = "关闭后不再自动写回";
        } else {
            charSequence = "系统关闭时自动重开";
        }
        linearLayout2.addView(tv(charSequence, 11.0f, this.BODY, false));
        linearLayout.addView(linearLayout2);
        if (!zHasPerm) {
            color = Color.parseColor("#C0504D");
            charSequence2 = "需授权";
        } else if (zSwitchOn) {
            color = this.ACCENT;
            charSequence2 = "已开启";
        } else {
            color = Color.parseColor("#8A8A8A");
            charSequence2 = "已关闭";
        }
        if (zHasPerm && zSwitchOn) {
            z = true;
        }
        linearLayout.addView(tv(charSequence2, 12.0f, color, z));
        pressable(linearLayout);
        linearLayout.setOnClickListener(new AnonymousClass262(zHasPerm));
        return linearLayout;
    }

    /* JADX INFO: renamed from: com.eyecare.app.MainActivity$262, reason: invalid class name */
    class AnonymousClass262 implements View.OnClickListener {
        final /* synthetic */ boolean val$perm;

        AnonymousClass262(boolean z) {
            this.val$perm = z;
        }

        @Override // android.view.View.OnClickListener
        public void onClick(View view) {
            if (!this.val$perm) {
                if (Shz.available()) {
                    if (Shz.granted()) {
                        Toast.makeText(MainActivity.this, "正在用 Shizuku 写入权限…", 0).show();
                        Shz.grantSecure(MainActivity.this, new Runnable() { // from class: com.eyecare.app.MainActivity.262.1
                            @Override // java.lang.Runnable
                            public void run() {
                                String str;
                                MainActivity mainActivity = MainActivity.this;
                                if (A11yKeeper.hasPerm(MainActivity.this)) {
                                    str = "已授权，可以自动恢复了";
                                } else {
                                    str = "写入失败，点一下重试";
                                }
                                Toast.makeText(mainActivity, str, 0).show();
                                MainActivity.this.render();
                            }
                        });
                        return;
                    } else {
                        Shz.request(MainActivity.this, new Runnable() { // from class: com.eyecare.app.MainActivity.262.2
                            @Override // java.lang.Runnable
                            public void run() {
                                if (Shz.granted()) {
                                    Shz.grantSecure(MainActivity.this, new Runnable() { // from class: com.eyecare.app.MainActivity.262.2.1
                                        @Override // java.lang.Runnable
                                        public void run() {
                                            MainActivity.this.render();
                                        }
                                    });
                                } else {
                                    Toast.makeText(MainActivity.this, "还没授权，再点一次试试", 0).show();
                                }
                                MainActivity.this.render();
                            }
                        });
                        return;
                    }
                }
                String strCommand = A11yKeeper.command(MainActivity.this);
                try {
                    ((ClipboardManager) MainActivity.this.getSystemService("clipboard")).setPrimaryClip(ClipData.newPlainText("adb", strCommand));
                    Toast.makeText(MainActivity.this, "命令已复制，电脑执行一次", 0).show();
                    return;
                } catch (Throwable unused) {
                    Toast.makeText(MainActivity.this, strCommand, 1).show();
                    return;
                }
            }
            boolean z = Config.load(MainActivity.this, null).autoRestoreA11y;
            Settings.put(MainActivity.this, "autoRestoreA11y", Boolean.valueOf(!z));
            if (!z) {
                A11yKeeper.tickAsync(MainActivity.this);
                Toast.makeText(MainActivity.this, "开关被关会自动打开", 0).show();
            }
            MainActivity.this.render();
        }
    }

    private LinearLayout permRow(String str, boolean z, String str2) {
        return permRow(str, Permissions.plain(z), str2);
    }

    private LinearLayout wideButton(String str, final Runnable runnable) {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(17);
        linearLayout.setPadding(dp(12.0f), dp(12.0f), dp(12.0f), dp(12.0f));
        linearLayout.setBackground(ripple(this.SOFT, 12.0f));
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(-1, -2);
        layoutParams.topMargin = dp(14.0f);
        linearLayout.setLayoutParams(layoutParams);
        TextView textViewTv = tv(str, 14.0f, this.ACCENT, false);
        textViewTv.setGravity(17);
        linearLayout.addView(textViewTv);
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.263
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                runnable.run();
            }
        });
        return linearLayout;
    }

    private LinearLayout resetRow(String str, final Runnable runnable) {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(8388613);
        linearLayout.setPadding(0, dp(8.0f), 0, 0);
        TextView textViewTv = tv(str, 11.0f, this.BODY, false);
        textViewTv.setPadding(dp(FS_TINY), dp(8.0f), dp(FS_TINY), dp(8.0f));
        textViewTv.setBackground(ripple(this.CHIP, 8.0f));
        textViewTv.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.264
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                runnable.run();
                MainActivity.this.toastSaved("已恢复默认");
                MainActivity.this.render();
            }
        });
        linearLayout.addView(textViewTv);
        return linearLayout;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void toastSaved(String str) {
        Toast.makeText(this, str, 0).show();
    }

    private String permDesc(String str) {
        if ("notif".equals(str)) {
            return "到点提醒依赖此权限";
        }
        if ("overlay".equals(str)) {
            return "全屏提醒需覆盖其他应用";
        }
        if ("a11y".equals(str)) {
            return "用于判断前台应用";
        }
        if ("usage".equals(str)) {
            return "统计前台应用与用眼时长";
        }
        if ("listener".equals(str)) {
            return "休息时暂停媒体播放";
        }
        if ("battery".equals(str)) {
            return "防止后台计时被中断";
        }
        if ("alarm".equals(str)) {
            return "保证提醒准点触发";
        }
        return null;
    }

    private LinearLayout permRow(String str, Permissions.St st, final String str2) {
        int color;
        CharSequence charSequence;
        final int i = st.state;
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        linearLayout.setPadding(0, dp(8.0f), 0, dp(8.0f));
        LinearLayout linearLayout2 = new LinearLayout(this);
        linearLayout2.setOrientation(1);
        linearLayout2.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayout2.addView(tv(str, 14.0f, this.TITLE, false));
        String strPermDesc = (i == 1 || st.why == null || st.why.length() <= 0) ? permDesc(str2) : st.why;
        if (strPermDesc != null && strPermDesc.length() > 0) {
            linearLayout2.addView(tv(strPermDesc, 11.0f, this.BODY, false));
        }
        linearLayout.addView(linearLayout2);
        if (i == 1) {
            color = this.ACCENT;
            charSequence = "已开启";
        } else if (i == 2) {
            color = Color.parseColor("#C08A28");
            charSequence = "未连上";
        } else if (i == 3) {
            color = Color.parseColor("#C0504D");
            charSequence = "被系统限制";
        } else if (i == 4) {
            color = Color.parseColor("#C08A28");
            charSequence = "去设置";
        } else if (i == 5) {
            color = Color.parseColor("#C08A28");
            charSequence = "已去设置";
        } else {
            color = Color.parseColor("#C0504D");
            charSequence = "未开启";
        }
        linearLayout.addView(tv(charSequence, 12.0f, color, i == 1));
        pressable(linearLayout);
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.265
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                String str3;
                List<Intent> listChain = Permissions.chain(MainActivity.this, str2);
                for (int i2 = 0; i2 < listChain.size(); i2++) {
                    try {
                        MainActivity.this.startActivity(listChain.get(i2));
                        if ("battery".equals(str2)) {
                            getSharedPreferences("eyecare", Context.MODE_PRIVATE).edit()
                                    .putBoolean("batteryWentSettings", true).apply();
                        }
                        if ("a11y".equals(str2)) {
                            if (i == 2) {
                                str3 = "把开关关掉再打开，可强制重连";
                            } else {
                                str3 = "开关在「已下载的服务」里";
                            }
                        } else if ("usage".equals(str2)) {
                            str3 = "打开这个开关";
                        } else if ("notif".equals(str2)) {
                            str3 = Permissions.notifJumpToChannel(MainActivity.this) ? "打开这个通知渠道的开关" : "打开「允许通知」";
                        } else {
                            str3 = null;
                        }
                        if (str3 != null) {
                            Toast.makeText(MainActivity.this, str3, 0).show();
                            return;
                        }
                        return;
                    } catch (Throwable unused) {
                    }
                }
                Toast.makeText(MainActivity.this, "打不开设置，请手动开", 0).show();
            }
        });
        return linearLayout;
    }

    private Drawable tickCircle(boolean z) {
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setShape(1);
        if (z) {
            gradientDrawable.setColor(this.ACCENT);
            return gradientDrawable;
        }
        gradientDrawable.setColor(0);
        gradientDrawable.setStroke(dp(1.4f), this.DIVIDER);
        return gradientDrawable;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void applyTick(ImageView imageView, boolean z) {
        imageView.setBackground(tickCircle(z));
        if (z) {
            Drawable drawable = getResources().getDrawable(R.drawable.ic_check, getTheme());
            if (drawable != null) {
                Drawable drawableMutate = drawable.mutate();
                drawableMutate.setTint(this.ACCENT_ON);
                imageView.setImageDrawable(drawableMutate);
            }
            imageView.setPadding(dp(4.0f), dp(4.0f), dp(4.0f), dp(4.0f));
            return;
        }
        imageView.setImageDrawable(null);
    }

    private static boolean lookLikeStore(String str, String str2) {
        String lowerCase = "";
        String lowerCase2 = str == null ? "" : str.toLowerCase();
        if (str2 != null) {
            lowerCase = str2.toLowerCase();
        }
        for (String str3 : NOT_GAME_PKG) {
            if (lowerCase2.startsWith(str3)) {
                return true;
            }
        }
        for (String str4 : NOT_GAME_KW) {
            String lowerCase3 = str4.toLowerCase();
            if (lowerCase2.contains(lowerCase3) || lowerCase.contains(lowerCase3)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasGameEngine(ApplicationInfo applicationInfo) {
        if (applicationInfo != null && applicationInfo.nativeLibraryDir != null) {
            try {
                String[] list = new File(applicationInfo.nativeLibraryDir).list();
                if (list != null && list.length != 0) {
                    boolean z = false;
                    boolean z2 = false;
                    boolean z3 = false;
                    boolean z4 = false;
                    boolean z5 = false;
                    boolean z6 = false;
                    for (String str : list) {
                        if (str != null) {
                            String lowerCase = str.toLowerCase();
                            if (lowerCase.equals("libunity.so")) {
                                z = true;
                            } else if (lowerCase.equals("libil2cpp.so")) {
                                z2 = true;
                            } else if (lowerCase.startsWith("libmonobdwgc")) {
                                z3 = true;
                            } else if (lowerCase.startsWith("libcocos2d")) {
                                z4 = true;
                            } else if (lowerCase.startsWith("libgodot")) {
                                z5 = true;
                            } else if (lowerCase.startsWith("libue4") || lowerCase.startsWith("libue5") || lowerCase.startsWith("libunreal")) {
                                z6 = true;
                            }
                        }
                    }
                    return (z && (z2 || z3)) || z4 || z5 || z6;
                }
            } catch (Throwable unused) {
            }
        }
        return false;
    }

    private static boolean isGameApp(ApplicationInfo applicationInfo, String str) {
        if (applicationInfo == null) {
            return false;
        }
        String lowerCase = applicationInfo.packageName == null ? "" : applicationInfo.packageName.toLowerCase();
        if (str == null) {
            str = "";
        }
        if (lookLikeStore(lowerCase, str)) {
            return false;
        }
        try {
            int i = applicationInfo.category;
            if (i != -1 && i != 0) {
                return false;
            }
        } catch (Throwable unused) {
        }
        try {
            if ((applicationInfo.flags & 33554432) != 0) {
                return true;
            }
        } catch (Throwable unused2) {
        }
        try {
            if (applicationInfo.category == 0) {
                return true;
            }
        } catch (Throwable unused3) {
        }
        for (String str2 : GAME_PKG_PREFIX) {
            if (lowerCase.startsWith(str2)) {
                return true;
            }
        }
        for (String str3 : GAME_PKG_KW) {
            if (lowerCase.contains(str3)) {
                return true;
            }
        }
        if (lowerCase.endsWith(".game") || lowerCase.endsWith(".games")) {
            return true;
        }
        String lowerCase2 = str.toLowerCase();
        for (String str4 : GAME_LABEL_EN) {
            if (lowerCase2.contains(str4)) {
                return true;
            }
        }
        if (str.endsWith("游戏")) {
            return true;
        }
        for (String str5 : GAME_LABEL_KW) {
            if (str.contains(str5)) {
                return true;
            }
        }
        return hasGameEngine(applicationInfo);
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void chipState(TextView textView, boolean z) {
        if (textView == null) {
            return;
        }
        textView.setBackground(ripple(z ? this.ACCENT : this.CHIP, 12.0f));
        textView.setTextColor(z ? this.ACCENT_ON : this.BODY);
    }

    private View wlTile(final String str) {
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        linearLayout.setPadding(dp(FS_TINY), dp(8.0f), dp(FS_TINY), dp(8.0f));
        linearLayout.setBackground(ripple(this.CHIP, 12.0f));
        ImageView imageView = new ImageView(this);
        int iDp = dp(24.0f);
        imageView.setLayoutParams(new LinearLayout.LayoutParams(iDp, iDp));
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        roundClip(imageView, 6.0f);
        Drawable applicationIcon = appIconCache.get(str);
        if (applicationIcon == null) {
            try {
                applicationIcon = getPackageManager().getApplicationIcon(str);
            } catch (Throwable unused) {
            }
            appIconCache.put(str, applicationIcon);
        }
        if (applicationIcon != null) {
            imageView.setImageDrawable(applicationIcon);
        }
        linearLayout.addView(imageView);
        TextView textViewTv = tv(Util.appLabel(this, str), 12.0f, this.TITLE, false);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParams.leftMargin = dp(8.0f);
        layoutParams.rightMargin = dp(4.0f);
        textViewTv.setSingleLine(true);
        textViewTv.setEllipsize(TextUtils.TruncateAt.END);
        linearLayout.addView(textViewTv, layoutParams);
        TextView textViewTv2 = tv("×", 14.0f, this.BODY, false);
        textViewTv2.setAlpha(0.55f);
        linearLayout.addView(textViewTv2);
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.266
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                HashSet hashSet = new HashSet(Config.load(MainActivity.this, null).whitelist);
                hashSet.remove(str);
                MainActivity.this.put("whitelist", hashSet);
                MainActivity.this.render();
            }
        });
        return linearLayout;
    }

    /* JADX INFO: Access modifiers changed from: private */
    public View appRow(PackageManager packageManager, String str, final String str2, boolean z, final Set<String> set, final Runnable runnable) {
        final LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(0);
        linearLayout.setGravity(16);
        linearLayout.setPadding(dp(FS_TINY), dp(8.0f), dp(FS_TINY), dp(8.0f));
        ImageView imageView = new ImageView(this);
        int iDp = dp(32.0f);
        imageView.setLayoutParams(new LinearLayout.LayoutParams(iDp, iDp));
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        roundClip(imageView, 8.0f);
        Drawable applicationIcon = appIconCache.get(str2);
        if (applicationIcon == null) {
            try {
                applicationIcon = packageManager.getApplicationIcon(str2);
            } catch (Throwable unused) {
            }
            appIconCache.put(str2, applicationIcon);
        }
        if (applicationIcon != null) {
            imageView.setImageDrawable(applicationIcon);
        }
        linearLayout.addView(imageView);
        LinearLayout linearLayout2 = new LinearLayout(this);
        linearLayout2.setOrientation(1);
        LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(0, -2, 1.0f);
        layoutParams.leftMargin = dp(12.0f);
        layoutParams.rightMargin = dp(8.0f);
        linearLayout.addView(linearLayout2, layoutParams);
        final TextView textViewTv = tv(str, 14.0f, this.TITLE, false);
        textViewTv.setSingleLine(true);
        textViewTv.setEllipsize(TextUtils.TruncateAt.END);
        linearLayout2.addView(textViewTv);
        if (z && !str2.equals(str)) {
            TextView textViewTv2 = tv(str2, 11.0f, this.BODY, false);
            textViewTv2.setAlpha(0.52f);
            textViewTv2.setSingleLine(true);
            textViewTv2.setEllipsize(TextUtils.TruncateAt.END);
            linearLayout2.addView(textViewTv2);
        }
        final ImageView imageView2 = new ImageView(this);
        int iDp2 = dp(21.0f);
        imageView2.setLayoutParams(new LinearLayout.LayoutParams(iDp2, iDp2));
        linearLayout.addView(imageView2);
        final Runnable runnable2 = new Runnable() { // from class: com.eyecare.app.MainActivity.267
            @Override // java.lang.Runnable
            public void run() {
                int i;
                boolean zContains = set.contains(str2);
                MainActivity.this.applyTick(imageView2, zContains);
                LinearLayout linearLayout3 = linearLayout;
                MainActivity mainActivity = MainActivity.this;
                if (zContains) {
                    i = (mainActivity.ACCENT & 16777215) | (MainActivity.this.dark ? 570425344 : 402653184);
                } else {
                    i = 0;
                }
                linearLayout3.setBackground(mainActivity.ripple(i, 12.0f));
                textViewTv.setTypeface(null, zContains ? 1 : 0);
            }
        };
        runnable2.run();
        linearLayout.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.268
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                if (set.contains(str2)) {
                    set.remove(str2);
                } else {
                    set.add(str2);
                }
                runnable2.run();
                Runnable runnable3 = runnable;
                if (runnable3 != null) {
                    runnable3.run();
                }
            }
        });
        return linearLayout;
    }

    /**
     * 常用应用榜单（包名 -> 打扰强度顺序），只读常量表。
     *
     * 采用「静态内部类持有者」延迟初始化：首次调用 {@link #commonRank()} 时
     * 由 JVM 类初始化机制保证只构建一次，天然线程安全，无需 volatile 或加锁。
     */
    private static final class CommonRankHolder {
        static final Map<String, Integer> RANK = buildCommonRank();
    }

    private static Map<String, Integer> buildCommonRank() {
        HashMap<String, Integer> map = new HashMap<>();
        for (int i = 0; i < COMMON_PKGS.length; i++) {
            if (!map.containsKey(COMMON_PKGS[i])) {
                map.put(COMMON_PKGS[i], Integer.valueOf(i));
            }
        }
        return java.util.Collections.unmodifiableMap(map);
    }

    private static Map<String, Integer> commonRank() {
        return CommonRankHolder.RANK;
    }

    private static int commonCount(AppTable appTable) {
        Map<String, Integer> mapCommonRank = commonRank();
        Iterator<String> it = appTable.pkg.iterator();
        int i = 0;
        while (it.hasNext()) {
            if (mapCommonRank.containsKey(it.next())) {
                i++;
            }
        }
        return i;
    }

    /**
     * 应用列表的“可见应用”集合：与 {@link #collectApps} 完全同一套筛选
     * （有启动入口 或 出现在桌面 launcher 查询里）。
     *
     * 不能把 getInstalledPackages 的全部包名当作签名：隐私空间/多开里的应用
     * 可能“装在 user 0、但桌面上不可见”，包名集合不变，签名也就不会变，
     * 移出隐私空间后列表永远不刷新（只有卸载重装本应用才恢复）。
     */
    private static java.util.LinkedHashMap<String, ApplicationInfo> visibleApps(PackageManager pm) {
        java.util.LinkedHashMap<String, ApplicationInfo> map = new java.util.LinkedHashMap<>();
        try {
            java.util.List<ApplicationInfo> inst = pm.getInstalledApplications(0);
            if (inst != null) {
                for (ApplicationInfo ai : inst) {
                    if (ai != null && ai.packageName != null
                            && pm.getLaunchIntentForPackage(ai.packageName) != null) {
                        map.put(ai.packageName, ai);
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        try {
            java.util.List<ResolveInfo> launchers = pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            if (launchers != null) {
                for (ResolveInfo ri : launchers) {
                    ApplicationInfo ai = ri.activityInfo == null ? null : ri.activityInfo.applicationInfo;
                    if (ai != null && ai.packageName != null && !map.containsKey(ai.packageName)) {
                        map.put(ai.packageName, ai);
                    }
                }
            }
        } catch (Throwable ignore) {
        }
        return map;
    }

    /* JADX INFO: Access modifiers changed from: private */
    private static String installedSignature(PackageManager packageManager) {
        try {
            java.util.List<String> names = new java.util.ArrayList<>(visibleApps(packageManager).keySet());
            Collections.sort(names);
            StringBuilder sb = new StringBuilder();
            for (String n : names) {
                sb.append(n);
                sb.append('\n');
            }
            byte[] bArrDigest = MessageDigest.getInstance("MD5").digest(sb.toString().getBytes("UTF-8"));
            StringBuilder sb2 = new StringBuilder();
            for (byte b : bArrDigest) {
                sb2.append(String.format("%02x", Byte.valueOf(b)));
            }
            return sb2.toString();
        } catch (Throwable unused) {
            return "";
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private File appCacheFile() {
        return new File(getFilesDir(), APP_CACHE_FILE);
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void saveAppCache(final AppTable appTable) {
        new Thread(new Runnable() { // from class: com.eyecare.app.MainActivity.269
            @Override // java.lang.Runnable
            public void run() {
                try {
                    JSONObject jSONObject = new JSONObject();
                    jSONObject.put("v", 1);
                    jSONObject.put("at", System.currentTimeMillis());
                    jSONObject.put("sig", appTable.sig == null ? "" : appTable.sig);
                    JSONArray jSONArray = new JSONArray();
                    for (int i = 0; i < appTable.pkg.size(); i++) {
                        JSONObject jSONObject2 = new JSONObject();
                        jSONObject2.put("p", appTable.pkg.get(i));
                        jSONObject2.put("l", appTable.label.get(i));
                        jSONObject2.put("s", appTable.sys.get(i));
                        jSONObject2.put("g", appTable.game.get(i));
                        jSONArray.put(jSONObject2);
                    }
                    jSONObject.put("apps", jSONArray);
                    FileOutputStream fileOutputStream = new FileOutputStream(MainActivity.this.appCacheFile());
                    fileOutputStream.write(jSONObject.toString().getBytes("UTF-8"));
                    fileOutputStream.close();
                } catch (Throwable unused) {
                }
            }
        }).start();
    }

    private AppTable loadAppCache() {
        try {
            File fileAppCacheFile = appCacheFile();
            if (!fileAppCacheFile.exists()) {
                return null;
            }
            long jCurrentTimeMillis = System.currentTimeMillis() - fileAppCacheFile.lastModified();
            if (jCurrentTimeMillis >= 0 && jCurrentTimeMillis <= APP_CACHE_MS) {
                int length = (int) fileAppCacheFile.length();
                byte[] bArr = new byte[length];
                FileInputStream fileInputStream = new FileInputStream(fileAppCacheFile);
                int i = 0;
                while (i < length) {
                    int i2 = fileInputStream.read(bArr, i, length - i);
                    if (i2 <= 0) {
                        break;
                    }
                    i += i2;
                }
                fileInputStream.close();
                JSONObject jSONObject = new JSONObject(new String(bArr, 0, i, "UTF-8"));
                JSONArray jSONArrayOptJSONArray = jSONObject.optJSONArray("apps");
                if (jSONArrayOptJSONArray != null && jSONArrayOptJSONArray.length() != 0) {
                    AppTable appTable = new AppTable();
                    appTable.sig = jSONObject.optString("sig", "");
                    for (int i3 = 0; i3 < jSONArrayOptJSONArray.length(); i3++) {
                        JSONObject jSONObjectOptJSONObject = jSONArrayOptJSONArray.optJSONObject(i3);
                        if (jSONObjectOptJSONObject != null) {
                            String strOptString = jSONObjectOptJSONObject.optString("p", "");
                            if (strOptString.length() != 0) {
                                String strOptString2 = jSONObjectOptJSONObject.optString("l", strOptString);
                                boolean zOptBoolean = jSONObjectOptJSONObject.optBoolean("s", false);
                                boolean zOptBoolean2 = jSONObjectOptJSONObject.optBoolean("g", false);
                                appTable.pkg.add(strOptString);
                                appTable.label.add(strOptString2);
                                appTable.sys.add(Boolean.valueOf(zOptBoolean));
                                appTable.game.add(Boolean.valueOf(zOptBoolean2));
                                Integer num = appTable.labelCnt.get(strOptString2);
                                appTable.labelCnt.put(strOptString2, Integer.valueOf(num == null ? 1 : num.intValue() + 1));
                                if (zOptBoolean) {
                                    appTable.totalSys++;
                                }
                                if (zOptBoolean2) {
                                    appTable.totalGame++;
                                }
                            }
                        }
                    }
                    if (appTable.pkg.isEmpty()) {
                        return null;
                    }
                    appTable.totalAll = appTable.pkg.size();
                    appTable.totalCommon = commonCount(appTable);
                    return appTable;
                }
            }
        } catch (Throwable unused) {
        }
        return null;
    }

    private static final String APP_CACHE_FILE = "apps_cache.json";
    private static final long APP_CACHE_MS = 604800000;
    private static final String[] GAME_PKG_PREFIX = {"com.mihoyo", "com.hoyoverse", "com.hypergryph", "com.lilith", "com.papegames", "com.pwrd", "com.ztgame", "com.smilegate", "com.netmarble", "com.supercell", "com.mojang", "com.roblox", "com.epicgames", "com.king.", "com.playrix", "com.outfit7", "com.gameloft", "com.garena", "com.moonton", "com.miniclip", "com.tencent.tmgp", "com.netease.games", "com.netease.gp", "com.netease.moba", "com.netease.dwrg", "com.netease.mrzh", "com.netease.onmyoji", "com.netease.ko", "com.netease.ma75", "com.netease.pm02", "com.netease.zs"};
    private static final String[] GAME_PKG_KW = {"tmgp", "jkchess", "lolm", "sgame", "qqgame", "dnfm", "pubgm", "wefly", "cfm", "mihoyo", "hypergryph", "kgs.", "supercell", "miniclip", "roblox", "garena", "moonton", "lilith", "funplus", "centurygame", "yoozoo", "nxgame", "4399", "bilibili.game", "netease.games", "wizard", "konami", "kuro.games", "cloudgame", "pixelcave", "ygomobile", "garymb", "vrelnir", "darkestdungeon", "courseoftemptation", "dungeon", "quest", "roguelike", "tycoon", "arcade", "mahjong", "poker", "sudoku", "zombie", "survival", "racing", "drift", "moba"};
    private static final String[] GAME_LABEL_EN = {"dungeon", "quest", "roguelike", "tycoon", "arcade", "mahjong", "poker", "sudoku", "zombie", "survival", "racing", "game", "rpg"};
    private static final String[] NOT_GAME_KW = {"游戏中心", "游戏盒", "游戏大厅", "游戏助手", "游戏市场", "游戏商店", "商店", "应用市场", "市场", "中心", "启动器", "模拟器", "加速器", "盒子", "助手", "桌面", "皮肤", "壁纸", "工具", "词典", "单词", "背单词", "学习", "笔记", "翻译", "办公", "文档", "计算器", "日历", "天气", "输入法", "银行", "支付", "购物", "地图", "相机", "相册", "记账", "邮箱", "浏览器", "扫描", "识图", "课程", "题库", "考研", "四六级", "小说", "阅读", "社区", "论坛", "街区", "解压", "压缩", "安装", "乐园", "盖世", "qooapp", "emuera", "flclash", "for android", "launcher", "store", "market", "center", "gamebox", "emulator", "winlator", "steam", "accelerator", "toolbox", "home", "smarthome", "dictionary", "learn", "study", "translate", "office", "notes", "reader", "novel", "book", "read", "proxy", "vpn"};
    private static final String[] NOT_GAME_PKG = {"com.jiongji", "com.youdao", "com.eusoft", "com.baicizhan", "com.huaci", "com.netease.edu", "com.zuoyebang", "com.yuanfudao", "com.xiaoyuan"};
    private static final String[] GAME_LABEL_KW = {"手游", "大作战", "之战", "争霸", "斗地主", "麻将", "消消乐", "自走棋", "传奇", "三国", "西游", "塔防", "跑酷", "音游", "俄罗斯方块", "数独", "炉石", "王者荣耀", "和平精英", "穿越火线", "地下城", "阴阳师", "明日方舟", "原神", "崩坏", "第五人格", "部落冲突", "皇室战争", "荒野乱斗", "使命召唤", "英雄联盟", "金铲铲", "吃鸡", "绝地求生", "魔兽", "星际争霸", "节奏大师", "铲铲", "像素洞穴", "鸣潮", "游戏王", "地牢", "洞穴", "地下城与勇士"};
    private static final String[] COMMON_PKGS = {"com.ss.android.ugc.aweme", "com.smile.gifmaker", "com.ss.android.ugc.aweme.lite", "com.kuaishou.nebula", "com.ss.android.ugc.live", "com.sup.android.superb", "com.tencent.weishi", "com.zhiliaoapp.musically", "tv.danmaku.bili", "com.tencent.qqlive", "com.qiyi.video", "com.youku.phone", "com.hunantv.imgo.activity", "com.ss.android.article.video", "com.cmcc.cmvideo", "com.sohu.sohuvideo", "com.pplive.androidphone", "com.duowan.kiwi", "com.huya.huyu", "air.tv.douyu.android", "com.google.android.youtube", "com.dragon.read", "com.qq.reader", "com.qidian.QDReader", "com.tencent.weread", "com.duokan.reader", "com.shuqi.controller", "com.jjwxc.reader", "com.netease.cloudmusic", "com.tencent.qqmusic", "com.kugou.android", "cn.kuwo.player", "com.kuwo.player", "com.ximalaya.ting.android", "com.luna.music", "com.qingting.fm", "com.tencent.karaoke", "com.changba", "com.sina.weibo", "com.tencent.mm", "com.tencent.mobileqq", "com.xingin.xhs", "com.zhihu.android", "com.douban.frodo", "com.baidu.tieba", "com.immomo.momo", "cn.soulapp.android", "com.p1.mobile.putong", "com.hpbr.bosszhipin", "com.tencent.tim", "org.telegram.messenger", "com.whatsapp", "com.instagram.android", "com.facebook.katana", "com.twitter.android", "com.discord", "com.reddit.frontpage", "com.linkedin.android", "com.ss.android.article.news", "com.ss.android.article.lite", "com.tencent.news", "com.netease.newsreader.activity", "com.sina.news", "com.ifeng.news2", "com.sohu.newsclient", "com.jifen.qukan", "com.peopledailychina.activity", "com.hupu.games", "com.dongqiudi.news", "com.tencent.qqsports", "com.taobao.taobao", "com.tmall.wireless", "com.jingdong.app.mall", "com.xunmeng.pinduoduo", "com.taobao.idlefish", "com.achievo.vipshop", "com.shizhuang.duapp", "com.alibaba.wireless", "com.suning.mobile.ebuy", "com.anjuke.android.app", "com.lianjia.beike", "com.kaola", "com.taobao.litetao", "com.microsoft.emmx", "com.fiveplay", "com.pwrd.steam.esports", "com.netease.gl", "com.max.xiaoheihe", "com.taptap", "com.m4399.gamecenter", "com.netease.uu", "com.qeeyou.app.accelerator", "com.valvesoftware.android.steam.community", "com.eg.android.AlipayGphone", "com.tencent.mtt", "com.UCMobile", "com.quark.browser", "com.baidu.searchbox", "com.android.chrome", "com.xunlei.downloadprovider", "com.baidu.netdisk", "com.alicloud.databox", "com.autonavi.minimap", "com.baidu.BaiduMap", "com.tencent.map", "com.sankuai.meituan", "me.ele", "com.dianping.v1", "ctrip.android.view", "com.MobileTicket", "com.taobao.trip", "com.sdu.didi.psnger", "com.tencent.wework", "com.alibaba.android.rimet"};

    /** 应用表缓存有效时长：30 分钟 */
    private static final long APP_TABLE_MS = 30 * 60 * 1000L;
    private static AppTable appTableCache;
    private static long appTableAt;

    private static final class AppTable {
        final List<Boolean> game;
        final List<String> label;
        final HashMap<String, Integer> labelCnt;
        final List<String> pkg;
        String sig;
        final List<Boolean> sys;
        int totalAll;
        int totalCommon;
        int totalGame;
        int totalSys;

        private AppTable() {
            this.pkg = new ArrayList();
            this.label = new ArrayList();
            this.sys = new ArrayList();
            this.game = new ArrayList();
            this.labelCnt = new HashMap<>();
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private AppTable collectApps(PackageManager pm) {
        AppTable t = new AppTable();
        java.util.LinkedHashMap<String, ApplicationInfo> map = visibleApps(pm);
        final java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);
        java.util.List<ApplicationInfo> apps = new java.util.ArrayList<>(map.values());
        java.util.Collections.sort(apps, (a, b) -> {
            String la = String.valueOf(pm.getApplicationLabel(a));
            String lb = String.valueOf(pm.getApplicationLabel(b));
            int r = coll.compare(la, lb);
            return r != 0 ? r : a.packageName.compareToIgnoreCase(b.packageName);
        });
        for (ApplicationInfo ai : apps) {
            String pkg = ai.packageName;
            String label = String.valueOf(pm.getApplicationLabel(ai));
            boolean sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean game = isGameApp(ai, label);
            t.pkg.add(pkg);
            t.label.add(label);
            t.sys.add(sys);
            t.game.add(game);
            t.labelCnt.put(label, t.labelCnt.containsKey(label) ? t.labelCnt.get(label) + 1 : 1);
            t.totalAll++;
            if (game) t.totalGame++;
            if (sys) t.totalSys++;
            if (commonRank().containsKey(pkg)) t.totalCommon++;
        }
        return t;
    }

    private void showAppSkeletons(LinearLayout linearLayout) {
        boolean z = this.dark;
        int i = z ? -13882824 : -2961189;
        int i2 = z ? -12961467 : -2171672;
        for (int i3 = 0; i3 < 8; i3++) {
            LinearLayout linearLayout2 = new LinearLayout(this);
            linearLayout2.setOrientation(0);
            linearLayout2.setGravity(16);
            linearLayout2.setPadding(0, dp(FS_TINY), 0, dp(FS_TINY));
            View view = new View(this);
            view.setBackground(bg(i2, 8.0f));
            linearLayout2.addView(view, new LinearLayout.LayoutParams(dp(32.0f), dp(32.0f)));
            View view2 = new View(this);
            view2.setBackground(bg(i, 8.0f));
            LinearLayout.LayoutParams layoutParams = new LinearLayout.LayoutParams(dp(((i3 % 2) * 24) + 108), dp(14.0f));
            layoutParams.leftMargin = dp(FS_TINY);
            linearLayout2.addView(view2, layoutParams);
            linearLayout.addView(linearLayout2, new LinearLayout.LayoutParams(-1, -2));
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    private void openQuietPage() {
        FrameLayout frameLayout = new FrameLayout(this);
        frameLayout.setBackgroundColor(SCRIM);
        LinearLayout linearLayout = new LinearLayout(this);
        linearLayout.setOrientation(1);
        linearLayout.setPadding(dp(16.0f), dp(14.0f), dp(16.0f), dp(12.0f));
        GradientDrawable gradientDrawable = new GradientDrawable();
        gradientDrawable.setCornerRadius(dp(24.0f));
        gradientDrawable.setColor(this.CARD);
        gradientDrawable.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        linearLayout.setBackground(gradientDrawable);
        frameLayout.addView(linearLayout, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));
        LinearLayout linearLayout2 = new LinearLayout(this);
        linearLayout2.setOrientation(0);
        linearLayout2.setGravity(16);
        TextView textViewTv = tv("免打扰", 17.0f, this.TITLE, true);
        textViewTv.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        linearLayout2.addView(textViewTv);
        FrameLayout quietDone = new FrameLayout(this);
        quietDone.setContentDescription("关闭");
        quietDone.setBackground(ripple(0x00000000, 22.0f));
        quietDone.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.271
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.overlayCloseTop();
            }
        });
        ImageView quietDoneIcon = icon(R.drawable.ic_close, this.BODY, 24.0f);
        quietDone.addView(quietDoneIcon, new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), Gravity.CENTER));
        LinearLayout.LayoutParams quietDoneLp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        quietDoneLp.leftMargin = dp(8.0f);
        linearLayout2.addView(quietDone, quietDoneLp);
        linearLayout.addView(linearLayout2);
        Config configLoad = Config.load(this, null);
        final TextView textViewTv3 = tv(quietStatusText(configLoad), 12.0f, this.ACCENT, false);
        applyQuietStatus(textViewTv3, configLoad);
        LinearLayout linearLayout3 = new LinearLayout(this);
        linearLayout3.setOrientation(1);
        linearLayout3.setBackground(bg(this.SOFT, 16.0f));
        linearLayout3.setPadding(dp(14.0f), dp(2.0f), dp(14.0f), dp(4.0f));
        linearLayout.addView(linearLayout3);
        LinearLayout linearLayout4 = new LinearLayout(this);
        linearLayout4.setOrientation(0);
        linearLayout4.setGravity(16);
        linearLayout4.setPadding(0, dp(8.0f), 0, dp(8.0f));
        linearLayout4.setMinimumHeight(dp(48.0f));
        LinearLayout heroCol = new LinearLayout(this);
        heroCol.setOrientation(0);
        heroCol.setGravity(16);
        heroCol.addView(tv("时段", 14.0f, this.TITLE, true));
        textViewTv3.setSingleLine(true);
        textViewTv3.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textViewTv3.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(0, -2, 1.0f);
        statusLp.leftMargin = dp(8.0f);
        heroCol.addView(textViewTv3, statusLp);
        linearLayout4.addView(heroCol, new LinearLayout.LayoutParams(0, -2, 1.0f));
        final EyeSwitch eyeSwitchSw = sw("免打扰时段开关", configLoad.quietOn, new CompoundButton.OnCheckedChangeListener() { // from class: com.eyecare.app.MainActivity.272
            @Override // android.widget.CompoundButton.OnCheckedChangeListener
            public void onCheckedChanged(CompoundButton compoundButton, boolean z) {
                MainActivity.this.put("quietOn", Boolean.valueOf(z));
                MainActivity.this.applyQuietSchedule();
                applyQuietStatus(textViewTv3, Config.load(MainActivity.this, null));
            }
        });
        linearLayout4.addView(eyeSwitchSw);
        linearLayout3.addView(linearLayout4);
        final QuietScheduleLayout quietScheduleView = quietScheduleValue(configLoad);
        LinearLayout linearLayoutQuietRow = quietScheduleRow(quietScheduleView);
        linearLayoutQuietRow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                MainActivity.this.pickDays(new Runnable() {
                    @Override public void run() {
                        Config configLoad2 = Config.load(MainActivity.this, null);
                        setQuietScheduleText(quietScheduleView, configLoad2);
                        MainActivity.this.applyQuietStatus(textViewTv3, configLoad2);
                    }
                });
            }
        });
        linearLayout3.addView(linearLayoutQuietRow);
        LinearLayout linearLayout6 = new LinearLayout(this);
        linearLayout6.setOrientation(1);
        linearLayout6.setBackground(bg(this.SOFT, 16.0f));
        linearLayout6.setClipToOutline(true);
        // 下方应用卡是高度基准，不额外加内容，只锁同一视觉下限
        linearLayout6.setMinimumHeight(dp(112.0f));
        LinearLayout.LayoutParams appCardLp = new LinearLayout.LayoutParams(-1, -2);
        appCardLp.topMargin = dp(12.0f);
        linearLayout.addView(linearLayout6, appCardLp);
        LinearLayout linearLayout7 = new LinearLayout(this);
        linearLayout7.setOrientation(0);
        linearLayout7.setGravity(16);
        linearLayout7.setBackground(rippleTop(0, 16.0f));
        linearLayout7.setPadding(dp(14.0f), 0, dp(14.0f), 0);
        linearLayout7.setMinimumHeight(dp(44.0f));
        linearLayout7.addView(tv("应用", 14.0f, this.TITLE, true));
        quietAppCount = tv("", 12.0f, this.BODY, false);
        LinearLayout.LayoutParams appCountLp = new LinearLayout.LayoutParams(-2, -2);
        appCountLp.leftMargin = dp(8.0f);
        linearLayout7.addView(quietAppCount, appCountLp);
        linearLayout7.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1.0f));
        quietAppAction = tv("管理 ›", 14.0f, this.ACCENT, true);
        linearLayout7.addView(quietAppAction);
        linearLayout7.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.279
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                MainActivity.this.pickWhitelist();
            }
        });
        linearLayout6.addView(linearLayout7);
        TextView appHint = tv("使用这些应用时不弹护眼提醒", 12.0f, this.BODY, false);
        appHint.setPadding(dp(14.0f), 0, dp(14.0f), dp(8.0f));
        linearLayout6.addView(appHint);
        quietAppScroll = new HorizontalScrollView(this);
        quietAppScroll.setHorizontalScrollBarEnabled(false);
        quietAppScroll.setOverScrollMode(2);
        quietAppStrip = new LinearLayout(this);
        quietAppStrip.setOrientation(0);
        quietAppStrip.setPadding(dp(14.0f), 0, dp(12.0f), dp(12.0f));
        quietAppScroll.addView(quietAppStrip, new FrameLayout.LayoutParams(-2, -2));
        linearLayout6.addView(quietAppScroll);
        renderQuietApps(configLoad);
        quietAppStrip.post(new Runnable() { // from class: com.eyecare.app.MainActivity.280
            @Override // java.lang.Runnable
            public void run() {
                for (int i = 0; i < quietAppStrip.getChildCount(); i++) {
                    View childAt = quietAppStrip.getChildAt(i);
                    if (childAt.getVisibility() != 0) {
                        continue;
                    }
                    childAt.setAlpha(0.0f);
                    childAt.setTranslationY(MainActivity.this.dp(6.0f));
                    childAt.animate().alpha(1.0f).translationY(0.0f).setStartDelay(((long) i) * 35).setDuration(MainActivity.D_BASE).setInterpolator(MainActivity.STANDARD).start();
                }
            }
        });
        new Runnable() { // from class: com.eyecare.app.MainActivity.281
            @Override // java.lang.Runnable
            public void run() {
                Config configLoad2 = Config.load(MainActivity.this, null);
                eyeSwitchSw.setChecked(configLoad2.quietOn);
                setQuietScheduleText(quietScheduleView, configLoad2);
                applyQuietStatus(textViewTv3, configLoad2);
                renderQuietApps(configLoad2);
            }
        }.run();
        overlayShowPage(frameLayout, false, new Runnable() { // from class: com.eyecare.app.MainActivity.283
            @Override // java.lang.Runnable
            public void run() {
                MainActivity.this.render();
            }
        }, "quiet");
    }

    /** 原地重绘免打扰页的应用图标条（不关闭当前弹层） */
    private void renderQuietApps(Config c) {
        if (quietAppStrip == null || quietAppScroll == null
                || quietAppCount == null || quietAppAction == null) {
            return;
        }
        quietAppStrip.removeAllViews();
        PackageManager pm = getPackageManager();
        ArrayList<String> list = new ArrayList<>();
        if (c.whitelist != null) {
            list.addAll(c.whitelist);
        }
        for (String pkg : list) {
            final String str = pkg;
            ImageView icon = new ImageView(this);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            GradientDrawable iconBg = new GradientDrawable();
            iconBg.setCornerRadius(dp(8.0f));
            iconBg.setColor(this.SOFT);
            icon.setBackground(iconBg);
            icon.setClipToOutline(true);
            Drawable appIcon = appIconCache.get(str);
            if (appIcon == null) {
                try {
                    appIcon = pm.getApplicationIcon(str);
                } catch (Exception unused) {
                }
                if (appIcon != null) appIconCache.put(str, appIcon);
            }
            if (appIcon != null) {
                icon.setImageDrawable(appIcon);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
            }
            String name = Util.appLabel(this, str);
            icon.setContentDescription(name + "，长按移除");
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(32.0f), dp(32.0f));
            iconLp.rightMargin = dp(8.0f);
            icon.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View view) {
                    view.performHapticFeedback(0);
                    Config c2 = Config.load(MainActivity.this, null);
                    HashSet<String> set = new HashSet<>();
                    if (c2.whitelist != null) {
                        set.addAll(c2.whitelist);
                    }
                    set.remove(str);
                    MainActivity.this.put("whitelist", set);
                    ViewGroup parent = (ViewGroup) view.getParent();
                    if (parent != null) {
                        parent.removeView(view);
                    }
                    int n = quietAppStrip.getChildCount();
                    boolean empty = n == 0;
                    quietAppScroll.setVisibility(empty ? 8 : 0);
                    quietAppCount.setVisibility(empty ? 8 : 0);
                    quietAppCount.setText(empty ? "" : (n + " 个"));
                    quietAppAction.setText(empty ? "选择 ›" : "管理 ›");
                    return true;
                }
            });
            quietAppStrip.addView(icon, iconLp);
        }
        boolean empty = list.isEmpty();
        quietAppScroll.setVisibility(empty ? 8 : 0);
        quietAppCount.setVisibility(empty ? 8 : 0);
        quietAppCount.setText(empty ? "" : (list.size() + " 个"));
        quietAppAction.setText(empty ? "选择 ›" : "管理 ›");
    }

    /** 选择页关闭后原地刷新图标条 */
    private void refreshQuietApps() {
        renderQuietApps(Config.load(this, null));
    }

    /** 免打扰页统一的「›」 */
    private TextView quietChevron() {
        TextView go = tv("›", FS_LG, BODY, false);
        go.setAlpha(0.8f);
        go.setPadding(dp(4), 0, 0, 0);
        return go;
    }

    private String quietScheduleText(Config c) {
        return Config.daysLabel(c.quietDays) + "\u2002\u2002" + hmOf(c.quietStart) + " → " + hmOf(c.quietEnd);
    }

    /** 摘要时间用图1的箭头，不用中点 */
    private String quietArrowRangeText(Config c) {
        return quietRangeText(c).replace(" – ", " → ");
    }

    /**
     * 「适用」行：单行时日期+两个空格+时间整块靠右；
     * 多行时切换成悬挂布局，日期从周一起始列换行，时间固定右端。
     */
    private LinearLayout quietScheduleRow(final QuietScheduleLayout value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        row.setMinimumHeight(dp(44));
        TextView l = tv("适用", FS_LABEL, BODY, false);
        row.addView(l);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        vlp.leftMargin = dp(8);
        row.addView(value, vlp);
        TextView go = quietChevron();
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.leftMargin = dp(6);
        row.addView(go, glp);
        return row;
    }

    private QuietScheduleLayout quietScheduleValue(Config c) {
        QuietScheduleLayout v = new QuietScheduleLayout();
        setQuietScheduleText(v, c);
        return v;
    }

    private void setQuietScheduleText(QuietScheduleLayout v, Config c) {
        v.setSchedule(Config.daysLabel(c.quietDays), quietArrowRangeText(c));
    }

    private final class QuietScheduleLayout extends FrameLayout {
        private final TextView days;
        private final TextView time;
        private int gap;
        private boolean oneLine;

        QuietScheduleLayout() {
            super(MainActivity.this);
            days = tv("", 12f, TITLE, false);
            days.setSingleLine(false);
            days.setGravity(Gravity.START);
            days.setFontFeatureSettings("tnum");
            time = tv("", 12f, TITLE, false);
            time.setSingleLine(true);
            time.setGravity(Gravity.RIGHT);
            time.setFontFeatureSettings("tnum");
            addView(days, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addView(time, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        void setSchedule(String dayText, String timeText) {
            days.setText(dayText);
            time.setText(timeText);
            requestLayout();
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = View.MeasureSpec.getSize(widthMeasureSpec);
            if (width <= 0) width = getSuggestedMinimumWidth();
            days.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            time.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int oneLineDays = days.getMeasuredWidth();
            int timeWidth = time.getMeasuredWidth();
            gap = (int) Math.ceil(days.getPaint().measureText("  "));
            oneLine = oneLineDays + gap + timeWidth <= width;
            if (!oneLine) {
                int daysWidth = Math.max(0, width - timeWidth - gap);
                days.measure(View.MeasureSpec.makeMeasureSpec(daysWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            }
            int height = Math.max(days.getMeasuredHeight(), time.getMeasuredHeight());
            setMeasuredDimension(width, height);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int width = right - left;
            int height = bottom - top;
            int tw = time.getMeasuredWidth();
            int th = time.getMeasuredHeight();
            int timeTop = (height - th) / 2;
            time.layout(width - tw, timeTop, width, timeTop + th);
            int dw = days.getMeasuredWidth();
            int dh = days.getMeasuredHeight();
            if (oneLine) {
                int daysLeft = width - tw - gap - dw;
                int daysTop = (height - dh) / 2;
                days.layout(daysLeft, daysTop, daysLeft + dw, daysTop + dh);
            } else {
                days.layout(0, 0, dw, dh);
            }
        }
    }

    /** 免打扰页里的一行：左侧标签，右侧可点的值 + 箭头 */
    private LinearLayout quietRow(String label, final TextView value) {
        return quietRow(label, value, false);
    }

    /** wrapValue=true：值占剩余宽度，允许换行，标签不被挤掉 */
    private LinearLayout quietRow(String label, final TextView value, boolean wrapValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        row.setMinimumHeight(dp(44));
        TextView l = tv(label, FS_LABEL, BODY, false);
        if (wrapValue) {
            row.addView(l, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            row.addView(l, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        value.setSingleLine(!wrapValue);
        value.setFontFeatureSettings("tnum");
        if (wrapValue) {
            value.setEllipsize(null);
            // 换行后各行从同一左边缘开始；外层仍靠右，短文本不会被拉左
            value.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            LinearLayout valueWrap = new LinearLayout(this);
            valueWrap.setOrientation(LinearLayout.HORIZONTAL);
            valueWrap.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            valueWrap.addView(value, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            vlp.leftMargin = dp(8);
            row.addView(valueWrap, vlp);
        } else {
            row.addView(value);
        }
        TextView go = tv("›", FS_LABEL, BODY, false);
        if (wrapValue) {
            FrameLayout tail = new FrameLayout(this);
            tail.addView(go, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            row.addView(tail, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.MATCH_PARENT));
        } else {
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.leftMargin = dp(6);
            row.addView(go, glp);
        }
        return row;
    }

    /** 「适用」选择器：快捷 + 七天 + 开始/结束，一次选完 */
    private void pickDays(final Runnable after) {
        final Config c0 = Config.load(this, null);
        FrameLayout holder = new FrameLayout(this);
        holder.setBackgroundColor(SCRIM);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(16), dp(18), dp(12));
        GradientDrawable cbg = new GradientDrawable();
        cbg.setCornerRadius(dp(R_DIALOG));
        cbg.setColor(CARD);
        cbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        card.setBackground(cbg);
        card.setClickable(true);
        holder.addView(card, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        holder.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });

        card.addView(tv("适用日期与时段", FS_HERO, TITLE, true));

        final int[] mask = {c0.quietDays & 0x7F};
        final int[] start = {c0.quietStart};
        final int[] end = {c0.quietEnd};

        // 快捷
        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(0, dp(12), 0, 0);
        card.addView(quick);
        final int[] qMasks = {0x7F, 0x1F, 0x60};
        final String[] qNames = {"每天", "工作日", "周末"};
        final TextView[] qViews = new TextView[3];

        // 七天
        LinearLayout daysRow = new LinearLayout(this);
        daysRow.setOrientation(LinearLayout.HORIZONTAL);
        daysRow.setPadding(0, dp(10), 0, 0);
        card.addView(daysRow);
        final Runnable[] paintRef = {null};
        final TextView[] dViews = new TextView[7];
        final String[] dNames = {"一", "二", "三", "四", "五", "六", "日"};
        for (int i = 0; i < 7; i++) {
            final TextView dv = tv(dNames[i], FS_LABEL, BODY, false);
            dv.setGravity(Gravity.CENTER);
            final int bit = i;
            dv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mask[0] ^= (1 << bit);
                    if (paintRef[0] != null) paintRef[0].run();
                }
            });
            dViews[i] = dv;
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, dp(34), 1f);
            dlp.rightMargin = i < 6 ? dp(4) : 0;
            daysRow.addView(dv, dlp);
        }

        final TextView[] okRef = {null};
        final Runnable paint = new Runnable() {
            @Override public void run() {
                for (int i = 0; i < 7; i++) {
                    boolean on = (mask[0] & (1 << i)) != 0;
                    dViews[i].setBackground(ripple(on ? ACCENT : CHIP, R_SMALL));
                    dViews[i].setTextColor(on ? ACCENT_ON : BODY);
                }
                for (int i = 0; i < 3; i++) {
                    boolean on = mask[0] == qMasks[i];
                    qViews[i].setBackground(ripple(on ? ACCENT : CHIP, R_SMALL));
                    qViews[i].setTextColor(on ? ACCENT_ON : BODY);
                }
                if (okRef[0] != null) {
                    okRef[0].setAlpha(mask[0] == 0 ? 0.4f : 1f);
                    okRef[0].setClickable(mask[0] != 0);
                }
            }
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView q = tv(qNames[i], FS_LABEL, BODY, false);
            q.setPadding(dp(10), dp(6), dp(10), dp(6));
            q.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mask[0] = qMasks[idx];
                    paint.run();
                }
            });
            qViews[i] = q;
            LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qlp.rightMargin = dp(6);
            quick.addView(q, qlp);
        }

        card.addView(divider());
        final TextView startV = tv(hmOf(start[0]), FS_LABEL, TITLE, false);
        final TextView endV = tv(hmOf(end[0]), FS_LABEL, TITLE, false);
        LinearLayout sr = quietRow("开始", startV);
        sr.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pickClock("开始时间", start[0], new ClockPick() {
                    @Override public void onPick(int minutes) {
                        start[0] = minutes;
                        startV.setText(hmOf(minutes));
                    }
                });
            }
        });
        card.addView(sr);
        card.addView(divider());
        LinearLayout er = quietRow("结束", endV);
        er.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pickClock("结束时间", end[0], new ClockPick() {
                    @Override public void onPick(int minutes) {
                        end[0] = minutes;
                        endV.setText(hmOf(minutes));
                    }
                });
            }
        });
        card.addView(er);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.END);
        btns.setPadding(0, dp(12), 0, 0);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.rightMargin = dp(8);
        final TextView cancel = tv("取消", FS_ROW, BODY, false);
        cancel.setPadding(dp(14), dp(9), dp(14), dp(9));
        cancel.setBackground(ripple(CHIP, R_SMALL));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        btns.addView(cancel, blp);
        final TextView ok = tv("确定", FS_ROW, ACCENT_ON, true);
        ok.setPadding(dp(16), dp(9), dp(16), dp(9));
        ok.setBackground(ripple(ACCENT, R_SMALL));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (mask[0] == 0) return;
                put("quietDays", mask[0]);
                put("quietStart", start[0]);
                put("quietEnd", end[0]);
                applyQuietSchedule();
                overlayCloseTop();
                if (after != null) after.run();
            }
        });
        btns.addView(ok);
        card.addView(btns);

        okRef[0] = ok;
        paintRef[0] = paint;
        paint.run();
        overlayShowPage(holder, false, null);
    }

    private void pickWhitelist() {
        final PackageManager pm = getPackageManager();
        AppTable cachedTable = appTableCache != null
                && SystemClock.elapsedRealtime() - appTableAt < APP_TABLE_MS ? appTableCache : null;
        if (cachedTable == null) cachedTable = loadAppCache();   // 进程被杀也秒开：先吃上次落盘的表

        final List<String> sp = new ArrayList<>();
        final List<String> sl = new ArrayList<>();
        final List<Boolean> ss = new ArrayList<>();
        final List<Boolean> sg = new ArrayList<>();
        final java.util.HashMap<String, Integer> labelCnt = new java.util.HashMap<>();
        final int[] totals = {0, 0, 0};
        if (cachedTable != null) {
            sp.addAll(cachedTable.pkg);
            sl.addAll(cachedTable.label);
            ss.addAll(cachedTable.sys);
            sg.addAll(cachedTable.game);
            labelCnt.putAll(cachedTable.labelCnt);
            totals[0] = cachedTable.totalAll;
            totals[1] = cachedTable.totalGame;
            totals[2] = cachedTable.totalCommon;
        }
        final boolean[] ready = {cachedTable != null};

        final Set<String> sel = new HashSet<>(Config.load(this, null).whitelist);
        final boolean wide = Ui.tablet(this) || Ui.wDp(this) >= 540;
        final boolean landscape = Ui.wDp(this) > Ui.hDp(this);

        FrameLayout wlHolder = new FrameLayout(this);
        wlHolder.setBackgroundColor(SCRIM);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rbg = bg(CARD, R_DIALOG);
        rbg.setStroke(dp(1), dark ? 0x1FFFFFFF : 0x14000000);
        root.setBackground(rbg);
        root.setPadding(dp(16), dp(15), dp(16), dp(12));
        wlHolder.addView(root, new FrameLayout.LayoutParams(
                landscape ? Ui.dialogW(this, 0.94f, 760)
                        : Ui.dialogW(this, wide ? 0.88f : 0.92f, wide ? 680 : 480),
                Ui.dialogH(this, 0.78f, 740),
                Gravity.CENTER));

        // 顶栏：返回 + 标题 + 完成；批量操作在底部，勾选即时生效
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = tv("免打扰应用", FS_H2, TITLE, true);
        title.setLayoutParams(landscape
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hd.addView(title);
        final FrameLayout doneTop = new FrameLayout(this);
        doneTop.setContentDescription("关闭");
        doneTop.setBackground(ripple(0x00000000, 22.0f));
        ImageView doneTopIcon = icon(R.drawable.ic_close, BODY, 24.0f);
        doneTop.addView(doneTopIcon, new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), Gravity.CENTER));
        LinearLayout.LayoutParams doneTopLp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        doneTopLp.leftMargin = dp(8.0f);
        hd.addView(doneTop, doneTopLp);
        root.addView(hd);

        final TextView qAll = tv("全选", FS_BODY_S, ACCENT, true);
        final TextView qNone = tv("清空", FS_BODY_S, BODY, false);
        qAll.setPadding(dp(12), dp(8), dp(12), dp(8));
        qAll.setMinHeight(dp(40.0f));
        qAll.setGravity(Gravity.CENTER);
        qAll.setBackground(ripple(CHIP, R_SMALL));
        qNone.setPadding(dp(12), dp(8), dp(12), dp(8));
        qNone.setMinHeight(dp(40.0f));
        qNone.setGravity(Gravity.CENTER);
        qNone.setBackground(ripple(CHIP, R_SMALL));

        // 面板一：应用（搜索 / 分类 / 列表），和「时段」面板互斥显示
        final LinearLayout appPane = new LinearLayout(this);
        appPane.setOrientation(LinearLayout.VERTICAL);
        root.addView(appPane, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 第 1 层：同色系扁平搜索框（去掉突兀纯白 SOFT 底）
        final EditText et = new EditText(this);
        et.setHint("搜索应用名称或包名…");
        et.setTextSize(13f);
        et.setSingleLine(true);
        et.setTextColor(TITLE);
        et.setHintTextColor(BODY);
        et.setBackground(bg(CHIP, R_PILL));
        et.setPadding(dp(12), dp(8), dp(12), dp(8));
        if (landscape) {
            et.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, dp(38f), 1f);
            elp.leftMargin = dp(10);
            elp.rightMargin = dp(4);
            hd.addView(et, 1, elp);
        } else {
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(10);
            appPane.addView(et, elp);
        }

        // 第 2 层：四段等宽分类胶囊（计数直接融进标签，砍掉原已选横滑条与统计行）
        final int[] tab = {0};   // 0 全部 / 1 常用 / 2 游戏 / 3 已选
        final TextView fAll = tv("", FS_BODY_S, BODY, false);
        final TextView fCommon = tv("", FS_BODY_S, BODY, false);
        final TextView fGame = tv("", FS_BODY_S, BODY, false);
        final TextView fOnly = tv("", FS_BODY_S, BODY, false);
        final TextView[] tabs = {fAll, fCommon, fGame, fOnly};
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int ti = 0; ti < tabs.length; ti++) {
            TextView c = tabs[ti];
            c.setGravity(Gravity.CENTER);
            c.setSingleLine(true);
            c.setPadding(dp(6), dp(8), dp(6), dp(8));
            c.setMinHeight(dp(40.0f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (ti > 0) lp.leftMargin = dp(6);
            filterRow.addView(c, lp);
        }
        final LinearLayout controlsRow;
        if (landscape) {
            controlsRow = new LinearLayout(this);
            controlsRow.setOrientation(LinearLayout.HORIZONTAL);
            controlsRow.setGravity(Gravity.CENTER_VERTICAL);
            controlsRow.addView(filterRow, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.topMargin = dp(8);
            appPane.addView(controlsRow, clp);
        } else {
            controlsRow = null;
            LinearLayout.LayoutParams flp0 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            flp0.topMargin = dp(8);
            appPane.addView(filterRow, flp0);
        }



        // 如果拿到的桌面应用只有自己（<= 2 个），说明被 OPPO/小米等 ROM 的「读取应用列表」隐私开关拦截了：
        // 直接给一条醒目引导横条，点一下直达本应用的系统详情页去开启，回来重开即可。
        final LinearLayout[] permTipRef = new LinearLayout[1];
        {
            LinearLayout permTip = new LinearLayout(this);
            permTip.setOrientation(LinearLayout.VERTICAL);
            permTip.setPadding(dp(12), dp(10), dp(12), dp(10));
            permTip.setBackground(ripple(CHIP, R_PILL));
            LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ptlp.topMargin = dp(8);
            TextView pt1 = tv("只看到本应用？点击开启「读取应用列表」权限 ›", FS_LABEL, ACCENT, true);
            TextView pt2 = tv("部分系统（如 OPPO / 小米）默认限制读取已安装应用，请在应用详情 → 权限管理中允许「读取应用列表」。",
                    FS_DIAG, BODY, false);
            pt2.setAlpha(0.8f);
            pt2.setPadding(0, dp(3), 0, 0);
            permTip.addView(pt1);
            permTip.addView(pt2);
            permTip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        overlayCloseTop();
                        Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Throwable ignored) { }
                }
            });
            permTip.setVisibility(ready[0] && totals[0] <= 2 ? View.VISIBLE : View.GONE);
            permTipRef[0] = permTip;
            appPane.addView(permTip, ptlp);
        }

        ScrollView ls = new ScrollView(this);
        ls.setVerticalScrollBarEnabled(false);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ls.addView(list);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        llp.topMargin = dp(8);
        appPane.addView(ls, llp);



        // 底栏：已选汇总 + 批量操作（勾选即时保存）；横屏并入分类行，把高度留给列表
        final TextView cnt = tv("", FS_BODY_S, BODY, false);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al.leftMargin = dp(6);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nl.leftMargin = dp(6);
        if (controlsRow != null) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.leftMargin = dp(10);
            controlsRow.addView(cnt, clp);
            controlsRow.addView(qAll, al);
            controlsRow.addView(qNone, nl);
        } else {
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            btns.setGravity(Gravity.CENTER_VERTICAL);
            btns.setPadding(0, dp(8), 0, 0);
            cnt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            btns.addView(cnt);
            btns.addView(qAll, al);
            btns.addView(qNone, nl);
            root.addView(btns);
        }

        final Runnable commit = new Runnable() {
            @Override public void run() { put("whitelist", new java.util.HashSet<>(sel)); }
        };
        doneTop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                commit.run();
                overlayCloseTop();
                refreshQuietApps();
            }
        });


        final java.util.List<String> visible = new ArrayList<>();
        final Runnable[] buildRef = new Runnable[1];

        // 刷新顶栏按钮、分类计数与底栏汇总（单行勾选变化时只调它，不重建整张列表）
        final Runnable syncStatus = new Runnable() {
            @Override public void run() {
                fAll.setText("全部 " + totals[0]);
                fCommon.setText("常用 " + totals[2]);
                fGame.setText("游戏 " + totals[1]);
                fOnly.setText("已选 " + sel.size());
                for (int ti = 0; ti < tabs.length; ti++) {
                    chipState(tabs[ti], tab[0] == ti);
                    tabs[ti].setTypeface(null, tab[0] == ti ? Typeface.BOLD : Typeface.NORMAL);
                }
                int picked = 0;
                for (String v : visible) if (sel.contains(v)) picked++;
                int shown = visible.size();
                qAll.setAlpha(shown == 0 || picked == shown ? 0.35f : 1f);
                qNone.setAlpha(shown == 0 || picked == 0 ? 0.35f : 1f);
                cnt.setText(sel.isEmpty() ? "未选择应用" : ("已选择 " + sel.size() + " 个应用"));
            }
        };

        final Runnable onRowToggle = new Runnable() {
            @Override public void run() {
                // 在「已选」标签下取消勾选时，立即刷新列表移除该行；其它标签下只更新计数
                if (tab[0] == 3 && buildRef[0] != null) buildRef[0].run();
                else syncStatus.run();
            }
        };

        final java.util.List<Integer> matchedAll = new ArrayList<>();
        final boolean[] asciiQuery = {false};

        final Runnable[] renderRef = new Runnable[1];
        final int listCols = landscape
                ? (Ui.wDp(this) >= 760 ? 4 : 3)
                : (wide ? 2 : 1);
        final Runnable renderList = new Runnable() {
            @Override public void run() {
                list.removeAllViews();
                int total = matchedAll.size();
                int n = total;
                int cols = listCols;
                for (int m = 0; m < n; m += cols) {
                    if (cols == 1) {
                        int i = matchedAll.get(m);
                        String lb = sl.get(i);
                        Integer dup = labelCnt.get(lb);
                        boolean showPkg = asciiQuery[0] || (dup != null && dup > 1);
                        list.addView(appRow(pm, lb, sp.get(i), showPkg, sel, onRowToggle));
                    } else {
                        LinearLayout row = new LinearLayout(MainActivity.this);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        for (int c = 0; c < cols; c++) {
                            int idx = m + c;
                            View cell;
                            if (idx < n) {
                                int i = matchedAll.get(idx);
                                String lb = sl.get(i);
                                Integer dup = labelCnt.get(lb);
                                boolean showPkg = asciiQuery[0] || (dup != null && dup > 1);
                                cell = appRow(pm, lb, sp.get(i), showPkg, sel, onRowToggle);
                            } else {
                                cell = new View(MainActivity.this);
                            }
                            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                            if (c > 0) clp.leftMargin = dp(8);
                            row.addView(cell, clp);
                        }
                        list.addView(row);
                    }
                }
                if (total == 0) {
                    TextView empty = tv(tab[0] == 3 ? "还没有选择免打扰应用"
                            : (tab[0] == 1 ? "没有常见的打断类应用" : "没有匹配的应用"),
                            FS_ROW, BODY, false);
                    empty.setPadding(0, dp(36), 0, dp(28));
                    empty.setGravity(Gravity.CENTER_HORIZONTAL);
                    list.addView(empty);
                }
            }
        };

        renderRef[0] = renderList;

        final Runnable build = new Runnable() {
            @Override public void run() {
                String q = et.getText().toString().trim().toLowerCase();
                boolean queryAscii = false;
                for (int qi = 0; qi < q.length(); qi++) {
                    char ch = q.charAt(qi);
                    if ((ch >= 'a' && ch <= 'z') || ch == '.') { queryAscii = true; break; }
                }
                asciiQuery[0] = queryAscii;
                matchedAll.clear();
                java.util.Map<String, Integer> cm = commonRank();
                for (int i = 0; i < sp.size(); i++) {
                    String lb = sl.get(i);
                    String pk = sp.get(i);
                    if (tab[0] == 1 && !cm.containsKey(pk)) continue;   // 常用
                    if (tab[0] == 2 && !sg.get(i)) continue;             // 游戏
                    if (tab[0] == 3 && !sel.contains(pk)) continue;      // 已选
                    if (q.length() > 0
                            && !lb.toLowerCase().contains(q)
                            && !pk.toLowerCase().contains(q)) continue;
                    matchedAll.add(i);
                }
                if (tab[0] == 1) {
                    // 常用按名单里的「打扰强度」顺序排，不按拼音
                    java.util.Collections.sort(matchedAll, new Comparator<Integer>() {
                        @Override public int compare(Integer a, Integer b) {
                            java.util.Map<String, Integer> m = commonRank();
                            Integer ra = m.get(sp.get(a));
                            Integer rb = m.get(sp.get(b));
                            int va = ra == null ? (1 << 20) : ra;
                            int vb = rb == null ? (1 << 20) : rb;
                            return va < vb ? -1 : (va > vb ? 1 : 0);
                        }
                    });
                }
                visible.clear();
                for (int i : matchedAll) visible.add(sp.get(i));
                renderList.run();
                syncStatus.run();
            }
        };

        buildRef[0] = build;

        for (int ti = 0; ti < tabs.length; ti++) {
            final int fti = ti;
            tabs[ti].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    tab[0] = fti;
                    build.run();
                }
            });
        }
        qAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sel.addAll(visible);
                build.run();
            }
        });
        qNone.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sel.removeAll(visible);
                build.run();
            }
        });

        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { build.run(); }
        });

        if (ready[0]) {
            build.run();
            // 先用手上的表秒开，再在后台比一次安装集合签名：真变了才重建，顺带刷新落盘文件
            final AppTable startTable = cachedTable;
            new Thread(new Runnable() {
                @Override public void run() {
                    final String sig = installedSignature(pm);
                    if (sig.length() == 0 || sig.equals(startTable.sig)) {
                        appTableCache = startTable;
                        appTableAt = SystemClock.elapsedRealtime();
                        return;
                    }
                    final AppTable t = collectApps(pm);
                    t.sig = sig;
                    appTableCache = t;
                    appTableAt = SystemClock.elapsedRealtime();
                    saveAppCache(t);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() {
                            if (root.getParent() == null) return;
                            sp.clear(); sl.clear(); ss.clear(); sg.clear(); labelCnt.clear();
                            sp.addAll(t.pkg); sl.addAll(t.label); ss.addAll(t.sys); sg.addAll(t.game);
                            labelCnt.putAll(t.labelCnt);
                            totals[0] = t.totalAll; totals[1] = t.totalGame; totals[2] = t.totalCommon;
                            build.run();
                        }
                    });
                }
            }).start();
        } else {
            cnt.setText("正在读取应用列表…");
            qAll.setAlpha(0.4f);
            qAll.setClickable(false);
            qNone.setClickable(false);
            et.setEnabled(false);
            et.setAlpha(0.5f);
            for (TextView c : tabs) c.setClickable(false);
            showAppSkeletons(list);
            new Thread(new Runnable() {
                @Override public void run() {
                    final AppTable t = collectApps(pm);
                    t.sig = installedSignature(pm);
                    appTableCache = t;
                    appTableAt = SystemClock.elapsedRealtime();
                    saveAppCache(t);
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() {
                            if (root.getParent() == null) return;   // 弹窗已经关掉了
                            sp.clear();
                            sl.clear();
                            ss.clear();
                            sg.clear();
                            labelCnt.clear();
                            sp.addAll(t.pkg);
                            sl.addAll(t.label);
                            ss.addAll(t.sys);
                            sg.addAll(t.game);
                            labelCnt.putAll(t.labelCnt);
                            totals[0] = t.totalAll;
                            totals[1] = t.totalGame;
                            totals[2] = t.totalCommon;
                            ready[0] = true;
                            list.removeAllViews();
                            et.setEnabled(true);
                            et.setAlpha(1f);
                            for (TextView c : tabs) c.setClickable(true);
                            qAll.setAlpha(1f);
                            qAll.setClickable(true);
                            qNone.setClickable(true);
                            if (permTipRef[0] != null) {
                                permTipRef[0].setVisibility(totals[0] <= 2 ? View.VISIBLE : View.GONE);
                            }
                            build.run();
                            list.setAlpha(0f);
                            list.animate().alpha(1f).setDuration(D_FAST)
                                    .setInterpolator(STANDARD).start();
                        }
                    });
                }
            }).start();
        }
        overlayShowPage(wlHolder, false, null, "whitelist");
    }

    private String appVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "2.13.307";
        }
    }

    private void openAboutPage() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(1);
        box.setPadding(dp(16.0f), dp(14.0f), dp(16.0f), dp(12.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24.0f));
        bg.setColor(this.CARD);
        bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        box.setBackground(bg);
        frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(0);
        head.setGravity(16);
        TextView title = tv("关于", 17.0f, this.TITLE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        head.addView(title);
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("关闭");
        close.setBackground(ripple(0, 22.0f));
        close.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.aboutClose
            @Override // android.view.View.OnClickListener
            public void onClick(View view) { overlayCloseTop(); }
        });
        close.addView(icon(R.drawable.ic_close, this.BODY, 24.0f), new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), 17));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        closeLp.leftMargin = dp(8.0f);
        head.addView(close, closeLp);
        box.addView(head);

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(1);
        hero.setGravity(17);
        hero.setPadding(0, dp(14.0f), 0, dp(16.0f));
        ImageView appIcon = new ImageView(this);
        try {
            appIcon.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        } catch (Throwable t) {
            appIcon.setImageResource(R.drawable.ic_app);
        }
        hero.addView(appIcon, new LinearLayout.LayoutParams(dp(64.0f), dp(64.0f)));
        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(0);
        nameRow.setGravity(16);
        TextView name = tv("护眼助手", 17.0f, this.TITLE, true);
        name.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        nameRow.addView(name);
        TextView ver = tv("v" + appVersionName(), 12.0f, this.BODY, false);
        nameRow.addView(ver);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
        nameLp.topMargin = dp(12.0f);
        hero.addView(nameRow, nameLp);
        box.addView(hero);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(1);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setCornerRadius(dp(16.0f));
        cardBg.setColor(this.SOFT);
        card.setBackground(cardBg);
        card.setPadding(dp(14.0f), 0, dp(14.0f), 0);
        addAboutRow(card, "检查更新", "", 1);
        addAboutRow(card, "隐私政策", "", 3);
        addAboutRow(card, "意见反馈", "", 4);
        addAboutRow(card, "开源许可", "", 5);
        addAboutRow(card, "诊断与日志", "", 6);
        addAboutRow(card, "给护眼助手点个 star", "", 2);
        box.addView(card);

        TextView foot = tv("© 2026 护眼助手 · MIT License", 12.0f, this.BODY, false);
        foot.setGravity(17);
        foot.setPadding(0, dp(16.0f), 0, dp(2.0f));
        box.addView(foot);

        overlayShowPage(frame, false, null, "about");
    }

    private void openDiagPage() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(1);
        box.setPadding(dp(16.0f), dp(14.0f), dp(16.0f), dp(12.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24.0f));
        bg.setColor(this.CARD);
        bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        box.setBackground(bg);
        frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(0);
        head.setGravity(16);
        TextView title = tv("诊断与日志", 17.0f, this.TITLE, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        head.addView(title);
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("关闭");
        close.setBackground(ripple(0, 22.0f));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        close.addView(icon(R.drawable.ic_close, this.BODY, 24.0f), new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), 17));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        clp.leftMargin = dp(8.0f);
        head.addView(close, clp);
        box.addView(head);

        ScrollView sv = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(1);
        diagSection(content, "应用");
        diagRow(content, "版本", appVersionName());
        diagRow(content, "Android", android.os.Build.VERSION.RELEASE);
        diagRow(content, "设备", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        diagSection(content, "权限");
        diagRow(content, "悬浮窗", Permissions.overlaySt(this).ok() ? "已开启" : "未开启");
        diagRow(content, "无障碍", Permissions.a11ySt(this).ok() ? "已开启" : "未开启");
        diagRow(content, "使用情况", Permissions.usageSt(this).ok() ? "已开启" : "未开启");
        diagRow(content, "通知", Permissions.notifSt(this).ok() ? "已开启" : "未开启");
        diagRow(content, "电池优化", Permissions.hasBatteryWhitelist(this) ? "已加入" : "未加入");
        diagRow(content, "Shizuku（无障碍）", Shz.granted() ? "已授权" : (Shz.available() ? "已安装未授权" : "未安装"));
        diagSection(content, "服务");
        diagRow(content, "无障碍服务", A11yService.isAttached() ? "已连接" : (A11yService.isAlive() ? "已启动未连接" : "未运行"));
        diagSection(content, "最近日志");
        TextView log = tv(Dbg.tail(40), 11.5f, this.BODY, false);
        log.setTypeface(android.graphics.Typeface.MONOSPACE);
        log.setLineSpacing(dp(2.0f), 1.0f);
        log.setPadding(dp(10.0f), dp(8.0f), dp(10.0f), dp(8.0f));
        GradientDrawable logBg = new GradientDrawable();
        logBg.setCornerRadius(dp(10.0f));
        logBg.setColor(this.SOFT);
        log.setBackground(logBg);
        content.addView(log);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(0);
        TextView copy = tv("复制日志", 14.0f, this.ACCENT, true);
        copy.setGravity(17);
        copy.setMinHeight(dp(44.0f));
        copy.setBackground(ripple(this.SOFT, 12.0f));
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("log", Dbg.tail(200)));
                    android.widget.Toast.makeText(MainActivity.this, "已复制", android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) { }
            }
        });
        btns.addView(copy, new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f));
        TextView clear = tv("清空日志", 14.0f, this.BODY, true);
        clear.setGravity(17);
        clear.setMinHeight(dp(44.0f));
        clear.setBackground(ripple(this.SOFT, 12.0f));
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Dbg.clear(); }
        });
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f);
        clp2.leftMargin = dp(8.0f);
        btns.addView(clear, clp2);
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(-1, -2);
        bp2.topMargin = dp(12.0f);
        content.addView(btns, bp2);
        sv.addView(content);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(420.0f)));
        overlayShowPage(frame, false, null, "diag");
    }

    private void diagSection(LinearLayout parent, String label) {
        TextView t = tv(label, 12.0f, this.ACCENT, true);
        t.setPadding(0, dp(12.0f), 0, dp(2.0f));
        parent.addView(t);
    }

    private void diagRow(LinearLayout parent, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(0);
        row.setGravity(16);
        row.setMinimumHeight(dp(36.0f));
        TextView l = tv(label, 14.0f, this.TITLE, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        row.addView(l);
        TextView v = tv(value, 12.0f, this.BODY, false);
        row.addView(v);
        parent.addView(row);
    }

    private void addAboutRow(LinearLayout parent, String label, String value, final int action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(0);
        row.setGravity(16);
        row.setMinimumHeight(dp(48.0f));
        TextView l = tv(label, FS_CARD, TITLE, false);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        row.addView(l);
        if (value != null && value.length() > 0) row.addView(tv(value, FS_CAPTION, BODY, false));
        TextView chev = tv("›", FS_CAPTION, BODY, false);
        chev.setPadding(dp(6.0f), 0, 0, 0);
        row.addView(chev);
        row.setBackground(ripple(0, 12.0f));
        row.setOnClickListener(new View.OnClickListener() { // from class: com.eyecare.app.MainActivity.aboutAction
            @Override // android.view.View.OnClickListener
            public void onClick(View view) {
                if (action == 1) {
                    try { UpdateChecker.check(MainActivity.this, true); } catch (Throwable ignored) { }
                } else if (action == 2) {
                    openUrl("https://github.com/mengyun250-max/eyecare-assistant");
                } else if (action == 3) {
                    showAboutInfo("隐私政策", "护眼助手完全在本机运行，不收集、不上传任何个人数据。\n\n· 悬浮窗：只在休息提醒时显示覆盖层\n· 无障碍：只读取当前前台应用的包名，用于计时\n· 使用情况：统计前台应用与用眼时长\n· 通知：只在到点提醒时发送\n· Shizuku：仅用于自动恢复无障碍服务，不读取其他数据\n\n更新检查只请求 GitHub 的版本清单和安装包，不上传设备信息。", null, false);
                } else if (action == 4) {
                    showWritePage();
                } else if (action == 5) {
                    showAboutInfo("开源许可", "MIT 许可证\n\n版权所有 (c) 2026 护眼助手\n\n特此免费授予任何获得本软件及相关文档文件（以下简称“软件”）副本的人不受限制地处理本软件的权利，包括但不限于使用、复制、修改、合并、发布、分发、再许可和/或销售本软件副本的权利，并允许获得本软件的人这样做，但须符合以下条件：\n\n上述版权声明和本许可声明应包含在本软件的所有副本或主要部分中。\n\n本软件按“原样”提供，不附带任何明示或暗示的担保，包括但不限于适销性、特定用途适用性和不侵权的担保。在任何情况下，作者或版权持有人均不对任何索赔、损害或其他责任负责，无论是在合同诉讼、侵权诉讼还是其他诉讼中，均由本软件或本软件的使用或其他交易引起、产生或与之相关。\n\n——\n\n护眼助手：MIT License\nAndroidX、Material Components：Apache License 2.0", null, false);
                } else if (action == 6) {
                    openDiagPage();
                }
            }
        });
        parent.addView(row);
        if (!label.equals("给护眼助手点个 star")) parent.addView(divider());
    }

    private void showAboutInfo(String title, String body, final String copyText, final boolean openRepo) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(1);
        box.setPadding(dp(16.0f), dp(14.0f), dp(16.0f), dp(16.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24.0f));
        bg.setColor(this.CARD);
        bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        box.setBackground(bg);
        frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(0);
        head.setGravity(16);
        TextView t = tv(title, 17.0f, this.TITLE, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        head.addView(t);
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("关闭");
        close.setBackground(ripple(0, 22.0f));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        close.addView(icon(R.drawable.ic_close, this.BODY, 24.0f), new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), 17));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        clp.leftMargin = dp(8.0f);
        head.addView(close, clp);
        box.addView(head);
        ScrollView sv = new ScrollView(this);
        TextView b = tv(body, 14.0f, BODY, false);
        b.setLineSpacing(dp(5.0f), 1.0f);
        b.setPadding(0, dp(16.0f), 0, dp(8.0f));
        sv.addView(b);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(360.0f)));
        if (openRepo || copyText != null) {
            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(0);
            LinearLayout.LayoutParams bbp = new LinearLayout.LayoutParams(-1, -2);
            bbp.topMargin = dp(8.0f);
            if (openRepo) {
                TextView open = tv("打开仓库", 14.0f, ACCENT_ON, true);
                open.setGravity(17);
                open.setMinHeight(dp(44.0f));
                open.setBackground(ripple(ACCENT, 12.0f));
                open.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { openUrl("https://github.com/mengyun250-max/eyecare-assistant"); }
                });
                btns.addView(open, new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f));
            }
            if (copyText != null) {
                TextView copy = tv("复制链接", 14.0f, BODY, true);
                copy.setGravity(17);
                copy.setMinHeight(dp(44.0f));
                copy.setBackground(ripple(this.SOFT, 12.0f));
                copy.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        try {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("link", copyText));
                            android.widget.Toast.makeText(MainActivity.this, "已复制", android.widget.Toast.LENGTH_SHORT).show();
                        } catch (Throwable ignored) { }
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44.0f), 1.0f);
                lp.leftMargin = openRepo ? dp(8.0f) : 0;
                btns.addView(copy, lp);
            }
            box.addView(btns, bbp);
        }
        overlayShowPage(frame, false, null, "about-info");
    }

    private void showWritePage() {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(SCRIM);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(1);
        box.setPadding(dp(16.0f), dp(14.0f), dp(16.0f), dp(16.0f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24.0f));
        bg.setColor(this.CARD);
        bg.setStroke(dp(1.0f), this.dark ? 536870911 : 335544320);
        box.setBackground(bg);
        frame.addView(box, new FrameLayout.LayoutParams(Ui.dialogW(this, 0.9f, 460.0f), -2, 17));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(0);
        head.setGravity(16);
        TextView t = tv("意见反馈", 17.0f, this.TITLE, true);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1.0f));
        head.addView(t);
        FrameLayout close = new FrameLayout(this);
        close.setContentDescription("关闭");
        close.setBackground(ripple(0, 22.0f));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { overlayCloseTop(); }
        });
        close.addView(icon(R.drawable.ic_close, this.BODY, 24.0f), new FrameLayout.LayoutParams(dp(24.0f), dp(24.0f), 17));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(44.0f), dp(44.0f));
        clp.leftMargin = dp(8.0f);
        head.addView(close, clp);
        box.addView(head);
        final EditText et = new EditText(this);
        et.setHint("写下遇到的问题或想提的建议…");
        et.setGravity(Gravity.TOP);
        et.setMinLines(8);
        et.setTextSize(14.0f);
        et.setTextColor(this.TITLE);
        et.setHintTextColor(this.BODY);
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(this.SOFT);
        etBg.setCornerRadius(dp(12.0f));
        et.setBackground(etBg);
        et.setPadding(dp(12.0f), dp(10.0f), dp(12.0f), dp(10.0f));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, dp(170.0f));
        elp.topMargin = dp(12.0f);
        box.addView(et, elp);
        TextView send = tv("发送", 14.0f, ACCENT_ON, true);
        send.setGravity(17);
        send.setMinHeight(dp(44.0f));
        send.setBackground(ripple(ACCENT, 12.0f));
        send.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { sendFeedback(et.getText().toString()); }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(44.0f));
        slp.topMargin = dp(12.0f);
        box.addView(send, slp);
        overlayShowPage(frame, false, null, "about-write");
    }

    private void sendFeedback(String text) {
        if (text == null || text.trim().length() == 0) {
            android.widget.Toast.makeText(this, "先写点内容", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String url = "https://github.com/mengyun250-max/eyecare-assistant/issues/new?title="
                + android.net.Uri.encode("意见反馈") + "&body=" + android.net.Uri.encode(text.trim());
        openUrl(url);
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (Throwable ignored) { }
    }

}
