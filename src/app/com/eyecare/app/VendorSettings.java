package com.eyecare.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

import java.util.ArrayList;
import java.util.List;

/**
 * 国产 ROM 的「后台管理」页。
 *
 * 为什么需要这张表：系统标准页（电池优化白名单）在这些 ROM 上要么被藏起来，要么改了不生效，
 * 真正拦后台的是厂商自己那套 —— 自启动、后台高耗电、后台弹出界面。它们没有公开 API，
 * 只能按「厂商包名 + Activity 名」硬拼，再用 startActivity 是否抛异常来判断这一条存不存在。
 *
 * 用 resolveActivityInfo(...).exported 做预判；本应用 targetSdk 35，包可见性规则
 * 可能让预判返回 null。这里保留 exportedChain 作为首选过滤，空时调用方回退 chain：
 * 显式 ComponentName 的 startActivity 不受包可见性限制，抛 ActivityNotFoundException/
 * SecurityException 就继续下一条。
 *
 * 每条尽量带 packageExtra，让厂商页面直接定位到本应用，而不是停在整个应用列表上。
 *
 * 目前用于「允许后台高耗电」权限行：厂商页改完 App 侧查不到结果
 * （isIgnoringBatteryOptimizations 仍是 false），状态用 GO/VISITED，不假装能检测。
 */
final class VendorSettings {

    static final int BACKGROUND = 0;   // 后台高耗电 / 应用省电策略 / 受保护应用
    static final int AUTOSTART  = 1;   // 自启动 / 允许后台活动
    static final int POPUP      = 2;   // 后台弹出界面（ColorOS 系用 action 形式）

    /** vivo/ColorOS 私有 action：不指定 Activity，只给包名，由对方自己找入口 */
    private static final String ACTION_SOFT_PERMISSION = "permission.intent.action.softPermissionDetail";

    /** 一条候选页。cls 为 null 时改用 action + setPackage */
    private static final class Page {
        final String pkg, cls, action, extraKey;
        Page(String pkg, String cls, String action, String extraKey) {
            this.pkg = pkg;
            this.cls = cls;
            this.action = action;
            this.extraKey = extraKey;
        }

        Intent intent(Context c) {
            Intent i;
            if (cls != null) {
                i = new Intent().setComponent(new android.content.ComponentName(pkg, cls));
            } else {
                i = new Intent(action == null ? ACTION_SOFT_PERMISSION : action).setPackage(pkg);
            }
            if (extraKey != null) {
                i.putExtra(extraKey, c.getPackageName());
                i.putExtra("package_label", label(c));
            }
            return i;
        }
    }

    private VendorSettings() { }

    /**
     * 该机型在这个类别下的全部候选，按优先级排好，**不做可用性预判**（见类注释）。
     * 调用方逐条 startActivity，第一条能起来的就是它。
     */
    static List<Intent> chain(Context c, int kind) {
        List<Intent> out = new ArrayList<>();
        for (Page p : pages(c, kind)) out.add(p.intent(c));
        return out;
    }

    /**
     * 按 exported 预判过滤候选；targetSdk 35 下可能因包可见性全部查不到，
     * 调用方在返回空时回退 chain()。
     */
    static List<Intent> exportedChain(Context c, int kind) {
        List<Intent> out = new ArrayList<>();
        PackageManager pm = c.getPackageManager();
        for (Page p : pages(c, kind)) {
            Intent i = p.intent(c);
            android.content.pm.ActivityInfo ai = null;
            try {
                ai = i.resolveActivityInfo(pm, 0);
            } catch (Throwable ignored) { }
            if (ai == null || !ai.exported) continue;
            if (p.cls == null) i.setClassName(ai.packageName, ai.name);
            out.add(i);
        }
        return out;
    }

    /** 有没有任何候选（用于 UI 决定这一行要不要显示；不代表一定能打开） */
    static boolean has(Context c, int kind) {
        return !pages(c, kind).isEmpty();
    }

