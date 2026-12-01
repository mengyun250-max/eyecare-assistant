package com.eyecare.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

/**
 * 无障碍自动恢复（流程照 DSH Go 的 keeper）：
 * 系统里登记着但服务没连上 → 摘掉再挂回；被关掉 → 加回列表并打开总开关。
 *
 * 前提是 WRITE_SECURE_SETTINGS（adb pm grant 一次）；没权限就返回 false，由调用方提示。
 * 所有写操作走后台线程，失败按 5s→10s→…→600s 退避，连上后清零。
 */
class A11yKeeper {
    static final String PERM = "android.permission.WRITE_SECURE_SETTINGS";
    private static final String TAG = "eyecare-keeper";
    private static final String SP = "a11yKeeper";
    private static final long SETTLE_MS = 10000L;   // 刚发现登记了，先给它 10s 自己连上
    private static final long BASE_MS = 5000L;      // 退避基数
    private static final long MAX_MS = 600000L;     // 退避上限

    // 恢复失败的「修复卡」：点一下直达无障碍页并定位到本服务那一行
    static final String CH_FIX = "eyecare_a11y_fix";
    private static final int NOTI_ID = 7201;
    private static final long NOTIFY_AGAIN_MS = 24L * 60 * 60 * 1000;   // 同一轮失败 24h 内只提醒一次

    private static final java.util.concurrent.atomic.AtomicBoolean BUSY =
            new java.util.concurrent.atomic.AtomicBoolean();

