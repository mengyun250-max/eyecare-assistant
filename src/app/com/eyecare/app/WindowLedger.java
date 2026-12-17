package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 窗口台账：把 getWindows() 的一次快照收束成可查询的小表。
 *
 * 前台判定不直接信任「焦点窗口」：小窗/浮窗/画中画也会拿到焦点，但它不是用户
 * 所处的主界面。这里保留每个窗口的屏幕占比，先确定主应用（全屏应用，或分屏里
 * 的焦点窗格），焦点窗口只作为辅助信息输出。
 */
final class WindowLedger {
    static final class Win {
        final int id;
        final int type;
        final int layer;
        final int display;
        final boolean active;
        final boolean focused;
        final boolean pip;
        final String pkg;
        final String cls;
        final int l;
        final int t;
        final int r;
        final int b;
        final boolean valid;
        final float wr;
        final float hr;
        final float ar;
        final boolean full;
        final boolean pane;
        final boolean small;

        Win(int id, int type, int layer, int display, boolean active, boolean focused,
            boolean pip, String pkg, String cls, int l, int t, int r, int b,
            boolean valid, float wr, float hr, float ar,
            boolean full, boolean pane, boolean small) {
            this.id = id;
            this.type = type;
            this.layer = layer;
            this.display = display;
            this.active = active;
            this.focused = focused;
            this.pip = pip;
            this.pkg = pkg;
            this.cls = cls;
            this.l = l;
            this.t = t;
            this.r = r;
            this.b = b;
            this.valid = valid;
            this.wr = wr;
            this.hr = hr;
            this.ar = ar;
            this.full = full;
            this.pane = pane;
            this.small = small;
        }

        boolean isApp() {
            // Vivo reports Telegram PhotoViewer as -1 even when active and focused.
            return type == AccessibilityWindowInfo.TYPE_APPLICATION
                    || (type == -1 && TelegramVideo.supports(pkg) && active && focused
                        && display == 0 && full && !pip);
        }

        String sizeText() {
            return l + "," + t + "," + r + "," + b;
        }
    }

    private static volatile List<Win> wins = Collections.emptyList();
    private static volatile long at = SystemClock.uptimeMillis() - 60000L;
    private static final ExecutorService REFRESH_IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Main-thread ownership. Events arriving during a read need one subsequent read.
    private static int generation;
    private static boolean refreshing;
    private static Runnable latestEvent;
    private static Runnable pendingTick;

    static boolean stale(long maxMs) {
        return SystemClock.uptimeMillis() - at > maxMs;
    }

    static void refreshAsync(AccessibilityService svc, Runnable event) {
        latestEvent = event;
        drain(svc);
    }

    static void beforeTick(AccessibilityService svc, Runnable tick) {
        pendingTick = tick;
        drain(svc);
    }

    private static void drain(AccessibilityService svc) {
        if (refreshing || (latestEvent == null && pendingTick == null)) return;
        refreshing = true;
        final int epoch = generation;
        final Runnable event = latestEvent, tick = pendingTick;
        latestEvent = pendingTick = null;
        REFRESH_IO.execute(() -> {
            List<Win> result = readWindows(svc);
            MAIN.post(() -> {
                if (epoch != generation) return;
                wins = result;
                at = SystemClock.uptimeMillis();
                refreshing = false;
                if (event != null) event.run();
                if (tick != null) tick.run();
                drain(svc);
            });
        });
    }

    static void reset() {
        generation++;
        latestEvent = pendingTick = null;
        refreshing = false;
        wins = Collections.emptyList();
        at = SystemClock.uptimeMillis() - 60000L;
    }

    static boolean pane(boolean full, float wr, float hr) {
        return !full && ((wr >= .9f && hr >= .35f) || (hr >= .8f && wr >= .35f));
    }

    private static List<Win> readWindows(AccessibilityService svc) {
        int[] size = readDisplay(svc);
        int dw = size[0], dh = size[1];
        List<Win> out = new ArrayList<Win>(6);
        try {
            List<AccessibilityWindowInfo> list = svc == null ? null : svc.getWindows();
            if (list != null) {
                int cap = Math.min(list.size(), 24);
                for (int i = 0; i < cap; i++) {
                    AccessibilityWindowInfo w = list.get(i);
                    if (w == null) continue;
                    int id = w.getId();
                    String pkg = null;
                    String cls = null;
                    try {
                        boolean needRoot = w.isActive() || w.isFocused()
                                || w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION;
                        AccessibilityNodeInfo root = needRoot ? w.getRoot() : null;
                        if (root != null) try {
                            CharSequence p = root.getPackageName();
                            if (p != null) pkg = p.toString();
                            CharSequence c = root.getClassName();
                            if (c != null) cls = c.toString();
                        } finally { root.recycle(); }
                    } catch (Throwable ignored) {
                    }
                    int display = 0;
                    if (Build.VERSION.SDK_INT >= 30) {
                        try {
                            display = w.getDisplayId();
                        } catch (Throwable ignored) {
                        }
                    }
                    Rect rect = new Rect();
                    try {
                        w.getBoundsInScreen(rect);
                    } catch (Throwable ignored) {
                    }
                    boolean valid = rect.width() > 0 && rect.height() > 0;
                    float wr = valid && dw > 0 ? rect.width() / (float) dw : 0f;
                    float hr = valid && dh > 0 ? rect.height() / (float) dh : 0f;
                    float ar = wr * hr;
                    boolean full = valid && wr >= 0.9f && hr >= 0.8f && ar >= 0.75f;
                    boolean pane = valid && pane(full, wr, hr);
                    boolean small = !full && !pane;
                    boolean pip = false;
                    if (Build.VERSION.SDK_INT >= 26) {
                        try {
                            pip = w.isInPictureInPictureMode();
                        } catch (Throwable ignored) {
                        }
                    }
                    out.add(new Win(id, w.getType(), w.getLayer(), display, w.isActive(), w.isFocused(),
                            pip, pkg, cls, rect.left, rect.top, rect.right, rect.bottom,
                            valid, wr, hr, ar, full, pane, small));
                }
            }
        } catch (Throwable t) {
            Dbg.w("eyecare-fg", "ledger refresh failed: " + t);
        }
        return out;
    }

