package com.eyecare.app;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒体暂停/恢复的纯逻辑核心（不依赖 Android 类，可在普通 JVM 里跑单测）。
 *
 * 归属判定只依赖 PlaybackState 指纹：暂停确认那一刻的
 * (position, lastPositionUpdateTime)。恢复前要求指纹完全一致，
 * 说明这一轮里没有别的东西动过这个会话——用户手动播放/暂停、
 * 拖动进度、App 自己重置，都会让指纹变化，从而放弃恢复。
 */
final class MediaGuardCore {

    /** 与 android.media.session.PlaybackState 常量对齐（此处刻意不引用 Android 类）。 */
    static final int STATE_NONE = 0;
    static final int STATE_STOPPED = 1;
    static final int STATE_PAUSED = 2;
    static final int STATE_PLAYING = 3;
    static final int STATE_FAST_FORWARDING = 4;
    static final int STATE_REWINDING = 5;
    static final int STATE_BUFFERING = 6;
    static final int STATE_ERROR = 7;
    static final int STATE_CONNECTING = 8;
    static final int STATE_SKIPPING_TO_PREVIOUS = 9;
    static final int STATE_SKIPPING_TO_NEXT = 10;

    /** 名册里的“只有声音归属、没有可信会话指纹”的哨兵值。 */
    static final long AUDIO_ONLY = Long.MIN_VALUE;

    /** 归属来源：会话级 pause / 单次媒体键 pause（本地播放器）。 */
    static final int SRC_SESSION = 0;
    static final int SRC_KEY = 1;

    /** 暂停目标：只有“正在出声/即将出声”的会话才允许发暂停。 */
    static boolean shouldPause(int state) {
        return state == STATE_PLAYING || state == STATE_BUFFERING;
    }

    /**
     * 通话态：MODE_IN_CALL(2)/MODE_IN_COMMUNICATION(3)。
     * 通话中不暂停、不恢复、也不列入补恢复；与用户约定一致：
     * 提醒照常弹，但媒体一动不动。
     */
    static boolean callActive(int audioMode) {
        return audioMode == 2 || audioMode == 3;
    }

    /** 暂停确认：非播放态、且不是错误态/未知态。 */
    static boolean pauseConfirmed(int state) {
        return state == STATE_PAUSED || state == STATE_STOPPED
                || state == STATE_NONE || state == STATE_CONNECTING;
    }

    /** 暂停之后已被我们收进名册的状态（会话级或媒体键级）。 */
    static final class Owned {
        final String pkg;
        final long position;
        final long updated;
        final long atMs;
        final int round;
        /** SRC_SESSION：有会话指纹；SRC_KEY：只记包名，恢复走无障碍点按钮。 */
        final int source;
        /** 暂停确认那一刻是否找到唯一的“播放”节点；false 表示只暂停、不恢复。 */
        final boolean resumeReady;
        // In-process identity only. Never serialize Android session handles or track IDs.
        final Object token;
        final String mediaId;

        Owned(String pkg, long position, long updated, long atMs, int round) {
            this(pkg, position, updated, atMs, round, SRC_SESSION, false);
        }

        Owned(String pkg, long position, long updated, long atMs, int round,
              int source, boolean resumeReady) {
            this(pkg, position, updated, atMs, round, source, resumeReady, null, null);
        }

        Owned(String pkg, long position, long updated, long atMs, int round,
              int source, boolean resumeReady, Object token, String mediaId) {
            this.token = token;
            this.mediaId = mediaId;
            this.pkg = pkg == null ? "" : pkg;
            this.position = position;
            this.updated = updated;
            this.atMs = atMs;
            this.round = round;
            this.source = source;
            this.resumeReady = resumeReady;
        }

        boolean keyPaused() {
            return source == SRC_KEY;
        }
    }

    /** 场景快照（测试与运行时共用）。 */
    static final class Fp {
        final String pkg;
        final int state;
        final long position;
        final long updated;

        final Object token;
        final String mediaId;

        Fp(String pkg, int state, long position, long updated) {
            this(pkg, state, position, updated, null, null);
        }

        Fp(String pkg, int state, long position, long updated, Object token, String mediaId) {
            this.token = token;
            this.mediaId = mediaId;
            this.pkg = pkg == null ? "" : pkg;
            this.state = state;
            this.position = position;
            this.updated = updated;
        }
    }

    /** 恢复时的位置容差：播放器在暂停瞬间上报的 position 有几十毫秒抖动。 */
    static final long POS_TOLERANCE_MS = 2000L;

    /**
     * 这个会话是否仍是“我们暂停的那一个、且此后没被动过”。
     * 三个条件缺一不可：暂停态、位置一致、最后更新时间一致。
     */
    static boolean ownedByUs(Owned o, Fp now) {
        return now != null && now.state == STATE_PAUSED && resumeMatch(o, now);
    }

