package com.eyecare.app;

import android.app.Notification;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 通知使用权：枚举媒体会话，并缓存通知里的 MediaSession token。
 * token 只用于 PARTIAL 路径定位前台应用自己的 session，不用于 FULL。
 */
public class NotifListener extends NotificationListenerService {
    private static final Map<String, MediaSession.Token> TOKENS =
            new ConcurrentHashMap<String, MediaSession.Token>();

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) {
                for (StatusBarNotification sbn : active) remember(sbn);
            }
        } catch (Throwable ignored) {
        }
        ReminderService.ensureRunning(this);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        remember(sbn);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        // 保留 token：应用可能只是换了通知，MediaSession 仍然有效；失效时 MediaController 会抛异常。
    }

    private static void remember(StatusBarNotification sbn) {
        if (sbn == null) return;
        try {
            Notification n = sbn.getNotification();
            Bundle e = n == null ? null : n.extras;
            Parcelable p = e == null ? null : e.getParcelable(Notification.EXTRA_MEDIA_SESSION);
            if (p instanceof MediaSession.Token) {
                TOKENS.put(sbn.getPackageName(), (MediaSession.Token) p);
            }
        } catch (Throwable t) {
            // 通知格式异常时忽略，调用方仍可走 controller / 媒体键兜底。
        }
    }

    static MediaSession.Token tokenFor(String pkg) {
        return pkg == null ? null : TOKENS.get(pkg);
    }
}
