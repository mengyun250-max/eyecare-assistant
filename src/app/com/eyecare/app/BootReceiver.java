package com.eyecare.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 应用更新 / 时间变更后重排计时 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        Config cfg = Config.load(context, null);
        if (cfg.enabled) ReminderService.start(context);
        A11yKeeper.tickAsync(context);   // 开机 / 更新后顺手把无障碍挂回去
    }
}