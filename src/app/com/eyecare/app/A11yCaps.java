package com.eyecare.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;

/**
 * 无障碍能力自检：把构建期声明的能力与运行期实际拿到的配置对齐。
 * 对齐时使用窗口台账；缺少窗口能力时退回纯事件模式，并明确记录。
 */
final class A11yCaps {
    static final int MODE_UNKNOWN = 0;
    static final int MODE_FULL = 1;
    static final int MODE_EVENT = 2;

    private static volatile int mode = MODE_UNKNOWN;

    private A11yCaps() {
    }

    static boolean full() {
        return mode == MODE_FULL;
    }

    static int mode() {
        return mode;
    }

    static String modeName() {
        int m = mode;
        if (m == MODE_FULL) return "full";
        if (m == MODE_EVENT) return "event";
        return "unknown";
    }

    static void onConnected(AccessibilityService svc) {
        int flags = 0;
        int types = 0;
        try {
            AccessibilityServiceInfo si = svc == null ? null : svc.getServiceInfo();
            if (si != null) {
                flags = si.flags;
                types = si.eventTypes;
            }
        } catch (Throwable t) {
            Dbg.w("eyecare-fg", "caps read failed: " + t);
        }
        boolean hasWindows = (flags & 0x40) != 0;
        mode = hasWindows ? MODE_FULL : MODE_EVENT;
        Dbg.i("eyecare-fg", "caps mode=" + modeName()
                + " decl=" + hex(GenA11yCaps.EVENT_TYPES) + "/" + hex(GenA11yCaps.FLAGS)
                + " actual=" + hex(types) + "/" + hex(flags)
                + " cfg=" + GenA11yCaps.CONFIG_ID);
        boolean typesOk = (types & GenA11yCaps.EVENT_TYPES) == GenA11yCaps.EVENT_TYPES;
        boolean flagsOk = (flags & GenA11yCaps.FLAGS) == GenA11yCaps.FLAGS;
        if (!typesOk || !flagsOk) {
            Dbg.w("eyecare-fg", "caps mismatch typesOk=" + typesOk + " flagsOk=" + flagsOk
                    + " fallback=" + modeName());
        }
    }

    static void onGone() {
        mode = MODE_UNKNOWN;
    }

    private static String hex(int v) {
        return "0x" + Integer.toHexString(v);
    }
}
