package com.eyecare.app;

/**
 * 最近若干个应用的最后一次用户输入（点击/长按/滚动）的包名与时间。
 *
 * <p>只回答两个问题：某个包在某一时刻之后有没有被用户碰过；某一时刻之后
 * 除本应用外有没有任何输入。用于“用户动过就别恢复”“关掉提醒页后立刻操作就
 * 别抢焦点恢复”这两条产品规则，不参与暂停/恢复本身的判定。
 *
 * <p>窗口很小（16 个包名），不做持久化：进程重启后的补恢复本来也不该替用户做
 * 这类精细判断，宁可少恢复。
 */
final class UserInput {

    private static final int N = 16;

    private static final String[] PKGS = new String[N];
    private static final long[] AT = new long[N];


    private UserInput() {
    }

    /** 最近一次输入事件的简要描述，只用于诊断日志。 */
    private static String lastDesc;

    static synchronized void note(String pkg) {
        note(pkg, null);
    }

    static synchronized void note(String pkg, String desc) {
        if (pkg == null || pkg.isEmpty()) return;
        lastDesc = pkg + " " + (desc == null ? "" : desc);
        // A burst of scroll events in one window must not erase another
        // player's manual pause. Keep one timestamp per package.
        int i = 0;
        for (int j = 0; j < N; j++) {
            if (pkg.equals(PKGS[j]) || PKGS[j] == null) {
                i = j;
                break;
            }
            if (AT[j] < AT[i]) i = j;
        }
        PKGS[i] = pkg;
        AT[i] = System.currentTimeMillis();
    }

    static synchronized String lastDesc() {
        return lastDesc == null ? "" : lastDesc;
    }

    /** 指定包在 sinceMs 之后有没有被碰过。 */
    static synchronized boolean touchedSince(String pkg, long sinceMs) {
        if (pkg == null) return false;
        for (int i = 0; i < N; i++) {
            if (pkg.equals(PKGS[i]) && AT[i] > sinceMs) return true;
        }
        return false;
    }

    /** sinceMs 之后除 exclude 包外，有没有任何输入。 */
    static synchronized boolean anySince(long sinceMs, String exclude) {
        for (int i = 0; i < N; i++) {
            if (AT[i] <= sinceMs) continue;
            if (exclude != null && exclude.equals(PKGS[i])) continue;
            return true;
        }
        return false;
    }
}
