package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 无障碍服务：窗口台账、前台快照，以及“本地播放器”的播放按钮操作。
 *
 * <p>本地播放器不认 MediaSession 的恢复命令，也不发通知；暂停后视频画面上的
 * 控件会露出来，恢复只能点它的“播放”按钮。这里只做“找到唯一可点的播放控件并
 * 点一下”，不做手势、不按坐标、不猜位置：找不到或找到多个一律返回失败，
 * 由调用方保持暂停。
 */
public class A11yService extends AccessibilityService {
    private static final String TAG = "eyecare-a11y";
    private static volatile boolean alive;
    private static volatile boolean attached;
    private static volatile A11yService INSTANCE;

    /** clickPlayUnique 的结果。 */
    static final int CLICK_NONE = 0;
    static final int CLICK_OK = 1;
    static final int CLICK_ALREADY = 2;
    static final int CLICK_AMBIGUOUS = 3;
    static final int CLICK_FAILED = 4;

    @Override // android.accessibilityservice.AccessibilityService
    public void onInterrupt() {
    }

    static boolean isAlive() {
        return alive;
    }

    static boolean refreshForReminder(Runnable ready) {
        A11yService service = INSTANCE;
        if (!alive || service == null || !A11yCaps.full()) return false;
        WindowLedger.beforeTick(service, ready);
        return true;
    }

    static boolean isAttached() {
        return attached;
    }

    @Override // android.app.Service
    public void onCreate() {
        super.onCreate();
        attached = true;
    }

    @Override // android.accessibilityservice.AccessibilityService
    protected void onServiceConnected() {
        super.onServiceConnected();
        attached = true;
        alive = true;
        INSTANCE = this;
        Dbg.i(TAG, "connected");
        A11yCaps.onConnected(this);
        Foreground.onServiceReady();
        WindowLedger.refreshAsync(this, A11yEvents::publishCurrent);
        ReminderService.ensureRunning(this);
    }

    @Override // android.accessibilityservice.AccessibilityService
    public void onAccessibilityEvent(AccessibilityEvent accessibilityEvent) {
        A11yEvents.onEvent(this, accessibilityEvent);
    }

    @Override // android.app.Service
    public void onDestroy() {
        alive = false;
        INSTANCE = null;
        attached = false;
        A11yCaps.onGone();
        Foreground.onA11yGone();
        super.onDestroy();
    }

    @Override // android.app.Service
    public boolean onUnbind(android.content.Intent intent) {
        alive = false;
        INSTANCE = null;
        attached = false;
        A11yCaps.onGone();
        Foreground.onA11yGone();
        return super.onUnbind(intent);
    }

    /** 目标包的窗口里是否恰好有一个可点的“播放”控件（用于暂停后判断能否恢复）。 */
    static boolean hasPlayControl(String pkg) {
        return findCandidates(pkg).size() == 1;
    }

    /** 目标包里是否已经出现“暂停”控件（用于恢复后验证是否真的播起来了）。 */
    static boolean hasPauseControl(String pkg) {
        return hasPauseLabel(pkg);
    }

