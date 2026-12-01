package com.eyecare.app;

import android.content.ComponentName;
import android.content.Context;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;

import java.util.List;

/**
 * 媒体暂停能力分级：
 * <ul>
 *   <li>FULL：Shell 链路完整（dumpsys audio、audio_flinger、UID/包名映射可读），
 *       且至少有一条暂停通道（通知栏会话 controller 或 media_button 目标）。</li>
 *   <li>PARTIAL：没有可用的 Shell，但通知监听已连接、可以枚举媒体会话；
 *       只能暂停通知栏可控的那部分媒体，绝不发送全局媒体键。</li>
 *   <li>NONE：两条路都不成立。</li>
 * </ul>
 *
 * 结果是纯环境判断，不写配置；缓存 {@link #TTL_MS} 毫秒，页面 onResume 或用户点
 * “检测媒体暂停能力”时刷新，不做后台轮询。
 */
final class MediaCapability {
    static final String TAG = "eyecare-medcap";
    static final long TTL_MS = 10000L;

    private static final Object CHECK = new Object();
    private static volatile Result cached;

    private MediaCapability() {
    }

    enum Level {
        FULL, PARTIAL, NONE
    }

    static final class Result {
        final Level level;
        final boolean shell;
        final boolean audio;
        final boolean flinger;
        final boolean uidmap;
        final boolean notif;
        final boolean ctrlPath;
        final boolean keyPath;
        final int sessions;
        final int playing;
        /** 仅 NONE 有效：为什么不可用。 */
        final String reason;
        /** FULL/PARTIAL 的次级说明。 */
        final String detail;
        final String log;
        final long at;

        Result(Level level, boolean shell, boolean audio, boolean flinger,
                boolean uidmap, boolean notif, boolean ctrlPath, boolean keyPath,
                int sessions, int playing, String reason, String detail,
                String log, long at) {
            this.level = level;
            this.shell = shell;
            this.audio = audio;
            this.flinger = flinger;
            this.uidmap = uidmap;
            this.notif = notif;
            this.ctrlPath = ctrlPath;
            this.keyPath = keyPath;
            this.sessions = sessions;
            this.playing = playing;
            this.reason = reason == null ? "" : reason;
            this.detail = detail == null ? "" : detail;
            this.log = log == null ? "" : log;
            this.at = at;
        }

        boolean isFull() {
            return level == Level.FULL;
        }

        boolean isPartial() {
            return level == Level.PARTIAL;
        }

        static Result failed(Throwable t) {
            String msg = t == null ? "unknown" : t.getClass().getSimpleName();
            if (t != null && t.getMessage() != null && t.getMessage().length() > 0) {
                msg = msg + ": " + t.getMessage();
            }
            long now = System.currentTimeMillis();
            return new Result(Level.NONE, false, false, false, false, false,
                    false, false, 0, 0, "检测异常（" + msg + "）",
                    "检测异常", "level=NONE error=" + msg, now);
        }
    }

    /** 上次检测结果，可能为 null 或已过期。 */
    static Result peek() {
        return cached;
    }

    static boolean isStale(Result r) {
        return r == null || r.at <= 0 || System.currentTimeMillis() - r.at > TTL_MS;
    }

    /**
     * 读取能力，缓存有效时直接返回。force=true 时忽略缓存重新检测。
     * 该方法会执行 dumpsys/pm（约 1~3 秒），必须从后台线程调用。
     */
    static Result check(Context c, boolean force) {
        if (c == null) return Result.failed(new IllegalArgumentException("context=null"));
        Result r = cached;
        if (!force && !isStale(r)) return r;
        synchronized (CHECK) {
            r = cached;
            if (!force && !isStale(r)) return r;
            try {
                r = detect(c);
            } catch (Throwable t) {
                r = Result.failed(t);
            }
            cached = r;
            try {
                Dbg.i(TAG, r.log);
            } catch (Throwable ignored) {
            }
            return r;
        }
    }