    private static int[] readDisplay(AccessibilityService svc) {
        int w = 0;
        int h = 0;
        try {
            if (Build.VERSION.SDK_INT >= 30 && svc != null) {
                WindowManager wm = (WindowManager) svc.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    Rect r = wm.getCurrentWindowMetrics().getBounds();
                    w = r.width();
                    h = r.height();
                }
            }
        } catch (Throwable ignored) {
        }
        if (w <= 0 || h <= 0) {
            try {
                DisplayMetrics m = svc == null ? null : svc.getResources().getDisplayMetrics();
                if (m != null) {
                    w = m.widthPixels;
                    h = m.heightPixels;
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[]{w, h};
    }

    static Win byId(int id) {
        List<Win> list = wins;
        for (Win w : list) {
            if (w.id == id) return w;
        }
        return null;
    }

    /** 最近获得焦点的应用窗口；画中画也算在内，由调用方看 pip 标记。 */
    static Win focusedApp() {
        for (Win w : wins) {
            if (w.isApp() && w.display == 0 && w.focused) return w;
        }
        return null;
    }

    /**
     * 主应用：全屏应用优先；没有全屏时，分屏里认焦点窗格；再不行才退回焦点窗口。
     * 小窗/浮窗即使拿到焦点，也不会压过下面的全屏应用。
     */
    static Win topApp() {
        List<Win> list = wins;
        Win focus = focusedApp();
        Win full = null;
        List<Win> panes = new ArrayList<Win>(2);
        for (Win w : list) {
            if (!w.isApp() || w.display != 0 || !w.valid || w.pip) continue;
            if (w.full && (full == null || w.ar > full.ar
                    || (Math.abs(w.ar - full.ar) < 0.001f && w.layer > full.layer))) {
                full = w;
            }
            if (w.pane) panes.add(w);
        }
        if (focus != null && !focus.pip && focus.full) return focus;
        if (full != null) return full;
        if (panes.size() >= 2 && splitArea(panes) >= 0.8f) {
            if (focus != null && !focus.pip && focus.pane) return focus;
            return largest(panes);
        }
        if (focus != null && !focus.pip && focus.valid) return focus;
        return largestApp(list);
    }

    static boolean split() {
        List<Win> panes = new ArrayList<Win>(2);
        for (Win w : wins) {
            if (w.isApp() && w.display == 0 && w.valid && !w.pip && w.pane) panes.add(w);
        }
        return panes.size() >= 2 && splitArea(panes) >= 0.8f;
    }

    static int appWindows() {
        int n = 0;
        for (Win w : wins) {
            if (w.isApp()) n++;
        }
        return n;
    }

    static long at() {
        return at;
    }

    /** 诊断用：给出一行窗口表（最多 max 个），便于判断解析失败时目标窗口是否真的不在台账里。 */
    static String brief(int max) {
        List<Win> list = wins;
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Win w : list) {
            if (n >= max) break;
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.pkg == null ? "?" : w.pkg).append(':').append(w.type);
            if (w.focused) sb.append('F');
            if (w.active) sb.append('A');
            if (w.pip) sb.append('P');
            sb.append('@');
            if (w.valid) {
                sb.append((int) (w.wr * 100f)).append('/').append((int) (w.hr * 100f));
            } else {
                sb.append("inv");
            }
            n++;
        }
        return "n=" + list.size() + " [" + sb + "]";
    }

    private static float splitArea(List<Win> panes) {
        float best = 0f;
        for (Win a : panes) for (Win b : panes) {
            if (a == b) continue;
            if (a.r <= b.l || b.r <= a.l || a.b <= b.t || b.b <= a.t)
                best = Math.max(best, a.ar + b.ar);
        }
        return best;
    }

    private static Win largest(List<Win> candidates) {
        Win best = null;
        for (Win w : candidates) {
            if (best == null || w.ar > best.ar || (Math.abs(w.ar - best.ar) < 0.001f && w.layer > best.layer)) {
                best = w;
            }
        }
        return best;
    }

    private static Win largestApp(List<Win> list) {
        Win best = null;
        for (Win w : list) {
            if (!w.isApp() || w.display != 0 || !w.valid || w.pip) continue;
            if (best == null || w.ar > best.ar || (Math.abs(w.ar - best.ar) < 0.001f && w.layer > best.layer)) {
                best = w;
            }
        }
        return best;
    }

}
