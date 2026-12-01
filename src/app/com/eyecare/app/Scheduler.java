package com.eyecare.app;

/* JADX INFO: compiled from: ReminderService.java */
/* JADX INFO: loaded from: classes.dex */
class Scheduler {
    Scheduler() {
    }

    static void schedule(android.content.Context context, long j) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager != null) {
                android.app.PendingIntent broadcast = android.app.PendingIntent.getBroadcast(context, 11, new android.content.Intent(context, (java.lang.Class<?>) com.eyecare.app.AlarmReceiver.class).setAction("com.eyecare.app.TICK"), 201326592);
                if (android.os.Build.VERSION.SDK_INT >= 31 && !alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setAndAllowWhileIdle(0, j, broadcast);
                } else {
                    try {
                        alarmManager.setExactAndAllowWhileIdle(0, j, broadcast);
                    } catch (java.lang.SecurityException unused) {
                        alarmManager.setAndAllowWhileIdle(0, j, broadcast);
                    }
                }
            }
        } catch (java.lang.Throwable th) {
            android.util.Log.w("eyecare", "schedule", th);
        }
    }

    /** 划掉任务后的独立恢复闹钟：不占用正常提醒的 requestCode 11。 */
    static void scheduleRecovery(android.content.Context context) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager == null) return;
            android.app.PendingIntent pi = recoveryIntent(context);
            android.app.PendingIntent show = android.app.PendingIntent.getActivity(
                    context, 13,
                    new android.content.Intent(context, com.eyecare.app.MainActivity.class)
                            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    201326592);
            long at = java.lang.System.currentTimeMillis() + 1500;
            try {
                if (android.os.Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()) {
                    // 闹钟通道是受限待机下最可能被放行的恢复方式；服务启动后会立即取消它。
                    alarmManager.setAlarmClock(
                            new android.app.AlarmManager.AlarmClockInfo(at, show), pi);
                } else {
                    alarmManager.setExactAndAllowWhileIdle(0, at, pi);
                }
            } catch (java.lang.Throwable t) {
                try {
                    alarmManager.setAndAllowWhileIdle(0, at, pi);
                } catch (java.lang.Throwable ignored) { }
            }
        } catch (java.lang.Throwable th) {
            android.util.Log.w("eyecare", "scheduleRecovery", th);
        }
    }

    static void cancelRecovery(android.content.Context context) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager != null) alarmManager.cancel(recoveryIntent(context));
        } catch (java.lang.Throwable ignored) { }
    }

    private static android.app.PendingIntent recoveryIntent(android.content.Context context) {
        return android.app.PendingIntent.getBroadcast(context, 12,
                new android.content.Intent(context, com.eyecare.app.AlarmReceiver.class)
                        .setAction("com.eyecare.app.RECOVER"),
                201326592);
    }


    /** 心跳守望：不依赖 onTaskRemoved；进程被 OEM 杀后仍在 60 秒内拉起。 */
    static void scheduleWatchdog(android.content.Context context) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager == null) return;
            android.app.PendingIntent pi = watchdogIntent(context);
            long at = java.lang.System.currentTimeMillis() + 60000L;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 31 && !alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setAndAllowWhileIdle(0, at, pi);
                } else {
                    alarmManager.setExactAndAllowWhileIdle(0, at, pi);
                }
            } catch (java.lang.Throwable t) {
                try { alarmManager.setAndAllowWhileIdle(0, at, pi); } catch (java.lang.Throwable ignored) { }
            }
        } catch (java.lang.Throwable th) {
            android.util.Log.w("eyecare", "scheduleWatchdog", th);
        }
    }

    static void cancelWatchdog(android.content.Context context) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager != null) alarmManager.cancel(watchdogIntent(context));
        } catch (java.lang.Throwable ignored) { }
    }

    private static android.app.PendingIntent watchdogIntent(android.content.Context context) {
        return android.app.PendingIntent.getBroadcast(context, 14,
                new android.content.Intent(context, com.eyecare.app.AlarmReceiver.class)
                        .setAction("com.eyecare.app.WATCHDOG"),
                201326592);
    }

    static void cancel(android.content.Context context) {
        try {
            android.app.AlarmManager alarmManager = (android.app.AlarmManager) context.getSystemService("alarm");
            if (alarmManager == null) {
                return;
            }
            alarmManager.cancel(android.app.PendingIntent.getBroadcast(context, 11, new android.content.Intent(context, (java.lang.Class<?>) com.eyecare.app.AlarmReceiver.class).setAction("com.eyecare.app.TICK"), 201326592));
        } catch (java.lang.Throwable unused) {
        }
    }
}