    private static Result detect(Context c) {
        Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        long now = System.currentTimeMillis();

        boolean shizuku = false;
        boolean granted = false;
        try {
            shizuku = Shz.available();
            granted = shizuku && Shz.granted();
        } catch (Throwable ignored) {
        }
        boolean shell = shizuku && granted;

        boolean notif = false;
        try {
            notif = Permissions.listenerSt(app).ok();
        } catch (Throwable ignored) {
        }

        boolean ctrlPath = false;
        int sessions = 0;
        int playing = 0;
        if (notif) {
            int[] scan = scanSessions(app);
            if (scan != null) {
                ctrlPath = true;
                sessions = scan[0];
                playing = scan[1];
            }
        }

        boolean audio = false;
        boolean flinger = false;
        boolean uidmap = false;
        boolean keyPath = false;
        String audioDetail = "shell unavailable";
        String flingerDetail = "shell unavailable";
        String uidDetail = "shell unavailable";
        String keyPkg = "";

        if (shell) {
            try {
                ShellAudio.Snapshot snap = ShellAudio.snapshot(app);
                audio = snap != null && snap.ok;
                audioDetail = snap == null ? "null" : snap.detail;
            } catch (Throwable t) {
                audioDetail = "error: " + t;
            }
            try {
                PlaybackProbe.FlCap fl = PlaybackProbe.flingerCapability();
                flinger = fl != null && fl.ok;
                flingerDetail = fl == null ? "null" : fl.detail;
            } catch (Throwable t) {
                flingerDetail = "error: " + t;
            }
            try {
                DeviceCapabilities.ensureUidMap(true);
                uidmap = DeviceCapabilities.uidMapReady();
                uidDetail = DeviceCapabilities.uidMapDetail();
            } catch (Throwable t) {
                uidDetail = "error: " + t;
            }
            try {
                ShellAudio.MediaButton mb = ShellAudio.mediaButton(app);
                keyPath = mb != null && mb.ok;
                keyPkg = mb == null || mb.pkg == null ? "" : mb.pkg;
            } catch (Throwable ignored) {
            }
        }

        boolean full = shell && audio && flinger && uidmap && (ctrlPath || keyPath);
        // 只有“没有可用 Shell”才走兼容模式；Shell 已授权但管道不完整时不建议用户
        // 打开一个运行时不会选用的兼容开关，直接按不可用处理并在原因里说明。
        boolean partial = !full && !shell && notif && ctrlPath;
        Level level = full ? Level.FULL : (partial ? Level.PARTIAL : Level.NONE);

        String reason = "";
        String detail;
        if (full) {
            detail = "Shizuku 已授权 · 音频与包名读取正常";
        } else if (partial) {
            detail = "未使用 Shell · 通知监听已连接";
        } else {
            reason = buildReason(shizuku, granted, shell, audio, flinger, uidmap,
                    ctrlPath, keyPath, notif);
            detail = reason;
        }

        String log = "level=" + level
                + " shizuku=" + b(shizuku) + " granted=" + b(granted)
                + " shell=" + b(shell) + " audio=" + b(audio) + "(" + audioDetail + ")"
                + " flinger=" + b(flinger) + "(" + flingerDetail + ")"
                + " uidmap=" + b(uidmap) + "(" + uidDetail + ")"
                + " notif=" + b(notif) + " ctrlPath=" + b(ctrlPath)
                + " sessions=" + sessions + " playing=" + playing
                + " keyPath=" + b(keyPath) + " keyPkg=" + keyPkg
                + " reason=" + reason;

        return new Result(level, shell, audio, flinger, uidmap, notif,
                ctrlPath, keyPath, sessions, playing, reason, detail, log, now);
    }

    /**
     * 通知监听可见的媒体会话数 / 其中正在播放或缓冲的数量。
     * 返回 null 表示读不到（没有通知使用权或系统拒绝）。
     */
    private static int[] scanSessions(Context c) {
        try {
            MediaSessionManager m = (MediaSessionManager)
                    c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (m == null) return null;
            List<MediaController> list =
                    m.getActiveSessions(new ComponentName(c, NotifListener.class));
            if (list == null) return null;
            int total = 0;
            int playing = 0;
            for (MediaController mc : list) {
                if (mc == null) continue;
                String pkg;
                try {
                    pkg = mc.getPackageName();
                } catch (Throwable t) {
                    continue;
                }
                if (pkg == null || pkg.isEmpty()) continue;
                if (pkg.equals(c.getPackageName())) continue;
                if (MediaCtrl.systemPkg(pkg)) continue;
                total++;
                int st = stateOf(mc);
                if (st == PlaybackState.STATE_PLAYING
                        || st == PlaybackState.STATE_BUFFERING) {
                    playing++;
                }
            }
            return new int[]{total, playing};
        } catch (Throwable t) {
            return null;
        }
    }

    private static int stateOf(MediaController mc) {
        try {
            PlaybackState ps = mc.getPlaybackState();
            return ps == null ? PlaybackState.STATE_NONE : ps.getState();
        } catch (Throwable t) {
            return PlaybackState.STATE_NONE;
        }
    }

    private static String buildReason(boolean shizuku, boolean granted, boolean shell,
            boolean audio, boolean flinger, boolean uidmap, boolean ctrlPath,
            boolean keyPath, boolean notif) {
        StringBuilder sb = new StringBuilder();
        if (!shizuku) {
            sb.append("Shizuku 未连接");
        } else if (!granted) {
            sb.append("Shizuku 未授权");
        } else if (!shell) {
            sb.append("Shizuku 不可用");
        } else {
            if (!audio) add(sb, "dumpsys audio 不可读");
            if (!flinger) add(sb, "audio_flinger 不可解析");
            if (!uidmap) add(sb, "包名映射不可用");
            if (!ctrlPath && !keyPath) add(sb, "媒体会话不可读");
        }
        if (!notif) add(sb, "通知使用权未开启");
        if (sb.length() == 0) sb.append("未检测到可用的暂停通道");
        return sb.toString();
    }

    private static void add(StringBuilder sb, String part) {
        if (sb.length() > 0) sb.append(" · ");
        sb.append(part);
    }

    private static String b(boolean v) {
        return v ? "1" : "0";
    }
}
