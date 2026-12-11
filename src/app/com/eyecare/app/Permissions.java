package com.eyecare.app;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityManager;

import java.util.List;

/** 权限检测与跳转（全部使用真实系统 API，不做猜测） */
class Permissions {

    // 0 未开启 | 1 已开启 | 2 登记过但没连上（被回收） | 3 被系统限制/要进设置里改
    // 4 去设置（厂商设置无法检测） | 5 已去过设置
    static final int OFF = 0, GRANTED = 1, STALE = 2, BLOCKED = 3, GO = 4, VISITED = 5;

    /** 状态 + 原因：UI 直接显示 why，不用再猜为什么不行 */
    static final class St {
        final int state;
        final String why;
        St(int state, String why) { this.state = state; this.why = why == null ? "" : why; }
        boolean ok() { return state == GRANTED; }
    }

    static St yes() { return new St(GRANTED, ""); }
    static St no(String why) { return new St(OFF, why); }
    static St plain(boolean ok) { return ok ? yes() : no(""); }

    /** 通知：权限位、总开关、渠道三档分开说 */
    static St notifSt(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                int g = c.getPackageManager()
                        .checkPermission("android.permission.POST_NOTIFICATIONS", c.getPackageName());
                if (g != android.content.pm.PackageManager.PERMISSION_GRANTED) return no("未授权");
            }
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return no("");
            if (!nm.areNotificationsEnabled()) return new St(BLOCKED, "通知总开关被关");
            if (Build.VERSION.SDK_INT >= 26) {
                android.app.NotificationChannel ch = nm.getNotificationChannel(ReminderService.CH);
                if (ch != null && ch.getImportance() == android.app.NotificationManager.IMPORTANCE_NONE) {
                    return new St(BLOCKED, "本应用渠道被关");
                }
            }
            return yes();
        } catch (Throwable t) {
            return no("");
        }
    }

    /** 无障碍：系统说开了不算，服务得真的连着（探针） */
    static St a11ySt(Context c) {
        try {
            if (hasA11y(c)) {
                if (A11yService.isAlive() || A11yService.isAttached()) return yes();
                return new St(STALE, "开关是开的，服务没接上");
            }
            if (flatHas(c, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    norm(A11yService.class, c))) {
                return new St(STALE, "已登记，服务没起来");
            }
            if (a11yInstalled(c)) return no("开关可能被限制");
            return no("");
        } catch (Throwable t) {
            return no("");
        }
    }

    static St listenerSt(Context c) {
        try {
            android.content.SharedPreferences sp =
                    c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
            boolean on = flatHas(c, "enabled_notification_listeners", norm(NotifListener.class, c));
            if (on) {
                if (!sp.getBoolean("listenerWasOn", false)) {
                    sp.edit().putBoolean("listenerWasOn", true).apply();
                }
                return yes();
            }
            if (sp.getBoolean("listenerWasOn", false)) {
                return new St(STALE, "曾被系统关闭");
            }
            return no("");
        } catch (Throwable t) {
            return no("");
        }
    }

    static St overlaySt(Context c) { return plain(hasOverlay(c)); }
    static St usageSt(Context c) { return plain(hasUsage(c)); }
    static St batterySt(Context c) {
        if (VendorSettings.isVivo(c)) {
            boolean went = c.getSharedPreferences("eyecare", Context.MODE_PRIVATE)
                    .getBoolean("batteryWentSettings", false);
            return new St(went ? VISITED : GO, "");
        }
        return plain(hasBatteryWhitelist(c));
    }
    static St alarmSt(Context c) { return plain(hasExactAlarm(c)); }

    /** 扁平串精确比对：禁用 contains(包名)，会被前缀相同的包名骗过 */
    static boolean flatHas(Context c, String key, String target) {
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(), key);
            if (flat == null || flat.isEmpty()) return false;
            for (String seg : flat.split(":")) {
                String s = seg.trim();
                if (s.isEmpty()) continue;
                android.content.ComponentName cn = android.content.ComponentName.unflattenFromString(s);
                if (cn != null && cn.flattenToString().equalsIgnoreCase(target)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String norm(Class<?> cls, Context c) {
        return new android.content.ComponentName(c, cls).flattenToString();
    }

    /**
     * 通知使用权：字符串里有 ≠ 服务在跑。曾经开过、现在不在列表里，就是"被系统关了"，
     * 和"从没开过"要分开说，否则用户不知道要不要重开。
     */
    static int listenerState(Context c) {
        try {
            boolean on = flatHas(c, "enabled_notification_listeners", norm(NotifListener.class, c));
            android.content.SharedPreferences sp =
                    c.getSharedPreferences("eyecare", Context.MODE_PRIVATE);
            if (on) {
                if (!sp.getBoolean("listenerWasOn", false)) {
                    sp.edit().putBoolean("listenerWasOn", true).apply();
                }
                return GRANTED;
            }
            return sp.getBoolean("listenerWasOn", false) ? STALE : OFF;
        } catch (Throwable t) {
            return OFF;
        }
    }

    /** 无障碍服务是不是装在这台机器上（装着但没开，才可能是被 ROM 限制） */
    static boolean a11yInstalled(Context c) {
        try {
            AccessibilityManager am =
                    (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            for (AccessibilityServiceInfo i : am.getInstalledAccessibilityServiceList()) {
                if (i.getResolveInfo() != null && i.getResolveInfo().serviceInfo != null
                        && c.getPackageName().equals(i.getResolveInfo().serviceInfo.packageName)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasOverlay(Context c) {
        // 双证据：框架层认了就算（canDrawOverlays）；框架层没认再问 AppOps。
        // 反过来单看 AppOps 会漏：某些 ROM 上 canDrawOverlays 已经 true 而 AppOps 还停在
        // MODE_DEFAULT，于是明明能悬浮却一直报"未授权"。
        boolean can = false;
        try {
            can = Settings.canDrawOverlays(c);
        } catch (Throwable ignored) { }
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            int mode = 0;
            if (ops != null) {
                mode = Build.VERSION.SDK_INT >= 29
                        ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                                Process.myUid(), c.getPackageName())
                        : ops.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                                Process.myUid(), c.getPackageName());
            }
            Log.i("eyecare", "overlay canDraw=" + can + " appops=" + mode);
            return can || mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return can;
        }
    }

    static boolean hasUsage(Context c) {
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), c.getPackageName())
                    : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                            Process.myUid(), c.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasA11y(Context c) {
        try {
            AccessibilityManager am = (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null || !am.isEnabled()) return false;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            for (AccessibilityServiceInfo i : list) {
                android.content.pm.ResolveInfo ri = i.getResolveInfo();
                if (ri != null && ri.serviceInfo != null
                        && c.getPackageName().equals(ri.serviceInfo.packageName)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 通知页该去「渠道」还是「应用总页」：总开关关着/权限没给 → 应用页；只是渠道被关 → 渠道页 */
    static boolean notifJumpToChannel(Context c) {
        try {
            if (!hasNotifications(c)) return false;          // 权限位没给，只有应用页能改
            if (Build.VERSION.SDK_INT < 26) return false;
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || !nm.areNotificationsEnabled()) return false;   // 总开关被关
            return nm.getNotificationChannel(ReminderService.CH) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 发送前确认能不能真弹出来（总开关 + 渠道），不能就别发，发了也是白发 */
    static boolean canPost(Context c) {
        return notifSt(c).ok();
    }

    /** 指定渠道能不能弹：总开关开着、权限位给了、这条渠道没被关 */
    static boolean canPostChannel(Context c, String channelId) {
        if (!canPost(c)) return false;
        try {
            if (Build.VERSION.SDK_INT < 26 || channelId == null) return true;
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            android.app.NotificationChannel ch = nm.getNotificationChannel(channelId);
            return ch == null
                    || ch.getImportance() != android.app.NotificationManager.IMPORTANCE_NONE;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------- Android 13+ 侧载 App 的「受限制的设置」 ----------------
    //
    // 系统没有一个公开 API 说"我这个 App 现在是不是被受限设置锁着"。AppOps 里藏了一个
    // 非公开 op "android:access_restricted_settings"，可以用字符串查（不需要编译期常量）；
    // 默认态下再看安装来源 —— 从本地文件/下载文件装的（侧载）就是受限的。
    // 判据：AppOps 受限设置 + 安装来源。
    static final int R_CLEAR = 0;     // 不受限
    static final int R_GUARDED = 1;   // 受限：无障碍/通知使用权等开关会是灰的
    static final int R_ACK = 2;       // 已经确认过

    static int restrictedState(Context c) {
        if (Build.VERSION.SDK_INT < 33) return R_CLEAR;   // 该机制 13 才有
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return R_CLEAR;
            int mode = ops.unsafeCheckOpRawNoThrow("android:access_restricted_settings",
                    Process.myUid(), c.getPackageName());
            if (mode == AppOpsManager.MODE_ALLOWED) return R_CLEAR;
            if (mode == AppOpsManager.MODE_ERRORED) return R_GUARDED;
            if (mode == AppOpsManager.MODE_IGNORED) return R_ACK;
            // MODE_DEFAULT：系统还没决定，取决于装法。1=其他 2=商店 3=本地文件 4=下载文件
            try {
                int src = c.getPackageManager()
                        .getInstallSourceInfo(c.getPackageName()).getPackageSource();
                if (src == 3 || src == 4) return R_GUARDED;
            } catch (Throwable ignored) { }
            return R_CLEAR;
        } catch (Throwable t) {
            return R_CLEAR;   // 查不到就当没限制，宁可不打扰
        }
    }

    /** 受限状态下，无障碍/通知使用权的开关会被系统灰掉，得先去应用信息页点「允许受限制的设置」 */
    static boolean restrictedBlocks(Context c) {
        return restrictedState(c) == R_GUARDED;
    }

    /** 应用信息页：受限设置的入口就在右上角三个点里 */
    static Intent appInfoIntent(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + c.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static boolean hasExactAlarm(Context c) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            return am != null && am.canScheduleExactAlarms();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasBatteryWhitelist(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasNotifications(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                return c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        == android.content.pm.PackageManager.PERMISSION_GRANTED;
            }
            // 13 以下没有 POST_NOTIFICATIONS 这条权限，能不能弹只看应用通知总开关。
            // 以前固定返回 true，用户把总开关关了就永远查不出来。
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm == null || nm.areNotificationsEnabled();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 无障碍页定位到本应用那一项：Settings 读 ":settings:fragment_args_key" 来展开/高亮对应条目，
     * 不需要任何特殊权限。参数名是 AOSP Settings 的内部约定，各家 ROM 基本都认。
     */
    static Intent a11yIntent(Context c) {
        String flat = norm(A11yService.class, c);
        android.os.Bundle args = new android.os.Bundle();
        args.putString(":settings:fragment_args_key", flat);
        return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .putExtra(":settings:fragment_args_key", flat)
                .putExtra(":settings:show_fragment_args", args)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * 跳转链：从最精确的目标开始，逐级退。Activity 不存在或 ROM 不认时调用方取下一个。
     * 顺序：专用页 → 列表页 → 应用详情页。
     */
    static java.util.List<Intent> chain(Context c, String key) {
        java.util.List<Intent> out = new java.util.ArrayList<>();
        if ("battery".equals(key) && VendorSettings.isVivo(c)) {
            // 厂商后台页优先，失败退应用信息页，不再先走应用信息。
            out.addAll(VendorSettings.exportedChain(c, VendorSettings.BACKGROUND));
            if (out.isEmpty()) {
                out.addAll(VendorSettings.chain(c, VendorSettings.BACKGROUND));
            }
            out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + c.getPackageName())));
            for (Intent it : out) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return out;
        }
        Intent first = jump(c, key);
        if (first != null) out.add(first);
        Uri me = Uri.parse("package:" + c.getPackageName());
        switch (key) {
            case "usage":
                out.add(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                break;
            case "battery":
                if (hasBatteryWhitelist(c)) {
                    // 白名单已放行：先去厂商后台管理页（真正能改的地方），再退系统页
                    out.addAll(VendorSettings.chain(c, VendorSettings.BACKGROUND));
                    out.add(new Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", me));
                    out.add(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                } else {
                    // 逐级退：本应用电池页 → 系统「允许后台运行」确认框 → 电池优化列表 → 应用详情
                    out.add(new Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", me));
                    out.add(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, me));
                    out.add(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                }
                break;
            case "notif":
                // 渠道页打不开（老 ROM）时的第一级退路：应用通知页。
                // key 必须是 android.provider.extra.APP_PACKAGE，写 "app_package" 系统读不到。
                out.add(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName())
                        .putExtra("app_package", c.getPackageName())
                        .putExtra("app_uid", c.getApplicationInfo().uid));
                out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                break;
            case "a11y":
                out.add(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                // 无障碍页都打不开时，至少能落到应用信息页，别只剩一句 Toast
                out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                break;
            case "listener":
                out.add(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"));
                out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
                break;
            default:
                out.add(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
        }
        for (Intent it : out) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return out;
    }

    static Intent jump(Context c, String key) {
        Intent i;
        switch (key) {
            case "overlay":
                i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + c.getPackageName()));
                break;
            case "usage":
                // 带 package: 数据才能落到"本应用"那一页（vivo 实测直达「应用使用情况数据 · 眼测」），
                // 不带就是整个列表
                i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,
                        Uri.parse("package:" + c.getPackageName()));
                break;
            case "listener":
                // API 30+ 有"单条通知使用权"详情页，能直接定位到本应用；旧系统退回列表
                if (Build.VERSION.SDK_INT >= 30) {
                    i = new Intent("android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS");
                    i.putExtra("android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME",
                            new android.content.ComponentName(c, NotifListener.class).flattenToString());
                } else {
                    i = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
                }
                break;
            case "a11y":
                // 进无障碍列表，并用 Settings 的隐藏参数把页面定位到本服务那一项
                // （ACCESSIBILITY_DETAILS_SETTINGS 要系统签名权限，三方应用调不动，别用）
                i = a11yIntent(c);
                break;
            case "notif": {
                // 二分：权限/总开关没开 → 只能去「应用通知」页（那里才有总开关）；
                // 总开关开着、只是渠道被关 → 直达那条渠道，少跳一层。
                if (notifJumpToChannel(c)) {
                    i = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS);
                    i.putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
                    i.putExtra(Settings.EXTRA_CHANNEL_ID, ReminderService.CH);
                } else {
                    // 旧 ROM（部分 MIUI/EMUI）只认小写的那两个 extra，一起带上不吃亏
                    i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                    i.putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
                    i.putExtra("app_package", c.getPackageName());
                    i.putExtra("app_uid", c.getApplicationInfo().uid);
                }
                break;
            }
            case "alarm":
                if (Build.VERSION.SDK_INT >= 31) {
                    i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:" + c.getPackageName()));
                } else {
                    i = new Intent(Settings.ACTION_SETTINGS);
                }
                break;
            case "battery": {
                Uri pkgUri = Uri.parse("package:" + c.getPackageName());
                if (VendorSettings.isVivo(c)) {
                    // vivo 把「后台高耗电」放在应用信息的「电量」里；先到应用信息，避免厂商页乱跳。
                    i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
                    break;
                }
                // 两件事分开看：
                //   系统电池优化白名单（isIgnoringBatteryOptimizations）—— 国产 ROM 上常常默认就是开的
                //   厂商的后台管理（vivo「后台耗电管理」/ 小米「应用省电策略」）—— 真正掐后台的是这个
                // 所以白名单已放行时，跳 AOSP 的「应用的电池使用情况」没有任何可做的事（那个开关
                // 本来就是开的），必须跳厂商页；只有白名单还没给时，才去请求忽略电池优化。
                Intent adv = new Intent("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", pkgUri);
                if (hasBatteryWhitelist(c)) {
                    java.util.List<Intent> v = VendorSettings.chain(c, VendorSettings.BACKGROUND);
                    if (!v.isEmpty()) {
                        i = v.get(0);
                    } else {
                        // 没有厂商页的机器（Pixel 等）：本应用电池页就是唯一相关的地方
                        i = c.getPackageManager().resolveActivity(adv, 0) != null
                                ? adv
                                : new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                    }
                } else {
                    Intent req = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri);
                    if (c.getPackageManager().resolveActivity(req, 0) != null) {
                        i = req;
                    } else if (c.getPackageManager().resolveActivity(adv, 0) != null) {
                        i = adv;
                    } else {
                        i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri);
                    }
                }
                break;
            }
            default:
                i = new Intent(Settings.ACTION_SETTINGS);
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }
}