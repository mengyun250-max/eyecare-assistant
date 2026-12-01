package com.eyecare.app;

import android.os.SystemClock;

/**
 * 最近前台事件环形缓存。只落诊断日志，不参与判断。
 */
final class FgRing {
    private static final int N = 24;
    private static final Object L = new Object();
    private static final String[] rows = new String[N];
    private static final long[] ts = new long[N];
    private static int next = 0;
    private static int count = 0;
    private static long dropped = 0L;
    private static long lastDumpAt = 0L;

    private FgRing() {
    }

    /** 只记录能解释前台变化的结果；重复/非应用窗口等噪声只计数。 */
    private static boolean noise(String res) {
        return "dup".equals(res) || "non_app".equals(res) || "no_window".equals(res)
                || "ignore_type".equals(res) || "self".equals(res) || "no_pkg".equals(res)
                || "null".equals(res);
    }

    static void ev(int type, String pkg, String cls, int windowId, int display, boolean focused, String res) {
        synchronized (L) {
            if (noise(res)) {
                dropped++;
                return;
            }
            String line = "type=" + type
                    + " pkg=" + brief(pkg)
                    + " cls=" + brief(cls)
                    + " win=" + windowId
                    + " d=" + display
                    + " f=" + (focused ? 1 : 0)
                    + " res=" + res;
            rows[next] = line;
            ts[next] = SystemClock.uptimeMillis();
            next = (next + 1) % N;
            if (count < N) count++;
        }
    }

    static void dump(String why) {
        dump(why, 300000L);
    }

    static void dump(String why, long minGapMs) {
        long now = SystemClock.uptimeMillis();
        synchronized (L) {
            if (now - lastDumpAt < minGapMs) return;
            lastDumpAt = now;
            Dbg.i("eyecare-fg", "ring dump (" + why + ") n=" + count + " dropped=" + dropped);
            int start = count < N ? 0 : next;
            for (int i = 0; i < count; i++) {
                int idx = (start + i) % N;
                String r = rows[idx];
                if (r != null) Dbg.i("eyecare-fg", "  t=-" + (now - ts[idx]) + "ms " + r);
            }
        }
    }

    static void reset() {
        synchronized (L) {
            for (int i = 0; i < N; i++) {
                rows[i] = null;
                ts[i] = 0L;
            }
            next = 0;
            count = 0;
            lastDumpAt = 0L;
        }
    }

    private static String brief(String s) {
        return s == null ? "?" : s;
    }
}
