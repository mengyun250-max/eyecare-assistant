package com.eyecare.app;

import android.content.Context;
import android.media.session.MediaController;
import android.media.session.PlaybackState;

/**
 * 媒体暂停能力检测：只看通知使用权。
 *
 * <p>媒体暂停已经改成通知监听实现，不再需要外部 shell 服务、dumpsys 或音频轨道读取；
 * 因此这里只有“可用/不可用”两种结果，界面上也统一显示“可用”。
 */
final class MediaCapability {

    static final String TAG = "eyecare-medcap";

    private static final long TTL_MS = 10000L;

    enum Level {
        FULL,
        NONE
    }

    static final class Result {
        final Level level;
        final int sessions;
        final int playing;
        final String reason;
        final String detail;
        final String log;
        final long at;

        Result(Level level, int sessions, int playing,
               String reason, String detail, String log, long at) {
            this.level = level;
            this.sessions = sessions;
            this.playing = playing;
            this.reason = reason == null ? "" : reason;
            this.detail = detail == null ? "" : detail;
            this.log = log == null ? "" : log;
            this.at = at;
        }

        boolean available() {
            return level == Level.FULL;
        }

        boolean isFull() {
            return available();
        }

        boolean isPartial() {
            return false;
        }
    }

    private static volatile Result cache;

    private MediaCapability() {
    }

    static Result peek() {
        return cache;
    }

    static boolean isStale(Result r) {
        return r == null || System.currentTimeMillis() - r.at > TTL_MS;
    }

    static synchronized Result check(Context c, boolean force) {
        if (!force) {
            Result hit = cache;
            if (!isStale(hit)) return hit;
        }
        boolean ok = c != null && MediaCtrl.canRead(c);
        int sessions = 0;
        int playing = 0;
        if (ok) {
            try {
                for (MediaController mc : MediaCtrl.sessions(c)) {
                    sessions++;
                    PlaybackState ps = mc.getPlaybackState();
                    if (ps != null && (ps.getState() == PlaybackState.STATE_PLAYING
                            || ps.getState() == PlaybackState.STATE_BUFFERING)) {
                        playing++;
                    }
                }
            } catch (Throwable t) {
                ok = false;
            }
        }
        Level level = ok ? Level.FULL : Level.NONE;
        String reason = ok ? "" : "需要通知使用权";
        String detail = ok
                ? ("会话 " + sessions + " 个，正在播放 " + playing + " 个")
                : reason;
        String log = "media available=" + ok + " sessions=" + sessions
                + " playing=" + playing + (ok ? "" : " reason=" + reason);
        Result r = new Result(level, sessions, playing, reason, detail, log,
                System.currentTimeMillis());
        cache = r;
        Dbg.i(TAG, log);
        return r;
    }
}
