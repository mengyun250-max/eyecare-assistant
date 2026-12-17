package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

/**
 * 无障碍事件归一化：窗口变化只更新台账，窗口状态变化才可能更新前台。
 * 焦点窗口只作为辅助信息；主应用由窗口台账按面积与分屏关系确定。
 *
 * 应用启动时，状态事件可能先于目标窗口进入台账：解析失败时保留旧快照并做有界重试；
 * 桌面还在前台而应用事件先到时，用事件建立一个临时快照，等台账追上来再校正。
 */
final class A11yEvents {
    static final int TYPE_STATE = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
    static final int TYPE_WINDOWS = AccessibilityEvent.TYPE_WINDOWS_CHANGED;
    static final int TYPE_CLICK = AccessibilityEvent.TYPE_VIEW_CLICKED;
    static final int TYPE_LONG_CLICK = AccessibilityEvent.TYPE_VIEW_LONG_CLICKED;
    static final int TYPE_SCROLL = AccessibilityEvent.TYPE_VIEW_SCROLLED;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long[] RETRY_MS = {120L, 240L, 480L};

    private static String lastKey;
    private static long lastAt;

    private static Runnable pending;
    private static int pendingTry;
    private static int pendingType;
    private static String pendingPkg;
    private static String pendingCls;
    private static int pendingWin = -1;

    private A11yEvents() {
    }

    static void reset() {
        lastKey = null;
        lastAt = 0L;
        clearPending();
    }

    static void onEvent(AccessibilityService svc, AccessibilityEvent e) {
        if (e == null) {
            FgRing.ev(0, null, null, -1, 0, false, "null");
            return;
        }
        int type = e.getEventType();
        CharSequence pn = e.getPackageName();
        String pkg = pn == null ? null : pn.toString();
        String cls = str(e.getClassName());
        int win = e.getWindowId();

        // 输入事件只记“谁碰了什么”，不进入前台判定：窗口台账已经负责前台，
        // 这里多收三种事件只是为了让恢复逻辑知道用户是否刚动过手机。
        if (type == TYPE_CLICK || type == TYPE_LONG_CLICK || type == TYPE_SCROLL) {
            if (pkg != null) {
                String desc = cls;
                UserInput.note(pkg, desc);
                if (type != TYPE_SCROLL) Dbg.i("input", "ev=" + type + " pkg=" + pkg + " " + desc);
            }
            return;
        }

        if (pkg == null) {
            if (type != TYPE_WINDOWS) {
                FgRing.ev(type, null, cls, win, 0, false, "no_pkg");
                return;
            }
            if (!A11yCaps.full()) return;
            refreshAndSync(svc, type, null, cls, win, "ledger");
            return;
        }
        // 自身应用也是前台候选：MainActivity 进入前台时必须刷新台账与快照。
        // 事件模式没有窗口结构，无法区分 Activity 与悬浮层，仍按自身事件忽略。
        boolean self = svc != null && svc.getPackageName().equals(pkg);
        if (self && !A11yCaps.full()) {
            FgRing.ev(type, pkg, cls, win, 0, false, "self");
            return;
        }

        if (type == TYPE_WINDOWS) {
            if (!A11yCaps.full()) return;
            refreshAndSync(svc, type, pkg, cls, win, self ? "self_win" : "ledger");
            return;
        }
        if (type != TYPE_STATE) {
            FgRing.ev(type, pkg, cls, win, 0, false, "ignore_type");
            return;
        }
        if (isTransient(cls)) {
            FgRing.ev(type, pkg, cls, win, 0, false, "transient");
            return;
        }

        long now = SystemClock.uptimeMillis();
        String key = pkg + "|" + cls + "|" + win;
        if (key.equals(lastKey) && now - lastAt < 200L) {
            FgRing.ev(type, pkg, cls, win, 0, false, "dup");
            return;
        }
        lastKey = key;
        lastAt = now;

        if (!A11yCaps.full()) {
            Foreground.onEvent(pkg, cls);
            FgRing.ev(type, pkg, cls, win, 0, false, "event");
            return;
        }

        // 焦点可能刚变，状态事件也做 100ms 节流；刷新放后台线程，主线程只做 sync。
        refreshAndSync(svc, type, pkg, cls, win, self ? "self_state" : "window");
    }

    /**
     * 从台账算出主应用与焦点应用，只有主应用/焦点发生变化时才更新前台快照。
     * 小窗盖住全屏应用时：主应用仍是底层全屏应用，焦点应用单独记录。
     */
    static Foreground.Snap publishCurrent() {
        WindowLedger.Win primary = WindowLedger.topApp();
        if (primary == null || primary.pkg == null || primary.pkg.isEmpty()) return null;
        WindowLedger.Win focus = WindowLedger.focusedApp();
        boolean floating = focus != null && focus.id != primary.id;
        Foreground.onTop(primary.pkg, primary.cls, primary.id, primary.display,
                WindowLedger.appWindows() > 1, floating, focus == null ? null : focus.pkg,
                floating, focus != null && focus.pip, WindowLedger.split());
        return Foreground.snap();
    }

