package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

public class A11yService extends AccessibilityService {
    private static final String TAG = "eyecare-a11y";
    private static volatile boolean alive;
    private static volatile boolean attached;
    private static volatile A11yService INSTANCE;

    @Override // android.accessibilityservice.AccessibilityService
    public void onInterrupt() {
    }

    static boolean isAlive() {
        return alive;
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
        Log.i(TAG, "connected");
        A11yCaps.onConnected(this);
        Foreground.onServiceReady();
        WindowLedger.refresh(this);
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

    /**
     * 在指定包的应用窗口里点一次“播放”按钮（本地视频这类播放器不认控制器恢复命令）。
     * 只用于“我们刚按停、且它就在前台”的场景；找不到节点返回 false。
     */
    static boolean clickMediaPlay(String pkg) {
        A11yService s = INSTANCE;
        if (s == null || pkg == null || pkg.isEmpty()) return false;
        try {
            List<AccessibilityWindowInfo> wins = s.getWindows();
            Dbg.i(TAG, "a11y-play start pkg=" + pkg + " wins=" + (wins == null ? -1 : wins.size()));
            if (wins != null) {
                for (AccessibilityWindowInfo w : wins) {
                    if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root == null) continue;
                    CharSequence p = root.getPackageName();
                    if (p == null || !pkg.contentEquals(p)) continue;
                    Dbg.i(TAG, "a11y-play win match pkg=" + pkg);
                    if (clickPlayIn(root, 0, new int[]{0})) {
                        Dbg.i(TAG, "a11y-play click ok pkg=" + pkg);
                        return true;
                    }
                    // 控件隐藏 / 前台还没切回来：点画面 → 等一拍 → 再找“播放”，最多两轮
                    for (int round = 0; round < 2; round++) {
                        clickSurface(root);
                        Thread.sleep(500L);
                        for (AccessibilityWindowInfo w2 : s.getWindows()) {
                            if (w2 == null || w2.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                            AccessibilityNodeInfo r2 = w2.getRoot();
                            if (r2 == null) continue;
                            CharSequence p2 = r2.getPackageName();
                            if (p2 == null || !pkg.contentEquals(p2)) continue;
                            if (clickPlayIn(r2, 0, new int[]{0})) {
                                Dbg.i(TAG, "a11y-play click ok after-surface pkg=" + pkg + " round=" + round);
                                return true;
                            }
                        }
                    }
                }
            }
            AccessibilityNodeInfo root = s.getRootInActiveWindow();
            if (root != null) {
                CharSequence p = root.getPackageName();
                if (p != null && pkg.contentEquals(p)
                        && clickPlayIn(root, 0, new int[]{0})) {
                    Log.i(TAG, "clickMediaPlay ok(active) pkg=" + pkg);
                    return true;
                }
            }
        } catch (Throwable t) {
            Dbg.w(TAG, "a11y-play error: " + t);
        }
        Dbg.i(TAG, "a11y-play miss pkg=" + pkg);
        return false;
    }

    /** 播放器控件会自动隐藏；先点一下画面中部把控件叫出来。 */
    private static boolean tapCenter(A11yService s, AccessibilityNodeInfo root) {
        try {
            Rect r = new Rect();
            root.getBoundsInScreen(r);
            if (r.width() <= 0 || r.height() <= 0) return false;
            Path path = new Path();
            path.moveTo(r.exactCenterX(), r.exactCenterY());
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0L, 60L);
            GestureDescription g = new GestureDescription.Builder().addStroke(stroke).build();
            boolean ok = s.dispatchGesture(g, null, null);
            Dbg.i(TAG, "a11y-play tap center=(" + r.exactCenterX() + "," + r.exactCenterY() + ") ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Dbg.w(TAG, "a11y-play tap: " + t);
            return false;
        }
    }

    /** 控件隐藏时，点最大的可点击节点（视频画面）把控件叫出来。 */
    private static boolean clickSurface(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo[] best = new AccessibilityNodeInfo[1];
        long[] area = new long[]{0};
        findClickable(root, 0, new int[]{0}, best, area);
        if (best[0] == null) return false;
        try {
            boolean ok = best[0].performAction(AccessibilityNodeInfo.ACTION_CLICK);
            Dbg.i(TAG, "a11y-play click-surface ok=" + ok + " area=" + area[0]);
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void findClickable(AccessibilityNodeInfo n, int depth, int[] budget,
                                      AccessibilityNodeInfo[] best, long[] area) {
        if (n == null || depth > 30 || budget[0] > 1200) return;
        budget[0]++;
        try {
            if (n.isClickable()) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                long a = (long) r.width() * r.height();
                if (a > area[0]) { area[0] = a; best[0] = n; }
            }
        } catch (Throwable ignored) {
            // ignore
        }
        int c;
        try { c = n.getChildCount(); } catch (Throwable t) { return; }
        for (int i = 0; i < c; i++) {
            try { findClickable(n.getChild(i), depth + 1, budget, best, area); } catch (Throwable ignored) { }
        }
    }

    private static boolean clickPlayIn(AccessibilityNodeInfo node, int depth, int[] budget) {
        if (node == null || depth > 30 || budget[0] > 1200) return false;
        budget[0]++;
        if (isPlayLabel(node)) {
            Dbg.i(TAG, "a11y-play label=" + labelOf(node));
            AccessibilityNodeInfo c = node;
            for (int i = 0; i < 4 && c != null; i++) {
                if (c.isClickable() && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Dbg.i(TAG, "a11y-play clicked depth=" + i);
                    return true;
                }
                try { c = c.getParent(); } catch (Throwable t) { break; }
            }
        }
        int n;
        try { n = node.getChildCount(); } catch (Throwable t) { return false; }
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo ch;
            try { ch = node.getChild(i); } catch (Throwable t) { continue; }
            if (clickPlayIn(ch, depth + 1, budget)) return true;
        }
        return false;
    }

    private static String labelOf(AccessibilityNodeInfo n) {
        String t = "";
        try {
            CharSequence x = n.getText();
            CharSequence d = n.getContentDescription();
            t = (x == null ? "" : x.toString()) + "|" + (d == null ? "" : d.toString());
        } catch (Throwable ignored) {
            // ignore
        }
        return t;
    }

    private static boolean isPlayLabel(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        try {
            CharSequence t = n.getText();
            if (t != null) sb.append(t);
            CharSequence d = n.getContentDescription();
            if (d != null) sb.append(' ').append(d);
        } catch (Throwable t) {
            return false;
        }
        String s = sb.toString();
        if (s.isEmpty() || s.contains("暂停")) return false;
        return s.equals("播放") || s.contains("继续播放")
                || s.equalsIgnoreCase("play") || s.contains("Play");
    }
}
