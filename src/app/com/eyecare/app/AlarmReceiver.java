package com.eyecare.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 精确闹钟兜底：把服务拉起来继续计时 */
public class AlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if ("com.eyecare.app.RECOVER".equals(action)) {
            try {
                Scheduler.cancelRecovery(context);
                android.util.Log.i("eyecare-svc", "recovery alarm received");
            } catch (Throwable ignored) { }
        } else if ("com.eyecare.app.WATCHDOG".equals(action)) {
            try {
                Config cfg = Config.load(context, null);
                android.util.Log.i("eyecare-svc", "watchdog received");
                if (cfg.enabled && cfg.keepAlive) {
                    ReminderService.startWithAction(context, ReminderService.ACTION_START);
                    Scheduler.scheduleWatchdog(context);
                }
            } catch (Throwable t) {
                android.util.Log.w("eyecare-svc", "watchdog", t);
            }
            return;
        }
        ReminderService.startWithAction(context, ReminderService.ACTION_TICK);
    }
}