    /** 诊断用：当前窗口与根节点概要，只在扫描失败时打进日志，便于判断控件是否根本没画出来。 */
    static String describeWindows() {
        A11yService s = INSTANCE;
        if (s == null) return "no-service";
        StringBuilder sb = new StringBuilder();
        try {
            List<AccessibilityWindowInfo> wins = s.getWindows();
            if (wins == null) return "no-wins";
            int n = 0;
            for (AccessibilityWindowInfo w : wins) {
                if (w == null) continue;
                if (n++ >= 5) {
                    sb.append(";...");
                    break;
                }
                if (sb.length() > 0) sb.append(';');
                CharSequence p = null;
                int kids = -1;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null) {
                    try {
                        p = root.getPackageName();
                    } catch (Throwable ignored) {
                        // ignore
                    }
                    try {
                        kids = root.getChildCount();
                    } catch (Throwable ignored) {
                        // ignore
                    }
                    root.recycle();
                }
                sb.append(w.getType()).append(':').append(shortPkg(p)).append(":n=").append(kids);
            }
        } catch (Throwable t) {
            sb.append("err=").append(t);
        }
        return sb.toString();
    }

    private static String shortPkg(CharSequence p) {
        if (p == null) return "?";
        String s = p.toString();
        int i = s.lastIndexOf('.');
        return i > 0 ? s.substring(i + 1) : s;
    }

    /**
     * 唯一播放控件：恰好一个可点祖先时点它；有暂停控件说明已经在播；
     * 0 个或多个一律不动。
     */
    static int clickPlayUnique(String pkg, java.util.function.BooleanSupplier allowed) {
        A11yService s = INSTANCE;
        if (s == null || pkg == null || pkg.isEmpty()) return CLICK_NONE;
        if (hasPauseLabel(pkg)) return CLICK_ALREADY;
        Set<AccessibilityNodeInfo> cands = findCandidates(pkg);
        if (cands.isEmpty()) return CLICK_NONE;
        if (cands.size() > 1) {
            Dbg.i(TAG, "a11y-play ambiguous pkg=" + pkg + " n=" + cands.size());
            return CLICK_AMBIGUOUS;
        }
        AccessibilityNodeInfo node = cands.iterator().next();
        // 点击策略：先试节点/可点祖先的 ACTION_CLICK；点不动就用手势点
        // 这个“播放”控件自己的屏幕范围中心（不是窗口中心，也不是盲点）。
        if (!allowed.getAsBoolean() || !isCurrentPlay(pkg, node)) return CLICK_NONE;
        if (tryNodeClick(node)) {
            Dbg.i(TAG, "a11y-play clicked pkg=" + pkg);
            return CLICK_OK;
        }
        if (tapNodeCenter(pkg, node, allowed)) {
            Dbg.i(TAG, "a11y-play gesture pkg=" + pkg);
            return CLICK_OK;
        }
        return CLICK_FAILED;
    }

    private static boolean hasPauseLabel(String pkg) {
        boolean[] pause = new boolean[]{false};
        walkPackage(pkg, null, pause);
        return pause[0];
    }

    /** “播放”控件本身（不再要求有可点祖先）；同一按钮的嵌套节点按屏幕范围去重。 */
    private static Set<AccessibilityNodeInfo> findCandidates(String pkg) {
        List<AccessibilityNodeInfo> plays = new ArrayList<AccessibilityNodeInfo>();
        walkPackage(pkg, plays, null);
        Set<AccessibilityNodeInfo> out = new LinkedHashSet<AccessibilityNodeInfo>();
        Set<String> seen = new LinkedHashSet<String>();
        Rect r = new Rect();
        for (AccessibilityNodeInfo n : plays) {
            try {
                n.getBoundsInScreen(r);
                String key = r.left + "," + r.top + "," + r.right + "," + r.bottom;
                if (seen.add(key)) out.add(n);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        return out;
    }

    /** 依次尝试节点本身和最多 4 层父节点上的 ACTION_CLICK。 */
    private static boolean tryNodeClick(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo c = node;
        for (int i = 0; i < 5 && c != null; i++) {
            try {
                if (c.isEnabled() && c.isClickable()
                        && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
                c = c.getParent();
            } catch (Throwable t) {
                return false;
            }
        }
        return false;
    }

    /**
     * 手势点击节点自己的屏幕范围中心（clip 到屏幕内）。只在节点点击失败时使用；
     * 目标必须仍是这个“播放”控件，避免点到别处。
     */
    private static boolean tapNodeCenter(String pkg, AccessibilityNodeInfo node,
                                         java.util.function.BooleanSupplier allowed) {
        final Rect r = new Rect();
        try {
            node.getBoundsInScreen(r);
        } catch (Throwable t) {
            return false;
        }
        if (r.isEmpty()) return false;
        A11yService s = INSTANCE;
        if (s == null) return false;
        DisplayMetrics dm = s.getResources().getDisplayMetrics();
        int cx = Math.min(Math.max(r.centerX(), 0), dm.widthPixels - 1);
        int cy = Math.min(Math.max(r.centerY(), 0), dm.heightPixels - 1);
        return tapChecked(pkg, cx, cy, "node", () -> {
            if (!allowed.getAsBoolean() || !isCurrentPlay(pkg, node)) return false;
            Rect current = new Rect();
            node.getBoundsInScreen(current);
            return current.equals(r) && current.contains(cx, cy);
        });
    }

    private static boolean isCurrentPlay(String pkg, AccessibilityNodeInfo node) {
        AccessibilityNodeInfo root = focusedRoot(pkg);
        if (root == null) return false;
        try {
            return root.getWindowId() == node.getWindowId() && node.refresh()
                    && pkgMatches(node, pkg) && node.isVisibleToUser() && node.isEnabled()
                    && isPlayLabel(node);
        } finally {
            root.recycle();
        }
    }

    // PhotoViewer uses LAST_APPLICATION_WINDOW (99), exposed as -1 on vivo.
    // Require the actual window root package, never just the usage history.
    static int telegramViewer(String pkg, Rect out) {
        A11yService s = INSTANCE;
        if (s == null || !TelegramVideo.supports(pkg)) return -1;
        DisplayMetrics dm = s.getResources().getDisplayMetrics();
        for (AccessibilityWindowInfo w : s.getWindows()) {
            if (w == null || w.getType() != -1 || !w.isActive() || !w.isFocused()
                    || (android.os.Build.VERSION.SDK_INT >= 30 && w.getDisplayId() != 0)
                    || (android.os.Build.VERSION.SDK_INT >= 26 && w.isInPictureInPictureMode())) continue;
            Rect b = new Rect();
            w.getBoundsInScreen(b);
            if (b.left != 0 || b.top != 0 || b.width() < dm.widthPixels * .9f
                    || b.height() < dm.heightPixels * .9f) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            try {
                if (!pkgMatches(root, pkg)) continue;
                out.set(b);
                return w.getId();
            } finally {
                root.recycle();
            }
        }
        return -1;
    }

    static AccessibilityNodeInfo focusedRoot(String pkg) {
        A11yService s = INSTANCE;
        if (s == null || android.os.Build.VERSION.SDK_INT < 24) return null;
        AccessibilityNodeInfo root = s.getRootInActiveWindow();
        if (root == null) return null;
        AccessibilityWindowInfo w = root.getWindow();
        try {
            if (pkgMatches(root, pkg) && w != null && w.isActive() && w.isFocused()
                    && (android.os.Build.VERSION.SDK_INT < 30 || w.getDisplayId() == 0)
                    && (android.os.Build.VERSION.SDK_INT < 26 || !w.isInPictureInPictureMode())) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) return root;
                if (w.getType() == -1 && TelegramVideo.supports(pkg)) {
                    Rect rect = new Rect();
                    w.getBoundsInScreen(rect);
                    DisplayMetrics dm = s.getResources().getDisplayMetrics();
                    if (rect.width() >= dm.widthPixels * .9f
                            && rect.height() >= dm.heightPixels * .8f) return root;
                }
            }
            root.recycle();
            return null;
        } finally {
            if (w != null) w.recycle();
        }
    }

    static boolean tapChecked(String pkg, int cx, int cy, String why,
                              java.util.function.BooleanSupplier allowed) {
        final A11yService s = INSTANCE;
        if (s == null) return false;
        final long deadline = SystemClock.uptimeMillis() + 300L;
        Path path = new Path();
        path.moveTo(cx, cy);
        final GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, "telegram".equals(why) ? 32L : 60L))
                .build();
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] done = new boolean[1];
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (allowed != null && (SystemClock.uptimeMillis() > deadline || !allowed.getAsBoolean())) {
                        latch.countDown();
                        return;
                    }
                    if (!s.dispatchGesture(g, new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription d) {
                            done[0] = true;
                            latch.countDown();
                        }

                        @Override
                        public void onCancelled(GestureDescription d) {
                            latch.countDown();
                        }
                    }, null)) latch.countDown();
                } catch (Throwable t) {
                    latch.countDown();
                }
            }
        });
        try {
            latch.await(1200L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Dbg.i(TAG, "a11y-play gesture-press pkg=" + pkg + " at=" + cx + "," + cy
                + " why=" + why + " ok=" + done[0]);
        return done[0];
    }

    /** 提醒页（我们自己的浮层）是否还在窗口列表里。 */
    static boolean hasOwnWindow(String pkg) {
        A11yService s = INSTANCE;
        if (s == null || pkg == null) return false;
        try {
            List<AccessibilityWindowInfo> wins = s.getWindows();
            if (wins == null) return false;
            for (AccessibilityWindowInfo w : wins) {
                if (w == null) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null && pkg.contentEquals(root.getPackageName())) return true;
            }
        } catch (Throwable ignored) {
            // ignore
        }
        return false;
    }

    /** 收起提醒页后等我们自己的窗口真正消失（最多 budgetMs），消失返回 true。 */
    static boolean waitOwnWindowGone(String pkg, long budgetMs) {
        long until = SystemClock.uptimeMillis() + Math.max(0L, budgetMs);
        while (hasOwnWindow(pkg)) {
            if (SystemClock.uptimeMillis() >= until) return false;
            try {
                Thread.sleep(10L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private static void walkPackage(String pkg, List<AccessibilityNodeInfo> plays, boolean[] pause) {
        A11yService s = INSTANCE;
        if (s == null) return;
        try {
            List<AccessibilityWindowInfo> wins = s.getWindows();
            if (wins != null) {
                for (AccessibilityWindowInfo w : wins) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root == null || !pkgMatches(root, pkg)) continue;
                    walk(root, 0, new int[]{0}, plays, pause);
                }
            }
            AccessibilityNodeInfo active = s.getRootInActiveWindow();
            if (active != null && pkgMatches(active, pkg)) {
                walk(active, 0, new int[]{0}, plays, pause);
            }
        } catch (Throwable t) {
            Dbg.w(TAG, "a11y-play scan: " + t);
        }
    }

    private static boolean pkgMatches(AccessibilityNodeInfo n, String pkg) {
        try {
            CharSequence p = n.getPackageName();
            return p != null && pkg.contentEquals(p);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void walk(AccessibilityNodeInfo n, int depth, int[] budget,
                             List<AccessibilityNodeInfo> plays, boolean[] pause) {
        if (n == null || depth > 30 || budget[0] > 1200) return;
        budget[0]++;
        try {
            if (n.isVisibleToUser()) {
                if (isPauseLabel(n)) {
                    if (pause != null) pause[0] = true;
                } else if (isPlayLabel(n) && plays != null) {
                    plays.add(n);
                }
            }
        } catch (Throwable ignored) {
            // ignore
        }
        int c;
        try {
            c = n.getChildCount();
        } catch (Throwable t) {
            return;
        }
        for (int i = 0; i < c; i++) {
            try {
                walk(n.getChild(i), depth + 1, budget, plays, pause);
            } catch (Throwable ignored) {
                // ignore
            }
        }
    }

    private static String labelOf(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        try {
            CharSequence t = n.getText();
            if (t != null) sb.append(t);
            CharSequence d = n.getContentDescription();
            if (d != null) sb.append(' ').append(d);
        } catch (Throwable ignored) {
            // ignore
        }
        return sb.toString().trim();
    }

    private static boolean isPlayLabel(AccessibilityNodeInfo n) {
        String s = labelOf(n);
        if (s.isEmpty() || s.contains("暂停")) return false;
        return MediaGuardCore.playLabel(s) || (n.getText() != null && n.getContentDescription() != null
                && n.getText().toString().contentEquals(n.getContentDescription())
                && MediaGuardCore.playLabel(n.getText().toString()));
    }

    private static boolean isPauseLabel(AccessibilityNodeInfo n) {
        String s = labelOf(n);
        if (s.isEmpty()) return false;
        return s.contains("暂停") || s.equalsIgnoreCase("pause")
                || s.contains("Pause") || s.contains("PAUSE");
    }
}
