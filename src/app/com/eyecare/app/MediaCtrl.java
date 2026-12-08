package com.eyecare.app;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒体会话读取（只依赖通知监听）与系统包过滤。
 *
 * <p>历史版本还在这里跑 Shizuku 引擎（读 dumpsys、发媒体键）；媒体暂停改成
 * 通知监听实现后这些路径全部移除，本类只留下 MediaGuard 与能力检测共用的部分。
 */
final class MediaCtrl {

    static final String TAG = "eyecare-media";

    private MediaCtrl() {
    }

    private static ComponentName comp(Context context) {
        return new ComponentName(context, NotifListener.class);
    }

    /** 通知监听能拿到的全部会话；没有授权时返回空表（不抛给调用方）。 */
    static List<MediaController> sessions(Context context) {
        List<MediaController> out = new ArrayList<MediaController>();
        try {
            MediaSessionManager m = (MediaSessionManager) context.getSystemService("media_session");
            if (m == null) return out;
            out.addAll(m.getActiveSessions(comp(context)));
        } catch (Throwable t) {
            Dbg.w(TAG, "sessions: " + t);
        }
        return out;
    }

    /** 通知监听是否可用：能拿到会话列表即可。 */
    static boolean canRead(Context context) {
        try {
            MediaSessionManager m = (MediaSessionManager) context.getSystemService("media_session");
            return m != null && m.getActiveSessions(comp(context)) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 系统 UI、桌面、手势浮层等不应作为暂停目标。
     *
     * 只排除「确定不是媒体内容」的通用系统组件（AOSP 名称在各 OEM 上基本稳定），
     * OEM 专属前缀仅在用户可见的 launcher/手势/系统 UI 命名空间下排除，
     * 避免像旧的 vivo/bbk 硬编码那样漏掉别的 ROM，也避免把真实媒体误伤。
     */
    static boolean systemPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals("android") || pkg.equals("com.android.systemui")
                || pkg.equals("com.android.settings")
                || pkg.equals("com.android.packageinstaller")
                || pkg.equals("com.google.android.packageinstaller")
                || pkg.equals("com.android.permissioncontroller")
                || pkg.startsWith("com.android.permissioncontroller.")
                || pkg.equals("com.android.launcher")
                || pkg.startsWith("com.android.launcher.")
                || pkg.equals("com.android.launcher3")
                || pkg.startsWith("com.android.launcher3.")
                || pkg.equals("com.android.systemui.plugin")
                || pkg.startsWith("com.android.systemui.")) {
            return true;
        }
        String low = pkg.toLowerCase(java.util.Locale.US);
        if (low.indexOf("launcher") >= 0 && (low.startsWith("com.android.")
                || low.startsWith("com.google.") || low.startsWith("com.sec.android.")
                || low.startsWith("com.miui.") || low.startsWith("com.huawei.")
                || low.startsWith("com.hihonor.") || low.startsWith("com.oppo.")
                || low.startsWith("com.coloros.") || low.startsWith("com.oplus.")
                || low.startsWith("com.vivo.") || low.startsWith("com.bbk.")
                || low.startsWith("com.iqoo."))) {
            return true;
        }
        // 手势/导航浮层（vivo upslde、各家 gesture/navigation 包）：只排 OEM 命名空间内的。
        if (low.indexOf("gesture") >= 0 || low.indexOf("navigation") >= 0
                || low.indexOf("upslide") >= 0 || low.indexOf("navi") >= 0) {
            return low.startsWith("com.vivo.") || low.startsWith("com.bbk.")
                    || low.startsWith("com.iqoo.") || low.startsWith("com.oppo.")
                    || low.startsWith("com.coloros.") || low.startsWith("com.oplus.")
                    || low.startsWith("com.miui.") || low.startsWith("com.huawei.")
                    || low.startsWith("com.hihonor.") || low.startsWith("com.sec.android.")
                    || low.startsWith("com.android.");
        }
        return false;
    }
}