    static boolean hasPerm(Context c) {
        try {
            return c.checkSelfPermission(PERM)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean switchOn(Context c) {
        return Config.load(c, null).autoRestoreA11y;
    }

    static String command(Context c) {
        return "adb shell pm grant " + c.getPackageName() + " " + PERM;
    }

    /** 后台跑一次；已有任务在跑就跳过，避免堆积 */
    static void tickAsync(Context c) {
        final Context app = c.getApplicationContext();
        if (!BUSY.compareAndSet(false, true)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    tick(app);
                } catch (Throwable t) {
                    Log.w(TAG, "tick", t);
                } finally {
                    BUSY.set(false);
                }
            }
        }, "eyecare-keeper").start();
    }

    /** @return true 不用动 / 已恢复；false 干不了（没权限或被系统挡回来） */
    static boolean tick(Context c) {
        if (!Config.load(c, null).autoRestoreA11y) return true;
        if (!hasPerm(c)) return false;

        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        long now = android.os.SystemClock.elapsedRealtime();

        // 服务活着（或在连的路上）就什么都不做，别去打断正在用的控制
        if (A11yService.isAlive() || A11yService.isAttached()) {
            reset(c, sp);
            return true;
        }

        boolean inList = Permissions.flatHas(c,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, mine(c));
        long seenAt = sp.getLong("seenAt", 0L);
        if (!inList) {
            if (seenAt != 0L) sp.edit().putLong("seenAt", 0L).apply();
        } else if (seenAt == 0L) {
            sp.edit().putLong("seenAt", now).apply();
            return true;
        } else if (now - seenAt < SETTLE_MS) {
            return true;
        }

        if (now < sp.getLong("nextAt", 0L)) return false;   // 还在退避窗口里

        boolean ok;
        if (inList) {
            // 登记着却没连上：摘掉、等系统真解绑、再挂回（强制重绑）
            ok = write(c, false);
            if (ok) {
                sleep(1000);
                ok = write(c, true);
            }
            if (ok) Log.i(TAG, "rebound");
        } else {
            ok = write(c, true);
            if (ok) Log.i(TAG, "re-added");
        }
        if (ok) {
            reset(c, sp);
            return true;
        }

        int fail = Math.min(8, sp.getInt("fail", 0) + 1);
        long wait = Math.min(MAX_MS, BASE_MS << (fail - 1));
        sp.edit().putInt("fail", fail).putLong("nextAt", now + wait).apply();
        Log.w(TAG, "restore failed #" + fail + " retry in " + wait + "ms");
        notifyStuck(c, sp);
        return false;
    }

    /** 恢复成功：清退避计数，同时把「修复卡」收掉 */
    private static void reset(Context c, SharedPreferences sp) {
        if (sp.getInt("fail", 0) != 0 || sp.getLong("seenAt", 0L) != 0L
                || sp.getLong("nextAt", 0L) != 0L) {
            sp.edit().putInt("fail", 0).putLong("seenAt", 0L).putLong("nextAt", 0L).apply();
        }
        if (sp.getLong("notifiedAt", 0L) != 0L) {
            sp.edit().putLong("notifiedAt", 0L).apply();
            clearStuck(c);
        }
    }

    private static String mine(Context c) {
        return new ComponentName(c, A11yService.class).flattenToString();
    }

    private static void ensureFixChannel(Context c) {
        if (android.os.Build.VERSION.SDK_INT < 26) return;
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            android.app.NotificationChannel ch = new android.app.NotificationChannel(
                    CH_FIX, "无障碍需要修复", android.app.NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(false);
            ch.enableVibration(false);      // 静默：只留横幅和通知栏，不响不震
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) { }
    }

    /**
     * 自动恢复失败时挂一张「修复卡」：点一下直达无障碍页，并定位到本服务那一行。
     * 24h 内只提醒一次（避免退避重试把通知刷成刷屏）；恢复成功后由 reset() 收掉。
     */
    private static void notifyStuck(Context c, SharedPreferences sp) {
        try {
            long now = System.currentTimeMillis();
            long last = sp.getLong("notifiedAt", 0L);
            if (last != 0L && now - last < NOTIFY_AGAIN_MS) return;
            if (Permissions.a11ySt(c).ok()) return;     // 其实已经好了，别误报
            if (!Permissions.canPostChannel(c, CH_FIX)) return;  // 这条渠道自己就被关了，发了也看不见
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureFixChannel(c);
            Intent open = Permissions.a11yIntent(c);     // 已带 NEW_TASK + :settings: 定位参数
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(c, 21, open,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            android.app.Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(c, CH_FIX)
                    : new android.app.Notification.Builder(c);
            b.setSmallIcon(R.drawable.ic_timer)
                    .setContentTitle("无障碍被关掉了")
                    .setContentText("自动恢复没成功，点这里手动打开")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true);
            nm.notify(NOTI_ID, b.build());
            sp.edit().putLong("notifiedAt", now).apply();
            Log.i(TAG, "posted fix card");
        } catch (Throwable t) {
            Log.w(TAG, "notify", t);
        }
    }

    private static void clearStuck(Context c) {
        try {
            android.app.NotificationManager nm =
                    (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTI_ID);
        } catch (Throwable ignored) { }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** 精确比对每段 ComponentName（pkg/.Cls 与 pkg/pkg.Cls 都认），写回整串 */
    private static boolean write(Context c, boolean add) {
        try {
            String key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES;
            String mine = mine(c);
            String cur = Settings.Secure.getString(c.getContentResolver(), key);
            String next;
            if (add) {
                if (Permissions.flatHas(c, key, mine)) return true;
                next = (cur == null || cur.isEmpty()) ? mine : cur + ":" + mine;
            } else {
                if (cur == null || cur.isEmpty()) return true;
                StringBuilder sb = new StringBuilder();
                for (String seg : cur.split(":")) {
                    String s = seg.trim();
                    if (s.isEmpty()) continue;
                    ComponentName cn = ComponentName.unflattenFromString(s);
                    if (cn != null && cn.flattenToString().equalsIgnoreCase(mine)) continue;
                    if (sb.length() > 0) sb.append(':');
                    sb.append(seg);
                }
                next = sb.toString();
            }
            if (!Settings.Secure.putString(c.getContentResolver(), key, next)) return false;
            if (add) {
                Settings.Secure.putInt(c.getContentResolver(),
                        Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "write", t);
            return false;
        }
    }
}