    private static boolean sync(AccessibilityService svc, int type, String evPkg,
                                String evCls, int evWin, String res) {
        WindowLedger.Win primary = WindowLedger.topApp();
        if (primary == null || primary.pkg == null || primary.pkg.isEmpty()) {
            // 窗口表里没有应用（最近任务/系统过渡）时，保留已确认的用户应用，
            // 不用空表覆盖它；桌面出现时会由下面的正常路径更新。
            Foreground.Snap cur = Foreground.snap();
            if (cur != null && cur.pkg != null && !cur.pkg.isEmpty()
                    && !isSelf(svc, cur.pkg)
                    && !Foreground.launcherLike(cur.pkg) && userApp(svc, cur.pkg)) {
                long age = System.currentTimeMillis() - cur.at;
                if (age <= HOLD_MAX_MS) {
                    FgRing.ev(type, cur.pkg, cur.cls, cur.win, cur.display, false, "keep_no_app");
                    Dbg.i("eyecare-fg", "hold cur=" + cur.pkg + " no_app");
                    return true;
                }
                if (refreshStale(svc, "no_app", cur.pkg)) return true;
            }
            FgRing.ev(type, evPkg, evCls, evWin, 0, false, "no_app");
            scheduleRetry(svc, "no_app", type, evPkg, evCls, evWin);
            return false;
        }

        boolean self = isSelf(svc, evPkg);

        // 桌面还在前台，但应用已经发来状态事件：快速切换时窗口可能整段不在台账里，
        // 用事件建立临时快照，等真实窗口事件再校正；只接受用户安装的应用。
        if (type == TYPE_STATE && evPkg != null && !self
                && !evPkg.equals(primary.pkg)
                && Foreground.launcherLike(primary.pkg)
                && Foreground.plausiblePkg(evPkg)
                && userApp(svc, evPkg)) {
            Foreground.onTop(evPkg, evCls, evWin, 0, false, false, null, false, false, false);
            FgRing.ev(type, evPkg, evCls, evWin, 0, false, "bridge");
            Dbg.i("eyecare-fg", "bridge pkg=" + evPkg + " over=" + primary.pkg);
            return false;
        }

        // 窗口结构变化不能把一个已确认的用户应用降级成桌面；真正的桌面切换
        // 会以 TYPE_WINDOW_STATE_CHANGED 到达，走后面的正常更新。
        Foreground.Snap cur0 = Foreground.snap();
        if (type == TYPE_WINDOWS && Foreground.launcherLike(primary.pkg)
                && cur0 != null && cur0.pkg != null && !cur0.pkg.isEmpty()
                && Foreground.plausiblePkg(cur0.pkg)
                && !isSelf(svc, cur0.pkg)
                && !Foreground.launcherLike(cur0.pkg)
                && userApp(svc, cur0.pkg)) {
            long age0 = System.currentTimeMillis() - cur0.at;
            if (age0 <= HOLD_MAX_MS) {
                FgRing.ev(type, cur0.pkg, cur0.cls, cur0.win, cur0.display, false, "hold");
                Dbg.i("eyecare-fg", "hold pkg=" + cur0.pkg + " over=" + primary.pkg);
                return true;
            }
            if (refreshStale(svc, "windows", cur0.pkg)) return true;
        }

        boolean missingWin = evWin >= 0 && WindowLedger.byId(evWin) == null;
        if (missingWin && evPkg != null && !self
                && !evPkg.equals(primary.pkg)
                && Foreground.plausiblePkg(evPkg)
                && !Foreground.launcherLike(evPkg)
                && userApp(svc, evPkg)) {
            FgRing.ev(type, evPkg, evCls, evWin, 0, false, "wait_win");
            scheduleRetry(svc, "wait_win", type, evPkg, evCls, evWin);
            return false;
        }

        WindowLedger.Win focus = WindowLedger.focusedApp();
        String focusPkg = null;
        if (focus != null && focus.pkg != null && !focus.pkg.isEmpty()
                && !focus.pkg.equals(primary.pkg)) {
            focusPkg = focus.pkg;
        }
        boolean pip = focus != null && focus.pip;
        boolean floating = focus != null && focus.id != primary.id;
        boolean split = WindowLedger.split();
        boolean multi = WindowLedger.appWindows() > 1;

        Foreground.Snap cur = Foreground.snap();
        boolean changed = cur == null
                || cur.win != primary.id || cur.multi != multi
                || !primary.pkg.equals(cur.pkg)
                || !eq(focusPkg, cur.focusedPkg)
                || cur.floating != floating
                || cur.pip != pip
                || cur.split != split;
        if (!changed) {
            clearPending();
            return true;
        }

        publishCurrent();
        StringBuilder extra = new StringBuilder();
        if (focusPkg != null) extra.append(" focus=").append(focusPkg);
        if (floating) extra.append(" float=1");
        if (pip) extra.append(" pip=1");
        if (split) extra.append(" split=1");
        FgRing.ev(type, primary.pkg, primary.cls, primary.id, primary.display,
                primary.focused, res + extra);
        clearPending();
        return true;
    }