    /**
     * 恢复时的放宽匹配：暂停确认到恢复之间，播放器可能把状态从 PAUSED 重报成
     * STOPPED/NONE（番茄常见），但 updated + position 没变，说明不是用户动过。
     * 仍要求指纹一致；状态只允许“非播放态”，避免把重新播起来的会话再点一次。
     */
    static boolean resumeMatch(Owned o, Fp now) {
        if (o == null || now == null) return false;
        if (!o.pkg.equals(now.pkg) || o.keyPaused() || o.updated == AUDIO_ONLY) return false;
        if (o.token != null && !o.token.equals(now.token)) return false;
        if (o.mediaId != null && !o.mediaId.equals(now.mediaId)) return false;
        if (now.state != STATE_PAUSED && now.state != STATE_STOPPED
                && now.state != STATE_NONE) return false;
        if (now.updated != o.updated) return false;
        if (now.position < 0 || o.position < 0) return now.position == o.position;
        return Math.abs(now.position - o.position) <= POS_TOLERANCE_MS;
    }

    /** 同一轮里被再次看到仍是我们暂停的会话：保留名册，不重复发暂停、也不恢复。 */
    static Owned adopt(Owned o, Fp now) {
        if (!ownedByUs(o, now)) return null;
        return new Owned(o.pkg, now.position, now.updated, o.atMs, o.round,
                o.source, o.resumeReady, o.token, o.mediaId);
    }

    /**
     * 名册里同一包可能有多条（多会话）。恢复只允许“唯一精确匹配”，
     * 匹配到多条说明无法区分是哪一条，一律不恢复。
     */
    static int matchOwned(List<Owned> owned, String pkg, Fp now) {
        if (owned == null || now == null) return -1;
        int hit = -1;
        for (int i = 0; i < owned.size(); i++) {
            Owned o = owned.get(i);
            if (o == null || !o.pkg.equals(pkg)) continue;
            if (!ownedByUs(o, now)) continue;
            if (hit >= 0) return -1;   // 歧义 -> 放弃
            hit = i;
        }
        return hit;
    }

    /** 名册持久化：package|position|updated|atMs|round|source|resumeReady，一行一条。 */
    static String encode(List<Owned> owned) {
        if (owned == null || owned.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Owned o : owned) {
            if (o == null || o.pkg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(o.pkg).append('|').append(o.position).append('|')
                    .append(o.updated).append('|').append(o.atMs).append('|')
                    .append(o.round).append('|').append(o.source).append('|')
                    .append(o.resumeReady ? 1 : 0);
        }
        return sb.toString();
    }

    static List<Owned> decode(String raw) {
        List<Owned> out = new ArrayList<Owned>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line == null || line.isEmpty()) continue;
            String[] f = line.split("\\|");
            if (f.length < 5) continue;
            try {
                int src = f.length >= 6 ? Integer.parseInt(f[5]) : SRC_SESSION;
                if ((src != SRC_KEY && src != SRC_SESSION) || f[0].isEmpty()) continue;
                boolean ready = f.length >= 7 && "1".equals(f[6]);
                out.add(new Owned(f[0], Long.parseLong(f[1]), Long.parseLong(f[2]),
                        Long.parseLong(f[3]), Integer.parseInt(f[4]), src, ready));
            } catch (NumberFormatException ignored) {
                // 坏行直接丢弃：宁可少恢复，也不能按错误指纹去播放
            }
        }
        return out;
    }

    /** 崩溃恢复窗口：超过这个时长（从暂停时刻算）不再自动恢复。 */
    static final long RECOVER_MAX_AGE_MS = 6L * 3600L * 1000L;

    static boolean tooOldToRecover(Owned o, long nowMs) {
        return o == null || o.atMs <= 0 || o.atMs > nowMs || nowMs - o.atMs > RECOVER_MAX_AGE_MS;
    }

    static boolean recoverable(Owned o, long nowMs, long uptime) {
        // No coordinates, weak fingerprints or pre-reboot sessions after a process restart.
        return !tooOldToRecover(o, nowMs) && !o.keyPaused() && o.updated > 0
                && o.updated <= uptime && nowMs - o.atMs <= uptime;
    }

    static boolean playLabel(String label) {
        if (label == null) return false;
        String s = label.trim().toLowerCase(java.util.Locale.ROOT);
        return s.equals("播放") || s.equals("继续播放") || s.equals("恢复播放")
                || s.equals("播放视频") || s.equals("play") || s.equals("resume")
                || s.equals("play video") || s.equals("resume playback");
    }

    private MediaGuardCore() {
    }
}