    private static List<Page> pages(Context c, int kind) {
        String m = brand(c);
        List<Page> out = new ArrayList<>();

        boolean huawei = m.contains("huawei") || m.contains("honor");
        boolean xiaomi = m.contains("xiaomi") || m.contains("redmi") || m.contains("poco");
        boolean vivo   = m.contains("vivo") || m.contains("iqoo");
        boolean oppo   = m.contains("oppo") || m.contains("oneplus") || m.contains("realme")
                || m.contains("oplus") || m.contains("coloros");

        if (kind == BACKGROUND) {
            if (huawei) {
                // 华为：EMUI 的「应用启动管理」、老版「受保护应用」、荣耀同款
                out.add(new Page("com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", null, null));
                out.add(new Page("com.huawei.systemmanager",
                        "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity", null, null));
                out.add(new Page("com.huawei.systemmanager",
                        "com.huawei.systemmanager.optimize.process.ProtectActivity", null, null));
                out.add(new Page("com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity", null, null));
                out.add(new Page("com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity", null, null));
            }
            if (xiaomi) {
                // 小米：「应用省电策略」，带 package_name 才能落到本应用那一页
                out.add(new Page("com.miui.powerkeeper",
                        "com.miui.powerkeeper.ui.HiddenAppsConfigActivity", null, "package_name"));
            }
            if (vivo) {
                // vivo/iQOO：先系统行为引擎页，再省电管理页（实测能打开「电池 → 后台耗电管理」那一层）
                out.add(new Page("com.vivo.abe",
                        "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity", null, null));
                out.add(new Page("com.iqoo.powersaving",
                        "com.iqoo.powersaving.PowerSavingManagerActivity", null, null));
            }
            if (oppo) {
                // ColorOS / realme UI：「耗电管理」，两个包名分别是老 ColorOS 和新的 oplus 系
                out.add(new Page("com.coloros.oppoguardelf",
                        "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity", null, null));
                out.add(new Page("com.oplus.oppoguardelf",
                        "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity", null, null));
            }
        }

        if (kind == AUTOSTART) {
            if (huawei) {
                // 华为/荣耀的自启动就是「应用启动管理」，和 BACKGROUND 同一页
                out.add(new Page("com.huawei.systemmanager",
                        "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", null, null));
                out.add(new Page("com.hihonor.systemmanager",
                        "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity", null, null));
            }
            if (xiaomi) {
                out.add(new Page("com.miui.securitycenter",
                        "com.miui.securitycenter.permcenter.autostart.AutoStartManagementActivity", null, null));
            }
            if (vivo) {
                out.add(new Page("com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.BgStartUpManagerActivity", null, null));
                out.add(new Page("com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager", null, null));
                out.add(new Page("com.iqoo.secure",
                        "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity", null, null));
            }
            if (oppo) {
                out.add(new Page("com.coloros.safecenter",
                        "com.coloros.safecenter.permission.startup.StartupAppListActivity", null, null));
                out.add(new Page("com.oplus.safecenter",
                        "com.oplus.safecenter.permission.startup.StartupAppListActivity", null, null));
                // 更老的 ColorOS 用的是这个类名，留着当第三级
                out.add(new Page("com.coloros.safecenter",
                        "com.coloros.safecenter.startupapp.StartupAppListActivity", null, null));
            }
        }

        if (kind == POPUP) {
            if (xiaomi) {
                // 小米：「其他权限」里的后台弹出界面，extra_pkgname 定位到本应用
                out.add(new Page("com.miui.securitycenter",
                        "com.miui.securitycenter.permcenter.permissions.PermissionsEditorActivity",
                        null, "extra_pkgname"));
                out.add(new Page("com.miui.securitycenter",
                        "com.miui.securitycenter.permcenter.permissions.AppPermissionsEditorActivity",
                        null, "extra_pkgname"));
            }
            if (vivo) {
                out.add(new Page("com.vivo.permissionmanager",
                        "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity",
                        null, "packagename"));
                // 最后一档：只给包名，让权限管理器自己找
                out.add(new Page("com.vivo.permissionmanager", null, ACTION_SOFT_PERMISSION, "packagename"));
            }
            if (oppo) {
                // ColorOS 的「特殊应用权限」详情页
                out.add(new Page("com.coloros.safecenter", null, ACTION_SOFT_PERMISSION, "packagename"));
                out.add(new Page("com.oplus.safecenter", null, ACTION_SOFT_PERMISSION, "packagename"));
            }
            if (huawei) {
                out.add(new Page("com.huawei.systemmanager", null,
                        "com.huawei.permissionmanager.ui.MainActivity", "package_name"));
            }
        }
        return out;
    }

    /**
     * MANUFACTURER 优先、空则 BRAND，两个都拼进去小写化。
     * 只看一个会漏：红米/POCO 的 manufacturer 是 Xiaomi 但 brand 是 Redmi/POCO，
     * 一加/realme 的 manufacturer 会和 brand 不一致。
     */
    private static String brand(Context c) {
        String m = null;
        try {
            m = android.os.Build.MANUFACTURER;
        } catch (Throwable ignored) { }
        String b = null;
        try {
            b = android.os.Build.BRAND;
        } catch (Throwable ignored) { }
        String s = ((m == null ? "" : m) + " " + (b == null ? "" : b)).trim();
        return s.toLowerCase(java.util.Locale.ROOT);
    }

    static boolean isVivo(Context c) {
        String b = brand(c);
        return b.contains("vivo") || b.contains("iqoo");
    }

    private static String label(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            CharSequence cs = c.getApplicationInfo().loadLabel(pm);
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