    /**
     * 台账过期时把 getWindows()/getRoot() 挪到后台线程，刷新完成后回主线程 sync。
     * 100ms 内的事件直接复用现有台账，避免这类高频事件把主线程顶住。
     */
    private static void refreshAndSync(final AccessibilityService svc, final int type,
                                       final String pkg, final String cls, final int win,
                                       final String res) {
        if (type != TYPE_WINDOWS && !WindowLedger.stale(100L)) {
            sync(svc, type, pkg, cls, win, res);
            return;
        }
        WindowLedger.refreshAsync(svc, new Runnable() {
            @Override
            public void run() {
                if (A11yService.isAlive()) sync(svc, type, pkg, cls, win, res);
            }
        });
    }

    /** 解析失败/台账未跟上时，有界地晚一点再算一次；合并事件，不做无限轮询。 */
    private static void scheduleRetry(AccessibilityService svc, String why, int type,
                                      String pkg, String cls, int win) {
        if (svc == null || !A11yService.isAlive()) return;
        // 已有一条重试在等：只更新目标，不再叠加计时器。
        if (pending != null) {
            pendingType = type;
            pendingPkg = pkg;
            pendingCls = cls;
            pendingWin = win;
            return;
        }
        if (pendingTry >= RETRY_MS.length) {
            Foreground.Snap cs = Foreground.snap();
            Dbg.i("eyecare-fg", "pend giveup " + why + " ev=" + pkg + "/" + win
                    + " snap=" + (cs == null ? null : cs.pkg)
                    + " age=" + (SystemClock.uptimeMillis() - WindowLedger.at()) + "ms"
                    + " wins=" + WindowLedger.brief(8));
            pending = null;
            pendingTry = 0;
            return;
        }
        pendingType = type;
        pendingPkg = pkg;
        pendingCls = cls;
        pendingWin = win;
        final AccessibilityService s = svc;
        final int n = pendingTry++;
        long delay = RETRY_MS[n];
        Dbg.i("eyecare-fg", "pend " + why + " try=" + (n + 1) + "/" + RETRY_MS.length
                + " delay=" + delay + "ms pkg=" + pkg);
        pending = new Runnable() {
            @Override
            public void run() {
                pending = null;
                if (!A11yService.isAlive()) return;
                refreshAndSync(s, pendingType, pendingPkg, pendingCls, pendingWin, "retry");
            }
        };
        MAIN.postDelayed(pending, delay);
    }

    private static void clearPending() {
        if (pending != null) MAIN.removeCallbacks(pending);
        pending = null;
        pendingTry = 0;
        pendingPkg = null;
        pendingCls = null;
        pendingWin = -1;
    }

    private static boolean userApp(AccessibilityService svc, String pkg) {
        if (svc == null || pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = svc.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                    | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 台帐为空时沿用旧快照最长 2.5s；过期改用使用记录，避免前台被旧值粘住。 */
    private static final long HOLD_MAX_MS = 2500L;

    /** 旧快照过期时用使用记录补一次；返回 true 表示快照已刷新。 */
    private static boolean refreshStale(AccessibilityService svc, String why, String curPkg) {
        String u = Foreground.fromUsage(svc);
        if (u != null && Foreground.plausiblePkg(u) && !Foreground.launcherLike(u)
                && !isSelf(svc, u) && userApp(svc, u)) {
            Foreground.onUsage(u);
            Dbg.i("eyecare-fg", "hold expired " + why + " cur=" + curPkg + " usage=" + u);
            return true;
        }
        Dbg.i("eyecare-fg", "hold expired " + why + " cur=" + curPkg + " no_usage");
        return false;
    }

    private static boolean isSelf(AccessibilityService svc, String pkg) {
        return svc != null && pkg != null && svc.getPackageName().toString().equals(pkg);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    static boolean isTransient(String cls) {
        if (cls == null) return false;
        String s = cls.toLowerCase(java.util.Locale.ROOT);
        return s.contains("softinput") || s.contains("inputmethod") || s.contains("toast")
                || s.contains("popupwindow") || s.contains("popupwindowanchor")
                || s.contains("notification");
    }

    private static String str(CharSequence cs) {
        return cs == null ? null : cs.toString();
    }
}
